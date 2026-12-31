package io.github.nowwcastle.naru;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Unified SQLite WAL outbox (outbox.db) replacing dual queue.db + drive.db.
 * Holds events, independent sink cursors, daily Drive file caches, SAF audio upload state,
 * 48h/max-50 unclassified groups, and O(1)-cached tag overrides.
 */
public final class OutboxStore extends SQLiteOpenHelper {

    private static final String DB_NAME = "outbox.db";
    private static final int DB_VERSION = 1;
    private static final int RECENT_IDS_CAP = 512;
    private static final Pattern DAY_KEY_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");

    public static final String SINK_GDRIVE = "gdrive";
    public static final String SINK_WEBHOOK = "webhook";

    public static final int AUDIO_STATE_PENDING = 0;
    public static final int AUDIO_STATE_DONE = 1;
    public static final int AUDIO_STATE_FAILED = 2;

    private static volatile OutboxStore instance;

    private final Object writeLock = new Object();
    private final File dayCacheDir;
    private volatile boolean overridesLoaded;
    private final ConcurrentHashMap<String, String> tagOverrides = new ConcurrentHashMap<String, String>();
    private final Map<String, Boolean> recentIds = Collections.synchronizedMap(
            new LinkedHashMap<String, Boolean>(RECENT_IDS_CAP + 16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > RECENT_IDS_CAP;
                }
            }
    );

    public static final class EventRow {
        public final long seq;
        public final String id;
        public final String dayKey;
        public final long tsMs;
        public final String kind;
        public final String pkg;
        public final String tag;
        public final String payloadJson;
        public final String driveLine;

        public EventRow(
                long seq,
                String id,
                String dayKey,
                long tsMs,
                String kind,
                String pkg,
                String tag,
                String payloadJson,
                String driveLine) {
            this.seq = seq;
            this.id = id;
            this.dayKey = dayKey;
            this.tsMs = tsMs;
            this.kind = kind;
            this.pkg = pkg;
            this.tag = tag;
            this.payloadJson = payloadJson;
            this.driveLine = driveLine;
        }
    }

    public static final class DayFileRow {
        public final String dayKey;
        public final String fileId;
        public final int created;
        public final String cachedJsonl;
        public final long syncedSeq;

        public DayFileRow(String dayKey, String fileId, int created, String cachedJsonl, long syncedSeq) {
            this.dayKey = dayKey;
            this.fileId = fileId;
            this.created = created;
            this.cachedJsonl = cachedJsonl;
            this.syncedSeq = syncedSeq;
        }
    }

    public static final class AudioCandidate {
        public final String docUri;
        public final String relPath;
        public final long size;
        public final long mtimeMs;
        public final String month;

        public AudioCandidate(String docUri, String relPath, long size, long mtimeMs, String month) {
            this.docUri = docUri;
            this.relPath = relPath;
            this.size = size;
            this.mtimeMs = mtimeMs;
            this.month = month;
        }
    }

    public static final class AudioUploadRow {
        public String docUri;
        public String relPath;
        public long size;
        public long mtimeMs;
        public String month;
        public int state;
        public String fileId;
        public String sessionUri;
        public String stagingPath;
        public long encSize;
        public int attempts;
        public long nextTryMs;
        public long doneMs;
    }

    public static final class UnclassifiedGroupRow {
        public final String groupKey;
        public final String pkg;
        public final String app;
        public final String channelId;
        public final String sender;
        public final String sampleTitle;
        public final String sampleBody;
        public final int count;
        public final long lastSeenMs;

        public UnclassifiedGroupRow(
                String groupKey,
                String pkg,
                String app,
                String channelId,
                String sender,
                String sampleTitle,
                String sampleBody,
                int count,
                long lastSeenMs) {
            this.groupKey = groupKey;
            this.pkg = pkg;
            this.app = app;
            this.channelId = channelId;
            this.sender = sender;
            this.sampleTitle = sampleTitle;
            this.sampleBody = sampleBody;
            this.count = count;
            this.lastSeenMs = lastSeenMs;
        }
    }

    public static OutboxStore get(Context c) {
        if (instance == null) {
            synchronized (OutboxStore.class) {
                if (instance == null) {
                    instance = new OutboxStore(c.getApplicationContext());
                }
            }
        }
        return instance;
    }

    private OutboxStore(Context context) {
        super(context, DB_NAME, null, DB_VERSION);
        this.dayCacheDir = new File(context.getApplicationContext().getFilesDir(), "day_cache");
        setWriteAheadLoggingEnabled(true);
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.enableWriteAheadLogging();
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS events("
                + "seq INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "id TEXT NOT NULL UNIQUE,"
                + "day_key TEXT NOT NULL,"
                + "ts_ms INTEGER NOT NULL,"
                + "kind TEXT NOT NULL,"
                + "pkg TEXT NOT NULL DEFAULT '',"
                + "tag TEXT NOT NULL DEFAULT 'unclassified',"
                + "payload_json TEXT NOT NULL,"
                + "drive_line TEXT NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_events_day_seq ON events(day_key, seq)");

        db.execSQL("CREATE TABLE IF NOT EXISTS sink_cursors("
                + "sink_id TEXT PRIMARY KEY,"
                + "last_seq INTEGER NOT NULL DEFAULT 0,"
                + "updated_ms INTEGER NOT NULL DEFAULT 0)");

        db.execSQL("CREATE TABLE IF NOT EXISTS day_files("
                + "day_key TEXT PRIMARY KEY,"
                + "file_id TEXT NOT NULL,"
                + "created INTEGER NOT NULL DEFAULT 0,"
                + "cached_jsonl TEXT NOT NULL DEFAULT '',"
                + "synced_seq INTEGER NOT NULL DEFAULT 0)");

        db.execSQL("CREATE TABLE IF NOT EXISTS audio_uploads("
                + "doc_uri TEXT PRIMARY KEY,"
                + "rel_path TEXT NOT NULL,"
                + "size INTEGER NOT NULL,"
                + "mtime_ms INTEGER NOT NULL,"
                + "month TEXT NOT NULL,"
                + "state INTEGER NOT NULL DEFAULT 0,"
                + "file_id TEXT,"
                + "session_uri TEXT,"
                + "staging_path TEXT,"
                + "enc_size INTEGER NOT NULL DEFAULT 0,"
                + "attempts INTEGER NOT NULL DEFAULT 0,"
                + "next_try_ms INTEGER NOT NULL DEFAULT 0,"
                + "done_ms INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_audio_pending ON audio_uploads(state, mtime_ms)");

        db.execSQL("CREATE TABLE IF NOT EXISTS unclassified_groups("
                + "group_key TEXT PRIMARY KEY,"
                + "pkg TEXT NOT NULL,"
                + "app TEXT NOT NULL,"
                + "channel_id TEXT NOT NULL,"
                + "sender TEXT NOT NULL,"
                + "sample_title TEXT NOT NULL,"
                + "sample_body TEXT NOT NULL,"
                + "count INTEGER NOT NULL DEFAULT 1,"
                + "last_seen_ms INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_unclassified_seen ON unclassified_groups(last_seen_ms DESC)");

        db.execSQL("CREATE TABLE IF NOT EXISTS tag_overrides("
                + "group_key TEXT PRIMARY KEY,"
                + "tag TEXT NOT NULL,"
                + "updated_ms INTEGER NOT NULL)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Version 1 initial schema.
    }

    private void ensureOverridesLoaded() {
        if (overridesLoaded) {
            return;
        }
        synchronized (writeLock) {
            if (overridesLoaded) {
                return;
            }
            SQLiteDatabase db = getReadableDatabase();
            Cursor c = db.rawQuery("SELECT group_key, tag FROM tag_overrides", null);
            try {
                while (c.moveToNext()) {
                    String gk = c.getString(0);
                    String tag = c.getString(1);
                    if (gk != null && tag != null && !tag.trim().isEmpty()) {
                        tagOverrides.put(gk, tag.trim());
                    }
                }
                overridesLoaded = true;
            } finally {
                c.close();
            }
        }
    }

    public Map<String, String> tagOverrides() {
        ensureOverridesLoaded();
        return Collections.unmodifiableMap(tagOverrides);
    }

    public boolean enqueueBuiltEvent(
            Context c,
            long tsMs,
            String kind,
            String pkg,
            String app,
            String channelId,
            String category,
            String conversationKey,
            String sender,
            String title,
            String body,
            String tag,
            String canonicalIdentity,
            Map<String, Object> extraFields) {
        boolean encryptText = Config.encryptText(c);
        Crypto.KeySet keySet = encryptText ? Config.getKeySet(c) : null;
        String id = Crypto.computeId(keySet, canonicalIdentity, encryptText);
        if (recentIds.containsKey(id)) {
            return false;
        }

        tsMs = EventRules.timestamp(tsMs, System.currentTimeMillis());
        ZoneId zone = ZoneId.systemDefault();
        String isoTime = EventRules.isoTime(tsMs, zone);
        String dayKey = EventRules.dayKey(tsMs, zone);
        String safeKind = EventRules.safe(kind);
        String safePkg = EventRules.clip(EventRules.safe(pkg), EventRules.MAX_FIELD_CHARS);
        String safeApp = EventRules.clip(EventRules.safe(app), EventRules.MAX_FIELD_CHARS);
        String safeChan = EventRules.clip(EventRules.safe(channelId), EventRules.MAX_FIELD_CHARS);
        String safeCat = EventRules.clip(EventRules.safe(category), 64);
        String safeConv = EventRules.clip(EventRules.safe(conversationKey), EventRules.MAX_FIELD_CHARS);
        String safeSender = EventRules.clip(EventRules.safe(sender), EventRules.MAX_FIELD_CHARS);
        String safeTitle = EventRules.clip(EventRules.safe(title), EventRules.MAX_FIELD_CHARS);
        String safeBody = EventRules.clip(EventRules.safe(body), EventRules.MAX_BODY_CHARS);
        String safeTag = (tag == null || tag.trim().isEmpty()) ? "unclassified" : tag.trim();

        boolean maskDrive = Config.maskSensitive(c);
        String driveConv = maskDrive ? Masker.maskText(safeConv) : safeConv;
        String driveSender = maskDrive ? Masker.maskText(safeSender) : safeSender;
        String driveTitle = maskDrive ? Masker.maskText(safeTitle) : safeTitle;
        String driveBody = maskDrive ? Masker.maskBodyWithContext(safeTag, safeTitle, safeBody) : safeBody;

        Map<String, Object> driveInner = buildEventMap(
                tsMs, isoTime, safeKind, safePkg, safeApp, safeChan, safeCat,
                driveConv, driveSender, driveTitle, driveBody, safeTag, maskDrive, extraFields);

        String driveLine;
        if (encryptText) {
            driveLine = Crypto.encryptLine(keySet, id, tsMs, MiniJson.oneLine(MiniJson.stringify(driveInner)));
        } else {
            Map<String, Object> plainEnvelope = new LinkedHashMap<String, Object>();
            plainEnvelope.put("v", Integer.valueOf(1));
            plainEnvelope.put("id", id);
            plainEnvelope.put("encrypted", Boolean.FALSE);
            plainEnvelope.putAll(driveInner);
            driveLine = MiniJson.oneLine(MiniJson.stringify(plainEnvelope));
        }

        // Webhook payload_json is ALWAYS masked, and encrypted at rest when encryptText is enabled.
        Map<String, Object> webhookPayload = buildEventMap(
                tsMs, isoTime, safeKind, safePkg, safeApp, safeChan, safeCat,
                Masker.maskText(safeConv), Masker.maskText(safeSender),
                Masker.maskText(safeTitle), Masker.maskBodyWithContext(safeTag, safeTitle, safeBody),
                safeTag, true, extraFields);
        String webhookPlain = MiniJson.oneLine(MiniJson.stringify(webhookPayload));
        String payloadJson = encryptText
                ? Crypto.encryptLine(keySet, id, tsMs, webhookPlain)
                : webhookPlain;

        return enqueueEvent(id, dayKey, tsMs, safeKind, safePkg, safeTag, payloadJson, driveLine);
    }

    private static Map<String, Object> buildEventMap(
            long tsMs,
            String isoTime,
            String kind,
            String pkg,
            String app,
            String channelId,
            String category,
            String conversationKey,
            String sender,
            String title,
            String body,
            String tag,
            boolean masked,
            Map<String, Object> extraFields) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("ts_ms", Long.valueOf(tsMs));
        m.put("iso_time", isoTime);
        m.put("kind", kind);
        m.put("pkg", pkg);
        m.put("app", app);
        m.put("channel_id", channelId);
        m.put("category", category);
        m.put("conversation_key", conversationKey);
        m.put("sender", sender);
        m.put("title", title);
        m.put("body", body);
        m.put("tag", tag);
        m.put("masked", Boolean.valueOf(masked));
        if (extraFields != null && !extraFields.isEmpty()) {
            m.putAll(extraFields);
        }
        return m;
    }

    public boolean enqueueEvent(
            String id,
            String dayKey,
            long tsMs,
            String kind,
            String pkg,
            String tag,
            String payloadJson,
            String driveLine) {
        if (id == null || id.isEmpty()) {
            return false;
        }
        if (recentIds.containsKey(id)) {
            return false;
        }
        synchronized (writeLock) {
            if (recentIds.containsKey(id)) {
                return false;
            }
            SQLiteDatabase db = getWritableDatabase();
            ContentValues cv = new ContentValues();
            cv.put("id", id);
            cv.put("day_key", dayKey);
            cv.put("ts_ms", tsMs);
            cv.put("kind", kind);
            cv.put("pkg", pkg == null ? "" : pkg);
            cv.put("tag", tag == null ? "unclassified" : tag);
            cv.put("payload_json", payloadJson);
            cv.put("drive_line", driveLine);
            long rowId = db.insertWithOnConflict("events", null, cv, SQLiteDatabase.CONFLICT_IGNORE);
            recentIds.put(id, Boolean.TRUE);
            return rowId != -1L;
        }
    }

    public long getSinkCursor(String sinkId) {
        synchronized (writeLock) {
            SQLiteDatabase db = getReadableDatabase();
            Cursor c = db.rawQuery(
                    "SELECT last_seq FROM sink_cursors WHERE sink_id = ?",
                    new String[]{sinkId});
            try {
                if (c.moveToFirst()) {
                    return c.getLong(0);
                }
                return 0L;
            } finally {
                c.close();
            }
        }
    }

    public List<EventRow> readBatchForSink(String sinkId, int limit) {
        int effectiveLimit = Math.max(1, limit);
        synchronized (writeLock) {
            long lastSeq = getSinkCursor(sinkId);
            SQLiteDatabase db = getReadableDatabase();
            Cursor c = db.rawQuery(
                    "SELECT seq, id, day_key, ts_ms, kind, pkg, tag, payload_json, drive_line "
                            + "FROM events WHERE seq > ? ORDER BY seq ASC LIMIT ?",
                    new String[]{String.valueOf(lastSeq), String.valueOf(effectiveLimit)});
            List<EventRow> rows = new ArrayList<EventRow>();
            try {
                while (c.moveToNext()) {
                    rows.add(new EventRow(
                            c.getLong(0),
                            c.getString(1),
                            c.getString(2),
                            c.getLong(3),
                            c.getString(4),
                            c.getString(5),
                            c.getString(6),
                            c.getString(7),
                            c.getString(8)
                    ));
                }
            } finally {
                c.close();
            }
            return rows;
        }
    }

    public void advanceSinkCursor(String sinkId, long lastSeq) {
        if (sinkId == null || sinkId.isEmpty()) {
            return;
        }
        synchronized (writeLock) {
            SQLiteDatabase db = getWritableDatabase();
            long cur = getSinkCursor(sinkId);
            long next = Math.max(cur, lastSeq);
            ContentValues cv = new ContentValues();
            cv.put("sink_id", sinkId);
            cv.put("last_seq", next);
            cv.put("updated_ms", System.currentTimeMillis());
            db.insertWithOnConflict("sink_cursors", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        }
    }

    public void initWebhookCursorToHead() {
        synchronized (writeLock) {
            SQLiteDatabase db = getWritableDatabase();
            long maxSeq = 0L;
            Cursor c = db.rawQuery("SELECT COALESCE(MAX(seq), 0) FROM events", null);
            try {
                if (c.moveToFirst()) {
                    maxSeq = c.getLong(0);
                }
            } finally {
                c.close();
            }
            ContentValues cv = new ContentValues();
            cv.put("sink_id", SINK_WEBHOOK);
            cv.put("last_seq", maxSeq);
            cv.put("updated_ms", System.currentTimeMillis());
            db.insertWithOnConflict("sink_cursors", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        }
    }

    public DayFileRow dayFile(String dayKey) {
        if (dayKey == null) {
            return null;
        }
        synchronized (writeLock) {
            SQLiteDatabase db = getReadableDatabase();
            Cursor c = db.rawQuery(
                    "SELECT day_key, file_id, created, synced_seq FROM day_files WHERE day_key = ?",
                    new String[]{dayKey});
            try {
                if (c.moveToFirst()) {
                    String cachedJsonl = readDayCacheFile(dayKey);
                    return new DayFileRow(
                            c.getString(0),
                            c.getString(1),
                            c.getInt(2),
                            cachedJsonl,
                            c.getLong(3)
                    );
                }
                return null;
            } finally {
                c.close();
            }
        }
    }

    public void upsertDayFile(String dayKey, String fileId, int created, String cachedJsonl, long syncedSeq) {
        synchronized (writeLock) {
            writeDayCacheFile(dayKey, cachedJsonl == null ? "" : cachedJsonl);
            SQLiteDatabase db = getWritableDatabase();
            ContentValues cv = new ContentValues();
            cv.put("day_key", dayKey);
            cv.put("file_id", fileId == null ? "" : fileId);
            cv.put("created", created);
            cv.put("cached_jsonl", "");
            cv.put("synced_seq", syncedSeq);
            db.insertWithOnConflict("day_files", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        }
    }

    public void resetDayFiles() {
        synchronized (writeLock) {
            SQLiteDatabase db = getWritableDatabase();
            db.delete("day_files", null, null);
            deleteDayCacheFiles(null);
        }
    }

    public void clearDriveAccountState() {
        List<String> orphanStaging = new ArrayList<String>();
        synchronized (writeLock) {
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            try {
                Cursor c = db.rawQuery(
                        "SELECT staging_path FROM audio_uploads WHERE state = ? AND staging_path IS NOT NULL",
                        new String[]{String.valueOf(AUDIO_STATE_PENDING)});
                try {
                    while (c.moveToNext()) {
                        String p = c.getString(0);
                        if (p != null && !p.isEmpty()) {
                            orphanStaging.add(p);
                        }
                    }
                } finally {
                    c.close();
                }
                db.delete("day_files", null, null);
                ContentValues cv = new ContentValues();
                cv.putNull("file_id");
                cv.putNull("session_uri");
                cv.putNull("staging_path");
                cv.put("enc_size", 0L);
                cv.put("attempts", 0);
                cv.put("next_try_ms", 0L);
                db.update("audio_uploads", cv, "state = ?", new String[]{String.valueOf(AUDIO_STATE_PENDING)});
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            deleteDayCacheFiles(null);
        }
        for (String path : orphanStaging) {
            try {
                File f = new File(path);
                if (f.exists()) {
                    f.delete();
                }
            } catch (Exception ignored) {
                // Best-effort cleanup of orphaned staging blob.
            }
        }
    }

    public void resetFailedAudioUploads() {
        synchronized (writeLock) {
            SQLiteDatabase db = getWritableDatabase();
            ContentValues cv = new ContentValues();
            cv.put("state", AUDIO_STATE_PENDING);
            cv.put("attempts", 0);
            cv.put("next_try_ms", 0L);
            db.update("audio_uploads", cv, "state = ?", new String[]{String.valueOf(AUDIO_STATE_FAILED)});
        }
    }

    private static boolean isValidDayKey(String dayKey) {
        return dayKey != null && DAY_KEY_PATTERN.matcher(dayKey).matches();
    }

    private String readDayCacheFile(String dayKey) {
        if (!isValidDayKey(dayKey)) {
            return null;
        }
        File file = new File(dayCacheDir, dayKey + ".jsonl");
        if (!file.isFile()) {
            return null;
        }
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(Math.max(file.length(), 0L), 65536L))) {
            byte[] buf = new byte[8192];
            int r;
            while ((r = fis.read(buf)) >= 0) {
                if (r > 0) {
                    out.write(buf, 0, r);
                }
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            return null;
        }
    }

    private void writeDayCacheFile(String dayKey, String content) {
        if (!isValidDayKey(dayKey)) {
            return;
        }
        if (!dayCacheDir.exists() && !dayCacheDir.mkdirs()) {
            return;
        }
        File tmp = new File(dayCacheDir, dayKey + ".jsonl.tmp");
        File target = new File(dayCacheDir, dayKey + ".jsonl");
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp, false)) {
                fos.write(bytes);
                fos.getFD().sync();
            }
            if (!tmp.renameTo(target)) {
                if (target.exists()) {
                    target.delete();
                }
                if (!tmp.renameTo(target)) {
                    tmp.delete();
                }
            }
        } catch (IOException ignored) {
            if (tmp.exists()) {
                tmp.delete();
            }
        }
    }

    private void deleteDayCacheFiles(Set<String> keepDayKeys) {
        if (!dayCacheDir.isDirectory()) {
            return;
        }
        File[] files = dayCacheDir.listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            String name = f.getName();
            if (keepDayKeys != null && name.endsWith(".jsonl") && !name.endsWith(".jsonl.tmp")) {
                String key = name.substring(0, name.length() - 6);
                if (isValidDayKey(key) && keepDayKeys.contains(key)) {
                    continue;
                }
            }
            f.delete();
        }
    }

    public int registerAudioUploads(List<AudioCandidate> items) {
        if (items == null || items.isEmpty()) {
            return 0;
        }
        int added = 0;
        synchronized (writeLock) {
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            try {
                for (AudioCandidate item : items) {
                    ContentValues cv = new ContentValues();
                    cv.put("doc_uri", item.docUri);
                    cv.put("rel_path", item.relPath);
                    cv.put("size", item.size);
                    cv.put("mtime_ms", item.mtimeMs);
                    cv.put("month", item.month);
                    cv.put("state", AUDIO_STATE_PENDING);
                    long r = db.insertWithOnConflict("audio_uploads", null, cv, SQLiteDatabase.CONFLICT_IGNORE);
                    if (r != -1L) {
                        added++;
                    }
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
        return added;
    }

    public AudioUploadRow nextAudioUpload(long nowMs) {
        synchronized (writeLock) {
            SQLiteDatabase db = getReadableDatabase();
            Cursor c = db.rawQuery(
                    "SELECT doc_uri, rel_path, size, mtime_ms, month, state, file_id, session_uri, "
                            + "staging_path, enc_size, attempts, next_try_ms, done_ms "
                            + "FROM audio_uploads WHERE state = ? AND next_try_ms <= ? "
                            + "ORDER BY mtime_ms ASC LIMIT 1",
                    new String[]{String.valueOf(AUDIO_STATE_PENDING), String.valueOf(nowMs)});
            try {
                if (c.moveToFirst()) {
                    AudioUploadRow row = new AudioUploadRow();
                    row.docUri = c.getString(0);
                    row.relPath = c.getString(1);
                    row.size = c.getLong(2);
                    row.mtimeMs = c.getLong(3);
                    row.month = c.getString(4);
                    row.state = c.getInt(5);
                    row.fileId = c.getString(6);
                    row.sessionUri = c.getString(7);
                    row.stagingPath = c.getString(8);
                    row.encSize = c.getLong(9);
                    row.attempts = c.getInt(10);
                    row.nextTryMs = c.getLong(11);
                    row.doneMs = c.getLong(12);
                    return row;
                }
                return null;
            } finally {
                c.close();
            }
        }
    }

    public void updateAudioUpload(AudioUploadRow row) {
        if (row == null || row.docUri == null) {
            return;
        }
        synchronized (writeLock) {
            SQLiteDatabase db = getWritableDatabase();
            ContentValues cv = new ContentValues();
            cv.put("size", row.size);
            cv.put("mtime_ms", row.mtimeMs);
            cv.put("state", row.state);
            cv.put("file_id", row.fileId);
            cv.put("session_uri", row.sessionUri);
            cv.put("staging_path", row.stagingPath);
            cv.put("enc_size", row.encSize);
            cv.put("attempts", row.attempts);
            cv.put("next_try_ms", row.nextTryMs);
            cv.put("done_ms", row.doneMs);
            db.update("audio_uploads", cv, "doc_uri = ?", new String[]{row.docUri});
        }
    }

    public long nextPendingAudioTimeMs() {
        synchronized (writeLock) {
            SQLiteDatabase db = getReadableDatabase();
            Cursor c = db.rawQuery(
                    "SELECT MIN(next_try_ms) FROM audio_uploads WHERE state = ?",
                    new String[]{String.valueOf(AUDIO_STATE_PENDING)});
            try {
                if (c.moveToFirst() && !c.isNull(0)) {
                    return c.getLong(0);
                }
                return -1L;
            } finally {
                c.close();
            }
        }
    }

    public void upsertUnclassifiedGroup(
            String groupKey,
            String pkg,
            String app,
            String channelId,
            String sender,
            String sampleTitle,
            String sampleBody,
            long seenMs) {
        if (groupKey == null || groupKey.isEmpty()) {
            return;
        }
        long cutoff = seenMs - EventRules.UNCLASSIFIED_TTL_MS;
        String safePkg = EventRules.safe(pkg);
        String safeApp = EventRules.clip(EventRules.safe(app), EventRules.MAX_FIELD_CHARS);
        String safeChan = EventRules.clip(EventRules.safe(channelId), EventRules.MAX_FIELD_CHARS);
        String safeSender = EventRules.clip(Masker.maskText(EventRules.safe(sender)), EventRules.MAX_FIELD_CHARS);
        String safeTitle = EventRules.clip(Masker.maskText(EventRules.safe(sampleTitle)), EventRules.MAX_FIELD_CHARS);
        String safeBody = EventRules.clip(
                Masker.maskBodyWithContext("unclassified", EventRules.safe(sampleTitle), EventRules.safe(sampleBody)),
                300);
        synchronized (writeLock) {
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            try {
                SQLiteStatement upd = db.compileStatement(
                        "UPDATE unclassified_groups "
                                + "SET app = ?, sample_title = ?, sample_body = ?, count = count + 1, last_seen_ms = ? "
                                + "WHERE group_key = ?");
                try {
                    upd.bindString(1, safeApp);
                    upd.bindString(2, safeTitle);
                    upd.bindString(3, safeBody);
                    upd.bindLong(4, seenMs);
                    upd.bindString(5, groupKey);
                    int updated = upd.executeUpdateDelete();
                    if (updated == 0) {
                        ContentValues cv = new ContentValues();
                        cv.put("group_key", groupKey);
                        cv.put("pkg", safePkg);
                        cv.put("app", safeApp);
                        cv.put("channel_id", safeChan);
                        cv.put("sender", safeSender);
                        cv.put("sample_title", safeTitle);
                        cv.put("sample_body", safeBody);
                        cv.put("count", 1);
                        cv.put("last_seen_ms", seenMs);
                        db.insertWithOnConflict(
                                "unclassified_groups", null, cv, SQLiteDatabase.CONFLICT_IGNORE);
                    }
                } finally {
                    upd.close();
                }
                db.delete("unclassified_groups", "last_seen_ms < ?", new String[]{String.valueOf(cutoff)});
                db.execSQL(
                        "DELETE FROM unclassified_groups WHERE group_key NOT IN ("
                                + "SELECT group_key FROM unclassified_groups ORDER BY last_seen_ms DESC LIMIT ?)",
                        new Object[]{Integer.valueOf(EventRules.UNCLASSIFIED_MAX_GROUPS)});
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
    }

    public List<UnclassifiedGroupRow> listUnclassifiedGroups() {
        ensureOverridesLoaded();
        long cutoff = System.currentTimeMillis() - EventRules.UNCLASSIFIED_TTL_MS;
        synchronized (writeLock) {
            SQLiteDatabase rdb = getReadableDatabase();
            boolean hasExpired = false;
            Cursor exp = rdb.rawQuery(
                    "SELECT 1 FROM unclassified_groups WHERE last_seen_ms < ? LIMIT 1",
                    new String[]{String.valueOf(cutoff)});
            try {
                hasExpired = exp.moveToFirst();
            } finally {
                exp.close();
            }
            if (hasExpired) {
                getWritableDatabase().delete(
                        "unclassified_groups",
                        "last_seen_ms < ?",
                        new String[]{String.valueOf(cutoff)});
            }
            Cursor c = rdb.rawQuery(
                    "SELECT group_key, pkg, app, channel_id, sender, sample_title, sample_body, count, last_seen_ms "
                            + "FROM unclassified_groups ORDER BY last_seen_ms DESC LIMIT ?",
                    new String[]{String.valueOf(EventRules.UNCLASSIFIED_MAX_GROUPS)});
            List<UnclassifiedGroupRow> list = new ArrayList<UnclassifiedGroupRow>();
            List<String> staleKeys = new ArrayList<String>();
            try {
                while (c.moveToNext()) {
                    UnclassifiedGroupRow row = new UnclassifiedGroupRow(
                            c.getString(0),
                            c.getString(1),
                            c.getString(2),
                            c.getString(3),
                            c.getString(4),
                            c.getString(5),
                            c.getString(6),
                            c.getInt(7),
                            c.getLong(8)
                    );
                    // Prune rows resolved purely by structural rules (overrides, known packages, channel hints).
                    String structuralTag = EventRules.resolveTag(
                            row.pkg, row.channelId, row.sender, "", "", "", tagOverrides);
                    if (!"unclassified".equals(structuralTag)) {
                        staleKeys.add(row.groupKey);
                    } else {
                        list.add(row);
                    }
                }
            } finally {
                c.close();
            }
            if (!staleKeys.isEmpty()) {
                SQLiteDatabase wdb = getWritableDatabase();
                wdb.beginTransaction();
                try {
                    for (int i = 0; i < staleKeys.size(); i++) {
                        wdb.delete("unclassified_groups", "group_key = ?", new String[]{staleKeys.get(i)});
                    }
                    wdb.setTransactionSuccessful();
                } finally {
                    wdb.endTransaction();
                }
            }
            return list;
        }
    }

    public void assignTagOverride(
            Context c,
            String groupKey,
            String tag,
            String pkg,
            String app,
            String channelId,
            String sender,
            String sampleTitle,
            String sampleBody) {
        assignTagOverride(
                c,
                groupKey,
                tag,
                pkg,
                app,
                channelId,
                sender,
                sampleTitle,
                sampleBody,
                groupKey != null && groupKey.endsWith("|*"));
    }

    public void assignTagOverride(
            Context c,
            String groupKey,
            String tag,
            String pkg,
            String app,
            String channelId,
            String sender,
            String sampleTitle,
            String sampleBody,
            boolean isWildcard) {
        if (groupKey == null || groupKey.isEmpty() || tag == null || tag.trim().isEmpty()) {
            return;
        }
        ensureOverridesLoaded();
        String cleanTag = tag.trim();
        long now = System.currentTimeMillis();

        // Update O(1) lookup map immediately before DB/enqueue.
        tagOverrides.put(groupKey, cleanTag);

        synchronized (writeLock) {
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            try {
                ContentValues cv = new ContentValues();
                cv.put("group_key", groupKey);
                cv.put("tag", cleanTag);
                cv.put("updated_ms", now);
                db.insertWithOnConflict("tag_overrides", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
                if (isWildcard) {
                    db.delete(
                            "unclassified_groups",
                            "pkg = ? AND channel_id = ?",
                            new String[]{EventRules.safe(pkg), EventRules.safe(channelId)});
                } else {
                    db.delete("unclassified_groups", "group_key = ?", new String[]{groupKey});
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }

        boolean mask = Config.maskSensitive(c);
        String rawSender = isWildcard ? "*" : EventRules.safe(sender);
        String fbSender = isWildcard ? "*" : (mask ? Masker.maskText(rawSender) : rawSender);
        String fbGroupKey = mask
                ? (isWildcard ? EventRules.channelWildcardKey(pkg, channelId)
                        : EventRules.groupKey(pkg, channelId, fbSender))
                : groupKey;
        String fbTitle = mask ? Masker.maskText(EventRules.safe(sampleTitle)) : EventRules.safe(sampleTitle);
        String fbBody = mask
                ? Masker.maskBodyWithContext(cleanTag, sampleTitle, EventRules.safe(sampleBody))
                : EventRules.safe(sampleBody);

        Map<String, Object> feedback = new LinkedHashMap<String, Object>();
        feedback.put("group_key", fbGroupKey);
        feedback.put("pkg", EventRules.safe(pkg));
        feedback.put("channel_id", EventRules.safe(channelId));
        feedback.put("sender", fbSender);
        feedback.put("assigned_tag", cleanTag);
        feedback.put("sample_title", fbTitle);
        feedback.put("sample_body", fbBody);

        Map<String, Object> extra = new LinkedHashMap<String, Object>();
        extra.put("feedback", feedback);

        String canonical = EventRules.canonicalIdentityTagFeedback(pkg, channelId, rawSender, now, cleanTag);
        enqueueBuiltEvent(
                c,
                now,
                "tag_feedback",
                pkg,
                app,
                channelId,
                "",
                "",
                fbSender,
                fbTitle,
                fbBody,
                cleanTag,
                canonical,
                extra);
    }

    public void purge(String currentDayKey, List<String> activeSinkIds) {
        if (currentDayKey == null || currentDayKey.isEmpty()
                || activeSinkIds == null || activeSinkIds.isEmpty()) {
            return;
        }
        synchronized (writeLock) {
            long minSeq = Long.MAX_VALUE;
            for (String sinkId : activeSinkIds) {
                long seq = getSinkCursor(sinkId);
                if (seq < minSeq) {
                    minSeq = seq;
                }
            }
            if (minSeq == Long.MAX_VALUE) {
                return;
            }
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            Set<String> keepDayKeys = new HashSet<String>();
            try {
                db.delete("events", "seq <= ? AND day_key <> ?",
                        new String[]{String.valueOf(minSeq), currentDayKey});
                db.delete("day_files",
                        "day_key <> ? AND day_key NOT IN (SELECT DISTINCT day_key FROM events)",
                        new String[]{currentDayKey});
                Cursor c = db.rawQuery("SELECT day_key FROM day_files", null);
                try {
                    while (c.moveToNext()) {
                        String dk = c.getString(0);
                        if (isValidDayKey(dk)) {
                            keepDayKeys.add(dk);
                        }
                    }
                } finally {
                    c.close();
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            if (isValidDayKey(currentDayKey)) {
                keepDayKeys.add(currentDayKey);
            }
            deleteDayCacheFiles(keepDayKeys);
        }
    }

    public int pendingEventsCount(String sinkId) {
        synchronized (writeLock) {
            long cursor = getSinkCursor(sinkId);
            SQLiteDatabase db = getReadableDatabase();
            Cursor c = db.rawQuery(
                    "SELECT COUNT(*) FROM events WHERE seq > ?",
                    new String[]{String.valueOf(cursor)});
            try {
                return c.moveToFirst() ? c.getInt(0) : 0;
            } finally {
                c.close();
            }
        }
    }

    public int pendingAudioCount() {
        synchronized (writeLock) {
            SQLiteDatabase db = getReadableDatabase();
            Cursor c = db.rawQuery(
                    "SELECT COUNT(*) FROM audio_uploads WHERE state = ?",
                    new String[]{String.valueOf(AUDIO_STATE_PENDING)});
            try {
                return c.moveToFirst() ? c.getInt(0) : 0;
            } finally {
                c.close();
            }
        }
    }

    public int unclassifiedCount() {
        long cutoff = System.currentTimeMillis() - EventRules.UNCLASSIFIED_TTL_MS;
        synchronized (writeLock) {
            SQLiteDatabase db = getReadableDatabase();
            Cursor c = db.rawQuery(
                    "SELECT COUNT(*) FROM unclassified_groups WHERE last_seen_ms >= ?",
                    new String[]{String.valueOf(cutoff)});
            try {
                return c.moveToFirst() ? c.getInt(0) : 0;
            } finally {
                c.close();
            }
        }
    }

    public Set<String> seenPackages() {
        Set<String> pkgs = new LinkedHashSet<String>();
        synchronized (writeLock) {
            SQLiteDatabase db = getReadableDatabase();
            Cursor c = db.rawQuery("SELECT DISTINCT pkg FROM events WHERE pkg <> '' ORDER BY pkg ASC", null);
            try {
                while (c.moveToNext()) {
                    pkgs.add(c.getString(0));
                }
            } finally {
                c.close();
            }
        }
        return pkgs;
    }
}
