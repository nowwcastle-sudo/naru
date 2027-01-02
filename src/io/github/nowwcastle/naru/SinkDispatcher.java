package io.github.nowwcastle.naru;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public final class SinkDispatcher {

    public static final String ACTION_WAKE_DRIVE_EVENTS = "io.github.nowwcastle.naru.WAKE_DRIVE_EVENTS";
    public static final String ACTION_WAKE_DRIVE_AUDIO = "io.github.nowwcastle.naru.WAKE_DRIVE_AUDIO";
    public static final String ACTION_WAKE_WEBHOOK = "io.github.nowwcastle.naru.WAKE_WEBHOOK";
    public static final String ACTION_WAKE_ONEDRIVE = "io.github.nowwcastle.naru.WAKE_ONEDRIVE";
    public static final String ACTION_WAKE_WEBDAV = "io.github.nowwcastle.naru.WAKE_WEBDAV";

    private static final int REQUEST_DRIVE_EVENTS = 101;
    private static final int REQUEST_DRIVE_AUDIO = 102;
    private static final int REQUEST_WEBHOOK = 103;
    private static final int REQUEST_ONEDRIVE = 104;
    private static final int REQUEST_WEBDAV = 105;

    private static final long AUDIO_POLL_INTERVAL_MS = 15L * 60_000L;
    private static final int DRIVE_BATCH_LIMIT = 200;
    private static final int WEBHOOK_BATCH_LIMIT = 100;

    private static final GoogleDriveSink DRIVE_SINK = new GoogleDriveSink();
    private static final OneDriveSink ONEDRIVE_SINK = new OneDriveSink();
    private static final WebDavSink WEBDAV_SINK = new WebDavSink();
    private static final WebhookSink WEBHOOK_SINK = new WebhookSink();

    private static final ScheduledExecutorService SCHEDULER =
            Executors.newSingleThreadScheduledExecutor();

    private static final Lane DRIVE_EVENTS_LANE = new Lane(
            "naru:drive_events", ACTION_WAKE_DRIVE_EVENTS, REQUEST_DRIVE_EVENTS, true, 120_000L);
    private static final Lane DRIVE_AUDIO_LANE = new Lane(
            "naru:drive_audio", ACTION_WAKE_DRIVE_AUDIO, REQUEST_DRIVE_AUDIO, false, 600_000L);
    private static final Lane ONEDRIVE_LANE = new Lane(
            "naru:onedrive", ACTION_WAKE_ONEDRIVE, REQUEST_ONEDRIVE, true, 180_000L);
    private static final Lane WEBDAV_LANE = new Lane(
            "naru:webdav", ACTION_WAKE_WEBDAV, REQUEST_WEBDAV, true, 180_000L);
    private static final Lane WEBHOOK_LANE = new Lane(
            "naru:webhook", ACTION_WAKE_WEBHOOK, REQUEST_WEBHOOK, true, 120_000L);

    private SinkDispatcher() {}

    private static final class Lane {
        final String wakeTag;
        final String wakeAction;
        final int requestCode;
        final boolean allowWhileIdle;
        final long wakeTimeoutMs;
        final ExecutorService exec = Executors.newSingleThreadExecutor();
        final Object lock = new Object();

        boolean running;
        boolean pendingReschedule;
        long pendingDelayMs = Long.MAX_VALUE;
        Runnable pendingTask;
        long notBeforeMs;
        int attempts;
        ScheduledFuture<?> future;

        Lane(String wakeTag, String wakeAction, int requestCode,
                boolean allowWhileIdle, long wakeTimeoutMs) {
            this.wakeTag = wakeTag;
            this.wakeAction = wakeAction;
            this.requestCode = requestCode;
            this.allowWhileIdle = allowWhileIdle;
            this.wakeTimeoutMs = wakeTimeoutMs;
        }
    }

    private static boolean isAudioReady(Context c) {
        if (!Config.audioEnabled(c)) {
            return false;
        }
        String treeUri = Config.safTreeUri(c);
        return treeUri != null && !treeUri.isEmpty()
                && SafAudioCollector.hasPersistedSafPermission(c, treeUri);
    }

    private static boolean anyCloudAudioEnabled(Context c) {
        return DRIVE_SINK.isEnabled(c) || ONEDRIVE_SINK.isEnabled(c) || WEBDAV_SINK.isEnabled(c);
    }

    public static void onEventQueued(Context c) {
        onEventQueued(c, false);
    }

    public static void onEventQueued(Context c, boolean urgent) {
        Context app = c.getApplicationContext();
        long now = System.currentTimeMillis();
        if (DRIVE_SINK.isEnabled(app)) {
            int pending = OutboxStore.get(app).pendingEventsCount(DRIVE_SINK.id());
            long delay = urgent ? EventRules.URGENT_DEBOUNCE_MS
                    : DriveRules.eventDelayMs(now, Config.lastDriveFlushMs(app), pending);
            scheduleLane(app, DRIVE_EVENTS_LANE, delay, new Runnable() {
                @Override
                public void run() {
                    drainDriveEvents(app, false);
                }
            });
        }
        if (ONEDRIVE_SINK.isEnabled(app)) {
            int p = OutboxStore.get(app).pendingEventsCount(ONEDRIVE_SINK.id());
            long delay = urgent ? EventRules.URGENT_DEBOUNCE_MS
                    : DriveRules.eventDelayMs(now, Config.lastOneDriveFlushMs(app), p);
            scheduleLane(app, ONEDRIVE_LANE, delay, () -> drainSecondaryCloud(app, ONEDRIVE_SINK, ONEDRIVE_LANE, false));
        }
        if (WEBDAV_SINK.isEnabled(app)) {
            int p = OutboxStore.get(app).pendingEventsCount(WEBDAV_SINK.id());
            long delay = urgent ? EventRules.URGENT_DEBOUNCE_MS
                    : DriveRules.eventDelayMs(now, Config.lastWebdavFlushMs(app), p);
            scheduleLane(app, WEBDAV_LANE, delay, () -> drainSecondaryCloud(app, WEBDAV_SINK, WEBDAV_LANE, false));
        }
        if (WEBHOOK_SINK.isEnabled(app)) {
            long delay = urgent ? Math.min(EventRules.URGENT_DEBOUNCE_MS, Config.webhookBatchMs(app))
                    : Config.webhookBatchMs(app);
            scheduleLane(app, WEBHOOK_LANE, delay, new Runnable() {
                @Override
                public void run() {
                    drainWebhook(app);
                }
            });
        }
        BridgeService.refresh(app);
    }

    static void resetDriveCaches() {
        DRIVE_SINK.resetMemoryCaches();
    }

    static void resetOneDriveCaches() {
        ONEDRIVE_SINK.resetMemoryCache();
    }

    private static void resetBackoff(Lane lane) {
        synchronized (lane.lock) {
            lane.attempts = 0;
            lane.notBeforeMs = 0L;
        }
    }

    public static void syncNow(Context c) {
        Context app = c.getApplicationContext();
        if (DRIVE_SINK.isEnabled(app)) {
            resetBackoff(DRIVE_EVENTS_LANE);
            scheduleLane(app, DRIVE_EVENTS_LANE, 0L, new Runnable() {
                @Override
                public void run() {
                    drainDriveEvents(app, true);
                }
            });
            if (isAudioReady(app)) {
                resetBackoff(DRIVE_AUDIO_LANE);
                scheduleLane(app, DRIVE_AUDIO_LANE, 0L, new Runnable() {
                    @Override
                    public void run() {
                        drainAllCloudAudio(app);
                    }
                });
            }
        } else if (anyCloudAudioEnabled(app) && isAudioReady(app)) {
            resetBackoff(DRIVE_AUDIO_LANE);
            scheduleLane(app, DRIVE_AUDIO_LANE, 0L, () -> drainAllCloudAudio(app));
        }
        if (ONEDRIVE_SINK.isEnabled(app)) {
            resetBackoff(ONEDRIVE_LANE);
            scheduleLane(app, ONEDRIVE_LANE, 0L, () -> drainSecondaryCloud(app, ONEDRIVE_SINK, ONEDRIVE_LANE, true));
        }
        if (WEBDAV_SINK.isEnabled(app)) {
            resetBackoff(WEBDAV_LANE);
            scheduleLane(app, WEBDAV_LANE, 0L, () -> drainSecondaryCloud(app, WEBDAV_SINK, WEBDAV_LANE, true));
        }
        if (WEBHOOK_SINK.isEnabled(app)) {
            resetBackoff(WEBHOOK_LANE);
            scheduleLane(app, WEBHOOK_LANE, 0L, new Runnable() {
                @Override
                public void run() {
                    drainWebhook(app);
                }
            });
        }
        BridgeService.refresh(app);
    }

    public static void kickAll(Context c) {
        Context app = c.getApplicationContext();
        if (DRIVE_SINK.isEnabled(app)) {
            resetBackoff(DRIVE_EVENTS_LANE);
            scheduleLane(app, DRIVE_EVENTS_LANE, 0L, new Runnable() {
                @Override
                public void run() {
                    drainDriveEvents(app, false);
                }
            });
            if (isAudioReady(app)) {
                resetBackoff(DRIVE_AUDIO_LANE);
                scheduleLane(app, DRIVE_AUDIO_LANE, 0L, new Runnable() {
                    @Override
                    public void run() {
                        drainAllCloudAudio(app);
                    }
                });
            }
        } else if (anyCloudAudioEnabled(app) && isAudioReady(app)) {
            resetBackoff(DRIVE_AUDIO_LANE);
            scheduleLane(app, DRIVE_AUDIO_LANE, 0L, () -> drainAllCloudAudio(app));
        }
        if (ONEDRIVE_SINK.isEnabled(app)) {
            resetBackoff(ONEDRIVE_LANE);
            scheduleLane(app, ONEDRIVE_LANE, 0L, () -> drainSecondaryCloud(app, ONEDRIVE_SINK, ONEDRIVE_LANE, false));
        }
        if (WEBDAV_SINK.isEnabled(app)) {
            resetBackoff(WEBDAV_LANE);
            scheduleLane(app, WEBDAV_LANE, 0L, () -> drainSecondaryCloud(app, WEBDAV_SINK, WEBDAV_LANE, false));
        }
        if (WEBHOOK_SINK.isEnabled(app)) {
            resetBackoff(WEBHOOK_LANE);
            scheduleLane(app, WEBHOOK_LANE, 0L, new Runnable() {
                @Override
                public void run() {
                    drainWebhook(app);
                }
            });
        }
        BridgeService.refresh(app);
    }

    public static void kickAudio(Context c) {
        Context app = c.getApplicationContext();
        if (anyCloudAudioEnabled(app) && isAudioReady(app)) {
            resetBackoff(DRIVE_AUDIO_LANE);
            scheduleLane(app, DRIVE_AUDIO_LANE, 0L, () -> drainAllCloudAudio(app));
        }
        BridgeService.refresh(app);
    }

    public static void ensureDriveKitAsync(Context c) {
        final Context app = c.getApplicationContext();
        if (!DRIVE_SINK.isEnabled(app)) {
            return;
        }
        resetBackoff(DRIVE_EVENTS_LANE);
        scheduleLane(app, DRIVE_EVENTS_LANE, 0L, new Runnable() {
            @Override
            public void run() {
                drainDriveEvents(app, false);
            }
        });
    }

    public static void onWakeAction(Context c, String action) {
        Context app = c.getApplicationContext();
        if (ACTION_WAKE_DRIVE_EVENTS.equals(action)) {
            if (DRIVE_SINK.isEnabled(app)) {
                scheduleLane(app, DRIVE_EVENTS_LANE, 0L, new Runnable() {
                    @Override
                    public void run() {
                        drainDriveEvents(app, false);
                    }
                });
            }
        } else if (ACTION_WAKE_DRIVE_AUDIO.equals(action)) {
            if (anyCloudAudioEnabled(app) && isAudioReady(app)) {
                scheduleLane(app, DRIVE_AUDIO_LANE, 0L, () -> drainAllCloudAudio(app));
            } else {
                cancelAlarm(app, DRIVE_AUDIO_LANE);
            }
        } else if (ACTION_WAKE_ONEDRIVE.equals(action)) {
            if (ONEDRIVE_SINK.isEnabled(app)) {
                scheduleLane(app, ONEDRIVE_LANE, 0L, () -> drainSecondaryCloud(app, ONEDRIVE_SINK, ONEDRIVE_LANE, false));
            }
        } else if (ACTION_WAKE_WEBDAV.equals(action)) {
            if (WEBDAV_SINK.isEnabled(app)) {
                scheduleLane(app, WEBDAV_LANE, 0L, () -> drainSecondaryCloud(app, WEBDAV_SINK, WEBDAV_LANE, false));
            }
        } else if (ACTION_WAKE_WEBHOOK.equals(action)) {
            if (WEBHOOK_SINK.isEnabled(app)) {
                scheduleLane(app, WEBHOOK_LANE, 0L, new Runnable() {
                    @Override
                    public void run() {
                        drainWebhook(app);
                    }
                });
            }
        }
    }

    private static void scheduleLane(
            final Context c, final Lane lane, long requestedDelayMs, final Runnable task) {
        long now = System.currentTimeMillis();
        long clampedDelay = Math.max(0L, requestedDelayMs);
        long effectiveDelay;
        synchronized (lane.lock) {
            if (lane.running) {
                lane.pendingReschedule = true;
                lane.pendingDelayMs = Math.min(lane.pendingDelayMs, clampedDelay);
                lane.pendingTask = task;
                return;
            }
            lane.pendingReschedule = false;
            lane.pendingDelayMs = Long.MAX_VALUE;
            lane.pendingTask = null;
            long backoffDelay = Math.max(0L, lane.notBeforeMs - now);
            effectiveDelay = Math.max(clampedDelay, backoffDelay);
            if (lane.future != null) {
                lane.future.cancel(false);
                lane.future = null;
            }
            if (effectiveDelay <= 0L) {
                lane.running = true;
                cancelAlarm(c, lane);
                final PowerManager.WakeLock wl = acquireWakeLock(c, lane);
                try {
                    lane.exec.execute(wrapWithWakeLock(c, lane, task, wl));
                } catch (RejectedExecutionException rex) {
                    lane.running = false;
                    releaseWakeLock(wl);
                }
                return;
            }
            setAlarm(c, lane, now + effectiveDelay);
            lane.future = SCHEDULER.schedule(new Runnable() {
                @Override
                public void run() {
                    final PowerManager.WakeLock wl;
                    synchronized (lane.lock) {
                        if (lane.running) {
                            return;
                        }
                        lane.running = true;
                        lane.future = null;
                        lane.pendingReschedule = false;
                        lane.pendingDelayMs = Long.MAX_VALUE;
                        lane.pendingTask = null;
                        cancelAlarm(c, lane);
                        wl = acquireWakeLock(c, lane);
                    }
                    try {
                        lane.exec.execute(wrapWithWakeLock(c, lane, task, wl));
                    } catch (RejectedExecutionException rex) {
                        synchronized (lane.lock) {
                            lane.running = false;
                        }
                        releaseWakeLock(wl);
                    }
                }
            }, effectiveDelay, TimeUnit.MILLISECONDS);
        }
    }

    private static PowerManager.WakeLock acquireWakeLock(Context c, Lane lane) {
        PowerManager.WakeLock wl = null;
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, lane.wakeTag);
                wl.setReferenceCounted(false);
                wl.acquire(lane.wakeTimeoutMs);
            }
        } catch (Exception ignored) {
            wl = null;
        }
        return wl;
    }

    private static void releaseWakeLock(PowerManager.WakeLock wl) {
        if (wl != null) {
            try {
                if (wl.isHeld()) {
                    wl.release();
                }
            } catch (Exception ignored) {
                // Ignore wake lock release errors.
            }
        }
    }

    private static Runnable wrapWithWakeLock(
            final Context c, final Lane lane, final Runnable task, final PowerManager.WakeLock wl) {
        return new Runnable() {
            @Override
            public void run() {
                try {
                    task.run();
                } finally {
                    boolean doReschedule;
                    long rescheduleDelay;
                    Runnable nextTask;
                    synchronized (lane.lock) {
                        lane.running = false;
                        doReschedule = lane.pendingReschedule;
                        rescheduleDelay = lane.pendingDelayMs;
                        nextTask = lane.pendingTask != null ? lane.pendingTask : task;
                        lane.pendingReschedule = false;
                        lane.pendingDelayMs = Long.MAX_VALUE;
                        lane.pendingTask = null;
                    }
                    if (doReschedule) {
                        scheduleLane(c, lane, rescheduleDelay, nextTask);
                    }
                    releaseWakeLock(wl);
                    BridgeService.refresh(c);
                }
            }
        };
    }

    private static String classifyDriveError(Throwable t) {
        if (t instanceof GoogleDriveSink.CacheIoException) {
            return Config.ERR_CACHE_IO;
        }
        if (t instanceof DriveException) {
            int status = ((DriveException) t).status;
            if (status == 401) {
                return Config.ERR_AUTH_401;
            }
            if (status == 403 || status == 404) {
                return Config.ERR_SCOPE_403_404;
            }
            if (status == 429) {
                return Config.ERR_RATE_429;
            }
            if (status >= 500 && status < 600) {
                return Config.ERR_SERVER_5XX;
            }
        }
        return Config.ERR_NET_IO;
    }

    private static void drainDriveEvents(Context c, boolean forcePullOverrides) {
        if (!DRIVE_SINK.isEnabled(c)) {
            return;
        }
        OutboxStore db = OutboxStore.get(c);
        try {
            DRIVE_SINK.ensureDriveKit(c);
            while (DRIVE_SINK.isEnabled(c)) {
                List<OutboxStore.EventRow> batch = db.readBatchForSink(DRIVE_SINK.id(), DRIVE_BATCH_LIMIT);
                if (batch.isEmpty()) {
                    break;
                }
                DRIVE_SINK.sendEvents(c, batch);
            }
            if (forcePullOverrides) {
                DRIVE_SINK.pullRemoteOverridesIfDue(c, true);
            }
            Config.recordDriveSuccess(c, System.currentTimeMillis());
            synchronized (DRIVE_EVENTS_LANE.lock) {
                DRIVE_EVENTS_LANE.attempts = 0;
                DRIVE_EVENTS_LANE.notBeforeMs = 0L;
            }
            db.purge(DriveRules.dayKey(System.currentTimeMillis()), protectedSinkIds(c));
            cancelAlarm(c, DRIVE_EVENTS_LANE);
        } catch (GoogleDriveSink.CacheIoException e) {
            Config.recordDriveError(c, Config.ERR_CACHE_IO, e.getMessage(), System.currentTimeMillis());
            scheduleBackoff(c, DRIVE_EVENTS_LANE, 0, 0L);
        } catch (DriveException e) {
            Config.recordDriveError(c, classifyDriveError(e), e.getMessage(), System.currentTimeMillis());
            scheduleBackoff(c, DRIVE_EVENTS_LANE, e.status, e.retryAfterMs);
        } catch (IOException e) {
            Config.recordDriveError(c, Config.ERR_NET_IO, e.getMessage(), System.currentTimeMillis());
            scheduleBackoff(c, DRIVE_EVENTS_LANE, 0, 0L);
        } catch (Exception e) {
            Config.recordDriveError(c, classifyDriveError(e), e.getMessage(), System.currentTimeMillis());
            scheduleBackoff(c, DRIVE_EVENTS_LANE, 0, 0L);
        }
    }

    private static void drainAllCloudAudio(Context c) {
        if (!anyCloudAudioEnabled(c) || !isAudioReady(c)) {
            cancelAlarm(c, DRIVE_AUDIO_LANE);
            return;
        }
        OutboxStore db = OutboxStore.get(c);
        SafAudioCollector.ScanResult scanResult = SafAudioCollector.scan(c);
        Exception lastErr = null;
        if (DRIVE_SINK.isEnabled(c) && isAudioReady(c)) {
            try {
                while (DRIVE_SINK.isEnabled(c) && isAudioReady(c)) {
                    OutboxStore.AudioUploadRow next = db.nextAudioUpload(System.currentTimeMillis());
                    if (next == null) break;
                    DRIVE_SINK.uploadNextAudio(c, db);
                }
            } catch (Exception e) {
                lastErr = e;
            }
        }
        if (ONEDRIVE_SINK.isEnabled(c) && isAudioReady(c)) {
            try {
                while (ONEDRIVE_SINK.isEnabled(c) && isAudioReady(c)) {
                    OutboxStore.AudioUploadRow next = db.nextAudioForSink(ONEDRIVE_SINK.id(), System.currentTimeMillis());
                    if (next == null) break;
                    ONEDRIVE_SINK.uploadNextAudio(c, db);
                }
            } catch (Exception e) {
                lastErr = e;
            }
        }
        if (WEBDAV_SINK.isEnabled(c) && isAudioReady(c)) {
            try {
                while (WEBDAV_SINK.isEnabled(c) && isAudioReady(c)) {
                    OutboxStore.AudioUploadRow next = db.nextAudioForSink(WEBDAV_SINK.id(), System.currentTimeMillis());
                    if (next == null) break;
                    WEBDAV_SINK.uploadNextAudio(c, db);
                }
            } catch (Exception e) {
                lastErr = e;
            }
        }
        if (!isAudioReady(c)) {
            cancelAlarm(c, DRIVE_AUDIO_LANE);
            return;
        }
        if (lastErr != null) {
            int status = (lastErr instanceof DriveException) ? ((DriveException) lastErr).status : 0;
            long ra = (lastErr instanceof DriveException) ? ((DriveException) lastErr).retryAfterMs : 0L;
            scheduleBackoff(c, DRIVE_AUDIO_LANE, status, ra);
            return;
        }
        synchronized (DRIVE_AUDIO_LANE.lock) {
            DRIVE_AUDIO_LANE.attempts = 0;
            DRIVE_AUDIO_LANE.notBeforeMs = 0L;
        }
        long now = System.currentTimeMillis();
        long nextWake = now + AUDIO_POLL_INTERVAL_MS;
        if (scanResult.nextStableAtMs > now && scanResult.nextStableAtMs < nextWake) {
            nextWake = scanResult.nextStableAtMs;
        }
        if (DRIVE_SINK.isEnabled(c)) {
            long nextPending = db.nextPendingAudioTimeMs();
            if (nextPending > 0L) {
                nextWake = nextPending <= now ? Math.min(nextWake, now + 30_000L) : Math.min(nextWake, nextPending);
            }
        }
        setAlarm(c, DRIVE_AUDIO_LANE, nextWake);
    }

    private static void drainWebhook(Context c) {
        if (!WEBHOOK_SINK.isEnabled(c)) {
            return;
        }
        OutboxStore db = OutboxStore.get(c);
        try {
            while (WEBHOOK_SINK.isEnabled(c)) {
                List<OutboxStore.EventRow> batch = db.readBatchForSink(WEBHOOK_SINK.id(), WEBHOOK_BATCH_LIMIT);
                if (batch.isEmpty()) {
                    break;
                }
                WEBHOOK_SINK.sendEvents(c, batch);
            }
            synchronized (WEBHOOK_LANE.lock) {
                WEBHOOK_LANE.attempts = 0;
                WEBHOOK_LANE.notBeforeMs = 0L;
            }
            db.purge(DriveRules.dayKey(System.currentTimeMillis()), protectedSinkIds(c));
            cancelAlarm(c, WEBHOOK_LANE);
        } catch (WebhookClient.WebhookRateLimitException e) {
            scheduleBackoff(c, WEBHOOK_LANE, 429, e.retryAfterMs);
        } catch (DriveException e) {
            scheduleBackoff(c, WEBHOOK_LANE, e.status, e.retryAfterMs);
        } catch (IOException e) {
            scheduleBackoff(c, WEBHOOK_LANE, 0, 0L);
        } catch (Exception e) {
            scheduleBackoff(c, WEBHOOK_LANE, 0, 0L);
        }
    }

    private static void scheduleBackoff(Context c, Lane lane, int status, long retryAfterMs) {
        long now = System.currentTimeMillis();
        long delay;
        synchronized (lane.lock) {
            delay = EventRules.retryDelayMs(status, lane.attempts, retryAfterMs, DriveRules.OFFLINE_RETRY_MAX_MS);
            lane.attempts = Math.min(lane.attempts + 1, 10);
            lane.notBeforeMs = now + delay;
        }
        setAlarm(c, lane, now + delay);
    }

    private static void drainSecondaryCloud(Context c, StorageSink sink, Lane lane, boolean forcePull) {
        if (!sink.isEnabled(c)) {
            return;
        }
        OutboxStore db = OutboxStore.get(c);
        try {
            while (sink.isEnabled(c)) {
                List<OutboxStore.EventRow> batch = db.readBatchForSink(sink.id(), DRIVE_BATCH_LIMIT);
                if (batch.isEmpty()) {
                    break;
                }
                sink.sendEvents(c, batch);
            }
            if (sink instanceof OneDriveSink) {
                ((OneDriveSink) sink).pullRemoteOverridesIfDue(c, forcePull);
                Config.recordOneDriveSuccess(c, System.currentTimeMillis());
            } else if (sink instanceof WebDavSink) {
                ((WebDavSink) sink).pullRemoteOverridesIfDue(c, forcePull);
                Config.recordWebdavSuccess(c, System.currentTimeMillis());
            }
            synchronized (lane.lock) {
                lane.attempts = 0;
                lane.notBeforeMs = 0L;
            }
            db.purge(DriveRules.dayKey(System.currentTimeMillis()), protectedSinkIds(c));
            cancelAlarm(c, lane);
        } catch (DriveException e) {
            recordSecondaryError(c, sink, classifyDriveError(e), e.getMessage());
            scheduleBackoff(c, lane, e.status, e.retryAfterMs);
        } catch (IOException e) {
            recordSecondaryError(c, sink, Config.ERR_NET_IO, e.getMessage());
            scheduleBackoff(c, lane, 0, 0L);
        } catch (Exception e) {
            recordSecondaryError(c, sink, classifyDriveError(e), e.getMessage());
            scheduleBackoff(c, lane, 0, 0L);
        }
    }

    private static void recordSecondaryError(Context c, StorageSink sink, String code, String msg) {
        long now = System.currentTimeMillis();
        if (sink instanceof OneDriveSink) {
            Config.recordOneDriveError(c, code, msg, now);
        } else if (sink instanceof WebDavSink) {
            Config.recordWebdavError(c, code, msg, now);
        }
    }

    public static List<String> protectedSinkIds(Context c) {
        List<String> ids = new ArrayList<String>();
        if (Config.isDriveConnected(c) || (!Config.isOneDriveConnected(c) && !(Config.webdavEnabled(c) && !Config.webdavUrl(c).isEmpty()) && !Config.webhookEnabled(c))) {
            ids.add(OutboxStore.SINK_GDRIVE);
        }
        if (Config.isOneDriveConnected(c)) {
            ids.add(OutboxStore.SINK_ONEDRIVE);
        }
        if (Config.webdavEnabled(c) && !Config.webdavUrl(c).isEmpty()) {
            ids.add(OutboxStore.SINK_WEBDAV);
        }
        if (Config.webhookEnabled(c)) {
            ids.add(OutboxStore.SINK_WEBHOOK);
        }
        return ids;
    }

    private static void setAlarm(Context c, Lane lane, long triggerAtMs) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            return;
        }
        PendingIntent pi = wakePendingIntent(c, lane);
        if (lane.allowWhileIdle) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi);
        } else {
            am.set(AlarmManager.RTC_WAKEUP, triggerAtMs, pi);
        }
    }

    private static void cancelAlarm(Context c, Lane lane) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            return;
        }
        am.cancel(wakePendingIntent(c, lane));
    }

    private static PendingIntent wakePendingIntent(Context c, Lane lane) {
        Intent intent = new Intent(c, AlarmReceiver.class);
        intent.setAction(lane.wakeAction);
        return PendingIntent.getBroadcast(
                c,
                lane.requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
