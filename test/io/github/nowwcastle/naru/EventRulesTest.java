package io.github.nowwcastle.naru;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java unit tests for EventRules.java and DriveRules.java.
 * Zero android.* imports; executed with `java -ea`.
 */
public final class EventRulesTest {

    public static void main(String[] args) throws IOException {
        testConstants();
        testGroupKeyAndTagResolution();
        testTwoTierOverridesAndSevenTagClassifier();
        testThreeTierOverridesNormalizationAndProtectedPackages();
        testKnownPackagesAndExpandedHints();
        testMessageExtractionAndDedup();
        testShouldDrop();
        testIsoTimeDayKeyAndClip();
        testTimestampNormalization();
        testLiveTimestamp();
        testRetryDelayAndRetryAfter();
        testCanonicalIdentities();
        testDriveRulesHelpers();
        testBilingualLocaleHelper();
        testAnonymizedCorpus();
        System.out.println("EventRulesTest: ALL PASSED");
    }

    private static void testConstants() {
        assert EventRules.SMART_DEBOUNCE_MS == 45_000L : "45s debounce";
        assert EventRules.STABLE_AGE_MS == 60_000L : "60s stable age";
        assert EventRules.UNCLASSIFIED_TTL_MS == 48L * 3600_000L : "48h TTL";
        assert EventRules.UNCLASSIFIED_MAX_GROUPS == 50 : "max 50 groups";
        String normMonth = DriveRules.monthKey(1798848000000000L);
        assert normMonth.startsWith("202") : "microsecond timestamp must not produce +58968-: " + normMonth;
        assert EventRules.DEFAULT_EXCLUDED_PACKAGES.contains("io.github.nowwcastle.naru");
        assert EventRules.DEFAULT_EXCLUDED_PACKAGES.contains("com.android.systemui");
        assert EventRules.DEFAULT_TAGS.contains("otp");
        assert EventRules.DEFAULT_TAGS.contains("payment");
        assert EventRules.DEFAULT_TAGS.contains("delivery");
        assert EventRules.DEFAULT_TAGS.contains("chat");
        assert EventRules.DEFAULT_TAGS.contains("call");
        assert EventRules.DEFAULT_TAGS.contains("email");
        assert EventRules.DEFAULT_TAGS.contains("schedule");
        assert EventRules.DEFAULT_TAGS.contains("work");
        assert EventRules.DEFAULT_TAGS.contains("social");
        assert EventRules.DEFAULT_TAGS.contains("media");
        assert EventRules.DEFAULT_TAGS.contains("news");
        assert EventRules.DEFAULT_TAGS.contains("health");
        assert EventRules.DEFAULT_TAGS.contains("promo");
        assert EventRules.DEFAULT_TAGS.contains("system");
        assert EventRules.DEFAULT_TAGS.contains("ignore");
        assert EventRules.DEFAULT_TAGS.size() == 15 : "expected 15 default tags";
        assert EventRules.isUrgentEvent("noti", "otp");
        assert EventRules.isUrgentEvent("sms", "unclassified");
        assert !EventRules.isUrgentEvent("sms", "promo");
        assert !EventRules.isUrgentEvent("sms", "ignore");
        assert !EventRules.isUrgentEvent("noti", "chat");
    }

    private static void testGroupKeyAndTagResolution() {
        String gk = EventRules.groupKey("com.bank.app", "alerts", "Bank");
        assert gk.equals("com.bank.app|alerts|Bank") : gk;
        assert EventRules.groupKey(null, null, null).equals("||");

        Map<String, String> overrides = new HashMap<String, String>();
        overrides.put(gk, "payment");

        // O(1) override wins even over promo/sys category
        assert "payment".equals(EventRules.resolveTag(gk, "promo", "t", "b", overrides));
        assert "payment".equals(EventRules.resolveTag(gk, "sys", "t", "b", overrides));

        // Category fallback when no override
        String otherGk = EventRules.groupKey("com.other", "c", "s");
        assert "system".equals(EventRules.resolveTag(otherGk, "sys", "t", "b", overrides));
        assert "system".equals(EventRules.resolveTag(otherGk, "progress", "t", "b", overrides));
        assert "system".equals(EventRules.resolveTag(otherGk, "transport", "t", "b", overrides));
        assert "system".equals(EventRules.resolveTag(otherGk, "service", "t", "b", overrides));
        assert "promo".equals(EventRules.resolveTag(otherGk, "promo", "t", "b", overrides));
        assert "unclassified".equals(EventRules.resolveTag(otherGk, "msg", "t", "b", overrides));
        assert "unclassified".equals(EventRules.resolveTag(otherGk, null, "t", "b", null));
    }

    private static void testTwoTierOverridesAndSevenTagClassifier() {
        String wildcardKey = EventRules.channelWildcardKey("com.bank.app", "alerts");
        assert "com.bank.app|alerts|*".equals(wildcardKey) : wildcardKey;

        Map<String, String> overrides = new HashMap<String, String>();
        overrides.put(wildcardKey, "payment");
        overrides.put(EventRules.groupKey("com.bank.app", "alerts", "MarketingBot"), "ignore");

        // Exact sender override beats channel wildcard, which beats auto-classification
        assert "ignore".equals(EventRules.resolveTag(
                "com.bank.app", "alerts", "MarketingBot", "promo", "결제", "인증번호 123456", overrides));
        // Channel wildcard applies to another sender in same pkg|channel
        assert "payment".equals(EventRules.resolveTag(
                "com.bank.app", "alerts", "OtherSender", "promo", "광고", "할인 쿠폰", overrides));
        // 5-arg overload also delegates to 2-tier lookup
        assert "payment".equals(EventRules.resolveTag(
                EventRules.groupKey("com.bank.app", "alerts", "ThirdSender"), "msg", "t", "b", overrides));

        // 7 primary tags auto-classification (KR + EN, hints + keywords)
        assert "otp".equals(EventRules.resolveTag(
                "com.auth", "general", "Bank", "msg", "본인인증", "[Web발신] 인증번호 482910", null));
        assert "otp".equals(EventRules.resolveTag(
                "com.auth", "2fa_channel", "Auth", null, "Security", "Your verification code is 991200", null));

        assert "payment".equals(EventRules.resolveTag(
                "com.card", "general", "Card", "msg", "승인안내", "일시불 15,000원 카드 결제 승인", null));
        assert "payment".equals(EventRules.resolveTag(
                "com.card", "billing", "Store", null, "Receipt", "Your payment of $12.00 was charged", null));

        assert "delivery".equals(EventRules.resolveTag(
                "com.shop", "general", "CJ", "msg", "배송안내", "고객님 택배가 배송 완료되었습니다", null));
        assert "delivery".equals(EventRules.resolveTag(
                "com.shop", "shipping_updates", "Shop", null, "Order", "Package arrived at front door", null));

        assert "promo".equals(EventRules.resolveTag(
                "com.mart", "general", "Mart", "msg", "(광고) 특가", "오늘만 30% 할인 쿠폰 혜택", null));
        assert "promo".equals(EventRules.resolveTag(
                "com.mart", "marketing", "Shop", null, "Weekend", "Flash sale 20% discount", null));

        assert "system".equals(EventRules.resolveTag(
                "com.android.vending", "updates", "Play", null, "업데이트", "백업 및 동기화가 완료되었습니다", null));
        assert "call".equals(EventRules.resolveTag(
                "com.samsung.android.dialer", "missed", "Dialer", "missed_call", "부재중 전화", "010-0000-0000", null));
        assert "email".equals(EventRules.resolveTag(
                "com.google.android.gm", "mail_main", "Gmail", "email", "Weekly", "Digest", null));
        assert "schedule".equals(EventRules.resolveTag(
                "com.example.calendar", "reminders", "Calendar", "", "일정", "10분 후 회의 시작", null));
        assert "social".equals(EventRules.resolveTag(
                "com.instagram.android", "likes", "IG", "social", "알림", "회원님을 팔로우합니다", null));
        // Anti-collision guards:
        assert "chat".equals(EventRules.resolveTag(
                "com.viber.voip", "default", "Ana", "msg", "Ana", "calling later", null));
        assert "promo".equals(EventRules.resolveTag(
                "com.travel.app", "event_info", "Travel", "", "이벤트", "캐시백 이벤트", null));
        assert "unclassified".equals(EventRules.resolveTag(
                "com.mail.app", "unread", "Inbox", "", "Summary", "3 items waiting", null));
        assert "unclassified".equals(EventRules.resolveTag(
                "com.forum.app", "thread", "Forum", "", "Topic", "New comment posted", null));
        assert "system".equals(EventRules.resolveTag(
                "com.os", "system_alerts", "OS", null, "Battery", "Software update available", null));

        // CRITICAL CONTRACT: category == "msg" (used by SmsReceiver) MUST NOT default to "chat"
        assert "unclassified".equals(EventRules.resolveTag(
                "", "sms", "010-1234-5678", "msg", "010-1234-5678", "내일 오후 2시에 봅시다", null));
        // "chat" resolves via chat channel hints or KR/EN chat keywords
        assert "chat".equals(EventRules.resolveTag(
                "com.kakao.talk", "chat_room", "Alice", "msg", "Alice", "안녕하세요", null));
        assert "chat".equals(EventRules.resolveTag(
                "com.team", "general", "Bob", null, "New message", "Bob replied to your thread", null));
        assert "chat".equals(EventRules.resolveTag(
                "com.app", "general", "Minji", null, "알림", "새 메시지가 도착했습니다", null));
        assert "unclassified".equals(EventRules.resolveTag(
                "com.unknown", "general", "Unknown", null, "Notice", "Regular reminder", null));

        // Channel ID token boundary regressions (must not match substrings like "ad" in "thread")
        assert "unclassified".equals(EventRules.resolveTag(
                "com.forum", "thread", "Forum", null, "Topic", "New reply posted", null));
        assert "unclassified".equals(EventRules.resolveTag(
                "com.mail", "unread", "Inbox", null, "Summary", "3 items waiting", null));
        assert "unclassified".equals(EventRules.resolveTag(
                "com.files", "download", "Files", null, "File", "Ready to view", null));
        assert "chat".equals(EventRules.resolveTag(
                "com.team", "chat_thread", "Alice", null, "Alice", "See you soon", null));
        assert "unclassified".equals(EventRules.resolveTag(
                "com.news", "headline", "Daily", null, "Morning", "Top stories today", null));
        assert "unclassified".equals(EventRules.resolveTag(
                "com.ui", "display", "Monitor", null, "Brightness", "Adjusted to 50%", null));
        assert "promo".equals(EventRules.resolveTag(
                "com.shop", "ads_promo", "Shop", null, "Weekly", "Check this out", null));
        assert "promo".equals(EventRules.resolveTag(
                "com.shop", "ad", "Shop", null, "Weekly", "Check this out", null));
    }

    private static void testThreeTierOverridesNormalizationAndProtectedPackages() {
        assert "a_b".equals(EventRules.sanitizeKeyPart("  a|b  "));
        assert "".equals(EventRules.sanitizeKeyPart(null));
        assert "com.app|ch_1|Alice_Bob".equals(EventRules.normalizedGroupKey(" com.app ", "ch|1", "Alice|Bob"));
        assert "com.app|*|*".equals(EventRules.pkgWildcardKey(" com.app "));
        assert "com.app_x|*|*".equals(EventRules.pkgWildcardKey("com.app|x"));

        Map<String, String> overrides = new HashMap<String, String>();
        overrides.put(EventRules.pkgWildcardKey("com.shop.app"), "delivery");
        overrides.put(EventRules.channelWildcardKey("com.shop.app", "promo_ch"), "promo");
        overrides.put(EventRules.normalizedGroupKey("com.shop.app", "promo_ch", "VIP"), "important");

        assert "important".equals(EventRules.resolveTag(
                "com.shop.app", "promo_ch", "VIP", "msg", "t", "b", overrides));
        assert "promo".equals(EventRules.resolveTag(
                "com.shop.app", "promo_ch", "Other", "msg", "t", "b", overrides));
        assert "delivery".equals(EventRules.resolveTag(
                "com.shop.app", "other_ch", "Anyone", "msg", "t", "b", overrides));
        assert "delivery".equals(EventRules.resolveTag(
                EventRules.normalizedGroupKey("com.shop.app", "other_ch", "Anyone"), "msg", "t", "b", overrides));

        // Protected ignore packages (case-insensitive)
        assert EventRules.isProtectedIgnorePackage("com.samsung.android.messaging");
        assert EventRules.isProtectedIgnorePackage("COM.GOOGLE.ANDROID.APPS.MESSAGING");
        assert EventRules.isProtectedIgnorePackage(" com.android.mms ");
        assert EventRules.isProtectedIgnorePackage("com.android.phone");
        assert EventRules.isProtectedIgnorePackage("com.android.server.telecom");
        assert !EventRules.isProtectedIgnorePackage("com.example.shop");
        assert !EventRules.isProtectedIgnorePackage(null);
        assert !EventRules.isProtectedIgnorePackage("");

        // Empty pkg must not match "|*|*" wildcard
        Map<String, String> badWild = new HashMap<String, String>();
        badWild.put("|*|*", "ignore");
        assert "unclassified".equals(EventRules.resolveTag("", "sms", "010-1234-5678", "msg", "t", "hi", badWild));
    }

    private static void testKnownPackagesAndExpandedHints() {
        // KakaoTalk: default chat, higher-priority tags still win, user override still wins
        assert "chat".equals(EventRules.resolveTag(
                "com.kakao.talk", "new_message_v17", "Alice", "msg", "Alice", "오늘 저녁 어때?", null));
        assert "chat".equals(EventRules.resolveTag(
                "com.kakao.talk", "quiet_new_message", "TeamRoom", "msg", "TeamRoom", "확인했습니다", null));
        assert "otp".equals(EventRules.resolveTag(
                "com.kakao.talk", "new_message_v17", "AuthBot", "msg", "본인인증", "인증번호 123456", null));
        assert "payment".equals(EventRules.resolveTag(
                "com.kakao.talk", "new_message_v17", "Card", "msg", "알림톡", "15,000원 카드 결제 승인", null));
        assert "delivery".equals(EventRules.resolveTag(
                "com.kakao.talk", "new_message_v17", "Courier", "msg", "알림톡", "택배 배송 출발", null));
        assert "promo".equals(EventRules.resolveTag(
                "com.kakao.talk", "new_message_v17", "Brand", "msg", "(광고) 특가", "쿠폰 증정", null));

        Map<String, String> kakaoOverride = new HashMap<String, String>();
        kakaoOverride.put(EventRules.channelWildcardKey("com.kakao.talk", "new_message_v17"), "kakaotalk");
        assert "kakaotalk".equals(EventRules.resolveTag(
                "com.kakao.talk", "new_message_v17", "Alice", "msg", "Alice", "안녕", kakaoOverride));

        // Mixed-case & mainstream messenger packages
        assert "chat".equals(EventRules.resolveTag(
                "com.Slack", "general", "Bob", null, "Bob", "standup time", null));
        assert "chat".equals(EventRules.resolveTag(
                "org.telegram.messenger", "default", "Carol", null, "Carol", "ping", null));
        assert "chat".equals(EventRules.resolveTag(
                "com.nhn.android.band", "1_POST_CHANNEL_1794896186451", "Group", "msg", "Group", "공지", null));

        // Generic chat/messaging channels
        assert "chat".equals(EventRules.resolveTag(
                "com.example.assistant", "messages", "Bot", "msg", "Bot", "hello", null));
        assert "chat".equals(EventRules.resolveTag(
                "com.openai.chatgpt", "chatgpt_messaging", "ChatGPT", null, "ChatGPT", "done", null));

        // Expanded recommendation & system channels/packages
        assert "promo".equals(EventRules.resolveTag(
                "com.twitter.android", "2059301959073689600-recommendations_high_priority_2", "X", null, "Trend", "Check", null));
        assert "system".equals(EventRules.resolveTag(
                "com.google.android.projection.gearhead", "car.default_notification_channel", "Auto", null, "Connected", "Ready", null));
        assert "system".equals(EventRules.resolveTag(
                "com.nhn.android.nmap", "600_NAVIGATION_BACKGROUND_RESTRICTION", "Nav", null, "Notice", "Running", null));

        // Expanded payment / delivery / system keywords
        assert "payment".equals(EventRules.resolveTag(
                "com.shop", "general", "Shop", null, "안내", "환불이 완료되었습니다", null));
        assert "payment".equals(EventRules.resolveTag(
                "com.bank", "general", "Bank", null, "안내", "자동이체 예정입니다", null));
        assert "delivery".equals(EventRules.resolveTag(
                "com.shop", "general", "Shop", null, "안내", "오늘 도착예정입니다", null));
        assert "delivery".equals(EventRules.resolveTag(
                "com.shop", "general", "Shop", null, "안내", "주문하신 상품이 발송완료 되었습니다", null));

        // Critical regression: raw SMS and unrelated channels stay unclassified
        assert "unclassified".equals(EventRules.resolveTag(
                "", "sms", "010-1234-5678", "msg", "010-1234-5678", "내일 오후 2시에 봅시다", null));
        assert "unclassified".equals(EventRules.resolveTag(
                "com.samsung.android.messaging", "CHANNEL_ID_SMS_MMS", "010-1234-5678", "msg", "010-1234-5678", "점심 같이 먹을래?", null));
        assert "unclassified".equals(EventRules.resolveTag(
                "com.forum", "thread", "Forum", null, "Topic", "New reply posted", null));
        assert "unclassified".equals(EventRules.resolveTag(
                "com.mail", "unread", "Inbox", null, "Summary", "3 items waiting", null));
        assert "unclassified".equals(EventRules.resolveTag(
                "com.files", "download", "Files", null, "File", "Ready to view", null));
        assert "unclassified".equals(EventRules.resolveTag(
                "com.news", "headline", "Daily", null, "Morning", "Top stories today", null));
        assert "unclassified".equals(EventRules.resolveTag(
                "com.ui", "display", "Monitor", null, "Brightness", "Adjusted to 50%", null));
    }

    private static void testMessageExtractionAndDedup() {
        long postTime = 1798656312345L;
        long msg1Ts = 1798656300000L;
        long msg2Ts = 1798656310000L;
        List<EventRules.MessageEntry> raw = Arrays.asList(
                new EventRules.MessageEntry("Alice", "첫 번째 메시지", msg1Ts),
                new EventRules.MessageEntry("Alice", "첫 번째 메시지", msg1Ts), // duplicate in same bundle
                new EventRules.MessageEntry("", "   ", msg1Ts), // empty text skipped
                new EventRules.MessageEntry("", "두 번째 메시지", 0L), // fallback sender & postTime
                new EventRules.MessageEntry("Bob", "세 번째 메시지", msg2Ts)
        );
        List<EventRules.MessageEntry> extracted = EventRules.extractMessages(
                raw, "com.chat.app", "TeamRoom", "GroupFallback", postTime);
        assert extracted.size() == 3 : "expected 3 unique messages, got " + extracted.size();
        assert "Alice".equals(extracted.get(0).sender);
        assert "첫 번째 메시지".equals(extracted.get(0).text);
        assert extracted.get(0).tsMs == msg1Ts;

        assert "GroupFallback".equals(extracted.get(1).sender);
        assert "두 번째 메시지".equals(extracted.get(1).text);
        assert extracted.get(1).tsMs == postTime;

        assert "Bob".equals(extracted.get(2).sender);
        assert "세 번째 메시지".equals(extracted.get(2).text);
        assert extracted.get(2).tsMs == msg2Ts;

        assert EventRules.extractMessages(
                new ArrayList<EventRules.MessageEntry>(), "pkg", "room", "s", postTime).isEmpty();
    }

    private static void testShouldDrop() {
        assert EventRules.shouldDrop("ignore", "com.example.app", EventRules.DEFAULT_EXCLUDED_PACKAGES);
        assert EventRules.shouldDrop("chat", "io.github.nowwcastle.naru", EventRules.DEFAULT_EXCLUDED_PACKAGES);
        assert EventRules.shouldDrop("system", "com.android.systemui", EventRules.DEFAULT_EXCLUDED_PACKAGES);
        assert !EventRules.shouldDrop("chat", "com.example.app", EventRules.DEFAULT_EXCLUDED_PACKAGES);
        assert !EventRules.shouldDrop("unclassified", "com.example.app", Collections.<String>emptySet());
    }

    private static void testIsoTimeDayKeyAndClip() {
        long ts = 1798656312345L; // 2026-12-30T18:45:12.345Z
        ZoneId utc = ZoneId.of("UTC");
        ZoneId kst = ZoneId.of("Asia/Seoul");

        String isoUtc = EventRules.isoTime(ts, utc);
        assert isoUtc.equals("2026-12-30T18:45:12.345Z") : isoUtc;
        String isoKst = EventRules.isoTime(ts, kst);
        assert isoKst.equals("2026-12-31T03:45:12.345+09:00") : isoKst;

        assert "2026-12-30".equals(EventRules.dayKey(ts, utc));
        assert "2026-12-31".equals(EventRules.dayKey(ts, kst));

        assert "".equals(EventRules.clip(null, 10));
        assert "".equals(EventRules.clip("abc", 0));
        assert "abc".equals(EventRules.clip("abc", 10));
        assert "ab".equals(EventRules.clip("abc", 2));
        // Surrogate pair boundary must not split high/low surrogate
        String emojiClipped = EventRules.clip("a\uD83D\uDE00b", 2);
        assert "a".equals(emojiClipped) : "expected 'a' without orphan high surrogate, got " + emojiClipped;
    }

    private static void testTimestampNormalization() {
        long fallback = 1798700000000L;
        long ms = 1798689900000L; // 2026-12-31T04:05:00Z / 13:05 KST
        assert EventRules.timestamp(ms, fallback) == ms : "ms unchanged";

        // Microseconds -> ms (reproduces and fixes +58968-03-15 bug)
        long fromMicros = EventRules.timestamp(ms * 1_000L, fallback);
        assert fromMicros == ms : "micros -> ms: " + fromMicros;
        assert "2026-12-31".equals(EventRules.dayKey(fromMicros, ZoneId.of("Asia/Seoul"))) : "expected 2026-12-31";

        // Nanoseconds -> ms
        assert EventRules.timestamp(ms * 1_000_000L, fallback) == ms : "nanos -> ms";
        // Seconds -> ms
        assert EventRules.timestamp(ms / 1_000L, fallback) == ms : "secs -> ms";

        // Out-of-range values fall back safely
        assert EventRules.timestamp(0L, fallback) == fallback : "zero -> fallback";
        assert EventRules.timestamp(-1L, fallback) == fallback : "negative -> fallback";
        assert EventRules.timestamp(500_000L, fallback) == fallback : "small -> fallback";
        assert EventRules.timestamp(Long.MAX_VALUE, fallback) == fallback : "max -> fallback";
        assert EventRules.timestamp(5_000_000_000_000L, fallback) == fallback : "post-2100 ms -> fallback";
    }

    private static void testLiveTimestamp() {
        long now = 1_798_700_000_000L; // 2026-12-31
        long bogus2000 = 946_771_200_000L; // 2000-01-02T00:00:00Z
        assert EventRules.liveTimestamp(bogus2000, now) == now : "2000-01-02 -> now";
        assert EventRules.liveTimestamp(now + 48L * 3600_000L, now) == now : "+48h -> now";
        assert EventRules.liveTimestamp(now - 31L * 86_400_000L, now) == now : "-31d -> now";
        long delayed5d = now - 5L * 86_400_000L;
        assert EventRules.liveTimestamp(delayed5d, now) == delayed5d : "-5d preserved";
        long future23h = now + 23L * 3600_000L;
        assert EventRules.liveTimestamp(future23h, now) == future23h : "+23h preserved";
        assert EventRules.liveTimestamp(0L, now) == now : "0L -> now";
        assert EventRules.liveTimestamp(bogus2000, bogus2000) == bogus2000 : "pre-2020 now skips skew guard";
    }

    private static void testRetryDelayAndRetryAfter() {
        assert EventRules.retryDelayMs(401, 0, 0L, 300_000L) == 30L * 60_000L;
        assert EventRules.retryDelayMs(403, 2, 1_000L, 300_000L) == 30L * 60_000L;

        // Retry-After respected when larger than exponential backoff
        assert EventRules.retryDelayMs(429, 0, 90_000L, 300_000L) == 90_000L;
        // Exponential backoff respected when larger than Retry-After
        assert EventRules.retryDelayMs(503, 2, 1_000L, 300_000L) == 120_000L;
        // Offline cap at status == 0
        assert EventRules.retryDelayMs(0, 6, 0L, 300_000L) == 300_000L;

        assert EventRules.retryAfterMs("12") == 12_000L;
        assert EventRules.retryAfterMs("1.5") == 1_500L;
        assert EventRules.retryAfterMs("999999999999999") == EventRules.RETRY_MAX_MS;
        assert EventRules.retryDelayMs(429, 0, Long.MAX_VALUE, 300_000L) == EventRules.RETRY_MAX_MS;
        assert EventRules.retryAfterMs("bad-header") == 0L;
        assert EventRules.retryAfterMs("Wed, 30 Dec 2026 18:45:22 GMT", 1798656312000L) == 10_000L;
    }

    private static void testCanonicalIdentities() {
        assert "noti|pkg|room|Alice|100|hi".equals(
                EventRules.canonicalIdentityNoti("pkg", "room", "Alice", 100L, "hi"));
        assert "sms|+100|200|body".equals(
                EventRules.canonicalIdentitySms("+100", 200L, "body"));
        assert "audio|content://a|512|300".equals(
                EventRules.canonicalIdentityAudio("content://a", 512L, 300L));
        assert "tag_feedback|pkg|ch|Alice|400|payment".equals(
                EventRules.canonicalIdentityTagFeedback("pkg", "ch", "Alice", 400L, "payment"));
    }

    private static void testDriveRulesHelpers() {
        assert "Naru_Archive".equals(DriveRules.ARCHIVE_NAME);
        assert "2026-12/events".equals(DriveRules.eventsFolderPath("2026-12-30"));
        assert "2026-12-30.jsonl".equals(DriveRules.eventFileName("2026-12-30"));
        assert "2026-12/recordings/calls".equals(DriveRules.recordingsRelPath("2026-12", "calls/test.m4a"));
        assert DriveRules.isEligibleAudio("calls/test.m4a", 1024L);
        assert !DriveRules.isEligibleAudio("calls/.hidden.m4a", 1024L);
        assert !DriveRules.isEligibleAudio("calls/test.tmp", 1024L);
        assert !DriveRules.isEligibleAudio("calls/test.m4a", 0L);

        assert DriveRules.receivedBytes("bytes=0-262143") == 262144L;
        assert DriveRules.receivedBytes("bytes=0-99999999999999999999999999") == 0L;
        assert DriveRules.receivedBytes(null) == 0L;
        assert "bytes 262144-524287/524288".equals(DriveRules.contentRange(262144L, 262144L, 524288L));
        assert DriveRules.eventDelayMs(1000L, 0L, 1) == 45_000L;
        assert DriveRules.eventDelayMs(1000L, 0L, 50) == 0L;

        // DriveRules.mergeJsonlById & extractJsonlIds edge cases
        assert "".equals(DriveRules.mergeJsonlById(null, null));
        assert "".equals(DriveRules.mergeJsonlById("", Collections.<String>emptyList()));
        assert "".equals(DriveRules.mergeJsonlById("not-json\n   \n", Arrays.asList("bad-json", "")));

        String existingJsonl = "{\"v\":1,\"id\":\"e1\",\"n\":1}\n"
                + "corrupt_line_should_skip\n"
                + "{\"v\":1,\"id\":\"e2\",\"n\":2}\n"
                + "{\"v\":1,\"id\":\"e1\",\"n\":99}";
        List<String> incoming = Arrays.asList(
                "{\"v\":1,\"id\":\"e2\",\"n\":200}",
                "invalid_incoming_line",
                "{\"v\":1,\"id\":\"e3\",\"n\":3}",
                "{\"v\":1,\"id\":\"e3\",\"n\":300}",
                "{\"v\":1,\"id\":\"e4\",\"n\":4}"
        );
        String merged = DriveRules.mergeJsonlById(existingJsonl, incoming);
        String expectedMerged = "{\"v\":1,\"id\":\"e1\",\"n\":1}\n"
                + "{\"v\":1,\"id\":\"e2\",\"n\":2}\n"
                + "{\"v\":1,\"id\":\"e3\",\"n\":3}\n"
                + "{\"v\":1,\"id\":\"e4\",\"n\":4}\n";
        assert expectedMerged.equals(merged) : "Unexpected merged JSONL: " + merged;
        assert DriveRules.extractJsonlIds(merged).size() == 4;
        assert DriveRules.extractJsonlIds(merged).containsAll(Arrays.asList("e1", "e2", "e3", "e4"));
    }

    private static void testBilingualLocaleHelper() {
        java.util.Locale prev = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.KOREAN);
            assert L.isKo() : "Korean locale";
            assert "한글".equals(L.t("한글", "English")) : "ko text";
            String koNone = L.aiOnboardingPrompt();
            assert koNone.contains("Google Drive") && koNone.contains("OneDrive") && koNone.contains("WebDAV") : "ko none";
            String koGdrive = L.aiOnboardingPrompt(true, false, false);
            assert koGdrive.contains("Google Drive") && !koGdrive.contains("OneDrive") && koGdrive.contains("./Naru_Archive") : "ko gdrive";
            String koOd = L.aiOnboardingPrompt(false, true, false);
            assert koOd.contains("OneDrive") && !koOd.contains("Google Drive") && koOd.contains("<OneDrive_AppFolder>") : "ko onedrive";
            String koWd = L.aiOnboardingPrompt(false, false, true);
            assert koWd.contains("WebDAV") && !koWd.contains("Google Drive") && !koWd.contains("OneDrive") : "ko webdav";
            String koMulti = L.aiOnboardingPrompt(true, true, false);
            assert koMulti.contains("Google Drive") && koMulti.contains("OneDrive") && !koMulti.contains("WebDAV") && koMulti.contains("<archive_root>") : "ko multi";

            java.util.Locale.setDefault(java.util.Locale.US);
            assert !L.isKo() : "English locale";
            assert "English".equals(L.t("한글", "English")) : "en text";
            String enNone = L.aiOnboardingPrompt();
            assert enNone.contains("Google Drive") && enNone.contains("OneDrive") && enNone.contains("WebDAV") : "en none";
            String enGdrive = L.aiOnboardingPrompt(true, false, false);
            assert enGdrive.contains("my Google Drive Naru_Archive/") && !enGdrive.contains("OneDrive") : "en gdrive";
            String enOd = L.aiOnboardingPrompt(false, true, false);
            assert enOd.contains("OneDrive App Folder") && !enOd.contains("Google Drive") && enOd.contains("<OneDrive_AppFolder>") : "en onedrive";
            String enWd = L.aiOnboardingPrompt(false, false, true);
            assert enWd.contains("HTTPS NAS/WebDAV") && !enWd.contains("Google Drive") && !enWd.contains("OneDrive") : "en webdav";
            String enMulti = L.aiOnboardingPrompt(true, false, true);
            assert enMulti.contains("Google Drive") && enMulti.contains("WebDAV") && !enMulti.contains("OneDrive") && enMulti.contains("<archive_root>") : "en multi";
        } finally {
            java.util.Locale.setDefault(prev);
        }
    }

    private static void testAnonymizedCorpus() throws IOException {
        Path corpusPath = Paths.get("tests", "fixtures", "anonymized_corpus.jsonl");
        if (!Files.exists(corpusPath)) {
            corpusPath = Paths.get("D:", "naru", "tests", "fixtures", "anonymized_corpus.jsonl");
        }
        assert Files.exists(corpusPath) : "Missing fixture: " + corpusPath;

        List<String> lines = Files.readAllLines(corpusPath, StandardCharsets.UTF_8);
        int total = 0;
        int unclassified = 0;
        int otpExpected = 0;
        int otpHit = 0;

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            total++;
            Map<String, Object> row = MiniJson.parseObject(trimmed);
            String id = MiniJson.str(row, "id", "?");
            String pkg = MiniJson.str(row, "pkg", "");
            String app = MiniJson.str(row, "app", "");
            String ch = MiniJson.str(row, "channel_id", "");
            String chName = MiniJson.str(row, "channel_name", "");
            String cat = MiniJson.str(row, "category", "");
            String sender = MiniJson.str(row, "sender", "");
            String sub = MiniJson.str(row, "sub_text", "");
            String title = MiniJson.str(row, "title", "");
            String body = MiniJson.str(row, "body", "");
            String actHints = MiniJson.str(row, "action_hints", "");
            int appCat = (int) MiniJson.lng(row, "app_category", ClassifierEngine.APP_CAT_UNDEFINED);
            boolean isGame = Boolean.TRUE.equals(row.get("is_game"));
            boolean isSys = Boolean.TRUE.equals(row.get("is_system_app"));
            boolean isConv = Boolean.TRUE.equals(row.get("is_conversation"));
            String expectedTag = MiniJson.str(row, "expected_tag", "");

            String gotTag = EventRules.resolveTagOs(
                    pkg, app, ch, chName, sender, cat, sub, title, body,
                    actHints, appCat, isGame, isSys, false, isConv, false, null);
            if ("unclassified".equals(gotTag)) {
                unclassified++;
            }
            if ("otp".equals(expectedTag)) {
                otpExpected++;
                if ("otp".equals(gotTag)) {
                    otpHit++;
                }
            }

            String masked = Masker.maskBodyWithContext(gotTag, title, body);
            List<Object> mustPreserve = MiniJson.list(row, "must_preserve");
            if (mustPreserve != null) {
                for (Object item : mustPreserve) {
                    String s = String.valueOf(item);
                    assert masked.contains(s) : id + " must_preserve missing '" + s + "' in: " + masked;
                }
            }
            List<Object> mustMask = MiniJson.list(row, "must_mask");
            if (mustMask != null) {
                for (Object item : mustMask) {
                    String s = String.valueOf(item);
                    assert !masked.contains(s) : id + " must_mask leaked '" + s + "' in: " + masked;
                }
            }
        }

        assert total > 0 && otpExpected > 0 : "Corpus must not be empty";
        double otpRecall = ((double) otpHit) / otpExpected;
        double unclassifiedRate = ((double) unclassified) / total;
        assert otpRecall == 1.0 : "otp_recall=" + otpRecall;
        assert unclassifiedRate <= 0.04 : "unclassified_rate=" + unclassifiedRate;
    }
}
