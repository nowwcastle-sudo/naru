package io.github.nowwcastle.naru;

import android.content.Context;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class WebhookSink implements StorageSink {

    private static final int DISCORD_SLACK_SUBBATCH = 10;
    private static final long MAX_INLINE_RETRY_MS = 5_000L;

    @Override
    public String id() {
        return OutboxStore.SINK_WEBHOOK;
    }

    @Override
    public boolean isEnabled(Context c) {
        return Config.webhookActive(c);
    }

    @Override
    public SinkResult sendEvents(Context c, List<OutboxStore.EventRow> rows) throws IOException {
        if (rows == null || rows.isEmpty()) {
            return new SinkResult(0, 0L, false);
        }

        String url = Config.webhookUrl(c);
        if (url.isEmpty()) {
            return new SinkResult(0, 0L, false);
        }

        OutboxStore db = OutboxStore.get(c);
        Set<String> appFilters = Config.webhookAppFilters(c);
        Set<String> tagFilters = Config.webhookTagFilters(c);
        WebhookClient.WebhookPreset preset = Config.webhookPreset(c);

        int delivered = 0;
        long lastSeq = 0L;
        int chunkLimit = preset == WebhookClient.WebhookPreset.STANDARD
                ? rows.size() : DISCORD_SLACK_SUBBATCH;

        List<WebhookClient.WebhookEvent> chunk = new ArrayList<WebhookClient.WebhookEvent>();
        int chunkChars = 0;
        long chunkMaxSeq = 0L;
        long pendingCommitSeq = 0L;

        for (OutboxStore.EventRow row : rows) {
            if (row.seq > chunkMaxSeq) {
                chunkMaxSeq = row.seq;
            }
            if (!matchesFilters(row, appFilters, tagFilters)) {
                if (chunk.isEmpty()) {
                    db.advanceSinkCursor(id(), chunkMaxSeq);
                    lastSeq = Math.max(lastSeq, chunkMaxSeq);
                }
                continue;
            }
            WebhookClient.WebhookEvent ev = toWebhookEvent(c, row);
            if (ev == null) {
                if (chunk.isEmpty()) {
                    db.advanceSinkCursor(id(), chunkMaxSeq);
                    lastSeq = Math.max(lastSeq, chunkMaxSeq);
                }
                continue;
            }
            if (preset != WebhookClient.WebhookPreset.STANDARD) {
                int lineLen = WebhookClient.formatTextLine(ev).length();
                if (!chunk.isEmpty()) {
                    int nextChars = chunkChars + 1 + lineLen;
                    if (chunk.size() >= chunkLimit
                            || lineLen > WebhookClient.MAX_MESSAGE_CHARS
                            || nextChars > WebhookClient.MAX_MESSAGE_CHARS) {
                        sendSubBatchWithRetry(url, preset, chunk);
                        delivered += chunk.size();
                        db.advanceSinkCursor(id(), pendingCommitSeq);
                        lastSeq = Math.max(lastSeq, pendingCommitSeq);
                        chunk.clear();
                        chunkChars = 0;
                    }
                }
                if (lineLen > WebhookClient.MAX_MESSAGE_CHARS) {
                    sendSubBatchWithRetry(url, preset, Collections.singletonList(ev));
                    delivered += 1;
                    db.advanceSinkCursor(id(), chunkMaxSeq);
                    lastSeq = Math.max(lastSeq, chunkMaxSeq);
                    continue;
                }
                chunkChars = chunk.isEmpty() ? lineLen : (chunkChars + 1 + lineLen);
            }
            chunk.add(ev);
            pendingCommitSeq = chunkMaxSeq;
        }

        if (!chunk.isEmpty()) {
            sendSubBatchWithRetry(url, preset, chunk);
            delivered += chunk.size();
            db.advanceSinkCursor(id(), chunkMaxSeq);
            lastSeq = Math.max(lastSeq, chunkMaxSeq);
        } else if (chunkMaxSeq > lastSeq) {
            db.advanceSinkCursor(id(), chunkMaxSeq);
            lastSeq = chunkMaxSeq;
        }

        return new SinkResult(delivered, lastSeq, false);
    }

    private static void sendSubBatchWithRetry(
            String url,
            WebhookClient.WebhookPreset preset,
            List<WebhookClient.WebhookEvent> batch) throws IOException {
        try {
            WebhookClient.sendBatch(url, preset, batch, System.currentTimeMillis());
        } catch (WebhookClient.WebhookRateLimitException rl) {
            if (rl.retryAfterMs <= MAX_INLINE_RETRY_MS) {
                try {
                    Thread.sleep(Math.max(250L, rl.retryAfterMs));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw rl;
                }
                WebhookClient.sendBatch(url, preset, batch, System.currentTimeMillis());
            } else {
                throw rl;
            }
        }
    }

    private static boolean matchesFilters(
            OutboxStore.EventRow row,
            Set<String> appFilters,
            Set<String> tagFilters) {
        if ("tag_feedback".equals(row.kind) || "audio_meta".equals(row.kind)) {
            return false;
        }
        String tag = (row.tag == null || row.tag.isEmpty()) ? "unclassified" : row.tag;
        if ("ignore".equals(tag)) {
            return false;
        }
        if (appFilters != null && !appFilters.isEmpty()) {
            String pkg = row.pkg == null ? "" : row.pkg;
            if (!appFilters.contains(pkg)) {
                return false;
            }
        }
        if (tagFilters != null && !tagFilters.isEmpty()) {
            if (!tagFilters.contains(tag)) {
                return false;
            }
        }
        return true;
    }

    private static WebhookClient.WebhookEvent toWebhookEvent(Context c, OutboxStore.EventRow row) {
        if (row.payloadJson == null || row.payloadJson.trim().isEmpty()) {
            return null;
        }
        Map<String, Object> m = null;
        try {
            Map<String, Object> parsed = MiniJson.parseObject(row.payloadJson);
            if (parsed != null
                    && parsed.containsKey("ct")
                    && parsed.containsKey("nonce")
                    && Long.valueOf(1L).equals(parsed.get("v"))) {
                String plain = Crypto.decryptLine(Config.getKeySet(c), row.payloadJson);
                m = MiniJson.parseObject(plain);
            } else {
                m = parsed;
            }
        } catch (Exception ignored) {
            return null;
        }
        if (m == null) {
            return null;
        }
        String tag = MiniJson.str(m, "tag", row.tag);
        String title = Masker.maskText(MiniJson.str(m, "title", ""));
        String body = Masker.maskBodyWithContext(tag, title, MiniJson.str(m, "body", ""));
        return new WebhookClient.WebhookEvent(
                row.tsMs,
                MiniJson.str(m, "iso_time", EventRules.isoTime(row.tsMs, null)),
                MiniJson.str(m, "kind", row.kind),
                MiniJson.str(m, "pkg", row.pkg),
                MiniJson.str(m, "app", ""),
                MiniJson.str(m, "channel_id", ""),
                MiniJson.str(m, "category", ""),
                Masker.maskText(MiniJson.str(m, "conversation_key", "")),
                Masker.maskText(MiniJson.str(m, "sender", "")),
                title,
                body,
                tag
        );
    }
}
