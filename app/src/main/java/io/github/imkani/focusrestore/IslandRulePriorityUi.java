/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore — https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import io.github.imkani.focusrestore.IslandRuleManagerUi.Row;
import io.github.imkani.focusrestore.IslandRulePriority.Action;
import io.github.imkani.focusrestore.IslandRulePriority.Position;
import io.github.imkani.focusrestore.IslandRuleRepository.Entry;

/** 新增、更新和已保存规则共用的优先级草稿。相对操作只选择稳定 ID，不写入正文 JSON。 */
final class IslandRulePriorityUi {
    private final IslandRuleEditorUi ui;
    private final SettingsActivity activity;
    private final List<Row> rows;
    private final List<Entry> peers = new ArrayList<>();
    private final LinearLayout card;
    private final EditText number;
    private final TextView preview;
    private final LinearLayout options;
    private final LinearLayout targets;
    private final Button expand;
    private final Button keep;
    private final Button minus;
    private final Button plus;
    private final Button first;
    private final Button last;
    private Row current;
    private String pkg;
    private IslandNotificationType type;
    private Entry selected;
    private IslandRulePriority choice;
    private boolean writing;
    private Runnable changed;

    IslandRulePriorityUi(IslandRuleEditorUi ui, SettingsActivity activity, LinearLayout parent, List<Row> rows) {
        this.ui = ui;
        this.activity = activity;
        this.rows = rows;
        SettingsUi theme = activity.ui();
        card = theme.panel();
        parent.addView(card, ui.spaced(12));
        card.addView(ui.heading("匹配优先级", 15), ui.spaced(4));
        card.addView(ui.secondary("数值越大越先尝试，同分按声明顺序。默认值为 0。", 12), ui.spaced(6));
        LinearLayout input = new LinearLayout(activity);
        input.setGravity(Gravity.CENTER_VERTICAL);
        minus = ui.tonal("−", () -> step(-1));
        plus = ui.tonal("＋", () -> step(1));
        minus.setContentDescription("优先级减一");
        plus.setContentDescription("优先级加一");
        minus.setMinWidth(0);
        plus.setMinWidth(0);
        input.addView(minus, new LinearLayout.LayoutParams(theme.dp(44), -2));
        number = new EditText(activity);
        number.setSaveEnabled(false);
        number.setSingleLine(true);
        number.setContentDescription("匹配优先级，输入整数");
        number.setTextSize(16);
        number.setTextColor(theme.COLOR_TEXT_PRIMARY);
        number.setGravity(Gravity.CENTER);
        number.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
        number.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        number.setFilterTouchesWhenObscured(true);
        input.addView(number, new LinearLayout.LayoutParams(0, -2, 1f));
        input.addView(plus, new LinearLayout.LayoutParams(theme.dp(44), -2));
        card.addView(input, ui.spaced(6));
        SettingsFlowLayout quick = flow();
        quick.addView(ui.tonal("恢复原值", () -> set(new IslandRulePriority(original()))));
        first = ui.tonal("组内最高", () -> edge(true));
        last = ui.tonal("组内最低", () -> edge(false));
        quick.addView(first);
        quick.addView(last);
        card.addView(quick, ui.spaced(6));
        preview = ui.secondary("", 13);
        preview.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        card.addView(preview, ui.spaced(4));

        options = ui.column();
        expand = ui.tonal("调整同类顺序", this::toggle);
        options.addView(expand, ui.spaced(4));
        targets = ui.column();
        options.addView(targets, ui.spaced(0));
        keep = ui.tonal("保留分值，取消调整", () -> set(new IslandRulePriority(choice.value)));
        options.addView(keep, ui.spaced(0));
        card.addView(options, ui.spaced(0));
        number.addTextChangedListener(watcher);
    }

    private SettingsFlowLayout flow() {
        return new SettingsFlowLayout(activity, activity.ui().dp(6), activity.ui().dp(4));
    }

    void bind(Row row, String packageName, IslandNotificationType notificationType) {
        current = row;
        pkg = packageName;
        type = notificationType;
        rebuild();
        set(new IslandRulePriority(original()));
    }

    // 高级编辑允许改变包名和类型。保留输入分值，撤销对旧分组的相对操作。
    void scope(String packageName, IslandNotificationType notificationType) {
        if (Objects.equals(pkg, packageName) && Objects.equals(type, notificationType)) return;
        pkg = packageName;
        type = notificationType;
        rebuild();
        if (choice != null) choice = new IslandRulePriority(choice.value);
        refresh();
    }

    private void rebuild() {
        peers.clear();
        selected = null;
        collapse();
        for (Row row : IslandRuleManagerUi.competitors(rows, current, pkg, type)) peers.add(row.entry);
        int visible = peers.isEmpty() ? View.GONE : View.VISIBLE;
        first.setVisibility(visible);
        last.setVisibility(visible);
        options.setVisibility(visible);
    }

    IslandRulePriority choice() { return choice; }

    void setVisible(boolean visible) { card.setVisibility(visible ? View.VISIBLE : View.GONE); }

    void onChange(Runnable callback) { changed = callback; }

    boolean dirty() {
        return choice == null || choice.action != Action.VALUE || choice.value != original();
    }

    void release() {
        number.removeTextChangedListener(watcher);
        changed = null;
    }

    private int original() { return current == null ? 0 : current.entry.priority; }

    private final TextWatcher watcher = new TextWatcher() {
        @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
        @Override public void onTextChanged(CharSequence text, int start, int before, int count) { }
        @Override public void afterTextChanged(Editable text) {
            if (writing) return;
            Integer value = IslandRulePriority.parse(text.toString());
            choice = value == null ? null : new IslandRulePriority(value);
            refresh();
        }
    };

    void set(IslandRulePriority value) {
        choice = value;
        writing = true;
        // 数字键盘与粘贴校验共用不带分组符的十进制格式。
        number.setText(String.format(java.util.Locale.ROOT, "%d", value.value));
        number.setSelection(number.length());
        writing = false;
        refresh();
    }

    private void step(int delta) {
        if (choice == null) return;
        long value = (long) choice.value + delta;
        if (value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE) set(new IslandRulePriority((int) value));
    }

    private void edge(boolean high) {
        Entry edge = peers.get(high ? 0 : peers.size() - 1);
        // 已到整数边界时，仍可用同分声明位取得组内首尾，不让加减溢出。
        if (edge.priority == (high ? Integer.MAX_VALUE : Integer.MIN_VALUE)) {
            set(new IslandRulePriority(high ? Action.BEFORE : Action.AFTER, edge));
        } else {
            set(new IslandRulePriority(edge.priority + (high ? 1 : -1)));
        }
    }

    private void collapse() {
        IslandRuleEditorUi.scrub(targets);
        targets.removeAllViews();
        targets.setVisibility(View.GONE);
        expand.setText("调整同类顺序");
    }

    private void toggle() {
        if (targets.getVisibility() == View.VISIBLE) {
            collapse();
            return;
        }
        // 捕获页失去窗口焦点即撤销预览，选择目标必须留在原页面内。
        targets.setVisibility(View.VISIBLE);
        expand.setText("收起调整");
        targets.addView(ui.secondary("选择已启用的同类规则。插队沿用目标分值，交换时若同分则互换声明位置。", 12), ui.spaced(6));
        RadioGroup group = new RadioGroup(activity);
        group.setOrientation(LinearLayout.VERTICAL);
        int preferred = -1;
        for (Row row : IslandRuleManagerUi.competitors(rows, current, pkg, type)) {
            RadioButton option = ui.radio("第 " + (row.entry.order + 1) + " 条 · 优先级 " + row.entry.priority,
                    String.join(" → ", row.orderedPaths));
            option.setTag(row.entry);
            group.addView(option, new RadioGroup.LayoutParams(-1, -2));
            if (choice != null && (row.entry.id.equals(choice.targetId)
                    || preferred == -1 && row.entry.priority == choice.value)) preferred = option.getId();
        }
        group.setOnCheckedChangeListener((parent, id) -> {
            View item = parent.findViewById(id);
            selected = item == null ? null : (Entry) item.getTag();
        });
        group.check(preferred != -1 ? preferred : group.getChildAt(0).getId());
        targets.addView(group, ui.spaced(6));
        SettingsFlowLayout actions = flow();
        actions.addView(ui.tonal("插到前面", () -> place(Action.BEFORE)));
        actions.addView(ui.tonal("插到后面", () -> place(Action.AFTER)));
        if (current != null && IslandRulePriority.sameType(pkg, type, current.packageName, current.notificationType)) {
            actions.addView(ui.tonal("交换优先级", () -> place(Action.SWAP)));
        }
        targets.addView(actions, ui.spaced(6));
    }

    private void place(Action action) {
        if (selected == null) return;
        set(new IslandRulePriority(action, selected));
        collapse();
    }

    private void refresh() {
        IslandRuleEditorUi.setActionEnabled(minus, choice != null && choice.value != Integer.MIN_VALUE);
        IslandRuleEditorUi.setActionEnabled(plus, choice != null && choice.value != Integer.MAX_VALUE);
        keep.setVisibility(choice != null && choice.action != Action.VALUE ? View.VISIBLE : View.GONE);
        if (choice == null) {
            preview.setText(R.string.rule_priority_range);
        } else if (current != null && !current.entry.enabled) {
            preview.setText("此规则已停用，启用后按新优先级参与匹配。");
        } else if (peers.isEmpty()) {
            preview.setText(type == null ? "未限定完整通知类型，仅调整本条优先级。" : "当前没有其他已启用的同类规则。");
        } else {
            preview.setText(summary());
        }
        if (changed != null) changed.run();
    }

    private String summary() {
        Entry self = current == null ? null : current.entry;
        List<Position> order = choice.plan(self, peers);
        int rank = 0;
        int ties = 0;
        long targetNumber = 0;
        StringBuilder sequence = new StringBuilder();
        for (int i = 0; i < order.size(); i++) {
            Position item = order.get(i);
            if (i != 0) sequence.append(" → ");
            if (item.entry == self) {
                rank = i + 1;
                sequence.append("当前");
            } else {
                if (item.entry.id.equals(choice.targetId)) targetNumber = item.entry.order + 1;
                if (item.priority == choice.value) ties++;
                sequence.append("原第").append(item.entry.order + 1).append("条");
            }
            sequence.append('(').append(item.priority).append(')');
        }
        String lead;
        if (choice.action != Action.VALUE) {
            if (choice.action == Action.SWAP) {
                lead = "保存后与原第 " + targetNumber + " 条交换"
                        + (choice.value == original() ? "声明位置。" : "优先级。");
            } else {
                lead = "保存后插到原第 " + targetNumber + " 条" + (choice.action == Action.BEFORE ? "之前。" : "之后。");
            }
        } else if (ties > 0) {
            lead = "与 " + ties + " 条同类规则同分。可直接保存，或调整先后。";
        } else {
            lead = "";
        }
        if (rank > 1) lead += "前面的同类规则若生成有效正文，本条将不再尝试。";
        return (lead.isEmpty() ? "" : lead + "\n") + "同类匹配预览 · 第 " + rank + " / " + order.size() + " 位\n" + sequence;
    }
}
