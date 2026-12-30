/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore — https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.imkani.focusrestore.IslandRuleRepository.Entry;

/** 单个完整通知类型的排序草稿。手势只改内存，预览和保存共用不可变的分值表。 */
final class IslandRuleOrderDraft {
    private static final int STEP = 100;

    enum Move { UP, DOWN, TOP, BOTTOM }

    static final class Plan {
        final List<String> ids;
        final Map<String, Integer> priorities;
        final boolean renumbered;

        private Plan(List<String> ids, Map<String, Integer> values, boolean renumbered) {
            this.ids = Collections.unmodifiableList(new ArrayList<>(ids));
            this.priorities = Collections.unmodifiableMap(new LinkedHashMap<>(values));
            this.renumbered = renumbered;
        }
    }

    private final Plan initial;
    private Plan plan;
    private Plan previous;

    IslandRuleOrderDraft(List<Entry> group) {
        List<Entry> sorted = new ArrayList<>(group);
        sorted.sort(Comparator.comparingInt((Entry e) -> e.priority).reversed().thenComparingLong(e -> e.order));
        Map<String, Integer> values = new LinkedHashMap<>();
        for (Entry entry : sorted) {
            if (values.put(entry.id, entry.priority) != null) throw new IllegalArgumentException("duplicate rule");
        }
        initial = new Plan(new ArrayList<>(values.keySet()), values, false);
        plan = initial;
    }

    Plan plan() { return plan; }
    boolean dirty() { return !plan.priorities.equals(initial.priorities); }
    boolean canUndo() { return previous != null; }

    boolean undo() {
        if (previous == null) return false;
        plan = previous;
        previous = null;
        return true;
    }

    boolean restore() { return apply(initial); }

    boolean normalize() { return apply(spaced(plan.ids)); }

    private boolean apply(Plan next) {
        if (plan.priorities.equals(next.priorities)) return false;
        previous = plan;
        plan = next;
        return true;
    }

    private static Plan spaced(List<String> order) {
        Map<String, Integer> values = new LinkedHashMap<>();
        // 仅整理当前组，组大小受已启用条数上限约束。留出后续插入位置。
        for (int i = 0; i < order.size(); i++) values.put(order.get(i), (order.size() - 1 - i) * STEP);
        return new Plan(order, values, true);
    }

    boolean move(Collection<String> selected, Move direction) {
        if (selected.isEmpty() || !plan.ids.containsAll(selected)) return false;
        int start = plan.ids.size(), end = -1;
        for (int i = 0; i < plan.ids.size(); i++) {
            if (!selected.contains(plan.ids.get(i))) continue;
            start = Math.min(start, i);
            end = i;
        }
        int remaining = plan.ids.size() - selected.size();
        int gap;
        switch (direction) {
            case TOP: gap = 0; break;
            case BOTTOM: gap = remaining; break;
            case UP: gap = Math.max(0, start - 1); break;
            case DOWN: gap = Math.min(remaining, end + 2 - selected.size()); break;
            default: throw new AssertionError(direction);
        }
        return move(selected, gap);
    }

    /** gap 是移除所选条目后的插入点。多选按原顺序成组移动，不依赖勾选先后。 */
    boolean move(Collection<String> selected, int gap) {
        List<String> next = IslandRuleFieldDraft.moveGroup(plan.ids, selected, gap);
        if (next == null || next.equals(plan.ids)) return false;
        int count = selected.size();
        if (count != new HashSet<>(selected).size()) return false;
        int after = gap + count;
        // 用 long 计算两端和跨度，兼容旧规则使用完整 int 范围的情况。
        long high = gap == 0 ? (long) Integer.MAX_VALUE + 1 : plan.priorities.get(next.get(gap - 1));
        long low = after == next.size() ? (long) Integer.MIN_VALUE - 1 : plan.priorities.get(next.get(after));
        if (high - low <= count) return apply(spaced(next));
        long step = (high - low) / (count + 1);
        if (gap == 0 || after == next.size()) step = Math.min(STEP, step);
        Map<String, Integer> values = new LinkedHashMap<>(plan.priorities);
        for (int i = 0; i < count; i++) {
            long value = gap == 0 ? low + step * (count - i) : high - step * (i + 1);
            values.put(next.get(gap + i), (int) value);
        }
        return apply(new Plan(next, values, plan.renumbered));
    }
}
