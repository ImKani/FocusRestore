/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.os.Handler;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;

import java.util.function.Supplier;

import static io.github.imkani.focusrestore.FocusHookDiagnostics.debug;
import static io.github.imkani.focusrestore.FocusHookDiagnostics.error;

/** 按首显与通知代次安排到期，管理普通通知图标的恢复。 */
final class FocusExpiryCoordinator {
    private final Supplier<HookSettings> settingsSource;
    private final Supplier<Handler> handlerSource;
    private final NotificationEntryIndex entryIndex;
    private final Runnable onLimitChanged;

    FocusExpiryCoordinator(Supplier<HookSettings> settingsSource, Supplier<Handler> handlerSource,
            NotificationEntryIndex entryIndex, Runnable onLimitChanged) {
        this.settingsSource = settingsSource;
        this.handlerSource = handlerSource;
        this.entryIndex = entryIndex;
        this.onLimitChanged = onLimitChanged;
    }

    void clear() { focusDisplayWindows.clear(); }

    void removed(String key, StatusBarNotification notification) {
        focusDisplayWindows.removed(key, notification.getPostTime());
    }

    private final FocusDisplayLedger focusDisplayWindows = new FocusDisplayLedger(SystemClock::elapsedRealtime);

    private final Runnable focusExpiryCheck = this::onExpiry;

    private void onExpiry() {
        updateFocusExpiry();
        if (settingsSource.get().showExpiredFocusIcon) refreshExpiredFocusIcons();
    }

    private ExpiredFocusNotificationIcons expiredFocusIcons;

    private long lastFocusExpiryCheck;

    private long scheduledFocusExpiry = Long.MAX_VALUE;

    void installExpiredFocusIcons(ClassLoader classLoader, HookInstaller hookInstaller, boolean os4) {
        expiredFocusIcons = new ExpiredFocusNotificationIcons(hookInstaller, () -> {
            HookSettings settings = settingsSource.get();
            if (!settings.showExpiredFocusIcon || settings.focusMaxDisplaySeconds <= 0f) return null;
            long now = SystemClock.elapsedRealtime();
            long firstExpiry = focusDisplayWindows.nextExpiryAfter(-1L,
                    pkg -> displayLimitMillis(settings, pkg));
            if (firstExpiry > now) return null;
            return sbn -> focusDisplayWindows.remainingAt(sbn.getKey(), sbn.getPostTime(),
                    displayLimitMillis(settings, sbn.getPackageName()), now) == 0;
        });
        try {
            expiredFocusIcons.install(classLoader, os4);
        } catch (Throwable failure) {
            error("install expired Focus ordinary notification icons", failure);
        }
    }

    boolean isFocusDisplayExpired(FocusData data) {
        return remainingDisplayMillis(data) == 0L;
    }

    /**
     * Milliseconds left in the user's display window, {@link Long#MAX_VALUE} when unlimited and 0
     * once it has passed. The window starts when FocusRestore actually shows the focus, so a
     * notification that already existed when the limit was configured is still shown once instead
     * of being filtered out forever. A new post time (new notification generation) starts a new
     * window; plain content updates do not extend the current one.
     */
    long remainingDisplayMillis(FocusData data) {
        if (data == null || TextUtils.isEmpty(data.key)) return Long.MAX_VALUE;
        long limit = displayLimitMillis(settingsSource.get(), data.packageName);
        if (limit == Long.MAX_VALUE) return limit;
        return focusDisplayWindows.remaining(data.key, displayGeneration(data), limit);
    }

    // OS4 候选已保存通知身份。到期查询只读首显账本，不重解析正文或查询媒体会话。
    long remainingDisplayMillis(String key, long generation, String packageName) {
        long limit = displayLimitMillis(settingsSource.get(), packageName);
        return limit == Long.MAX_VALUE ? limit : focusDisplayWindows.remaining(key, generation, limit);
    }

    /**
     * Whether this app's focus display ignores the configured maximum time. Exempting an app is
     * separate from the focus whitelist: the whitelist decides whether island content becomes a focus
     * notification at all, this decides how long the module lets it stay on the status bar.
     */
    private static long displayLimitMillis(HookSettings settings, String packageName) {
        if (settings == null || settings.focusMaxDisplaySeconds <= 0f
                || (packageName != null && settings.focusTimeoutExemptPackages.contains(packageName))) {
            return Long.MAX_VALUE;
        }
        return Math.max(1L, (long) (settings.focusMaxDisplaySeconds * 1000f));
    }

    /**
     * The notification generation the display window belongs to. Zero when the expanded object is not
     * a StatusBarNotification (the ROM's own ExpandedNotification is not), which is the normal case —
     * requiring a post time there is what used to disable the limit entirely.
     */
    long displayGeneration(FocusData data) {
        if (data == null) return 0L;
        if (data.sbn != null) return data.sbn.getPostTime();
        Object sbn = FocusReflection.notificationEntrySbn(entryIndex.find(data.key));
        return sbn instanceof StatusBarNotification ? ((StatusBarNotification) sbn).getPostTime() : 0L;
    }

    void markFocusDisplayed(FocusData data) {
        if (data == null || displayLimitMillis(settingsSource.get(), data.packageName) == Long.MAX_VALUE) return;
        recordDisplayed(data.key, displayGeneration(data), data.packageName);
    }

    void markFocusDisplayed(String key, long generation, String packageName) {
        if (displayLimitMillis(settingsSource.get(), packageName) == Long.MAX_VALUE) return;
        recordDisplayed(key, generation, packageName);
    }

    private void recordDisplayed(String key, long generation, String packageName) {
        if (focusDisplayWindows.displayed(key, generation, packageName)) {
            scheduleFocusExpiryCheck();
        }
    }

    private void scheduleFocusExpiryCheck() {
        HookSettings settings = settingsSource.get();
        long next = focusDisplayWindows.nextExpiryAfter(lastFocusExpiryCheck,
                pkg -> displayLimitMillis(settings, pkg));
        if (next == scheduledFocusExpiry) return;
        handlerSource.get().removeCallbacks(focusExpiryCheck);
        scheduledFocusExpiry = next;
        if (next != Long.MAX_VALUE) {
            handlerSource.get().postDelayed(focusExpiryCheck, Math.max(0L, next - SystemClock.elapsedRealtime()));
        }
    }

    void updateFocusExpiry() {
        handlerSource.get().removeCallbacks(focusExpiryCheck);
        scheduledFocusExpiry = Long.MAX_VALUE;
        lastFocusExpiryCheck = SystemClock.elapsedRealtime();
        // 最近期限同时覆盖已让位、已手动切走的 Focus，通知列表没有新事件时也会自行更新。
        scheduleFocusExpiryCheck();
        onLimitChanged.run();
    }

    void refreshExpiredFocusIcons() {
        try {
            if (expiredFocusIcons != null && expiredFocusIcons.refresh()) {
                debug("focus display expiry requested native notification list rebuild");
            }
        } catch (Throwable failure) {
            error("rebuild native notification icons after display expiry", failure);
        }
    }
}
