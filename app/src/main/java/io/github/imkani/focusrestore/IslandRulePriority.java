/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore — https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import io.github.imkani.focusrestore.IslandRuleRepository.Entry;

/** 一个保存草稿的排序选择。列表预览和原子提交用同一个算法，绝不按可见列表下标定位规则。 */
final class IslandRulePriority {
    enum Action { VALUE, BEFORE, AFTER, SWAP }

    final int value;
    final Action action;
    final String targetId;

    IslandRulePriority(int value) {
        this.value = value;
        action = Action.VALUE;
        targetId = null;
    }

    IslandRulePriority(Action action, Entry target) {
        if (action == Action.VALUE) throw new IllegalArgumentException("relative action required");
        value = target.priority;
        this.action = action;
        targetId = target.id;
    }

    static Integer parse(String text) {
        try { return Integer.valueOf(text.trim()); }
        catch (NumberFormatException invalid) { return null; }
    }

    // 两条都没有类型不代表条件相同。正文选择、显示顺序、示例值都不参与通知类型判定。
    static boolean sameType(String pkg, IslandNotificationType type, String otherPkg, IslandNotificationType other) {
        return type != null && type.equals(other) && pkg.equals(otherPkg);
    }

    static final class Position {
        final Entry entry; // 新增时尚无 ID，只有本条可以为空。
        final int priority;
        private long order;

        private Position(Entry entry, int priority) {
            this.entry = entry;
            this.priority = priority;
            order = entry == null ? Long.MAX_VALUE : entry.order;
        }

        long order() { return order; }
    }

    /** peers 仅含同应用同类型的其他启用规则。新增占末尾空位，落盘时才换成真实序号。 */
    List<Position> plan(Entry current, List<Entry> peers) {
        Position self = new Position(current, value);
        List<Position> result = new ArrayList<>();
        result.add(self);
        Position target = null;
        for (Entry peer : peers) {
            if (!peer.enabled || current != null && current.id.equals(peer.id)) {
                throw new IllegalArgumentException("invalid priority peer");
            }
            if (peer.id.equals(targetId)) {
                if (peer.priority != value || current != null && !current.enabled
                        || action == Action.SWAP && current == null) {
                    throw new IllegalArgumentException("invalid priority target");
                }
                target = new Position(peer, action == Action.SWAP ? current.priority : peer.priority);
                result.add(target);
            } else {
                result.add(new Position(peer, peer.priority));
            }
        }
        if (action != Action.VALUE) {
            if (target == null) throw new IllegalArgumentException("missing priority target");
            if (action == Action.SWAP) {
                // 分值不同只交换数值。同分时交换声明位，避免操作看似成功却没有改变先后。
                if (self.priority == target.priority) {
                    long prior = self.order;
                    self.order = target.order;
                    target.order = prior;
                }
            } else {
                // 仅轮换本组同分规则占用的声明位。跨组、停用和其他分值的条目逐一留在原位。
                List<Position> tied = new ArrayList<>();
                for (Position item : result) if (item.priority == value) tied.add(item);
                tied.sort(Comparator.comparingLong(Position::order));
                List<Long> slots = new ArrayList<>();
                for (Position item : tied) slots.add(item.order);
                tied.remove(self);
                tied.add(tied.indexOf(target) + (action == Action.AFTER ? 1 : 0), self);
                for (int i = 0; i < tied.size(); i++) tied.get(i).order = slots.get(i);
            }
        }
        result.sort(Comparator.comparingInt((Position p) -> p.priority).reversed().thenComparingLong(Position::order));
        return result;
    }
}
