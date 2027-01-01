package io.github.nowwcastle.naru;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

public final class BridgeService extends Service {

    private static final String CHANNEL_ID = "naru_bridge_status";
    private static final int NOTICE_ID = 2001;
    private static final long REFRESH_MIN_INTERVAL_MS = 3_000L;

    private static final Object REFRESH_LOCK = new Object();
    private static final Handler REFRESH_HANDLER = new Handler(Looper.getMainLooper());
    private static final ExecutorService REFRESH_EXEC = Executors.newSingleThreadExecutor();
    private static volatile boolean running;
    private static long lastRefreshElapsedMs;
    private static boolean trailingScheduled;
    private static Context pendingAppCtx;

    private static final Runnable TRAILING_RUNNABLE = new Runnable() {
        @Override
        public void run() {
            Context app;
            synchronized (REFRESH_LOCK) {
                trailingScheduled = false;
                app = pendingAppCtx;
                pendingAppCtx = null;
                if (app == null || !running) {
                    return;
                }
                lastRefreshElapsedMs = SystemClock.elapsedRealtime();
            }
            submitRefresh(app);
        }
    };

    public static void start(Context c) {
        if (c == null) {
            return;
        }
        Context app = c.getApplicationContext();
        try {
            app.startForegroundService(new Intent(app, BridgeService.class));
        } catch (IllegalStateException ignored) {
        } catch (SecurityException ignored) {
        }
    }

    public static void refresh(Context c) {
        if (c == null || !running) {
            return;
        }
        final Context app = c.getApplicationContext();
        boolean runNow = false;
        synchronized (REFRESH_LOCK) {
            long now = SystemClock.elapsedRealtime();
            long elapsed = now - lastRefreshElapsedMs;
            if (lastRefreshElapsedMs == 0L || elapsed >= REFRESH_MIN_INTERVAL_MS) {
                lastRefreshElapsedMs = now;
                trailingScheduled = false;
                pendingAppCtx = null;
                REFRESH_HANDLER.removeCallbacks(TRAILING_RUNNABLE);
                runNow = true;
            } else if (!trailingScheduled) {
                trailingScheduled = true;
                pendingAppCtx = app;
                REFRESH_HANDLER.postDelayed(TRAILING_RUNNABLE, REFRESH_MIN_INTERVAL_MS - elapsed);
            } else {
                pendingAppCtx = app;
            }
        }
        if (runNow) {
            submitRefresh(app);
        }
    }

    private static void submitRefresh(final Context app) {
        try {
            REFRESH_EXEC.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        postStatusNotification(app);
                    } catch (Exception ignored) {
                    }
                }
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    private static void postStatusNotification(Context app) {
        if (!running) {
            return;
        }
        NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTICE_ID, buildNotification(app));
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannel(this);
        running = true;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ensureChannel(this);
        Notification notice = buildLightweightNotification(this);
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTICE_ID, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTICE_ID, notice);
        }
        running = true;
        refresh(this);
        return START_STICKY;
    }

    private static Notification buildLightweightNotification(Context c) {
        PendingIntent pi = PendingIntent.getActivity(
                c,
                0,
                new Intent(c, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String title = c.getString(R.string.app_name) + (Config.enabled(c) ? " 실행 중" : " 일시정지");
        return new Notification.Builder(c, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
                .setContentTitle(title)
                .setContentText("상태 확인 중...")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi)
                .build();
    }

    @Override
    public void onDestroy() {
        running = false;
        synchronized (REFRESH_LOCK) {
            trailingScheduled = false;
            pendingAppCtx = null;
            REFRESH_HANDLER.removeCallbacks(TRAILING_RUNNABLE);
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private static void ensureChannel(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID,
                "Naru Sync Status",
                NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Active sinks and pending outbox status");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private static Notification buildNotification(Context c) {
        PendingIntent pi = PendingIntent.getActivity(
                c,
                0,
                new Intent(c, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String title = c.getString(R.string.app_name) + (Config.enabled(c) ? " 실행 중" : " 일시정지");
        String status = statusSummary(c);

        return new Notification.Builder(c, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
                .setContentTitle(title)
                .setContentText(status)
                .setStyle(new Notification.BigTextStyle().bigText(status))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi)
                .build();
    }

    public static String statusSummary(Context c) {
        if (!Config.enabled(c)) {
            return "일시정지됨 (수집·전송 중지)";
        }
        OutboxStore db = OutboxStore.get(c);
        StringBuilder sb = new StringBuilder();
        if (Config.driveActive(c)) {
            sb.append("Drive 활성 (대기 ").append(db.pendingEventsCount(OutboxStore.SINK_GDRIVE)).append("건");
            if (Config.audioEnabled(c)) {
                sb.append(", 녹음 ").append(db.pendingAudioCount()).append("건");
            }
            sb.append(')');
        } else if (Config.isDriveConnected(c)) {
            sb.append("Drive 일시정지");
        } else {
            sb.append("Drive 미연결");
        }

        if (Config.webhookActive(c)) {
            sb.append(" · Webhook 활성 (대기 ")
                    .append(db.pendingEventsCount(OutboxStore.SINK_WEBHOOK))
                    .append("건)");
        }
        int uncl = db.unclassifiedCount();
        if (uncl > 0) {
            sb.append(" · 미분류 ").append(uncl).append("그룹");
        }
        return sb.toString();
    }
}
