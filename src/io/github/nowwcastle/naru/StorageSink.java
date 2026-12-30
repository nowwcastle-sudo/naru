package io.github.nowwcastle.naru;

import android.content.Context;
import java.io.IOException;
import java.util.List;

/**
 * Decoupled output sink contract for Naru v2.0 (GoogleDriveSink, WebhookSink,
 * and future v1.1 OneDrive / v1.2 WebDAV sinks).
 */
public interface StorageSink {

    final class SinkResult {
        public final int deliveredCount;
        public final long lastSeq;
        public final boolean hasMore;

        public SinkResult(int deliveredCount, long lastSeq, boolean hasMore) {
            this.deliveredCount = deliveredCount;
            this.lastSeq = lastSeq;
            this.hasMore = hasMore;
        }
    }

    String id();

    boolean isEnabled(Context c);

    SinkResult sendEvents(Context c, List<OutboxStore.EventRow> rows) throws IOException;

    default boolean supportsAudio() {
        return false;
    }

    default void uploadNextAudio(Context c, OutboxStore db) throws IOException {
        // Optional for audio-capable sinks.
    }
}
