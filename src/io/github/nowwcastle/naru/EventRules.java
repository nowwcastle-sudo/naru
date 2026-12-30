package io.github.nowwcastle.naru;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java event classification, retention, timing, and identity rules.
 * Zero android.* or org.json.* dependencies; Java 8 / Android API 29+ compatible.
 */
public final class EventRules {

    public static final int MAX_BODY_CHARS = 4000;
    public static final int MAX_FIELD_CHARS = 200;

    public static final long SMART_DEBOUNCE_MS = 45_000L;
    public static final long DRIVE_EVENT_INTERVAL_MS = 120_000L;
    public static final int DRIVE_IMMEDIATE_BATCH_THRESHOLD = 50;

    public static final long WEBHOOK_DIGEST_MIN_MS = 5_000L;
    public static final long WEBHOOK_DIGEST_DEFAULT_MS = 7_500L;
    public static final long WEBHOOK_DIGEST_MAX_MS = 10_000L;

    public static final long STABLE_AGE_MS = 60_000L;
    public static final long UNCLASSIFIED_TTL_MS = 48L * 3600_000L;
    public static final int UNCLASSIFIED_MAX_GROUPS = 50;

    public static final long AUTH_RETRY_MS = 30L * 60_000L;
    public static final long RETRY_BASE_MS = 30_000L;
    public static final long RETRY_MAX_MS = 30L * 60_000L;
    public static final long OFFLINE_RETRY_MAX_MS = 5L * 60_000L;

    public static final long YEAR_2000_MS = 946_684_800_000L;

    public static final Set<String> DEFAULT_EXCLUDED_PACKAGES = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    "io.github.nowwcastle.naru",
                    "android",
                    "com.android.systemui",
                    "com.android.providers.downloads"
            ))
    );

    public static final List<String> DEFAULT_TAGS = Collections.unmodifiableList(
            new ArrayList<String>(Arrays.asList(
                    "payment",
                    "delivery",
                    "chat",
                    "promo",
                    "system",
                    "ignore"
            ))
    );

    private static final DateTimeFormatter DAY_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US);

    private EventRules() {}

    public static String safe(String s) {
        return s == null ? "" : s;
    }

    public static String clip(CharSequence text, int max) {
        if (text == null || max <= 0) {
            return "";
        }
        return text.length() <= max ? text.toString() : text.subSequence(0, max).toString();
    }

    public static long timestamp(long value, long fallback) {
        return value >= YEAR_2000_MS ? value : fallback;
    }

    public static String groupKey(String pkg, String channelId, String sender) {
        return safe(pkg) + "|" + safe(channelId) + "|" + safe(sender);
    }

    public static String resolveTag(
            String groupKey,
            String category,
            String title,
            String body,
            Map<String, String> overrides) {
        if (overrides != null && groupKey != null) {
            String override = overrides.get(groupKey);
            if (override != null) {
                String trimmed = override.trim();
                if (!trimmed.isEmpty()) {
                    return trimmed;
                }
            }
        }
        String cat = category == null ? "" : category.trim().toLowerCase(Locale.US);
        if ("sys".equals(cat) || "progress".equals(cat) || "transport".equals(cat) || "service".equals(cat)) {
            return "system";
        }
        if ("promo".equals(cat)) {
            return "promo";
        }
        return "unclassified";
    }

    public static boolean shouldDrop(String tag, String pkg, Set<String> excludedPackages) {
        if ("ignore".equals(tag)) {
            return true;
        }
        return excludedPackages != null && pkg != null && excludedPackages.contains(pkg);
    }

    public static String isoTime(long tsMs, ZoneId zoneId) {
        ZoneId zone = zoneId != null ? zoneId : ZoneId.systemDefault();
        return DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(Instant.ofEpochMilli(tsMs).atZone(zone));
    }

    public static String dayKey(long tsMs, ZoneId zoneId) {
        ZoneId zone = zoneId != null ? zoneId : ZoneId.systemDefault();
        return DAY_FORMAT.format(Instant.ofEpochMilli(tsMs).atZone(zone));
    }

    public static long clampWebhookBatchMs(long ms) {
        return Math.max(WEBHOOK_DIGEST_MIN_MS, Math.min(WEBHOOK_DIGEST_MAX_MS, ms));
    }

    public static long retryAfterMs(String header) {
        return retryAfterMs(header, System.currentTimeMillis());
    }

    public static long retryAfterMs(String header, long nowMs) {
        if (header == null) {
            return 0L;
        }
        String trimmed = header.trim();
        if (trimmed.isEmpty()) {
            return 0L;
        }
        try {
            double seconds = Double.parseDouble(trimmed);
            if (!Double.isNaN(seconds) && !Double.isInfinite(seconds) && seconds >= 0.0) {
                return Math.round(seconds * 1000.0);
            }
            return 0L;
        } catch (NumberFormatException ignored) {
            // Fall through to RFC-7231 HTTP-date parsing.
        }
        try {
            ZonedDateTime target = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME);
            long delta = target.toInstant().toEpochMilli() - nowMs;
            return Math.max(0L, delta);
        } catch (DateTimeParseException ignored) {
            return 0L;
        }
    }

    public static boolean serverHold(int status) {
        return status == 401 || status == 403 || status == 429 || status == 503;
    }

    public static long retryDelayMs(int status, int attempt, long retryAfterMs, long offlineMaxMs) {
        if (status == 401 || status == 403) {
            return AUTH_RETRY_MS;
        }
        int clampedAttempt = Math.max(0, Math.min(attempt, 6));
        long exp = Math.min(RETRY_MAX_MS, RETRY_BASE_MS << clampedAttempt);
        long delay = Math.max(Math.max(0L, retryAfterMs), exp);
        if (status == 0 && offlineMaxMs > 0L) {
            return Math.min(delay, offlineMaxMs);
        }
        return delay;
    }

    public static String canonicalIdentityNoti(
            String pkg,
            String conversationKey,
            String sender,
            long tsMs,
            String body) {
        return "noti|" + safe(pkg) + "|" + safe(conversationKey) + "|" + safe(sender) + "|" + tsMs + "|" + safe(body);
    }

    public static String canonicalIdentitySms(String sender, long smscMs, String body) {
        return "sms|" + safe(sender) + "|" + smscMs + "|" + safe(body);
    }

    public static String canonicalIdentityAudio(String docUri, long size, long mtimeMs) {
        return "audio|" + safe(docUri) + "|" + size + "|" + mtimeMs;
    }

    public static String canonicalIdentityTagFeedback(
            String pkg,
            String channelId,
            String sender,
            long tsMs,
            String tag) {
        return "tag_feedback|" + safe(pkg) + "|" + safe(channelId) + "|" + safe(sender) + "|" + tsMs + "|" + safe(tag);
    }

    public static String canonicalIdentity(Object... parts) {
        if (parts == null || parts.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append('|');
            }
            sb.append(parts[i] == null ? "" : parts[i].toString());
        }
        return sb.toString();
    }
}
