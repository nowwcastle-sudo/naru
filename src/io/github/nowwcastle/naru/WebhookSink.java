package io.github.nowwcastle.naru;

import android.content.Context;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Optional StorageSink for Standard JSON / Discord / Slack webhooks.
 * Filters by app & primary-tag sets, forces Masker sanitization, and advances
 * sink_cursors['webhook'] ONLY after all split message chunks succeed.
 */
public final class WebhookSink implements StorageSink {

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

        Set<String> appFilters = Config.webhookAppFilters(c);
        Set<String> tagFilters = Config.webhookTagFilters(c);
        WebhookClient.WebhookPreset preset = Config.webhookPreset(c);

        List<WebhookClient.WebhookEvent> toSend = new ArrayList<WebhookClient.WebhookEvent>();
        long lastSeq = 0L;

        for (OutboxStore.EventRow row : rows) {
            if (row.seq > lastSeq) {
                lastSeq = row.seq;
            }
            if (!matchesFilters(row, appFilters, tagFilters)) {
                continue;
            }
            toSend.add(toWebhookEvent(row));
        }

        if (!toSend.isEmpty()) {
            WebhookClient.sendBatch(url, preset, toSend, System.currentTimeMillis());
        }

        if (lastSeq > 0L) {
            OutboxStore.get(c).advanceSinkCursor(id(), lastSeq);
        }
        return new SinkResult(toSend.size(), lastSeq, false);
    }

    private static boolean matchesFilters(
            OutboxStore.EventRow row,
            Set<String> appFilters,
            Set<String> tagFilters) {
        if (appFilters != null && !appFilters.isEmpty()) {
            String pkg = row.pkg == null ? "" : row.pkg;
            if (!appFilters.contains(pkg)) {
                return false;
            }
        }
        if (tagFilters != null && !tagFilters.isEmpty()) {
            String tag = (row.tag == null || row.tag.isEmpty()) ? "unclassified" : row.tag;
            if (!tagFilters.contains(tag)) {
                return false;
            }
        }
        return true;
    }

    private static WebhookClient.WebhookEvent toWebhookEvent(OutboxStore.EventRow row) {
        Map<String, Object> m = null;
        try {
            m = MiniJson.parseObject(row.payloadJson);
        } catch (IllegalArgumentException ignored) {
            // Fall back to EventRow metadata if JSON malformed.
        }
        return new WebhookClient.WebhookEvent(
                row.tsMs,
                MiniJson.str(m, "iso_time", EventRules.isoTime(row.tsMs, null)),
                MiniJson.str(m, "kind", row.kind),
                MiniJson.str(m, "pkg", row.pkg),
                MiniJson.str(m, "app", ""),
                MiniJson.str(m, "channel_id", ""),
                MiniJson.str(m, "category", ""),
                MiniJson.str(m, "conversation_key", ""),
                MiniJson.str(m, "sender", ""),
                MiniJson.str(m, "title", ""),
                MiniJson.str(m, "body", ""),
                MiniJson.str(m, "tag", row.tag)
        );
    }
}
