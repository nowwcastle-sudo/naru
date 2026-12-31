package io.github.nowwcastle.naru;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.Person;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * NotificationListenerService capturing app notifications into OutboxStore.
 * Supports 30s bundle summary suppression with bounded lastChild eviction,
 * full MessagingStyle extraction, 1024-entry LRU dedup, 2-tier 7-tag resolution,
 * immediate "ignore" drop, and lazy NARU_KEY initialization.
 */
public final class NotiService extends NotificationListenerService {

    private static final long SUMMARY_WAIT_MS = 30_000L;
    private static final long CHILD_EVICT_MS = 5L * 60_000L;
    private static final int MAX_APP_LABEL_CACHE = 512;
    private static final int MAX_SEEN_MSGS = 1024;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService bgExec = Executors.newSingleThreadExecutor();
    private final Map<String, Long> lastChild = new ConcurrentHashMap<String, Long>();
    private final Map<String, String> appLabels = new ConcurrentHashMap<String, String>();
    private final Map<String, Boolean> seenMessages = Collections.synchronizedMap(
            new LinkedHashMap<String, Boolean>(MAX_SEEN_MSGS + 16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > MAX_SEEN_MSGS;
                }
            }
    );

    private static final class NotificationSnapshot {
        final String pkg;
        final long postTime;
        final String channelId;
        final String category;
        final String title;
        final String conversationKey;
        final String fallbackBody;
        final List<EventRules.MessageEntry> messages;

        NotificationSnapshot(
                String pkg,
                long postTime,
                String channelId,
                String category,
                String title,
                String conversationKey,
                String fallbackBody,
                List<EventRules.MessageEntry> messages) {
            this.pkg = pkg;
            this.postTime = postTime;
            this.channelId = channelId;
            this.category = category;
            this.title = title;
            this.conversationKey = conversationKey;
            this.fallbackBody = fallbackBody;
            this.messages = messages;
        }
    }

    public static void requestRebindIfNeeded(Context c) {
        if (c == null) {
            return;
        }
        Context appCtx = c.getApplicationContext();
        try {
            ComponentName cn = new ComponentName(appCtx, NotiService.class);
            NotificationManager nm = (NotificationManager) appCtx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.isNotificationListenerAccessGranted(cn)) {
                NotificationListenerService.requestRebind(cn);
            }
        } catch (Exception ignored) {
            // Best-effort listener rebind across OS versions.
        }
    }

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
        final boolean isSummary = (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0;
        final NotificationSnapshot snap = snapshotNotification(sbn, n, pkg);

        if (isSummary) {
            final long summaryPostedAt = now;
            mainHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    Long childTs = lastChild.get(groupToken);
                    if (childTs != null && Math.abs(childTs.longValue() - summaryPostedAt) <= SUMMARY_WAIT_MS) {
                        return;
                    }
                    processSnapshotAsync(snap);
                }
            }, SUMMARY_WAIT_MS);
            return;
        }

        lastChild.put(groupToken, Long.valueOf(now));
        evictStaleChildren(now);
        processSnapshotAsync(snap);
    }

    private NotificationSnapshot snapshotNotification(
            StatusBarNotification sbn,
            Notification n,
            String pkg) {
        long postTime = EventRules.timestamp(sbn.getPostTime(), System.currentTimeMillis());
        String channelId = EventRules.safe(n.getChannelId());
        String category = EventRules.safe(n.category);
        Bundle extras = n.extras == null ? Bundle.EMPTY : n.extras;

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

        List<EventRules.MessageEntry> msgList = new ArrayList<EventRules.MessageEntry>();
        Parcelable[] messages = getParcelableMessages(extras);
        if (messages != null && messages.length > 0) {
            for (Parcelable p : messages) {
                if (p instanceof Bundle) {
                    Bundle mb = (Bundle) p;
                    String msgText = charSeqStr(mb.getCharSequence("text"));
                    String msgSender = extractMessageSender(mb);
                    long msgTime = EventRules.timestamp(mb.getLong("time", 0L), postTime);
                    if (!msgText.isEmpty()) {
                        msgList.add(new EventRules.MessageEntry(msgSender, msgText, msgTime));
                    }
                }
            }
        }

        String fallbackBody = charSeqStr(extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        if (fallbackBody.isEmpty()) {
            fallbackBody = charSeqStr(extras.getCharSequence(Notification.EXTRA_TEXT));
        }

        return new NotificationSnapshot(
                pkg,
                postTime,
                channelId,
                category,
                title,
                conversationKey,
                fallbackBody,
                msgList);
    }

    private void processSnapshotAsync(final NotificationSnapshot snap) {
        try {
            bgExec.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        storeNotification(snap);
                    } catch (Exception ignored) {
                        // Never allow background notification worker thread to die silently.
                    }
                }
            });
        } catch (RejectedExecutionException ignored) {
            // Service is shutting down via onDestroy().
        }
    }

    private void storeNotification(NotificationSnapshot snap) {
        if (snap == null || !Config.enabled(this) || !Config.notiEnabled(this)) {
            return;
        }
        Set<String> excludedApps = Config.excludedApps(this);
        if (excludedApps.contains(snap.pkg)) {
            return;
        }

        List<EventRules.MessageEntry> entries = EventRules.extractMessages(
                snap.messages,
                snap.pkg,
                snap.conversationKey,
                snap.title,
                snap.postTime);
        if (entries.isEmpty()) {
            if (snap.title.isEmpty() && snap.fallbackBody.isEmpty()) {
                return;
            }
            entries = Collections.singletonList(
                    new EventRules.MessageEntry(snap.title, snap.fallbackBody, snap.postTime));
        }

        // Ensure key exists before building any encrypted envelope.
        if (Config.encryptText(this)) {
            Config.ensureNaruKey(this);
        }

        OutboxStore db = OutboxStore.get(this);
        Map<String, String> overrides = db.tagOverrides();
        String appLabel = null;
        boolean anyInserted = false;

        for (EventRules.MessageEntry entry : entries) {
            String effSender = entry.sender.isEmpty() ? snap.title : entry.sender;
            String canonical = EventRules.canonicalIdentityNoti(
                    snap.pkg, snap.conversationKey, effSender, entry.tsMs, entry.text);
            if (isDuplicateSeen(canonical)) {
                continue;
            }

            String tag = EventRules.resolveTag(
                    snap.pkg,
                    snap.channelId,
                    effSender,
                    snap.category,
                    snap.title,
                    entry.text,
                    overrides);
            if (EventRules.shouldDrop(tag, snap.pkg, excludedApps)) {
                markSeenMessage(canonical);
                continue;
            }

            if (appLabel == null) {
                appLabel = resolveAppLabel(snap.pkg);
            }
            String groupKey = EventRules.groupKey(snap.pkg, snap.channelId, effSender);
            if ("unclassified".equals(tag)) {
                db.upsertUnclassifiedGroup(
                        groupKey,
                        snap.pkg,
                        appLabel,
                        snap.channelId,
                        effSender,
                        snap.title,
                        entry.text,
                        entry.tsMs);
            }

            boolean inserted = db.enqueueBuiltEvent(
                    this,
                    entry.tsMs,
                    "noti",
                    snap.pkg,
                    appLabel,
                    snap.channelId,
                    snap.category,
                    snap.conversationKey,
                    effSender,
                    snap.title,
                    entry.text,
                    tag,
                    canonical,
                    null);
            markSeenMessage(canonical);
            if (inserted) {
                anyInserted = true;
            }
        }

        if (anyInserted) {
            SinkDispatcher.onEventQueued(this);
        }
    }

    private boolean isDuplicateSeen(String canonical) {
        return canonical != null && seenMessages.containsKey(canonical);
    }

    private void markSeenMessage(String canonical) {
        if (canonical != null && !canonical.isEmpty()) {
            seenMessages.put(canonical, Boolean.TRUE);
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
