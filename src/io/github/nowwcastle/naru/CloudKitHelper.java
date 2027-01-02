package io.github.nowwcastle.naru;

import android.content.Context;
import android.net.Uri;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Shared fail-closed cache, asset kit, override merge, and audio staging helpers
 * for secondary cloud sinks (OneDriveSink, WebDavSink).
 */
final class CloudKitHelper {

    static final long OVERRIDES_PULL_TTL_MS = 6L * 3600_000L;

    interface RemoteReader {
        byte[] download(String relPath) throws IOException;
    }

    private CloudKitHelper() {}

    static byte[] readAssetBytes(Context c, String assetPath) throws IOException {
        try (InputStream in = c.getApplicationContext().getAssets().open(assetPath);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16 * 1024];
            int r;
            while ((r = in.read(buf)) >= 0) {
                if (r > 0) {
                    bos.write(buf, 0, r);
                }
            }
            return bos.toByteArray();
        }
    }

    static byte[] buildMetaJsonBytes(Context c, String connector, int kitVersion) {
        String kfp = "";
        try {
            kfp = PhoneOverridesCodec.keyFingerprint(Config.getKeySet(c));
        } catch (Exception ignored) {
            kfp = "";
        }
        String json = MiniJson.obj(
                "format_version", Integer.valueOf(1),
                "kit_version", Integer.valueOf(kitVersion),
                "connector", connector == null ? "" : connector,
                "kfp", kfp,
                "updated_ms", Long.valueOf(System.currentTimeMillis()));
        return (json + "\n").getBytes(StandardCharsets.UTF_8);
    }

    static byte[] buildEmptyOverridesStub(Context c) throws IOException {
        try {
            Crypto.KeySet keys = Config.getKeySet(c);
            long now = System.currentTimeMillis();
            String inner = MiniJson.obj("ts_ms", Long.valueOf(now), "rev", Long.valueOf(0L),
                    "entries", new java.util.ArrayList<Object>());
            String env = Crypto.encryptLine(keys, PhoneOverridesCodec.OVERRIDES_EVENT_ID, now, inner);
            return (env + "\n").getBytes(StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IOException("Failed to build phone_overrides stub", e);
        }
    }

    static File sinkCacheFile(Context c, String sinkId, String dayKey) {
        File dir = new File(new File(c.getApplicationContext().getFilesDir(), "sink_cache"), sinkId);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return new File(dir, dayKey + ".jsonl");
    }

    static String loadOrHydrateDay(
            Context c, String sinkId, String dayKey, String relPath, RemoteReader reader) throws IOException {
        File f = sinkCacheFile(c, sinkId, dayKey);
        if (f.isFile()) {
            try (FileInputStream fis = new FileInputStream(f);
                 ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[16 * 1024];
                int r;
                while ((r = fis.read(buf)) >= 0) {
                    if (r > 0) {
                        bos.write(buf, 0, r);
                    }
                }
                return bos.toString("UTF-8");
            }
        }
        byte[] remote = reader.download(relPath);
        return remote == null ? "" : new String(remote, StandardCharsets.UTF_8);
    }

    static void saveDayCacheAtomic(Context c, String sinkId, String dayKey, String content) throws IOException {
        File target = sinkCacheFile(c, sinkId, dayKey);
        File tmp = new File(target.getParentFile(), dayKey + ".jsonl.tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp, false)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.getFD().sync();
        }
        if (!tmp.renameTo(target)) {
            if (target.exists()) {
                target.delete();
            }
            if (!tmp.renameTo(target)) {
                tmp.delete();
                throw new IOException("Failed to persist sink day cache: " + target.getName());
            }
        }
    }

    static String mergeNewEventLines(String existingJsonl, List<OutboxStore.EventRow> rows) {
        String base = existingJsonl == null ? "" : existingJsonl;
        Set<String> seen = new HashSet<String>();
        for (String ln : base.split("\n")) {
            String trimmed = ln.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                Map<String, Object> obj = MiniJson.parseObject(trimmed);
                String id = MiniJson.str(obj, "id", "");
                if (!id.isEmpty()) {
                    seen.add(id);
                }
            } catch (IllegalArgumentException ignored) {
                // Keep opaque/legacy lines intact.
            }
        }
        StringBuilder sb = new StringBuilder(base);
        if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') {
            sb.append('\n');
        }
        for (OutboxStore.EventRow r : rows) {
            if (r.id != null && !r.id.isEmpty() && !seen.add(r.id)) {
                continue;
            }
            String ln = r.driveLine == null ? "" : r.driveLine.trim();
            if (!ln.isEmpty()) {
                sb.append(ln).append('\n');
            }
        }
        return sb.toString();
    }

    static Map<String, List<OutboxStore.EventRow>> groupByDay(List<OutboxStore.EventRow> rows) {
        Map<String, List<OutboxStore.EventRow>> byDay = new LinkedHashMap<String, List<OutboxStore.EventRow>>();
        for (OutboxStore.EventRow r : rows) {
            List<OutboxStore.EventRow> list = byDay.get(r.dayKey);
            if (list == null) {
                list = new java.util.ArrayList<OutboxStore.EventRow>();
                byDay.put(r.dayKey, list);
            }
            list.add(r);
        }
        return byDay;
    }

    static void clearSinkCache(Context c, String sinkId) {
        if (c == null || sinkId == null || sinkId.isEmpty()) {
            return;
        }
        File dir = new File(new File(c.getApplicationContext().getFilesDir(), "sink_cache"), sinkId);
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                f.delete();
            }
        }
        dir.delete();
    }

    static void applyRemoteOverridesBytes(Context c, byte[] raw) {
        if (raw == null || raw.length == 0) {
            return;
        }
        try {
            Crypto.KeySet keys = Config.getKeySet(c);
            PhoneOverridesCodec.OverridesDoc doc = PhoneOverridesCodec.parseEncryptedBytes(keys, raw);
            if (doc.rev >= Config.overridesRev(c)) {
                OutboxStore.get(c).replaceRemoteOverrides(doc.toActiveOverrideMap(), System.currentTimeMillis());
                Config.setOverridesRev(c, doc.rev);
            }
        } catch (Exception ignored) {
            // Never disrupt uploads or wipe local rules on corrupt/mismatched secondary override pulls.
        }
    }

    static File stageAudioFile(Context c, String sinkId, OutboxStore.AudioUploadRow row, boolean encrypt)
            throws IOException {
        Uri uri = Uri.parse(row.docUri);
        SafAudioCollector.DocMeta meta = SafAudioCollector.queryDocMeta(c, uri);
        long now = System.currentTimeMillis();
        if (meta == null || meta.size <= 0L || meta.mtimeMs <= 0L
                || (now - meta.mtimeMs) < EventRules.STABLE_AGE_MS
                || meta.size != row.size || meta.mtimeMs != row.mtimeMs) {
            throw new DriveException(DriveException.LOCAL, "Audio source changed or still stabilizing", 10_000L);
        }
        File dir = new File(new File(c.getApplicationContext().getFilesDir(), "audio_staging"), sinkId);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        String hash = Crypto.hexLower(Crypto.sha256(row.docUri.getBytes(StandardCharsets.UTF_8)));
        File out = new File(dir, hash + (encrypt ? ".naru" : ".raw"));
        File tmp = new File(dir, out.getName() + ".tmp");
        try (InputStream in = c.getApplicationContext().getContentResolver().openInputStream(uri);
             FileOutputStream fos = new FileOutputStream(tmp, false)) {
            if (in == null) {
                throw new DriveException(DriveException.LOCAL, "Cannot open SAF audio stream", 0L);
            }
            if (encrypt) {
                Crypto.encryptStream(Config.getKeySet(c), in, fos);
            } else {
                byte[] buf = new byte[65536];
                int r;
                while ((r = in.read(buf)) >= 0) {
                    if (r > 0) {
                        fos.write(buf, 0, r);
                    }
                }
            }
        } catch (Exception e) {
            tmp.delete();
            if (e instanceof IOException) {
                throw (IOException) e;
            }
            throw new IOException("Audio staging failed", e);
        }
        if (out.exists()) {
            out.delete();
        }
        if (!tmp.renameTo(out)) {
            tmp.delete();
            throw new IOException("Failed to finalize staged audio file");
        }
        return out;
    }

    static String fileName(String relPath) {
        if (relPath == null) {
            return "audio.m4a";
        }
        String norm = relPath.replace('\\', '/');
        int slash = norm.lastIndexOf('/');
        return slash < 0 ? norm : norm.substring(slash + 1);
    }

    static String parentDir(String relPath) {
        String norm = relPath.replace('\\', '/');
        int slash = norm.lastIndexOf('/');
        return slash <= 0 ? "" : norm.substring(0, slash);
    }
}
