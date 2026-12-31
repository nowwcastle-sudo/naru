package io.github.nowwcastle.naru;

import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Tab 2 renderer: tactile Triage Workbench with pinned search bar, per-render cached
 * app icons, recessed notification previews, 2-tier scope selector, double-tap-safe
 * card dismiss animations, and 48dp semantic vector-icon tag chips.
 */
final class QuickFixTab {

    private static final int CHIPS_PER_ROW = 3;
    private static String activeFilter = "";

    interface Host {
        void applyTagChoice(OutboxStore.UnclassifiedGroupRow group, String overrideKey, String tag, boolean isWildcard);
        void toast(String msg);
    }

    private QuickFixTab() {}

    static void clearFilter() {
        activeFilter = "";
    }

    static void render(
            final Context c,
            final Host host,
            final FrameLayout pinnedHeader,
            final LinearLayout parent) {
        final NaruTheme t = NaruTheme.of(c);
        final List<OutboxStore.UnclassifiedGroupRow> allGroups =
                OutboxStore.get(c).listUnclassifiedGroups();
        if (allGroups.isEmpty()) {
            activeFilter = "";
        }
        final Map<String, Drawable> iconCache = new HashMap<String, Drawable>();
        final LinearLayout listHost = new LinearLayout(c);
        listHost.setOrientation(LinearLayout.VERTICAL);

        if (pinnedHeader != null) {
            pinnedHeader.removeAllViews();
            if (!allGroups.isEmpty()) {
                pinnedHeader.setVisibility(View.VISIBLE);
                pinnedHeader.addView(makeSearchBar(c, t, allGroups, iconCache, host, listHost));
            } else {
                pinnedHeader.setVisibility(View.GONE);
            }
        } else if (!allGroups.isEmpty()) {
            parent.addView(makeSearchBar(c, t, allGroups, iconCache, host, listHost));
        }

        TextView intro = UiKit.makeSmallLabel(
                c, "최근 48시간 미분류 알림 그룹 (최대 50개). 태그를 지정하면 즉시 반영되고 AI 피드백으로 단방향 전달됩니다.");
        parent.addView(intro);

        parent.addView(listHost, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        populateCards(c, t, host, listHost, allGroups, iconCache, activeFilter);
    }

    private static LinearLayout makeSearchBar(
            final Context c,
            final NaruTheme t,
            final List<OutboxStore.UnclassifiedGroupRow> allGroups,
            final Map<String, Drawable> iconCache,
            final Host host,
            final LinearLayout listHost) {
        LinearLayout bar = new LinearLayout(c);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setMinimumHeight(UiKit.dp(c, 48));
        bar.setBackground(NaruTheme.pill(c, t.well, t.stroke));
        bar.setPadding(UiKit.dp(c, 14), UiKit.dp(c, 2), UiKit.dp(c, 4), UiKit.dp(c, 2));

        ImageView searchIv = new ImageView(c);
        searchIv.setImageDrawable(NaruIcons.icon(c, NaruIcons.SEARCH, t.textMuted));
        searchIv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(UiKit.dp(c, 18), UiKit.dp(c, 18));
        sLp.rightMargin = UiKit.dp(c, 10);
        bar.addView(searchIv, sLp);

        final EditText input = new EditText(NaruTheme.themedContext(c));
        input.setSingleLine(true);
        input.setBackgroundColor(Color.TRANSPARENT);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        input.setTextColor(t.text);
        input.setHintTextColor(t.textMuted);
        input.setHint("앱·발신자·내용 검색");
        input.setContentDescription("앱, 발신자 또는 내용으로 미분류 알림 검색");
        input.setMinimumHeight(UiKit.dp(c, 44));
        input.setPadding(0, UiKit.dp(c, 6), 0, UiKit.dp(c, 6));
        input.setText(activeFilter);
        if (!activeFilter.isEmpty()) {
            input.setSelection(activeFilter.length());
        }
        bar.addView(input, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        final FrameLayout clearBtn = new FrameLayout(c);
        clearBtn.setClickable(true);
        clearBtn.setFocusable(true);
        clearBtn.setContentDescription("검색어 지우기");
        clearBtn.setVisibility(activeFilter.trim().isEmpty() ? View.GONE : View.VISIBLE);
        ImageView clearIv = new ImageView(c);
        clearIv.setImageDrawable(NaruIcons.icon(c, NaruIcons.CLOSE, t.textMuted));
        clearIv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        clearBtn.addView(clearIv, new FrameLayout.LayoutParams(
                UiKit.dp(c, 16), UiKit.dp(c, 16), Gravity.CENTER));
        clearBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                input.setText("");
            }
        });
        NaruMotion.attachPressFeedback(clearBtn);
        bar.addView(clearBtn, new LinearLayout.LayoutParams(UiKit.dp(c, 48), UiKit.dp(c, 48)));

        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                String q = s == null ? "" : s.toString();
                activeFilter = q;
                clearBtn.setVisibility(q.trim().isEmpty() ? View.GONE : View.VISIBLE);
                populateCards(c, t, host, listHost, allGroups, iconCache, q);
            }
        });

        return bar;
    }

    private static void populateCards(
            Context c,
            NaruTheme t,
            Host host,
            LinearLayout listHost,
            List<OutboxStore.UnclassifiedGroupRow> allGroups,
            Map<String, Drawable> iconCache,
            String query) {
        listHost.removeAllViews();
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.US);
        List<OutboxStore.UnclassifiedGroupRow> filtered = new ArrayList<OutboxStore.UnclassifiedGroupRow>();
        for (OutboxStore.UnclassifiedGroupRow g : allGroups) {
            if (needle.isEmpty() || matchesQuery(g, needle)) {
                filtered.add(g);
            }
        }

        if (filtered.isEmpty()) {
            renderEmptyState(c, t, listHost, allGroups.isEmpty());
            return;
        }
        for (OutboxStore.UnclassifiedGroupRow g : filtered) {
            renderGroupCard(c, t, host, listHost, iconCache, g);
        }
    }

    private static boolean matchesQuery(OutboxStore.UnclassifiedGroupRow g, String q) {
        return containsLower(g.app, q)
                || containsLower(g.pkg, q)
                || containsLower(g.channelId, q)
                || containsLower(g.sender, q)
                || containsLower(g.sampleTitle, q)
                || containsLower(g.sampleBody, q);
    }

    private static boolean containsLower(String src, String needle) {
        return src != null && src.toLowerCase(Locale.US).contains(needle);
    }

    private static void renderEmptyState(
            Context c, NaruTheme t, LinearLayout parent, boolean queueZero) {
        LinearLayout card = UiKit.makeCard(c, parent);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(UiKit.dp(c, 20), UiKit.dp(c, 28), UiKit.dp(c, 20), UiKit.dp(c, 28));

        FrameLayout iconWrap = new FrameLayout(c);
        iconWrap.setBackground(NaruTheme.stroked(c, t.accentSoft, t.strokeStrong, 14, 1));
        ImageView iv = new ImageView(c);
        iv.setImageDrawable(NaruIcons.icon(
                c, queueZero ? NaruIcons.CHECK_CIRCLE : NaruIcons.SEARCH, t.accent));
        iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        iconWrap.addView(iv, new FrameLayout.LayoutParams(
                UiKit.dp(c, 24), UiKit.dp(c, 24), Gravity.CENTER));
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(UiKit.dp(c, 52), UiKit.dp(c, 52));
        iLp.bottomMargin = UiKit.dp(c, 12);
        card.addView(iconWrap, iLp);

        TextView title = new TextView(c);
        title.setText(queueZero ? "정리할 알림이 없습니다" : "검색 결과가 없습니다");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(t.text);
        title.setGravity(Gravity.CENTER);
        card.addView(title);

        TextView sub = new TextView(c);
        sub.setText(queueZero
                ? "최근 48시간 내 미분류 알림이 없습니다."
                : "다른 앱 이름·발신자·본문 키워드로 찾아보세요.");
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        sub.setTextColor(t.textMuted);
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = UiKit.dp(c, 4);
        card.addView(sub, sLp);
    }

    private static Drawable cachedIcon(Context c, Map<String, Drawable> cache, String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return null;
        }
        if (cache.containsKey(pkg)) {
            return cache.get(pkg);
        }
        Drawable d = UiKit.resolveAppIcon(c, pkg);
        cache.put(pkg, d);
        return d;
    }

    private static void renderGroupCard(
            final Context c,
            final NaruTheme t,
            final Host host,
            final LinearLayout parent,
            Map<String, Drawable> iconCache,
            final OutboxStore.UnclassifiedGroupRow group) {
        final int outerIndex = parent.getChildCount();
        final LinearLayout card = UiKit.makeCard(c, parent);
        final View outerTray = parent.getChildAt(outerIndex);
        final boolean[] committed = new boolean[]{false};

        LinearLayout header = new LinearLayout(c);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        FrameLayout iconBox = new FrameLayout(c);
        iconBox.setBackground(NaruTheme.stroked(c, t.accentSoft, t.stroke, 12, 1));
        Drawable appIcon = cachedIcon(c, iconCache, group.pkg);
        String appName = group.app.isEmpty() ? group.pkg : group.app;
        if (appIcon != null) {
            ImageView iv = new ImageView(c);
            iv.setImageDrawable(appIcon);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            int pad = UiKit.dp(c, 6);
            iv.setPadding(pad, pad, pad, pad);
            iconBox.addView(iv, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        } else {
            TextView mono = new TextView(c);
            String initial = appName.isEmpty() ? "?" : appName.substring(0, 1).toUpperCase(Locale.US);
            mono.setText(initial);
            mono.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            mono.setTypeface(null, Typeface.BOLD);
            mono.setTextColor(t.accent);
            iconBox.addView(mono, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        }
        LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(UiKit.dp(c, 40), UiKit.dp(c, 40));
        icLp.rightMargin = UiKit.dp(c, 10);
        header.addView(iconBox, icLp);

        LinearLayout metaCol = new LinearLayout(c);
        metaCol.setOrientation(LinearLayout.VERTICAL);

        LinearLayout topLine = new LinearLayout(c);
        topLine.setOrientation(LinearLayout.HORIZONTAL);
        topLine.setGravity(Gravity.CENTER_VERTICAL);

        TextView head = new TextView(c);
        head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        head.setTypeface(null, Typeface.BOLD);
        head.setLetterSpacing(-0.01f);
        head.setTextColor(t.text);
        head.setSingleLine(true);
        head.setEllipsize(TextUtils.TruncateAt.END);
        head.setText(appName);
        topLine.addView(head, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView timeTv = new TextView(c);
        timeTv.setTypeface(Typeface.MONOSPACE);
        timeTv.setFontFeatureSettings("tnum");
        timeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        timeTv.setTextColor(t.textMuted);
        timeTv.setText(UiKit.formatShortTime(group.lastSeenMs));
        LinearLayout.LayoutParams tiLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tiLp.leftMargin = UiKit.dp(c, 8);
        topLine.addView(timeTv, tiLp);
        metaCol.addView(topLine);

        LinearLayout pillRow = new LinearLayout(c);
        pillRow.setOrientation(LinearLayout.HORIZONTAL);
        pillRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        prLp.topMargin = UiKit.dp(c, 4);

        if (!group.channelId.isEmpty()) {
            TextView chBadge = t.makeMonoBadge(c, group.channelId, t.well, t.textSecondary, t.stroke);
            chBadge.setSingleLine(true);
            chBadge.setEllipsize(TextUtils.TruncateAt.END);
            chBadge.setMaxWidth(UiKit.dp(c, 120));
            LinearLayout.LayoutParams chLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            chLp.rightMargin = UiKit.dp(c, 6);
            pillRow.addView(chBadge, chLp);
        }

        TextView countBadge = t.makeMonoBadge(c, group.count + "건", t.accentSoft, t.accent, t.strokeStrong);
        pillRow.addView(countBadge);

        if (!group.sender.isEmpty()) {
            TextView senderTv = new TextView(c);
            senderTv.setText("발신: " + group.sender);
            senderTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            senderTv.setTextColor(t.textMuted);
            senderTv.setSingleLine(true);
            senderTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams snLp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            snLp.leftMargin = UiKit.dp(c, 8);
            pillRow.addView(senderTv, snLp);
        }
        metaCol.addView(pillRow, prLp);
        header.addView(metaCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(header);

        LinearLayout previewWell = t.makeWell(c, 12, 10);
        TextView sample = new TextView(c);
        sample.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        sample.setTextColor(t.text);
        sample.setLineSpacing(0f, 1.3f);
        sample.setMaxLines(3);
        sample.setEllipsize(TextUtils.TruncateAt.END);
        String preview = group.sampleTitle.isEmpty()
                ? group.sampleBody
                : (group.sampleBody.isEmpty() ? group.sampleTitle : group.sampleTitle + " — " + group.sampleBody);
        sample.setText(preview);
        previewWell.addView(sample);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = UiKit.dp(c, 10);
        card.addView(previewWell, sLp);

        final boolean[] wildcardScope = new boolean[]{false};
        addScopeSelector(c, t, card, wildcardScope);
        addTagChipsGrid(c, t, host, outerTray, card, group, wildcardScope, committed);
    }

    private static void addScopeSelector(
            final Context c,
            final NaruTheme t,
            LinearLayout card,
            final boolean[] wildcardScope) {
        LinearLayout tray = new LinearLayout(c);
        tray.setOrientation(LinearLayout.HORIZONTAL);
        tray.setBackground(NaruTheme.pill(c, t.well, t.stroke));
        int p = UiKit.dp(c, 4);
        tray.setPadding(p, p, p, p);

        final Button senderOnlyBtn = new Button(c);
        senderOnlyBtn.setText("이 발신자만");
        final Button channelAllBtn = new Button(c);
        channelAllBtn.setText("이 앱·채널 전체");

        UiKit.styleScopeSegment(c, senderOnlyBtn, true);
        UiKit.styleScopeSegment(c, channelAllBtn, false);

        senderOnlyBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                wildcardScope[0] = false;
                UiKit.styleScopeSegment(c, senderOnlyBtn, true);
                UiKit.styleScopeSegment(c, channelAllBtn, false);
            }
        });
        channelAllBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                wildcardScope[0] = true;
                UiKit.styleScopeSegment(c, senderOnlyBtn, false);
                UiKit.styleScopeSegment(c, channelAllBtn, true);
            }
        });
        NaruMotion.attachPressFeedback(senderOnlyBtn);
        NaruMotion.attachPressFeedback(channelAllBtn);

        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        leftLp.rightMargin = UiKit.dp(c, 8);
        tray.addView(senderOnlyBtn, leftLp);
        tray.addView(channelAllBtn, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = UiKit.dp(c, 10);
        card.addView(tray, rLp);
    }

    private static void addTagChipsGrid(
            final Context c,
            final NaruTheme t,
            final Host host,
            final View cardOuter,
            LinearLayout card,
            final OutboxStore.UnclassifiedGroupRow group,
            final boolean[] wildcardScope,
            final boolean[] committed) {
        List<String> chips = new ArrayList<String>(EventRules.DEFAULT_TAGS);
        int gap = UiKit.dp(c, 4);

        int gridCount = Math.min(6, chips.size());
        for (int start = 0; start < gridCount; start += CHIPS_PER_ROW) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            int end = Math.min(start + CHIPS_PER_ROW, gridCount);

            for (int i = start; i < end; i++) {
                final String tag = chips.get(i);
                LinearLayout chip = makeTagChip(c, t, tag, "ignore".equals(tag), false, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        commitWithAnim(host, cardOuter, group, tag, wildcardScope[0], committed);
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                lp.setMargins(gap, gap, gap, gap);
                row.addView(chip, lp);
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            if (start == 0) {
                rowLp.topMargin = UiKit.dp(c, 8);
            }
            card.addView(row, rowLp);
        }

        LinearLayout bottomRow = new LinearLayout(c);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        if (chips.contains("ignore")) {
            LinearLayout ignoreChip = makeTagChip(c, t, "ignore", true, false, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    commitWithAnim(host, cardOuter, group, "ignore", wildcardScope[0], committed);
                }
            });
            LinearLayout.LayoutParams igLp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            igLp.setMargins(gap, gap, gap, gap);
            bottomRow.addView(ignoreChip, igLp);
        }

        LinearLayout customChip = makeTagChip(c, t, "+ 커스텀 태그", false, true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showCustomTagDialog(c, t, host, cardOuter, group, wildcardScope[0], committed);
            }
        });
        LinearLayout.LayoutParams cuLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 2f);
        cuLp.setMargins(gap, gap, gap, gap);
        bottomRow.addView(customChip, cuLp);
        card.addView(bottomRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private static LinearLayout makeTagChip(
            Context c,
            NaruTheme t,
            String label,
            boolean danger,
            boolean dashed,
            View.OnClickListener onClick) {
        LinearLayout chip = new LinearLayout(c);
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(Gravity.CENTER);
        chip.setMinimumHeight(UiKit.dp(c, 48));
        chip.setClickable(true);
        chip.setFocusable(true);
        chip.setContentDescription(label + " 태그 적용");
        chip.setPadding(UiKit.dp(c, 6), UiKit.dp(c, 6), UiKit.dp(c, 6), UiKit.dp(c, 6));

        int iconColor;
        int textColor;
        if (danger) {
            chip.setBackground(NaruTheme.fill(c, t.dangerSolid, 12));
            iconColor = t.onDangerSolid;
            textColor = t.onDangerSolid;
        } else if (dashed) {
            chip.setBackground(NaruTheme.dashed(c, t.well, t.strokeStrong, 12));
            iconColor = t.textSecondary;
            textColor = t.textSecondary;
        } else {
            chip.setBackground(NaruTheme.stroked(c, t.elevated, t.stroke, 12, 1));
            iconColor = ("otp".equals(label) || "payment".equals(label) || "delivery".equals(label))
                    ? t.accent
                    : t.textSecondary;
            textColor = t.text;
        }

        if (!dashed) {
            ImageView iv = new ImageView(c);
            iv.setImageDrawable(NaruIcons.icon(c, NaruIcons.forTag(label), iconColor));
            iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(UiKit.dp(c, 14), UiKit.dp(c, 14));
            iLp.rightMargin = UiKit.dp(c, 4);
            chip.addView(iv, iLp);
        }

        TextView tv = new TextView(c);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTypeface(dashed ? Typeface.DEFAULT : Typeface.MONOSPACE, Typeface.BOLD);
        tv.setTextColor(textColor);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        chip.addView(tv);

        chip.setOnClickListener(NaruMotion.wrapWithCommitHaptic(onClick, !dashed));
        NaruMotion.attachPressFeedback(chip);
        return chip;
    }

    private static void disableTree(View view) {
        view.setEnabled(false);
        view.setClickable(false);
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                disableTree(vg.getChildAt(i));
            }
        }
    }

    private static void commitWithAnim(
            final Host host,
            View cardOuter,
            final OutboxStore.UnclassifiedGroupRow group,
            final String tag,
            final boolean wc,
            final boolean[] committed) {
        if (committed[0]) {
            return;
        }
        committed[0] = true;
        if (cardOuter != null) {
            disableTree(cardOuter);
        }
        final String key = resolveScopeKey(group, wc);
        NaruMotion.animateCardDismiss(cardOuter, new Runnable() {
            @Override
            public void run() {
                host.applyTagChoice(group, key, tag, wc);
            }
        });
    }

    private static String resolveScopeKey(OutboxStore.UnclassifiedGroupRow group, boolean wildcard) {
        if (wildcard) {
            return EventRules.channelWildcardKey(group.pkg, group.channelId);
        }
        return group.groupKey;
    }

    private static void showCustomTagDialog(
            final Context c,
            NaruTheme t,
            final Host host,
            final View cardOuter,
            final OutboxStore.UnclassifiedGroupRow group,
            final boolean wildcard,
            final boolean[] committed) {
        final EditText input = new EditText(NaruTheme.themedContext(c));
        input.setSingleLine(true);
        input.setTextColor(t.text);
        input.setHintTextColor(t.textMuted);
        input.setHint("예: finance, family, work");
        input.setContentDescription("커스텀 태그 이름 입력");
        int pad = UiKit.dp(c, 16);
        input.setPadding(pad, UiKit.dp(c, 12), pad, UiKit.dp(c, 12));
        NaruTheme.newAlertDialog(c)
                .setTitle("커스텀 태그 입력")
                .setView(input)
                .setPositiveButton("적용", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String tag = input.getText().toString().trim().toLowerCase(Locale.US);
                        if (tag.isEmpty()) {
                            host.toast("태그를 입력하세요.");
                            return;
                        }
                        commitWithAnim(host, cardOuter, group, tag, wildcard, committed);
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }
}
