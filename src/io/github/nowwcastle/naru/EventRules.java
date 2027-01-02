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

    public static final long URGENT_DEBOUNCE_MS = 2_000L;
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
    public static final long YEAR_2020_MS = 1_577_836_800_000L;
    public static final long YEAR_2100_MS = 4_102_444_800_000L;
    public static final long LIVE_MAX_PAST_SKEW_MS = 30L * 86_400_000L;
    public static final long LIVE_MAX_FUTURE_SKEW_MS = 24L * 3600_000L;

    public static final Set<String> PROTECTED_IGNORE_PACKAGES = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    "com.samsung.android.messaging",
                    "com.google.android.apps.messaging",
                    "com.android.mms",
                    "com.android.phone",
                    "com.android.server.telecom"
            ))
    );

    public static final Set<String> DEFAULT_EXCLUDED_PACKAGES = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    "io.github.nowwcastle.naru",
                    "android",
                    "com.android.systemui",
                    "com.android.providers.downloads"
            ))
    );

    public static final Set<String> KNOWN_CHAT_PACKAGES = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    "com.kakao.talk",
                    "org.telegram.messenger",
                    "org.telegram.messenger.web",
                    "org.thunderdog.challegram",
                    "com.whatsapp",
                    "com.whatsapp.w4b",
                    "jp.naver.line.android",
                    "com.slack",
                    "com.discord",
                    "com.facebook.orca",
                    "com.facebook.mlite",
                    "org.thoughtcrime.securesms",
                    "com.nhn.android.band",
                    "com.mattermost.rn",
                    "com.microsoft.teams",
                    "com.google.android.apps.dynamite",
                    "com.tencent.mm",
                    "com.viber.voip",
                    "com.skype.raider",
                    "com.groupme.android",
                    "im.vector.app",
                    "ch.threema.app",
                    "network.loki.messenger",
                    "com.beeper.chat",
                    "com.wire",
                    "com.zulipmobile",
                    "com.skcomm.nateon.uc",
                    "com.kakaoenterprise.kakaowork",
                    "com.worksmobile.android",
                    "com.tosslab.jandi.app",
                    "com.nhnent.dooray",
                    "com.zing.zalo"
            ))
    );

    public static final Set<String> KNOWN_SYSTEM_PACKAGES = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    "com.google.android.projection.gearhead"
            ))
    );

    public static final List<String> DEFAULT_TAGS = Collections.unmodifiableList(
            new ArrayList<String>(Arrays.asList(
                    "otp",
                    "payment",
                    "delivery",
                    "chat",
                    "call",
                    "email",
                    "schedule",
                    "work",
                    "social",
                    "media",
                    "news",
                    "health",
                    "promo",
                    "system",
                    "ignore"
            ))
    );

    public static final Set<String> KNOWN_EMAIL_PACKAGES = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    "com.google.android.gm",
                    "com.microsoft.office.outlook",
                    "com.yahoo.mobile.client.android.mail",
                    "com.samsung.android.email.provider",
                    "com.nhn.android.mail",
                    "net.daum.android.mail",
                    "ch.protonmail.android",
                    "com.fsck.k9",
                    "me.bluemail.mail",
                    "net.thunderbird.android",
                    "com.readdle.spark",
                    "com.superhuman.mail",
                    "com.fastmail.app",
                    "com.basecamp.hey",
                    "com.easilydo.mail",
                    "com.zoho.mail",
                    "com.aol.mobile.aolapp",
                    "de.tutao.tutanota",
                    "eu.faircode.email",
                    "com.ninefolders.hd3",
                    "com.nate.android.portalmail"
            ))
    );

    public static final Set<String> KNOWN_SOCIAL_PACKAGES = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    "com.instagram.android",
                    "com.instagram.barcelona",
                    "com.twitter.android",
                    "com.facebook.katana",
                    "com.linkedin.android",
                    "com.reddit.frontpage",
                    "com.zhiliaoapp.musically",
                    "com.ss.android.ugc.trill",
                    "xyz.blueskyweb.app",
                    "com.pinterest",
                    "com.snapchat.android",
                    "com.keylesspalace.tusky",
                    "org.joinmastodon.android",
                    "com.tumblr",
                    "com.bereal.ft",
                    "com.nextdoor",
                    "com.quora.android",
                    "com.patreon.android",
                    "com.meetup",
                    "com.towneers.www",
                    "com.everytime.v2",
                    "com.teamblind.blind",
                    "com.nhn.android.navercafe",
                    "net.daum.android.cafe",
                    "com.dcinside.app.android",
                    "com.ppomppu.android",
                    "com.arcalive.app",
                    "com.kakao.story",
                    "com.friendscube.somoim",
                    "com.vaultmicro.kidsnote"
            ))
    );

    public static final Set<String> KNOWN_SCHEDULE_PACKAGES = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    "com.google.android.calendar",
                    "com.samsung.android.calendar",
                    "com.android.calendar",
                    "com.google.android.deskclock",
                    "com.sec.android.app.clockpackage",
                    "com.todoist",
                    "com.microsoft.todos",
                    "com.google.android.apps.tasks",
                    "com.ticktick.task",
                    "com.anydo",
                    "com.cron.calendar",
                    "works.jubilee.timetree"
            ))
    );

    public static final Set<String> KNOWN_CALL_PACKAGES = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    "com.samsung.android.incallui",
                    "com.samsung.android.dialer",
                    "com.google.android.dialer",
                    "com.android.dialer",
                    "com.android.incallui",
                    "com.android.server.telecom",
                    "com.skt.prod.dialer",
                    "com.ktcs.whowho",
                    "gogolook.callgogolook2",
                    "com.truecaller",
                    "com.google.android.apps.googlevoice"
            ))
    );

    private static final DateTimeFormatter DAY_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US);

    public static final class MessageEntry {
        public final String sender;
        public final String text;
        public final long tsMs;

        public MessageEntry(String sender, String text, long tsMs) {
            this.sender = safe(sender).trim();
            this.text = safe(text).trim();
            this.tsMs = tsMs;
        }
    }

    private EventRules() {}

    public static String safe(String s) {
        return s == null ? "" : s;
    }

    public static String clip(CharSequence text, int max) {
        if (text == null || max <= 0) {
            return "";
        }
        if (text.length() <= max) {
            return text.toString();
        }
        int end = max;
        if (end > 0
                && end < text.length()
                && Character.isHighSurrogate(text.charAt(end - 1))
                && Character.isLowSurrogate(text.charAt(end))) {
            end--;
        }
        return end <= 0 ? "" : text.subSequence(0, end).toString();
    }

    public static long timestamp(long value, long fallback) {
        if (value >= YEAR_2000_MS && value < YEAR_2100_MS) {
            return value;
        }
        if (value > 0L) {
            long fromMicros = value / 1_000L;
            if (fromMicros >= YEAR_2000_MS && fromMicros < YEAR_2100_MS) {
                return fromMicros;
            }
            long fromNanos = value / 1_000_000L;
            if (fromNanos >= YEAR_2000_MS && fromNanos < YEAR_2100_MS) {
                return fromNanos;
            }
            long year2000Sec = YEAR_2000_MS / 1_000L;
            long year2100Sec = YEAR_2100_MS / 1_000L;
            if (value >= year2000Sec && value < year2100Sec) {
                return value * 1_000L;
            }
        }
        return fallback;
    }

    public static long liveTimestamp(long candidate, long nowMs) {
        long fallback = timestamp(nowMs, nowMs);
        long norm = timestamp(candidate, 0L);
        if (norm <= 0L) {
            return fallback;
        }
        if (fallback >= YEAR_2020_MS
                && fallback < YEAR_2100_MS
                && (norm < fallback - LIVE_MAX_PAST_SKEW_MS || norm > fallback + LIVE_MAX_FUTURE_SKEW_MS)) {
            return fallback;
        }
        return norm;
    }

    public static String sanitizeKeyPart(String s) {
        return s == null ? "" : s.replace('|', '_').trim();
    }

    public static String groupKey(String pkg, String channelId, String sender) {
        return safe(pkg) + "|" + safe(channelId) + "|" + safe(sender);
    }

    public static String normalizedGroupKey(String pkg, String channelId, String sender) {
        return sanitizeKeyPart(pkg) + "|" + sanitizeKeyPart(channelId) + "|" + sanitizeKeyPart(sender);
    }

    public static String channelWildcardKey(String pkg, String channelId) {
        return safe(pkg) + "|" + safe(channelId) + "|*";
    }

    public static String pkgWildcardKey(String pkg) {
        return sanitizeKeyPart(pkg) + "|*|*";
    }

    public static boolean isProtectedIgnorePackage(String pkg) {
        if (pkg == null) {
            return false;
        }
        return PROTECTED_IGNORE_PACKAGES.contains(pkg.trim().toLowerCase(Locale.US));
    }

    public static boolean isUrgentEvent(String kind, String tag) {
        if ("otp".equals(tag)) {
            return true;
        }
        return "sms".equals(kind) && !"promo".equals(tag) && !"ignore".equals(tag);
    }

    public static String resolveTag(
            String groupKey,
            String category,
            String title,
            String body,
            Map<String, String> overrides) {
        String pkg = "";
        String channelId = "";
        String sender = "";
        if (groupKey != null) {
            int first = groupKey.indexOf('|');
            if (first < 0) {
                pkg = groupKey;
            } else {
                pkg = groupKey.substring(0, first);
                int second = groupKey.indexOf('|', first + 1);
                if (second < 0) {
                    channelId = groupKey.substring(first + 1);
                } else {
                    channelId = groupKey.substring(first + 1, second);
                    sender = groupKey.substring(second + 1);
                }
            }
        }
        return resolveTag(pkg, channelId, sender, category, title, body, overrides);
    }

    public static String resolveTag(
            String pkg,
            String channelId,
            String sender,
            String category,
            String title,
            String body,
            Map<String, String> overrides) {
        return ClassifierEngine.classify(
                pkg, "", channelId, sender, category, "", title, body, false, false, overrides);
    }

    public static String resolveTagRich(
            String pkg,
            String appLabel,
            String channelId,
            String sender,
            String category,
            String subText,
            String title,
            String body,
            boolean isMessagingStyle,
            boolean isOngoing,
            Map<String, String> overrides) {
        return ClassifierEngine.classify(
                pkg, appLabel, channelId, sender, category, subText, title, body,
                isMessagingStyle, isOngoing, overrides);
    }

    public static String resolveTagOs(
            String pkg,
            String appLabel,
            String channelId,
            String channelName,
            String sender,
            String category,
            String subText,
            String title,
            String body,
            String actionHints,
            int appCategory,
            boolean isGame,
            boolean isSystemApp,
            boolean isMessagingStyle,
            boolean isConversation,
            boolean isOngoing,
            Map<String, String> overrides) {
        return ClassifierEngine.classifyOs(
                pkg, appLabel, channelId, channelName, sender, category, subText, title, body,
                actionHints, appCategory, isGame, isSystemApp, isMessagingStyle, isConversation,
                isOngoing, overrides);
    }

    public static List<MessageEntry> extractMessages(
            List<MessageEntry> rawMessages,
            String pkg,
            String conversationKey,
            String fallbackSender,
            long postTimeMs) {
        List<MessageEntry> out = new ArrayList<MessageEntry>();
        if (rawMessages == null || rawMessages.isEmpty()) {
            return out;
        }
        long safePostTime = timestamp(postTimeMs, System.currentTimeMillis());
        String fbSender = safe(fallbackSender).trim();
        Set<String> seen = new LinkedHashSet<String>();
        for (int i = 0; i < rawMessages.size(); i++) {
            MessageEntry raw = rawMessages.get(i);
            if (raw == null) {
                continue;
            }
            String text = safe(raw.text).trim();
            if (text.isEmpty()) {
                continue;
            }
            String effSender = safe(raw.sender).trim();
            if (effSender.isEmpty()) {
                effSender = fbSender;
            }
            long effTs = timestamp(raw.tsMs, safePostTime);
            String canonical = canonicalIdentityNoti(pkg, conversationKey, effSender, effTs, text);
            if (seen.add(canonical)) {
                out.add(new MessageEntry(effSender, text, effTs));
            }
        }
        return out;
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
                if (seconds >= (RETRY_MAX_MS / 1000.0)) {
                    return RETRY_MAX_MS;
                }
                return Math.min(RETRY_MAX_MS, Math.round(seconds * 1000.0));
            }
            return 0L;
        } catch (NumberFormatException ignored) {
            // Fall through to RFC-7231 HTTP-date parsing.
        }
        try {
            ZonedDateTime target = ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME);
            long delta = target.toInstant().toEpochMilli() - nowMs;
            return Math.max(0L, Math.min(RETRY_MAX_MS, delta));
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
        long clampedRetry = Math.max(0L, Math.min(RETRY_MAX_MS, retryAfterMs));
        long delay = Math.min(RETRY_MAX_MS, Math.max(clampedRetry, exp));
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
}
