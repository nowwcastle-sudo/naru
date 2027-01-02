package io.github.nowwcastle.naru;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

final class QuickFixTab {

    private static final int CHIPS_PER_ROW = 3;
    private static final int SEG_UNCLASSIFIED = 0;
    private static final int SEG_RULES = 1;
    private static final int SCOPE_SENDER = QuickFixBatchBar.SCOPE_SENDER;
    private static final int SCOPE_CHANNEL = QuickFixBatchBar.SCOPE_CHANNEL;
    private static final int SCOPE_APP = QuickFixBatchBar.SCOPE_APP;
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
    private static String activePkgFilter = "";
    private static String activeRuleTagFilter = "";
    private static boolean selectionMode = false;
    private static int batchScope = SCOPE_SENDER;
    private static boolean batchBusy = false;
    private static final LinkedHashSet<String> selectedKeys = new LinkedHashSet<String>();

    private static List<OutboxStore.UnclassifiedGroupRow> cachedGroups =
            new ArrayList<OutboxStore.UnclassifiedGroupRow>();
    private static List<OutboxStore.TagOverrideRow> cachedRules =
            new ArrayList<OutboxStore.TagOverrideRow>();

    private static PendingUndo pendingUndo;
    private static Runnable pendingUndoHideTask;
    private static Runnable pendingUndoTickTask;

    interface Host {
        void applyTagChoice(OutboxStore.UnclassifiedGroupRow group, String overrideKey, String tag, boolean isWildcard);
        void toast(String msg);
    }

    private static final class PendingUndo {
        final int gen;
        final long expiresAtMs;
        final String message;
        final List<String> appliedKeys;
        final Map<String, OutboxStore.TagOverrideRow> prevOverrides;
        final List<OutboxStore.UnclassifiedGroupRow> groupSnapshots;

        PendingUndo(
                int gen,
                long expiresAtMs,
                String message,
                List<String> appliedKeys,
                Map<String, OutboxStore.TagOverrideRow> prevOverrides,
                List<OutboxStore.UnclassifiedGroupRow> groupSnapshots) {
            this.gen = gen;
            this.expiresAtMs = expiresAtMs;
            this.message = message;
            this.appliedKeys = appliedKeys;
            this.prevOverrides = prevOverrides;
            this.groupSnapshots = groupSnapshots;
        }
    }

    private static final class BatchTarget {
        final String effectiveKey;
        final String normKey;
        final int effectiveScope;
        final boolean isWildcard;
        final OutboxStore.UnclassifiedGroupRow row;

        BatchTarget(
                String effectiveKey,
                String normKey,
                int effectiveScope,
                boolean isWildcard,
                OutboxStore.UnclassifiedGroupRow row) {
            this.effectiveKey = effectiveKey;
            this.normKey = normKey;
            this.effectiveScope = effectiveScope;
            this.isWildcard = isWildcard;
            this.row = row;
        }
    }

    private static final class HeaderBundle {
        final LinearLayout segRow;
        final Button unclSegBtn;
        final Button rulesSegBtn;
        final TextView selectPill;
        final LinearLayout batchHeaderSlot;
        final LinearLayout undoBarSlot;
        final LinearLayout searchHolder;
        final LinearLayout chipBarHolder;
        final EditText[] searchInputRef;
        final TextView intro;
        QuickFixBatchBar.HeaderRefs batchRefs;

        HeaderBundle(
                LinearLayout segRow,
                Button unclSegBtn,
                Button rulesSegBtn,
                TextView selectPill,
                LinearLayout batchHeaderSlot,
                LinearLayout undoBarSlot,
                LinearLayout searchHolder,
                LinearLayout chipBarHolder,
                EditText[] searchInputRef,
                TextView intro) {
            this.segRow = segRow;
            this.unclSegBtn = unclSegBtn;
            this.rulesSegBtn = rulesSegBtn;
            this.selectPill = selectPill;
            this.batchHeaderSlot = batchHeaderSlot;
            this.undoBarSlot = undoBarSlot;
            this.searchHolder = searchHolder;
            this.chipBarHolder = chipBarHolder;
            this.searchInputRef = searchInputRef;
            this.intro = intro;
        }
    }

    private QuickFixTab() {}

    private static boolean isContextAlive(Context c) {
        if (c instanceof Activity) {
            Activity a = (Activity) c;
            return !a.isFinishing() && !a.isDestroyed();
        }
        return true;
    }

    private static long computeUndoTimeoutMs(Context c) {
        long timeout = UNDO_TIMEOUT_MS;
        try {
            AccessibilityManager am = (AccessibilityManager) c.getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am != null) {
                int flags = AccessibilityManager.FLAG_CONTENT_TEXT | AccessibilityManager.FLAG_CONTENT_CONTROLS;
                timeout = Math.max(UNDO_TIMEOUT_MS, am.getRecommendedTimeoutMillis((int) UNDO_TIMEOUT_MS, flags));
            }
        } catch (Throwable ignored) {
            timeout = UNDO_TIMEOUT_MS;
        }
        return timeout;
    }

    private static String normGroupKey(OutboxStore.UnclassifiedGroupRow g) {
        return OutboxStore.normalizeStoredGroupKey(g == null ? "" : g.groupKey);
    }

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

        final LinearLayout chipBarHolder = new LinearLayout(c);
        chipBarHolder.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cbLp.bottomMargin = UiKit.dp(c, 4);
        parent.addView(chipBarHolder, cbLp);

        final TextView intro = UiKit.makeSmallLabel(c, introText(activeSegment, selectionMode));
        parent.addView(intro);
        parent.addView(listHost, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        final LinearLayout headerStack = new LinearLayout(c);
        headerStack.setOrientation(LinearLayout.VERTICAL);

        final LinearLayout segRow = new LinearLayout(c);
        segRow.setOrientation(LinearLayout.HORIZONTAL);
        segRow.setGravity(Gravity.CENTER_VERTICAL);

        final Button unclSegBtn = new Button(c);
        final Button rulesSegBtn = new Button(c);
        final LinearLayout segTray = buildSegmentToggle(
                c, t, unclSegBtn, rulesSegBtn, cachedGroups.size(), cachedRules.size());
        segRow.addView(segTray, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        final LinearLayout batchHeaderSlot = new LinearLayout(c);
        batchHeaderSlot.setOrientation(LinearLayout.VERTICAL);

        final LinearLayout undoBarSlot = new LinearLayout(c);
        undoBarSlot.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams uSlotLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        uSlotLp.topMargin = UiKit.dp(c, 8);

        final LinearLayout searchHolder = new LinearLayout(c);
        searchHolder.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams sHoldLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sHoldLp.topMargin = UiKit.dp(c, 8);

        final EditText[] searchInputRef = new EditText[1];
        final HeaderBundle[] uiRef = new HeaderBundle[1];

        final TextView selectPill = QuickFixBatchBar.buildSelectTogglePill(c, t, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (activeSegment != SEG_UNCLASSIFIED || cachedGroups.isEmpty()) {
                    return;
                }
                selectionMode = true;
                selectedKeys.clear();
                syncHeaderAndList(c, t, host, listHost, iconCache, uiRef[0], gen);
            }
        });
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        spLp.leftMargin = UiKit.dp(c, 8);
        segRow.addView(selectPill, spLp);

        headerStack.addView(segRow);
        headerStack.addView(batchHeaderSlot);
        headerStack.addView(undoBarSlot, uSlotLp);
        headerStack.addView(searchHolder, sHoldLp);

        final HeaderBundle ui = new HeaderBundle(
                segRow, unclSegBtn, rulesSegBtn, selectPill,
                batchHeaderSlot, undoBarSlot, searchHolder, chipBarHolder, searchInputRef, intro);
        uiRef[0] = ui;

        LinearLayout searchBar = makeSearchBar(c, t, searchInputRef, new Runnable() {
            @Override
            public void run() {
                populateActiveSegment(c, t, host, listHost, iconCache, ui, gen);
                if (selectionMode) {
                    syncBatchHeader(c, t, host, listHost, iconCache, ui, gen);
                }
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

        unclSegBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (activeSegment == SEG_UNCLASSIFIED) {
                    return;
                }
                activeSegment = SEG_UNCLASSIFIED;
                selectionMode = false;
                selectedKeys.clear();
                syncHeaderAndList(c, t, host, listHost, iconCache, ui, gen);
            }
        });
        rulesSegBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (activeSegment == SEG_RULES) {
                    return;
                }
                activeSegment = SEG_RULES;
                selectionMode = false;
                selectedKeys.clear();
                syncHeaderAndList(c, t, host, listHost, iconCache, ui, gen);
            }
        });
        NaruMotion.attachPressFeedback(unclSegBtn);
        NaruMotion.attachPressFeedback(rulesSegBtn);

        if (activeSegment != SEG_UNCLASSIFIED || cachedGroups.isEmpty()) {
            selectionMode = false;
            selectedKeys.clear();
        }
        renderUndoBar(c, t, host, ui, listHost, iconCache, gen);
        syncHeaderAndList(c, t, host, listHost, iconCache, ui, gen);

        BG_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                OutboxStore db = OutboxStore.get(appCtx);
                final List<OutboxStore.UnclassifiedGroupRow> groups = db.listUnclassifiedGroups();
                final List<OutboxStore.TagOverrideRow> rules = db.listTagOverrides();
                MAIN_HANDLER.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!isContextAlive(c) || RENDER_GEN.get() != gen) {
                            return;
                        }
                        cachedGroups = groups;
                        cachedRules = rules;
                        if (activeSegment == SEG_UNCLASSIFIED && groups.isEmpty()) {
                            selectionMode = false;
                            selectedKeys.clear();
                            activePkgFilter = "";
                            if (!activeFilter.isEmpty()) {
                                activeFilter = "";
                                if (searchInputRef[0] != null) {
                                    searchInputRef[0].setText("");
                                }
                            }
                        }
                        pruneActiveChips();
                        renderUndoBar(c, t, host, ui, listHost, iconCache, gen);
                        syncHeaderAndList(c, t, host, listHost, iconCache, ui, gen);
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
            final HeaderBundle ui,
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
                        if (!isContextAlive(c) || RENDER_GEN.get() != gen) {
                            return;
                        }
                        cachedGroups = groups;
                        cachedRules = rules;
                        if (activeSegment == SEG_UNCLASSIFIED && groups.isEmpty()) {
                            selectionMode = false;
                            selectedKeys.clear();
                            activePkgFilter = "";
                        }
                        pruneActiveChips();
                        renderUndoBar(c, t, host, ui, listHost, iconCache, gen);
                        syncHeaderAndList(c, t, host, listHost, iconCache, ui, gen);
                    }
                });
            }
        });
    }

    private static void syncHeaderAndList(
            Context c,
            NaruTheme t,
            Host host,
            LinearLayout listHost,
            Map<String, Drawable> iconCache,
            HeaderBundle ui,
            int gen) {
        updateSegmentLabels(c, ui.unclSegBtn, ui.rulesSegBtn, cachedGroups.size(), cachedRules.size());
        ui.intro.setText(introText(activeSegment, selectionMode));
        syncHeaderChrome(c, t, host, listHost, iconCache, ui, gen);
        populateActiveSegment(c, t, host, listHost, iconCache, ui, gen);
        if (selectionMode && ui.batchRefs != null) {
            List<OutboxStore.UnclassifiedGroupRow> filtered = currentFilteredGroups();
            pruneSelectionToFiltered(filtered);
            QuickFixBatchBar.updateHeader(ui.batchRefs, filtered.size(), selectedKeys.size(), batchScope);
        }
    }

    private static void syncHeaderChrome(
            Context c,
            NaruTheme t,
            Host host,
            LinearLayout listHost,
            Map<String, Drawable> iconCache,
            HeaderBundle ui,
            int gen) {
        boolean showSelect = activeSegment == SEG_UNCLASSIFIED && !cachedGroups.isEmpty() && !selectionMode;
        ui.selectPill.setVisibility(showSelect ? View.VISIBLE : View.GONE);
        ui.segRow.setVisibility(selectionMode ? View.GONE : View.VISIBLE);
        boolean hasData = activeSegment == SEG_UNCLASSIFIED ? !cachedGroups.isEmpty() : !cachedRules.isEmpty();
        ui.searchHolder.setVisibility(!selectionMode && hasData ? View.VISIBLE : View.GONE);

        syncChipBar(c, t, host, listHost, iconCache, ui, gen);

        if (selectionMode) {
            ui.batchHeaderSlot.setVisibility(View.VISIBLE);
            syncBatchHeader(c, t, host, listHost, iconCache, ui, gen);
        } else {
            ui.batchHeaderSlot.removeAllViews();
            ui.batchHeaderSlot.setVisibility(View.GONE);
            ui.batchRefs = null;
        }
    }

    private static void pruneActiveChips() {
        if (!activePkgFilter.isEmpty()) {
            boolean found = false;
            for (int i = 0; i < cachedGroups.size(); i++) {
                if (activePkgFilter.equals(QuickFixBatchBar.appFilterKey(cachedGroups.get(i)))) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                activePkgFilter = "";
            }
        }
        if (!activeRuleTagFilter.isEmpty()) {
            boolean found = false;
            for (int i = 0; i < cachedRules.size(); i++) {
                OutboxStore.TagOverrideRow r = cachedRules.get(i);
                if (r != null && activeRuleTagFilter.equals(r.tag == null ? "" : r.tag.trim())) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                activeRuleTagFilter = "";
            }
        }
    }

    private static String activeAppFilterLabel() {
        if (activePkgFilter.isEmpty()) {
            return "";
        }
        if (QuickFixBatchBar.PKG_FILTER_SMS.equals(activePkgFilter)) {
            return L.t("문자 (SMS)", "SMS");
        }
        for (int i = 0; i < cachedGroups.size(); i++) {
            OutboxStore.UnclassifiedGroupRow g = cachedGroups.get(i);
            if (activePkgFilter.equals(QuickFixBatchBar.appFilterKey(g))) {
                return QuickFixBatchBar.displayAppName(g);
            }
        }
        return activePkgFilter;
    }

    private static void syncChipBar(
            final Context c,
            final NaruTheme t,
            final Host host,
            final LinearLayout listHost,
            final Map<String, Drawable> iconCache,
            final HeaderBundle ui,
            final int gen) {
        ui.chipBarHolder.removeAllViews();
        if (selectionMode) {
            ui.chipBarHolder.setVisibility(View.GONE);
            return;
        }
        if (activeSegment == SEG_UNCLASSIFIED) {
            List<QuickFixBatchBar.FilterChipItem> chips = QuickFixBatchBar.buildTopAppChips(cachedGroups, 5);
            if (chips.isEmpty()) {
                ui.chipBarHolder.setVisibility(View.GONE);
                return;
            }
            ui.chipBarHolder.setVisibility(View.VISIBLE);
            ui.chipBarHolder.addView(QuickFixBatchBar.buildFilterChipStrip(
                    c, t, cachedGroups.size(), chips, activePkgFilter,
                    new QuickFixBatchBar.ChipSelectCallback() {
                        @Override
                        public void onSelect(String key) {
                            activePkgFilter = key == null ? "" : key;
                            syncHeaderAndList(c, t, host, listHost, iconCache, ui, gen);
                        }
                    }));
            return;
        }
        List<QuickFixBatchBar.FilterChipItem> tagChips = QuickFixBatchBar.buildRuleTagChips(cachedRules);
        if (tagChips.isEmpty()) {
            ui.chipBarHolder.setVisibility(View.GONE);
            return;
        }
        ui.chipBarHolder.setVisibility(View.VISIBLE);
        ui.chipBarHolder.addView(QuickFixBatchBar.buildFilterChipStrip(
                c, t, cachedRules.size(), tagChips, activeRuleTagFilter,
                new QuickFixBatchBar.ChipSelectCallback() {
                    @Override
                    public void onSelect(String key) {
                        activeRuleTagFilter = key == null ? "" : key;
                        syncHeaderAndList(c, t, host, listHost, iconCache, ui, gen);
                    }
                }));
    }

    private static void syncBatchHeader(
            final Context c,
            final NaruTheme t,
            final Host host,
            final LinearLayout listHost,
            final Map<String, Drawable> iconCache,
            final HeaderBundle ui,
            final int gen) {
        List<OutboxStore.UnclassifiedGroupRow> filtered = currentFilteredGroups();
        pruneSelectionToFiltered(filtered);
        ui.batchHeaderSlot.removeAllViews();
        ui.batchRefs = QuickFixBatchBar.buildHeader(
                c,
                t,
                activeFilter,
                activeAppFilterLabel(),
                filtered.size(),
                selectedKeys.size(),
                batchScope,
                new QuickFixBatchBar.HeaderCallbacks() {
                    @Override
                    public void onSelectAllFiltered() {
                        List<OutboxStore.UnclassifiedGroupRow> cur = currentFilteredGroups();
                        selectedKeys.clear();
                        for (int i = 0; i < cur.size(); i++) {
                            selectedKeys.add(normGroupKey(cur.get(i)));
                        }
                        syncHeaderAndList(c, t, host, listHost, iconCache, ui, gen);
                    }

                    @Override
                    public void onClearSelection() {
                        selectedKeys.clear();
                        syncHeaderAndList(c, t, host, listHost, iconCache, ui, gen);
                    }

                    @Override
                    public void onExitSelection() {
                        selectionMode = false;
                        selectedKeys.clear();
                        syncHeaderAndList(c, t, host, listHost, iconCache, ui, gen);
                    }

                    @Override
                    public void onClearFilter() {
                        activeFilter = "";
                        if (ui.searchInputRef[0] != null) {
                            ui.searchInputRef[0].setText("");
                        } else {
                            syncHeaderAndList(c, t, host, listHost, iconCache, ui, gen);
                        }
                    }

                    @Override
                    public void onClearAppFilter() {
                        activePkgFilter = "";
                        syncHeaderAndList(c, t, host, listHost, iconCache, ui, gen);
                    }

                    @Override
                    public void onOpenScopePicker() {
                        List<OutboxStore.UnclassifiedGroupRow> rows = getSelectedRowsInFiltered();
                        boolean missingPkg = anyMissingPkg(rows);
                        QuickFixBatchBar.showScopeDialog(c, batchScope, missingPkg, new QuickFixBatchBar.ScopeCallback() {
                            @Override
                            public void onScopeSelected(int scopeMode) {
                                batchScope = scopeMode;
                                List<OutboxStore.UnclassifiedGroupRow> cur = currentFilteredGroups();
                                pruneSelectionToFiltered(cur);
                                QuickFixBatchBar.updateHeader(ui.batchRefs, cur.size(), selectedKeys.size(), batchScope);
                            }
                        });
                    }

                    @Override
                    public void onIgnoreSelected() {
                        if (batchBusy) {
                            return;
                        }
                        List<OutboxStore.UnclassifiedGroupRow> rows = getSelectedRowsInFiltered();
                        if (rows.isEmpty()) {
                            host.toast(L.t("선택된 항목이 없습니다.", "No items selected."));
                            return;
                        }
                        QuickFixBatchBar.showIgnoreGuardDialog(c, t, rows, batchScope,
                                new QuickFixBatchBar.IgnoreCallback() {
                                    @Override
                                    public void onConfirm(List<OutboxStore.UnclassifiedGroupRow> targets, int scopeMode) {
                                        batchScope = scopeMode;
                                        commitBatch(c, t, host, listHost, iconCache, ui, gen, targets, "ignore", scopeMode);
                                    }
                                });
                    }

                    @Override
                    public void onClassifySelected() {
                        if (batchBusy) {
                            return;
                        }
                        final List<OutboxStore.UnclassifiedGroupRow> rows = getSelectedRowsInFiltered();
                        if (rows.isEmpty()) {
                            host.toast(L.t("선택된 항목이 없습니다.", "No items selected."));
                            return;
                        }
                        List<String> customTags = QuickFixBatchBar.discoverCustomTags(cachedRules);
                        QuickFixBatchBar.showClassifyDialog(c, t, rows.size(), batchScope, customTags,
                                anyMissingPkg(rows), new QuickFixBatchBar.ClassifyCallback() {
                                    @Override
                                    public void onConfirm(String tag, int scopeMode) {
                                        batchScope = scopeMode;
                                        commitBatch(c, t, host, listHost, iconCache, ui, gen, rows, tag, scopeMode);
                                    }
                                });
                    }
                });
        ui.batchHeaderSlot.addView(ui.batchRefs.root);
    }

    private static List<OutboxStore.UnclassifiedGroupRow> currentFilteredGroups() {
        String needle = activeFilter == null ? "" : activeFilter.trim().toLowerCase(Locale.US);
        List<OutboxStore.UnclassifiedGroupRow> filtered = new ArrayList<OutboxStore.UnclassifiedGroupRow>();
        for (int i = 0; i < cachedGroups.size(); i++) {
            OutboxStore.UnclassifiedGroupRow g = cachedGroups.get(i);
            if (!activePkgFilter.isEmpty()
                    && !activePkgFilter.equals(QuickFixBatchBar.appFilterKey(g))) {
                continue;
            }
            if (needle.isEmpty() || matchesQuery(g, needle)) {
                filtered.add(g);
            }
        }
        return filtered;
    }

    private static void pruneSelectionToFiltered(List<OutboxStore.UnclassifiedGroupRow> filtered) {
        if (selectedKeys.isEmpty()) {
            return;
        }
        Set<String> visible = new HashSet<String>(filtered.size() * 2);
        for (int i = 0; i < filtered.size(); i++) {
            visible.add(normGroupKey(filtered.get(i)));
        }
        selectedKeys.retainAll(visible);
    }

    private static List<OutboxStore.UnclassifiedGroupRow> getSelectedRowsInFiltered() {
        List<OutboxStore.UnclassifiedGroupRow> filtered = currentFilteredGroups();
        pruneSelectionToFiltered(filtered);
        List<OutboxStore.UnclassifiedGroupRow> out = new ArrayList<OutboxStore.UnclassifiedGroupRow>();
        for (int i = 0; i < filtered.size(); i++) {
            OutboxStore.UnclassifiedGroupRow g = filtered.get(i);
            if (selectedKeys.contains(normGroupKey(g))) {
                out.add(g);
            }
        }
        return out;
    }

    private static boolean anyMissingPkg(List<OutboxStore.UnclassifiedGroupRow> rows) {
        for (int i = 0; i < rows.size(); i++) {
            if (!QuickFixBatchBar.hasValidPkg(rows.get(i))) {
                return true;
            }
        }
        return false;
    }

    private static String introText(int segment, boolean selecting) {
        if (selecting) {
            return L.t("카드를 눌러 선택하거나 상단에서 범위를 정해 일괄 분류 또는 무시하세요.",
                    "Tap cards to select, then choose a scope above to classify or ignore together.");
        }
        if (segment == SEG_RULES) {
            return L.t("적용 중인 태그 규칙 목록입니다. 직접 추가한 규칙은 바로 삭제할 수 있습니다.",
                    "Active tag rules. You can delete local rules directly.");
        }
        return L.t("최근 48시간 미분류 알림 그룹(최대 50개). 길게 누르거나 '선택'으로 여러 건을 한 번에 정리할 수 있습니다.",
                "Unclassified groups from the last 48h (up to 50). Long-press or tap Select to triage multiple items at once.");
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
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f);
        leftLp.rightMargin = UiKit.dp(c, 4);
        tray.addView(unclBtn, leftLp);
        tray.addView(rulesBtn, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.85f));
        return tray;
    }

    private static void updateSegmentLabels(
            Context c, Button unclBtn, Button rulesBtn, int unclCount, int rulesCount) {
        unclBtn.setText(L.t("미분류 (" + unclCount + ")", "Unclassified (" + unclCount + ")"));
        rulesBtn.setText(L.t("적용 규칙 (" + rulesCount + ")", "Rules (" + rulesCount + ")"));
        UiKit.styleScopeSegment(c, unclBtn, activeSegment == SEG_UNCLASSIFIED);
        UiKit.styleScopeSegment(c, rulesBtn, activeSegment == SEG_RULES);
        unclBtn.setFontFeatureSettings("tnum");
        rulesBtn.setFontFeatureSettings("tnum");
        unclBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        rulesBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        int ph = UiKit.dp(c, 8);
        int pv = UiKit.dp(c, 6);
        unclBtn.setPadding(ph, pv, ph, pv);
        rulesBtn.setPadding(ph, pv, ph, pv);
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
        input.setHint(L.t("앱, 발신자, 태그 검색", "Search app, sender, tag"));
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
            HeaderBundle ui,
            int gen) {
        listHost.removeAllViews();
        String needle = activeFilter == null ? "" : activeFilter.trim().toLowerCase(Locale.US);
        if (activeSegment == SEG_RULES) {
            List<OutboxStore.TagOverrideRow> filtered = new ArrayList<OutboxStore.TagOverrideRow>();
            for (OutboxStore.TagOverrideRow r : cachedRules) {
                if (!activeRuleTagFilter.isEmpty()
                        && !activeRuleTagFilter.equals(r.tag == null ? "" : r.tag.trim())) {
                    continue;
                }
                if (needle.isEmpty() || matchesRuleQuery(c, r, needle)) {
                    filtered.add(r);
                }
            }
            if (filtered.isEmpty()) {
                renderEmptyState(c, t, host, listHost, iconCache, ui, gen, cachedRules.isEmpty(), true);
                return;
            }
            for (OutboxStore.TagOverrideRow r : filtered) {
                renderRuleCard(c, t, host, listHost, ui, iconCache, r, gen);
            }
            return;
        }

        List<OutboxStore.UnclassifiedGroupRow> filtered = currentFilteredGroups();
        pruneSelectionToFiltered(filtered);
        if (filtered.isEmpty()) {
            renderEmptyState(c, t, host, listHost, iconCache, ui, gen, cachedGroups.isEmpty(), false);
            return;
        }
        int filteredCount = filtered.size();
        for (int i = 0; i < filteredCount; i++) {
            renderGroupCard(c, t, host, listHost, ui, iconCache, filtered.get(i), filteredCount, gen);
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
            final Context c,
            final NaruTheme t,
            final Host host,
            final LinearLayout parent,
            final Map<String, Drawable> iconCache,
            final HeaderBundle ui,
            final int gen,
            boolean emptyAll,
            final boolean rulesMode) {
        LinearLayout card = UiKit.makeCard(c, parent);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(UiKit.dp(c, 20), UiKit.dp(c, 28), UiKit.dp(c, 20), UiKit.dp(c, 28));

        FrameLayout iconWrap = new FrameLayout(c);
        iconWrap.setBackground(NaruTheme.stroked(
                c, t.accentSoft, emptyAll ? t.accent : t.strokeStrong, 14, 1));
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
            title.setText(emptyAll ? L.t("미분류 알림이 없습니다", "All notifications classified") : L.t("검색 결과가 없습니다", "No matching results"));
        }
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, emptyAll && !rulesMode ? 16f : 15.5f);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(t.text);
        title.setGravity(Gravity.CENTER);
        card.addView(title);

        TextView sub = new TextView(c);
        if (rulesMode) {
            sub.setText(emptyAll
                    ? L.t("미분류 탭에서 태그를 지정하거나 AI 규칙을 동기화하면 여기에 표시됩니다.",
                            "Assign tags in Unclassified or sync AI rules to see them here.")
                    : L.t("다른 앱 이름, 태그, 키워드로 찾아보세요.",
                            "Try another app name, tag, or keyword."));
        } else {
            int ruleCount = cachedRules.size();
            sub.setText(emptyAll
                    ? L.t("기본 카테고리 15종 · 맞춤 규칙 " + ruleCount + "개 작동 중",
                            "15 built-in categories · " + ruleCount + " rules active")
                    : L.t("다른 앱 이름, 발신자, 본문 키워드로 찾아보세요.",
                            "Try another app name, sender, or keyword."));
        }
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        sub.setFontFeatureSettings("tnum");
        sub.setTextColor(t.textMuted);
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = UiKit.dp(c, 4);
        card.addView(sub, sLp);

        if (emptyAll && !rulesMode && !cachedRules.isEmpty()) {
            Button viewRulesBtn = UiKit.makeActionButton(
                    c, L.t("적용 규칙 보기", "View Active Rules"), true, false);
            viewRulesBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    activeSegment = SEG_RULES;
                    selectionMode = false;
                    selectedKeys.clear();
                    activePkgFilter = "";
                    activeRuleTagFilter = "";
                    syncHeaderAndList(c, t, host, parent, iconCache, ui, gen);
                }
            });
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            bLp.topMargin = UiKit.dp(c, 14);
            card.addView(viewRulesBtn, bLp);
        } else if (!emptyAll) {
            Button clearBtn = UiKit.makeActionButton(
                    c, L.t("필터 초기화", "Clear filters"), false, false);
            clearBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (rulesMode) {
                        activeRuleTagFilter = "";
                    } else {
                        activePkgFilter = "";
                    }
                    activeFilter = "";
                    if (ui.searchInputRef[0] != null) {
                        ui.searchInputRef[0].setText("");
                    } else {
                        syncHeaderAndList(c, t, host, parent, iconCache, ui, gen);
                    }
                }
            });
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            bLp.topMargin = UiKit.dp(c, 14);
            card.addView(clearBtn, bLp);
        }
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
            final HeaderBundle ui,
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
                                            if (!isContextAlive(c)) {
                                                return;
                                            }
                                            if (deleted) {
                                                Map<String, OutboxStore.TagOverrideRow> prevMap =
                                                        new HashMap<String, OutboxStore.TagOverrideRow>();
                                                prevMap.put(OutboxStore.normalizeStoredGroupKey(row.groupKey), row);
                                                scheduleUndo(
                                                        L.t("'" + row.tag + "' 규칙 삭제됨", "Deleted rule '" + row.tag + "'"),
                                                        Collections.singletonList(
                                                                OutboxStore.normalizeStoredGroupKey(row.groupKey)),
                                                        prevMap,
                                                        Collections.<OutboxStore.UnclassifiedGroupRow>emptyList(),
                                                        c,
                                                        t,
                                                        host,
                                                        ui,
                                                        parent,
                                                        iconCache,
                                                        gen);
                                            } else {
                                                host.toast(L.t("삭제할 직접 규칙을 찾을 수 없습니다.",
                                                        "Could not find local rule to delete."));
                                            }
                                            if (RENDER_GEN.get() != gen) {
                                                return;
                                            }
                                            cachedGroups = groups;
                                            cachedRules = rules;
                                            pruneActiveChips();
                                            syncHeaderAndList(c, t, host, parent, iconCache, ui, gen);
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
            actionRow.setOrientation(LinearLayout.VERTICAL);
            actionRow.setGravity(Gravity.NO_GRAVITY);
            TextView aiHint = new TextView(c);
            aiHint.setText(L.t("클라우드 AI 규칙 (자동 동기화됨)",
                    "Cloud AI rule (auto-synced)"));
            aiHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            aiHint.setTextColor(t.textMuted);
            actionRow.addView(aiHint);

            Button overrideBtn = UiKit.makeActionButton(
                    c, L.t("태그 변경 (내 폰 고정)", "Override on Device"), false, false);
            overrideBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    List<String> customTags = QuickFixBatchBar.discoverCustomTags(cachedRules);
                    QuickFixBatchBar.showRuleOverrideDialog(c, t, row, customTags,
                            new QuickFixBatchBar.TagCallback() {
                                @Override
                                public void onTag(final String chosenTag) {
                                    final Context appCtx = c.getApplicationContext();
                                    final String normKey = OutboxStore.normalizeStoredGroupKey(row.groupKey);
                                    BG_EXEC.execute(new Runnable() {
                                        @Override
                                        public void run() {
                                            OutboxStore db = OutboxStore.get(appCtx);
                                            db.restoreTagOverride(
                                                    row.groupKey,
                                                    chosenTag,
                                                    OutboxStore.SOURCE_LOCAL,
                                                    System.currentTimeMillis());
                                            final List<OutboxStore.UnclassifiedGroupRow> groups =
                                                    db.listUnclassifiedGroups();
                                            final List<OutboxStore.TagOverrideRow> rules =
                                                    db.listTagOverrides();
                                            MAIN_HANDLER.post(new Runnable() {
                                                @Override
                                                public void run() {
                                                    if (!isContextAlive(c)) {
                                                        return;
                                                    }
                                                    Map<String, OutboxStore.TagOverrideRow> prevMap =
                                                            new HashMap<String, OutboxStore.TagOverrideRow>();
                                                    prevMap.put(normKey, row);
                                                    scheduleUndo(
                                                            L.t("'" + chosenTag + "' 규칙 내 폰 고정됨",
                                                                    "Pinned '" + chosenTag + "' on device"),
                                                            Collections.singletonList(normKey),
                                                            prevMap,
                                                            Collections.<OutboxStore.UnclassifiedGroupRow>emptyList(),
                                                            c,
                                                            t,
                                                            host,
                                                            ui,
                                                            parent,
                                                            iconCache,
                                                            gen);
                                                    if (RENDER_GEN.get() != gen) {
                                                        return;
                                                    }
                                                    cachedGroups = groups;
                                                    cachedRules = rules;
                                                    pruneActiveChips();
                                                    syncHeaderAndList(c, t, host, parent, iconCache, ui, gen);
                                                }
                                            });
                                        }
                                    });
                                }
                            });
                }
            });
            LinearLayout.LayoutParams ovLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            ovLp.topMargin = UiKit.dp(c, 8);
            actionRow.addView(overrideBtn, ovLp);
        }
        card.addView(actionRow, arLp);
    }

    private static void renderGroupCard(
            final Context c,
            final NaruTheme t,
            final Host host,
            final LinearLayout parent,
            final HeaderBundle ui,
            final Map<String, Drawable> iconCache,
            final OutboxStore.UnclassifiedGroupRow group,
            final int filteredCount,
            final int gen) {
        final int outerIndex = parent.getChildCount();
        final LinearLayout card = UiKit.makeCard(c, parent);
        final View outerTray = parent.getChildAt(outerIndex);
        final boolean[] committed = new boolean[]{false};
        final String normKey = normGroupKey(group);
        final boolean isSelected = selectionMode && selectedKeys.contains(normKey);

        LinearLayout header = new LinearLayout(c);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        final FrameLayout checkSlot;
        if (selectionMode) {
            checkSlot = QuickFixBatchBar.buildCheckbox(c, t, isSelected);
            LinearLayout.LayoutParams ckLp = new LinearLayout.LayoutParams(
                    UiKit.dp(c, 48), UiKit.dp(c, 48));
            ckLp.rightMargin = UiKit.dp(c, 4);
            header.addView(checkSlot, ckLp);
        } else {
            checkSlot = null;
        }

        FrameLayout iconBox = new FrameLayout(c);
        iconBox.setBackground(NaruTheme.stroked(c, t.accentSoft, t.stroke, 12, 1));
        Drawable appIcon = cachedIcon(c, iconCache, group.pkg);
        String appName = QuickFixBatchBar.displayAppName(group);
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
        int iconSz = selectionMode ? 36 : 40;
        LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(UiKit.dp(c, iconSz), UiKit.dp(c, iconSz));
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

        LinearLayout previewWell = t.makeWell(c, 12, selectionMode ? 6 : 10);
        TextView sample = new TextView(c);
        sample.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        sample.setTextColor(t.text);
        sample.setLineSpacing(0f, 1.3f);
        sample.setMaxLines(selectionMode ? 1 : 3);
        sample.setEllipsize(TextUtils.TruncateAt.END);
        String preview = group.sampleTitle.isEmpty()
                ? group.sampleBody
                : (group.sampleBody.isEmpty() ? group.sampleTitle : group.sampleTitle + " · " + group.sampleBody);
        sample.setText(preview);
        previewWell.addView(sample);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = UiKit.dp(c, selectionMode ? 8 : 10);
        card.addView(previewWell, sLp);

        if (selectionMode) {
            applySelectionCardStyle(c, t, outerTray, card, checkSlot, isSelected, appName);
            View.OnClickListener toggle = new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    boolean nowSelected;
                    if (selectedKeys.contains(normKey)) {
                        selectedKeys.remove(normKey);
                        nowSelected = false;
                    } else {
                        selectedKeys.add(normKey);
                        nowSelected = true;
                    }
                    applySelectionCardStyle(c, t, outerTray, card, checkSlot, nowSelected, appName);
                    QuickFixBatchBar.updateHeader(ui.batchRefs, filteredCount, selectedKeys.size(), batchScope);
                }
            };
            card.setClickable(true);
            card.setFocusable(true);
            card.setOnClickListener(toggle);
            NaruMotion.attachPressFeedback(card);
            return;
        }

        // Long-press on header, preview, or card background enters selection mode with this card checked.
        View.OnLongClickListener enterSelect = new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                selectionMode = true;
                selectedKeys.clear();
                selectedKeys.add(normKey);
                syncHeaderAndList(c, t, host, parent, iconCache, ui, gen);
                return true;
            }
        };
        card.setLongClickable(true);
        card.setOnLongClickListener(enterSelect);
        header.setLongClickable(true);
        header.setOnLongClickListener(enterSelect);
        previewWell.setLongClickable(true);
        previewWell.setOnLongClickListener(enterSelect);

        final int[] scopeMode = new int[]{SCOPE_SENDER};
        addScopeSelector(c, t, host, card, group, scopeMode);
        addTagChipsGrid(c, t, host, outerTray, card, group, scopeMode, committed);
    }

    private static void applySelectionCardStyle(
            Context c,
            NaruTheme t,
            View outerTray,
            LinearLayout card,
            FrameLayout checkSlot,
            boolean selected,
            String appName) {
        if (outerTray != null) {
            outerTray.setBackground(NaruTheme.stroked(
                    c, selected ? t.accentSoft : t.tray, selected ? t.accent : t.stroke, 20, selected ? 2 : 1));
        }
        card.setBackground(NaruTheme.stroked(
                c, selected ? t.accentSoft : t.card, selected ? t.accent : t.stroke, 16, 1));
        QuickFixBatchBar.updateCheckboxHolder(c, t, checkSlot, selected);
        card.setSelected(selected);
        card.setContentDescription(appName + (selected ? L.t(", 선택됨", ", selected") : L.t(", 선택 안 됨", ", not selected")));
        if (Build.VERSION.SDK_INT >= 30) {
            card.setStateDescription(selected ? L.t("선택됨", "Selected") : L.t("선택 안 됨", "Not selected"));
        }
    }

    private static void addScopeSelector(
            final Context c,
            final NaruTheme t,
            final Host host,
            LinearLayout card,
            final OutboxStore.UnclassifiedGroupRow group,
            final int[] scopeMode) {
        final boolean hasPkg = QuickFixBatchBar.hasValidPkg(group);
        LinearLayout tray = new LinearLayout(c);
        tray.setOrientation(LinearLayout.HORIZONTAL);
        tray.setBackground(NaruTheme.pill(c, t.well, t.stroke));
        int p = UiKit.dp(c, 4);
        tray.setPadding(p, p, p, p);

        final Button senderOnlyBtn = new Button(c);
        senderOnlyBtn.setText(QuickFixBatchBar.scopeOptionLabel(SCOPE_SENDER));
        final Button channelAllBtn = new Button(c);
        channelAllBtn.setText(QuickFixBatchBar.scopeOptionLabel(SCOPE_CHANNEL));
        final Button appAllBtn = new Button(c);
        appAllBtn.setText(QuickFixBatchBar.scopeOptionLabel(SCOPE_APP));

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
                    host.toast(L.t("앱 패키지 정보가 없어 '이 앱 전체'를 선택할 수 없습니다.",
                            "Missing package name for 'Entire app' scope."));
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
        List<String> upperChips = QuickFixBatchBar.nonIgnoreBuiltInTags();
        boolean hasIgnore = EventRules.DEFAULT_TAGS.contains("ignore");
        int gap = UiKit.dp(c, 4);
        int totalBuiltIn = upperChips.size();
        // Keep a clean 3-column grid: when 13 non-ignore chips leave 1 slot in the 5th row,
        // place ignore and + Custom right alongside it for a symmetric 5 x 3 layout.
        int fullRowsEnd = (totalBuiltIn / CHIPS_PER_ROW) * CHIPS_PER_ROW;
        int remBuiltIn = totalBuiltIn - fullRowsEnd;
        boolean packOne = (remBuiltIn == 1) && hasIgnore;
        boolean packTwo = (remBuiltIn == 2) && hasIgnore;
        boolean packBottom = packOne || packTwo;

        for (int start = 0; start < (packBottom ? fullRowsEnd : totalBuiltIn); start += CHIPS_PER_ROW) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            int end = Math.min(start + CHIPS_PER_ROW, packBottom ? fullRowsEnd : totalBuiltIn);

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
        if (packBottom) {
            for (int i = fullRowsEnd; i < totalBuiltIn; i++) {
                final String tailTag = upperChips.get(i);
                LinearLayout tailChip = makeTagChip(c, t, tailTag, false, false, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        requestTagApply(c, host, cardOuter, group, tailTag, scopeMode[0], committed);
                    }
                });
                LinearLayout.LayoutParams ltLp = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                ltLp.setMargins(gap, gap, gap, gap);
                bottomRow.addView(tailChip, ltLp);
            }
        }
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

        LinearLayout customChip = makeTagChip(c, t, L.t("+ 커스텀 태그", "+ Custom tag"), false, true,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        List<String> quickPicks = QuickFixBatchBar.discoverCustomTags(cachedRules);
                        QuickFixBatchBar.showSingleCustomTagDialog(c, t, quickPicks,
                                new QuickFixBatchBar.TagCallback() {
                                    @Override
                                    public void onTag(String tag) {
                                        requestTagApply(c, host, cardOuter, group, tag, scopeMode[0], committed);
                                    }
                                });
                    }
                });
        if (packTwo) {
            // Symmetric 5 x 3 built-in grid (14 non-ignore + ignore), then full-width dashed + Custom row.
            card.addView(bottomRow, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            LinearLayout customRow = new LinearLayout(c);
            customRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams cuLp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            cuLp.setMargins(gap, gap, gap, gap);
            customRow.addView(customChip, cuLp);
            card.addView(customRow, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        } else {
            LinearLayout.LayoutParams cuLp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, packOne ? 1f : 2f);
            cuLp.setMargins(gap, gap, gap, gap);
            bottomRow.addView(customChip, cuLp);
            card.addView(bottomRow, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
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
        if (scopeMode == SCOPE_APP && !QuickFixBatchBar.hasValidPkg(group)) {
            host.toast(L.t("앱 패키지 정보가 없어 '이 앱 전체'를 적용할 수 없습니다.",
                    "Missing package name for 'Entire app' scope."));
            return;
        }
        if ("ignore".equals(tag)) {
            if (QuickFixBatchBar.isProtectedIgnoreRow(group)) {
                NaruTheme.newAlertDialog(c)
                        .setTitle(L.t("무시 보호 앱", "Protected App"))
                        .setMessage(L.t("문자, 전화 등 필수 통신 앱은 실수로 무시되지 않도록 보호됩니다.",
                                "Essential SMS and phone apps are protected from accidental ignore."))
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
                        .setMessage(L.t(scopeDesc + " 알림을 앞으로 무시합니다. 계속할까요?",
                                "Future notifications for " + scopeDesc + " will be ignored. Continue?"))
                        .setNegativeButton(L.t("취소", "Cancel"), null)
                        .setPositiveButton(L.t("무시 적용", "Ignore"), new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                commitWithAnim(c, host, cardOuter, group, tag, scopeMode, committed);
                            }
                        })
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
        final String key = QuickFixBatchBar.resolveScopeKey(group, scopeMode);
        final String normKey = OutboxStore.normalizeStoredGroupKey(key);
        final Context appCtx = c.getApplicationContext();

        BG_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                OutboxStore db = OutboxStore.get(appCtx);
                List<OutboxStore.TagOverrideRow> rules = db.listTagOverrides();
                List<OutboxStore.UnclassifiedGroupRow> freshGroups = db.listUnclassifiedGroups();

                final OutboxStore.TagOverrideRow prevSnapshot = findExistingOverride(rules, normKey);
                final Map<String, OutboxStore.TagOverrideRow> prevMap =
                        new LinkedHashMap<String, OutboxStore.TagOverrideRow>();
                if (prevSnapshot != null) {
                    prevMap.put(normKey, prevSnapshot);
                }
                final LinkedHashMap<String, OutboxStore.UnclassifiedGroupRow> snapMap =
                        new LinkedHashMap<String, OutboxStore.UnclassifiedGroupRow>();
                for (int i = 0; i < freshGroups.size(); i++) {
                    OutboxStore.UnclassifiedGroupRow cand = freshGroups.get(i);
                    if (QuickFixBatchBar.matchesScope(cand, group, scopeMode)) {
                        snapMap.put(normGroupKey(cand), cand);
                    }
                }
                snapMap.put(normGroupKey(group), group);
                final List<OutboxStore.UnclassifiedGroupRow> snapshots =
                        new ArrayList<OutboxStore.UnclassifiedGroupRow>(snapMap.values());

                MAIN_HANDLER.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!isContextAlive(c)) {
                            return;
                        }
                        String msg = L.t("'" + tag + "' 태그 적용됨 (" + QuickFixBatchBar.scopeSummary(scopeMode) + ")",
                                "Applied '" + tag + "' (" + QuickFixBatchBar.scopeSummary(scopeMode) + ")");
                        scheduleUndo(
                                msg,
                                Collections.singletonList(normKey),
                                prevMap,
                                snapshots,
                                c,
                                null,
                                host,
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

    private static void commitBatch(
            final Context c,
            final NaruTheme t,
            final Host host,
            final LinearLayout listHost,
            final Map<String, Drawable> iconCache,
            final HeaderBundle ui,
            final int gen,
            final List<OutboxStore.UnclassifiedGroupRow> targets,
            final String tag,
            final int requestedScope) {
        if (batchBusy || targets == null || targets.isEmpty()) {
            return;
        }
        batchBusy = true;
        final Context appCtx = c.getApplicationContext();
        final List<OutboxStore.UnclassifiedGroupRow> targetsCopy =
                new ArrayList<OutboxStore.UnclassifiedGroupRow>(targets);

        BG_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                OutboxStore db = OutboxStore.get(appCtx);
                List<OutboxStore.UnclassifiedGroupRow> freshGroups = db.listUnclassifiedGroups();
                List<OutboxStore.TagOverrideRow> existingRules = db.listTagOverrides();

                // Deduplicate target override keys so SCOPE_APP / SCOPE_CHANNEL write each key ONCE.
                LinkedHashMap<String, BatchTarget> uniqueTargets = new LinkedHashMap<String, BatchTarget>();
                for (int i = 0; i < targetsCopy.size(); i++) {
                    OutboxStore.UnclassifiedGroupRow row = targetsCopy.get(i);
                    int effScope = QuickFixBatchBar.effectiveScopeForRow(row, requestedScope);
                    String effKey = QuickFixBatchBar.resolveScopeKey(row, requestedScope);
                    String normKey = OutboxStore.normalizeStoredGroupKey(effKey);
                    if (!uniqueTargets.containsKey(normKey)) {
                        uniqueTargets.put(normKey, new BatchTarget(
                                effKey, normKey, effScope, effScope != SCOPE_SENDER, row));
                    }
                }

                // Snapshot ALL affected UnclassifiedGroupRows matching the chosen scope BEFORE writing.
                LinkedHashMap<String, OutboxStore.UnclassifiedGroupRow> affectedMap =
                        new LinkedHashMap<String, OutboxStore.UnclassifiedGroupRow>();
                for (int i = 0; i < freshGroups.size(); i++) {
                    OutboxStore.UnclassifiedGroupRow cand = freshGroups.get(i);
                    for (BatchTarget bt : uniqueTargets.values()) {
                        if (QuickFixBatchBar.matchesScope(cand, bt.row, bt.effectiveScope)) {
                            affectedMap.put(normGroupKey(cand), cand);
                            break;
                        }
                    }
                }
                for (int i = 0; i < targetsCopy.size(); i++) {
                    OutboxStore.UnclassifiedGroupRow row = targetsCopy.get(i);
                    String nk = normGroupKey(row);
                    if (!affectedMap.containsKey(nk)) {
                        affectedMap.put(nk, row);
                    }
                }

                // Snapshot existing TagOverrideRows for each deduplicated target key.
                final List<String> appliedKeys = new ArrayList<String>(uniqueTargets.keySet());
                final Map<String, OutboxStore.TagOverrideRow> prevOverrides =
                        new LinkedHashMap<String, OutboxStore.TagOverrideRow>();
                for (int i = 0; i < appliedKeys.size(); i++) {
                    String nk = appliedKeys.get(i);
                    OutboxStore.TagOverrideRow prev = findExistingOverride(existingRules, nk);
                    if (prev != null) {
                        prevOverrides.put(nk, prev);
                    }
                }

                // Apply sequentially on this single background thread, then kick SinkDispatcher ONCE.
                for (BatchTarget bt : uniqueTargets.values()) {
                    db.assignTagOverride(
                            appCtx,
                            bt.effectiveKey,
                            tag,
                            bt.row.pkg,
                            bt.row.app,
                            bt.row.channelId,
                            bt.row.sender,
                            bt.row.sampleTitle,
                            bt.row.sampleBody,
                            bt.isWildcard);
                }
                SinkDispatcher.onEventQueued(appCtx);

                final List<OutboxStore.UnclassifiedGroupRow> snapshots =
                        new ArrayList<OutboxStore.UnclassifiedGroupRow>(affectedMap.values());
                final int affectedCount = Math.max(targetsCopy.size(), affectedMap.size());
                final List<OutboxStore.UnclassifiedGroupRow> afterGroups = db.listUnclassifiedGroups();
                final List<OutboxStore.TagOverrideRow> afterRules = db.listTagOverrides();

                MAIN_HANDLER.post(new Runnable() {
                    @Override
                    public void run() {
                        batchBusy = false;
                        String scopeSum = QuickFixBatchBar.scopeSummary(requestedScope);
                        String msg = "ignore".equals(tag)
                                ? L.t(affectedCount + "건 무시됨 (" + scopeSum + ")",
                                        affectedCount == 1
                                                ? "Ignored 1 item (" + scopeSum + ")"
                                                : "Ignored " + affectedCount + " items (" + scopeSum + ")")
                                : L.t(affectedCount + "건 '" + tag + "' 적용됨 (" + scopeSum + ")",
                                        affectedCount == 1
                                                ? "Applied '" + tag + "' to 1 item (" + scopeSum + ")"
                                                : "Applied '" + tag + "' to " + affectedCount + " items (" + scopeSum + ")");

                        boolean alive = isContextAlive(c) && RENDER_GEN.get() == gen;
                        selectionMode = false;
                        selectedKeys.clear();
                        cachedGroups = afterGroups;
                        cachedRules = afterRules;
                        if (activeSegment == SEG_UNCLASSIFIED && afterGroups.isEmpty()) {
                            activePkgFilter = "";
                            if (!activeFilter.isEmpty()) {
                                activeFilter = "";
                                if (alive && ui.searchInputRef[0] != null) {
                                    ui.searchInputRef[0].setText("");
                                }
                            }
                        }
                        pruneActiveChips();

                        scheduleUndo(
                                msg,
                                appliedKeys,
                                prevOverrides,
                                snapshots,
                                c,
                                t,
                                host,
                                alive ? ui : null,
                                alive ? listHost : null,
                                alive ? iconCache : null,
                                alive ? gen : -1);

                        if (!alive) {
                            return;
                        }
                        syncHeaderAndList(c, t, host, listHost, iconCache, ui, gen);
                    }
                });
            }
        });
    }

    private static OutboxStore.TagOverrideRow findExistingOverride(
            List<OutboxStore.TagOverrideRow> rows, String normKey) {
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

    private static void cancelUndoTimers() {
        if (pendingUndoHideTask != null) {
            MAIN_HANDLER.removeCallbacks(pendingUndoHideTask);
            pendingUndoHideTask = null;
        }
        if (pendingUndoTickTask != null) {
            MAIN_HANDLER.removeCallbacks(pendingUndoTickTask);
            pendingUndoTickTask = null;
        }
    }

    private static void scheduleUndo(
            String message,
            List<String> appliedKeys,
            Map<String, OutboxStore.TagOverrideRow> prevOverrides,
            List<OutboxStore.UnclassifiedGroupRow> groupSnapshots,
            final Context c,
            final NaruTheme t,
            final Host host,
            final HeaderBundle ui,
            final LinearLayout listHost,
            final Map<String, Drawable> iconCache,
            final int gen) {
        final int uGen = UNDO_GEN.incrementAndGet();
        cancelUndoTimers();
        long timeoutMs = computeUndoTimeoutMs(c.getApplicationContext());
        pendingUndo = new PendingUndo(
                uGen,
                System.currentTimeMillis() + timeoutMs,
                message,
                new ArrayList<String>(appliedKeys),
                new LinkedHashMap<String, OutboxStore.TagOverrideRow>(prevOverrides),
                new ArrayList<OutboxStore.UnclassifiedGroupRow>(groupSnapshots));
        pendingUndoHideTask = new Runnable() {
            @Override
            public void run() {
                if (pendingUndo != null && pendingUndo.gen == uGen) {
                    pendingUndo = null;
                    cancelUndoTimers();
                    if (ui != null) {
                        ui.undoBarSlot.removeAllViews();
                        ui.undoBarSlot.setVisibility(View.GONE);
                    }
                }
            }
        };
        MAIN_HANDLER.postDelayed(pendingUndoHideTask, timeoutMs);
        if (ui != null && t != null) {
            renderUndoBar(c, t, host, ui, listHost, iconCache, gen);
        }
    }

    private static String formatRemainingSeconds(long expiresAtMs) {
        long remMs = Math.max(0L, expiresAtMs - System.currentTimeMillis());
        long secs = Math.max(1L, (remMs + 999L) / 1000L);
        return secs + L.t("초", "s");
    }

    private static void renderUndoBar(
            final Context c,
            final NaruTheme t,
            final Host host,
            final HeaderBundle ui,
            final LinearLayout listHost,
            final Map<String, Drawable> iconCache,
            final int gen) {
        if (pendingUndoTickTask != null) {
            MAIN_HANDLER.removeCallbacks(pendingUndoTickTask);
            pendingUndoTickTask = null;
        }
        ui.undoBarSlot.removeAllViews();
        final PendingUndo state = pendingUndo;
        if (state == null || System.currentTimeMillis() >= state.expiresAtMs) {
            pendingUndo = null;
            cancelUndoTimers();
            ui.undoBarSlot.setVisibility(View.GONE);
            return;
        }
        ui.undoBarSlot.setVisibility(View.VISIBLE);

        LinearLayout bar = new LinearLayout(c);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(NaruTheme.stroked(c, t.elevated, t.accent, 12, 1));
        bar.setPadding(UiKit.dp(c, 12), UiKit.dp(c, 4), UiKit.dp(c, 6), UiKit.dp(c, 4));
        bar.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);

        TextView msgTv = new TextView(c);
        msgTv.setText(state.message);
        msgTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        msgTv.setTextColor(t.text);
        msgTv.setSingleLine(true);
        msgTv.setEllipsize(TextUtils.TruncateAt.END);
        bar.addView(msgTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        final TextView timerTv = new TextView(c);
        timerTv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        timerTv.setFontFeatureSettings("tnum");
        timerTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        timerTv.setTextColor(t.textMuted);
        timerTv.setText(formatRemainingSeconds(state.expiresAtMs));
        LinearLayout.LayoutParams tmLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tmLp.leftMargin = UiKit.dp(c, 8);
        bar.addView(timerTv, tmLp);

        Button undoBtn = UiKit.makeCompactPillButton(c, L.t("실행 취소", "Undo"), false);
        undoBtn.setTextColor(t.accent);
        undoBtn.setBackground(NaruTheme.pill(c, t.accentSoft, t.accent));
        undoBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (pendingUndo == null || pendingUndo.gen != state.gen) {
                    return;
                }
                pendingUndo = null;
                cancelUndoTimers();
                ui.undoBarSlot.removeAllViews();
                ui.undoBarSlot.setVisibility(View.GONE);

                final Context appCtx = c.getApplicationContext();
                BG_EXEC.execute(new Runnable() {
                    @Override
                    public void run() {
                        OutboxStore db = OutboxStore.get(appCtx);
                        // Revert overrides first so listUnclassifiedGroups treats restored rows as unclassified.
                        for (int i = 0; i < state.appliedKeys.size(); i++) {
                            String key = state.appliedKeys.get(i);
                            OutboxStore.TagOverrideRow prev = state.prevOverrides.get(key);
                            if (prev != null) {
                                db.restoreTagOverride(prev.groupKey, prev.tag, prev.source, prev.updatedMs);
                            } else {
                                db.deleteTagOverride(key);
                            }
                        }
                        for (int i = 0; i < state.groupSnapshots.size(); i++) {
                            OutboxStore.UnclassifiedGroupRow g = state.groupSnapshots.get(i);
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
                        final List<OutboxStore.UnclassifiedGroupRow> groups = db.listUnclassifiedGroups();
                        final List<OutboxStore.TagOverrideRow> rules = db.listTagOverrides();
                        MAIN_HANDLER.post(new Runnable() {
                            @Override
                            public void run() {
                                if (!isContextAlive(c)) {
                                    return;
                                }
                                host.toast(L.t("실행 취소되었습니다.", "Undone."));
                                if (RENDER_GEN.get() != gen) {
                                    return;
                                }
                                cachedGroups = groups;
                                cachedRules = rules;
                                pruneActiveChips();
                                renderUndoBar(c, t, host, ui, listHost, iconCache, gen);
                                syncHeaderAndList(c, t, host, listHost, iconCache, ui, gen);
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

        ui.undoBarSlot.addView(bar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        pendingUndoTickTask = new Runnable() {
            @Override
            public void run() {
                if (pendingUndo == null || pendingUndo.gen != state.gen || RENDER_GEN.get() != gen) {
                    return;
                }
                long rem = state.expiresAtMs - System.currentTimeMillis();
                if (rem <= 0L) {
                    return;
                }
                timerTv.setText(formatRemainingSeconds(state.expiresAtMs));
                MAIN_HANDLER.postDelayed(this, 1_000L);
            }
        };
        MAIN_HANDLER.postDelayed(pendingUndoTickTask, 1_000L);
    }
}
