/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package com.hyperos3.focusrestore;

/** 只保存当前文字的滚动进度，不持有 View、通知对象或动画回调。仅在主线程使用。 */
final class FocusMarqueeProgress {
    private static final long RULE_MERGE_MS = 100L;
    final String key;
    long postTime;
    private final String text;
    final boolean bounce;
    private final int delayMs;
    private long startAt = -1L;
    private float offset;
    private boolean returning;
    private boolean started;
    private boolean rule;
    private FocusMarqueeProgress priorRule;
    private long mergeUntil;

    private FocusMarqueeProgress(String key, long postTime, String text, boolean bounce,
                                  int delayMs, boolean rule) {
        this.key = key;
        this.postTime = postTime;
        this.text = text;
        this.bounce = bounce;
        this.delayMs = delayMs;
        this.rule = rule;
    }

    boolean matches(String key, long postTime) {
        return postTime > 0 && this.postTime == postTime && key != null && !key.isEmpty()
                && key.equals(this.key);
    }

    boolean displays(CharSequence current) {
        return current != null && text != null && text.contentEquals(current);
    }

    static FocusMarqueeProgress bind(FocusMarqueeProgress old, String key, long postTime,
            String text, boolean bounce, int delayMs, boolean rule, boolean awaitingRule, long now) {
        boolean same = old != null && old.matches(key, postTime) && old.bounce == bounce
                && old.delayMs == delayMs && text != null && !text.isEmpty();
        if (same && text.equals(old.text)) {
            old.rule = rule;
            if (rule || !awaitingRule || now >= old.mergeUntil) {
                old.priorRule = null;
                old.mergeUntil = 0L;
            }
            return old;
        }
        // 规则回填前 ROM 可能短暂写入内置正文。仅恢复已重新验证且内容相同的进度，
        // 不把旧文字写回视图，也不延迟当前通知、点击目标或无障碍描述更新。
        if (same && rule && old.priorRule != null && now < old.mergeUntil
                && text.equals(old.priorRule.text)) return old.priorRule;
        FocusMarqueeProgress next = new FocusMarqueeProgress(key, postTime, text, bounce, delayMs, rule);
        if (same && awaitingRule && !rule) {
            if (old.rule) {
                next.priorRule = old;
                next.mergeUntil = now + RULE_MERGE_MS;
            } else if (old.priorRule != null && now < old.mergeUntil) {
                next.priorRule = old.priorRule;
                next.mergeUntil = old.mergeUntil;
            }
        }
        return next;
    }

    static FocusMarqueeProgress bindLiveEntry(FocusMarqueeProgress old, String key, long postTime,
            String text, boolean bounce, int delayMs, boolean rule, boolean awaitingRule, long now) {
        // 调用方已确认旧、新候选来自通知集合里连续存活的同一 Entry。
        // ROM 每次 notify 更新都可能重写 postTime，只让当前相同正文继承动画，旧规则等待窗口作废。
        if (old != null && old.postTime != postTime && old.postTime > 0 && postTime > 0
                && key != null && !key.isEmpty() && key.equals(old.key)
                && old.bounce == bounce && old.delayMs == delayMs
                && text != null && !text.isEmpty() && text.equals(old.text)) {
            old.postTime = postTime;
            old.priorRule = null;
            old.mergeUntil = 0L;
        }
        return bind(old, key, postTime, text, bounce, delayMs, rule, awaitingRule, now);
    }

    long remainingDelay(long now) {
        if (started) return 0L;
        if (startAt < 0) startAt = now + delayMs;
        return Math.max(0L, Math.max(startAt, mergeUntil) - now);
    }

    void save(float position, float fraction) {
        priorRule = null;
        started = true;
        offset = Math.abs(position);
        returning = bounce && fraction >= 0.5f;
    }

    float position(int distance) {
        return Math.min(offset, Math.max(0, distance));
    }

    float fraction(int distance) {
        if (distance <= 0) return 0f;
        float ratio = position(distance) / distance;
        if (!bounce) return ratio;
        return returning ? 1f - ratio * 0.5f : ratio * 0.5f;
    }

    static long duration(int distance) {
        return Math.max(2500L, distance * 35L);
    }
}
