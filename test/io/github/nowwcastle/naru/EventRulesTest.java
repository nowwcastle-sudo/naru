package io.github.nowwcastle.naru;

import java.time.ZoneId;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Pure-Java unit tests for EventRules.java and DriveRules.java.
 * Zero android.* imports; executed with `java -ea`.
 */
public final class EventRulesTest {

    public static void main(String[] args) {
        testConstants();
        testGroupKeyAndTagResolution();
        testShouldDrop();
        testIsoTimeDayKeyAndClip();
        testRetryDelayAndRetryAfter();
        testCanonicalIdentities();
        testDriveRulesHelpers();
        System.out.println("EventRulesTest: ALL PASSED");
    }

    private static void testConstants() {
        assert EventRules.SMART_DEBOUNCE_MS == 45_000L : "45s debounce";
        assert EventRules.STABLE_AGE_MS == 60_000L : "60s stable age";
        assert EventRules.UNCLASSIFIED_TTL_MS == 48L * 3600_000L : "48h TTL";
        assert EventRules.UNCLASSIFIED_MAX_GROUPS == 50 : "max 50 groups";
        assert EventRules.DEFAULT_EXCLUDED_PACKAGES.contains("io.github.nowwcastle.naru");
        assert EventRules.DEFAULT_EXCLUDED_PACKAGES.contains("com.android.systemui");
        assert EventRules.DEFAULT_TAGS.contains("ignore");
        assert EventRules.DEFAULT_TAGS.contains("payment");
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
        assert "a|b||1".equals(EventRules.canonicalIdentity("a", "b", null, Long.valueOf(1L)));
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
        assert DriveRules.receivedBytes(null) == 0L;
        assert "bytes 262144-524287/524288".equals(DriveRules.contentRange(262144L, 524288L));
        assert DriveRules.eventDelayMs(1000L, 0L, 1) == 45_000L;
        assert DriveRules.eventDelayMs(1000L, 0L, 50) == 0L;
    }
}
