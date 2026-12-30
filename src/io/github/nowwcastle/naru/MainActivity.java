package io.github.nowwcastle.naru;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Programmatic pure-Android UI for Naru v2.0.
 * Tab 1: Connection, 3-step onboarding & collapsible settings.
 * Tab 2: Unclassified quick-fix cards (48h / max 50) with one-way tag_feedback.
 */
public final class MainActivity extends Activity {

    private static final int REQ_SAF_TREE = 1001;
    private static final int REQ_POST_NOTI = 1002;
    private static final int REQ_SMS = 1003;

    private static final int COLOR_BG = Color.parseColor("#F5F6F8");
    private static final int COLOR_CARD = Color.WHITE;
    private static final int COLOR_PRIMARY = Color.parseColor("#1D4ED8");
    private static final int COLOR_PRIMARY_SOFT = Color.parseColor("#EFF6FF");
    private static final int COLOR_WARN_BG = Color.parseColor("#FEF3C7");
    private static final int COLOR_WARN_FG = Color.parseColor("#92400E");
    private static final int COLOR_OK = Color.parseColor("#15803D");
    private static final int COLOR_MUTED = Color.parseColor("#6B7280");
    private static final int COLOR_TEXT = Color.parseColor("#111827");
    private static final int COLOR_BORDER = Color.parseColor("#E5E7EB");

    private final ExecutorService bgExec = Executors.newSingleThreadExecutor();

    private int activeTab = 0;
    private boolean expandSaf = false;
    private boolean expandSecurity = false;
    private boolean expandWebhook = false;

    private Button tab1Btn;
    private Button tab2Btn;
    private FrameLayout contentContainer;
    private TextView oauthBanner;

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
        renderCurrentTab();
    }

    @Override
    protected void onDestroy() {
        bgExec.shutdownNow();
        super.onDestroy();
    }

    private void buildShell() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BG);
        root.setFitsSystemWindows(true);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setBackgroundColor(COLOR_CARD);
        header.setPadding(dp(16), dp(14), dp(16), dp(10));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText(R.string.app_name);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(COLOR_TEXT);
        titleRow.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView variantBadge = new TextView(this);
        variantBadge.setText(Config.isFullVariant(this) ? "v2.0 FULL" : "v2.0 CORE");
        variantBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        variantBadge.setTypeface(null, Typeface.BOLD);
        variantBadge.setTextColor(COLOR_PRIMARY);
        variantBadge.setBackground(pillDrawable(COLOR_PRIMARY_SOFT, 12));
        variantBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        titleRow.addView(variantBadge);
        header.addView(titleRow);

        oauthBanner = new TextView(this);
        oauthBanner.setVisibility(View.GONE);
        oauthBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        oauthBanner.setPadding(dp(10), dp(8), dp(10), dp(8));
        oauthBanner.setBackground(pillDrawable(COLOR_PRIMARY_SOFT, 8));
        LinearLayout.LayoutParams bannerLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bannerLp.topMargin = dp(8);
        header.addView(oauthBanner, bannerLp);

        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tabBarLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tabBarLp.topMargin = dp(10);

        tab1Btn = new Button(this);
        tab1Btn.setText("연결 & 설정");
        tab1Btn.setAllCaps(false);
        tab1Btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                activeTab = 0;
                renderCurrentTab();
            }
        });
        LinearLayout.LayoutParams t1Lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        t1Lp.rightMargin = dp(6);
        tabBar.addView(tab1Btn, t1Lp);

        tab2Btn = new Button(this);
        tab2Btn.setText("미분류 빠른 교정");
        tab2Btn.setAllCaps(false);
        tab2Btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                activeTab = 1;
                renderCurrentTab();
            }
        });
        tabBar.addView(tab2Btn, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        header.addView(tabBar, tabBarLp);
        root.addView(header);

        View divider = new View(this);
        divider.setBackgroundColor(COLOR_BORDER);
        root.addView(divider, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));

        contentContainer = new FrameLayout(this);
        root.addView(contentContainer, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
    }

    private void updateTabChrome() {
        int uncl = OutboxStore.get(this).unclassifiedCount();
        tab2Btn.setText(uncl > 0 ? "미분류 빠른 교정 (" + uncl + ")" : "미분류 빠른 교정");

        styleTabButton(tab1Btn, activeTab == 0);
        styleTabButton(tab2Btn, activeTab == 1);
    }

    private void styleTabButton(Button b, boolean selected) {
        if (selected) {
            b.setBackground(pillDrawable(COLOR_PRIMARY, 10));
            b.setTextColor(Color.WHITE);
            b.setTypeface(null, Typeface.BOLD);
        } else {
            b.setBackground(pillDrawable(COLOR_BG, 10));
            b.setTextColor(COLOR_TEXT);
            b.setTypeface(null, Typeface.NORMAL);
        }
        b.setPadding(dp(10), dp(8), dp(10), dp(8));
    }

    private void renderCurrentTab() {
        if (contentContainer == null) {
            return;
        }
        updateTabChrome();
        contentContainer.removeAllViews();

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(14), dp(12), dp(14), dp(24));
        scroll.addView(body);

        if (activeTab == 0) {
            renderTab1(body);
        } else {
            renderTab2(body);
        }
        contentContainer.addView(scroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    }

    private void renderTab1(LinearLayout parent) {
        addStatusCard(parent);
        addOnboardingStep1Card(parent);
        addOnboardingStep2Card(parent);
        addOnboardingStep3Card(parent);
        addSafSection(parent);
        addSecuritySection(parent);
        addWebhookSection(parent);
    }

    private void addStatusCard(LinearLayout parent) {
        LinearLayout card = makeCard(parent);
        addCardTitle(card, "브리지 상태 & 제어");

        OutboxStore db = OutboxStore.get(this);
        int drivePending = db.pendingEventsCount(OutboxStore.SINK_GDRIVE);
        int audioPending = db.pendingAudioCount();
        int webhookPending = db.pendingEventsCount(OutboxStore.SINK_WEBHOOK);
        int unclCount = db.unclassifiedCount();

        TextView status = new TextView(this);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        status.setTextColor(Config.enabled(this) ? COLOR_OK : COLOR_WARN_FG);
        status.setText((Config.enabled(this) ? "수집·전송 활성" : "전체 일시정지됨")
                + "\nDrive 대기: " + drivePending + "건 · 녹음 대기: " + audioPending + "건"
                + "\nWebhook 대기: " + webhookPending + "건 · 미분류: " + unclCount + "그룹");
        card.addView(status);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(10);

        Button toggleBtn = makeActionButton(Config.enabled(this) ? "전체 일시정지" : "전체 재개",
                !Config.enabled(this));
        toggleBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean next = !Config.enabled(MainActivity.this);
                Config.setEnabled(MainActivity.this, next);
                BridgeService.refresh(MainActivity.this);
                if (next) {
                    SinkDispatcher.kickAll(MainActivity.this);
                }
                renderCurrentTab();
            }
        });
        LinearLayout.LayoutParams b1Lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        b1Lp.rightMargin = dp(8);
        row.addView(toggleBtn, b1Lp);

        Button syncBtn = makeActionButton("지금 동기화", false);
        syncBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                SinkDispatcher.kickAll(MainActivity.this);
                toast("동기화를 시작했습니다.");
                renderCurrentTab();
            }
        });
        row.addView(syncBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(row, rowLp);
    }

    private void addOnboardingStep1Card(LinearLayout parent) {
        LinearLayout card = makeCard(parent);
        addCardTitle(card, "1단계 · 권한 설정");

        boolean notiListenerOk = isNotificationListenerEnabled();
        addPermissionRow(card,
                "알림 접근 권한",
                notiListenerOk ? "허용됨" : "필요 (수집 핵심)",
                notiListenerOk,
                "설정 열기",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
                    }
                });

        boolean batteryOk = isBatteryOptimizationIgnored();
        addPermissionRow(card,
                "배터리 최적화 예외",
                batteryOk ? "허용됨" : "권장 (백그라운드 유지)",
                batteryOk,
                "예외 허용",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        requestBatteryExemption();
                    }
                });

        if (Build.VERSION.SDK_INT >= 33) {
            boolean postNotiOk = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
            addPermissionRow(card,
                    "상태 알림 권한 (Android 13+)",
                    postNotiOk ? "허용됨" : "필요",
                    postNotiOk,
                    "권한 요청",
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_POST_NOTI);
                        }
                    });
        }

        if (Config.isFullVariant(this)) {
            boolean smsPermOk = checkSelfPermission(Manifest.permission.RECEIVE_SMS)
                    == PackageManager.PERMISSION_GRANTED;
            addPermissionRow(card,
                    "SMS 수신 권한 (full 전용)",
                    smsPermOk ? "허용됨" : "선택",
                    smsPermOk,
                    "SMS 권한 요청",
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            requestPermissions(new String[]{Manifest.permission.RECEIVE_SMS}, REQ_SMS);
                        }
                    });

            addSwitchRow(card, "SMS 수집 사용", Config.rawSmsEnabled(this), true,
                    new CompoundButton.OnCheckedChangeListener() {
                        @Override
                        public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                            Config.setSmsEnabled(MainActivity.this, isChecked);
                        }
                    });
        }

        addSwitchRow(card, "앱 알림 수집 사용", Config.notiEnabled(this), true,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        Config.setNotiEnabled(MainActivity.this, isChecked);
                    }
                });
    }

    private void addOnboardingStep2Card(LinearLayout parent) {
        LinearLayout card = makeCard(parent);
        addCardTitle(card, "2단계 · Google Drive 연결 (PKCE)");

        boolean connected = Config.isDriveConnected(this);
        String email = Config.driveEmail(this);
        String rootId = Config.driveRootFolderId(this);

        TextView statusTv = new TextView(this);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        if (connected) {
            statusTv.setTextColor(COLOR_OK);
            statusTv.setText("연결됨: " + (email.isEmpty() ? "(계정 이메일 확인 중)" : email)
                    + "\n보관 폴더: Naru_Archive/"
                    + (rootId.isEmpty() ? " (첫 동기화 시 자동 생성)" : " (" + shortenId(rootId) + ")")
                    + (Config.drivePaused(this) ? "\n상태: 일시정지됨" : "\n상태: 자동 동기화 활성"));
        } else {
            statusTv.setTextColor(COLOR_MUTED);
            statusTv.setText("미연결 · drive.file 최소 권한(OAuth 2.0 PKCE)으로 Naru_Archive/에만 접근합니다.");
        }
        card.addView(statusTv);

        TextView cidLabel = makeSmallLabel("Custom OAuth Client ID (빌드 기본값이 비어 있으면 필수)");
        card.addView(cidLabel);

        final EditText cidInput = new EditText(this);
        cidInput.setSingleLine(true);
        cidInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        cidInput.setHint("xxxx.apps.googleusercontent.com");
        cidInput.setText(Config.customClientId(this));
        card.addView(cidInput);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams btnRowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        btnRowLp.topMargin = dp(8);

        Button connectBtn = makeActionButton(connected ? "Drive 재연결" : "Google Drive 연결", true);
        connectBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Config.setCustomClientId(MainActivity.this, cidInput.getText().toString());
                startDrivePkceFlow();
            }
        });
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        btnRow.addView(connectBtn, cLp);

        if (connected) {
            cLp.rightMargin = dp(8);
            Button pauseBtn = makeActionButton(Config.drivePaused(this) ? "Drive 재개" : "Drive 일시정지", false);
            pauseBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    boolean nextPaused = !Config.drivePaused(MainActivity.this);
                    Config.setDrivePaused(MainActivity.this, nextPaused);
                    if (!nextPaused) {
                        SinkDispatcher.kickAll(MainActivity.this);
                    }
                    BridgeService.refresh(MainActivity.this);
                    renderCurrentTab();
                }
            });
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            pLp.rightMargin = dp(8);
            btnRow.addView(pauseBtn, pLp);

            Button discBtn = makeActionButton("해제", false);
            discBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmDisconnectDrive();
                }
            });
            btnRow.addView(discBtn, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }

        card.addView(btnRow, btnRowLp);
    }

    private void addOnboardingStep3Card(LinearLayout parent) {
        LinearLayout card = makeCard(parent);
        addCardTitle(card, "3단계 · NARU_KEY 암호화 키");

        String key = Config.ensureNaruKey(this);
        TextView keyTv = new TextView(this);
        keyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        keyTv.setTypeface(Typeface.MONOSPACE);
        keyTv.setTextColor(COLOR_TEXT);
        keyTv.setText("활성 키: " + maskKeyDisplay(key));
        card.addView(keyTv);

        TextView hintTv = makeSmallLabel("이 키는 기기와 개인 AI 환경(NARU_KEY)에만 보관하세요. 분실 시 기존 암호문을 복호화할 수 없습니다.");
        card.addView(hintTv);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(8);

        Button copyBtn = makeActionButton("키 복사", true);
        copyBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyNaruKeyToClipboard();
            }
        });
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = dp(6);
        row.addView(copyBtn, lp1);

        Button genBtn = makeActionButton("새 키 생성", false);
        genBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmRegenerateKey();
            }
        });
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp2.rightMargin = dp(6);
        row.addView(genBtn, lp2);

        Button importBtn = makeActionButton("가져오기", false);
        importBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showImportKeyDialog();
            }
        });
        row.addView(importBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        card.addView(row, rowLp);
    }

    private void addSafSection(LinearLayout parent) {
        LinearLayout card = makeCard(parent);
        LinearLayout body = addCollapsibleHeader(card, "녹음 백업 (SAF)", expandSaf, new Runnable() {
            @Override
            public void run() {
                expandSaf = !expandSaf;
                renderCurrentTab();
            }
        });
        if (!expandSaf) {
            return;
        }

        addSwitchRow(body, "녹음 백업 사용 (기본 OFF)", Config.audioEnabled(this), true,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        Config.setAudioEnabled(MainActivity.this, isChecked);
                        if (isChecked) {
                            SinkDispatcher.kickAudio(MainActivity.this);
                        }
                        renderCurrentTab();
                    }
                });

        String treeUri = Config.safTreeUri(this);
        String label = Config.safTreeLabel(this);
        long sinceMs = Config.audioSinceMs(this);
        int pendingAudio = OutboxStore.get(this).pendingAudioCount();

        TextView info = new TextView(this);
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        info.setTextColor(COLOR_MUTED);
        if (treeUri.isEmpty()) {
            info.setText("선택된 폴더 없음 (선택한 폴더의 신규 녹음만 단방향 업로드)");
        } else {
            info.setText("폴더: " + (label.isEmpty() ? treeUri : label)
                    + "\n기준 시각: " + formatDateTime(sinceMs) + " 이후 파일"
                    + "\n업로드 대기: " + pendingAudio + "건");
        }
        body.addView(info);

        Button pickBtn = makeActionButton("녹음 폴더 선택 (SAF)", false);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pLp.topMargin = dp(8);
        pickBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                startActivityForResult(intent, REQ_SAF_TREE);
            }
        });
        body.addView(pickBtn, pLp);
    }

    private void addSecuritySection(LinearLayout parent) {
        LinearLayout card = makeCard(parent);
        LinearLayout body = addCollapsibleHeader(card, "보안 & 개인정보", expandSecurity, new Runnable() {
            @Override
            public void run() {
                expandSecurity = !expandSecurity;
                renderCurrentTab();
            }
        });
        if (!expandSecurity) {
            return;
        }

        boolean encText = Config.encryptText(this);
        if (!encText) {
            addWarningBanner(body,
                    "평문 모드 활성화됨: Drive JSONL에 평문(마스킹 강제)으로 저장됩니다. 민감정보 마스킹이 강제 잠금됩니다.");
        }

        addSwitchRow(body, "텍스트 암호화 (AES-256-GCM)", encText, true,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        if (!isChecked) {
                            confirmPlaintextTextMode();
                        } else {
                            Config.setEncryptText(MainActivity.this, true);
                            renderCurrentTab();
                        }
                    }
                });

        addSwitchRow(body, "녹음 파일 암호화 (.m4a.naru)", Config.encryptAudio(this), true,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        Config.setEncryptAudio(MainActivity.this, isChecked);
                    }
                });

        addSwitchRow(body,
                encText ? "민감정보 마스킹 (OTP/카드/계좌/주민번호)" : "민감정보 마스킹 (평문 모드 강제 ON)",
                Config.maskSensitive(this),
                encText,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        Config.setMaskSensitive(MainActivity.this, isChecked);
                    }
                });

        Set<String> excluded = Config.excludedApps(this);
        TextView exclInfo = makeSmallLabel("현재 제외 앱: " + excluded.size() + "개");
        body.addView(exclInfo);

        Button exclBtn = makeActionButton("제외 앱 선택", false);
        LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        eLp.topMargin = dp(6);
        exclBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showExcludedAppsDialog();
            }
        });
        body.addView(exclBtn, eLp);
    }

    private void addWebhookSection(LinearLayout parent) {
        LinearLayout card = makeCard(parent);
        LinearLayout body = addCollapsibleHeader(card, "웹훅 연동 (선택 사항)", expandWebhook, new Runnable() {
            @Override
            public void run() {
                expandWebhook = !expandWebhook;
                renderCurrentTab();
            }
        });
        if (!expandWebhook) {
            return;
        }

        addWarningBanner(body,
                "외부 전송 경고: 웹훅은 외부 서버로 평문(강제 마스킹 적용)으로 전송됩니다. 개인 저장만 원하면 꺼 두세요.");

        addSwitchRow(body, "웹훅 사용 (기본 OFF)", Config.webhookEnabled(this), true,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        boolean wasEnabled = Config.webhookEnabled(MainActivity.this);
                        if (isChecked && !wasEnabled) {
                            OutboxStore.get(MainActivity.this).initWebhookCursorToHead();
                        }
                        Config.setWebhookEnabled(MainActivity.this, isChecked);
                        if (isChecked) {
                            SinkDispatcher.kickAll(MainActivity.this);
                        }
                        BridgeService.refresh(MainActivity.this);
                    }
                });

        body.addView(makeSmallLabel("프리셋 (5–10초 요약 묶음)"));
        final WebhookClient.WebhookPreset[] presets = new WebhookClient.WebhookPreset[]{
                WebhookClient.WebhookPreset.STANDARD,
                WebhookClient.WebhookPreset.DISCORD,
                WebhookClient.WebhookPreset.SLACK
        };
        Spinner presetSpinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(
                this,
                android.R.layout.simple_spinner_item,
                new String[]{"Standard Naru JSON", "Discord", "Slack"});
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        presetSpinner.setAdapter(adapter);
        WebhookClient.WebhookPreset curPreset = Config.webhookPreset(this);
        for (int i = 0; i < presets.length; i++) {
            if (presets[i] == curPreset) {
                presetSpinner.setSelection(i, false);
                break;
            }
        }
        presetSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parentView, View view, int pos, long id) {
                Config.setWebhookPreset(MainActivity.this, presets[pos]);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parentView) {}
        });
        body.addView(presetSpinner);

        body.addView(makeSmallLabel("웹훅 URL"));
        final EditText urlInput = new EditText(this);
        urlInput.setSingleLine(true);
        urlInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlInput.setHint("https://...");
        urlInput.setText(Config.webhookUrl(this));
        body.addView(urlInput);

        LinearLayout urlBtnRow = new LinearLayout(this);
        urlBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        uLp.topMargin = dp(6);

        Button saveUrlBtn = makeActionButton("URL 저장", false);
        saveUrlBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Config.setWebhookUrl(MainActivity.this, urlInput.getText().toString());
                toast("웹훅 URL 저장됨");
                SinkDispatcher.kickAll(MainActivity.this);
            }
        });
        LinearLayout.LayoutParams suLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        suLp.rightMargin = dp(8);
        urlBtnRow.addView(saveUrlBtn, suLp);

        Button testBtn = makeActionButton("웹훅 테스트", true);
        testBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String url = urlInput.getText().toString().trim();
                Config.setWebhookUrl(MainActivity.this, url);
                sendTestWebhook(url);
            }
        });
        urlBtnRow.addView(testBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(urlBtnRow, uLp);

        body.addView(makeSmallLabel("태그 필터 (체크 없으면 전체 전송)"));
        addWebhookTagCheckboxes(body);

        body.addView(makeSmallLabel("앱 필터 (체크 없으면 전체 전송)"));
        addWebhookAppCheckboxes(body);
    }

    private void addWebhookTagCheckboxes(LinearLayout body) {
        final Set<String> selected = new LinkedHashSet<String>(Config.webhookTagFilters(this));
        List<String> tags = new ArrayList<String>(EventRules.DEFAULT_TAGS);
        tags.remove("ignore");
        tags.add("unclassified");

        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        for (final String tag : tags) {
            CheckBox cb = new CheckBox(this);
            cb.setText(tag);
            cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            cb.setChecked(selected.contains(tag));
            cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                    if (isChecked) {
                        selected.add(tag);
                    } else {
                        selected.remove(tag);
                    }
                    Config.setWebhookTagFilters(MainActivity.this, selected);
                }
            });
            grid.addView(cb);
        }
        body.addView(grid);
    }

    private void addWebhookAppCheckboxes(LinearLayout body) {
        final Set<String> selected = new LinkedHashSet<String>(Config.webhookAppFilters(this));
        Set<String> candidates = new LinkedHashSet<String>(OutboxStore.get(this).seenPackages());
        candidates.addAll(selected);

        if (candidates.isEmpty()) {
            TextView empty = makeSmallLabel("수신된 앱 이력이 아직 없습니다 (전체 허용 상태).");
            body.addView(empty);
        } else {
            for (final String pkg : candidates) {
                CheckBox cb = new CheckBox(this);
                cb.setText(resolveAppLabel(pkg) + " (" + pkg + ")");
                cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                cb.setChecked(selected.contains(pkg));
                cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        if (isChecked) {
                            selected.add(pkg);
                        } else {
                            selected.remove(pkg);
                        }
                        Config.setWebhookAppFilters(MainActivity.this, selected);
                    }
                });
                body.addView(cb);
            }
        }

        Button pickAppsBtn = makeActionButton("설치된 앱에서 필터 추가", false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        pickAppsBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showWebhookAppPickerDialog();
            }
        });
        body.addView(pickAppsBtn, lp);
    }

    private void renderTab2(LinearLayout parent) {
        TextView intro = makeSmallLabel("최근 48시간 미분류 알림 그룹 (최대 50개). 태그를 지정하면 즉시 기기 내 규칙으로 반영되고 AI 피드백 이벤트가 단방향 전송됩니다.");
        parent.addView(intro);

        List<OutboxStore.UnclassifiedGroupRow> groups = OutboxStore.get(this).listUnclassifiedGroups();
        if (groups.isEmpty()) {
            LinearLayout card = makeCard(parent);
            TextView empty = new TextView(this);
            empty.setText("최근 48시간 내 미분류 알림이 없습니다.");
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            empty.setTextColor(COLOR_MUTED);
            empty.setPadding(0, dp(16), 0, dp(16));
            empty.setGravity(Gravity.CENTER);
            card.addView(empty);
            return;
        }

        for (final OutboxStore.UnclassifiedGroupRow group : groups) {
            LinearLayout card = makeCard(parent);

            TextView head = new TextView(this);
            head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            head.setTypeface(null, Typeface.BOLD);
            head.setTextColor(COLOR_TEXT);
            String appName = group.app.isEmpty() ? group.pkg : group.app;
            head.setText(appName + (group.channelId.isEmpty() ? "" : " · " + group.channelId)
                    + " (" + group.count + "건)");
            card.addView(head);

            TextView meta = new TextView(this);
            meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            meta.setTextColor(COLOR_MUTED);
            meta.setText("발신: " + (group.sender.isEmpty() ? "(없음)" : group.sender)
                    + " · " + formatDateTime(group.lastSeenMs));
            card.addView(meta);

            TextView sample = new TextView(this);
            sample.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            sample.setTextColor(COLOR_TEXT);
            sample.setMaxLines(3);
            sample.setEllipsize(TextUtils.TruncateAt.END);
            String preview = group.sampleTitle.isEmpty()
                    ? group.sampleBody
                    : (group.sampleBody.isEmpty() ? group.sampleTitle : group.sampleTitle + " — " + group.sampleBody);
            sample.setText(preview);
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            sLp.topMargin = dp(6);
            card.addView(sample, sLp);

            addTagChipsRows(card, group);
        }
    }

    private void addTagChipsRows(LinearLayout card, final OutboxStore.UnclassifiedGroupRow group) {
        List<String> chips = new ArrayList<String>(EventRules.DEFAULT_TAGS);
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);

        for (int i = 0; i < chips.size(); i++) {
            final String tag = chips.get(i);
            Button chip = makeChipButton(tag, "ignore".equals(tag));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    applyTagChoice(group, tag);
                }
            });
            LinearLayout target = i < 3 ? row1 : row2;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(3), dp(3), dp(3), dp(3));
            target.addView(chip, lp);
        }

        LinearLayout.LayoutParams r1Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        r1Lp.topMargin = dp(8);
        card.addView(row1, r1Lp);
        card.addView(row2);

        Button customBtn = makeChipButton("+ 커스텀 태그", false);
        customBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showCustomTagDialog(group);
            }
        });
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = dp(4);
        card.addView(customBtn, cLp);
    }

    private void applyTagChoice(OutboxStore.UnclassifiedGroupRow group, String tag) {
        OutboxStore.get(this).assignTagOverride(
                this,
                group.groupKey,
                tag,
                group.pkg,
                group.app,
                group.channelId,
                group.sender,
                group.sampleTitle,
                group.sampleBody);
        SinkDispatcher.onEventQueued(this);
        toast("'" + tag + "' 태그 적용됨");
        renderCurrentTab();
    }

    private void showCustomTagDialog(final OutboxStore.UnclassifiedGroupRow group) {
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("예: finance, family, work");
        new AlertDialog.Builder(this)
                .setTitle("커스텀 태그 입력")
                .setView(input)
                .setPositiveButton("적용", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String tag = input.getText().toString().trim().toLowerCase(Locale.US);
                        if (tag.isEmpty()) {
                            toast("태그를 입력하세요.");
                            return;
                        }
                        applyTagChoice(group, tag);
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void startDrivePkceFlow() {
        String clientId = Config.effectiveClientId(this);
        if (clientId.isEmpty()) {
            toast("Custom OAuth Client ID를 먼저 입력하세요.");
            return;
        }
        String verifier = OAuthPkce.generateCodeVerifier();
        String state = OAuthPkce.generateState();
        String challenge = OAuthPkce.codeChallengeS256(verifier);
        Config.savePkcePending(this, verifier, state, clientId);

        String authUrl = OAuthPkce.buildAuthUrl(clientId, OAuthPkce.REDIRECT_URI, challenge, state);
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(authUrl));
        try {
            startActivity(intent);
        } catch (Exception e) {
            Config.clearPkcePending(this);
            toast("브라우저를 열 수 없습니다: " + e.getMessage());
        }
    }

    private void handleIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) {
            return;
        }
        Uri data = intent.getData();
        if (data == null || !OAuthPkce.EXPECTED_SCHEME.equals(data.getScheme())) {
            return;
        }
        setIntent(new Intent(this, MainActivity.class));

        final String verifier = Config.pkceVerifier(this);
        final String expectedState = Config.pkceState(this);
        final String clientId = Config.pkceClientId(this);
        final String uriStr = data.toString();

        final String code;
        try {
            code = OAuthPkce.extractAuthCode(uriStr, expectedState);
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
        bgExec.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    OAuthPkce.TokenResult res = OAuthPkce.exchangeCode(
                            null, clientId, code, verifier, OAuthPkce.REDIRECT_URI);
                    String refreshToken = res.refreshToken;
                    if (refreshToken == null || refreshToken.isEmpty()) {
                        refreshToken = Config.driveRefreshToken(MainActivity.this);
                    }
                    if (refreshToken == null || refreshToken.isEmpty()) {
                        throw new IllegalStateException("refresh_token을 받지 못했습니다. Google 계정 권한 철회 후 다시 시도하세요.");
                    }
                    String email = "";
                    try {
                        DriveClient dc = new DriveClient(refreshToken, clientId);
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
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            showOAuthBanner("Google Drive 연결 완료"
                                    + (displayEmail.isEmpty() ? "" : " (" + displayEmail + ")"), false);
                            renderCurrentTab();
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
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

    private void copyNaruKeyToClipboard() {
        String key = Config.ensureNaruKey(this);
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) {
            toast("클립보드를 사용할 수 없습니다.");
            return;
        }
        ClipData clip = ClipData.newPlainText("NARU_KEY", key);
        if (Build.VERSION.SDK_INT >= 33) {
            PersistableBundle extras = new PersistableBundle();
            extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
            clip.getDescription().setExtras(extras);
        }
        cm.setPrimaryClip(clip);
        toast("NARU_KEY를 클립보드에 복사했습니다.");
    }

    private void confirmRegenerateKey() {
        new AlertDialog.Builder(this)
                .setTitle("새 NARU_KEY 생성")
                .setMessage("새 키를 생성하면 이후 암호화되는 이벤트·녹음만 새 키로 복호화됩니다. 계속할까요?")
                .setPositiveButton("생성", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        Config.regenerateNaruKey(MainActivity.this);
                        toast("새 NARU_KEY가 생성되었습니다.");
                        renderCurrentTab();
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void showImportKeyDialog() {
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("naru1_...");
        new AlertDialog.Builder(this)
                .setTitle("NARU_KEY 가져오기")
                .setView(input)
                .setPositiveButton("적용", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        try {
                            Config.setNaruKey(MainActivity.this, input.getText().toString());
                            toast("NARU_KEY를 적용했습니다.");
                            renderCurrentTab();
                        } catch (IllegalArgumentException e) {
                            toast("잘못된 키 형식: " + e.getMessage());
                        }
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void confirmDisconnectDrive() {
        new AlertDialog.Builder(this)
                .setTitle("Google Drive 연결 해제")
                .setMessage("기기 내 OAuth 연결 토큰을 삭제합니다. Drive에 이미 저장된 파일은 유지됩니다.")
                .setPositiveButton("해제", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        Config.disconnectDrive(MainActivity.this);
                        BridgeService.refresh(MainActivity.this);
                        renderCurrentTab();
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void confirmPlaintextTextMode() {
        new AlertDialog.Builder(this)
                .setTitle("평문 모드 전환 경고")
                .setMessage("텍스트 암호화를 끄면 Drive JSONL에 평문으로 저장됩니다. "
                        + "OTP/카드/계좌/주민번호 마스킹은 강제로 켜집니다. 계속할까요?")
                .setPositiveButton("평문 모드 켜기", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        Config.setEncryptText(MainActivity.this, false);
                        renderCurrentTab();
                    }
                })
                .setNegativeButton("취소", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        renderCurrentTab();
                    }
                })
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override
                    public void onCancel(DialogInterface dialog) {
                        renderCurrentTab();
                    }
                })
                .show();
    }

    private void showExcludedAppsDialog() {
        final List<AppEntry> apps = loadInstalledAndSeenApps();
        final Set<String> current = new LinkedHashSet<String>(Config.excludedApps(this));
        final String[] labels = new String[apps.size()];
        final boolean[] checked = new boolean[apps.size()];
        for (int i = 0; i < apps.size(); i++) {
            AppEntry entry = apps.get(i);
            labels[i] = entry.label + " (" + entry.pkg + ")";
            checked[i] = current.contains(entry.pkg);
        }
        new AlertDialog.Builder(this)
                .setTitle("제외 앱 선택")
                .setMultiChoiceItems(labels, checked, new DialogInterface.OnMultiChoiceClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which, boolean isChecked) {
                        checked[which] = isChecked;
                    }
                })
                .setPositiveButton("저장", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        Set<String> updated = new LinkedHashSet<String>();
                        for (int i = 0; i < apps.size(); i++) {
                            if (checked[i]) {
                                updated.add(apps.get(i).pkg);
                            }
                        }
                        Config.setExcludedApps(MainActivity.this, updated);
                        renderCurrentTab();
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void showWebhookAppPickerDialog() {
        final List<AppEntry> apps = loadInstalledAndSeenApps();
        final Set<String> current = new LinkedHashSet<String>(Config.webhookAppFilters(this));
        final String[] labels = new String[apps.size()];
        final boolean[] checked = new boolean[apps.size()];
        for (int i = 0; i < apps.size(); i++) {
            AppEntry entry = apps.get(i);
            labels[i] = entry.label + " (" + entry.pkg + ")";
            checked[i] = current.contains(entry.pkg);
        }
        new AlertDialog.Builder(this)
                .setTitle("웹훅 허용 앱 선택 (비우면 전체)")
                .setMultiChoiceItems(labels, checked, new DialogInterface.OnMultiChoiceClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which, boolean isChecked) {
                        checked[which] = isChecked;
                    }
                })
                .setPositiveButton("저장", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        Set<String> updated = new LinkedHashSet<String>();
                        for (int i = 0; i < apps.size(); i++) {
                            if (checked[i]) {
                                updated.add(apps.get(i).pkg);
                            }
                        }
                        Config.setWebhookAppFilters(MainActivity.this, updated);
                        renderCurrentTab();
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private void sendTestWebhook(final String url) {
        if (url.isEmpty()) {
            toast("웹훅 URL을 먼저 입력하세요.");
            return;
        }
        final WebhookClient.WebhookPreset preset = Config.webhookPreset(this);
        toast("테스트 웹훅 전송 중...");
        bgExec.execute(new Runnable() {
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
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            toast("웹훅 테스트 전송 성공!");
                        }
                    });
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            toast("웹훅 테스트 실패: " + e.getMessage());
                        }
                    });
                }
            }
        });
    }

    private boolean isNotificationListenerEnabled() {
        String flat = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        if (flat == null || flat.isEmpty()) {
            return false;
        }
        String target = new ComponentName(this, NotiService.class).flattenToString();
        return flat.contains(target);
    }

    private boolean isBatteryOptimizationIgnored() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    private void requestBatteryExemption() {
        try {
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    private static final class AppEntry {
        final String pkg;
        final String label;

        AppEntry(String pkg, String label) {
            this.pkg = pkg;
            this.label = label;
        }
    }

    @SuppressWarnings("deprecation")
    private List<AppEntry> loadInstalledAndSeenApps() {
        Set<String> pkgs = new LinkedHashSet<String>(OutboxStore.get(this).seenPackages());
        pkgs.addAll(Config.excludedApps(this));
        pkgs.addAll(Config.webhookAppFilters(this));
        PackageManager pm = getPackageManager();
        try {
            List<ApplicationInfo> installed = Build.VERSION.SDK_INT >= 33
                    ? pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
                    : pm.getInstalledApplications(0);
            for (ApplicationInfo ai : installed) {
                if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) == 0) {
                    pkgs.add(ai.packageName);
                }
            }
        } catch (Exception ignored) {
            // Fall back to seen/configured apps.
        }
        List<AppEntry> entries = new ArrayList<AppEntry>(pkgs.size());
        for (String pkg : pkgs) {
            entries.add(new AppEntry(pkg, resolveAppLabel(pkg)));
        }
        Collections.sort(entries, new Comparator<AppEntry>() {
            @Override
            public int compare(AppEntry a, AppEntry b) {
                return a.label.compareToIgnoreCase(b.label);
            }
        });
        return entries;
    }

    @SuppressWarnings("deprecation")
    private String resolveAppLabel(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = Build.VERSION.SDK_INT >= 33
                    ? pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
                    : pm.getApplicationInfo(pkg, 0);
            CharSequence cs = pm.getApplicationLabel(ai);
            if (cs != null && cs.length() > 0) {
                return cs.toString();
            }
        } catch (Exception ignored) {
            // Fall back to package name.
        }
        return pkg;
    }

    private LinearLayout makeCard(LinearLayout parent) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(pillDrawable(COLOR_CARD, 12));
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        parent.addView(card, lp);
        return card;
    }

    private void addCardTitle(LinearLayout card, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(COLOR_TEXT);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        card.addView(tv, lp);
    }

    private LinearLayout addCollapsibleHeader(
            LinearLayout card,
            String title,
            boolean expanded,
            final Runnable onToggle) {
        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onToggle.run();
            }
        });

        TextView titleTv = new TextView(this);
        titleTv.setText(title);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setTextColor(COLOR_TEXT);
        hdr.addView(titleTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = new TextView(this);
        arrow.setText(expanded ? "접기 ▲" : "펼치기 ▼");
        arrow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        arrow.setTextColor(COLOR_PRIMARY);
        hdr.addView(arrow);
        card.addView(hdr);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        if (expanded) {
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            bLp.topMargin = dp(10);
            card.addView(body, bLp);
        }
        return body;
    }

    private void addPermissionRow(
            LinearLayout card,
            String label,
            String statusText,
            boolean ok,
            String buttonLabel,
            View.OnClickListener listener) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rLp.bottomMargin = dp(8);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);

        TextView tvLabel = new TextView(this);
        tvLabel.setText(label);
        tvLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvLabel.setTextColor(COLOR_TEXT);
        left.addView(tvLabel);

        TextView tvStatus = new TextView(this);
        tvStatus.setText(statusText);
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvStatus.setTextColor(ok ? COLOR_OK : COLOR_WARN_FG);
        left.addView(tvStatus);

        row.addView(left, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button btn = makeActionButton(buttonLabel, !ok);
        btn.setOnClickListener(listener);
        row.addView(btn);
        card.addView(row, rLp);
    }

    private void addSwitchRow(
            LinearLayout parent,
            String label,
            boolean checked,
            boolean enabled,
            CompoundButton.OnCheckedChangeListener listener) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        sw.setTextColor(enabled ? COLOR_TEXT : COLOR_MUTED);
        sw.setChecked(checked);
        sw.setEnabled(enabled);
        sw.setOnCheckedChangeListener(listener);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(4);
        parent.addView(sw, lp);
    }

    private void addWarningBanner(LinearLayout parent, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTextColor(COLOR_WARN_FG);
        tv.setBackground(pillDrawable(COLOR_WARN_BG, 8));
        tv.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        parent.addView(tv, lp);
    }

    private TextView makeSmallLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTextColor(COLOR_MUTED);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        lp.bottomMargin = dp(2);
        tv.setLayoutParams(lp);
        return tv;
    }

    private Button makeActionButton(String text, boolean primary) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setBackground(pillDrawable(primary ? COLOR_PRIMARY : COLOR_BG, 8));
        b.setTextColor(primary ? Color.WHITE : COLOR_TEXT);
        b.setPadding(dp(12), dp(6), dp(12), dp(6));
        b.setMinimumHeight(dp(36));
        return b;
    }

    private Button makeChipButton(String text, boolean danger) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setBackground(pillDrawable(danger ? COLOR_WARN_BG : COLOR_PRIMARY_SOFT, 14));
        b.setTextColor(danger ? COLOR_WARN_FG : COLOR_PRIMARY);
        b.setPadding(dp(8), dp(4), dp(8), dp(4));
        b.setMinimumHeight(dp(34));
        return b;
    }

    private GradientDrawable pillDrawable(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private void showOAuthBanner(String text, boolean isError) {
        if (oauthBanner == null) {
            return;
        }
        oauthBanner.setVisibility(View.VISIBLE);
        oauthBanner.setText(text);
        oauthBanner.setBackground(pillDrawable(isError ? COLOR_WARN_BG : COLOR_PRIMARY_SOFT, 8));
        oauthBanner.setTextColor(isError ? COLOR_WARN_FG : COLOR_PRIMARY);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private int dp(int val) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, val, getResources().getDisplayMetrics()));
    }

    private static String maskKeyDisplay(String key) {
        if (key == null || key.length() < 16) {
            return "(미생성)";
        }
        return key.substring(0, 10) + "••••••••••" + key.substring(key.length() - 6);
    }

    private static String shortenId(String id) {
        if (id == null || id.length() <= 10) {
            return EventRules.safe(id);
        }
        return id.substring(0, 6) + "…" + id.substring(id.length() - 4);
    }

    private static String formatDateTime(long tsMs) {
        if (tsMs <= 0L) {
            return "-";
        }
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(new Date(tsMs));
    }
}
