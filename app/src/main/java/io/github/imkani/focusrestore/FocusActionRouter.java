/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.animation.ValueAnimator;
import android.app.ActivityOptions;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

import static io.github.imkani.focusrestore.FocusHookDiagnostics.debug;
import static io.github.imkani.focusrestore.FocusHookDiagnostics.error;
import static io.github.imkani.focusrestore.FocusHookDiagnostics.focusExtrasInventory;
import static io.github.imkani.focusrestore.FocusHookDiagnostics.log;
import static io.github.imkani.focusrestore.FocusReflection.fieldOrNull;

/** 处理焦点短按、长按、通知行、媒体动作和原生横幅及小窗连接。 */
final class FocusActionRouter {
    interface MediaCast { boolean open(String key, View anchor); }

    private final Object actionLock;
    private final HookInstaller hookInstaller;
    private final HookSettingsCoordinator settingsCoordinator;
    private final NotificationEntryIndex entryIndex;
    private final Supplier<OS3PromptBinding> promptBinding;
    private final OS3BeanBinding beans;
    private final OS3PromptLayout layout;
    private final Supplier<ClassLoader> loader;
    private final Supplier<Context> context;
    private final Supplier<Handler> handler;
    private final IntSupplier mode;
    private final Function<Object, FocusData> readNotification;
    private final Predicate<Object> entryAllowed;
    private final Predicate<FocusData> mediaFocus;
    private final MediaCast mediaCast;

    FocusActionRouter(Object actionLock, HookInstaller hookInstaller, HookSettingsCoordinator settingsCoordinator,
            NotificationEntryIndex entryIndex, Supplier<OS3PromptBinding> promptBinding, OS3BeanBinding beans, OS3PromptLayout layout,
            Supplier<ClassLoader> loader, Supplier<Context> context, Supplier<Handler> handler, IntSupplier mode,
            Function<Object, FocusData> readNotification, Predicate<Object> entryAllowed,
            Predicate<FocusData> mediaFocus, MediaCast mediaCast) {
        this.actionLock = actionLock;
        this.hookInstaller = hookInstaller;
        this.settingsCoordinator = settingsCoordinator;
        this.entryIndex = entryIndex;
        this.promptBinding = promptBinding;
        this.beans = beans;
        this.layout = layout;
        this.loader = loader;
        this.context = context;
        this.handler = handler;
        this.mode = mode;
        this.readNotification = readNotification;
        this.entryAllowed = entryAllowed;
        this.mediaFocus = mediaFocus;
        this.mediaCast = mediaCast;
    }

    FocusBannerController currentBanner() { return bannerController; }

    void onSourceRemoved(String key, StatusBarNotification removed) {
        if (nativeBannerRenderer != null) nativeBannerRenderer.onNotificationRemoved(key, removed);
    }

    private static final long CONVERTED_KEY_TTL_MS = 10L * 60L * 1000L;

    private static final int MAX_CONVERTED_KEYS = 128;

    private volatile ClassLoader islandMiniWindowPluginLoader;

    private volatile FocusBannerController bannerController;

    private NativeFocusTemplateRenderer nativeBannerRenderer;

    /** 长按成立后同一次手势内的短按抑制；只有 OS3 提示视图需要，见 hookOS3TouchEntry。 */
    private final FocusShortPressSuppression suppression = new FocusShortPressSuppression();

    private final LinkedHashMap<String, Long> convertedNotificationKeys =
            new LinkedHashMap<>(16, 0.75f, true);

    void hookNativeBannerPlugin(Consumer<ClassLoader> onIslandLoader,
            Runnable cancelDevicePoster, Runnable resetIslandSuppression) {
        try {
            nativeBannerRenderer = new NativeFocusTemplateRenderer(
                    new NativeFocusTemplateRenderer.Logger() {
                        @Override public void log(String message) {
                            FocusHookDiagnostics.log(message);
                        }
                        @Override public void error(String stage, Throwable throwable) {
                            FocusHookDiagnostics.error(stage, throwable);
                        }
                        @Override public void debug(String message) {
                            FocusHookDiagnostics.debug(message);
                        }
                    }, () -> {
                        FocusBannerController controller = bannerController;
                        if (controller != null) controller.onNativeSourceChanged();
                    }, key -> {
                        Object entry = entryIndex.find(key);
                        Object row = fieldOrNull(entry, "row");
                        return row instanceof View ? (View) row : null;
                    });
            new NativeFocusPluginDiscovery(new NativeFocusPluginDiscovery.Listener() {
                @Override public void onLoader(ClassLoader loader) {
                    islandMiniWindowPluginLoader = loader;
                    nativeBannerRenderer.install(loader);
                    onIslandLoader.accept(loader);
                }
                @Override public void onUnloaded(ClassLoader loader) {
                    if (islandMiniWindowPluginLoader == loader) islandMiniWindowPluginLoader = null;
                    FocusBannerController controller = bannerController;
                    if (controller != null) controller.dismiss("native-plugin-unloaded");
                    // 构造的焦点通知是真实通知，插件卸载后不该继续留在通知栏。
                    cancelDevicePoster.run();
                    nativeBannerRenderer.onPluginDisconnected(loader);
                    resetIslandSuppression.run();
                }
                @Override public void log(String message) {
                    FocusHookDiagnostics.log(message);
                }
                @Override public void error(String stage, Throwable throwable) {
                    FocusHookDiagnostics.error(stage, throwable);
                }
            }).install(loader.get());
        } catch (Throwable throwable) {
            error("native banner plugin discovery", throwable);
        }
    }

    /**
     * 在 OS3 提示视图唯一可用的手势入口上做三件事：短按抑制、点击命中诊断，以及入口归因。
     *
     * <p>拦截点选 {@code handleTouchEvent} 的依据是 0.37.5/0.37.6/0.37.7 三轮真机日志：它每次都正常
     * 命中，而挂在 {@code onFocusNotifPromptClicked} 上的钩子（抑制与"屏蔽已转换焦点点击"）在该 ROM 上
     * 一次都没有执行；0.37.8 把安装方式换成 {@code hookMethod} 后仍然不执行，因此点击判定只能改在
     * 这个已验证可用的入口上做。
     *
     * <p>点击命中诊断读 ROM 自己的 {@code mShouldPerformClick}：它就是 ROM 在 {@code ACTION_UP} 分支
     * 用来决定是否调用 {@code onFocusNotifPromptClicked} 的那个字段（DOWN 分支按命中范围置位）。
     *
     * <p>0.37.11 补齐几何证据：只报 {@code shouldPerformClick=false} 无法区分"手指落在胶囊命中范围外"
     * 和"点中胶囊但 ROM 判定不点"，早期日志里连续出现的 false（上一轮记录为 31 次）就是卡在这一点。
     * 因此抬手诊断同时输出本次手势的按下坐标、抬手位移、胶囊当前的全局可见矩形，以及 ROM 自己的
     * {@code mRect}（该字段用途未确认，只原样输出，不复刻 ROM 的矩形判定）。
     *
     * <p>{@code onFocusNotifPromptClicked} 是类内声明的 final 方法，只由 {@code handleTouchEvent}、
     * {@code ExternalSyntheticLambda4.onClick} 与 {@code MiuiStatusBarHoverHelper.onGenericMotion}
     * 调用；{@code handleTouchEvent} 不经过 {@code dispatchTouchEvent}，所以在它自己身上拦。
     */
    void hookOS3TouchEntry() {
        try {
            Class<?> promptView = FocusReflection.findClass(loader.get(),
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptView");
            if (promptView == null) {
                FocusHookDiagnostics.log("OS3 touch entry skipped: FocusedNotifPromptView missing");
                return;
            }
            // 命中诊断所需的 ROM 字段：取不到时只跳过诊断，不影响下面的手势与抑制。
            java.lang.reflect.Field shouldPerformClick = FocusReflection.findField(
                    promptView, "mShouldPerformClick");
            // mRect 是同类的 final Rect（类内另有 mNeedUpdateRect 标记），用途未确认，只用于诊断输出。
            java.lang.reflect.Field promptRect = FocusReflection.findField(promptView, "mRect");
            // handleTouchEvent 只在该视图所属的 UI 线程手势流程里执行，按下坐标用一个局部数组跨
            // DOWN/UP 传递就够了，不需要同步。
            final float[] downRaw = new float[2];
            final boolean[] downSeen = new boolean[1];
            hookInstaller.method(promptView.getDeclaredMethod("handleTouchEvent",
                            MotionEvent.class), new FocusHookCallback() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            MotionEvent event = param.args != null && param.args.length > 0
                                    && param.args[0] instanceof MotionEvent
                                    ? (MotionEvent) param.args[0] : null;
                            if (event == null) return;
                            int action = event.getActionMasked();
                            if (action == MotionEvent.ACTION_DOWN) {
                                downRaw[0] = event.getRawX();
                                downRaw[1] = event.getRawY();
                                downSeen[0] = true;
                            }
                            boolean gestureEnded = action == MotionEvent.ACTION_UP
                                    || action == MotionEvent.ACTION_CANCEL;
                            // 长按成立后的抬手：整方法置空返回，跳过 ROM 的短按判定。该方法只改
                            // mShouldPerformClick 与矩形缓存，跳过不会留下跨手势脏状态；下一次按下的
                            // ACTION_DOWN 会重新按命中测试置位。
                            if (suppression.consume()) {
                                param.setResult(null);
                                FocusHookDiagnostics.log("OS3 short press suppressed within long press gesture action=" + action);
                            }
                            // 长按已提示但那次抬手没走到这里（例如取消分支）时复位，避免标记跨手势泄漏。
                            if (gestureEnded) {
                                suppression.clear();
                            }
                            // 只在抬手时打一条命中诊断，避免按住期间被 MOVE 刷屏。除了 ROM 自己的
                            // mShouldPerformClick，还输出按下坐标、位移与两个矩形，让 false 能归因到
                            // "落在命中范围外"还是"点中但不点"。三个点击设置项一并输出：配置快照只在
                            // 进程启动/配置变更时打印，核对"当时走了哪个分支"不必再回头翻进程启动日志。
                            if (action == MotionEvent.ACTION_UP) {
                                String downSummary = downSeen[0]
                                        ? " downX=" + Math.round(downRaw[0])
                                                + " downY=" + Math.round(downRaw[1])
                                                + " dx=" + Math.round(Math.abs(event.getRawX() - downRaw[0]))
                                                + " dy=" + Math.round(Math.abs(event.getRawY() - downRaw[1]))
                                        : " down=none";
                                debug("OS3 probe touch-up shouldPerformClick="
                                        + readBoolean(shouldPerformClick, param.thisObject)
                                        + " rawX=" + Math.round(event.getRawX())
                                        + " rawY=" + Math.round(event.getRawY())
                                        + downSummary
                                        + " prompt=" + visibleRectSummary(param.thisObject instanceof View
                                                ? (View) param.thisObject : null)
                                        + " romRect=" + readRectSummary(promptRect, param.thisObject)
                                        + " suppressed=" + (param.getResult() != null)
                                        + " suppressionArmed=" + suppression.armed()
                                        + " " + clickSettingsSummary());
                            }
                            // 本次手势已经结束，按下坐标不再代表后续事件。
                            if (gestureEnded) {
                                downSeen[0] = false;
                            }
                        }
                    });
            FocusHookDiagnostics.log("OS3 touch entry hooked; short press gated at the gesture entry");
        } catch (Throwable throwable) {
            error("hookOS3TouchEntry", throwable);
        }
    }

    /**
     * 生成"谁调用了这个 ROM 入口"的短指纹。
     *
     * <p>只取栈顶上方几帧：{@code handleTouchEvent} 的正常调用方是
     * {@code FocusedNotifPromptController$$ExternalSyntheticLambda2.run()}，而
     * {@code onFocusNotifPromptClicked} 的调用方区分点击监听、手势入口与悬停链，帧名足以归因。
     */
    private static String callerFingerprint() {
        StackTraceElement[] frames = new Throwable().getStackTrace();
        StringBuilder text = new StringBuilder("caller=");
        int appended = 0;
        for (StackTraceElement frame : frames) {
            String owner = frame.getClassName();
            if (owner.startsWith("io.github.imkani.focusrestore")) continue;
            if (owner.startsWith("io.github.libxposed")) continue;
            if (appended > 0) text.append('<');
            text.append(owner).append('#').append(frame.getMethodName());
            if (++appended >= 3) break;
        }
        return appended == 0 ? "caller=none" : text.toString();
    }

    /**
     * 读取 ROM 私有 boolean 字段用于诊断，字段缺失或读取失败时返回 {@code "missing"}。
     *
     * <p>诊断不能影响手势：这里吞掉异常并把失败显式写进日志，而不是伪装成 false。
     */
    private static String readBoolean(java.lang.reflect.Field field, Object target) {
        if (field == null || target == null) return "missing";
        try {
            return String.valueOf(field.getBoolean(target));
        } catch (Throwable failure) {
            return "unreadable:" + failure.getClass().getSimpleName();
        }
    }

    /**
     * 读取 ROM 私有 {@code Rect} 字段用于诊断：缺失、非 Rect、为空或读取失败都显式写进日志，不猜矩形。
     */
    private static String readRectSummary(java.lang.reflect.Field field, Object target) {
        if (field == null || target == null) return "missing";
        try {
            Object value = field.get(target);
            if (!(value instanceof Rect)) return "not-rect";
            Rect rect = (Rect) value;
            return rect.isEmpty() ? "empty" : rect.toShortString();
        } catch (Throwable failure) {
            return "unreadable:" + failure.getClass().getSimpleName();
        }
    }

    /**
     * 焦点胶囊当前的全局可见矩形，用于判断一次"没点中"是落在胶囊外还是 ROM 判定不点。
     *
     * <p>诊断不能影响手势：视图缺失或读取失败时返回可读文本，不向 ROM 的手势流程抛异常。
     */
    private static String visibleRectSummary(View view) {
        if (view == null) return "none";
        try {
            Rect visible = new Rect();
            boolean globalVisible = view.getGlobalVisibleRect(visible);
            return "visible=" + globalVisible + " rect=" + visible.toShortString();
        } catch (Throwable failure) {
            return "unreadable:" + failure.getClass().getSimpleName();
        }
    }

    /**
     * 决定点击行为的三个设置项当前值，供诊断日志与交互事件自证配置。
     *
     * <p>三者决定 {@code hookDisableConvertedFocusClick} 走哪条分支：独立横幅优先，其次是旧版
     * 打开通知内容，最后是通知行点击兜底。当前设置尚未加载时报告 {@code unloaded}，不猜默认值。
     */
    private String clickSettingsSummary() {
        HookSettings settings = settingsCoordinator.current();
        if (settings == null) return "clickSettings=unloaded";
        return "clickSettings independentFocusBanner=" + settings.independentFocusBanner
                + " allowFocusClick=" + settings.allowFocusClick
                + " notificationRowClickFallback=" + settings.notificationRowClickFallback;
    }

    boolean showIndependentFocusBanner(View anchor, Object directEntry, String key,
                                               String mode) {
        if (TextUtils.isEmpty(key)) {
            FocusHookDiagnostics.log(mode + " independent banner rejected reason=missing-key");
            return false;
        }
        Object entry = directEntry;
        if (entry == null) {
            entry = entryIndex.find(key);
        }
        FocusData data = readNotification.apply(FocusReflection.notificationEntrySbn(entry));
        return showIndependentFocusBanner(anchor, data, key, mode);
    }

    boolean showIndependentFocusBanner(View anchor, FocusData data, String key,
                                               String mode) {
        if (!entryAllowed.test(entryIndex.find(key))) return false;
        // 媒体焦点仅在“启用媒体焦点通知”开启时才算数：关闭开关后
        // activeMediaNotificationKeys 里可能仍留有旧 key，不应再走媒体横幅或直接流转。
        boolean isMedia = mediaFocus.test(data);
        boolean mediaFocus = isMedia && settingsCoordinator.current().mediaFocusEnabled;
        if (settingsCoordinator.current().mediaFocusCastDirect && mediaFocus) {
            // 点击媒体焦点直接展开流转界面，替代媒体横幅。
            return mediaCast.open(data.key, anchor);
        }
        // 媒体焦点始终可点击：未选“直接展开流转界面”时点击即展开媒体横幅，不再回退到
        // 普通通知的原生模板（媒体通知没有原生 V3 焦点参数，回退必然失败、表现为无反应）。
        boolean mediaBanner = mediaFocus;
        if (!mediaBanner && !settingsCoordinator.current().independentFocusBanner) {
            // 0.37.12：这条早退原来完全无声，会让"独立横幅没弹出来"无法归因；带上媒体判定与开关值。
            debug(mode + " independent banner skipped key=" + key + " reason=independent-banner-off"
                    + " isMedia=" + isMedia + " mediaFocusEnabled=" + settingsCoordinator.current().mediaFocusEnabled);
            return false;
        }
        if (handler.get() == null || Looper.myLooper() != handler.get().getLooper()) {
            FocusHookDiagnostics.log(mode + " independent banner rejected key=" + key + " reason=thread");
            return false;
        }
        if (data == null || data.notification == null || TextUtils.isEmpty(key)) {
            FocusHookDiagnostics.log(mode + " independent banner rejected key=" + key + " reason=notification");
            return false;
        }
        try {
            StatusBarNotification sbn = data.sbn;
            if (sbn == null) {
                Object candidate = FocusReflection.notificationEntrySbn(entryIndex.find(key));
                if (candidate instanceof StatusBarNotification) sbn = (StatusBarNotification) candidate;
            }
            if (sbn == null || !key.equals(sbn.getKey())) {
                FocusHookDiagnostics.log(mode + " native banner rejected key=" + key + " reason=real-sbn-missing-or-stale");
                return false;
            }
            if (mediaBanner) {
                if (!MediaNotificationBannerSource.isAvailable(sbn)) {
                    FocusHookDiagnostics.log(mode + " media banner rejected key=" + key + " reason=no-remote-views");
                    return false;
                }
                FocusHookDiagnostics.log(mode + " media banner click key=" + key + " source=notification-remote-views "
                        + callerFingerprint() + " " + clickSettingsSummary());
                return sharedBannerController().show(anchor, key, sbn, true);
            }
            if (nativeBannerRenderer == null) {
                FocusHookDiagnostics.log(mode + " native banner rejected key=" + key + " reason=real-sbn-or-renderer-missing");
                return false;
            }
            // 设置项表达“统一纯色背景”；关闭时才退回旧版电话横幅使用的普通通知卡片。
            RemoteViewsFocusBannerSource.setForceNormalBackground(
                    !settingsCoordinator.current().specialBannerNormalBackground);
            Notification bannerNotification = sbn.getNotification();
            Bundle bannerExtras = bannerNotification == null ? null : bannerNotification.extras;
            FocusParamKeys.ValueSource bannerValues =
                    bannerExtras == null ? null : bannerExtras::get;
            debug(mode + " native banner preflight key=" + key + " postTime=" + sbn.getPostTime()
                    + " " + FocusParamKeys.describe(bannerValues)
                    + " " + focusExtrasInventory(bannerExtras));
            FocusHookDiagnostics.log(mode + " native banner click key=" + key + " version="
                    + BuildConfig.VERSION_NAME + " " + callerFingerprint() + " "
                    + clickSettingsSummary());
            return sharedBannerController().show(anchor, key, sbn);
        } catch (Throwable throwable) {
            error(mode + " independent banner key=" + key, throwable);
            return false;
        }
    }

    /**
     * 焦点横幅与设备通知横幅共用的窗口宿主，首次使用时创建。
     *
     * <p>设备通知走 {@code showSource} 通路，只有内容源不同；共用同一个宿主才能复用几何、测量、
     * 装窗、收起、锁屏/旋转/外侧点击处理。渲染器可能为空（插件未就绪），此时焦点横幅各自的分支
     * 会在调用前退出，而内容源通路不使用渲染器。调用方都在主线程。
     */
    FocusBannerController sharedBannerController() {
        if (bannerController == null) {
            bannerController = new FocusBannerController(new FocusBannerController.Logger() {
                @Override public void log(String message) {
                    FocusHookDiagnostics.log(message);
                }
                @Override public void error(String stage, Throwable throwable) {
                    FocusHookDiagnostics.error(stage, throwable);
                }
            }, nativeBannerRenderer, this::openBannerNotification, this::handleBannerMiniWindow);
        }
        return bannerController;
    }

    /** ROM 通知行资格及启动参数见 Knowledge/rom/os3-banner-mini-window.md 和 os4-dynamic-island-banner.md。 */
    private boolean handleBannerMiniWindow(String key, StatusBarNotification expected,
                                           BannerMiniWindowTransition.Source source) {
        boolean launch = source != null;
        boolean os3 = mode.getAsInt() == FocusRestoreSettings.HOOK_MODE_OS3;
        Context context = this.context.get();
        if ((!os3 && mode.getAsInt() != FocusRestoreSettings.HOOK_MODE_OS4) || Build.VERSION.SDK_INT < 34
                || context == null || Looper.myLooper() != Looper.getMainLooper()
                || expected == null || expected.getNotification() == null) return false;
        Object entry = entryIndex.find(key);
        Object live = FocusReflection.notificationEntrySbn(entry);
        if (!(live instanceof StatusBarNotification) || !entryAllowed.test(entry)
                || !key.equals(((StatusBarNotification) live).getKey())
                || !NativeFocusTemplateRenderer.sameNotification(expected, (StatusBarNotification) live)) {
            debug("banner mini-window unavailable: entry absent, stale, or blocked key=" + key);
            return false;
        }
        Object row = fieldOrNull(entry, "row");
        if (!(row instanceof View)) {
            debug("banner mini-window unavailable: native row missing key=" + key);
            return false;
        }
        try {
            if (FocusReflection.callMethod(row, "getEntry") != entry) return false;
            Object injector = FocusReflection.callMethod(row, "getInjector");
            if (injector == null) return false;
            if (os3) {
                // OS3 原生短条只在 SHADE（0）显示，松手发起请求前也重新核对。
                Object status = fieldOrNull(injector, "statusBarStateController");
                if (status == null || !Integer.valueOf(0).equals(FocusReflection.callMethod(status, "getState"))) {
                    debug("banner mini-window unavailable: OS3 status bar state key=" + key);
                    return false;
                }
            }
            Object policy = fieldOrNull(injector, "appMiniWindowManager");
            Object target = FocusReflection.callMethod(injector, "getMiniWindowTargetPkg");
            Object token = FocusReflection.callMethod(injector, "getPendingIntent");
            PendingIntent contentIntent = expected.getNotification().contentIntent;
            // 只发送本条通知的正文入口，通知更新或 ROM 返回全屏来电入口时退出。
            if (policy == null || !(target instanceof String) || TextUtils.isEmpty((String) target)
                    || contentIntent == null || !contentIntent.isActivity() || !contentIntent.equals(token)) {
                debug("banner mini-window unavailable: native policy or activity content intent missing key=" + key);
                return false;
            }
            Class<?> multiWindow = FocusReflection.findClass(loader.get(), "android.util.MiuiMultiWindowUtils");
            String route = "notification-row";
            if (!Boolean.TRUE.equals(FocusReflection.callMethod(policy, "canNotificationSlide", target, token))) {
                ClassLoader pluginLoader = islandMiniWindowPluginLoader;
                String blocked = IslandBannerMiniWindow.blockedReason(context, pluginLoader, multiWindow,
                        policy, expected, (String) target, contentIntent, os3);
                if (blocked != null) {
                    debug("banner mini-window rejected by row and island checks key=" + key
                            + " package=" + target + " reason=" + blocked);
                    return false;
                }
                route = "island";
            }
            if (!launch) debug("banner mini-window eligible route=" + route + " key=" + key);
            if (!launch) return true;
            Object value = FocusReflection.callStaticMethod(multiWindow, "getActivityOptions", context, target, true, false);
            if (!(value instanceof ActivityOptions)) return false;
            ActivityOptions options = (ActivityOptions) value;
            // 仅确认 ROM 已构造 freeform 选项才发送。模式值及 getter 的来源见同一知识条目。
            if (!Integer.valueOf(5).equals(FocusReflection.callMethod(options, "getLaunchWindowingMode"))) {
                FocusHookDiagnostics.log("banner mini-window rejected: SystemUI supplied another windowing mode key=" + key);
                return false;
            }
            options.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
            Bundle launchOptions = options.toBundle();
            BannerMiniWindowTransition runner = null;
            if (ValueAnimator.areAnimatorsEnabled() && source.isVisible()) {
                try {
                    int userId = (Integer) FocusReflection.callMethod(expected.getUser(), "getIdentifier");
                    BannerMiniWindowTransition candidate = new BannerMiniWindowTransition(handler.get(),
                            (String) target, userId, source);
                    candidate.attachTo(options);
                    FocusReflection.callMethod(options, "setFreeformAnimation", false);
                    launchOptions = options.toBundle();
                    runner = candidate;
                } catch (Throwable failure) {
                    error("banner mini-window remote options; using system launch", failure);
                }
            }
            contentIntent.send(context, 0, null, null, null, null, launchOptions);
            if (runner != null) runner.awaitStart();
            else source.finish("request-sent");
            FocusHookDiagnostics.log("banner mini-window request sent route=" + route + " key=" + key
                    + " package=" + target + " remoteTransitionRequested=" + (runner != null));
            return true;
        } catch (Throwable throwable) {
            error("banner mini-window " + (launch ? "launch" : "eligibility") + " key=" + key, throwable);
            return false;
        }
    }

    boolean openBannerNotification(String key, StatusBarNotification expected) {
        if (handler.get() == null || Looper.myLooper() != handler.get().getLooper()
                || TextUtils.isEmpty(key)) return false;
        Object entry = entryIndex.find(key);
        if (!entryAllowed.test(entry)) return false;
        Object value = FocusReflection.notificationEntrySbn(entry);
        if (!(value instanceof StatusBarNotification)
                || !key.equals(((StatusBarNotification) value).getKey())
                || !NativeFocusTemplateRenderer.sameNotification(expected, (StatusBarNotification) value)) {
            FocusHookDiagnostics.log("banner body click rejected key=" + key + " reason=stale-or-removed-notification");
            // Media notifications render as a media header node; the entry may be absent from the
            // cached row map or its SBN keeps changing. Open the app via the media session intent.
            return openMediaClickIntent(key);
        }
        Object row = fieldOrNull(entry, "row");
        if (!(row instanceof View)) {
            return openMediaClickIntent(key);
        }
        try {
            // OS4 getEntry() delegates to the row injector; OS3 may still expose mEntry.
            Object boundEntry;
            try { boundEntry = FocusReflection.callMethod(row, "getEntry"); }
            catch (NoSuchMethodError missing) { boundEntry = fieldOrNull(row, "mEntry"); }
            if (boundEntry != entry) {
                FocusHookDiagnostics.log("banner body click rejected key=" + key + " reason=row-rebound");
                return openMediaClickIntent(key);
            }
            // Preserve the ROM's notification/keyguard/BAL/menu/group policy. No direct PI fallback.
            boolean handled = ((View) row).performClick();
            FocusHookDiagnostics.log("banner body click native-row key=" + key + " handled=" + handled
                    + "; listener dispatch is not proof of app launch");
            if (handled) return true;
            // Media notifications render as a media header node whose row click can return
            // false; fall back to the media session click intent to open the app.
            return openMediaClickIntent(key);
        } catch (Throwable error) {
            error("banner body click native-row key=" + key, error);
            return openMediaClickIntent(key);
        }
    }

    boolean openMediaClickIntent(String key) {
        try {
            android.app.PendingIntent intent = MediaNotificationBannerSource.clickIntentFor(key);
            if (intent != null && sendWithBackgroundStart(intent)) {
                FocusHookDiagnostics.log("banner body click media-intent key=" + key + " sent=true");
                return true;
            }
            // The ROM media header launches the app through SystemUI's ActivityStarter; a plain
            // PendingIntent.send() from the background is blocked by background-activity-start
            // rules, so fall back to launching the app's own entry activity with BAL allowed.
            String packageName = FocusData.mediaPackageFromKey(key);
            if (!TextUtils.isEmpty(packageName) && context.get() != null) {
                android.content.Intent launch = context.get().getPackageManager()
                        .getLaunchIntentForPackage(packageName);
                if (launch != null) {
                    launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                    if (Build.VERSION.SDK_INT >= 34) {
                        android.app.ActivityOptions options = android.app.ActivityOptions.makeBasic();
                        options.setPendingIntentBackgroundActivityStartMode(
                                android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                        context.get().startActivity(launch, options.toBundle());
                    } else {
                        context.get().startActivity(launch);
                    }
                    FocusHookDiagnostics.log("banner body click app-launch key=" + key + " package=" + packageName);
                    return true;
                }
            }
            FocusHookDiagnostics.log("banner body click unavailable key=" + key + " reason=row-and-media-intent");
            return false;
        } catch (Throwable error) {
            error("banner body click media-intent key=" + key, error);
            return false;
        }
    }

    /** Sends a media click intent with background-activity-start allowed where the API supports it. */
    private boolean sendWithBackgroundStart(android.app.PendingIntent intent) {
        try {
            if (Build.VERSION.SDK_INT >= 34 && context.get() != null) {
                android.app.ActivityOptions options = android.app.ActivityOptions.makeBasic();
                options.setPendingIntentBackgroundActivityStartMode(
                        android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                intent.send(context.get(), 0, null, null, null, null, options.toBundle());
            } else {
                intent.send();
            }
            return true;
        } catch (Throwable throwable) {
            error("banner body click pending intent send", throwable);
            return false;
        }
    }

    boolean performNotificationRowClick(Object directEntry, String key, String mode) {
        if (TextUtils.isEmpty(key) && directEntry == null) return false;
        Object entry = directEntry;
        if (entry == null) entry = entryIndex.find(key);
        if (entry == null) {
            entryIndex.remove(key);
            FocusHookDiagnostics.log(mode + " notification row click unavailable key=" + key + " reason=entry");
            return false;
        }
        if (!entryAllowed.test(entry)) return false;
        Object row = fieldOrNull(entry, "row");
        if (!(row instanceof View)) {
            FocusHookDiagnostics.log(mode + " notification row click unavailable key=" + key + " reason=row");
            return false;
        }
        View rowView = (View) row;
        Handler handler = this.handler.get();
        if (handler == null) return false;
        if (Looper.myLooper() == handler.getLooper()) {
            boolean clicked = rowView.performClick();
            FocusHookDiagnostics.log(mode + " notification row click key=" + key + " result=" + clicked);
            return clicked;
        }
        final Object expectedEntry = entry;
        final Object expectedSbn = FocusReflection.notificationEntrySbn(entry);
        handler.post(() -> {
            Object live = entryIndex.find(key);
            Object liveSbn = FocusReflection.notificationEntrySbn(live);
            if (live != expectedEntry || !entryAllowed.test(live)
                    || !(expectedSbn instanceof StatusBarNotification)
                    || !(liveSbn instanceof StatusBarNotification)
                    || ((StatusBarNotification) expectedSbn).getPostTime()
                    != ((StatusBarNotification) liveSbn).getPostTime()) return;
            boolean clicked = rowView.performClick();
            FocusHookDiagnostics.log(mode + " notification row click key=" + key + " result=" + clicked);
        });
        FocusHookDiagnostics.log(mode + " notification row click scheduled key=" + key);
        return true;
    }

    /**
     * 私有接口依据本项目既有 OS3/OS4 SystemUI 观察：NotificationEntry.row、
     * ExpandableNotificationRow.getEntry()/mEntry；精确 ROM 版本、版权所有者与协议未确认。
     * 长按时复核通知身份，打开动作复用本项目横幅正文入口。
     */
    Runnable captureLongPressRowClick(Object directEntry, String key, String mode) {
        if (TextUtils.isEmpty(key)) return null;
        Object entry = directEntry != null ? directEntry : entryIndex.find(key);
        Object value = FocusReflection.notificationEntrySbn(entry);
        if (!(value instanceof StatusBarNotification) || !key.equals(((StatusBarNotification) value).getKey())) {
            debug(mode + " long press unavailable key=" + key + " reason=entry");
            return null;
        }
        StatusBarNotification expected = (StatusBarNotification) value;
        return () -> {
            try {
                Object live = entryIndex.find(key);
                Object latest = FocusReflection.notificationEntrySbn(live);
                // 按下时保存代次，超时后重新查找；同 key 撤销重发或换绑不能打开新通知。
                if (!settingsCoordinator.current().longPressNotificationRowClick || live != entry
                        || !entryAllowed.test(live)
                        || !(latest instanceof StatusBarNotification)
                        || !key.equals(((StatusBarNotification) latest).getKey())
                        || expected.getPostTime() != ((StatusBarNotification) latest).getPostTime()) {
                    debug(mode + " long press rejected key=" + key + " reason=stale-or-removed");
                    return;
                }
                // 媒体通知常作为媒体头显示而没有 row；复用横幅正文入口及其媒体会话打开链路。
                // 上方先核验长按目标仍有效，避免横幅入口的媒体兜底绕过撤销/换绑保护。
                boolean handled = openBannerNotification(key, (StatusBarNotification) latest);
                debug(mode + " long press banner-body-open key=" + key + " handled=" + handled
                        + "; dispatch is not proof of app launch");
            } catch (Throwable throwable) {
                error(mode + " long press banner-body-open key=" + key, throwable);
            }
        };
    }

    FocusLongPressGesture promptLongPressGesture(Object prompt) {
        // WeakIdentityMap 的值不能强引用其 View 键，因此这里只保存手势对象的弱引用。
        Object value = FocusReflection.getAdditionalInstanceField(prompt, "focusRestoreLongPress");
        Object gesture = value instanceof WeakReference ? ((WeakReference<?>) value).get() : null;
        return gesture instanceof FocusLongPressGesture ? (FocusLongPressGesture) gesture : null;
    }

    void hookFocusLongPress() {
        try {
            Class<?> promptClass = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptView", loader.get());
            // getMethod 可定位继承的 dispatchTouchEvent；只处理目标提示视图，避免干预其他通知视图。
            hookInstaller.exact(promptClass, "onConfigurationChanged",
                    android.content.res.Configuration.class, new FocusHookCallback() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            // 旋转不一定触发 setData，横竖屏触控宽度须随配置更新。
                            if (!param.hasThrowable()) {
                                OS3PromptBinding binding = promptBinding.get();
                                binding.applyOS3IconSize(param.thisObject);
                                binding.applyOS3DividerAppearance(param.thisObject);
                                layout.applyTextWidth(param.thisObject);
                            }
                        }
                    });
            Method dispatch = promptClass.getMethod("dispatchTouchEvent", MotionEvent.class);
            hookInstaller.method(dispatch, new FocusHookCallback() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (!promptClass.isInstance(param.thisObject)) return;
                    View prompt = (View) param.thisObject;
                    FocusLongPressGesture gesture = promptLongPressGesture(prompt);
                    if (gesture == null) {
                        if (!settingsCoordinator.current().longPressNotificationRowClick) return;
                        gesture = new FocusLongPressGesture(prompt, () -> {
                            FocusData pressed = beans.inspectBean(fieldOrNull(prompt, "mData"));
                            if (pressed == null) return null;
                            String pressedKey = pressed.key;
                            Runnable click = captureLongPressRowClick(null, pressedKey, "OS3");
                            if (click == null) return null;
                            return () -> {
                                FocusData current = beans.inspectBean(fieldOrNull(prompt, "mData"));
                                if (current != null && TextUtils.equals(pressedKey, current.key)) click.run();
                                else debug("OS3 long press rejected key=" + pressedKey + " reason=focus-changed");
                            };
                        }, FocusHookDiagnostics::error);
                        FocusReflection.setAdditionalInstanceField(prompt, "focusRestoreLongPress",
                                new WeakReference<>(gesture));
                    }
                    // 走到这里 gesture 必然非空：上面的 null 分支要么已在长按开关关闭时返回，
                    // 要么刚刚创建成功（构造失败会抛出，不会落到这里）。判空只作防御。
                    if (gesture != null) {
                        int action = ((MotionEvent) param.args[0]).getActionMasked();
                        boolean releasedAfterLongPress =
                                (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
                                        && gesture.consumeRelease();
                        if (gesture.onEvent((MotionEvent) param.args[0],
                                settingsCoordinator.current().longPressNotificationRowClick,
                                Math.round(settingsCoordinator.current().longPressSeconds * 1000f))) param.setResult(true);
                        // 长按成立后必须吞掉抬手，否则原短按/点击会照常触发，表现为"长按和点击一起触发"。
                        if (releasedAfterLongPress) param.setResult(true);
                    }
                }
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!promptClass.isInstance(param.thisObject)) return;
                    FocusLongPressGesture gesture = promptLongPressGesture(param.thisObject);
                    if (param.hasThrowable()) {
                        if (gesture != null) gesture.invalidateTarget();
                        error("OS3 focus touch dispatch", param.getThrowable());
                        return;
                    }
                    // 原路径不消费 DOWN 时仍需保留后续手势，短按动作继续由 ROM 的正常分发决定。
                    if (gesture != null && gesture.tracking()) param.setResult(true);
                }
            });
        } catch (Throwable throwable) {
            error("hookFocusLongPress", throwable);
        }
    }

    /**
     * OS3 短按判定入口。
     *
     * <p>安装方式必须与已验证可用的 {@code handleTouchEvent} 一致：{@code FocusHookBridge.hookMethod} 配
     * {@code getDeclaredMethod}。0.37.5–0.37.7 三轮真机日志里 {@code findAndHookMethod} 装的同一个方法
     * 一次都没有执行，而同一时刻 {@code handleTouchEvent} 的钩子每次都命中，所以这里不再用
     * {@code findAndHookMethod}。
     *
     * <p>{@code hookOS3TouchEntry} 会在本次手势的抬手前把 {@link FocusShortPressSuppression} 置位，
     * 长按之后那记抬手触发的短按在这里被拦掉。
     */
    void hookDisableConvertedFocusClick() {
        try {
            Class<?> promptView = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptView", loader.get());
            if (promptView == null) {
                FocusHookDiagnostics.log("focus click handling skipped: FocusedNotifPromptView missing");
                return;
            }
            // 长按成立的通知走 FocusBannerController.onLongPressFired（静态），先把抑制对象交给它。
            FocusBannerController.useShortPressSuppression(suppression);
            hookInstaller.method(promptView.getDeclaredMethod("onFocusNotifPromptClicked"),
                    new FocusHookCallback() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            // 长按成立后的抬手不得再走短按：拦截点已前移到 handleTouchEvent，
                            // 这里再判一次，覆盖点击监听与悬停链。
                            if (suppression.consume()) {
                                param.setResult(null);
                                FocusHookDiagnostics.log("OS3 short press suppressed within long press gesture source=click-entry");
                                return;
                            }
                            Object bean = fieldOrNull(param.thisObject, "mData");
                            FocusData data = beans.inspectBean(bean);
                            if (mediaFocus.test(data)) {
                                // 媒体焦点始终可点击：直接展开流转界面，否则展开媒体横幅。
                                // 这里不再要求横幅总开关，否则媒体横幅选项会被静默失效。
                                param.setResult(null);
                                if (settingsCoordinator.current().mediaFocusCastDirect) {
                                    mediaCast.open(data.key, param.thisObject instanceof View ? (View) param.thisObject : null);
                                } else if (param.thisObject instanceof View) {
                                    showIndependentFocusBanner((View) param.thisObject,
                                            data, data.key, "OS3");
                                }
                                return;
                            }
                            if (settingsCoordinator.current().independentFocusBanner) {
                                // Consume this explicit banner action even if the window fails;
                                // a failed expansion must not unexpectedly open the app.
                                param.setResult(null);
                                if (param.thisObject instanceof View && data != null) {
                                    if (data.notification != null) {
                                        showIndependentFocusBanner((View) param.thisObject,
                                                data, data.key, "OS3");
                                    } else {
                                        showIndependentFocusBanner((View) param.thisObject,
                                                (Object) null, data.key, "OS3");
                                    }
                                } else {
                                    FocusHookDiagnostics.log("OS3 independent banner rejected reason=focusData");
                                }
                                return;
                            }
                            if (settingsCoordinator.current().allowFocusClick) {
                                boolean clickedRow = settingsCoordinator.current().notificationRowClickFallback
                                        && data != null
                                        && performNotificationRowClick(null, data.key, "OS3");
                                if (clickedRow) {
                                    param.setResult(null);
                                } else {
                                    // 0.37.12：允许焦点点击但没走通知行兜底时，模块按设计把点击交回
                                    // ROM，原来不留任何日志，无法区分"没接管"和"这个钩子没执行"。
                                    FocusHookDiagnostics.log("OS3 focus click deferred to rom key="
                                            + (data == null ? null : data.key)
                                            + " reason=" + (settingsCoordinator.current().notificationRowClickFallback
                                                    ? "row-click-failed" : "no-row-click-fallback"));
                                }
                                return;
                            }
                            boolean converted = beans.converted(bean)
                                    || isConvertedNotificationKey(data == null ? null : data.key);
                            boolean focus = data != null && (data.isFocus || data.hasExplicitFocusData);
                            if (focus || converted) {
                                param.setResult(null);
                                FocusHookDiagnostics.log("ignored focus click key=" + (data == null ? null : data.key)
                                        + " converted=" + converted);
                            }
                        }
                    });
            FocusHookDiagnostics.log("disabled converted focus click");
        } catch (Throwable t) {
            error("hookDisableConvertedFocusClick", t);
        }
    }

    void rememberConvertedNotificationKey(String key) {
        synchronized (actionLock) {
            if (TextUtils.isEmpty(key)) return;
            long now = SystemClock.elapsedRealtime();
            Iterator<Map.Entry<String, Long>> iterator = convertedNotificationKeys.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<String, Long> entry = iterator.next();
                if (now - entry.getValue() >= CONVERTED_KEY_TTL_MS) iterator.remove();
            }
            convertedNotificationKeys.put(key, now);
            while (convertedNotificationKeys.size() > MAX_CONVERTED_KEYS) {
                iterator = convertedNotificationKeys.entrySet().iterator();
                if (!iterator.hasNext()) break;
                iterator.next();
                iterator.remove();
            }
        }
    }

    private boolean isConvertedNotificationKey(String key) {
        synchronized (actionLock) {
            if (TextUtils.isEmpty(key)) return false;
            long now = SystemClock.elapsedRealtime();
            Iterator<Map.Entry<String, Long>> iterator = convertedNotificationKeys.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<String, Long> entry = iterator.next();
                if (now - entry.getValue() >= CONVERTED_KEY_TTL_MS) iterator.remove();
            }
            Long seenAt = convertedNotificationKeys.get(key);
            return seenAt != null && now - seenAt < CONVERTED_KEY_TTL_MS;
        }
    }
}
