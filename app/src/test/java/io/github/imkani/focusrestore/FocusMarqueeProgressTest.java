/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import org.junit.Test;

import static org.junit.Assert.*;

/** 只测滚动状态，不依赖 ROM 的绘制时序。 */
public class FocusMarqueeProgressTest {
    @Test public void comparesUnchangedEndsWithoutCountingAnyCharacterTwice() {
        String body = "我更新了通知文字";
        assertFalse(FocusMarqueeProgress.isPartialUpdate(body, body));
        assertTrue(FocusMarqueeProgress.isPartialUpdate(body, "我更新了通知文本"));
        assertTrue(FocusMarqueeProgress.isPartialUpdate(body, "我更新了通知文字1"));
        assertFalse(FocusMarqueeProgress.isPartialUpdate(body, "这是新的通知文字"));
        assertFalse(FocusMarqueeProgress.isPartialUpdate(body, "这是全新的通知文本"));
        assertTrue(FocusMarqueeProgress.isPartialUpdate("剩余 300 米", "剩余 290 米"));
        assertTrue(FocusMarqueeProgress.isPartialUpdate("a😀c", "a😁c"));
        assertFalse(FocusMarqueeProgress.isPartialUpdate("😀x", "😁x"));
        assertFalse(FocusMarqueeProgress.isPartialUpdate("ab", "ababab"));
    }

    @Test public void partialUpdateKeepsPositionDirectionAndSpeedButReplacementResets() {
        FocusMarqueeProgress before = bind(null, "我更新了通知文字", 0);
        before.save(64f, 0.8f);
        assertEquals(2500, before.durationAtCurrentSpeed(50));
        FocusMarqueeProgress partial = FocusMarqueeProgress.updateLiveText(before, "key", 11,
                "我更新了通知文字1", true, 200, false, false, 250);
        assertSame(before, partial);
        assertTrue(partial.matches("key", 11));
        assertEquals(64f, partial.position(100), 0f);
        assertEquals(0.68f, partial.fraction(100), 0.0001f);
        assertEquals(5000, partial.durationAtCurrentSpeed(100));
        assertEquals(0, partial.remainingDelay(250));
        FocusMarqueeProgress next = FocusMarqueeProgress.updateLiveText(partial, "key", 12,
                "这是全新的通知文本", true, 200, false, false, 500);
        assertNotSame(before, next);
        assertEquals(0f, next.position(100), 0f);
        assertEquals(200, next.remainingDelay(500));
    }

    @Test public void disabledOptimizationKeepsTheOldSettingsIdentityCheck() {
        Object item = new Object(), config = new Object();
        FocusRestoreSettings settings = FocusRestoreSettings.edit().marqueeUpdateOptimization(false).build();
        HookSettings first = HookSettings.fromSettings(settings);
        HookSettings later = HookSettings.fromSettings(settings);
        assertFalse(HyperOS4FocusController.canReuseContent(item, item, first, later, config, config, "a", "a"));
        assertTrue(HyperOS4FocusController.canReuseContent(item, item, first, first, config, config, "a", "a"));
    }
    private static FocusMarqueeProgress bind(FocusMarqueeProgress old, String text, long now) {
        return FocusMarqueeProgress.bind(old, "key", 10L, text, true, 200, false, false, now);
    }

    @Test public void os4PolicyRefreshKeepsOnlyTheBoundNotificationAndText() {
        HookSettings enabled = HookSettings.defaults();
        HookSettings disabled = HookSettings.fromSettings(FocusRestoreSettings.edit()
                .marqueeUpdateOptimization(false).build());
        FocusMarqueeProgress progress = bind(null, "长正文", 0);
        assertTrue(HyperOS4FocusController.canKeepMarquee(progress, enabled,
                "key", 10, "长正文", new String("长正文")));
        assertFalse(HyperOS4FocusController.canKeepMarquee(progress, disabled,
                "key", 10, "长正文", "长正文"));
        assertFalse(HyperOS4FocusController.canKeepMarquee(null, enabled,
                "key", 10, "长正文", "长正文"));
        assertFalse(HyperOS4FocusController.canKeepMarquee(progress, enabled,
                "other", 10, "长正文", "长正文"));
        assertFalse(HyperOS4FocusController.canKeepMarquee(progress, enabled,
                "key", 11, "长正文", "长正文"));
        assertFalse(HyperOS4FocusController.canKeepMarquee(progress, enabled,
                "key", 10, "长正文", "新正文"));
    }

    @Test public void os4TemporaryLossOfViewportKeepsReturnLegAndRejectsOldStart() {
        FocusMarqueeLayout layout = new FocusMarqueeLayout();
        Object child = new Object();
        FocusMarqueeProgress progress = bind(null, "长正文", 0);
        long before = layout.update(child, 500, 220, 20, 220);
        progress.save(-150f, 0.75f);
        layout.clear();
        layout.clear();
        assertTrue(HyperOS4FocusController.canKeepMarquee(progress, HookSettings.defaults(),
                "key", 10, "长正文", "长正文"));
        long after = layout.update(child, 500, 270, 20, 270);
        assertFalse(layout.isCurrent(child, before));
        assertTrue(layout.isCurrent(child, after));
        assertEquals(150f, progress.position(250), 0f);
        assertEquals(0.7f, progress.fraction(250), 0.0001f);
        assertEquals(0L, progress.remainingDelay(1500));
    }

    @Test public void os4PolicyRefreshDoesNotRestartInitialWait() {
        FocusMarqueeProgress progress = bind(null, "长正文", 0);
        assertEquals(200L, progress.remainingDelay(1000));
        assertTrue(HyperOS4FocusController.canKeepMarquee(progress, HookSettings.defaults(),
                "key", 10, "长正文", "长正文"));
        assertEquals(50L, progress.remainingDelay(1150));
        assertEquals(0L, progress.remainingDelay(1250));
    }

    @Test public void repeatedBindsCannotPostponeFirstStartOrResetMotion() {
        FocusMarqueeProgress first = bind(null, "长文字", 0);
        assertTrue(first.displays(new StringBuilder("长文字")));
        assertFalse(first.displays("其他文字"));
        assertEquals(200, first.remainingDelay(0));
        for (int i = 1; i < 301; i++) {
            FocusMarqueeProgress again = bind(first, new String("长文字"), i);
            assertSame(first, again);
            assertEquals(Math.max(0, 200 - i), again.remainingDelay(i));
        }
        first.save(-350f, 0.75f);
        assertEquals(350f, bind(first, "长文字", 700).position(774), 0f);
        assertEquals(0L, first.remainingDelay(700));
    }

    @Test public void resizeClampsPixelsAndKeepsBounceDirection() {
        FocusMarqueeProgress progress = bind(null, "长文字", 0);
        progress.save(-387f, 0.25f);
        assertEquals(387f, progress.position(772), 0f);
        assertEquals(387f / 1544, progress.fraction(772), 0.0001f);
        progress.save(387f, 0.75f);
        assertEquals(1f - 387f / 1544, progress.fraction(772), 0.0001f);
        assertEquals(100f, progress.position(100), 0f);
        assertEquals(0.5f, progress.fraction(100), 0f);
        assertEquals(0f, progress.position(-1), 0f);
        assertEquals(0f, progress.fraction(0), 0f);
        assertEquals(27090L, FocusMarqueeProgress.duration(774));
        assertEquals(2500L, FocusMarqueeProgress.duration(10));
    }

    @Test public void oneWayScrollDoesNotTurnAroundAfterMidpoint() {
        FocusMarqueeProgress progress = FocusMarqueeProgress.bind(null, "key", 10, "正文",
                false, 0, false, false, 0);
        progress.save(60f, 0.75f);
        assertEquals(0.6f, progress.fraction(100), 0f);
    }

    @Test public void newNotificationTextAndMotionSettingsStartFresh() {
        FocusMarqueeProgress old = bind(null, "一", 0);
        old.save(50f, 0.75f);
        assertEquals(0f, bind(old, "二", 20).position(200), 0f);
        assertNotSame(old, FocusMarqueeProgress.bind(old, "other", 10, "一", true, 200, false, false, 20));
        assertNotSame(old, FocusMarqueeProgress.bind(old, "key", 11, "一", true, 200, false, false, 20));
        assertNotSame(old, FocusMarqueeProgress.bind(old, "key", 10, "一", false, 200, false, false, 20));
        assertNotSame(old, FocusMarqueeProgress.bind(old, "key", 10, "一", true, 500, false, false, 20));
        assertFalse(old.matches("key", 0));
        assertEquals(0f, bind(null, "一", 30).position(200), 0f);
    }

    @Test public void liveEntryWithChangingPostTimeKeepsTheDelayAndOffset() {
        FocusMarqueeProgress initial = bind(null, "正文", 0);
        assertEquals(200, initial.remainingDelay(0));
        FocusMarqueeProgress running = initial;
        for (int i = 1; i <= 20; i++) {
            running = FocusMarqueeProgress.bindLiveEntry(running, "key", 10 + i,
                    "正文", true, 200, false, false, i * 25);
            assertSame(initial, running);
            assertEquals(Math.max(0, 200 - i * 25), running.remainingDelay(i * 25));
        }
        running.save(20f, 0.8f);
        assertSame(running, FocusMarqueeProgress.bindLiveEntry(running, "key", 31,
                "正文", true, 200, false, false, 750));
        assertEquals(20f, running.position(100), 0f);
        assertNotSame(running, FocusMarqueeProgress.bindLiveEntry(running, "key", 32,
                "新正文", true, 200, false, false, 1000));
    }

    @Test public void crossingPostTimeDoesNotCarryPendingRuleRecovery() {
        FocusMarqueeProgress previous = rule(null, "规则结果", true, 0);
        previous.save(50f, 0.25f);
        FocusMarqueeProgress fallback = rule(previous, "内置正文", false, 25);
        FocusMarqueeProgress updated = FocusMarqueeProgress.bindLiveEntry(fallback, "key", 11,
                "内置正文", true, 0, false, true, 45);
        assertEquals(0, updated.remainingDelay(45));
        assertNotSame(previous, FocusMarqueeProgress.bindLiveEntry(updated, "key", 11,
                "规则结果", true, 0, true, true, 46));
    }

    private static FocusMarqueeProgress rule(FocusMarqueeProgress old, String text, boolean matched, long now) {
        return FocusMarqueeProgress.bind(old, "key", 10L, text, true, 0, matched, true, now);
    }

    @Test public void onlyRevalidatedSameRuleCanRecoverBeforeFixedDeadline() {
        FocusMarqueeProgress first = rule(null, "选中字段", true, 0);
        first.save(200f, 0.8f);
        FocusMarqueeProgress fallback = rule(first, "内置", false, 100);
        assertEquals(0f, fallback.position(500), 0f);
        assertEquals(100, fallback.remainingDelay(100));
        fallback = rule(fallback, "内置更新", false, 180);
        assertEquals(20, fallback.remainingDelay(180));
        assertSame(first, rule(fallback, "选中字段", true, 199));
        assertEquals(0.8f, first.fraction(500), 0.0001f);
        assertNotSame(first, rule(fallback, "另一字段", true, 199));
        assertNotSame(first, rule(fallback, "选中字段", true, 200));
        assertNotSame(first, FocusMarqueeProgress.bind(fallback, "key", 11, "选中字段", true, 0, true, true, 190));
    }

    @Test public void revokingRulesDoesNotWaitOrRestorePreviousScroll() {
        FocusMarqueeProgress first = rule(null, "选中字段", true, 0);
        FocusMarqueeProgress off = FocusMarqueeProgress.bind(first, "key", 10, "内置",
                true, 0, false, false, 100);
        assertEquals(0, off.remainingDelay(100));
        assertNotSame(first, rule(off, "选中字段", true, 120));
    }

    @Test public void os4CanReuseEqualSettingsButNeverSkipsNewEntryOrChangedBinding() {
        Object item = new Object(), config = new Object();
        HookSettings old = HookSettings.defaults();
        HookSettings read = HookSettings.defaults();
        assertNotSame(old, read);
        assertTrue(HyperOS4FocusController.canReuseContent(item, item, old, read, config, config, "a", "a"));
        assertFalse(HyperOS4FocusController.canReuseContent(item, new Object(), old, read, config, config, "a", "a"));
        assertFalse(HyperOS4FocusController.canReuseContent(item, item, old, read, config, new Object(), "a", "a"));
        assertFalse(old.sameHostSettings(HookSettings.fromSettings(FocusRestoreSettings.edit()
                .allowFocusClick(!old.allowFocusClick).build())));
        assertFalse(old.sameHostSettings(HookSettings.fromSettings(FocusRestoreSettings.edit()
                .marqueeBounce(!old.marqueeBounce).build())));
        assertFalse(old.sameHostSettings(HookSettings.fromSettings(FocusRestoreSettings.edit()
                .widthDp(244).build())));
    }
}
