package io.github.nowwcastle.naru;

import android.app.Notification;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Zero-PII on-device classification audit helper.
 * Emits ONLY aggregate integer counts and built-in tag buckets (non-builtin tags fold into "custom").
 * Zero package names, channel IDs/names, senders, titles, bodies, or credentials ever leave the device.
 */
final class ClassifierAudit {

    private static final String LOG_TAG = "NaruAudit";
    private static final Set<String> BUILTIN_TAGS = new HashSet<String>(EventRules.DEFAULT_TAGS);

    private ClassifierAudit() {}

    static String resolveStoredGroupTag(
            Context c,
            String pkg,
            String app,
            String channelId,
            String sender,
            String title,
            String body,
            Map<String, String> overrides) {
        NotiService.AppMeta meta = NotiService.lookupAppMeta(c, pkg);
        String effApp = (app == null || app.isEmpty()) ? meta.label : app;
        return EventRules.resolveTagOs(
                pkg, effApp, channelId, "", sender, "", "", title, body, "",
                meta.appCategory, meta.isGame, meta.isSystemApp, false, false, false, overrides);
    }

    static void captureAndLog(Context c) {
        if (c == null) {
            return;
        }
        try {
            OutboxStore store = OutboxStore.get(c.getApplicationContext());
            Map<String, Object> summary = buildSummaryMap(c.getApplicationContext(), store);
            Log.i(LOG_TAG, "CLASSIFIER_AUDIT " + MiniJson.stringify(summary));
        } catch (Exception ignored) {
        }
    }

    static Map<String, Object> buildSummaryMap(Context c, OutboxStore store) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        if (c == null || store == null) {
            return out;
        }
        out.put("outboxEvents", inspectOutboxEvents(store));
        out.put("unclassified48hBeforePrune", inspectUnclassifiedGroups(c, store));
        out.put("activeNotis", inspectActiveNotifications(c, store));
        return out;
    }

    private static Map<String, Object> inspectOutboxEvents(OutboxStore store) {
        int total = 0;
        int uncl = 0;
        Map<String, Object> byTag = new TreeMap<String, Object>();
        try {
            SQLiteDatabase rdb = store.getReadableDatabase();
            try (Cursor cur = rdb.rawQuery(
                    "SELECT tag, COUNT(*) FROM events WHERE kind IN ('noti','sms') GROUP BY tag", null)) {
                while (cur.moveToNext()) {
                    String bucket = safeTagBucket(cur.getString(0));
                    int cnt = cur.getInt(1);
                    total += cnt;
                    if ("unclassified".equals(bucket)) {
                        uncl += cnt;
                    }
                    inc(byTag, bucket, cnt);
                }
            }
        } catch (Exception ignored) {
        }
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("total", Integer.valueOf(total));
        res.put("classified", Integer.valueOf(total - uncl));
        res.put("unclassified", Integer.valueOf(uncl));
        res.put("byTag", byTag);
        return res;
    }

    private static Map<String, Object> inspectUnclassifiedGroups(Context c, OutboxStore store) {
        int storedGroups = 0;
        int storedEvents = 0;
        int nowClsGroups = 0;
        int nowClsEvents = 0;
        int remGroups = 0;
        int remEvents = 0;
        Map<String, Object> nowClsByTag = new TreeMap<String, Object>();
        Map<String, String> overrides = store.tagOverrides();
        long cutoff = System.currentTimeMillis() - EventRules.UNCLASSIFIED_TTL_MS;
        try {
            SQLiteDatabase rdb = store.getReadableDatabase();
            try (Cursor cur = rdb.rawQuery(
                    "SELECT group_key, pkg, app, channel_id, sender, sample_title, sample_body, count "
                            + "FROM unclassified_groups WHERE last_seen_ms >= ? ORDER BY last_seen_ms DESC LIMIT ?",
                    new String[]{String.valueOf(cutoff), String.valueOf(EventRules.UNCLASSIFIED_MAX_GROUPS)})) {
                while (cur.moveToNext()) {
                    String gk = EventRules.safe(cur.getString(0));
                    String pkg = EventRules.safe(cur.getString(1));
                    String app = EventRules.safe(cur.getString(2));
                    String ch = EventRules.safe(cur.getString(3));
                    String sender = EventRules.safe(cur.getString(4));
                    String title = EventRules.safe(cur.getString(5));
                    String body = EventRules.safe(cur.getString(6));
                    int cnt = Math.max(1, cur.getInt(7));
                    String[] parts = gk.split("\\|", 3);
                    String effPkg = pkg.isEmpty() && parts.length > 0 ? parts[0] : pkg;
                    String effCh = ch.isEmpty() && parts.length > 1 ? parts[1] : ch;
                    String effSender = (parts.length > 2 && !parts[2].isEmpty()) ? parts[2] : sender;

                    storedGroups++;
                    storedEvents += cnt;
                    String tag = resolveStoredGroupTag(c, effPkg, app, effCh, effSender, title, body, overrides);
                    if ("unclassified".equals(tag)) {
                        remGroups++;
                        remEvents += cnt;
                    } else {
                        nowClsGroups++;
                        nowClsEvents += cnt;
                        inc(nowClsByTag, safeTagBucket(tag), cnt);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        res.put("storedGroups", Integer.valueOf(storedGroups));
        res.put("storedEvents", Integer.valueOf(storedEvents));
        res.put("nowClassifiedGroups", Integer.valueOf(nowClsGroups));
        res.put("nowClassifiedEvents", Integer.valueOf(nowClsEvents));
        res.put("remainingUnclassifiedGroups", Integer.valueOf(remGroups));
        res.put("remainingUnclassifiedEvents", Integer.valueOf(remEvents));
        res.put("nowClassifiedByTag", nowClsByTag);
        return res;
    }

    private static Map<String, Object> inspectActiveNotifications(Context c, OutboxStore store) {
        Map<String, Object> res = new LinkedHashMap<String, Object>();
        NotiService svc = NotiService.activeInstance;
        if (svc == null) {
            res.put("listenerBound", Boolean.FALSE);
            return res;
        }
        res.put("listenerBound", Boolean.TRUE);
        int eligible = 0;
        int v2Cls = 0;
        int v3Cls = 0;
        int hasChanName = 0;
        int hasAppCat = 0;
        int hasConv = 0;
        int hasActions = 0;
        Map<String, Object> v3ByTag = new TreeMap<String, Object>();
        Map<String, String> overrides = store.tagOverrides();
        Set<String> excluded = Config.excludedApps(c);
        try {
            StatusBarNotification[] sbns = svc.getActiveNotifications();
            NotificationListenerService.RankingMap rm = svc.getCurrentRanking();
            if (sbns != null && sbns.length > 0) {
                // Collect group keys with non-summary children so summaries with children are skipped.
                Set<String> groupsWithChild = new HashSet<String>();
                for (int i = 0; i < sbns.length; i++) {
                    StatusBarNotification sbn = sbns[i];
                    if (sbn == null || sbn.isOngoing() || sbn.getNotification() == null) {
                        continue;
                    }
                    Notification n = sbn.getNotification();
                    if ((n.flags & Notification.FLAG_GROUP_SUMMARY) == 0) {
                        String gk = EventRules.safe(sbn.getGroupKey());
                        if (!gk.isEmpty()) {
                            groupsWithChild.add(sbn.getPackageName() + "|" + gk);
                        }
                    }
                }
                Map<String, NotiService.AppMeta> metaCache = new HashMap<String, NotiService.AppMeta>();
                for (int i = 0; i < sbns.length; i++) {
                    StatusBarNotification sbn = sbns[i];
                    if (sbn == null || sbn.isOngoing() || sbn.getNotification() == null) {
                        continue;
                    }
                    String pkg = EventRules.safe(sbn.getPackageName());
                    if (pkg.isEmpty() || excluded.contains(pkg)) {
                        continue;
                    }
                    Notification n = sbn.getNotification();
                    if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) {
                        String gk = pkg + "|" + EventRules.safe(sbn.getGroupKey());
                        if (groupsWithChild.contains(gk)) {
                            continue;
                        }
                    }
                    NotiService.AppMeta meta = metaCache.get(pkg);
                    if (meta == null) {
                        meta = NotiService.lookupAppMeta(c, pkg);
                        metaCache.put(pkg, meta);
                    }
                    Map<String, String> snap = evalSnapshotPair(sbn, rm, meta, overrides);
                    if (snap == null) {
                        continue;
                    }
                    eligible++;
                    if ("1".equals(snap.get("hasChanName"))) hasChanName++;
                    if ("1".equals(snap.get("hasAppCat"))) hasAppCat++;
                    if ("1".equals(snap.get("hasConv"))) hasConv++;
                    if ("1".equals(snap.get("hasActions"))) hasActions++;
                    String v2Tag = snap.get("v2");
                    String v3Tag = snap.get("v3");
                    if (v2Tag != null && !"unclassified".equals(v2Tag)) {
                        v2Cls++;
                    }
                    if (v3Tag != null && !"unclassified".equals(v3Tag)) {
                        v3Cls++;
                    }
                    inc(v3ByTag, safeTagBucket(v3Tag), 1);
                }
            }
        } catch (Exception ignored) {
        }
        res.put("eligible", Integer.valueOf(eligible));
        res.put("v2Classified", Integer.valueOf(v2Cls));
        res.put("v2Unclassified", Integer.valueOf(eligible - v2Cls));
        res.put("v3Classified", Integer.valueOf(v3Cls));
        res.put("v3Unclassified", Integer.valueOf(eligible - v3Cls));
        res.put("signalHasChanName", Integer.valueOf(hasChanName));
        res.put("signalHasAppCat", Integer.valueOf(hasAppCat));
        res.put("signalHasConv", Integer.valueOf(hasConv));
        res.put("signalHasActions", Integer.valueOf(hasActions));
        res.put("v3ByTag", v3ByTag);
        return res;
    }

    private static Map<String, String> evalSnapshotPair(
            StatusBarNotification sbn,
            NotificationListenerService.RankingMap rm,
            NotiService.AppMeta meta,
            Map<String, String> overrides) {
        Notification n = sbn.getNotification();
        if (n == null) {
            return null;
        }
        String pkg = EventRules.safe(sbn.getPackageName());
        String chId = EventRules.safe(n.getChannelId());
        String chName = "";
        boolean isConv = false;
        String sbnKey = EventRules.safe(sbn.getKey());
        if (rm != null && !sbnKey.isEmpty()) {
            try {
                NotificationListenerService.Ranking rk = new NotificationListenerService.Ranking();
                if (rm.getRanking(sbnKey, rk)) {
                    android.app.NotificationChannel nc = rk.getChannel();
                    if (nc != null && nc.getName() != null) {
                        chName = nc.getName().toString().trim();
                    }
                    isConv = (android.os.Build.VERSION.SDK_INT >= 31 && rk.isConversation())
                            || (android.os.Build.VERSION.SDK_INT >= 30 && rk.getConversationShortcutInfo() != null);
                }
            } catch (Exception ignored) {
            }
        }
        String nCat = EventRules.safe(n.category);
        android.os.Bundle ex = n.extras == null ? android.os.Bundle.EMPTY : n.extras;
        String title = cs(ex.getCharSequence(Notification.EXTRA_TITLE));
        if (title.isEmpty()) title = cs(ex.getCharSequence(Notification.EXTRA_TITLE_BIG));
        String body = cs(ex.getCharSequence(Notification.EXTRA_BIG_TEXT));
        if (body.isEmpty()) body = cs(ex.getCharSequence(Notification.EXTRA_TEXT));
        if (body.isEmpty()) {
            CharSequence[] lines = ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines != null && lines.length > 0) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < lines.length && sb.length() < EventRules.MAX_BODY_CHARS; i++) {
                    String ln = cs(lines[i]);
                    if (!ln.isEmpty()) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(ln);
                    }
                }
                body = EventRules.clip(sb, EventRules.MAX_BODY_CHARS);
            }
        }
        if (body.isEmpty()) body = cs(ex.getCharSequence(Notification.EXTRA_INFO_TEXT));
        if (body.isEmpty()) body = cs(n.tickerText);
        String convTitle = cs(ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE));
        String rawSub = cs(ex.getCharSequence(Notification.EXTRA_SUB_TEXT));
        String rawSumm = cs(ex.getCharSequence(Notification.EXTRA_SUMMARY_TEXT));
        String convKey = !convTitle.isEmpty() ? convTitle : (!rawSub.isEmpty() ? rawSub : title);
        StringBuilder subSb = new StringBuilder();
        if (!convTitle.isEmpty()) subSb.append(convTitle);
        if (!rawSub.isEmpty() && !rawSub.equals(convTitle)) {
            if (subSb.length() > 0) subSb.append('\n');
            subSb.append(rawSub);
        }
        if (!rawSumm.isEmpty() && !rawSumm.equals(convTitle) && !rawSumm.equals(rawSub)) {
            if (subSb.length() > 0) subSb.append('\n');
            subSb.append(rawSumm);
        }
        StringBuilder actSb = new StringBuilder();
        if (n.actions != null) {
            for (int i = 0; i < n.actions.length && i < 4 && actSb.length() < 120; i++) {
                if (n.actions[i] != null && n.actions[i].title != null) {
                    String at = n.actions[i].title.toString().trim();
                    if (!at.isEmpty()) {
                        if (actSb.length() > 0) actSb.append(" | ");
                        actSb.append(at);
                    }
                }
            }
        }
        String actionHints = EventRules.clip(actSb, 120);
        boolean isMsg = ex.containsKey(Notification.EXTRA_MESSAGES);
        boolean isOng = (n.flags & Notification.FLAG_ONGOING_EVENT) != 0;

        String v2Tag = EventRules.resolveTagRich(
                pkg, meta.label, chId, title, nCat, convKey, title, body, isMsg, isOng, overrides);
        String v3Tag = EventRules.resolveTagOs(
                pkg, meta.label, chId, chName, title, nCat, subSb.toString(), title, body,
                actionHints, meta.appCategory, meta.isGame, meta.isSystemApp, isMsg, isConv, isOng, overrides);

        Map<String, String> r = new HashMap<String, String>();
        r.put("v2", v2Tag);
        r.put("v3", v3Tag);
        r.put("hasChanName", chName.isEmpty() ? "0" : "1");
        r.put("hasAppCat", (meta.appCategory != ClassifierEngine.APP_CAT_UNDEFINED || meta.isGame || meta.isSystemApp) ? "1" : "0");
        r.put("hasConv", isConv ? "1" : "0");
        r.put("hasActions", actionHints.isEmpty() ? "0" : "1");
        return r;
    }

    private static String cs(CharSequence seq) {
        return seq == null ? "" : seq.toString().trim();
    }

    private static String safeTagBucket(String tag) {
        if (tag == null || tag.isEmpty() || "unclassified".equals(tag)) {
            return "unclassified";
        }
        return BUILTIN_TAGS.contains(tag) ? tag : "custom";
    }

    private static void inc(Map<String, Object> map, String key, int delta) {
        Object cur = map.get(key);
        int next = (cur instanceof Integer ? ((Integer) cur).intValue() : 0) + delta;
        map.put(key, Integer.valueOf(next));
    }
}
