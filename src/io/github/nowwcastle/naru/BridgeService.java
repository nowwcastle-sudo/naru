package io.github.nowwcastle.naru;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

public final class BridgeService extends Service {

    private static final String CHANNEL_ID = "naru_bridge_status";
    private static final String ALERT_CHANNEL_ID = "naru_health_alerts";
    private static final int NOTICE_ID = 2001;
    private static final int ALERT_NOTICE_ID = 2002;
    private static final long STALE_CLOUD_MS = 16L * 3600_000L;
    private static final long ALERT_COOLDOWN_MS = 12L * 3600_000L;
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
            maybePostHealthAlert(app, nm);
        }
    }

    private static void maybePostHealthAlert(Context c, NotificationManager nm) {
        if (!Config.enabled(c)) {
            return;
        }
        long now = System.currentTimeMillis();
        if ((now - Config.lastHealthAlertNotiMs(c)) < ALERT_COOLDOWN_MS) {
            return;
        }
        String alertMsg = buildAlertMessage(c, now);
        if (alertMsg == null) {
            return;
        }
        NotificationChannel ch = new NotificationChannel(
                ALERT_CHANNEL_ID, "Naru Health Alerts", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("Token expiry, stale sync, or revoked permission alerts");
        nm.createNotificationChannel(ch);
        PendingIntent pi = PendingIntent.getActivity(
                c, 1, new Intent(c, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification alert = new Notification.Builder(c, ALERT_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(c.getString(R.string.app_name) + L.t(" 점검 필요", " Needs Attention"))
                .setContentText(alertMsg)
                .setStyle(new Notification.BigTextStyle().bigText(alertMsg))
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build();
        nm.notify(ALERT_NOTICE_ID, alert);
        Config.setLastHealthAlertNotiMs(c, now);
    }

    private static String buildAlertMessage(Context c, long now) {
        if (Config.notiEverGranted(c)) {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && !nm.isNotificationListenerAccessGranted(new ComponentName(c, NotiService.class))) {
                return L.t("알림 접근 권한이 해제되어 수집이 멈췄습니다. 탭하여 다시 켜 주세요.", "Notification access was turned off. Tap to re-enable.");
            }
        }
        if (Config.driveActive(c)) {
            String ec = Config.lastDriveErrorCode(c);
            if (Config.driveErrorStreak(c) > 0 && (Config.ERR_AUTH_401.equals(ec) || Config.ERR_SCOPE_403_404.equals(ec))) {
                return L.t("Google Drive 재로그인이 필요합니다 (", "Google Drive sign-in required (") + ec + ").";
            }
        }
        if (Config.onedriveActive(c)) {
            String ec = Config.onedriveErrorCode(c);
            if (Config.onedriveErrorStreak(c) > 0 && (Config.ERR_AUTH_401.equals(ec) || Config.ERR_SCOPE_403_404.equals(ec))) {
                return L.t("OneDrive 재로그인이 필요합니다 (", "OneDrive sign-in required (") + ec + ").";
            }
        }
        if (Config.webdavActive(c)) {
            String ec = Config.webdavErrorCode(c);
            if (Config.webdavErrorStreak(c) > 0 && (Config.ERR_AUTH_401.equals(ec) || Config.ERR_SCOPE_403_404.equals(ec))) {
                return L.t("NAS/WebDAV 인증 확인이 필요합니다 (", "NAS/WebDAV credentials check required (") + ec + ").";
            }
        }
        OutboxStore db = OutboxStore.get(c);
        if (Config.driveActive(c) && db.pendingEventsCount(OutboxStore.SINK_GDRIVE) > 0
                && Config.lastDriveOkMs(c) > 0L && (now - Config.lastDriveOkMs(c)) > STALE_CLOUD_MS) {
            return L.t("Google Drive 전송이 16시간 이상 지연되었습니다.", "Google Drive sync delayed over 16h.");
        }
        if (Config.onedriveActive(c) && db.pendingEventsCount(OutboxStore.SINK_ONEDRIVE) > 0
                && Config.lastOneDriveFlushMs(c) > 0L && (now - Config.lastOneDriveFlushMs(c)) > STALE_CLOUD_MS) {
            return L.t("OneDrive 전송이 16시간 이상 지연되었습니다.", "OneDrive sync delayed over 16h.");
        }
        if (Config.webdavActive(c) && db.pendingEventsCount(OutboxStore.SINK_WEBDAV) > 0
                && Config.lastWebdavFlushMs(c) > 0L && (now - Config.lastWebdavFlushMs(c)) > STALE_CLOUD_MS) {
            return L.t("NAS/WebDAV 전송이 16시간 이상 지연되었습니다.", "NAS/WebDAV sync delayed over 16h.");
        }
        return null;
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
        String title = c.getString(R.string.app_name) + (Config.enabled(c) ? L.t(" 실행 중", " Running") : L.t(" 일시정지", " Paused"));
        return new Notification.Builder(c, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
                .setContentTitle(title)
                .setContentText(L.t("상태 확인 중...", "Checking status..."))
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

        String title = c.getString(R.string.app_name) + (Config.enabled(c) ? L.t(" 실행 중", " Running") : L.t(" 일시정지", " Paused"));
        String status = statusSummary(c);

        Notification.Builder nb = new Notification.Builder(c, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
                .setContentTitle(title)
                .setContentText(status)
                .setStyle(new Notification.BigTextStyle().bigText(status))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi);

        if (!Config.anyCloudConfigured(c)) {
            nb.addAction(new Notification.Action.Builder(
                    null, L.t("초기 설정", "Finish Setup"), pi).build());
        } else {
            PendingIntent syncPi = PendingIntent.getBroadcast(
                    c, 3,
                    new Intent(c, AlarmReceiver.class).setAction(AlarmReceiver.ACTION_SYNC_NOW),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            nb.addAction(new Notification.Action.Builder(
                    null, L.t("지금 동기화", "Sync Now"), syncPi).build());
            int uncl = OutboxStore.get(c).unclassifiedCount();
            if (uncl > 0) {
                Intent triageIntent = new Intent(c, MainActivity.class).putExtra("open_tab", 1);
                PendingIntent triagePi = PendingIntent.getActivity(
                        c, 2, triageIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                nb.addAction(new Notification.Action.Builder(
                        null, L.t("미분류 정리 (" + uncl + ")", "Triage (" + uncl + ")"), triagePi).build());
            }
        }
        return nb.build();
    }

    private static String formatClockHHmm(long tsMs) {
        return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(tsMs));
    }

    public static String statusSummary(Context c) {
        if (!Config.enabled(c)) {
            long until = Config.pauseUntilMs(c);
            if (until > System.currentTimeMillis()) {
                String clock = formatClockHHmm(until);
                return L.t("일시정지됨 (" + clock + " 자동 재개)", "Paused (resumes " + clock + ")");
            }
            return L.t("일시정지됨 (수집·전송 중지)", "Paused (capture & sync stopped)");
        }
        OutboxStore db = OutboxStore.get(c);
        StringBuilder sb = new StringBuilder();
        if (Config.driveActive(c)) {
            sb.append(L.t("Drive 활성 (대기 ", "Drive active (pending ")).append(db.pendingEventsCount(OutboxStore.SINK_GDRIVE)).append(L.t("건", ""));
            if (Config.audioEnabled(c)) {
                sb.append(L.t(", 녹음 ", ", audio ")).append(db.pendingAudioCount()).append(L.t("건", ""));
            }
            sb.append(')');
        } else if (Config.isDriveConnected(c)) {
            sb.append(L.t("Drive 일시정지", "Drive paused"));
        }

        if (Config.onedriveActive(c)) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(L.t("OneDrive 활성 (대기 ", "OneDrive active (pending ")).append(db.pendingEventsCount(OutboxStore.SINK_ONEDRIVE)).append(L.t("건", ""));
            if (Config.onedriveErrorStreak(c) > 0) {
                sb.append(L.t(", 오류 ", ", err ")).append(Config.onedriveErrorCode(c));
            }
            sb.append(')');
        } else if (Config.isOneDriveConnected(c)) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(L.t("OneDrive 일시정지", "OneDrive paused"));
        }

        if (Config.webdavActive(c)) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(L.t("WebDAV 활성 (대기 ", "WebDAV active (pending ")).append(db.pendingEventsCount(OutboxStore.SINK_WEBDAV)).append(L.t("건", ""));
            if (Config.webdavErrorStreak(c) > 0) {
                sb.append(L.t(", 오류 ", ", err ")).append(Config.webdavErrorCode(c));
            }
            sb.append(')');
        } else if (!Config.webdavUrl(c).isEmpty()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(L.t("WebDAV 일시정지", "WebDAV paused"));
        }

        if (Config.webhookActive(c)) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(L.t("Webhook 활성 (대기 ", "Webhook active (pending "))
                    .append(db.pendingEventsCount(OutboxStore.SINK_WEBHOOK))
                    .append(L.t("건)", ")"));
        }

        if (sb.length() == 0) {
            return L.t("저장소 미연결 (탭하여 초기 설정)", "No storage linked (tap to finish setup)");
        }
        int uncl = db.unclassifiedCount();
        if (uncl > 0) {
            sb.append(L.t(" · 미분류 ", " · unclassified ")).append(uncl).append(L.t("그룹", " groups"));
        }
        return sb.toString();
    }
}
