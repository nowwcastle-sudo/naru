package io.github.nowwcastle.naru;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Programmatic pure-Android host shell for Naru v2.0.
 * Delegates Tab 1 (SettingsTab) and Tab 2 (QuickFixTab), runs DB/crypto/App-query/OAuth work
 * off the UI thread, and manages API 29-36 WindowInsets & OAuth loopback/scheme callbacks.
 */
public final class MainActivity extends Activity implements SettingsTab.Host, QuickFixTab.Host {

    private static final int REQ_SAF_TREE = 1001;
    private static final int REQ_POST_NOTI = 1002;
    private static final int REQ_SMS = 1003;
    private static final long LOOPBACK_TIMEOUT_MS = 180_000L;

    private final ExecutorService bgExec = Executors.newSingleThreadExecutor();

    private int activeTab = 0;
    private boolean expandSaf = false;
    private boolean expandSecurity = false;
    private boolean expandWebhook = false;

    private Button tab1Btn;
    private Button tab2Btn;
    private FrameLayout contentContainer;
    private TextView oauthBanner;

    private volatile OAuthPkce.LoopbackReceiver activeLoopback;
    private volatile Thread activeLoopbackThread;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Config.ensureNaruKey(this);
        buildShell();
        handleIntent(getIntent());
        renderCurrentTab();
        BridgeService.start(this);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (isNotificationListenerEnabled()) {
            NotiService.requestRebindIfNeeded(this);
        }
        renderCurrentTab();
    }

    @Override
    protected void onDestroy() {
        closeActiveLoopback();
        bgExec.shutdownNow();
        super.onDestroy();
    }

    private void buildShell() {
        UiKit.ShellViews views = UiKit.buildShell(
                this,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        activeTab = 0;
                        renderCurrentTab();
                    }
                },
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        activeTab = 1;
                        renderCurrentTab();
                    }
                });
        tab1Btn = views.tab1Btn;
        tab2Btn = views.tab2Btn;
        oauthBanner = views.oauthBanner;
        contentContainer = views.contentContainer;
        setContentView(views.root);
        views.root.requestApplyInsets();
    }

    private void renderCurrentTab() {
        if (contentContainer == null || isFinishing() || isDestroyed()) {
            return;
        }
        int uncl = OutboxStore.get(this).unclassifiedCount();
        tab2Btn.setText(uncl > 0 ? "미분류 빠른 교정 (" + uncl + ")" : "미분류 빠른 교정");
        UiKit.styleTabButton(this, tab1Btn, activeTab == 0);
        UiKit.styleTabButton(this, tab2Btn, activeTab == 1);

        contentContainer.removeAllViews();

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(
                UiKit.dp(this, 14), UiKit.dp(this, 12), UiKit.dp(this, 14), UiKit.dp(this, 24));
        scroll.addView(body);

        if (activeTab == 0) {
            SettingsTab.render(this, this, body);
        } else {
            QuickFixTab.render(this, this, body);
        }
        contentContainer.addView(scroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    }

    @Override
    public void refreshTab() {
        renderCurrentTab();
    }

    @Override
    public void applyTagChoice(
            final OutboxStore.UnclassifiedGroupRow group,
            final String overrideKey,
            final String tag) {
        if (isFinishing() || isDestroyed() || group == null || tag == null) {
            return;
        }
        final String targetKey = (overrideKey == null || overrideKey.trim().isEmpty())
                ? group.groupKey : overrideKey.trim();
        try {
            bgExec.execute(new Runnable() {
                @Override
                public void run() {
                    OutboxStore.get(MainActivity.this).assignTagOverride(
                            MainActivity.this,
                            targetKey,
                            tag,
                            group.pkg,
                            group.app,
                            group.channelId,
                            group.sender,
                            group.sampleTitle,
                            group.sampleBody);
                    SinkDispatcher.onEventQueued(MainActivity.this);
                    runOnUiIfAlive(new Runnable() {
                        @Override
                        public void run() {
                            toast("'" + tag + "' 태그 적용됨");
                            renderCurrentTab();
                        }
                    });
                }
            });
        } catch (RejectedExecutionException ignored) {
            // Activity shutting down via onDestroy().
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
                "알림 접근 설정 화면을 열 수 없습니다.");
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
                    "배터리 최적화 설정을 열 수 없습니다.");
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
            toast("SAF 폴더 선택기를 열 수 없습니다.");
        }
    }

    @Override
    public void startDrivePkceFlow() {
        String clientId = Config.effectiveClientId(this);
        if (clientId.isEmpty()) {
            toast("Custom OAuth Client ID를 먼저 입력하세요.");
            return;
        }
        String mode = Config.oauthRedirectMode(this);
        closeActiveLoopback();

        final String redirectUri;
        OAuthPkce.LoopbackReceiver newReceiver = null;
        if (OAuthPkce.REDIRECT_MODE_LOOPBACK.equals(mode)) {
            try {
                newReceiver = new OAuthPkce.LoopbackReceiver();
                redirectUri = newReceiver.redirectUri();
            } catch (IOException e) {
                toast("로컬 루프백 수신기 시작 실패: " + e.getMessage());
                return;
            }
        } else if (OAuthPkce.REDIRECT_MODE_REVERSE.equals(mode)) {
            redirectUri = OAuthPkce.reverseClientIdRedirectUri(clientId);
            if (redirectUri.isEmpty() || !SettingsTab.isReverseRedirectSupported(this, clientId)) {
                toast("이 APK에는 Reverse Client ID 스킴이 등록되어 있지 않습니다. '로컬 루프백' 또는 '커스텀 스킴'을 선택하세요.");
                return;
            }
        } else {
            redirectUri = OAuthPkce.REDIRECT_URI;
        }

        String verifier = OAuthPkce.generateCodeVerifier();
        String state = OAuthPkce.generateState();
        String challenge = OAuthPkce.codeChallengeS256(verifier);
        Config.savePkcePending(this, verifier, state, clientId, redirectUri);

        if (newReceiver != null) {
            startLoopbackAwaitThread(newReceiver);
            showOAuthBanner("로컬 루프백 대기 중 (" + redirectUri + ")...", false);
        }

        String authUrl = OAuthPkce.buildAuthUrl(clientId, redirectUri, challenge, state);
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(authUrl));
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            closeActiveLoopback();
            Config.clearPkcePending(this);
            toast("브라우저를 열 수 없습니다.");
        } catch (Exception e) {
            closeActiveLoopback();
            Config.clearPkcePending(this);
            toast("브라우저를 열 수 없습니다: " + e.getMessage());
        }
    }

    private void startLoopbackAwaitThread(final OAuthPkce.LoopbackReceiver receiver) {
        activeLoopback = receiver;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final String callbackUri = receiver.awaitRedirectUri(LOOPBACK_TIMEOUT_MS);
                    runOnUiIfAlive(new Runnable() {
                        @Override
                        public void run() {
                            completeOAuthCallback(callbackUri);
                        }
                    });
                } catch (final IOException e) {
                    if (activeLoopback == receiver && !isFinishing() && !isDestroyed()) {
                        runOnUiIfAlive(new Runnable() {
                            @Override
                            public void run() {
                                Config.clearPkcePending(MainActivity.this);
                                showOAuthBanner("OAuth 루프백 대기 종료: " + e.getMessage(), true);
                            }
                        });
                    }
                } finally {
                    try {
                        receiver.close();
                    } catch (IOException ignored) {
                        // Best-effort socket close.
                    }
                    if (activeLoopback == receiver) {
                        activeLoopback = null;
                    }
                }
            }
        }, "naru-oauth-loopback");
        t.setDaemon(true);
        activeLoopbackThread = t;
        t.start();
    }

    private void closeActiveLoopback() {
        OAuthPkce.LoopbackReceiver prev = activeLoopback;
        activeLoopback = null;
        if (prev != null) {
            try {
                prev.close();
            } catch (IOException ignored) {
                // Best-effort close.
            }
        }
        Thread prevThread = activeLoopbackThread;
        activeLoopbackThread = null;
        if (prevThread != null) {
            prevThread.interrupt();
        }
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
        boolean isCustom = OAuthPkce.EXPECTED_SCHEME.equals(scheme);
        boolean isReverse = scheme != null
                && scheme.startsWith("com.googleusercontent.apps.")
                && OAuthPkce.EXPECTED_PATH.equals(path);
        if (!isCustom && !isReverse) {
            return;
        }
        setIntent(new Intent(this, MainActivity.class));
        completeOAuthCallback(data.toString());
    }

    private void completeOAuthCallback(String uriStr) {
        closeActiveLoopback();

        final String verifier = Config.pkceVerifier(this);
        final String expectedState = Config.pkceState(this);
        final String clientId = Config.pkceClientId(this);
        final String expectedRedirect = Config.pkceRedirectUri(this);
        final String clientSecret = Config.customClientSecret(this);

        final String code;
        try {
            code = OAuthPkce.extractAuthCode(uriStr, expectedState, expectedRedirect);
        } catch (Exception e) {
            Config.clearPkcePending(this);
            showOAuthBanner("Google Drive 연결 실패: " + e.getMessage(), true);
            return;
        } finally {
            Config.clearPkcePending(this);
        }

        if (verifier.isEmpty() || clientId.isEmpty()) {
            showOAuthBanner("OAuth 세션 정보가 만료되었습니다. 다시 시도하세요.", true);
            return;
        }

        showOAuthBanner("Google Drive 토큰 교환 중...", false);
        runInBackground(new Runnable() {
            @Override
            public void run() {
                try {
                    OAuthPkce.TokenResult res = OAuthPkce.exchangeCode(
                            null, clientId, clientSecret, code, verifier, expectedRedirect);
                    String refreshToken = res.refreshToken;
                    if (refreshToken == null || refreshToken.isEmpty()) {
                        refreshToken = Config.driveRefreshToken(MainActivity.this);
                    }
                    if (refreshToken == null || refreshToken.isEmpty()) {
                        throw new IllegalStateException(
                                "refresh_token을 받지 못했습니다. Google 계정 권한 철회 후 다시 시도하세요.");
                    }
                    String email = "";
                    try {
                        DriveClient dc = new DriveClient(refreshToken, clientId, clientSecret);
                        String aboutEmail = dc.getAboutEmail();
                        if (aboutEmail != null) {
                            email = aboutEmail;
                        }
                    } catch (Exception ignored) {
                        // Email lookup is best-effort.
                    }
                    Config.saveDriveConnection(MainActivity.this, refreshToken, email);
                    BridgeService.start(MainActivity.this);
                    SinkDispatcher.ensureDriveKitAsync(MainActivity.this);
                    SinkDispatcher.kickAll(MainActivity.this);
                    final String displayEmail = email;
                    runOnUiIfAlive(new Runnable() {
                        @Override
                        public void run() {
                            showOAuthBanner("Google Drive 연결 완료"
                                    + (displayEmail.isEmpty() ? "" : " (" + displayEmail + ")"), false);
                            renderCurrentTab();
                        }
                    });
                } catch (final Exception e) {
                    runOnUiIfAlive(new Runnable() {
                        @Override
                        public void run() {
                            showOAuthBanner("Drive 토큰 교환 오류: " + e.getMessage(), true);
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
                    // Best-effort persistable grant.
                }
                String label = SafAudioCollector.extractTreeLabel(this, treeUri);
                Config.setSafTree(this, treeUri, label);
                if (Config.audioEnabled(this)) {
                    SinkDispatcher.kickAudio(this);
                }
                toast("녹음 폴더 선택됨: " + label);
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
        toast("앱 목록 불러오는 중...");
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
            toast("웹훅 URL을 먼저 입력하세요.");
            return;
        }
        final WebhookClient.WebhookPreset preset = Config.webhookPreset(this);
        toast("테스트 웹훅 전송 중...");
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
                        "Naru v2.0 webhook connectivity test (OTP 123456 masked)",
                        "system");
                try {
                    WebhookClient.sendBatch(url, preset, Collections.singletonList(ev), now);
                    runOnUiIfAlive(new Runnable() {
                        @Override
                        public void run() {
                            toast("웹훅 테스트 전송 성공!");
                        }
                    });
                } catch (final Exception e) {
                    runOnUiIfAlive(new Runnable() {
                        @Override
                        public void run() {
                            toast("웹훅 테스트 실패: " + e.getMessage());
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
            // Activity shutting down via onDestroy().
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
        if (oauthBanner == null) {
            return;
        }
        oauthBanner.setVisibility(View.VISIBLE);
        oauthBanner.setText(text);
        oauthBanner.setBackground(UiKit.pillDrawable(
                this, isError ? UiKit.COLOR_WARN_BG : UiKit.COLOR_PRIMARY_SOFT, 8));
        oauthBanner.setTextColor(isError ? UiKit.COLOR_WARN_FG : UiKit.COLOR_PRIMARY);
    }

    @Override
    public void toast(String msg) {
        if (!isFinishing() && !isDestroyed()) {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        }
    }
}
