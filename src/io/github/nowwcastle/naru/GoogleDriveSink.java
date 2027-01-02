package io.github.nowwcastle.naru;

import android.content.Context;
import android.net.Uri;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.AEADBadTagException;

public final class GoogleDriveSink implements StorageSink {

    public static final int KIT_VERSION = 6;
    private static final long FOLDER_CACHE_TTL_MS = 6L * 3600_000L;
    private static final long OVERRIDES_PULL_TTL_MS = 6L * 3600_000L;
    private static final int MAX_FOLDER_CACHE_ENTRIES = 256;
    private static final int MAX_DAY_ID_CACHE_ENTRIES = 16;

    static final class CacheIoException extends IOException {
        CacheIoException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private static final class FolderEntry {
        final String id;
        final long expiresAtMs;

        FolderEntry(String id, long expiresAtMs) {
            this.id = id;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private final ConcurrentHashMap<String, FolderEntry> folderCache =
            new ConcurrentHashMap<String, FolderEntry>();
    private final ConcurrentHashMap<String, Set<String>> dayIdCache =
            new ConcurrentHashMap<String, Set<String>>();
    private final Object clientLock = new Object();
    private final Object kitLock = new Object();

    private DriveClient cachedClient;
    private String cachedTokenKey = "";

    @Override
    public String id() {
        return OutboxStore.SINK_GDRIVE;
    }

    @Override
    public boolean isEnabled(Context c) {
        return Config.driveActive(c);
    }

    @Override
    public boolean supportsAudio() {
        return true;
    }

    private DriveClient getClient(Context c) {
        String rt = Config.driveRefreshToken(c);
        String cid = Config.effectiveClientId(c);
        String cs = Config.effectiveClientSecret(c);
        String key = cid + "\n" + cs + "\n" + rt;
        synchronized (clientLock) {
            if (cachedClient == null || !cachedTokenKey.equals(key)) {
                cachedClient = new DriveClient(rt, cid, cs);
                cachedTokenKey = key;
            }
            return cachedClient;
        }
    }

    void resetMemoryCaches() {
        folderCache.clear();
        dayIdCache.clear();
        synchronized (clientLock) {
            cachedClient = null;
            cachedTokenKey = "";
        }
    }

    private void clearCaches(Context c) {
        folderCache.clear();
        dayIdCache.clear();
        Config.setDriveRootFolderId(c, "");
        OutboxStore.get(c).resetDayFiles();
    }

    public String ensureRootFolder(Context c) throws IOException {
        long epoch;
        DriveClient client;
        synchronized (Config.DRIVE_STATE_LOCK) {
            epoch = Config.driveAccountEpoch();
            client = getClient(c);
        }
        return ensureRootFolder(c, client, epoch);
    }

    private String ensureRootFolder(Context c, DriveClient client, long epoch) throws IOException {
        String cached;
        synchronized (Config.DRIVE_STATE_LOCK) {
            if (Config.driveAccountEpoch() != epoch) {
                throw new DriveException(DriveException.LOCAL, "Drive account changed", 0L);
            }
            cached = Config.driveRootFolderId(c);
        }
        if (cached != null && !cached.isEmpty()) {
            return cached;
        }
        String found = client.findFolder("root", DriveRules.ARCHIVE_NAME);
        if (found == null || found.isEmpty()) {
            found = client.createFolder("root", DriveRules.ARCHIVE_NAME);
        }
        synchronized (Config.DRIVE_STATE_LOCK) {
            if (Config.driveAccountEpoch() == epoch) {
                Config.setDriveRootFolderId(c, found);
            }
        }
        return found;
    }

    private String ensureFolder(DriveClient client, String parentId, String name) throws IOException {
        long now = System.currentTimeMillis();
        String cacheKey = parentId + "/" + name;
        FolderEntry entry = folderCache.get(cacheKey);
        if (entry != null && entry.expiresAtMs > now) {
            return entry.id;
        }
        String id = client.findFolder(parentId, name);
        if (id == null || id.isEmpty()) {
            id = client.createFolder(parentId, name);
        }
        if (folderCache.size() >= MAX_FOLDER_CACHE_ENTRIES) {
            folderCache.clear();
        }
        folderCache.put(cacheKey, new FolderEntry(id, now + FOLDER_CACHE_TTL_MS));
        return id;
    }

    private String ensureFolderPath(DriveClient client, String rootId, String... segments)
            throws IOException {
        String cur = rootId;
        for (String seg : segments) {
            if (seg == null || seg.trim().isEmpty()) {
                continue;
            }
            cur = ensureFolder(client, cur, seg.trim());
        }
        return cur;
    }

    public void ensureDriveKit(Context c) throws IOException {
        long epoch;
        DriveClient client;
        synchronized (Config.DRIVE_STATE_LOCK) {
            epoch = Config.driveAccountEpoch();
            client = getClient(c);
        }
        String rootId = ensureRootFolder(c, client, epoch);
        ensureDriveKit(c, client, rootId, epoch);
    }

    private void ensureDriveKit(Context c, DriveClient client, String rootId, long epoch) throws IOException {
        synchronized (Config.DRIVE_STATE_LOCK) {
            if (Config.driveAccountEpoch() != epoch || Config.driveKitVersion(c) >= KIT_VERSION) {
                return;
            }
        }
        synchronized (kitLock) {
            synchronized (Config.DRIVE_STATE_LOCK) {
                if (Config.driveAccountEpoch() != epoch || Config.driveKitVersion(c) >= KIT_VERSION) {
                    return;
                }
            }
            byte[] agentsBytes = readAssetBytes(c, "AGENTS.md");
            uploadKitFile(client, rootId, "AGENTS.md", DriveRules.mime("AGENTS.md"), agentsBytes);

            String toolsId = ensureFolder(client, rootId, "tools");
            byte[] naruReadBytes = readAssetBytes(c, "tools/naru_read.py");
            uploadKitFile(client, toolsId, "naru_read.py", DriveRules.mime("naru_read.py"), naruReadBytes);

            ensurePhoneOverridesStub(c, client, rootId, epoch);
            uploadKitFile(client, rootId, "_meta.json", "application/json",
                    CloudKitHelper.buildMetaJsonBytes(c, id(), KIT_VERSION));

            synchronized (Config.DRIVE_STATE_LOCK) {
                if (Config.driveAccountEpoch() == epoch) {
                    Config.setDriveKitVersion(c, KIT_VERSION);
                }
            }
        }
    }

    private void ensurePhoneOverridesStub(Context c, DriveClient client, String rootId, long epoch)
            throws IOException {
        String rulesId = ensureFolder(client, rootId, "rules");
        String existingId = client.findFile(rulesId, PhoneOverridesCodec.OVERRIDES_FILE_NAME);
        if (existingId != null && !existingId.isEmpty()) {
            synchronized (Config.DRIVE_STATE_LOCK) {
                if (Config.driveAccountEpoch() == epoch) {
                    Config.setOverridesFileId(c, existingId);
                }
            }
            return;
        }
        long now = System.currentTimeMillis();
        Crypto.KeySet keySet = Config.getKeySet(c);
        String stubInner = MiniJson.obj(
                "v", Integer.valueOf(1),
                "rev", Long.valueOf(0L),
                "ts_ms", Long.valueOf(now),
                "entries", Collections.emptyList());
        String stubLine = Crypto.encryptLine(
                keySet, PhoneOverridesCodec.OVERRIDES_EVENT_ID, now, stubInner) + "\n";
        byte[] stubBytes = stubLine.getBytes(StandardCharsets.UTF_8);
        String newId = client.newId();
        String finalId = newId;
        try {
            String session = client.startCreate(
                    newId,
                    rulesId,
                    PhoneOverridesCodec.OVERRIDES_FILE_NAME,
                    DriveRules.mime(PhoneOverridesCodec.OVERRIDES_FILE_NAME),
                    stubBytes.length);
            putBytesFully(client, session, stubBytes);
        } catch (DriveException ce) {
            if (ce.isConflict()) {
                String racedId = client.findFile(rulesId, PhoneOverridesCodec.OVERRIDES_FILE_NAME);
                if (racedId != null && !racedId.isEmpty()) {
                    finalId = racedId;
                } else {
                    throw ce;
                }
            } else {
                throw ce;
            }
        }
        synchronized (Config.DRIVE_STATE_LOCK) {
            if (Config.driveAccountEpoch() == epoch) {
                Config.setOverridesFileId(c, finalId);
            }
        }
    }

    public void pullRemoteOverridesIfDue(Context c, boolean force) {
        if (!Config.driveActive(c)) {
            return;
        }
        long now = System.currentTimeMillis();
        if (!force && (now - Config.lastOverridesCheckMs(c)) < OVERRIDES_PULL_TTL_MS) {
            return;
        }
        long epoch;
        DriveClient client;
        String fileId;
        synchronized (Config.DRIVE_STATE_LOCK) {
            epoch = Config.driveAccountEpoch();
            client = getClient(c);
            fileId = Config.overridesFileId(c);
        }
        // Strictly isolated: NEVER call clearCaches(c) on 404/403/GCM/schema failures.
        try {
            if (fileId.isEmpty()) {
                String rootId = ensureRootFolder(c, client, epoch);
                String rulesId = client.findFolder(rootId, "rules");
                if (rulesId == null || rulesId.isEmpty()) {
                    recordOverridesMeta(c, epoch, Config.OVR_UNAVAILABLE, now);
                    return;
                }
                String found = client.findFile(rulesId, PhoneOverridesCodec.OVERRIDES_FILE_NAME);
                if (found == null || found.isEmpty()) {
                    recordOverridesMeta(c, epoch, Config.OVR_UNAVAILABLE, now);
                    return;
                }
                fileId = found;
                synchronized (Config.DRIVE_STATE_LOCK) {
                    if (Config.driveAccountEpoch() != epoch) {
                        return;
                    }
                    Config.setOverridesFileId(c, fileId);
                }
            }

            DriveClient.FileMeta meta = client.getFileMeta(fileId);
            if (meta == null || meta.trashed) {
                recordOverridesMeta(c, epoch, Config.OVR_UNAVAILABLE, now);
                return;
            }
            String remoteMod = meta.modifiedTime == null ? "" : meta.modifiedTime.trim();
            if (!force && !remoteMod.isEmpty() && remoteMod.equals(Config.overridesModifiedTime(c))) {
                recordOverridesMeta(c, epoch, Config.OVR_NOT_MODIFIED, now);
                return;
            }

            byte[] raw = client.downloadFile(fileId);
            PhoneOverridesCodec.OverridesDoc doc =
                    PhoneOverridesCodec.parseEncryptedBytes(Config.getKeySet(c), raw);
            synchronized (Config.DRIVE_STATE_LOCK) {
                if (Config.driveAccountEpoch() != epoch) {
                    return;
                }
                if (doc.rev >= Config.overridesRev(c)) {
                    OutboxStore.get(c).replaceRemoteOverrides(doc.toActiveOverrideMap(), now);
                    Config.setOverridesRev(c, doc.rev);
                }
                Config.setOverridesStatus(c, Config.OVR_OK);
                Config.setOverridesModifiedTime(c, remoteMod);
                Config.setLastOverridesCheckMs(c, now);
            }
        } catch (AEADBadTagException e) {
            recordOverridesMeta(c, epoch, Config.OVR_KEY_MISMATCH, now);
        } catch (GeneralSecurityException e) {
            recordOverridesMeta(c, epoch, Config.OVR_SCHEMA_REJECTED, now);
        } catch (IllegalArgumentException e) {
            recordOverridesMeta(c, epoch, Config.OVR_SCHEMA_REJECTED, now);
        } catch (Exception e) {
            recordOverridesMeta(c, epoch, Config.OVR_UNAVAILABLE, now);
        }
    }

    private static void recordOverridesMeta(Context c, long epoch, String status, long tsMs) {
        synchronized (Config.DRIVE_STATE_LOCK) {
            if (Config.driveAccountEpoch() == epoch) {
                Config.setOverridesStatus(c, status);
                Config.setLastOverridesCheckMs(c, tsMs);
            }
        }
    }

    private static void putBytesFully(DriveClient client, String sessionUri, byte[] bytes)
            throws IOException {
        long total = bytes.length;
        long offset = 0L;
        for (int tries = 0; tries < 8; tries++) {
            ByteArrayInputStream in = new ByteArrayInputStream(bytes);
            long res = client.put(sessionUri, in, total, offset, 0);
            if (res == -1L) {
                return;
            }
            if (res <= offset || res > total) {
                throw new DriveException(
                        DriveException.LOCAL,
                        "Resumable upload stalled at offset " + offset + " -> " + res,
                        0L);
            }
            offset = res;
        }
        throw new DriveException(DriveException.LOCAL, "Resumable upload exceeded max retry chunks", 0L);
    }

    private void uploadKitFile(
            DriveClient client, String parentId, String name, String mime, byte[] bytes)
            throws IOException {
        String existingId = client.findFile(parentId, name);
        String sessionUri;
        if (existingId != null && !existingId.isEmpty()) {
            sessionUri = client.startUpdate(existingId, mime, bytes.length);
        } else {
            String newId = client.newId();
            sessionUri = client.startCreate(newId, parentId, name, mime, bytes.length);
        }
        putBytesFully(client, sessionUri, bytes);
    }

    private static byte[] readAssetBytes(Context c, String assetPath) throws IOException {
        try (InputStream in = c.getApplicationContext().getAssets().open(assetPath)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
            byte[] buf = new byte[4096];
            int r;
            while ((r = in.read(buf)) >= 0) {
                if (r > 0) {
                    out.write(buf, 0, r);
                }
            }
            return out.toByteArray();
        }
    }

    @Override
    public SinkResult sendEvents(Context c, List<OutboxStore.EventRow> rows) throws IOException {
        if (rows == null || rows.isEmpty()) {
            return new SinkResult(0, 0L, false);
        }
        final long epoch;
        final DriveClient client;
        synchronized (Config.DRIVE_STATE_LOCK) {
            epoch = Config.driveAccountEpoch();
            client = getClient(c);
        }
        OutboxStore db = OutboxStore.get(c);

        try {
            String rootId = ensureRootFolder(c, client, epoch);
            ensureDriveKit(c, client, rootId, epoch);

            Map<String, List<OutboxStore.EventRow>> byDay =
                    new LinkedHashMap<String, List<OutboxStore.EventRow>>();
            for (OutboxStore.EventRow row : rows) {
                List<OutboxStore.EventRow> list = byDay.get(row.dayKey);
                if (list == null) {
                    list = new ArrayList<OutboxStore.EventRow>();
                    byDay.put(row.dayKey, list);
                }
                list.add(row);
            }

            int totalDelivered = 0;
            long maxSeq = 0L;

            for (Map.Entry<String, List<OutboxStore.EventRow>> entry : byDay.entrySet()) {
                String dayKey = entry.getKey();
                List<OutboxStore.EventRow> dayRows = entry.getValue();
                if (dayRows.isEmpty()) {
                    continue;
                }
                String month = dayKey.length() >= 7 ? dayKey.substring(0, 7) : dayKey;
                String eventsFolderId = ensureFolderPath(client, rootId, month, "events");
                String fileName = DriveRules.eventFileName(dayKey);

                OutboxStore.DayFileRow df;
                synchronized (Config.DRIVE_STATE_LOCK) {
                    if (Config.driveAccountEpoch() != epoch) {
                        dayIdCache.clear();
                        return new SinkResult(0, 0L, false);
                    }
                    df = db.dayFile(dayKey);
                }
                String fileId = df == null ? "" : EventRules.safe(df.fileId);
                int created = df == null ? 0 : df.created;
                String cachedJsonl = df == null ? null : df.cachedJsonl;
                long syncedSeq = df == null ? 0L : df.syncedSeq;
                boolean loadedFromDisk = false;

                if (fileId.isEmpty()) {
                    String foundId = client.findFile(eventsFolderId, fileName);
                    if (foundId != null && !foundId.isEmpty()) {
                        byte[] existing = client.downloadFile(foundId);
                        cachedJsonl = new String(existing, StandardCharsets.UTF_8);
                        fileId = foundId;
                        created = 1;
                        syncedSeq = 0L;
                    } else {
                        fileId = client.newId();
                        created = 0;
                        cachedJsonl = "";
                        syncedSeq = 0L;
                    }
                } else if (cachedJsonl == null) {
                    if (created == 1) {
                        byte[] existing = client.downloadFile(fileId);
                        cachedJsonl = new String(existing, StandardCharsets.UTF_8);
                    } else {
                        cachedJsonl = "";
                    }
                } else {
                    loadedFromDisk = true;
                }

                Set<String> existingIds = null;
                if (loadedFromDisk) {
                    Set<String> mem = dayIdCache.get(dayKey);
                    if (mem != null) {
                        existingIds = ConcurrentHashMap.newKeySet();
                        existingIds.addAll(mem);
                    }
                }
                if (existingIds == null) {
                    Set<String> parsed = DriveRules.extractJsonlIds(cachedJsonl);
                    existingIds = ConcurrentHashMap.newKeySet();
                    existingIds.addAll(parsed);
                }

                List<String> newLines = new ArrayList<String>();
                long dayMaxSeq = syncedSeq;
                for (OutboxStore.EventRow row : dayRows) {
                    if (row.seq <= syncedSeq) {
                        continue;
                    }
                    if (existingIds.add(row.id)) {
                        newLines.add(MiniJson.oneLine(row.driveLine));
                    }
                    if (row.seq > dayMaxSeq) {
                        dayMaxSeq = row.seq;
                    }
                    totalDelivered++;
                }

                boolean appendedAny = !newLines.isEmpty();
                boolean skipWriteCache = loadedFromDisk && !appendedAny && created == 1;
                String updatedJsonl = skipWriteCache
                        ? cachedJsonl
                        : DriveRules.mergeJsonlById(cachedJsonl, newLines);

                if (appendedAny || created == 0) {
                    byte[] payload = updatedJsonl.getBytes(StandardCharsets.UTF_8);
                    String mime = DriveRules.mime(fileName);
                    if (created == 0) {
                        try {
                            String session = client.startCreate(
                                    fileId, eventsFolderId, fileName, mime, payload.length);
                            putBytesFully(client, session, payload);
                            created = 1;
                        } catch (DriveException ce) {
                            if (ce.isConflict()) {
                                String existingId = client.findFile(eventsFolderId, fileName);
                                if (existingId != null && !existingId.isEmpty()) {
                                    fileId = existingId;
                                    byte[] remoteBytes = client.downloadFile(fileId);
                                    String remoteJsonl = new String(remoteBytes, StandardCharsets.UTF_8);
                                    List<String> localLines = updatedJsonl.isEmpty()
                                            ? Collections.<String>emptyList()
                                            : Arrays.asList(updatedJsonl.split("\\r?\\n"));
                                    updatedJsonl = DriveRules.mergeJsonlById(remoteJsonl, localLines);
                                    existingIds.addAll(DriveRules.extractJsonlIds(remoteJsonl));
                                    payload = updatedJsonl.getBytes(StandardCharsets.UTF_8);
                                    String session = client.startUpdate(fileId, mime, payload.length);
                                    putBytesFully(client, session, payload);
                                    created = 1;
                                } else {
                                    throw ce;
                                }
                            } else {
                                throw ce;
                            }
                        }
                    } else {
                        String session = client.startUpdate(fileId, mime, payload.length);
                        putBytesFully(client, session, payload);
                    }
                }

                synchronized (Config.DRIVE_STATE_LOCK) {
                    if (Config.driveAccountEpoch() != epoch) {
                        dayIdCache.clear();
                        return new SinkResult(0, 0L, false);
                    }
                    if (!skipWriteCache) {
                        try {
                            db.upsertDayFile(dayKey, fileId, created, updatedJsonl, dayMaxSeq);
                        } catch (IOException ioe) {
                            dayIdCache.remove(dayKey);
                            throw new CacheIoException("CACHE_IO: " + ioe.getMessage(), ioe);
                        }
                    } else if (!(df != null && dayMaxSeq == syncedSeq && loadedFromDisk)) {
                        db.updateDayFileSeq(dayKey, fileId, created, dayMaxSeq);
                    }
                    if (dayIdCache.size() >= MAX_DAY_ID_CACHE_ENTRIES && !dayIdCache.containsKey(dayKey)) {
                        dayIdCache.clear();
                    }
                    dayIdCache.put(dayKey, existingIds);
                }
                if (dayMaxSeq > maxSeq) {
                    maxSeq = dayMaxSeq;
                }
            }

            synchronized (Config.DRIVE_STATE_LOCK) {
                if (Config.driveAccountEpoch() != epoch) {
                    dayIdCache.clear();
                    return new SinkResult(0, 0L, false);
                }
                if (maxSeq > 0L) {
                    db.advanceSinkCursor(id(), maxSeq);
                }
                Config.setLastDriveFlushMs(c, System.currentTimeMillis());
            }
            pullRemoteOverridesIfDue(c, false);
            return new SinkResult(totalDelivered, maxSeq, false);
        } catch (DriveException e) {
            if (e.isNotFound()) {
                synchronized (Config.DRIVE_STATE_LOCK) {
                    if (Config.driveAccountEpoch() == epoch) {
                        clearCaches(c);
                    }
                }
            }
            throw e;
        }
    }

    private static void enqueueAudioMetaEvent(
            Context c, OutboxStore db, OutboxStore.AudioUploadRow row,
            String driveRelPath, boolean encrypted) {
        boolean mask = Config.maskSensitive(c);
        String outRelPath = mask ? Masker.maskText(row.relPath) : row.relPath;
        String outBodyPath = mask ? Masker.maskText(driveRelPath) : driveRelPath;
        Map<String, Object> audioInfo = new LinkedHashMap<String, Object>();
        audioInfo.put("rel_path", outRelPath);
        // Keep drive_rel_path unmasked inside encrypted audio_meta so it matches the real Drive object path.
        audioInfo.put("drive_rel_path", driveRelPath);
        audioInfo.put("size_bytes", Long.valueOf(row.size));
        audioInfo.put("mtime_ms", Long.valueOf(row.mtimeMs));
        audioInfo.put("encrypted", Boolean.valueOf(encrypted));
        String sha256Hex = computeDocSha256(c, Uri.parse(row.docUri));
        if (sha256Hex != null && !sha256Hex.isEmpty()) {
            audioInfo.put("sha256", sha256Hex);
        }

        Map<String, Object> extra = new LinkedHashMap<String, Object>();
        extra.put("audio", audioInfo);

        String canonical = EventRules.canonicalIdentityAudio(row.docUri, row.size, row.mtimeMs);
        boolean inserted = db.enqueueBuiltEvent(
                c, row.mtimeMs, "audio_meta", "", "Recordings", "recordings", "service",
                "", "", extractFileName(outRelPath), outBodyPath, "system", canonical, extra);
        if (inserted) {
            SinkDispatcher.onEventQueued(c);
        }
    }

    @Override
    public void uploadNextAudio(Context c, OutboxStore db) throws IOException {
        long now = System.currentTimeMillis();
        final long epoch;
        final OutboxStore.AudioUploadRow row;
        final DriveClient client;
        final boolean encryptAudio;
        synchronized (Config.DRIVE_STATE_LOCK) {
            epoch = Config.driveAccountEpoch();
            row = db.nextAudioUpload(now);
            if (row == null) {
                return;
            }
            client = getClient(c);
            encryptAudio = Config.encryptAudio(c);
        }
        if (now - row.mtimeMs < EventRules.STABLE_AGE_MS) {
            row.nextTryMs = row.mtimeMs + EventRules.STABLE_AGE_MS;
            synchronized (Config.DRIVE_STATE_LOCK) {
                if (Config.driveAccountEpoch() == epoch) {
                    db.updateAudioUpload(row);
                }
            }
            return;
        }

        Uri docUri = Uri.parse(row.docUri);
        SafAudioCollector.DocMeta meta = SafAudioCollector.queryDocMeta(c, docUri);
        if (meta == null) {
            row.attempts++;
            row.nextTryMs = System.currentTimeMillis() + EventRules.retryDelayMs(
                    0, row.attempts, 0L, DriveRules.OFFLINE_RETRY_MAX_MS);
            synchronized (Config.DRIVE_STATE_LOCK) {
                if (Config.driveAccountEpoch() == epoch) {
                    db.updateAudioUpload(row);
                }
            }
            return;
        }
        if (meta.size <= 0L) {
            synchronized (Config.DRIVE_STATE_LOCK) {
                if (Config.driveAccountEpoch() == epoch) {
                    deleteStagingFile(row.stagingPath);
                    row.state = OutboxStore.AUDIO_STATE_FAILED;
                    row.sessionUri = null;
                    row.stagingPath = null;
                    db.updateAudioUpload(row);
                }
            }
            return;
        }

        boolean sourceChanged = (meta.size != row.size || meta.mtimeMs != row.mtimeMs
                || meta.mtimeMs <= 0L || (System.currentTimeMillis() - meta.mtimeMs) < EventRules.STABLE_AGE_MS);
        if (sourceChanged) {
            row.size = meta.size;
            row.mtimeMs = meta.mtimeMs;
            row.sessionUri = null;
            if (now - meta.mtimeMs < EventRules.STABLE_AGE_MS) {
                row.nextTryMs = meta.mtimeMs + EventRules.STABLE_AGE_MS;
                synchronized (Config.DRIVE_STATE_LOCK) {
                    if (Config.driveAccountEpoch() == epoch) {
                        db.updateAudioUpload(row);
                    }
                }
                return;
            }
        }

        File stagingFile = null;
        long totalBytes;
        String baseName = extractFileName(row.relPath);
        String driveName;
        String mime;

        try {
            if (encryptAudio) {
                File stagingDir = new File(c.getFilesDir(), "audio_staging");
                if (!stagingDir.exists()) {
                    stagingDir.mkdirs();
                }
                String docHash = Crypto.hexLower(Crypto.sha256(row.docUri.getBytes(StandardCharsets.UTF_8)));
                stagingFile = new File(stagingDir, docHash + ".naru");

                boolean resumeStagingValid = !sourceChanged
                        && row.sessionUri != null && !row.sessionUri.isEmpty()
                        && row.stagingPath != null && stagingFile.getAbsolutePath().equals(row.stagingPath)
                        && stagingFile.isFile()
                        && row.encSize > 0L
                        && stagingFile.length() == row.encSize;

                if (!resumeStagingValid) {
                    row.sessionUri = null;
                    row.fileId = null;
                    File tmpStaging = new File(stagingDir, docHash + ".naru.tmp");
                    boolean tmpRenamed = false;
                    try {
                        Crypto.KeySet keySet = Config.getKeySet(c);
                        try (InputStream in = c.getContentResolver().openInputStream(docUri);
                             FileOutputStream fos = new FileOutputStream(tmpStaging, false)) {
                            if (in == null) {
                                throw new DriveException(DriveException.LOCAL, "Cannot open SAF audio stream", 0L);
                            }
                            Crypto.encryptStream(keySet, in, fos);
                        }
                        if (stagingFile.exists()) {
                            stagingFile.delete();
                        }
                        if (!tmpStaging.renameTo(stagingFile)) {
                            throw new IOException("Failed to finalize staging file " + stagingFile.getName());
                        }
                        tmpRenamed = true;
                    } finally {
                        if (!tmpRenamed && tmpStaging.exists()) {
                            tmpStaging.delete();
                        }
                    }
                    row.stagingPath = stagingFile.getAbsolutePath();
                    row.encSize = stagingFile.length();
                    synchronized (Config.DRIVE_STATE_LOCK) {
                        if (Config.driveAccountEpoch() != epoch) {
                            deleteStagingFile(stagingFile.getAbsolutePath());
                            return;
                        }
                        db.updateAudioUpload(row);
                    }
                }

                totalBytes = row.encSize;
                driveName = baseName + ".naru";
                mime = "application/octet-stream";
            } else {
                synchronized (Config.DRIVE_STATE_LOCK) {
                    if (Config.driveAccountEpoch() != epoch) {
                        return;
                    }
                    if (row.stagingPath != null || row.encSize > 0L) {
                        row.sessionUri = null;
                        row.fileId = null;
                    }
                    deleteStagingFile(row.stagingPath);
                    row.stagingPath = null;
                    row.encSize = 0L;
                }
                totalBytes = row.size;
                driveName = baseName;
                mime = DriveRules.mime(baseName);
            }

            String rootId = ensureRootFolder(c, client, epoch);
            ensureDriveKit(c, client, rootId, epoch);
            String folderPath = DriveRules.recordingsRelPath(row.month, row.relPath);
            String targetFolderId = ensureFolderPath(client, rootId, folderPath.split("/"));

            long offset = 0L;
            if (row.sessionUri != null && !row.sessionUri.isEmpty()) {
                try {
                    offset = client.put(row.sessionUri, null, totalBytes, 0L, 0);
                } catch (DriveException e) {
                    if (e.status == 404 || e.status == 410) {
                        row.sessionUri = null;
                        row.fileId = null;
                        offset = 0L;
                    } else {
                        throw e;
                    }
                }
            }

            if (offset != -1L) {
                if (row.sessionUri == null || row.sessionUri.isEmpty()) {
                    if (row.fileId == null || row.fileId.isEmpty()) {
                        row.fileId = client.newId();
                    }
                    try {
                        row.sessionUri = client.startCreate(
                                row.fileId, targetFolderId, driveName, mime, row.mtimeMs, totalBytes);
                    } catch (DriveException ce) {
                        if (ce.isConflict()) {
                            String existingId = client.findFile(targetFolderId, driveName);
                            if (existingId != null && !existingId.isEmpty()) {
                                row.fileId = existingId;
                                row.sessionUri = client.startUpdate(
                                        existingId, mime, row.mtimeMs, totalBytes);
                            } else {
                                row.fileId = client.newId();
                                row.sessionUri = client.startCreate(
                                        row.fileId, targetFolderId, driveName, mime, row.mtimeMs, totalBytes);
                            }
                        } else {
                            throw ce;
                        }
                    }
                    synchronized (Config.DRIVE_STATE_LOCK) {
                        if (Config.driveAccountEpoch() != epoch) {
                            return;
                        }
                        db.updateAudioUpload(row);
                    }
                    offset = 0L;
                }

                try (InputStream uploadIn = encryptAudio
                        ? new BufferedInputStream(new FileInputStream(stagingFile))
                        : c.getContentResolver().openInputStream(docUri)) {
                    if (uploadIn == null) {
                        throw new DriveException(DriveException.LOCAL, "Audio stream unavailable", 0L);
                    }
                    long res = client.put(
                            row.sessionUri, uploadIn, totalBytes, offset, DriveRules.AUDIO_CHUNK_SIZE);
                    if (res != -1L) {
                        if (res <= offset) {
                            row.attempts++;
                            row.nextTryMs = System.currentTimeMillis() + EventRules.retryDelayMs(
                                    0, row.attempts, 0L, DriveRules.OFFLINE_RETRY_MAX_MS);
                        } else {
                            row.attempts = 0;
                            row.nextTryMs = System.currentTimeMillis();
                        }
                        synchronized (Config.DRIVE_STATE_LOCK) {
                            if (Config.driveAccountEpoch() == epoch) {
                                db.updateAudioUpload(row);
                            }
                        }
                        return;
                    }
                }
            }

            boolean committed = false;
            synchronized (Config.DRIVE_STATE_LOCK) {
                if (Config.driveAccountEpoch() == epoch) {
                    deleteStagingFile(row.stagingPath);
                    row.state = OutboxStore.AUDIO_STATE_DONE;
                    row.sessionUri = null;
                    row.stagingPath = null;
                    row.doneMs = System.currentTimeMillis();
                    db.updateAudioUpload(row);
                    committed = true;
                }
            }
            if (!committed) {
                return;
            }

            enqueueAudioMetaEvent(c, db, row, folderPath + "/" + driveName, encryptAudio);
        } catch (DriveException e) {
            synchronized (Config.DRIVE_STATE_LOCK) {
                if (Config.driveAccountEpoch() == epoch) {
                    if (e.isNotFound()) {
                        clearCaches(c);
                    }
                    if (e.isNotFound() || e.status == 410) {
                        row.sessionUri = null;
                        row.fileId = null;
                    } else if (e.isLocalError()) {
                        row.sessionUri = null;
                    }
                    row.attempts++;
                    row.nextTryMs = System.currentTimeMillis() + EventRules.retryDelayMs(
                            e.status, row.attempts, e.retryAfterMs, DriveRules.OFFLINE_RETRY_MAX_MS);
                    db.updateAudioUpload(row);
                }
            }
            throw e;
        } catch (IOException e) {
            synchronized (Config.DRIVE_STATE_LOCK) {
                if (Config.driveAccountEpoch() == epoch) {
                    row.attempts++;
                    row.nextTryMs = System.currentTimeMillis() + EventRules.retryDelayMs(
                            0, row.attempts, 0L, DriveRules.OFFLINE_RETRY_MAX_MS);
                    db.updateAudioUpload(row);
                }
            }
            throw e;
        }
    }

    private static String computeDocSha256(Context c, Uri docUri) {
        try (InputStream in = c.getApplicationContext().getContentResolver().openInputStream(docUri)) {
            if (in == null) {
                return "";
            }
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) >= 0) {
                if (r > 0) {
                    md.update(buf, 0, r);
                }
            }
            return Crypto.hexLower(md.digest());
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String extractFileName(String relPath) {
        if (relPath == null) {
            return "audio.m4a";
        }
        String norm = relPath.replace('\\', '/');
        int slash = norm.lastIndexOf('/');
        return slash < 0 ? norm : norm.substring(slash + 1);
    }

    private static void deleteStagingFile(String path) {
        if (path == null || path.isEmpty()) {
            return;
        }
        try {
            File f = new File(path);
            if (f.exists()) {
                f.delete();
            }
        } catch (Exception ignored) {
            // Best-effort staging cleanup.
        }
    }
}
