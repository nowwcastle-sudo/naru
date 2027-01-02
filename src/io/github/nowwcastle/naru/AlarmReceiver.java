package io.github.nowwcastle.naru;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Handles BOOT_COMPLETED, MY_PACKAGE_REPLACED, and per-lane AlarmManager wake actions.
 */
public final class AlarmReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) {
            return;
        }
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            Config.ensureNaruKey(context);
            NotiService.requestRebindIfNeeded(context);
            BridgeService.start(context);
            SinkDispatcher.kickAll(context);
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
