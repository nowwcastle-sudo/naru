package io.github.nowwcastle.naru;

import android.app.Notification;
import android.app.Person;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * NotificationListenerService capturing app notifications into OutboxStore.
 * Supports 30s bundle summary suppression with bounded lastChild eviction,
 * MessagingStyle extraction, O(1) tag_overrides lookup, immediate "ignore" drop,
 * and lazy NARU_KEY initialization.
 */
public final class NotiService extends NotificationListenerService {

    private static final long SUMMARY_WAIT_MS = 30_000L;
    private static final long CHILD_EVICT_MS = 5L * 60_000L;
    private static final int MAX_APP_LABEL_CACHE = 512;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService bgExec = Executors.newSingleThreadExecutor();
    private final Map<String, Long> lastChild = new ConcurrentHashMap<String, Long>();
    private final Map<String, String> appLabels = new ConcurrentHashMap<String, String>();

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        Config.ensureNaruKey(this);
        BridgeService.start(this);
        SinkDispatcher.kickAll(this);
    }

    @Override
    public void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        bgExec.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onNotificationPosted(final StatusBarNotification sbn) {
        if (sbn == null || sbn.isOngoing()) {
            return;
        }
        if (!Config.enabled(this) || !Config.notiEnabled(this)) {
            return;
        }
        final String pkg = sbn.getPackageName();
        if (pkg == null || pkg.isEmpty() || Config.excludedApps(this).contains(pkg)) {
            return;
        }
        final Notification n = sbn.getNotification();
        if (n == null) {
            return;
        }

        final long now = System.currentTimeMillis();
        final String groupToken = groupToken(pkg, sbn, n);
        boolean isSummary = (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0;

        if (isSummary) {
            final long summaryPostedAt = now;
            mainHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    Long childTs = lastChild.get(groupToken);
                    if (childTs != null && Math.abs(childTs.longValue() - summaryPostedAt) <= SUMMARY_WAIT_MS) {
                        return;
                    }
                    processNotificationAsync(sbn, n, pkg);
                }
            }, SUMMARY_WAIT_MS);
            return;
        }

        lastChild.put(groupToken, Long.valueOf(now));
        evictStaleChildren(now);
        processNotificationAsync(sbn, n, pkg);
    }

    private void processNotificationAsync(
            final StatusBarNotification sbn,
            final Notification n,
            final String pkg) {
        final long postTime = EventRules.timestamp(sbn.getPostTime(), System.currentTimeMillis());
        final String channelId = EventRules.safe(n.getChannelId());
        final String category = EventRules.safe(n.category);
        final Bundle extras = n.extras == null ? Bundle.EMPTY : n.extras;

        bgExec.execute(new Runnable() {
            @Override
            public void run() {
                storeNotification(pkg, postTime, channelId, category, extras);
            }
        });
    }

    private void storeNotification(
            String pkg,
            long tsMs,
            String channelId,
            String category,
            Bundle extras) {
        if (!Config.enabled(this) || !Config.notiEnabled(this)) {
            return;
        }
        if (Config.excludedApps(this).contains(pkg)) {
            return;
        }

        String title = charSeqStr(extras.getCharSequence(Notification.EXTRA_TITLE));
        if (title.isEmpty()) {
            title = charSeqStr(extras.getCharSequence(Notification.EXTRA_TITLE_BIG));
        }
        String conversationKey = charSeqStr(extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE));
        if (conversationKey.isEmpty()) {
            conversationKey = charSeqStr(extras.getCharSequence(Notification.EXTRA_SUB_TEXT));
        }
        if (conversationKey.isEmpty()) {
            conversationKey = title;
        }

        String sender = "";
        String body = "";

        Parcelable[] messages = getParcelableMessages(extras);
        if (messages != null && messages.length > 0) {
            Parcelable last = messages[messages.length - 1];
            if (last instanceof Bundle) {
                Bundle mb = (Bundle) last;
                body = charSeqStr(mb.getCharSequence("text"));
                sender = extractMessageSender(mb);
            }
        }

        if (body.isEmpty()) {
            body = charSeqStr(extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        }
        if (body.isEmpty()) {
            body = charSeqStr(extras.getCharSequence(Notification.EXTRA_TEXT));
        }
        if (sender.isEmpty()) {
            sender = title;
        }
        if (title.isEmpty() && body.isEmpty()) {
            return;
        }

        String appLabel = resolveAppLabel(pkg);
        String groupKey = EventRules.groupKey(pkg, channelId, sender);

        // Ensure key exists before building any encrypted envelope.
        if (Config.encryptText(this)) {
            Config.ensureNaruKey(this);
        }

        OutboxStore db = OutboxStore.get(this);
        String tag = EventRules.resolveTag(groupKey, category, title, body, db.tagOverrides());
        if (EventRules.shouldDrop(tag, pkg, Config.excludedApps(this))) {
            return;
        }

        if ("unclassified".equals(tag)) {
            db.upsertUnclassifiedGroup(groupKey, pkg, appLabel, channelId, sender, title, body, tsMs);
        }

        String canonical = EventRules.canonicalIdentityNoti(pkg, conversationKey, sender, tsMs, body);
        boolean inserted = db.enqueueBuiltEvent(
                this,
                tsMs,
                "noti",
                pkg,
                appLabel,
                channelId,
                category,
                conversationKey,
                sender,
                title,
                body,
                tag,
                canonical,
                null);

        if (inserted) {
            SinkDispatcher.onEventQueued(this);
        }
    }

    @SuppressWarnings("deprecation")
    private static Parcelable[] getParcelableMessages(Bundle extras) {
        if (Build.VERSION.SDK_INT >= 33) {
            return extras.getParcelableArray(Notification.EXTRA_MESSAGES, Parcelable.class);
        }
        return extras.getParcelableArray(Notification.EXTRA_MESSAGES);
    }

    @SuppressWarnings("deprecation")
    private static String extractMessageSender(Bundle msgBundle) {
        String s = charSeqStr(msgBundle.getCharSequence("sender"));
        if (!s.isEmpty()) {
            return s;
        }
        Person person;
        if (Build.VERSION.SDK_INT >= 33) {
            person = msgBundle.getParcelable("sender_person", Person.class);
        } else {
            person = msgBundle.getParcelable("sender_person");
        }
        if (person != null && person.getName() != null) {
            return person.getName().toString().trim();
        }
        return "";
    }

    private String resolveAppLabel(String pkg) {
        String cached = appLabels.get(pkg);
        if (cached != null) {
            return cached;
        }
        String label = pkg;
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = getAppInfo(pm, pkg);
            CharSequence cs = pm.getApplicationLabel(ai);
            if (cs != null && cs.length() > 0) {
                label = cs.toString();
            }
        } catch (Exception ignored) {
            // Fall back to package name.
        }
        if (appLabels.size() >= MAX_APP_LABEL_CACHE) {
            appLabels.clear();
        }
        appLabels.put(pkg, label);
        return label;
    }

    @SuppressWarnings("deprecation")
    private static ApplicationInfo getAppInfo(PackageManager pm, String pkg)
            throws PackageManager.NameNotFoundException {
        if (Build.VERSION.SDK_INT >= 33) {
            return pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0));
        }
        return pm.getApplicationInfo(pkg, 0);
    }

    private void evictStaleChildren(long now) {
        if (lastChild.size() <= 32) {
            return;
        }
        long cutoff = now - CHILD_EVICT_MS;
        Iterator<Map.Entry<String, Long>> it = lastChild.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Long> e = it.next();
            if (e.getValue() == null || e.getValue().longValue() < cutoff) {
                it.remove();
            }
        }
    }

    private static String groupToken(String pkg, StatusBarNotification sbn, Notification n) {
        String gk = sbn.getGroupKey();
        if (gk != null && !gk.isEmpty()) {
            return pkg + "|" + gk;
        }
        String g = n.getGroup();
        return pkg + "|" + (g == null ? sbn.getKey() : g);
    }

    private static String charSeqStr(CharSequence cs) {
        return cs == null ? "" : cs.toString().trim();
    }
}
