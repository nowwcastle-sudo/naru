package io.github.nowwcastle.naru;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.regex.Pattern;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Pure-Java cryptography for Naru v2.0 (AES-256-GCM line envelopes & 64KB chunked streams,
 * HMAC-SHA256 subkey separation and blind IDs). Zero android.* or org.json.* dependencies.
 */
public final class Crypto {

    public static final String KEY_PREFIX = "naru1_";
    public static final int KEY_BYTES = 32;
    public static final int NONCE_BYTES = 12;
    public static final int GCM_TAG_BITS = 128;
    public static final int GCM_TAG_BYTES = 16;
    public static final int BLOB_CHUNK_SIZE = 65_536;
    public static final int BLOB_NONCE_PREFIX_BYTES = 8;
    public static final byte[] BLOB_MAGIC = "NARUENC1".getBytes(StandardCharsets.US_ASCII);

    private static final Pattern KEY_PATTERN = Pattern.compile("^naru1_[A-Za-z0-9_-]{43}$");
    private static final byte[] SUBKEY_ENC_INFO = "naru:v1:subkey:enc".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SUBKEY_MAC_INFO = "naru:v1:subkey:mac".getBytes(StandardCharsets.UTF_8);
    private static final SecureRandom RNG = new SecureRandom();
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private Crypto() {}

    public static final class KeySet {
        private final byte[] masterKey;
        private final byte[] kEnc;
        private final byte[] kMac;
        private final String encoded;

        KeySet(byte[] masterKey, byte[] kEnc, byte[] kMac, String encoded) {
            this.masterKey = masterKey.clone();
            this.kEnc = kEnc.clone();
            this.kMac = kMac.clone();
            this.encoded = encoded;
        }

        public byte[] masterKey() {
            return masterKey.clone();
        }

        public byte[] kEnc() {
            return kEnc.clone();
        }

        public byte[] kMac() {
            return kMac.clone();
        }

        public String encoded() {
            return encoded;
        }
    }

    public static String generateKey() {
        byte[] master = new byte[KEY_BYTES];
        RNG.nextBytes(master);
        return KEY_PREFIX + b64urlNoPad(master);
    }

    public static boolean isValidKey(String raw) {
        try {
            parseKey(raw);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public static KeySet parseKey(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("NARU_KEY is null");
        }
        String trimmed = raw.trim();
        if (!KEY_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Invalid NARU_KEY format");
        }
        String suffix = trimmed.substring(KEY_PREFIX.length());
        byte[] master;
        try {
            master = Base64.getUrlDecoder().decode(suffix);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid Base64URL in NARU_KEY", e);
        }
        if (master.length != KEY_BYTES) {
            throw new IllegalArgumentException("NARU_KEY must decode to 32 bytes");
        }
        if (!b64urlNoPad(master).equals(suffix)) {
            throw new IllegalArgumentException("Non-canonical Base64URL trailing bits in NARU_KEY");
        }
        byte[] kEnc = hmacSha256(master, SUBKEY_ENC_INFO);
        byte[] kMac = hmacSha256(master, SUBKEY_MAC_INFO);
        return new KeySet(master, kEnc, kMac, trimmed);
    }

    public static String computeId(KeySet key, String canonicalIdentity, boolean encrypted) {
        String input = canonicalIdentity == null ? "" : canonicalIdentity;
        byte[] msg = input.getBytes(StandardCharsets.UTF_8);
        if (encrypted) {
            if (key == null) {
                throw new IllegalArgumentException("KeySet required for encrypted ID computation");
            }
            return hexLower(hmacSha256(key.kMac, msg));
        }
        return hexLower(sha256(msg));
    }

    public static String encryptLine(KeySet key, String id, long tsMs, String innerJson) {
        byte[] nonce = new byte[NONCE_BYTES];
        RNG.nextBytes(nonce);
        return encryptLineWithNonce(key, id, tsMs, innerJson, nonce);
    }

    static String encryptLineWithNonce(KeySet key, String id, long tsMs, String innerJson, byte[] nonce12) {
        if (key == null) {
            throw new IllegalArgumentException("KeySet is null");
        }
        if (id == null || id.isEmpty()) {
            throw new IllegalArgumentException("Event id is empty");
        }
        if (innerJson == null) {
            throw new IllegalArgumentException("innerJson is null");
        }
        if (nonce12 == null || nonce12.length != NONCE_BYTES) {
            throw new IllegalArgumentException("Nonce must be 12 bytes");
        }
        byte[] aad = lineAad(id, tsMs);
        byte[] pt = innerJson.getBytes(StandardCharsets.UTF_8);
        byte[] ct;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key.kEnc, "AES"), new GCMParameterSpec(GCM_TAG_BITS, nonce12));
            cipher.updateAAD(aad);
            ct = cipher.doFinal(pt);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-256-GCM encryption failed", e);
        }
        String json = MiniJson.obj(
                "v", Integer.valueOf(1),
                "id", id,
                "ts_ms", Long.valueOf(tsMs),
                "nonce", b64urlNoPad(nonce12),
                "ct", b64urlNoPad(ct)
        );
        return MiniJson.oneLine(json);
    }

    public static String decryptLine(KeySet key, String jsonLine) throws GeneralSecurityException {
        if (key == null) {
            throw new IllegalArgumentException("KeySet is null");
        }
        Map<String, Object> env = MiniJson.parseObject(jsonLine);
        Object vObj = env.get("v");
        if (!(vObj instanceof Long) || ((Long) vObj).longValue() != 1L) {
            throw new IllegalArgumentException("Unsupported envelope version");
        }
        if (env.containsKey("encrypted")) {
            throw new IllegalArgumentException("Line is marked plaintext, not encrypted envelope");
        }
        String id = MiniJson.str(env, "id");
        Object tsObj = env.get("ts_ms");
        String nonceStr = MiniJson.str(env, "nonce");
        String ctStr = MiniJson.str(env, "ct");
        if (id == null || id.isEmpty() || !(tsObj instanceof Long) || nonceStr == null || ctStr == null) {
            throw new IllegalArgumentException("Missing required envelope fields");
        }
        long tsMs = ((Long) tsObj).longValue();
        byte[] nonce = fromB64urlNoPad(nonceStr);
        if (nonce.length != NONCE_BYTES) {
            throw new IllegalArgumentException("Invalid nonce length: " + nonce.length);
        }
        byte[] ct = fromB64urlNoPad(ctStr);
        if (ct.length < GCM_TAG_BYTES) {
            throw new IllegalArgumentException("Ciphertext too short: " + ct.length);
        }
        byte[] aad = lineAad(id, tsMs);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key.kEnc, "AES"), new GCMParameterSpec(GCM_TAG_BITS, nonce));
        cipher.updateAAD(aad);
        byte[] pt = cipher.doFinal(ct);
        String innerStr = new String(pt, StandardCharsets.UTF_8);
        Map<String, Object> inner = MiniJson.parseObject(innerStr);
        Object innerTsObj = inner.get("ts_ms");
        if (!(innerTsObj instanceof Long) || ((Long) innerTsObj).longValue() != tsMs) {
            throw new AEADBadTagException("Inner ts_ms does not match envelope ts_ms");
        }
        return innerStr;
    }

    public static long encryptStream(KeySet key, InputStream in, OutputStream out) throws IOException {
        byte[] noncePrefix = new byte[BLOB_NONCE_PREFIX_BYTES];
        RNG.nextBytes(noncePrefix);
        return encryptStreamWithPrefix(key, in, out, noncePrefix);
    }

    static long encryptStreamWithPrefix(KeySet key, InputStream in, OutputStream out, byte[] noncePrefix8) throws IOException {
        if (key == null) {
            throw new IllegalArgumentException("KeySet is null");
        }
        if (in == null || out == null) {
            throw new IllegalArgumentException("Streams must not be null");
        }
        if (noncePrefix8 == null || noncePrefix8.length != BLOB_NONCE_PREFIX_BYTES) {
            throw new IllegalArgumentException("noncePrefix must be 8 bytes");
        }

        out.write(BLOB_MAGIC);
        out.write(noncePrefix8);
        long totalWritten = BLOB_MAGIC.length + BLOB_NONCE_PREFIX_BYTES;

        byte[] buf = new byte[BLOB_CHUNK_SIZE];
        int pendingByte = in.read();
        if (pendingByte == -1) {
            byte[] ct = encryptBlobChunk(key.kEnc, noncePrefix8, 0L, true, buf, 0);
            writeUint32Be(out, ct.length);
            out.write(ct);
            totalWritten += 4L + ct.length;
            out.flush();
            return totalWritten;
        }

        long chunkIdx = 0L;
        while (true) {
            buf[0] = (byte) pendingByte;
            int len = 1;
            while (len < BLOB_CHUNK_SIZE) {
                int r = in.read(buf, len, BLOB_CHUNK_SIZE - len);
                if (r < 0) {
                    break;
                }
                len += r;
            }
            pendingByte = (len == BLOB_CHUNK_SIZE) ? in.read() : -1;
            boolean isFinal = (pendingByte == -1);
            byte[] ct = encryptBlobChunk(key.kEnc, noncePrefix8, chunkIdx, isFinal, buf, len);
            writeUint32Be(out, ct.length);
            out.write(ct);
            totalWritten += 4L + ct.length;
            if (isFinal) {
                break;
            }
            if (chunkIdx >= 0xFFFFFFFFL) {
                throw new IOException("Blob chunk index overflow");
            }
            chunkIdx++;
        }
        out.flush();
        return totalWritten;
    }

    /**
     * Decrypts a NARUENC1 stream fail-closed. Callers writing to a file MUST delete
     * any partial output file if this method throws an exception.
     */
    public static long decryptStream(KeySet key, InputStream in, OutputStream out)
            throws IOException, GeneralSecurityException {
        if (key == null) {
            throw new IllegalArgumentException("KeySet is null");
        }
        if (in == null || out == null) {
            throw new IllegalArgumentException("Streams must not be null");
        }

        byte[] header = new byte[BLOB_MAGIC.length + BLOB_NONCE_PREFIX_BYTES];
        readExactOrEof(in, header, 0, header.length, "Truncated NARUENC1 header");
        for (int i = 0; i < BLOB_MAGIC.length; i++) {
            if (header[i] != BLOB_MAGIC[i]) {
                throw new GeneralSecurityException("Invalid NARUENC1 magic header");
            }
        }
        byte[] noncePrefix = Arrays.copyOfRange(header, BLOB_MAGIC.length, header.length);

        byte[] lenBuf = new byte[4];
        readExactOrEof(in, lenBuf, 0, 4, "Missing initial chunk length");

        long chunkIdx = 0L;
        long totalPlain = 0L;
        while (true) {
            long cipherLenUnsigned = ((lenBuf[0] & 0xFFL) << 24)
                    | ((lenBuf[1] & 0xFFL) << 16)
                    | ((lenBuf[2] & 0xFFL) << 8)
                    | (lenBuf[3] & 0xFFL);
            if (cipherLenUnsigned < GCM_TAG_BYTES || cipherLenUnsigned > BLOB_CHUNK_SIZE + GCM_TAG_BYTES) {
                throw new GeneralSecurityException("Invalid chunk cipher length: " + cipherLenUnsigned);
            }
            int cipherLen = (int) cipherLenUnsigned;
            byte[] ct = new byte[cipherLen];
            readExactOrEof(in, ct, 0, cipherLen, "Truncated encrypted chunk " + chunkIdx);

            int peek = in.read();
            boolean isFinal = (peek == -1);
            byte[] pt = decryptBlobChunk(key.kEnc, noncePrefix, chunkIdx, isFinal, ct);
            if (pt.length > 0) {
                out.write(pt);
                totalPlain += pt.length;
            }
            if (isFinal) {
                break;
            }
            if (chunkIdx >= 0xFFFFFFFFL) {
                throw new GeneralSecurityException("Blob chunk index overflow");
            }
            chunkIdx++;
            lenBuf[0] = (byte) peek;
            readExactOrEof(in, lenBuf, 1, 3, "Truncated chunk length header at chunk " + chunkIdx);
        }
        out.flush();
        return totalPlain;
    }

    /**
     * Re-encrypts a NARUENC1 stream chunk-by-chunk in RAM with a fresh random nonce prefix.
     * Zero plaintext audio bytes are written to disk; decrypted chunk buffers are zeroed after use.
     */
    public static long reencryptStream(KeySet decKey, KeySet encKey, InputStream in, OutputStream out)
            throws IOException, GeneralSecurityException {
        if (decKey == null || encKey == null) {
            throw new IllegalArgumentException("KeySet is null");
        }
        if (in == null || out == null) {
            throw new IllegalArgumentException("Streams must not be null");
        }
        byte[] header = new byte[BLOB_MAGIC.length + BLOB_NONCE_PREFIX_BYTES];
        readExactOrEof(in, header, 0, header.length, "Truncated NARUENC1 header");
        for (int i = 0; i < BLOB_MAGIC.length; i++) {
            if (header[i] != BLOB_MAGIC[i]) {
                throw new GeneralSecurityException("Invalid NARUENC1 magic header");
            }
        }
        byte[] inPrefix = Arrays.copyOfRange(header, BLOB_MAGIC.length, header.length);
        byte[] outPrefix = new byte[BLOB_NONCE_PREFIX_BYTES];
        RNG.nextBytes(outPrefix);
        out.write(BLOB_MAGIC);
        out.write(outPrefix);

        byte[] lenBuf = new byte[4];
        readExactOrEof(in, lenBuf, 0, 4, "Missing initial chunk length");
        long chunkIdx = 0L;
        long totalPlain = 0L;
        while (true) {
            long cipherLenUnsigned = ((lenBuf[0] & 0xFFL) << 24)
                    | ((lenBuf[1] & 0xFFL) << 16)
                    | ((lenBuf[2] & 0xFFL) << 8)
                    | (lenBuf[3] & 0xFFL);
            if (cipherLenUnsigned < GCM_TAG_BYTES || cipherLenUnsigned > BLOB_CHUNK_SIZE + GCM_TAG_BYTES) {
                throw new GeneralSecurityException("Invalid chunk cipher length: " + cipherLenUnsigned);
            }
            byte[] ct = new byte[(int) cipherLenUnsigned];
            readExactOrEof(in, ct, 0, ct.length, "Truncated encrypted chunk " + chunkIdx);
            int peek = in.read();
            boolean isFinal = (peek == -1);
            byte[] pt = decryptBlobChunk(decKey.kEnc, inPrefix, chunkIdx, isFinal, ct);
            try {
                byte[] newCt = encryptBlobChunk(encKey.kEnc, outPrefix, chunkIdx, isFinal, pt, pt.length);
                writeUint32Be(out, newCt.length);
                out.write(newCt);
                totalPlain += pt.length;
            } finally {
                Arrays.fill(pt, (byte) 0);
            }
            if (isFinal) {
                break;
            }
            if (chunkIdx >= 0xFFFFFFFFL) {
                throw new GeneralSecurityException("Blob chunk index overflow");
            }
            chunkIdx++;
            lenBuf[0] = (byte) peek;
            readExactOrEof(in, lenBuf, 1, 3, "Truncated chunk length header at chunk " + chunkIdx);
        }
        out.flush();
        return totalPlain;
    }

    static String b64urlNoPad(byte[] data) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }

    static byte[] fromB64urlNoPad(String s) {
        if (s == null || s.indexOf('=') >= 0) {
            throw new IllegalArgumentException("Invalid unpadded Base64URL input");
        }
        byte[] decoded = Base64.getUrlDecoder().decode(s);
        if (!b64urlNoPad(decoded).equals(s)) {
            throw new IllegalArgumentException("Non-canonical Base64URL input");
        }
        return decoded;
    }

    static String hexLower(byte[] data) {
        char[] out = new char[data.length * 2];
        for (int i = 0; i < data.length; i++) {
            int v = data[i] & 0xFF;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0F];
        }
        return new String(out);
    }

    static byte[] hmacSha256(byte[] key, byte[] msg) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(msg);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 failed", e);
        }
    }

    static byte[] sha256(byte[] msg) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(msg);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static byte[] lineAad(String id, long tsMs) {
        return ("naru:v1:" + id + ":" + tsMs).getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] blobNonce(byte[] prefix8, long chunkIdx) {
        byte[] nonce = new byte[NONCE_BYTES];
        System.arraycopy(prefix8, 0, nonce, 0, BLOB_NONCE_PREFIX_BYTES);
        nonce[8] = (byte) ((chunkIdx >>> 24) & 0xFFL);
        nonce[9] = (byte) ((chunkIdx >>> 16) & 0xFFL);
        nonce[10] = (byte) ((chunkIdx >>> 8) & 0xFFL);
        nonce[11] = (byte) (chunkIdx & 0xFFL);
        return nonce;
    }

    private static byte[] blobAad(long chunkIdx, boolean isFinal) {
        return ("naru-blob:v1:" + chunkIdx + ":" + (isFinal ? 1 : 0)).getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] encryptBlobChunk(
            byte[] kEnc,
            byte[] prefix8,
            long chunkIdx,
            boolean isFinal,
            byte[] buf,
            int len) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(kEnc, "AES"),
                    new GCMParameterSpec(GCM_TAG_BITS, blobNonce(prefix8, chunkIdx)));
            cipher.updateAAD(blobAad(chunkIdx, isFinal));
            return cipher.doFinal(buf, 0, len);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Blob chunk encryption failed", e);
        }
    }

    private static byte[] decryptBlobChunk(
            byte[] kEnc,
            byte[] prefix8,
            long chunkIdx,
            boolean isFinal,
            byte[] ct) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(kEnc, "AES"),
                new GCMParameterSpec(GCM_TAG_BITS, blobNonce(prefix8, chunkIdx)));
        cipher.updateAAD(blobAad(chunkIdx, isFinal));
        return cipher.doFinal(ct);
    }

    private static void writeUint32Be(OutputStream out, int val) throws IOException {
        out.write((val >>> 24) & 0xFF);
        out.write((val >>> 16) & 0xFF);
        out.write((val >>> 8) & 0xFF);
        out.write(val & 0xFF);
    }

    private static void readExactOrEof(InputStream in, byte[] dst, int off, int len, String msg)
            throws IOException {
        int read = 0;
        while (read < len) {
            int r = in.read(dst, off + read, len - read);
            if (r < 0) {
                throw new EOFException(msg);
            }
            read += r;
        }
    }
}
