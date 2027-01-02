package io.github.nowwcastle.naru;

import android.content.Context;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

public final class WebDavSink implements StorageSink {

    private static final String ARCHIVE_DIR = "Naru_Archive";
    private final WebDavClient client = new WebDavClient();

    @Override
    public String id() {
        return OutboxStore.SINK_WEBDAV;
    }

    @Override
    public boolean isEnabled(Context c) {
        return Config.webdavActive(c);
    }

    @Override
    public boolean supportsAudio() {
        return true;
    }

    private String base(Context c) {
        return WebDavClient.validateBaseUrl(Config.webdavUrl(c));
    }

    private String auth(Context c) {
        return WebDavClient.buildAuthHeader(Config.webdavUser(c), Config.webdavSecret(c));
    }

    void ensureKit(Context c) throws IOException {
        if (Config.webdavKitVersion(c) >= GoogleDriveSink.KIT_VERSION) {
            return;
        }
        String b = base(c);
        String a = auth(c);
        client.ensureDirectoryPath(b, ARCHIVE_DIR + "/tools", a);
        client.ensureDirectoryPath(b, ARCHIVE_DIR + "/rules", a);
        client.putBytesAtomic(WebDavClient.resolveUrl(b, ARCHIVE_DIR + "/AGENTS.md"),
                "text/markdown; charset=UTF-8", CloudKitHelper.readAssetBytes(c, "AGENTS.md"), a);
        client.putBytesAtomic(WebDavClient.resolveUrl(b, ARCHIVE_DIR + "/tools/naru_read.py"),
                "text/x-python; charset=UTF-8", CloudKitHelper.readAssetBytes(c, "tools/naru_read.py"), a);
        String ovrUrl = WebDavClient.resolveUrl(b, ARCHIVE_DIR + "/rules/phone_overrides.json.naru");
        if (!client.headExists(ovrUrl, a)) {
            client.putBytesAtomic(ovrUrl, "application/x-ndjson", CloudKitHelper.buildEmptyOverridesStub(c), a);
        }
        client.putBytesAtomic(WebDavClient.resolveUrl(b, ARCHIVE_DIR + "/_meta.json"),
                "application/json", CloudKitHelper.buildMetaJsonBytes(c, id(), GoogleDriveSink.KIT_VERSION), a);
        Config.setWebdavKitVersion(c, GoogleDriveSink.KIT_VERSION);
    }

    void pullRemoteOverridesIfDue(Context c, boolean force) throws IOException {
        long now = System.currentTimeMillis();
        if (!force && (now - Config.webdavLastOverridesCheckMs(c)) < CloudKitHelper.OVERRIDES_PULL_TTL_MS) {
            return;
        }
        String url = WebDavClient.resolveUrl(base(c), ARCHIVE_DIR + "/rules/phone_overrides.json.naru");
        byte[] raw = client.getBytes(url, auth(c));
        CloudKitHelper.applyRemoteOverridesBytes(c, raw);
        Config.setWebdavLastOverridesCheckMs(c, now);
    }

    @Override
    public SinkResult sendEvents(Context c, List<OutboxStore.EventRow> rows) throws IOException {
        if (rows == null || rows.isEmpty()) {
            return new SinkResult(0, 0L, false);
        }
        ensureKit(c);
        final String b = base(c);
        final String a = auth(c);
        Map<String, List<OutboxStore.EventRow>> byDay = CloudKitHelper.groupByDay(rows);
        for (Map.Entry<String, List<OutboxStore.EventRow>> e : byDay.entrySet()) {
            String dayKey = e.getKey();
            String rel = ARCHIVE_DIR + "/" + DriveRules.eventsFolderPath(dayKey) + "/" + DriveRules.eventFileName(dayKey);
            final String fileUrl = WebDavClient.resolveUrl(b, rel);
            client.ensureDirectoryPath(b, CloudKitHelper.parentDir(rel), a);
            String existing = CloudKitHelper.loadOrHydrateDay(c, id(), dayKey, rel,
                    p -> client.getBytes(fileUrl, a));
            String merged = CloudKitHelper.mergeNewEventLines(existing, e.getValue());
            client.putBytesAtomic(fileUrl, "application/x-ndjson", merged.getBytes(StandardCharsets.UTF_8), a);
            CloudKitHelper.saveDayCacheAtomic(c, id(), dayKey, merged);
        }
        long lastSeq = rows.get(rows.size() - 1).seq;
        OutboxStore.get(c).advanceSinkCursor(id(), lastSeq);
        Config.setLastWebdavFlushMs(c, System.currentTimeMillis());
        return new SinkResult(rows.size(), lastSeq, false);
    }

    @Override
    public void uploadNextAudio(Context c, OutboxStore db) throws IOException {
        OutboxStore.AudioUploadRow row = db.nextAudioForSink(id(), System.currentTimeMillis());
        if (row == null) {
            return;
        }
        ensureKit(c);
        boolean encrypt = Config.encryptAudio(c);
        String b = base(c);
        String a = auth(c);
        String dir = ARCHIVE_DIR + "/" + DriveRules.recordingsRelPath(row.month, row.relPath);
        String name = CloudKitHelper.fileName(row.relPath) + (encrypt ? ".naru" : "");
        String fileUrl = WebDavClient.resolveUrl(b, dir + "/" + name);
        File staged = null;
        try {
            client.ensureDirectoryPath(b, dir, a);
            staged = CloudKitHelper.stageAudioFile(c, id(), row, encrypt);
            client.putFileAtomic(fileUrl, encrypt ? "application/octet-stream" : DriveRules.mime(name), staged, a);
            row.state = OutboxStore.AUDIO_STATE_DONE;
            row.doneMs = System.currentTimeMillis();
            row.sessionUri = null;
            db.updateAudioSinkState(id(), row);
        } catch (IOException e) {
            row.attempts++;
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
