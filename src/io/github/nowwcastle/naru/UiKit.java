package io.github.nowwcastle.naru;

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.text.TextUtils;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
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

final class UiKit {

    interface BoolCallback {
        void onChanged(boolean expanded);
    }

    private static final LruCache<String, String> APP_LABEL_CACHE =
            new LruCache<String, String>(256);

    private UiKit() {}

    static int dp(Context c, int val) {
        return NaruTheme.dp(c, val);
    }

    @SuppressWarnings("deprecation")
    static void applyEdgeToEdgeInsets(final View root) {
        if (root == null) {
            return;
        }
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                if (Build.VERSION.SDK_INT >= 30) {
                    Insets sys = insets.getInsets(
                            WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                    Insets ime = insets.getInsets(WindowInsets.Type.ime());
                    v.setPadding(sys.left, sys.top, sys.right, Math.max(sys.bottom, ime.bottom));
                    return WindowInsets.CONSUMED;
                }
                v.setPadding(
                        insets.getSystemWindowInsetLeft(),
                        insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(),
                        insets.getSystemWindowInsetBottom());
                return insets.consumeSystemWindowInsets();
            }
        });
    }

    static LinearLayout makeCard(Context c, LinearLayout parent) {
        return NaruTheme.of(c).addDoubleBezelCard(c, parent, 12);
    }

    static void addCardTitle(Context c, LinearLayout card, String text, Drawable trailingIcon) {
        NaruTheme.of(c).addInstrumentHeader(c, card, text, trailingIcon);
    }

    static void applySecureFlag(Dialog dialog) {
        if (dialog != null && dialog.getWindow() != null) {
            dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
    }

    static LinearLayout addCollapsibleHeader(
            Context c,
            LinearLayout card,
            final String title,
            Drawable leadingIcon,
            String statusBadge,
            boolean statusActive,
            boolean initialExpanded,
            final BoolCallback onToggle) {
        final NaruTheme t = NaruTheme.of(c);
        final boolean[] state = new boolean[]{initialExpanded};

        final LinearLayout hdr = new LinearLayout(c);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setMinimumHeight(dp(c, 48));
        hdr.setClickable(true);
        hdr.setFocusable(true);
        hdr.setContentDescription(title + (initialExpanded ? L.t(", 접기", ", collapse") : L.t(", 펼치기", ", expand")));

        if (leadingIcon != null) {
            ImageView lead = new ImageView(c);
            lead.setImageDrawable(leadingIcon);
            lead.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(dp(c, 18), dp(c, 18));
            lLp.rightMargin = dp(c, 10);
            hdr.addView(lead, lLp);
        }

        TextView titleTv = new TextView(c);
        titleTv.setText(title);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setLetterSpacing(-0.01f);
        titleTv.setTextColor(t.text);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        hdr.addView(titleTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (statusBadge != null && !statusBadge.isEmpty()) {
            TextView badge = t.makeMonoBadge(
                    c,
                    statusBadge,
                    statusActive ? t.accentSoft : t.well,
                    statusActive ? t.accent : t.textMuted,
                    statusActive ? t.strokeStrong : t.stroke);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            bLp.leftMargin = dp(c, 8);
            bLp.rightMargin = dp(c, 8);
            hdr.addView(badge, bLp);
        }

        final ImageView chevron = new ImageView(c);
        chevron.setImageDrawable(NaruIcons.icon(c, NaruIcons.CHEVRON_DOWN, t.textSecondary));
        chevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        chevron.setRotation(initialExpanded ? 180f : 0f);
        hdr.addView(chevron, new LinearLayout.LayoutParams(dp(c, 18), dp(c, 18)));
        card.addView(hdr);

        final View sep = new View(c);
        sep.setBackgroundColor(t.stroke);
        LinearLayout.LayoutParams sepLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(c, 1));
        sepLp.topMargin = dp(c, 6);
        sepLp.bottomMargin = dp(c, 10);
        sep.setVisibility(initialExpanded ? View.VISIBLE : View.GONE);
        card.addView(sep, sepLp);

        final LinearLayout body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setVisibility(initialExpanded ? View.VISIBLE : View.GONE);
        card.addView(body, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        hdr.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean next = !state[0];
                state[0] = next;
                sep.setVisibility(next ? View.VISIBLE : View.GONE);
                body.setVisibility(next ? View.VISIBLE : View.GONE);
                hdr.setContentDescription(title + (next ? L.t(", 접기", ", collapse") : L.t(", 펼치기", ", expand")));
                NaruMotion.rotateChevron(chevron, next);
                if (onToggle != null) {
                    onToggle.onChanged(next);
                }
            }
        });
        NaruMotion.attachPressFeedback(hdr);
        return body;
    }

    static void addPermissionRow(
            Context c,
            LinearLayout card,
            String label,
            String statusText,
            boolean ok,
            String buttonLabel,
            View.OnClickListener listener) {
        NaruTheme t = NaruTheme.of(c);
        LinearLayout row = t.makeWell(c, 12, 8);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(c, 56));
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rLp.bottomMargin = dp(c, 8);

        LinearLayout left = new LinearLayout(c);
        left.setOrientation(LinearLayout.VERTICAL);

        TextView tvLabel = new TextView(c);
        tvLabel.setText(label);
        tvLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tvLabel.setTypeface(null, Typeface.BOLD);
        tvLabel.setTextColor(t.text);
        left.addView(tvLabel);

        TextView tvStatus = new TextView(c);
        tvStatus.setText(statusText);
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tvStatus.setTextColor(ok ? t.accent : t.warn);
        left.addView(tvStatus);

        row.addView(left, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button btn = makeCompactPillButton(c, buttonLabel, !ok);
        btn.setOnClickListener(NaruMotion.wrapWithCommitHaptic(listener, !ok));
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bLp.leftMargin = dp(c, 8);
        row.addView(btn, bLp);

        card.addView(row, rLp);
    }

    static void addSwitchRow(
            Context c,
            LinearLayout parent,
            String label,
            boolean checked,
            boolean enabled,
            CompoundButton.OnCheckedChangeListener listener) {
        NaruTheme t = NaruTheme.of(c);
        LinearLayout wrap = t.makeWell(c, 12, 4);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.CENTER_VERTICAL);
        wrap.setMinimumHeight(dp(c, 52));

        Switch sw = new Switch(NaruTheme.themedContext(c));
        sw.setText(label);
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        sw.setTextColor(enabled ? t.text : t.textMuted);
        sw.setChecked(checked);
        sw.setEnabled(enabled);
        sw.setMinimumHeight(dp(c, 48));
        sw.setMinHeight(dp(c, 48));
        t.styleSwitch(sw);
        sw.setOnCheckedChangeListener(listener);
        wrap.addView(sw, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 4);
        lp.bottomMargin = dp(c, 6);
        parent.addView(wrap, lp);
    }

    static void addWarningBanner(Context c, LinearLayout parent, String text) {
        NaruTheme t = NaruTheme.of(c);
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackground(NaruTheme.stroked(c, t.warnSoft, t.warnStroke, 12, 1));
        box.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10));

        ImageView iv = new ImageView(c);
        iv.setImageDrawable(NaruIcons.icon(c, NaruIcons.WARN, t.warn));
        iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(dp(c, 16), dp(c, 16));
        iLp.rightMargin = dp(c, 8);
        box.addView(iv, iLp);

        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTextColor(t.warn);
        tv.setLineSpacing(0f, 1.25f);
        box.addView(tv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 4);
        lp.bottomMargin = dp(c, 8);
        parent.addView(box, lp);
    }

    static TextView makeSmallLabel(Context c, String text) {
        NaruTheme t = NaruTheme.of(c);
        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTextColor(t.textMuted);
        tv.setLineSpacing(0f, 1.25f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 6);
        lp.bottomMargin = dp(c, 4);
        tv.setLayoutParams(lp);
        return tv;
    }

    static Button makeActionButton(Context c, String text, boolean primary) {
        return makeActionButton(c, text, primary, false, 14);
    }

    static Button makeActionButton(Context c, String text, boolean primary, boolean danger) {
        return makeActionButton(c, text, primary, danger, 14);
    }

    static Button makeActionButton(
            Context c, String text, boolean primary, boolean danger, int padHDp) {
        NaruTheme t = NaruTheme.of(c);
        Button b = new Button(c);
        b.setText(text);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        b.setTypeface(null, Typeface.BOLD);
        int bgColor = danger ? t.dangerSoft : (primary ? t.accent : t.elevated);
        int fgColor = danger ? t.danger : (primary ? t.onAccent : t.text);
        int borderColor = danger ? t.dangerStroke : (primary ? 0 : t.stroke);
        b.setBackground(NaruTheme.pill(c, bgColor, borderColor));
        b.setTextColor(fgColor);
        b.setPadding(dp(c, padHDp), dp(c, 8), dp(c, padHDp), dp(c, 8));
        b.setMinimumHeight(dp(c, 48));
        b.setMinHeight(dp(c, 48));
        NaruMotion.attachPressFeedback(b);
        return b;
    }

    static Button makeCompactPillButton(Context c, String text, boolean primary) {
        NaruTheme t = NaruTheme.of(c);
        Button b = new Button(c);
        b.setText(text);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        b.setTypeface(null, Typeface.BOLD);
        b.setBackground(NaruTheme.pill(
                c, primary ? t.accent : t.elevated, primary ? 0 : t.stroke));
        b.setTextColor(primary ? t.onAccent : t.text);
        b.setPadding(dp(c, 14), dp(c, 6), dp(c, 14), dp(c, 6));
        b.setMinimumHeight(dp(c, 48));
        b.setMinHeight(dp(c, 48));
        b.setMinWidth(dp(c, 48));
        NaruMotion.attachPressFeedback(b);
        return b;
    }

    static void styleScopeSegment(Context c, Button b, boolean selected) {
        NaruTheme t = NaruTheme.of(c);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        b.setPadding(dp(c, 10), dp(c, 8), dp(c, 10), dp(c, 8));
        b.setMinimumHeight(dp(c, 48));
        b.setMinHeight(dp(c, 48));
        b.setSelected(selected);
        b.setStateListAnimator(null);
        if (selected) {
            b.setBackground(NaruTheme.pill(c, t.elevated, t.strokeStrong));
            b.setTextColor(t.text);
            b.setTypeface(null, Typeface.BOLD);
        } else {
            b.setBackground(NaruTheme.pill(c, Color.TRANSPARENT, 0));
            b.setTextColor(t.textMuted);
            b.setTypeface(null, Typeface.NORMAL);
        }
    }

    static void styleSegmentedTab(
            Context c, LinearLayout tabWrap, TextView label, TextView badge, boolean selected) {
        NaruTheme t = NaruTheme.of(c);
        tabWrap.setSelected(selected);
        if (selected) {
            tabWrap.setBackground(NaruTheme.pill(c, t.elevated, t.strokeStrong));
            label.setTextColor(t.text);
            label.setTypeface(null, Typeface.BOLD);
        } else {
            tabWrap.setBackground(NaruTheme.pill(c, Color.TRANSPARENT, 0));
            label.setTextColor(t.textMuted);
            label.setTypeface(null, Typeface.NORMAL);
        }
        if (badge != null) {
            badge.setBackground(NaruTheme.pill(c, selected ? t.accent : t.accentSoft, 0));
            badge.setTextColor(selected ? t.onAccent : t.accent);
        }
    }

    @SuppressWarnings("deprecation")
    static String resolveAppLabel(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return "";
        }
        String cached = APP_LABEL_CACHE.get(pkg);
        if (cached != null) {
            return cached;
        }
        try {
            PackageManager pm = c.getPackageManager();
            ApplicationInfo ai = Build.VERSION.SDK_INT >= 33
                    ? pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
                    : pm.getApplicationInfo(pkg, 0);
            CharSequence cs = pm.getApplicationLabel(ai);
            if (cs != null && cs.length() > 0) {
                String label = cs.toString();
                APP_LABEL_CACHE.put(pkg, label);
                return label;
            }
        } catch (Exception ignored) {
            // Cache miss below so uninstalled apps do not trigger repeated IPC.
        }
        APP_LABEL_CACHE.put(pkg, pkg);
        return pkg;
    }

    static Drawable resolveAppIcon(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return null;
        }
        try {
            return c.getPackageManager().getApplicationIcon(pkg);
        } catch (Exception ignored) {
            return null;
        }
    }

    static String appVersionBadge(Context c) {
        String ver = "2.1.1";
        if (c != null) {
            try {
                android.content.pm.PackageInfo pi =
                        c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
                if (pi != null && pi.versionName != null && !pi.versionName.trim().isEmpty()) {
                    ver = pi.versionName.trim();
                }
            } catch (Exception ignored) {
                // Fallback to literal version string.
            }
        }
        return "v" + ver + (Config.isFullVariant(c) ? " FULL" : " CORE");
    }

    static String maskKeyDisplay(String key) {
        if (key == null || key.length() < 16) {
            return L.t("(미생성)", "(not generated)");
        }
        return key.substring(0, 10) + "••••••••" + key.substring(key.length() - 6);
    }

    static String shortenId(String id) {
        if (id == null || id.length() <= 10) {
            return EventRules.safe(id);
        }
        return id.substring(0, 6) + "…" + id.substring(id.length() - 4);
    }

    static String formatDateTime(long tsMs) {
        if (tsMs <= 0L) {
            return "-";
        }
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(new Date(tsMs));
    }

    static String formatShortTime(long tsMs) {
        if (tsMs <= 0L) {
            return "-";
        }
        return new SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()).format(new Date(tsMs));
    }

    static final class AppEntry {
        final String pkg;
        final String label;

        AppEntry(String pkg, String label) {
            this.pkg = pkg;
            this.label = label;
        }
    }

    @SuppressWarnings("deprecation")
    static List<AppEntry> loadInstalledAndSeenApps(Context c) {
        Set<String> pkgs = new LinkedHashSet<String>(OutboxStore.get(c).seenPackages());
        pkgs.addAll(Config.excludedApps(c));
        pkgs.addAll(Config.webhookAppFilters(c));
        PackageManager pm = c.getPackageManager();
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
        }
        List<AppEntry> entries = new ArrayList<AppEntry>(pkgs.size());
        for (String pkg : pkgs) {
            entries.add(new AppEntry(pkg, resolveAppLabel(c, pkg)));
        }
        Collections.sort(entries, new Comparator<AppEntry>() {
            @Override
            public int compare(AppEntry a, AppEntry b) {
                return a.label.compareToIgnoreCase(b.label);
            }
        });
        return entries;
    }

    static void showAppPickerDialog(
            final Context c,
            final List<AppEntry> apps,
            final boolean forExcluded,
            final Runnable onSaved) {
        final Set<String> current = new LinkedHashSet<String>(
                forExcluded ? Config.excludedApps(c) : Config.webhookAppFilters(c));
        final String[] labels = new String[apps.size()];
        final boolean[] checked = new boolean[apps.size()];
        for (int i = 0; i < apps.size(); i++) {
            AppEntry entry = apps.get(i);
            labels[i] = entry.label + " (" + entry.pkg + ")";
            checked[i] = current.contains(entry.pkg);
        }
        NaruTheme.newAlertDialog(c)
                .setTitle(forExcluded ? L.t("제외 앱 선택", "Select Excluded Apps") : L.t("웹훅 허용 앱 선택 (비우면 전체)", "Webhook Allowed Apps (empty = all)"))
                .setMultiChoiceItems(labels, checked, new DialogInterface.OnMultiChoiceClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which, boolean isChecked) {
                        checked[which] = isChecked;
                    }
                })
                .setPositiveButton(L.t("저장", "Save"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        Set<String> updated = new LinkedHashSet<String>();
                        for (int i = 0; i < apps.size(); i++) {
                            if (checked[i]) {
                                updated.add(apps.get(i).pkg);
                            }
                        }
                        if (forExcluded) {
                            Config.setExcludedApps(c, updated);
                        } else {
                            Config.setWebhookAppFilters(c, updated);
                        }
                        onSaved.run();
                    }
                })
                .setNegativeButton(L.t("취소", "Cancel"), null)
                .show();
    }

    static final class ShellViews {
        final LinearLayout root;
        final LinearLayout tab1Wrap;
        final TextView tab1Label;
        final LinearLayout tab2Wrap;
        final TextView tab2Label;
        final TextView tab2Badge;
        final LinearLayout oauthBannerWrap;
        final TextView oauthBannerText;
        final FrameLayout pinnedHeader;
        final FrameLayout contentContainer;

        ShellViews(
                LinearLayout root,
                LinearLayout tab1Wrap,
                TextView tab1Label,
                LinearLayout tab2Wrap,
                TextView tab2Label,
                TextView tab2Badge,
                LinearLayout oauthBannerWrap,
                TextView oauthBannerText,
                FrameLayout pinnedHeader,
                FrameLayout contentContainer) {
            this.root = root;
            this.tab1Wrap = tab1Wrap;
            this.tab1Label = tab1Label;
            this.tab2Wrap = tab2Wrap;
            this.tab2Label = tab2Label;
            this.tab2Badge = tab2Badge;
            this.oauthBannerWrap = oauthBannerWrap;
            this.oauthBannerText = oauthBannerText;
            this.pinnedHeader = pinnedHeader;
            this.contentContainer = contentContainer;
        }
    }

    static ShellViews buildShell(
            Context c,
            View.OnClickListener onTab1,
            View.OnClickListener onTab2,
            View.OnClickListener onToggleTheme,
            View.OnClickListener onDismissBanner) {
        NaruTheme t = NaruTheme.of(c);
        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(t.bg);
        applyEdgeToEdgeInsets(root);

        LinearLayout header = new LinearLayout(c);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setBackgroundColor(t.bg);
        header.setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 8));

        LinearLayout titleRow = new LinearLayout(c);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        ImageView mark = new ImageView(c);
        mark.setImageDrawable(NaruIcons.icon(c, NaruIcons.BRAND, t.accent, 2.0f));
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        mark.setBackground(NaruTheme.stroked(c, t.tray, t.stroke, 10, 1));
        int mPad = dp(c, 7);
        mark.setPadding(mPad, mPad, mPad, mPad);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(dp(c, 36), dp(c, 36));
        mLp.rightMargin = dp(c, 10);
        titleRow.addView(mark, mLp);

        TextView title = new TextView(c);
        title.setText(R.string.app_name);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTypeface(null, Typeface.BOLD);
        title.setLetterSpacing(-0.025f);
        title.setTextColor(t.text);
        LinearLayout.LayoutParams tiLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tiLp.rightMargin = dp(c, 8);
        titleRow.addView(title, tiLp);

        TextView badge = t.makeMonoBadge(
                c,
                appVersionBadge(c),
                t.accentSoft,
                t.accent,
                t.strokeStrong);
        titleRow.addView(badge);

        View spacer = new View(c);
        titleRow.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        FrameLayout themeBtn = new FrameLayout(c);
        themeBtn.setBackground(NaruTheme.pill(c, t.tray, t.stroke));
        themeBtn.setClickable(true);
        themeBtn.setFocusable(true);
        themeBtn.setContentDescription(t.dark ? L.t("라이트 모드로 전환", "Switch to light mode") : L.t("다크 모드로 전환", "Switch to dark mode"));
        ImageView themeIcon = new ImageView(c);
        themeIcon.setImageDrawable(NaruIcons.icon(
                c, t.dark ? NaruIcons.SUN : NaruIcons.MOON, t.textSecondary));
        themeIcon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        themeBtn.addView(themeIcon, new FrameLayout.LayoutParams(
                dp(c, 18), dp(c, 18), Gravity.CENTER));
        themeBtn.setOnClickListener(onToggleTheme);
        NaruMotion.attachPressFeedback(themeBtn);
        titleRow.addView(themeBtn, new LinearLayout.LayoutParams(dp(c, 48), dp(c, 48)));

        header.addView(titleRow);

        LinearLayout oauthBannerWrap = new LinearLayout(c);
        oauthBannerWrap.setOrientation(LinearLayout.HORIZONTAL);
        oauthBannerWrap.setGravity(Gravity.CENTER_VERTICAL);
        oauthBannerWrap.setVisibility(View.GONE);
        oauthBannerWrap.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        oauthBannerWrap.setBackground(NaruTheme.stroked(c, t.accentSoft, t.strokeStrong, 12, 1));
        oauthBannerWrap.setPadding(dp(c, 12), dp(c, 4), dp(c, 4), dp(c, 4));

        TextView oauthBannerText = new TextView(c);
        oauthBannerText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        oauthBannerText.setTextColor(t.accent);
        oauthBannerWrap.addView(
                oauthBannerText,
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        FrameLayout dismissBtn = new FrameLayout(c);
        dismissBtn.setClickable(true);
        dismissBtn.setFocusable(true);
        dismissBtn.setContentDescription(L.t("알림 배너 닫기", "Dismiss banner"));
        ImageView dismissIv = new ImageView(c);
        dismissIv.setImageDrawable(NaruIcons.icon(c, NaruIcons.CLOSE, t.textSecondary));
        dismissIv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        dismissBtn.addView(dismissIv, new FrameLayout.LayoutParams(
                dp(c, 16), dp(c, 16), Gravity.CENTER));
        dismissBtn.setOnClickListener(onDismissBanner);
        NaruMotion.attachPressFeedback(dismissBtn);
        oauthBannerWrap.addView(dismissBtn, new LinearLayout.LayoutParams(dp(c, 48), dp(c, 48)));

        LinearLayout.LayoutParams bannerLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bannerLp.topMargin = dp(c, 8);
        header.addView(oauthBannerWrap, bannerLp);

        LinearLayout tabTray = new LinearLayout(c);
        tabTray.setOrientation(LinearLayout.HORIZONTAL);
        tabTray.setBackground(NaruTheme.pill(c, t.tray, t.stroke));
        int tabPad = dp(c, 4);
        tabTray.setPadding(tabPad, tabPad, tabPad, tabPad);

        LinearLayout tab1Wrap = new LinearLayout(c);
        tab1Wrap.setOrientation(LinearLayout.HORIZONTAL);
        tab1Wrap.setGravity(Gravity.CENTER);
        tab1Wrap.setMinimumHeight(dp(c, 48));
        tab1Wrap.setClickable(true);
        tab1Wrap.setFocusable(true);
        tab1Wrap.setPadding(dp(c, 10), dp(c, 6), dp(c, 10), dp(c, 6));
        tab1Wrap.setOnClickListener(onTab1);
        TextView tab1Label = new TextView(c);
        tab1Label.setText(L.t("연결 & 설정", "Setup"));
        tab1Label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tab1Label.setSingleLine(true);
        tab1Label.setEllipsize(TextUtils.TruncateAt.END);
        tab1Wrap.addView(tab1Label);
        NaruMotion.attachPressFeedback(tab1Wrap);

        LinearLayout.LayoutParams t1Lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        t1Lp.rightMargin = dp(c, 8);
        tabTray.addView(tab1Wrap, t1Lp);

        LinearLayout tab2Wrap = new LinearLayout(c);
        tab2Wrap.setOrientation(LinearLayout.HORIZONTAL);
        tab2Wrap.setGravity(Gravity.CENTER);
        tab2Wrap.setMinimumHeight(dp(c, 48));
        tab2Wrap.setClickable(true);
        tab2Wrap.setFocusable(true);
        tab2Wrap.setPadding(dp(c, 8), dp(c, 6), dp(c, 8), dp(c, 6));
        tab2Wrap.setOnClickListener(onTab2);
        TextView tab2Label = new TextView(c);
        tab2Label.setText(L.t("미분류 빠른 교정", "Quick-Fix"));
        tab2Label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        tab2Label.setSingleLine(true);
        tab2Label.setEllipsize(TextUtils.TruncateAt.END);
        int maxLabelPx = Math.max(dp(c, 92), (int) (c.getResources().getDisplayMetrics().widthPixels * 0.30f));
        tab2Label.setMaxWidth(maxLabelPx);
        tab2Wrap.addView(tab2Label, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, 0f));

        TextView tab2Badge = new TextView(c);
        tab2Badge.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tab2Badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tab2Badge.setFontFeatureSettings("tnum");
        tab2Badge.setIncludeFontPadding(false);
        tab2Badge.setPadding(dp(c, 6), dp(c, 3), dp(c, 6), dp(c, 3));
        tab2Badge.setVisibility(View.GONE);
        LinearLayout.LayoutParams bgLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bgLp.leftMargin = dp(c, 5);
        tab2Wrap.addView(tab2Badge, bgLp);
        NaruMotion.attachPressFeedback(tab2Wrap);

        tabTray.addView(tab2Wrap, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout.LayoutParams tabBarLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tabBarLp.topMargin = dp(c, 10);
        header.addView(tabTray, tabBarLp);
        root.addView(header);

        FrameLayout pinnedHeader = new FrameLayout(c);
        pinnedHeader.setVisibility(View.GONE);
        pinnedHeader.setPadding(dp(c, 16), dp(c, 2), dp(c, 16), dp(c, 6));
        root.addView(pinnedHeader, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        FrameLayout contentContainer = new FrameLayout(c);
        root.addView(contentContainer, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return new ShellViews(
                root,
                tab1Wrap, tab1Label,
                tab2Wrap, tab2Label, tab2Badge,
                oauthBannerWrap, oauthBannerText,
                pinnedHeader,
                contentContainer);
    }

    static void applyBannerState(
            Context c, LinearLayout wrap, TextView tv, String text, boolean isError) {
        if (wrap == null || tv == null) {
            return;
        }
        if (text == null || text.isEmpty()) {
            wrap.setVisibility(View.GONE);
            return;
        }
        NaruTheme t = NaruTheme.of(c);
        wrap.setVisibility(View.VISIBLE);
        tv.setText(text);
        wrap.setBackground(NaruTheme.stroked(
                c,
                isError ? t.warnSoft : t.accentSoft,
                isError ? t.warnStroke : t.strokeStrong,
                12,
                1));
        tv.setTextColor(isError ? t.warn : t.accent);
    }

    static void updateTabBarState(
            Context c,
            LinearLayout tab1Wrap,
            TextView tab1Label,
            LinearLayout tab2Wrap,
            TextView tab2Label,
            TextView tab2Badge,
            int activeTab,
            int unclCount) {
        tab1Wrap.setContentDescription(L.t("연결 및 설정 탭", "Setup tab"));
        tab2Label.setText(L.t("미분류 빠른 교정", "Quick-Fix"));
        if (unclCount > 0) {
            tab2Badge.setText(String.valueOf(unclCount));
            tab2Badge.setVisibility(View.VISIBLE);
            tab2Wrap.setContentDescription(L.t("미분류 빠른 교정 탭, " + unclCount + "개 대기", "Quick-Fix tab, " + unclCount + " pending"));
        } else {
            tab2Badge.setVisibility(View.GONE);
            tab2Wrap.setContentDescription(L.t("미분류 빠른 교정 탭", "Quick-Fix tab"));
        }
        styleSegmentedTab(c, tab1Wrap, tab1Label, null, activeTab == 0);
        styleSegmentedTab(c, tab2Wrap, tab2Label, tab2Badge, activeTab == 1);
    }

    static void cycleThemeMode(Context c) {
        Config.setThemeMode(c, NaruTheme.isDark(c) ? Config.THEME_LIGHT : Config.THEME_DARK);
    }

    static void copyNaruKeyToClipboard(final Context c) {
        copySensitiveToClipboard(c, "NARU_KEY", Config.ensureNaruKey(c),
                L.t("NARU_KEY를 클립보드에 복사했습니다 (60초 후 자동 삭제).", "NARU_KEY copied to clipboard (auto-clears in 60s)."));
    }

    static void copySensitiveToClipboard(final Context c, String clipLabel, final String secret, String toastMsg) {
        final ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) {
            Toast.makeText(c, L.t("클립보드를 사용할 수 없습니다.", "Clipboard unavailable."), Toast.LENGTH_SHORT).show();
            return;
        }
        ClipData clip = ClipData.newPlainText(clipLabel, secret);
        if (Build.VERSION.SDK_INT >= 33) {
            PersistableBundle extras = new PersistableBundle();
            extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
            clip.getDescription().setExtras(extras);
        }
        cm.setPrimaryClip(clip);
        final Context appCtx = c.getApplicationContext();
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    ClipboardManager mgr = (ClipboardManager) appCtx.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (mgr != null && mgr.hasPrimaryClip()) {
                        ClipData cur = mgr.getPrimaryClip();
                        if (cur != null && cur.getItemCount() > 0) {
                            CharSequence cs = cur.getItemAt(0).getText();
                            if (cs != null && secret.equals(cs.toString())) {
                                if (Build.VERSION.SDK_INT >= 28) {
                                    mgr.clearPrimaryClip();
                                } else {
                                    mgr.setPrimaryClip(ClipData.newPlainText("", ""));
                                }
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        }, 60_000L);
        Toast.makeText(c, toastMsg, Toast.LENGTH_SHORT).show();
    }
}
