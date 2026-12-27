/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.graphics.Rect;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.view.View;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.function.Predicate;
import java.util.HashMap;
import java.util.Map;

import static io.github.imkani.focusrestore.FocusHookDiagnostics.error;
import static io.github.imkani.focusrestore.FocusReflection.booleanFieldOr;
import static io.github.imkani.focusrestore.FocusReflection.fieldOrNull;

/** 管理 OS3 手动焦点队列、用户和控制器代次，以及临时 ROM 选择表。 */
final class OS3SwipeCoordinator {
    private final HookSettingsCoordinator settingsCoordinator;
    private final OS3BeanBinding beans;
    private final OS3PromptBinding promptBinding;
    private final OS3ClockController clockController;
    private final FocusExpiryCoordinator expiry;
    private final MediaFocusCoordinator media;
    private final NotificationEntryIndex entryIndex;
    private final FocusActionRouter actions;
    private final Predicate<Object> entryAllowed;

    OS3SwipeCoordinator(HookSettingsCoordinator settingsCoordinator, OS3BeanBinding beans,
            OS3PromptBinding promptBinding, OS3ClockController clockController, FocusExpiryCoordinator expiry,
            MediaFocusCoordinator media, NotificationEntryIndex entryIndex, FocusActionRouter actions,
            Predicate<Object> entryAllowed) {
        this.settingsCoordinator = settingsCoordinator;
        this.beans = beans;
        this.promptBinding = promptBinding;
        this.clockController = clockController;
        this.expiry = expiry;
        this.media = media;
        this.entryIndex = entryIndex;
        this.actions = actions;
        this.entryAllowed = entryAllowed;
    }

    boolean manual() { return os3SwipeSelection.manual(); }

    String selected() { return os3SwipeSelection.selected(); }

    boolean allows(String key) { return os3SwipeSelection.allows(key); }

    void onNotificationRemoved(String key) { os3SwipeSelection.remove(key); }

    void onSettingChanged() {
        os3SwipeSelection.clear();
        Object owner = os3SwipeOwner.get();
        if (owner != null) {
            try { FocusReflection.callMethod(owner, "update", 0); }
            catch (Throwable failure) { error("OS3 swipe setting refresh", failure); }
        }
    }

    private final FocusSwipeSelection os3SwipeSelection = new FocusSwipeSelection();

    private final ThreadLocal<OS3SwipeScope> os3SwipeScope = new ThreadLocal<>();

    private WeakReference<Object> os3SwipeOwner = new WeakReference<>(null);

    private int os3SwipeUser = Integer.MIN_VALUE;

    /**
     * OS3 接口来源：用户 APK MCP，SystemUI 16.03.251211.r，
     * FocusedNotifPromptController.update/getBeanMap/shouldShow；版权所有者小米，私有协议许可未确认。
     * update 从 getBeanMap 的快照选择候选；独立提供仅本轮选择用的副本，原始通知和 bean 表保留。
     */
    void hookOS3SwipeSelection(ClassLoader classLoader, HookInstaller hookInstaller) {
        try {
            Class<?> controller = FocusReflection.findClass(classLoader,
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptController");
            hookInstaller.exact(controller, "getBeanMap", int.class, new FocusHookCallback() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    OS3SwipeScope scope = os3SwipeScope.get();
                    if (scope != null && scope.owner == param.thisObject
                            && scope.user == (Integer) param.args[0] && scope.selection != null) {
                        param.setResult(scope.selection);
                    }
                }
            });
            // 先于媒体让位取得完整候选，after 最后释放，避免临时表泄漏到下一轮 ROM 更新。
            hookInstaller.allMethods(controller, "update", new FocusHookCallback(1000) {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    OS3SwipeScope previous = os3SwipeScope.get();
                    param.setObjectExtra("focusRestoreSwipePrevious", previous);
                    os3SwipeScope.remove();
                    try {
                        if (!settingsCoordinator.current().focusSwipeEnabled) {
                            os3SwipeSelection.clear();
                            return;
                        }
                        Object user = fieldOrNull(param.thisObject, "mCurrentUserId");
                        int userId = user instanceof Integer ? (Integer) user : 0;
                        if (os3SwipeOwner.get() != param.thisObject || os3SwipeUser != userId) {
                            os3SwipeSelection.clear();
                            os3SwipeOwner = new WeakReference<>(param.thisObject);
                            os3SwipeUser = userId;
                        }
                        Object raw = currentPromptBeanMap(param.thisObject);
                        if (!(raw instanceof Map)) return;
                        Map<?, ?> map = (Map<?, ?>) raw;
                        syncOS3SwipeSelection(map, param.thisObject);
                        HashMap<Object, Object> selected = null;
                        if (os3SwipeSelection.manual()) {
                            selected = new HashMap<>();
                            for (Map.Entry<?, ?> entry : map.entrySet()) {
                                FocusData data = beans.inspectBean(entry.getValue());
                                if (data != null && os3SwipeSelection.allows(data.key)
                                        && !expiry.isFocusDisplayExpired(data)) {
                                    selected.put(entry.getKey(), entry.getValue());
                                } else {
                                    // ROM 原 update 会清全表的 prompting 标记；隐藏候选留在真实表中，
                                    // 因此副本筛选时也清它的旧标记，避免通知图标仍认为旧焦点在显示。
                                    Object expanded = fieldOrNull(entry.getValue(), "sbn");
                                    if (expanded != null) FocusReflection.setBooleanField(expanded, "statusBarPrompting", false);
                                }
                            }
                        }
                        os3SwipeScope.set(new OS3SwipeScope(param.thisObject, userId, selected));
                    } catch (Throwable failure) {
                        os3SwipeSelection.clear();
                        error("OS3 swipe selection snapshot; using ROM candidates", failure);
                    }
                }
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    os3SwipeScope.remove();
                    try {
                        if (settingsCoordinator.current().focusSwipeEnabled && !param.hasThrowable()
                                && !os3SwipeSelection.manual()) {
                            Object map = currentPromptBeanMap(param.thisObject);
                            if (map instanceof Map) syncOS3SwipeSelection((Map<?, ?>) map, param.thisObject);
                        }
                    } catch (Throwable failure) {
                        os3SwipeSelection.clear();
                        error("OS3 swipe selection completion", failure);
                    } finally {
                        OS3SwipeScope previous = (OS3SwipeScope) param.getObjectExtra("focusRestoreSwipePrevious");
                        if (previous != null) os3SwipeScope.set(previous);
                    }
                }
            });
            FocusHookDiagnostics.log("OS3 focus swipe selection=hooked notificationMapRetained=true");
        } catch (Throwable failure) { error("hookOS3SwipeSelection", failure); }
    }

    private void syncOS3SwipeSelection(Map<?, ?> map, Object controller) {
        ArrayList<String> keys = new ArrayList<>();
        for (Object bean : map.values()) {
            FocusData data = beans.inspectBean(bean);
            if (data == null || TextUtils.isEmpty(data.key) || expiry.isFocusDisplayExpired(data)) continue;
            if (data.mediaContent != null && !media.isActive(data.key)) continue;
            keys.add(data.key);
        }
        // 当前项仍由 ROM 自动选；其他项固定排序，内容更新不重排手动隐藏队列。
        Collections.sort(keys);
        FocusData current = beans.inspectBean(fieldOrNull(controller, "mCurrentNotifBean"));
        String automatic = current != null && keys.contains(current.key) ? current.key
                : keys.isEmpty() ? null : keys.get(0);
        os3SwipeSelection.reconcile(keys, automatic);
    }

    private static final class OS3SwipeScope {
        final Object owner;
        final int user;
        final HashMap<Object, Object> selection;
        OS3SwipeScope(Object owner, int user, HashMap<Object, Object> selection) {
            this.owner = owner;
            this.user = user;
            this.selection = selection;
        }
    }

    FocusSwipeTouchHandler.Target captureOS3Swipe(View root, Rect bounds) {
        if (!settingsCoordinator.current().focusSwipeEnabled) return null;
        Object controller = os3SwipeOwner.get();
        if (controller == null || !os3SwipeSelection.hasCandidates()
                || booleanFieldOr(controller, "mNotificationPanelExpand", false)
                || booleanFieldOr(controller, "mControlPanelExpand", false)) return null;
        View prompt = null;
        for (View candidate : promptBinding.promptViewsSnapshot()) {
            View ancestor = candidate;
            while (ancestor != null && ancestor != root) {
                Object parent = ancestor.getParent();
                ancestor = parent instanceof View ? (View) parent : null;
            }
            if (ancestor == root) { prompt = candidate; break; }
        }
        if (prompt == null) return null;
        final View pressedPrompt = prompt;
        final long revision = os3SwipeSelection.revision();
        final String key;
        final Object entry;
        final long stamp;
        if (os3SwipeSelection.manual() && os3SwipeSelection.selected() == null) {
            key = null; entry = null; stamp = -1L;
        } else {
            FocusData data = beans.inspectBean(fieldOrNull(prompt, "mData"));
            if (data == null || !TextUtils.equals(data.key, os3SwipeSelection.selected())) return null;
            key = data.key;
            entry = entryIndex.find(key);
            Object sbn = FocusReflection.notificationEntrySbn(entry);
            if (!(sbn instanceof StatusBarNotification)) return null;
            stamp = ((StatusBarNotification) sbn).getPostTime();
            Rect contentBounds = new Rect();
            Object content = fieldOrNull(prompt, "mContent");
            Object icon = fieldOrNull(prompt, "mIcon");
            if (content instanceof View) ((View) content).getGlobalVisibleRect(contentBounds);
            Rect iconBounds = new Rect();
            if (icon instanceof View && ((View) icon).getGlobalVisibleRect(iconBounds)) contentBounds.union(iconBounds);
            if (contentBounds.isEmpty()) return null;
            bounds.set(contentBounds);
        }
        return new FocusSwipeTouchHandler.Target() {
            @Override public boolean current() {
                if (!settingsCoordinator.current().focusSwipeEnabled || os3SwipeOwner.get() != controller
                        || revision != os3SwipeSelection.revision()
                        || !pressedPrompt.isAttachedToWindow()) return false;
                FocusLongPressGesture longPress = actions.promptLongPressGesture(pressedPrompt);
                if (longPress != null && longPress.consumed()) return false;
                if (key == null) return os3SwipeSelection.selected() == null;
                FocusData current = beans.inspectBean(fieldOrNull(pressedPrompt, "mData"));
                                Object sbn = FocusReflection.notificationEntrySbn(entry);
                return entryIndex.matches(key, entry) && current != null
                        && TextUtils.equals(key, current.key) && !expiry.isFocusDisplayExpired(current)
                        && entryAllowed.test(entry)
                        && sbn instanceof StatusBarNotification
                        && ((StatusBarNotification) sbn).getPostTime() == stamp;
            }
            @Override public void swipe(boolean towardsEnd) {
                if (!current() || !os3SwipeSelection.swipe(towardsEnd, revision)) return;
                FocusBannerController banner = actions.currentBanner();
                if (banner != null) banner.dismiss("focus-swiped");
                FocusHookDiagnostics.log("OS3 focus swipe direction=" + (towardsEnd ? "right" : "left")
                        + " from=" + key + " to=" + os3SwipeSelection.selected()
                        + " notificationRetained=true");
                try { FocusReflection.callMethod(controller, "update", 0); }
                catch (Throwable failure) {
                    os3SwipeSelection.clear();
                    error("OS3 focus swipe update; restoring ROM selection", failure);
                    try { FocusReflection.callMethod(controller, "update", 0); }
                    catch (Throwable restoreFailure) { error("OS3 focus swipe restore", restoreFailure); }
                }
            }
        };
    }

    FocusQueueAccessibility.Target captureOS3Accessibility(View view) {
        boolean prompt = false;
        for (View candidate : promptBinding.promptViewsSnapshot()) if (candidate == view) { prompt = true; break; }
        if (!prompt && os3SwipeSelection.manual() && os3SwipeSelection.selected() == null) {
            prompt = clockController.ownsClockView(view);
        }
        if (!prompt || !view.isShown()) return null;
        FocusSwipeTouchHandler.Target swipe = captureOS3Swipe(view.getRootView(), new Rect());
        if (swipe == null) return null;
        final Object owner = os3SwipeOwner.get();
        final long revision = os3SwipeSelection.revision();
        return new FocusQueueAccessibility.Target() {
            @Override public boolean current() { return swipe.current(); }
            @Override public void swipe(boolean previous) { swipe.swipe(previous); }
            @Override public String description() { return os3SwipeSelection.positionDescription(); }
            @Override public void automatic() {
                if (!current() || !os3SwipeSelection.automatic(revision)) return;
                FocusBannerController banner = actions.currentBanner();
                if (banner != null) banner.dismiss("queue-automatic");
                try { FocusReflection.callMethod(owner, "update", 0); }
                catch (Throwable failure) { error("OS3 accessible automatic selection", failure); }
            }
        };
    }

    static Object currentPromptBeanMap(Object promptController) {
        if (promptController == null) return null;
        try {
            Object userIdValue = fieldOrNull(promptController, "mCurrentUserId");
            int userId = userIdValue instanceof Integer ? (Integer) userIdValue : 0;
            return FocusReflection.callMethod(promptController, "getBeanMap", userId);
        } catch (Throwable throwable) {
            return null;
        }
    }
}
