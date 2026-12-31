package io.github.nowwcastle.naru;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java Google Drive archive path, resumable upload, MIME, and stream helpers.
 * Zero android.* or org.json.* dependencies; no hardcoded personal IDs or timezones.
 */
public final class DriveRules {

    public static final String ARCHIVE_NAME = "Naru_Archive";
    public static final long EVENT_INTERVAL_MS = EventRules.DRIVE_EVENT_INTERVAL_MS;
    public static final long STABLE_AGE_MS = EventRules.STABLE_AGE_MS;
    public static final long OFFLINE_RETRY_MAX_MS = EventRules.OFFLINE_RETRY_MAX_MS;
    public static final long STUCK_MS = 2L * 60 * 60_000L;
    public static final int AUDIO_CHUNK_SIZE = 256 * 1024;

    private static final Pattern RANGE_PATTERN = Pattern.compile("\\s*bytes=0-(\\d+)\\s*", Pattern.CASE_INSENSITIVE);
    private static final Set<String> AUDIO_EXTS = new HashSet<String>(Arrays.asList(
            "m4a", "mp3", "wav", "3gp", "amr", "aac", "ogg", "flac"
    ));

    private DriveRules() {}

    public static String dayKey(long ms) {
        return dayKey(ms, ZoneId.systemDefault());
    }

    public static String dayKey(long ms, ZoneId zone) {
        return EventRules.dayKey(ms, zone);
    }

    public static String monthKey(long ms) {
        return monthKey(ms, ZoneId.systemDefault());
    }

    public static String monthKey(long ms, ZoneId zone) {
        return dayKey(ms, zone).substring(0, 7);
    }

    public static String eventsFolderPath(String dayKey) {
        if (dayKey == null || dayKey.length() < 7) {
            throw new IllegalArgumentException("Invalid dayKey: " + dayKey);
        }
        return dayKey.substring(0, 7) + "/events";
    }

    public static String eventFileName(String dayKey) {
        if (dayKey == null || dayKey.trim().isEmpty()) {
            throw new IllegalArgumentException("Invalid dayKey: " + dayKey);
        }
        return dayKey + ".jsonl";
    }

    public static String recordingsRelPath(String month, String relPath) {
        String norm = relPath == null ? "" : relPath.replace('\\', '/');
        while (norm.startsWith("/")) {
            norm = norm.substring(1);
        }
        int slash = norm.lastIndexOf('/');
        return month + "/recordings" + (slash < 0 ? "" : "/" + norm.substring(0, slash));
    }

    public static boolean isEligibleAudio(String relPath, long size) {
        if (size <= 0L || relPath == null) {
            return false;
        }
        String norm = relPath.replace('\\', '/');
        String lower = norm.toLowerCase(Locale.US);
        if (lower.endsWith(".tmp")) {
            return false;
        }
        for (String part : norm.split("/")) {
            if (part.startsWith(".")) {
                return false;
            }
        }
        int dot = lower.lastIndexOf('.');
        if (dot < 0 || dot == lower.length() - 1) {
            return false;
        }
        return AUDIO_EXTS.contains(lower.substring(dot + 1));
    }

    public static long eventDelayMs(long nowMs, long lastFlushMs, int pendingCount) {
        if (pendingCount >= EventRules.DRIVE_IMMEDIATE_BATCH_THRESHOLD) {
            return 0L;
        }
        if (lastFlushMs <= 0L) {
            return EventRules.SMART_DEBOUNCE_MS;
        }
        return Math.max(EventRules.SMART_DEBOUNCE_MS, lastFlushMs + EVENT_INTERVAL_MS - nowMs);
    }

    public static long receivedBytes(String rangeHeader) {
        if (rangeHeader == null) {
            return 0L;
        }
        Matcher m = RANGE_PATTERN.matcher(rangeHeader);
        if (!m.matches()) {
            return 0L;
        }
        try {
            long end = Long.parseLong(m.group(1));
            return end == Long.MAX_VALUE ? Long.MAX_VALUE : end + 1L;
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    public static String contentRange(long from, long total) {
        if (from < 0L || from >= total) {
            throw new IllegalArgumentException("Invalid range " + from + "/" + total);
        }
        return "bytes " + from + "-" + (total - 1L) + "/" + total;
    }

    public static String contentRange(long from, long len, long total) {
        if (from < 0L || len <= 0L || from + len > total) {
            throw new IllegalArgumentException("Invalid chunk range " + from + "+" + len + "/" + total);
        }
        return "bytes " + from + "-" + (from + len - 1L) + "/" + total;
    }

    public static String isoUtc(long ms) {
        return Instant.ofEpochMilli(ms).toString();
    }

    public static String queryLiteral(String s) {
        String safe = s == null ? "" : s;
        return "'" + safe.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    public static String oneLine(String json) {
        return MiniJson.oneLine(json);
    }

    public static byte[] jsonl(List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return new byte[0];
        }
        return (String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    public static Set<String> extractJsonlIds(String jsonl) {
        Set<String> ids = new HashSet<String>();
        if (jsonl == null || jsonl.isEmpty()) {
            return ids;
        }
        String[] lines = jsonl.split("\\r?\\n");
        for (String raw : lines) {
            if (raw == null) {
                continue;
            }
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                Map<String, Object> obj = MiniJson.parseObject(trimmed);
                String id = MiniJson.str(obj, "id", "");
                if (id != null && !id.isEmpty()) {
                    ids.add(id);
                }
            } catch (IllegalArgumentException ignored) {
                // Skip invalid JSONL lines.
            }
        }
        return ids;
    }

    public static String mergeJsonlById(String existingJsonl, List<String> newDriveLines) {
        List<String> merged = new ArrayList<String>();
        Set<String> seenIds = new HashSet<String>();
        if (existingJsonl != null && !existingJsonl.isEmpty()) {
            String[] lines = existingJsonl.split("\\r?\\n");
            for (String raw : lines) {
                addValidLineIfUnique(raw, seenIds, merged);
            }
        }
        if (newDriveLines != null) {
            for (String raw : newDriveLines) {
                addValidLineIfUnique(raw, seenIds, merged);
            }
        }
        if (merged.isEmpty()) {
            return "";
        }
        return String.join("\n", merged) + "\n";
    }

    private static void addValidLineIfUnique(
            String raw,
            Set<String> seenIds,
            List<String> out) {
        if (raw == null) {
            return;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        Map<String, Object> obj;
        try {
            obj = MiniJson.parseObject(trimmed);
        } catch (IllegalArgumentException ignored) {
            return;
        }
        String id = MiniJson.str(obj, "id", "");
        if (id != null && !id.isEmpty() && !seenIds.add(id)) {
            return;
        }
        out.add(MiniJson.oneLine(trimmed));
    }

    public static String mime(String name) {
        if (name == null) {
            return "application/octet-stream";
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return "application/octet-stream";
        }
        String ext = name.substring(dot + 1).toLowerCase(Locale.US);
        switch (ext) {
            case "m4a":
                return "audio/mp4";
            case "mp3":
                return "audio/mpeg";
            case "wav":
                return "audio/wav";
            case "3gp":
                return "video/3gpp";
            case "amr":
                return "audio/amr";
            case "aac":
                return "audio/aac";
            case "ogg":
                return "audio/ogg";
            case "flac":
                return "audio/flac";
            case "jsonl":
                return "application/x-ndjson";
            case "json":
                return "application/json";
            case "md":
                return "text/markdown";
            case "py":
                return "text/x-python";
            case "txt":
                return "text/plain";
            default:
                return "application/octet-stream";
        }
    }

    /**
     * Reads up to maxBytes from in using a small loop (Java 8 / Android API 29 safe; avoids readNBytes).
     */
    public static byte[] readUpTo(InputStream in, int maxBytes) throws IOException {
        if (in == null || maxBytes <= 0) {
            return new byte[0];
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, 4096));
        byte[] buf = new byte[Math.min(maxBytes, 8192)];
        int remaining = maxBytes;
        while (remaining > 0) {
            int r = in.read(buf, 0, Math.min(buf.length, remaining));
            if (r < 0) {
                break;
            }
            out.write(buf, 0, r);
            remaining -= r;
        }
        return out.toByteArray();
    }

    /**
     * Skips exactly n bytes from in using a loop (Java 8 / Android API 29 safe; avoids skipNBytes).
     */
    public static void skipFully(InputStream in, long n) throws IOException {
        if (n <= 0L) {
            return;
        }
        if (in == null) {
            throw new EOFException("Null stream");
        }
        long remaining = n;
        byte[] scratch = null;
        while (remaining > 0L) {
            long skipped = in.skip(remaining);
            if (skipped > 0L) {
                remaining -= skipped;
            } else {
                if (scratch == null) {
                    scratch = new byte[8192];
                }
                int toRead = (int) Math.min(scratch.length, remaining);
                int r = in.read(scratch, 0, toRead);
                if (r < 0) {
                    throw new EOFException("Unexpected EOF while skipping " + n + " bytes");
                }
                remaining -= r;
            }
        }
    }
}
