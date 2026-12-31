package io.github.nowwcastle.naru;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

/**
 * Adaptive Day/Night design token system ("Obsidian Ferry" dark / "Mineral Alabaster" light),
 * machined Double-Bezel enclosures, and polarity-safe system widget adapters for Naru v2.0.
 * Zero external dependencies; API 29-36 compatible.
 */
final class NaruTheme {

    final boolean dark;
    final int bg;
    final int well;
    final int tray;
    final int card;
    final int elevated;
    final int stroke;
    final int strokeStrong;
    final int text;
    final int textSecondary;
    final int textMuted;
    final int accent;
    final int onAccent;
    final int accentSoft;
    final int warn;
    final int warnSoft;
    final int warnStroke;
    final int danger;
    final int dangerSolid;
    final int onDangerSolid;
    final int dangerSoft;
    final int dangerStroke;
    final int iconCircleOnAccent;
    final int iconCircleOnSurface;

    private NaruTheme(boolean dark) {
        this.dark = dark;
        if (dark) {
            this.bg = Color.parseColor("#121416");
            this.well = Color.parseColor("#0C0E10");
            this.tray = Color.parseColor("#1A1C1E");
            this.card = Color.parseColor("#1E2022");
            this.elevated = Color.parseColor("#282A2C");
            this.stroke = Color.parseColor("#2B332F");
            this.strokeStrong = Color.parseColor("#44544C");
            this.text = Color.parseColor("#E8EAED");
            this.textSecondary = Color.parseColor("#BCCAC0");
            this.textMuted = Color.parseColor("#92A098");
            this.accent = Color.parseColor("#63DCA6");
            this.onAccent = Color.parseColor("#003824");
            this.accentSoft = Color.parseColor("#142C23");
            this.warn = Color.parseColor("#FFB77D");
            this.warnSoft = Color.parseColor("#2E2012");
            this.warnStroke = Color.parseColor("#6B4720");
            this.danger = Color.parseColor("#FFB4AB");
            this.dangerSolid = Color.parseColor("#93000B");
            this.onDangerSolid = Color.WHITE;
            this.dangerSoft = Color.parseColor("#351417");
            this.dangerStroke = Color.parseColor("#6E282C");
            this.iconCircleOnAccent = Color.parseColor("#24003824");
            this.iconCircleOnSurface = Color.parseColor("#14FFFFFF");
        } else {
            this.bg = Color.parseColor("#F5F6F8");
            this.well = Color.parseColor("#ECEEF1");
            this.tray = Color.parseColor("#E5E7EB");
            this.card = Color.parseColor("#FFFFFF");
            this.elevated = Color.parseColor("#F9FAFB");
            this.stroke = Color.parseColor("#D5DAD7");
            this.strokeStrong = Color.parseColor("#9BA8A0");
            this.text = Color.parseColor("#16181A");
            this.textSecondary = Color.parseColor("#3D4A42");
            this.textMuted = Color.parseColor("#546058");
            this.accent = Color.parseColor("#006947");
            this.onAccent = Color.WHITE;
            this.accentSoft = Color.parseColor("#DCEFE6");
            this.warn = Color.parseColor("#8D4B00");
            this.warnSoft = Color.parseColor("#FDF0DC");
            this.warnStroke = Color.parseColor("#E2BC84");
            this.danger = Color.parseColor("#B40B18");
            this.dangerSolid = Color.parseColor("#BF0715");
            this.onDangerSolid = Color.WHITE;
            this.dangerSoft = Color.parseColor("#FDE8E8");
            this.dangerStroke = Color.parseColor("#E5A3A7");
            this.iconCircleOnAccent = Color.parseColor("#26FFFFFF");
            this.iconCircleOnSurface = Color.parseColor("#12000000");
        }
    }

    static boolean isDark(Context c) {
        if (c == null) {
            return true;
        }
        String mode = Config.themeMode(c);
        if (Config.THEME_DARK.equals(mode)) {
            return true;
        }
        if (Config.THEME_LIGHT.equals(mode)) {
            return false;
        }
        int mask = c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mask == Configuration.UI_MODE_NIGHT_YES;
    }

    static NaruTheme of(Context c) {
        return new NaruTheme(isDark(c));
    }

    static int widgetThemeRes(Context c) {
        return isDark(c)
                ? android.R.style.Theme_DeviceDefault_NoActionBar
                : android.R.style.Theme_DeviceDefault_Light_NoActionBar;
    }

    static int dialogThemeRes(Context c) {
        return isDark(c)
                ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
    }

    static Context themedContext(Context c) {
        return new ContextThemeWrapper(c, widgetThemeRes(c));
    }

    static AlertDialog.Builder newAlertDialog(Context c) {
        return new AlertDialog.Builder(c, dialogThemeRes(c));
    }

    @SuppressWarnings("deprecation")
    static void applySystemBars(Activity activity) {
        if (activity == null) {
            return;
        }
        NaruTheme t = of(activity);
        Window w = activity.getWindow();
        if (w == null) {
            return;
        }
        w.setStatusBarColor(t.bg);
        w.setNavigationBarColor(t.bg);
        View decor = w.getDecorView();
        if (decor == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController ctrl = decor.getWindowInsetsController();
            if (ctrl != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(t.dark ? 0 : mask, mask);
            }
        } else {
            int flags = decor.getSystemUiVisibility();
            int lightFlags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            if (t.dark) {
                flags &= ~lightFlags;
            } else {
                flags |= lightFlags;
            }
            decor.setSystemUiVisibility(flags);
        }
    }

    static int dp(Context c, int val) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, val, c.getResources().getDisplayMetrics()));
    }

    static GradientDrawable fill(Context c, int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    static GradientDrawable stroked(Context c, int bgColor, int strokeColor, int radiusDp, int strokeDp) {
        GradientDrawable d = fill(c, bgColor, radiusDp);
        d.setStroke(dp(c, strokeDp), strokeColor);
        return d;
    }

    static GradientDrawable dashed(Context c, int bgColor, int strokeColor, int radiusDp) {
        GradientDrawable d = fill(c, bgColor, radiusDp);
        d.setStroke(dp(c, 1), strokeColor, dp(c, 4), dp(c, 3));
        return d;
    }

    static GradientDrawable pill(Context c, int bgColor, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(bgColor);
        d.setCornerRadius(dp(c, 999));
        if (strokeColor != 0) {
            d.setStroke(dp(c, 1), strokeColor);
        }
        return d;
    }

    void styleSwitch(Switch sw) {
        ColorStateList thumb = new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{dark ? onAccent : card, textSecondary});
        ColorStateList track = new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{accent, strokeStrong});
        sw.setThumbTintList(thumb);
        sw.setTrackTintList(track);
    }

    void styleCheckBox(CheckBox cb) {
        ColorStateList tint = new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{accent, textMuted});
        cb.setButtonTintList(tint);
    }

    Spinner makeThemedSpinner(Context c, final String[] items, String a11yLabel) {
        final Spinner sp = new Spinner(themedContext(c));
        sp.setMinimumHeight(dp(c, 48));
        Drawable bgBox = stroked(c, well, stroke, 10, 1);
        Drawable caret = NaruIcons.icon(c, NaruIcons.CHEVRON_DOWN, textSecondary);
        LayerDrawable layered = new LayerDrawable(new Drawable[]{bgBox, caret});
        int sz = dp(c, 18);
        layered.setLayerSize(1, sz, sz);
        layered.setLayerGravity(1, Gravity.END | Gravity.CENTER_VERTICAL);
        layered.setLayerInsetEnd(1, dp(c, 12));
        sp.setBackground(layered);
        sp.setPopupBackgroundDrawable(stroked(c, card, strokeStrong, 12, 1));
        sp.setPadding(dp(c, 12), dp(c, 4), dp(c, 36), dp(c, 4));
        if (a11yLabel != null && !a11yLabel.isEmpty()) {
            sp.setContentDescription(a11yLabel);
        }
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(
                c, android.R.layout.simple_spinner_item, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = convertView instanceof TextView
                        ? (TextView) convertView
                        : new TextView(parent.getContext());
                tv.setText(items[position]);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
                tv.setTextColor(text);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                tv.setGravity(Gravity.CENTER_VERTICAL);
                tv.setMinHeight(dp(parent.getContext(), 40));
                tv.setPadding(dp(parent.getContext(), 2), 0, dp(parent.getContext(), 4), 0);
                return tv;
            }

            @Override
            public View getDropDownView(int position, View convertView, ViewGroup parent) {
                TextView tv = convertView instanceof TextView
                        ? (TextView) convertView
                        : new TextView(parent.getContext());
                tv.setText(items[position]);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                tv.setTextColor(text);
                tv.setBackgroundColor(card);
                tv.setGravity(Gravity.CENTER_VERTICAL);
                tv.setMinHeight(dp(parent.getContext(), 48));
                int ph = dp(parent.getContext(), 14);
                int pv = dp(parent.getContext(), 10);
                tv.setPadding(ph, pv, ph, pv);
                return tv;
            }
        };
        sp.setAdapter(adapter);
        return sp;
    }

    /**
     * Machined Double-Bezel card (Doppelrand):
     * Outer tray (20dp, 4dp padding, hairline border) + concentric inner core (16dp).
     */
    LinearLayout addDoubleBezelCard(Context c, LinearLayout parent, int bottomMarginDp) {
        LinearLayout outer = new LinearLayout(c);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackground(stroked(c, tray, stroke, 20, 1));
        int bezel = dp(c, 4);
        outer.setPadding(bezel, bezel, bezel, bezel);

        LinearLayout inner = new LinearLayout(c);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setBackground(stroked(c, card, stroke, 16, 1));
        inner.setPadding(dp(c, 14), dp(c, 14), dp(c, 14), dp(c, 14));
        outer.addView(inner, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(c, bottomMarginDp);
        parent.addView(outer, lp);
        return inner;
    }

    LinearLayout makeWell(Context c, int padH, int padV) {
        LinearLayout w = new LinearLayout(c);
        w.setOrientation(LinearLayout.VERTICAL);
        w.setBackground(stroked(c, well, stroke, 12, 1));
        w.setPadding(dp(c, padH), dp(c, padV), dp(c, padH), dp(c, padV));
        return w;
    }

    TextView makeMonoBadge(Context c, String label, int bgColor, int fgColor, int borderColor) {
        TextView tv = new TextView(c);
        tv.setText(label);
        tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        tv.setTextColor(fgColor);
        tv.setLetterSpacing(0.06f);
        tv.setFontFeatureSettings("tnum");
        tv.setIncludeFontPadding(false);
        tv.setBackground(pill(c, bgColor, borderColor));
        tv.setPadding(dp(c, 8), dp(c, 4), dp(c, 8), dp(c, 4));
        return tv;
    }

    LinearLayout makePillCta(
            Context c,
            String label,
            boolean primary,
            Drawable leadingIcon,
            Drawable trailingIcon,
            boolean commitHaptic,
            View.OnClickListener onClick) {
        LinearLayout btn = new LinearLayout(c);
        btn.setOrientation(LinearLayout.HORIZONTAL);
        btn.setGravity(Gravity.CENTER_VERTICAL);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setMinimumHeight(dp(c, 48));
        btn.setBackground(pill(c, primary ? accent : elevated, primary ? 0 : stroke));
        int leftPad = leadingIcon != null ? dp(c, 12) : dp(c, 14);
        int rightPad = trailingIcon != null ? dp(c, 6) : dp(c, 14);
        btn.setPadding(leftPad, dp(c, 6), rightPad, dp(c, 6));
        btn.setContentDescription(label);

        if (leadingIcon != null) {
            ImageView iv = new ImageView(c);
            iv.setImageDrawable(leadingIcon);
            iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(dp(c, 18), dp(c, 18));
            iLp.rightMargin = dp(c, 6);
            btn.addView(iv, iLp);
        }

        TextView tv = new TextView(c);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(primary ? onAccent : text);
        tv.setGravity(trailingIcon != null ? Gravity.CENTER_VERTICAL : Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tLp = trailingIcon != null
                ? new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                : new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        if (trailingIcon == null && leadingIcon == null) {
            btn.setGravity(Gravity.CENTER);
        }
        btn.addView(tv, tLp);

        if (trailingIcon != null) {
            ImageView trail = new ImageView(c);
            trail.setImageDrawable(trailingIcon);
            trail.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            trail.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            trail.setBackground(pill(c, primary ? iconCircleOnAccent : iconCircleOnSurface, 0));
            int pad = dp(c, 8);
            trail.setPadding(pad, pad, pad, pad);
            LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(dp(c, 34), dp(c, 34));
            trLp.leftMargin = dp(c, 6);
            btn.addView(trail, trLp);
        }

        btn.setOnClickListener(NaruMotion.wrapWithCommitHaptic(onClick, commitHaptic));
        NaruMotion.attachPressFeedback(btn);
        return btn;
    }

    LinearLayout addInstrumentHeader(Context c, LinearLayout card, String title, Drawable trailingIcon) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView tv = new TextView(c);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setLetterSpacing(-0.015f);
        tv.setTextColor(text);
        row.addView(tv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (trailingIcon != null) {
            ImageView iv = new ImageView(c);
            iv.setImageDrawable(trailingIcon);
            iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            row.addView(iv, new LinearLayout.LayoutParams(dp(c, 18), dp(c, 18)));
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(c, 10);
        card.addView(row, lp);
        return row;
    }
}
