package io.github.nowwcastle.naru;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Multi-select batch triage header, high-contrast selection widgets, scope/tag/guard dialogs,
 * and read-only custom tag discovery helpers for QuickFixTab.
 * Pure Android API 29+ / Java 8; zero external dependencies.
 */
final class QuickFixBatchBar {

    static final int SCOPE_SENDER = 0;
    static final int SCOPE_CHANNEL = 1;
    static final int SCOPE_APP = 2;
    static final String PKG_FILTER_SMS = "__sms__";

    private static final int CHIPS_PER_ROW = 3;
    private static final Pattern CUSTOM_TAG_PATTERN = Pattern.compile("^[a-z0-9_-]{1,32}$");

    static final class FilterChipItem {
        final String key;
        final String label;
        final int count;

        FilterChipItem(String key, String label, int count) {
            this.key = key;
            this.label = label;
            this.count = count;
        }
    }

    interface ChipSelectCallback {
        void onSelect(String key);
    }

    interface HeaderCallbacks {
        void onSelectAllFiltered();
        void onClearSelection();
        void onExitSelection();
        void onClearFilter();
        void onClearAppFilter();
        void onOpenScopePicker();
        void onIgnoreSelected();
        void onClassifySelected();
    }

    interface ScopeCallback {
        void onScopeSelected(int scopeMode);
    }

    interface IgnoreCallback {
        void onConfirm(List<OutboxStore.UnclassifiedGroupRow> targets, int scopeMode);
    }

    interface ClassifyCallback {
        void onConfirm(String tag, int scopeMode);
    }

    interface TagCallback {
        void onTag(String tag);
    }

    static final class HeaderRefs {
        final LinearLayout root;
        final Button selectAllBtn;
        final Button clearBtn;
        final Button doneBtn;
        final Button scopeBtn;
        final Button ignoreBtn;
        final Button classifyBtn;

        HeaderRefs(
                LinearLayout root,
                Button selectAllBtn,
                Button clearBtn,
                Button doneBtn,
                Button scopeBtn,
                Button ignoreBtn,
                Button classifyBtn) {
            this.root = root;
            this.selectAllBtn = selectAllBtn;
            this.clearBtn = clearBtn;
            this.doneBtn = doneBtn;
            this.scopeBtn = scopeBtn;
            this.ignoreBtn = ignoreBtn;
            this.classifyBtn = classifyBtn;
        }
    }

    private QuickFixBatchBar() {}

    static boolean isValidCustomTag(String raw) {
        return raw != null && CUSTOM_TAG_PATTERN.matcher(raw).matches();
    }

    static boolean hasValidPkg(OutboxStore.UnclassifiedGroupRow row) {
        return row != null && row.pkg != null && !EventRules.sanitizeKeyPart(row.pkg).isEmpty();
    }

    static boolean isProtectedIgnoreRow(OutboxStore.UnclassifiedGroupRow row) {
        if (row == null) {
            return false;
        }
        if (EventRules.isProtectedIgnorePackage(row.pkg)) {
            return true;
        }
        return (row.pkg == null || row.pkg.trim().isEmpty())
                && "sms".equalsIgnoreCase(row.channelId);
    }

    static boolean isProtectedIgnoreRuleKey(String groupKey) {
        if (groupKey == null) {
            return false;
        }
        int first = groupKey.indexOf('|');
        String pkg = first >= 0 ? groupKey.substring(0, first) : groupKey;
        String chan = "";
        if (first >= 0) {
            int second = groupKey.indexOf('|', first + 1);
            chan = second >= 0 ? groupKey.substring(first + 1, second) : groupKey.substring(first + 1);
        }
        if (EventRules.isProtectedIgnorePackage(pkg)) {
            return true;
        }
        return pkg.trim().isEmpty() && "sms".equalsIgnoreCase(chan);
    }

    static String appFilterKey(OutboxStore.UnclassifiedGroupRow row) {
        if (row == null) {
            return "";
        }
        if (row.pkg != null && !row.pkg.trim().isEmpty()) {
            return row.pkg.trim();
        }
        return PKG_FILTER_SMS;
    }

    static List<FilterChipItem> buildTopAppChips(
            List<OutboxStore.UnclassifiedGroupRow> groups, int limit) {
        if (groups == null || groups.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, Integer> counts = new LinkedHashMap<String, Integer>();
        Map<String, String> labels = new LinkedHashMap<String, String>();
        for (int i = 0; i < groups.size(); i++) {
            OutboxStore.UnclassifiedGroupRow g = groups.get(i);
            String key = appFilterKey(g);
            if (key.isEmpty()) {
                continue;
            }
            Integer prev = counts.get(key);
            counts.put(key, prev == null ? 1 : prev + 1);
            if (!labels.containsKey(key)) {
                if (PKG_FILTER_SMS.equals(key)) {
                    labels.put(key, L.t("문자 (SMS)", "SMS"));
                } else {
                    labels.put(key, displayAppName(g));
                }
            }
        }
        if (counts.size() < 2) {
            return Collections.emptyList();
        }
        List<FilterChipItem> items = new ArrayList<FilterChipItem>(counts.size());
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            items.add(new FilterChipItem(e.getKey(), labels.get(e.getKey()), e.getValue()));
        }
        Collections.sort(items, new Comparator<FilterChipItem>() {
            @Override
            public int compare(FilterChipItem a, FilterChipItem b) {
                int cmp = Integer.compare(b.count, a.count);
                if (cmp != 0) {
                    return cmp;
                }
                return a.label.compareToIgnoreCase(b.label);
            }
        });
        if (limit > 0 && items.size() > limit) {
            return new ArrayList<FilterChipItem>(items.subList(0, limit));
        }
        return items;
    }

    static List<FilterChipItem> buildRuleTagChips(List<OutboxStore.TagOverrideRow> rules) {
        if (rules == null || rules.isEmpty()) {
            return Collections.emptyList();
        }
        Map<String, Integer> counts = new LinkedHashMap<String, Integer>();
        for (int i = 0; i < rules.size(); i++) {
            OutboxStore.TagOverrideRow r = rules.get(i);
            if (r == null || r.tag == null || r.tag.trim().isEmpty()) {
                continue;
            }
            String tag = r.tag.trim();
            Integer prev = counts.get(tag);
            counts.put(tag, prev == null ? 1 : prev + 1);
        }
        List<FilterChipItem> items = new ArrayList<FilterChipItem>(counts.size());
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            items.add(new FilterChipItem(e.getKey(), e.getKey(), e.getValue()));
        }
        Collections.sort(items, new Comparator<FilterChipItem>() {
            @Override
            public int compare(FilterChipItem a, FilterChipItem b) {
                int cmp = Integer.compare(b.count, a.count);
                if (cmp != 0) {
                    return cmp;
                }
                return a.label.compareToIgnoreCase(b.label);
            }
        });
        return items;
    }

    static HorizontalScrollView buildFilterChipStrip(
            Context c,
            NaruTheme t,
            int totalCount,
            List<FilterChipItem> items,
            final String activeKey,
            final ChipSelectCallback onSelect) {
        HorizontalScrollView hsv = new HorizontalScrollView(c);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setFillViewport(false);

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        String safeActive = activeKey == null ? "" : activeKey;
        TextView allPill = makeFilterPill(c, t,
                L.t("전체 " + totalCount, "All " + totalCount),
                safeActive.isEmpty(),
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        onSelect.onSelect("");
                    }
                });
        LinearLayout.LayoutParams allLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        allLp.rightMargin = UiKit.dp(c, 6);
        row.addView(allPill, allLp);

        for (int i = 0; i < items.size(); i++) {
            final FilterChipItem item = items.get(i);
            final boolean isActive = item.key.equals(safeActive);
            TextView pill = makeFilterPill(c, t,
                    item.label + " " + item.count,
                    isActive,
                    new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            onSelect.onSelect(isActive ? "" : item.key);
                        }
                    });
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            if (i < items.size() - 1) {
                pLp.rightMargin = UiKit.dp(c, 6);
            }
            row.addView(pill, pLp);
        }

        hsv.addView(row, new HorizontalScrollView.LayoutParams(
                HorizontalScrollView.LayoutParams.WRAP_CONTENT,
                HorizontalScrollView.LayoutParams.WRAP_CONTENT));
        return hsv;
    }

    private static TextView makeFilterPill(
            Context c, NaruTheme t, String label, boolean active, View.OnClickListener onClick) {
        TextView tv = new TextView(c);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        tv.setFontFeatureSettings("tnum");
        tv.setTextColor(active ? t.accent : t.text);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setMaxWidth(UiKit.dp(c, 180));
        tv.setMinHeight(UiKit.dp(c, 48));
        tv.setMinimumHeight(UiKit.dp(c, 48));
        tv.setMinWidth(UiKit.dp(c, 48));
        tv.setPadding(UiKit.dp(c, 12), UiKit.dp(c, 6), UiKit.dp(c, 12), UiKit.dp(c, 6));
        tv.setBackground(active
                ? NaruTheme.stroked(c, t.accentSoft, t.accent, 999, 2)
                : NaruTheme.pill(c, t.well, t.strokeStrong));
        tv.setClickable(true);
        tv.setFocusable(true);
        tv.setSelected(active);
        tv.setContentDescription(label + (active ? L.t(", 필터 적용됨", ", active filter") : L.t(", 필터 적용", ", apply filter")));
        if (Build.VERSION.SDK_INT >= 30) {
            tv.setStateDescription(active ? L.t("선택됨", "Selected") : L.t("선택 안 됨", "Not selected"));
        }
        tv.setOnClickListener(onClick);
        NaruMotion.attachPressFeedback(tv);
        return tv;
    }

    static List<String> nonIgnoreBuiltInTags() {
        List<String> out = new ArrayList<String>();
        for (String tag : EventRules.DEFAULT_TAGS) {
            if (!"ignore".equals(tag)) {
                out.add(tag);
            }
        }
        return out;
    }

    static List<String> discoverCustomTags(List<OutboxStore.TagOverrideRow> rules) {
        TreeSet<String> sorted = new TreeSet<String>();
        if (rules != null) {
            for (int i = 0; i < rules.size(); i++) {
                OutboxStore.TagOverrideRow r = rules.get(i);
                if (r == null || r.tag == null) {
                    continue;
                }
                String tag = r.tag.trim();
                if (tag.isEmpty() || "unclassified".equals(tag)) {
                    continue;
                }
                if (EventRules.DEFAULT_TAGS.contains(tag)) {
                    continue;
                }
                if (CUSTOM_TAG_PATTERN.matcher(tag).matches()) {
                    sorted.add(tag);
                }
            }
        }
        return new ArrayList<String>(sorted);
    }

    static String scopeChipLabel(int scopeMode) {
        if (scopeMode == SCOPE_APP) {
            return L.t("앱 전체", "App");
        }
        if (scopeMode == SCOPE_CHANNEL) {
            return L.t("앱·채널", "Channel");
        }
        return L.t("발신자", "Sender");
    }

    static String scopeOptionLabel(int scopeMode) {
        if (scopeMode == SCOPE_APP) {
            return L.t("이 앱 전체", "Entire app");
        }
        if (scopeMode == SCOPE_CHANNEL) {
            return L.t("이 앱·채널 전체", "App + channel");
        }
        return L.t("이 발신자만", "This sender");
    }

    static String scopeSummary(int scopeMode) {
        if (scopeMode == SCOPE_APP) {
            return L.t("앱 전체", "Entire app");
        }
        if (scopeMode == SCOPE_CHANNEL) {
            return L.t("앱·채널 전체", "App + channel");
        }
        return L.t("발신자", "sender");
    }

    static int effectiveScopeForRow(OutboxStore.UnclassifiedGroupRow row, int requestedScope) {
        if (requestedScope == SCOPE_APP && !hasValidPkg(row)) {
            return SCOPE_SENDER;
        }
        return requestedScope;
    }

    static String resolveScopeKey(OutboxStore.UnclassifiedGroupRow row, int requestedScope) {
        int eff = effectiveScopeForRow(row, requestedScope);
        if (eff == SCOPE_APP) {
            return EventRules.pkgWildcardKey(row.pkg);
        }
        if (eff == SCOPE_CHANNEL) {
            return EventRules.channelWildcardKey(row.pkg, row.channelId);
        }
        return row.groupKey;
    }

    static boolean matchesScope(
            OutboxStore.UnclassifiedGroupRow candidate,
            OutboxStore.UnclassifiedGroupRow target,
            int requestedScope) {
        if (candidate == null || target == null) {
            return false;
        }
        int eff = effectiveScopeForRow(target, requestedScope);
        if (eff == SCOPE_APP) {
            String tPkg = EventRules.sanitizeKeyPart(EventRules.safe(target.pkg));
            String cPkg = EventRules.sanitizeKeyPart(EventRules.safe(candidate.pkg));
            return !tPkg.isEmpty() && tPkg.equals(cPkg);
        }
        if (eff == SCOPE_CHANNEL) {
            String tPkg = EventRules.sanitizeKeyPart(EventRules.safe(target.pkg));
            String cPkg = EventRules.sanitizeKeyPart(EventRules.safe(candidate.pkg));
            String tChan = EventRules.sanitizeKeyPart(EventRules.safe(target.channelId));
            String cChan = EventRules.sanitizeKeyPart(EventRules.safe(candidate.channelId));
            return tPkg.equals(cPkg) && tChan.equals(cChan);
        }
        String tKey = OutboxStore.normalizeStoredGroupKey(target.groupKey);
        String cKey = OutboxStore.normalizeStoredGroupKey(candidate.groupKey);
        return tKey.equals(cKey);
    }

    static String displayAppName(OutboxStore.UnclassifiedGroupRow row) {
        if (row == null) {
            return L.t("알 수 없음", "Unknown");
        }
        if (row.app != null && !row.app.trim().isEmpty()) {
            return row.app.trim();
        }
        if (row.pkg != null && !row.pkg.trim().isEmpty()) {
            return row.pkg.trim();
        }
        if (row.channelId != null && !row.channelId.trim().isEmpty()) {
            return row.channelId.trim().toUpperCase(Locale.US);
        }
        return L.t("알 수 없음", "Unknown");
    }

    static TextView buildSelectTogglePill(Context c, NaruTheme t, View.OnClickListener onClick) {
        TextView pill = new TextView(c);
        pill.setText(L.t("선택", "Select"));
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        pill.setTypeface(null, Typeface.BOLD);
        pill.setTextColor(t.accent);
        pill.setGravity(Gravity.CENTER);
        pill.setSingleLine(true);
        pill.setEllipsize(TextUtils.TruncateAt.END);
        pill.setMinHeight(UiKit.dp(c, 48));
        pill.setMinimumHeight(UiKit.dp(c, 48));
        pill.setMinWidth(UiKit.dp(c, 48));
        pill.setPadding(UiKit.dp(c, 12), UiKit.dp(c, 6), UiKit.dp(c, 12), UiKit.dp(c, 6));
        pill.setBackground(NaruTheme.pill(c, t.accentSoft, t.accent));
        pill.setClickable(true);
        pill.setFocusable(true);
        pill.setContentDescription(L.t("여러 항목 선택 모드 켜기", "Enter multi-select mode"));
        pill.setOnClickListener(onClick);
        NaruMotion.attachPressFeedback(pill);
        return pill;
    }

    static FrameLayout buildCheckbox(Context c, NaruTheme t, boolean checked) {
        FrameLayout hit = new FrameLayout(c);
        hit.setMinimumWidth(UiKit.dp(c, 48));
        hit.setMinimumHeight(UiKit.dp(c, 48));
        hit.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        View box = new View(c);
        updateCheckboxVisual(c, t, box, checked);
        hit.addView(box, new FrameLayout.LayoutParams(
                UiKit.dp(c, 24), UiKit.dp(c, 24), Gravity.CENTER));
        return hit;
    }

    static void updateCheckboxHolder(Context c, NaruTheme t, FrameLayout hit, boolean checked) {
        if (hit != null && hit.getChildCount() > 0) {
            updateCheckboxVisual(c, t, hit.getChildAt(0), checked);
        }
    }

    private static void updateCheckboxVisual(Context c, NaruTheme t, View box, boolean checked) {
        if (checked) {
            box.setBackground(new CheckBoxDrawable(c, t.accent, t.accent, t.onAccent, true));
        } else {
            box.setBackground(new CheckBoxDrawable(c, t.card, t.accent, t.onAccent, false));
        }
    }

    static HeaderRefs buildHeader(
            Context c,
            NaruTheme t,
            String activeFilter,
            String activeAppFilterLabel,
            int filteredCount,
            int selectedCount,
            int scopeMode,
            final HeaderCallbacks cb) {
        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(NaruTheme.stroked(c, t.tray, t.accent, 16, 1));
        int p = UiKit.dp(c, 6);
        root.setPadding(p, p, p, p);

        String trimmedFilter = activeFilter == null ? "" : activeFilter.trim();
        String trimmedApp = activeAppFilterLabel == null ? "" : activeAppFilterLabel.trim();
        if (!trimmedFilter.isEmpty() || !trimmedApp.isEmpty()) {
            HorizontalScrollView fScroll = new HorizontalScrollView(c);
            fScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout fRow = new LinearLayout(c);
            fRow.setOrientation(LinearLayout.HORIZONTAL);
            fRow.setGravity(Gravity.CENTER_VERTICAL);

            if (!trimmedApp.isEmpty()) {
                LinearLayout appChip = makeRemovableFilterChip(
                        c, t,
                        L.t("앱: " + trimmedApp, "App: " + trimmedApp),
                        L.t("앱 필터 해제", "Clear app filter"),
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                cb.onClearAppFilter();
                            }
                        });
                LinearLayout.LayoutParams acLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                if (!trimmedFilter.isEmpty()) {
                    acLp.rightMargin = UiKit.dp(c, 6);
                }
                fRow.addView(appChip, acLp);
            }

            if (!trimmedFilter.isEmpty()) {
                LinearLayout textChip = makeRemovableFilterChip(
                        c, t,
                        L.t("필터: \"" + trimmedFilter + "\"", "Filter: \"" + trimmedFilter + "\""),
                        L.t("검색 필터 해제", "Clear search filter"),
                        new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                cb.onClearFilter();
                            }
                        });
                fRow.addView(textChip, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            }

            fScroll.addView(fRow, new HorizontalScrollView.LayoutParams(
                    HorizontalScrollView.LayoutParams.WRAP_CONTENT,
                    HorizontalScrollView.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams fcLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            fcLp.bottomMargin = UiKit.dp(c, 6);
            root.addView(fScroll, fcLp);
        }

        // Row 1: [Select all N] [Clear] [Done]
        LinearLayout row1 = new LinearLayout(c);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);

        Button selectAllBtn = makeCompactBarButton(c, t, t.elevated, t.accent, t.accent);
        Button clearBtn = makeCompactBarButton(c, t, t.elevated, t.text, t.strokeStrong);
        Button doneBtn = makeCompactBarButton(c, t, t.elevated, t.text, t.accent);

        selectAllBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cb.onSelectAllFiltered();
            }
        });
        clearBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cb.onClearSelection();
            }
        });
        doneBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cb.onExitSelection();
            }
        });

        LinearLayout.LayoutParams saLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.35f);
        saLp.rightMargin = UiKit.dp(c, 6);
        LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f);
        clLp.rightMargin = UiKit.dp(c, 6);
        LinearLayout.LayoutParams dnLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.85f);
        row1.addView(selectAllBtn, saLp);
        row1.addView(clearBtn, clLp);
        row1.addView(doneBtn, dnLp);
        root.addView(row1);

        // Row 2: [Scope: Sender v] [Ignore N] [Classify N]
        LinearLayout row2 = new LinearLayout(c);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        r2Lp.topMargin = UiKit.dp(c, 6);

        Button scopeBtn = makeCompactBarButton(c, t, t.well, t.text, t.accent);
        Button ignoreBtn = makeCompactBarButton(c, t, t.dangerSolid, t.onDangerSolid, 0);
        Button classifyBtn = makeCompactBarButton(c, t, t.accent, t.onAccent, 0);

        scopeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cb.onOpenScopePicker();
            }
        });
        ignoreBtn.setOnClickListener(NaruMotion.wrapWithCommitHaptic(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cb.onIgnoreSelected();
            }
        }, true));
        classifyBtn.setOnClickListener(NaruMotion.wrapWithCommitHaptic(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                cb.onClassifySelected();
            }
        }, true));

        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f);
        scLp.rightMargin = UiKit.dp(c, 6);
        LinearLayout.LayoutParams igLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.95f);
        igLp.rightMargin = UiKit.dp(c, 6);
        LinearLayout.LayoutParams cfLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.05f);
        row2.addView(scopeBtn, scLp);
        row2.addView(ignoreBtn, igLp);
        row2.addView(classifyBtn, cfLp);
        root.addView(row2, r2Lp);

        HeaderRefs refs = new HeaderRefs(
                root, selectAllBtn, clearBtn, doneBtn, scopeBtn, ignoreBtn, classifyBtn);
        updateHeader(refs, filteredCount, selectedCount, scopeMode);
        return refs;
    }

    static void updateHeader(HeaderRefs refs, int filteredCount, int selectedCount, int scopeMode) {
        if (refs == null) {
            return;
        }
        refs.selectAllBtn.setText(L.t("전체 선택 " + filteredCount, "Select all " + filteredCount));
        refs.selectAllBtn.setContentDescription(
                L.t("필터 결과 " + filteredCount + "건 전체 선택", "Select all " + filteredCount + " filtered items"));
        boolean canSelectAll = filteredCount > 0;
        refs.selectAllBtn.setEnabled(canSelectAll);
        refs.selectAllBtn.setAlpha(canSelectAll ? 1f : 0.45f);

        refs.clearBtn.setText(L.t("해제", "Clear"));
        refs.clearBtn.setContentDescription(L.t("선택 해제", "Clear selection"));
        boolean hasSel = selectedCount > 0;
        refs.clearBtn.setEnabled(hasSel);
        refs.clearBtn.setAlpha(hasSel ? 1f : 0.45f);

        refs.doneBtn.setText(L.t("완료", "Done"));
        refs.doneBtn.setContentDescription(L.t("선택 모드 종료", "Exit selection mode"));

        String scLabel = scopeChipLabel(scopeMode);
        refs.scopeBtn.setText(scLabel + " \u25BE");
        refs.scopeBtn.setContentDescription(
                L.t("적용 범위: " + scopeOptionLabel(scopeMode), "Scope: " + scopeOptionLabel(scopeMode)));

        refs.ignoreBtn.setText(hasSel
                ? L.t("무시 " + selectedCount, "Ignore " + selectedCount)
                : L.t("무시", "Ignore"));
        refs.ignoreBtn.setContentDescription(hasSel
                ? L.t("선택한 " + selectedCount + "건 무시", "Ignore " + selectedCount + " selected items")
                : L.t("무시할 항목을 선택하세요", "Select items to ignore"));
        refs.ignoreBtn.setEnabled(hasSel);
        refs.ignoreBtn.setAlpha(hasSel ? 1f : 0.45f);

        refs.classifyBtn.setText(hasSel
                ? L.t("분류 " + selectedCount, "Classify " + selectedCount)
                : L.t("분류", "Classify"));
        refs.classifyBtn.setContentDescription(hasSel
                ? L.t("선택한 " + selectedCount + "건 분류", "Classify " + selectedCount + " selected items")
                : L.t("분류할 항목을 선택하세요", "Select items to classify"));
        refs.classifyBtn.setEnabled(hasSel);
        refs.classifyBtn.setAlpha(hasSel ? 1f : 0.45f);
    }

    private static LinearLayout makeRemovableFilterChip(
            Context c, NaruTheme t, String label, String clearA11y, View.OnClickListener onClear) {
        LinearLayout chip = new LinearLayout(c);
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setBackground(NaruTheme.stroked(c, t.well, t.accent, 999, 1));
        chip.setPadding(UiKit.dp(c, 12), 0, 0, 0);
        chip.setMinimumHeight(UiKit.dp(c, 48));

        TextView tv = new TextView(c);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(t.text);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setMaxWidth(UiKit.dp(c, 180));
        chip.addView(tv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        FrameLayout clearBtn = new FrameLayout(c);
        clearBtn.setClickable(true);
        clearBtn.setFocusable(true);
        clearBtn.setContentDescription(clearA11y);
        ImageView xIv = new ImageView(c);
        xIv.setImageDrawable(NaruIcons.icon(c, NaruIcons.CLOSE, t.accent));
        xIv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        clearBtn.addView(xIv, new FrameLayout.LayoutParams(
                UiKit.dp(c, 16), UiKit.dp(c, 16), Gravity.CENTER));
        clearBtn.setOnClickListener(onClear);
        NaruMotion.attachPressFeedback(clearBtn);
        chip.addView(clearBtn, new LinearLayout.LayoutParams(
                UiKit.dp(c, 48), UiKit.dp(c, 48)));
        return chip;
    }

    static void showRuleOverrideDialog(
            final Context c,
            final NaruTheme t,
            final OutboxStore.TagOverrideRow row,
            final List<String> customTags,
            final TagCallback onPick) {
        final String[] selectedTag = new String[]{row.tag};

        ScrollView sv = new ScrollView(c);
        LinearLayout body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        int pad = UiKit.dp(c, 14);
        body.setPadding(pad, UiKit.dp(c, 8), pad, UiKit.dp(c, 8));
        sv.addView(body);

        TextView desc = new TextView(c);
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        desc.setTextColor(t.textMuted);
        desc.setLineSpacing(0f, 1.25f);
        desc.setText(L.t(
                "이 규칙의 태그를 내 폰에 고정합니다. 이후 AI 규칙 동기화 시에도 내 폰 설정이 우선 유지됩니다.",
                "Pin a tag for this rule on your device. Local overrides take priority over future AI rule syncs."));
        body.addView(desc);

        LinearLayout keyWell = t.makeWell(c, 10, 6);
        TextView keyTv = new TextView(c);
        keyTv.setText(row.groupKey);
        keyTv.setTypeface(Typeface.MONOSPACE);
        keyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        keyTv.setTextColor(t.textSecondary);
        keyWell.addView(keyTv);
        body.addView(keyWell, topMarginLp(c, 8));

        final List<LinearLayout> chipViews = new ArrayList<LinearLayout>();
        final List<String> chipTags = new ArrayList<String>();
        final EditText customInput = new EditText(NaruTheme.themedContext(c));
        final TextView errorTv = new TextView(c);
        errorTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        errorTv.setTextColor(t.danger);
        errorTv.setVisibility(View.GONE);

        final Runnable refreshChips = new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < chipViews.size(); i++) {
                    String tag = chipTags.get(i);
                    styleSelectableTagChip(c, t, chipViews.get(i), tag, tag.equals(selectedTag[0]));
                }
            }
        };

        TextView builtInHeading = makeSectionHeading(c, t, L.t("기본 태그", "Built-in tags"));
        body.addView(builtInHeading, topMarginLp(c, 12));
        addSelectableTagGrid(c, t, EventRules.DEFAULT_TAGS, CHIPS_PER_ROW, body, chipViews, chipTags,
                new TagCallback() {
                    @Override
                    public void onTag(String tag) {
                        selectedTag[0] = tag;
                        errorTv.setVisibility(View.GONE);
                        if (!customInput.getText().toString().isEmpty()) {
                            customInput.setText("");
                        }
                        refreshChips.run();
                    }
                });

        if (customTags != null && !customTags.isEmpty()) {
            TextView customHeading = makeSectionHeading(c, t, L.t("사용 중인 커스텀 태그", "Active custom tags"));
            body.addView(customHeading, topMarginLp(c, 12));
            addSelectableTagGrid(c, t, customTags, 2, body, chipViews, chipTags,
                    new TagCallback() {
                        @Override
                        public void onTag(String tag) {
                            selectedTag[0] = tag;
                            errorTv.setVisibility(View.GONE);
                            if (!customInput.getText().toString().isEmpty()) {
                                customInput.setText("");
                            }
                            refreshChips.run();
                        }
                    });
        }
        refreshChips.run();

        TextView inputHeading = makeSectionHeading(c, t, L.t("+ 커스텀 태그 직접 입력", "+ Custom tag"));
        body.addView(inputHeading, topMarginLp(c, 12));

        customInput.setSingleLine(true);
        customInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        customInput.setTextColor(t.text);
        customInput.setHintTextColor(t.textMuted);
        customInput.setHint(L.t("소문자, 숫자, _, - (예: finance, work)", "lowercase, 0-9, _, - (e.g. finance)"));
        customInput.setContentDescription(L.t("새 커스텀 태그 이름 입력", "Enter new custom tag name"));
        customInput.setMinimumHeight(UiKit.dp(c, 48));
        customInput.setBackground(NaruTheme.stroked(c, t.well, t.strokeStrong, 10, 1));
        int ip = UiKit.dp(c, 12);
        customInput.setPadding(ip, UiKit.dp(c, 8), ip, UiKit.dp(c, 8));
        customInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                String txt = s == null ? "" : s.toString().trim();
                if (!txt.isEmpty()) {
                    selectedTag[0] = null;
                    errorTv.setVisibility(View.GONE);
                    refreshChips.run();
                }
            }
        });
        body.addView(customInput, topMarginLp(c, 6));
        body.addView(errorTv, topMarginLp(c, 6));

        final AlertDialog dialog = NaruTheme.newAlertDialog(c)
                .setTitle(L.t("태그 변경 (내 폰 고정)", "Override on Device"))
                .setView(sv)
                .setNegativeButton(L.t("취소", "Cancel"), null)
                .setPositiveButton(L.t("확인", "Confirm"), null)
                .create();
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface di) {
                Button confirmBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                if (confirmBtn != null) {
                    confirmBtn.setMinHeight(UiKit.dp(c, 48));
                    confirmBtn.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            String typed = customInput.getText().toString().trim().toLowerCase(Locale.US);
                            String tagToApply;
                            if (!typed.isEmpty()) {
                                if (!isValidCustomTag(typed)) {
                                    errorTv.setText(L.t(
                                            "영문 소문자, 숫자, '_', '-'만 사용하여 1~32자로 입력하세요.",
                                            "Use 1 to 32 lowercase letters, digits, '_', or '-'."));
                                    errorTv.setVisibility(View.VISIBLE);
                                    return;
                                }
                                tagToApply = typed;
                            } else if (selectedTag[0] != null) {
                                tagToApply = selectedTag[0];
                            } else {
                                errorTv.setText(L.t("태그를 선택하거나 새 이름을 입력하세요.",
                                        "Select a tag or enter a custom tag name."));
                                errorTv.setVisibility(View.VISIBLE);
                                return;
                            }
                            if ("ignore".equals(tagToApply) && isProtectedIgnoreRuleKey(row.groupKey)) {
                                errorTv.setText(L.t(
                                        "문자, 전화 등 필수 통신 항목은 무시로 변경할 수 없습니다.",
                                        "Essential SMS, phone, or telecom rules cannot be set to ignore."));
                                errorTv.setVisibility(View.VISIBLE);
                                return;
                            }
                            dialog.dismiss();
                            onPick.onTag(tagToApply);
                        }
                    });
                }
                Button cancelBtn = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
                if (cancelBtn != null) {
                    cancelBtn.setMinHeight(UiKit.dp(c, 48));
                }
            }
        });
        dialog.show();
    }

    private static Button makeCompactBarButton(
            Context c, NaruTheme t, int bgColor, int fgColor, int borderColor) {
        Button b = new Button(c);
        b.setAllCaps(false);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        b.setTypeface(null, Typeface.BOLD);
        b.setFontFeatureSettings("tnum");
        b.setTextColor(fgColor);
        b.setBackground(NaruTheme.pill(c, bgColor, borderColor));
        b.setPadding(UiKit.dp(c, 6), UiKit.dp(c, 4), UiKit.dp(c, 6), UiKit.dp(c, 4));
        b.setMinimumHeight(UiKit.dp(c, 48));
        b.setMinHeight(UiKit.dp(c, 48));
        b.setMinWidth(UiKit.dp(c, 48));
        b.setStateListAnimator(null);
        NaruMotion.attachPressFeedback(b);
        return b;
    }

    static void showScopeDialog(
            Context c,
            int currentScope,
            boolean anyMissingPkg,
            final ScopeCallback onSelected) {
        final String[] options = new String[]{
                scopeOptionLabel(SCOPE_SENDER),
                scopeOptionLabel(SCOPE_CHANNEL),
                scopeOptionLabel(SCOPE_APP)
                        + (anyMissingPkg ? L.t(" (패키지 없는 항목 제외)", " (sender for missing package)") : "")
        };
        final int[] chosen = new int[]{currentScope};
        NaruTheme.newAlertDialog(c)
                .setTitle(L.t("일괄 적용 범위", "Batch Scope"))
                .setSingleChoiceItems(options, currentScope, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        chosen[0] = which;
                    }
                })
                .setNegativeButton(L.t("취소", "Cancel"), null)
                .setPositiveButton(L.t("확인", "Confirm"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        onSelected.onScopeSelected(chosen[0]);
                    }
                })
                .show();
    }

    static void showIgnoreGuardDialog(
            final Context c,
            final NaruTheme t,
            final List<OutboxStore.UnclassifiedGroupRow> selectedRows,
            int initialScope,
            final IgnoreCallback onConfirm) {
        final List<OutboxStore.UnclassifiedGroupRow> protectedRows =
                new ArrayList<OutboxStore.UnclassifiedGroupRow>();
        final List<OutboxStore.UnclassifiedGroupRow> unprotectedRows =
                new ArrayList<OutboxStore.UnclassifiedGroupRow>();
        LinkedHashSet<String> protectedNames = new LinkedHashSet<String>();
        boolean anyMissingPkg = false;

        for (int i = 0; i < selectedRows.size(); i++) {
            OutboxStore.UnclassifiedGroupRow row = selectedRows.get(i);
            if (isProtectedIgnoreRow(row)) {
                protectedRows.add(row);
                protectedNames.add(displayAppName(row));
            } else {
                unprotectedRows.add(row);
                if (!hasValidPkg(row)) {
                    anyMissingPkg = true;
                }
            }
        }

        if (unprotectedRows.isEmpty()) {
            String names = joinNames(protectedNames, 5);
            String msg = L.t(
                    "선택한 " + protectedRows.size() + "건은 모두 문자, 전화 등 필수 통신 항목(" + names + ")이라 무시할 수 없습니다.",
                    protectedRows.size() == 1
                            ? "The selected item (" + names + ") is protected (SMS, phone, or telecom) and cannot be ignored."
                            : "All " + protectedRows.size() + " selected items (" + names + ") are protected (SMS, phone, or telecom) and cannot be ignored.");
            NaruTheme.newAlertDialog(c)
                    .setTitle(L.t("무시 보호 항목", "Protected Items"))
                    .setMessage(msg)
                    .setPositiveButton(L.t("확인", "OK"), null)
                    .show();
            return;
        }

        final int[] scopeHolder = new int[]{initialScope};
        ScrollView sv = new ScrollView(c);
        LinearLayout body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        int pad = UiKit.dp(c, 16);
        body.setPadding(pad, UiKit.dp(c, 10), pad, UiKit.dp(c, 8));
        sv.addView(body);

        TextView msgTv = new TextView(c);
        msgTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        msgTv.setTextColor(t.text);
        msgTv.setLineSpacing(0f, 1.3f);
        if (!protectedRows.isEmpty()) {
            String names = joinNames(protectedNames, 5);
            msgTv.setText(L.t(
                    "보호 항목 " + protectedRows.size() + "건(" + names + ")은 문자·전화 보호 정책으로 제외됩니다. 나머지 " + unprotectedRows.size() + "건을 무시할까요?",
                    protectedRows.size() + " protected (" + names + ") will be excluded due to SMS/telecom protection. Ignore the remaining " + unprotectedRows.size() + "?"));
        } else {
            msgTv.setText(L.t(
                    "선택한 " + unprotectedRows.size() + "건에 'ignore' 태그를 적용합니다. 적용 범위를 확인하세요.",
                    unprotectedRows.size() == 1
                            ? "Apply 'ignore' tag to 1 selected item. Confirm the scope below."
                            : "Apply 'ignore' tag to " + unprotectedRows.size() + " selected items. Confirm the scope below."));
        }
        body.addView(msgTv);

        final TextView scopeWarn = new TextView(c);
        scopeWarn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        scopeWarn.setTextColor(t.warn);
        scopeWarn.setLineSpacing(0f, 1.25f);
        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        wLp.topMargin = UiKit.dp(c, 10);
        body.addView(scopeWarn, wLp);

        final boolean missingPkgFlag = anyMissingPkg;
        final Runnable syncWarn = new Runnable() {
            @Override
            public void run() {
                if (scopeHolder[0] == SCOPE_APP) {
                    scopeWarn.setText(missingPkgFlag
                            ? L.t("앱 전체 범위는 해당 앱의 모든 향후 알림을 무시합니다. 패키지 정보가 없는 항목은 발신자 단위로만 적용됩니다.",
                                    "Entire app ignores all future alerts from these apps. Items without a package name use sender scope.")
                            : L.t("앱 전체 범위는 해당 앱의 모든 향후 알림을 무시합니다.",
                                    "Entire app ignores all future alerts from these apps."));
                    scopeWarn.setVisibility(View.VISIBLE);
                } else if (scopeHolder[0] == SCOPE_CHANNEL) {
                    scopeWarn.setText(L.t("앱·채널 전체 범위는 같은 채널의 향후 알림을 모두 무시합니다.",
                            "App + channel ignores all future alerts in those channels."));
                    scopeWarn.setVisibility(View.VISIBLE);
                } else {
                    scopeWarn.setVisibility(View.GONE);
                }
            }
        };

        body.addView(buildDialogScopeSelector(c, t, scopeHolder, syncWarn), topMarginLp(c, 12));
        syncWarn.run();

        String title = !protectedRows.isEmpty()
                ? L.t("보호 항목 포함됨", "Protected Items Included")
                : L.t("일괄 무시 확인", "Confirm Batch Ignore");
        String confirmLabel = !protectedRows.isEmpty()
                ? L.t("보호 앱 제외하고 " + unprotectedRows.size() + "건 무시",
                        "Exclude protected & ignore " + unprotectedRows.size())
                : L.t("무시 " + unprotectedRows.size() + "건",
                        "Ignore " + unprotectedRows.size());

        NaruTheme.newAlertDialog(c)
                .setTitle(title)
                .setView(sv)
                .setNegativeButton(L.t("취소", "Cancel"), null)
                .setPositiveButton(confirmLabel, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        onConfirm.onConfirm(unprotectedRows, scopeHolder[0]);
                    }
                })
                .show();
    }

    static void showClassifyDialog(
            final Context c,
            final NaruTheme t,
            final int selectedCount,
            int initialScope,
            final List<String> customTags,
            final boolean anyMissingPkg,
            final ClassifyCallback onConfirm) {
        final int[] scopeHolder = new int[]{initialScope};
        final String[] selectedTag = new String[]{null};

        ScrollView sv = new ScrollView(c);
        LinearLayout body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        int pad = UiKit.dp(c, 14);
        body.setPadding(pad, UiKit.dp(c, 8), pad, UiKit.dp(c, 8));
        sv.addView(body);

        TextView scopeTitle = makeSectionHeading(c, t, L.t("적용 범위", "Scope"));
        body.addView(scopeTitle);

        final TextView missingNote = new TextView(c);
        missingNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        missingNote.setTextColor(t.warn);
        missingNote.setText(L.t("패키지 정보가 없는 항목은 발신자 단위로 적용됩니다.",
                "Items without a package name will use sender scope."));
        missingNote.setVisibility(View.GONE);

        Runnable syncMissing = new Runnable() {
            @Override
            public void run() {
                missingNote.setVisibility(anyMissingPkg && scopeHolder[0] == SCOPE_APP ? View.VISIBLE : View.GONE);
            }
        };
        body.addView(buildDialogScopeSelector(c, t, scopeHolder, syncMissing), topMarginLp(c, 6));
        body.addView(missingNote, topMarginLp(c, 6));
        syncMissing.run();

        final List<LinearLayout> chipViews = new ArrayList<LinearLayout>();
        final List<String> chipTags = new ArrayList<String>();
        final EditText customInput = new EditText(NaruTheme.themedContext(c));
        final TextView errorTv = new TextView(c);
        errorTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        errorTv.setTextColor(t.danger);
        errorTv.setVisibility(View.GONE);

        final Runnable refreshChips = new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < chipViews.size(); i++) {
                    String tag = chipTags.get(i);
                    boolean active = tag.equals(selectedTag[0]);
                    styleSelectableTagChip(c, t, chipViews.get(i), tag, active);
                }
            }
        };

        TextView builtInHeading = makeSectionHeading(c, t, L.t("기본 태그", "Built-in tags"));
        body.addView(builtInHeading, topMarginLp(c, 14));
        addSelectableTagGrid(c, t, nonIgnoreBuiltInTags(), CHIPS_PER_ROW, body, chipViews, chipTags,
                new TagCallback() {
                    @Override
                    public void onTag(String tag) {
                        selectedTag[0] = tag;
                        errorTv.setVisibility(View.GONE);
                        if (!customInput.getText().toString().isEmpty()) {
                            customInput.setText("");
                        }
                        refreshChips.run();
                    }
                });

        if (customTags != null && !customTags.isEmpty()) {
            TextView customHeading = makeSectionHeading(c, t, L.t("사용 중인 커스텀 태그", "Active custom tags"));
            body.addView(customHeading, topMarginLp(c, 12));
            addSelectableTagGrid(c, t, customTags, 2, body, chipViews, chipTags,
                    new TagCallback() {
                        @Override
                        public void onTag(String tag) {
                            selectedTag[0] = tag;
                            errorTv.setVisibility(View.GONE);
                            if (!customInput.getText().toString().isEmpty()) {
                                customInput.setText("");
                            }
                            refreshChips.run();
                        }
                    });
        }

        TextView inputHeading = makeSectionHeading(c, t, L.t("+ 커스텀 태그 직접 입력", "+ Custom tag"));
        body.addView(inputHeading, topMarginLp(c, 12));

        customInput.setSingleLine(true);
        customInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        customInput.setTextColor(t.text);
        customInput.setHintTextColor(t.textMuted);
        customInput.setHint(L.t("소문자, 숫자, _, - (예: finance, work)", "lowercase, 0-9, _, - (e.g. finance)"));
        customInput.setContentDescription(L.t("새 커스텀 태그 이름 입력", "Enter new custom tag name"));
        customInput.setMinimumHeight(UiKit.dp(c, 48));
        customInput.setBackground(NaruTheme.stroked(c, t.well, t.strokeStrong, 10, 1));
        int ip = UiKit.dp(c, 12);
        customInput.setPadding(ip, UiKit.dp(c, 8), ip, UiKit.dp(c, 8));
        customInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                String txt = s == null ? "" : s.toString().trim();
                if (!txt.isEmpty()) {
                    selectedTag[0] = null;
                    errorTv.setVisibility(View.GONE);
                    refreshChips.run();
                }
            }
        });
        body.addView(customInput, topMarginLp(c, 6));
        body.addView(errorTv, topMarginLp(c, 6));

        String title = L.t(selectedCount + "건 분류",
                selectedCount == 1 ? "Classify 1 item" : "Classify " + selectedCount + " items");
        final AlertDialog dialog = NaruTheme.newAlertDialog(c)
                .setTitle(title)
                .setView(sv)
                .setNegativeButton(L.t("취소", "Cancel"), null)
                .setPositiveButton(L.t("확인", "Confirm"), null)
                .create();
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface di) {
                Button confirmBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                if (confirmBtn != null) {
                    confirmBtn.setMinHeight(UiKit.dp(c, 48));
                    confirmBtn.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            String typed = customInput.getText().toString().trim().toLowerCase(Locale.US);
                            String tagToApply;
                            if (!typed.isEmpty()) {
                                if (!isValidCustomTag(typed)) {
                                    errorTv.setText(L.t(
                                            "영문 소문자, 숫자, '_', '-'만 사용하여 1~32자로 입력하세요.",
                                            "Use 1 to 32 lowercase letters, digits, '_', or '-'."));
                                    errorTv.setVisibility(View.VISIBLE);
                                    return;
                                }
                                tagToApply = typed;
                            } else if (selectedTag[0] != null) {
                                tagToApply = selectedTag[0];
                            } else {
                                errorTv.setText(L.t("태그를 선택하거나 새 이름을 입력하세요.",
                                        "Select a tag or enter a custom tag name."));
                                errorTv.setVisibility(View.VISIBLE);
                                return;
                            }
                            dialog.dismiss();
                            onConfirm.onConfirm(tagToApply, scopeHolder[0]);
                        }
                    });
                }
                Button cancelBtn = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
                if (cancelBtn != null) {
                    cancelBtn.setMinHeight(UiKit.dp(c, 48));
                }
            }
        });
        dialog.show();
    }

    static void showSingleCustomTagDialog(
            final Context c,
            final NaruTheme t,
            final List<String> customTags,
            final TagCallback onPick) {
        ScrollView sv = new ScrollView(c);
        LinearLayout body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        int pad = UiKit.dp(c, 16);
        body.setPadding(pad, UiKit.dp(c, 8), pad, UiKit.dp(c, 8));
        sv.addView(body);

        final AlertDialog[] dialogRef = new AlertDialog[1];

        if (customTags != null && !customTags.isEmpty()) {
            TextView qpHeading = makeSectionHeading(c, t, L.t("빠른 선택 (사용 중인 커스텀 태그)", "Quick picks (active custom tags)"));
            body.addView(qpHeading);
            List<LinearLayout> chipViews = new ArrayList<LinearLayout>();
            List<String> chipTags = new ArrayList<String>();
            addSelectableTagGrid(c, t, customTags, 2, body, chipViews, chipTags,
                    new TagCallback() {
                        @Override
                        public void onTag(String tag) {
                            if (dialogRef[0] != null) {
                                dialogRef[0].dismiss();
                            }
                            onPick.onTag(tag);
                        }
                    });
        }

        TextView newHeading = makeSectionHeading(c, t,
                (customTags != null && !customTags.isEmpty())
                        ? L.t("새 커스텀 태그 입력", "New custom tag")
                        : L.t("태그 이름", "Tag name"));
        LinearLayout.LayoutParams nhLp = topMarginLp(c, (customTags != null && !customTags.isEmpty()) ? 12 : 0);
        body.addView(newHeading, nhLp);

        final EditText input = new EditText(NaruTheme.themedContext(c));
        input.setSingleLine(true);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        input.setTextColor(t.text);
        input.setHintTextColor(t.textMuted);
        input.setHint(L.t("예: finance, family, work", "e.g. finance, family, work"));
        input.setContentDescription(L.t("커스텀 태그 이름 입력", "Enter custom tag name"));
        input.setMinimumHeight(UiKit.dp(c, 48));
        input.setBackground(NaruTheme.stroked(c, t.well, t.strokeStrong, 10, 1));
        int ip = UiKit.dp(c, 12);
        input.setPadding(ip, UiKit.dp(c, 8), ip, UiKit.dp(c, 8));
        body.addView(input, topMarginLp(c, 6));

        final TextView errorTv = new TextView(c);
        errorTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        errorTv.setTextColor(t.danger);
        errorTv.setVisibility(View.GONE);
        body.addView(errorTv, topMarginLp(c, 6));

        final AlertDialog dialog = NaruTheme.newAlertDialog(c)
                .setTitle(L.t("커스텀 태그", "Custom Tag"))
                .setView(sv)
                .setNegativeButton(L.t("취소", "Cancel"), null)
                .setPositiveButton(L.t("적용", "Apply"), null)
                .create();
        dialogRef[0] = dialog;
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface di) {
                Button applyBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                if (applyBtn != null) {
                    applyBtn.setMinHeight(UiKit.dp(c, 48));
                    applyBtn.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            String tag = input.getText().toString().trim().toLowerCase(Locale.US);
                            if (!isValidCustomTag(tag)) {
                                errorTv.setText(L.t(
                                        "영문 소문자, 숫자, '_', '-'만 사용하여 1~32자로 입력하세요.",
                                        "Use 1 to 32 lowercase letters, digits, '_', or '-'."));
                                errorTv.setVisibility(View.VISIBLE);
                                return;
                            }
                            dialog.dismiss();
                            onPick.onTag(tag);
                        }
                    });
                }
                Button cancelBtn = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
                if (cancelBtn != null) {
                    cancelBtn.setMinHeight(UiKit.dp(c, 48));
                }
            }
        });
        dialog.show();
    }

    private static LinearLayout buildDialogScopeSelector(
            final Context c,
            final NaruTheme t,
            final int[] scopeHolder,
            final Runnable onChanged) {
        LinearLayout tray = new LinearLayout(c);
        tray.setOrientation(LinearLayout.HORIZONTAL);
        tray.setBackground(NaruTheme.pill(c, t.well, t.stroke));
        int p = UiKit.dp(c, 4);
        tray.setPadding(p, p, p, p);

        final Button b0 = new Button(c);
        b0.setText(scopeOptionLabel(SCOPE_SENDER));
        final Button b1 = new Button(c);
        b1.setText(scopeOptionLabel(SCOPE_CHANNEL));
        final Button b2 = new Button(c);
        b2.setText(scopeOptionLabel(SCOPE_APP));

        final Runnable sync = new Runnable() {
            @Override
            public void run() {
                styleDialogScopeBtn(c, t, b0, scopeHolder[0] == SCOPE_SENDER);
                styleDialogScopeBtn(c, t, b1, scopeHolder[0] == SCOPE_CHANNEL);
                styleDialogScopeBtn(c, t, b2, scopeHolder[0] == SCOPE_APP);
            }
        };
        b0.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                scopeHolder[0] = SCOPE_SENDER;
                sync.run();
                if (onChanged != null) {
                    onChanged.run();
                }
            }
        });
        b1.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                scopeHolder[0] = SCOPE_CHANNEL;
                sync.run();
                if (onChanged != null) {
                    onChanged.run();
                }
            }
        });
        b2.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                scopeHolder[0] = SCOPE_APP;
                sync.run();
                if (onChanged != null) {
                    onChanged.run();
                }
            }
        });
        sync.run();

        LinearLayout.LayoutParams lp0 = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp0.rightMargin = UiKit.dp(c, 4);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f);
        lp1.rightMargin = UiKit.dp(c, 4);
        tray.addView(b0, lp0);
        tray.addView(b1, lp1);
        tray.addView(b2, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.95f));
        return tray;
    }

    private static void styleDialogScopeBtn(Context c, NaruTheme t, Button b, boolean selected) {
        UiKit.styleScopeSegment(c, b, selected);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        b.setPadding(UiKit.dp(c, 6), UiKit.dp(c, 6), UiKit.dp(c, 6), UiKit.dp(c, 6));
        if (selected) {
            b.setBackground(NaruTheme.pill(c, t.accentSoft, t.accent));
            b.setTextColor(t.accent);
        }
    }

    private static void addSelectableTagGrid(
            Context c,
            NaruTheme t,
            List<String> tags,
            int perRow,
            LinearLayout parent,
            List<LinearLayout> chipViewsOut,
            List<String> chipTagsOut,
            final TagCallback onTap) {
        int gap = UiKit.dp(c, 4);
        for (int start = 0; start < tags.size(); start += perRow) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            int end = Math.min(start + perRow, tags.size());
            for (int i = start; i < end; i++) {
                final String tag = tags.get(i);
                LinearLayout chip = new LinearLayout(c);
                chip.setOrientation(LinearLayout.HORIZONTAL);
                chip.setGravity(Gravity.CENTER);
                chip.setMinimumHeight(UiKit.dp(c, 48));
                chip.setClickable(true);
                chip.setFocusable(true);
                chip.setPadding(UiKit.dp(c, 8), UiKit.dp(c, 6), UiKit.dp(c, 8), UiKit.dp(c, 6));
                chip.setContentDescription(L.t(tag + " 태그 선택", "Select tag " + tag));

                ImageView iv = new ImageView(c);
                iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(UiKit.dp(c, 14), UiKit.dp(c, 14));
                iLp.rightMargin = UiKit.dp(c, 4);
                chip.addView(iv, iLp);

                TextView tv = new TextView(c);
                tv.setText(tag);
                tv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                chip.addView(tv);

                styleSelectableTagChip(c, t, chip, tag, false);
                chip.setOnClickListener(NaruMotion.wrapWithCommitHaptic(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        onTap.onTag(tag);
                    }
                }, true));
                NaruMotion.attachPressFeedback(chip);

                LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                cLp.setMargins(gap, gap, gap, gap);
                row.addView(chip, cLp);
                chipViewsOut.add(chip);
                chipTagsOut.add(tag);
            }
            for (int pad = end - start; pad < perRow; pad++) {
                LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                spLp.setMargins(gap, gap, gap, gap);
                row.addView(new View(c), spLp);
            }
            parent.addView(row, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
    }

    private static void styleSelectableTagChip(
            Context c, NaruTheme t, LinearLayout chip, String tag, boolean active) {
        int bgColor = active ? t.accentSoft : t.elevated;
        int borderColor = active ? t.accent : t.strokeStrong;
        int fgColor = active ? t.accent : t.text;
        chip.setBackground(NaruTheme.stroked(c, bgColor, borderColor, 12, active ? 2 : 1));
        if (chip.getChildCount() >= 2) {
            View iv = chip.getChildAt(0);
            if (iv instanceof ImageView) {
                ((ImageView) iv).setImageDrawable(NaruIcons.icon(c, NaruIcons.forTag(tag), fgColor));
            }
            View tv = chip.getChildAt(1);
            if (tv instanceof TextView) {
                ((TextView) tv).setTextColor(fgColor);
            }
        }
        chip.setSelected(active);
        if (Build.VERSION.SDK_INT >= 30) {
            chip.setStateDescription(active ? L.t("선택됨", "Selected") : L.t("선택 안 됨", "Not selected"));
        }
    }

    private static TextView makeSectionHeading(Context c, NaruTheme t, String text) {
        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(t.textSecondary);
        return tv;
    }

    private static LinearLayout.LayoutParams topMarginLp(Context c, int dpTop) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = UiKit.dp(c, dpTop);
        return lp;
    }

    private static String joinNames(Set<String> names, int limit) {
        StringBuilder sb = new StringBuilder();
        int idx = 0;
        int total = names.size();
        for (String name : names) {
            if (idx >= limit) {
                sb.append(L.t(" 외 " + (total - limit) + "개", " and " + (total - limit) + " more"));
                break;
            }
            if (idx > 0) {
                sb.append(", ");
            }
            sb.append(name);
            idx++;
        }
        return sb.toString();
    }

    private static final class CheckBoxDrawable extends Drawable {
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint checkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float radiusPx;
        private final float strokePx;
        private final boolean checked;

        CheckBoxDrawable(Context c, int fillColor, int borderColor, int checkColor, boolean checked) {
            this.checked = checked;
            this.radiusPx = UiKit.dp(c, 6);
            this.strokePx = Math.max(1f, UiKit.dp(c, 2));

            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(fillColor);

            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(strokePx);
            strokePaint.setColor(borderColor);

            checkPaint.setStyle(Paint.Style.STROKE);
            checkPaint.setStrokeWidth(Math.max(2f, UiKit.dp(c, 2)));
            checkPaint.setStrokeCap(Paint.Cap.ROUND);
            checkPaint.setStrokeJoin(Paint.Join.ROUND);
            checkPaint.setColor(checkColor);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) {
                return;
            }
            float half = strokePx * 0.5f;
            canvas.drawRoundRect(
                    b.left + half, b.top + half, b.right - half, b.bottom - half,
                    radiusPx, radiusPx, fillPaint);
            canvas.drawRoundRect(
                    b.left + half, b.top + half, b.right - half, b.bottom - half,
                    radiusPx, radiusPx, strokePaint);
            if (checked) {
                float w = b.width();
                float h = b.height();
                Path p = new Path();
                p.moveTo(b.left + w * 0.24f, b.top + h * 0.52f);
                p.lineTo(b.left + w * 0.43f, b.top + h * 0.72f);
                p.lineTo(b.left + w * 0.76f, b.top + h * 0.30f);
                canvas.drawPath(p, checkPaint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            fillPaint.setAlpha(alpha);
            strokePaint.setAlpha(alpha);
            checkPaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            fillPaint.setColorFilter(colorFilter);
            strokePaint.setColorFilter(colorFilter);
            checkPaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
