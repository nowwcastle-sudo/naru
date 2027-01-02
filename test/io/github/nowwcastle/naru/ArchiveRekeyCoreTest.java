package io.github.nowwcastle.naru;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import javax.crypto.AEADBadTagException;

public final class ArchiveRekeyCoreTest {

    public static void main(String[] args) throws Exception {
        testRekeyJsonlAndRulesInvalidatesOldKey();
        testRekeyAudioMultiChunkZeroPlaintext();
        testWebDavPropfindChildParsing();
        System.out.println("ArchiveRekeyCoreTest PASS");
    }

    private static void testRekeyJsonlAndRulesInvalidatesOldKey() throws Exception {
        Crypto.KeySet oldKey = Crypto.parseKey(Crypto.generateKey());
        Crypto.KeySet newKey = Crypto.parseKey(Crypto.generateKey());
        List<Crypto.KeySet> ring = Arrays.asList(newKey, oldKey);
        long ts = 1798700000000L;

        String evOld = Crypto.encryptLine(oldKey, "ev1", ts, "{\"ts_ms\":" + ts + ",\"title\":\"Old\"}");
        String evNew = Crypto.encryptLine(newKey, "ev2", ts + 1000L, "{\"ts_ms\":" + (ts + 1000L) + ",\"title\":\"New\"}");
        String evPlain = "{\"v\":1,\"id\":\"ev3\",\"encrypted\":false,\"ts_ms\":" + (ts + 2000L) + ",\"title\":\"Plain\"}";
        String input = evOld + "\n" + evNew + "\n" + evPlain + "\n";

        ArchiveRekeyCore.RekeyLineResult res = ArchiveRekeyCore.rekeyJsonlString(input, ring, newKey);
        assert res.encryptedLines == 2 : "expected 2 encrypted lines, got " + res.encryptedLines;
        assert res.plaintextLines == 1 : "expected 1 plaintext line, got " + res.plaintextLines;

        String[] outLines = res.content.trim().split("\\n");
        assert outLines.length == 3;
        // Old leaked key must fail on both rekeyed encrypted lines.
        for (int i = 0; i < 2; i++) {
            boolean failed = false;
            try {
                Crypto.decryptLine(oldKey, outLines[i]);
            } catch (AEADBadTagException expected) {
                failed = true;
            }
            assert failed : "leaked old key must fail to decrypt rekeyed line " + i;
            String dec = Crypto.decryptLine(newKey, outLines[i]);
            assert dec.contains("ts_ms");
        }
        // Re-encrypted ciphertext for evOld must differ (fresh nonce).
        assert !outLines[0].equals(evOld);

        // AI Rules rekey
        String rulesInner = "{\"ts_ms\":" + ts + ",\"version\":1,\"applied_feedback_ids\":[\"f1\"],\"rules\":[{\"id\":\"r1\",\"tag\":\"health\"}]}";
        String rulesId = Crypto.computeId(oldKey, "rules:v1:ai_rules", true);
        byte[] oldRulesBytes = (Crypto.encryptLine(oldKey, rulesId, ts, rulesInner) + "\n").getBytes(StandardCharsets.UTF_8);
        byte[] newRulesBytes = ArchiveRekeyCore.rekeyAiRulesBytes(oldRulesBytes, ring, newKey, ts + 5000L);
        boolean oldRulesBlocked = false;
        try {
            Crypto.decryptLine(oldKey, new String(newRulesBytes, StandardCharsets.UTF_8).trim());
        } catch (AEADBadTagException expected) {
            oldRulesBlocked = true;
        }
        assert oldRulesBlocked : "old key must not decrypt rekeyed ai_rules";
        String newRulesPlain = Crypto.decryptLine(newKey, new String(newRulesBytes, StandardCharsets.UTF_8).trim());
        assert newRulesPlain.contains("health");

        // Phone overrides rekey increments rev and invalidates old key
        String poInner = "{\"ts_ms\":" + ts + ",\"rev\":4,\"entries\":[{\"k\":\"com.example.app|*|*\",\"t\":\"work\",\"u\":" + ts + ",\"d\":false}]}";
        byte[] oldPo = (Crypto.encryptLine(oldKey, PhoneOverridesCodec.OVERRIDES_EVENT_ID, ts, poInner) + "\n").getBytes(StandardCharsets.UTF_8);
        byte[] newPo = ArchiveRekeyCore.rekeyPhoneOverridesBytes(oldPo, ring, newKey, ts + 6000L);
        boolean oldPoBlocked = false;
        try {
            PhoneOverridesCodec.parseEncryptedBytes(oldKey, newPo);
        } catch (AEADBadTagException expected) {
            oldPoBlocked = true;
        }
        assert oldPoBlocked : "old key must not decrypt rekeyed phone_overrides";
        PhoneOverridesCodec.OverridesDoc parsed = PhoneOverridesCodec.parseEncryptedBytes(newKey, newPo);
        assert parsed.rev == 5L && parsed.toActiveOverrideMap().get("com.example.app|*|*").equals("work");
    }

    private static void testRekeyAudioMultiChunkZeroPlaintext() throws Exception {
        Crypto.KeySet oldKey = Crypto.parseKey(Crypto.generateKey());
        Crypto.KeySet newKey = Crypto.parseKey(Crypto.generateKey());
        byte[] plain = new byte[150_000]; // 3 NARUENC1 chunks (64K + 64K + 22K)
        for (int i = 0; i < plain.length; i++) {
            plain[i] = (byte) ((i * 31 + 17) & 0xFF);
        }
        File src = Files.createTempFile("naru-rekey-src-", ".naru").toFile();
        File dst = Files.createTempFile("naru-rekey-dst-", ".naru").toFile();
        try {
            ByteArrayOutputStream encOut = new ByteArrayOutputStream();
            Crypto.encryptStream(oldKey, new ByteArrayInputStream(plain), encOut);
            ArchiveRekeyCore.writeFileBytes(src, encOut.toByteArray());

            long total = ArchiveRekeyCore.rekeyAudioFile(src, dst, Arrays.asList(newKey, oldKey), newKey);
            assert total == plain.length : "expected " + plain.length + ", got " + total;

            // Old key must fail to decrypt rekeyed audio.
            byte[] dstBytes = ArchiveRekeyCore.readFileBytes(dst);
            boolean oldAudioBlocked = false;
            try {
                Crypto.decryptStream(oldKey, new ByteArrayInputStream(dstBytes), new ByteArrayOutputStream());
            } catch (AEADBadTagException expected) {
                oldAudioBlocked = true;
            }
            assert oldAudioBlocked : "old key must fail on rekeyed audio";

            // New key alone must recover exact plaintext bytes.
            ByteArrayOutputStream decOut = new ByteArrayOutputStream();
            Crypto.decryptStream(newKey, new ByteArrayInputStream(dstBytes), decOut);
            assert Arrays.equals(plain, decOut.toByteArray()) : "audio plaintext mismatch after rekey";
        } finally {
            src.delete();
            dst.delete();
        }
    }

    private static void testWebDavPropfindChildParsing() {
        String xml = "<?xml version=\"1.0\"?><D:multistatus xmlns:D=\"DAV:\">"
                + "<D:response><D:href>/dav/Naru_Archive/</D:href></D:response>"
                + "<D:response><D:href>/dav/Naru_Archive/2027-01/</D:href></D:response>"
                + "<D:response><D:href>https://nas.example.com/dav/Naru_Archive/rules/</D:href></D:response>"
                + "<D:response><D:href>/dav/Naru_Archive/_meta.json</D:href></D:response>"
                + "<D:response><D:href>/dav/Naru_Archive/2027-01/events/2027-01-01.jsonl</D:href></D:response>"
                + "</D:multistatus>";
        List<String> kids = WebDavClient.parsePropfindChildNames(xml, "/dav/Naru_Archive/");
        assert kids.contains("2027-01") : "missing 2027-01: " + kids;
        assert kids.contains("rules") : "missing rules: " + kids;
        assert kids.contains("_meta.json") : "missing _meta.json: " + kids;
        assert !kids.contains("Naru_Archive") : "self directory leaked: " + kids;
        assert kids.size() == 3 : "expected 3 direct children, got " + kids;
    }
}
