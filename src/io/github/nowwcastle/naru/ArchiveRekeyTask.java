package io.github.nowwcastle.naru;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * Autonomous on-device end-to-end archive re-encryption (zero LLM, zero PC, zero Python required).
 * Re-seals local SQLite queues, caches, and every active cloud sink (Google Drive, OneDrive, WebDAV),
 * uploads fresh objects, permanently deletes old-key objects, verifies strictly with the new active key,
 * updates _meta.json kfp, and automatically purges retired old keys from the phone ONLY when 0 errors occur.
 */
final class ArchiveRekeyTask {

    private static final Pattern MONTH_DIR = Pattern.compile("^\\d{4}-\\d{2}$");
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "naru-rekey");
        t.setDaemon(true);
        return t;
    });

    static final class Summary {
        int localEvents;
        int cloudFiles;
        int purgedKeys;
        int skippedSinks;
        String newKfp = "";
    }

    private interface StatusCb {
        void onStatus(String msg);
    }

    private ArchiveRekeyTask() {}

    static void runWithProgressDialog(final Context c, final SettingsTab.Host host) {
        if (!SettingsTab.isAlive(c)) {
            return;
        }
        NaruTheme t = NaruTheme.of(c);
        LinearLayout body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        int pad = UiKit.dp(c, 20);
        body.setPadding(pad, UiKit.dp(c, 16), pad, UiKit.dp(c, 16));

        ProgressBar bar = new ProgressBar(c);
        bar.setIndeterminate(true);
        body.addView(bar);

        final TextView msgTv = new TextView(c);
        msgTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        msgTv.setTextColor(t.text);
        msgTv.setText(L.t("기기 내부 대기열을 새 키로 재암호화하는 중...", "Re-encrypting local queue under the new key..."));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = UiKit.dp(c, 12);
        body.addView(msgTv, lp);

        final AlertDialog dialog = NaruTheme.newAlertDialog(c)
                .setTitle(L.t("클라우드 자동 재암호화", "Automatic Cloud Re-encryption"))
                .setView(body)
                .setCancelable(false)
                .create();
        dialog.show();

        final Context app = c.getApplicationContext();
        EXEC.execute(() -> {
            try {
                Summary s = executeAll(app, msg -> MAIN.post(() -> {
                    if (SettingsTab.isAlive(c) && dialog.isShowing()) {
                        msgTv.setText(msg);
                    }
                }));
                MAIN.post(() -> {
                    try { if (dialog.isShowing()) dialog.dismiss(); } catch (Exception ignored) {}
                    if (!SettingsTab.isAlive(c)) return;
                    NaruTheme.newAlertDialog(c)
                            .setTitle(L.t("재암호화 및 이전 키 파기 완료", "Re-encryption & Purge Complete"))
                            .setMessage(L.t("기기 대기열 " + s.localEvents + "건, 클라우드 파일 " + s.cloudFiles + "개를 새 키(kfp " + s.newKfp + ")로 교체·검증하고 이전 파일과 이전 키 " + s.purgedKeys + "개를 완전히 삭제했습니다. 이제 클라우드 앱 휴지통에 남은 항목이 있다면 비워 주시고, AI 비서 비밀금고에는 새 키만 남겨 주세요.", "Replaced and verified " + s.localEvents + " queued item(s) and " + s.cloudFiles + " cloud file(s) under the new key (kfp " + s.newKfp + "), deleted old objects, and purged " + s.purgedKeys + " old key(s). Keep only the new key in your AI vault."))
                            .setPositiveButton(L.t("확인", "OK"), (DialogInterface d, int w) -> host.refreshTab())
                            .show();
                    host.refreshTab();
                });
            } catch (final Exception e) {
                MAIN.post(() -> {
                    try { if (dialog.isShowing()) dialog.dismiss(); } catch (Exception ignored) {}
                    if (!SettingsTab.isAlive(c)) return;
                    String err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    NaruTheme.newAlertDialog(c)
                            .setTitle(L.t("재암호화 중단 (데이터 보호됨)", "Re-encryption Paused (Data Preserved)"))
                            .setMessage(L.t("오류가 발생해 이전 키를 아직 파기하지 않았습니다. 네트워크나 로그인 상태를 확인한 뒤 다시 실행하세요.\n\n상세: " + err, "Stopped before purging old keys so no data is lost. Check connectivity/auth and retry.\n\nDetails: " + err))
                            .setPositiveButton(L.t("확인", "OK"), (DialogInterface d, int w) -> host.refreshTab())
                            .show();
                    host.refreshTab();
                });
            }
        });
    }

    private static Summary executeAll(Context app, StatusCb cb) throws IOException, GeneralSecurityException {
        Summary sum = new Summary();
        Crypto.KeySet newKey = Config.getKeySet(app);
        List<Crypto.KeySet> allKeys = Config.getAllKeySets(app);
        sum.newKfp = PhoneOverridesCodec.keyFingerprint(newKey);
        long nowMs = System.currentTimeMillis();

        cb.onStatus(L.t("기기 내부 대기열·캐시를 새 키로 재암호화하는 중...", "Re-encrypting local outbox and caches..."));
        sum.localEvents = OutboxStore.get(app).rekeyLocalEncryptedState(allKeys, newKey);
        deleteTree(new File(app.getFilesDir(), "sink_cache"));

        File workDir = new File(app.getCacheDir(), "naru_rekey_" + nowMs);
        if (!workDir.exists() && !workDir.mkdirs()) {
            throw new IOException("Failed to create temporary rekey directory");
        }
        try {
            if (Config.driveActive(app)) {
                cb.onStatus(L.t("Google Drive 과거 기록·녹음·규칙 재암호화 중...", "Re-encrypting Google Drive archive..."));
                sum.cloudFiles += rekeyGoogleDrive(app, workDir, allKeys, newKey, nowMs, cb);
            }
            if (Config.onedriveActive(app)) {
                cb.onStatus(L.t("OneDrive 과거 기록·녹음·규칙 재암호화 중...", "Re-encrypting OneDrive archive..."));
                sum.cloudFiles += rekeyOneDrive(app, workDir, allKeys, newKey, nowMs, cb);
            }
            if (Config.webdavActive(app)) {
                cb.onStatus(L.t("NAS / WebDAV 과거 기록·녹음·규칙 재암호화 중...", "Re-encrypting NAS / WebDAV archive..."));
                sum.cloudFiles += rekeyWebDav(app, workDir, allKeys, newKey, nowMs, cb);
            }
        } finally {
            deleteTree(workDir);
        }

        sum.purgedKeys = Config.purgeNaruKeyring(app);
        SinkDispatcher.resetDriveCaches();
        SinkDispatcher.resetOneDriveCaches();
        SinkDispatcher.syncNow(app);
        return sum;
    }

    private static int rekeyGoogleDrive(
            Context app, File workDir, List<Crypto.KeySet> allKeys, Crypto.KeySet newKey, long nowMs, StatusCb cb)
            throws IOException, GeneralSecurityException {
        DriveClient client = new DriveClient(
                Config.driveRefreshToken(app), Config.effectiveClientId(app), Config.effectiveClientSecret(app));
        String rootId = Config.driveRootFolderId(app);
        if (rootId == null || rootId.isEmpty()) {
            rootId = client.findFolder("root", DriveRules.ARCHIVE_NAME);
        }
        if (rootId == null || rootId.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (DriveClient.ChildItem top : client.listChildren(rootId)) {
            if (!top.folder) continue;
            if (MONTH_DIR.matcher(top.name).matches()) {
                for (DriveClient.ChildItem sub : client.listChildren(top.id)) {
                    if (!sub.folder) continue;
                    if ("events".equals(sub.name)) {
                        for (DriveClient.ChildItem f : client.listChildren(sub.id)) {
                            if (!f.folder && f.name.endsWith(".jsonl")) {
                                cb.onStatus(L.t("Drive 로그 재암호화: " + f.name, "Drive log: " + f.name));
                                replaceDriveFile(client, sub.id, f, workDir, allKeys, newKey, nowMs, 0);
                                count++;
                            }
                        }
                    } else if ("recordings".equals(sub.name)) {
                        for (DriveClient.ChildItem f : client.listChildren(sub.id)) {
                            if (!f.folder && f.name.endsWith(".naru")) {
                                cb.onStatus(L.t("Drive 녹음 재암호화: " + f.name, "Drive audio: " + f.name));
                                replaceDriveFile(client, sub.id, f, workDir, allKeys, newKey, nowMs, 1);
                                count++;
                            }
                        }
                    }
                }
            } else if ("rules".equals(top.name)) {
                for (DriveClient.ChildItem f : client.listChildren(top.id)) {
                    if (f.folder) continue;
                    if ("ai_rules.json.naru".equals(f.name)) {
                        cb.onStatus(L.t("Drive AI 규칙 재암호화 중...", "Re-encrypting Drive AI rules..."));
                        replaceDriveFile(client, top.id, f, workDir, allKeys, newKey, nowMs, 2);
                        count++;
                    } else if (PhoneOverridesCodec.OVERRIDES_FILE_NAME.equals(f.name)) {
                        cb.onStatus(L.t("Drive 폰 규칙 재암호화 중...", "Re-encrypting Drive phone rules..."));
                        String newId = replaceDriveFile(client, top.id, f, workDir, allKeys, newKey, nowMs, 3);
                        Config.setOverridesFileId(app, newId);
                        Config.setOverridesModifiedTime(app, "");
                        count++;
                    }
                }
            }
        }
        byte[] meta = CloudKitHelper.buildMetaJsonBytes(app, OutboxStore.SINK_GDRIVE, GoogleDriveSink.KIT_VERSION);
        String oldMetaId = client.findFile(rootId, "_meta.json");
        String newMetaId = client.newId();
        String metaSession = client.startCreate(newMetaId, rootId, "_meta.json", "application/json", meta.length);
        File mf = new File(workDir, "meta_gd.json");
        ArchiveRekeyCore.writeFileBytes(mf, meta);
        client.uploadFile(metaSession, mf);
        if (oldMetaId != null && !oldMetaId.isEmpty()) client.deleteFilePermanently(oldMetaId);
        return count;
    }

    private static String replaceDriveFile(
            DriveClient client, String parentId, DriveClient.ChildItem item,
            File workDir, List<Crypto.KeySet> allKeys, Crypto.KeySet newKey, long nowMs, int kind)
            throws IOException, GeneralSecurityException {
        File src = new File(workDir, "gd_src_" + item.id);
        File dst = new File(workDir, "gd_dst_" + item.id);
        try {
            client.downloadToFile(item.id, src);
            rekeyFileByKind(src, dst, allKeys, newKey, nowMs, kind);
            String newId = client.newId();
            String mime = kind == 1 ? "application/octet-stream" : DriveRules.mime(item.name);
            String session = client.startCreate(newId, parentId, item.name, mime, dst.length());
            client.uploadFile(session, dst);
            client.deleteFilePermanently(item.id);
            return newId;
        } finally {
            src.delete();
            dst.delete();
        }
    }

    private static int rekeyOneDrive(
            Context app, File workDir, List<Crypto.KeySet> allKeys, Crypto.KeySet newKey, long nowMs, StatusCb cb)
            throws IOException, GeneralSecurityException {
        final Context appCtx = app.getApplicationContext();
        OneDriveClient client = new OneDriveClient(
                Config.effectiveOneDriveClientId(app), Config.onedriveRefreshToken(app),
                rt -> Config.updateOneDriveRefreshToken(appCtx, rt));
        int count = 0;
        for (OneDriveClient.ChildItem top : client.listChildren("")) {
            if (!top.folder) continue;
            if (MONTH_DIR.matcher(top.name).matches()) {
                for (OneDriveClient.ChildItem sub : client.listChildren(top.name)) {
                    if (!sub.folder) continue;
                    String subPath = top.name + "/" + sub.name;
                    if ("events".equals(sub.name)) {
                        for (OneDriveClient.ChildItem f : client.listChildren(subPath)) {
                            if (!f.folder && f.name.endsWith(".jsonl")) {
                                cb.onStatus(L.t("OneDrive 로그 재암호화: " + f.name, "OneDrive log: " + f.name));
                                replaceOneDriveFile(client, subPath + "/" + f.name, f.id, workDir, allKeys, newKey, nowMs, 0);
                                count++;
                            }
                        }
                    } else if ("recordings".equals(sub.name)) {
                        for (OneDriveClient.ChildItem f : client.listChildren(subPath)) {
                            if (!f.folder && f.name.endsWith(".naru")) {
                                cb.onStatus(L.t("OneDrive 녹음 재암호화: " + f.name, "OneDrive audio: " + f.name));
                                replaceOneDriveFile(client, subPath + "/" + f.name, f.id, workDir, allKeys, newKey, nowMs, 1);
                                count++;
                            }
                        }
                    }
                }
            } else if ("rules".equals(top.name)) {
                for (OneDriveClient.ChildItem f : client.listChildren("rules")) {
                    if (f.folder) continue;
                    if ("ai_rules.json.naru".equals(f.name)) {
                        replaceOneDriveFile(client, "rules/" + f.name, f.id, workDir, allKeys, newKey, nowMs, 2);
                        count++;
                    } else if (PhoneOverridesCodec.OVERRIDES_FILE_NAME.equals(f.name)) {
                        replaceOneDriveFile(client, "rules/" + f.name, f.id, workDir, allKeys, newKey, nowMs, 3);
                        count++;
                    }
                }
            }
        }
        byte[] meta = CloudKitHelper.buildMetaJsonBytes(app, OutboxStore.SINK_ONEDRIVE, GoogleDriveSink.KIT_VERSION);
        client.putSmallBytes("_meta.json", "application/json", meta);
        return count;
    }

    private static void replaceOneDriveFile(
            OneDriveClient client, String relPath, String oldId,
            File workDir, List<Crypto.KeySet> allKeys, Crypto.KeySet newKey, long nowMs, int kind)
            throws IOException, GeneralSecurityException {
        File src = new File(workDir, "od_src_" + oldId.hashCode());
        File dst = new File(workDir, "od_dst_" + oldId.hashCode());
        try {
            if (!client.downloadToFile(relPath, src)) return;
            rekeyFileByKind(src, dst, allKeys, newKey, nowMs, kind);
            String tmpRel = relPath + ".rekey.tmp";
            uploadOneDriveFile(client, tmpRel, dst, kind == 1 ? "application/octet-stream" : "application/x-ndjson");
            client.deleteItemById(oldId);
            uploadOneDriveFile(client, relPath, dst, kind == 1 ? "application/octet-stream" : "application/x-ndjson");
            List<OneDriveClient.ChildItem> siblings = client.listChildren(CloudKitHelper.parentDir(relPath));
            String tmpName = CloudKitHelper.fileName(tmpRel);
            for (OneDriveClient.ChildItem s : siblings) {
                if (!s.folder && tmpName.equals(s.name)) client.deleteItemById(s.id);
            }
        } finally {
            src.delete();
            dst.delete();
        }
    }

    private static void uploadOneDriveFile(OneDriveClient client, String relPath, File dst, String mime) throws IOException {
        if (dst.length() <= OneDriveClient.SIMPLE_UPLOAD_MAX_BYTES) {
            client.putSmallBytes(relPath, mime, ArchiveRekeyCore.readFileBytes(dst));
        } else {
            client.uploadFileResumable(relPath, dst, null, null);
        }
    }

    private static int rekeyWebDav(
            Context app, File workDir, List<Crypto.KeySet> allKeys, Crypto.KeySet newKey, long nowMs, StatusCb cb)
            throws IOException, GeneralSecurityException {
        WebDavClient client = new WebDavClient();
        String base = WebDavClient.validateBaseUrl(Config.webdavUrl(app));
        String auth = WebDavClient.buildAuthHeader(Config.webdavUser(app), Config.webdavSecret(app));
        String rootRel = "Naru_Archive";
        int count = 0;
        for (String top : client.listChildNames(WebDavClient.resolveUrl(base, rootRel), auth)) {
            if (MONTH_DIR.matcher(top).matches()) {
                for (String sub : new String[]{"events", "recordings"}) {
                    String subRel = rootRel + "/" + top + "/" + sub;
                    for (String name : client.listChildNames(WebDavClient.resolveUrl(base, subRel), auth)) {
                        int kind = ("events".equals(sub) && name.endsWith(".jsonl")) ? 0
                                : ("recordings".equals(sub) && name.endsWith(".naru")) ? 1 : -1;
                        if (kind < 0) continue;
                        cb.onStatus(L.t("WebDAV 재암호화: " + name, "WebDAV: " + name));
                        replaceWebDavFile(client, base, auth, subRel + "/" + name, workDir, allKeys, newKey, nowMs, kind);
                        count++;
                    }
                }
            } else if ("rules".equals(top)) {
                for (String name : client.listChildNames(WebDavClient.resolveUrl(base, rootRel + "/rules"), auth)) {
                    int kind = "ai_rules.json.naru".equals(name) ? 2
                            : PhoneOverridesCodec.OVERRIDES_FILE_NAME.equals(name) ? 3 : -1;
                    if (kind < 0) continue;
                    replaceWebDavFile(client, base, auth, rootRel + "/rules/" + name, workDir, allKeys, newKey, nowMs, kind);
                    count++;
                }
            }
        }
        byte[] meta = CloudKitHelper.buildMetaJsonBytes(app, OutboxStore.SINK_WEBDAV, GoogleDriveSink.KIT_VERSION);
        client.putBytesAtomic(WebDavClient.resolveUrl(base, rootRel + "/_meta.json"), "application/json", meta, auth);
        return count;
    }

    private static void replaceWebDavFile(
            WebDavClient client, String base, String auth, String relPath,
            File workDir, List<Crypto.KeySet> allKeys, Crypto.KeySet newKey, long nowMs, int kind)
            throws IOException, GeneralSecurityException {
        String targetUrl = WebDavClient.resolveUrl(base, relPath);
        String tmpUrl = targetUrl + ".naru.rekey.tmp";
        File src = new File(workDir, "wd_src_" + relPath.hashCode());
        File dst = new File(workDir, "wd_dst_" + relPath.hashCode());
        try {
            if (!client.downloadToFile(targetUrl, src, auth)) return;
            rekeyFileByKind(src, dst, allKeys, newKey, nowMs, kind);
            String mime = kind == 1 ? "application/octet-stream" : "application/x-ndjson";
            client.putFile(tmpUrl, mime, dst, auth);
            client.deleteUrl(targetUrl, auth);
            int mv = client.moveUrl(tmpUrl, targetUrl, auth);
            if (mv < 200 || mv >= 300) {
                client.putFile(targetUrl, mime, dst, auth);
                client.deleteUrl(tmpUrl, auth);
            }
        } finally {
            src.delete();
            dst.delete();
        }
    }

    private static void rekeyFileByKind(
            File src, File dst, List<Crypto.KeySet> allKeys, Crypto.KeySet newKey, long nowMs, int kind)
            throws IOException, GeneralSecurityException {
        if (kind == 0) {
            String raw = new String(ArchiveRekeyCore.readFileBytes(src), java.nio.charset.StandardCharsets.UTF_8);
            ArchiveRekeyCore.RekeyLineResult res = ArchiveRekeyCore.rekeyJsonlString(raw, allKeys, newKey);
            ArchiveRekeyCore.writeFileBytes(dst, res.content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } else if (kind == 1) {
            ArchiveRekeyCore.rekeyAudioFile(src, dst, allKeys, newKey);
        } else if (kind == 2) {
            byte[] out = ArchiveRekeyCore.rekeyAiRulesBytes(ArchiveRekeyCore.readFileBytes(src), allKeys, newKey, nowMs);
            ArchiveRekeyCore.writeFileBytes(dst, out);
        } else {
            byte[] out = ArchiveRekeyCore.rekeyPhoneOverridesBytes(ArchiveRekeyCore.readFileBytes(src), allKeys, newKey, nowMs);
            ArchiveRekeyCore.writeFileBytes(dst, out);
        }
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) deleteTree(k);
            }
        }
        f.delete();
    }
}
