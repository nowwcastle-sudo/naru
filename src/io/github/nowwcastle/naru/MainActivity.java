package io.github.nowwcastle.naru;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

public final class MainActivity extends Activity
        implements SettingsTab.Host, QuickFixTab.Host, OAuthCoordinator.Callback {

    private static final int REQ_SAF_TREE = 1001;
    private static final int REQ_POST_NOTI = 1002;
    private static final int REQ_SMS = 1003;
    private static final long LOOPBACK_TIMEOUT_MS = 180_000L;
    private static final int MAX_USER_MSG_CHARS = 200;

    private final ExecutorService bgExec = Executors.newSingleThreadExecutor();

    private int activeTab = 0;
    private boolean expandSaf = false;
    private boolean expandSecurity = false;
    private boolean expandWebhook = false;

    private LinearLayout tab1Wrap;
    private TextView tab1Label;
    private LinearLayout tab2Wrap;
    private TextView tab2Label;
    private TextView tab2Badge;
    private FrameLayout pinnedHeader;
    private FrameLayout contentContainer;
    private LinearLayout oauthBannerWrap;
    private TextView oauthBannerText;
    private String lastBannerText = "";
    private boolean lastBannerError = false;
    private int lastRenderedTab = -1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= 33) {
            setRecentsScreenshotEnabled(false);
        } else {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        }
        Config.ensureNaruKey(this);
        NaruTheme.applySystemBars(this);
        buildShell();
        OAuthCoordinator.attachCallback(this);
        handleIntent(getIntent());
        handleTabExtra(getIntent());
        renderCurrentTab();
        BridgeService.start(this);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
        if (handleTabExtra(intent)) { renderCurrentTab(); }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (isNotificationListenerEnabled()) {
            Config.setNotiEverGranted(this, true);
            NotiService.requestRebindIfNeeded(this);
        }
        renderCurrentTab();
    }

    @Override
    protected void onDestroy() {
        OAuthCoordinator.detachCallback(this);
        if (!isChangingConfigurations()) {
            SettingsTab.clearDraftSecret();
        }
        bgExec.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        NaruTheme.applySystemBars(this);
        buildShell();
        restoreBannerIfAny();
        renderCurrentTab();
    }

    private void buildShell() {
        UiKit.ShellViews v = UiKit.buildShell(
                this,
                new View.OnClickListener() {
                    @Override public void onClick(View vw) { activeTab = 0; renderCurrentTab(); }
                },
                new View.OnClickListener() {
                    @Override public void onClick(View vw) { activeTab = 1; renderCurrentTab(); }
                },
                new View.OnClickListener() {
                    @Override public void onClick(View vw) {
                        UiKit.cycleThemeMode(MainActivity.this);
                        NaruTheme.applySystemBars(MainActivity.this);
                        buildShell();
                        restoreBannerIfAny();
                        renderCurrentTab();
                    }
                },
                new View.OnClickListener() {
                    @Override public void onClick(View vw) { clearOAuthBanner(); }
                });
        tab1Wrap = v.tab1Wrap; tab1Label = v.tab1Label;
        tab2Wrap = v.tab2Wrap; tab2Label = v.tab2Label; tab2Badge = v.tab2Badge;
        oauthBannerWrap = v.oauthBannerWrap; oauthBannerText = v.oauthBannerText;
        pinnedHeader = v.pinnedHeader;
        contentContainer = v.contentContainer;
        setContentView(v.root);
        v.root.requestApplyInsets();
    }

    private void renderCurrentTab() {
        if (contentContainer == null || isFinishing() || isDestroyed()) {
            return;
        }
        UiKit.updateTabBarState(
                this, tab1Wrap, tab1Label, tab2Wrap, tab2Label, tab2Badge,
                activeTab, OutboxStore.get(this).unclassifiedCount());
        contentContainer.removeAllViews();

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(this, 16), UiKit.dp(this, 6), UiKit.dp(this, 16), UiKit.dp(this, 28));
        scroll.addView(body);

        if (activeTab == 0) {
            if (pinnedHeader != null) {
                pinnedHeader.removeAllViews();
                pinnedHeader.setVisibility(View.GONE);
            }
            SettingsTab.render(this, this, body);
        } else {
            QuickFixTab.render(this, this, pinnedHeader, body);
        }
        contentContainer.addView(scroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        if (lastRenderedTab != activeTab) {
            NaruMotion.animateTabEnter(body);
            lastRenderedTab = activeTab;
        }
    }

    @Override
    public void refreshTab() {
        renderCurrentTab();
    }

    @Override
    public void openQuickFixTab() {
        activeTab = 1;
        renderCurrentTab();
    }

    private boolean handleTabExtra(Intent intent) {
        if (intent == null || intent.getIntExtra("open_tab", -1) != 1) return false;
        intent.removeExtra("open_tab");
        activeTab = 1;
        return true;
    }

    @Override
    public void onDriveDisconnected() {
        OAuthCoordinator.closeLoopback(); Config.clearPkcePending(this);
        clearOAuthBanner(); toast(L.t("Google Drive 연결이 해제되었습니다.", "Google Drive disconnected."));
    }
    @Override
    public void onOneDriveDisconnected() {
        OAuthCoordinator.closeLoopback(); Config.clearPkcePending(this);
        SinkDispatcher.resetOneDriveCaches(); clearOAuthBanner(); toast(L.t("OneDrive 연결이 해제되었습니다.", "OneDrive disconnected."));
    }
    @Override
    public void startOneDrivePkceFlow() {
        String cid = Config.effectiveOneDriveClientId(this);
        if (cid.isEmpty()) { toast(L.t("OneDrive Client ID를 먼저 입력하세요.", "Enter OneDrive Client ID first.")); return; }
        String v = OAuthPkce.generateCodeVerifier(), s = OAuthPkce.generateState();
        Config.setPkceProvider(this, Config.PKCE_PROVIDER_ONEDRIVE);
        Config.savePkcePending(this, v, s, cid, OneDriveClient.REDIRECT_URI_CUSTOM);
        String url = OneDriveClient.buildAuthUrl(cid, OneDriveClient.REDIRECT_URI_CUSTOM, OAuthPkce.codeChallengeS256(v), s);
        launchExternalActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)), L.t("브라우저를 열 수 없습니다.", "Could not open browser."));
    }
    @Override
    public void testWebDavConnection(final String url, final String user, final String secret) {
        final String cleanUrl;
        try { cleanUrl = WebDavClient.validateBaseUrl(url); }
        catch (IllegalArgumentException e) { toast(L.t("주소 오류: ", "Invalid URL: ") + clipMsg(e.getMessage())); return; }
        toast(L.t("NAS/WebDAV 연결 테스트 중...", "Testing NAS/WebDAV connection..."));
        runInBackground(() -> {
            try {
                int code = new WebDavClient().testConnection(cleanUrl, WebDavClient.buildAuthHeader(user, secret));
                runOnUiIfAlive(() -> toast(L.t("연결 성공! (HTTP ", "Connected! (HTTP ") + code + ")"));
            } catch (Exception e) { runOnUiIfAlive(() -> toast(L.t("연결 실패: ", "Connection failed: ") + clipMsg(e.getMessage()))); }
        });
    }

    @Override
    public void applyTagChoice(
            final OutboxStore.UnclassifiedGroupRow group,
            final String overrideKey,
            final String tag,
            final boolean isWildcard) {
        if (isFinishing() || isDestroyed() || group == null || tag == null) {
            return;
        }
        final String targetKey = (overrideKey == null || overrideKey.trim().isEmpty())
                ? group.groupKey : overrideKey.trim();
        try {
            bgExec.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        OutboxStore.get(MainActivity.this).assignTagOverride(
                                MainActivity.this,
                                targetKey,
                                tag,
                                group.pkg,
                                group.app,
                                group.channelId,
                                group.sender,
                                group.sampleTitle,
                                group.sampleBody,
                                isWildcard);
                        SinkDispatcher.onEventQueued(MainActivity.this);
                        runOnUiIfAlive(new Runnable() {
                            @Override
                            public void run() {
                                toast(L.t("'" + tag + "' 태그 적용됨", "Applied tag '" + tag + "'"));
                                renderCurrentTab();
                            }
                        });
                    } catch (Exception ignored) {
                    }
                }
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    @Override
    public boolean isSafExpanded() {
        return expandSaf;
    }

    @Override
    public void setSafExpanded(boolean expanded) {
        expandSaf = expanded;
    }

    @Override
    public boolean isSecurityExpanded() {
        return expandSecurity;
    }

    @Override
    public void setSecurityExpanded(boolean expanded) {
        expandSecurity = expanded;
    }

    @Override
    public boolean isWebhookExpanded() {
        return expandWebhook;
    }

    @Override
    public void setWebhookExpanded(boolean expanded) {
        expandWebhook = expanded;
    }

    @Override
    public boolean isNotificationListenerEnabled() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            return nm.isNotificationListenerAccessGranted(new ComponentName(this, NotiService.class));
        }
        String flat = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        if (flat == null || flat.isEmpty()) {
            return false;
        }
        String target = new ComponentName(this, NotiService.class).flattenToString();
        return flat.contains(target);
    }

    @Override
    public boolean isBatteryOptimizationIgnored() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    @Override
    public void launchNotificationListenerSettings() {
        launchExternalActivity(
                new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
                L.t("알림 접근 설정 화면을 열 수 없습니다.", "Could not open Notification Access settings."));
    }

    @Override
    public void requestBatteryExemption() {
        Intent req = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
        req.setData(Uri.parse("package:" + getPackageName()));
        try {
            startActivity(req);
        } catch (ActivityNotFoundException e) {
            launchExternalActivity(
                    new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                    L.t("배터리 최적화 설정을 열 수 없습니다.", "Could not open Battery Optimization settings."));
        }
    }

    @Override
    public void requestPostNotificationsPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_POST_NOTI);
        }
    }

    @Override
    public void requestSmsPermission() {
        requestPermissions(new String[]{Manifest.permission.RECEIVE_SMS}, REQ_SMS);
    }

    @Override
    public void launchSafTreePicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_SAF_TREE);
        } catch (ActivityNotFoundException e) {
            toast(L.t("SAF 폴더 선택기를 열 수 없습니다.", "Could not open folder picker."));
        }
    }

    @Override
    public void startDrivePkceFlow() {
        String clientId = Config.effectiveClientId(this);
        if (clientId.isEmpty()) {
            toast(L.t("Custom OAuth Client ID를 먼저 입력하세요.", "Enter Custom OAuth Client ID first."));
            return;
        }
        String mode = Config.oauthRedirectMode(this);
        OAuthCoordinator.closeLoopback();

        final String redirectUri;
        OAuthPkce.LoopbackReceiver newReceiver = null;
        if (OAuthPkce.REDIRECT_MODE_LOOPBACK.equals(mode)) {
            try {
                newReceiver = new OAuthPkce.LoopbackReceiver();
                redirectUri = newReceiver.redirectUri();
            } catch (IOException e) {
                toast(L.t("로컬 루프백 수신기 시작 실패: ", "Failed to start local loopback: ") + clipMsg(e.getMessage()));
                return;
            }
        } else if (OAuthPkce.REDIRECT_MODE_REVERSE.equals(mode)) {
            redirectUri = OAuthPkce.reverseClientIdRedirectUri(clientId);
            if (redirectUri.isEmpty() || !SettingsTab.isReverseRedirectSupported(this, clientId)) {
                toast(L.t("이 APK에는 Reverse Client ID 스킴이 등록되어 있지 않습니다. '로컬 루프백' 또는 '커스텀 스킴'을 선택하세요.", "Reverse Client ID scheme is not registered in this APK. Select 'Local Loopback' or 'Custom Scheme'."));
                return;
            }
        } else {
            redirectUri = OAuthPkce.REDIRECT_URI;
        }

        String verifier = OAuthPkce.generateCodeVerifier();
        String state = OAuthPkce.generateState();
        String challenge = OAuthPkce.codeChallengeS256(verifier);
        Config.setPkceProvider(this, Config.PKCE_PROVIDER_GOOGLE);
        Config.savePkcePending(this, verifier, state, clientId, redirectUri);

        if (newReceiver != null) {
            OAuthCoordinator.startLoopback(
                    newReceiver, LOOPBACK_TIMEOUT_MS, state, getApplicationContext());
            showOAuthBanner(L.t("로컬 루프백 대기 중 (", "Waiting for loopback (") + redirectUri + ")...", false);
        }

        String authUrl = OAuthPkce.buildAuthUrl(clientId, redirectUri, challenge, state);
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(authUrl));
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            OAuthCoordinator.closeLoopback();
            Config.clearPkcePending(this);
            toast(L.t("브라우저를 열 수 없습니다.", "Could not open browser."));
        } catch (Exception e) {
            OAuthCoordinator.closeLoopback();
            Config.clearPkcePending(this);
            toast(L.t("브라우저를 열 수 없습니다: ", "Could not open browser: ") + clipMsg(e.getMessage()));
        }
    }

    @Override
    public void onLoopbackResult(final String callbackUri) {
        runOnUiIfAlive(new Runnable() {
            @Override
            public void run() {
                completeOAuthCallback(callbackUri);
            }
        });
    }

    @Override
    public void onLoopbackError(final String message) {
        runOnUiIfAlive(new Runnable() {
            @Override
            public void run() {
                showOAuthBanner(L.t("OAuth 루프백 대기 종료: ", "OAuth loopback ended: ") + clipMsg(message), true);
            }
        });
    }

    private void handleIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) {
            return;
        }
        Uri data = intent.getData();
        if (data == null) {
            return;
        }
        String scheme = data.getScheme();
        String path = data.getPath();
        String lowerScheme = scheme == null ? "" : scheme.toLowerCase(Locale.US);
        boolean isOneDrive = OAuthPkce.EXPECTED_SCHEME.equals(lowerScheme)
                && OneDriveClient.EXPECTED_HOST.equals(data.getHost()) && OneDriveClient.EXPECTED_PATH.equals(path);
        boolean isCustom = OAuthPkce.EXPECTED_SCHEME.equals(lowerScheme) && OAuthPkce.EXPECTED_PATH.equals(path);
        boolean isReverse = lowerScheme.startsWith("com.googleusercontent.apps.") && OAuthPkce.EXPECTED_PATH.equals(path);
        if (!isOneDrive && !isCustom && !isReverse) return;
        setIntent(new Intent(this, MainActivity.class));
        if (!Config.hasActivePkceSession(this)) return;
        if (isOneDrive) { completeOneDriveCallback(data.toString()); return; }
        completeOAuthCallback(data.toString());
    }
    private void completeOneDriveCallback(String uriStr) {
        String v = Config.pkceVerifier(this), s = Config.pkceState(this);
        String cid = Config.pkceClientId(this), redir = Config.pkceRedirectUri(this);
        final String code;
        try { code = OAuthPkce.extractAuthCode(uriStr, s, redir); }
        catch (RuntimeException e) { showOAuthBanner(L.t("OneDrive 연결 실패: ", "OneDrive sign-in failed: ") + clipMsg(e.getMessage()), true); return; }
        Config.clearPkcePending(this);
        showOAuthBanner(L.t("OneDrive 토큰 교환 중...", "Exchanging OneDrive token..."), false);
        OAuthCoordinator.exchangeOneDriveAsync(getApplicationContext(), cid, code, v, redir, (email, err) -> runOnUiIfAlive(() -> {
            if (err != null) showOAuthBanner(L.t("OneDrive 토큰 교환 오류: ", "OneDrive token error: ") + clipMsg(err), true);
            else { showOAuthBanner(L.t("OneDrive 연결 완료", "OneDrive connected") + (email == null || email.isEmpty() ? "" : " (" + email + ")"), false); renderCurrentTab(); }
        }));
    }

    private void completeOAuthCallback(String uriStr) {
        final String verifier = Config.pkceVerifier(this);
        final String expectedState = Config.pkceState(this);
        final String clientId = Config.pkceClientId(this);
        final String expectedRedirect = Config.pkceRedirectUri(this);
        final String clientSecret = Config.effectiveClientSecret(this);

        if (!Config.hasActivePkceSession(this) || verifier.isEmpty() || clientId.isEmpty()) {
            showOAuthBanner(L.t("OAuth 세션 정보가 만료되었습니다. 다시 시도하세요.", "OAuth session expired. Please try again."), true);
            return;
        }

        final String code;
        try {
            code = OAuthPkce.extractAuthCode(uriStr, expectedState, expectedRedirect);
        } catch (SecurityException se) {
            // Unauthenticated / mismatched CSRF callback: keep active PKCE session intact.
            return;
        } catch (IllegalArgumentException iae) {
            // Malformed or unexpected redirect: keep active PKCE session intact.
            return;
        } catch (IllegalStateException ise) {
            OAuthCoordinator.closeLoopback();
            Config.clearPkcePending(this);
            showOAuthBanner(L.t("Google Drive 연결 실패: ", "Google Drive sign-in failed: ") + clipMsg(ise.getMessage()), true);
            return;
        }

        OAuthCoordinator.closeLoopback();
        Config.clearPkcePending(this);

        showOAuthBanner(L.t("Google Drive 토큰 교환 중...", "Exchanging Google Drive token..."), false);
        runInBackground(new Runnable() {
            @Override
            public void run() {
                try {
                    OAuthPkce.TokenResult res = OAuthPkce.exchangeCode(
                            null, clientId, clientSecret, code, verifier, expectedRedirect);
                    String refreshToken = res.refreshToken;
                    String email = "";
                    boolean aboutLookupFailed = false;
                    boolean aboutTransientFailure = false;
                    try {
                        String aboutEmail = DriveClient.fetchAboutEmailWithAccessToken(
                                null, res.accessToken);
                        if (aboutEmail != null) {
                            email = aboutEmail;
                        }
                    } catch (DriveException de) {
                        aboutLookupFailed = true;
                        aboutTransientFailure = de.isLocalError() || de.isRateLimited() || de.isServerError();
                    } catch (IOException ioe) {
                        aboutLookupFailed = true;
                        aboutTransientFailure = true;
                    } catch (Exception ignored) {
                        aboutLookupFailed = true;
                    }
                    if (refreshToken == null || refreshToken.isEmpty()) {
                        String existingEmail = Config.driveEmail(MainActivity.this);
                        if (!email.isEmpty() && !existingEmail.isEmpty()
                                && email.equalsIgnoreCase(existingEmail)) {
                            refreshToken = Config.driveRefreshToken(MainActivity.this);
                        }
                    }
                    if (refreshToken == null || refreshToken.isEmpty()) {
                        if (aboutLookupFailed) {
                            if (aboutTransientFailure) {
                                throw new IllegalStateException(
                                        L.t("네트워크 또는 Google Drive 일시 오류로 계정 확인(/about)에 실패했습니다. 잠시 후 다시 시도하세요.", "Temporary network or Drive error while checking account (/about). Try again."));
                            }
                            throw new IllegalStateException(
                                    L.t("계정 정보 조회(/about)에 실패해 기존 토큰 재사용 여부를 확인할 수 없습니다. 잠시 후 다시 시도하세요.", "Account lookup (/about) failed; cannot verify existing token. Try again."));
                        }
                        throw new IllegalStateException(
                                L.t("refresh_token을 받지 못했습니다. Google 계정 권한 철회 후 다시 시도하세요.", "No refresh_token received. Revoke app access in Google Account and retry."));
                    }
                    Config.saveDriveConnection(MainActivity.this, refreshToken, email);
                    SettingsTab.clearDrafts();
                    BridgeService.start(MainActivity.this);
                    SinkDispatcher.ensureDriveKitAsync(MainActivity.this);
                    SinkDispatcher.kickAll(MainActivity.this);
                    final String displayEmail = email;
                    final boolean emailLookupDeferred = aboutLookupFailed;
                    runOnUiIfAlive(new Runnable() {
                        @Override
                        public void run() {
                            String suffix = !displayEmail.isEmpty()
                                    ? " (" + displayEmail + ")"
                                    : (emailLookupDeferred ? L.t(" (계정 이메일 조회 일시 실패)", " (account email lookup deferred)") : "");
                            showOAuthBanner(L.t("Google Drive 연결 완료", "Google Drive connected") + suffix, false);
                            renderCurrentTab();
                        }
                    });
                } catch (final Exception e) {
                    runOnUiIfAlive(new Runnable() {
                        @Override
                        public void run() {
                            showOAuthBanner(L.t("Drive 토큰 교환 오류: ", "Drive token error: ") + clipMsg(e.getMessage()), true);
                        }
                    });
                }
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_SAF_TREE && resultCode == RESULT_OK && data != null) {
            Uri treeUri = data.getData();
            if (treeUri != null) {
                try {
                    getContentResolver().takePersistableUriPermission(
                            treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (SecurityException ignored) {
                }
                String label = SafAudioCollector.extractTreeLabel(this, treeUri);
                Config.setSafTree(this, treeUri, label);
                if (Config.audioEnabled(this)) {
                    SinkDispatcher.kickAudio(this);
                }
                toast(L.t("녹음 폴더 선택됨: ", "Recording folder selected: ") + label);
                renderCurrentTab();
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        renderCurrentTab();
    }

    @Override
    public void showExcludedAppsDialog() {
        showAppPickerAsync(true);
    }

    @Override
    public void showWebhookAppPickerDialog() {
        showAppPickerAsync(false);
    }

    private void showAppPickerAsync(final boolean forExcluded) {
        toast(L.t("앱 목록 불러오는 중...", "Loading apps..."));
        runInBackground(new Runnable() {
            @Override
            public void run() {
                final List<UiKit.AppEntry> apps = UiKit.loadInstalledAndSeenApps(MainActivity.this);
                runOnUiIfAlive(new Runnable() {
                    @Override
                    public void run() {
                        UiKit.showAppPickerDialog(MainActivity.this, apps, forExcluded, new Runnable() {
                            @Override
                            public void run() {
                                renderCurrentTab();
                            }
                        });
                    }
                });
            }
        });
    }

    @Override
    public void sendTestWebhook(final String url) {
        if (url == null || url.trim().isEmpty()) {
            toast(L.t("웹훅 URL을 먼저 입력하세요.", "Enter Webhook URL first."));
            return;
        }
        final WebhookClient.WebhookPreset preset = Config.webhookPreset(this);
        toast(L.t("테스트 웹훅 전송 중...", "Sending test webhook..."));
        runInBackground(new Runnable() {
            @Override
            public void run() {
                long now = System.currentTimeMillis();
                WebhookClient.WebhookEvent ev = new WebhookClient.WebhookEvent(
                        now,
                        EventRules.isoTime(now, null),
                        "noti",
                        getPackageName(),
                        "Naru",
                        "test",
                        "status",
                        "Naru Test",
                        "Naru",
                        "Webhook Test",
                        "Naru v2.1 webhook connectivity test (OTP 123456 masked)",
                        "system");
                try {
                    WebhookClient.sendBatch(url, preset, Collections.singletonList(ev), now);
                    runOnUiIfAlive(new Runnable() {
                        @Override
                        public void run() {
                            toast(L.t("웹훅 테스트 전송 성공!", "Test webhook sent!"));
                        }
                    });
                } catch (final Exception e) {
                    runOnUiIfAlive(new Runnable() {
                        @Override
                        public void run() {
                            toast(L.t("웹훅 테스트 실패: ", "Test webhook failed: ") + e.getMessage());
                        }
                    });
                }
            }
        });
    }

    private void launchExternalActivity(Intent intent, String errorMsg) {
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            toast(errorMsg);
        }
    }

    private void runInBackground(Runnable task) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        try {
            bgExec.execute(task);
        } catch (RejectedExecutionException ignored) {
        }
    }

    private void runOnUiIfAlive(final Runnable task) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing() && !isDestroyed()) {
                    task.run();
                }
            }
        });
    }

    private void showOAuthBanner(String text, boolean isError) {
        lastBannerText = clipMsg(text);
        lastBannerError = isError;
        UiKit.applyBannerState(this, oauthBannerWrap, oauthBannerText, lastBannerText, isError);
        OnboardingWizard.onOAuthBanner(lastBannerText, isError);
    }

    private void restoreBannerIfAny() {
        UiKit.applyBannerState(this, oauthBannerWrap, oauthBannerText, lastBannerText, lastBannerError);
    }

    private void clearOAuthBanner() {
        lastBannerText = "";
        lastBannerError = false;
        UiKit.applyBannerState(this, oauthBannerWrap, oauthBannerText, "", false);
    }

    private static String clipMsg(String s) {
        if (s == null) {
            return "";
        }
        String clean = s.replace('\r', ' ').replace('\n', ' ').trim();
        return EventRules.clip(clean, MAX_USER_MSG_CHARS);
    }

    @Override
    public void toast(String msg) {
        if (!isFinishing() && !isDestroyed()) {
            Toast.makeText(this, clipMsg(msg), Toast.LENGTH_SHORT).show();
        }
    }
}
