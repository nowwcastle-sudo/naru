package io.github.nowwcastle.naru;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.crypto.AEADBadTagException;

/**
 * Pure-Java autonomous archive re-encryption core (zero android.* or LLM dependencies).
 * Re-seals JSONL event logs, 64KB chunked NARUENC1 audio blobs (zero plaintext on disk),
 * ai_rules.json.naru, and phone_overrides.json.naru under a rotated key, and verifies
 * every output strictly with the new active key only.
 */
public final class ArchiveRekeyCore {

    public static final class RekeyLineResult {
        public final String content;
        public final int encryptedLines;
        public final int plaintextLines;

        public RekeyLineResult(String content, int encryptedLines, int plaintextLines) {
            this.content = content;
            this.encryptedLines = encryptedLines;
            this.plaintextLines = plaintextLines;
        }
    }

    private static final OutputStream NULL_OUT = new OutputStream() {
        @Override public void write(int b) {}
        @Override public void write(byte[] b, int off, int len) {}
    };

    private ArchiveRekeyCore() {}

    public static String decryptLineWithKeys(List<Crypto.KeySet> readKeys, String line)
            throws GeneralSecurityException {
        if (readKeys == null || readKeys.isEmpty()) {
            throw new IllegalArgumentException("readKeys is empty");
        }
        AEADBadTagException lastAuth = null;
        for (int i = 0; i < readKeys.size(); i++) {
            Crypto.KeySet k = readKeys.get(i);
            if (k == null) {
                continue;
            }
            try {
                return Crypto.decryptLine(k, line);
            } catch (AEADBadTagException e) {
                lastAuth = e;
            }
        }
        if (lastAuth != null) {
            throw lastAuth;
        }
        throw new IllegalArgumentException("No usable keys in readKeys");
    }

    public static RekeyLineResult rekeyJsonlString(
            String jsonl, List<Crypto.KeySet> readKeys, Crypto.KeySet newKey)
            throws GeneralSecurityException {
        if (newKey == null) {
            throw new IllegalArgumentException("newKey is null");
        }
        String src = jsonl == null ? "" : jsonl;
        String[] lines = src.split("\\r?\\n");
        StringBuilder out = new StringBuilder(src.length() + 128);
        int encCount = 0;
        int plainCount = 0;
        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            Map<String, Object> env = MiniJson.parseObject(trimmed);
            boolean hasCt = env.containsKey("ct");
            boolean hasNonce = env.containsKey("nonce");
            if (env.containsKey("encrypted")) {
                Object eFlag = env.get("encrypted");
                if (Boolean.FALSE.equals(eFlag) && !hasCt && !hasNonce) {
                    out.append(trimmed).append('\n');
                    plainCount++;
                    continue;
                }
                throw new IllegalArgumentException("Malformed plaintext/encrypted envelope");
            }
            Object vObj = env.get("v");
            if (!(vObj instanceof Long) || ((Long) vObj).longValue() != 1L || !hasCt || !hasNonce) {
                throw new IllegalArgumentException("Unsupported encrypted envelope line");
            }
            String id = MiniJson.str(env, "id", "");
            Object tsObj = env.get("ts_ms");
            if (id.isEmpty() || !(tsObj instanceof Long)) {
                throw new IllegalArgumentException("Encrypted envelope missing id or ts_ms");
            }
            long tsMs = ((Long) tsObj).longValue();
            String innerJson = decryptLineWithKeys(readKeys, trimmed);
            String sealed = Crypto.encryptLine(newKey, id, tsMs, innerJson);
            // Fail-closed round-trip verification with ONLY the new active key.
            Crypto.decryptLine(newKey, sealed);
            out.append(sealed).append('\n');
            encCount++;
        }
        return new RekeyLineResult(out.toString(), encCount, plainCount);
    }

    public static byte[] rekeyAiRulesBytes(
            byte[] raw, List<Crypto.KeySet> readKeys, Crypto.KeySet newKey, long nowMs)
            throws GeneralSecurityException {
        if (raw == null || raw.length == 0) {
            throw new IllegalArgumentException("Rulebook payload is empty");
        }
        String single = singleNonEmptyLine(new String(raw, StandardCharsets.UTF_8), "ai_rules");
        String innerStr = decryptLineWithKeys(readKeys, single);
        Map<String, Object> inner = MiniJson.parseObject(innerStr);
        Map<String, Object> rebuilt = new LinkedHashMap<String, Object>(inner);
        rebuilt.put("ts_ms", Long.valueOf(nowMs));
        if (!rebuilt.containsKey("version")) {
            rebuilt.put("version", Integer.valueOf(1));
        }
        String newInnerJson = MiniJson.oneLine(MiniJson.stringify(rebuilt));
        String newId = Crypto.computeId(newKey, "rules:v1:ai_rules", true);
        String sealed = Crypto.encryptLine(newKey, newId, nowMs, newInnerJson);
        Crypto.decryptLine(newKey, sealed);
        return (sealed + "\n").getBytes(StandardCharsets.UTF_8);
    }

    public static byte[] rekeyPhoneOverridesBytes(
            byte[] raw, List<Crypto.KeySet> readKeys, Crypto.KeySet newKey, long nowMs)
            throws GeneralSecurityException {
        PhoneOverridesCodec.OverridesDoc doc =
                PhoneOverridesCodec.parseEncryptedBytesWithKeyring(readKeys, raw);
        List<Object> serializedEntries = new ArrayList<Object>(doc.entries.size());
        for (int i = 0; i < doc.entries.size(); i++) {
            PhoneOverridesCodec.Entry e = doc.entries.get(i);
            Map<String, Object> em = new LinkedHashMap<String, Object>();
            em.put("k", e.key);
            em.put("t", e.tag);
            em.put("u", Long.valueOf(e.updatedMs));
            em.put("d", Boolean.valueOf(e.deleted));
            serializedEntries.add(em);
        }
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("ts_ms", Long.valueOf(nowMs));
        payload.put("rev", Long.valueOf(Math.max(0L, doc.rev) + 1L));
        payload.put("entries", serializedEntries);
        String innerJson = MiniJson.oneLine(MiniJson.stringify(payload));
        String sealed = Crypto.encryptLine(
                newKey, PhoneOverridesCodec.OVERRIDES_EVENT_ID, nowMs, innerJson);
        byte[] outBytes = (sealed + "\n").getBytes(StandardCharsets.UTF_8);
        PhoneOverridesCodec.parseEncryptedBytes(newKey, outBytes);
        return outBytes;
    }

    public static long rekeyAudioFile(
            File srcEnc, File dstEnc, List<Crypto.KeySet> readKeys, Crypto.KeySet newKey)
            throws IOException, GeneralSecurityException {
        if (srcEnc == null || !srcEnc.isFile()) {
            throw new IOException("Source audio file not found");
        }
        if (readKeys == null || readKeys.isEmpty() || newKey == null) {
            throw new IllegalArgumentException("Keys must not be empty");
        }
        AEADBadTagException lastAuth = null;
        for (int i = 0; i < readKeys.size(); i++) {
            Crypto.KeySet decKey = readKeys.get(i);
            if (decKey == null) {
                continue;
            }
            boolean ok = false;
            try {
                long totalPlain;
                try (InputStream fin = new BufferedInputStream(new FileInputStream(srcEnc));
                     FileOutputStream rawOut = new FileOutputStream(dstEnc, false);
                     BufferedOutputStream fout = new BufferedOutputStream(rawOut)) {
                    totalPlain = Crypto.reencryptStream(decKey, newKey, fin, fout);
                    fout.flush();
                    rawOut.getFD().sync();
                }
                // Verify output strictly with the NEW active key only (zero plaintext written to disk).
                try (InputStream vin = new BufferedInputStream(new FileInputStream(dstEnc))) {
                    Crypto.decryptStream(newKey, vin, NULL_OUT);
                }
                ok = true;
                return totalPlain;
            } catch (AEADBadTagException e) {
                lastAuth = e;
            } finally {
                if (!ok && dstEnc.exists()) {
                    dstEnc.delete();
                }
            }
        }
        if (lastAuth != null) {
            throw lastAuth;
        }
        throw new IllegalArgumentException("No usable keys in readKeys");
    }

    public static String singleNonEmptyLine(String text, String label) {
        String[] parts = (text == null ? "" : text).split("\\r?\\n");
        String found = null;
        for (int i = 0; i < parts.length; i++) {
            String s = parts[i].trim();
            if (s.isEmpty()) {
                continue;
            }
            if (found != null) {
                throw new IllegalArgumentException(label + " must contain exactly 1 encrypted line");
            }
            found = s;
        }
        if (found == null) {
            throw new IllegalArgumentException(label + " is empty");
        }
        return found;
    }

    public static boolean isEncryptedLine(String line) {
        if (line == null) {
            return false;
        }
        String trimmed = line.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        try {
            Map<String, Object> env = MiniJson.parseObject(trimmed);
            return !env.containsKey("encrypted") && env.containsKey("ct") && env.containsKey("nonce");
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    public static byte[] readFileBytes(File f) throws IOException {
        try (FileInputStream fis = new FileInputStream(f);
             java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(
                     (int) Math.min(Math.max(f.length(), 256L), 65536L))) {
            byte[] buf = new byte[16 * 1024];
            int r;
            while ((r = fis.read(buf)) >= 0) {
                if (r > 0) {
                    bos.write(buf, 0, r);
                }
            }
            return bos.toByteArray();
        }
    }

    public static void writeFileBytes(File f, byte[] data) throws IOException {
        try (FileOutputStream fos = new FileOutputStream(f, false)) {
            fos.write(data);
            fos.getFD().sync();
        }
    }
}
