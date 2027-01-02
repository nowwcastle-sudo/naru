package io.github.nowwcastle.naru;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

/**
 * Pure-Java unit tests for PhoneOverridesCodec and SmsDedup.
 * Zero android.* imports; executed with `java -ea`.
 */
public final class PhoneOverridesAndSmsDedupTest {

    public static void main(String[] args) throws Exception {
        testOverridesValidParseAndEnvelopeRoundtrip();
        testOverridesRejectsSizeAndCountLimits();
        testOverridesRejectsInvalidFieldsAndKeysAndTags();
        testOverridesRejectsProtectedIgnore();
        testKeyFingerprint();
        testSmsDedupWindowAndNormalization();
        testSmsDedupRingEvictionAndConcurrency();
        System.out.println("PhoneOverridesAndSmsDedupTest: ALL PASSED");
    }

    private static Map<String, Object> entry(String k, String t, long u, boolean d) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("k", k);
        m.put("t", t);
        m.put("u", Long.valueOf(u));
        m.put("d", Boolean.valueOf(d));
        return m;
    }

    private static void testOverridesValidParseAndEnvelopeRoundtrip() throws Exception {
        List<Map<String, Object>> entries = new ArrayList<Map<String, Object>>();
        entries.add(entry("com.shop.app|promo|Store", "promo", 100L, false));
        entries.add(entry("com.shop.app|*|*", "delivery", 200L, false));
        entries.add(entry("com.old.app|ch|Bot", "ignore", 300L, true));
        String json = MiniJson.obj(
                "ts_ms", Long.valueOf(1798656312345L),
                "rev", Long.valueOf(7L),
                "entries", entries
        );

        PhoneOverridesCodec.OverridesDoc doc = PhoneOverridesCodec.parseDecrypted(json);
        assert doc.tsMs == 1798656312345L;
        assert doc.rev == 7L;
        assert doc.entries.size() == 3;

        Map<String, String> active = doc.toActiveOverrideMap();
        assert active.size() == 2;
        assert "promo".equals(active.get("com.shop.app|promo|Store"));
        assert "delivery".equals(active.get("com.shop.app|*|*"));
        assert !active.containsKey("com.old.app|ch|Bot");

        // Encrypted envelope roundtrip
        Crypto.KeySet ks = Crypto.parseKey(Crypto.generateKey());
        String env = Crypto.encryptLine(ks, PhoneOverridesCodec.OVERRIDES_EVENT_ID, doc.tsMs, json);
        PhoneOverridesCodec.OverridesDoc decDoc = PhoneOverridesCodec.parseEnvelope(ks, env);
        assert decDoc.rev == 7L && decDoc.toActiveOverrideMap().size() == 2;

        PhoneOverridesCodec.OverridesDoc fromBytes =
                PhoneOverridesCodec.parseEncryptedBytes(ks, env.getBytes(StandardCharsets.UTF_8));
        assert fromBytes.rev == 7L;

        // Keyring fallback: pre-rotation overrides decrypt cleanly with [newKey, oldKey]
        Crypto.KeySet newKs = Crypto.parseKey(Crypto.generateKey());
        List<Crypto.KeySet> ring = new ArrayList<Crypto.KeySet>();
        ring.add(newKs);
        ring.add(ks);
        PhoneOverridesCodec.OverridesDoc fromRing =
                PhoneOverridesCodec.parseEncryptedBytesWithKeyring(ring, env.getBytes(StandardCharsets.UTF_8));
        assert fromRing.rev == 7L && fromRing.toActiveOverrideMap().size() == 2;

        // Active-key-only verification must reject overrides sealed under a retired/leaked key
        boolean oldKeyBlocked = false;
        try {
            PhoneOverridesCodec.parseEncryptedBytes(newKs, env.getBytes(StandardCharsets.UTF_8));
        } catch (javax.crypto.AEADBadTagException expected) {
            oldKeyBlocked = true;
        }
        assert oldKeyBlocked : "retired/leaked key overrides must be rejected when active key rotated";

        // Re-sealing the same overrides document under newKs must succeed cleanly
        String resealed = Crypto.encryptLine(newKs, PhoneOverridesCodec.OVERRIDES_EVENT_ID, doc.tsMs, json);
        PhoneOverridesCodec.OverridesDoc fromNewKey =
                PhoneOverridesCodec.parseEncryptedBytes(newKs, resealed.getBytes(StandardCharsets.UTF_8));
        assert fromNewKey.rev == 7L && fromNewKey.toActiveOverrideMap().size() == 2;

        // Unknown keyring must fail closed with AEADBadTagException
        Crypto.KeySet wrongKs = Crypto.parseKey(Crypto.generateKey());
        List<Crypto.KeySet> badRing = Collections.singletonList(wrongKs);
        boolean badRejected = false;
        try {
            PhoneOverridesCodec.parseEncryptedBytesWithKeyring(badRing, env.getBytes(StandardCharsets.UTF_8));
        } catch (javax.crypto.AEADBadTagException expected) {
            badRejected = true;
        }
        assert badRejected : "wrong keyring must throw AEADBadTagException";

        // Wrong envelope id rejected (replay protection)
        String wrongIdEnv = Crypto.encryptLine(ks, "not_phone_overrides", doc.tsMs, json);
        assertParseEnvelopeFails(ks, wrongIdEnv, "wrong envelope id");

        // Fail-closed safe helper
        assert PhoneOverridesCodec.safeActiveOverrides("{bad").isEmpty();
        assert PhoneOverridesCodec.safeActiveOverrides(null).isEmpty();
    }

    private static void testOverridesRejectsSizeAndCountLimits() {
        List<Map<String, Object>> over = new ArrayList<Map<String, Object>>(501);
        for (int i = 0; i < 501; i++) {
            over.add(entry("com.app" + i + "|ch|s", "chat", 1L, false));
        }
        String tooMany = MiniJson.obj("ts_ms", Long.valueOf(1L), "rev", Long.valueOf(0L), "entries", over);
        assertParseFails(tooMany, "501 entries");

        StringBuilder pad = new StringBuilder();
        for (int i = 0; i < PhoneOverridesCodec.MAX_BYTES; i++) {
            pad.append('a');
        }
        String tooBig = MiniJson.obj(
                "ts_ms", Long.valueOf(1L),
                "rev", Long.valueOf(0L),
                "entries", Collections.emptyList(),
                "pad", pad.toString()
        );
        assert tooBig.getBytes(StandardCharsets.UTF_8).length > PhoneOverridesCodec.MAX_BYTES;
        assertParseFails(tooBig, "> 64 KB payload");
    }

    private static void testOverridesRejectsInvalidFieldsAndKeysAndTags() {
        // Non-integer ts_ms / rev, negative rev
        assertParseFails("{\"ts_ms\":1.5,\"rev\":0,\"entries\":[]}", "float ts_ms");
        assertParseFails("{\"ts_ms\":1,\"rev\":1.2,\"entries\":[]}", "float rev");
        assertParseFails("{\"ts_ms\":1,\"rev\":-1,\"entries\":[]}", "negative rev");
        assertParseFails("{\"ts_ms\":1,\"rev\":0,\"entries\":{}}", "non-array entries");

        String[] badKeys = new String[]{
                "",
                "onlypkg",
                "pkg|ch",
                "pkg|ch|s|extra",
                "|ch|s",
                "   |ch|s",
                "com.*|ch|s",
                "com.app|ch*|s",
                "com.app|ch|s*",
                "com.app|c\nh|s",
                repeat('a', 253) + "|c|s"
        };
        for (String k : badKeys) {
            String json = MiniJson.obj(
                    "ts_ms", Long.valueOf(1L),
                    "rev", Long.valueOf(0L),
                    "entries", Collections.singletonList(entry(k, "chat", 1L, false))
            );
            assertParseFails(json, "bad key: " + k);
        }

        String[] badTags = new String[]{
                "",
                "UPPER",
                "bad tag",
                "bad.tag",
                repeat('t', 33)
        };
        for (String t : badTags) {
            String json = MiniJson.obj(
                    "ts_ms", Long.valueOf(1L),
                    "rev", Long.valueOf(0L),
                    "entries", Collections.singletonList(entry("com.app|ch|s", t, 1L, false))
            );
            assertParseFails(json, "bad tag: " + t);
        }

        // Missing or wrong-typed u / d
        assertParseFails("{\"ts_ms\":1,\"rev\":0,\"entries\":[{\"k\":\"com.a|c|s\",\"t\":\"chat\",\"u\":-1,\"d\":false}]}", "negative u");
        assertParseFails("{\"ts_ms\":1,\"rev\":0,\"entries\":[{\"k\":\"com.a|c|s\",\"t\":\"chat\",\"u\":1,\"d\":\"false\"}]}", "string d");
    }

    private static void testOverridesRejectsProtectedIgnore() {
        for (String pkg : EventRules.PROTECTED_IGNORE_PACKAGES) {
            String bad = MiniJson.obj(
                    "ts_ms", Long.valueOf(1L),
                    "rev", Long.valueOf(1L),
                    "entries", Collections.singletonList(entry(pkg + "|*|*", "ignore", 1L, false))
            );
            assertParseFails(bad, "protected ignore on " + pkg);

            // Non-ignore tags on protected packages are allowed
            String ok = MiniJson.obj(
                    "ts_ms", Long.valueOf(1L),
                    "rev", Long.valueOf(1L),
                    "entries", Collections.singletonList(entry(pkg + "|*|*", "otp", 1L, false))
            );
            PhoneOverridesCodec.OverridesDoc doc = PhoneOverridesCodec.parseDecrypted(ok);
            assert "otp".equals(doc.toActiveOverrideMap().get(pkg + "|*|*"));
        }
    }

    private static void testKeyFingerprint() {
        String katKey = "naru1_AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8";
        Crypto.KeySet ks = Crypto.parseKey(katKey);
        String kfp = PhoneOverridesCodec.keyFingerprint(ks);
        assert kfp.length() == 8 : "kfp length 8: " + kfp;
        String expected = Crypto.hexLower(
                Crypto.hmacSha256(ks.masterKey(), "naru:kfp:v1".getBytes(StandardCharsets.UTF_8))).substring(0, 8);
        assert expected.equals(kfp) : "kfp mismatch: " + kfp + " vs " + expected;
    }

    private static void testSmsDedupWindowAndNormalization() {
        SmsDedup.clearForTest();
        long base = 1_798_656_300_000L;
        SmsDedup.recordSms("010-1234-5678", "인증번호 123456\r\n입력", base);

        assert SmsDedup.isRecentSmsDuplicate("01012345678", "인증번호 123456 입력", base);
        assert SmsDedup.isRecentSmsDuplicate("010-1234-5678", "인증번호  123456 입력", base + 15_000L);
        assert SmsDedup.isRecentSmsDuplicate("010-1234-5678", "인증번호 123456 입력", base - 15_000L);
        assert !SmsDedup.isRecentSmsDuplicate("010-1234-5678", "인증번호 123456 입력", base + 15_001L);
        assert !SmsDedup.isRecentSmsDuplicate("010-1234-5678", "인증번호 123456 입력", base - 15_001L);

        // Different LMS/MMS/RCS body must NOT be suppressed
        assert !SmsDedup.isRecentSmsDuplicate("010-1234-5678", "장문 LMS 본문이 다른 메시지입니다", base);
        assert !SmsDedup.isRecentSmsDuplicate("010-9999-9999", "인증번호 123456 입력", base);

        // Non-digit sender normalized to trimmed lowercase
        SmsDedup.recordSms("  MyBank  ", "Alert message", base);
        assert SmsDedup.isRecentSmsDuplicate("mybank", "Alert message", base + 1_000L);
        assert !SmsDedup.isRecentSmsDuplicate("otherbank", "Alert message", base + 1_000L);

        // Empty body never matches
        SmsDedup.recordSms("010-1111-2222", "   ", base);
        assert !SmsDedup.isRecentSmsDuplicate("010-1111-2222", "", base);
    }

    private static void testSmsDedupRingEvictionAndConcurrency() throws Exception {
        SmsDedup.clearForTest();
        long base = 1_798_656_400_000L;
        for (int i = 0; i < 65; i++) {
            SmsDedup.recordSms("010-0000-" + (1000 + i), "msg-" + i, base);
        }
        assert !SmsDedup.isRecentSmsDuplicate("010-0000-1000", "msg-0", base) : "entry 0 should be evicted";
        assert SmsDedup.isRecentSmsDuplicate("010-0000-1001", "msg-1", base) : "entry 1 retained";
        assert SmsDedup.isRecentSmsDuplicate("010-0000-1064", "msg-64", base) : "entry 64 retained";

        // Quick concurrency smoke test
        SmsDedup.clearForTest();
        final CountDownLatch done = new CountDownLatch(4);
        final Throwable[] failure = new Throwable[1];
        for (int t = 0; t < 4; t++) {
            final int tid = t;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        for (int i = 0; i < 100; i++) {
                            String s = "010-2000-" + (1000 + tid);
                            String b = "t" + tid + "-m" + i;
                            SmsDedup.recordSms(s, b, base + i);
                            SmsDedup.isRecentSmsDuplicate(s, b, base + i);
                        }
                    } catch (Throwable ex) {
                        failure[0] = ex;
                    } finally {
                        done.countDown();
                    }
                }
            }).start();
        }
        done.await();
        if (failure[0] != null) {
            throw new AssertionError("Concurrent SmsDedup failure", failure[0]);
        }
    }

    private static void assertParseFails(String json, String label) {
        try {
            PhoneOverridesCodec.parseDecrypted(json);
            throw new AssertionError("Expected parse failure for " + label);
        } catch (IllegalArgumentException expected) {
            // Expected
        }
    }

    private static void assertParseEnvelopeFails(Crypto.KeySet ks, String env, String label) {
        try {
            PhoneOverridesCodec.parseEnvelope(ks, env);
            throw new AssertionError("Expected envelope failure for " + label);
        } catch (IllegalArgumentException | GeneralSecurityException expected) {
            // Expected
        }
    }

    private static String repeat(char c, int count) {
        StringBuilder sb = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            sb.append(c);
        }
        return sb.toString();
    }
}
