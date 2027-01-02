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
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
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
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.regex.Pattern;

final class SettingsTab {

    private static final long STALE_DRIVE_MS = 16L * 3600_000L;
    private static final Pattern CUSTOM_TAG_PATTERN = Pattern.compile("^[a-z0-9_-]{1,32}$");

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
        void openQuickFixTab();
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

    static final class WebDavDraft {
        String preset;
        String host;
        String user;
        String secret;
        String feedbackText = "";
        boolean feedbackError = false;
        boolean testing = false;

        WebDavDraft(String preset, String host, String user, String secret) {
            this.preset = WebDavPresets.normalizePreset(preset);
            this.host = host == null ? "" : host;
            this.user = user == null ? "" : user;
            this.secret = secret == null ? "" : secret;
        }
    }

    private static boolean gdriveExpanded = false;
    private static boolean gdriveExpansionInit = false;
    private static boolean oauthAdvancedExpanded = false;
    private static boolean onedriveExpanded = false;
    private static boolean onedriveExpansionInit = false;
    private static boolean onedriveAdvancedExpanded = false;
    private static boolean webdavExpanded = false;
    private static boolean webdavExpansionInit = false;
    private static boolean aiPairingExpanded = true;
    private static boolean aiPairingExpansionInit = false;
    private static boolean permissionsExpanded = true;
    private static boolean permissionsExpansionInit = false;

    private static String draftClientId;
    private static String draftClientSecret;
    private static String draftOneDriveClientId;
    private static String draftWebhookUrl;
    private static WebDavDraft settingsWdDraft;

    static void clearDrafts() {
        draftClientId = null;
        draftClientSecret = null;
        draftOneDriveClientId = null;
        draftWebhookUrl = null;
    }

    static void clearDraftSecret() {
        draftClientSecret = null;
        if (settingsWdDraft != null) {
            settingsWdDraft.secret = "";
        }
        OnboardingWizard.clearTransientSecrets();
    }

    private static void watchDraft(EditText et, final int slot) {
        et.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                String v = s == null ? "" : s.toString();
                if (slot == 0) {
                    draftClientId = v;
                } else if (slot == 1) {
                    draftClientSecret = v;
                } else if (slot == 2) {
                    draftWebhookUrl = v;
                } else if (slot == 3) {
                    draftOneDriveClientId = v;
                }
            }
        });
    }

    private SettingsTab() {}

    static void render(Context c, Host host, LinearLayout parent) {
        if (host != null && host.isNotificationListenerEnabled()) {
            Config.setNotiEverGranted(c, true);
        }
        boolean ready3 = OnboardingWizard.isReady3of3(c, host);
        if (!gdriveExpansionInit) {
            gdriveExpanded = !Config.anyCloudConfigured(c) || Config.isDriveConnected(c);
            gdriveExpansionInit = true;
        }
        if (!onedriveExpansionInit) {
            onedriveExpanded = Config.isOneDriveConnected(c);
            onedriveExpansionInit = true;
        }
        if (!webdavExpansionInit) {
            webdavExpanded = Config.webdavEnabled(c) && !Config.webdavUrl(c).isEmpty();
            webdavExpansionInit = true;
        }
        if (!aiPairingExpansionInit) {
            aiPairingExpanded = !ready3;
            aiPairingExpansionInit = true;
        }
        if (!permissionsExpansionInit) {
            permissionsExpanded = !ready3;
            permissionsExpansionInit = true;
        }
        if (!Config.aiPairingConfirmed(c) || Config.OVR_KEY_MISMATCH.equals(Config.overridesStatus(c))) {
            aiPairingExpanded = true;
        }
        if (host != null && !host.isNotificationListenerEnabled()) {
            permissionsExpanded = true;
        }

        NaruTheme t = NaruTheme.of(c);
        LinearLayout healthBannerSlot = buildSyncHealthBannerSlot(c, t, host, parent);
        addTelemetryHeroCard(c, t, host, parent, healthBannerSlot);
        addReadinessStrip(c, t, host, parent);
        addCloudStorageSection(c, t, host, parent);
        addAiPairingSpotlightCard(c, t, host, parent);
        addPermissionsCard(c, t, host, parent);
        addSafSection(c, t, host, parent);
        addSecuritySection(c, t, host, parent);
        addWebhookSection(c, t, host, parent);
        addDiagnosticsAndBackupCard(c, t, host, parent);

        OnboardingWizard.refreshIfShowing(c, host);
        OnboardingWizard.maybeAutoShow(c, host);
    }

    static boolean isAlive(Context c) {
        if (c instanceof Activity) {
            Activity a = (Activity) c;
            return !a.isFinishing() && !a.isDestroyed();
        }
        return c != null;
    }

    static String buildAiOnboardingPrompt(Context c) {
        return L.aiOnboardingPrompt(
                Config.isDriveConnected(c),
                Config.isOneDriveConnected(c),
                Config.webdavActive(c),
                !Config.getNaruKeyring(c).isEmpty());
    }

    static String computeKeyFingerprint(Context c) {
        try {
            return PhoneOverridesCodec.keyFingerprint(Config.getKeySet(c));
        } catch (Exception ignored) {
            return "";
        }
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

    static void openNotificationAccessWithFallback(Context c, Host host) {
        try {
            c.startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            return;
        } catch (ActivityNotFoundException ignored) {
            // Fall through to general Settings screen.
        }
        try {
            c.startActivity(new Intent(Settings.ACTION_SETTINGS));
        } catch (ActivityNotFoundException e) {
            host.toast(L.t("알림 접근 설정 화면을 열 수 없습니다.", "Could not open Notification Access settings."));
        }
    }

    static void openAppInfoSettings(Context c, Host host) {
        Intent details = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        details.setData(Uri.parse("package:" + c.getPackageName()));
        try {
            c.startActivity(details);
            return;
        } catch (ActivityNotFoundException ignored) {
            // Fall through to general Settings screen.
        }
        try {
            c.startActivity(new Intent(Settings.ACTION_SETTINGS));
        } catch (ActivityNotFoundException e) {
            host.toast(L.t("앱 정보 화면을 열 수 없습니다.", "Could not open App Info settings."));
        }
    }

    static void openOneUiBatterySettings(Context c, Host host) {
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
            host.toast(L.t("배터리 설정 화면을 열 수 없습니다.", "Could not open battery settings."));
        }
    }

    static View makeCheckBadge(Context c, NaruTheme t, int sizeDp) {
        FrameLayout badge = new FrameLayout(c);
        badge.setBackground(NaruTheme.pill(c, t.accent, 0));
        ImageView iv = new ImageView(c);
        iv.setImageDrawable(new CheckMarkDrawable(t.onAccent, UiKit.dp(c, sizeDp)));
        iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        int inset = UiKit.dp(c, Math.max(3, sizeDp / 5));
        FrameLayout.LayoutParams iLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        iLp.setMargins(inset, inset, inset, inset);
        badge.addView(iv, iLp);
        badge.setLayoutParams(new LinearLayout.LayoutParams(UiKit.dp(c, sizeDp), UiKit.dp(c, sizeDp)));
        return badge;
    }

    private static final class CheckMarkDrawable extends Drawable {
        private final Paint paint;
        private final int sizePx;

        CheckMarkDrawable(int color, int sizePx) {
            this.sizePx = sizePx;
            this.paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            this.paint.setColor(color);
            this.paint.setStyle(Paint.Style.STROKE);
            this.paint.setStrokeCap(Paint.Cap.ROUND);
            this.paint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override public int getIntrinsicWidth() { return sizePx; }
        @Override public int getIntrinsicHeight() { return sizePx; }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            if (w <= 0f || h <= 0f) {
                return;
            }
            paint.setStrokeWidth(Math.max(2f, Math.min(w, h) * 0.16f));
            Path p = new Path();
            p.moveTo(b.left + w * 0.18f, b.top + h * 0.52f);
            p.lineTo(b.left + w * 0.42f, b.top + h * 0.76f);
            p.lineTo(b.left + w * 0.84f, b.top + h * 0.28f);
            canvas.drawPath(p, paint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); invalidateSelf(); }
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    static String readClipboardText(Context c) {
        ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) {
            return "";
        }
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() <= 0) {
            return "";
        }
        CharSequence cs = clip.getItemAt(0).coerceToText(c);
        return cs == null ? "" : cs.toString();
    }

    static void copyAiPrompt(Context c, Host host) {
        copyPlainText(c, "Naru AI Onboarding", buildAiOnboardingPrompt(c));
        Config.setAiPairingConfirmed(c, true);
        host.toast(L.t("AI 연결 안내문을 복사했습니다. AI 비서에 붙여 넣어 주세요.", "AI setup prompt copied. Paste it once into your assistant."));
    }

    static void shareAiPrompt(Context c, Host host) {
        String prompt = buildAiOnboardingPrompt(c);
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, L.t("Naru AI 비서 연결 안내문", "Naru AI Setup Prompt"));
        send.putExtra(Intent.EXTRA_TEXT, prompt);
        try {
            c.startActivity(Intent.createChooser(send, L.t("안내문 공유", "Share Prompt")));
            Config.setAiPairingConfirmed(c, true);
        } catch (ActivityNotFoundException e) {
            host.toast(L.t("공유할 앱을 찾을 수 없습니다.", "No app available to share text."));
        }
    }

    static void enqueueWelcomeTestEvent(final Context c, final Host host, final Runnable onDone) {
        final Context appCtx = c.getApplicationContext();
        final boolean isEncrypted = Config.encryptText(appCtx);
        final String modeLabel = isEncrypted ? "(E2EE)" : "(PLAIN)";
        BG_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                long now = System.currentTimeMillis();
                String pkg = appCtx.getPackageName();
                String idKey = EventRules.canonicalIdentityNoti(
                        pkg, "naru_welcome", "Naru", now, "welcome-" + now);
                final boolean added = OutboxStore.get(appCtx).enqueueBuiltEvent(
                        appCtx,
                        now,
                        "noti",
                        pkg,
                        "Naru",
                        "naru_welcome",
                        "status",
                        "naru_welcome",
                        "Naru",
                        L.t("Naru 환영 테스트 " + modeLabel, "Naru Welcome Test " + modeLabel),
                        L.t("설정이 저장되어 전송 대기열에 추가되었습니다 " + modeLabel + " (", "Setup queued for sync " + modeLabel + " (")
                                + UiKit.formatDateTime(now) + ")",
                        "system",
                        idKey,
                        null);
                Config.setAiPairingConfirmed(appCtx, true);
                Config.setOnboardingCompleted(appCtx, true);
                SinkDispatcher.syncNow(appCtx);
                MAIN_HANDLER.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!isAlive(c)) {
                            return;
                        }
                        host.toast(added
                                ? L.t("환영 이벤트를 대기열에 넣고 동기화를 시작했습니다 " + modeLabel + ".", "Queued welcome event " + modeLabel + " and started sync.")
                                : L.t("환영 이벤트 추가에 실패했습니다.", "Failed to queue welcome event."));
                        if (onDone != null) {
                            onDone.run();
                        }
                    }
                });
            }
        });
    }

    static LinearLayout makePromptPreviewWell(Context c, NaruTheme t, String promptText, int maxHeightDp) {
        LinearLayout well = t.makeWell(c, 12, 10);
        ScrollView sv = new ScrollView(c);
        sv.setVerticalScrollBarEnabled(true);
        sv.setNestedScrollingEnabled(true);
        TextView tv = new TextView(c);
        tv.setText(promptText);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTextColor(t.textSecondary);
        tv.setLineSpacing(0f, 1.3f);
        tv.setTextIsSelectable(true);
        sv.addView(tv, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(c, maxHeightDp));
        well.addView(sv, svLp);
        return well;
    }

    static List<String> discoverCustomTags(Context c) {
        Set<String> found = new LinkedHashSet<String>();
        try {
            List<OutboxStore.TagOverrideRow> rows = OutboxStore.get(c).listTagOverrides();
            for (int i = 0; i < rows.size(); i++) {
                String tag = rows.get(i).tag == null ? "" : rows.get(i).tag.trim();
                if (isCustomTag(tag)) {
                    found.add(tag);
                }
            }
        } catch (Exception ignored) {
            // Best-effort read of custom tags.
        }
        List<String> sorted = new ArrayList<String>(found);
        Collections.sort(sorted);
        return sorted;
    }

    private static boolean isCustomTag(String tag) {
        if (tag == null || tag.isEmpty()) {
            return false;
        }
        if ("unclassified".equals(tag) || EventRules.DEFAULT_TAGS.contains(tag)) {
            return false;
        }
        return CUSTOM_TAG_PATTERN.matcher(tag).matches();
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
        String actionLabel = L.t("지금 동기화", "Sync Now");
        int actionKind = 0; // 0=sync, 1=reauth, 2=key, 3=onedrive, 4=noti, 5=saf
        if (notiRevoked) {
            msg = L.t("알림 접근 권한이 해제됨 · 재허용 필요", "Notification access revoked · re-enable required");
            actionLabel = L.t("권한 열기", "Open");
            actionKind = 4;
        } else if (keyMismatch) {
            msg = L.t("AI 규칙 복호화 키 불일치 (KEY_MISMATCH)", "AI rule decryption key mismatch (KEY_MISMATCH)");
            actionLabel = L.t("키 확인", "Check Key");
            actionKind = 2;
        } else if (streak > 0 && (Config.ERR_AUTH_401.equals(errCode) || Config.ERR_SCOPE_403_404.equals(errCode))) {
            msg = L.t("Drive 인증 오류 (" + errCode + ") · 재연결 필요", "Drive auth error (" + errCode + ") · reconnect needed");
            actionLabel = L.t("재인증", "Reconnect");
            actionKind = 1;
        } else if (odErrActive && (Config.ERR_AUTH_401.equals(odErr) || Config.ERR_SCOPE_403_404.equals(odErr))) {
            msg = L.t("OneDrive 인증 오류 (" + odErr + ") · 재연결 필요", "OneDrive auth error (" + odErr + ") · reconnect needed");
            actionLabel = L.t("재인증", "Reconnect");
            actionKind = 3;
        } else if (wdErrActive && (Config.ERR_AUTH_401.equals(wdErr) || Config.ERR_SCOPE_403_404.equals(wdErr))) {
            msg = L.t("NAS/WebDAV 인증 오류 (" + wdErr + ") · 계정 확인", "NAS/WebDAV auth error (" + wdErr + ") · check credentials");
        } else if (safRevoked) {
            msg = L.t("녹음 폴더(SAF) 권한이 해제됨 · 다시 선택 필요", "Recording folder permission revoked · re-select");
            actionLabel = L.t("폴더 선택", "Pick Folder");
            actionKind = 5;
        } else if (streak > 0) {
            msg = L.t("Drive 동기화 오류 " + streak + "회 (" + errCode + ")", "Drive sync error x" + streak + " (" + errCode + ")");
        } else if (odErrActive) {
            msg = L.t("OneDrive 동기화 오류 " + odStreak + "회 (" + odErr + ")", "OneDrive sync error x" + odStreak + " (" + odErr + ")");
        } else if (wdErrActive) {
            msg = L.t("NAS/WebDAV 오류 " + wdStreak + "회 (" + wdErr + ")", "NAS/WebDAV error x" + wdStreak + " (" + wdErr + ")");
        } else if (failedAudio > 0) {
            msg = L.t("녹음 업로드 실패 " + failedAudio + "건", "Audio upload failed: " + failedAudio);
        } else if (odStale) {
            msg = L.t("OneDrive 대기 " + odPending + "건 · 16시간 이상 미전송", "OneDrive pending " + odPending + " · delayed >16h");
        } else if (wdStale) {
            msg = L.t("NAS/WebDAV 대기 " + wdPending + "건 · 16시간 이상 미전송", "NAS/WebDAV pending " + wdPending + " · delayed >16h");
        } else {
            msg = L.t("Drive 대기 " + drivePending + "건 · 16시간 이상 미전송", "Drive pending " + drivePending + " · delayed >16h");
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
                    openNotificationAccessWithFallback(c, host);
                } else if (chosenAction == 5) {
                    host.launchSafTreePicker();
                } else {
                    SinkDispatcher.syncNow(c);
                    host.toast(L.t("동기화를 시작했습니다.", "Sync started."));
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
        long pauseUntil = !active ? Config.pauseUntilMs(c) : 0L;
        long nowMs = System.currentTimeMillis();
        if (active) {
            statusTitle.setText(L.t("수집·전송 활성", "Capture & Sync Active"));
        } else if (pauseUntil > nowMs) {
            String hhmm = new java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                    .format(new java.util.Date(pauseUntil));
            statusTitle.setText(L.t("일시정지됨 · " + hhmm + " 자동 재개", "Paused · auto-resumes " + hhmm));
        } else {
            statusTitle.setText(L.t("전체 일시정지됨", "Paused"));
        }
        statusTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        statusTitle.setTypeface(null, Typeface.BOLD);
        statusTitle.setFontFeatureSettings("tnum");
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
                ? L.t("full 버전 (앱 알림 + SMS 수신 지원)", "Full edition (notifications + SMS)")
                : L.t("알림 전용 버전 (문자 원문은 full 버전)", "Core edition (notifications only)"));
        variantHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        variantHint.setTextColor(t.textMuted);
        LinearLayout.LayoutParams vhLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        vhLp.topMargin = UiKit.dp(c, 4);
        card.addView(variantHint, vhLp);

        TextView heartbeatTv = new TextView(c);
        heartbeatTv.setText(buildSyncHeartbeatLine(c, nowMs));
        heartbeatTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        heartbeatTv.setFontFeatureSettings("tnum");
        heartbeatTv.setTextColor(t.textSecondary);
        LinearLayout.LayoutParams hbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hbLp.topMargin = UiKit.dp(c, 4);
        card.addView(heartbeatTv, hbLp);

        LinearLayout bento = new LinearLayout(c);
        bento.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bLp.topMargin = UiKit.dp(c, 12);
        bLp.bottomMargin = UiKit.dp(c, 12);

        final TextView driveNum = addTelemetryTile(c, t, bento, L.t("클라우드 대기", "Cloud Queue"), 0, false, 6);
        final TextView audioNum = addTelemetryTile(c, t, bento, L.t("녹음 대기", "Audio Queue"), 0, false, 6);
        final TextView unclNum = addTelemetryTile(c, t, bento, L.t("미분류", "Unclassified"), 0, false, 0);
        if (unclNum.getParent() instanceof View) {
            View unclTile = (View) unclNum.getParent();
            unclTile.setClickable(true);
            unclTile.setFocusable(true);
            unclTile.setMinimumHeight(UiKit.dp(c, 48));
            unclTile.setContentDescription(L.t("미분류 빠른 교정 탭으로 이동", "Jump to Quick-Fix tab"));
            unclTile.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    host.openQuickFixTab();
                }
            });
            NaruMotion.attachPressFeedback(unclTile);
        }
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
                                    c, t.well, unclCount > 0 ? t.accent : t.stroke, 12, unclCount > 0 ? 1 : 1));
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
                active ? L.t("전체 일시정지", "Pause All") : L.t("전체 재개", "Resume All"),
                !active,
                NaruIcons.icon(c, active ? NaruIcons.PAUSE : NaruIcons.PLAY, !active ? t.onAccent : t.textSecondary),
                null,
                false,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (Config.enabled(c)) {
                            showPauseSnoozeDialog(c, host);
                        } else {
                            Config.setPausedWithOptionalSnooze(c, false, 0L);
                            BridgeService.refresh(c);
                            SinkDispatcher.kickAll(c);
                            host.refreshTab();
                        }
                    }
                });
        LinearLayout.LayoutParams t1Lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        t1Lp.rightMargin = UiKit.dp(c, 8);
        actions.addView(toggleBtn, t1Lp);

        LinearLayout syncBtn = t.makePillCta(
                c,
                L.t("지금 동기화", "Sync Now"),
                active,
                null,
                NaruIcons.icon(c, NaruIcons.REFRESH, active ? t.onAccent : t.textSecondary),
                true,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        SinkDispatcher.syncNow(c);
                        host.toast(L.t("동기화를 시작했습니다.", "Sync started."));
                        host.refreshTab();
                    }
                });
        actions.addView(syncBtn, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(actions);

        Button testEventBtn = UiKit.makeActionButton(c, L.t("테스트 알림 보내기", "Send Test Event"), false);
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
                        L.t("테스트 알림", "Test Notification"),
                        L.t("Naru 로컬 테스트 이벤트 (", "Naru local test event (") + UiKit.formatDateTime(now) + ")",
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
                                ? L.t("테스트 알림을 대기열에 넣고 동기화를 시작했습니다.", "Queued test event and started sync.")
                                : L.t("테스트 알림 추가에 실패했습니다.", "Failed to queue test event."));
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
                c, t.well, highlight ? t.accent : t.stroke, 12, 1));
        tile.setPadding(UiKit.dp(c, 12), UiKit.dp(c, 10), UiKit.dp(c, 12), UiKit.dp(c, 10));

        TextView lbl = new TextView(c);
        lbl.setText(label);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        lbl.setTextColor(t.textMuted);
        lbl.setSingleLine(true);
        lbl.setEllipsize(TextUtils.TruncateAt.END);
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

    private static void addReadinessStrip(
            final Context c, NaruTheme t, final Host host, LinearLayout parent) {
        int done = OnboardingWizard.readinessCount(c, host);

        LinearLayout strip = new LinearLayout(c);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        strip.setBackground(NaruTheme.stroked(
                c, done == 3 ? t.accentSoft : t.tray, done == 3 ? t.accent : t.stroke, 14, 1));
        strip.setPadding(UiKit.dp(c, 12), UiKit.dp(c, 6), UiKit.dp(c, 6), UiKit.dp(c, 6));

        LinearLayout left = new LinearLayout(c);
        left.setOrientation(LinearLayout.VERTICAL);

        LinearLayout topRow = new LinearLayout(c);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        if (done == 3) {
            View badge = makeCheckBadge(c, t, 18);
            LinearLayout.LayoutParams biLp = new LinearLayout.LayoutParams(UiKit.dp(c, 18), UiKit.dp(c, 18));
            biLp.rightMargin = UiKit.dp(c, 8);
            topRow.addView(badge, biLp);
        } else {
            ImageView iv = new ImageView(c);
            iv.setImageDrawable(NaruIcons.icon(c, NaruIcons.CHECK_CIRCLE, t.textSecondary));
            iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(UiKit.dp(c, 18), UiKit.dp(c, 18));
            iLp.rightMargin = UiKit.dp(c, 8);
            topRow.addView(iv, iLp);
        }

        TextView label = new TextView(c);
        label.setText(L.t("준비 상태 " + done + "/3 완료", "Setup " + done + "/3 Ready"));
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        label.setFontFeatureSettings("tnum");
        label.setTypeface(null, Typeface.BOLD);
        label.setTextColor(done == 3 ? t.accent : t.text);
        topRow.addView(label);
        left.addView(topRow);

        LinearLayout barRow = new LinearLayout(c);
        barRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = UiKit.dp(c, 6);
        for (int i = 0; i < 3; i++) {
            View seg = new View(c);
            seg.setBackground(NaruTheme.pill(
                    c, i < done ? t.accent : t.well, i < done ? 0 : t.textMuted));
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(UiKit.dp(c, 34), UiKit.dp(c, 6));
            if (i < 2) {
                sLp.rightMargin = UiKit.dp(c, 5);
            }
            barRow.addView(seg, sLp);
        }
        left.addView(barRow, brLp);

        strip.addView(left, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button guideBtn = UiKit.makeCompactPillButton(
                c, L.t("설정 마법사", "Setup Guide"), done < 3);
        guideBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                OnboardingWizard.show(c, host);
            }
        });
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        gLp.leftMargin = UiKit.dp(c, 8);
        strip.addView(guideBtn, gLp);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(c, 12);
        parent.addView(strip, lp);
    }

    private static void addCloudStorageSection(
            Context c, NaruTheme t, Host host, LinearLayout parent) {
        TextView hdr = new TextView(c);
        hdr.setText(L.t("클라우드 저장소 (1개 이상 선택)", "Cloud Storage (pick one or more)"));
        hdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        hdr.setTypeface(null, Typeface.BOLD);
        hdr.setTextColor(t.textSecondary);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hLp.topMargin = UiKit.dp(c, 2);
        hLp.bottomMargin = UiKit.dp(c, 8);
        parent.addView(hdr, hLp);

        addGoogleDriveCard(c, t, host, parent);
        addOneDriveCard(c, t, host, parent);
        addWebDavCard(c, t, host, parent);
    }

    private static void addGoogleDriveCard(
            final Context c, NaruTheme t, final Host host, LinearLayout parent) {
        boolean connected = Config.isDriveConnected(c);
        boolean paused = Config.drivePaused(c);
        LinearLayout card = makeCloudCard(c, t, parent, connected && !paused);
        String badge = connected
                ? (paused ? L.t("일시정지", "PAUSED") : L.t("연결됨", "LINKED"))
                : L.t("미연결", "SETUP");
        LinearLayout body = UiKit.addCollapsibleHeader(
                c,
                card,
                L.t("Google Drive", "Google Drive"),
                NaruIcons.icon(c, NaruIcons.FOLDER, connected && !paused ? t.accent : t.textSecondary),
                badge,
                connected && !paused,
                gdriveExpanded,
                new UiKit.BoolCallback() {
                    @Override
                    public void onChanged(boolean next) {
                        gdriveExpanded = next;
                    }
                });

        populateGoogleDrivePanel(c, t, host, body, true);
    }

    static void populateGoogleDrivePanel(
            final Context c,
            NaruTheme t,
            final Host host,
            LinearLayout container,
            boolean isSettingsTab) {
        boolean connected = Config.isDriveConnected(c);
        boolean paused = Config.drivePaused(c);
        String email = Config.driveEmail(c);
        String rootId = Config.driveRootFolderId(c);
        final boolean builtInOfficial = Config.hasBuiltInClientId() && Config.customClientId(c).isEmpty();
        final boolean showAdvanced = !builtInOfficial
                || (isSettingsTab ? oauthAdvancedExpanded : OnboardingWizard.isGdriveAdvExpanded());

        if (builtInOfficial) {
            TextView builtInTv = new TextView(c);
            builtInTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            builtInTv.setTextColor(t.accent);
            builtInTv.setText(L.t("공식 Google OAuth 클라이언트 내장됨. 추가 입력 없이 바로 연결할 수 있습니다.", "Built-in official Google OAuth client. Connect directly with no extra setup."));
            LinearLayout.LayoutParams biLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            biLp.bottomMargin = UiKit.dp(c, 8);
            container.addView(builtInTv, biLp);
        }

        LinearLayout targetWell = t.makeWell(c, 12, 10);
        LinearLayout pathRow = new LinearLayout(c);
        pathRow.setOrientation(LinearLayout.HORIZONTAL);
        pathRow.setGravity(Gravity.CENTER_VERTICAL);

        if (connected && !paused) {
            View check = makeCheckBadge(c, t, 18);
            LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(UiKit.dp(c, 18), UiKit.dp(c, 18));
            fLp.rightMargin = UiKit.dp(c, 8);
            pathRow.addView(check, fLp);
        } else {
            ImageView folderIv = new ImageView(c);
            folderIv.setImageDrawable(NaruIcons.icon(c, NaruIcons.FOLDER, t.textMuted));
            folderIv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(UiKit.dp(c, 16), UiKit.dp(c, 16));
            fLp.rightMargin = UiKit.dp(c, 8);
            pathRow.addView(folderIv, fLp);
        }

        TextView pathTv = new TextView(c);
        pathTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        pathTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        pathTv.setTextColor(t.text);
        pathTv.setSingleLine(true);
        pathTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        pathTv.setText("Naru_Archive/" + (rootId.isEmpty() ? "" : " (" + UiKit.shortenId(rootId) + ")"));
        pathRow.addView(pathTv, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        targetWell.addView(pathRow);

        TextView statusTv = new TextView(c);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        statusTv.setTextColor(connected ? t.accent : t.textMuted);
        if (connected) {
            statusTv.setText(L.t("연결됨: ", "Connected: ")
                    + (email.isEmpty() ? L.t("(계정 이메일 확인 중)", "(checking email)") : email)
                    + (paused ? L.t(" · 일시정지됨", " · paused") : L.t(" · 자동 동기화 활성", " · auto-sync on")));
        } else {
            statusTv.setText(L.t("drive.file 최소 권한(OAuth 2.0 PKCE)으로 Naru_Archive/에만 접근합니다.", "Minimal drive.file PKCE scope (Naru_Archive/ only)."));
        }
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        stLp.topMargin = UiKit.dp(c, 6);
        targetWell.addView(statusTv, stLp);

        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        wLp.bottomMargin = UiKit.dp(c, 10);
        container.addView(targetWell, wLp);

        final EditText cidInput = makeStyledInput(c, t, "xxxx.apps.googleusercontent.com",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                draftClientId != null ? draftClientId : Config.customClientId(c));
        watchDraft(cidInput, 0);

        final EditText secretInput = makeStyledInput(c, t, L.t("(선택 사항, 비워두면 PKCE 전용)", "(Optional, leave blank for PKCE)"),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD,
                draftClientSecret != null ? draftClientSecret : Config.customClientSecret(c));
        watchDraft(secretInput, 1);

        LinearLayout connectBtn = t.makePillCta(
                c,
                connected ? L.t("Google Drive 재연결", "Reconnect Google Drive") : L.t("Google Drive 연결", "Connect Google Drive"),
                true,
                null,
                NaruIcons.icon(c, NaruIcons.ARROW_RIGHT, t.onAccent),
                true,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        boolean advNow = isSettingsTab ? oauthAdvancedExpanded : OnboardingWizard.isGdriveAdvExpanded();
                        if (!builtInOfficial || advNow) {
                            Config.setCustomClientId(c, cidInput.getText().toString());
                            Config.setCustomClientSecret(c, secretInput.getText().toString());
                        }
                        host.startDrivePkceFlow();
                    }
                });
        container.addView(connectBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        if (connected) {
            LinearLayout subRow = new LinearLayout(c);
            subRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            srLp.topMargin = UiKit.dp(c, 8);

            Button pauseBtn = UiKit.makeActionButton(
                    c, paused ? L.t("Drive 재개", "Resume Drive") : L.t("Drive 일시정지", "Pause Drive"), false);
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

            Button discBtn = UiKit.makeActionButton(c, L.t("해제", "Disconnect"), false, true);
            discBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmDisconnectDrive(c, host);
                }
            });
            subRow.addView(discBtn, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            container.addView(subRow, srLp);
        }

        if (builtInOfficial) {
            addSubtleDivider(c, t, container);
            LinearLayout advBody = UiKit.addCollapsibleHeader(
                    c,
                    container,
                    L.t("고급 설정 (커스텀 OAuth 클라이언트)", "Advanced (Custom OAuth Client)"),
                    null,
                    null,
                    false,
                    showAdvanced,
                    new UiKit.BoolCallback() {
                        @Override
                        public void onChanged(boolean next) {
                            if (isSettingsTab) {
                                oauthAdvancedExpanded = next;
                            } else {
                                OnboardingWizard.setGdriveAdvExpanded(next);
                            }
                        }
                    });
            addOAuthAdvancedControls(c, t, advBody, cidInput, secretInput);
        } else {
            addOAuthAdvancedControls(c, t, container, cidInput, secretInput);
        }
    }

    private static void addOneDriveCard(
            final Context c, NaruTheme t, final Host host, LinearLayout parent) {
        boolean connected = Config.isOneDriveConnected(c);
        boolean paused = Config.onedrivePaused(c);
        LinearLayout card = makeCloudCard(c, t, parent, connected && !paused);
        LinearLayout body = UiKit.addCollapsibleHeader(
                c,
                card,
                L.t("OneDrive", "OneDrive"),
                NaruIcons.icon(c, NaruIcons.FOLDER, connected && !paused ? t.accent : t.textSecondary),
                connected ? (paused ? L.t("일시정지", "PAUSED") : L.t("연결됨", "LINKED")) : L.t("미연결", "SETUP"),
                connected && !paused,
                onedriveExpanded,
                new UiKit.BoolCallback() {
                    @Override
                    public void onChanged(boolean next) {
                        onedriveExpanded = next;
                    }
                });

        populateOneDrivePanel(c, t, host, body, true);
    }

    static void populateOneDrivePanel(
            final Context c,
            NaruTheme t,
            final Host host,
            LinearLayout container,
            boolean isSettingsTab) {
        boolean connected = Config.isOneDriveConnected(c);
        boolean paused = Config.onedrivePaused(c);
        boolean builtIn = Config.hasBuiltInOneDriveClientId();
        boolean hasCustomOverride = !Config.onedriveCustomClientId(c).isEmpty();
        final boolean showUuidDirectly = !builtIn || hasCustomOverride;
        final boolean advExpanded = isSettingsTab
                ? onedriveAdvancedExpanded
                : OnboardingWizard.isOnedriveAdvExpanded();

        LinearLayout targetWell = t.makeWell(c, 12, 10);
        LinearLayout pathRow = new LinearLayout(c);
        pathRow.setOrientation(LinearLayout.HORIZONTAL);
        pathRow.setGravity(Gravity.CENTER_VERTICAL);

        if (connected && !paused) {
            View check = makeCheckBadge(c, t, 18);
            LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(UiKit.dp(c, 18), UiKit.dp(c, 18));
            fLp.rightMargin = UiKit.dp(c, 8);
            pathRow.addView(check, fLp);
        } else {
            ImageView folderIv = new ImageView(c);
            folderIv.setImageDrawable(NaruIcons.icon(c, NaruIcons.FOLDER, t.textMuted));
            folderIv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(UiKit.dp(c, 16), UiKit.dp(c, 16));
            fLp.rightMargin = UiKit.dp(c, 8);
            pathRow.addView(folderIv, fLp);
        }

        TextView pathTv = new TextView(c);
        pathTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        pathTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        pathTv.setTextColor(t.text);
        pathTv.setSingleLine(true);
        pathTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        pathTv.setText("Apps/Naru Mobile Bridge/");
        pathRow.addView(pathTv, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        targetWell.addView(pathRow);

        TextView desc = new TextView(c);
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        desc.setTextColor(connected ? t.accent : t.textMuted);
        if (connected) {
            String em = Config.onedriveEmail(c);
            desc.setText(L.t("연결됨: ", "Connected: ")
                    + (em.isEmpty() ? L.t("(계정 확인됨)", "(verified)") : em)
                    + (paused ? L.t(" · 일시정지됨", " · paused") : L.t(" · 자동 동기화 활성", " · auto-sync on")));
        } else if (builtIn) {
            desc.setText(L.t("공식 Microsoft 앱 ID 내장됨. 앱 전용 폴더만 접근합니다 (PKCE).", "Built-in Microsoft App ID. AppFolder scope only (PKCE)."));
        } else {
            desc.setText(L.t("Azure 앱 등록 후 발급받은 Application (client) ID를 입력하세요.", "Enter your Azure Application (client) ID (AppFolder scope)."));
        }
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dLp.topMargin = UiKit.dp(c, 6);
        targetWell.addView(desc, dLp);

        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        wLp.bottomMargin = UiKit.dp(c, 10);
        container.addView(targetWell, wLp);

        final EditText cidInput = makeStyledInput(
                c, t, "OneDrive Application (client) ID (UUID)",
                InputType.TYPE_CLASS_TEXT,
                draftOneDriveClientId != null ? draftOneDriveClientId : Config.onedriveCustomClientId(c));
        watchDraft(cidInput, 3);

        if (showUuidDirectly) {
            container.addView(UiKit.makeSmallLabel(c, L.t("OneDrive Application (client) ID (UUID)", "OneDrive Application (client) ID (UUID)")));
            LinearLayout.LayoutParams ciLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            ciLp.bottomMargin = UiKit.dp(c, 10);
            container.addView(cidInput, ciLp);
        }

        LinearLayout connectBtn = t.makePillCta(
                c,
                connected ? L.t("OneDrive 재연결", "Reconnect OneDrive") : L.t("OneDrive 연결", "Connect OneDrive"),
                true,
                null,
                NaruIcons.icon(c, NaruIcons.ARROW_RIGHT, t.onAccent),
                true,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (showUuidDirectly || (isSettingsTab ? onedriveAdvancedExpanded : OnboardingWizard.isOnedriveAdvExpanded())) {
                            Config.setOnedriveCustomClientId(c, cidInput.getText().toString());
                        }
                        host.startOneDrivePkceFlow();
                    }
                });
        container.addView(connectBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        if (connected) {
            LinearLayout sub = new LinearLayout(c);
            sub.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            slp.topMargin = UiKit.dp(c, 8);
            Button pBtn = UiKit.makeActionButton(
                    c, paused ? L.t("OneDrive 재개", "Resume OneDrive") : L.t("OneDrive 일시정지", "Pause OneDrive"), false);
            pBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Config.setOnedrivePaused(c, !paused);
                    if (paused) {
                        SinkDispatcher.kickAll(c);
                    }
                    host.refreshTab();
                }
            });
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            pLp.rightMargin = UiKit.dp(c, 8);
            sub.addView(pBtn, pLp);

            Button dBtn = UiKit.makeActionButton(c, L.t("해제", "Disconnect"), false, true);
            dBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Config.disconnectOneDrive(c);
                    host.onOneDriveDisconnected();
                    host.refreshTab();
                }
            });
            sub.addView(dBtn, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            container.addView(sub, slp);
        }

        if (!showUuidDirectly) {
            addSubtleDivider(c, t, container);
            LinearLayout advBody = UiKit.addCollapsibleHeader(
                    c,
                    container,
                    L.t("고급 설정 (커스텀 Azure 앱 ID)", "Advanced (Custom Azure App ID)"),
                    null,
                    null,
                    false,
                    advExpanded,
                    new UiKit.BoolCallback() {
                        @Override
                        public void onChanged(boolean next) {
                            if (isSettingsTab) {
                                onedriveAdvancedExpanded = next;
                            } else {
                                OnboardingWizard.setOnedriveAdvExpanded(next);
                            }
                        }
                    });
            advBody.addView(UiKit.makeSmallLabel(
                    c, L.t("비워 두면 내장된 공식 Microsoft 앱 ID를 사용합니다.", "Leave blank to use the built-in Microsoft App ID.")));
            advBody.addView(cidInput);
        }
    }

    private static void addWebDavCard(
            final Context c, NaruTheme t, final Host host, LinearLayout parent) {
        boolean configured = Config.webdavEnabled(c) && !Config.webdavUrl(c).isEmpty();
        boolean active = Config.webdavActive(c);
        LinearLayout card = makeCloudCard(c, t, parent, active);
        String badge = active
                ? L.t("연결됨", "LINKED")
                : (configured ? L.t("일시정지", "PAUSED") : L.t("미연결", "SETUP"));
        LinearLayout body = UiKit.addCollapsibleHeader(
                c,
                card,
                L.t("NAS / WebDAV", "NAS / WebDAV"),
                NaruIcons.icon(c, NaruIcons.FOLDER, active ? t.accent : t.textSecondary),
                badge,
                active,
                webdavExpanded,
                new UiKit.BoolCallback() {
                    @Override
                    public void onChanged(boolean next) {
                        webdavExpanded = next;
                    }
                });

        if (settingsWdDraft == null) {
            settingsWdDraft = new WebDavDraft(
                    Config.webdavPreset(c),
                    Config.webdavUrl(c),
                    Config.webdavUser(c),
                    Config.webdavSecret(c));
        }

        if (configured) {
            UiKit.addSwitchRow(c, body,
                    L.t("NAS / WebDAV 동기화 활성", "Enable NAS / WebDAV Sync"),
                    Config.webdavEnabled(c),
                    true,
                    new CompoundButton.OnCheckedChangeListener() {
                        @Override
                        public void onCheckedChanged(CompoundButton bv, boolean checked) {
                            Config.setWebdavEnabled(c, checked);
                            if (checked) {
                                SinkDispatcher.kickAll(c);
                            }
                            host.refreshTab();
                        }
                    });
        }

        populateWebDavPanel(c, t, host, body, settingsWdDraft, new Runnable() {
            @Override
            public void run() {
                host.refreshTab();
            }
        });
    }

    static void populateWebDavPanel(
            final Context c,
            final NaruTheme t,
            final Host host,
            LinearLayout container,
            final WebDavDraft draft,
            final Runnable onStateChanged) {
        final String[] presets = WebDavPresets.ALL_PRESETS;
        String[] presetLabels = new String[presets.length];
        for (int i = 0; i < presets.length; i++) {
            presetLabels[i] = WebDavPresets.presetLabel(presets[i]);
        }

        container.addView(UiKit.makeSmallLabel(c, L.t("1) 서버 프리셋", "1) Server Preset")));
        final Spinner presetSpinner = t.makeThemedSpinner(
                c, presetLabels, L.t("WebDAV 프리셋 선택", "Select WebDAV Preset"));
        presetSpinner.setSelection(WebDavPresets.presetIndex(draft.preset), false);
        container.addView(presetSpinner);

        final TextView hintTv = new TextView(c);
        hintTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        hintTv.setTextColor(t.textMuted);
        hintTv.setLineSpacing(0f, 1.25f);
        hintTv.setText(WebDavPresets.presetHint(draft.preset));
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hLp.topMargin = UiKit.dp(c, 6);
        hLp.bottomMargin = UiKit.dp(c, 4);
        container.addView(hintTv, hLp);

        LinearLayout urlHeader = new LinearLayout(c);
        urlHeader.setOrientation(LinearLayout.HORIZONTAL);
        urlHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView urlLbl = UiKit.makeSmallLabel(c, L.t("2) HTTPS 서버 주소", "2) HTTPS Server URL"));
        urlHeader.addView(urlLbl, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button pasteBtn = UiKit.makeCompactPillButton(c, L.t("URL 붙여넣기", "Paste URL"), false);
        urlHeader.addView(pasteBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams uhLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        uhLp.topMargin = UiKit.dp(c, 4);
        uhLp.bottomMargin = UiKit.dp(c, 4);
        container.addView(urlHeader, uhLp);

        final EditText hostInput = makeStyledInput(
                c, t,
                WebDavPresets.presetPlaceholder(draft.preset),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                draft.host);
        container.addView(hostInput);

        container.addView(UiKit.makeSmallLabel(c, L.t("3) 아이디 (Basic 인증, Bearer 토큰이면 비움)", "3) Username (leave blank for Bearer token)")));
        final EditText userInput = makeStyledInput(
                c, t, L.t("예: alice", "e.g. alice"),
                InputType.TYPE_CLASS_TEXT,
                draft.user);
        container.addView(userInput);

        container.addView(UiKit.makeSmallLabel(c, L.t("4) 앱 비밀번호 또는 Bearer 토큰", "4) App Password or Bearer Token")));
        final EditText secInput = makeStyledInput(
                c, t, L.t("기기 내에만 저장됩니다", "Stored on this device only"),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD,
                draft.secret);
        container.addView(secInput);

        LinearLayout previewWell = t.makeWell(c, 12, 8);
        TextView previewLbl = new TextView(c);
        previewLbl.setText(L.t("연결될 HTTPS 경로 미리보기", "Resolved HTTPS Endpoint Preview"));
        previewLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        previewLbl.setTextColor(t.textMuted);
        previewWell.addView(previewLbl);

        final TextView previewTv = new TextView(c);
        previewTv.setTypeface(Typeface.MONOSPACE);
        previewTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        previewTv.setTextColor(t.accent);
        previewTv.setSingleLine(true);
        previewTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        previewTv.setText(WebDavPresets.previewUrl(draft.preset, draft.host, draft.user));
        previewWell.addView(previewTv);

        LinearLayout.LayoutParams pvLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pvLp.topMargin = UiKit.dp(c, 8);
        container.addView(previewWell, pvLp);

        final TextView feedbackTv = new TextView(c);
        feedbackTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        feedbackTv.setLineSpacing(0f, 1.25f);
        feedbackTv.setPadding(UiKit.dp(c, 12), UiKit.dp(c, 9), UiKit.dp(c, 12), UiKit.dp(c, 9));
        LinearLayout.LayoutParams fbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        fbLp.topMargin = UiKit.dp(c, 8);
        container.addView(feedbackTv, fbLp);
        applyWebDavFeedback(c, t, feedbackTv, draft.feedbackText, draft.feedbackError);

        final Runnable updatePreview = new Runnable() {
            @Override
            public void run() {
                draft.host = hostInput.getText().toString();
                draft.user = userInput.getText().toString();
                draft.secret = secInput.getText().toString();
                previewTv.setText(WebDavPresets.previewUrl(draft.preset, draft.host, draft.user));
                String ph = WebDavPresets.presetPlaceholder(draft.preset);
                hostInput.setHint(ph);
                hostInput.setContentDescription(ph);
                hintTv.setText(WebDavPresets.presetHint(draft.preset));
            }
        };

        TextWatcher previewWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { updatePreview.run(); }
        };
        hostInput.addTextChangedListener(previewWatcher);
        userInput.addTextChangedListener(previewWatcher);
        secInput.addTextChangedListener(previewWatcher);

        presetSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parentView, View view, int pos, long id) {
                draft.preset = presets[pos];
                updatePreview.run();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parentView) {}
        });

        pasteBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String raw = readClipboardText(c);
                if (raw.trim().isEmpty()) {
                    host.toast(L.t("클립보드에 텍스트가 없습니다.", "Clipboard is empty."));
                    return;
                }
                WebDavPresets.ParsedPaste parsed = WebDavPresets.sanitizePastedUrl(raw);
                if (parsed.hostOrBaseUrl.isEmpty()) {
                    host.toast(L.t("유효한 주소를 찾지 못했습니다.", "No valid URL found in clipboard."));
                    return;
                }
                if (!WebDavPresets.PRESET_CUSTOM.equals(parsed.detectedPreset)) {
                    draft.preset = parsed.detectedPreset;
                    presetSpinner.setSelection(WebDavPresets.presetIndex(draft.preset), false);
                }
                hostInput.setText(parsed.hostOrBaseUrl);
                if (!parsed.user.isEmpty()) {
                    userInput.setText(parsed.user);
                }
                if (!parsed.secret.isEmpty()) {
                    secInput.setText(parsed.secret);
                }
                if (WebDavPresets.isQuickConnectUrl(parsed.hostOrBaseUrl)) {
                    WebDavPresets.ErrorInfo qc = WebDavPresets.quickConnectError();
                    draft.feedbackText = qc.message;
                    draft.feedbackError = true;
                } else if (parsed.insecureHttp) {
                    draft.feedbackText = L.t("붙여 넣은 주소가 http://입니다. 보안상 https:// 주소로 바꿔 주세요.", "Pasted URL uses http://. Change it to https:// before connecting.");
                    draft.feedbackError = true;
                } else {
                    draft.feedbackText = L.t("클립보드 주소를 정리해 입력했습니다.", "Pasted and normalized server details.");
                    draft.feedbackError = false;
                }
                applyWebDavFeedback(c, t, feedbackTv, draft.feedbackText, draft.feedbackError);
                updatePreview.run();
            }
        });

        final Button connectBtn = UiKit.makeActionButton(
                c,
                draft.testing ? L.t("연결 확인 중...", "Testing...") : L.t("테스트 및 연결", "Test & Connect"),
                true);
        connectBtn.setEnabled(!draft.testing);
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cbLp.topMargin = UiKit.dp(c, 10);
        connectBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                updatePreview.run();
                if (WebDavPresets.isQuickConnectUrl(draft.host)) {
                    WebDavPresets.ErrorInfo qc = WebDavPresets.quickConnectError();
                    draft.feedbackText = qc.message;
                    draft.feedbackError = true;
                    applyWebDavFeedback(c, t, feedbackTv, draft.feedbackText, true);
                    return;
                }
                final String builtUrl = WebDavPresets.buildUrl(draft.preset, draft.host, draft.user);
                final String cleanUrl;
                try {
                    cleanUrl = WebDavClient.validateBaseUrl(builtUrl);
                } catch (IllegalArgumentException e) {
                    WebDavPresets.ErrorInfo info = WebDavPresets.classifyError(e, 0);
                    draft.feedbackText = info.message;
                    draft.feedbackError = true;
                    applyWebDavFeedback(c, t, feedbackTv, draft.feedbackText, true);
                    return;
                }

                final String userVal = draft.user.trim();
                final String secretVal = draft.secret;
                final String presetVal = draft.preset;
                final Context appCtx = c.getApplicationContext();

                draft.testing = true;
                draft.feedbackText = L.t("서버 연결 확인 중...", "Checking server connection...");
                draft.feedbackError = false;
                connectBtn.setEnabled(false);
                connectBtn.setText(L.t("연결 확인 중...", "Testing..."));
                applyWebDavFeedback(c, t, feedbackTv, draft.feedbackText, false);

                BG_EXEC.execute(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            final int code = new WebDavClient().testConnection(
                                    cleanUrl, WebDavClient.buildAuthHeader(userVal, secretVal));
                            Config.saveWebdavConfig(appCtx, cleanUrl, userVal, secretVal);
                            Config.setWebdavPreset(appCtx, presetVal);
                            Config.setWebdavEnabled(appCtx, true);
                            SinkDispatcher.kickAll(appCtx);
                            MAIN_HANDLER.post(new Runnable() {
                                @Override
                                public void run() {
                                    draft.testing = false;
                                    draft.feedbackText = L.t("연결 완료 (HTTP " + code + "). 자동 동기화를 시작했습니다.", "Connected (HTTP " + code + "). Auto-sync enabled.");
                                    draft.feedbackError = false;
                                    if (!isAlive(c)) {
                                        return;
                                    }
                                    host.toast(L.t("NAS/WebDAV 연결이 완료되었습니다.", "NAS/WebDAV connected."));
                                    if (onStateChanged != null) {
                                        onStateChanged.run();
                                    }
                                }
                            });
                        } catch (final Exception e) {
                            final WebDavPresets.ErrorInfo info = WebDavPresets.classifyError(e, 0);
                            MAIN_HANDLER.post(new Runnable() {
                                @Override
                                public void run() {
                                    draft.testing = false;
                                    draft.feedbackText = info.message;
                                    draft.feedbackError = true;
                                    if (!isAlive(c)) {
                                        return;
                                    }
                                    connectBtn.setEnabled(true);
                                    connectBtn.setText(L.t("테스트 및 연결", "Test & Connect"));
                                    applyWebDavFeedback(c, t, feedbackTv, draft.feedbackText, true);
                                }
                            });
                        }
                    }
                });
            }
        });
        container.addView(connectBtn, cbLp);

        if (!Config.webdavUrl(c).isEmpty()) {
            Button clearBtn = UiKit.makeActionButton(
                    c, L.t("NAS/WebDAV 설정 초기화", "Reset NAS/WebDAV"), false, true);
            LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            clLp.topMargin = UiKit.dp(c, 8);
            clearBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Config.clearWebdav(c);
                    draft.host = "";
                    draft.user = "";
                    draft.secret = "";
                    draft.feedbackText = "";
                    draft.feedbackError = false;
                    host.toast(L.t("NAS/WebDAV 설정을 초기화했습니다.", "NAS/WebDAV settings cleared."));
                    if (onStateChanged != null) {
                        onStateChanged.run();
                    }
                }
            });
            container.addView(clearBtn, clLp);
        }
    }

    private static void applyWebDavFeedback(
            Context c, NaruTheme t, TextView tv, String text, boolean isError) {
        if (text == null || text.trim().isEmpty()) {
            tv.setVisibility(View.GONE);
            return;
        }
        tv.setVisibility(View.VISIBLE);
        tv.setText(text);
        tv.setTextColor(isError ? t.warn : t.accent);
        tv.setBackground(NaruTheme.stroked(
                c,
                isError ? t.warnSoft : t.accentSoft,
                isError ? t.warnStroke : t.accent,
                10,
                1));
    }

    private static LinearLayout makeCloudCard(
            Context c, NaruTheme t, LinearLayout parent, boolean active) {
        LinearLayout outer = new LinearLayout(c);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackground(NaruTheme.stroked(
                c, active ? t.accentSoft : t.tray, active ? t.accent : t.stroke, 20, active ? 2 : 1));
        int bezel = UiKit.dp(c, 4);
        outer.setPadding(bezel, bezel, bezel, bezel);

        LinearLayout inner = new LinearLayout(c);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setBackground(NaruTheme.stroked(
                c, t.card, active ? t.accent : t.stroke, 16, 1));
        inner.setPadding(UiKit.dp(c, 14), UiKit.dp(c, 14), UiKit.dp(c, 14), UiKit.dp(c, 14));
        outer.addView(inner, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(c, 10);
        parent.addView(outer, lp);
        return inner;
    }

    private static String buildSyncHeartbeatLine(Context c, long nowMs) {
        List<String> sinks = new ArrayList<String>();
        if (Config.isDriveConnected(c)) {
            sinks.add("Drive");
        }
        if (Config.isOneDriveConnected(c)) {
            sinks.add("OneDrive");
        }
        if (Config.webdavEnabled(c) && !Config.webdavUrl(c).isEmpty()) {
            sinks.add("WebDAV");
        }
        if (sinks.isEmpty()) {
            return L.t("연결된 저장소 없음 · 아래 '설정 마법사'로 연결하세요", "No storage linked · tap Setup Guide below");
        }
        String joined = TextUtils.join(", ", sinks);
        long lastOk = Math.max(
                Config.lastDriveOkMs(c),
                Math.max(Config.lastOneDriveFlushMs(c), Config.lastWebdavFlushMs(c)));
        String rel;
        if (lastOk <= 0L) {
            rel = L.t("첫 동기화 대기 중", "Waiting for first sync");
        } else {
            long diffMin = Math.max(0L, (nowMs - lastOk) / 60_000L);
            if (diffMin < 1L) {
                rel = L.t("방금 전 동기화", "Synced just now");
            } else if (diffMin < 60L) {
                rel = L.t(diffMin + "분 전 동기화", "Synced " + diffMin + "m ago");
            } else {
                long diffH = diffMin / 60L;
                rel = L.t(diffH + "시간 전 동기화", "Synced " + diffH + "h ago");
            }
        }
        return joined + " · " + rel;
    }

    private static void showPauseSnoozeDialog(final Context c, final Host host) {
        NaruTheme.newAlertDialog(c)
                .setTitle(L.t("수집·전송 일시정지", "Pause Capture & Sync"))
                .setMessage(L.t("1시간 뒤 자동으로 다시 켜거나, 직접 켤 때까지 멈출 수 있습니다. 멈춘 동안 도착한 알림은 저장되지 않습니다.", "Pause for 1 hour with auto-resume, or until you resume manually. Alerts received while paused will not be saved."))
                .setNegativeButton(L.t("취소", "Cancel"), null)
                .setNeutralButton(L.t("직접 켤 때까지", "Until Resumed"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        Config.setPausedWithOptionalSnooze(c, true, 0L);
                        BridgeService.refresh(c);
                        host.refreshTab();
                    }
                })
                .setPositiveButton(L.t("1시간만 일시정지", "Pause 1 Hour"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        Config.setPausedWithOptionalSnooze(c, true, System.currentTimeMillis() + 3600_000L);
                        BridgeService.refresh(c);
                        host.toast(L.t("1시간 뒤 자동으로 재개됩니다.", "Will auto-resume in 1 hour."));
                        host.refreshTab();
                    }
                })
                .show();
    }

    private static void addAiPairingSpotlightCard(
            final Context c, NaruTheme t, final Host host, LinearLayout parent) {
        LinearLayout card = UiKit.makeCard(c, parent);
        boolean paired = Config.aiPairingConfirmed(c);
        boolean keyMismatch = Config.OVR_KEY_MISMATCH.equals(Config.overridesStatus(c));
        String badge = keyMismatch
                ? L.t("키 확인", "KEY WARN")
                : (paired ? L.t("연결됨", "PAIRED") : L.t("연결 대기", "SETUP"));
        LinearLayout body = UiKit.addCollapsibleHeader(
                c,
                card,
                L.t("AI 비서 연결 & NARU_KEY", "AI Assistant Pairing & NARU_KEY"),
                NaruIcons.icon(c, NaruIcons.KEY, keyMismatch ? t.warn : t.accent),
                badge,
                paired && !keyMismatch,
                aiPairingExpanded,
                new UiKit.BoolCallback() {
                    @Override
                    public void onChanged(boolean next) {
                        aiPairingExpanded = next;
                    }
                });

        String key = Config.ensureNaruKey(c);
        String kfp = computeKeyFingerprint(c);
        LinearLayout vault = t.makeWell(c, 14, 12);
        TextView keyTv = new TextView(c);
        keyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        keyTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        keyTv.setFontFeatureSettings("tnum");
        keyTv.setTextColor(t.accent);
        keyTv.setText(L.t("활성 키: ", "Active key: ") + UiKit.maskKeyDisplay(key));
        vault.addView(keyTv);

        if (!kfp.isEmpty()) {
            List<String> retiredRing = Config.getNaruKeyring(c);
            TextView fpTv = new TextView(c);
            fpTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            fpTv.setTypeface(Typeface.MONOSPACE);
            fpTv.setFontFeatureSettings("tnum");
            fpTv.setTextColor(t.textMuted);
            fpTv.setText(retiredRing.isEmpty()
                    ? "kfp " + kfp
                    : "kfp " + kfp + " · " + L.t("이전 키 보관함: " + retiredRing.size() + "개", "Previous keys: " + retiredRing.size()));
            LinearLayout.LayoutParams fpLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            fpLp.topMargin = UiKit.dp(c, 4);
            vault.addView(fpTv, fpLp);
        }
        body.addView(vault);

        UiKit.addWarningBanner(c, body,
                L.t("키를 잃어버리면 기존 암호문을 복호화하거나 복구할 수 없습니다. 비밀키는 아래 안내문에 포함되지 않습니다.", "Naru cannot recover a lost key. Your secret key is never embedded in the prompt below."));

        LinearLayout keyRow = new LinearLayout(c);
        keyRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams krLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        krLp.topMargin = UiKit.dp(c, 4);

        Button copyBtn = UiKit.makeActionButton(c, L.t("키 복사", "Copy Key"), true, false, 8);
        copyBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                UiKit.copyNaruKeyToClipboard(c);
            }
        });
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = UiKit.dp(c, 8);
        keyRow.addView(copyBtn, lp1);

        Button revealBtn = UiKit.makeActionButton(c, L.t("보기", "Reveal"), false, false, 8);
        revealBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showRevealKeyDialog(c);
            }
        });
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp2.rightMargin = UiKit.dp(c, 8);
        keyRow.addView(revealBtn, lp2);

        Button importBtn = UiKit.makeActionButton(c, L.t("가져오기", "Import"), false, false, 8);
        importBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showImportKeyDialog(c, host);
            }
        });
        keyRow.addView(importBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(keyRow, krLp);

        Button genBtn = UiKit.makeActionButton(c, L.t("새 키 생성", "New Key"), false, false, 8);
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        gLp.topMargin = UiKit.dp(c, 8);
        genBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmRegenerateKey(c, host);
            }
        });
        body.addView(genBtn, gLp);

        List<String> ringKeys = Config.getNaruKeyring(c);
        if (!ringKeys.isEmpty()) {
            Button autoRekeyBtn = UiKit.makeActionButton(c, L.t("클라우드 자동 재암호화 및 이전 키 파기", "Re-encrypt Cloud & Purge Old Keys"), true, false, 8);
            LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            arLp.topMargin = UiKit.dp(c, 8);
            autoRekeyBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    ArchiveRekeyTask.runWithProgressDialog(c, host);
                }
            });
            body.addView(autoRekeyBtn, arLp);

            LinearLayout leakRow = new LinearLayout(c);
            leakRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams lrLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lrLp.topMargin = UiKit.dp(c, 8);

            Button purgeBtn = UiKit.makeActionButton(c, L.t("이전 키 영구 파기", "Purge Old Keys"), false, true, 8);
            purgeBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmPurgeKeyring(c, host);
                }
            });
            LinearLayout.LayoutParams lk1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lk1.rightMargin = UiKit.dp(c, 8);
            leakRow.addView(purgeBtn, lk1);

            Button histBtn = UiKit.makeActionButton(c, L.t("이전 키 복구", "History & Restore"), false, false, 8);
            histBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showKeyHistoryDialog(c, host);
                }
            });
            leakRow.addView(histBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            body.addView(leakRow, lrLp);
        }

        addSubtleDivider(c, t, body);

        body.addView(UiKit.makeSmallLabel(
                c, L.t("AI 비서 연결 안내문 미리보기 (비밀키 미포함)", "AI Setup Prompt Preview (no secret key)")));
        body.addView(makePromptPreviewWell(c, t, buildAiOnboardingPrompt(c), 128));
        body.addView(UiKit.makeSmallLabel(
                c,
                L.t("PC·맥·서버에서 클라우드 폴더와 Python을 실행할 수 있는 AI 에이전트(Codex, Gemini CLI, Cursor 등)에 붙여 넣으세요. 일반 스마트폰 웹 채팅창은 폴더를 직접 읽지 못합니다. 새 AI 규칙을 즉시 받아오려면 '지금 동기화'를 누르세요.",
                    "Paste into a desktop or server AI agent with cloud-folder and Python access (Codex, Gemini CLI, Cursor, local agents). Standard mobile web chats cannot read synced folders. Tap Sync Now anytime to pull new AI rules immediately.")));

        LinearLayout pRow = new LinearLayout(c);
        pRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pLp.topMargin = UiKit.dp(c, 8);

        Button copyPromptBtn = UiKit.makeActionButton(c, L.t("안내문 복사", "Copy Prompt"), false, false, 8);
        copyPromptBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyAiPrompt(c, host);
                host.refreshTab();
            }
        });
        LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        cpLp.rightMargin = UiKit.dp(c, 8);
        pRow.addView(copyPromptBtn, cpLp);

        Button shareBtn = UiKit.makeActionButton(c, L.t("공유", "Share"), false, false, 8);
        shareBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                shareAiPrompt(c, host);
                host.refreshTab();
            }
        });
        pRow.addView(shareBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(pRow, pLp);
    }

    private static void addPermissionsCard(
            final Context c, NaruTheme t, final Host host, LinearLayout parent) {
        LinearLayout card = UiKit.makeCard(c, parent);
        boolean notiListenerOk = host.isNotificationListenerEnabled();
        LinearLayout body = UiKit.addCollapsibleHeader(
                c,
                card,
                L.t("권한 설정", "Permissions"),
                NaruIcons.icon(c, NaruIcons.SHIELD, notiListenerOk ? t.accent : t.warn),
                notiListenerOk ? L.t("허용됨", "OK") : L.t("확인 필요", "ACTION"),
                notiListenerOk,
                permissionsExpanded,
                new UiKit.BoolCallback() {
                    @Override
                    public void onChanged(boolean next) {
                        permissionsExpanded = next;
                    }
                });

        UiKit.addPermissionRow(c, body,
                L.t("알림 접근 권한", "Notification Access"),
                notiListenerOk ? L.t("허용됨", "Granted") : L.t("필요 (수집 핵심)", "Required"),
                notiListenerOk,
                notiListenerOk ? L.t("설정", "Manage") : L.t("설정 열기", "Grant"),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        openNotificationAccessWithFallback(c, host);
                    }
                });

        if (!notiListenerOk) {
            Button restrictedBtn = UiKit.makeActionButton(
                    c, L.t("앱 정보 열기 (제한된 설정 허용)", "Open App Info (Restricted Settings)"), false);
            LinearLayout.LayoutParams rbLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rbLp.bottomMargin = UiKit.dp(c, 8);
            restrictedBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openAppInfoSettings(c, host);
                }
            });
            body.addView(restrictedBtn, rbLp);
        }

        boolean batteryOk = host.isBatteryOptimizationIgnored();
        UiKit.addPermissionRow(c, body,
                L.t("배터리 최적화 예외", "Battery Unrestricted"),
                batteryOk ? L.t("허용됨", "Granted") : L.t("권장 (백그라운드 유지)", "Recommended"),
                batteryOk,
                batteryOk ? L.t("확인", "Check") : L.t("예외 허용", "Allow"),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        host.requestBatteryExemption();
                    }
                });

        Button oneUiBatBtn = UiKit.makeActionButton(c, L.t("One UI 배터리 설정 열기", "Open One UI Battery Settings"), false);
        LinearLayout.LayoutParams obLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        obLp.bottomMargin = UiKit.dp(c, 8);
        oneUiBatBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openOneUiBatterySettings(c, host);
            }
        });
        body.addView(oneUiBatBtn, obLp);

        if (Build.VERSION.SDK_INT >= 33) {
            boolean postNotiOk = c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
            UiKit.addPermissionRow(c, body,
                    L.t("상태 알림 권한 (Android 13+)", "Status Notifications (Android 13+)"),
                    postNotiOk ? L.t("허용됨", "Granted") : L.t("권장 (빠른 버튼)", "Recommended"),
                    postNotiOk,
                    postNotiOk ? L.t("확인", "Check") : L.t("권한 요청", "Allow"),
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
            UiKit.addPermissionRow(c, body,
                    L.t("SMS 수신 권한 (full 전용)", "SMS Permission (Full only)"),
                    smsPermOk ? L.t("허용됨", "Granted") : L.t("선택", "Optional"),
                    smsPermOk,
                    smsPermOk ? L.t("확인", "Check") : L.t("SMS 권한", "Grant"),
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            host.requestSmsPermission();
                        }
                    });

            UiKit.addSwitchRow(c, body, L.t("SMS 수집 사용", "Capture SMS"), Config.rawSmsEnabled(c), true,
                    new CompoundButton.OnCheckedChangeListener() {
                        @Override
                        public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                            Config.setSmsEnabled(c, isChecked);
                        }
                    });
        }

        UiKit.addSwitchRow(c, body, L.t("앱 알림 수집 사용", "Capture App Notifications"), Config.notiEnabled(c), true,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        Config.setNotiEnabled(c, isChecked);
                    }
                });
    }

    static EditText makeStyledInput(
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

    private static void addSubtleDivider(Context c, NaruTheme t, LinearLayout container) {
        View div = new View(c);
        div.setBackgroundColor(t.stroke);
        LinearLayout.LayoutParams dvLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(c, 1));
        dvLp.topMargin = UiKit.dp(c, 10);
        dvLp.bottomMargin = UiKit.dp(c, 4);
        container.addView(div, dvLp);
    }

    private static void addOAuthAdvancedControls(
            final Context c,
            final NaruTheme t,
            LinearLayout container,
            final EditText cidInput,
            final EditText secretInput) {
        TextView cidLabel = UiKit.makeSmallLabel(c, L.t("Custom OAuth Client ID (내장값 없을 때 필수)", "Custom OAuth Client ID (required if built-in is empty)"));
        cidLabel.setLabelFor(View.generateViewId());
        cidInput.setId(cidLabel.getLabelFor());
        container.addView(cidLabel);
        container.addView(cidInput);

        TextView secretLabel = UiKit.makeSmallLabel(c, L.t("선택 OAuth Client Secret (Desktop 클라이언트용)", "Optional OAuth Client Secret (Desktop only)"));
        secretLabel.setLabelFor(View.generateViewId());
        secretInput.setId(secretLabel.getLabelFor());
        container.addView(secretLabel);
        container.addView(secretInput);

        container.addView(UiKit.makeSmallLabel(c, L.t("OAuth 리디렉션 방식", "OAuth Redirect Mode")));
        final String[] modes = new String[]{
                OAuthPkce.REDIRECT_MODE_LOOPBACK,
                OAuthPkce.REDIRECT_MODE_CUSTOM,
                OAuthPkce.REDIRECT_MODE_REVERSE
        };
        final String effectiveCid = Config.effectiveClientId(c);
        final boolean reverseSupported = isReverseRedirectSupported(c, effectiveCid);
        String reverseLabel = reverseSupported
                ? "Reverse Client ID (com.googleusercontent.apps.*)"
                : L.t("Reverse Client ID (미지원, loopback/custom 권장)", "Reverse Client ID (unsupported, use loopback/custom)");

        Spinner modeSpinner = t.makeThemedSpinner(
                c,
                new String[]{
                        L.t("로컬 루프백 (Desktop OAuth용)", "Local Loopback (Desktop OAuth)"),
                        L.t("커스텀 스킴 (Android OAuth용)", "Custom Scheme (Android OAuth)"),
                        reverseLabel
                },
                L.t("OAuth 리디렉션 방식 선택", "Select OAuth Redirect Mode"));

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
        reverseWarn.setText(L.t("사전 빌드 APK에는 com.googleusercontent.apps.* 스킴이 등록되어 있지 않습니다. 로컬 루프백 또는 커스텀 스킴을 선택하세요.", "Custom builds without the reverse scheme should use Local Loopback or Custom Scheme."));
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

    private static void addSafSection(
            final Context c, NaruTheme t, final Host host, LinearLayout parent) {
        LinearLayout card = UiKit.makeCard(c, parent);
        boolean expanded = host.isSafExpanded();
        boolean audioOn = Config.audioEnabled(c);
        LinearLayout body = UiKit.addCollapsibleHeader(
                c,
                card,
                L.t("녹음 백업 (SAF)", "Recording Backup (SAF)"),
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

        UiKit.addSwitchRow(c, body, L.t("녹음 백업 사용 (기본 OFF)", "Enable Recording Backup (default OFF)"), audioOn, true,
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
                    L.t("SAF 폴더 읽기 권한이 시스템에서 해제되었습니다. 녹음 폴더를 다시 선택하세요.", "Folder read permission was revoked. Re-select the recording folder."));
        }

        LinearLayout infoWell = t.makeWell(c, 12, 10);
        final TextView info = new TextView(c);
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        info.setTextColor(t.textSecondary);
        info.setFontFeatureSettings("tnum");
        if (treeUri.isEmpty()) {
            info.setText(L.t("선택된 폴더 없음 (선택한 폴더의 신규 녹음만 단방향 업로드)", "No folder selected (one-way backup for new recordings only)"));
        } else {
            info.setText(L.t("폴더: ", "Folder: ") + (label.isEmpty() ? treeUri : label)
                    + L.t("\n기준 시각: ", "\nSince: ") + UiKit.formatDateTime(sinceMs)
                    + L.t("\n업로드 대기: -", "\nPending: -"));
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
                            info.setText(L.t("폴더: ", "Folder: ") + (label.isEmpty() ? treeUri : label)
                                    + L.t("\n기준 시각: ", "\nSince: ") + UiKit.formatDateTime(sinceMs)
                                    + L.t("\n업로드 대기: " + pendingAudio + "건", "\nPending: " + pendingAudio));
                        }
                    });
                }
            });
        }
        infoWell.addView(info);
        body.addView(infoWell);

        Button pickBtn = UiKit.makeActionButton(c, L.t("녹음 폴더 선택 (SAF)", "Select Recording Folder (SAF)"), false);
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
                L.t("보안 & 개인정보", "Security & Privacy"),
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
                    L.t("평문 모드 활성화됨: 클라우드에 평문(마스킹 강제)으로 저장됩니다. 민감정보 마스킹이 잠금 상태입니다.", "Plaintext mode active: logs stored unencrypted with mandatory masking locked ON."));
        }

        UiKit.addSwitchRow(c, body, L.t("텍스트 암호화 (AES-256-GCM)", "Encrypt Text Logs (AES-256-GCM)"), encText, true,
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

        UiKit.addSwitchRow(c, body, L.t("녹음 파일 암호화 (.m4a.naru)", "Encrypt Audio Files (.m4a.naru)"), Config.encryptAudio(c), true,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        Config.setEncryptAudio(c, isChecked);
                    }
                });

        UiKit.addSwitchRow(c, body,
                encText ? L.t("민감정보 마스킹 (OTP/카드/계좌/주민번호)", "Mask Sensitive Data (OTP/card/account/ID)") : L.t("민감정보 마스킹 (평문 모드 강제 ON)", "Mask Sensitive Data (locked ON)"),
                Config.maskSensitive(c),
                encText,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        Config.setMaskSensitive(c, isChecked);
                    }
                });

        Set<String> excluded = Config.excludedApps(c);
        body.addView(UiKit.makeSmallLabel(c, L.t("현재 제외 앱: " + excluded.size() + "개", "Excluded apps: " + excluded.size())));

        Button exclBtn = UiKit.makeActionButton(c, L.t("제외 앱 선택", "Select Excluded Apps"), false);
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
                L.t("웹훅 연동 (선택 사항)", "Webhooks (Optional)"),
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
                L.t("외부 전송 경고: 웹훅은 외부 서버로 평문(강제 마스킹 적용)으로 전송됩니다. 개인 저장만 원하면 꺼 두세요.", "Warning: webhooks send masked plaintext to an external URL. Keep OFF for private storage only."));

        UiKit.addSwitchRow(c, body, L.t("웹훅 사용 (기본 OFF)", "Enable Webhooks (default OFF)"), whOn, true,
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
                                            if (!isAlive(c)) {
                                                return;
                                            }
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

        body.addView(UiKit.makeSmallLabel(c, L.t("프리셋 (5-10초 요약 묶음)", "Preset (5-10s batching)")));
        final WebhookClient.WebhookPreset[] presets = new WebhookClient.WebhookPreset[]{
                WebhookClient.WebhookPreset.STANDARD,
                WebhookClient.WebhookPreset.DISCORD,
                WebhookClient.WebhookPreset.SLACK
        };
        Spinner presetSpinner = t.makeThemedSpinner(
                c,
                new String[]{"Standard Naru JSON", "Discord", "Slack"},
                L.t("웹훅 프리셋 선택", "Select Webhook Preset"));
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

        TextView urlLabel = UiKit.makeSmallLabel(c, L.t("웹훅 URL (https:// 또는 로컬 루프백 http://127.0.0.1)", "Webhook URL (https:// or loopback http://127.0.0.1)"));
        int urlId = View.generateViewId();
        urlLabel.setLabelFor(urlId);
        body.addView(urlLabel);
        final EditText urlInput = makeStyledInput(c, t, "https://...",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                draftWebhookUrl != null ? draftWebhookUrl : Config.webhookUrl(c));
        urlInput.setId(urlId);
        urlInput.setContentDescription(L.t("웹훅 URL 입력", "Enter Webhook URL"));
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

        Button saveUrlBtn = UiKit.makeActionButton(c, L.t("URL 저장", "Save URL"), false);
        saveUrlBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String rawUrl = urlInput.getText().toString().trim();
                if (rawUrl.isEmpty()) {
                    if (Config.webhookEnabled(c)) {
                        String msg = L.t("웹훅 사용 중에는 유효한 URL을 입력해야 합니다.", "Enter a valid URL while webhooks are enabled.");
                        urlErrBanner.setText(msg);
                        urlErrBanner.setVisibility(View.VISIBLE);
                        host.toast(msg);
                        return;
                    }
                    Config.setWebhookUrl(c, "");
                    draftWebhookUrl = null;
                    urlErrBanner.setVisibility(View.GONE);
                    host.toast(L.t("웹훅 URL이 비워졌습니다.", "Webhook URL cleared."));
                    return;
                }
                try {
                    String validated = WebhookClient.validateWebhookUrl(rawUrl);
                    Config.setWebhookUrl(c, validated);
                    draftWebhookUrl = null;
                    urlErrBanner.setVisibility(View.GONE);
                    host.toast(L.t("웹훅 URL 저장됨", "Webhook URL saved"));
                    SinkDispatcher.kickAll(c);
                } catch (IllegalArgumentException e) {
                    String msg = localizedWebhookError(e.getMessage());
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

        Button testBtn = UiKit.makeActionButton(c, L.t("웹훅 테스트", "Test Webhook"), true);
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
                    String msg = localizedWebhookError(e.getMessage());
                    urlErrBanner.setText(msg);
                    urlErrBanner.setVisibility(View.VISIBLE);
                    host.toast(msg);
                }
            }
        });
        urlBtnRow.addView(testBtn, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(urlBtnRow, uLp);

        body.addView(UiKit.makeSmallLabel(c, L.t("태그 필터 (체크 없으면 전체 전송)", "Tag filter (none checked = all)")));
        addWebhookTagCheckboxes(c, t, body);

        body.addView(UiKit.makeSmallLabel(c, L.t("앱 필터 (체크 없으면 전체 전송)", "App filter (none checked = all)")));
        addWebhookAppCheckboxes(c, t, host, body);
    }

    private static String localizedWebhookError(String raw) {
        if (raw == null) {
            return L.t("유효하지 않은 웹훅 URL입니다.", "Invalid webhook URL.");
        }
        if (raw.contains("empty")) {
            return L.t("웹훅 URL을 입력하세요.", "Enter a webhook URL.");
        }
        if (raw.contains("loopback")) {
            return L.t("http:// URL은 로컬 루프백(127.0.0.1/localhost)만 허용됩니다.", "Plain http:// is allowed only for loopback (127.0.0.1/localhost).");
        }
        if (raw.contains("scheme")) {
            return L.t("지원하지 않는 URL 스킴입니다 (https:// 필수).", "Unsupported URL scheme (https:// required).");
        }
        if (raw.contains("missing host")) {
            return L.t("URL에 호스트 주소가 없습니다.", "Webhook URL is missing a host.");
        }
        return L.t("웹훅 URL 형식이 올바르지 않습니다.", "Malformed webhook URL.");
    }

    private static void addWebhookTagCheckboxes(final Context c, NaruTheme t, LinearLayout body) {
        final Set<String> selected = new LinkedHashSet<String>(Config.webhookTagFilters(c));
        List<String> tags = new ArrayList<String>(EventRules.DEFAULT_TAGS);
        tags.remove("ignore");
        tags.add("unclassified");

        Set<String> customSet = new LinkedHashSet<String>(discoverCustomTags(c));
        for (String saved : selected) {
            if (isCustomTag(saved)) {
                customSet.add(saved);
            }
        }
        List<String> customSorted = new ArrayList<String>(customSet);
        Collections.sort(customSorted);
        tags.addAll(customSorted);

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
                        if (!isAlive(c)) {
                            return;
                        }
                        listHost.removeAllViews();
                        if (candidates.isEmpty()) {
                            listHost.addView(UiKit.makeSmallLabel(
                                    c, L.t("수신된 앱 이력이 아직 없습니다 (전체 허용 상태).", "No seen apps yet (all allowed).")));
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

        Button pickAppsBtn = UiKit.makeActionButton(c, L.t("설치된 앱에서 필터 추가", "Pick From Installed Apps"), false);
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
        UiKit.addCardTitle(c, card, L.t("진단 및 백업", "Diagnostics & Backup"), NaruIcons.icon(c, NaruIcons.SHIELD, t.textSecondary));

        Button healthBtn = UiKit.makeActionButton(c, L.t("상태 진단 복사 (JSON)", "Copy Diagnostics (JSON)"), false);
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
                                host.toast(L.t("상태 진단 JSON을 클립보드에 복사했습니다.", "Diagnostic JSON copied to clipboard."));
                            }
                        });
                    }
                });
            }
        });
        card.addView(healthBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        card.addView(UiKit.makeSmallLabel(
                c, L.t("비밀값(OAuth 토큰, NARU_KEY, 웹훅 URL)을 제외한 설정과 직접 규칙만 JSON으로 내보냅니다.", "Exports non-secret settings and local rules as JSON (no tokens, keys, or URLs).")));

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = UiKit.dp(c, 4);

        Button exportBtn = UiKit.makeActionButton(c, L.t("설정·규칙 내보내기", "Export"), false, false, 8);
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

        Button importBtn = UiKit.makeActionButton(c, L.t("설정·규칙 가져오기", "Import"), false, false, 8);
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
                                .setTitle(L.t("설정·규칙 JSON (복사됨)", "Settings & Rules JSON (copied)"))
                                .setView(viewer)
                                .setNegativeButton(L.t("닫기", "Close"), null)
                                .setPositiveButton(L.t("다시 복사", "Copy Again"), new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface dialog, int which) {
                                        copyPlainText(c, "naru_settings", json);
                                        host.toast(L.t("설정·규칙 JSON을 클립보드에 복사했습니다.", "Settings & rules JSON copied."));
                                    }
                                })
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
                .setTitle(L.t("설정·규칙 가져오기 (JSON)", "Import Settings & Rules (JSON)"))
                .setView(input)
                .setNegativeButton(L.t("취소", "Cancel"), null)
                .setPositiveButton(L.t("가져오기", "Import"), new DialogInterface.OnClickListener() {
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
                                            host.toast(L.t("설정·규칙 " + applied + "건을 반영했습니다.", "Imported " + applied + " item(s)."));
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
                                            host.toast(L.t("가져오기 실패: ", "Import failed: ") + e.getMessage());
                                        }
                                    });
                                }
                            }
                        });
                    }
                })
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
                .setTitle(L.t("Google Drive 연결 해제", "Disconnect Google Drive"))
                .setMessage(L.t("기기 내 OAuth 연결 토큰을 삭제합니다. Drive에 이미 저장된 파일은 유지됩니다.", "Removes local OAuth tokens. Files already stored in Drive are kept."))
                .setNegativeButton(L.t("취소", "Cancel"), null)
                .setPositiveButton(L.t("해제", "Disconnect"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        clearDrafts();
                        Config.disconnectDrive(c);
                        BridgeService.refresh(c);
                        host.onDriveDisconnected();
                        host.refreshTab();
                    }
                })
                .show();
    }

    private static String buildRekeyPrompt(Context c) {
        boolean gd = Config.isDriveConnected(c);
        boolean od = Config.isOneDriveConnected(c);
        boolean wd = Config.webdavActive(c);
        int count = (gd ? 1 : 0) + (od ? 1 : 0) + (wd ? 1 : 0);
        String rootHint = (count == 1 && od) ? "<OneDrive_AppFolder>"
                : (count == 1) ? "./Naru_Archive"
                : "<archive_root>";
        return L.t("Naru 암호화 키 교체 후 과거 기록·녹음·규칙을 새 키로 재암호화해 줘(이 메시지에는 키 값을 포함하지 않음).\n1) 비밀금고(Secrets)에 새 키는 NARU_KEY로, 이전 키는 NARU_OLD_KEY(또는 NARU_KEYRING)로 등록해 두었어.\n2) 먼저 `python3 tools/naru_read.py rekey --root " + rootHint + " --replace-files --dry-run --agent`로 대상 파일 수를 확인해 줘.\n3) 이상 없으면 `python3 tools/naru_read.py rekey --root " + rootHint + " --replace-files --agent`를 실행해 모든 과거 기록·녹음·규칙을 새 키로 재암호화하고 구 파일을 교체해 줘.\n4) 결과에서 `verified_new_key_only: true`를 확인한 뒤, 비밀금고에서 이전 키를 삭제하고 폰의 '이전 키 영구 파기'와 클라우드 휴지통·버전 기록 비우기를 안내해 줘.", "Re-encrypt my existing Naru archive under the new encryption key (this message contains no secret keys).\n1) I stored the new key in Secrets as NARU_KEY and the old key(s) as NARU_OLD_KEY (or NARU_KEYRING).\n2) First preview with `python3 tools/naru_read.py rekey --root " + rootHint + " --replace-files --dry-run --agent`.\n3) Then run `python3 tools/naru_read.py rekey --root " + rootHint + " --replace-files --agent` to re-encrypt every past event log, recording, and rule file and replace old files.\n4) Confirm `verified_new_key_only: true`, then remind me to delete the old key from Secrets, tap 'Purge Old Keys' on the phone, and empty cloud Trash/version history.");
    }

    private static void confirmPurgeKeyring(final Context c, final Host host) {
        int count = Config.getNaruKeyring(c).size();
        NaruTheme.newAlertDialog(c)
                .setTitle(L.t("이전 키 영구 파기", "Purge Old Keys"))
                .setMessage(L.t("보관 중인 이전 키 " + count + "개를 폰에서 완전히 삭제합니다. 아직 새 키로 재암호화하지 않은 과거 파일이 있다면 다시는 열 수 없습니다. 삭제하시겠습니까?", "Permanently erase " + count + " archived old key(s) from this phone. Any past files not yet re-encrypted will become permanently unreadable. Continue?"))
                .setNegativeButton(L.t("취소", "Cancel"), null)
                .setPositiveButton(L.t("영구 파기", "Purge"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        int removed = Config.purgeNaruKeyring(c);
                        host.toast(L.t("이전 키 " + removed + "개를 영구 파기했습니다.", "Permanently purged " + removed + " old key(s)."));
                        host.refreshTab();
                    }
                })
                .show();
    }

    private static void confirmRegenerateKey(final Context c, final Host host) {
        boolean hasCloud = Config.anyCloudConfigured(c);
        AlertDialog.Builder b = NaruTheme.newAlertDialog(c)
                .setTitle(L.t("새 NARU_KEY 생성", "Generate New NARU_KEY"))
                .setMessage(hasCloud
                        ? L.t("AI나 PC 도움 없이 나루 앱이 직접 기기 대기열과 연결된 클라우드의 모든 과거 기록·녹음·규칙을 새 키로 재암호화하고, 이전 파일과 이전 키를 자동으로 삭제합니다. 원격 규칙은 즉시 새 키만 신뢰합니다. 계속할까요?", "Naru will directly re-encrypt your local queue and all connected cloud logs, recordings, and rules under the new key without needing an AI or PC, then permanently delete old objects and purge the old key. Continue?")
                        : L.t("새 키를 생성하고 기기 내부 대기열을 즉시 새 키로 재암호화합니다. 이전 키는 오프라인 백업 재암호화용으로만 임시 보관됩니다. 계속할까요?", "Generates a new key and immediately re-encrypts the local queue. The old key stays temporarily for offline backup re-encryption. Continue?"))
                .setNegativeButton(L.t("취소", "Cancel"), null);
        if (hasCloud) {
            b.setNeutralButton(L.t("새 키만 생성", "Key Only"), new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    Config.regenerateNaruKey(c);
                    BG_EXEC.execute(() -> {
                        try { OutboxStore.get(c.getApplicationContext()).rekeyLocalEncryptedState(Config.getAllKeySets(c.getApplicationContext()), Config.getKeySet(c.getApplicationContext())); } catch (Exception ignored) {}
                    });
                    host.toast(L.t("새 NARU_KEY 적용 완료. 클라우드 재암호화를 진행하세요.", "New NARU_KEY active. Run cloud re-encryption when ready."));
                    host.refreshTab();
                }
            });
            b.setPositiveButton(L.t("생성 및 자동 재암호화", "Rotate & Re-encrypt"), new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    Config.regenerateNaruKey(c);
                    ArchiveRekeyTask.runWithProgressDialog(c, host);
                }
            });
        } else {
            b.setPositiveButton(L.t("생성", "Generate"), new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    Config.regenerateNaruKey(c);
                    BG_EXEC.execute(() -> {
                        try { OutboxStore.get(c.getApplicationContext()).rekeyLocalEncryptedState(Config.getAllKeySets(c.getApplicationContext()), Config.getKeySet(c.getApplicationContext())); } catch (Exception ignored) {}
                    });
                    host.toast(L.t("새 NARU_KEY 생성 완료.", "New NARU_KEY active."));
                    host.refreshTab();
                }
            });
        }
        b.show();
    }

    static void showKeyHistoryDialog(final Context c, final Host host) {
        final List<String> ring = Config.getNaruKeyring(c);
        if (ring.isEmpty()) {
            host.toast(L.t("보관된 이전 키가 없습니다.", "No archived previous keys."));
            return;
        }
        String[] labels = new String[ring.size()];
        for (int i = 0; i < ring.size(); i++) {
            String fp = "";
            try {
                fp = PhoneOverridesCodec.keyFingerprint(Crypto.parseKey(ring.get(i)));
            } catch (Exception ignored) {
            }
            labels[i] = L.t("이전 키 #" + (i + 1) + " · kfp " + fp + " (복구)", "Key #" + (i + 1) + " · kfp " + fp + " (Restore)");
        }
        AlertDialog dialog = NaruTheme.newAlertDialog(c)
                .setTitle(L.t("이전 키 보관함 (" + ring.size() + "개)", "Previous Keys (" + ring.size() + ")"))
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which >= 0 && which < ring.size()) {
                            Config.setNaruKey(c, ring.get(which));
                            host.toast(L.t("선택한 키를 활성 키로 복구했습니다 (기존 키는 보관함에 유지).", "Restored selected key as active (previous key kept in history)."));
                            host.refreshTab();
                        }
                    }
                })
                .setNegativeButton(L.t("닫기", "Close"), null)
                .setPositiveButton(L.t("묶음 복사", "Copy Keyring"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        UiKit.copySensitiveToClipboard(c, "NARU_KEYRING", Config.getNaruKeyringCsv(c), L.t("NARU_KEYRING을 복사했습니다 (60초 후 자동 삭제).", "NARU_KEYRING copied (auto-clears in 60s)."));
                    }
                })
                .create();
        UiKit.applySecureFlag(dialog);
        dialog.show();
    }

    static void showRevealKeyDialog(final Context c) {
        NaruTheme t = NaruTheme.of(c);
        final String key = Config.ensureNaruKey(c);
        TextView tv = new TextView(NaruTheme.themedContext(c));
        tv.setText(key);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTextColor(t.text);
        tv.setTextIsSelectable(true);
        int pad = UiKit.dp(c, 16);
        tv.setPadding(pad, UiKit.dp(c, 12), pad, UiKit.dp(c, 12));

        AlertDialog dialog = NaruTheme.newAlertDialog(c)
                .setTitle(L.t("NARU_KEY 원본 보기", "Reveal NARU_KEY"))
                .setMessage(L.t("화면 캡처가 차단된 보안 창입니다. 안전한 비밀금고에만 보관하세요.", "Screen capture is blocked. Store this key only in your secure vault."))
                .setView(tv)
                .setNegativeButton(L.t("닫기", "Close"), null)
                .setPositiveButton(L.t("키 복사", "Copy Key"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        UiKit.copyNaruKeyToClipboard(c);
                    }
                })
                .create();
        UiKit.applySecureFlag(dialog);
        dialog.show();
    }

    static void showImportKeyDialog(final Context c, final Host host) {
        NaruTheme t = NaruTheme.of(c);
        final EditText input = new EditText(NaruTheme.themedContext(c));
        input.setSingleLine(true);
        input.setTextColor(t.text);
        input.setHintTextColor(t.textMuted);
        input.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setHint("naru1_...");
        input.setContentDescription(L.t("NARU_KEY 암호화 키 입력", "Enter NARU_KEY"));
        int pad = UiKit.dp(c, 16);
        input.setPadding(pad, UiKit.dp(c, 12), pad, UiKit.dp(c, 12));
        AlertDialog dialog = NaruTheme.newAlertDialog(c)
                .setTitle(L.t("NARU_KEY 가져오기", "Import NARU_KEY"))
                .setView(input)
                .setNegativeButton(L.t("취소", "Cancel"), null)
                .setPositiveButton(L.t("적용", "Apply"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        try {
                            Config.setNaruKey(c, input.getText().toString());
                            host.toast(L.t("NARU_KEY를 적용했습니다.", "NARU_KEY updated."));
                            host.refreshTab();
                        } catch (IllegalArgumentException e) {
                            host.toast(L.t("잘못된 키 형식: ", "Invalid key format: ") + e.getMessage());
                        }
                    }
                })
                .create();
        UiKit.applySecureFlag(dialog);
        dialog.show();
    }

    private static void confirmPlaintextTextMode(final Context c, final Host host) {
        NaruTheme.newAlertDialog(c)
                .setTitle(L.t("평문 모드 전환 경고", "Plaintext Mode Warning"))
                .setMessage(L.t("텍스트 암호화를 끄면 클라우드에 평문으로 저장됩니다. OTP/카드/계좌/주민번호 마스킹은 강제로 켜집니다. 계속 진행하시겠습니까?", "Turning off encryption stores masked plaintext logs in the cloud. Continue?"))
                .setNegativeButton(L.t("취소", "Cancel"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        host.refreshTab();
                    }
                })
                .setPositiveButton(L.t("평문 모드 켜기", "Enable Plaintext"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        Config.setEncryptText(c, false);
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
