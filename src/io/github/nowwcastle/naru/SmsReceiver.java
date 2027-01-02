package io.github.nowwcastle.naru;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.provider.Telephony;
import android.telephony.SmsMessage;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class SmsReceiver extends BroadcastReceiver {

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();

    private static final class SmsPartAccumulator {
        final String sender;
        final long smscMs;
        final StringBuilder body = new StringBuilder();

        SmsPartAccumulator(String sender, long smscMs) {
            this.sender = sender;
            this.smscMs = smscMs;
        }
    }

    @Override
    public void onReceive(final Context context, final Intent intent) {
        if (context == null || intent == null) {
            return;
        }
        if (!Telephony.Sms.Intents.SMS_RECEIVED_ACTION.equals(intent.getAction())) {
            return;
        }
        if (!Config.isFullVariant(context)
                || !Config.enabled(context)
                || !Config.smsEnabled(context)) {
            return;
        }

        final SmsMessage[] messages = Telephony.Sms.Intents.getMessagesFromIntent(intent);
        if (messages == null || messages.length == 0) {
            return;
        }

        final long now = System.currentTimeMillis();
        final Map<String, SmsPartAccumulator> grouped = new LinkedHashMap<String, SmsPartAccumulator>();
        for (SmsMessage msg : messages) {
            if (msg == null) {
                continue;
            }
            String sender = EventRules.safe(msg.getDisplayOriginatingAddress()).trim();
            if (sender.isEmpty()) {
                sender = EventRules.safe(msg.getOriginatingAddress()).trim();
            }
            String partBody = EventRules.safe(msg.getDisplayMessageBody());
            if (partBody.isEmpty()) {
                partBody = EventRules.safe(msg.getMessageBody());
            }
            long smscMs = EventRules.liveTimestamp(msg.getTimestampMillis(), now);
            SmsPartAccumulator acc = grouped.get(sender);
            if (acc == null) {
                acc = new SmsPartAccumulator(sender, smscMs);
                grouped.put(sender, acc);
            }
            acc.body.append(partBody);
        }

        if (grouped.isEmpty()) {
            return;
        }

        final Context appCtx = context.getApplicationContext();
        final PendingResult pr = goAsync();
        EXEC.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    processGrouped(appCtx, grouped);
                } catch (Exception ignored) {
                } finally {
                    pr.finish();
                }
            }
        });
    }

    private static void processGrouped(Context c, Map<String, SmsPartAccumulator> grouped) {
        if (!Config.isFullVariant(c) || !Config.enabled(c) || !Config.smsEnabled(c)) {
            return;
        }
        if (Config.encryptText(c)) {
            Config.ensureNaruKey(c);
        }

        OutboxStore db = OutboxStore.get(c);
        boolean anyQueued = false;
        boolean anyUrgent = false;

        for (SmsPartAccumulator acc : grouped.values()) {
            String body = acc.body.toString().trim();
            if (body.isEmpty() && acc.sender.isEmpty()) {
                continue;
            }
            String groupKey = EventRules.normalizedGroupKey("", "sms", acc.sender);
            String tag = EventRules.resolveTag(groupKey, "msg", acc.sender, body, db.tagOverrides());
            if ("ignore".equals(tag)) {
                continue;
            }
            if ("unclassified".equals(tag)) {
                db.upsertUnclassifiedGroup(
                        groupKey, "", "SMS", "sms", acc.sender, acc.sender, body, acc.smscMs);
            }

            SmsDedup.recordSms(acc.sender, body, acc.smscMs);
            String canonical = EventRules.canonicalIdentitySms(acc.sender, acc.smscMs, body);
            boolean inserted = db.enqueueBuiltEvent(
                    c,
                    acc.smscMs,
                    "sms",
                    "",
                    "SMS",
                    "sms",
                    "msg",
                    acc.sender,
                    acc.sender,
                    acc.sender,
                    body,
                    tag,
                    canonical,
                    null);
            if (inserted) {
                anyQueued = true;
                if (EventRules.isUrgentEvent("sms", tag)) {
                    anyUrgent = true;
                }
            }
        }

        if (anyQueued) {
            SinkDispatcher.onEventQueued(c, anyUrgent);
        }
    }
}
