/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.os.Handler;
import android.view.View;

import java.util.ArrayList;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.Map;
import java.util.WeakHashMap;

import static io.github.imkani.focusrestore.FocusHookDiagnostics.debug;
import static io.github.imkani.focusrestore.FocusHookDiagnostics.error;
import static io.github.imkani.focusrestore.FocusReflection.fieldOrNull;

/** OS3 时间区显隐的原生接线、主线程刷新与恢复。 */
final class OS3ClockController {
    private final HookInstaller hookInstaller;
    private final HookSettingsCoordinator settingsCoordinator;
    private final Supplier<Handler> handler;
    private final Supplier<Object> promptController;
    private final OS3BeanBinding beans;
    private final Predicate<FocusData> mediaFocus;

    OS3ClockController(HookInstaller hookInstaller, HookSettingsCoordinator settingsCoordinator,
            Supplier<Handler> handler, Supplier<Object> promptController,
            OS3BeanBinding beans, Predicate<FocusData> mediaFocus) {
        this.hookInstaller = hookInstaller;
        this.settingsCoordinator = settingsCoordinator;
        this.handler = handler;
        this.promptController = promptController;
        this.beans = beans;
        this.mediaFocus = mediaFocus;
    }

    boolean ownsClockView(View view) {
        for (Object fragment : new ArrayList<>(os3ClockVisibility.keySet())) {
            if (os3TimeView(fragment, 0) == view) return true;
        }
        return false;
    }

    /**
     * OS3 隐藏时间要一并隐藏的视图字段：时钟正文、时钟座位（占位）与焦点分隔线。
     * ROM 自身的 hideClock 正是同时处理这三者，只藏 mClockView 会留下占位和分隔线。
     */
    private static final String[] OS3_TIME_VIEW_FIELDS = {"mClockView", "mClockSeat", "mFocusedNotLine"};

    /** 主线程拥有；状态不反向持有 Fragment，重建后不继承旧视图的隐藏快照。 */
    private final Map<Object, OS3ClockVisibility> os3ClockVisibility = new WeakHashMap<>();

    private boolean os3ClockRefreshQueued;

    /**
     * 锁屏/解锁或状态栏重建时 ROM 会重新 showClock，而焦点仍在显示；此时把时钟/座位/
     * 分隔线再次隐藏。焦点已隐藏时不拦截，让 ROM 正常恢复。
     */
    void hookOS3ClockShowGuard(Class<?> fragment) {
        try {
            hookInstaller.exact(fragment, "showClock", boolean.class,
                    new FocusHookCallback() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.hasThrowable()) return;
                            // 不依赖上一次类型缓存；解锁或切媒体时按当前 Fragment/bean 判定。
                            if (shouldHideOS3Clock(param.thisObject)) {
                                updateOS3ClockVisibility(param.thisObject);
                            } else {
                                os3ClockState(param.thisObject);
                            }
                        }
                    });
        } catch (Throwable t) {
            error("hookOS3ClockShowGuard", t);
        }
    }

    private boolean shouldHideOS3Clock(Object fragment) {
        return Boolean.TRUE.equals(fieldOrNull(fragment, "mIsFocusedNotifPromptViewShowing"))
                && settingsCoordinator.current().hideTimeForKind(os3FocusKind());
    }

    private OS3ClockVisibility os3ClockState(Object fragment) {
        OS3ClockVisibility state = os3ClockVisibility.get(fragment);
        if (state == null) {
            state = new OS3ClockVisibility();
            os3ClockVisibility.put(fragment, state);
        }
        return state;
    }

    void scheduleOS3ClockRefresh() {
        if (handler.get() == null || os3ClockRefreshQueued) return;
        os3ClockRefreshQueued = true;
        handler.get().post(() -> {
            os3ClockRefreshQueued = false;
            for (Object fragment : new ArrayList<>(os3ClockVisibility.keySet())) {
                View clock = os3TimeView(fragment, 0);
                // 排队期间销毁的视图不复活；新 Fragment 由自己的回调注册。
                if (clock != null && clock.isAttachedToWindow()) updateOS3ClockVisibility(fragment);
            }
        });
    }

    /**
     * 接口来源：作者提供的只读 APK 样本，小米 SystemUI
     * 16.03.251211.r，MiuiCollapsedStatusBarFragment.updateStatusBarVisibilities/showClock/
     * hideClock 和 MiuiClock.updateClockVisibility。具体实现许可证未确认，仅按接口独立实现。
     * mLastModifiedVisibility.showClock 已包含锁屏、禁用标志与设备布局策略；恢复时不得强制显示。
     */
    void updateOS3ClockVisibility(final Object fragment) {
        final boolean hide = shouldHideOS3Clock(fragment);
        try {
            boolean changed = os3ClockState(fragment).update(hide, new OS3ClockVisibility.Host() {
                @Override public boolean nativeClockShown() {
                    Object model = FocusReflection.getObjectField(fragment, "mLastModifiedVisibility");
                    return FocusReflection.getBooleanField(model, "showClock");
                }
                @Override public void hideForFocus() { hideOS3TimeViews(fragment); }
                @Override public void showNativeClock() {
                    restoreOS3NativeClock(fragment, true);
                }
                @Override public void hideNativeClock() {
                    restoreOS3NativeClock(fragment, false);
                }
                @Override public void reconcileClockVisibility() {
                    View clock = os3TimeView(fragment, 0);
                    if (clock == null) throw new IllegalStateException("OS3 clock view missing");
                    FocusReflection.callMethod(clock, "updateClockVisibility");
                }
            });
            if (changed) {
                View clock = os3TimeView(fragment, 0);
                debug("OS3 hide-time applied kind=" + os3FocusKind() + " hide=" + hide
                        + " visibility=" + (clock == null ? "missing" : clock.getVisibility())
                        + " alpha=" + (clock == null ? "missing" : clock.getAlpha()));
            }
        } catch (Throwable failure) {
            // 接口失败保留接管标志供后续重试，不回放旧快照或强行显示锁屏时钟。
            error("OS3 hide-time apply hide=" + hide, failure);
        }
    }

    private void restoreOS3NativeClock(Object fragment, boolean show) {
        boolean customAnimation = FocusReflection.getBooleanField(fragment, "mUseCustomizedAnim");
        try {
            // ROM 即使 animate=false，仍会因 mUseCustomizedAnim=true 启动透明度动画。
            // 这里只撤销模块覆盖，不延续焦点进出场动画，避免恢复后旧动画又写回透明状态。
            FocusReflection.setBooleanField(fragment, "mUseCustomizedAnim", false);
            FocusReflection.callMethod(fragment, show ? "showClock" : "hideClock", false);
        } finally {
            FocusReflection.setBooleanField(fragment, "mUseCustomizedAnim", customAnimation);
        }
    }

    private static View os3TimeView(Object fragment, int index) {
        Object value = fieldOrNull(fragment, OS3_TIME_VIEW_FIELDS[index]);
        return value instanceof View ? (View) value : null;
    }

    private void hideOS3TimeViews(Object fragment) {
        for (int index = 0; index < OS3_TIME_VIEW_FIELDS.length; index++) {
            View view = os3TimeView(fragment, index);
            if (view == null) continue;
            cancelOS3TimeAnimation(view);
            view.setVisibility(View.GONE);
        }
    }

    /**
     * ROM 的 showClock 先 cancel ViewPropertyAnimator 再改值；模块若直接改值，
     * 正在跑的 alpha/translation 动画会继续覆盖，表现为时钟先偏移再抖回原位。
     */
    private static void cancelOS3TimeAnimation(View view) {
        try {
            view.animate().cancel();
        } catch (Throwable ignored) {
            // 动画取消失败不应影响可见性恢复。
        }
    }

    /** 当前焦点来源分类：媒体/设备/普通。 */
    private int os3FocusKind() {
        Object controller = promptController.get();
        if (controller == null) return FocusKind.NORMAL;
        try {
            Object bean = fieldOrNull(controller, "mCurrentNotifBean");
            FocusData data = bean == null ? null : beans.inspectBean(bean);
            if (data == null) return FocusKind.NORMAL;
            if (mediaFocus.test(data)) return FocusKind.MEDIA;
            if (DeviceFocusHooks.isConstructedDeviceFocusNotification(data)) return FocusKind.DEVICE;
            return FocusKind.NORMAL;
        } catch (Throwable t) {
            return FocusKind.NORMAL;
        }
    }
}
