package io.github.nowwcastle.naru;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java optional webhook batch formatter and HTTP POST client.
 * Supports STANDARD, DISCORD, and SLACK presets with forced Masker sanitization,
 * <= 2000 char Discord/Slack split/packing, and 429 Retry-After / retry_after parsing.
 */
public final class WebhookClient {

    public static final int MAX_MESSAGE_CHARS = 2000;
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final int MAX_BODY_BYTES = 64 * 1024;

    private WebhookClient() {}

    public enum WebhookPreset {
        STANDARD,
        DISCORD,
        SLACK;

        public static WebhookPreset fromString(String raw) {
            if (raw == null) {
                return STANDARD;
            }
            String norm = raw.trim().toUpperCase(Locale.US);
            if ("DISCORD".equals(norm)) {
                return DISCORD;
            }
            if ("SLACK".equals(norm)) {
                return SLACK;
            }
            return STANDARD;
        }
    }

    public static final class WebhookRateLimitException extends IOException {
        private static final long serialVersionUID = 1L;
        public final long retryAfterMs;

        public WebhookRateLimitException(long retryAfterMs) {
            this(retryAfterMs, "Webhook rate limited (429), retryAfterMs=" + retryAfterMs);
        }

        public WebhookRateLimitException(long retryAfterMs, String message) {
            super(message);
            this.retryAfterMs = Math.max(0L, retryAfterMs);
        }

        public long retryAfterMs() {
            return retryAfterMs;
        }
    }

    public static final class WebhookEvent {
        public final long tsMs;
        public final String isoTime;
        public final String kind;
        public final String pkg;
        public final String app;
        public final String channelId;
        public final String category;
        public final String conversationKey;
        public final String sender;
        public final String title;
        public final String body;
        public final String tag;

        public WebhookEvent(
                long tsMs,
                String isoTime,
                String kind,
                String pkg,
                String app,
                String channelId,
                String category,
                String conversationKey,
                String sender,
                String title,
                String body,
                String tag) {
            this.tsMs = tsMs;
            this.isoTime = EventRules.safe(isoTime);
            this.kind = EventRules.safe(kind);
            this.pkg = EventRules.safe(pkg);
            this.app = EventRules.safe(app);
            this.channelId = EventRules.safe(channelId);
            this.category = EventRules.safe(category);
            this.conversationKey = EventRules.safe(conversationKey);
            this.sender = EventRules.safe(sender);
            this.title = EventRules.safe(title);
            this.body = EventRules.safe(body);
            this.tag = EventRules.safe(tag);
        }
    }

    public static List<String> formatBatches(
            WebhookPreset preset,
            List<WebhookEvent> events,
            long sentMs) {
        if (events == null || events.isEmpty()) {
            return Collections.emptyList();
        }
        WebhookPreset mode = preset == null ? WebhookPreset.STANDARD : preset;
        if (mode == WebhookPreset.STANDARD) {
            List<Map<String, Object>> eventMaps = new ArrayList<Map<String, Object>>(events.size());
            for (WebhookEvent ev : events) {
                Map<String, Object> m = new LinkedHashMap<String, Object>();
                m.put("ts_ms", Long.valueOf(ev.tsMs));
                m.put("iso_time", ev.isoTime);
                m.put("kind", ev.kind);
                m.put("pkg", ev.pkg);
                m.put("app", ev.app);
                m.put("channel_id", ev.channelId);
                m.put("category", ev.category);
                m.put("conversation_key", Masker.maskText(ev.conversationKey));
                m.put("sender", Masker.maskText(ev.sender));
                m.put("title", Masker.maskText(ev.title));
                m.put("body", Masker.maskBodyWithContext(ev.tag, ev.title, ev.body));
                m.put("tag", ev.tag);
                m.put("masked", Boolean.TRUE);
                eventMaps.add(m);
            }
            return Collections.singletonList(MiniJson.obj(
                    "v", Integer.valueOf(2),
                    "source", "naru",
                    "sent_ms", Long.valueOf(sentMs),
                    "events", eventMaps
            ));
        }

        List<String> lines = new ArrayList<String>(events.size());
        for (WebhookEvent ev : events) {
            lines.add(formatTextLine(ev));
        }
        List<String> chunks = packAndSplitMessages(lines, MAX_MESSAGE_CHARS);
        String field = (mode == WebhookPreset.DISCORD) ? "content" : "text";
        List<String> payloads = new ArrayList<String>(chunks.size());
        for (String chunk : chunks) {
            payloads.add(MiniJson.obj(field, chunk));
        }
        return payloads;
    }

    public static void sendBatch(
            String webhookUrl,
            WebhookPreset preset,
            List<WebhookEvent> events,
            long sentMs) throws IOException {
        String url = validateWebhookUrl(webhookUrl);
        List<String> payloads = formatBatches(preset, events, sentMs);
        for (String payload : payloads) {
            postJson(url, payload);
        }
    }

    static String validateWebhookUrl(String webhookUrl) {
        if (webhookUrl == null || webhookUrl.trim().isEmpty()) {
            throw new IllegalArgumentException("webhookUrl must not be empty");
        }
        String url = webhookUrl.trim();
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Malformed webhook URL", e);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.US);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.US);
        if ("https".equals(scheme)) {
            if (host.isEmpty()) {
                throw new IllegalArgumentException("Webhook URL missing host");
            }
            return url;
        }
        if ("http".equals(scheme)) {
            if ("127.0.0.1".equals(host)
                    || "localhost".equals(host)
                    || "[::1]".equals(host)
                    || "::1".equals(host)) {
                return url;
            }
            throw new IllegalArgumentException("Cleartext http:// webhook URL is allowed only for loopback hosts");
        }
        throw new IllegalArgumentException("Unsupported webhook URL scheme");
    }

    private static void postJson(String url, String jsonPayload) throws IOException {
        String validatedUrl = validateWebhookUrl(url);
        byte[] bytes = jsonPayload.getBytes(StandardCharsets.UTF_8);
        HttpURLConnection http = (HttpURLConnection) URI.create(validatedUrl).toURL().openConnection();
        http.setRequestMethod("POST");
        http.setConnectTimeout(CONNECT_TIMEOUT_MS);
        http.setReadTimeout(READ_TIMEOUT_MS);
        http.setInstanceFollowRedirects(false);
        http.setDoOutput(true);
        http.setFixedLengthStreamingMode(bytes.length);
        http.setRequestProperty("Content-Type", "application/json; charset=UTF-8");

        try {
            try (OutputStream out = http.getOutputStream()) {
                out.write(bytes);
            }
            int status = http.getResponseCode();
            InputStream in = status < 400 ? http.getInputStream() : http.getErrorStream();
            String respBody = "";
            if (in != null) {
                try (InputStream s = in) {
                    respBody = new String(DriveRules.readUpTo(s, MAX_BODY_BYTES), StandardCharsets.UTF_8);
                }
            }
            if (status == 429) {
                long retryMs = parseRetryAfterMs(http.getHeaderField("Retry-After"), respBody);
                throw new WebhookRateLimitException(retryMs);
            }
            if (status / 100 != 2) {
                long retryMs = parseRetryAfterMs(http.getHeaderField("Retry-After"), respBody);
                throw new DriveException(status, "webhook HTTP " + status + " " + respBody, retryMs);
            }
        } finally {
            http.disconnect();
        }
    }

    static long parseRetryAfterMs(String retryAfterHeader, String jsonBody) {
        long headerMs = EventRules.retryAfterMs(retryAfterHeader);
        if (headerMs > 0L) {
            return headerMs;
        }
        if (jsonBody != null && !jsonBody.trim().isEmpty()) {
            try {
                Map<String, Object> obj = MiniJson.parseObject(jsonBody);
                double sec = MiniJson.dbl(obj, "retry_after", 0.0);
                if (!Double.isNaN(sec) && !Double.isInfinite(sec) && sec > 0.0) {
                    return Math.round(sec * 1000.0);
                }
            } catch (IllegalArgumentException ignored) {
                // Non-JSON 429 body; fall back to default.
            }
        }
        return 1000L;
    }

    public static String formatTextLine(WebhookEvent ev) {
        String tag = ev.tag.isEmpty() ? "unclassified" : ev.tag;
        String appLabel = ev.app.isEmpty() ? (ev.pkg.isEmpty() ? ev.kind : ev.pkg) : ev.app;
        String sender = Masker.maskText(ev.sender);
        String title = Masker.maskText(ev.title);
        String body = Masker.maskBodyWithContext(ev.tag, ev.title, ev.body);

        StringBuilder sb = new StringBuilder();
        sb.append('[').append(tag).append("] ").append(appLabel);
        if (!sender.isEmpty()) {
            sb.append(" (").append(sender).append(')');
        }
        sb.append(": ");
        if (!title.isEmpty() && !title.equals(sender)) {
            sb.append(title);
            if (!body.isEmpty()) {
                sb.append(" - ");
            }
        }
        sb.append(body);
        return sb.toString();
    }

    private static List<String> packAndSplitMessages(List<String> lines, int maxChars) {
        List<String> out = new ArrayList<String>();
        StringBuilder current = new StringBuilder();

        for (String line : lines) {
            if (line.length() > maxChars) {
                if (current.length() > 0) {
                    out.add(current.toString());
                    current.setLength(0);
                }
                int pos = 0;
                while (pos < line.length()) {
                    int end = Math.min(pos + maxChars, line.length());
                    if (end < line.length()) {
                        int space = line.lastIndexOf(' ', end);
                        if (space > pos + (maxChars / 2)) {
                            end = space;
                        }
                    }
                    end = adjustForSurrogatePair(line, pos, end);
                    String part = line.substring(pos, end).trim();
                    if (part.isEmpty()) {
                        end = adjustForSurrogatePair(line, pos, Math.min(pos + maxChars, line.length()));
                        part = line.substring(pos, end);
                    }
                    if (part.length() > maxChars) {
                        int safeEnd = adjustForSurrogatePair(part, 0, maxChars);
                        part = part.substring(0, safeEnd);
                    }
                    out.add(part);
                    pos = end;
                    while (pos < line.length() && line.charAt(pos) == ' ') {
                        pos++;
                    }
                }
            } else {
                if (current.length() == 0) {
                    current.append(line);
                } else if (current.length() + 1 + line.length() <= maxChars) {
                    current.append('\n').append(line);
                } else {
                    out.add(current.toString());
                    current.setLength(0);
                    current.append(line);
                }
            }
        }
        if (current.length() > 0) {
            out.add(current.toString());
        }
        return out;
    }

    private static int adjustForSurrogatePair(String s, int start, int end) {
        if (end < s.length()
                && end > start + 1
                && Character.isHighSurrogate(s.charAt(end - 1))
                && Character.isLowSurrogate(s.charAt(end))) {
            return end - 1;
        }
        return end;
    }
}
