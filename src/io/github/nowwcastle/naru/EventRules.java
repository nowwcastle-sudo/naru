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
                    "org.thoughtcrime.securesms",
                    "com.nhn.android.band",
                    "com.mattermost.rn",
                    "com.microsoft.teams",
                    "com.google.android.apps.dynamite",
                    "com.tencent.mm",
                    "com.viber.voip"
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
                    "social",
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
                    "me.bluemail.mail"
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
                    "com.pinterest"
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
                    "com.microsoft.todos"
            ))
    );

    public static final Set<String> KNOWN_CALL_PACKAGES = Collections.unmodifiableSet(
            new LinkedHashSet<String>(Arrays.asList(
                    "com.samsung.android.incallui",
                    "com.samsung.android.dialer",
                    "com.google.android.dialer",
                    "com.android.dialer",
                    "com.android.incallui",
                    "com.android.server.telecom"
            ))
    );

    private static final String[] CALL_CHANNEL_HINTS = {
            "call", "calls", "missed_call", "incoming_call", "voicemail", "phone_call"
    };
    private static final String[] CALL_KEYWORDS = {
            "부재중 전화", "부재중전화", "수신 전화", "음성사서함", "missed call", "incoming call", "voicemail"
    };
    private static final String[] EMAIL_CHANNEL_HINTS = {
            "email", "new_mail", "gmail", "outlook"
    };
    private static final String[] SCHEDULE_CHANNEL_HINTS = {
            "reminders", "reminder", "calendar", "schedule", "alarm"
    };
    private static final String[] SCHEDULE_KEYWORDS = {
            "회의 시작", "일정 알림", "알람", "리마인더", "meeting starts", "calendar reminder", "upcoming event"
    };
    private static final String[] SOCIAL_CHANNEL_HINTS = {
            "social", "likes", "followers", "mentions"
    };
    private static final String[] SOCIAL_KEYWORDS = {
            "회원님을 팔로우", "좋아요를 눌렀", "댓글을 남겼", "회원님을 언급",
            "started following you", "liked your post", "mentioned you in"
    };

    private static final String[] OTP_CHANNEL_HINTS = {
            "otp", "2fa", "auth", "verify", "verification", "passcode", "security_code"
    };
    private static final String[] OTP_KEYWORDS = {
            "인증번호", "인증 번호", "인증코드", "인증 코드", "본인인증", "본인 인증", "보안코드", "보안 코드",
            "일회용 비밀번호", "일회용비밀번호", "확인코드", "확인 코드",
            "verification code", "one-time password", "one-time code", "2fa", "mfa",
            "passcode", "otp", "security code", "pin code", "auth code", "login code", "sign-in code"
    };
    private static final String[] PAYMENT_CHANNEL_HINTS = {
            "payment", "pay", "card", "bank", "billing", "finance", "transaction", "account"
    };
    private static final String[] PAYMENT_KEYWORDS = {
            "결제", "승인", "취소승인", "승인취소", "결제취소", "환불", "입금", "출금", "이체", "자동이체",
            "계좌", "잔액", "청구서", "카드", "체크카드", "신용카드", "송금", "납부",
            "payment", "paid", "charged", "transaction", "deposit", "withdrawal", "invoice", "receipt",
            "billing", "purchase", "refund"
    };
    private static final String[] DELIVERY_CHANNEL_HINTS = {
            "delivery", "shipping", "parcel", "courier", "logistics", "order_status"
    };
    private static final String[] DELIVERY_KEYWORDS = {
            "배송", "배송예정", "도착예정", "발송완료", "주문접수", "택배", "운송장", "송장번호", "출고", "배달", "수령", "집하", "로켓배송",
            "delivery", "delivered", "shipped", "shipping", "parcel", "tracking", "courier", "out for delivery", "package arrived"
    };
    private static final String[] PROMO_CHANNEL_HINTS = {
            "promo", "promotion", "marketing", "ad", "ads", "event", "coupon", "benefit", "newsletter", "recommend",
            "recommendation", "recommendations"
    };
    private static final String[] PROMO_KEYWORDS = {
            "(광고)", "[광고]", "광고", "할인", "쿠폰", "특가", "프로모션", "세일", "혜택", "적립", "이벤트", "기획전",
            "promo", "promotion", "discount", "coupon", "sale", "special offer", "deal", "cashback"
    };
    private static final String[] SYSTEM_CHANNEL_HINTS = {
            "system", "sys", "service", "foreground", "sync", "backup", "update", "status", "alert_system",
            "background", "restriction", "navigation", "car", "ongoing"
    };
    private static final String[] SYSTEM_KEYWORDS = {
            "시스템", "업데이트", "동기화", "백업", "백그라운드", "배터리", "저장공간", "권한", "다운로드 완료", "보안 업데이트",
            "system", "update available", "software update", "syncing", "backup complete", "foreground service", "low battery"
    };
    private static final String[] CHAT_CHANNEL_HINTS = {
            "chat", "talk", "dm", "direct", "direct_message", "group_chat",
            "new_message", "quiet_new_message", "messages", "messaging",
            "message_channel", "messages_channel", "kakao", "telegram", "slack", "discord", "line"
    };
    private static final String[] CHAT_KEYWORDS = {
            "새 메시지", "메시지", "답장", "채팅", "대화", "쪽지", "멘션", "사진을 보냈습니다", "동영상을 보냈습니다",
            "new message", "replied", "mentioned you", "sent a photo", "sent a message", "direct message", "group chat"
    };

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
        if (overrides != null) {
            String rawExact = groupKey(pkg, channelId, sender);
            String exact = lookupOverride(overrides, rawExact);
            if (exact != null) {
                return exact;
            }
            String normExact = normalizedGroupKey(pkg, channelId, sender);
            if (!normExact.equals(rawExact)) {
                exact = lookupOverride(overrides, normExact);
                if (exact != null) {
                    return exact;
                }
            }
            String rawChanWildcard = channelWildcardKey(pkg, channelId);
            String wildcard = lookupOverride(overrides, rawChanWildcard);
            if (wildcard != null) {
                return wildcard;
            }
            String normChanWildcard = sanitizeKeyPart(pkg) + "|" + sanitizeKeyPart(channelId) + "|*";
            if (!normChanWildcard.equals(rawChanWildcard)) {
                wildcard = lookupOverride(overrides, normChanWildcard);
                if (wildcard != null) {
                    return wildcard;
                }
            }
            String normPkg = sanitizeKeyPart(pkg);
            if (!normPkg.isEmpty()) {
                String pkgWildcard = lookupOverride(overrides, pkgWildcardKey(normPkg));
                if (pkgWildcard != null) {
                    return pkgWildcard;
                }
            }
        }

        String normPkg = pkg == null ? "" : pkg.trim().toLowerCase(Locale.US);
        String cat = category == null ? "" : category.trim().toLowerCase(Locale.US);
        String chan = channelId == null ? "" : channelId.trim().toLowerCase(Locale.US);
        String combined = (safe(title) + "\n" + safe(body)).toLowerCase(Locale.US);

        if (containsChannelHint(chan, OTP_CHANNEL_HINTS) || containsAny(combined, OTP_KEYWORDS)) {
            return "otp";
        }
        if ("sys".equals(cat) || "progress".equals(cat) || "transport".equals(cat) || "service".equals(cat)) {
            return "system";
        }
        if ("promo".equals(cat)) {
            return "promo";
        }
        if (containsChannelHint(chan, PAYMENT_CHANNEL_HINTS) || containsAny(combined, PAYMENT_KEYWORDS)) {
            return "payment";
        }
        if (containsChannelHint(chan, DELIVERY_CHANNEL_HINTS) || containsAny(combined, DELIVERY_KEYWORDS)) {
            return "delivery";
        }
        if (containsChannelHint(chan, PROMO_CHANNEL_HINTS) || containsAny(combined, PROMO_KEYWORDS)) {
            return "promo";
        }
        if (KNOWN_SYSTEM_PACKAGES.contains(normPkg)
                || containsChannelHint(chan, SYSTEM_CHANNEL_HINTS)
                || containsAny(combined, SYSTEM_KEYWORDS)) {
            return "system";
        }
        // category == "msg" must NOT blindly map to "chat" (SmsReceiver uses category="msg").
        if (KNOWN_CHAT_PACKAGES.contains(normPkg)
                || containsChannelHint(chan, CHAT_CHANNEL_HINTS)
                || containsAny(combined, CHAT_KEYWORDS)) {
            return "chat";
        }
        if ("call".equals(cat) || "missed_call".equals(cat) || "voicemail".equals(cat)
                || KNOWN_CALL_PACKAGES.contains(normPkg)
                || containsChannelHint(chan, CALL_CHANNEL_HINTS)
                || containsAny(combined, CALL_KEYWORDS)) {
            return "call";
        }
        if ("email".equals(cat)
                || KNOWN_EMAIL_PACKAGES.contains(normPkg)
                || containsChannelHint(chan, EMAIL_CHANNEL_HINTS)) {
            return "email";
        }
        if ("event".equals(cat) || "reminder".equals(cat) || "alarm".equals(cat)
                || KNOWN_SCHEDULE_PACKAGES.contains(normPkg)
                || containsChannelHint(chan, SCHEDULE_CHANNEL_HINTS)
                || containsAny(combined, SCHEDULE_KEYWORDS)) {
            return "schedule";
        }
        if ("social".equals(cat)
                || KNOWN_SOCIAL_PACKAGES.contains(normPkg)
                || containsChannelHint(chan, SOCIAL_CHANNEL_HINTS)
                || containsAny(combined, SOCIAL_KEYWORDS)) {
            return "social";
        }
        return "unclassified";
    }

    private static String lookupOverride(Map<String, String> overrides, String key) {
        if (key == null) {
            return null;
        }
        String val = overrides.get(key);
        if (val != null) {
            String trimmed = val.trim();
            if (!trimmed.isEmpty()) {
                return trimmed;
            }
        }
        return null;
    }

    private static boolean containsChannelHint(String chan, String[] hints) {
        if (chan == null || chan.isEmpty() || hints == null) {
            return false;
        }
        for (int i = 0; i < hints.length; i++) {
            if (hasDelimitedToken(chan, hints[i])) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasDelimitedToken(String text, String token) {
        if (token == null || token.isEmpty()) {
            return false;
        }
        int from = 0;
        int len = text.length();
        int tokLen = token.length();
        while (from <= len - tokLen) {
            int idx = text.indexOf(token, from);
            if (idx < 0) {
                return false;
            }
            int end = idx + tokLen;
            boolean leftOk = (idx == 0) || !isLowerAlphaNum(text.charAt(idx - 1));
            boolean rightOk = (end == len) || !isLowerAlphaNum(text.charAt(end));
            if (leftOk && rightOk) {
                return true;
            }
            from = idx + 1;
        }
        return false;
    }

    private static boolean isLowerAlphaNum(char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9');
    }

    private static boolean containsAny(String haystack, String[] needles) {
        if (haystack == null || haystack.isEmpty() || needles == null) {
            return false;
        }
        for (int i = 0; i < needles.length; i++) {
            if (haystack.indexOf(needles[i]) >= 0) {
                return true;
            }
        }
        return false;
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
