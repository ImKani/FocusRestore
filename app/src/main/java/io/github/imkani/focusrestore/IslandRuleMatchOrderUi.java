/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore — https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import android.graphics.Rect;
import android.text.TextUtils;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import io.github.imkani.focusrestore.IslandRuleManagerUi.Row;
import io.github.imkani.focusrestore.IslandRuleOrderDraft.Move;
import io.github.imkani.focusrestore.IslandRuleOrderDraft.Plan;
import io.github.imkani.focusrestore.IslandRuleRepository.Entry;

import static io.github.imkani.focusrestore.IslandRuleEditorUi.setActionEnabled;

/** 同类启用规则的顺序编辑。独立于列表的显示排序和批量启停选择。 */
final class IslandRuleMatchOrderUi {
    private final SettingsActivity activity;
    private final IslandRuleEditorUi ui;
    private final IslandRuleEditorUi.Page page;
    private final Map<String, Row> source = new HashMap<>();
    private final Set<String> checked = new HashSet<>();
    private final IslandRuleOrderDraft draft;
    private final LinearLayout rows;
    private final TextView hint;
    private final Button undo, restore, save, top, up, down, bottom, clear;

    static List<List<Row>> groups(List<Row> all, List<Row> visible) {
        List<List<Row>> groups = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Row row : visible) {
            if (!row.entry.enabled || row.notificationType == null || seen.contains(row.entry.id)) continue;
            List<Row> group = IslandRuleManagerUi.competitors(all, null, row.packageName, row.notificationType);
            for (Row peer : group) seen.add(peer.entry.id);
            if (group.size() >= 2) groups.add(group);
        }
        return groups;
    }

    static String description(Row row) {
        IslandNotificationType type = row.notificationType;
        List<String> parts = new ArrayList<>();
        if (type.protocol != null) parts.add("协议 " + type.protocol);
        if (type.business != null) parts.add("业务 " + type.business);
        if (type.scene != null) parts.add("场景 " + type.scene);
        return row.packageName + (parts.isEmpty() ? "" : "\n" + String.join(" · ", parts))
                + "\n类型字段 · " + String.join(" · ", type.paths);
    }

    IslandRuleMatchOrderUi(SettingsActivity activity, IslandRuleEditorUi ui, IslandRuleEditorUi.Page page,
            List<Row> group, Runnable back, Consumer<Plan> commit) {
        this.activity = activity;
        this.ui = ui;
        this.page = page;
        List<Entry> entries = new ArrayList<>();
        for (Row row : group) {
            source.put(row.entry.id, row);
            entries.add(row.entry);
        }
        draft = new IslandRuleOrderDraft(entries);
        LinearLayout content = page.scrolling();
        content.addView(ui.heading(group.get(0).appName + " · " + group.size() + " 条", 16), ui.spaced(4));
        content.addView(ui.secondary(description(group.get(0)), 12), ui.spaced(8));
        content.addView(ui.secondary("本组全部启用规则按尝试顺序排列。长按拖动，或勾选后成组移动。整理时末条为 0，向上每条加 100。", 13),
                ui.spaced(6));
        SettingsFlowLayout tools = new SettingsFlowLayout(activity, activity.ui().dp(6), activity.ui().dp(4));
        undo = ui.tonal("撤销", () -> { if (draft.undo()) render(); });
        restore = ui.tonal("恢复原值", () -> { if (draft.restore()) render(); });
        tools.addView(undo);
        tools.addView(restore);
        tools.addView(ui.tonal("整理优先级", () -> { if (draft.normalize()) render(); }));
        content.addView(tools, ui.spaced(6));
        hint = ui.secondary("", 13);
        content.addView(hint, ui.spaced(8));
        rows = ui.column();
        content.addView(rows);

        LinearLayout actions = new LinearLayout(activity);
        top = action(actions, "置顶", () -> move(Move.TOP));
        up = action(actions, "上移", () -> move(Move.UP));
        down = action(actions, "下移", () -> move(Move.DOWN));
        bottom = action(actions, "置底", () -> move(Move.BOTTOM));
        clear = action(actions, "取消勾选", () -> { checked.clear(); render(); });
        page.body.addView(actions);
        page.exitEdits(draft::dirty, back);
        page.action("取消", false, page::cancelEdits);
        save = page.action("保存顺序", true, () -> {
            Plan snapshot = draft.plan();
            if (!draft.dirty() || page.isBusy()) return;
            page.ask(confirmation(snapshot), "继续编辑", "确认保存", () -> commit.accept(snapshot));
        });
        render();
    }

    private Button action(LinearLayout actions, String title, Runnable click) {
        Button button = ui.tonal(title, click);
        button.setPadding(0, 0, 0, 0);
        actions.addView(button, new LinearLayout.LayoutParams(0, -2, title.length() > 2 ? 1.6f : 1f));
        return button;
    }

    private String priority(Entry entry, Plan plan) {
        int value = plan.priorities.get(entry.id);
        return "优先级 " + entry.priority + (entry.priority == value ? "" : " → " + value);
    }

    private String confirmation(Plan plan) {
        StringBuilder message = new StringBuilder("保存本组匹配顺序？");
        if (plan.renumbered) message.append("\n本次已整理整组优先级。");
        message.append("\n只改本组分值。如果有按应用匹配的规则，与它们的先后顺序也可能变化。");
        for (int i = 0; i < plan.ids.size(); i++) {
            Entry entry = source.get(plan.ids.get(i)).entry;
            message.append("\n\n第 ").append(i + 1).append(" 位 · 声明序号 ").append(entry.order + 1)
                    .append('\n').append(priority(entry, plan));
        }
        return message.toString();
    }

    private void move(Move direction) {
        if (!draft.move(checked, direction)) return;
        render();
        Plan snapshot = draft.plan();
        int index = 0;
        while (!checked.contains(snapshot.ids.get(index))) index++;
        View target = rows.getChildAt(index);
        rows.post(() -> {
            if (draft.plan() != snapshot || !target.isAttachedToWindow()) return;
            target.requestRectangleOnScreen(new Rect(0, 0, target.getWidth(), target.getHeight()), true);
        });
    }

    private void refreshActions() {
        List<String> ids = draft.plan().ids;
        int count = checked.size();
        boolean canMove = count > 0 && count < ids.size();
        boolean canRise = canMove && !checked.containsAll(ids.subList(0, count));
        boolean canFall = canMove && !checked.containsAll(ids.subList(ids.size() - count, ids.size()));
        setActionEnabled(top, canRise);
        setActionEnabled(up, canRise);
        setActionEnabled(down, canFall);
        setActionEnabled(bottom, canFall);
        setActionEnabled(clear, count > 0);
        setActionEnabled(undo, draft.canUndo());
        setActionEnabled(restore, draft.dirty());
        setActionEnabled(save, draft.dirty());
    }

    private void render() {
        IslandRuleEditorUi.scrub(rows);
        rows.removeAllViews();
        Plan plan = draft.plan();
        hint.setText(plan.renumbered ? "本组已重新分配分值，保存前请核对变化。" : "相邻分值不够时会自动整理本组优先级。");
        for (int i = 0; i < plan.ids.size(); i++) {
            String id = plan.ids.get(i);
            Row row = source.get(id);
            String title = "第 " + (i + 1) + " 位 · 声明序号 " + (row.entry.order + 1);
            List<String> fields = new ArrayList<>();
            for (String path : row.orderedPaths) {
                IslandRulePaths.Entry entry = IslandRulePaths.find(path);
                fields.add(entry == null ? path : IslandRuleEditorUi.fieldName(entry));
            }
            String detail = String.join(" → ", fields);
            LinearLayout labels = ui.column();
            labels.setPadding(0, activity.ui().dp(8), 0, activity.ui().dp(8));
            labels.addView(ui.primary(title, 14));
            labels.addView(ui.primary(priority(row.entry, plan), 14));
            TextView names = ui.secondary(detail, 12);
            names.setMaxLines(2);
            names.setEllipsize(TextUtils.TruncateAt.END);
            labels.addView(names);
            LinearLayout card = SettingsSortRows.card(activity.ui(), labels);
            highlight(card, checked.contains(id));
            card.setContentDescription(title + "，" + priority(row.entry, plan) + "，" + detail);
            CheckBox check = ui.batchFieldCheck(card.getContentDescription().toString());
            check.setChecked(checked.contains(id));
            check.setOnClickListener(view -> {
                if (check.isChecked()) checked.add(id);
                else checked.remove(id);
                highlight(card, check.isChecked());
                refreshActions();
            });
            card.addView(check, 0, new LinearLayout.LayoutParams(activity.ui().dp(48), -2));
            SettingsSortRows.accessibleMoves(card, i, plan.ids.size(), (from, to) -> {
                if (draft.plan() == plan && draft.move(Collections.singletonList(id), to)) render();
            });
            rows.addView(card, ui.spaced(5));
        }
        rows.setTag(new SettingsSortRows(activity.ui(), rows,
                row -> checked.contains(plan.ids.get(rows.indexOfChild(row))), (indexes, gap) -> {
                    if (draft.plan() != plan) return;
                    List<String> moving = new ArrayList<>();
                    for (int index : indexes) moving.add(plan.ids.get(index));
                    if (draft.move(moving, gap)) render();
                }));
        refreshActions();
    }

    private void highlight(LinearLayout card, boolean selected) {
        card.setBackground(activity.ui().roundedBg(selected
                ? activity.ui().COLOR_PRIMARY_LIGHT : activity.ui().COLOR_SURFACE, 12));
    }
}
