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

public final class OutboxStore extends SQLiteOpenHelper {

    private static final String DB_NAME = "outbox.db";
    public static final int DB_VERSION = 3;
    private static final int RECENT_IDS_CAP = 512;
    private static final long DEDUP_RETENTION_MS = 72L * 3600_000L;
    private static final Pattern DAY_KEY_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");

    public static final String SINK_GDRIVE = "gdrive";
    public static final String SINK_ONEDRIVE = "onedrive";
    public static final String SINK_WEBDAV = "webdav";
    public static final String SINK_WEBHOOK = "webhook";
    public static final String SOURCE_LOCAL = "local";
    public static final String SOURCE_REMOTE = "remote";

    public static final int AUDIO_STATE_PENDING = 0;
    public static final int AUDIO_STATE_DONE = 1;
    public static final int AUDIO_STATE_FAILED = 2;

    private static volatile OutboxStore instance;

    private final Context appContext;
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
            });

    public static final class EventRow {
        public final long seq, tsMs;
        public final String id, dayKey, kind, pkg, tag, payloadJson, driveLine;
        public EventRow(long seq, String id, String dayKey, long tsMs, String kind,
                String pkg, String tag, String payloadJson, String driveLine) {
            this.seq = seq; this.id = id; this.dayKey = dayKey; this.tsMs = tsMs;
            this.kind = kind; this.pkg = pkg; this.tag = tag;
            this.payloadJson = payloadJson; this.driveLine = driveLine;
        }
    }

    public static final class DayFileRow {
        public final String dayKey, fileId, cachedJsonl;
        public final int created;
        public final long syncedSeq;
        public DayFileRow(String dayKey, String fileId, int created, String cachedJsonl, long syncedSeq) {
            this.dayKey = dayKey; this.fileId = fileId; this.created = created;
            this.cachedJsonl = cachedJsonl; this.syncedSeq = syncedSeq;
        }
    }

    public static final class AudioCandidate {
        public final String docUri, relPath, month;
        public final long size, mtimeMs;
        public AudioCandidate(String docUri, String relPath, long size, long mtimeMs, String month) {
            this.docUri = docUri; this.relPath = relPath; this.size = size;
            this.mtimeMs = mtimeMs; this.month = month;
        }
    }

    public static final class AudioUploadRow {
        public String docUri, relPath, month, fileId, sessionUri, stagingPath;
        public long size, mtimeMs, encSize, nextTryMs, doneMs;
        public int state, attempts;
    }

    public static final class UnclassifiedGroupRow {
        public final String groupKey, pkg, app, channelId, sender, sampleTitle, sampleBody;
        public final int count;
        public final long lastSeenMs;
        public UnclassifiedGroupRow(String groupKey, String pkg, String app, String channelId,
                String sender, String sampleTitle, String sampleBody, int count, long lastSeenMs) {
            this.groupKey = groupKey; this.pkg = pkg; this.app = app;
            this.channelId = channelId; this.sender = sender;
            this.sampleTitle = sampleTitle; this.sampleBody = sampleBody;
            this.count = count; this.lastSeenMs = lastSeenMs;
        }
    }

    public static final class TagOverrideRow {
        public final String groupKey, tag, source;
        public final long updatedMs;
        public TagOverrideRow(String groupKey, String tag, String source, long updatedMs) {
            this.groupKey = groupKey; this.tag = tag; this.source = source; this.updatedMs = updatedMs;
        }
    }

    private static final class OverrideEntry {
        final String groupKey, tag, source;
        final long updatedMs;
        final int deleted;
        OverrideEntry(String groupKey, String tag, long updatedMs, String source, int deleted) {
            this.groupKey = groupKey; this.tag = tag; this.updatedMs = updatedMs;
            this.source = source; this.deleted = deleted;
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
        this.appContext = context.getApplicationContext();
        this.dayCacheDir = new File(this.appContext.getFilesDir(), "day_cache");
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
                + "seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT NOT NULL UNIQUE, day_key TEXT NOT NULL,"
                + "ts_ms INTEGER NOT NULL, kind TEXT NOT NULL, pkg TEXT NOT NULL DEFAULT '',"
                + "tag TEXT NOT NULL DEFAULT 'unclassified', payload_json TEXT NOT NULL, drive_line TEXT NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_events_day_seq ON events(day_key, seq)");
        db.execSQL("CREATE TABLE IF NOT EXISTS sink_cursors("
                + "sink_id TEXT PRIMARY KEY, last_seq INTEGER NOT NULL DEFAULT 0, updated_ms INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE IF NOT EXISTS day_files("
                + "day_key TEXT PRIMARY KEY, file_id TEXT NOT NULL, created INTEGER NOT NULL DEFAULT 0,"
                + "cached_jsonl TEXT NOT NULL DEFAULT '', synced_seq INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE IF NOT EXISTS audio_uploads("
                + "doc_uri TEXT PRIMARY KEY, rel_path TEXT NOT NULL, size INTEGER NOT NULL, mtime_ms INTEGER NOT NULL,"
                + "month TEXT NOT NULL, state INTEGER NOT NULL DEFAULT 0, file_id TEXT, session_uri TEXT,"
                + "staging_path TEXT, enc_size INTEGER NOT NULL DEFAULT 0, attempts INTEGER NOT NULL DEFAULT 0,"
                + "next_try_ms INTEGER NOT NULL DEFAULT 0, done_ms INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_audio_pending ON audio_uploads(state, mtime_ms)");
        db.execSQL("CREATE TABLE IF NOT EXISTS unclassified_groups("
                + "group_key TEXT PRIMARY KEY, pkg TEXT NOT NULL, app TEXT NOT NULL, channel_id TEXT NOT NULL,"
                + "sender TEXT NOT NULL, sample_title TEXT NOT NULL, sample_body TEXT NOT NULL,"
                + "count INTEGER NOT NULL DEFAULT 1, last_seen_ms INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_unclassified_seen ON unclassified_groups(last_seen_ms DESC)");
        db.execSQL("CREATE TABLE IF NOT EXISTS tag_overrides("
                + "group_key TEXT PRIMARY KEY, tag TEXT NOT NULL, updated_ms INTEGER NOT NULL,"
                + "source TEXT NOT NULL DEFAULT 'local', deleted INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE IF NOT EXISTS dedup_ids(id TEXT PRIMARY KEY, seen_ms INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS audio_sink_state("
                + "doc_uri TEXT NOT NULL, sink_id TEXT NOT NULL, state INTEGER NOT NULL DEFAULT 0,"
                + "remote_id TEXT, session_uri TEXT, attempts INTEGER NOT NULL DEFAULT 0,"
                + "next_try_ms INTEGER NOT NULL DEFAULT 0, done_ms INTEGER NOT NULL DEFAULT 0,"
                + "PRIMARY KEY(doc_uri, sink_id))");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            db.beginTransaction();
            try {
                Set<String> cols = tableColumns(db, "tag_overrides");
                if (!cols.contains("source")) {
                    db.execSQL("ALTER TABLE tag_overrides ADD COLUMN source TEXT NOT NULL DEFAULT 'local'");
                }
                if (!cols.contains("deleted")) {
                    db.execSQL("ALTER TABLE tag_overrides ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0");
                }
                db.execSQL("CREATE TABLE IF NOT EXISTS dedup_ids(id TEXT PRIMARY KEY, seen_ms INTEGER NOT NULL)");
                normalizeTagOverridesInPlace(db);
                db.setTransactionSuccessful();
                overridesLoaded = false;
            } finally {
                db.endTransaction();
            }
        }
        if (oldVersion < 3) {
            db.execSQL("CREATE TABLE IF NOT EXISTS audio_sink_state("
                    + "doc_uri TEXT NOT NULL, sink_id TEXT NOT NULL, state INTEGER NOT NULL DEFAULT 0,"
                    + "remote_id TEXT, session_uri TEXT, attempts INTEGER NOT NULL DEFAULT 0,"
                    + "next_try_ms INTEGER NOT NULL DEFAULT 0, done_ms INTEGER NOT NULL DEFAULT 0,"
                    + "PRIMARY KEY(doc_uri, sink_id))");
        }
    }

    private static Set<String> tableColumns(SQLiteDatabase db, String table) {
        Set<String> cols = new HashSet<String>();
        try (Cursor c = db.rawQuery("PRAGMA table_info(" + table + ")", null)) {
            while (c.moveToNext()) {
                cols.add(c.getString(1));
            }
        }
        return cols;
    }

    private static void normalizeTagOverridesInPlace(SQLiteDatabase db) {
        Map<String, OverrideEntry> merged = new LinkedHashMap<String, OverrideEntry>();
        boolean changed = false;
        try (Cursor c = db.rawQuery("SELECT group_key, tag, updated_ms, source, deleted FROM tag_overrides", null)) {
            while (c.moveToNext()) {
                String rawKey = c.getString(0);
                String tag = c.getString(1);
                long updatedMs = c.getLong(2);
                String src = SOURCE_REMOTE.equals(c.getString(3)) ? SOURCE_REMOTE : SOURCE_LOCAL;
                int deleted = c.getInt(4);
                String normKey = normalizeStoredGroupKey(rawKey);
                if (!normKey.equals(rawKey)) {
                    changed = true;
                }
                OverrideEntry prev = merged.get(normKey);
                if (prev == null) {
                    merged.put(normKey, new OverrideEntry(normKey, tag, updatedMs, src, deleted));
                } else {
                    changed = true;
                    if (updatedMs > prev.updatedMs
                            || (updatedMs == prev.updatedMs && SOURCE_LOCAL.equals(src) && !SOURCE_LOCAL.equals(prev.source))) {
                        merged.put(normKey, new OverrideEntry(normKey, tag, updatedMs, src, deleted));
                    }
                }
            }
        }
        if (!changed) {
            return;
        }
        db.delete("tag_overrides", null, null);
        for (OverrideEntry st : merged.values()) {
            ContentValues cv = new ContentValues();
            cv.put("group_key", st.groupKey);
            cv.put("tag", st.tag);
            cv.put("updated_ms", st.updatedMs);
            cv.put("source", st.source);
            cv.put("deleted", st.deleted);
            db.insertWithOnConflict("tag_overrides", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        }
    }

    private static String[] splitGroupKey(String key) {
        if (key == null) {
            return new String[]{"", "", ""};
        }
        int first = key.indexOf('|');
        if (first < 0) {
            return new String[]{key, "", ""};
        }
        int second = key.indexOf('|', first + 1);
        if (second < 0) {
            return new String[]{key.substring(0, first), key.substring(first + 1), ""};
        }
        return new String[]{key.substring(0, first), key.substring(first + 1, second), key.substring(second + 1)};
    }

    static String normalizeStoredGroupKey(String rawKey) {
        String[] p = splitGroupKey(rawKey);
        return EventRules.normalizedGroupKey(p[0], p[1], p[2]);
    }

    static String extractPackagePart(String groupKey) {
        return splitGroupKey(groupKey)[0];
    }

    private void ensureOverridesLoaded() {
        if (overridesLoaded) {
            return;
        }
        synchronized (writeLock) {
            if (!overridesLoaded) {
                reloadOverridesLocked(getReadableDatabase());
            }
        }
    }

    private void reloadOverridesLocked(SQLiteDatabase db) {
        Map<String, String> remote = new LinkedHashMap<String, String>();
        Map<String, String> local = new LinkedHashMap<String, String>();
        try (Cursor c = db.rawQuery("SELECT group_key, tag, source FROM tag_overrides WHERE deleted = 0", null)) {
            while (c.moveToNext()) {
                String gk = c.getString(0);
                String tag = c.getString(1);
                if (gk == null || tag == null || tag.trim().isEmpty()) {
                    continue;
                }
                if (SOURCE_REMOTE.equals(c.getString(2))) {
                    remote.put(gk, tag.trim());
                } else {
                    local.put(gk, tag.trim());
                }
            }
        }
        // Load remote first, then local on top so local ALWAYS wins.
        tagOverrides.clear();
        tagOverrides.putAll(remote);
        tagOverrides.putAll(local);
        overridesLoaded = true;
    }

    public Map<String, String> tagOverrides() {
        ensureOverridesLoaded();
        return Collections.unmodifiableMap(tagOverrides);
    }

    public List<TagOverrideRow> listTagOverrides() {
        synchronized (writeLock) {
            List<TagOverrideRow> rows = new ArrayList<TagOverrideRow>();
            try (Cursor c = getReadableDatabase().rawQuery(
                    "SELECT group_key, tag, source, updated_ms FROM tag_overrides "
                            + "WHERE deleted = 0 ORDER BY source ASC, updated_ms DESC", null)) {
                while (c.moveToNext()) {
                    rows.add(new TagOverrideRow(c.getString(0), c.getString(1),
                            SOURCE_REMOTE.equals(c.getString(2)) ? SOURCE_REMOTE : SOURCE_LOCAL,
                            c.getLong(3)));
                }
            }
            return rows;
        }
    }

    public boolean deleteTagOverride(String groupKey) {
        if (groupKey == null || groupKey.isEmpty()) {
            return false;
        }
        String normKey = normalizeStoredGroupKey(groupKey);
        synchronized (writeLock) {
            SQLiteDatabase db = getWritableDatabase();
            int deleted = 0;
            boolean committed = false;
            db.beginTransaction();
            try {
                deleted = db.delete("tag_overrides", "group_key = ? AND source = ?",
                        new String[]{normKey, SOURCE_LOCAL});
                db.setTransactionSuccessful();
                committed = true;
            } finally {
                db.endTransaction();
            }
            if (committed) {
                reloadOverridesLocked(db);
            }
            return deleted > 0;
        }
    }

    public void restoreTagOverride(String groupKey, String tag, String source, long updatedMs) {
        if (groupKey == null || groupKey.isEmpty() || tag == null || tag.trim().isEmpty()) {
            return;
        }
        String normKey = normalizeStoredGroupKey(groupKey);
        String safeSource = SOURCE_REMOTE.equals(source) ? SOURCE_REMOTE : SOURCE_LOCAL;
        long safeTs = updatedMs > 0L ? updatedMs : System.currentTimeMillis();
        synchronized (writeLock) {
            SQLiteDatabase db = getWritableDatabase();
            boolean committed = false;
            db.beginTransaction();
            try {
                ContentValues cv = new ContentValues();
                cv.put("group_key", normKey);
                cv.put("tag", tag.trim());
                cv.put("updated_ms", safeTs);
                cv.put("source", safeSource);
                cv.put("deleted", 0);
                db.insertWithOnConflict("tag_overrides", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
                db.setTransactionSuccessful();
                committed = true;
            } finally {
                db.endTransaction();
            }
            if (committed) {
                reloadOverridesLocked(db);
            }
        }
    }

    public void replaceRemoteOverrides(Map<String, String> remoteEntries, long nowMs) {
        long safeTs = nowMs > 0L ? nowMs : System.currentTimeMillis();
        synchronized (writeLock) {
            SQLiteDatabase db = getWritableDatabase();
            boolean committed = false;
            db.beginTransaction();
            try {
                db.delete("tag_overrides", "source = ?", new String[]{SOURCE_REMOTE});
                if (remoteEntries != null) {
                    for (Map.Entry<String, String> e : remoteEntries.entrySet()) {
                        String rawKey = e.getKey();
                        String rawTag = e.getValue();
                        if (rawKey == null || rawKey.isEmpty() || rawTag == null || rawTag.trim().isEmpty()) {
                            continue;
                        }
                        String normKey = normalizeStoredGroupKey(rawKey);
                        String cleanTag = rawTag.trim();
                        if ("ignore".equals(cleanTag)
                                && EventRules.isProtectedIgnorePackage(extractPackagePart(normKey))) {
                            continue;
                        }
                        ContentValues cv = new ContentValues();
                        cv.put("group_key", normKey);
                        cv.put("tag", cleanTag);
                        cv.put("updated_ms", safeTs);
                        cv.put("source", SOURCE_REMOTE);
                        cv.put("deleted", 0);
                        // CONFLICT_IGNORE preserves any existing source='local' override on the same key.
                        db.insertWithOnConflict("tag_overrides", null, cv, SQLiteDatabase.CONFLICT_IGNORE);
                    }
                }
                db.setTransactionSuccessful();
                committed = true;
            } finally {
                db.endTransaction();
            }
            if (committed) {
                reloadOverridesLocked(db);
            }
        }
    }

    public boolean enqueueBuiltEvent(
            Context c, long tsMs, String kind, String pkg, String app, String channelId,
            String category, String conversationKey, String sender, String title, String body,
            String tag, String canonicalIdentity, Map<String, Object> extraFields) {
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
        Map<String, Object> driveInner = buildEventMap(
                tsMs, isoTime, safeKind, safePkg, safeApp, safeChan, safeCat,
                maskDrive ? Masker.maskText(safeConv) : safeConv,
                maskDrive ? Masker.maskText(safeSender) : safeSender,
                maskDrive ? Masker.maskText(safeTitle) : safeTitle,
                maskDrive ? Masker.maskBodyWithContext(safeTag, safeTitle, safeBody) : safeBody,
                safeTag, maskDrive, extraFields);

        String driveLine;
        if (encryptText) {
            driveLine = Crypto.encryptLine(keySet, id, tsMs, MiniJson.oneLine(MiniJson.stringify(driveInner)));
        } else {
            Map<String, Object> plain = new LinkedHashMap<String, Object>();
            plain.put("v", Integer.valueOf(1));
            plain.put("id", id);
            plain.put("encrypted", Boolean.FALSE);
            plain.putAll(driveInner);
            driveLine = MiniJson.oneLine(MiniJson.stringify(plain));
        }

        String payloadJson = "";
        if (Config.webhookEnabled(c)) {
            Map<String, Object> wh = buildEventMap(
                    tsMs, isoTime, safeKind, safePkg, safeApp, safeChan, safeCat,
                    Masker.maskText(safeConv), Masker.maskText(safeSender), Masker.maskText(safeTitle),
                    Masker.maskBodyWithContext(safeTag, safeTitle, safeBody), safeTag, true, extraFields);
            String whPlain = MiniJson.oneLine(MiniJson.stringify(wh));
            payloadJson = encryptText ? Crypto.encryptLine(keySet, id, tsMs, whPlain) : whPlain;
        }
        return enqueueEvent(id, dayKey, tsMs, safeKind, safePkg, safeTag, payloadJson, driveLine);
    }

    private static Map<String, Object> buildEventMap(
            long tsMs, String isoTime, String kind, String pkg, String app, String channelId,
            String category, String conversationKey, String sender, String title, String body,
            String tag, boolean masked, Map<String, Object> extraFields) {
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

    public boolean enqueueEvent(String id, String dayKey, long tsMs, String kind,
            String pkg, String tag, String payloadJson, String driveLine) {
        if (id == null || id.isEmpty() || recentIds.containsKey(id)) return false;
        synchronized (writeLock) {
            if (recentIds.containsKey(id)) return false;
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            try {
                boolean alreadySeen;
                try (Cursor dc = db.rawQuery("SELECT 1 FROM dedup_ids WHERE id = ? LIMIT 1", new String[]{id})) {
                    alreadySeen = dc.moveToFirst();
                }
                if (alreadySeen) { recentIds.put(id, Boolean.TRUE); db.setTransactionSuccessful(); return false; }
                ContentValues cv = new ContentValues();
                cv.put("id", id); cv.put("day_key", dayKey); cv.put("ts_ms", tsMs);
                cv.put("kind", kind); cv.put("pkg", pkg == null ? "" : pkg);
                cv.put("tag", tag == null ? "unclassified" : tag);
                cv.put("payload_json", payloadJson == null ? "" : payloadJson);
                cv.put("drive_line", driveLine);
                long rowId = db.insertWithOnConflict("events", null, cv, SQLiteDatabase.CONFLICT_IGNORE);
                ContentValues dv = new ContentValues();
                dv.put("id", id); dv.put("seen_ms", tsMs);
                db.insertWithOnConflict("dedup_ids", null, dv, SQLiteDatabase.CONFLICT_IGNORE);
                db.setTransactionSuccessful(); recentIds.put(id, Boolean.TRUE);
                return rowId != -1L;
            } finally { db.endTransaction(); }
        }
    }

    public long getSinkCursor(String sinkId) {
        synchronized (writeLock) {
            try (Cursor c = getReadableDatabase().rawQuery(
                    "SELECT last_seq FROM sink_cursors WHERE sink_id = ?", new String[]{sinkId})) {
                return c.moveToFirst() ? c.getLong(0) : 0L;
            }
        }
    }

    public List<EventRow> readBatchForSink(String sinkId, int limit) {
        int effectiveLimit = Math.max(1, limit);
        synchronized (writeLock) {
            long lastSeq = getSinkCursor(sinkId);
            List<EventRow> rows = new ArrayList<EventRow>();
            try (Cursor c = getReadableDatabase().rawQuery(
                    "SELECT seq, id, day_key, ts_ms, kind, pkg, tag, payload_json, drive_line "
                            + "FROM events WHERE seq > ? ORDER BY seq ASC LIMIT ?",
                    new String[]{String.valueOf(lastSeq), String.valueOf(effectiveLimit)})) {
                while (c.moveToNext()) {
                    rows.add(new EventRow(c.getLong(0), c.getString(1), c.getString(2), c.getLong(3),
                            c.getString(4), c.getString(5), c.getString(6), c.getString(7), c.getString(8)));
                }
            }
            return rows;
        }
    }

    public void advanceSinkCursor(String sinkId, long lastSeq) {
        if (sinkId == null || sinkId.isEmpty()) return;
        synchronized (writeLock) {
            long next = Math.max(getSinkCursor(sinkId), lastSeq);
            ContentValues cv = new ContentValues();
            cv.put("sink_id", sinkId); cv.put("last_seq", next); cv.put("updated_ms", System.currentTimeMillis());
            getWritableDatabase().insertWithOnConflict("sink_cursors", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        }
    }

    public void initWebhookCursorToHead() {
        synchronized (writeLock) {
            SQLiteDatabase db = getWritableDatabase();
            long maxSeq = 0L;
            try (Cursor c = db.rawQuery("SELECT COALESCE(MAX(seq), 0) FROM events", null)) { if (c.moveToFirst()) maxSeq = c.getLong(0); }
            ContentValues cv = new ContentValues();
            cv.put("sink_id", SINK_WEBHOOK); cv.put("last_seq", maxSeq); cv.put("updated_ms", System.currentTimeMillis());
            db.insertWithOnConflict("sink_cursors", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        }
    }

    public DayFileRow dayFile(String dayKey) {
        if (dayKey == null) return null;
        synchronized (writeLock) {
            try (Cursor c = getReadableDatabase().rawQuery("SELECT day_key, file_id, created, synced_seq FROM day_files WHERE day_key = ?", new String[]{dayKey})) {
                return c.moveToFirst() ? new DayFileRow(c.getString(0), c.getString(1), c.getInt(2), readDayCacheFile(dayKey), c.getLong(3)) : null;
            }
        }
    }

    private static ContentValues dayFileValues(String dayKey, String fileId, int created, long syncedSeq) {
        ContentValues cv = new ContentValues();
        cv.put("day_key", dayKey);
        cv.put("file_id", fileId == null ? "" : fileId);
        cv.put("created", created);
        cv.put("cached_jsonl", "");
        cv.put("synced_seq", syncedSeq);
        return cv;
    }

    public void upsertDayFile(String dayKey, String fileId, int created, String cachedJsonl, long syncedSeq)
            throws IOException {
        synchronized (writeLock) {
            writeDayCacheFile(dayKey, cachedJsonl == null ? "" : cachedJsonl);
            getWritableDatabase().insertWithOnConflict(
                    "day_files", null, dayFileValues(dayKey, fileId, created, syncedSeq),
                    SQLiteDatabase.CONFLICT_REPLACE);
        }
    }

    void updateDayFileSeq(String dayKey, String fileId, int created, long syncedSeq) {
        synchronized (writeLock) {
            getWritableDatabase().insertWithOnConflict(
                    "day_files", null, dayFileValues(dayKey, fileId, created, syncedSeq),
                    SQLiteDatabase.CONFLICT_REPLACE);
        }
    }

    public void resetDayFiles() {
        synchronized (writeLock) {
            getWritableDatabase().delete("day_files", null, null);
            deleteDayCacheFiles(null);
        }
    }

    public void clearDriveAccountState() {
        List<String> orphanStaging = new ArrayList<String>();
        synchronized (writeLock) {
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            try {
                try (Cursor c = db.rawQuery(
                        "SELECT staging_path FROM audio_uploads WHERE state = ? AND staging_path IS NOT NULL",
                        new String[]{String.valueOf(AUDIO_STATE_PENDING)})) {
                    while (c.moveToNext()) {
                        String p = c.getString(0);
                        if (p != null && !p.isEmpty()) {
                            orphanStaging.add(p);
                        }
                    }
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
                // Best-effort cleanup.
            }
        }
    }

    public void resetFailedAudioUploads() {
        synchronized (writeLock) {
            ContentValues cv = new ContentValues();
            cv.put("state", AUDIO_STATE_PENDING); cv.put("attempts", 0); cv.put("next_try_ms", 0L);
            getWritableDatabase().update("audio_uploads", cv, "state = ?", new String[]{String.valueOf(AUDIO_STATE_FAILED)});
        }
    }

    public int rekeyLocalEncryptedState(List<Crypto.KeySet> readKeys, Crypto.KeySet newKey)
            throws java.security.GeneralSecurityException {
        int rekeyed = 0;
        List<String> orphanStaging = new ArrayList<String>();
        synchronized (writeLock) {
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            try {
                try (Cursor c = db.rawQuery("SELECT seq, payload_json, drive_line FROM events", null)) {
                    while (c.moveToNext()) {
                        long seq = c.getLong(0);
                        String pJson = c.getString(1);
                        String dLine = c.getString(2);
                        String newP = pJson, newD = dLine;
                        boolean changed = false;
                        if (ArchiveRekeyCore.isEncryptedLine(dLine)) {
                            newD = ArchiveRekeyCore.rekeyJsonlString(dLine, readKeys, newKey).content.trim();
                            changed = true;
                        }
                        if (ArchiveRekeyCore.isEncryptedLine(pJson)) {
                            newP = ArchiveRekeyCore.rekeyJsonlString(pJson, readKeys, newKey).content.trim();
                            changed = true;
                        }
                        if (changed) {
                            ContentValues cv = new ContentValues();
                            cv.put("payload_json", newP); cv.put("drive_line", newD);
                            db.update("events", cv, "seq = ?", new String[]{String.valueOf(seq)});
                            rekeyed++;
                        }
                    }
                }
                try (Cursor ac = db.rawQuery("SELECT staging_path FROM audio_uploads WHERE staging_path IS NOT NULL", null)) {
                    while (ac.moveToNext()) { String p = ac.getString(0); if (p != null && !p.isEmpty()) orphanStaging.add(p); }
                }
                db.delete("day_files", null, null);
                ContentValues av = new ContentValues();
                av.putNull("staging_path"); av.putNull("session_uri"); av.put("enc_size", 0L);
                db.update("audio_uploads", av, "state = ?", new String[]{String.valueOf(AUDIO_STATE_PENDING)});
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
            deleteDayCacheFiles(null);
        }
        for (String p : orphanStaging) { try { File f = new File(p); if (f.exists()) f.delete(); } catch (Exception ignored) {} }
        return rekeyed;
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
             ByteArrayOutputStream out = new ByteArrayOutputStream(
                     (int) Math.min(Math.max(file.length(), 0L), 65536L))) {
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

    private void writeDayCacheFile(String dayKey, String content) throws IOException {
        if (!isValidDayKey(dayKey)) {
            throw new IOException("Invalid dayKey: " + dayKey);
        }
        if (!dayCacheDir.exists() && !dayCacheDir.mkdirs()) {
            throw new IOException("Failed to create day_cache directory");
        }
        File tmp = new File(dayCacheDir, dayKey + ".jsonl.tmp");
        File target = new File(dayCacheDir, dayKey + ".jsonl");
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp, false)) {
                fos.write(content.getBytes(StandardCharsets.UTF_8));
                fos.getFD().sync();
            }
            if (!tmp.renameTo(target)) {
                if (target.exists()) {
                    target.delete();
                }
                if (!tmp.renameTo(target)) {
                    throw new IOException("Failed to rename day cache file: " + target.getName());
                }
            }
        } catch (IOException e) {
            if (tmp.exists()) {
                tmp.delete();
            }
            if (target.exists()) {
                target.delete();
            }
            throw e;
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
                    if (db.insertWithOnConflict("audio_uploads", null, cv, SQLiteDatabase.CONFLICT_IGNORE) != -1L) {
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
            try (Cursor c = getReadableDatabase().rawQuery(
                    "SELECT doc_uri, rel_path, size, mtime_ms, month, state, file_id, session_uri, "
                            + "staging_path, enc_size, attempts, next_try_ms, done_ms "
                            + "FROM audio_uploads WHERE state = ? AND next_try_ms <= ? ORDER BY mtime_ms ASC LIMIT 1",
                    new String[]{String.valueOf(AUDIO_STATE_PENDING), String.valueOf(nowMs)})) {
                if (!c.moveToFirst()) {
                    return null;
                }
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
        }
    }

    public void updateAudioUpload(AudioUploadRow row) {
        if (row == null || row.docUri == null) {
            return;
        }
        synchronized (writeLock) {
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
            getWritableDatabase().update("audio_uploads", cv, "doc_uri = ?", new String[]{row.docUri});
        }
    }

    public long nextPendingAudioTimeMs() {
        synchronized (writeLock) {
            try (Cursor c = getReadableDatabase().rawQuery(
                    "SELECT MIN(next_try_ms) FROM audio_uploads WHERE state = ?",
                    new String[]{String.valueOf(AUDIO_STATE_PENDING)})) {
                return (c.moveToFirst() && !c.isNull(0)) ? c.getLong(0) : -1L;
            }
        }
    }

    public AudioUploadRow nextAudioForSink(String sinkId, long nowMs) {
        synchronized (writeLock) {
            String sql = "SELECT a.doc_uri, a.rel_path, a.size, a.mtime_ms, a.month, "
                    + "COALESCE(s.state, 0), s.remote_id, s.session_uri, COALESCE(s.attempts, 0), "
                    + "COALESCE(s.next_try_ms, 0), COALESCE(s.done_ms, 0) "
                    + "FROM audio_uploads a LEFT JOIN audio_sink_state s "
                    + "ON a.doc_uri = s.doc_uri AND s.sink_id = ? "
                    + "WHERE COALESCE(s.state, 0) = 0 AND COALESCE(s.next_try_ms, 0) <= ? "
                    + "ORDER BY a.mtime_ms ASC LIMIT 1";
            try (Cursor c = getReadableDatabase().rawQuery(sql, new String[]{sinkId, String.valueOf(nowMs)})) {
                if (!c.moveToFirst()) return null;
                AudioUploadRow r = new AudioUploadRow();
                r.docUri = c.getString(0); r.relPath = c.getString(1); r.size = c.getLong(2);
                r.mtimeMs = c.getLong(3); r.month = c.getString(4); r.state = c.getInt(5);
                r.fileId = c.getString(6); r.sessionUri = c.getString(7); r.attempts = c.getInt(8);
                r.nextTryMs = c.getLong(9); r.doneMs = c.getLong(10);
                return r;
            }
        }
    }

    public void updateAudioSinkState(String sinkId, AudioUploadRow r) {
        if (r == null || r.docUri == null || sinkId == null) return;
        synchronized (writeLock) {
            ContentValues cv = new ContentValues();
            cv.put("doc_uri", r.docUri); cv.put("sink_id", sinkId); cv.put("state", r.state);
            cv.put("remote_id", r.fileId); cv.put("session_uri", r.sessionUri);
            cv.put("attempts", r.attempts); cv.put("next_try_ms", r.nextTryMs); cv.put("done_ms", r.doneMs);
            getWritableDatabase().insertWithOnConflict("audio_sink_state", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
        }
    }

    public int pendingAudioCountForSink(String sinkId) {
        synchronized (writeLock) {
            return queryInt("SELECT COUNT(*) FROM audio_uploads a LEFT JOIN audio_sink_state s "
                    + "ON a.doc_uri = s.doc_uri AND s.sink_id = ? WHERE COALESCE(s.state, 0) = 0",
                    new String[]{sinkId});
        }
    }

    public void upsertUnclassifiedGroup(
            String groupKey, String pkg, String app, String channelId,
            String sender, String sampleTitle, String sampleBody, long seenMs) {
        if (groupKey == null || groupKey.isEmpty()) {
            return;
        }
        String normKey = normalizeStoredGroupKey(groupKey);
        long cutoff = seenMs - EventRules.UNCLASSIFIED_TTL_MS;
        boolean mask = Config.maskSensitive(appContext);
        String safePkg = EventRules.sanitizeKeyPart(EventRules.safe(pkg));
        String safeApp = EventRules.clip(EventRules.safe(app), EventRules.MAX_FIELD_CHARS);
        String safeChan = EventRules.clip(EventRules.sanitizeKeyPart(EventRules.safe(channelId)), EventRules.MAX_FIELD_CHARS);
        String rawSender = EventRules.safe(sender);
        String rawTitle = EventRules.safe(sampleTitle);
        String rawBody = EventRules.safe(sampleBody);
        String safeSender = EventRules.clip(mask ? Masker.maskText(rawSender) : rawSender, EventRules.MAX_FIELD_CHARS);
        String safeTitle = EventRules.clip(mask ? Masker.maskText(rawTitle) : rawTitle, EventRules.MAX_FIELD_CHARS);
        String safeBody = EventRules.clip(
                mask ? Masker.maskBodyWithContext("unclassified", rawTitle, rawBody) : rawBody, 300);
        synchronized (writeLock) {
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            try {
                try (SQLiteStatement upd = db.compileStatement(
                        "UPDATE unclassified_groups SET app = ?, sender = ?, sample_title = ?, sample_body = ?, "
                                + "count = count + 1, last_seen_ms = ? WHERE group_key = ?")) {
                    upd.bindString(1, safeApp);
                    upd.bindString(2, safeSender);
                    upd.bindString(3, safeTitle);
                    upd.bindString(4, safeBody);
                    upd.bindLong(5, seenMs);
                    upd.bindString(6, normKey);
                    if (upd.executeUpdateDelete() == 0) {
                        ContentValues cv = new ContentValues();
                        cv.put("group_key", normKey);
                        cv.put("pkg", safePkg);
                        cv.put("app", safeApp);
                        cv.put("channel_id", safeChan);
                        cv.put("sender", safeSender);
                        cv.put("sample_title", safeTitle);
                        cv.put("sample_body", safeBody);
                        cv.put("count", 1);
                        cv.put("last_seen_ms", seenMs);
                        db.insertWithOnConflict("unclassified_groups", null, cv, SQLiteDatabase.CONFLICT_IGNORE);
                    }
                }
                db.delete("unclassified_groups", "last_seen_ms < ?", new String[]{String.valueOf(cutoff)});
                db.execSQL("DELETE FROM unclassified_groups WHERE group_key NOT IN ("
                        + "SELECT group_key FROM unclassified_groups ORDER BY last_seen_ms DESC LIMIT ?)",
                        new Object[]{Integer.valueOf(EventRules.UNCLASSIFIED_MAX_GROUPS)});
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
    }

    private boolean isStructurallyUnclassified(
            String groupKey, String pkg, String app, String channelId,
            String sender, String sampleTitle, String sampleBody) {
        String[] parts = splitGroupKey(groupKey);
        String effPkg = (pkg == null || pkg.isEmpty()) ? parts[0] : pkg;
        String effChan = (channelId == null || channelId.isEmpty()) ? parts[1] : channelId;
        String effSender = parts[2].isEmpty() ? EventRules.safe(sender) : parts[2];
        return "unclassified".equals(ClassifierAudit.resolveStoredGroupTag(
                appContext, effPkg, app, effChan, effSender, sampleTitle, sampleBody, tagOverrides));
    }

    public List<UnclassifiedGroupRow> listUnclassifiedGroups() {
        ensureOverridesLoaded();
        long cutoff = System.currentTimeMillis() - EventRules.UNCLASSIFIED_TTL_MS;
        synchronized (writeLock) {
            SQLiteDatabase rdb = getReadableDatabase();
            boolean hasExpired;
            try (Cursor exp = rdb.rawQuery("SELECT 1 FROM unclassified_groups WHERE last_seen_ms < ? LIMIT 1",
                    new String[]{String.valueOf(cutoff)})) {
                hasExpired = exp.moveToFirst();
            }
            if (hasExpired) {
                getWritableDatabase().delete("unclassified_groups", "last_seen_ms < ?",
                        new String[]{String.valueOf(cutoff)});
            }
            List<UnclassifiedGroupRow> list = new ArrayList<UnclassifiedGroupRow>();
            List<String> staleKeys = new ArrayList<String>();
            try (Cursor c = rdb.rawQuery(
                    "SELECT group_key, pkg, app, channel_id, sender, sample_title, sample_body, count, last_seen_ms "
                            + "FROM unclassified_groups ORDER BY last_seen_ms DESC LIMIT ?",
                    new String[]{String.valueOf(EventRules.UNCLASSIFIED_MAX_GROUPS)})) {
                while (c.moveToNext()) {
                    UnclassifiedGroupRow row = new UnclassifiedGroupRow(
                            c.getString(0), c.getString(1), c.getString(2), c.getString(3),
                            c.getString(4), c.getString(5), c.getString(6), c.getInt(7), c.getLong(8));
                    if (!isStructurallyUnclassified(row.groupKey, row.pkg, row.app, row.channelId,
                            row.sender, row.sampleTitle, row.sampleBody)) {
                        staleKeys.add(row.groupKey);
                    } else {
                        list.add(row);
                    }
                }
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
            Context c, String groupKey, String tag, String pkg, String app,
            String channelId, String sender, String sampleTitle, String sampleBody, boolean isWildcard) {
        if (groupKey == null || groupKey.isEmpty() || tag == null || tag.trim().isEmpty()) {
            return;
        }
        ensureOverridesLoaded();
        String normKey = normalizeStoredGroupKey(groupKey);
        String cleanTag = tag.trim();
        long now = System.currentTimeMillis();

        synchronized (writeLock) {
            SQLiteDatabase db = getWritableDatabase();
            boolean committed = false;
            db.beginTransaction();
            try {
                ContentValues cv = new ContentValues();
                cv.put("group_key", normKey);
                cv.put("tag", cleanTag);
                cv.put("updated_ms", now);
                cv.put("source", SOURCE_LOCAL);
                cv.put("deleted", 0);
                db.insertWithOnConflict("tag_overrides", null, cv, SQLiteDatabase.CONFLICT_REPLACE);
                if (isWildcard) {
                    db.delete("unclassified_groups", "pkg = ? AND channel_id = ?",
                            new String[]{EventRules.sanitizeKeyPart(EventRules.safe(pkg)),
                                    EventRules.sanitizeKeyPart(EventRules.safe(channelId))});
                } else {
                    db.delete("unclassified_groups", "group_key = ?", new String[]{normKey});
                }
                db.setTransactionSuccessful();
                committed = true;
            } finally {
                db.endTransaction();
            }
            if (committed) {
                tagOverrides.put(normKey, cleanTag);
            }
        }

        boolean mask = Config.maskSensitive(c);
        boolean isPkgWildcard = normKey.endsWith("|*|*");
        String rawSender = isWildcard ? "*" : EventRules.safe(sender);
        String fbSender = isWildcard ? "*" : (mask ? Masker.maskText(rawSender) : rawSender);
        String fbGroupKey = mask
                ? (isPkgWildcard ? EventRules.pkgWildcardKey(pkg)
                        : EventRules.normalizedGroupKey(pkg, channelId, fbSender))
                : normKey;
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

        enqueueBuiltEvent(c, now, "tag_feedback", pkg, app, channelId, "", "", fbSender, fbTitle, fbBody,
                cleanTag, EventRules.canonicalIdentityTagFeedback(pkg, channelId, rawSender, now, cleanTag), extra);
    }

    public void purge(String currentDayKey, List<String> activeSinkIds) {
        if (currentDayKey == null || currentDayKey.isEmpty()
                || activeSinkIds == null || activeSinkIds.isEmpty()) {
            return;
        }
        long dedupCutoff = System.currentTimeMillis() - DEDUP_RETENTION_MS;
        synchronized (writeLock) {
            long minSeq = Long.MAX_VALUE;
            for (String sinkId : activeSinkIds) {
                minSeq = Math.min(minSeq, getSinkCursor(sinkId));
            }
            if (minSeq == Long.MAX_VALUE) {
                return;
            }
            SQLiteDatabase db = getWritableDatabase();
            Set<String> keepDayKeys = new HashSet<String>();
            db.beginTransaction();
            try {
                db.delete("events", "seq <= ? AND day_key <> ?", new String[]{String.valueOf(minSeq), currentDayKey});
                db.delete("dedup_ids", "seen_ms < ?", new String[]{String.valueOf(dedupCutoff)});
                db.delete("day_files",
                        "day_key <> ? AND day_key NOT IN (SELECT DISTINCT day_key FROM events)",
                        new String[]{currentDayKey});
                try (Cursor c = db.rawQuery("SELECT day_key FROM day_files", null)) {
                    while (c.moveToNext()) {
                        String dk = c.getString(0);
                        if (isValidDayKey(dk)) {
                            keepDayKeys.add(dk);
                        }
                    }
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

    private int queryInt(String sql, String[] args) {
        try (Cursor c = getReadableDatabase().rawQuery(sql, args)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    public int pendingEventsCount(String sinkId) {
        synchronized (writeLock) {
            return queryInt("SELECT COUNT(*) FROM events WHERE seq > ?",
                    new String[]{String.valueOf(getSinkCursor(sinkId))});
        }
    }

    public int pendingAudioCount() {
        synchronized (writeLock) {
            return queryInt("SELECT COUNT(*) FROM audio_uploads WHERE state = ?",
                    new String[]{String.valueOf(AUDIO_STATE_PENDING)});
        }
    }

    public int failedAudioCount() {
        synchronized (writeLock) {
            return queryInt("SELECT COUNT(*) FROM audio_uploads WHERE state = ?",
                    new String[]{String.valueOf(AUDIO_STATE_FAILED)});
        }
    }

    public int unclassifiedCount() {
        ensureOverridesLoaded();
        long cutoff = System.currentTimeMillis() - EventRules.UNCLASSIFIED_TTL_MS;
        synchronized (writeLock) {
            int count = 0;
            try (Cursor c = getReadableDatabase().rawQuery(
                    "SELECT group_key, pkg, app, channel_id, sender, sample_title, sample_body FROM unclassified_groups "
                            + "WHERE last_seen_ms >= ? ORDER BY last_seen_ms DESC LIMIT ?",
                    new String[]{String.valueOf(cutoff), String.valueOf(EventRules.UNCLASSIFIED_MAX_GROUPS)})) {
                while (c.moveToNext()) {
                    if (isStructurallyUnclassified(c.getString(0), c.getString(1), c.getString(2),
                            c.getString(3), c.getString(4), c.getString(5), c.getString(6))) {
                        count++;
                    }
                }
            }
            return count;
        }
    }

    public Set<String> seenPackages() {
        Set<String> pkgs = new LinkedHashSet<String>();
        synchronized (writeLock) {
            try (Cursor c = getReadableDatabase().rawQuery(
                    "SELECT DISTINCT pkg FROM events WHERE pkg <> '' ORDER BY pkg ASC", null)) {
                while (c.moveToNext()) {
                    pkgs.add(c.getString(0));
                }
            }
        }
        return pkgs;
    }
}
