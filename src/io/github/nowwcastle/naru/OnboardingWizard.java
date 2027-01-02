package io.github.nowwcastle.naru;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.lang.ref.WeakReference;

/**
 * Full-width guided 3-step onboarding wizard Dialog (max 560dp wide, rotate-safe).
 * Reuses SettingsTab helpers for WebDAV presets/paste, OAuth PKCE, Restricted Settings,
 * key vault dialogs, and AI pairing prompt.
 */
final class OnboardingWizard {

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private static boolean autoTriggeredThisProcess = false;
    private static boolean showing = false;
    private static int currentStep = 0; // 0, 1, 2
    private static String selectedCloud = "gdrive"; // gdrive | onedrive | webdav
    private static boolean gdriveAdvExpanded = false;
    private static boolean onedriveAdvExpanded = false;
    private static boolean keyCopied = false;
    private static boolean attemptedNotiAccess = false;
    private static boolean restrictedGuideExpanded = false;
    private static boolean optPermsExpanded = false;
    private static boolean step2WasCloudConnected = false;
    private static boolean step2JustConnectedBanner = false;
    private static String oauthBannerText = "";
    private static boolean oauthBannerError = false;
    private static SettingsTab.WebDavDraft wdDraft;

    private static WeakReference<Dialog> activeDialogRef;
    private static WeakReference<Context> activeCtxRef;
    private static WeakReference<SettingsTab.Host> activeHostRef;

    private OnboardingWizard() {}

    static boolean isGdriveAdvExpanded() { return gdriveAdvExpanded; }
    static void setGdriveAdvExpanded(boolean expanded) { gdriveAdvExpanded = expanded; }
    static boolean isOnedriveAdvExpanded() { return onedriveAdvExpanded; }
    static void setOnedriveAdvExpanded(boolean expanded) { onedriveAdvExpanded = expanded; }

    static void clearTransientSecrets() {
        if (wdDraft != null) {
            wdDraft.secret = "";
        }
    }

    static int readinessCount(Context c, SettingsTab.Host host) {
        int done = 0;
        if (host != null && host.isNotificationListenerEnabled()) {
            done++;
        }
        if (Config.anyCloudConfigured(c)) {
            done++;
        }
        if (Config.aiPairingConfirmed(c)) {
            done++;
        }
        return done;
    }

    static boolean isReady3of3(Context c, SettingsTab.Host host) {
        return readinessCount(c, host) == 3;
    }

    private static int firstIncompleteStep(Context c, SettingsTab.Host host) {
        if (host == null || !host.isNotificationListenerEnabled()) {
            return 0;
        }
        if (!Config.anyCloudConfigured(c)) {
            return 1;
        }
        return 2;
    }

    static void maybeAutoShow(Context c, SettingsTab.Host host) {
        if (autoTriggeredThisProcess || showing || !SettingsTab.isAlive(c)) {
            return;
        }
        if (Config.onboardingCompleted(c) || Config.onboardingDismissed(c) || isReady3of3(c, host)) {
            return;
        }
        autoTriggeredThisProcess = true;
        show(c, host);
    }

    static void show(Context c, SettingsTab.Host host) {
        if (!SettingsTab.isAlive(c) || host == null) {
            return;
        }
        if (showing) {
            refreshIfShowing(c, host);
            return;
        }
        currentStep = firstIncompleteStep(c, host);
        keyCopied = false;
        attemptedNotiAccess = false;
        restrictedGuideExpanded = false;
        optPermsExpanded = false;
        step2WasCloudConnected = Config.anyCloudConfigured(c);
        step2JustConnectedBanner = false;
        wdDraft = new SettingsTab.WebDavDraft(
                Config.webdavPreset(c),
                Config.webdavUrl(c),
                Config.webdavUser(c),
                Config.webdavSecret(c));
        if (Config.isOneDriveConnected(c) && !Config.isDriveConnected(c)) {
            selectedCloud = "onedrive";
        } else if (Config.webdavEnabled(c) && !Config.webdavUrl(c).isEmpty()
                && !Config.isDriveConnected(c) && !Config.isOneDriveConnected(c)) {
            selectedCloud = "webdav";
        } else {
            selectedCloud = "gdrive";
        }

        final Dialog dialog = new Dialog(c, NaruTheme.widgetThemeRes(c));
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(false);
        dialog.setCancelable(true);

        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            win.setDimAmount(0.62f);
            win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }

        dialog.setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override
            public void onCancel(DialogInterface d) {
                skipAndClose(c, host);
            }
        });
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface d) {
                showing = false;
                if (activeDialogRef != null && activeDialogRef.get() == d) {
                    activeDialogRef = null;
                    activeCtxRef = null;
                    activeHostRef = null;
                }
            }
        });

        activeDialogRef = new WeakReference<Dialog>(dialog);
        activeCtxRef = new WeakReference<Context>(c);
        activeHostRef = new WeakReference<SettingsTab.Host>(host);
        showing = true;

        renderIntoDialog(dialog, c, host);
        dialog.show();
        applyDialogWindowSize(dialog, c);
    }

    static void onOAuthBanner(final String text, final boolean isError) {
        oauthBannerText = text == null ? "" : text;
        oauthBannerError = isError;
        MAIN_HANDLER.post(new Runnable() {
            @Override
            public void run() {
                if (!showing || currentStep != 1) {
                    return;
                }
                Dialog d = activeDialogRef == null ? null : activeDialogRef.get();
                Context c = activeCtxRef == null ? null : activeCtxRef.get();
                SettingsTab.Host host = activeHostRef == null ? null : activeHostRef.get();
                if (d != null && d.isShowing() && c != null && host != null && SettingsTab.isAlive(c)) {
                    renderIntoDialog(d, c, host);
                }
            }
        });
    }

    static void refreshIfShowing(Context c, SettingsTab.Host host) {
        if (!showing) {
            return;
        }
        Dialog d = activeDialogRef == null ? null : activeDialogRef.get();
        if (d == null || !d.isShowing() || !SettingsTab.isAlive(c)) {
            showing = false;
            return;
        }
        activeCtxRef = new WeakReference<Context>(c);
        activeHostRef = new WeakReference<SettingsTab.Host>(host);
        if (currentStep == 0 && attemptedNotiAccess && host != null && !host.isNotificationListenerEnabled()) {
            restrictedGuideExpanded = true;
        }
        boolean nowConnected = Config.anyCloudConfigured(c);
        if (currentStep == 1 && !step2WasCloudConnected && nowConnected) {
            step2JustConnectedBanner = true;
        }
        step2WasCloudConnected = nowConnected;
        renderIntoDialog(d, c, host);
        applyDialogWindowSize(d, c);
    }

    private static void applyDialogWindowSize(Dialog dialog, Context c) {
        Window win = dialog.getWindow();
        if (win == null) {
            return;
        }
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        int width = Math.min(dm.widthPixels - UiKit.dp(c, 16), UiKit.dp(c, 560));
        win.setLayout(width, WindowManager.LayoutParams.MATCH_PARENT);
        win.setGravity(Gravity.CENTER);
    }

    private static void skipAndClose(Context c, SettingsTab.Host host) {
        Config.setOnboardingDismissed(c, true);
        dismissQuietly();
        if (host != null && SettingsTab.isAlive(c)) {
            host.refreshTab();
        }
    }

    private static void finishAndClose(Context c, SettingsTab.Host host) {
        Config.setOnboardingCompleted(c, true);
        dismissQuietly();
        if (host != null && SettingsTab.isAlive(c)) {
            host.refreshTab();
        }
    }

    private static void dismissQuietly() {
        showing = false;
        Dialog d = activeDialogRef == null ? null : activeDialogRef.get();
        activeDialogRef = null;
        activeCtxRef = null;
        activeHostRef = null;
        if (d != null && d.isShowing()) {
            try {
                d.dismiss();
            } catch (Exception ignored) {
                // Activity may have already exited.
            }
        }
    }

    private static void renderIntoDialog(final Dialog dialog, final Context c, final SettingsTab.Host host) {
        NaruTheme t = NaruTheme.of(c);

        FrameLayout backdrop = new FrameLayout(c);
        backdrop.setPadding(0, UiKit.dp(c, 14), 0, UiKit.dp(c, 14));

        LinearLayout outer = new LinearLayout(c);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackground(NaruTheme.stroked(c, t.tray, t.strokeStrong, 22, 1));
        int bezel = UiKit.dp(c, 4);
        outer.setPadding(bezel, bezel, bezel, bezel);

        LinearLayout shell = new LinearLayout(c);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackground(NaruTheme.stroked(c, t.bg, t.stroke, 18, 1));
        outer.addView(shell, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));

        // Pinned Header
        LinearLayout header = new LinearLayout(c);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setBackgroundColor(t.card);
        header.setPadding(UiKit.dp(c, 16), UiKit.dp(c, 10), UiKit.dp(c, 10), UiKit.dp(c, 10));

        LinearLayout topRow = new LinearLayout(c);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView stepBadge = t.makeMonoBadge(
                c, (currentStep + 1) + "/3", t.accentSoft, t.accent, t.accent);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sbLp.rightMargin = UiKit.dp(c, 10);
        topRow.addView(stepBadge, sbLp);

        TextView titleTv = new TextView(c);
        titleTv.setText(stepTitle(currentStep));
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setTextColor(t.text);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        topRow.addView(titleTv, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button skipBtn = UiKit.makeCompactPillButton(c, L.t("나중에", "Skip"), false);
        skipBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                skipAndClose(c, host);
            }
        });
        LinearLayout.LayoutParams skLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        skLp.leftMargin = UiKit.dp(c, 8);
        topRow.addView(skipBtn, skLp);
        header.addView(topRow);

        LinearLayout progRow = new LinearLayout(c);
        progRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        prLp.topMargin = UiKit.dp(c, 10);
        prLp.rightMargin = UiKit.dp(c, 6);
        for (int i = 0; i < 3; i++) {
            View seg = new View(c);
            boolean filled = i <= currentStep;
            seg.setBackground(NaruTheme.pill(c, filled ? t.accent : t.well, filled ? 0 : t.textMuted));
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(0, UiKit.dp(c, 5), 1f);
            if (i < 2) {
                sLp.rightMargin = UiKit.dp(c, 6);
            }
            progRow.addView(seg, sLp);
        }
        header.addView(progRow, prLp);
        shell.addView(header);

        View topDiv = new View(c);
        topDiv.setBackgroundColor(t.stroke);
        shell.addView(topDiv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(c, 1)));

        // Scrollable Body
        ScrollView scroll = new ScrollView(c);
        scroll.setVerticalScrollBarEnabled(true);
        LinearLayout body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(c, 14), UiKit.dp(c, 14), UiKit.dp(c, 14), UiKit.dp(c, 18));

        if (currentStep == 0) {
            renderStep1Permissions(dialog, c, t, host, body);
        } else if (currentStep == 1) {
            renderStep2Cloud(dialog, c, t, host, body);
        } else {
            renderStep3AiPairing(dialog, c, t, host, body);
        }

        scroll.addView(body, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        shell.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // Pinned Footer
        View botDiv = new View(c);
        botDiv.setBackgroundColor(t.stroke);
        shell.addView(botDiv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, UiKit.dp(c, 1)));

        LinearLayout footer = new LinearLayout(c);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setBackgroundColor(t.card);
        footer.setPadding(UiKit.dp(c, 14), UiKit.dp(c, 10), UiKit.dp(c, 14), UiKit.dp(c, 10));

        Button backBtn = UiKit.makeActionButton(
                c, currentStep == 0 ? L.t("닫기", "Close") : L.t("뒤로", "Back"), false);
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (currentStep == 0) {
                    skipAndClose(c, host);
                } else {
                    currentStep--;
                    renderIntoDialog(dialog, c, host);
                }
            }
        });
        LinearLayout.LayoutParams bkLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        bkLp.rightMargin = UiKit.dp(c, 10);
        footer.addView(backBtn, bkLp);

        Button nextBtn = UiKit.makeActionButton(
                c, currentStep == 2 ? L.t("완료", "Finish") : L.t("다음", "Next"), true);
        nextBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (currentStep < 2) {
                    currentStep++;
                    renderIntoDialog(dialog, c, host);
                } else {
                    finishAndClose(c, host);
                }
            }
        });
        footer.addView(nextBtn, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        shell.addView(footer);

        backdrop.addView(outer, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        dialog.setContentView(backdrop);
    }

    private static String stepTitle(int step) {
        if (step == 0) {
            return L.t("알림 권한 설정", "Enable Notification Access");
        }
        if (step == 1) {
            return L.t("클라우드 저장소 연결", "Connect Cloud Storage");
        }
        return L.t("AI 비서 연결 및 마무리", "Pair AI Assistant");
    }

    private static void renderStep1Permissions(
            Dialog dialog, final Context c, NaruTheme t, final SettingsTab.Host host, LinearLayout body) {
        boolean notiOk = host.isNotificationListenerEnabled();

        // Soft-ask priming well
        LinearLayout primeCard = UiKit.makeCard(c, body);
        UiKit.addCardTitle(c, primeCard,
                L.t("기기 안에서 먼저 암호화합니다", "Encrypted on-device first"),
                NaruIcons.icon(c, NaruIcons.SHIELD, t.accent));
        TextView primeDesc = new TextView(c);
        primeDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        primeDesc.setTextColor(t.textSecondary);
        primeDesc.setLineSpacing(0f, 1.3f);
        primeDesc.setText(L.t("Naru는 제외 앱을 뺀 알림(및 full 버전의 SMS)을 기기 내에서 AES-256-GCM으로 암호화한 뒤 연결하신 개인 클라우드로만 보냅니다. 개발자 서버나 외부 분석 서버로 전송하지 않습니다.", "Naru reads notifications (minus excluded apps, plus SMS in Full edition), encrypts them on this device with AES-256-GCM, and uploads only to your own cloud storage."));
        primeCard.addView(primeDesc);

        LinearLayout reqCard = UiKit.makeCard(c, body);
        UiKit.addPermissionRow(c, reqCard,
                L.t("알림 접근 권한 (필수)", "Notification Access (Required)"),
                notiOk ? L.t("허용됨", "Granted") : L.t("아직 꺼져 있음", "Not enabled yet"),
                notiOk,
                notiOk ? L.t("설정", "Manage") : L.t("알림 접근 켜기", "Enable access"),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        attemptedNotiAccess = true;
                        SettingsTab.openNotificationAccessWithFallback(c, host);
                    }
                });

        // Collapsible 3-beat sideload Restricted Settings rescue guide (only when access not yet granted)
        if (!notiOk) {
            LinearLayout rescueBody = UiKit.addCollapsibleHeader(
                    c,
                    reqCard,
                    L.t("'제한된 설정' 해제 도움말", "Restricted settings help"),
                    null,
                    L.t("도움말", "GUIDE"),
                    false,
                    restrictedGuideExpanded,
                    new UiKit.BoolCallback() {
                        @Override
                        public void onChanged(boolean next) {
                            restrictedGuideExpanded = next;
                        }
                    });

            addGuideBeat(c, t, rescueBody, "1",
                    L.t("위 '알림 접근 켜기'를 눌러 Naru 스위치를 한 번 켜 보세요 (OS가 차단을 기록해야 해제 메뉴가 나타납니다).", "Tap Enable access above and try toggling Naru ON once so Android unlocks the menu."));
            addGuideBeat(c, t, rescueBody, "2",
                    L.t("아래 '앱 정보 열기'를 누른 뒤 우측 상단 ⋮ 메뉴에서 '제한된 설정 허용'을 누르고 본인 인증을 완료하세요.", "Tap Open App Info below, tap the top-right ⋮ menu, choose Allow restricted settings, and authenticate."));
            addGuideBeat(c, t, rescueBody, "3",
                    L.t("다시 알림 접근 화면으로 돌아와 Naru 스위치를 켜면 즉시 반영됩니다.", "Return to Notification Access and toggle Naru ON."));

            Button appInfoBtn = UiKit.makeActionButton(c, L.t("앱 정보 열기", "Open App Info"), false, false, 8);
            LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            brLp.topMargin = UiKit.dp(c, 8);
            appInfoBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    SettingsTab.openAppInfoSettings(c, host);
                }
            });
            rescueBody.addView(appInfoBtn, brLp);
        }

        // Collapsible optional secondary permissions
        LinearLayout optCard = UiKit.makeCard(c, body);
        LinearLayout optBody = UiKit.addCollapsibleHeader(
                c,
                optCard,
                L.t("권장 및 선택 권한", "Recommended & Optional"),
                null,
                L.t("선택", "OPT"),
                false,
                optPermsExpanded,
                new UiKit.BoolCallback() {
                    @Override
                    public void onChanged(boolean next) {
                        optPermsExpanded = next;
                    }
                });

        boolean batOk = host.isBatteryOptimizationIgnored();
        UiKit.addPermissionRow(c, optBody,
                L.t("배터리 최적화 예외", "Battery Unrestricted"),
                batOk ? L.t("허용됨", "Granted") : L.t("권장", "Recommended"),
                batOk,
                batOk ? L.t("확인", "Check") : L.t("허용", "Allow"),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        host.requestBatteryExemption();
                    }
                });

        Button oneUiBtn = UiKit.makeActionButton(
                c, L.t("One UI 배터리 설정 열기", "Open One UI Battery Settings"), false);
        LinearLayout.LayoutParams obLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        obLp.bottomMargin = UiKit.dp(c, 8);
        oneUiBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                SettingsTab.openOneUiBatterySettings(c, host);
            }
        });
        optBody.addView(oneUiBtn, obLp);

        if (Build.VERSION.SDK_INT >= 33) {
            boolean postOk = c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
            UiKit.addPermissionRow(c, optBody,
                    L.t("상태 알림 권한 (Android 13+)", "Status Notifications (Android 13+)"),
                    postOk ? L.t("허용됨", "Granted") : L.t("권장 (빠른 버튼)", "Recommended"),
                    postOk,
                    postOk ? L.t("확인", "Check") : L.t("요청", "Allow"),
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            host.requestPostNotificationsPermission();
                        }
                    });
        }

        if (Config.isFullVariant(c)) {
            boolean smsOk = c.checkSelfPermission(Manifest.permission.RECEIVE_SMS)
                    == PackageManager.PERMISSION_GRANTED;
            UiKit.addPermissionRow(c, optBody,
                    L.t("SMS 수신 권한 (full 전용)", "SMS Permission (Full only)"),
                    smsOk ? L.t("허용됨", "Granted") : L.t("선택", "Optional"),
                    smsOk,
                    smsOk ? L.t("확인", "Check") : L.t("허용", "Grant"),
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            host.requestSmsPermission();
                        }
                    });
        }

        TextView autoBlockerNote = new TextView(c);
        autoBlockerNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        autoBlockerNote.setTextColor(t.textMuted);
        autoBlockerNote.setLineSpacing(0f, 1.25f);
        autoBlockerNote.setText(L.t("참고: 첫 설치나 재설치 시 Google Play Protect 경고 또는 삼성 자동 차단기(설정 > 보안 및 개인정보)에서 일시 허용이 필요할 수 있습니다.", "Note: On first install or update, you may need to allow the APK in Google Play Protect or pause Samsung Auto Blocker (Security and privacy)."));
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        abLp.topMargin = UiKit.dp(c, 4);
        body.addView(autoBlockerNote, abLp);
    }

    private static void addGuideBeat(
            Context c, NaruTheme t, LinearLayout parent, String num, String text) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = UiKit.dp(c, 6);

        TextView badge = new TextView(c);
        badge.setText(num);
        badge.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        badge.setFontFeatureSettings("tnum");
        badge.setTextColor(t.onAccent);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(NaruTheme.pill(c, t.accent, 0));
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(UiKit.dp(c, 20), UiKit.dp(c, 20));
        bLp.rightMargin = UiKit.dp(c, 8);
        bLp.topMargin = UiKit.dp(c, 1);
        row.addView(badge, bLp);

        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTextColor(t.textSecondary);
        tv.setLineSpacing(0f, 1.25f);
        row.addView(tv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        parent.addView(row, rLp);
    }

    private static void renderStep2Cloud(
            final Dialog dialog, final Context c, NaruTheme t, final SettingsTab.Host host, LinearLayout body) {
        if (step2JustConnectedBanner && Config.anyCloudConfigured(c)) {
            LinearLayout okBanner = new LinearLayout(c);
            okBanner.setOrientation(LinearLayout.HORIZONTAL);
            okBanner.setGravity(Gravity.CENTER_VERTICAL);
            okBanner.setBackground(NaruTheme.stroked(c, t.accentSoft, t.accent, 12, 1));
            okBanner.setPadding(UiKit.dp(c, 12), UiKit.dp(c, 10), UiKit.dp(c, 12), UiKit.dp(c, 10));
            View ck = SettingsTab.makeCheckBadge(c, t, 18);
            LinearLayout.LayoutParams ckLp = new LinearLayout.LayoutParams(UiKit.dp(c, 18), UiKit.dp(c, 18));
            ckLp.rightMargin = UiKit.dp(c, 8);
            okBanner.addView(ck, ckLp);
            TextView okTv = new TextView(c);
            okTv.setText(L.t("저장소 연결 완료 · 다음을 눌러 AI 비서를 연결하세요", "Storage linked · tap Next to pair your AI assistant"));
            okTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            okTv.setTypeface(null, Typeface.BOLD);
            okTv.setTextColor(t.accent);
            okBanner.addView(okTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            okLp.bottomMargin = UiKit.dp(c, 10);
            body.addView(okBanner, okLp);
        }

        if (!oauthBannerText.isEmpty()) {
            LinearLayout banner = new LinearLayout(c);
            banner.setOrientation(LinearLayout.HORIZONTAL);
            banner.setGravity(Gravity.CENTER_VERTICAL);
            banner.setBackground(NaruTheme.stroked(
                    c,
                    oauthBannerError ? t.warnSoft : t.accentSoft,
                    oauthBannerError ? t.warnStroke : t.accent,
                    12,
                    1));
            banner.setPadding(UiKit.dp(c, 12), UiKit.dp(c, 8), UiKit.dp(c, 6), UiKit.dp(c, 8));
            TextView tv = new TextView(c);
            tv.setText(oauthBannerText);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            tv.setTextColor(oauthBannerError ? t.warn : t.accent);
            banner.addView(tv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            Button clearBtn = UiKit.makeCompactPillButton(c, L.t("닫기", "Close"), false);
            clearBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    oauthBannerText = "";
                    oauthBannerError = false;
                    renderIntoDialog(dialog, c, host);
                }
            });
            banner.addView(clearBtn, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            bLp.bottomMargin = UiKit.dp(c, 10);
            body.addView(banner, bLp);
        }

        TextView intro = new TextView(c);
        intro.setText(L.t("세 가지 저장소는 모두 동등하게 동작합니다. 원하시는 클라우드 하나를 선택해 연결하세요.", "All three storage providers are equal options. Pick one to connect."));
        intro.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        intro.setTextColor(t.textSecondary);
        intro.setLineSpacing(0f, 1.25f);
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        iLp.bottomMargin = UiKit.dp(c, 10);
        body.addView(intro, iLp);

        boolean gdConnected = Config.isDriveConnected(c);
        boolean odConnected = Config.isOneDriveConnected(c);
        boolean wdConnected = Config.webdavEnabled(c) && !Config.webdavUrl(c).isEmpty();

        addCloudChooserTile(dialog, c, t, host, body, "gdrive",
                L.t("Google Drive", "Google Drive"),
                L.t("1탭 OAuth PKCE 연결", "1-tap OAuth PKCE"),
                gdConnected);
        addCloudChooserTile(dialog, c, t, host, body, "onedrive",
                L.t("OneDrive", "OneDrive"),
                L.t("1탭 OAuth PKCE 연결", "1-tap OAuth PKCE"),
                odConnected);
        addCloudChooserTile(dialog, c, t, host, body, "webdav",
                L.t("NAS / WebDAV", "NAS / WebDAV"),
                L.t("HTTPS 주소 + 계정", "HTTPS URL + credentials"),
                wdConnected);

        LinearLayout panelCard = UiKit.makeCard(c, body);
        if ("gdrive".equals(selectedCloud)) {
            UiKit.addCardTitle(c, panelCard, L.t("Google Drive 연결", "Google Drive"), NaruIcons.icon(c, NaruIcons.FOLDER, t.accent));
            SettingsTab.populateGoogleDrivePanel(c, t, host, panelCard, false);
        } else if ("onedrive".equals(selectedCloud)) {
            UiKit.addCardTitle(c, panelCard, L.t("OneDrive 연결", "OneDrive"), NaruIcons.icon(c, NaruIcons.FOLDER, t.accent));
            SettingsTab.populateOneDrivePanel(c, t, host, panelCard, false);
        } else {
            UiKit.addCardTitle(c, panelCard, L.t("NAS / WebDAV 연결", "NAS / WebDAV"), NaruIcons.icon(c, NaruIcons.FOLDER, t.accent));
            if (wdDraft == null) {
                wdDraft = new SettingsTab.WebDavDraft(
                        Config.webdavPreset(c),
                        Config.webdavUrl(c),
                        Config.webdavUser(c),
                        Config.webdavSecret(c));
            }
            SettingsTab.populateWebDavPanel(c, t, host, panelCard, wdDraft, new Runnable() {
                @Override
                public void run() {
                    boolean nowConnected = Config.anyCloudConfigured(c);
                    if (!step2WasCloudConnected && nowConnected) {
                        step2JustConnectedBanner = true;
                    }
                    step2WasCloudConnected = nowConnected;
                    if (dialog.isShowing() && SettingsTab.isAlive(c)) {
                        renderIntoDialog(dialog, c, host);
                    }
                }
            });
        }
    }

    private static void addCloudChooserTile(
            final Dialog dialog,
            final Context c,
            NaruTheme t,
            final SettingsTab.Host host,
            LinearLayout parent,
            final String providerId,
            String title,
            String subtitle,
            boolean connected) {
        boolean isSelected = providerId.equals(selectedCloud);
        LinearLayout tile = new LinearLayout(c);
        tile.setOrientation(LinearLayout.HORIZONTAL);
        tile.setGravity(Gravity.CENTER_VERTICAL);
        tile.setClickable(true);
        tile.setFocusable(true);
        tile.setMinimumHeight(UiKit.dp(c, 58));
        tile.setBackground(NaruTheme.stroked(
                c,
                isSelected || connected ? t.accentSoft : t.card,
                isSelected || connected ? t.accent : t.stroke,
                14,
                isSelected ? 2 : 1));
        tile.setPadding(UiKit.dp(c, 12), UiKit.dp(c, 10), UiKit.dp(c, 12), UiKit.dp(c, 10));

        if (connected || isSelected) {
            View check = SettingsTab.makeCheckBadge(c, t, 22);
            LinearLayout.LayoutParams ckLp = new LinearLayout.LayoutParams(UiKit.dp(c, 22), UiKit.dp(c, 22));
            ckLp.rightMargin = UiKit.dp(c, 10);
            tile.addView(check, ckLp);
        } else {
            ImageView iv = new ImageView(c);
            iv.setImageDrawable(NaruIcons.icon(c, NaruIcons.FOLDER, t.textSecondary));
            iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(UiKit.dp(c, 20), UiKit.dp(c, 20));
            ivLp.rightMargin = UiKit.dp(c, 10);
            tile.addView(iv, ivLp);
        }

        LinearLayout textCol = new LinearLayout(c);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView tTv = new TextView(c);
        tTv.setText(title);
        tTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tTv.setTypeface(null, Typeface.BOLD);
        tTv.setTextColor(t.text);
        textCol.addView(tTv);

        TextView sTv = new TextView(c);
        sTv.setText(subtitle);
        sTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        sTv.setTextColor(t.textMuted);
        textCol.addView(sTv);
        tile.addView(textCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        String badgeText = connected
                ? L.t("연결됨", "LINKED")
                : (isSelected ? L.t("선택됨", "SELECTED") : L.t("설정 필요", "SETUP"));
        tile.addView(t.makeMonoBadge(
                c,
                badgeText,
                connected || isSelected ? t.card : t.well,
                connected || isSelected ? t.accent : t.textMuted,
                connected || isSelected ? t.accent : t.stroke));

        tile.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                selectedCloud = providerId;
                renderIntoDialog(dialog, c, host);
            }
        });
        NaruMotion.attachPressFeedback(tile);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = UiKit.dp(c, 8);
        parent.addView(tile, lp);
    }

    private static void renderStep3AiPairing(
            final Dialog dialog, final Context c, NaruTheme t, final SettingsTab.Host host, LinearLayout body) {
        LinearLayout noticeCard = UiKit.makeCard(c, body);
        UiKit.addWarningBanner(c, noticeCard,
                L.t("키를 잃어버리면 복구할 수 없습니다. 아래 안내문에는 비밀키가 절대 포함되지 않습니다.", "Naru cannot recover a lost key. Your secret key is never included in the prompt."));

        String key = Config.ensureNaruKey(c);
        String kfp = SettingsTab.computeKeyFingerprint(c);
        LinearLayout vault = t.makeWell(c, 12, 10);
        TextView keyTv = new TextView(c);
        keyTv.setText(L.t("1) NARU_KEY: ", "1) NARU_KEY: ") + UiKit.maskKeyDisplay(key));
        keyTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        keyTv.setFontFeatureSettings("tnum");
        keyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        keyTv.setTextColor(t.accent);
        vault.addView(keyTv);

        if (!kfp.isEmpty()) {
            TextView fpTv = new TextView(c);
            fpTv.setText("kfp " + kfp);
            fpTv.setTypeface(Typeface.MONOSPACE);
            fpTv.setFontFeatureSettings("tnum");
            fpTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            fpTv.setTextColor(t.textMuted);
            vault.addView(fpTv);
        }
        noticeCard.addView(vault);

        LinearLayout keyBtns = new LinearLayout(c);
        keyBtns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams kbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        kbLp.topMargin = UiKit.dp(c, 8);

        final Button copyKeyBtn = UiKit.makeActionButton(
                c,
                keyCopied ? L.t("복사됨", "Copied") : L.t("키 복사", "Copy Key"),
                !keyCopied,
                false,
                8);
        copyKeyBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                UiKit.copyNaruKeyToClipboard(c);
                keyCopied = true;
                copyKeyBtn.setText(L.t("복사됨", "Copied"));
            }
        });
        LinearLayout.LayoutParams ckLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        ckLp.rightMargin = UiKit.dp(c, 8);
        keyBtns.addView(copyKeyBtn, ckLp);

        Button revealBtn = UiKit.makeActionButton(c, L.t("보기", "Reveal"), false, false, 8);
        revealBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                SettingsTab.showRevealKeyDialog(c);
            }
        });
        LinearLayout.LayoutParams rvLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        rvLp.rightMargin = UiKit.dp(c, 8);
        keyBtns.addView(revealBtn, rvLp);

        Button importBtn = UiKit.makeActionButton(c, L.t("가져오기", "Import"), false, false, 8);
        importBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                SettingsTab.showImportKeyDialog(c, host);
            }
        });
        keyBtns.addView(importBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        noticeCard.addView(keyBtns, kbLp);

        LinearLayout promptCard = UiKit.makeCard(c, body);
        UiKit.addCardTitle(c, promptCard,
                L.t("2) AI 비서 연결 안내문 (비밀키 미포함)", "2) AI Setup Prompt (no secret key)"),
                NaruIcons.icon(c, NaruIcons.KEY, t.accent));
        promptCard.addView(SettingsTab.makePromptPreviewWell(c, t, SettingsTab.buildAiOnboardingPrompt(c), 130));
        TextView agentNote = UiKit.makeSmallLabel(
                c,
                L.t("PC·맥·서버에서 클라우드 폴더와 Python을 실행할 수 있는 AI 에이전트(Codex, Gemini CLI, Cursor 등)에 붙여 넣으세요. 일반 스마트폰 웹 채팅창은 폴더를 직접 읽지 못합니다. AI가 규칙을 추가한 뒤 '지금 동기화'를 누르면 바로 폰에 반영됩니다.",
                    "Paste into a desktop or server AI agent with cloud-folder and Python access (Codex, Gemini CLI, Cursor, local agents). Standard mobile web chats cannot read synced folders. Tap Sync Now anytime to pull new AI rules immediately."));
        promptCard.addView(agentNote);

        LinearLayout pBtns = new LinearLayout(c);
        pBtns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pbLp.topMargin = UiKit.dp(c, 8);

        Button copyPromptBtn = UiKit.makeActionButton(c, L.t("안내문 복사", "Copy Prompt"), false, false, 8);
        copyPromptBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                SettingsTab.copyAiPrompt(c, host);
            }
        });
        LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        cpLp.rightMargin = UiKit.dp(c, 8);
        pBtns.addView(copyPromptBtn, cpLp);

        Button shareBtn = UiKit.makeActionButton(c, L.t("공유", "Share"), false, false, 8);
        shareBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                SettingsTab.shareAiPrompt(c, host);
            }
        });
        pBtns.addView(shareBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        promptCard.addView(pBtns, pbLp);

        boolean encOn = Config.encryptText(c);
        String modeLbl = encOn ? "(E2EE)" : "(PLAIN)";
        Button finishTestBtn = UiKit.makeActionButton(
                c,
                L.t("3) 환영 테스트 전송 및 완료 " + modeLbl, "3) Send Welcome Test Event & Finish " + modeLbl),
                true);
        finishTestBtn.setSingleLine(false);
        finishTestBtn.setMaxLines(2);
        LinearLayout.LayoutParams ftLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ftLp.topMargin = UiKit.dp(c, 4);
        finishTestBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.setEnabled(false);
                SettingsTab.enqueueWelcomeTestEvent(c, host, new Runnable() {
                    @Override
                    public void run() {
                        dismissQuietly();
                        host.refreshTab();
                    }
                });
            }
        });
        body.addView(finishTestBtn, ftLp);
    }
}
