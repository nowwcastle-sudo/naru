package io.github.nowwcastle.naru;

import java.util.Locale;

/**
 * Thread-safe bounded ring buffer deduplicating plain SMS broadcasts against
 * matching SMS-app notifications within a +/-15 second window.
 */
public final class SmsDedup {

    public static final long WINDOW_MS = 15_000L;
    public static final int MAX_ENTRIES = 64;

    private static final Object LOCK = new Object();
    private static final Entry[] RING = new Entry[MAX_ENTRIES];
    private static int head = 0;
    private static int count = 0;

    private static final class Entry {
        final String normSender;
        final String normBody;
        final long tsMs;

        Entry(String normSender, String normBody, long tsMs) {
            this.normSender = normSender;
            this.normBody = normBody;
            this.tsMs = tsMs;
        }
    }

    private SmsDedup() {}

    public static void recordSms(String sender, String body, long tsMs) {
        String normBody = normalizeBody(body);
        if (normBody.isEmpty()) {
            return;
        }
        String normSender = normalizeSender(sender);
        synchronized (LOCK) {
            RING[head] = new Entry(normSender, normBody, tsMs);
            head = (head + 1) % MAX_ENTRIES;
            if (count < MAX_ENTRIES) {
                count++;
            }
        }
    }

    public static boolean isRecentSmsDuplicate(String sender, String body, long tsMs) {
        String normBody = normalizeBody(body);
        if (normBody.isEmpty()) {
            return false;
        }
        String normSender = normalizeSender(sender);
        synchronized (LOCK) {
            for (int i = 0; i < count; i++) {
                Entry e = RING[i];
                if (e != null
                        && normSender.equals(e.normSender)
                        && normBody.equals(e.normBody)
                        && withinWindow(tsMs, e.tsMs)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static void clearForTest() {
        synchronized (LOCK) {
            for (int i = 0; i < RING.length; i++) {
                RING[i] = null;
            }
            head = 0;
            count = 0;
        }
    }

    private static boolean withinWindow(long a, long b) {
        if (a >= b) {
            long diff = a - b;
            return diff >= 0L && diff <= WINDOW_MS;
        }
        long diff = b - a;
        return diff >= 0L && diff <= WINDOW_MS;
    }

    private static String normalizeSender(String sender) {
        if (sender == null) {
            return "";
        }
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < sender.length(); i++) {
            char c = sender.charAt(i);
            if (c >= '0' && c <= '9') {
                digits.append(c);
            }
        }
        if (digits.length() > 0) {
            return digits.toString();
        }
        return sender.trim().toLowerCase(Locale.US);
    }

    private static String normalizeBody(String body) {
        if (body == null || body.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(body.length());
        boolean inWs = false;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (Character.isWhitespace(c)) {
                if (sb.length() > 0) {
                    inWs = true;
                }
            } else {
                if (inWs) {
                    sb.append(' ');
                    inWs = false;
                }
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
