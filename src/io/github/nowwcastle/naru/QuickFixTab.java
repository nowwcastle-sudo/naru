package io.github.nowwcastle.naru;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

final class QuickFixTab {

    private static final int CHIPS_PER_ROW = 3;
    private static final int SEG_UNCLASSIFIED = 0;
    private static final int SEG_RULES = 1;
    private static final int SCOPE_SENDER = 0;
    private static final int SCOPE_CHANNEL = 1;
    private static final int SCOPE_APP = 2;
    private static final long UNDO_TIMEOUT_MS = 5_000L;

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final ExecutorService BG_EXEC = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread th = new Thread(r, "naru-quickfix-db");
            th.setDaemon(true);
            return th;
        }
    });
    private static final AtomicInteger RENDER_GEN = new AtomicInteger(0);
    private static final AtomicInteger UNDO_GEN = new AtomicInteger(0);

    private static int activeSegment = SEG_UNCLASSIFIED;
    private static String activeFilter = "";

    private static List<OutboxStore.UnclassifiedGroupRow> cachedGroups =
            new ArrayList<OutboxStore.UnclassifiedGroupRow>();
    private static List<OutboxStore.TagOverrideRow> cachedRules =
            new ArrayList<OutboxStore.TagOverrideRow>();

    private static PendingUndo pendingUndo;
    private static Runnable pendingUndoHideTask;

    interface Host {
        void applyTagChoice(OutboxStore.UnclassifiedGroupRow group, String overrideKey, String tag, boolean isWildcard);
        void toast(String msg);
    }

    private static final class PendingUndo {
        final int gen;
        final long expiresAtMs;
        final String message;
        final String appliedKey;
        final boolean restoreGroupRow;
        final OutboxStore.UnclassifiedGroupRow groupSnapshot;
        final OutboxStore.TagOverrideRow prevOverride;

        PendingUndo(
                int gen,
                long expiresAtMs,
                String message,
                String appliedKey,
                boolean restoreGroupRow,
                OutboxStore.UnclassifiedGroupRow groupSnapshot,
                OutboxStore.TagOverrideRow prevOverride) {
            this.gen = gen;
            this.expiresAtMs = expiresAtMs;
            this.message = message;
            this.appliedKey = appliedKey;
            this.restoreGroupRow = restoreGroupRow;
            this.groupSnapshot = groupSnapshot;
            this.prevOverride = prevOverride;
        }
    }

    private QuickFixTab() {}

    static void render(
            final Context c,
            final Host host,
            final FrameLayout pinnedHeader,
            final LinearLayout parent) {
        final NaruTheme t = NaruTheme.of(c);
        final Context appCtx = c.getApplicationContext();
        final int gen = RENDER_GEN.incrementAndGet();
        final Map<String, Drawable> iconCache = new HashMap<String, Drawable>();

        final LinearLayout listHost = new LinearLayout(c);
        listHost.setOrientation(LinearLayout.VERTICAL);

        final TextView intro = UiKit.makeSmallLabel(c, introText(activeSegment));
        parent.addView(intro);
        parent.addView(listHost, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        final LinearLayout headerStack = new LinearLayout(c);
        headerStack.setOrientation(LinearLayout.VERTICAL);

        final Button unclSegBtn = new Button(c);
        final Button rulesSegBtn = new Button(c);
        final LinearLayout segTray = buildSegmentToggle(
                c, t, unclSegBtn, rulesSegBtn, cachedGroups.size(), cachedRules.size());
        headerStack.addView(segTray);

        final LinearLayout undoBarSlot = new LinearLayout(c);
        undoBarSlot.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams uSlotLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        uSlotLp.topMargin = UiKit.dp(c, 8);
        headerStack.addView(undoBarSlot, uSlotLp);

        final LinearLayout searchHolder = new LinearLayout(c);
        searchHolder.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams sHoldLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sHoldLp.topMargin = UiKit.dp(c, 8);
        headerStack.addView(searchHolder, sHoldLp);

        final EditText[] searchInputRef = new EditText[1];
        LinearLayout searchBar = makeSearchBar(c, t, searchInputRef, new Runnable() {
            @Override
            public void run() {
                populateActiveSegment(c, t, host, listHost, iconCache, undoBarSlot,
                        unclSegBtn, rulesSegBtn, searchHolder, gen);
            }
        });
        searchHolder.addView(searchBar);

        if (pinnedHeader != null) {
            pinnedHeader.removeAllViews();
            pinnedHeader.setVisibility(View.VISIBLE);
            pinnedHeader.addView(headerStack);
        } else {
            parent.addView(headerStack, 0);
        }

        final View.OnClickListener switchToUncl = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (activeSegment == SEG_UNCLASSIFIED) {
                    return;
                }
                activeSegment = SEG_UNCLASSIFIED;
                updateSegmentLabels(c, unclSegBtn, rulesSegBtn, cachedGroups.size(), cachedRules.size());
                intro.setText(introText(activeSegment));
                updateSearchVisibility(searchHolder);
                populateActiveSegment(c, t, host, listHost, iconCache, undoBarSlot,
                        unclSegBtn, rulesSegBtn, searchHolder, gen);
            }
        };
        final View.OnClickListener switchToRules = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (activeSegment == SEG_RULES) {
                    return;
                }
                activeSegment = SEG_RULES;
                updateSegmentLabels(c, unclSegBtn, rulesSegBtn, cachedGroups.size(), cachedRules.size());
                intro.setText(introText(activeSegment));
                updateSearchVisibility(searchHolder);
                populateActiveSegment(c, t, host, listHost, iconCache, undoBarSlot,
                        unclSegBtn, rulesSegBtn, searchHolder, gen);
            }
        };
        unclSegBtn.setOnClickListener(switchToUncl);
        rulesSegBtn.setOnClickListener(switchToRules);
        NaruMotion.attachPressFeedback(unclSegBtn);
        NaruMotion.attachPressFeedback(rulesSegBtn);

        renderUndoBar(c, t, host, undoBarSlot, listHost, iconCache, unclSegBtn, rulesSegBtn, searchHolder, gen);
        updateSearchVisibility(searchHolder);
        populateActiveSegment(c, t, host, listHost, iconCache, undoBarSlot,
                unclSegBtn, rulesSegBtn, searchHolder, gen);

        BG_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                OutboxStore db = OutboxStore.get(appCtx);
                final List<OutboxStore.UnclassifiedGroupRow> groups = db.listUnclassifiedGroups();
                final List<OutboxStore.TagOverrideRow> rules = db.listTagOverrides();
                MAIN_HANDLER.post(new Runnable() {
                    @Override
                    public void run() {
                        if (RENDER_GEN.get() != gen) {
                            return;
                        }
                        cachedGroups = groups;
                        cachedRules = rules;
                        if (activeSegment == SEG_UNCLASSIFIED && groups.isEmpty() && !activeFilter.isEmpty()) {
                            activeFilter = "";
                            if (searchInputRef[0] != null) {
                                searchInputRef[0].setText("");
                            }
                        }
                        updateSegmentLabels(c, unclSegBtn, rulesSegBtn, groups.size(), rules.size());
                        updateSearchVisibility(searchHolder);
                        renderUndoBar(c, t, host, undoBarSlot, listHost, iconCache,
                                unclSegBtn, rulesSegBtn, searchHolder, gen);
                        populateActiveSegment(c, t, host, listHost, iconCache, undoBarSlot,
                                unclSegBtn, rulesSegBtn, searchHolder, gen);
                    }
                });
            }
        });
    }

    private static void reloadAsync(
            final Context c,
            final NaruTheme t,
            final Host host,
            final LinearLayout listHost,
            final Map<String, Drawable> iconCache,
            final LinearLayout undoBarSlot,
            final Button unclSegBtn,
            final Button rulesSegBtn,
            final LinearLayout searchHolder,
            final int gen) {
        final Context appCtx = c.getApplicationContext();
        BG_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                OutboxStore db = OutboxStore.get(appCtx);
                final List<OutboxStore.UnclassifiedGroupRow> groups = db.listUnclassifiedGroups();
                final List<OutboxStore.TagOverrideRow> rules = db.listTagOverrides();
                MAIN_HANDLER.post(new Runnable() {
                    @Override
                    public void run() {
                        if (RENDER_GEN.get() != gen) {
                            return;
                        }
                        cachedGroups = groups;
                        cachedRules = rules;
                        updateSegmentLabels(c, unclSegBtn, rulesSegBtn, groups.size(), rules.size());
                        updateSearchVisibility(searchHolder);
                        renderUndoBar(c, t, host, undoBarSlot, listHost, iconCache,
                                unclSegBtn, rulesSegBtn, searchHolder, gen);
                        populateActiveSegment(c, t, host, listHost, iconCache, undoBarSlot,
                                unclSegBtn, rulesSegBtn, searchHolder, gen);
                    }
                });
            }
        });
    }

    private static String introText(int segment) {
        if (segment == SEG_RULES) {
            return L.t("적용 중인 태그 규칙 목록입니다. 직접 추가한 규칙은 바로 삭제할 수 있습니다.", "Active tag rules. You can delete local rules directly.");
        }
        return L.t("최근 48시간 미분류 알림 그룹 (최대 50개). 태그를 지정하면 즉시 반영되고 AI 피드백으로 단방향 전달됩니다.", "Unclassified groups from the last 48h (up to 50). Assigning a tag applies immediately and sends feedback to your AI.");
    }

    private static LinearLayout buildSegmentToggle(
            Context c, NaruTheme t, Button unclBtn, Button rulesBtn, int unclCount, int rulesCount) {
        LinearLayout tray = new LinearLayout(c);
        tray.setOrientation(LinearLayout.HORIZONTAL);
        tray.setBackground(NaruTheme.pill(c, t.tray, t.stroke));
        int p = UiKit.dp(c, 4);
        tray.setPadding(p, p, p, p);

        updateSegmentLabels(c, unclBtn, rulesBtn, unclCount, rulesCount);

        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        leftLp.rightMargin = UiKit.dp(c, 6);
        tray.addView(unclBtn, leftLp);
        tray.addView(rulesBtn, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return tray;
    }

    private static void updateSegmentLabels(
            Context c, Button unclBtn, Button rulesBtn, int unclCount, int rulesCount) {
        unclBtn.setText(L.t("미분류 (" + unclCount + ")", "Unclassified (" + unclCount + ")"));
        rulesBtn.setText(L.t("적용 규칙 (" + rulesCount + ")", "Rules (" + rulesCount + ")"));
        UiKit.styleScopeSegment(c, unclBtn, activeSegment == SEG_UNCLASSIFIED);
        UiKit.styleScopeSegment(c, rulesBtn, activeSegment == SEG_RULES);
    }

    private static void updateSearchVisibility(LinearLayout searchHolder) {
        boolean hasData = activeSegment == SEG_UNCLASSIFIED ? !cachedGroups.isEmpty() : !cachedRules.isEmpty();
        searchHolder.setVisibility(hasData ? View.VISIBLE : View.GONE);
    }

    private static LinearLayout makeSearchBar(
            final Context c,
            final NaruTheme t,
            EditText[] inputOut,
            final Runnable onFilterChanged) {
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
        input.setHint(L.t("앱·발신자·태그 검색", "Search app, sender, tag"));
        input.setContentDescription(L.t("앱, 발신자 또는 태그 검색", "Search by app, sender, or tag"));
        input.setMinimumHeight(UiKit.dp(c, 44));
        input.setPadding(0, UiKit.dp(c, 6), 0, UiKit.dp(c, 6));
        input.setText(activeFilter);
        if (!activeFilter.isEmpty()) {
            input.setSelection(activeFilter.length());
        }
        bar.addView(input, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        inputOut[0] = input;

        final FrameLayout clearBtn = new FrameLayout(c);
        clearBtn.setClickable(true);
        clearBtn.setFocusable(true);
        clearBtn.setContentDescription(L.t("검색어 지우기", "Clear search"));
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
                onFilterChanged.run();
            }
        });
        return bar;
    }

    private static void populateActiveSegment(
            Context c,
            NaruTheme t,
            Host host,
            LinearLayout listHost,
            Map<String, Drawable> iconCache,
            LinearLayout undoBarSlot,
            Button unclSegBtn,
            Button rulesSegBtn,
            LinearLayout searchHolder,
            int gen) {
        listHost.removeAllViews();
        String needle = activeFilter == null ? "" : activeFilter.trim().toLowerCase(Locale.US);
        if (activeSegment == SEG_RULES) {
            List<OutboxStore.TagOverrideRow> filtered = new ArrayList<OutboxStore.TagOverrideRow>();
            for (OutboxStore.TagOverrideRow r : cachedRules) {
                if (needle.isEmpty() || matchesRuleQuery(c, r, needle)) {
                    filtered.add(r);
                }
            }
            if (filtered.isEmpty()) {
                renderEmptyState(c, t, listHost, cachedRules.isEmpty(), true);
                return;
            }
            for (OutboxStore.TagOverrideRow r : filtered) {
                renderRuleCard(c, t, host, listHost, undoBarSlot, unclSegBtn, rulesSegBtn,
                        searchHolder, iconCache, r, gen);
            }
            return;
        }

        List<OutboxStore.UnclassifiedGroupRow> filtered = new ArrayList<OutboxStore.UnclassifiedGroupRow>();
        for (OutboxStore.UnclassifiedGroupRow g : cachedGroups) {
            if (needle.isEmpty() || matchesQuery(g, needle)) {
                filtered.add(g);
            }
        }
        if (filtered.isEmpty()) {
            renderEmptyState(c, t, listHost, cachedGroups.isEmpty(), false);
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

    private static boolean matchesRuleQuery(Context c, OutboxStore.TagOverrideRow r, String q) {
        String pkg = extractPackage(r.groupKey);
        String appLabel = pkg.isEmpty() ? "" : UiKit.resolveAppLabel(c, pkg);
        String sourceBadge = OutboxStore.SOURCE_REMOTE.equals(r.source) ? "ai" : L.t("직접", "local");
        return containsLower(r.groupKey, q)
                || containsLower(r.tag, q)
                || containsLower(appLabel, q)
                || containsLower(sourceBadge, q);
    }

    private static boolean containsLower(String src, String needle) {
        return src != null && src.toLowerCase(Locale.US).contains(needle);
    }

    private static String extractPackage(String groupKey) {
        if (groupKey == null) {
            return "";
        }
        int bar = groupKey.indexOf('|');
        return bar >= 0 ? groupKey.substring(0, bar) : groupKey;
    }

    private static String scopeLabelForRuleKey(String groupKey) {
        if (groupKey == null) {
            return L.t("발신자 지정", "Sender");
        }
        if (groupKey.endsWith("|*|*")) {
            return L.t("앱 전체", "Entire app");
        }
        if (groupKey.endsWith("|*")) {
            return L.t("앱·채널 전체", "App + channel");
        }
        return L.t("발신자 지정", "Sender");
    }

    private static void renderEmptyState(
            Context c, NaruTheme t, LinearLayout parent, boolean emptyAll, boolean rulesMode) {
        LinearLayout card = UiKit.makeCard(c, parent);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(UiKit.dp(c, 20), UiKit.dp(c, 28), UiKit.dp(c, 20), UiKit.dp(c, 28));

        FrameLayout iconWrap = new FrameLayout(c);
        iconWrap.setBackground(NaruTheme.stroked(c, t.accentSoft, t.strokeStrong, 14, 1));
        ImageView iv = new ImageView(c);
        iv.setImageDrawable(NaruIcons.icon(
                c, emptyAll ? NaruIcons.CHECK_CIRCLE : NaruIcons.SEARCH, t.accent));
        iv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        iconWrap.addView(iv, new FrameLayout.LayoutParams(
                UiKit.dp(c, 24), UiKit.dp(c, 24), Gravity.CENTER));
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(UiKit.dp(c, 52), UiKit.dp(c, 52));
        iLp.bottomMargin = UiKit.dp(c, 12);
        card.addView(iconWrap, iLp);

        TextView title = new TextView(c);
        if (rulesMode) {
            title.setText(emptyAll ? L.t("저장된 규칙이 없습니다", "No saved rules") : L.t("검색 결과가 없습니다", "No matching results"));
        } else {
            title.setText(emptyAll ? L.t("정리할 알림이 없습니다", "All caught up") : L.t("검색 결과가 없습니다", "No matching results"));
        }
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(t.text);
        title.setGravity(Gravity.CENTER);
        card.addView(title);

        TextView sub = new TextView(c);
        if (rulesMode) {
            sub.setText(emptyAll
                    ? L.t("미분류 탭에서 태그를 지정하거나 AI 규칙을 동기화하면 여기에 표시됩니다.", "Assign tags in Unclassified or sync AI rules to see them here.")
                    : L.t("다른 앱 이름·태그·키워드로 찾아보세요.", "Try another app name, tag, or keyword."));
        } else {
            sub.setText(emptyAll
                    ? L.t("최근 48시간 내 미분류 알림이 없습니다.", "No unclassified notifications in the last 48 hours.")
                    : L.t("다른 앱 이름·발신자·본문 키워드로 찾아보세요.", "Try another app name, sender, or keyword."));
        }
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

    private static void renderRuleCard(
            final Context c,
            final NaruTheme t,
            final Host host,
            final LinearLayout parent,
            final LinearLayout undoBarSlot,
            final Button unclSegBtn,
            final Button rulesSegBtn,
            final LinearLayout searchHolder,
            final Map<String, Drawable> iconCache,
            final OutboxStore.TagOverrideRow row,
            final int gen) {
        final int outerIndex = parent.getChildCount();
        final LinearLayout card = UiKit.makeCard(c, parent);
        final View outerTray = parent.getChildAt(outerIndex);
        final boolean isLocal = OutboxStore.SOURCE_LOCAL.equals(row.source);
        final boolean isIgnore = "ignore".equals(row.tag);

        LinearLayout topRow = new LinearLayout(c);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView srcBadge = t.makeMonoBadge(
                c,
                isLocal ? L.t("직접", "LOCAL") : "AI",
                isLocal ? t.accentSoft : t.well,
                isLocal ? t.accent : t.textSecondary,
                isLocal ? t.strokeStrong : t.stroke);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sbLp.rightMargin = UiKit.dp(c, 6);
        topRow.addView(srcBadge, sbLp);

        LinearLayout tagChip = new LinearLayout(c);
        tagChip.setOrientation(LinearLayout.HORIZONTAL);
        tagChip.setGravity(Gravity.CENTER_VERTICAL);
        tagChip.setBackground(isIgnore
                ? NaruTheme.fill(c, t.dangerSolid, 999)
                : NaruTheme.stroked(c, t.elevated, t.stroke, 999, 1));
        tagChip.setPadding(UiKit.dp(c, 8), UiKit.dp(c, 3), UiKit.dp(c, 8), UiKit.dp(c, 3));
        ImageView tagIv = new ImageView(c);
        tagIv.setImageDrawable(NaruIcons.icon(
                c, NaruIcons.forTag(row.tag), isIgnore ? t.onDangerSolid : t.accent));
        tagIv.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams tiLp = new LinearLayout.LayoutParams(UiKit.dp(c, 12), UiKit.dp(c, 12));
        tiLp.rightMargin = UiKit.dp(c, 4);
        tagChip.addView(tagIv, tiLp);
        TextView tagTv = new TextView(c);
        tagTv.setText(row.tag);
        tagTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tagTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tagTv.setTextColor(isIgnore ? t.onDangerSolid : t.text);
        tagChip.addView(tagTv);
        LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tcLp.rightMargin = UiKit.dp(c, 6);
        topRow.addView(tagChip, tcLp);

        TextView scopeTv = t.makeMonoBadge(
                c, scopeLabelForRuleKey(row.groupKey), t.well, t.textMuted, t.stroke);
        topRow.addView(scopeTv);

        View spacer = new View(c);
        topRow.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView timeTv = new TextView(c);
        timeTv.setTypeface(Typeface.MONOSPACE);
        timeTv.setFontFeatureSettings("tnum");
        timeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        timeTv.setTextColor(t.textMuted);
        timeTv.setText(UiKit.formatShortTime(row.updatedMs));
        topRow.addView(timeTv);
        card.addView(topRow);

        String pkg = extractPackage(row.groupKey);
        if (!pkg.isEmpty()) {
            TextView appTv = new TextView(c);
            appTv.setText(UiKit.resolveAppLabel(c, pkg));
            appTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            appTv.setTypeface(null, Typeface.BOLD);
            appTv.setTextColor(t.text);
            appTv.setSingleLine(true);
            appTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams apLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            apLp.topMargin = UiKit.dp(c, 8);
            card.addView(appTv, apLp);
        }

        LinearLayout keyWell = t.makeWell(c, 10, 8);
        TextView keyTv = new TextView(c);
        keyTv.setText(row.groupKey);
        keyTv.setTypeface(Typeface.MONOSPACE);
        keyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        keyTv.setTextColor(t.textSecondary);
        keyWell.addView(keyTv);
        LinearLayout.LayoutParams kwLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        kwLp.topMargin = UiKit.dp(c, 6);
        card.addView(keyWell, kwLp);

        LinearLayout actionRow = new LinearLayout(c);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        arLp.topMargin = UiKit.dp(c, 8);

        if (isLocal) {
            Button delBtn = UiKit.makeActionButton(
                    c, isIgnore ? L.t("무시 해제", "Unignore") : L.t("규칙 삭제", "Delete"), false, true);
            delBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    disableTree(outerTray);
                    final Context appCtx = c.getApplicationContext();
                    NaruMotion.animateCardDismiss(outerTray, new Runnable() {
                        @Override
                        public void run() {
                            BG_EXEC.execute(new Runnable() {
                                @Override
                                public void run() {
                                    OutboxStore db = OutboxStore.get(appCtx);
                                    final boolean deleted = db.deleteTagOverride(row.groupKey);
                                    final List<OutboxStore.UnclassifiedGroupRow> groups =
                                            db.listUnclassifiedGroups();
                                    final List<OutboxStore.TagOverrideRow> rules =
                                            db.listTagOverrides();
                                    MAIN_HANDLER.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (deleted) {
                                                scheduleUndo(
                                                        L.t("'" + row.tag + "' 규칙 삭제됨", "Deleted rule '" + row.tag + "'"),
                                                        row.groupKey,
                                                        false,
                                                        null,
                                                        row,
                                                        c,
                                                        t,
                                                        host,
                                                        undoBarSlot,
                                                        parent,
                                                        unclSegBtn,
                                                        rulesSegBtn,
                                                        searchHolder,
                                                        iconCache,
                                                        gen);
                                            } else {
                                                host.toast(L.t("삭제할 직접 규칙을 찾을 수 없습니다.", "Could not find local rule to delete."));
                                            }
                                            if (RENDER_GEN.get() != gen) {
                                                return;
                                            }
                                            cachedGroups = groups;
                                            cachedRules = rules;
                                            updateSegmentLabels(c, unclSegBtn, rulesSegBtn,
                                                    groups.size(), rules.size());
                                            updateSearchVisibility(searchHolder);
                                            populateActiveSegment(c, t, host, parent, iconCache,
                                                    undoBarSlot, unclSegBtn, rulesSegBtn, searchHolder, gen);
                                        }
                                    });
                                }
                            });
                        }
                    });
                }
            });
            actionRow.addView(delBtn, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        } else {
            TextView aiHint = new TextView(c);
            aiHint.setText(L.t("Drive AI 규칙 (phone_overrides.json.naru 동기화)", "Cloud AI rule (synced via phone_overrides.json.naru)"));
            aiHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            aiHint.setTextColor(t.textMuted);
            actionRow.addView(aiHint);
        }
        card.addView(actionRow, arLp);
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

        TextView countBadge = t.makeMonoBadge(c, group.count + L.t("건", "x"), t.accentSoft, t.accent, t.strokeStrong);
        pillRow.addView(countBadge);

        if (!group.sender.isEmpty()) {
            TextView senderTv = new TextView(c);
            senderTv.setText(L.t("발신: ", "From: ") + group.sender);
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

        final int[] scopeMode = new int[]{SCOPE_SENDER};
        addScopeSelector(c, t, host, card, group, scopeMode);
        addTagChipsGrid(c, t, host, outerTray, card, group, scopeMode, committed);
    }

    private static void addScopeSelector(
            final Context c,
            final NaruTheme t,
            final Host host,
            LinearLayout card,
            final OutboxStore.UnclassifiedGroupRow group,
            final int[] scopeMode) {
        final boolean hasPkg = group.pkg != null && !EventRules.sanitizeKeyPart(group.pkg).isEmpty();
        LinearLayout tray = new LinearLayout(c);
        tray.setOrientation(LinearLayout.HORIZONTAL);
        tray.setBackground(NaruTheme.pill(c, t.well, t.stroke));
        int p = UiKit.dp(c, 4);
        tray.setPadding(p, p, p, p);

        final Button senderOnlyBtn = new Button(c);
        senderOnlyBtn.setText(L.t("이 발신자만", "This sender"));
        final Button channelAllBtn = new Button(c);
        channelAllBtn.setText(L.t("이 앱·채널 전체", "App + channel"));
        final Button appAllBtn = new Button(c);
        appAllBtn.setText(L.t("이 앱 전체", "Entire app"));

        senderOnlyBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        channelAllBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        appAllBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);

        UiKit.styleScopeSegment(c, senderOnlyBtn, true);
        UiKit.styleScopeSegment(c, channelAllBtn, false);
        UiKit.styleScopeSegment(c, appAllBtn, false);
        if (!hasPkg) {
            appAllBtn.setAlpha(0.45f);
        }

        final Runnable syncSegments = new Runnable() {
            @Override
            public void run() {
                UiKit.styleScopeSegment(c, senderOnlyBtn, scopeMode[0] == SCOPE_SENDER);
                UiKit.styleScopeSegment(c, channelAllBtn, scopeMode[0] == SCOPE_CHANNEL);
                UiKit.styleScopeSegment(c, appAllBtn, scopeMode[0] == SCOPE_APP);
                senderOnlyBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                channelAllBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                appAllBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            }
        };

        senderOnlyBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                scopeMode[0] = SCOPE_SENDER;
                syncSegments.run();
            }
        });
        channelAllBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                scopeMode[0] = SCOPE_CHANNEL;
                syncSegments.run();
            }
        });
        appAllBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!hasPkg) {
                    host.toast(L.t("앱 패키지 정보가 없어 '이 앱 전체'를 선택할 수 없습니다.", "Missing package name for 'Entire app' scope."));
                    return;
                }
                scopeMode[0] = SCOPE_APP;
                syncSegments.run();
            }
        });
        NaruMotion.attachPressFeedback(senderOnlyBtn);
        NaruMotion.attachPressFeedback(channelAllBtn);
        NaruMotion.attachPressFeedback(appAllBtn);

        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp1.rightMargin = UiKit.dp(c, 4);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f);
        lp2.rightMargin = UiKit.dp(c, 4);
        tray.addView(senderOnlyBtn, lp1);
        tray.addView(channelAllBtn, lp2);
        tray.addView(appAllBtn, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.95f));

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
            final int[] scopeMode,
            final boolean[] committed) {
        List<String> upperChips = new ArrayList<String>();
        boolean hasIgnore = false;
        for (String tag : EventRules.DEFAULT_TAGS) {
            if ("ignore".equals(tag)) {
                hasIgnore = true;
            } else {
                upperChips.add(tag);
            }
        }
        int gap = UiKit.dp(c, 4);

        for (int start = 0; start < upperChips.size(); start += CHIPS_PER_ROW) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            int end = Math.min(start + CHIPS_PER_ROW, upperChips.size());

            for (int i = start; i < end; i++) {
                final String tag = upperChips.get(i);
                LinearLayout chip = makeTagChip(c, t, tag, false, false, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        requestTagApply(c, host, cardOuter, group, tag, scopeMode[0], committed);
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                lp.setMargins(gap, gap, gap, gap);
                row.addView(chip, lp);
            }
            for (int pad = end - start; pad < CHIPS_PER_ROW; pad++) {
                LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                spLp.setMargins(gap, gap, gap, gap);
                row.addView(new View(c), spLp);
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
        if (hasIgnore) {
            LinearLayout ignoreChip = makeTagChip(c, t, "ignore", true, false, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    requestTagApply(c, host, cardOuter, group, "ignore", scopeMode[0], committed);
                }
            });
            LinearLayout.LayoutParams igLp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            igLp.setMargins(gap, gap, gap, gap);
            bottomRow.addView(ignoreChip, igLp);
        }

        LinearLayout customChip = makeTagChip(c, t, L.t("+ 커스텀 태그", "+ Custom tag"), false, true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showCustomTagDialog(c, t, host, cardOuter, group, scopeMode[0], committed);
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
        chip.setContentDescription(L.t(label + " 태그 적용", "Apply tag " + label));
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
        if (view == null) {
            return;
        }
        view.setEnabled(false);
        view.setClickable(false);
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                disableTree(vg.getChildAt(i));
            }
        }
    }

    private static void requestTagApply(
            final Context c,
            final Host host,
            final View cardOuter,
            final OutboxStore.UnclassifiedGroupRow group,
            final String tag,
            final int scopeMode,
            final boolean[] committed) {
        if (committed[0]) {
            return;
        }
        if (scopeMode == SCOPE_APP && EventRules.sanitizeKeyPart(group.pkg).isEmpty()) {
            host.toast(L.t("앱 패키지 정보가 없어 '이 앱 전체'를 적용할 수 없습니다.", "Missing package name for 'Entire app' scope."));
            return;
        }
        if ("ignore".equals(tag)) {
            if (EventRules.isProtectedIgnorePackage(group.pkg)) {
                NaruTheme.newAlertDialog(c)
                        .setTitle(L.t("무시 보호 앱", "Protected App"))
                        .setMessage(L.t("문자·전화 등 필수 통신 앱은 실수로 무시되지 않도록 보호됩니다.", "Essential SMS/phone apps are protected from accidental ignore."))
                        .setPositiveButton(L.t("확인", "OK"), null)
                        .show();
                return;
            }
            if (scopeMode != SCOPE_SENDER) {
                String scopeDesc = scopeMode == SCOPE_APP
                        ? L.t("이 앱 전체 (", "Entire app (") + EventRules.pkgWildcardKey(group.pkg) + ")"
                        : L.t("이 앱·채널 전체 (", "App + channel (") + EventRules.channelWildcardKey(group.pkg, group.channelId) + ")";
                NaruTheme.newAlertDialog(c)
                        .setTitle(L.t("광범위 무시 확인", "Confirm Broad Ignore"))
                        .setMessage(L.t(scopeDesc + " 알림을 앞으로 무시합니다. 계속할까요?", "Future notifications for " + scopeDesc + " will be ignored. Continue?"))
                        .setPositiveButton(L.t("무시 적용", "Ignore"), new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                commitWithAnim(c, host, cardOuter, group, tag, scopeMode, committed);
                            }
                        })
                        .setNegativeButton(L.t("취소", "Cancel"), null)
                        .show();
                return;
            }
        }
        commitWithAnim(c, host, cardOuter, group, tag, scopeMode, committed);
    }

    private static void commitWithAnim(
            final Context c,
            final Host host,
            final View cardOuter,
            final OutboxStore.UnclassifiedGroupRow group,
            final String tag,
            final int scopeMode,
            final boolean[] committed) {
        if (committed[0]) {
            return;
        }
        committed[0] = true;
        if (cardOuter != null) {
            disableTree(cardOuter);
        }
        final boolean isWildcard = scopeMode != SCOPE_SENDER;
        final String key = resolveScopeKey(group, scopeMode);
        final String normKey = OutboxStore.normalizeStoredGroupKey(key);
        final Context appCtx = c.getApplicationContext();

        BG_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                OutboxStore.TagOverrideRow prev = findExistingOverride(OutboxStore.get(appCtx), normKey);
                final OutboxStore.TagOverrideRow prevSnapshot = prev;
                MAIN_HANDLER.post(new Runnable() {
                    @Override
                    public void run() {
                        String msg = L.t("'" + tag + "' 태그 적용됨 (" + scopeSummary(scopeMode) + ")", "Applied '" + tag + "' (" + scopeSummary(scopeMode) + ")");
                        scheduleUndo(
                                msg,
                                normKey,
                                true,
                                group,
                                prevSnapshot,
                                null,
                                null,
                                host,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                -1);
                        NaruMotion.animateCardDismiss(cardOuter, new Runnable() {
                            @Override
                            public void run() {
                                host.applyTagChoice(group, key, tag, isWildcard);
                            }
                        });
                    }
                });
            }
        });
    }

    private static OutboxStore.TagOverrideRow findExistingOverride(OutboxStore db, String normKey) {
        List<OutboxStore.TagOverrideRow> rows = db.listTagOverrides();
        OutboxStore.TagOverrideRow remoteMatch = null;
        for (int i = 0; i < rows.size(); i++) {
            OutboxStore.TagOverrideRow r = rows.get(i);
            if (!normKey.equals(r.groupKey)) {
                continue;
            }
            if (OutboxStore.SOURCE_LOCAL.equals(r.source)) {
                return r;
            }
            remoteMatch = r;
        }
        return remoteMatch;
    }

    private static String scopeSummary(int scopeMode) {
        if (scopeMode == SCOPE_APP) {
            return L.t("앱 전체", "Entire app");
        }
        if (scopeMode == SCOPE_CHANNEL) {
            return L.t("채널 전체", "channel");
        }
        return L.t("발신자", "sender");
    }

    private static String resolveScopeKey(OutboxStore.UnclassifiedGroupRow group, int scopeMode) {
        if (scopeMode == SCOPE_APP) {
            return EventRules.pkgWildcardKey(group.pkg);
        }
        if (scopeMode == SCOPE_CHANNEL) {
            return EventRules.channelWildcardKey(group.pkg, group.channelId);
        }
        return group.groupKey;
    }

    private static void scheduleUndo(
            String message,
            String appliedKey,
            boolean restoreGroupRow,
            OutboxStore.UnclassifiedGroupRow groupSnapshot,
            OutboxStore.TagOverrideRow prevOverride,
            final Context c,
            final NaruTheme t,
            final Host host,
            final LinearLayout undoBarSlot,
            final LinearLayout listHost,
            final Button unclSegBtn,
            final Button rulesSegBtn,
            final LinearLayout searchHolder,
            final Map<String, Drawable> iconCache,
            final int gen) {
        final int uGen = UNDO_GEN.incrementAndGet();
        if (pendingUndoHideTask != null) {
            MAIN_HANDLER.removeCallbacks(pendingUndoHideTask);
            pendingUndoHideTask = null;
        }
        pendingUndo = new PendingUndo(
                uGen,
                System.currentTimeMillis() + UNDO_TIMEOUT_MS,
                message,
                appliedKey,
                restoreGroupRow,
                groupSnapshot,
                prevOverride);
        pendingUndoHideTask = new Runnable() {
            @Override
            public void run() {
                if (pendingUndo != null && pendingUndo.gen == uGen) {
                    pendingUndo = null;
                    if (undoBarSlot != null) {
                        undoBarSlot.removeAllViews();
                        undoBarSlot.setVisibility(View.GONE);
                    }
                }
            }
        };
        MAIN_HANDLER.postDelayed(pendingUndoHideTask, UNDO_TIMEOUT_MS);
        if (undoBarSlot != null && c != null && t != null) {
            renderUndoBar(c, t, host, undoBarSlot, listHost, iconCache,
                    unclSegBtn, rulesSegBtn, searchHolder, gen);
        }
    }

    private static void renderUndoBar(
            final Context c,
            final NaruTheme t,
            final Host host,
            final LinearLayout undoBarSlot,
            final LinearLayout listHost,
            final Map<String, Drawable> iconCache,
            final Button unclSegBtn,
            final Button rulesSegBtn,
            final LinearLayout searchHolder,
            final int gen) {
        undoBarSlot.removeAllViews();
        final PendingUndo state = pendingUndo;
        if (state == null || System.currentTimeMillis() >= state.expiresAtMs) {
            pendingUndo = null;
            undoBarSlot.setVisibility(View.GONE);
            return;
        }
        undoBarSlot.setVisibility(View.VISIBLE);

        LinearLayout bar = new LinearLayout(c);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(NaruTheme.stroked(c, t.elevated, t.strokeStrong, 12, 1));
        bar.setPadding(UiKit.dp(c, 12), UiKit.dp(c, 4), UiKit.dp(c, 6), UiKit.dp(c, 4));
        bar.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);

        TextView msgTv = new TextView(c);
        msgTv.setText(state.message);
        msgTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        msgTv.setTextColor(t.text);
        msgTv.setSingleLine(true);
        msgTv.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(msgTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button undoBtn = UiKit.makeCompactPillButton(c, L.t("실행 취소", "Undo"), false);
        undoBtn.setTextColor(t.accent);
        undoBtn.setBackground(NaruTheme.pill(c, t.accentSoft, t.strokeStrong));
        undoBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (pendingUndo == null || pendingUndo.gen != state.gen) {
                    return;
                }
                pendingUndo = null;
                if (pendingUndoHideTask != null) {
                    MAIN_HANDLER.removeCallbacks(pendingUndoHideTask);
                    pendingUndoHideTask = null;
                }
                undoBarSlot.removeAllViews();
                undoBarSlot.setVisibility(View.GONE);

                final Context appCtx = c.getApplicationContext();
                BG_EXEC.execute(new Runnable() {
                    @Override
                    public void run() {
                        OutboxStore db = OutboxStore.get(appCtx);
                        if (state.prevOverride != null) {
                            db.restoreTagOverride(
                                    state.prevOverride.groupKey,
                                    state.prevOverride.tag,
                                    state.prevOverride.source,
                                    state.prevOverride.updatedMs);
                        } else {
                            db.deleteTagOverride(state.appliedKey);
                        }
                        if (state.restoreGroupRow && state.groupSnapshot != null) {
                            OutboxStore.UnclassifiedGroupRow g = state.groupSnapshot;
                            db.upsertUnclassifiedGroup(
                                    g.groupKey,
                                    g.pkg,
                                    g.app,
                                    g.channelId,
                                    g.sender,
                                    g.sampleTitle,
                                    g.sampleBody,
                                    g.lastSeenMs);
                        }
                        MAIN_HANDLER.post(new Runnable() {
                            @Override
                            public void run() {
                                host.toast(L.t("실행 취소되었습니다.", "Undone."));
                                if (unclSegBtn != null && rulesSegBtn != null && searchHolder != null) {
                                    reloadAsync(c, t, host, listHost, iconCache, undoBarSlot,
                                            unclSegBtn, rulesSegBtn, searchHolder, gen);
                                } else if (listHost != null) {
                                    populateActiveSegment(c, t, host, listHost, iconCache, undoBarSlot,
                                            unclSegBtn, rulesSegBtn, searchHolder, gen);
                                }
                            }
                        });
                    }
                });
            }
        });
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bLp.leftMargin = UiKit.dp(c, 8);
        bar.addView(undoBtn, bLp);

        undoBarSlot.addView(bar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private static void showCustomTagDialog(
            final Context c,
            NaruTheme t,
            final Host host,
            final View cardOuter,
            final OutboxStore.UnclassifiedGroupRow group,
            final int scopeMode,
            final boolean[] committed) {
        final EditText input = new EditText(NaruTheme.themedContext(c));
        input.setSingleLine(true);
        input.setTextColor(t.text);
        input.setHintTextColor(t.textMuted);
        input.setHint(L.t("예: finance, family, work", "e.g. finance, family, work"));
        input.setContentDescription(L.t("커스텀 태그 이름 입력", "Enter custom tag name"));
        int pad = UiKit.dp(c, 16);
        input.setPadding(pad, UiKit.dp(c, 12), pad, UiKit.dp(c, 12));
        AlertDialog dialog = NaruTheme.newAlertDialog(c)
                .setTitle(L.t("커스텀 태그 입력", "Custom Tag"))
                .setView(input)
                .setPositiveButton(L.t("적용", "Apply"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String tag = input.getText().toString().trim().toLowerCase(Locale.US);
                        if (tag.isEmpty()) {
                            host.toast(L.t("태그를 입력하세요.", "Enter a tag name."));
                            return;
                        }
                        requestTagApply(c, host, cardOuter, group, tag, scopeMode, committed);
                    }
                })
                .setNegativeButton(L.t("취소", "Cancel"), null)
                .create();
        dialog.show();
    }
}
