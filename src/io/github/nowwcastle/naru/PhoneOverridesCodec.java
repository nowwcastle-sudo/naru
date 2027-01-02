package io.github.nowwcastle.naru;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.crypto.AEADBadTagException;

/**
 * Pure-Java parser, validator, and key-fingerprint helper for phone_overrides.json.naru.
 * Fail-closed: rejects invalid payloads cleanly with no partial output.
 */
public final class PhoneOverridesCodec {

    public static final String OVERRIDES_FILE_NAME = "phone_overrides.json.naru";
    public static final String OVERRIDES_EVENT_ID = "phone_overrides";
    public static final int MAX_BYTES = 65_536;
    public static final int MAX_ENTRIES = 500;
    public static final int MAX_KEY_CHARS = 256;

    private static final int MAX_ENVELOPE_BYTES = MAX_BYTES * 2;
    private static final Pattern TAG_PATTERN = Pattern.compile("^[a-z0-9_-]{1,32}$");
    private static final byte[] KFP_LABEL = "naru:kfp:v1".getBytes(StandardCharsets.UTF_8);

    private PhoneOverridesCodec() {}

    public static final class Entry {
        public final String key;
        public final String tag;
        public final long updatedMs;
        public final boolean deleted;

        public Entry(String key, String tag, long updatedMs, boolean deleted) {
            this.key = key;
            this.tag = tag;
            this.updatedMs = updatedMs;
            this.deleted = deleted;
        }
    }

    public static final class OverridesDoc {
        public final long tsMs;
        public final long rev;
        public final List<Entry> entries;

        public OverridesDoc(long tsMs, long rev, List<Entry> entries) {
            this.tsMs = tsMs;
            this.rev = rev;
            this.entries = Collections.unmodifiableList(new ArrayList<Entry>(entries));
        }

        public Map<String, String> toActiveOverrideMap() {
            Map<String, String> out = new LinkedHashMap<String, String>();
            for (int i = 0; i < entries.size(); i++) {
                Entry e = entries.get(i);
                if (!e.deleted) {
                    out.put(e.key, e.tag);
                }
            }
            return out;
        }
    }

    public static String keyFingerprint(Crypto.KeySet key) {
        if (key == null) {
            throw new IllegalArgumentException("KeySet is null");
        }
        return Crypto.hexLower(Crypto.hmacSha256(key.masterKey(), KFP_LABEL)).substring(0, 8);
    }

    public static OverridesDoc parseEncryptedBytes(Crypto.KeySet key, byte[] rawBytes)
            throws GeneralSecurityException {
        if (rawBytes == null || rawBytes.length == 0) {
            throw new IllegalArgumentException("Encrypted overrides payload is empty");
        }
        if (rawBytes.length > MAX_ENVELOPE_BYTES) {
            throw new IllegalArgumentException("Encrypted overrides exceeds max size: " + rawBytes.length);
        }
        return parseEnvelope(key, new String(rawBytes, StandardCharsets.UTF_8));
    }

    public static OverridesDoc parseEncryptedBytesWithKeyring(List<Crypto.KeySet> keys, byte[] rawBytes)
            throws GeneralSecurityException {
        if (keys == null || keys.isEmpty()) {
            throw new IllegalArgumentException("Key list is empty");
        }
        AEADBadTagException lastAuthErr = null;
        for (int i = 0; i < keys.size(); i++) {
            Crypto.KeySet k = keys.get(i);
            if (k == null) {
                continue;
            }
            try {
                return parseEncryptedBytes(k, rawBytes);
            } catch (AEADBadTagException e) {
                lastAuthErr = e;
            }
        }
        if (lastAuthErr != null) {
            throw lastAuthErr;
        }
        throw new IllegalArgumentException("No valid keys in keyring");
    }

    public static OverridesDoc parseEnvelope(Crypto.KeySet key, String encryptedLine)
            throws GeneralSecurityException {
        if (key == null) {
            throw new IllegalArgumentException("KeySet is null");
        }
        if (encryptedLine == null) {
            throw new IllegalArgumentException("Encrypted overrides line is null");
        }
        String trimmed = encryptedLine.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Encrypted overrides line is empty");
        }
        if (trimmed.getBytes(StandardCharsets.UTF_8).length > MAX_ENVELOPE_BYTES) {
            throw new IllegalArgumentException("Encrypted overrides envelope exceeds max size");
        }
        Map<String, Object> env = MiniJson.parseObject(trimmed);
        String id = MiniJson.str(env, "id", "");
        if (!OVERRIDES_EVENT_ID.equals(id)) {
            throw new IllegalArgumentException("Unexpected overrides envelope id: " + id);
        }
        String innerJson = Crypto.decryptLine(key, trimmed);
        return parseDecrypted(innerJson);
    }

    public static OverridesDoc parseDecrypted(String json) {
        if (json == null || json.isEmpty()) {
            throw new IllegalArgumentException("Overrides JSON is empty");
        }
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_BYTES) {
            throw new IllegalArgumentException("Overrides JSON exceeds " + MAX_BYTES + " bytes");
        }
        Map<String, Object> root = MiniJson.parseObject(json);

        Object tsObj = root.get("ts_ms");
        if (!(tsObj instanceof Long)) {
            throw new IllegalArgumentException("ts_ms must be an integer");
        }
        long tsMs = ((Long) tsObj).longValue();

        Object revObj = root.get("rev");
        if (!(revObj instanceof Long)) {
            throw new IllegalArgumentException("rev must be an integer");
        }
        long rev = ((Long) revObj).longValue();
        if (rev < 0L) {
            throw new IllegalArgumentException("rev must be >= 0");
        }

        Object entriesObj = root.get("entries");
        if (!(entriesObj instanceof List)) {
            throw new IllegalArgumentException("entries must be an array");
        }
        @SuppressWarnings("unchecked")
        List<Object> rawEntries = (List<Object>) entriesObj;
        if (rawEntries.size() > MAX_ENTRIES) {
            throw new IllegalArgumentException("entries exceeds max count " + MAX_ENTRIES);
        }

        List<Entry> parsed = new ArrayList<Entry>(rawEntries.size());
        for (int i = 0; i < rawEntries.size(); i++) {
            Object item = rawEntries.get(i);
            if (!(item instanceof Map)) {
                throw new IllegalArgumentException("Entry at index " + i + " must be an object");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) item;
            String k = requireString(m, "k", i);
            String pkg = validateAndExtractPackage(k, i);
            String t = requireString(m, "t", i);
            if (!TAG_PATTERN.matcher(t).matches()) {
                throw new IllegalArgumentException("Invalid tag at index " + i + ": " + t);
            }
            if ("ignore".equals(t) && EventRules.isProtectedIgnorePackage(pkg)) {
                throw new IllegalArgumentException("Protected package ignore override rejected: " + pkg);
            }
            Object uObj = m.get("u");
            if (!(uObj instanceof Long) || ((Long) uObj).longValue() < 0L) {
                throw new IllegalArgumentException("Invalid u timestamp at index " + i);
            }
            Object dObj = m.get("d");
            if (!(dObj instanceof Boolean)) {
                throw new IllegalArgumentException("Invalid d boolean at index " + i);
            }
            parsed.add(new Entry(k, t, ((Long) uObj).longValue(), ((Boolean) dObj).booleanValue()));
        }
        return new OverridesDoc(tsMs, rev, parsed);
    }

    public static Map<String, String> safeActiveOverrides(String decryptedJson) {
        try {
            return parseDecrypted(decryptedJson).toActiveOverrideMap();
        } catch (RuntimeException ignored) {
            return Collections.emptyMap();
        }
    }

    private static String requireString(Map<String, Object> m, String field, int index) {
        Object v = m.get(field);
        if (!(v instanceof String)) {
            throw new IllegalArgumentException("Missing or non-string field '" + field + "' at index " + index);
        }
        return (String) v;
    }

    private static String validateAndExtractPackage(String key, int index) {
        if (key.isEmpty() || key.length() > MAX_KEY_CHARS) {
            throw new IllegalArgumentException("Invalid key length at index " + index);
        }
        for (int i = 0; i < key.length(); i++) {
            if (key.charAt(i) < 0x20) {
                throw new IllegalArgumentException("Control character in key at index " + index);
            }
        }
        int first = key.indexOf('|');
        if (first < 0) {
            throw new IllegalArgumentException("Key missing pipe delimiters at index " + index);
        }
        int second = key.indexOf('|', first + 1);
        if (second < 0 || key.indexOf('|', second + 1) >= 0) {
            throw new IllegalArgumentException("Key must contain exactly 2 pipe delimiters at index " + index);
        }
        String pkg = key.substring(0, first);
        String channel = key.substring(first + 1, second);
        String sender = key.substring(second + 1);
        if (pkg.trim().isEmpty() || pkg.indexOf('*') >= 0) {
            throw new IllegalArgumentException("Invalid package segment at index " + index);
        }
        if (channel.indexOf('*') >= 0 && !"*".equals(channel)) {
            throw new IllegalArgumentException("Partial wildcard in channel segment at index " + index);
        }
        if (sender.indexOf('*') >= 0 && !"*".equals(sender)) {
            throw new IllegalArgumentException("Partial wildcard in sender segment at index " + index);
        }
        return pkg;
    }
}
