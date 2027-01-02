package io.github.nowwcastle.naru;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Handles BOOT_COMPLETED, MY_PACKAGE_REPLACED, snooze resume, quick-sync,
 * and per-lane AlarmManager wake actions.
 */
public final class AlarmReceiver extends BroadcastReceiver {

    static final String ACTION_SYNC_NOW = "io.github.nowwcastle.naru.ACTION_SYNC_NOW";
    static final String ACTION_RESUME_SNOOZE = "io.github.nowwcastle.naru.ACTION_RESUME_SNOOZE";
    private static final int REQ_SNOOZE_RESUME = 201;

    static void scheduleSnoozeWakeup(Context c, long resumeAtMs) {
        if (c == null) {
            return;
        }
        Context app = c.getApplicationContext();
        AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            return;
        }
        Intent intent = new Intent(app, AlarmReceiver.class).setAction(ACTION_RESUME_SNOOZE);
        PendingIntent pi = PendingIntent.getBroadcast(
                app,
                REQ_SNOOZE_RESUME,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        if (resumeAtMs <= 0L) {
            am.cancel(pi);
            return;
        }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, resumeAtMs, pi);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) {
            return;
        }
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            Config.ensureNaruKey(context);
            if (!Config.enabled(context)) {
                long until = Config.pauseUntilMs(context);
                if (until > System.currentTimeMillis()) {
                    scheduleSnoozeWakeup(context, until);
                }
            }
            NotiService.requestRebindIfNeeded(context);
            BridgeService.start(context);
            SinkDispatcher.kickAll(context);
            return;
        }
        if (ACTION_SYNC_NOW.equals(action)) {
            SinkDispatcher.syncNow(context);
            BridgeService.refresh(context);
            return;
        }
        if (ACTION_RESUME_SNOOZE.equals(action)) {
            long until = Config.pauseUntilMs(context);
            if (until > 0L && System.currentTimeMillis() >= until) {
                Config.setPausedWithOptionalSnooze(context, false, 0L);
                BridgeService.refresh(context);
                SinkDispatcher.kickAll(context);
            }
            return;
        }
        if (SinkDispatcher.ACTION_WAKE_DRIVE_EVENTS.equals(action)
                || SinkDispatcher.ACTION_WAKE_DRIVE_AUDIO.equals(action)
                || SinkDispatcher.ACTION_WAKE_ONEDRIVE.equals(action)
                || SinkDispatcher.ACTION_WAKE_WEBDAV.equals(action)
                || SinkDispatcher.ACTION_WAKE_WEBHOOK.equals(action)) {
            SinkDispatcher.onWakeAction(context, action);
        }
    }
}
