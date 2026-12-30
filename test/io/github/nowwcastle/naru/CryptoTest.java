package io.github.nowwcastle.naru;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Map;

/**
 * Pure-Java unit and KAT tests for Crypto.java.
 * Zero android.* imports; executed with `java -ea`.
 */
public final class CryptoTest {

    private static final String KAT_KEY =
            "naru1_" + "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8";
    private static final String KAT_K_ENC_HEX =
            "6f9ca545fd86a390a7ed6da80e96deb57515a3b7d69ee562b3047fe75e96f2d9";
    private static final String KAT_K_MAC_HEX =
            "178193ea046352a5e0bb57a3bc655e6d987f90055831ae66ac29f34fff9c1c91";
    private static final String KAT_EVENT_ID =
            "1f376dc6222d3d3ba60b59b9b080f2397744b8e776ad61f1e66888917b588db6";
    private static final String KAT_LINE_ENVELOPE =
            "{\"v\":1,\"id\":\"1f376dc6222d3d3ba60b59b9b080f2397744b8e776ad61f1e66888917b588db6\","
                    + "\"ts_ms\":1798656312345,\"nonce\":\"EBESExQVFhcYGRob\","
                    + "\"ct\":\"NdV6zZcni0_ffmevLm_f8PpXoFlo7_rUbtOJEox7FtXl2oxjEsLQ0HfmizcdZZPYnzmR26Jg"
                    + "PnbqhlPVmmAn2W8JOc3t8py0HpWSvIipsttsZnqFRZPspTbdG3qiwdoExffBdtoo7aXgbuUrUxnTML3"
                    + "Fri0UcP4rNuG9CoZ3vnwBxYPP8v82fuvxwapw83RQlowX18DQR0myK8Zjh6PmsA8JK5IhU_51bBtY1KL"
                    + "DojxKxNLANT7AnR1AsWUXIozkRw_-Aj8AOV0WNPIaONtb969nQNFmXhcSHjvFvWkOC5xdPgZhFtjjXou"
                    + "0K3rcMVw_8kSYYkGwyYBfWMKB1y4zMb1WuWPsDb0CY2emwYIPiZ3hmlZ5I95HiQ\"}";
    private static final String KAT_STREAM_0_SHA256 =
            "c8824920bdd8bce3a8407b05b0a86f823b055e55c689c8b8efbb181002f748bc";
    private static final String KAT_STREAM_65636_SHA256 =
            "e38b2b081466bdf75ee6e20494f2a35d5cd0e5344b8aa66303ee25c7f327e91a";
    private static final String KAT_STREAM_131072_SHA256 =
            "66dadc1247af5858d2af881ed996a4bcd6a41f5d216aaa10e34b334fa388c8e5";

    public static void main(String[] args) throws Exception {
        testKeyGenerationAndValidation();
        testKatSubkeysAndId();
        testLineEnvelopeRoundtripAndTamper();
        testOneLineUnicodeEscaping();
        testStreamRoundtripAndFailureModes();
        maybeWriteInteropFixtures();
        System.out.println("CryptoTest: ALL PASSED");
    }

    private static void testKeyGenerationAndValidation() {
        String generated = Crypto.generateKey();
        assert generated.startsWith("naru1_") : "prefix";
        assert generated.length() == 49 : "length 49, got " + generated.length();
        assert Crypto.isValidKey(generated) : "generated key valid";

        Crypto.KeySet parsed = Crypto.parseKey(generated);
        assert parsed.masterKey().length == 32;
        assert parsed.kEnc().length == 32;
        assert parsed.kMac().length == 32;
        assert !Arrays.equals(parsed.kEnc(), parsed.kMac()) : "subkeys must differ";

        assert Crypto.isValidKey("  " + KAT_KEY + "  ") : "whitespace trim allowed";
        assert !Crypto.isValidKey(null) : "null rejected";
        assert !Crypto.isValidKey("") : "empty rejected";
        assert !Crypto.isValidKey("naru2_" + KAT_KEY.substring(6)) : "wrong prefix rejected";
        assert !Crypto.isValidKey(KAT_KEY + "A") : "wrong length rejected";
        assert !Crypto.isValidKey(KAT_KEY.substring(0, 48)) : "short length rejected";
        assert !Crypto.isValidKey(KAT_KEY.substring(0, 48) + "=") : "padded key rejected";

        // 32 bytes = 256 bits -> 43 base64url chars = 258 bits; last char encodes 4 data bits + 2 padding bits.
        // Changing final '8' (0b111100) to '9' (0b111101) sets a non-zero trailing bit.
        String nonCanonical = KAT_KEY.substring(0, 48) + "9";
        assert !Crypto.isValidKey(nonCanonical) : "non-canonical trailing bits rejected";
    }

    private static void testKatSubkeysAndId() throws Exception {
        byte[] raw = new byte[32];
        for (int i = 0; i < 32; i++) {
            raw[i] = (byte) i;
        }
        assert ("naru1_" + Crypto.b64urlNoPad(raw)).equals(KAT_KEY) : "KAT key encoding";

        Crypto.KeySet ks = Crypto.parseKey(KAT_KEY);
        assert Arrays.equals(raw, ks.masterKey());

        byte[] expectedEnc = Crypto.hmacSha256(raw, "naru:v1:subkey:enc".getBytes(StandardCharsets.UTF_8));
        byte[] expectedMac = Crypto.hmacSha256(raw, "naru:v1:subkey:mac".getBytes(StandardCharsets.UTF_8));
        assert Arrays.equals(expectedEnc, ks.kEnc()) : "K_enc mismatch";
        assert Arrays.equals(expectedMac, ks.kMac()) : "K_mac mismatch";
        assert KAT_K_ENC_HEX.equals(Crypto.hexLower(ks.kEnc())) : "KAT K_enc exact hex";
        assert KAT_K_MAC_HEX.equals(Crypto.hexLower(ks.kMac())) : "KAT K_mac exact hex";

        String identity = EventRules.canonicalIdentityNoti(
                "com.example.msg", "Project Room", "Alice", 1798656312345L, "Meeting at 3pm");
        String encId1 = Crypto.computeId(ks, identity, true);
        String encId2 = Crypto.computeId(ks, identity, true);
        String plainId = Crypto.computeId(null, identity, false);
        assert encId1.length() == 64 && encId1.equals(encId2) : "HMAC id deterministic";
        assert plainId.length() == 64 && !plainId.equals(encId1) : "encrypted vs plaintext id differ";

        byte[] digest = MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.UTF_8));
        assert Crypto.hexLower(digest).equals(plainId) : "plaintext id matches SHA-256";
    }

    private static void testLineEnvelopeRoundtripAndTamper() throws Exception {
        Crypto.KeySet ks = Crypto.parseKey(KAT_KEY);
        long tsMs = 1798656312345L;
        String identity = EventRules.canonicalIdentityNoti(
                "com.example.msg", "Room", "Alice", tsMs, "Hello");
        String id = Crypto.computeId(ks, identity, true);
        String innerJson = MiniJson.obj(
                "ts_ms", Long.valueOf(tsMs),
                "iso_time", "2026-12-30T18:45:12.345+09:00",
                "kind", "noti",
                "pkg", "com.example.msg",
                "app", "Example",
                "channel_id", "ch",
                "category", "msg",
                "conversation_key", "Room",
                "sender", "Alice",
                "title", "Room",
                "body", "Hello",
                "tag", "unclassified",
                "masked", Boolean.FALSE
        );

        byte[] fixedNonce = new byte[12];
        for (int i = 0; i < 12; i++) {
            fixedNonce[i] = (byte) (0x10 + i);
        }
        assert KAT_EVENT_ID.equals(id) : "KAT event id exact match";
        String katLine = Crypto.encryptLineWithNonce(ks, id, tsMs, innerJson, fixedNonce);
        assert KAT_LINE_ENVELOPE.equals(katLine) : "KAT line envelope exact match";
        assert !katLine.contains("\n") && !katLine.contains("\r") : "single line";
        assert Crypto.decryptLine(ks, katLine).equals(innerJson) : "KAT roundtrip";

        // Random nonce roundtrip
        String randLine = Crypto.encryptLine(ks, id, tsMs, innerJson);
        assert !randLine.equals(katLine) : "random nonce differs";
        assert Crypto.decryptLine(ks, randLine).equals(innerJson) : "random roundtrip";

        Map<String, Object> env = MiniJson.parseObject(katLine);
        String ct = MiniJson.str(env, "ct");
        String nonce = MiniJson.str(env, "nonce");

        // 1. Tamper ct
        char flippedCtChar = ct.charAt(0) == 'A' ? 'B' : 'A';
        String badCtLine = MiniJson.obj(
                "v", Integer.valueOf(1),
                "id", id,
                "ts_ms", Long.valueOf(tsMs),
                "nonce", nonce,
                "ct", flippedCtChar + ct.substring(1)
        );
        assertDecryptFails(ks, badCtLine, "tampered ct");

        // 2. Tamper id (AAD mismatch)
        String badId = (id.charAt(0) == 'a' ? 'b' : 'a') + id.substring(1);
        String badIdLine = MiniJson.obj(
                "v", Integer.valueOf(1),
                "id", badId,
                "ts_ms", Long.valueOf(tsMs),
                "nonce", nonce,
                "ct", ct
        );
        assertDecryptFails(ks, badIdLine, "tampered id");

        // 3. Tamper ts_ms (AAD mismatch)
        String badTsLine = MiniJson.obj(
                "v", Integer.valueOf(1),
                "id", id,
                "ts_ms", Long.valueOf(tsMs + 1L),
                "nonce", nonce,
                "ct", ct
        );
        assertDecryptFails(ks, badTsLine, "tampered ts_ms");

        // 4. Tamper nonce
        char flippedNonceChar = nonce.charAt(0) == 'A' ? 'B' : 'A';
        String badNonceLine = MiniJson.obj(
                "v", Integer.valueOf(1),
                "id", id,
                "ts_ms", Long.valueOf(tsMs),
                "nonce", flippedNonceChar + nonce.substring(1),
                "ct", ct
        );
        assertDecryptFails(ks, badNonceLine, "tampered nonce");

        // Inner ts_ms mismatch with valid GCM tag
        String mismatchedInner = MiniJson.obj("ts_ms", Long.valueOf(tsMs + 999L), "body", "x");
        String mismatchedLine = Crypto.encryptLineWithNonce(ks, id, tsMs, mismatchedInner, fixedNonce);
        assertDecryptFails(ks, mismatchedLine, "inner ts_ms mismatch");
    }

    private static void testOneLineUnicodeEscaping() throws Exception {
        Crypto.KeySet ks = Crypto.parseKey(KAT_KEY);
        long tsMs = 1798656312345L;
        String id = Crypto.computeId(ks, "oneLine|test", true);
        String tricky = "line1\nline2\rline3\u0085line4\u2028line5\u2029end";
        String inner = MiniJson.obj("ts_ms", Long.valueOf(tsMs), "body", tricky);
        String one = MiniJson.oneLine(inner);
        assert one.indexOf('\n') < 0 && one.indexOf('\r') < 0 : "no CR/LF";
        assert one.indexOf('\u0085') < 0 : "no U+0085";
        assert one.indexOf('\u2028') < 0 : "no U+2028";
        assert one.indexOf('\u2029') < 0 : "no U+2029";

        String enc = Crypto.encryptLine(ks, id, tsMs, one);
        assert enc.indexOf('\n') < 0 && enc.indexOf('\u2028') < 0 && enc.indexOf('\u2029') < 0;
        String dec = Crypto.decryptLine(ks, enc);
        assert tricky.equals(MiniJson.str(MiniJson.parseObject(dec), "body"));
    }

    private static void testStreamRoundtripAndFailureModes() throws Exception {
        Crypto.KeySet ks = Crypto.parseKey(KAT_KEY);
        int[] sizes = new int[]{0, 100, 65536, 65636, 131072};
        for (int size : sizes) {
            byte[] plain = deterministicBytes(size);
            ByteArrayOutputStream encOut = new ByteArrayOutputStream();
            Crypto.encryptStream(ks, new ByteArrayInputStream(plain), encOut);
            byte[] enc = encOut.toByteArray();

            ByteArrayOutputStream decOut = new ByteArrayOutputStream();
            long decLen = Crypto.decryptStream(ks, new ByteArrayInputStream(enc), decOut);
            assert decLen == size : "decrypted length mismatch for size " + size;
            assert Arrays.equals(plain, decOut.toByteArray()) : "plaintext mismatch for size " + size;
        }

        // Fixed prefix multi-chunk stream KAT parity + failure mode tests
        byte[] prefix8 = new byte[]{0x20, 0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27};
        assert KAT_STREAM_0_SHA256.equals(sha256HexStream(ks, 0, prefix8)) : "KAT stream 0B";
        assert KAT_STREAM_131072_SHA256.equals(sha256HexStream(ks, 131072, prefix8)) : "KAT stream 131072B";

        byte[] plain2 = deterministicBytes(65636);
        ByteArrayOutputStream enc2Out = new ByteArrayOutputStream();
        Crypto.encryptStreamWithPrefix(ks, new ByteArrayInputStream(plain2), enc2Out, prefix8);
        byte[] enc2 = enc2Out.toByteArray();
        assert KAT_STREAM_65636_SHA256.equals(Crypto.hexLower(Crypto.sha256(enc2))) : "KAT stream 65636B";

        // Expected layout: 16B header + [4B len0 + (65536+16) ct0] + [4B len1 + (100+16) ct1]
        int chunk0FrameLen = 4 + 65536 + 16;
        int chunk1Offset = 16 + chunk0FrameLen;
        int chunk1FrameLen = 4 + 100 + 16;
        assert enc2.length == 16 + chunk0FrameLen + chunk1FrameLen : "unexpected frame layout";

        // 1. 1-byte tamper in ciphertext
        byte[] tampered = enc2.clone();
        tampered[16 + 4 + 10] ^= 0x01;
        assertStreamDecryptFails(ks, tampered, "1-byte tamper");

        // 2. Chunk swap (chunk 0 <-> chunk 1)
        byte[] swapped = new byte[enc2.length];
        System.arraycopy(enc2, 0, swapped, 0, 16);
        System.arraycopy(enc2, chunk1Offset, swapped, 16, chunk1FrameLen);
        System.arraycopy(enc2, 16, swapped, 16 + chunk1FrameLen, chunk0FrameLen);
        assertStreamDecryptFails(ks, swapped, "chunk swap");

        // 3. Final-chunk truncation (drop last chunk or truncate last byte)
        byte[] truncatedLastByte = Arrays.copyOf(enc2, enc2.length - 1);
        assertStreamDecryptFails(ks, truncatedLastByte, "final-chunk 1B truncation");
        byte[] truncatedWholeFinalChunk = Arrays.copyOf(enc2, chunk1Offset);
        assertStreamDecryptFails(ks, truncatedWholeFinalChunk, "final-chunk dropped (isFinal=0)");

        // 4. Trailing-byte append
        byte[] appended = Arrays.copyOf(enc2, enc2.length + 5);
        appended[enc2.length] = 0x00;
        appended[enc2.length + 1] = 0x00;
        appended[enc2.length + 2] = 0x00;
        appended[enc2.length + 3] = 0x10;
        appended[enc2.length + 4] = 0x7F;
        assertStreamDecryptFails(ks, appended, "trailing-byte append");
    }

    private static void maybeWriteInteropFixtures() throws Exception {
        String dir = System.getProperty("naru.interop.dir");
        if (dir == null || dir.trim().isEmpty()) {
            dir = System.getenv("NARU_INTEROP_DIR");
        }
        if (dir == null || dir.trim().isEmpty()) {
            return;
        }
        File outDir = new File(dir.trim());
        if (!outDir.exists() && !outDir.mkdirs()) {
            throw new IllegalStateException("Cannot create interop dir: " + outDir);
        }
        String keyStr = Crypto.generateKey();
        Crypto.KeySet ks = Crypto.parseKey(keyStr);

        writeBytes(new File(outDir, "key.txt"), keyStr.getBytes(StandardCharsets.UTF_8));

        long ts1 = 1798656312345L;
        long ts2 = 1798656399000L;
        String id1 = Crypto.computeId(ks, EventRules.canonicalIdentityNoti("com.example.chat", "r1", "Alice", ts1, "Live Java line 1\u2028next"), true);
        String inner1 = MiniJson.obj(
                "ts_ms", Long.valueOf(ts1),
                "iso_time", "2026-12-30T18:45:12.345+09:00",
                "kind", "noti",
                "pkg", "com.example.chat",
                "app", "ChatApp",
                "channel_id", "msg",
                "category", "msg",
                "conversation_key", "r1",
                "sender", "Alice",
                "title", "r1",
                "body", "Live Java line 1\u2028next",
                "tag", "unclassified",
                "masked", Boolean.FALSE
        );
        String id2 = Crypto.computeId(ks, EventRules.canonicalIdentitySms("+10000000001", ts2, "SMS body"), true);
        String inner2 = MiniJson.obj(
                "ts_ms", Long.valueOf(ts2),
                "iso_time", "2026-12-30T18:46:39.000+09:00",
                "kind", "sms",
                "pkg", "",
                "app", "SMS",
                "channel_id", "sms",
                "category", "msg",
                "conversation_key", "+10000000001",
                "sender", "+10000000001",
                "title", "+10000000001",
                "body", "SMS body",
                "tag", "unclassified",
                "masked", Boolean.FALSE
        );
        String jsonl = Crypto.encryptLine(ks, id1, ts1, inner1) + "\n"
                + Crypto.encryptLine(ks, id2, ts2, inner2) + "\n";
        writeBytes(new File(outDir, "live_events.jsonl"), jsonl.getBytes(StandardCharsets.UTF_8));

        int[] fixtureSizes = new int[]{65636, 131072};
        for (int size : fixtureSizes) {
            byte[] plain = deterministicBytes(size);
            writeBytes(new File(outDir, "plain_" + size + ".bin"), plain);
            try (FileOutputStream fos = new FileOutputStream(new File(outDir, "audio_" + size + ".m4a.naru"))) {
                Crypto.encryptStream(ks, new ByteArrayInputStream(plain), fos);
            }
        }
    }

    private static String sha256HexStream(Crypto.KeySet ks, int size, byte[] prefix8) throws Exception {
        byte[] plain = deterministicBytes(size);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Crypto.encryptStreamWithPrefix(ks, new ByteArrayInputStream(plain), out, prefix8);
        return Crypto.hexLower(Crypto.sha256(out.toByteArray()));
    }

    private static void writeBytes(File f, byte[] data) throws Exception {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(data);
        }
    }

    private static byte[] deterministicBytes(int len) {
        byte[] b = new byte[len];
        for (int i = 0; i < len; i++) {
            b[i] = (byte) ((i * 31 + 7) & 0xFF);
        }
        return b;
    }

    private static void assertDecryptFails(Crypto.KeySet ks, String line, String label) {
        try {
            Crypto.decryptLine(ks, line);
            throw new AssertionError("Expected failure for " + label);
        } catch (GeneralSecurityException | IllegalArgumentException expected) {
            // Expected
        }
    }

    private static void assertStreamDecryptFails(Crypto.KeySet ks, byte[] data, String label) {
        try {
            Crypto.decryptStream(ks, new ByteArrayInputStream(data), new ByteArrayOutputStream());
            throw new AssertionError("Expected stream failure for " + label);
        } catch (Exception expected) {
            // Expected
        }
    }
}
