package io.github.nowwcastle.naru;

import android.content.Context;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

public final class OneDriveSink implements StorageSink {

    private final Object clientLock = new Object();
    private OneDriveClient cachedClient;
    private String cachedKey = "";

    @Override
    public String id() {
        return OutboxStore.SINK_ONEDRIVE;
    }

    @Override
    public boolean isEnabled(Context c) {
        return Config.onedriveActive(c);
    }

    @Override
    public boolean supportsAudio() {
        return true;
    }

    private OneDriveClient getClient(final Context c) {
        String cid = Config.effectiveOneDriveClientId(c);
        String rt = Config.onedriveRefreshToken(c);
        String k = cid + "\n" + rt;
        synchronized (clientLock) {
            if (cachedClient == null || !cachedKey.equals(k)) {
                final Context app = c.getApplicationContext();
                cachedClient = new OneDriveClient(cid, rt, new OneDriveClient.TokenListener() {
                    @Override
                    public void onRefreshTokenRotated(String newRefreshToken) {
                        Config.updateOneDriveRefreshToken(app, newRefreshToken);
                    }
                });
                cachedKey = k;
            }
            return cachedClient;
        }
    }

    void resetMemoryCache() {
        synchronized (clientLock) {
            cachedClient = null;
            cachedKey = "";
        }
    }

    void ensureKit(Context c) throws IOException {
        if (Config.onedriveKitVersion(c) >= GoogleDriveSink.KIT_VERSION) {
            return;
        }
        OneDriveClient client = getClient(c);
        client.putSmallBytes("AGENTS.md", "text/markdown; charset=UTF-8",
                CloudKitHelper.readAssetBytes(c, "AGENTS.md"));
        client.putSmallBytes("tools/naru_read.py", "text/x-python; charset=UTF-8",
                CloudKitHelper.readAssetBytes(c, "tools/naru_read.py"));
        if (client.downloadBytes("rules/phone_overrides.json.naru") == null) {
            client.putSmallBytes("rules/phone_overrides.json.naru", "application/x-ndjson",
                    CloudKitHelper.buildEmptyOverridesStub(c));
        }
        client.putSmallBytes("_meta.json", "application/json",
                CloudKitHelper.buildMetaJsonBytes(c, id(), GoogleDriveSink.KIT_VERSION));
        Config.setOnedriveKitVersion(c, GoogleDriveSink.KIT_VERSION);
    }

    void pullRemoteOverridesIfDue(Context c, boolean force) throws IOException {
        long now = System.currentTimeMillis();
        if (!force && (now - Config.onedriveLastOverridesCheckMs(c)) < CloudKitHelper.OVERRIDES_PULL_TTL_MS) {
            return;
        }
        byte[] raw = getClient(c).downloadBytes("rules/phone_overrides.json.naru");
        CloudKitHelper.applyRemoteOverridesBytes(c, raw);
        Config.setOnedriveLastOverridesCheckMs(c, now);
    }

    @Override
    public SinkResult sendEvents(Context c, List<OutboxStore.EventRow> rows) throws IOException {
        if (rows == null || rows.isEmpty()) {
            return new SinkResult(0, 0L, false);
        }
        ensureKit(c);
        final OneDriveClient client = getClient(c);
        Map<String, List<OutboxStore.EventRow>> byDay = CloudKitHelper.groupByDay(rows);
        for (Map.Entry<String, List<OutboxStore.EventRow>> e : byDay.entrySet()) {
            String dayKey = e.getKey();
            String rel = DriveRules.eventsFolderPath(dayKey) + "/" + DriveRules.eventFileName(dayKey);
            String existing = CloudKitHelper.loadOrHydrateDay(c, id(), dayKey, rel, client::downloadBytes);
            String merged = CloudKitHelper.mergeNewEventLines(existing, e.getValue());
            byte[] bytes = merged.getBytes(StandardCharsets.UTF_8);
            if (bytes.length <= OneDriveClient.SIMPLE_UPLOAD_MAX_BYTES) {
                client.putSmallBytes(rel, "application/x-ndjson", bytes);
            } else {
                File tmp = CloudKitHelper.sinkCacheFile(c, id(), dayKey + ".upload");
                CloudKitHelper.saveDayCacheAtomic(c, id(), dayKey + ".upload", merged);
                try {
                    client.uploadFileResumable(rel, tmp, null, null);
                } finally {
                    tmp.delete();
                }
            }
            CloudKitHelper.saveDayCacheAtomic(c, id(), dayKey, merged);
        }
        long lastSeq = rows.get(rows.size() - 1).seq;
        OutboxStore.get(c).advanceSinkCursor(id(), lastSeq);
        Config.setLastOneDriveFlushMs(c, System.currentTimeMillis());
        return new SinkResult(rows.size(), lastSeq, false);
    }

    @Override
    public void uploadNextAudio(Context c, OutboxStore db) throws IOException {
        final OutboxStore.AudioUploadRow row = db.nextAudioForSink(id(), System.currentTimeMillis());
        if (row == null) {
            return;
        }
        ensureKit(c);
        boolean encrypt = Config.encryptAudio(c);
        String dir = DriveRules.recordingsRelPath(row.month, row.relPath);
        String name = CloudKitHelper.fileName(row.relPath) + (encrypt ? ".naru" : "");
        File staged = null;
        try {
            staged = CloudKitHelper.stageAudioFile(c, id(), row, encrypt);
            getClient(c).uploadFileResumable(dir + "/" + name, staged, row.sessionUri,
                    uploadUrl -> {
                        row.sessionUri = uploadUrl;
                        db.updateAudioSinkState(id(), row);
                    });
            row.state = OutboxStore.AUDIO_STATE_DONE;
            row.doneMs = System.currentTimeMillis();
            row.sessionUri = null;
            db.updateAudioSinkState(id(), row);
        } catch (IOException e) {
            row.attempts++;
            row.sessionUri = null;
            row.nextTryMs = System.currentTimeMillis() + EventRules.retryDelayMs(
                    (e instanceof DriveException) ? ((DriveException) e).status : 0,
                    row.attempts, 0L, DriveRules.OFFLINE_RETRY_MAX_MS);
            db.updateAudioSinkState(id(), row);
            throw e;
        } finally {
            if (staged != null && staged.exists()) {
                staged.delete();
            }
        }
    }
}
