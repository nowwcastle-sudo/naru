package io.github.nowwcastle.naru;

import android.app.AlertDialog;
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
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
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

/**
 * Shared programmatic UI primitives, theme colors, and API 29-36 WindowInsets helper.
 */
final class UiKit {

    static final int COLOR_BG = Color.parseColor("#F5F6F8");
    static final int COLOR_CARD = Color.WHITE;
    static final int COLOR_PRIMARY = Color.parseColor("#1D4ED8");
    static final int COLOR_PRIMARY_SOFT = Color.parseColor("#EFF6FF");
    static final int COLOR_WARN_BG = Color.parseColor("#FEF3C7");
    static final int COLOR_WARN_FG = Color.parseColor("#92400E");
    static final int COLOR_OK = Color.parseColor("#15803D");
    static final int COLOR_MUTED = Color.parseColor("#6B7280");
    static final int COLOR_TEXT = Color.parseColor("#111827");
    static final int COLOR_BORDER = Color.parseColor("#E5E7EB");

    private UiKit() {}

    static int dp(Context c, int val) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, val, c.getResources().getDisplayMetrics()));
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
                    v.setPadding(sys.left, sys.top, sys.right, sys.bottom);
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

    static GradientDrawable pillDrawable(Context c, int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    static GradientDrawable pillOutlineDrawable(Context c, int bgColor, int strokeColor, int radiusDp) {
        GradientDrawable d = pillDrawable(c, bgColor, radiusDp);
        d.setStroke(dp(c, 1), strokeColor);
        return d;
    }

    static void styleTabButton(Context c, Button b, boolean selected) {
        if (selected) {
            b.setBackground(pillDrawable(c, COLOR_PRIMARY, 10));
            b.setTextColor(Color.WHITE);
            b.setTypeface(null, Typeface.BOLD);
        } else {
            b.setBackground(pillDrawable(c, COLOR_BG, 10));
            b.setTextColor(COLOR_TEXT);
            b.setTypeface(null, Typeface.NORMAL);
        }
        b.setPadding(dp(c, 10), dp(c, 8), dp(c, 10), dp(c, 8));
    }

    static LinearLayout makeCard(Context c, LinearLayout parent) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(pillDrawable(c, COLOR_CARD, 12));
        card.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(c, 10);
        parent.addView(card, lp);
        return card;
    }

    static void addCardTitle(Context c, LinearLayout card, String text) {
        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(COLOR_TEXT);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(c, 8);
        card.addView(tv, lp);
    }

    static LinearLayout addCollapsibleHeader(
            Context c,
            LinearLayout card,
            String title,
            boolean expanded,
            final Runnable onToggle) {
        LinearLayout hdr = new LinearLayout(c);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onToggle.run();
            }
        });

        TextView titleTv = new TextView(c);
        titleTv.setText(title);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setTextColor(COLOR_TEXT);
        hdr.addView(titleTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = new TextView(c);
        arrow.setText(expanded ? "접기 ▲" : "펼치기 ▼");
        arrow.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        arrow.setTextColor(COLOR_PRIMARY);
        hdr.addView(arrow);
        card.addView(hdr);

        LinearLayout body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        if (expanded) {
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            bLp.topMargin = dp(c, 10);
            card.addView(body, bLp);
        }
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
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rLp.bottomMargin = dp(c, 8);

        LinearLayout left = new LinearLayout(c);
        left.setOrientation(LinearLayout.VERTICAL);

        TextView tvLabel = new TextView(c);
        tvLabel.setText(label);
        tvLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvLabel.setTextColor(COLOR_TEXT);
        left.addView(tvLabel);

        TextView tvStatus = new TextView(c);
        tvStatus.setText(statusText);
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvStatus.setTextColor(ok ? COLOR_OK : COLOR_WARN_FG);
        left.addView(tvStatus);

        row.addView(left, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button btn = makeActionButton(c, buttonLabel, !ok);
        btn.setOnClickListener(listener);
        row.addView(btn);
        card.addView(row, rLp);
    }

    static void addSwitchRow(
            Context c,
            LinearLayout parent,
            String label,
            boolean checked,
            boolean enabled,
            CompoundButton.OnCheckedChangeListener listener) {
        Switch sw = new Switch(c);
        sw.setText(label);
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        sw.setTextColor(enabled ? COLOR_TEXT : COLOR_MUTED);
        sw.setChecked(checked);
        sw.setEnabled(enabled);
        sw.setOnCheckedChangeListener(listener);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 4);
        lp.bottomMargin = dp(c, 4);
        parent.addView(sw, lp);
    }

    static void addWarningBanner(Context c, LinearLayout parent, String text) {
        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTextColor(COLOR_WARN_FG);
        tv.setBackground(pillDrawable(c, COLOR_WARN_BG, 8));
        tv.setPadding(dp(c, 10), dp(c, 8), dp(c, 10), dp(c, 8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 4);
        lp.bottomMargin = dp(c, 8);
        parent.addView(tv, lp);
    }

    static TextView makeSmallLabel(Context c, String text) {
        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTextColor(COLOR_MUTED);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(c, 6);
        lp.bottomMargin = dp(c, 2);
        tv.setLayoutParams(lp);
        return tv;
    }

    static Button makeActionButton(Context c, String text, boolean primary) {
        Button b = new Button(c);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setBackground(pillDrawable(c, primary ? COLOR_PRIMARY : COLOR_BG, 8));
        b.setTextColor(primary ? Color.WHITE : COLOR_TEXT);
        b.setPadding(dp(c, 12), dp(c, 6), dp(c, 12), dp(c, 6));
        b.setMinimumHeight(dp(c, 36));
        return b;
    }

    static Button makeChipButton(Context c, String text, boolean danger) {
        Button b = new Button(c);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setBackground(pillDrawable(c, danger ? COLOR_WARN_BG : COLOR_PRIMARY_SOFT, 14));
        b.setTextColor(danger ? COLOR_WARN_FG : COLOR_PRIMARY);
        b.setPadding(dp(c, 8), dp(c, 4), dp(c, 8), dp(c, 4));
        b.setMinimumHeight(dp(c, 34));
        return b;
    }

    static void styleScopeButton(Context c, Button b, boolean selected) {
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setPadding(dp(c, 8), dp(c, 5), dp(c, 8), dp(c, 5));
        b.setMinimumHeight(dp(c, 32));
        if (selected) {
            b.setBackground(pillOutlineDrawable(c, COLOR_PRIMARY_SOFT, COLOR_PRIMARY, 8));
            b.setTextColor(COLOR_PRIMARY);
            b.setTypeface(null, Typeface.BOLD);
        } else {
            b.setBackground(pillOutlineDrawable(c, COLOR_BG, COLOR_BORDER, 8));
            b.setTextColor(COLOR_MUTED);
            b.setTypeface(null, Typeface.NORMAL);
        }
    }

    @SuppressWarnings("deprecation")
    static String resolveAppLabel(Context c, String pkg) {
        try {
            PackageManager pm = c.getPackageManager();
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

    static String maskKeyDisplay(String key) {
        if (key == null || key.length() < 16) {
            return "(미생성)";
        }
        return key.substring(0, 10) + "••••••••••" + key.substring(key.length() - 6);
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
            // Fall back to seen/configured apps.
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
        new AlertDialog.Builder(c)
                .setTitle(forExcluded ? "제외 앱 선택" : "웹훅 허용 앱 선택 (비우면 전체)")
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
                        if (forExcluded) {
                            Config.setExcludedApps(c, updated);
                        } else {
                            Config.setWebhookAppFilters(c, updated);
                        }
                        onSaved.run();
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }

    static final class ShellViews {
        final LinearLayout root;
        final Button tab1Btn;
        final Button tab2Btn;
        final TextView oauthBanner;
        final FrameLayout contentContainer;

        ShellViews(LinearLayout root, Button tab1Btn, Button tab2Btn, TextView oauthBanner, FrameLayout contentContainer) {
            this.root = root;
            this.tab1Btn = tab1Btn;
            this.tab2Btn = tab2Btn;
            this.oauthBanner = oauthBanner;
            this.contentContainer = contentContainer;
        }
    }

    static ShellViews buildShell(Context c, View.OnClickListener onTab1, View.OnClickListener onTab2) {
        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BG);
        applyEdgeToEdgeInsets(root);

        LinearLayout header = new LinearLayout(c);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setBackgroundColor(COLOR_CARD);
        header.setPadding(dp(c, 16), dp(c, 14), dp(c, 16), dp(c, 10));

        LinearLayout titleRow = new LinearLayout(c);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(c);
        title.setText(R.string.app_name);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(COLOR_TEXT);
        titleRow.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView badge = new TextView(c);
        badge.setText(Config.isFullVariant(c) ? "v2.0 FULL" : "v2.0 CORE");
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        badge.setTypeface(null, Typeface.BOLD);
        badge.setTextColor(COLOR_PRIMARY);
        badge.setBackground(pillDrawable(c, COLOR_PRIMARY_SOFT, 12));
        badge.setPadding(dp(c, 10), dp(c, 4), dp(c, 10), dp(c, 4));
        titleRow.addView(badge);
        header.addView(titleRow);

        TextView oauthBanner = new TextView(c);
        oauthBanner.setVisibility(View.GONE);
        oauthBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        oauthBanner.setPadding(dp(c, 10), dp(c, 8), dp(c, 10), dp(c, 8));
        oauthBanner.setBackground(pillDrawable(c, COLOR_PRIMARY_SOFT, 8));
        LinearLayout.LayoutParams bannerLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bannerLp.topMargin = dp(c, 8);
        header.addView(oauthBanner, bannerLp);

        LinearLayout tabBar = new LinearLayout(c);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tabBarLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tabBarLp.topMargin = dp(c, 10);

        Button tab1Btn = new Button(c);
        tab1Btn.setText("연결 & 설정");
        tab1Btn.setAllCaps(false);
        tab1Btn.setOnClickListener(onTab1);
        LinearLayout.LayoutParams t1Lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        t1Lp.rightMargin = dp(c, 6);
        tabBar.addView(tab1Btn, t1Lp);

        Button tab2Btn = new Button(c);
        tab2Btn.setText("미분류 빠른 교정");
        tab2Btn.setAllCaps(false);
        tab2Btn.setOnClickListener(onTab2);
        tabBar.addView(tab2Btn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        header.addView(tabBar, tabBarLp);
        root.addView(header);

        View divider = new View(c);
        divider.setBackgroundColor(COLOR_BORDER);
        root.addView(divider, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(c, 1)));

        FrameLayout contentContainer = new FrameLayout(c);
        root.addView(contentContainer, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return new ShellViews(root, tab1Btn, tab2Btn, oauthBanner, contentContainer);
    }

    static void copyNaruKeyToClipboard(final Context c) {
        final String key = Config.ensureNaruKey(c);
        final ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) {
            Toast.makeText(c, "클립보드를 사용할 수 없습니다.", Toast.LENGTH_SHORT).show();
            return;
        }
        ClipData clip = ClipData.newPlainText("NARU_KEY", key);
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
                            if (cs != null && key.equals(cs.toString())) {
                                if (Build.VERSION.SDK_INT >= 28) {
                                    mgr.clearPrimaryClip();
                                } else {
                                    mgr.setPrimaryClip(ClipData.newPlainText("", ""));
                                }
                            }
                        }
                    }
                } catch (Exception ignored) {
                    // Best-effort clipboard auto-clear.
                }
            }
        }, 60_000L);
        Toast.makeText(c, "NARU_KEY를 클립보드에 복사했습니다 (60초 후 자동 삭제).", Toast.LENGTH_SHORT).show();
    }
}
