package io.github.nowwcastle.naru;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Tab 1 renderer: bridge status, 3-step onboarding (permissions, PKCE Drive auth, NARU_KEY),
 * SAF audio backup, security/privacy toggles, and optional webhook configuration.
 */
final class SettingsTab {

    interface Host {
        void refreshTab();
        void toast(String msg);
        boolean isNotificationListenerEnabled();
        boolean isBatteryOptimizationIgnored();
        void launchNotificationListenerSettings();
        void requestBatteryExemption();
        void requestPostNotificationsPermission();
        void requestSmsPermission();
        void startDrivePkceFlow();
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
        addStatusCard(c, host, parent);
        addOnboardingStep1Card(c, host, parent);
        addOnboardingStep2Card(c, host, parent);
        addOnboardingStep3Card(c, host, parent);
        addSafSection(c, host, parent);
        addSecuritySection(c, host, parent);
        addWebhookSection(c, host, parent);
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

    private static void addStatusCard(final Context c, final Host host, LinearLayout parent) {
        LinearLayout card = UiKit.makeCard(c, parent);
        UiKit.addCardTitle(c, card, "브리지 상태 & 제어");

        OutboxStore db = OutboxStore.get(c);
        int drivePending = db.pendingEventsCount(OutboxStore.SINK_GDRIVE);
        int audioPending = db.pendingAudioCount();
        int webhookPending = db.pendingEventsCount(OutboxStore.SINK_WEBHOOK);
        int unclCount = db.unclassifiedCount();

        TextView status = new TextView(c);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        status.setTextColor(Config.enabled(c) ? UiKit.COLOR_OK : UiKit.COLOR_WARN_FG);
        status.setText((Config.enabled(c) ? "수집·전송 활성" : "전체 일시정지됨")
                + "\nDrive 대기: " + drivePending + "건 · 녹음 대기: " + audioPending + "건"
                + "\nWebhook 대기: " + webhookPending + "건 · 미분류: " + unclCount + "그룹");
        card.addView(status);

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = UiKit.dp(c, 10);

        Button toggleBtn = UiKit.makeActionButton(
                c, Config.enabled(c) ? "전체 일시정지" : "전체 재개", !Config.enabled(c));
        toggleBtn.setOnClickListener(new View.OnClickListener() {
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
        LinearLayout.LayoutParams b1Lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        b1Lp.rightMargin = UiKit.dp(c, 8);
        row.addView(toggleBtn, b1Lp);

        Button syncBtn = UiKit.makeActionButton(c, "지금 동기화", false);
        syncBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                SinkDispatcher.kickAll(c);
                host.toast("동기화를 시작했습니다.");
                host.refreshTab();
            }
        });
        row.addView(syncBtn, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(row, rowLp);
    }

    private static void addOnboardingStep1Card(final Context c, final Host host, LinearLayout parent) {
        LinearLayout card = UiKit.makeCard(c, parent);
        UiKit.addCardTitle(c, card, "1단계 · 권한 설정");

        boolean notiListenerOk = host.isNotificationListenerEnabled();
        UiKit.addPermissionRow(c, card,
                "알림 접근 권한",
                notiListenerOk ? "허용됨" : "필요 (수집 핵심)",
                notiListenerOk,
                "설정 열기",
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
                "예외 허용",
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        host.requestBatteryExemption();
                    }
                });

        if (Build.VERSION.SDK_INT >= 33) {
            boolean postNotiOk = c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
            UiKit.addPermissionRow(c, card,
                    "상태 알림 권한 (Android 13+)",
                    postNotiOk ? "허용됨" : "필요",
                    postNotiOk,
                    "권한 요청",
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
                    "SMS 권한 요청",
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

    private static void addOnboardingStep2Card(final Context c, final Host host, LinearLayout parent) {
        LinearLayout card = UiKit.makeCard(c, parent);
        UiKit.addCardTitle(c, card, "2단계 · Google Drive 연결 (PKCE)");

        boolean connected = Config.isDriveConnected(c);
        String email = Config.driveEmail(c);
        String rootId = Config.driveRootFolderId(c);

        TextView statusTv = new TextView(c);
        statusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        if (connected) {
            statusTv.setTextColor(UiKit.COLOR_OK);
            statusTv.setText("연결됨: " + (email.isEmpty() ? "(계정 이메일 확인 중)" : email)
                    + "\n보관 폴더: Naru_Archive/"
                    + (rootId.isEmpty() ? " (첫 동기화 시 자동 생성)" : " (" + UiKit.shortenId(rootId) + ")")
                    + (Config.drivePaused(c) ? "\n상태: 일시정지됨" : "\n상태: 자동 동기화 활성"));
        } else {
            statusTv.setTextColor(UiKit.COLOR_MUTED);
            statusTv.setText("미연결 · drive.file 최소 권한(OAuth 2.0 PKCE)으로 Naru_Archive/에만 접근합니다.");
        }
        card.addView(statusTv);

        final boolean builtInOfficial = Config.hasBuiltInClientId() && Config.customClientId(c).isEmpty();
        final boolean showAdvanced = !builtInOfficial || oauthAdvancedExpanded;

        if (builtInOfficial) {
            TextView builtInTv = new TextView(c);
            builtInTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            builtInTv.setTextColor(UiKit.COLOR_OK);
            builtInTv.setPadding(0, UiKit.dp(c, 6), 0, UiKit.dp(c, 4));
            builtInTv.setText("공식 Google OAuth 클라이언트 내장됨 — 추가 입력 없이 바로 연결할 수 있습니다.");
            card.addView(builtInTv);
        }

        final EditText cidInput = new EditText(c);
        cidInput.setSingleLine(true);
        cidInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        cidInput.setHint("xxxx.apps.googleusercontent.com");
        cidInput.setText(draftClientId != null ? draftClientId : Config.customClientId(c));
        watchDraft(cidInput, 0);

        final EditText secretInput = new EditText(c);
        secretInput.setSingleLine(true);
        secretInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        secretInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        secretInput.setHint("(선택 사항 · 비워두면 PKCE 전용)");
        secretInput.setText(draftClientSecret != null ? draftClientSecret : Config.customClientSecret(c));
        watchDraft(secretInput, 1);

        if (builtInOfficial) {
            LinearLayout advHeader = UiKit.addCollapsibleHeader(
                    c,
                    card,
                    "고급: 커스텀 OAuth 클라이언트 설정 (자가 빌드용)",
                    showAdvanced,
                    new Runnable() {
                        @Override
                        public void run() {
                            oauthAdvancedExpanded = !oauthAdvancedExpanded;
                            host.refreshTab();
                        }
                    });
            if (showAdvanced) {
                addOAuthAdvancedControls(c, advHeader, cidInput, secretInput);
            }
        } else {
            addOAuthAdvancedControls(c, card, cidInput, secretInput);
        }

        LinearLayout btnRow = new LinearLayout(c);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams btnRowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        btnRowLp.topMargin = UiKit.dp(c, 8);

        Button connectBtn = UiKit.makeActionButton(c, connected ? "Drive 재연결" : "Google Drive 연결", true);
        connectBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (showAdvanced) {
                    Config.setCustomClientId(c, cidInput.getText().toString());
                    Config.setCustomClientSecret(c, secretInput.getText().toString());
                }
                host.startDrivePkceFlow();
            }
        });
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        btnRow.addView(connectBtn, cLp);

        if (connected) {
            cLp.rightMargin = UiKit.dp(c, 8);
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
            btnRow.addView(pauseBtn, pLp);

            Button discBtn = UiKit.makeActionButton(c, "해제", false);
            discBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmDisconnectDrive(c, host);
                }
            });
            btnRow.addView(discBtn, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }

        card.addView(btnRow, btnRowLp);
    }

    private static void addOAuthAdvancedControls(
            final Context c,
            LinearLayout container,
            final EditText cidInput,
            final EditText secretInput) {
        container.addView(UiKit.makeSmallLabel(c, "Custom OAuth Client ID (빌드 기본값이 비어 있으면 필수)"));
        container.addView(cidInput);

        container.addView(UiKit.makeSmallLabel(c, "선택 OAuth Client Secret (Desktop 클라이언트 요구 시만 · 기기 내 prefs 전용 저장)"));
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

        Spinner modeSpinner = new Spinner(c);
        ArrayAdapter<String> modeAdapter = new ArrayAdapter<String>(
                c,
                android.R.layout.simple_spinner_item,
                new String[]{
                        "로컬 루프백 (Desktop OAuth용 · http://127.0.0.1:<port>/callback)",
                        "커스텀 스킴 (Android OAuth용 · io.github.nowwcastle.naru:/oauth2redirect)",
                        reverseLabel
                });
        modeAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        modeSpinner.setAdapter(modeAdapter);

        String curMode = Config.oauthRedirectMode(c);
        for (int i = 0; i < modes.length; i++) {
            if (modes[i].equals(curMode)) {
                modeSpinner.setSelection(i, false);
                break;
            }
        }

        final TextView reverseWarn = new TextView(c);
        reverseWarn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        reverseWarn.setTextColor(UiKit.COLOR_WARN_FG);
        reverseWarn.setBackground(UiKit.pillDrawable(c, UiKit.COLOR_WARN_BG, 8));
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

    private static void addOnboardingStep3Card(final Context c, final Host host, LinearLayout parent) {
        LinearLayout card = UiKit.makeCard(c, parent);
        UiKit.addCardTitle(c, card, "3단계 · NARU_KEY 암호화 키");

        String key = Config.ensureNaruKey(c);
        TextView keyTv = new TextView(c);
        keyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        keyTv.setTypeface(android.graphics.Typeface.MONOSPACE);
        keyTv.setTextColor(UiKit.COLOR_TEXT);
        keyTv.setText("활성 키: " + UiKit.maskKeyDisplay(key));
        card.addView(keyTv);

        card.addView(UiKit.makeSmallLabel(
                c, "이 키는 기기와 개인 AI 환경(NARU_KEY)에만 보관하세요. 분실 시 기존 암호문을 복호화할 수 없습니다."));

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = UiKit.dp(c, 8);

        Button copyBtn = UiKit.makeActionButton(c, "키 복사", true);
        copyBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                UiKit.copyNaruKeyToClipboard(c);
            }
        });
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = UiKit.dp(c, 6);
        row.addView(copyBtn, lp1);

        Button genBtn = UiKit.makeActionButton(c, "새 키 생성", false);
        genBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmRegenerateKey(c, host);
            }
        });
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp2.rightMargin = UiKit.dp(c, 6);
        row.addView(genBtn, lp2);

        Button importBtn = UiKit.makeActionButton(c, "가져오기", false);
        importBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showImportKeyDialog(c, host);
            }
        });
        row.addView(importBtn, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(row, rowLp);
    }

    private static void addSafSection(final Context c, final Host host, LinearLayout parent) {
        LinearLayout card = UiKit.makeCard(c, parent);
        boolean expanded = host.isSafExpanded();
        LinearLayout body = UiKit.addCollapsibleHeader(c, card, "녹음 백업 (SAF)", expanded, new Runnable() {
            @Override
            public void run() {
                host.setSafExpanded(!host.isSafExpanded());
                host.refreshTab();
            }
        });
        if (!expanded) {
            return;
        }

        UiKit.addSwitchRow(c, body, "녹음 백업 사용 (기본 OFF)", Config.audioEnabled(c), true,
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

        String treeUri = Config.safTreeUri(c);
        String label = Config.safTreeLabel(c);
        long sinceMs = Config.audioSinceMs(c);
        int pendingAudio = OutboxStore.get(c).pendingAudioCount();

        if (!treeUri.isEmpty() && !SafAudioCollector.hasPersistedSafPermission(c, treeUri)) {
            UiKit.addWarningBanner(c, body,
                    "SAF 폴더 읽기 권한이 시스템에서 해제되었습니다. '녹음 폴더 선택 (SAF)'으로 권한을 다시 부여하세요.");
        }

        TextView info = new TextView(c);
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        info.setTextColor(UiKit.COLOR_MUTED);
        if (treeUri.isEmpty()) {
            info.setText("선택된 폴더 없음 (선택한 폴더의 신규 녹음만 단방향 업로드)");
        } else {
            info.setText("폴더: " + (label.isEmpty() ? treeUri : label)
                    + "\n기준 시각: " + UiKit.formatDateTime(sinceMs) + " 이후 파일"
                    + "\n업로드 대기: " + pendingAudio + "건");
        }
        body.addView(info);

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

    private static void addSecuritySection(final Context c, final Host host, LinearLayout parent) {
        LinearLayout card = UiKit.makeCard(c, parent);
        boolean expanded = host.isSecurityExpanded();
        LinearLayout body = UiKit.addCollapsibleHeader(c, card, "보안 & 개인정보", expanded, new Runnable() {
            @Override
            public void run() {
                host.setSecurityExpanded(!host.isSecurityExpanded());
                host.refreshTab();
            }
        });
        if (!expanded) {
            return;
        }

        boolean encText = Config.encryptText(c);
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

    private static void addWebhookSection(final Context c, final Host host, LinearLayout parent) {
        LinearLayout card = UiKit.makeCard(c, parent);
        boolean expanded = host.isWebhookExpanded();
        LinearLayout body = UiKit.addCollapsibleHeader(c, card, "웹훅 연동 (선택 사항)", expanded, new Runnable() {
            @Override
            public void run() {
                host.setWebhookExpanded(!host.isWebhookExpanded());
                host.refreshTab();
            }
        });
        if (!expanded) {
            return;
        }

        UiKit.addWarningBanner(c, body,
                "외부 전송 경고: 웹훅은 외부 서버로 평문(강제 마스킹 적용)으로 전송됩니다. 개인 저장만 원하면 꺼 두세요.");

        UiKit.addSwitchRow(c, body, "웹훅 사용 (기본 OFF)", Config.webhookEnabled(c), true,
                new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                        boolean wasEnabled = Config.webhookEnabled(c);
                        if (isChecked && !wasEnabled) {
                            OutboxStore.get(c).initWebhookCursorToHead();
                        }
                        Config.setWebhookEnabled(c, isChecked);
                        if (isChecked) {
                            SinkDispatcher.kickAll(c);
                        }
                        BridgeService.refresh(c);
                    }
                });

        body.addView(UiKit.makeSmallLabel(c, "프리셋 (5–10초 요약 묶음)"));
        final WebhookClient.WebhookPreset[] presets = new WebhookClient.WebhookPreset[]{
                WebhookClient.WebhookPreset.STANDARD,
                WebhookClient.WebhookPreset.DISCORD,
                WebhookClient.WebhookPreset.SLACK
        };
        Spinner presetSpinner = new Spinner(c);
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(
                c,
                android.R.layout.simple_spinner_item,
                new String[]{"Standard Naru JSON", "Discord", "Slack"});
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        presetSpinner.setAdapter(adapter);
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

        body.addView(UiKit.makeSmallLabel(c, "웹훅 URL (https:// 또는 로컬 루프백 http://127.0.0.1)"));
        final EditText urlInput = new EditText(c);
        urlInput.setSingleLine(true);
        urlInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlInput.setHint("https://...");
        urlInput.setText(draftWebhookUrl != null ? draftWebhookUrl : Config.webhookUrl(c));
        watchDraft(urlInput, 2);
        body.addView(urlInput);

        LinearLayout urlBtnRow = new LinearLayout(c);
        urlBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        uLp.topMargin = UiKit.dp(c, 6);

        Button saveUrlBtn = UiKit.makeActionButton(c, "URL 저장", false);
        saveUrlBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Config.setWebhookUrl(c, urlInput.getText().toString());
                draftWebhookUrl = null;
                host.toast("웹훅 URL 저장됨");
                SinkDispatcher.kickAll(c);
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
                String url = urlInput.getText().toString().trim();
                Config.setWebhookUrl(c, url);
                host.sendTestWebhook(url);
            }
        });
        urlBtnRow.addView(testBtn, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(urlBtnRow, uLp);

        body.addView(UiKit.makeSmallLabel(c, "태그 필터 (체크 없으면 전체 전송)"));
        addWebhookTagCheckboxes(c, body);

        body.addView(UiKit.makeSmallLabel(c, "앱 필터 (체크 없으면 전체 전송)"));
        addWebhookAppCheckboxes(c, host, body);
    }

    private static void addWebhookTagCheckboxes(final Context c, LinearLayout body) {
        final Set<String> selected = new LinkedHashSet<String>(Config.webhookTagFilters(c));
        List<String> tags = new ArrayList<String>(EventRules.DEFAULT_TAGS);
        tags.remove("ignore");
        tags.add("unclassified");

        LinearLayout grid = new LinearLayout(c);
        grid.setOrientation(LinearLayout.VERTICAL);
        for (final String tag : tags) {
            CheckBox cb = new CheckBox(c);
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
                    Config.setWebhookTagFilters(c, selected);
                }
            });
            grid.addView(cb);
        }
        body.addView(grid);
    }

    private static void addWebhookAppCheckboxes(
            final Context c,
            final Host host,
            LinearLayout body) {
        final Set<String> selected = new LinkedHashSet<String>(Config.webhookAppFilters(c));
        Set<String> candidates = new LinkedHashSet<String>(OutboxStore.get(c).seenPackages());
        candidates.addAll(selected);

        if (candidates.isEmpty()) {
            body.addView(UiKit.makeSmallLabel(c, "수신된 앱 이력이 아직 없습니다 (전체 허용 상태)."));
        } else {
            for (final String pkg : candidates) {
                CheckBox cb = new CheckBox(c);
                cb.setText(UiKit.resolveAppLabel(c, pkg) + " (" + pkg + ")");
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
                        Config.setWebhookAppFilters(c, selected);
                    }
                });
                body.addView(cb);
            }
        }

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

    private static void confirmDisconnectDrive(final Context c, final Host host) {
        new AlertDialog.Builder(c)
                .setTitle("Google Drive 연결 해제")
                .setMessage("기기 내 OAuth 연결 토큰을 삭제합니다. Drive에 이미 저장된 파일은 유지됩니다.")
                .setPositiveButton("해제", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        clearDrafts();
                        Config.disconnectDrive(c);
                        BridgeService.refresh(c);
                        host.refreshTab();
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    private static void confirmRegenerateKey(final Context c, final Host host) {
        new AlertDialog.Builder(c)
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
        final EditText input = new EditText(c);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setHint("naru1_...");
        new AlertDialog.Builder(c)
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
                .show();
    }

    private static void confirmPlaintextTextMode(final Context c, final Host host) {
        new AlertDialog.Builder(c)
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
