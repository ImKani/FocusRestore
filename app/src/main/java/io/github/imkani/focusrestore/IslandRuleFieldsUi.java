/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore — https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.imkani.focusrestore.IslandRuleEditorUi.FieldGroup;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 已保存规则的预览、正文选用和批量操作。提交仍使用管理页的 ID/修订校验。 */
final class IslandRuleFieldsUi {
    private final IslandRuleEditorUi ui;
    private final IslandRuleEditorUi.Page page;
    private final IslandSavedRuleFields document;
    private final IslandRuleFieldDraft draft;
    private final IslandRule rule;
    private final BooleanSupplier current;
    private final Map<IslandRulePaths.Entry, CheckBox> choices = new LinkedHashMap<>();
    private final Map<IslandRulePaths.Entry, IslandRuleSample.Field> examples = new LinkedHashMap<>();
    private final TextView preview;
    private final TextView validation;
    private final TextView count;
    private final Button selectAll;
    private final Button clear;
    private final Button invert;
    private final LinearLayout selected;
    private final Button delete;
    private final Button undo;
    private final Button restore;
    private final Button save;
    private final IslandRulePriorityUi priority;
    private byte[] proposal;

    IslandRuleFieldsUi(IslandRuleEditorUi ui, IslandRuleEditorUi.Page page, LinearLayout content,
            IslandRule rule, IslandRuleProjection.Row captured, IslandRuleSample sample, byte[] original,
            IslandRulePriorityUi priority, BooleanSupplier current, Runnable finish, Consumer<byte[]> update) {
        this.priority = priority;
        this.ui = ui;
        this.page = page;
        this.rule = rule;
        this.current = current;
        document = new IslandSavedRuleFields(original, captured);
        List<IslandRulePaths.Entry> order = new ArrayList<>();
        for (String path : captured.paths) order.add(IslandRulePaths.find(path));
        if (sample != null) {
            for (IslandRuleSample.Field field : sample.fields) {
                IslandRulePaths.Entry path = IslandRulePaths.find(field.path);
                if (IslandRulePaths.isRuntimeAllowed(path) && (captured.notificationType == null
                        || captured.notificationType.paths.contains(field.path))) examples.put(path, field);
            }
        }
        if (captured.notificationType != null) {
            for (String path : captured.notificationType.paths) examples.putIfAbsent(IslandRulePaths.find(path), null);
        }
        for (IslandRulePaths.Entry path : order) examples.putIfAbsent(path, null);
        Map<FieldGroup, List<IslandRulePaths.Entry>> groups = new java.util.EnumMap<>(FieldGroup.class);
        for (IslandRulePaths.Entry path : examples.keySet()) {
            groups.computeIfAbsent(FieldGroup.of(path), group -> new ArrayList<>()).add(path);
        }
        List<IslandRulePaths.Entry> candidates = new ArrayList<>();
        for (List<IslandRulePaths.Entry> paths : groups.values()) candidates.addAll(paths);
        draft = new IslandRuleFieldDraft(order, candidates);

        SettingsActivity activity = (SettingsActivity) content.getContext();

        // 预览采用独立的视觉卡片，示例正文和状态提示不再与字段清单混在一起。
        LinearLayout previewCard = ui.previewCard();
        preview = ui.previewBody();
        previewCard.addView(preview, ui.spaced(4));
        validation = ui.secondary("", 12);
        validation.setPadding(activity.ui().dp(9), activity.ui().dp(7), activity.ui().dp(9), activity.ui().dp(7));
        validation.setBackground(activity.ui().roundedBg(Color.argb(20, 220, 90, 70), 9));
        validation.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        previewCard.addView(validation, ui.spaced(0));
        validation.setVisibility(View.GONE);
        content.addView(previewCard, ui.spaced(12));

        // 正文排序区单独成卡，顶部集中显示数量和操作说明。
        count = ui.orderCount();
        LinearLayout selectedCard = ui.orderCard(count, "长按字段拖动排序；勾选多个字段后，可整体移动。");
        selected = ui.column();
        selected.setPadding(0, activity.ui().dp(2), 0, activity.ui().dp(2));
        selectedCard.addView(selected, ui.spaced(7));
        delete = ui.danger(R.drawable.ic_rule_delete, "移除选中", () -> change(draft::deleteChecked));
        undo = ui.tonal("撤销", () -> change(draft::undo));
        restore = ui.tonal("恢复初始", () -> change(draft::restore));
        addActions(selectedCard, activity, delete, undo, restore);
        content.addView(selectedCard, ui.spaced(12));

        // 可选字段分组展示；字段本身改成轻量标签，而不是标准表单复选框。
        LinearLayout availableHeader = new LinearLayout(activity);
        availableHeader.setGravity(Gravity.CENTER_VERTICAL);
        availableHeader.addView(ui.heading("添加字段", 15), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView availableHint = ui.secondary("点击添加", 12);
        availableHeader.addView(availableHint);
        content.addView(availableHeader, ui.spaced(6));
        selectAll = ui.tonal(R.drawable.ic_rule_select_all, "全选可用", () -> change(draft::selectAll));
        clear = ui.tonal(R.drawable.ic_rule_clear, "清空已选", () -> change(draft::clear));
        invert = ui.tonal("反选", () -> change(draft::invert));
        addActions(content, activity, selectAll, clear, invert);

        for (FieldGroup group : FieldGroup.values()) {
            List<IslandRulePaths.Entry> paths = groups.get(group);
            if (paths == null || paths.isEmpty()) continue;
            SettingsFlowLayout chips = ui.fieldGroup(content, group);
            for (IslandRulePaths.Entry path : paths) {
                CheckBox chip = ui.fieldChip(example(path), path);
                chip.setMaxLines(1);
                choices.put(path, chip);
                chips.addView(chip);
                chip.setOnClickListener(view -> {
                    if (!change(() -> draft.toggle(path))) {
                        chip.setChecked(draft.order().contains(path));
                    }
                });
            }
        }
        page.exitEdits(() -> draft.dirty() || priority.dirty(), finish);
        page.action("取消", false, page::cancelEdits);
        save = page.action("保存更改", true, () -> {
            if (current.getAsBoolean() && canSave()) update.accept(proposal);
        });
        priority.onChange(this::refreshSave);
        redraw();
    }

    private void addActions(LinearLayout content, SettingsActivity activity, Button... buttons) {
        SettingsFlowLayout actions = new SettingsFlowLayout(activity, activity.ui().dp(8), activity.ui().dp(6));
        for (Button button : buttons) actions.addView(button);
        content.addView(actions, ui.spaced(10));
    }

    private boolean change(BooleanSupplier edit) {
        if (!current.getAsBoolean() || !edit.getAsBoolean()) return false;
        redraw();
        return true;
    }

    private boolean canSave() {
        // 正文改坏时不能只落优先级。正文未改则交由仓库原样复用。
        return priority.choice() != null && (draft.dirty() ? proposal != null : priority.dirty());
    }

    private void refreshSave() {
        IslandRuleEditorUi.setActionEnabled(save, canSave());
    }

    private void redraw() {
        List<IslandRulePaths.Entry> order = draft.order();
        IslandRuleOrderUi.renderGroup(selected, order, this::example, draft.checked(), (path, checked) -> {
            if (!current.getAsBoolean()) return;
            draft.check(path, checked);
            IslandRuleEditorUi.setActionEnabled(delete, !draft.checked().isEmpty());
        }, (group, gap) -> {
            if (current.getAsBoolean() && draft.move(group, gap)) redraw();
        });
        int limit = IslandCaptureEditor.MAX_SELECTION;
        boolean full = order.size() >= limit;
        boolean hasUnused = false;
        for (Map.Entry<IslandRulePaths.Entry, CheckBox> choice : choices.entrySet()) {
            boolean used = order.contains(choice.getKey());
            boolean available = IslandRulePaths.isRuntimeAllowed(choice.getKey());
            hasUnused |= !used && available;
            boolean enabled = used || (!full && available);
            choice.getValue().setChecked(used);
            IslandRuleEditorUi.setActionEnabled(choice.getValue(), enabled);
        }
        count.setText(order.size() + " / " + limit + (full ? " 已满" : " 已选"));
        IslandRuleEditorUi.setActionEnabled(selectAll, hasUnused && !full);
        IslandRuleEditorUi.setActionEnabled(clear, !order.isEmpty());
        IslandRuleEditorUi.setActionEnabled(invert, hasUnused || !order.isEmpty());
        preview.setText(preview(order));
        IslandRuleEditorUi.setActionEnabled(delete, !draft.checked().isEmpty());
        IslandRuleEditorUi.setActionEnabled(undo, draft.canUndo());
        IslandRuleEditorUi.setActionEnabled(restore, draft.dirty());
        byte[] changed = draft.dirty() ? document.update(order) : null;
        String problem = draft.dirty() ? IslandSavedRuleFields.validate(changed) : null;
        validation.setText(problem);
        validation.setVisibility(problem == null ? View.GONE : View.VISIBLE);
        proposal = problem == null ? changed : null;
        refreshSave();
    }

    private String example(IslandRulePaths.Entry field) {
        IslandRuleSample.Field sample = examples.get(field);
        if (sample == null) return IslandRuleEditorUi.NO_SAMPLE;
        if (sample.value == null) return IslandRuleEditorUi.REDACTED;
        return IslandRuleEditorUi.readableExample(sample.value);
    }

    private String preview(List<IslandRulePaths.Entry> order) {
        Map<String, String> bindings = new LinkedHashMap<>();
        List<DisplaySpec.Projection> projections = new ArrayList<>();
        for (IslandRulePaths.Entry path : order) {
            IslandRuleSample.Field sample = examples.get(path);
            if (sample == null || sample.value == null) continue;
            String id = "field" + (projections.size() + 1);
            bindings.put(id, sample.value);
            projections.add(new DisplaySpec.Projection("extra", id));
        }
        if (order.isEmpty()) return "请选择用于正文的字段。";
        if (projections.isEmpty()) return "没有可用于预览的示例文字。";
        DisplaySpec display = new DisplaySpec(projections, rule.display.separator, rule.display.dedupe);
        IslandRulePostProcessor.Result result = new IslandRulePostProcessor().processBindings(bindings, display, new IslandRuleBudget());
        return result.isSuccess() ? result.text : "示例未生成正文。";
    }
}
