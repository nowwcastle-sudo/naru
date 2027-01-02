package io.github.nowwcastle.naru;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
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
import android.provider.Telephony;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

public final class NotiService extends NotificationListenerService {

    private static final long SUMMARY_WAIT_MS = 30_000L;
    private static final long CHILD_EVICT_MS = 5L * 60_000L;
    private static final long SMS_PKG_REFRESH_MS = 10L * 60_000L;
    private static final long REPOST_DEDUP_WINDOW_MS = 60_000L;
    private static final int MAX_APP_LABEL_CACHE = 512;
    private static final int MAX_SEEN_MSGS = 1024;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService bgExec = Executors.newSingleThreadExecutor();
    private final Map<String, Long> lastChild = new ConcurrentHashMap<String, Long>();
    private final Map<String, AppMeta> appMetas = new ConcurrentHashMap<String, AppMeta>();
    static volatile NotiService activeInstance;
    private final Map<String, Long> seenMessages = Collections.synchronizedMap(
            new LinkedHashMap<String, Long>(MAX_SEEN_MSGS + 16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                    return size() > MAX_SEEN_MSGS;
                }
            }
    );

    private volatile String cachedDefaultSmsPkg = "";
    private volatile long lastSmsPkgCheckMs;

    static final class AppMeta {
        final String label;
        final int appCategory;
        final boolean isGame;
        final boolean isSystemApp;

        AppMeta(String label, int appCategory, boolean isGame, boolean isSystemApp) {
            this.label = label;
            this.appCategory = appCategory;
            this.isGame = isGame;
            this.isSystemApp = isSystemApp;
        }
    }

    private static final class NotificationSnapshot {
        final String pkg;
        final String sbnKey;
        final long postTime;
        final String channelId;
        final String channelName;
        final String category;
        final String title;
        final String conversationKey;
        final String classifierSubText;
        final String actionHints;
        final String fallbackBody;
        final List<EventRules.MessageEntry> messages;
        final Set<String> missingTimeTexts;
        final boolean isConversation;
        final boolean isOngoing;

        NotificationSnapshot(
                String pkg,
                String sbnKey,
                long postTime,
                String channelId,
                String channelName,
                String category,
                String title,
                String conversationKey,
                String classifierSubText,
                String actionHints,
                String fallbackBody,
                List<EventRules.MessageEntry> messages,
                Set<String> missingTimeTexts,
                boolean isConversation,
                boolean isOngoing) {
            this.pkg = pkg;
            this.sbnKey = sbnKey;
            this.postTime = postTime;
            this.channelId = channelId;
            this.channelName = channelName;
            this.category = category;
            this.title = title;
            this.conversationKey = conversationKey;
            this.classifierSubText = classifierSubText;
            this.actionHints = actionHints;
            this.fallbackBody = fallbackBody;
            this.messages = messages;
            this.missingTimeTexts = missingTimeTexts;
            this.isConversation = isConversation;
            this.isOngoing = isOngoing;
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
        }
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        activeInstance = this;
        Config.ensureNaruKey(this);
        BridgeService.start(this);
        SinkDispatcher.kickAll(this);
        try {
            bgExec.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        ClassifierAudit.captureAndLog(NotiService.this);
                    } catch (Exception ignored) {
                    }
                }
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    @Override
    public void onListenerDisconnected() {
        if (activeInstance == this) {
            activeInstance = null;
        }
        super.onListenerDisconnected();
        requestRebindIfNeeded(this);
    }

    @Override
    public void onDestroy() {
        if (activeInstance == this) {
            activeInstance = null;
        }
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
        RankingMap rm = null;
        try {
            rm = getCurrentRanking();
        } catch (Exception ignored) {
        }
        return snapshotNotification(sbn, n, pkg, rm);
    }

    private NotificationSnapshot snapshotNotification(
            StatusBarNotification sbn,
            Notification n,
            String pkg,
            RankingMap rm) {
        long now = System.currentTimeMillis();
        long postTime = EventRules.liveTimestamp(sbn.getPostTime(), now);
        String sbnKey = EventRules.safe(sbn.getKey());
        String channelId = EventRules.safe(n.getChannelId());
        String channelName = "";
        boolean isConversation = false;
        if (rm != null && !sbnKey.isEmpty()) {
            try {
                Ranking rk = new Ranking();
                if (rm.getRanking(sbnKey, rk)) {
                    NotificationChannel nc = rk.getChannel();
                    if (nc != null && nc.getName() != null) {
                        channelName = nc.getName().toString().trim();
                    }
                    isConversation = (Build.VERSION.SDK_INT >= 31 && rk.isConversation())
                            || (Build.VERSION.SDK_INT >= 30 && rk.getConversationShortcutInfo() != null);
                }
            } catch (Exception ignored) {
            }
        }
        String category = EventRules.safe(n.category);
        Bundle extras = n.extras == null ? Bundle.EMPTY : n.extras;

        String title = charSeqStr(extras.getCharSequence(Notification.EXTRA_TITLE));
        if (title.isEmpty()) {
            title = charSeqStr(extras.getCharSequence(Notification.EXTRA_TITLE_BIG));
        }
        String rawSubText = charSeqStr(extras.getCharSequence(Notification.EXTRA_SUB_TEXT));
        String rawSummaryText = charSeqStr(extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT));
        String convTitle = charSeqStr(extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE));
        String conversationKey = convTitle;
        if (conversationKey.isEmpty()) {
            conversationKey = rawSubText;
        }
        if (conversationKey.isEmpty()) {
            conversationKey = title;
        }
        String classifierSubText = joinUniqueNonEmpty(convTitle, rawSubText, rawSummaryText);
        String actionHints = extractActionHints(n);

        List<EventRules.MessageEntry> msgList = new ArrayList<EventRules.MessageEntry>();
        Set<String> missingTimeTexts = Collections.emptySet();
        Parcelable[] messages = getParcelableMessages(extras);
        if (messages != null && messages.length > 0) {
            for (Parcelable p : messages) {
                if (p instanceof Bundle) {
                    Bundle mb = (Bundle) p;
                    String msgText = charSeqStr(mb.getCharSequence("text"));
                    String msgSender = extractMessageSender(mb);
                    long rawTime = mb.getLong("time", 0L);
                    long validTime = rawTime > 0L ? EventRules.liveTimestamp(rawTime, postTime) : 0L;
                    long msgTime = validTime > 0L ? validTime : postTime;
                    if (!msgText.isEmpty()) {
                        if (validTime == 0L) {
                            if (missingTimeTexts.isEmpty()) {
                                missingTimeTexts = new HashSet<String>();
                            }
                            missingTimeTexts.add(msgText);
                        }
                        msgList.add(new EventRules.MessageEntry(msgSender, msgText, msgTime));
                    }
                }
            }
        }

        String fallbackBody = charSeqStr(extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        if (fallbackBody.isEmpty()) {
            fallbackBody = charSeqStr(extras.getCharSequence(Notification.EXTRA_TEXT));
        }
        if (fallbackBody.isEmpty()) {
            fallbackBody = extractTextLines(extras);
        }
        if (fallbackBody.isEmpty()) {
            fallbackBody = charSeqStr(extras.getCharSequence(Notification.EXTRA_INFO_TEXT));
        }
        if (fallbackBody.isEmpty()) {
            fallbackBody = charSeqStr(n.tickerText);
        }

        return new NotificationSnapshot(
                pkg,
                sbnKey,
                postTime,
                channelId,
                channelName,
                category,
                title,
                conversationKey,
                classifierSubText,
                actionHints,
                fallbackBody,
                msgList,
                missingTimeTexts,
                isConversation,
                (n.flags & Notification.FLAG_ONGOING_EVENT) != 0);
    }

    private void processSnapshotAsync(final NotificationSnapshot snap) {
        try {
            bgExec.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        storeNotification(snap);
                    } catch (Exception ignored) {
                    }
                }
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    private String getCachedDefaultSmsPkg() {
        long now = System.currentTimeMillis();
        if (now - lastSmsPkgCheckMs >= SMS_PKG_REFRESH_MS) {
            try {
                String defPkg = Telephony.Sms.getDefaultSmsPackage(this);
                cachedDefaultSmsPkg = defPkg == null ? "" : defPkg;
            } catch (Exception ignored) {
                cachedDefaultSmsPkg = "";
            }
            lastSmsPkgCheckMs = now;
        }
        return cachedDefaultSmsPkg;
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
        boolean fromFallback = false;
        if (entries.isEmpty()) {
            if (snap.title.isEmpty() && snap.fallbackBody.isEmpty()) {
                return;
            }
            fromFallback = true;
            entries = Collections.singletonList(
                    new EventRules.MessageEntry(snap.title, snap.fallbackBody, snap.postTime));
        }

        if (Config.encryptText(this)) {
            Config.ensureNaruKey(this);
        }

        boolean checkSmsDedup = Config.isFullVariant(this)
                && Config.smsEnabled(this)
                && checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED;
        String defaultSmsPkg = checkSmsDedup ? getCachedDefaultSmsPkg() : "";
        boolean isDefaultSmsApp = !defaultSmsPkg.isEmpty() && defaultSmsPkg.equals(snap.pkg);

        OutboxStore db = OutboxStore.get(this);
        Map<String, String> overrides = db.tagOverrides();
        AppMeta meta = resolveAppMeta(snap.pkg);
        String appLabel = meta.label;
        boolean anyInserted = false;
        boolean anyUrgent = false;

        for (EventRules.MessageEntry entry : entries) {
            String effSender = entry.sender.isEmpty() ? snap.title : entry.sender;
            String canonical = EventRules.canonicalIdentityNoti(
                    snap.pkg, snap.conversationKey, effSender, entry.tsMs, entry.text);
            boolean isRepostCandidate = fromFallback
                    || (entry.tsMs == snap.postTime && snap.missingTimeTexts.contains(entry.text));
            String dedupKey = isRepostCandidate
                    ? buildRepostDedupKey(snap.sbnKey, snap.pkg, snap.conversationKey, effSender, entry.text)
                    : ("e|" + sha256Short(canonical));
            if (isDuplicateSeen(dedupKey, isRepostCandidate, entry.tsMs)) {
                continue;
            }

            // Only skip plain SMS already recorded by SmsReceiver; LMS/MMS/RCS stay intact.
            if (isDefaultSmsApp && SmsDedup.isRecentSmsDuplicate(effSender, entry.text, entry.tsMs)) {
                markSeenMessage(dedupKey, entry.tsMs);
                continue;
            }

            String tag = EventRules.resolveTagOs(
                    snap.pkg,
                    appLabel,
                    snap.channelId,
                    snap.channelName,
                    effSender,
                    snap.category,
                    snap.classifierSubText,
                    snap.title,
                    entry.text,
                    snap.actionHints,
                    meta.appCategory,
                    meta.isGame,
                    meta.isSystemApp,
                    !snap.messages.isEmpty(),
                    snap.isConversation,
                    snap.isOngoing,
                    overrides);
            if (EventRules.shouldDrop(tag, snap.pkg, excludedApps)) {
                markSeenMessage(dedupKey, entry.tsMs);
                continue;
            }
            String groupKey = EventRules.normalizedGroupKey(snap.pkg, snap.channelId, effSender);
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
            markSeenMessage(dedupKey, entry.tsMs);
            if (inserted) {
                anyInserted = true;
                if (EventRules.isUrgentEvent("noti", tag)) {
                    anyUrgent = true;
                }
            }
        }

        if (anyInserted) {
            SinkDispatcher.onEventQueued(this, anyUrgent);
        }
    }

    private boolean isDuplicateSeen(String dedupKey, boolean isRepostCandidate, long tsMs) {
        if (dedupKey == null || dedupKey.isEmpty()) {
            return false;
        }
        Long prevTs = seenMessages.get(dedupKey);
        if (prevTs == null) {
            return false;
        }
        if (!isRepostCandidate) {
            return true;
        }
        return Math.abs(tsMs - prevTs.longValue()) <= REPOST_DEDUP_WINDOW_MS;
    }

    private void markSeenMessage(String dedupKey, long tsMs) {
        if (dedupKey != null && !dedupKey.isEmpty()) {
            seenMessages.put(dedupKey, Long.valueOf(tsMs));
        }
    }

    private static String buildRepostDedupKey(
            String sbnKey,
            String pkg,
            String conversationKey,
            String sender,
            String text) {
        return "r|" + sbnKey + "|" + pkg + "|" + conversationKey + "|" + sender + "|" + sha256Short(text);
    }

    private static String sha256Short(String text) {
        if (text == null || text.isEmpty()) {
            return "0";
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16; i++) {
                int v = digest[i] & 0xFF;
                if (v < 16) {
                    sb.append('0');
                }
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (Exception ignored) {
            return String.valueOf(text.hashCode());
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

    private AppMeta resolveAppMeta(String pkg) {
        AppMeta cached = appMetas.get(pkg);
        if (cached != null) {
            return cached;
        }
        AppMeta meta = lookupAppMeta(this, pkg);
        if (appMetas.size() >= MAX_APP_LABEL_CACHE) {
            appMetas.clear();
        }
        appMetas.put(pkg, meta);
        return meta;
    }

    @SuppressWarnings("deprecation")
    static AppMeta lookupAppMeta(Context c, String pkg) {
        String label = EventRules.safe(pkg);
        int appCat = ClassifierEngine.APP_CAT_UNDEFINED;
        boolean isGame = false;
        boolean isSys = false;
        if (c != null && pkg != null && !pkg.isEmpty()) {
            try {
                PackageManager pm = c.getPackageManager();
                ApplicationInfo ai = getAppInfo(pm, pkg);
                CharSequence cs = pm.getApplicationLabel(ai);
                if (cs != null && cs.length() > 0) {
                    label = cs.toString();
                }
                if (Build.VERSION.SDK_INT >= 26) {
                    appCat = ai.category;
                }
                isGame = (ai.flags & ApplicationInfo.FLAG_IS_GAME) != 0
                        || appCat == ClassifierEngine.APP_CAT_GAME;
                isSys = (ai.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
            } catch (Exception ignored) {
            }
        }
        return new AppMeta(label, appCat, isGame, isSys);
    }

    private static String extractActionHints(Notification n) {
        if (n == null || n.actions == null || n.actions.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int max = Math.min(4, n.actions.length);
        for (int i = 0; i < max; i++) {
            Notification.Action a = n.actions[i];
            if (a == null || a.title == null) {
                continue;
            }
            String t = a.title.toString().trim();
            if (t.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(" | ");
            }
            sb.append(t);
            if (sb.length() >= 120) {
                break;
            }
        }
        return EventRules.clip(sb, 120);
    }

    private static String extractTextLines(Bundle extras) {
        CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        if (lines == null || lines.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            String ln = charSeqStr(lines[i]);
            if (ln.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(ln);
            if (sb.length() >= EventRules.MAX_BODY_CHARS) {
                break;
            }
        }
        return EventRules.clip(sb, EventRules.MAX_BODY_CHARS);
    }

    private static String joinUniqueNonEmpty(String a, String b, String c) {
        StringBuilder sb = new StringBuilder();
        if (!a.isEmpty()) {
            sb.append(a);
        }
        if (!b.isEmpty() && !b.equals(a)) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(b);
        }
        if (!c.isEmpty() && !c.equals(a) && !c.equals(b)) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(c);
        }
        return sb.toString();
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
