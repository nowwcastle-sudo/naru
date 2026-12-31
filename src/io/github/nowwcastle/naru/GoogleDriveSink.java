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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Primary StorageSink targeting Google Drive (drive.file scope, Naru_Archive/).
 * Handles first-connect kit deployment, daily YYYY-MM/events/YYYY-MM-DD.jsonl sync,
 * and 64KB streaming encrypted .m4a.naru uploads with verified 308 resume.
 */
public final class GoogleDriveSink implements StorageSink {

    public static final int KIT_VERSION = 1;
    private static final long FOLDER_CACHE_TTL_MS = 6L * 3600_000L;
    private static final int MAX_FOLDER_CACHE_ENTRIES = 256;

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
        synchronized (clientLock) {
            cachedClient = null;
            cachedTokenKey = "";
        }
    }

    private void clearCaches(Context c) {
        folderCache.clear();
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

            synchronized (Config.DRIVE_STATE_LOCK) {
                if (Config.driveAccountEpoch() == epoch) {
                    Config.setDriveKitVersion(c, KIT_VERSION);
                }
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
            DriveClient client,
            String parentId,
            String name,
            String mime,
            byte[] bytes) throws IOException {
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
                        return new SinkResult(0, 0L, false);
                    }
                    df = db.dayFile(dayKey);
                }
                String fileId = df == null ? "" : EventRules.safe(df.fileId);
                int created = df == null ? 0 : df.created;
                String cachedJsonl = df == null ? null : df.cachedJsonl;
                long syncedSeq = df == null ? 0L : df.syncedSeq;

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
                }

                Set<String> existingIds = DriveRules.extractJsonlIds(cachedJsonl);
                List<String> newLines = new ArrayList<String>();
                long dayMaxSeq = syncedSeq;
                for (OutboxStore.EventRow row : dayRows) {
                    if (row.seq <= syncedSeq) {
                        continue;
                    }
                    if (!existingIds.contains(row.id)) {
                        existingIds.add(row.id);
                        newLines.add(MiniJson.oneLine(row.driveLine));
                    }
                    if (row.seq > dayMaxSeq) {
                        dayMaxSeq = row.seq;
                    }
                    totalDelivered++;
                }

                boolean appendedAny = !newLines.isEmpty();
                String updatedJsonl = DriveRules.mergeJsonlById(cachedJsonl, newLines);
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
                        return new SinkResult(0, 0L, false);
                    }
                    db.upsertDayFile(dayKey, fileId, created, updatedJsonl, dayMaxSeq);
                }
                if (dayMaxSeq > maxSeq) {
                    maxSeq = dayMaxSeq;
                }
            }

            synchronized (Config.DRIVE_STATE_LOCK) {
                if (Config.driveAccountEpoch() != epoch) {
                    return new SinkResult(0, 0L, false);
                }
                if (maxSeq > 0L) {
                    db.advanceSinkCursor(id(), maxSeq);
                }
                Config.setLastDriveFlushMs(c, System.currentTimeMillis());
            }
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
            Context c,
            OutboxStore db,
            OutboxStore.AudioUploadRow row,
            String driveRelPath,
            boolean encrypted) {
        boolean mask = Config.maskSensitive(c);
        String outRelPath = mask ? Masker.maskText(row.relPath) : row.relPath;
        String outDrivePath = mask ? Masker.maskText(driveRelPath) : driveRelPath;
        Map<String, Object> audioInfo = new LinkedHashMap<String, Object>();
        audioInfo.put("rel_path", outRelPath);
        audioInfo.put("drive_rel_path", outDrivePath);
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
                "", "", extractFileName(outRelPath), outDrivePath, "system", canonical, extra);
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

        boolean sourceChanged = (meta.size != row.size || meta.mtimeMs != row.mtimeMs);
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
