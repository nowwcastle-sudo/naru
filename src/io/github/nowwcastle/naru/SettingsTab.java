package io.github.nowwcastle.naru;

import android.Manifest;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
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

/**
 * Tab 1 renderer: Relay Telemetry Hero Console, 3-step setup rail (permissions, Drive PKCE,
 * NARU_KEY vault), and modular collapsible instrument drawers (SAF, Security, Webhook).
 */
final class SettingsTab {

    interface Host {
        void refreshTab();
        void toast(String msg);
        void onDriveDisconnected();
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
        NaruTheme t = NaruTheme.of(c);
        addTelemetryHeroCard(c, t, host, parent);
        addProgressStrip(c, t, host, parent);
        addOnboardingStep1Card(c, t, host, parent);
        addOnboardingStep2Card(c, t, host, parent);
        addOnboardingStep3Card(c, t, host, parent);
        addSafSection(c, t, host, parent);
        addSecuritySection(c, t, host, parent);
        addWebhookSection(c, t, host, parent);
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

    private static void addTelemetryHeroCard(
            final Context c, NaruTheme t, final Host host, LinearLayout parent) {
        LinearLayout card = UiKit.makeCard(c, parent);
        boolean active = Config.enabled(c);
        boolean encOn = Config.encryptText(c);

        // Live beacon header row + E2EE/PLAIN badge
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

        // 3-tile Bento Telemetry Strip (tabular numbers)
        OutboxStore db = OutboxStore.get(c);
        int drivePending = db.pendingEventsCount(OutboxStore.SINK_GDRIVE);
        int audioPending = db.pendingAudioCount();
        int unclCount = db.unclassifiedCount();

        LinearLayout bento = new LinearLayout(c);
        bento.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bLp.topMargin = UiKit.dp(c, 12);
        bLp.bottomMargin = UiKit.dp(c, 12);

        addTelemetryTile(c, t, bento, "Drive 대기", drivePending, false, 6);
        addTelemetryTile(c, t, bento, "녹음 대기", audioPending, false, 6);
        addTelemetryTile(c, t, bento, "미분류", unclCount, unclCount > 0, 0);
        card.addView(bento, bLp);

        // Tactile pill action row (48dp height, Button-in-Button trailing icon)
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
                        SinkDispatcher.kickAll(c);
                        host.toast("동기화를 시작했습니다.");
                        host.refreshTab();
                    }
                });
        actions.addView(syncBtn, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(actions);
    }

    private static void addTelemetryTile(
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
    }

    private static void addProgressStrip(
            Context c, NaruTheme t, Host host, LinearLayout parent) {
        int done = 0;
        if (host.isNotificationListenerEnabled()) {
            done++;
        }
        if (Config.isDriveConnected(c)) {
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

        // Recessed Drive target well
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

        String treeUri = Config.safTreeUri(c);
        String label = Config.safTreeLabel(c);
        long sinceMs = Config.audioSinceMs(c);
        int pendingAudio = OutboxStore.get(c).pendingAudioCount();

        if (!treeUri.isEmpty() && !SafAudioCollector.hasPersistedSafPermission(c, treeUri)) {
            UiKit.addWarningBanner(c, body,
                    "SAF 폴더 읽기 권한이 시스템에서 해제되었습니다. '녹음 폴더 선택 (SAF)'으로 권한을 다시 부여하세요.");
        }

        LinearLayout infoWell = t.makeWell(c, 12, 10);
        TextView info = new TextView(c);
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        info.setTextColor(t.textSecondary);
        info.setFontFeatureSettings("tnum");
        if (treeUri.isEmpty()) {
            info.setText("선택된 폴더 없음 (선택한 폴더의 신규 녹음만 단방향 업로드)");
        } else {
            info.setText("폴더: " + (label.isEmpty() ? treeUri : label)
                    + "\n기준 시각: " + UiKit.formatDateTime(sinceMs) + " 이후 파일"
                    + "\n업로드 대기: " + pendingAudio + "건");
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

        LinearLayout urlBtnRow = new LinearLayout(c);
        urlBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        uLp.topMargin = UiKit.dp(c, 8);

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
        addWebhookTagCheckboxes(c, t, body);

        body.addView(UiKit.makeSmallLabel(c, "앱 필터 (체크 없으면 전체 전송)"));
        addWebhookAppCheckboxes(c, t, host, body);
    }

    private static void addWebhookTagCheckboxes(final Context c, NaruTheme t, LinearLayout body) {
        final Set<String> selected = new LinkedHashSet<String>(Config.webhookTagFilters(c));
        List<String> tags = new ArrayList<String>(EventRules.DEFAULT_TAGS);
        tags.remove("ignore");
        tags.add("unclassified");

        LinearLayout grid = new LinearLayout(c);
        grid.setOrientation(LinearLayout.VERTICAL);
        for (final String tag : tags) {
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
            LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            cbLp.bottomMargin = UiKit.dp(c, 4);
            grid.addView(cb, cbLp);
        }
        body.addView(grid);
    }

    private static void addWebhookAppCheckboxes(
            final Context c,
            NaruTheme t,
            final Host host,
            LinearLayout body) {
        final Set<String> selected = new LinkedHashSet<String>(Config.webhookAppFilters(c));
        Set<String> candidates = new LinkedHashSet<String>(OutboxStore.get(c).seenPackages());
        candidates.addAll(selected);

        if (candidates.isEmpty()) {
            body.addView(UiKit.makeSmallLabel(c, "수신된 앱 이력이 아직 없습니다 (전체 허용 상태)."));
        } else {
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
                body.addView(cb, cbLp);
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
        NaruTheme.newAlertDialog(c)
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
