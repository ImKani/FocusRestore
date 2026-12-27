/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.content.Context;
import android.os.Handler;
import android.os.SystemClock;
import android.text.TextUtils;

import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

import static io.github.imkani.focusrestore.FocusHookDiagnostics.error;
import static io.github.imkani.focusrestore.FocusHookDiagnostics.log;

/** 独占配置读取、代次发布与启动重试，并按原序交接配置变更。 */
final class HookSettingsCoordinator {
    private final Object installLock;
    private final Executor executor;
    private final Supplier<Context> contextSource;
    private final Consumer<Context> onContext;
    private final IntSupplier activeMode;
    private final BiConsumer<HookSettings, Change> onChanged;
    private final Runnable onRead;

    HookSettingsCoordinator(Object installLock, Executor executor, Supplier<Context> contextSource,
            Consumer<Context> onContext, IntSupplier activeMode,
            BiConsumer<HookSettings, Change> onChanged, Runnable onRead) {
        this.installLock = installLock;
        this.executor = executor;
        this.contextSource = contextSource;
        this.onContext = onContext;
        this.activeMode = activeMode;
        this.onChanged = onChanged;
        this.onRead = onRead;
    }

    HookSettings current() { return currentSettings; }

    long generation() { return appliedSettingsGeneration; }

    void cancelDeferredSettingsLoad() {
        if (deferredSettingsLoader != null) deferredSettingsLoader.cancel();
    }

    private static final long SETTINGS_REFRESH_INTERVAL_MS = 1000L;
    private static final Object SETTINGS_READ_LOCK = new Object();
    private volatile HookSettings currentSettings = HookSettings.defaults();
    private long lastProviderReadAttemptMs = Long.MIN_VALUE;
    private long settingsReadGeneration;
    private boolean settingsReadQueued;
    private boolean hasSuccessfulProviderSettings;
    private DeferredSettingsLoader deferredSettingsLoader;
    private int providerSettingsState = Integer.MIN_VALUE;
    private volatile long appliedSettingsGeneration;

    static final class Change {
        final boolean mediaContentChanged;
        final boolean hostChanged;
        final boolean swipeChanged;
        final boolean appearanceChanged;
        final boolean marqueeOptimizationChanged;
        final boolean islandConversionChanged;
        final boolean richTextChanged;
        final boolean advancedMaterialChanged;
        final boolean iconSelectionChanged;
        final boolean hideTimeChanged;
        final boolean displayLimitChanged;
        final boolean expiredIconSettingChanged;

        Change(HookSettings previous, HookSettings next) {
            mediaContentChanged = previous.mediaFocusEnabled != next.mediaFocusEnabled
                    || (next.mediaFocusEnabled && (previous.mediaBriefDisplay != next.mediaBriefDisplay
                    || !previous.mediaBriefFields.equals(next.mediaBriefFields)));
            hostChanged = !previous.sameHostSettings(next);
            swipeChanged = previous.focusSwipeEnabled != next.focusSwipeEnabled;
            appearanceChanged = !sameFocusAppearance(previous, next);
            marqueeOptimizationChanged = previous.marqueeUpdateOptimization != next.marqueeUpdateOptimization;
            iconSelectionChanged = !sameFocusIconSelection(previous, next);
            islandConversionChanged = previous.islandCompat != next.islandCompat
                    || previous.islandTextMode != next.islandTextMode
                    || !java.util.Objects.equals(previous.generalSeparator, next.generalSeparator)
                    || !java.util.Objects.equals(previous.sideSeparator, next.sideSeparator)
                    || !previous.islandForcePackages.equals(next.islandForcePackages);
            richTextChanged = previous.islandRichText != next.islandRichText;
            advancedMaterialChanged = previous.advancedMaterialEnabled != next.advancedMaterialEnabled;
            displayLimitChanged = previous.focusMaxDisplaySeconds != next.focusMaxDisplaySeconds
                    || !previous.focusTimeoutExemptPackages.equals(next.focusTimeoutExemptPackages);
            expiredIconSettingChanged = previous.showExpiredFocusIcon != next.showExpiredFocusIcon;
            boolean changed = false;
            for (int kind : new int[]{FocusKind.NORMAL, FocusKind.MEDIA, FocusKind.DEVICE}) {
                changed |= previous.hideTimeForKind(kind) != next.hideTimeForKind(kind);
            }
            hideTimeChanged = changed;
        }
    }

    void startDeferredSettingsLoad(Handler handler, Runnable install) {
        if (deferredSettingsLoader != null || hasSuccessfulProviderSettings) return;
        if (handler == null) return;
        // 启动时 Provider 暂不可用不能使所有业务 Hook 永久缺席；只重读真实配置，不写入默认值。
        deferredSettingsLoader = new DeferredSettingsLoader((task, delayMs) -> {
            if (!handler.postDelayed(task, delayMs)) {
                throw new IllegalStateException("main handler rejected settings retry");
            }
            return () -> handler.removeCallbacks(task);
        }, () -> hasSuccessfulProviderSettings || reloadSettings(true), () -> {
            FocusHookDiagnostics.log("persisted settings became available; installing configured mode hooks");
            install.run();
        }, () -> FocusHookDiagnostics.log("mode hooks deferred settings load stopped (startup window exhausted or retry failed); "
                + "open module settings and check the preceding error, then restart SystemUI or device manually"),
                (stage, failure) -> error(stage, failure));
        deferredSettingsLoader.start();
    }

    boolean reloadSettings(boolean force) {
        synchronized (installLock) {
            long now = SystemClock.elapsedRealtime();
            if (!force && lastProviderReadAttemptMs != Long.MIN_VALUE
                    && now - lastProviderReadAttemptMs < SETTINGS_REFRESH_INTERVAL_MS) {
                return hasSuccessfulProviderSettings;
            }
            lastProviderReadAttemptMs = now;
            if (!force && settingsReadQueued) return hasSuccessfulProviderSettings;
            final long generation = ++settingsReadGeneration;
            if (force) {
                synchronized (SETTINGS_READ_LOCK) {
                    return readProviderSettings(generation);
                }
            }
            settingsReadQueued = true;
            executor.execute(() -> {
                try {
                    synchronized (SETTINGS_READ_LOCK) {
                        readProviderSettings(generation);
                    }
                } finally {
                    synchronized (installLock) {
                        settingsReadQueued = false;
                    }
                }
            });
            return hasSuccessfulProviderSettings;
        }
    }

    private boolean readProviderSettings(long generation) {
        try {
            Context context = contextSource.get();
            if (context == null) {
                Object currentApplication = FocusReflection.callStaticMethod(
                        Class.forName("android.app.ActivityThread"), "currentApplication");
                if (currentApplication instanceof Context) {
                    Context application = (Context) currentApplication;
                    Context applicationContext = application.getApplicationContext();
                    context = applicationContext != null ? applicationContext : application;
                    onContext.accept(context);
                }
            }
            if (context == null) {
                logProviderSettingsState(false, "application context unavailable");
                return false;
            }
            long[] readGeneration = {0L};
            HookSettings next = HookSettingsReader.read(context, value -> readGeneration[0] = value);
            if (next == null) {
                logProviderSettingsState(false, "provider query returned no settings");
                return false;
            }
            Change change;
            synchronized (installLock) {
                if (generation != settingsReadGeneration) return false;
                change = new Change(currentSettings, next);
                currentSettings = next;
                NativeFocusAppearance.setAdvancedMaterialEnabled(next.advancedMaterialEnabled);
                appliedSettingsGeneration = readGeneration[0];
                int mode = activeMode.getAsInt();
                if (mode != 0 && next.hookMode != mode) {
                    FocusHookDiagnostics.log("hook mode change saved configuredMode=OS" + next.hookMode
                            + " installedMode=OS" + mode
                            + "; restart SystemUI or device to apply");
                }
            }
            onChanged.accept(next, change);
            hasSuccessfulProviderSettings = true;
            logProviderSettingsState(true, null);
            onRead.run();
            return true;
        } catch (Throwable t) {
            logProviderSettingsState(false, t.getClass().getSimpleName());
            error("readProviderSettings", t);
            return false;
        }
    }

    static boolean sameFocusIconSelection(HookSettings first, HookSettings second) {
        return first.autoFallbackSmallIcon == second.autoFallbackSmallIcon
                && first.skipUnadaptedColorSmallIcon == second.skipUnadaptedColorSmallIcon
                && first.adaptiveSmallIconCoverage == second.adaptiveSmallIconCoverage
                && first.adaptiveSmallIconRadius == second.adaptiveSmallIconRadius
                && first.iconDominantColorPercent == second.iconDominantColorPercent
                && first.focusIconPriority == second.focusIconPriority
                && first.tintIslandIcon == second.tintIslandIcon;
    }

    static boolean sameFocusAppearance(HookSettings first, HookSettings second) {
        return sameFocusIconSelection(first, second)
                && first.focusIconSizeDp == second.focusIconSizeDp
                && first.adaptiveFocusWidth == second.adaptiveFocusWidth
                && first.focusIconTextGapDp == second.focusIconTextGapDp
                && first.showFocusDivider == second.showFocusDivider
                && first.focusDividerStartDp == second.focusDividerStartDp
                && first.focusDividerEndDp == second.focusDividerEndDp
                && first.focusDividerWidthDp == second.focusDividerWidthDp
                && first.focusDividerStyle == second.focusDividerStyle;
    }

    private void logProviderSettingsState(boolean available, String reason) {
        int state = available ? 1 : hasSuccessfulProviderSettings ? 0 : -1;
        if (providerSettingsState == state) return;
        providerSettingsState = state;
        if (available) {
            FocusHookDiagnostics.log("provider settings updated: " + currentSettings.describe());
        } else {
            FocusHookDiagnostics.log("provider settings unavailable: "
                    + (hasSuccessfulProviderSettings ? "keeping cached settings" : "using defaults")
                    + (TextUtils.isEmpty(reason) ? "" : " (" + reason + ")"));
        }
    }
}
