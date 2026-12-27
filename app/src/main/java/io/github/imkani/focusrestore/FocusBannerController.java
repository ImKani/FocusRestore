/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Region;
import android.hardware.display.DisplayManager;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.AttachedSurfaceControl;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;

/** Owns an independent SystemUI window containing only an independently created native template. */
public final class FocusBannerController {
    public interface Logger {
        void log(String message);
        void error(String stage, Throwable error);
    }

    interface NotificationOpener {
        boolean open(String key, StatusBarNotification expected);
    }

    interface MiniWindowOpener {
        /** source 为空时只检查小窗资格。 */
        boolean handle(String key, StatusBarNotification expected, BannerMiniWindowTransition.Source source);
    }

    private static final long VISIBLE_MS = 10_000L;
    private static final long MAX_VISIBLE_MS = 20_000L;
    private static final long INTERACTION_MS = 4_000L;
    private static final long MONITOR_MS = 250L;
    private static final long UPDATE_MS = 80L;
    private static final long NATIVE_RETRY_MS = 250L;
    private static final long NATIVE_GRACE_MS = 1_500L;
    private static final long OPEN_MOTION_MS = 360L;
    private static final long CLOSE_MOTION_MS = 240L;
    private static final float CONTENT_DELAY = 50f / OPEN_MOTION_MS;
    private static final PathInterpolator OPEN_CURVE = new PathInterpolator(0.16f, 1f, 0.3f, 1f);
    private static final PathInterpolator CLOSE_CURVE = new PathInterpolator(0.35f, 0f, 0.8f, 1f);
    private static final PathInterpolator CONTENT_CURVE = new PathInterpolator(0.25f, 0.1f, 0.25f, 1f);
    /**
     * 同一条横幅上，长按成立后这么久内的正文点击记为同一手势，仅用于机会性归因。
     *
     * <p>它只能采样"长按发生时这条横幅已经显示"的情况：模块长按的动作是模拟通知行点击，自己不开横幅，
     * 所以长按那一刻没有横幅在显示时不会记录任何东西（0.37.1～0.37.12 的日志里这条诊断一次都没命中）。
     * 判断"长按后 ROM 是否又触发了一次短按"要看手势入口的
     * {@code OS3 short press suppressed within long press gesture action=} 与随后的点击分支日志。
     */
    private static final long DOUBLE_TRIGGER_WINDOW_MS = 1_500L;
    private static final String USER_SWITCHED = "android.intent.action.USER_SWITCHED";
    private static final String USER_STOPPED = "android.intent.action.USER_STOPPED";
    private static final String COLLAPSE_ISLAND = "com.miui.action.ACTION_COLLAPSE_ISLAND";

    /** 模块长按成立时由 {@link FocusLongPressGesture} 通知一次，仅用于短按归因诊断。 */
    private static volatile Runnable longPressDiagnostic = () -> { };

    /**
     * 长按成立后、同一次手势内的短按抑制。由 {@link HyperOS3FocusRestoreHook} 在长按成立时置位，
     * 在 OS3 提示视图的手势入口消费。这里只做转发，判定逻辑与生命周期都在抑制对象里。
     */
    private static volatile FocusShortPressSuppression shortPressSuppression;

    /** 由 Hook 安装时注入一次，使长按成立能置位 OS3 手势入口的短按抑制。 */
    static void useShortPressSuppression(FocusShortPressSuppression suppression) {
        shortPressSuppression = suppression;
    }

    /**
     * 长按成立时置位本次手势的短按抑制，并把这一刻交给当前横幅记录。
     *
     * <p>记录的时刻供短按归因诊断比对时间差，用来区分"长按与短按被同一手势同时触发"和
     * "长按结束后用户又点了一次"。
     */
    public static void onLongPressFired() {
        FocusShortPressSuppression suppression = shortPressSuppression;
        if (suppression != null) suppression.arm();
        try {
            longPressDiagnostic.run();
        } catch (Throwable ignored) {
            // 诊断失败不影响手势；这里刻意不写日志，避免刷屏。
        }
    }

    private final Logger logger;
    private final NativeFocusTemplateRenderer renderer;
    private final NotificationOpener notificationOpener;
    private final MiniWindowOpener miniWindowOpener;
    private volatile Handler main;
    private volatile boolean nativeOperation;
    private int nativeOperationDepth;
    private WeakReference<View> anchorRef = new WeakReference<>(null);
    /** 由调用方直接提供内容源的展示请求；非空时跳过按通知选模板的分支。 */
    private FocusBannerSource pendingSource;
    private BannerFrame banner;
    private WindowManager windowManager;
    private WindowManager.LayoutParams windowParams;
    private Context windowContext;
    private Context receiverContext;
    private DisplayManager displayManager;
    private KeyguardManager keyguard;
    private PowerManager power;
    private String currentKey;
    private StatusBarNotification currentSbn;
    private boolean currentMediaRemoteViews;
    private int displayId = -1;
    private int displayRotation;
    private long softDeadline;
    private long hardDeadline;
    private long lastRenderAttempt;
    private long nativeGraceDeadline;
    private boolean receiverRegistered;
    private boolean callbacksRegistered;
    private boolean displayListenerRegistered;
    private boolean windowAdded;
    private boolean removalPending;
    private boolean removingWindow;
    private int removalAttempts;
    private boolean updateScheduled;
    private long logPeriod;
    private int logCount;

    private final Runnable monitor = this::monitorWindow;
    private final Runnable removeRetry = this::removeWindow;
    private final Runnable applyUpdate = this::applyPendingUpdate;
    private final Runnable retryNative = () -> scheduleUpdate(0L);
    private final Runnable expireNativeGrace = () -> {
        if (banner != null && !removalPending && nativeGraceDeadline != 0L) {
            event(currentKey, "native not ready: previous frame grace expired");
            dismissMain("native-refresh-not-ready-timeout");
        }
    };
    private final View.OnAttachStateChangeListener anchorListener =
            new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View view) { }
                @Override public void onViewDetachedFromWindow(View view) {
                    if (anchorRef.get() == view) dismiss("anchor-detached");
                }
            };
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            String action = intent == null ? null : intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action) || USER_SWITCHED.equals(action)
                    || USER_STOPPED.equals(action) || COLLAPSE_ISLAND.equals(action)
                    || Intent.ACTION_CLOSE_SYSTEM_DIALOGS.equals(action)
                    || Intent.ACTION_CONFIGURATION_CHANGED.equals(action)
                    || Intent.ACTION_SHUTDOWN.equals(action)) {
                dismiss("broadcast:" + action);
            }
        }
    };
    private final ComponentCallbacks callbacks = new ComponentCallbacks() {
        @Override public void onConfigurationChanged(Configuration configuration) {
            dismiss("configuration-changed");
        }
        @Override public void onLowMemory() { dismiss("low-memory"); }
    };
    private final DisplayManager.DisplayListener displayListener =
            new DisplayManager.DisplayListener() {
                @Override public void onDisplayAdded(int id) { }
                @Override public void onDisplayRemoved(int id) {
                    if (id == displayId) dismiss("display-removed");
                }
                @Override public void onDisplayChanged(int id) {
                    runMain("display-changed", () -> {
                        if (id != displayId || displayManager == null) return;
                        Display display = displayManager.getDisplay(id);
                        if (display == null || display.getState() != Display.STATE_ON
                                || display.getRotation() != displayRotation) {
                            dismissMain("display-state-or-rotation-changed");
                        }
                    });
                }
            };

    public FocusBannerController(Logger logger, NativeFocusTemplateRenderer renderer,
                                 NotificationOpener notificationOpener, MiniWindowOpener miniWindowOpener) {
        if (logger == null || notificationOpener == null || miniWindowOpener == null) {
            throw new IllegalArgumentException("logger/opener == null");
        }
        this.logger = logger;
        this.renderer = renderer;
        this.notificationOpener = notificationOpener;
        this.miniWindowOpener = miniWindowOpener;
        // 长按来自 prompt 侧的手势对象，与本控制器没有直接引用；用一次性的静态回调把
        // "长按已成立"这一刻交给当前横幅记录，供短按归因诊断比对时间差。
        longPressDiagnostic = () -> {
            BannerFrame current = banner;
            if (current != null) current.recordLongPress();
        };
    }

    private Handler mainHandler() {
        Handler result = main;
        if (result == null) {
            synchronized (this) {
                result = main;
                if (result == null) main = result = new Handler(Looper.getMainLooper());
            }
        }
        return result;
    }

    /** True means add/update was accepted, not that a frame has reached the display. */
    public boolean show(View anchor, String key, StatusBarNotification sbn) {
        return show(anchor, key, sbn, false);
    }

    /**
     * 展示由调用方直接提供的内容源，不依赖 {@code StatusBarNotification}。
     *
     * <p>设备通知（充电/静音/勿扰）没有通知条目，无法走 {@link #show} 的模板选择分支；
     * 这里把源交给同一个窗口宿主，几何、测量、装窗、收起与触摸处理全部复用。
     */
    public boolean showSource(View anchor, String key, FocusBannerSource source) {
        if (source == null) {
            event(key, "showSource rejected: missing source");
            return false;
        }
        pendingSource = source;
        boolean accepted = show(anchor, key, null, false);
        if (!accepted) {
            pendingSource = null;
        }
        return accepted;
    }

    /**
     * Shows either the native Focus template or the media notification's own RemoteViews.
     * The latter is deliberately opt-in so existing banner behavior remains unchanged.
     */
    public boolean show(View anchor, String key, StatusBarNotification sbn,
                        boolean mediaRemoteViews) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            event(key, "show rejected: caller is not main thread; no deferred window created");
            return false;
        }
        if (anchor == null || TextUtils.isEmpty(key)
                || (sbn == null && pendingSource == null)
                || (sbn != null && sbn.getNotification() == null)) {
            event(key, "show rejected: missing anchor/key/notification");
            return false;
        }
        try {
            Display display = anchor.getDisplay();
            if (!anchor.isAttachedToWindow() || display == null) {
                event(key, "show rejected: anchor detached or has no display");
                return false;
            }
            if (banner != null && sameKey(key) && displayId == display.getDisplayId()
                    && !removalPending && !banner.closing) {
                String blocked = displayBlockedReason();
                if (blocked != null) {
                    dismissMain(blocked);
                    event(key, "show rejected: " + blocked);
                    return false;
                }
                clearPendingUpdate();
                setAnchor(anchor);
                currentSbn = sbn;
                currentMediaRemoteViews = mediaRemoteViews;
                refreshNative();
                if (banner == null || removalPending) return false;
                extendDeadline(VISIBLE_MS);
                event(key, "show accepted: existing native window; frame confirmation is separate");
                return true;
            }
            // 点焦点会先触发旧窗的 OUTSIDE。仅同屏同代的再次展开接续进度，仍按原顺序撤窗和重新校验。
            BannerReveal resume = null;
            if (banner != null && banner.closing && banner.revealAnimator != null
                    && !removalPending && !banner.renderingFailed && displayId == display.getDisplayId()
                    && currentSbn != null && sbn != null && currentMediaRemoteViews == mediaRemoteViews
                    && BannerHunEligibility.sameGeneration(currentKey, currentSbn.getPostTime(), key, sbn.getPostTime())) {
                resume = banner.reveal.copy();
            }
            if (banner != null) dismissMain("notification-switch");
            if (banner != null) {
                event(key, "show rejected: previous window removal still pending");
                return false;
            }

            currentKey = key;
            currentSbn = sbn;
            currentMediaRemoteViews = mediaRemoteViews;
            displayId = display.getDisplayId();
            displayRotation = display.getRotation();
            Context anchorContext = anchor.getContext();
            windowContext = anchorContext.createDisplayContext(display);
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    windowContext = windowContext.createWindowContext(
                            WindowManager.LayoutParams.TYPE_KEYGUARD_DIALOG, null);
                } catch (Throwable error) {
                    fail("createWindowContext; using anchor display context", error);
                }
            }
            windowManager = (WindowManager) windowContext.getSystemService(Context.WINDOW_SERVICE);
            keyguard = (KeyguardManager) anchorContext.getSystemService(Context.KEYGUARD_SERVICE);
            power = (PowerManager) anchorContext.getSystemService(Context.POWER_SERVICE);
            displayManager = (DisplayManager) anchorContext.getSystemService(Context.DISPLAY_SERVICE);
            String blocked = displayBlockedReason();
            if (blocked != null || windowManager == null || displayManager == null) {
                event(key, "show rejected: " + (blocked == null ? "window/display service missing" : blocked));
                clearWindowState();
                return false;
            }
            setAnchor(anchor);
            Prepared prepared;
            try {
                prepared = prepareNative(anchor, display);
            } catch (Throwable error) {
                fail(key, "native not ready: first open failed; next click may retry", error);
                event(key, "show rejected: native not ready; no host created");
                dismissMain("native-not-ready");
                return false;
            }
            try {
                banner = new BannerFrame(windowContext, resume);
                banner.install(prepared);
            } catch (Throwable error) {
                // A candidate not yet adopted by the host must still release its session.
                if (banner == null || banner.render != prepared.render) closeRender(prepared.render, key);
                throw error;
            }
            Geometry geometry = prepared.geometry;
            windowParams = new WindowManager.LayoutParams(geometry.width,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_KEYGUARD_DIALOG,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            windowParams.token = new Binder();
            windowParams.gravity = Gravity.TOP | Gravity.LEFT;
            windowParams.x = geometry.left;
            windowParams.y = geometry.top - geometry.motionInset;
            windowParams.setTitle("FocusRestore independent native focus banner");
            if (prepared.render instanceof RemoteViewsFocusBannerSource) {
                event(key, "banner container background="
                        + ((RemoteViewsFocusBannerSource) prepared.render).containerBackground());
            }
            if (Build.VERSION.SDK_INT >= 30) {
                windowParams.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
                windowParams.setFitInsetsTypes(0);
            } else if (Build.VERSION.SDK_INT >= 28) {
                windowParams.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            long now = SystemClock.uptimeMillis();
            softDeadline = now + VISIBLE_MS;
            hardDeadline = now + MAX_VISIBLE_MS;
            registerLifecycle(anchorContext);
            blocked = displayBlockedReason();
            if (blocked != null) {
                dismissMain(blocked);
                event(key, "show rejected immediately before add: " + blocked);
                return false;
            }
            windowManager.addView(banner, windowParams);
            windowAdded = true;
            mainHandler().postDelayed(monitor, MONITOR_MS);
            event(key, "show accepted: addView returned type=2009 display=" + displayId
                    + " source=" + safe(prepared.render.source(), 240)
                    + " width=" + geometry.width + " measuredHeight=" + prepared.measuredHeight
                    + " nativeMinHeight=" + prepared.render.minHeightPx() + " maxHeight=" + geometry.maxHeight
                    + " x=" + geometry.left + " y=" + geometry.top
                    + "; awaiting native Ready/onLayout/draw; visibility unverified");
            return true;
        } catch (Throwable error) {
            fail(key, "show rejected", error);
            dismissMain("show-failed");
            return false;
        }
    }

    public void onNotificationChanged(String key, StatusBarNotification sbn) {
        runMain("notification-changed", () -> {
            if (banner == null || removalPending || !sameKey(key)) return;
            if (sbn == null || sbn.getNotification() == null) {
                dismissMain("notification-became-null");
                return;
            }
            if (banner.closing) return;
            currentSbn = sbn;
            // 会话数据可原位更新。应用 RemoteViews 换代或来源切换走已有的合并重建和手势取消。
            if (banner.render instanceof MediaNotificationBannerSource && banner.render.isCurrent(sbn)) {
                ((MediaNotificationBannerSource) banner.render).refreshContent();
                return;
            }
            scheduleUpdate(UPDATE_MS);
        });
    }

    /** Refreshes a visible media banner in place when the ROM media data changes. */
    public void refreshMediaContent(String key) {
        runMain("media-refresh", () -> {
            if (banner == null || removalPending || banner.closing || !sameKey(key)) return;
            if (banner.render instanceof MediaNotificationBannerSource) {
                ((MediaNotificationBannerSource) banner.render).refreshContent();
            }
        });
    }

    /** The source observer must exclude templates owned by this renderer. */
    public void onNativeSourceChanged() {
        // Native factory/attach/close hooks can synchronously report our own template.
        if (nativeOperation) return;
        runMain("native-source-changed", () -> {
            if (nativeOperation || banner == null || removalPending || currentSbn == null) return;
            if (banner.render.isCurrent(currentSbn)) return;
            scheduleUpdate(UPDATE_MS);
        });
    }

    public void onNotificationRemoved(String key) {
        runMain("notification-removed", () -> {
            if (sameKey(key)) dismissMain("notification-removed");
        });
    }

    public void refreshMaterialSetting() {
        runMain("material-setting", () -> {
            if (banner == null || banner.material == null || !banner.checkAppearance()) return;
            banner.material.refresh();
            banner.invalidate();
        });
    }

    void dismissDisabled(boolean independentEnabled, boolean mediaEnabled) {
        // 两种横幅各自受控，保存无关设置时不能误收仍允许显示的媒体横幅。
        if (banner != null && !(currentMediaRemoteViews ? mediaEnabled : independentEnabled)) {
            dismissMain("setting-disabled");
        }
    }

    public void dismiss(String reason) {
        runMain("dismiss", () -> dismissMain(reason == null ? "requested" : reason));
    }

    public void dismissForNotification(String key, String reason) {
        // 流转打开后只收起发起它的横幅，避免延迟回调收掉已切换到其他通知的横幅。
        runMain("dismiss-for-notification", () -> {
            if (sameKey(key)) dismissMain(reason == null ? "requested" : reason);
        });
    }

    private void scheduleUpdate(long delay) {
        if (banner == null || removalPending || banner.closing || currentSbn == null || updateScheduled) return;
        // Once scheduled, subsequent notifications/source events only replace currentSbn.
        // They never move the drain deadline, including while a stale frame is retained.
        long now = SystemClock.uptimeMillis();
        long due = Math.max(now + delay, lastRenderAttempt + UPDATE_MS);
        banner.cancelNativeGesture();
        updateScheduled = mainHandler().postAtTime(applyUpdate, due);
        if (!updateScheduled) dismissMain("update-handler-unavailable");
    }

    private void applyPendingUpdate() {
        updateScheduled = false;
        if (banner == null || removalPending || currentSbn == null) return;
        try {
            String blocked = displayBlockedReason();
            if (blocked != null) { dismissMain(blocked); return; }
            refreshNative();
        } catch (Throwable error) {
            fail("native update", error);
            dismissMain("update-failed");
        }
    }

    private void refreshNative() {
        View anchor = anchorRef.get();
        Display display = anchor == null ? null : anchor.getDisplay();
        if (anchor == null || !anchor.isAttachedToWindow() || display == null
                || display.getDisplayId() != displayId) {
            dismissMain("anchor-unavailable");
            return;
        }
        Prepared prepared;
        try {
            prepared = prepareNative(anchor, display);
        } catch (Throwable error) {
            retainPreviousFrame(error);
            return;
        }
        try {
            banner.install(prepared);
            windowParams.width = prepared.geometry.width;
            windowParams.x = prepared.geometry.left;
            windowParams.y = prepared.geometry.top - prepared.geometry.motionInset;
            windowManager.updateViewLayout(banner, windowParams);
            clearNativeRetry();
        } catch (Throwable error) {
            if (banner == null || banner.render != prepared.render) closeRender(prepared.render, currentKey);
            fail("install native update", error);
            dismissMain("native-install-failed");
        }
    }

    private Prepared prepareNative(View anchor, Display display) throws Throwable {
        lastRenderAttempt = SystemClock.uptimeMillis();
        FocusBannerSource candidate = null;
        beginNativeOperation();
        try {
            if (pendingSource != null) {
                // 调用方直接给的源：不按通知选模板，几何与测量仍由宿主统一处理。
                candidate = pendingSource;
                pendingSource = null;
                event(currentKey, "using caller-provided source");
            } else if (currentMediaRemoteViews) {
                if (!MediaNotificationBannerSource.isAvailable(currentSbn)) {
                    throw new IllegalStateException("media notification RemoteViews unavailable");
                }
                candidate = MediaNotificationBannerSource.create(anchor.getContext(), currentSbn);
                event(currentKey, "using media notification RemoteViews");
            } else {
                try {
                    candidate = renderer.create(currentKey, currentSbn, anchor.getContext());
                } catch (Throwable nativeError) {
                // A focusType=CUSTOM notification is rendered by FocusNotifPreHandler through
                // buildNoParamsFocusNotification, which never calls createStandardTemplateView, so the
                // native-template route can never become ready for it however long we wait. Fall back
                // to inflating a fresh copy of the notification's own miui.focus.rv; when the
                // notification carries none, rethrow so the original diagnosis is what gets logged.
                if (!RemoteViewsFocusBannerSource.isAvailable(currentSbn)) throw nativeError;
                event(currentKey, "native template unavailable; using the notification's own RemoteViews");
                candidate = RemoteViewsFocusBannerSource.create(anchor.getContext(), currentSbn,
                        renderer.hunMaterialEligible(currentKey, currentSbn));
                }
            }
            if (candidate == null || candidate.view() == null || candidate.context() == null) {
                throw new IllegalStateException("native source/template not ready");
            }
            if (banner != null && (candidate == banner.render
                    || (banner.render != null && candidate.view() == banner.render.view()))) {
                // Never dispose a session whose view is still being displayed.
                candidate = null;
                throw new IllegalStateException("renderer reused the currently displayed native session");
            }
            if (candidate.view().getParent() != null || candidate.view().isAttachedToWindow()) {
                throw new IllegalStateException("native template is not an independent unattached view");
            }
            if (candidate.widthPx() <= 0 || candidate.minHeightPx() < 0) {
                throw new IllegalStateException("native template has invalid dimensions");
            }
            Geometry geometry = geometry(anchor, display, candidate.widthPx());
            if (geometry.width <= 0 || geometry.maxHeight <= 0) {
                throw new IllegalStateException("no safe display area for native template");
            }
            candidate.view().measure(View.MeasureSpec.makeMeasureSpec(geometry.width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(geometry.maxHeight, View.MeasureSpec.AT_MOST));
            int measuredHeight = Math.min(geometry.maxHeight, candidate.view().getMeasuredHeight());
            if (measuredHeight <= 0) throw new IllegalStateException("native template measured empty");
            return new Prepared(candidate, geometry, measuredHeight);
        } catch (Throwable error) {
            if (candidate != null) closeRender(candidate, currentKey);
            throw error;
        } finally {
            endNativeOperation();
        }
    }

    private void retainPreviousFrame(Throwable error) {
        if (banner == null || banner.render == null || removalPending) {
            fail("native not ready: no previous frame", error);
            dismissMain("native-not-ready");
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (nativeGraceDeadline == 0L) {
            nativeGraceDeadline = Math.min(hardDeadline, now + NATIVE_GRACE_MS);
            fail("native refresh not ready: retaining same-key previous frame briefly", error);
            event(currentKey, "native not ready: retaining source=" + safe(banner.render.source(), 240)
                    + " for at most " + Math.max(0L, nativeGraceDeadline - now) + "ms");
            mainHandler().postAtTime(expireNativeGrace, nativeGraceDeadline);
        }
        if (now >= nativeGraceDeadline) {
            dismissMain("native-refresh-not-ready-timeout");
            return;
        }
        mainHandler().removeCallbacks(retryNative);
        mainHandler().postAtTime(retryNative, Math.min(nativeGraceDeadline, now + NATIVE_RETRY_MS));
    }

    private void clearNativeRetry() {
        mainHandler().removeCallbacks(retryNative);
        mainHandler().removeCallbacks(expireNativeGrace);
        nativeGraceDeadline = 0L;
    }

    private void beginNativeOperation() {
        nativeOperationDepth++;
        nativeOperation = true;
    }

    private void endNativeOperation() {
        nativeOperationDepth--;
        nativeOperation = nativeOperationDepth != 0;
    }

    private void closeRender(FocusBannerSource render, String key) {
        if (render == null) return;
        beginNativeOperation();
        try { render.close(); }
        catch (Throwable error) { fail(key, "close native session", error); }
        finally { endNativeOperation(); }
    }

    private void runMain(String stage, Runnable action) {
        Runnable guarded = () -> {
            try { action.run(); }
            catch (Throwable error) {
                fail(stage, error);
                dismissMain(stage + "-failed");
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) guarded.run();
        else if (!mainHandler().post(guarded)) event(null, stage + " rejected: main handler unavailable");
    }

    private boolean sameKey(String key) { return key != null && key.equals(currentKey); }

    private void setAnchor(View anchor) {
        View previous = anchorRef.get();
        if (previous == anchor) return;
        if (previous != null) previous.removeOnAttachStateChangeListener(anchorListener);
        anchorRef = new WeakReference<>(anchor);
        anchor.addOnAttachStateChangeListener(anchorListener);
    }

    // Android 13 起明确指定导出标志；旧系统分支保留原注册语义。lint 8.7.3 仍报告旧分支。
    // Android 平台接口：https://developer.android.com/about/versions/14/behavior-changes-14
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private void registerLifecycle(Context context) {
        receiverContext = context.getApplicationContext();
        if (receiverContext == null) receiverContext = context;
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(USER_SWITCHED);
        filter.addAction(USER_STOPPED);
        filter.addAction(COLLAPSE_ISLAND);
        filter.addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS);
        filter.addAction(Intent.ACTION_CONFIGURATION_CHANGED);
        filter.addAction(Intent.ACTION_SHUTDOWN);
        if (Build.VERSION.SDK_INT >= 33) {
            receiverContext.registerReceiver(receiver, filter, null, mainHandler(), Context.RECEIVER_NOT_EXPORTED);
        } else {
            receiverContext.registerReceiver(receiver, filter, null, mainHandler());
        }
        receiverRegistered = true;
        windowContext.registerComponentCallbacks(callbacks);
        callbacksRegistered = true;
        displayManager.registerDisplayListener(displayListener, mainHandler());
        displayListenerRegistered = true;
    }

    private String displayBlockedReason() {
        if (keyguard == null || power == null) return "privacy services unavailable (fail closed)";
        try {
            if (!power.isInteractive()) return "screen-not-interactive";
            if (keyguard.isKeyguardLocked() || keyguard.isDeviceLocked()) return "keyguard-locked";
            Display display = displayManager == null ? null : displayManager.getDisplay(displayId);
            if (display == null || display.getState() != Display.STATE_ON) return "display-not-on";
            if (display.getRotation() != displayRotation) return "display-rotation-changed";
        } catch (Throwable error) {
            fail("privacy check", error);
            return "privacy-check-failed";
        }
        return null;
    }

    private void monitorWindow() {
        if (banner == null || removalPending) return;
        try {
            String blocked = displayBlockedReason();
            View anchor = anchorRef.get();
            if (blocked != null || anchor == null || !anchor.isAttachedToWindow() || !anchor.isShown()) {
                dismissMain(blocked == null ? "anchor-unavailable" : blocked);
                return;
            }
            long now = SystemClock.uptimeMillis();
            if (now >= hardDeadline) {
                dismissMain("hard-timeout");
                return;
            }
            if (banner.closing) {
                mainHandler().postDelayed(monitor, MONITOR_MS);
                return;
            }
            if (now >= softDeadline) {
                closeWithMotion("auto-timeout");
                return;
            }
            if (!banner.checkAppearance()) return;
            if (banner.material != null) banner.material.refresh();
            mainHandler().postDelayed(monitor, Math.min(MONITOR_MS, Math.min(softDeadline, hardDeadline) - now));
        } catch (Throwable error) {
            fail("lifecycle monitor", error);
            dismissMain("monitor-failed");
        }
    }

    private void extendDeadline(long duration) {
        if (banner != null && !removalPending) {
            softDeadline = Math.min(hardDeadline, Math.max(softDeadline,
                    SystemClock.uptimeMillis() + duration));
        }
    }

    private void clearPendingUpdate() {
        mainHandler().removeCallbacks(applyUpdate);
        updateScheduled = false;
    }

    private void closeWithMotion(String reason) {
        BannerFrame frame = banner;
        if (frame == null || removalPending || frame.closing) return;
        if (!frame.drawnLogged || frame.renderingFailed || !frame.isAttachedToWindow()
                || displayBlockedReason() != null || !ValueAnimator.areAnimatorsEnabled()) {
            dismissMain(reason);
            return;
        }
        try {
            clearPendingUpdate();
            clearNativeRetry();
            frame.closing = true;
            frame.cancelNativeGesture();
            frame.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            windowParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            windowManager.updateViewLayout(frame, windowParams);
            mainHandler().removeCallbacks(monitor);
            mainHandler().postDelayed(monitor, MONITOR_MS);
            frame.animateReveal(false, reason);
        } catch (Throwable error) {
            fail("banner close animation", error);
            dismissMain(reason);
        }
    }

    private void dismissMain(String reason) {
        mainHandler().removeCallbacks(monitor);
        clearPendingUpdate();
        clearNativeRetry();
        View anchor = anchorRef.get();
        if (anchor != null) anchor.removeOnAttachStateChangeListener(anchorListener);
        anchorRef.clear();
        if (receiverRegistered) {
            receiverRegistered = false;
            try { receiverContext.unregisterReceiver(receiver); }
            catch (Throwable error) { fail("unregister receiver", error); }
        }
        if (callbacksRegistered) {
            callbacksRegistered = false;
            try { windowContext.unregisterComponentCallbacks(callbacks); }
            catch (Throwable error) { fail("unregister configuration callback", error); }
        }
        if (displayListenerRegistered) {
            displayListenerRegistered = false;
            try { displayManager.unregisterDisplayListener(displayListener); }
            catch (Throwable error) { fail("unregister display listener", error); }
        }
        if (banner == null) {
            clearWindowState();
            return;
        }
        if (!removalPending) {
            event(currentKey, "dismiss reason=" + safe(reason, 180));
            removalPending = true;
            banner.cancelReveal();
            try { banner.setVisibility(View.GONE); }
            catch (Throwable error) { fail("hide native host", error); }
        }
        // Do not close native resources until their root has actually left the host.
        removeWindow();
    }

    private void removeWindow() {
        if (banner == null || removingWindow) return;
        removingWindow = true;
        mainHandler().removeCallbacks(removeRetry);
        try {
            if (windowAdded || banner.getParent() != null || banner.isAttachedToWindow()) {
                windowManager.removeViewImmediate(banner);
                windowAdded = false;
            }
            if (banner.getParent() != null || banner.isAttachedToWindow()) {
                throw new IllegalStateException("window removal returned before detaching native host");
            }
            banner.releaseContent();
            clearWindowState();
        } catch (Throwable error) {
            fail("remove native window attempt=" + (++removalAttempts), error);
            if (banner != null && !banner.isAttachedToWindow() && banner.getParent() == null) {
                // removeViewImmediate may throw after detaching; never remove this root twice.
                windowAdded = false;
                try {
                    banner.releaseContent();
                    clearWindowState();
                    return;
                } catch (Throwable releaseError) { fail("detach native content after window removal", releaseError); }
            }
            if (banner != null && windowManager != null && windowParams != null && windowAdded) {
                try {
                    windowParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                    windowManager.updateViewLayout(banner, windowParams);
                } catch (Throwable updateError) { fail("make failed-removal window untouchable", updateError); }
            }
            if (removalAttempts < 3) mainHandler().postDelayed(removeRetry, 150L * removalAttempts);
            else event(currentKey, "window/content removal pending; retries exhausted, new adds blocked");
        } finally {
            removingWindow = false;
        }
    }

    private void clearWindowState() {
        mainHandler().removeCallbacks(removeRetry);
        banner = null;
        windowManager = null;
        windowParams = null;
        windowContext = null;
        receiverContext = null;
        displayManager = null;
        keyguard = null;
        power = null;
        currentKey = null;
        currentSbn = null;
        currentMediaRemoteViews = false;
        displayId = -1;
        windowAdded = false;
        removalPending = false;
        removalAttempts = 0;
        lastRenderAttempt = 0L;
    }

    private Geometry geometry(View anchor, Display display, int nativeWidth) {
        DisplayMetrics metrics = new DisplayMetrics();
        display.getRealMetrics(metrics);
        Rect bounds = new Rect(0, 0, metrics.widthPixels, metrics.heightPixels);
        int left = 0;
        int right = 0;
        int top = 0;
        int bottom = 0;
        if (Build.VERSION.SDK_INT >= 30) {
            android.view.WindowMetrics windowMetrics = windowManager.getMaximumWindowMetrics();
            bounds.set(windowMetrics.getBounds());
            Insets insets = windowMetrics.getWindowInsets().getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            left = insets.left;
            right = insets.right;
            top = insets.top;
            bottom = insets.bottom;
        }
        WindowInsets rootInsets = anchor.getRootWindowInsets();
        if (rootInsets != null) {
            left = Math.max(left, rootInsets.getStableInsetLeft());
            right = Math.max(right, rootInsets.getStableInsetRight());
            top = Math.max(top, rootInsets.getStableInsetTop());
            bottom = Math.max(bottom, rootInsets.getStableInsetBottom());
            if (Build.VERSION.SDK_INT >= 28 && rootInsets.getDisplayCutout() != null) {
                left = Math.max(left, rootInsets.getDisplayCutout().getSafeInsetLeft());
                right = Math.max(right, rootInsets.getDisplayCutout().getSafeInsetRight());
                top = Math.max(top, rootInsets.getDisplayCutout().getSafeInsetTop());
                bottom = Math.max(bottom, rootInsets.getDisplayCutout().getSafeInsetBottom());
            }
        }
        int statusId = windowContext.getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (statusId != 0) top = Math.max(top, windowContext.getResources().getDimensionPixelSize(statusId));
        int margin = dp(windowContext, 12);
        int usableWidth = Math.max(0, bounds.width() - left - right - 2 * margin);
        Geometry result = new Geometry();
        result.width = Math.min(nativeWidth, usableWidth);
        result.left = bounds.left + left + margin + (usableWidth - result.width) / 2;
        result.top = bounds.top + top + dp(windowContext, 6);
        if (Build.VERSION.SDK_INT >= 33 && (banner == null || !banner.touchRegionUnavailable)
                && ValueAnimator.areAnimatorsEnabled()
                && anchor.getWidth() > 0 && anchor.getHeight() > 0) {
            int[] anchorLocation = new int[2];
            anchor.getLocationOnScreen(anchorLocation);
            // 预留焦点到横幅的通道，始终用同一 Surface 驱动裁剪和材质。
            result.motionInset = result.top - Math.max(bounds.top, Math.min(anchorLocation[1], result.top));
        }
        result.maxHeight = Math.max(0, bounds.bottom - bottom - margin - result.top);
        return result;
    }

    /** Transparent exception boundary; all visible content and actions belong to the native root. */
    private final class BannerFrame extends FrameLayout {
        private final String notificationKey;
        private FocusBannerSource render;
        private NativeBannerMaterial.Session material;
        private int maxHeight;
        private boolean renderAttached;
        private int lastLayoutWidth = -1;
        private int lastLayoutHeight = -1;
        private int layoutLogCount;
        private final BannerBodyTap bodyTap;
        private boolean bodyClickInProgress;
        private boolean drawnLogged;
        private boolean renderingFailed;
        private boolean openingPending = true;
        private boolean closing;
        private final BannerReveal reveal;
        private ValueAnimator revealAnimator;
        private int motionInset;
        private boolean touchRegionUnavailable;
        private final Rect touchBounds = new Rect();
        private float revealRadius;
        private float targetRadius;
        private float templateAlpha = 1f;
        private float templateTranslationY;
        private boolean miniWindowAvailable;
        private boolean miniWindowTouch;
        private boolean miniWindowLaunching;
        private float miniWindowDownX;
        private float miniWindowDownY;
        private int miniWindowSpace;
        private float miniWindowExtension;
        private float miniWindowRadius;
        private ValueAnimator miniWindowReturn;
        private final Paint miniWindowGrip = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint miniWindowSurface = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path miniWindowOriginalOutline = new Path();
        private final Outline miniWindowTemplateOutline = new Outline();
        private final Rect revealBounds = new Rect();
        private final Rect revealOrigin = new Rect();
        private final Paint revealSurface = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int[] revealLocation = new int[2];
        private final ViewOutlineProvider revealOutline = new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(revealBounds, revealRadius);
            }
        };
        /** 长按与短按双触发诊断：最近一次模块长按的时刻。 */
        private long lastLongPressAt;
        private final Runnable attachedCallback = this::notifyNativeAttached;
        private ViewTreeObserver materialObserver;
        private final ViewTreeObserver.OnPreDrawListener materialPreDraw = this::prepareForDraw;

        private boolean prepareForDraw() {
            if (material == null || render == null || !canDraw()) return true;
            try {
                if (!checkAppearance()) return false;
                if (!prepareTouchRegion()) return false;
                // 仅高级材质的非媒体外壳提前完成原有attach；文字布局请求交给下一次遍历。
                if (NativeFocusAppearance.useNativeMaterial() && render.materialTarget() != null) {
                    notifyNativeAttached();
                }
                if (renderingFailed) return true;
                boolean ready = material.prepareForDraw();
                if (!ready) postInvalidateOnAnimation();
                if (!ready || !checkAppearance()) return false;
                // 等窗口布局和材质首帧就绪，再从焦点位置开始揭开完整内容。
                if (openingPending && getWidth() > 0 && getHeight() > 0) {
                    openingPending = false;
                    if (ValueAnimator.areAnimatorsEnabled()) {
                        try { animateReveal(true, null); }
                        catch (Throwable error) {
                            cancelReveal();
                            fail(notificationKey, "banner open animation; showing static frame", error);
                        }
                    } else {
                        reveal.finish();
                    }
                }
                return true;
            } catch (Throwable error) {
                renderingFailure("material pre-draw", error);
                return true;
            }
        }

        private boolean checkAppearance() {
            if (renderingFailed) return false;
            if (render == null || render.isAppearanceCurrent(material != null && material.hasFailed())) return true;
            // GLASS门控改变或应用失败后旧模板无法原位重绑；阻止绘制，退出遍历安全收起。
            renderingFailed = true;
            FocusBannerSource stale = render;
            event(notificationKey, "native appearance changed; dismiss stale template");
            mainHandler().post(() -> {
                if (banner == this && render == stale) dismissMain("material-theme-changed");
            });
            return false;
        }

        BannerFrame(Context context, BannerReveal resume) {
            super(context);
            reveal = resume == null ? new BannerReveal() : resume;
            notificationKey = currentKey;
            setClipChildren(true);
            setClipToPadding(true);
            bodyTap = new BannerBodyTap(ViewConfiguration.get(context).getScaledTouchSlop(),
                    ViewConfiguration.getLongPressTimeout());
            // Native descendants keep first refusal of every gesture. Only unhandled body taps
            // reach this FrameLayout; no listener is installed on a native action or its parent.
            setOnClickListener(ignored -> openNotificationBody());
            setFocusable(true);
        }

        private void openNotificationBody() {
            if (bodyClickInProgress || banner != this || removalPending || closing || renderingFailed
                    || updateScheduled || nativeGraceDeadline != 0L
                    || render == null || !render.isCurrent(currentSbn)) return;
            String blocked = displayBlockedReason();
            if (blocked != null) { dismiss(blocked); return; }
            logBodyClickOrigin();
            FocusBannerSource clicked = render;
            bodyClickInProgress = true;
            try {
                boolean dispatched = openNotificationBodyForCurrent();
                if (dispatched && banner == this && render == clicked) dismiss("body-click");
            } catch (Throwable error) {
                fail(notificationKey, "body click dispatch", error);
            } finally {
                bodyClickInProgress = false;
            }
        }

        /** 当前横幅显示期间模块长按成立时记录时刻，供正文点击归因比对时间差。 */
        void recordLongPress() {
            lastLongPressAt = SystemClock.uptimeMillis();
            event(notificationKey, "long press fired; watching for a following short press");
        }

        /**
         * 记录本次正文点击与"这条横幅显示期间最近一次长按"的时间差。
         *
         * <p>只能回答"同一条横幅上、长按后 1.5 秒内又点了正文"这一种情况；长按后 ROM 是否仍触发短按，
         * 要看手势入口的抑制日志与随后的点击分支日志（见 {@link #DOUBLE_TRIGGER_WINDOW_MS}）。
         */
        private void logBodyClickOrigin() {
            long delta = lastLongPressAt == 0L ? -1L : SystemClock.uptimeMillis() - lastLongPressAt;
            boolean sameGesture = delta >= 0L && delta <= DOUBLE_TRIGGER_WINDOW_MS;
            event(notificationKey, "body click origin=short-press sinceLongPressMs="
                    + (delta < 0L ? "none" : delta)
                    + " sameGestureAsLongPress=" + sameGesture);
        }

        /** 打开当前通知条目；{@code currentSbn == null} 时保持空操作，绝不把 null 交给点击通路。 */
        private boolean openNotificationBodyForCurrent() {
            if (currentSbn == null) {
                event(notificationKey, "body click ignored: no notification to open");
                return false;
            }
            boolean dispatched = notificationOpener.open(notificationKey, currentSbn);
            event(notificationKey, "body click native-row dispatched=" + dispatched);
            return dispatched;
        }

        // 岛窗口的实机证据见 Knowledge/rom/os4-dynamic-island-banner.md。
        // ROM 的位移和正文分轨；模块在同一个窗口内独立驱动轮廓与内容显隐。
        private void animateReveal(boolean opening, String closeReason) {
            // 反向收起不能先把模板复位或重算起点，否则第一帧会跳到完整横幅。
            if (revealAnimator == null) locateRevealOrigin();
            stopRevealAnimator();
            if (reveal.color == 0) reveal.color = resolveRevealColor();
            revealSurface.setColor(reveal.color);
            BannerReveal start = reveal.copy();
            setOutlineProvider(revealOutline);
            updateReveal();
            setClipToOutline(true);
            ValueAnimator motion = ValueAnimator.ofFloat(0f, 1f);
            revealAnimator = motion;
            motion.setDuration(opening ? OPEN_MOTION_MS : CLOSE_MOTION_MS);
            motion.setInterpolator(null);
            motion.addUpdateListener(animator -> {
                if (revealAnimator != animator || banner != BannerFrame.this || removalPending) return;
                float time = animator.getAnimatedFraction();
                float bounds = (opening ? OPEN_CURVE : CLOSE_CURVE).getInterpolation(time);
                float contentTime = opening ? Math.max(0f, (time - CONTENT_DELAY) / (1f - CONTENT_DELAY))
                        : Math.min(1f, time * 1.65f);
                float content = CONTENT_CURVE.getInterpolation(contentTime);
                reveal.advance(start, opening, bounds, content);
                updateReveal();
            });
            motion.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator animation) {
                    if (revealAnimator != animation || banner != BannerFrame.this) return;
                    revealAnimator = null;
                    if (opening) cancelReveal();
                    else dismissMain(closeReason);
                }
            });
            motion.start();
        }

        private void locateRevealOrigin() {
            View anchor = anchorRef.get();
            int width = getWidth();
            int height = Math.min(cardBottom() - motionInset, dp(getContext(), 18));
            int originWidth = Math.min(width, dp(getContext(), 72));
            int center = width / 2;
            int top = motionInset;
            if (anchor != null && anchor.isAttachedToWindow()) {
                getLocationOnScreen(revealLocation);
                int windowLeft = revealLocation[0];
                int windowTop = revealLocation[1];
                anchor.getLocationOnScreen(revealLocation);
                center = revealLocation[0] - windowLeft + anchor.getWidth() / 2;
                originWidth = Math.min(width, Math.max(1, anchor.getWidth()));
                height = Math.min(cardBottom() - motionInset, Math.max(1, anchor.getHeight()));
                top = Math.max(0, Math.min(motionInset, revealLocation[1] - windowTop));
            }
            int left = Math.max(0, Math.min(width - originWidth, center - originWidth / 2));
            revealOrigin.set(left, top, left + originWidth, top + height);
            targetRadius = Math.min(dp(getContext(), 24), (cardBottom() - motionInset) / 2f);
        }

        private void updateReveal() {
            float fraction = reveal.bounds;
            revealBounds.set(
                    Math.round(revealOrigin.left * (1f - fraction)),
                    Math.round(revealOrigin.top + (motionInset - revealOrigin.top) * fraction),
                    Math.round(revealOrigin.right + (getWidth() - revealOrigin.right) * fraction),
                    Math.round(revealOrigin.bottom + (cardBottom() - revealOrigin.bottom) * fraction));
            float startRadius = Math.min(revealOrigin.width(), revealOrigin.height()) / 2f;
            revealRadius = startRadius + (targetRadius - startRadius) * fraction;
            applyRevealContent();
            invalidateOutline();
            invalidate();
        }

        private void applyRevealContent() {
            if (render == null) return;
            render.view().setAlpha(reveal.templateAlpha(templateAlpha));
            render.view().setTranslationY(templateTranslationY - dp(getContext(), 8) * (1f - reveal.content));
        }

        private int resolveRevealColor() {
            int color = 0;
            try {
                color = render.backdropColor();
                if (Color.alpha(color) == 0) color = material.themeFill();
            } catch (RuntimeException error) {
                fail(notificationKey, "banner backdrop unavailable; using system theme", error);
            }
            if (Color.alpha(color) == 0) color = NativeFocusAppearance.themeColor(getContext());
            return NativeBannerMaterial.transitionTint(color, material.hasMaterial());
        }

        private void stopRevealAnimator() {
            ValueAnimator motion = revealAnimator;
            revealAnimator = null;
            if (motion != null) motion.cancel();
        }

        private void cancelReveal() {
            stopRevealAnimator();
            setClipToOutline(false);
            setOutlineProvider(ViewOutlineProvider.BACKGROUND);
            reveal.finish();
            applyRevealContent();
            invalidate();
        }

        private boolean prepareTouchRegion() {
            int bottom = cardBottom();
            if (Build.VERSION.SDK_INT < 33 || touchRegionUnavailable || bottom <= motionInset) return true;
            if (motionInset == 0 && miniWindowSpace == 0 && touchBounds.isEmpty()) return true;
            if (touchBounds.top == motionInset && touchBounds.right == getWidth()
                    && touchBounds.bottom == bottom) return true;
            try {
                AttachedSurfaceControl surface = getRootSurfaceControl();
                if (surface == null) throw new IllegalStateException("banner surface unavailable");
                // 预留区域只用于绘制。触摸仍从实际横幅接收，避免挡住状态栏与下方应用。
                surface.setTouchableRegion(new Region(0, motionInset, getWidth(), bottom));
                touchBounds.set(0, motionInset, getWidth(), bottom);
                return true;
            } catch (RuntimeException error) {
                fail(notificationKey, "banner motion touch region; using card bounds", error);
                if (!touchBounds.isEmpty()) {
                    // 曾经设置过区域时，无法保证旧区域已撤销，直接撤下窗口。
                    renderingFailure("banner touch region", error);
                    return false;
                }
                touchRegionUnavailable = true;
                windowParams.y += motionInset;
                motionInset = 0;
                setPadding(0, 0, 0, 0);
                requestLayout();
                windowManager.updateViewLayout(this, windowParams);
                return false;
            }
        }

        void install(Prepared prepared) {
            beginNativeOperation();
            try {
                releaseContent();
                render = prepared.render;
                templateAlpha = render.view().getAlpha();
                templateTranslationY = render.view().getTranslationY();
                miniWindowAvailable = !currentMediaRemoteViews && currentSbn != null
                        && miniWindowOpener.handle(notificationKey, currentSbn, null);
                if (miniWindowAvailable) event(notificationKey, "banner mini-window handle available");
                material = new NativeBannerMaterial.Session(render.materialTarget(), render.hunMaterialEligible());
                material.prepare();
                maxHeight = prepared.geometry.maxHeight;
                motionInset = prepared.geometry.motionInset;
                setPadding(0, motionInset, 0, 0);
                setMinimumHeight(0);
                renderAttached = false;
                lastLayoutWidth = -1;
                lastLayoutHeight = -1;
                layoutLogCount = 0;
                drawnLogged = false;
                renderingFailed = false;
                addView(render.view(), new FrameLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.LEFT));
                if (revealAnimator != null) {
                    // 同一动效内固定底色，新模板从当前进度接手。完全展开后收起再读取最新背景。
                    applyRevealContent();
                }
                if (isAttachedToWindow()) mainHandler().post(attachedCallback);
                requestLayout();
                invalidate();
            } finally {
                endNativeOperation();
            }
        }

        void releaseContent() {
            cancelNativeGesture();
            miniWindowAvailable = false;
            mainHandler().removeCallbacks(attachedCallback);
            if (material != null) material.clear();
            material = null;
            FocusBannerSource previous = render;
            if (previous == null) return;
            if (previous.view().getParent() == this) removeView(previous.view());
            if (previous.view().getParent() != null || previous.view().isAttachedToWindow()) {
                throw new IllegalStateException("native root still attached; session close deferred");
            }
            if (revealAnimator != null) {
                previous.view().setAlpha(templateAlpha);
                previous.view().setTranslationY(templateTranslationY);
            }
            render = null;
            renderAttached = false;
            closeRender(previous, notificationKey);
        }

        private void notifyNativeAttached() {
            if (banner != this || removalPending || renderingFailed || renderAttached || render == null
                    || !isAttachedToWindow() || !render.view().isAttachedToWindow()) return;
            FocusBannerSource attached = render;
            beginNativeOperation();
            try {
                attached.onAttached();
                renderAttached = true;
                if (material != null) material.refresh();
                event(notificationKey, "native Ready source=" + safe(attached.source(), 240)
                        + " attached=true width=" + attached.widthPx() + " minHeight=" + attached.minHeightPx());
            } catch (Throwable error) {
                renderingFailure("native onAttached", error);
            } finally {
                endNativeOperation();
            }
        }

        private void renderingFailure(String stage, Throwable error) {
            if (renderingFailed) return;
            renderingFailed = true;
            fail(notificationKey, stage + " failed", error);
            FocusBannerSource failedRender = render;
            mainHandler().post(() -> {
                if (banner == this && renderingFailed && render == failedRender) {
                    dismissMain(stage + "-failed");
                }
            });
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int cap = maxHeight + motionInset;
            if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED) {
                cap = Math.min(cap, MeasureSpec.getSize(heightSpec));
            }
            try {
                super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(Math.max(1, cap), MeasureSpec.AT_MOST));
                if (getMeasuredHeight() <= 0) throw new IllegalStateException("native host measured empty");
                miniWindowSpace = miniWindowAvailable && !touchRegionUnavailable
                        ? Math.min(dp(getContext(), 44), Math.max(0, cap - getMeasuredHeight())) : 0;
                setMeasuredDimension(getMeasuredWidthAndState(), getMeasuredHeightAndState() + miniWindowSpace);
            } catch (Throwable error) {
                setMeasuredDimension(MeasureSpec.getSize(widthSpec), 1);
                renderingFailure("measure", error);
            }
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            if (renderingFailed) return;
            try {
                super.onLayout(changed, left, top, right, bottom);
                if (miniWindowExtension > 0f) prepareMiniWindowSurface();
                if (revealAnimator != null) {
                    locateRevealOrigin();
                    updateReveal();
                }
                if (material != null) material.refresh();
            } catch (Throwable error) { renderingFailure("layout", error); return; }
            // 诊断失败不应撤下已经正常布局的横幅。
            try {
                if (layoutLogCount < 6 && (lastLayoutWidth != getWidth() || lastLayoutHeight != getHeight())
                        && getWidth() > 0 && getHeight() > 0 && banner == this) {
                    lastLayoutWidth = getWidth();
                    lastLayoutHeight = getHeight();
                    layoutLogCount++;
                    int[] screen = new int[2];
                    getLocationOnScreen(screen);
                    event(notificationKey, "native onLayout width=" + getWidth() + " height=" + getHeight()
                            + " screenX=" + screen[0] + " screenY=" + screen[1]
                            + " display=" + displayId + " attached=" + isAttachedToWindow()
                            + " layoutPass=" + layoutLogCount
                            + " alpha=" + getAlpha()
                            + " windowAlpha=" + (windowParams == null ? -1f : windowParams.alpha)
                            + " uiNight=" + ((getResources().getConfiguration().uiMode
                                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES)
                            + " " + (render == null ? "" : render.layoutSummary()));
                }
            } catch (Throwable error) { fail(notificationKey, "layout diagnostics", error); }
        }

        @Override public void draw(Canvas canvas) {
            if (!canDraw()) return;
            try {
                super.draw(canvas);
            }
            catch (Throwable error) { renderingFailure("draw", error); }
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            // A background-free FrameLayout can be drawn through dispatchDraw directly.
            if (!canDraw()) return;
            try {
                if (revealAnimator != null && reveal.content < 1f) {
                    revealSurface.setAlpha(reveal.surfaceAlpha(templateAlpha));
                    canvas.drawRoundRect(revealBounds.left, revealBounds.top, revealBounds.right,
                            revealBounds.bottom, revealRadius, revealRadius, revealSurface);
                }
                super.dispatchDraw(canvas);
                if (miniWindowAvailable && !openingPending && revealAnimator == null
                        && (!closing || miniWindowLaunching)) {
                    float bottom = cardBottom() + Math.min(miniWindowExtension, miniWindowSpace);
                    if (bottom > cardBottom()) {
                        int saved = canvas.save();
                        canvas.clipOutPath(miniWindowOriginalOutline);
                        canvas.drawRoundRect(0f, motionInset, getWidth(), bottom,
                                miniWindowRadius, miniWindowRadius, miniWindowSurface);
                        canvas.restoreToCount(saved);
                    }
                    int night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
                    miniWindowGrip.setColor(night == Configuration.UI_MODE_NIGHT_YES ? 0x99ffffff : 0x99000000);
                    float center = getWidth() / 2f;
                    float halfWidth = dp(getContext(), 14);
                    float y = bottom - dp(getContext(), 7);
                    float radius = dp(getContext(), 3) / 2f;
                    canvas.drawRoundRect(center - halfWidth, y - radius, center + halfWidth, y + radius,
                            radius, radius, miniWindowGrip);
                }
                if (!drawnLogged && getWidth() > 0 && getHeight() > 0 && render != null) {
                    drawnLogged = true;
                    event(notificationKey, "native draw source=" + safe(render.source(), 240)
                            + " width=" + getWidth() + " height=" + getHeight()
                            + " shown=" + isShown() + "; not proof of unobscured pixels");
                }
            } catch (Throwable error) { renderingFailure("draw", error); }
        }

        private boolean canDraw() {
            if (banner != this || removalPending || renderingFailed) return false;
            String blocked = displayBlockedReason();
            if (blocked == null) return true;
            mainHandler().post(() -> { if (banner == this) dismissMain(blocked); });
            return false;
        }

        void cancelNativeGesture() {
            miniWindowTouch = false;
            resetMiniWindowDrag(false);
            bodyTap.cancel();
            long now = SystemClock.uptimeMillis();
            MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0);
            try { super.dispatchTouchEvent(cancel); }
            catch (Throwable error) { renderingFailure("cancel stale native touch", error); }
            finally { cancel.recycle(); }
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            if (banner != this || removalPending || closing || renderingFailed) return false;
            if (event.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                closeWithMotion("outside-touch");
                return true;
            }
            String blocked = displayBlockedReason();
            if (blocked != null) { dismiss(blocked); return true; }
            // A superseded frame may remain visible briefly while native binding catches up,
            // but its old PendingIntents must never accept a new gesture.
            if (render == null || updateScheduled || nativeGraceDeadline != 0L || !render.isCurrent(currentSbn)) {
                cancelNativeGesture();
                return true;
            }
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN && (event.getY() < motionInset || openingPending
                    || (revealAnimator != null && (reveal.content < 0.5f
                    || !revealBounds.contains((int) event.getX(), (int) event.getY()))))) return true;
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP) {
                extendDeadline(INTERACTION_MS);
            }
            try { return handleMiniWindowTouch(event) || super.dispatchTouchEvent(event); }
            catch (Throwable error) {
                renderingFailure("native touch", error);
                return true;
            }
        }

        private boolean handleMiniWindowTouch(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                // 只占用短条周围的手势区，正文和 RemoteViews 按钮照常接收事件。
                if (!miniWindowAvailable || revealAnimator != null
                        || Math.abs(event.getX() - getWidth() / 2f) > dp(getContext(), 34)
                        || event.getY() < cardBottom() - dp(getContext(), 18)
                        || event.getY() >= cardBottom()) return false;
                resetMiniWindowDrag(false);
                prepareMiniWindowSurface();
                miniWindowTouch = true;
                miniWindowDownX = event.getRawX();
                miniWindowDownY = event.getRawY();
                return true;
            }
            if (!miniWindowTouch) return false;
            if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
                float dy = event.getRawY() - miniWindowDownY;
                float dx = Math.abs(event.getRawX() - miniWindowDownX);
                if (action == MotionEvent.ACTION_MOVE) {
                    setMiniWindowExtension(dy > dx ? miniWindowSpace * dy / (dy + dp(getContext(), 36)) : 0f);
                } else {
                    miniWindowTouch = false;
                    if (dy >= dp(getContext(), 60) && dy > dx) {
                        event(notificationKey, "banner mini-window pull threshold reached");
                        setMiniWindowExtension(miniWindowSpace * dy / (dy + dp(getContext(), 36)));
                        if (miniWindowOpener.handle(notificationKey, currentSbn, miniWindowTransitionSource())) {
                            if (banner == this && !removalPending) {
                                closing = true;
                                miniWindowLaunching = true;
                                setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                                windowParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                                windowManager.updateViewLayout(this, windowParams);
                            }
                            return true;
                        }
                        miniWindowAvailable = miniWindowOpener.handle(notificationKey, currentSbn, null);
                        invalidate();
                    }
                    resetMiniWindowDrag(true);
                }
            } else if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
                miniWindowTouch = false;
                resetMiniWindowDrag(true);
            }
            return true;
        }

        private BannerMiniWindowTransition.Source miniWindowTransitionSource() {
            return new BannerMiniWindowTransition.Source() {
                @Override public Rect bounds() {
                    getLocationOnScreen(revealLocation);
                    int left = revealLocation[0];
                    int top = revealLocation[1];
                    return new Rect(left, top + motionInset, left + getWidth(),
                            top + cardBottom() + Math.round(Math.min(miniWindowExtension, miniWindowSpace)));
                }

                @Override public boolean isVisible() {
                    return banner == BannerFrame.this && !removalPending && !renderingFailed
                            && isAttachedToWindow() && displayId == Display.DEFAULT_DISPLAY
                            && displayBlockedReason() == null;
                }

                @Override public void progress(float alpha) {
                    if (isVisible()) setAlpha(alpha);
                }

                @Override public void finish(String reason) {
                    if (banner == BannerFrame.this && !removalPending) dismissMain("mini-window-" + reason);
                }
            };
        }

        private int cardBottom() {
            return getHeight() - miniWindowSpace;
        }

        private void prepareMiniWindowSurface() {
            int color = NativeFocusAppearance.transitionColor(render.view(), render.context());
            miniWindowSurface.setColor(color);
            if (material.hasMaterial()) miniWindowSurface.setAlpha(Math.min(Color.alpha(color), 51));
            float radius = dp(getContext(), 24);
            View target = render.view();
            if (target.getOutlineProvider() != null) {
                miniWindowTemplateOutline.setEmpty();
                target.getOutlineProvider().getOutline(target, miniWindowTemplateOutline);
                if (miniWindowTemplateOutline.getRadius() > 0f) radius = miniWindowTemplateOutline.getRadius();
            }
            miniWindowRadius = Math.min(radius, (cardBottom() - motionInset) / 2f);
            // 模板保留原有材质和布局，只补绘原轮廓以外的延伸区。
            miniWindowOriginalOutline.reset();
            miniWindowOriginalOutline.addRoundRect(0f, motionInset, getWidth(), cardBottom(),
                    miniWindowRadius, miniWindowRadius, Path.Direction.CW);
        }

        private void setMiniWindowExtension(float extension) {
            if (miniWindowExtension == extension) return;
            miniWindowExtension = extension;
            invalidate();
        }

        private void resetMiniWindowDrag(boolean animate) {
            if (miniWindowReturn != null) {
                miniWindowReturn.cancel();
                miniWindowReturn = null;
            }
            if (miniWindowExtension == 0f) return;
            if (!animate || !ValueAnimator.areAnimatorsEnabled()) {
                setMiniWindowExtension(0f);
                return;
            }
            miniWindowReturn = ValueAnimator.ofFloat(miniWindowExtension, 0f);
            miniWindowReturn.setDuration(160L);
            miniWindowReturn.addUpdateListener(animator -> setMiniWindowExtension((float) animator.getAnimatedValue()));
            miniWindowReturn.start();
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            // ViewGroup.dispatchTouchEvent reaches here only if no native child owns the gesture.
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    bodyTap.begin(render, event.getX(), event.getY(), event.getEventTime());
                    return true;
                case MotionEvent.ACTION_MOVE:
                    bodyTap.move(event.getX(), event.getY());
                    break;
                case MotionEvent.ACTION_UP:
                    if (event.getX() >= 0 && event.getX() < getWidth()
                            && event.getY() >= 0 && event.getY() < cardBottom()
                            && bodyTap.finish(render, event.getX(), event.getY(), event.getEventTime())) {
                        // Synchronous delivery avoids Android's posted click reaching a newer frame.
                        performClick();
                    }
                    bodyTap.cancel();
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                case MotionEvent.ACTION_POINTER_UP:
                case MotionEvent.ACTION_CANCEL:
                case MotionEvent.ACTION_OUTSIDE:
                    bodyTap.cancel();
                    break;
            }
            return true;
        }

        @Override public boolean performClick() {
            // The listener validates current identity for touch and accessibility invocations.
            return super.performClick();
        }

        @Override protected void onAttachedToWindow() {
            try {
                super.onAttachedToWindow();
                materialObserver = getViewTreeObserver();
                materialObserver.addOnPreDrawListener(materialPreDraw);
                // Child dispatchAttach completes after this callback; invoke native setup later.
                mainHandler().post(attachedCallback);
            } catch (Throwable error) { renderingFailure("host attach", error); }
        }

        @Override protected void onConfigurationChanged(Configuration configuration) {
            try { super.onConfigurationChanged(configuration); }
            catch (Throwable error) { fail(notificationKey, "host configuration callback", error); }
            if (banner == this) dismiss("view-configuration-changed");
        }

        @Override protected void onDetachedFromWindow() {
            miniWindowTouch = false;
            resetMiniWindowDrag(false);
            cancelReveal();
            if (materialObserver != null && materialObserver.isAlive()) {
                materialObserver.removeOnPreDrawListener(materialPreDraw);
            }
            materialObserver = null;
            try { super.onDetachedFromWindow(); }
            catch (Throwable error) { fail(notificationKey, "host detach callback", error); }
            mainHandler().removeCallbacks(attachedCallback);
            if (banner == this && !removalPending) mainHandler().post(() -> {
                if (banner == this && !removalPending) dismissMain("window-detached");
            });
        }
    }

    private static int dp(Context context, int value) {
        return Math.max(1, Math.round(value * context.getResources().getDisplayMetrics().density));
    }

    private static String safe(String value, int max) {
        if (value == null) return "";
        String text = value.trim();
        if (text.length() > max) {
            int end = max;
            if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) end--;
            text = text.substring(0, end);
        }
        return text.replace('\n', ' ').replace('\r', ' ');
    }

    private void event(String key, String message) {
        synchronized (this) {
            long now = SystemClock.uptimeMillis();
            if (now - logPeriod >= 10_000L) { logPeriod = now; logCount = 0; }
            if (++logCount > 48) return;
        }
        try { logger.log("FocusBanner key=" + safe(key, 512) + " " + message); }
        catch (Throwable loggingError) { Log.e("FocusRestore", "FocusBanner logger failed", loggingError); }
    }

    private void fail(String stage, Throwable error) { fail(currentKey, stage, error); }

    private void fail(String key, String stage, Throwable error) {
        try { logger.error("FocusBanner key=" + safe(key, 512) + " " + stage, error); }
        catch (Throwable loggingError) { Log.e("FocusRestore", "FocusBanner error logger failed", loggingError); }
    }

    private static final class Geometry { int width; int left; int top; int maxHeight; int motionInset; }

    private static final class Prepared {
        final FocusBannerSource render;
        final Geometry geometry;
        final int measuredHeight;

        Prepared(FocusBannerSource render, Geometry geometry, int measuredHeight) {
            this.render = render;
            this.geometry = geometry;
            this.measuredHeight = measuredHeight;
        }
    }
}
