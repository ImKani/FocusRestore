/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore — https://github.com/ImKani/FocusRestore
 */
package com.hyperos3.focusrestore;

import android.text.TextUtils;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;

/** 捕获草稿和已保存规则共用一张图标样式的顺序表。 */
final class IslandRuleOrderUi {
    private IslandRuleOrderUi() { }

    static void render(LinearLayout parent, List<IslandRulePaths.Entry> order,
            Function<IslandRulePaths.Entry, String> example,
            BiConsumer<IslandRulePaths.Entry, Integer> move) {
        reset(parent);
        SettingsActivity activity = (SettingsActivity) parent.getContext();
        List<IslandRulePaths.Entry> items = new ArrayList<>(order);
        BiConsumer<Integer, Integer> reorder = (from, to) -> move.accept(items.get(from), to);
        for (int i = 0; i < items.size(); i++) {
            LinearLayout card = addCard(activity, parent, items.get(i), example, i, null, false);
            SettingsSortRows.accessibleMoves(card, i, items.size(), reorder);
        }
        parent.setTag(new SettingsSortRows(activity.ui(), parent, reorder));
    }

    static void renderGroup(LinearLayout parent, List<IslandRulePaths.Entry> order,
            Function<IslandRulePaths.Entry, String> example, Set<IslandRulePaths.Entry> checked,
            BiConsumer<IslandRulePaths.Entry, Boolean> toggle,
            BiConsumer<List<IslandRulePaths.Entry>, Integer> move) {
        reset(parent);
        SettingsActivity activity = (SettingsActivity) parent.getContext();
        IslandRuleEditorUi ui = new IslandRuleEditorUi(activity);
        List<IslandRulePaths.Entry> items = new ArrayList<>(order);
        for (int i = 0; i < items.size(); i++) {
            IslandRulePaths.Entry path = items.get(i);
            LinearLayout card = addCard(activity, parent, path, example, i, ui, checked.contains(path));
            CheckBox check = ui.batchFieldCheck(card.getContentDescription().toString());
            check.setChecked(checked.contains(path));
            check.setOnClickListener(view -> toggle.accept(path, check.isChecked()));
            card.addView(check, 0, new LinearLayout.LayoutParams(activity.ui().dp(48), -2));
            SettingsSortRows.accessibleMoves(card, i, items.size(),
                    (from, to) -> move.accept(Collections.singletonList(items.get(from)), to));
        }
        parent.setTag(new SettingsSortRows(activity.ui(), parent,
                row -> checked.contains(items.get(parent.indexOfChild(row))), (indexes, gap) -> {
                    List<IslandRulePaths.Entry> fields = new ArrayList<>(indexes.size());
                    for (int index : indexes) fields.add(items.get(index));
                    move.accept(fields, gap);
                }));
    }

    private static void reset(LinearLayout parent) {
        IslandRuleEditorUi.scrub(parent);
        parent.removeAllViews();
    }

    private static LinearLayout addCard(SettingsActivity activity, LinearLayout parent,
            IslandRulePaths.Entry path, Function<IslandRulePaths.Entry, String> example, int position,
            IslandRuleEditorUi fieldUi, boolean selected) {
        String value = example.apply(path);
        String title = TextUtils.isEmpty(value) ? "无示例文字" : value;
        LinearLayout labels = new LinearLayout(activity);
        labels.setOrientation(LinearLayout.VERTICAL);
        String name = fieldUi == null ? title : IslandRuleEditorUi.fieldName(path);
        TextView primary = activity.ui().text(fieldUi == null ? title + " · " + path.path
                : name + " · " + title, 14, activity.ui().COLOR_TEXT_PRIMARY);
        primary.setSingleLine(true);
        primary.setEllipsize(TextUtils.TruncateAt.END);
        labels.addView(primary);
        LinearLayout card = SettingsSortRows.card(activity.ui(), labels);
        card.setBackground(activity.ui().roundedBg(selected
                ? activity.ui().COLOR_PRIMARY_LIGHT : activity.ui().COLOR_SURFACE_HIGH, 12));
        String label = fieldUi == null ? title : name + "，" + title;
        card.setContentDescription(label + "，" + path.path + "，第 " + (position + 1) + " 位");
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = activity.ui().dp(4);
        parent.addView(card, params);
        return card;
    }

}
