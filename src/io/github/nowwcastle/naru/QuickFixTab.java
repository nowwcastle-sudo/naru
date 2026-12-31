package io.github.nowwcastle.naru;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Tab 2 renderer: unclassified notification quick-fix cards with 2-tier scope
 * (exact sender vs app+channel wildcard) and 7-tag chip grid.
 */
final class QuickFixTab {

    private static final int CHIPS_PER_ROW = 3;

    interface Host {
        void applyTagChoice(OutboxStore.UnclassifiedGroupRow group, String overrideKey, String tag, boolean isWildcard);
        void toast(String msg);
    }

    private QuickFixTab() {}

    static void render(final Context c, final Host host, LinearLayout parent) {
        TextView intro = UiKit.makeSmallLabel(
                c,
                "최근 48시간 미분류 알림 그룹 (최대 50개). 태그를 지정하면 즉시 기기 내 규칙으로 반영되고 AI 피드백 이벤트가 단방향 전송됩니다.");
        parent.addView(intro);

        List<OutboxStore.UnclassifiedGroupRow> groups = OutboxStore.get(c).listUnclassifiedGroups();
        if (groups.isEmpty()) {
            LinearLayout card = UiKit.makeCard(c, parent);
            TextView empty = new TextView(c);
            empty.setText("최근 48시간 내 미분류 알림이 없습니다.");
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            empty.setTextColor(UiKit.COLOR_MUTED);
            empty.setPadding(0, UiKit.dp(c, 16), 0, UiKit.dp(c, 16));
            empty.setGravity(Gravity.CENTER);
            card.addView(empty);
            return;
        }

        for (final OutboxStore.UnclassifiedGroupRow group : groups) {
            renderGroupCard(c, host, parent, group);
        }
    }

    private static void renderGroupCard(
            final Context c,
            final Host host,
            LinearLayout parent,
            final OutboxStore.UnclassifiedGroupRow group) {
        LinearLayout card = UiKit.makeCard(c, parent);

        TextView head = new TextView(c);
        head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        head.setTypeface(null, Typeface.BOLD);
        head.setTextColor(UiKit.COLOR_TEXT);
        String appName = group.app.isEmpty() ? group.pkg : group.app;
        head.setText(appName + (group.channelId.isEmpty() ? "" : " · " + group.channelId)
                + " (" + group.count + "건)");
        card.addView(head);

        TextView meta = new TextView(c);
        meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        meta.setTextColor(UiKit.COLOR_MUTED);
        meta.setText("발신: " + (group.sender.isEmpty() ? "(없음)" : group.sender)
                + " · " + UiKit.formatDateTime(group.lastSeenMs));
        card.addView(meta);

        TextView sample = new TextView(c);
        sample.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        sample.setTextColor(UiKit.COLOR_TEXT);
        sample.setMaxLines(3);
        sample.setEllipsize(TextUtils.TruncateAt.END);
        String preview = group.sampleTitle.isEmpty()
                ? group.sampleBody
                : (group.sampleBody.isEmpty() ? group.sampleTitle : group.sampleTitle + " — " + group.sampleBody);
        sample.setText(preview);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = UiKit.dp(c, 6);
        card.addView(sample, sLp);

        final boolean[] wildcardScope = new boolean[]{false};
        addScopeSelector(c, card, wildcardScope);
        addTagChipsGrid(c, host, card, group, wildcardScope);
    }

    private static void addScopeSelector(
            final Context c,
            LinearLayout card,
            final boolean[] wildcardScope) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = UiKit.dp(c, 8);

        final Button senderOnlyBtn = new Button(c);
        senderOnlyBtn.setText("이 발신자만");
        final Button channelAllBtn = new Button(c);
        channelAllBtn.setText("이 앱·채널 전체");

        UiKit.styleScopeButton(c, senderOnlyBtn, true);
        UiKit.styleScopeButton(c, channelAllBtn, false);

        senderOnlyBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                wildcardScope[0] = false;
                UiKit.styleScopeButton(c, senderOnlyBtn, true);
                UiKit.styleScopeButton(c, channelAllBtn, false);
            }
        });
        channelAllBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                wildcardScope[0] = true;
                UiKit.styleScopeButton(c, senderOnlyBtn, false);
                UiKit.styleScopeButton(c, channelAllBtn, true);
            }
        });

        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        leftLp.rightMargin = UiKit.dp(c, 6);
        row.addView(senderOnlyBtn, leftLp);
        row.addView(channelAllBtn, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(row, rLp);
    }

    private static void addTagChipsGrid(
            final Context c,
            final Host host,
            LinearLayout card,
            final OutboxStore.UnclassifiedGroupRow group,
            final boolean[] wildcardScope) {
        List<String> chips = new ArrayList<String>(EventRules.DEFAULT_TAGS);
        int margin = UiKit.dp(c, 3);

        for (int start = 0; start < chips.size(); start += CHIPS_PER_ROW) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            int end = Math.min(start + CHIPS_PER_ROW, chips.size());

            for (int i = start; i < end; i++) {
                final String tag = chips.get(i);
                Button chip = UiKit.makeChipButton(c, tag, "ignore".equals(tag));
                chip.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        boolean wc = wildcardScope[0];
                        host.applyTagChoice(group, resolveScopeKey(group, wc), tag, wc);
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                lp.setMargins(margin, margin, margin, margin);
                row.addView(chip, lp);
            }

            for (int pad = end - start; pad < CHIPS_PER_ROW; pad++) {
                View spacer = new View(c);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 1, 1f);
                lp.setMargins(margin, margin, margin, margin);
                row.addView(spacer, lp);
            }

            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            if (start == 0) {
                rowLp.topMargin = UiKit.dp(c, 6);
            }
            card.addView(row, rowLp);
        }

        Button customBtn = UiKit.makeChipButton(c, "+ 커스텀 태그", false);
        customBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showCustomTagDialog(c, host, group, wildcardScope[0]);
            }
        });
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = UiKit.dp(c, 4);
        card.addView(customBtn, cLp);
    }

    private static String resolveScopeKey(OutboxStore.UnclassifiedGroupRow group, boolean wildcard) {
        if (wildcard) {
            return EventRules.channelWildcardKey(group.pkg, group.channelId);
        }
        return group.groupKey;
    }

    private static void showCustomTagDialog(
            final Context c,
            final Host host,
            final OutboxStore.UnclassifiedGroupRow group,
            final boolean wildcard) {
        final EditText input = new EditText(c);
        input.setSingleLine(true);
        input.setHint("예: finance, family, work");
        final String scopeKey = resolveScopeKey(group, wildcard);
        new AlertDialog.Builder(c)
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
                        host.applyTagChoice(group, scopeKey, tag, wildcard);
                    }
                })
                .setNegativeButton("취소", null)
                .show();
    }
}
