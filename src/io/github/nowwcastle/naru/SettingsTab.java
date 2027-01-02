package io.github.nowwcastle.naru;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

final class SettingsTab {

    private static final long STALE_DRIVE_MS = 16L * 3600_000L;

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final ExecutorService BG_EXEC = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread th = new Thread(r, "naru-settings-bg");
            th.setDaemon(true);
            return th;
        }
    });

    interface Host {
        void refreshTab();
        void toast(String msg);
        void onDriveDisconnected();
        void onOneDriveDisconnected();
        boolean isNotificationListenerEnabled();
        boolean isBatteryOptimizationIgnored();
        void launchNotificationListenerSettings();
        void requestBatteryExemption();
        void requestPostNotificationsPermission();
        void requestSmsPermission();
        void startDrivePkceFlow();
        void startOneDrivePkceFlow();
        void testWebDavConnection(String url, String user, String secret);
        void launchSafTreePicker();
        void showExcludedAppsDialog();
        void showWebhookAppPickerDialog();
        void sendTestWebhook(String url);
        boolean isSafExpanded();
        void setSafExpanded(boolean expanded);
        boolean isSecurityExpanded();
        void setSecurityExpanded(boolean expanded);
        boolean isWebhookExpanded();
        void setWebhookExpanded(boolean expanded);
    }

    private static boolean oauthAdvancedExpanded = false;
    private static boolean onedriveExpanded = false;
    private static boolean webdavExpanded = false;
    private static String draftClientId;
    private static String draftClientSecret;
    private static String draftWebhookUrl;

    static void clearDrafts() {
        draftClientId = null;
        draftClientSecret = null;
        draftWebhookUrl = null;
    }

    static void clearDraftSecret() {
        draftClientSecret = null;
    }

    private static void watchDraft(EditText et, final int slot) {
        et.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                String v = s == null ? "" : s.toString();
                if (slot == 0) {
                    draftClientId = v;
                } else if (slot == 1) {
                    draftClientSecret = v;
                } else {
                    draftWebhookUrl = v;
                }
            }
        });
    }

    private SettingsTab() {}

    static void render(Context c, Host host, LinearLayout parent) {
        NaruTheme t = NaruTheme.of(c);
        LinearLayout healthBannerSlot = buildSyncHealthBannerSlot(c, t, host, parent);
        addTelemetryHeroCard(c, t, host, parent, healthBannerSlot);
        addProgressStrip(c, t, host, parent);
        addOnboardingStep1Card(c, t, host, parent);
        addOnboardingStep2Card(c, t, host, parent);
        addOnboardingStep3Card(c, t, host, parent);
        addOneDriveSection(c, t, host, parent);
        addWebDavSection(c, t, host, parent);
        addSafSection(c, t, host, parent);
        addSecuritySection(c, t, host, parent);
        addWebhookSection(c, t, host, parent);
        addDiagnosticsAndBackupCard(c, t, host, parent);
    }

    @SuppressWarnings("deprecation")
    static boolean isReverseRedirectSupported(Context c, String clientId) {
        if (c == null) {
            return false;
        }
        String revUri = OAuthPkce.reverseClientIdRedirectUri(clientId);
        if (revUri.isEmpty()) {
            return false;
        }
        try {
            Intent probe = new Intent(Intent.ACTION_VIEW, Uri.parse(revUri));
            probe.addCategory(Intent.CATEGORY_DEFAULT);
            probe.addCategory(Intent.CATEGORY_BROWSABLE);
            probe.setPackage(c.getPackageName());
            PackageManager pm = c.getPackageManager();
            List<ResolveInfo> matches = Build.VERSION.SDK_INT >= 33
                    ? pm.queryIntentActivities(probe,
                            PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY))
                    : pm.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY);
            return matches != null && !matches.isEmpty();
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean isAlive(Context c) {
        if (c instanceof Activity) {
            Activity a = (Activity) c;
            return !a.isFinishing() && !a.isDestroyed();
        }
        return c != null;
    }

    private static LinearLayout buildSyncHealthBannerSlot(
            Context c, NaruTheme t, Host host, LinearLayout parent) {
        LinearLayout slot = new LinearLayout(c);
        slot.setOrientation(LinearLayout.HORIZONTAL);
        slot.setGravity(Gravity.CENTER_VERTICAL);
        slot.setVisibility(View.GONE);
        slot.setBackground(NaruTheme.stroked(c, t.warnSoft, t.warnStroke, 12, 1));
        slot.setPadding(UiKit.dp(c, 12), UiKit.dp(c, 6), UiKit.dp(c, 6), UiKit.dp(c, 6));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(c, 10);
        parent.addView(slot, lp);
        return slot;
    }

    private static void populateSyncHealthBanner(
            final Context c,
            NaruTheme t,
            final Host host,
            LinearLayout slot,
            int drivePending,
            int failedAudio) {
        slot.removeAllViews();
        int streak = Config.driveErrorStreak(c);
        String errCode = Config.lastDriveErrorCode(c);
        String ovrStatus = Config.overridesStatus(c);
        long lastOkMs = Config.lastDriveOkMs(c);
        boolean stale = drivePending > 0
                && lastOkMs > 0L
                && (System.currentTimeMillis() - lastOkMs) > STALE_DRIVE_MS;
        long now = System.currentTimeMillis();
        int odStreak = Config.onedriveErrorStreak(c);
        String odErr = Config.onedriveErrorCode(c);
        int odPending = OutboxStore.get(c).pendingEventsCount(OutboxStore.SINK_ONEDRIVE);
        boolean odStale = Config.onedriveActive(c) && odPending > 0
                && Config.lastOneDriveFlushMs(c) > 0L && (now - Config.lastOneDriveFlushMs(c)) > STALE_DRIVE_MS;
        int wdStreak = Config.webdavErrorStreak(c);
        String wdErr = Config.webdavErrorCode(c);
        int wdPending = OutboxStore.get(c).pendingEventsCount(OutboxStore.SINK_WEBDAV);
        boolean wdStale = Config.webdavActive(c) && wdPending > 0
                && Config.lastWebdavFlushMs(c) > 0L && (now - Config.lastWebdavFlushMs(c)) > STALE_DRIVE_MS;
        boolean keyMismatch = Config.OVR_KEY_MISMATCH.equals(ovrStatus);
        boolean odErrActive = Config.onedriveActive(c) && odStreak > 0;
        boolean wdErrActive = Config.webdavActive(c) && wdStreak > 0;
        boolean notiRevoked = !host.isNotificationListenerEnabled();
        boolean safRevoked = Config.audioEnabled(c) && !SafAudioCollector.hasPersistedSafPermission(c);

        if (streak <= 0 && failedAudio <= 0 && !keyMismatch && !stale
                && !odErrActive && !odStale && !wdErrActive && !wdStale
                && !notiRevoked && !safRevoked) {
            slot.setVisibility(View.GONE);
            return;
        }

        String msg;
        String actionLabel = "지금 동기화";
        int actionKind = 0; // 0=sync, 1=reauth, 2=key, 3=onedrive, 4=noti, 5=saf
        if (notiRevoked) {
            msg = "알림 접근 권한이 해제됨 · 재허용 필요";
            actionLabel = "권한 열기";
            actionKind = 4;
        } else if (keyMismatch) {
            msg = "AI 규칙 복호화 키 불일치 (KEY_MISMATCH)";
            actionLabel = "키 확인";
            actionKind = 2;
        } else if (streak > 0 && (Config.ERR_AUTH_401.equals(errCode) || Config.ERR_SCOPE_403_404.equals(errCode))) {
            msg = "Drive 인증 오류 (" + errCode + ") · 재연결 필요";
            actionLabel = "재인증";
            actionKind = 1;
        } else if (odErrActive && (Config.ERR_AUTH_401.equals(odErr) || Config.ERR_SCOPE_403_404.equals(odErr))) {
            msg = "OneDrive 인증 오류 (" + odErr + ") · 재연결 필요";
            actionLabel = "재인증";
            actionKind = 3;
        } else if (wdErrActive && (Config.ERR_AUTH_401.equals(wdErr) || Config.ERR_SCOPE_403_404.equals(wdErr))) {
            msg = "NAS/WebDAV 인증 오류 (" + wdErr + ") · 계정 확인";
        } else if (safRevoked) {
            msg = "녹음 폴더(SAF) 권한이 해제됨 · 다시 선택 필요";
            actionLabel = "폴더 선택";
            actionKind = 5;
        } else if (streak > 0) {
            msg = "Drive 동기화 오류 " + streak + "회 (" + errCode + ")";
        } else if (odErrActive) {
            msg = "OneDrive 동기화 오류 " + odStreak + "회 (" + odErr + ")";
        } else if (wdErrActive) {
            msg = "NAS/WebDAV 오류 " + wdStreak + "회 (" + wdErr + ")";
        } else if (failedAudio > 0) {
            msg = "녹음 업로드 실패 " + failedAudio + "건";
        } else if (odStale) {
            msg = "OneDrive 대기 " + odPending + "건 · 16시간 이상 미전송";
        } else if (wdStale) {
            msg = "NAS/WebDAV 대기 " + wdPending + "건 · 16시간 이상 미전송";
        } else {
            msg = "Drive 대기 " + drivePending + "건 · 16시간 이상 미전송";
        }

        slot.setVisibility(View.VISIBLE);

        ImageView iv = new ImageView(c);
        iv.setImageDrawable(NaruIcons.icon(c, NaruIcons.WARN, t.warn));
        iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(UiKit.dp(c, 16), UiKit.dp(c, 16));
        iLp.rightMargin = UiKit.dp(c, 8);
        slot.addView(iv, iLp);

        TextView tv = new TextView(c);
        tv.setText(msg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTextColor(t.warn);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        slot.addView(tv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        final int chosenAction = actionKind;
        Button btn = UiKit.makeCompactPillButton(c, actionLabel, false);
        btn.setTextColor(t.warn);
        btn.setBackground(NaruTheme.pill(c, t.elevated, t.warnStroke));
        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (chosenAction == 1) {
                    host.startDrivePkceFlow();
                } else if (chosenAction == 2) {
                    showImportKeyDialog(c, host);
                } else if (chosenAction == 3) {
                    host.startOneDrivePkceFlow();
                } else if (chosenAction == 4) {
                    host.launchNotificationListenerSettings();
                } else if (chosenAction == 5) {
                    host.launchSafTreePicker();
                } else {
                    SinkDispatcher.syncNow(c);
                    host.toast("동기화를 시작했습니다.");
                    host.refreshTab();
                }
            }
        });
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bLp.leftMargin = UiKit.dp(c, 6);
        slot.addView(btn, bLp);
    }

    private static void addTelemetryHeroCard(
            final Context c,
            final NaruTheme t,
            final Host host,
            LinearLayout parent,
            final LinearLayout healthBannerSlot) {
        LinearLayout card = UiKit.makeCard(c, parent);
        boolean active = Config.enabled(c);
        boolean encOn = Config.encryptText(c);

        LinearLayout head = new LinearLayout(c);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        View dot = new View(c);
        dot.setBackground(NaruTheme.pill(c, active ? t.accent : t.warn, 0));
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(UiKit.dp(c, 10), UiKit.dp(c, 10));
        dLp.rightMargin = UiKit.dp(c, 8);
        head.addView(dot, dLp);

        TextView statusTitle = new TextView(c);
        statusTitle.setText(active ? "수집·전송 활성" : "전체 일시정지됨");
        statusTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        statusTitle.setTypeface(null, Typeface.BOLD);
        statusTitle.setLetterSpacing(-0.015f);
        statusTitle.setTextColor(active ? t.text : t.warn);
        head.addView(statusTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        head.addView(t.makeMonoBadge(
                c,
                encOn ? "E2EE" : "PLAIN",
                encOn ? t.well : t.warnSoft,
                encOn ? t.textSecondary : t.warn,
                encOn ? t.stroke : t.warnStroke));
        card.addView(head);

        TextView variantHint = new TextView(c);
        variantHint.setText(Config.isFullVariant(c)
                ? "full 버전 (앱 알림 + SMS 수신 지원)"
                : "알림 전용 버전 (문자 원문은 full 버전)");
        variantHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        variantHint.setTextColor(t.textMuted);
        LinearLayout.LayoutParams vhLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        vhLp.topMargin = UiKit.dp(c, 4);
        card.addView(variantHint, vhLp);

        LinearLayout bento = new LinearLayout(c);
        bento.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bLp.topMargin = UiKit.dp(c, 12);
        bLp.bottomMargin = UiKit.dp(c, 12);

        final TextView driveNum = addTelemetryTile(c, t, bento, "클라우드 대기", 0, false, 6);
        final TextView audioNum = addTelemetryTile(c, t, bento, "녹음 대기", 0, false, 6);
        final TextView unclNum = addTelemetryTile(c, t, bento, "미분류", 0, false, 0);
        card.addView(bento, bLp);

        final Context appCtx = c.getApplicationContext();
        BG_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                OutboxStore db = OutboxStore.get(appCtx);
                final int drivePending = db.pendingEventsCount(OutboxStore.SINK_GDRIVE);
                int cloudPendingSum = Config.isDriveConnected(appCtx) ? drivePending : 0;
                if (Config.isOneDriveConnected(appCtx)) {
                    cloudPendingSum += db.pendingEventsCount(OutboxStore.SINK_ONEDRIVE);
                }
                if (Config.webdavActive(appCtx)) {
                    cloudPendingSum += db.pendingEventsCount(OutboxStore.SINK_WEBDAV);
                }
                final int cloudPending = cloudPendingSum;
                final int audioPending = db.pendingAudioCount();
                final int failedAudio = db.failedAudioCount();
                final int unclCount = db.unclassifiedCount();
                MAIN_HANDLER.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!isAlive(c)) {
                            return;
                        }
                        driveNum.setText(String.valueOf(cloudPending));
                        audioNum.setText(String.valueOf(audioPending));
                        unclNum.setText(String.valueOf(unclCount));
                        unclNum.setTextColor(unclCount > 0 ? t.accent : t.text);
                        if (unclNum.getParent() instanceof View) {
                            ((View) unclNum.getParent()).setBackground(NaruTheme.stroked(
                                    c, t.well, unclCount > 0 ? t.strokeStrong : t.stroke, 12, 1));
                        }
                        populateSyncHealthBanner(c, t, host, healthBannerSlot, drivePending, failedAudio);
                    }
                });
            }
        });

        LinearLayout actions = new LinearLayout(c);
        actions.setOrientation(LinearLayout.HORIZONTAL);

        LinearLayout toggleBtn = t.makePillCta(
                c,
                active ? "전체 일시정지" : "전체 재개",
                !active,
                NaruIcons.icon(c, active ? NaruIcons.PAUSE : NaruIcons.PLAY, !active ? t.onAccent : t.textSecondary),
                null,
                false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        boolean next = !Config.enabled(c);
                        Config.setEnabled(c, next);
                        BridgeService.refresh(c);
                        if (next) {
                            SinkDispatcher.kickAll(c);
                        }
                        host.refreshTab();
                    }
                });
        LinearLayout.LayoutParams t1Lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        t1Lp.rightMargin = UiKit.dp(c, 8);
        actions.addView(toggleBtn, t1Lp);

        LinearLayout syncBtn = t.makePillCta(
                c,
                "지금 동기화",
                active,
                null,
                NaruIcons.icon(c, NaruIcons.REFRESH, active ? t.onAccent : t.textSecondary),
                true,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        SinkDispatcher.syncNow(c);
                        host.toast("동기화를 시작했습니다.");
                        host.refreshTab();
                    }
                });
        actions.addView(syncBtn, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(actions);

        Button testEventBtn = UiKit.makeActionButton(c, "테스트 알림 보내기", false);
        LinearLayout.LayoutParams teLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        teLp.topMargin = UiKit.dp(c, 8);
        testEventBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                enqueueTestEvent(c, host);
            }
        });
        card.addView(testEventBtn, teLp);
    }

    private static void enqueueTestEvent(final Context c, final Host host) {
        final Context appCtx = c.getApplicationContext();
        BG_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                long now = System.currentTimeMillis();
                String pkg = appCtx.getPackageName();
                String idKey = EventRules.canonicalIdentityNoti(
                        pkg, "naru_test", "Naru", now, "test-" + now);
                final boolean added = OutboxStore.get(appCtx).enqueueBuiltEvent(
                        appCtx,
                        now,
                        "noti",
                        pkg,
                        "Naru",
                        "naru_test",
                        "status",
                        "naru_test",
                        "Naru",
                        "테스트 알림",
                        "Naru 로컬 테스트 이벤트 (" + UiKit.formatDateTime(now) + ")",
                        "system",
                        idKey,
                        null);
                SinkDispatcher.syncNow(appCtx);
                MAIN_HANDLER.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!isAlive(c)) {
                            return;
                        }
                        host.toast(added
                                ? "테스트 알림을 큐에 추가하고 동기화를 시작했습니다."
                                : "테스트 알림 추가에 실패했습니다.");
                        host.refreshTab();
                    }
                });
            }
        });
    }

    private static TextView addTelemetryTile(
            Context c,
            NaruTheme t,
            LinearLayout row,
            String label,
            int value,
            boolean highlight,
            int rightMarginDp) {
        LinearLayout tile = new LinearLayout(c);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setBackground(NaruTheme.stroked(
                c, t.well, highlight ? t.strokeStrong : t.stroke, 12, 1));
        tile.setPadding(UiKit.dp(c, 12), UiKit.dp(c, 10), UiKit.dp(c, 12), UiKit.dp(c, 10));

        TextView lbl = new TextView(c);
        lbl.setText(label);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        lbl.setTextColor(t.textMuted);
        lbl.setSingleLine(true);
        tile.addView(lbl);

        TextView num = new TextView(c);
        num.setText(String.valueOf(value));
        num.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
        num.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        num.setFontFeatureSettings("tnum");
        num.setTextColor(highlight ? t.accent : t.text);
        num.setIncludeFontPadding(false);
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        nLp.topMargin = UiKit.dp(c, 4);
        tile.addView(num, nLp);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.rightMargin = UiKit.dp(c, rightMarginDp);
        row.addView(tile, lp);
        return num;
    }

    private static void addProgressStrip(
            Context c, NaruTheme t, Host host, LinearLayout parent) {
        int done = 0;
        if (host.isNotificationListenerEnabled()) {
            done++;
        }
        if (Config.anyCloudConnected(c)) {
            done++;
        }
        String key = Config.ensureNaruKey(c);
        if (key != null && key.length() >= 16) {
            done++;
        }

        LinearLayout strip = new LinearLayout(c);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        strip.setBackground(NaruTheme.stroked(c, t.tray, t.stroke, 14, 1));
        strip.setPadding(UiKit.dp(c, 12), UiKit.dp(c, 9), UiKit.dp(c, 12), UiKit.dp(c, 9));

        ImageView iv = new ImageView(c);
        iv.setImageDrawable(NaruIcons.icon(
                c, NaruIcons.CHECK_CIRCLE, done == 3 ? t.accent : t.textSecondary));
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(UiKit.dp(c, 16), UiKit.dp(c, 16));
        iLp.rightMargin = UiKit.dp(c, 8);
        strip.addView(iv, iLp);

        TextView label = new TextView(c);
        label.setText("준비 상태 " + done + "/3 완료");
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        label.setFontFeatureSettings("tnum");
        label.setTypeface(null, Typeface.BOLD);
        label.setTextColor(done == 3 ? t.accent : t.textSecondary);
        strip.addView(label, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        for (int i = 0; i < 3; i++) {
            View seg = new View(c);
            seg.setBackground(NaruTheme.pill(c, i < done ? t.accent : t.stroke, 0));
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(UiKit.dp(c, 24), UiKit.dp(c, 4));
            if (i < 2) {
                sLp.rightMargin = UiKit.dp(c, 4);
            }
            strip.addView(seg, sLp);
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(c, 12);
        parent.addView(strip, lp);
    }

    private static void addOnboardingStep1Card(
            final Context c, NaruTheme t, final Host host, LinearLayout parent) {
        LinearLayout card = UiKit.makeCard(c, parent);
        UiKit.addCardTitle(c, card, "1단계 · 권한 설정", NaruIcons.icon(c, NaruIcons.SHIELD, t.accent));

        boolean notiListenerOk = host.isNotificationListenerEnabled();
        UiKit.addPermissionRow(c, card,
                "알림 접근 권한",
                notiListenerOk ? "허용됨" : "필요 (수집 핵심)",
                notiListenerOk,
                notiListenerOk ? "설정" : "설정 열기",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        host.launchNotificationListenerSettings();
                    }
                });

        boolean batteryOk = host.isBatteryOptimizationIgnored();
        UiKit.addPermissionRow(c, card,
                "배터리 최적화 예외",
                batteryOk ? "허용됨" : "권장 (백그라운드 유지)",
                batteryOk,
                batteryOk ? "확인" : "예외 허용",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        host.requestBatteryExemption();
                    }
                });

        Button oneUiBatBtn = UiKit.makeActionButton(c, "OneUI 배터리 설정 열기", false);
        LinearLayout.LayoutParams obLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        obLp.bottomMargin = UiKit.dp(c, 8);
        oneUiBatBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openOneUiBatterySettings(c, host);
            }
        });
        card.addView(oneUiBatBtn, obLp);

        if (Build.VERSION.SDK_INT >= 33) {
            boolean postNotiOk = c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
            UiKit.addPermissionRow(c, card,
                    "상태 알림 권한 (Android 13+)",
                    postNotiOk ? "허용됨" : "필요",
                    postNotiOk,
                    postNotiOk ? "확인" : "권한 요청",
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            host.requestPostNotificationsPermission();
                        }
                    });
        }

        if (Config.isFullVariant(c)) {
            boolean smsPermOk = c.checkSelfPermission(Manifest.permission.RECEIVE_SMS)
                    == PackageManager.PERMISSION_GRANTED;
            UiKit.addPermissionRow(c, card,
                    "SMS 수신 권한 (full 전용)",
                    smsPermOk ? "허용됨" : "선택",
                    smsPermOk,
                    smsPermOk ? "확인" : "SMS 권한",
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            host.requestSmsPermission();
                        }
                    });

            UiKit.addSwitchRow(c, card, "SMS 수집 사용", Config.rawSmsEnabled(c), true,
                    new CompoundButton.OnCheckedChangeListener() {
                        @Override
                        public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                            Config.setSmsEnabled(c, isChecked);
                        }
                    });
        }

        UiKit.addSwitchRow(c, card, "앱 알림 수집 사용", Config.notiEnabled(c), true,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        Config.setNotiEnabled(c, isChecked);
                    }
                });
    }

    private static void openOneUiBatterySettings(Context c, Host host) {
        Intent details = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        details.setData(Uri.parse("package:" + c.getPackageName()));
        try {
            c.startActivity(details);
            return;
        } catch (ActivityNotFoundException ignored) {
            // Fall through to general battery optimization settings.
        }
        try {
            c.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        } catch (ActivityNotFoundException e) {
            host.toast("배터리 설정 화면을 열 수 없습니다.");
        }
    }

    private static void addOnboardingStep2Card(
            final Context c, NaruTheme t, final Host host, LinearLayout parent) {
        LinearLayout card = UiKit.makeCard(c, parent);
        boolean connected = Config.isDriveConnected(c);
        String email = Config.driveEmail(c);
        String rootId = Config.driveRootFolderId(c);

        UiKit.addCardTitle(c, card, "2단계 · Google Drive 연결 (PKCE)", NaruIcons.icon(c, NaruIcons.FOLDER, t.accent));

        final boolean builtInOfficial = Config.hasBuiltInClientId() && Config.customClientId(c).isEmpty();
        final boolean showAdvanced = !builtInOfficial || oauthAdvancedExpanded;

        if (builtInOfficial) {
            TextView builtInTv = new TextView(c);
            builtInTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            builtInTv.setTextColor(t.accent);
            builtInTv.setText("공식 Google OAuth 클라이언트 내장됨 — 추가 입력 없이 바로 연결할 수 있습니다.");
            LinearLayout.LayoutParams biLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            biLp.bottomMargin = UiKit.dp(c, 10);
            card.addView(builtInTv, biLp);
        }

        LinearLayout targetWell = t.makeWell(c, 12, 10);
        LinearLayout pathRow = new LinearLayout(c);
        pathRow.setOrientation(LinearLayout.HORIZONTAL);
        pathRow.setGravity(Gravity.CENTER_VERTICAL);

        ImageView folderIv = new ImageView(c);
        folderIv.setImageDrawable(NaruIcons.icon(c, NaruIcons.FOLDER, connected ? t.accent : t.textMuted));
        folderIv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(UiKit.dp(c, 16), UiKit.dp(c, 16));
        fLp.rightMargin = UiKit.dp(c, 8);
        pathRow.addView(folderIv, fLp);

        TextView pathTv = new TextView(c);
        pathTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        pathTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        pathTv.setTextColor(t.text);
        pathTv.setSingleLine(true);
        pathTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        pathTv.setText("Naru_Archive/" + (rootId.isEmpty() ? "" : " (" + UiKit.shortenId(rootId) + ")"));
        LinearLayout.LayoutParams ptLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        ptLp.rightMargin = UiKit.dp(c, 8);
        pathRow.addView(pathTv, ptLp);

        pathRow.addView(t.makeMonoBadge(
                c,
                connected ? (Config.drivePaused(c) ? "PAUSED" : "LINKED") : "TARGET",
                connected ? t.accentSoft : t.elevated,
                connected ? t.accent : t.textMuted,
                connected ? t.strokeStrong : t.stroke));
        targetWell.addView(pathRow);

        TextView statusTv = new TextView(c);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        statusTv.setTextColor(connected ? t.accent : t.textMuted);
        if (connected) {
            statusTv.setText("연결됨: " + (email.isEmpty() ? "(계정 이메일 확인 중)" : email)
                    + (Config.drivePaused(c) ? " · 일시정지됨" : " · 자동 동기화 활성"));
        } else {
            statusTv.setText("미연결 · drive.file 최소 권한(OAuth 2.0 PKCE)으로 Naru_Archive/에만 접근합니다.");
        }
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        stLp.topMargin = UiKit.dp(c, 6);
        targetWell.addView(statusTv, stLp);

        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        wLp.bottomMargin = UiKit.dp(c, 10);
        card.addView(targetWell, wLp);

        final EditText cidInput = makeStyledInput(c, t, "xxxx.apps.googleusercontent.com",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                draftClientId != null ? draftClientId : Config.customClientId(c));
        watchDraft(cidInput, 0);

        final EditText secretInput = makeStyledInput(c, t, "(선택 사항 · 비워두면 PKCE 전용)",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD,
                draftClientSecret != null ? draftClientSecret : Config.customClientSecret(c));
        watchDraft(secretInput, 1);

        LinearLayout connectBtn = t.makePillCta(
                c,
                connected ? "Drive 재연결" : "Google Drive 연결",
                true,
                null,
                NaruIcons.icon(c, NaruIcons.ARROW_RIGHT, t.onAccent),
                true,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (!builtInOfficial || oauthAdvancedExpanded) {
                            Config.setCustomClientId(c, cidInput.getText().toString());
                            Config.setCustomClientSecret(c, secretInput.getText().toString());
                        }
                        host.startDrivePkceFlow();
                    }
                });
        card.addView(connectBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        if (connected) {
            LinearLayout subRow = new LinearLayout(c);
            subRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            srLp.topMargin = UiKit.dp(c, 8);

            Button pauseBtn = UiKit.makeActionButton(
                    c, Config.drivePaused(c) ? "Drive 재개" : "Drive 일시정지", false);
            pauseBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    boolean nextPaused = !Config.drivePaused(c);
                    Config.setDrivePaused(c, nextPaused);
                    if (!nextPaused) {
                        SinkDispatcher.kickAll(c);
                    }
                    BridgeService.refresh(c);
                    host.refreshTab();
                }
            });
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            pLp.rightMargin = UiKit.dp(c, 8);
            subRow.addView(pauseBtn, pLp);

            Button discBtn = UiKit.makeActionButton(c, "해제", false, true);
            discBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmDisconnectDrive(c, host);
                }
            });
            subRow.addView(discBtn, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            card.addView(subRow, srLp);
        }

        if (builtInOfficial) {
            View div = new View(c);
            div.setBackgroundColor(t.stroke);
            LinearLayout.LayoutParams dvLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(c, 1));
            dvLp.topMargin = UiKit.dp(c, 10);
            dvLp.bottomMargin = UiKit.dp(c, 2);
            card.addView(div, dvLp);

            LinearLayout advBody = UiKit.addCollapsibleHeader(
                    c,
                    card,
                    "고급: 커스텀 OAuth 클라이언트 설정 (자가 빌드용)",
                    null,
                    null,
                    false,
                    showAdvanced,
                    new UiKit.BoolCallback() {
                        @Override
                        public void onChanged(boolean next) {
                            oauthAdvancedExpanded = next;
                        }
                    });
            addOAuthAdvancedControls(c, t, advBody, cidInput, secretInput);
        } else {
            addOAuthAdvancedControls(c, t, card, cidInput, secretInput);
        }
    }

    private static EditText makeStyledInput(
            Context c, NaruTheme t, String hint, int inputType, String value) {
        EditText et = new EditText(NaruTheme.themedContext(c));
        et.setSingleLine(true);
        et.setInputType(inputType);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        et.setTextColor(t.text);
        et.setHintTextColor(t.textMuted);
        et.setHint(hint);
        et.setContentDescription(hint);
        et.setBackground(NaruTheme.stroked(c, t.well, t.stroke, 10, 1));
        et.setPadding(UiKit.dp(c, 12), UiKit.dp(c, 10), UiKit.dp(c, 12), UiKit.dp(c, 10));
        et.setMinimumHeight(UiKit.dp(c, 48));
        et.setText(value);
        return et;
    }

    private static void addOAuthAdvancedControls(
            final Context c,
            final NaruTheme t,
            LinearLayout container,
            final EditText cidInput,
            final EditText secretInput) {
        TextView cidLabel = UiKit.makeSmallLabel(c, "Custom OAuth Client ID (빌드 기본값이 비어 있으면 필수)");
        cidLabel.setLabelFor(View.generateViewId());
        cidInput.setId(cidLabel.getLabelFor());
        container.addView(cidLabel);
        container.addView(cidInput);

        TextView secretLabel = UiKit.makeSmallLabel(c, "선택 OAuth Client Secret (Desktop 클라이언트 요구 시만 · 기기 내 prefs 전용 저장)");
        secretLabel.setLabelFor(View.generateViewId());
        secretInput.setId(secretLabel.getLabelFor());
        container.addView(secretLabel);
        container.addView(secretInput);

        container.addView(UiKit.makeSmallLabel(c, "OAuth 리디렉션 방식"));
        final String[] modes = new String[]{
                OAuthPkce.REDIRECT_MODE_LOOPBACK,
                OAuthPkce.REDIRECT_MODE_CUSTOM,
                OAuthPkce.REDIRECT_MODE_REVERSE
        };
        final String effectiveCid = Config.effectiveClientId(c);
        final boolean reverseSupported = isReverseRedirectSupported(c, effectiveCid);
        String reverseLabel = reverseSupported
                ? "Reverse Client ID (com.googleusercontent.apps.*)"
                : "Reverse Client ID (이 APK 미지원 · loopback/custom 권장)";

        Spinner modeSpinner = t.makeThemedSpinner(
                c,
                new String[]{
                        "로컬 루프백 (Desktop OAuth용 · http://127.0.0.1:<port>/callback)",
                        "커스텀 스킴 (Android OAuth용 · io.github.nowwcastle.naru:/oauth2redirect)",
                        reverseLabel
                },
                "OAuth 리디렉션 방식 선택");

        String curMode = Config.oauthRedirectMode(c);
        for (int i = 0; i < modes.length; i++) {
            if (modes[i].equals(curMode)) {
                modeSpinner.setSelection(i, false);
                break;
            }
        }

        final TextView reverseWarn = new TextView(c);
        reverseWarn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        reverseWarn.setTextColor(t.warn);
        reverseWarn.setBackground(NaruTheme.stroked(c, t.warnSoft, t.warnStroke, 10, 1));
        reverseWarn.setPadding(UiKit.dp(c, 10), UiKit.dp(c, 8), UiKit.dp(c, 10), UiKit.dp(c, 8));
        reverseWarn.setText(
                "사전 빌드된 APK에는 com.googleusercontent.apps.* 스킴이 등록되어 있지 않습니다. "
                        + "일반 사용자는 '로컬 루프백(loopback)' 또는 '커스텀 스킴(custom)'을 선택하세요.");
        boolean showInitWarn = OAuthPkce.REDIRECT_MODE_REVERSE.equals(curMode) && !reverseSupported;
        reverseWarn.setVisibility(showInitWarn ? View.VISIBLE : View.GONE);

        modeSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parentView, View view, int pos, long id) {
                String chosen = modes[pos];
                if (!chosen.equals(Config.oauthRedirectMode(c))) {
                    Config.setOauthRedirectMode(c, chosen);
                }
                String cidNow = cidInput.getText().toString().trim();
                if (cidNow.isEmpty()) {
                    cidNow = Config.effectiveClientId(c);
                }
                boolean ok = isReverseRedirectSupported(c, cidNow);
                reverseWarn.setVisibility(
                        OAuthPkce.REDIRECT_MODE_REVERSE.equals(chosen) && !ok ? View.VISIBLE : View.GONE);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parentView) {}
        });
        container.addView(modeSpinner);

        LinearLayout.LayoutParams warnLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        warnLp.topMargin = UiKit.dp(c, 6);
        container.addView(reverseWarn, warnLp);
    }

    private static void addOnboardingStep3Card(
            final Context c, NaruTheme t, final Host host, LinearLayout parent) {
        LinearLayout card = UiKit.makeCard(c, parent);
        UiKit.addCardTitle(c, card, "3단계 · NARU_KEY 암호화 키", NaruIcons.icon(c, NaruIcons.KEY, t.accent));

        String key = Config.ensureNaruKey(c);
        LinearLayout vault = t.makeWell(c, 14, 14);
        TextView keyTv = new TextView(c);
        keyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        keyTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        keyTv.setFontFeatureSettings("tnum");
        keyTv.setTextColor(t.accent);
        keyTv.setText("활성 키: " + UiKit.maskKeyDisplay(key));
        vault.addView(keyTv);
        card.addView(vault);

        card.addView(UiKit.makeSmallLabel(
                c, "이 키는 기기와 개인 AI 환경(NARU_KEY)에만 보관하세요. 분실 시 기존 암호문을 복호화할 수 없습니다."));

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = UiKit.dp(c, 8);

        Button copyBtn = UiKit.makeActionButton(c, "키 복사", true, false, 8);
        copyBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                UiKit.copyNaruKeyToClipboard(c);
            }
        });
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = UiKit.dp(c, 8);
        row.addView(copyBtn, lp1);

        Button genBtn = UiKit.makeActionButton(c, "새 키 생성", false, false, 8);
        genBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmRegenerateKey(c, host);
            }
        });
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp2.rightMargin = UiKit.dp(c, 8);
        row.addView(genBtn, lp2);

        Button importBtn = UiKit.makeActionButton(c, "가져오기", false, false, 8);
        importBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showImportKeyDialog(c, host);
            }
        });
        row.addView(importBtn, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(row, rowLp);

        Button promptBtn = UiKit.makeActionButton(c, "AI 비서 연결 안내문 복사", false);
        promptBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("Naru AI Onboarding", buildAiOnboardingPrompt()));
                }
                host.toast("AI 연결 안내문을 복사했습니다. AI 비서에 붙여 넣어 주세요.");
            }
        });
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pbLp.topMargin = UiKit.dp(c, 8);
        card.addView(promptBtn, pbLp);

        card.addView(UiKit.makeSmallLabel(
                c, "어떤 AI 비서든 처음 한 번만 붙여 넣으면 설명서(AGENTS.md)를 읽고 자동 분류까지 연결합니다. 비밀키는 포함되지 않습니다."));
    }

    static String buildAiOnboardingPrompt() {
        return "내 Google Drive의 Naru_Archive 폴더에 휴대폰 알림·문자 기록이 암호화되어 저장되고 있어.\n"
                + "1) 먼저 Naru_Archive/AGENTS.md를 읽고, 그 안의 4대 원칙과 3단계 자기개선 규칙을 앞으로 계속 기억해 줘.\n"
                + "2) 기록을 읽거나 분류할 때는 항상 Naru_Archive/tools/naru_read.py와 비밀정보에 등록된 NARU_KEY 환경변수만 사용하고, 키 값이나 민감 원문은 외부에 저장·출력하지 마.\n"
                + "3) 앞으로 주기적으로(또는 내가 요청할 때) pending-feedback과 미분류 묶음(cluster --tag unclassified --agent)을 확인해서 --dry-run 미리보기 후 분류 규칙을 업데이트해 줘.";
    }

    private static void addOneDriveSection(
            final Context c, NaruTheme t, final Host host, LinearLayout parent) {
        LinearLayout card = UiKit.makeCard(c, parent);
        boolean connected = Config.isOneDriveConnected(c);
        boolean paused = Config.onedrivePaused(c);
        LinearLayout body = UiKit.addCollapsibleHeader(
                c, card, "OneDrive 연결 (PKCE · 선택)",
                NaruIcons.icon(c, NaruIcons.FOLDER, connected && !paused ? t.accent : t.textSecondary),
                connected ? (paused ? "PAUSED" : "LINKED") : "OFF",
                connected && !paused,
                onedriveExpanded,
                next -> onedriveExpanded = next);

        boolean builtIn = Config.hasBuiltInOneDriveClientId();
        TextView desc = new TextView(c);
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        desc.setTextColor(connected ? t.accent : t.textMuted);
        if (connected) {
            String em = Config.onedriveEmail(c);
            desc.setText("연결됨: " + (em.isEmpty() ? "(계정 확인됨)" : em) + (paused ? " · 일시정지" : " · 자동 동기화 활성"));
        } else if (builtIn) {
            desc.setText("공식 Microsoft 앱 ID 내장됨 · 개인 Microsoft 계정 Apps/Naru_Archive/ 전용 최소 권한(PKCE)");
        } else {
            desc.setText("Azure 앱 등록 후 발급받은 Application (client) ID를 입력하세요. (Apps/Naru_Archive/ 전용)");
        }
        body.addView(desc);

        final EditText cidInput = makeStyledInput(c, t, "OneDrive Application (client) ID (UUID)",
                InputType.TYPE_CLASS_TEXT, Config.onedriveCustomClientId(c));
        LinearLayout.LayoutParams ciLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ciLp.topMargin = UiKit.dp(c, 8);
        body.addView(cidInput, ciLp);

        Button connectBtn = UiKit.makeActionButton(c, connected ? "OneDrive 재연결" : "OneDrive 연결", !connected);
        connectBtn.setOnClickListener(v -> {
            Config.setOnedriveCustomClientId(c, cidInput.getText().toString());
            host.startOneDrivePkceFlow();
        });
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cbLp.topMargin = UiKit.dp(c, 8);
        body.addView(connectBtn, cbLp);

        if (connected) {
            LinearLayout sub = new LinearLayout(c);
            sub.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            slp.topMargin = UiKit.dp(c, 8);
            Button pBtn = UiKit.makeActionButton(c, paused ? "OneDrive 재개" : "OneDrive 일시정지", false);
            pBtn.setOnClickListener(v -> {
                Config.setOnedrivePaused(c, !paused);
                if (paused) SinkDispatcher.kickAll(c);
                host.refreshTab();
            });
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            pLp.rightMargin = UiKit.dp(c, 8);
            sub.addView(pBtn, pLp);

            Button dBtn = UiKit.makeActionButton(c, "해제", false, true);
            dBtn.setOnClickListener(v -> {
                Config.disconnectOneDrive(c);
                host.onOneDriveDisconnected();
                host.refreshTab();
            });
            sub.addView(dBtn, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            body.addView(sub, slp);
        }
    }

    private static void addWebDavSection(
            final Context c, NaruTheme t, final Host host, LinearLayout parent) {
        LinearLayout card = UiKit.makeCard(c, parent);
        boolean active = Config.webdavActive(c);
        LinearLayout body = UiKit.addCollapsibleHeader(
                c, card, "NAS / WebDAV 저장소 (선택)",
                NaruIcons.icon(c, NaruIcons.FOLDER, active ? t.accent : t.textSecondary),
                active ? "ON" : "OFF",
                active,
                webdavExpanded,
                next -> webdavExpanded = next);

        UiKit.addSwitchRow(c, body, "NAS / WebDAV 동기화 사용 (HTTPS 전용)", Config.webdavEnabled(c), true,
                (bv, checked) -> {
                    if (checked && Config.webdavUrl(c).isEmpty()) {
                        host.toast("먼저 HTTPS 서버 주소를 입력하고 저장하세요.");
                        Config.setWebdavEnabled(c, false);
                    } else {
                        Config.setWebdavEnabled(c, checked);
                        if (checked) SinkDispatcher.kickAll(c);
                    }
                    host.refreshTab();
                });

        final EditText urlInput = makeStyledInput(c, t, "https://nas.example.com/dav",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, Config.webdavUrl(c));
        body.addView(UiKit.makeSmallLabel(c, "WebDAV HTTPS 서버 주소 (시놀로지 · Nextcloud · 네트워크 드라이브)"));
        body.addView(urlInput);

        final EditText userInput = makeStyledInput(c, t, "(선택 · 비우면 Bearer 토큰 사용)",
                InputType.TYPE_CLASS_TEXT, Config.webdavUser(c));
        body.addView(UiKit.makeSmallLabel(c, "아이디 (Basic 인증용 · 선택)"));
        body.addView(userInput);

        final EditText secInput = makeStyledInput(c, t, "앱 비밀번호 또는 Bearer 토큰",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, Config.webdavSecret(c));
        body.addView(UiKit.makeSmallLabel(c, "비밀번호 또는 토큰 (기기 내 전용 저장)"));
        body.addView(secInput);

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = UiKit.dp(c, 8);

        Button testBtn = UiKit.makeActionButton(c, "연결 테스트", false);
        testBtn.setOnClickListener(v -> host.testWebDavConnection(
                urlInput.getText().toString(), userInput.getText().toString(), secInput.getText().toString()));
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tLp.rightMargin = UiKit.dp(c, 8);
        row.addView(testBtn, tLp);

        Button saveBtn = UiKit.makeActionButton(c, "저장", true);
        saveBtn.setOnClickListener(v -> {
            try {
                Config.saveWebdavConfig(c, urlInput.getText().toString(),
                        userInput.getText().toString(), secInput.getText().toString());
                Config.setWebdavEnabled(c, true);
                SinkDispatcher.kickAll(c);
                host.toast("NAS/WebDAV 설정을 저장하고 동기화를 시작했습니다.");
                host.refreshTab();
            } catch (IllegalArgumentException e) {
                host.toast("저장 실패: " + e.getMessage());
            }
        });
        row.addView(saveBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(row, rLp);

        if (!Config.webdavUrl(c).isEmpty()) {
            Button clearBtn = UiKit.makeActionButton(c, "NAS/WebDAV 설정 초기화", false, true);
            LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            clLp.topMargin = UiKit.dp(c, 8);
            clearBtn.setOnClickListener(v -> {
                Config.clearWebdav(c);
                host.toast("NAS/WebDAV 설정을 지웠습니다.");
                host.refreshTab();
            });
            body.addView(clearBtn, clLp);
        }
    }

    private static void addSafSection(
            final Context c, NaruTheme t, final Host host, LinearLayout parent) {
        LinearLayout card = UiKit.makeCard(c, parent);
        boolean expanded = host.isSafExpanded();
        boolean audioOn = Config.audioEnabled(c);
        LinearLayout body = UiKit.addCollapsibleHeader(
                c,
                card,
                "녹음 백업 (SAF)",
                NaruIcons.icon(c, NaruIcons.MIC, audioOn ? t.accent : t.textSecondary),
                audioOn ? "ON" : "OFF",
                audioOn,
                expanded,
                new UiKit.BoolCallback() {
                    @Override
                    public void onChanged(boolean next) {
                        host.setSafExpanded(next);
                    }
                });

        UiKit.addSwitchRow(c, body, "녹음 백업 사용 (기본 OFF)", audioOn, true,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        Config.setAudioEnabled(c, isChecked);
                        if (isChecked) {
                            SinkDispatcher.kickAudio(c);
                        }
                        host.refreshTab();
                    }
                });

        final String treeUri = Config.safTreeUri(c);
        final String label = Config.safTreeLabel(c);
        final long sinceMs = Config.audioSinceMs(c);

        if (!treeUri.isEmpty() && !SafAudioCollector.hasPersistedSafPermission(c, treeUri)) {
            UiKit.addWarningBanner(c, body,
                    "SAF 폴더 읽기 권한이 시스템에서 해제되었습니다. '녹음 폴더 선택 (SAF)'으로 권한을 다시 부여하세요.");
        }

        LinearLayout infoWell = t.makeWell(c, 12, 10);
        final TextView info = new TextView(c);
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        info.setTextColor(t.textSecondary);
        info.setFontFeatureSettings("tnum");
        if (treeUri.isEmpty()) {
            info.setText("선택된 폴더 없음 (선택한 폴더의 신규 녹음만 단방향 업로드)");
        } else {
            info.setText("폴더: " + (label.isEmpty() ? treeUri : label)
                    + "\n기준 시각: " + UiKit.formatDateTime(sinceMs) + " 이후 파일"
                    + "\n업로드 대기: -");
            final Context appCtx = c.getApplicationContext();
            BG_EXEC.execute(new Runnable() {
                @Override
                public void run() {
                    final int pendingAudio = OutboxStore.get(appCtx).pendingAudioCount();
                    MAIN_HANDLER.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!isAlive(c)) {
                                return;
                            }
                            info.setText("폴더: " + (label.isEmpty() ? treeUri : label)
                                    + "\n기준 시각: " + UiKit.formatDateTime(sinceMs) + " 이후 파일"
                                    + "\n업로드 대기: " + pendingAudio + "건");
                        }
                    });
                }
            });
        }
        infoWell.addView(info);
        body.addView(infoWell);

        Button pickBtn = UiKit.makeActionButton(c, "녹음 폴더 선택 (SAF)", false);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pLp.topMargin = UiKit.dp(c, 8);
        pickBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                host.launchSafTreePicker();
            }
        });
        body.addView(pickBtn, pLp);
    }

    private static void addSecuritySection(
            final Context c, NaruTheme t, final Host host, LinearLayout parent) {
        LinearLayout card = UiKit.makeCard(c, parent);
        boolean expanded = host.isSecurityExpanded();
        boolean encText = Config.encryptText(c);
        LinearLayout body = UiKit.addCollapsibleHeader(
                c,
                card,
                "보안 & 개인정보",
                NaruIcons.icon(c, NaruIcons.LOCK, encText ? t.accent : t.warn),
                encText ? "AES-256-GCM" : "PLAIN",
                encText,
                expanded,
                new UiKit.BoolCallback() {
                    @Override
                    public void onChanged(boolean next) {
                        host.setSecurityExpanded(next);
                    }
                });

        if (!encText) {
            UiKit.addWarningBanner(c, body,
                    "평문 모드 활성화됨: Drive JSONL에 평문(마스킹 강제)으로 저장됩니다. 민감정보 마스킹이 강제 잠금됩니다.");
        }

        UiKit.addSwitchRow(c, body, "텍스트 암호화 (AES-256-GCM)", encText, true,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        if (!isChecked) {
                            confirmPlaintextTextMode(c, host);
                        } else {
                            Config.setEncryptText(c, true);
                            host.refreshTab();
                        }
                    }
                });

        UiKit.addSwitchRow(c, body, "녹음 파일 암호화 (.m4a.naru)", Config.encryptAudio(c), true,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        Config.setEncryptAudio(c, isChecked);
                    }
                });

        UiKit.addSwitchRow(c, body,
                encText ? "민감정보 마스킹 (OTP/카드/계좌/주민번호)" : "민감정보 마스킹 (평문 모드 강제 ON)",
                Config.maskSensitive(c),
                encText,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        Config.setMaskSensitive(c, isChecked);
                    }
                });

        Set<String> excluded = Config.excludedApps(c);
        body.addView(UiKit.makeSmallLabel(c, "현재 제외 앱: " + excluded.size() + "개"));

        Button exclBtn = UiKit.makeActionButton(c, "제외 앱 선택", false);
        LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        eLp.topMargin = UiKit.dp(c, 6);
        exclBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                host.showExcludedAppsDialog();
            }
        });
        body.addView(exclBtn, eLp);
    }

    private static void addWebhookSection(
            final Context c, NaruTheme t, final Host host, LinearLayout parent) {
        LinearLayout card = UiKit.makeCard(c, parent);
        boolean expanded = host.isWebhookExpanded();
        boolean whOn = Config.webhookEnabled(c);
        LinearLayout body = UiKit.addCollapsibleHeader(
                c,
                card,
                "웹훅 연동 (선택 사항)",
                NaruIcons.icon(c, NaruIcons.WEBHOOK, whOn ? t.accent : t.textSecondary),
                whOn ? "ON" : "OFF",
                whOn,
                expanded,
                new UiKit.BoolCallback() {
                    @Override
                    public void onChanged(boolean next) {
                        host.setWebhookExpanded(next);
                    }
                });

        UiKit.addWarningBanner(c, body,
                "외부 전송 경고: 웹훅은 외부 서버로 평문(강제 마스킹 적용)으로 전송됩니다. 개인 저장만 원하면 꺼 두세요.");

        UiKit.addSwitchRow(c, body, "웹훅 사용 (기본 OFF)", whOn, true,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(final CompoundButton buttonView, boolean isChecked) {
                        final Context appCtx = c.getApplicationContext();
                        if (isChecked && !Config.webhookEnabled(appCtx)) {
                            buttonView.setEnabled(false);
                            BG_EXEC.execute(new Runnable() {
                                @Override
                                public void run() {
                                    OutboxStore.get(appCtx).initWebhookCursorToHead();
                                    Config.setWebhookEnabled(appCtx, true);
                                    SinkDispatcher.kickAll(appCtx);
                                    BridgeService.refresh(appCtx);
                                    MAIN_HANDLER.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            buttonView.setEnabled(true);
                                            host.refreshTab();
                                        }
                                    });
                                }
                            });
                            return;
                        }
                        Config.setWebhookEnabled(appCtx, isChecked);
                        if (isChecked) {
                            SinkDispatcher.kickAll(appCtx);
                        }
                        BridgeService.refresh(appCtx);
                        host.refreshTab();
                    }
                });

        body.addView(UiKit.makeSmallLabel(c, "프리셋 (5–10초 요약 묶음)"));
        final WebhookClient.WebhookPreset[] presets = new WebhookClient.WebhookPreset[]{
                WebhookClient.WebhookPreset.STANDARD,
                WebhookClient.WebhookPreset.DISCORD,
                WebhookClient.WebhookPreset.SLACK
        };
        Spinner presetSpinner = t.makeThemedSpinner(
                c,
                new String[]{"Standard Naru JSON", "Discord", "Slack"},
                "웹훅 프리셋 선택");
        WebhookClient.WebhookPreset curPreset = Config.webhookPreset(c);
        for (int i = 0; i < presets.length; i++) {
            if (presets[i] == curPreset) {
                presetSpinner.setSelection(i, false);
                break;
            }
        }
        presetSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parentView, View view, int pos, long id) {
                Config.setWebhookPreset(c, presets[pos]);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parentView) {}
        });
        body.addView(presetSpinner);

        TextView urlLabel = UiKit.makeSmallLabel(c, "웹훅 URL (https:// 또는 로컬 루프백 http://127.0.0.1)");
        int urlId = View.generateViewId();
        urlLabel.setLabelFor(urlId);
        body.addView(urlLabel);
        final EditText urlInput = makeStyledInput(c, t, "https://...",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                draftWebhookUrl != null ? draftWebhookUrl : Config.webhookUrl(c));
        urlInput.setId(urlId);
        urlInput.setContentDescription("웹훅 URL 입력");
        watchDraft(urlInput, 2);
        body.addView(urlInput);

        final TextView urlErrBanner = new TextView(c);
        urlErrBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        urlErrBanner.setTextColor(t.warn);
        urlErrBanner.setBackground(NaruTheme.stroked(c, t.warnSoft, t.warnStroke, 10, 1));
        urlErrBanner.setPadding(UiKit.dp(c, 10), UiKit.dp(c, 8), UiKit.dp(c, 10), UiKit.dp(c, 8));
        urlErrBanner.setVisibility(View.GONE);
        LinearLayout.LayoutParams ueLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ueLp.topMargin = UiKit.dp(c, 6);
        body.addView(urlErrBanner, ueLp);

        LinearLayout urlBtnRow = new LinearLayout(c);
        urlBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        uLp.topMargin = UiKit.dp(c, 8);

        Button saveUrlBtn = UiKit.makeActionButton(c, "URL 저장", false);
        saveUrlBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String rawUrl = urlInput.getText().toString().trim();
                if (rawUrl.isEmpty()) {
                    if (Config.webhookEnabled(c)) {
                        String msg = "웹훅 사용 중에는 유효한 URL을 입력해야 합니다.";
                        urlErrBanner.setText(msg);
                        urlErrBanner.setVisibility(View.VISIBLE);
                        host.toast(msg);
                        return;
                    }
                    Config.setWebhookUrl(c, "");
                    draftWebhookUrl = null;
                    urlErrBanner.setVisibility(View.GONE);
                    host.toast("웹훅 URL이 비워졌습니다.");
                    return;
                }
                try {
                    String validated = WebhookClient.validateWebhookUrl(rawUrl);
                    Config.setWebhookUrl(c, validated);
                    draftWebhookUrl = null;
                    urlErrBanner.setVisibility(View.GONE);
                    host.toast("웹훅 URL 저장됨");
                    SinkDispatcher.kickAll(c);
                } catch (IllegalArgumentException e) {
                    String msg = koreanWebhookError(e.getMessage());
                    urlErrBanner.setText(msg);
                    urlErrBanner.setVisibility(View.VISIBLE);
                    host.toast(msg);
                }
            }
        });
        LinearLayout.LayoutParams suLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        suLp.rightMargin = UiKit.dp(c, 8);
        urlBtnRow.addView(saveUrlBtn, suLp);

        Button testBtn = UiKit.makeActionButton(c, "웹훅 테스트", true);
        testBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String rawUrl = urlInput.getText().toString().trim();
                try {
                    String validated = WebhookClient.validateWebhookUrl(rawUrl);
                    Config.setWebhookUrl(c, validated);
                    draftWebhookUrl = null;
                    urlErrBanner.setVisibility(View.GONE);
                    host.sendTestWebhook(validated);
                } catch (IllegalArgumentException e) {
                    String msg = koreanWebhookError(e.getMessage());
                    urlErrBanner.setText(msg);
                    urlErrBanner.setVisibility(View.VISIBLE);
                    host.toast(msg);
                }
            }
        });
        urlBtnRow.addView(testBtn, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(urlBtnRow, uLp);

        body.addView(UiKit.makeSmallLabel(c, "태그 필터 (체크 없으면 전체 전송)"));
        addWebhookTagCheckboxes(c, t, body);

        body.addView(UiKit.makeSmallLabel(c, "앱 필터 (체크 없으면 전체 전송)"));
        addWebhookAppCheckboxes(c, t, host, body);
    }

    private static String koreanWebhookError(String raw) {
        if (raw == null) {
            return "유효하지 않은 웹훅 URL입니다.";
        }
        if (raw.contains("empty")) {
            return "웹훅 URL을 입력하세요.";
        }
        if (raw.contains("loopback")) {
            return "http:// URL은 로컬 루프백(127.0.0.1/localhost)만 허용됩니다.";
        }
        if (raw.contains("scheme")) {
            return "지원하지 않는 URL 스킴입니다 (https:// 필수).";
        }
        if (raw.contains("missing host")) {
            return "URL에 호스트 주소가 없습니다.";
        }
        return "웹훅 URL 형식이 올바르지 않습니다.";
    }

    private static void addWebhookTagCheckboxes(final Context c, NaruTheme t, LinearLayout body) {
        final Set<String> selected = new LinkedHashSet<String>(Config.webhookTagFilters(c));
        List<String> tags = new ArrayList<String>(EventRules.DEFAULT_TAGS);
        tags.remove("ignore");
        tags.add("unclassified");

        LinearLayout grid = new LinearLayout(c);
        grid.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < tags.size(); i += 2) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int col = 0; col < 2; col++) {
                int idx = i + col;
                LinearLayout.LayoutParams cellLp = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                if (idx < tags.size()) {
                    final String tag = tags.get(idx);
                    CheckBox cb = new CheckBox(NaruTheme.themedContext(c));
                    cb.setText(tag);
                    cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
                    cb.setTextColor(t.text);
                    cb.setMinimumHeight(UiKit.dp(c, 48));
                    cb.setMinHeight(UiKit.dp(c, 48));
                    t.styleCheckBox(cb);
                    cb.setChecked(selected.contains(tag));
                    cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                        @Override
                        public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                            if (isChecked) {
                                selected.add(tag);
                            } else {
                                selected.remove(tag);
                            }
                            Config.setWebhookTagFilters(c, selected);
                        }
                    });
                    row.addView(cb, cellLp);
                } else {
                    row.addView(new View(c), cellLp);
                }
            }
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = UiKit.dp(c, 2);
            grid.addView(row, rLp);
        }
        body.addView(grid);
    }

    private static void addWebhookAppCheckboxes(
            final Context c,
            final NaruTheme t,
            final Host host,
            LinearLayout body) {
        final LinearLayout listHost = new LinearLayout(c);
        listHost.setOrientation(LinearLayout.VERTICAL);
        body.addView(listHost);

        final Context appCtx = c.getApplicationContext();
        final Set<String> selected = new LinkedHashSet<String>(Config.webhookAppFilters(c));
        BG_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                final Set<String> candidates = new LinkedHashSet<String>(OutboxStore.get(appCtx).seenPackages());
                candidates.addAll(selected);
                MAIN_HANDLER.post(new Runnable() {
                    @Override
                    public void run() {
                        listHost.removeAllViews();
                        if (candidates.isEmpty()) {
                            listHost.addView(UiKit.makeSmallLabel(
                                    c, "수신된 앱 이력이 아직 없습니다 (전체 허용 상태)."));
                            return;
                        }
                        for (final String pkg : candidates) {
                            CheckBox cb = new CheckBox(NaruTheme.themedContext(c));
                            cb.setText(UiKit.resolveAppLabel(c, pkg) + " (" + pkg + ")");
                            cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                            cb.setTextColor(t.text);
                            cb.setMinimumHeight(UiKit.dp(c, 48));
                            cb.setMinHeight(UiKit.dp(c, 48));
                            t.styleCheckBox(cb);
                            cb.setChecked(selected.contains(pkg));
                            cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                                @Override
                                public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                                    if (isChecked) {
                                        selected.add(pkg);
                                    } else {
                                        selected.remove(pkg);
                                    }
                                    Config.setWebhookAppFilters(c, selected);
                                }
                            });
                            LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                            cbLp.bottomMargin = UiKit.dp(c, 4);
                            listHost.addView(cb, cbLp);
                        }
                    }
                });
            }
        });

        Button pickAppsBtn = UiKit.makeActionButton(c, "설치된 앱에서 필터 추가", false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = UiKit.dp(c, 6);
        pickAppsBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                host.showWebhookAppPickerDialog();
            }
        });
        body.addView(pickAppsBtn, lp);
    }

    private static void addDiagnosticsAndBackupCard(
            final Context c, NaruTheme t, final Host host, LinearLayout parent) {
        LinearLayout card = UiKit.makeCard(c, parent);
        UiKit.addCardTitle(c, card, "진단 및 백업", NaruIcons.icon(c, NaruIcons.SHIELD, t.textSecondary));

        Button healthBtn = UiKit.makeActionButton(c, "상태 진단 복사 (JSON)", false);
        healthBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final Context appCtx = c.getApplicationContext();
                BG_EXEC.execute(new Runnable() {
                    @Override
                    public void run() {
                        final String json = Config.buildHealthJson(appCtx, OutboxStore.get(appCtx));
                        MAIN_HANDLER.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!isAlive(c)) {
                                return;
                            }
                            copyPlainText(c, "naru_health", json);
                            host.toast("상태 진단 JSON을 클립보드에 복사했습니다.");
                        }
                        });
                    }
                });
            }
        });
        card.addView(healthBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        card.addView(UiKit.makeSmallLabel(
                c, "비밀값(OAuth 토큰·NARU_KEY·웹훅 URL)을 제외한 설정과 직접 규칙만 JSON으로 내보냅니다."));

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = UiKit.dp(c, 4);

        Button exportBtn = UiKit.makeActionButton(c, "설정·규칙 내보내기", false, false, 8);
        exportBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exportSettingsDialog(c, host);
            }
        });
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = UiKit.dp(c, 8);
        row.addView(exportBtn, lp1);

        Button importBtn = UiKit.makeActionButton(c, "설정·규칙 가져오기", false, false, 8);
        importBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showImportSettingsDialog(c, host);
            }
        });
        row.addView(importBtn, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(row, rLp);
    }

    private static void exportSettingsDialog(final Context c, final Host host) {
        final Context appCtx = c.getApplicationContext();
        BG_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                final String json = Config.exportNonSecretSettingsJson(appCtx, OutboxStore.get(appCtx));
                MAIN_HANDLER.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!isAlive(c)) {
                            return;
                        }
                        copyPlainText(c, "naru_settings", json);
                        NaruTheme t = NaruTheme.of(c);
                        EditText viewer = new EditText(NaruTheme.themedContext(c));
                        viewer.setText(json);
                        viewer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                        viewer.setTypeface(Typeface.MONOSPACE);
                        viewer.setTextColor(t.text);
                        viewer.setFocusable(false);
                        viewer.setMaxLines(10);
                        int pad = UiKit.dp(c, 12);
                        viewer.setPadding(pad, pad, pad, pad);
                        NaruTheme.newAlertDialog(c)
                                .setTitle("설정·규칙 JSON (복사됨)")
                                .setView(viewer)
                                .setPositiveButton("다시 복사", new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface dialog, int which) {
                                        copyPlainText(c, "naru_settings", json);
                                        host.toast("설정·규칙 JSON을 클립보드에 복사했습니다.");
                                    }
                                })
                                .setNegativeButton("닫기", null)
                                .show();
                    }
                });
            }
        });
    }

    private static void showImportSettingsDialog(final Context c, final Host host) {
        NaruTheme t = NaruTheme.of(c);
        final EditText input = new EditText(NaruTheme.themedContext(c));
        input.setTextColor(t.text);
        input.setHintTextColor(t.textMuted);
        input.setHint("{\"v\":1,\"excluded_apps\":[...],\"tag_overrides\":[...]}");
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        input.setTypeface(Typeface.MONOSPACE);
        input.setMinLines(4);
        input.setMaxLines(10);
        input.setGravity(Gravity.TOP | Gravity.START);
        int pad = UiKit.dp(c, 12);
        input.setPadding(pad, pad, pad, pad);

        NaruTheme.newAlertDialog(c)
                .setTitle("설정·규칙 가져오기 (JSON)")
                .setView(input)
                .setPositiveButton("가져오기", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        final String raw = input.getText().toString();
                        final Context appCtx = c.getApplicationContext();
                        BG_EXEC.execute(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    final int applied = Config.importNonSecretSettingsJson(
                                            appCtx, OutboxStore.get(appCtx), raw);
                                    MAIN_HANDLER.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (!isAlive(c)) {
                                                return;
                                            }
                                            host.toast("설정·규칙 " + applied + "건을 반영했습니다.");
                                            host.refreshTab();
                                        }
                                    });
                                } catch (final Exception e) {
                                    MAIN_HANDLER.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (!isAlive(c)) {
                                                return;
                                            }
                                            host.toast("가져오기 실패: " + e.getMessage());
                                        }
                                    });
                                }
                            }
                        });
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private static void copyPlainText(Context c, String label, String value) {
        ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, value));
        }
    }

    private static void confirmDisconnectDrive(final Context c, final Host host) {
        NaruTheme.newAlertDialog(c)
                .setTitle("Google Drive 연결 해제")
                .setMessage("기기 내 OAuth 연결 토큰을 삭제합니다. Drive에 이미 저장된 파일은 유지됩니다.")
                .setPositiveButton("해제", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        clearDrafts();
                        Config.disconnectDrive(c);
                        BridgeService.refresh(c);
                        host.onDriveDisconnected();
                        host.refreshTab();
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private static void confirmRegenerateKey(final Context c, final Host host) {
        NaruTheme.newAlertDialog(c)
                .setTitle("새 NARU_KEY 생성")
                .setMessage("새 키를 생성하면 이후 암호화되는 이벤트·녹음만 새 키로 복호화됩니다. 계속할까요?")
                .setPositiveButton("생성", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        Config.regenerateNaruKey(c);
                        host.toast("새 NARU_KEY가 생성되었습니다.");
                        host.refreshTab();
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private static void showImportKeyDialog(final Context c, final Host host) {
        NaruTheme t = NaruTheme.of(c);
        final EditText input = new EditText(NaruTheme.themedContext(c));
        input.setSingleLine(true);
        input.setTextColor(t.text);
        input.setHintTextColor(t.textMuted);
        input.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setHint("naru1_...");
        input.setContentDescription("NARU_KEY 암호화 키 입력");
        int pad = UiKit.dp(c, 16);
        input.setPadding(pad, UiKit.dp(c, 12), pad, UiKit.dp(c, 12));
        AlertDialog dialog = NaruTheme.newAlertDialog(c)
                .setTitle("NARU_KEY 가져오기")
                .setView(input)
                .setPositiveButton("적용", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        try {
                            Config.setNaruKey(c, input.getText().toString());
                            host.toast("NARU_KEY를 적용했습니다.");
                            host.refreshTab();
                        } catch (IllegalArgumentException e) {
                            host.toast("잘못된 키 형식: " + e.getMessage());
                        }
                    }
                })
                .setNegativeButton("취소", null)
                .create();
        UiKit.applySecureFlag(dialog);
        dialog.show();
    }

    private static void confirmPlaintextTextMode(final Context c, final Host host) {
        NaruTheme.newAlertDialog(c)
                .setTitle("평문 모드 전환 경고")
                .setMessage("텍스트 암호화를 끄면 Drive JSONL에 평문으로 저장됩니다. "
                        + "OTP/카드/계좌/주민번호 마스킹은 강제로 켜집니다. 계속할까요?")
                .setPositiveButton("평문 모드 켜기", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        Config.setEncryptText(c, false);
                        host.refreshTab();
                    }
                })
                .setNegativeButton("취소", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        host.refreshTab();
                    }
                })
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override
                    public void onCancel(DialogInterface dialog) {
                        host.refreshTab();
                    }
                })
                .show();
    }
}
