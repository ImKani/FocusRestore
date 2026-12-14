/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package com.hyperos3.focusrestore;

import android.animation.ValueAnimator;
import android.app.ActivityOptions;
import android.app.Application;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.media.session.MediaController;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcelable;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import org.json.JSONObject;
import android.text.TextUtils;
import android.util.Log;
import android.widget.RemoteViews;
import android.widget.TextView;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * libxposed/api 102.0.0 (Apache-2.0) entry using XposedModule.onPackageLoaded and
 * PackageLoadedParam. Framework lifecycle and class-loader contract:
 * https://libxposed.github.io/api/io/github/libxposed/api/XposedModuleInterface.PackageLoadedParam.html
 */
public final class HyperOS3FocusRestoreHook extends XposedModule {
    private static final String TAG = "HyperOS3FocusRestore";
    private static final String SYSTEM_UI = "com.android.systemui";

    // OS3 rejects the legacy miui.focus.rv when used as contentRemoteViews.
    private static final boolean FALLBACK_MAIN_RV_FOR_STATUS_BAR = false;

    /** Verbose diagnostics are debug-build only; see {@link #debug(String)}. */
    private static final boolean VERBOSE_LOG = BuildConfig.DEBUG;
    /** Cap on remembered notification keys for one-shot extras diagnosis. */
    private static final int MAX_DIAGNOSED_KEYS = 64;
    /** Insertion-ordered so eviction drops the oldest diagnosed key first. */
    private final Set<String> diagnosedExtrasKeys =
            Collections.newSetFromMap(new LinkedHashMap<String, Boolean>());
    /**
     * Island text most recently applied to each prompt view. {@code updateRemoteViews} runs on every
     * layout pass (the marquee animation alone causes many), so this lets a repeat pass skip both the
     * payload re-parse and the redundant view writes.
     */
    private final Map<Object, AppliedIslandText> appliedIslandTexts = new WeakHashMap<>();
    private final Map<View, CharSequence> originalPromptDescriptions = new WeakHashMap<>();
    private final Map<View, CharSequence> writtenPromptDescriptions = new WeakHashMap<>();
    /** UI 线程拥有；值只弱引用视图，避免 WeakHashMap 的值反向保活键。 */
    private final Map<Object, OS3ClockTimerBinding> clockTimerBindings = new WeakHashMap<>();
    /**
     * Notification keys whose focus prompt this module has already forced visible once. Forcing
     * {@code shouldShow} on every false leaves a stale icon after the user clicks the prompt, so the
     * override is deliberately one-shot: it pushes the converted notification onto the status bar and
     * then hands the prompt lifecycle back to HyperOS.
     */
    private final Set<String> forcedShouldShowKeys = Collections.synchronizedSet(new LinkedHashSet<>());
    private static final int MAX_FORCED_SHOULD_SHOW_KEYS = 64;

    private static final long SETTINGS_REFRESH_INTERVAL_MS = 1000L;
    private static final long CONVERTED_KEY_TTL_MS = 10L * 60L * 1000L;
    private static final long MARQUEE_ATTACH_TIMEOUT_MS = 2000L;
    private static final int MAX_CONVERTED_KEYS = 128;
    private static final String[] REMOTE_VIEWS_CONTAINER_FIELDS = {
            "mRemoteView", "mRemoteViews", "mRemoteViewContainer",
            "mContentRemoteView", "mContentRemoteViews", "mCustomViewContainer"
    };

    private static final Set<ClassLoader> INSTALLED_CLASS_LOADERS =
            Collections.newSetFromMap(new WeakHashMap<ClassLoader, Boolean>());
    private static final Object INSTALL_LOCK = new Object();
    private static final Object SETTINGS_READ_LOCK = new Object();
    private static final ExecutorService SETTINGS_EXECUTOR =
            Executors.newSingleThreadExecutor(command -> {
                Thread thread = new Thread(command, TAG + "-settings");
                thread.setDaemon(true);
                return thread;
            });

    private ClassLoader classLoader;
    /** Island view blocking is installed per plugin loader and re-armed when the plugin unloads. */
    private volatile boolean islandViewsBlocked;
    private volatile int islandControllerAddHooks;
    private SuppressedIslandLifecycle suppressedIslandLifecycle;
    private IslandCapabilityPublication islandCapabilityPublication;
    /** 设备通知的构造焦点通知通路；首次使用时创建。 */
    private DeviceNotificationFocusPoster deviceNotificationFocusPoster;
    /** 跟踪设备通知投递代次，OS3 仅对仍有效的本次投递重试显示。 */
    private long deviceFocusPostGeneration;
    private long deviceFocusDeliveredGeneration = -1;
    private int pendingDeviceFocusId = -1;
    // 主线程负责重试，同代只排一次；新的设备事件仍由原投递生命周期推进。
    private long os3DevicePromptRetrySequence = -1L;
    private String activeDeviceEventId;
    private long deviceChargeDeadline;
    private long lastDeviceChargeUpdate;
    private boolean deviceChargeSessionClosed;
    /** 同一同步命令经过 listener / StrongToast 时只投递一次；不按文案或时间猜测并吞掉后续事件。 */
    private final ThreadLocal<Boolean> deviceConversionPosted = new ThreadLocal<>();
    private volatile WeakReference<Object> deviceListenerRef = new WeakReference<>(null);
    private final DeviceChargingEventPolicy deviceChargingPolicy = new DeviceChargingEventPolicy();
    private volatile Context systemUiContext;
    private volatile ClassLoader islandMiniWindowPluginLoader;
    // FocusedTextView.startMarqueeLocal() copies this value into TextView.
    // -1 keeps long lyrics moving instead of stopping after one pass.
    private static final int MARQUEE_REPEAT_LIMIT = -1;
    private volatile HookSettings currentSettings = HookSettings.defaults();
    private long lastProviderReadAttemptMs = Long.MIN_VALUE;
    private long settingsReadGeneration;
    private boolean settingsReadQueued;
    private boolean hasSuccessfulProviderSettings;
    private DeferredSettingsLoader deferredSettingsLoader;
    private int providerSettingsState = Integer.MIN_VALUE;
    private final HookInstaller hookInstaller = new HookInstaller();
    private boolean modeCommonHooksInstalled;
    private boolean modeHooksInstalled;
    private int installedHookMode;
    private HyperOS4FocusController os4Controller;
    private IslandRuleSystemUi islandRuleSnapshots;
    // https://developer.android.com/reference/android/os/SystemClock#currentThreadTimeMillis()
    // Android 工作线程的 CPU 时间不计入调度等待，整条通知的截止时间仍由引擎控制。
    private final IslandRuleTextEngine islandRuleTextEngine = new IslandRuleTextEngine(
            () -> SystemClock.currentThreadTimeMillis() * 1_000_000L);
    private final Map<String, RuleTextCacheEntry> islandRuleTextCache =
            Collections.synchronizedMap(new HashMap<String, RuleTextCacheEntry>());
    private final Map<String, RuleRequestState> islandRuleRequests =
            Collections.synchronizedMap(new HashMap<String, RuleRequestState>());
    private final java.util.concurrent.atomic.AtomicLong ruleRequestGeneration =
            new java.util.concurrent.atomic.AtomicLong();
    private IslandRuleSetLoader.Snapshot activeRuleSnapshot;
    private OS3FocusDivider os3FocusDivider;
    private volatile FocusBannerController bannerController;
    private NativeFocusTemplateRenderer nativeBannerRenderer;
    private final Set<View> os3PromptViews = Collections.newSetFromMap(new WeakHashMap<>());
    /** 长按成立后同一次手势内的短按抑制；只有 OS3 提示视图需要，见 hookOS3TouchEntry。 */
    private final FocusShortPressSuppression suppression = new FocusShortPressSuppression();
    private Handler mainHandler;
    private SmallIconCapture smallIconCapture;
    private RomFocusVisibility visibilityPolicy;
    private final android.os.IBinder loadedProcessToken = new android.os.Binder();
    private volatile long appliedSettingsGeneration;
    private String lastLoadedReport;
    private android.database.ContentObserver loadedStatusRequests;
    private TextView pendingMarqueeText;
    private Runnable pendingMarqueeRunnable;
    private View.OnAttachStateChangeListener pendingMarqueeAttachListener;
    private Runnable pendingMarqueeAttachTimeout;
    private TextView activeMarqueeText;
    private View.OnAttachStateChangeListener activeMarqueeDetachListener;
    private ValueAnimator fallbackMarqueeAnimator;
    private FocusMarqueeProgress marqueeProgress;
    private int marqueeDistance;
    private boolean marqueeFits;
    private boolean resumeMarqueeWhenShown;
    private final View.OnLayoutChangeListener marqueeLayoutListener =
            (v, l, t, r, b, ol, ot, or, ob) -> refreshMarqueeViewport((TextView) v);
    private long marqueeGeneration;
    private final Map<TextView, OriginalWidthState> originalTextWidths =
            Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<View, ParentWidthState> originalParentWidths =
            Collections.synchronizedMap(new WeakHashMap<>());
    // 转换标记只在接管成功后设置，媒体和原生图标则可单独留有恢复状态。
    private final WeakIdentityMap<Boolean> convertedBeans = new WeakIdentityMap<>();
    private final Map<Object, Boolean> preMarkedOriginalFocus = Collections.synchronizedMap(
            new WeakHashMap<>());
    private final Set<Object> preMarkedIslands = Collections.synchronizedSet(
            Collections.newSetFromMap(new WeakHashMap<>()));
    private final WeakIdentityMap<OriginalBeanState> originalBeanStates = new WeakIdentityMap<>();
    private final WeakIdentityMap<WeakReference<Object>> promptCopyWriters = new WeakIdentityMap<>();
    private final Map<View, Integer> remoteViewsHiddenPrompts =
            Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<View, Map<View, Integer>> remoteViewsHiddenContainers =
            Collections.synchronizedMap(new WeakHashMap<>());
    /** Which notification the containers were hidden for, so a leaked hide can name itself. */
    private final Map<View, String> remoteViewsHiddenKeys =
            Collections.synchronizedMap(new WeakHashMap<>());
    private final LinkedHashMap<String, Long> convertedNotificationKeys =
            new LinkedHashMap<>(16, 0.75f, true);
    /** Keys observed as media notifications; bean callbacks can temporarily lose the media token. */
    private final Set<String> mediaNotificationKeys = Collections.synchronizedSet(new HashSet<>());
    private final Set<String> activeMediaNotificationKeys = Collections.synchronizedSet(new HashSet<>());
    /** OS4 跟随原生 top 媒体及岛的首次播放/暂停保留规则，不由 Entry 更新复活。 */
    private final MediaFocusLifecycleState mediaFocusLifecycle = new MediaFocusLifecycleState();
    /** Packages whose media notification the user dismissed from the shade (ROM lastDismissPkg). */
    private final Set<String> dismissedMediaPackages = Collections.synchronizedSet(new HashSet<>());
    /** Latest OS3 prompt controller, used to actively remove a dismissed media Focus bean. */
    private volatile WeakReference<Object> os3PromptControllerRef = new WeakReference<>(null);
    /**
     * OS3 隐藏时间要一并隐藏的视图字段：时钟正文、时钟座位（占位）与焦点分隔线。
     * ROM 自身的 hideClock 正是同时处理这三者，只藏 mClockView 会留下占位和分隔线。
     */
    private static final String[] OS3_TIME_VIEW_FIELDS = {"mClockView", "mClockSeat", "mFocusedNotLine"};
    /** 主线程拥有；状态不反向持有 Fragment，重建后不继承旧视图的隐藏快照。 */
    private final Map<Object, OS3ClockVisibility> os3ClockVisibility = new WeakHashMap<>();
    private boolean os3ClockRefreshQueued;
    private volatile Class<?> os3PromptControllerClass;
    private final FocusSwipeSelection os3SwipeSelection = new FocusSwipeSelection();
    private final ThreadLocal<OS3SwipeScope> os3SwipeScope = new ThreadLocal<>();
    private WeakReference<Object> os3SwipeOwner = new WeakReference<>(null);
    private int os3SwipeUser = Integer.MIN_VALUE;
    /** Latest OS3 media view controller, owner of the ROM's media output (cast) picker. */
    private volatile WeakReference<Object> mediaViewControllerRef = new WeakReference<>(null);
    /** Latest MiPlayPluginManager, owner of the MIUI 妙播 transfer panel plugin. */
    private volatile WeakReference<Object> miPlayPluginManagerRef = new WeakReference<>(null);
    private final ThreadLocal<Boolean> replayingFocusEntry = new ThreadLocal<>();
    private final Map<String, WeakReference<Object>> notificationEntries =
            Collections.synchronizedMap(new LinkedHashMap<>());
    private final FocusDisplayLedger focusDisplayWindows = new FocusDisplayLedger(SystemClock::elapsedRealtime);
    private final Runnable focusExpiryCheck = () -> {
        updateFocusExpiry();
        if (currentSettings.showExpiredFocusIcon) refreshExpiredFocusIcons();
    };
    private ExpiredFocusNotificationIcons expiredFocusIcons;
    private long lastFocusExpiryCheck;
    private long scheduledFocusExpiry = Long.MAX_VALUE;

    @Override
    public void onPackageLoaded(XposedModuleInterface.PackageLoadedParam lpparam) {
        FocusHookBridge.attach(this);
        String processName = Application.getProcessName();
        if (!SYSTEM_UI.equals(lpparam.getPackageName())
                || !SYSTEM_UI.equals(processName)) {
            return;
        }

        ClassLoader loadedClassLoader = lpparam.getDefaultClassLoader();
        if (loadedClassLoader == null) return;

        synchronized (INSTALL_LOCK) {
            if (!INSTALLED_CLASS_LOADERS.add(loadedClassLoader)) {
                return;
            }
        }
        classLoader = loadedClassLoader;
        log("entry loaded in " + lpparam.getPackageName() + "/" + processName
                + " version=" + BuildConfig.VERSION_NAME + " code=" + BuildConfig.VERSION_CODE
                + " debug=" + BuildConfig.DEBUG + " pid=" + android.os.Process.myPid()
                + " bannerEngine=native-template-v1");
        // ROM 会把本地 FEATURE_DYNAMIC_ISLAND 写成全局属性；先记录未经模块覆盖的原生能力。
        islandCapabilityPublication = new IslandCapabilityPublication(new IslandCapabilityPublication.Host() {
            @Override public boolean localSuppression() {
                return !BuildConfig.DEBUG || currentSettings.disableIslandProperty || currentSettings.disableIslandFeatureCache;
            }
            @Override public void debug(String message) { HyperOS3FocusRestoreHook.debug(message); }
            @Override public void error(String stage, Throwable failure) { HyperOS3FocusRestoreHook.this.error(stage, failure); }
        });
        islandCapabilityPublication.install(classLoader);
        hookDynamicIslandSystemProperty();
        disableDynamicIslandFeatureCache();
        hookNativeBannerPlugin();
        NativeBannerMaterial.install(classLoader);
        hookApplicationAttach();
        if (!com.hyperos3.focusrestore.BuildConfig.DEBUG
                || currentSettings.disableIslandFeatureCache) {
            hideDisplayCutoutPainting();
            hideStrongToastMask();
            hookDeviceNotificationConversion();
            if (BuildConfig.DEBUG) hookStatusBarTreeDump();
        }
        log("loading in " + lpparam.getPackageName() + "/" + processName
                + " awaiting persisted hook mode; default=OS"
                + FocusRestoreSettings.DEFAULT_HOOK_MODE);
    }

    private void hookNativeBannerPlugin() {
        try {
            nativeBannerRenderer = new NativeFocusTemplateRenderer(
                    new NativeFocusTemplateRenderer.Logger() {
                        @Override public void log(String message) {
                            HyperOS3FocusRestoreHook.this.log(message);
                        }
                        @Override public void error(String stage, Throwable throwable) {
                            HyperOS3FocusRestoreHook.this.error(stage, throwable);
                        }
                        @Override public void debug(String message) {
                            HyperOS3FocusRestoreHook.debug(message);
                        }
                    }, () -> {
                        FocusBannerController controller = bannerController;
                        if (controller != null) controller.onNativeSourceChanged();
                    }, key -> {
                        WeakReference<Object> reference = notificationEntries.get(key);
                        Object entry = reference == null ? null : reference.get();
                        Object row = getField(entry, "row");
                        return row instanceof View ? (View) row : null;
                    });
            new NativeFocusPluginDiscovery(new NativeFocusPluginDiscovery.Listener() {
                @Override public void onLoader(ClassLoader loader) {
                    islandMiniWindowPluginLoader = loader;
                    nativeBannerRenderer.install(loader);
                    blockDynamicIslandViews(loader);
                }
                @Override public void onUnloaded(ClassLoader loader) {
                    if (islandMiniWindowPluginLoader == loader) islandMiniWindowPluginLoader = null;
                    FocusBannerController controller = bannerController;
                    if (controller != null) controller.dismiss("native-plugin-unloaded");
                    // 构造的焦点通知是真实通知，插件卸载后不该继续留在通知栏。
                    if (deviceNotificationFocusPoster != null) deviceNotificationFocusPoster.cancel();
                    nativeBannerRenderer.onPluginDisconnected(loader);
                    islandViewsBlocked = false;
                    islandControllerAddHooks = 0;
                }
                @Override public void log(String message) {
                    HyperOS3FocusRestoreHook.this.log(message);
                }
                @Override public void error(String stage, Throwable throwable) {
                    HyperOS3FocusRestoreHook.this.error(stage, throwable);
                }
            }).install(classLoader);
        } catch (Throwable throwable) {
            error("native banner plugin discovery", throwable);
        }
    }

    private void logCapabilities(int hookMode) {
        Class<?> focusUtils = FocusReflection.findClass(classLoader,
                "com.android.systemui.statusbar.notification.utils.FocusUtils");
        if (hookMode == FocusRestoreSettings.HOOK_MODE_OS4) {
            Class<?> pipeline = FocusReflection.findClass(classLoader,
                    "com.android.systemui.statusbar.notification.collection.NotifPipeline");
            Class<?> statusBar = FocusReflection.findClass(classLoader,
                    "com.android.systemui.statusbar.phone.MiuiPhoneStatusBarView");
            log("capabilities configuredMode=OS4 installedMode=OS4 "
                    + FocusReflection.capability(focusUtils, "showOnStatusBar")
                    + " " + FocusReflection.capability(pipeline, "addCollectionListener")
                    + " " + FocusReflection.capability(statusBar, "onFinishInflate"));
            return;
        }
        Class<?> promptView = FocusReflection.findClass(classLoader,
                "com.android.systemui.statusbar.phone.FocusedNotifPromptView");
        Class<?> focusedText = FocusReflection.findClass(classLoader,
                "com.android.systemui.statusbar.widget.FocusedTextView");
        log("capabilities configuredMode=OS3 installedMode=OS3 "
                + FocusReflection.capability(focusUtils, "showOnStatusBar")
                + " " + FocusReflection.capability(promptView, "setData")
                + " " + FocusReflection.capability(promptView, "onFocusNotifPromptClicked")
                + " " + FocusReflection.capability(focusedText, "startMarqueeLocal"));
    }

    private synchronized void installConfiguredModeHooks() {
        if (modeHooksInstalled) {
            log("mode hooks already installed installedMode=OS" + installedHookMode
                    + " configuredMode=OS" + currentSettings.hookMode);
            return;
        }
        // 选定模式与安装就绪分开；部分安装重试仍沿用首次模式，不重装已成功的句柄。
        if (installedHookMode == 0) installedHookMode = currentSettings.hookMode;
        NativeFocusAppearance.setInstalledHookMode(installedHookMode);
        if (systemUiContext == null) {
            log("mode installation deferred: SystemUI context unavailable");
            return;
        }
        if (installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4) {
            NativeHunGlassParameterCapture.install(classLoader);
        }
        if (visibilityPolicy == null) {
            loadedStatusRequests = new android.database.ContentObserver(mainHandler) {
                @Override public void onChange(boolean selfChange) {
                    SETTINGS_EXECUTOR.execute(() -> {
                        synchronized (HyperOS3FocusRestoreHook.this) { lastLoadedReport = null; }
                        reportLoadedStatus();
                    });
                }
            };
            try {
                systemUiContext.getContentResolver().registerContentObserver(RuntimeStatus.REQUEST_URI, false, loadedStatusRequests);
            } catch (Throwable failure) { error("loaded status request observer", failure); }
            visibilityPolicy = new RomFocusVisibility(systemUiContext, classLoader, mainHandler,
                    installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4,
                    this::onVisibilityPolicyChanged, new RomFocusVisibility.Logger() {
                @Override public void log(String message) { HyperOS3FocusRestoreHook.this.debug(message); }
                @Override public void error(String stage, Throwable failure) {
                    HyperOS3FocusRestoreHook.this.error(stage, failure);
                }
            });
            visibilityPolicy.install();
        }
        hookNotificationEntries();
        boolean os4 = installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4;
        expiredFocusIcons = new ExpiredFocusNotificationIcons(hookInstaller, () -> {
            HookSettings settings = currentSettings;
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
        log("installing configuredMode=OS" + installedHookMode
                + " settings=" + currentSettings.describe());
        try {
            logCapabilities(installedHookMode);
        } catch (Throwable throwable) {
            error("logCapabilities", throwable);
        }
        if (installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4) {
            installSuppressedIslandLifecycle();
            installOS4Hooks();
        } else {
            installOS3Hooks();
        }
        if (!modeCommonHooksInstalled) {
        try {
            FocusQueueAccessibility.install(hookInstaller, view -> installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4
                    ? (os4Controller == null ? null : os4Controller.captureAccessibility(view))
                    : captureOS3Accessibility(view));
        } catch (Throwable failure) { error("queue accessibility installation", failure); }
        FocusSwipeTouchHandler.install(classLoader, (root, bounds) ->
                installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4
                        ? (os4Controller == null ? null : os4Controller.captureSwipe(root, bounds))
                        : captureOS3Swipe(root, bounds), this::focusTouchWidthPx, new FocusSwipeTouchHandler.Logger() {
            @Override public void log(String message) { HyperOS3FocusRestoreHook.this.log(message); }
            @Override public void error(String stage, Throwable failure) {
                HyperOS3FocusRestoreHook.this.error(stage, failure);
            }
        });
        new FocusScrollToTopGuard(this::isVisibleFocusRegion, new FocusScrollToTopGuard.Logger() {
            @Override public void log(String message) { HyperOS3FocusRestoreHook.this.log(message); }
            @Override public void error(String stage, Throwable error) {
                HyperOS3FocusRestoreHook.this.error(stage, error);
            }
        }).install(classLoader, installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4);
        modeCommonHooksInstalled = true;
        }
        modeHooksInstalled = installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4
                ? os4Controller != null && os4Controller.isInstalled()
                : hookInstaller.has("com.android.systemui.statusbar.notification.utils.FocusUtils", "showOnStatusBar")
                && hookInstaller.has("com.android.systemui.statusbar.phone.FocusedNotifPromptController", "shouldShow")
                && hookInstaller.has("com.android.systemui.statusbar.phone.FocusedNotifPromptView", "setData");
        if (modeHooksInstalled && deferredSettingsLoader != null) deferredSettingsLoader.cancel();
        log("mode installation ready=" + modeHooksInstalled + " installedMode=OS" + installedHookMode
                + " handles=" + hookInstaller.count() + " failures=" + hookInstaller.failedCount()
                + " detail=" + hookInstaller.failures());
        reportLoadedStatus();
    }

    private synchronized void reportLoadedStatus() {
        Context context = systemUiContext;
        if (context == null || installedHookMode == 0) return;
        int handles = hookInstaller.count() + (os4Controller == null ? 0 : os4Controller.installedHandles())
                + (visibilityPolicy == null ? 0 : visibilityPolicy.installedHandles());
        int failures = hookInstaller.failedCount() + (os4Controller == null ? 0 : os4Controller.failedHooks())
                + (visibilityPolicy == null ? 0 : visibilityPolicy.failedHooks());
        boolean privacyReady = visibilityPolicy != null && visibilityPolicy.ready();
        boolean chipsReady = os4Controller != null && os4Controller.nativeChipsReady();
        String signature = installedHookMode + ":" + modeHooksInstalled + ":" + handles + ":" + failures + ":" + appliedSettingsGeneration + ":" + privacyReady + ":" + chipsReady;
        if (signature.equals(lastLoadedReport)) return;
        if (BuildConfig.DEBUG && failures > 0 && firstDiagnosis("install-summary|" + installedHookMode
                + "|" + modeHooksInstalled + "|" + handles + "|" + failures)) {
            debug("hook installation summary mode=OS" + installedHookMode + " coreReady=" + modeHooksInstalled
                    + " failures=" + failures + " commonAndOS3=" + hookInstaller.failures()
                    + " os4=" + (os4Controller == null ? "{}" : os4Controller.hookFailures())
                    + " visibility=" + (visibilityPolicy == null ? "{}" : visibilityPolicy.hookFailures()));
        }
        Bundle report = new Bundle();
        report.putBinder("process_token", loadedProcessToken);
        report.putInt("version_code", BuildConfig.VERSION_CODE);
        report.putInt("pid", android.os.Process.myPid());
        report.putInt("mode", installedHookMode);
        report.putInt("handles", handles);
        report.putInt("failures", failures);
        report.putBoolean("ready", modeHooksInstalled);
        report.putBoolean("privacy_ready", privacyReady);
        report.putBoolean("chips_ready", chipsReady);
        report.putLong("config_generation", appliedSettingsGeneration);
        try {
            context.getContentResolver().call(SettingsProvider.URI, RuntimeStatus.REPORT, null, report);
            lastLoadedReport = signature;
        } catch (Throwable failure) { error("publish loaded status", failure); }
    }

    private boolean entryAllowed(Object entry) {
        return visibilityPolicy != null && visibilityPolicy.blocked(entry) == null;
    }

    private Object entryForKey(String key) {
        WeakReference<Object> reference = notificationEntries.get(key);
        return reference == null ? null : reference.get();
    }

    private void onVisibilityPolicyChanged() {
        SETTINGS_EXECUTOR.execute(this::reportLoadedStatus);
        FocusBannerController banner = bannerController;
        if (banner != null) banner.dismiss("visibility-policy-changed");
        if (os4Controller != null) {
            os4Controller.onVisibilityPolicyChanged();
            if (mainHandler != null) mainHandler.post(() -> {
                clearIslandRuleOverrides();
                os4Controller.refreshCurrentItems("rule-visibility-policy");
            });
        } else if (installedHookMode == FocusRestoreSettings.HOOK_MODE_OS3 && mainHandler != null) {
            mainHandler.post(() -> {
                clearIslandRuleOverrides();
                for (View prompt : promptViewsSnapshot()) {
                    Object bean = getField(prompt, "mData");
                    FocusData data = inspectBean(bean);
                    restoreOriginalBean(bean, data, "rule-visibility-policy");
                    patchBean(bean, "rule-visibility-policy");
                }
                refreshConvertedPromptTexts();
            });
        }
        Object controller = os3PromptControllerRef.get();
        if (controller != null && installedHookMode == FocusRestoreSettings.HOOK_MODE_OS3) {
            try { FocusReflection.callMethod(controller, "updateVisibilityCore"); }
            catch (Throwable failure) { error("OS3 visibility policy refresh", failure); }
        }
    }

    private void installSuppressedIslandLifecycle() {
        if (suppressedIslandLifecycle != null) return;
        suppressedIslandLifecycle = new SuppressedIslandLifecycle(new SuppressedIslandLifecycle.Host() {
            @Override public boolean isSuppressed() {
                HookSettings settings = currentSettings;
                return SuppressedIslandPolicy.active(
                        installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4, BuildConfig.DEBUG,
                        settings.disableIslandProperty, settings.disableIslandFeatureCache,
                        islandViewsBlocked, islandControllerAddHooks);
            }
            @Override public void debug(String message) { HyperOS3FocusRestoreHook.debug(message); }
            @Override public void error(String stage, Throwable failure) {
                HyperOS3FocusRestoreHook.error(stage, failure);
            }
        });
        suppressedIslandLifecycle.install(classLoader, systemUiContext, mainHandler);
    }

    private void startDeferredSettingsLoad() {
        if (deferredSettingsLoader != null || hasSuccessfulProviderSettings) return;
        Handler handler = mainHandler;
        if (handler == null) return;
        // 启动时 Provider 暂不可用不能使所有业务 Hook 永久缺席；只重读真实配置，不写入默认值。
        deferredSettingsLoader = new DeferredSettingsLoader((task, delayMs) -> {
            if (!handler.postDelayed(task, delayMs)) {
                throw new IllegalStateException("main handler rejected settings retry");
            }
            return () -> handler.removeCallbacks(task);
        }, () -> hasSuccessfulProviderSettings || reloadSettings(true), () -> {
            log("persisted settings became available; installing configured mode hooks");
            installConfiguredModeHooks();
        }, () -> log("mode hooks deferred settings load stopped (startup window exhausted or retry failed); "
                + "open module settings and check the preceding error, then restart SystemUI or device manually"),
                (stage, failure) -> error(stage, failure));
        deferredSettingsLoader.start();
    }

    /**
     * 任一后续读取成功后在主线程补装；幂等守卫固定首次持久化模式，后续不切换模式或重装。
     */
    private void installHooksAfterDeferredSettings() {
        if (modeHooksInstalled) return;
        Handler handler = mainHandler;
        if (handler == null) {
            // attach 钩子本身失败时没有主线程 Handler，也就没有可补装的安装时机。
            debug("mode hooks still uninstalled: main handler unavailable");
            return;
        }
        if (!handler.post(() -> {
            synchronized (HyperOS3FocusRestoreHook.this) {
                if (modeHooksInstalled) return;
                log("installing configured mode hooks after a successful settings read");
                installConfiguredModeHooks();
            }
        })) {
            error("install deferred mode hooks", new IllegalStateException("main handler rejected installation"));
        }
    }

    private boolean isVisibleFocusRegion(float x, float y, int displayId) {
        if (installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4) {
            return os4Controller != null && os4Controller.isVisibleFocusRegion(x, y, displayId);
        }
        synchronized (os3PromptViews) {
            for (View prompt : os3PromptViews) {
                if (prompt == null || getField(prompt, "mData") == null) continue;
                Object content = getField(prompt, "mContent");
                Object icon = getField(prompt, "mIcon");
                if ((content instanceof View && FocusScrollToTopGuard.containsVisible((View) content, x, y, displayId))
                        || (icon instanceof View && FocusScrollToTopGuard.containsVisible((View) icon, x, y, displayId))) {
                    return true;
                }
            }
        }
        return false;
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
    private void hookOS3TouchEntry() {
        try {
            Class<?> promptView = FocusReflection.findClass(classLoader,
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptView");
            if (promptView == null) {
                log("OS3 touch entry skipped: FocusedNotifPromptView missing");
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
                                log("OS3 short press suppressed within long press gesture action=" + action);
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
            log("OS3 touch entry hooked; short press gated at the gesture entry");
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
            if (owner.startsWith("com.hyperos3.focusrestore")) continue;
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
        HookSettings settings = currentSettings;
        if (settings == null) return "clickSettings=unloaded";
        return "clickSettings independentFocusBanner=" + settings.independentFocusBanner
                + " allowFocusClick=" + settings.allowFocusClick
                + " notificationRowClickFallback=" + settings.notificationRowClickFallback;
    }

    private void ensureIslandRuleSnapshots(Context context) {
        if (islandRuleSnapshots != null) return;
        islandRuleSnapshots = new IslandRuleSystemUi(context, mainHandler);
        islandRuleSnapshots.setSnapshotListener(this::onIslandRuleSnapshot);
    }

    private void onIslandRuleSnapshot(IslandRuleSetLoader.Snapshot snapshot) {
        if (snapshot == activeRuleSnapshot) return;
        activeRuleSnapshot = snapshot;
        clearIslandRuleOverrides();
        for (View prompt : promptViewsSnapshot()) {
            Object bean = getField(prompt, "mData");
            if (bean == null) continue;
            FocusData data = inspectBean(bean);
            restoreOriginalBean(bean, data, "islandRuleSnapshotChanged");
            patchBean(bean, "islandRuleSnapshotChanged");
        }
        if (installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4 && os4Controller != null) {
            os4Controller.refreshCurrentItems("island-rule-snapshot");
        }
        refreshConvertedPromptTexts();
        debug("rule snapshot state=" + (snapshot != null && snapshot.loaded ? "loaded" : "unavailable")
                + " generation=" + (snapshot == null ? -1L : snapshot.generation)
                + " activeRules=" + (snapshot == null ? 0 : snapshot.orderedActiveEntries.size()));
        if (BuildConfig.DEBUG && snapshot != null && snapshot.loaded) {
            debug("rule snapshot detail generation=" + snapshot.generation
                    + " revision=" + snapshot.ruleSet.revision + " entries=" + snapshot.ruleSet.entries.size()
                    + " rejected=" + snapshot.failures.size());
            for (IslandRuleSetLoader.Failure failure : snapshot.failures) {
                debug("rule snapshot rejected index=" + failure.declarationIndex
                        + " rule=" + safeRuleId(failure.ruleId) + " code=" + failure.code
                        + " decode=" + (failure.decodeError == null ? "none"
                        : failure.decodeError.code + " path=" + failure.decodeError.path));
            }
        }
    }

    private IslandCaptureOs3Source os3CaptureSource;
    private boolean os3CaptureInstalled;
    private void installOS3Hooks() {
        Context context = systemUiContext;
        if (context != null) {
            ensureIslandRuleSnapshots(context);
        }
        if (context != null && !os3CaptureInstalled) {
            os3CaptureInstalled = true;
            IslandCaptureSystemUi capture = IslandCaptureSystemUi.create(context, mainHandler, 3);
            if (capture != null) os3CaptureSource = IslandCaptureOs3Source.install(context, classLoader, hookInstaller, capture);
        }
        hookFocusCoordinatorMediaPromotion();
        hookOS3NotificationRemoval();
        hookShowOnStatusBar();
        hookMediaFocusedBeanRemoval();
        hookOS3SwipeSelection();
        hookMediaFocusYield();
        hookMediaNotificationLifecycle();
        hookOS3FocusHeadsUpResult();
        hookMediaOutputEntry();
        hookMiPlayProbe();
        hookFocusedParentParams();
        hookFocusedTextMarquee();
        hookPromptViewSetData();
        if (os3FocusDivider == null) {
            os3FocusDivider = new OS3FocusDivider(() -> currentSettings, HyperOS3FocusRestoreHook::error);
            os3FocusDivider.install(classLoader);
        }
        hookOS3DeviceIconTint();
        hookPromptShouldShow();
        hookOS3FocusVisibility();
        hookElementAnimationIntercept();
        hookOS3TouchEntry();
        hookDisableConvertedFocusClick();
        hookFocusLongPress();
        hookRemoteViewsErrors();
        log("installedMode=OS3");
    }

    private void installOS4Hooks() {
        Context context = systemUiContext;
        if (context == null) {
            error("installOS4Hooks", new IllegalStateException("SystemUI context unavailable"));
            return;
        }
        ensureIslandRuleSnapshots(context);
        if (os4Controller == null) {
        IslandCaptureSystemUi capture = IslandCaptureSystemUi.create(context, mainHandler, 4);
        synchronized (focusDisplayWindows) {
            focusDisplayWindows.clear();
        }
        os4Controller = new HyperOS4FocusController(classLoader, context,
                new HyperOS4FocusController.ItemFactory() {
                    @Override public void onCapturePipelineRegistered(boolean supported) {
                        clearIslandRuleOverrides();
                        if (capture != null) capture.pipelineRegistered(supported);
                    }

                    @Override public void onRuleEntryRemoved(Object notificationEntry, String key) {
                        Object value = notificationEntrySbn(notificationEntry);
                        removeIslandRuleRequest(key, notificationEntry,
                                value instanceof StatusBarNotification ? (StatusBarNotification) value : null);
                    }

                    @Override public void onCaptureEntry(Object owner, Object entry, String displayText) {
                        if (capture != null) capture.onEntry(owner, entry, () -> getField(entry, "mSbn"), displayText);
                    }
                    @Override
                    public HyperOS4FocusController.DisplayItem create(Object notificationEntry) {
                        return createOS4DisplayItem(notificationEntry);
                    }

                    @Override
                    public boolean isExpired(Object notificationEntry) {
                        return remainingDisplayMillis(notificationEntry) == 0L;
                    }

                    @Override public boolean isAllowed(Object notificationEntry) {
                        return entryAllowed(notificationEntry);
                    }

                    @Override public String blockedReason(Object notificationEntry) {
                        return visibilityPolicy == null ? "privacy-policy-unavailable"
                                : visibilityPolicy.blocked(notificationEntry);
                    }

                    @Override
                    public long expiryRemainingMillis(Object notificationEntry) {
                        return remainingDisplayMillis(notificationEntry);
                    }

                    @Override
                    public void onDisplayed(Object notificationEntry) {
                        markFocusDisplayed(inspectExpanded(notificationEntrySbn(notificationEntry)));
                    }

                    @Override
                    public HookSettings settings() {
                        return currentSettings;
                    }

                    @Override
                    public boolean clickNotificationRow(Object notificationEntry, String key) {
                        return performNotificationRowClick(notificationEntry, key, "OS4");
                    }

                    @Override
                    public Runnable captureNotificationRowClick(Object notificationEntry, String key) {
                        return captureLongPressRowClick(notificationEntry, key, "OS4");
                    }

                    @Override
                    public boolean showFocusBanner(View anchor, Object notificationEntry, String key) {
                        return showIndependentFocusBanner(anchor, notificationEntry, key, "OS4");
                    }

                    @Override
                    public void onNotificationRemoved(Object notificationEntry, String key) {
                        WeakReference<Object> ref = notificationEntries.get(key);
                        if (ref == null || ref.get() == notificationEntry) removeBannerNotification(key, notificationEntry);
                    }

                    @Override
                    public void dismissFocusBanner(String reason) {
                        FocusBannerController controller = bannerController;
                        if (controller != null) controller.dismiss(reason);
                    }

                    @Override public void onCapabilitiesChanged() {
                        SETTINGS_EXECUTOR.execute(HyperOS3FocusRestoreHook.this::reportLoadedStatus);
                    }
                }, new HyperOS4FocusController.Logger() {
                    @Override
                    public void log(String message) {
                        HyperOS3FocusRestoreHook.this.log(message);
                    }

                    @Override
                    public void error(String stage, Throwable throwable) {
                        HyperOS3FocusRestoreHook.this.error(stage, throwable);
                    }
                });
        }
        os4Controller.install();
        hookMediaNotificationLifecycle();
        hookMediaOutputEntry();
        hookMiPlayProbe();
        log("installedMode=OS4");
    }

    private void hookApplicationAttach() {
        try {
            hookInstaller.exact(Application.class, "attach", Context.class,
                    new FocusHookCallback() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.args[0] instanceof Context) {
                                Context attachedContext = (Context) param.args[0];
                                Context applicationContext = attachedContext.getApplicationContext();
                                systemUiContext = applicationContext != null
                                        ? applicationContext : attachedContext;
                                mainHandler = new Handler(attachedContext.getMainLooper());
                                if (BuildConfig.DEBUG && smallIconCapture == null) {
                                    smallIconCapture = new SmallIconCapture(systemUiContext, mainHandler);
                                }
                                log("SystemUI attach context available class="
                                        + systemUiContext.getClass().getName()
                                        + " applicationContext=" + (applicationContext != null)
                                        + "; loading persisted hook mode");
                                if (reloadSettings(true)) {
                                    installConfiguredModeHooks();
                                } else {
                                    log("mode hooks deferred: persisted settings unavailable; retrying for up to 60 seconds");
                                    startDeferredSettingsLoad();
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            error("hookApplicationAttach", t);
        }
    }

    private void hookNotificationEntries() {
        try {
            Class<?> entryClass = FocusReflection.findClass(classLoader,
                    "com.android.systemui.statusbar.notification.collection.NotificationEntry");
            hookInstaller.constructors(entryClass, new FocusHookCallback() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    rememberNotificationEntry(param.thisObject);
                }
            });
            hookInstaller.allMethods(entryClass, "setSbn", new FocusHookCallback() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    rememberNotificationEntry(param.thisObject);
                }
            });
            log("notification entry row fallback hooks installed");
        } catch (Throwable throwable) {
            error("hookNotificationEntries", throwable);
        }
    }

    private String notificationEntryKey(Object entry) {
        if (entry == null) return null;
        Object key = getField(entry, "key");
        if (key == null) key = getField(entry, "mKey");
        if (key instanceof String) return (String) key;
        Object sbn = notificationEntrySbn(entry);
        return sbn instanceof android.service.notification.StatusBarNotification
                ? ((android.service.notification.StatusBarNotification) sbn).getKey() : null;
    }

    private Object notificationEntrySbn(Object entry) {
        if (entry == null) return null;
        Object sbn = getField(entry, "mSbn");
        return sbn != null ? sbn : getField(entry, "sbn");
    }

    private void rememberNotificationEntry(Object entry) {
        if (entry == null) return;
        try {
            // OS4 exposes the key as a field; getKey() is absent on the tested ROM.
            String key = notificationEntryKey(entry);
            if (TextUtils.isEmpty(key)) return;
            synchronized (notificationEntries) {
                notificationEntries.put(key, new WeakReference<>(entry));
                Iterator<Map.Entry<String, WeakReference<Object>>> it =
                        notificationEntries.entrySet().iterator();
                while (notificationEntries.size() > 256 && it.hasNext()) {
                    it.next();
                    it.remove();
                }
            }
            Object sbn = notificationEntrySbn(entry);
            if (sbn instanceof android.service.notification.StatusBarNotification) {
                android.service.notification.StatusBarNotification notification =
                        (android.service.notification.StatusBarNotification) sbn;
                // 交付确认与横幅宿主无关：重启后还没画过横幅时也必须能确认构造的焦点通知已经生效。
                noteConstructedFocusNotification(notification);
                if (BuildConfig.DEBUG && "com.miui.voiceassist".equals(notification.getPackageName())
                        && firstDiagnosis("xiaoai-session|" + key + "|" + notification.getPostTime())) {
                    if (suppressedIslandLifecycle != null) {
                        suppressedIslandLifecycle.diagnose("xiaoai-notification");
                    }
                    if (islandCapabilityPublication != null) {
                        islandCapabilityPublication.diagnose("xiaoai-notification");
                    }
                    debug("island-lifecycle stage=xiaoai-notification key=" + key
                            + " postTime=" + notification.getPostTime()
                            + " islandViewsBlocked=" + islandViewsBlocked
                            + " controllerAddHooks=" + islandControllerAddHooks
                            + " propertySuppressed=" + currentSettings.disableIslandProperty
                            + " featureSuppressed=" + currentSettings.disableIslandFeatureCache);
                }
                FocusBannerController controller = bannerController;
                if (controller != null) controller.onNotificationChanged(key, notification);
            }
        } catch (Throwable throwable) {
            error("remember notification entry", throwable);
        }
    }

    /**
     * Wires the media banner's seamless-transfer icon to the ROM's own media output picker.
     *
     * <p>Source: static analysis of HyperOS 3 SystemUI APK
     * {@code os3系统界面_16.03.251211.r.apk}. {@code MiuiMediaViewControllerImpl$setSeamless$1$1
     * .onClick} calls {@code MediaOutputDialogManager.createAndShow(packageName, true,
     * seamlessButton, UserHandle.getUserHandleForUid(appUid), MediaData.token)}; FocusRestore
     * independently resolves the same manager from the ROM's media view controller and calls the
     * same public method instead of copying the plugin/妙播 implementation.
     *
     * <p>OS4 接口事实来源：用户提供的 MT MCP APK，SystemUI 17.03.260226.r
     * （versionCode 202602260）；MediaOutputDialogManager.createAndShow 的六参数重载，
     * MediaControlPanel$$ExternalSyntheticLambda8 调用末尾布尔参数为 false。
     * 出处：http://192.168.31.239:8787/mcp；
     * 上述 ROM 接口的具体版权所有者及私有协议许可未确认。
     */
    private void hookMediaOutputEntry() {
        try {
            Class<?> controller = FocusReflection.findClass(
                    "com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaViewControllerImpl",
                    classLoader);
            hookInstaller.allMethods(controller, "bindMediaData", new FocusHookCallback() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    mediaViewControllerRef = new WeakReference<>(param.thisObject);
                }
            });
            MediaNotificationBannerSource.setSeamlessOpener(this::openMediaPicker);
            log("media output picker hook installed");
        } catch (Throwable throwable) {
            error("hookMediaOutputEntry", throwable);
        }
    }

    private boolean openMediaOutputPicker(String key, Object mediaData, View anchor) {
        if (mediaData == null) return false;
        try {
            Object controller = mediaViewControllerRef.get();
            if (controller == null) {
                log("media output picker unavailable key=" + key + " reason=controller");
                return false;
            }
            Object lazy = getField(controller, "mediaOutputDialogManager");
            if (lazy == null) {
                log("media output picker unavailable key=" + key + " reason=manager-field");
                return false;
            }
            Object manager = FocusReflection.callMethod(lazy, "get");
            if (manager == null) return false;
            String packageName = stringValue(getField(mediaData, "packageName"));
            Object token = getField(mediaData, "token");
            Object uidValue = getField(mediaData, "appUid");
            int uid = uidValue instanceof Integer ? (Integer) uidValue : 0;
            Object userHandle = android.os.UserHandle.getUserHandleForUid(uid);
            // The ROM's createAndShow(View...) builds a DialogTransitionAnimator.Controller from the
            // anchor, which throws unless that View implements SystemUI's LaunchableView. Passing a
            // null anchor makes the ROM skip the transition controller entirely, so the system's own
            // media output picker still opens (without the unfold animation). The anchor is only
            // forwarded when it already satisfies the ROM's contract.
            View anchorView = null;
            if (anchor != null) {
                Class<?> launchableView = FocusReflection.findClass(
                        "com.android.systemui.animation.LaunchableView", classLoader);
                if (launchableView != null && launchableView.isInstance(anchor)) anchorView = anchor;
            }
            // OS4 接口多一个布尔参数，ROM 自身传 false；按已安装模式选择，保留 OS3 的旧接口。
            Method createAndShow;
            if (installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4) {
                createAndShow = FocusReflection.findMethodExact(manager.getClass(),
                        "createAndShow", String.class, boolean.class, View.class,
                        android.os.UserHandle.class, android.media.session.MediaSession.Token.class,
                        boolean.class);
                createAndShow.invoke(manager, packageName, true, anchorView, userHandle, token, false);
            } else {
                createAndShow = FocusReflection.findMethodExact(manager.getClass(),
                        "createAndShow", String.class, boolean.class, View.class,
                        android.os.UserHandle.class, android.media.session.MediaSession.Token.class);
                createAndShow.invoke(manager, packageName, true, anchorView, userHandle, token);
            }
            log("media output picker opened key=" + key + " package=" + packageName
                    + " animated=" + (anchorView != null));
            return true;
        } catch (Throwable throwable) {
            error("openMediaOutputPicker key=" + key, throwable);
            return false;
        }
    }

    /**
     * Diagnostic probe for the MIUI 妙播 (MiPlay) audio-transfer panel. It only records whether the
     * plugin and its own panel view can be obtained; nothing is attached, shown or modified.
     *
     * <p>Source: static analysis of HyperOS 3 SystemUI APK
     * {@code os3系统界面_16.03.251211.r.apk} and its plugin {@code miui.systemui.plugin}.
     * {@code MiPlayPluginManager.onPluginConnected} stores the connected plugin into
     * {@code mMiPlayPlugin}, and {@code MiPlayPluginImpl.showMiPlayDetailView} only calls
     * {@code QSControlMiPlayDetailContent.setDetailShowing} when the passed view is the plugin's own
     * panel from {@code createMiPlayDetailView()}; the ROM hosts that panel in
     * {@code ModalQSControlDetail}. The production transfer entry is now independently verified
     * and reused through {@link NativeMediaTransferEntry}; this probe remains diagnostic only.
     */
    private void hookMiPlayProbe() {
        try {
            Class<?> manager = FocusReflection.findClass(
                    "com.android.systemui.controlcenter.phone.controls.MiPlayPluginManager",
                    classLoader);
            hookInstaller.allMethods(manager, "onPluginConnected", new FocusHookCallback() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    miPlayPluginManagerRef = new WeakReference<>(param.thisObject);
                    log("MiPlay probe plugin connected " + describeMiPlayPlugin(param.thisObject));
                }
            });
            Class<?> modal = FocusReflection.findClass(
                    "com.android.systemui.statusbar.notification.modal.ModalQSControlDetail",
                    classLoader);
            hookInstaller.exact(modal, "setMiPlayPluginManager", manager,
                    new FocusHookCallback() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Object candidate = param.args == null || param.args.length == 0
                                    ? null : param.args[0];
                            if (candidate != null) {
                                miPlayPluginManagerRef = new WeakReference<>(candidate);
                            }
                        }
                    });
            log("MiPlay probe hooks installed");
        } catch (Throwable throwable) {
            error("hookMiPlayProbe", throwable);
        }
    }

    private String describeMiPlayPlugin(Object manager) {
        Object plugin = getField(manager, "mMiPlayPlugin");
        if (plugin == null) return "plugin=absent";
        String cta = systemUiContext == null
                ? "unknown" : String.valueOf(callQuietly(plugin, "isInterconnectionCTAAgree",
                        systemUiContext));
        return "plugin=" + plugin.getClass().getName()
                + " supportAudio=" + callQuietly(plugin, "supportMiPlayAudio")
                + " casting=" + callQuietly(plugin, "isAudioCasting")
                + " cta=" + cta;
    }

    /** True when the focus carries media content that is currently an active media notification. */
    private boolean isMediaFocus(FocusData data) {
        return data != null && data.mediaContent != null
                && activeMediaNotificationKeys.contains(data.key);
    }

    /** Opens the configured cast UI for a media notification key without showing the banner. */
    private boolean openMediaCast(String key, View anchor) {
        Object mediaData = MediaNotificationBannerSource.mediaDataFor(key);
        if (mediaData == null) {
            log("media cast direct rejected key=" + key + " reason=no-media-data");
            return false;
        }
        return openMediaPicker(key, mediaData, anchor);
    }

    /** Routes the seamless-transfer tap to the picker the user selected in settings. */
    private boolean openMediaPicker(String key, Object mediaData, View anchor) {
        boolean opened = currentSettings != null
                && currentSettings.mediaFocusCastPicker == FocusRestoreSettings.CAST_PICKER_MIPLAY
                && NativeMediaTransferEntry.open(mediaViewControllerRef.get(), anchor,
                        new NativeMediaTransferEntry.Logger() {
                            @Override public void log(String message) { debug(message + " key=" + key); }
                            @Override public void error(String stage, Throwable failure) {
                                HyperOS3FocusRestoreHook.this.error(stage + " key=" + key, failure);
                            }
                        });
        if (!opened) {
            if (currentSettings != null
                    && currentSettings.mediaFocusCastPicker == FocusRestoreSettings.CAST_PICKER_MIPLAY) {
                log("MiPlay panel unavailable key=" + key + " fallback=native");
            }
            opened = openMediaOutputPicker(key, mediaData, anchor);
        }
        // 保留失败时的横幅供重试；成功打开流转后只留下流转界面，避免两个窗口叠在一起。
        FocusBannerController controller = bannerController;
        if (opened && controller != null) controller.dismissForNotification(key, "media-output-opened");
        return opened;
    }

    private static Object callQuietly(Object target, String method, Object... args) {
        try {
            return FocusReflection.callMethod(target, method, args);
        } catch (Throwable throwable) {
            return "error:" + throwable.getClass().getSimpleName();
        }
    }

    /**
     * 来源：用户 MT MCP 只读 SystemUI 17.03.260226.r / 202602260。
     * MiuiMediaNotificationControllerImpl.access$setTopMediaData 与
     * MiuiMediaDismissRepository.setLastDismissPkg；ROM 版权所有者/协议未确认。
     * 媒体焦点同步不依赖被屏蔽的岛视图。
     */
    private void hookOS4MediaFocusSelection() {
        if (installedHookMode != FocusRestoreSettings.HOOK_MODE_OS4) return;
        try {
            Class<?> controller = FocusReflection.findClass(
                    "com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaNotificationControllerImpl",
                    classLoader);
            hookInstaller.allMethods(controller, "access$setTopMediaData", new FocusHookCallback() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args == null || param.args.length < 2) return;
                        Object data = param.args[1];
                        String next = data == null ? null : stringValue(getField(data, "notificationKey"));
                        Object repository = getField(param.args[0], "mediaDismissRepository");
                        String dismissed = stringValue(getField(repository, "lastDismissPkg"));
                        String pkg = data == null ? null : stringValue(getField(data, "packageName"));
                        if (!TextUtils.isEmpty(dismissed) && dismissed.equals(pkg)) next = null;
                        String previous = mediaFocusLifecycle.selectedKey();
                        mediaFocusLifecycle.onTopChanged(next,
                                data != null && Boolean.TRUE.equals(getField(data, "isPlaying")));
                        String selected = mediaFocusLifecycle.selectedKey();
                        debug("OS4 media top key=" + next + " selected=" + selected
                                + " previous=" + previous);
                        refreshOS4MediaFocus(previous);
                        if (!TextUtils.equals(previous, selected)) refreshOS4MediaFocus(selected);
                    } catch (Throwable throwable) {
                        error("OS4 media top lifecycle", throwable);
                    }
                }
            });
            Class<?> repository = FocusReflection.findClass(
                    "com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaDismissRepository",
                    classLoader);
            hookInstaller.exact(repository, "setLastDismissPkg", String.class,
                    new FocusHookCallback() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                String pkg = stringValue(param.args[0]);
                                if (TextUtils.isEmpty(pkg)) return;
                                // 5 秒仓库清理不代表卡片恢复；仅后续原生 top 回调能够重新选择。
                                dismissedMediaPackages.add(pkg);
                                String selected = mediaFocusLifecycle.selectedKey();
                                if (pkg.equals(packageNameOfKey(selected))) {
                                    mediaFocusLifecycle.onRemoved(selected);
                                    refreshOS4MediaFocus(selected);
                                }
                                hideDismissedMediaFocus(pkg);
                                debug("OS4 media dismissed pkg=" + pkg + " selected=" + selected);
                            } catch (Throwable throwable) {
                                error("OS4 media dismiss lifecycle", throwable);
                            }
                        }
                    });
        } catch (Throwable throwable) {
            error("hookOS4MediaFocusSelection", throwable);
        }
    }

    private void refreshOS4MediaFocus(String key) {
        if (TextUtils.isEmpty(key)) return;
        if (!mediaFocusLifecycle.isEligible(key)) {
            activeMediaNotificationKeys.remove(key);
            FocusBannerController banner = bannerController;
            if (banner != null) banner.dismissForNotification(key, "media-card-ineligible");
        }
        if (os4Controller != null) os4Controller.refreshMediaEntry(key);
    }

    private void hookMediaNotificationLifecycle() {
        hookOS4MediaFocusSelection();
        try {            Class<?> listener = FocusReflection.findClass(
                    "com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaNotificationControllerImpl$mediaDataListener$1",
                    classLoader);
            Class<?> mediaData = FocusReflection.findClass(
                    "com.android.systemui.media.controls.shared.model.MediaData", classLoader);
            FocusHookCallback mediaDataLoadedHook = new FocusHookCallback() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            String key = param.args == null || param.args.length == 0
                                    ? null : stringValue(param.args[0]);
                            Object loadedData = param.args == null || param.args.length < 3
                                    ? null : param.args[2];
                            if (TextUtils.isEmpty(key) || loadedData == null) return;
                            // 仅捕获 ROM 的 MediaData 供媒体横幅渲染；显示触发仍完全由
                            // 通知栏媒体 NotificationEntry 的添加/更新/移除生命周期决定。
                            MediaNotificationBannerSource.attachMediaData(key, loadedData);
                            FocusBannerController bannerControllerRef = bannerController;
                            if (bannerControllerRef != null) {
                                bannerControllerRef.refreshMediaContent(key);
                            }
                            // 用户划掉媒体通知时 ROM 只把该包记入 lastDismissPkg，媒体 Entry
                            // 仍在集合中，所以焦点必须跟随这一状态主动隐藏。
                            String lastDismissPkg = null;
                            try {
                                Object controller = getField(param.thisObject, "this$0");
                                Object dismissOwner = installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4
                                        ? getField(controller, "mediaDismissRepository") : controller;
                                lastDismissPkg = stringValue(getField(dismissOwner, "lastDismissPkg"));
                            } catch (Throwable ignored) {
                                lastDismissPkg = null;
                            }
                            String packageName = stringValue(getField(loadedData, "packageName"));
                            if (TextUtils.isEmpty(packageName)) {
                                debug("media data captured key=" + key);
                                return;
                            }
                            if (!TextUtils.isEmpty(lastDismissPkg)
                                    && lastDismissPkg.equals(packageName)) {
                                if (dismissedMediaPackages.add(packageName)) {
                                    log("media notification dismissed pkg=" + packageName);
                                    hideDismissedMediaFocus(packageName);
                                }
                            } else if (dismissedMediaPackages.remove(packageName)) {
                                log("media notification restored pkg=" + packageName);
                            }
                            debug("media data captured key=" + key);
                        }
                    };
            try {
                // OS3 exposes the MediaDataManager.Listener callback with an extra
                // immediately flag; OS4's listener uses the three-argument contract.
                hookInstaller.exact(listener, "onMediaDataLoaded", String.class,
                        String.class, mediaData, boolean.class, mediaDataLoadedHook);
                log("media data loaded hook signature=OS3");
            } catch (Throwable os3SignatureMissing) {
                hookInstaller.exact(listener, "onMediaDataLoaded", String.class,
                        String.class, mediaData, mediaDataLoadedHook);
                log("media data loaded hook signature=OS4");
            }
            hookInstaller.exact(listener, "onMediaDataRemoved", String.class,
                    boolean.class, new FocusHookCallback() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            String key = param.args == null || param.args.length == 0
                                    ? null : stringValue(param.args[0]);
                            if (TextUtils.isEmpty(key)) return;
                            MediaNotificationBannerSource.detachMediaData(key);
                            if (installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4) {
                                mediaFocusLifecycle.onRemoved(key);
                                refreshOS4MediaFocus(key);
                            }
                            debug("media data dropped key=" + key);
                        }
                    });
            log("media notification lifecycle hooks installed");
        } catch (Throwable throwable) {
            error("hookMediaNotificationLifecycle", throwable);
        }
    }

    private static String packageNameOfKey(String key) {
        if (TextUtils.isEmpty(key)) return null;
        int first = key.indexOf('|');
        if (first < 0) return null;
        int second = key.indexOf('|', first + 1);
        return second > first + 1 ? key.substring(first + 1, second) : null;
    }

    /**
     * Hides the media Focus for every tracked notification of a package the user dismissed from
     * the shade. The ROM keeps the media entry in the collection after the dismiss (it only
     * records {@code lastDismissPkg}), so the removal must be driven explicitly here.
     */
    private void hideDismissedMediaFocus(final String packageName) {
        if (TextUtils.isEmpty(packageName) || mainHandler == null) return;
        mainHandler.post(new Runnable() {
            @Override public void run() {
                try {
                    if (!dismissedMediaPackages.contains(packageName)) return;
                    List<String> dismissedKeys = new ArrayList<>();
                    synchronized (mediaNotificationKeys) {
                        for (String key : mediaNotificationKeys) {
                            if (packageName.equals(packageNameOfKey(key))
                                    && (installedHookMode != FocusRestoreSettings.HOOK_MODE_OS4
                                    || !mediaFocusLifecycle.isEligible(key))) dismissedKeys.add(key);
                        }
                        for (String key : dismissedKeys) {
                            mediaNotificationKeys.remove(key);
                            activeMediaNotificationKeys.remove(key);
                            MediaNotificationBannerSource.detachMediaData(key);
                            WeakReference<Object> reference = notificationEntries.get(key);
                            Object entry = reference == null ? null : reference.get();
                            if (entry != null) clearPreMark(notificationEntrySbn(entry), true);
                        }
                    }
                    Object controller = os3PromptControllerRef.get();
                    Class<?> controllerClass = os3PromptControllerClass;
                    for (String key : dismissedKeys) {
                        if (installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4) {
                            refreshOS4MediaFocus(key);
                            continue;
                        }
                        WeakReference<Object> reference = notificationEntries.get(key);
                        Object entry = reference == null ? null : reference.get();
                        if (controller == null || controllerClass == null || entry == null) continue;
                        try {
                            FocusReflection.callStaticMethod(controllerClass,
                                    "-$$Nest$mremoveFocusedNotifBean", controller, entry);
                        } catch (Throwable throwable) {
                            error("hideDismissedMediaFocus removeFocusedNotifBean key=" + key,
                                    throwable);
                        }
                    }
                    if (!dismissedKeys.isEmpty()) {
                        log("media Focus hidden for dismissed pkg=" + packageName
                                + " keys=" + dismissedKeys.size());
                    }
                } catch (Throwable throwable) {
                    error("hideDismissedMediaFocus pkg=" + packageName, throwable);
                }
            }
        });
    }

    private void hookMediaFocusedBeanRemoval() {
        try {
            Class<?> controller = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptController",
                    classLoader);
            os3PromptControllerClass = controller;
            hookInstaller.allMethods(controller,
                    "-$$Nest$mremoveFocusedNotifBean", new FocusHookCallback() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.args != null && param.args.length >= 2) {
                                os3PromptControllerRef = new WeakReference<>(param.args[0]);
                            }
                            if (!currentSettings.mediaFocusEnabled || param.args == null
                                    || param.args.length < 2) return;
                            Object entry = param.args[1];
                            String key = notificationEntryKey(entry);
                            if (!TextUtils.isEmpty(key) && mediaNotificationKeys.contains(key)) {
                                param.setResult(null);
                                log("blocked media removeFocusedNotifBean key=" + key);
                            }
                        }
                    });
            log("OS3 media FocusedNotifBean removal hook installed");
        } catch (Throwable throwable) {
            error("hookMediaFocusedBeanRemoval", throwable);
        }
    }

    private static final String MEDIA_YIELD_EXTRA = "focusRestore:yieldedMediaBeans";

    /**
     * Keeps media Focus below every ordinary Focus: when the prompt bean map holds both, the ROM
     * selects the current bean by map iteration order, so a media bean can block an ordinary one.
     * While an ordinary bean exists this hook temporarily removes media beans for the ROM's own
     * selection pass and restores them afterwards, so the ordinary Focus is shown and the media
     * Focus reappears once the ordinary Focus is gone.
     */
    private void hookMediaFocusYield() {
        try {
            Class<?> controller = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptController",
                    classLoader);
            hookInstaller.allMethods(controller, "update", new FocusHookCallback() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!currentSettings.mediaFocusEnabled) return;
                    Object map = currentPromptBeanMap(param.thisObject);
                    if (!(map instanceof Map)) return;
                    boolean hasOrdinary = false;
                    for (Object value : ((Map<?, ?>) map).values()) {
                        FocusData candidate = inspectBean(value);
                        if (candidate != null && candidate.mediaContent == null) {
                            hasOrdinary = true;
                            break;
                        }
                    }
                    if (!hasOrdinary) return;
                    List<Object> mediaBeans = new ArrayList<>();
                    Iterator<?> iterator = ((Map<?, ?>) map).entrySet().iterator();
                    while (iterator.hasNext()) {
                        Object bean = ((Map.Entry<?, ?>) iterator.next()).getValue();
                        FocusData candidate = inspectBean(bean);
                        if (candidate != null && candidate.mediaContent != null) {
                            mediaBeans.add(bean);
                            iterator.remove();
                        }
                    }
                    if (!mediaBeans.isEmpty()) {
                        param.setObjectExtra(MEDIA_YIELD_EXTRA, mediaBeans);
                        log("media Focus yielded during update beans=" + mediaBeans.size());
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object extra = param.getObjectExtra(MEDIA_YIELD_EXTRA);
                    if (!(extra instanceof List)) return;
                    Object map = currentPromptBeanMap(param.thisObject);
                    if (!(map instanceof Map)) return;
                    for (Object bean : (List<?>) extra) {
                        FocusData data = inspectBean(bean);
                        if (data == null || TextUtils.isEmpty(data.key)) continue;
                        ((Map<Object, Object>) map).put(data.key, bean);
                    }
                }
            });
            log("OS3 media Focus yield hook installed");
        } catch (Throwable throwable) {
            error("hookMediaFocusYield", throwable);
        }
    }

    /**
     * OS3 接口来源：用户 APK MCP，SystemUI 16.03.251211.r，
     * FocusedNotifPromptController.update/getBeanMap/shouldShow；版权所有者小米，私有协议许可未确认。
     * update 从 getBeanMap 的快照选择候选；独立提供仅本轮选择用的副本，原始通知和 bean 表保留。
     */
    private void hookOS3SwipeSelection() {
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
                        if (!currentSettings.focusSwipeEnabled) {
                            os3SwipeSelection.clear();
                            return;
                        }
                        Object user = getField(param.thisObject, "mCurrentUserId");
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
                                FocusData data = inspectBean(entry.getValue());
                                if (data != null && os3SwipeSelection.allows(data.key)
                                        && !isFocusDisplayExpired(data)) {
                                    selected.put(entry.getKey(), entry.getValue());
                                } else {
                                    // ROM 原 update 会清全表的 prompting 标记；隐藏候选留在真实表中，
                                    // 因此副本筛选时也清它的旧标记，避免通知图标仍认为旧焦点在显示。
                                    Object expanded = getField(entry.getValue(), "sbn");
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
                        if (currentSettings.focusSwipeEnabled && !param.hasThrowable()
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
            log("OS3 focus swipe selection=hooked notificationMapRetained=true");
        } catch (Throwable failure) { error("hookOS3SwipeSelection", failure); }
    }

    private void syncOS3SwipeSelection(Map<?, ?> map, Object controller) {
        ArrayList<String> keys = new ArrayList<>();
        for (Object bean : map.values()) {
            FocusData data = inspectBean(bean);
            if (data == null || TextUtils.isEmpty(data.key) || isFocusDisplayExpired(data)) continue;
            if (data.mediaContent != null && !activeMediaNotificationKeys.contains(data.key)) continue;
            keys.add(data.key);
        }
        // 当前项仍由 ROM 自动选；其他项固定排序，内容更新不重排手动隐藏队列。
        Collections.sort(keys);
        FocusData current = inspectBean(getField(controller, "mCurrentNotifBean"));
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

    private FocusSwipeTouchHandler.Target captureOS3Swipe(View root, Rect bounds) {
        if (!currentSettings.focusSwipeEnabled) return null;
        Object controller = os3SwipeOwner.get();
        if (controller == null || !os3SwipeSelection.hasCandidates()
                || getBooleanField(controller, "mNotificationPanelExpand", false)
                || getBooleanField(controller, "mControlPanelExpand", false)) return null;
        View prompt = null;
        for (View candidate : promptViewsSnapshot()) {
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
            FocusData data = inspectBean(getField(prompt, "mData"));
            if (data == null || !TextUtils.equals(data.key, os3SwipeSelection.selected())) return null;
            key = data.key;
            WeakReference<Object> reference = notificationEntries.get(key);
            entry = reference == null ? null : reference.get();
            Object sbn = notificationEntrySbn(entry);
            if (!(sbn instanceof StatusBarNotification)) return null;
            stamp = ((StatusBarNotification) sbn).getPostTime();
            Rect contentBounds = new Rect();
            Object content = getField(prompt, "mContent");
            Object icon = getField(prompt, "mIcon");
            if (content instanceof View) ((View) content).getGlobalVisibleRect(contentBounds);
            Rect iconBounds = new Rect();
            if (icon instanceof View && ((View) icon).getGlobalVisibleRect(iconBounds)) contentBounds.union(iconBounds);
            if (contentBounds.isEmpty()) return null;
            bounds.set(contentBounds);
        }
        return new FocusSwipeTouchHandler.Target() {
            @Override public boolean current() {
                if (!currentSettings.focusSwipeEnabled || os3SwipeOwner.get() != controller
                        || revision != os3SwipeSelection.revision()
                        || !pressedPrompt.isAttachedToWindow()) return false;
                FocusLongPressGesture longPress = promptLongPressGesture(pressedPrompt);
                if (longPress != null && longPress.consumed()) return false;
                if (key == null) return os3SwipeSelection.selected() == null;
                FocusData current = inspectBean(getField(pressedPrompt, "mData"));
                WeakReference<Object> reference = notificationEntries.get(key);
                Object sbn = notificationEntrySbn(entry);
                return reference != null && reference.get() == entry && current != null
                        && TextUtils.equals(key, current.key) && !isFocusDisplayExpired(current)
                        && entryAllowed(entry)
                        && sbn instanceof StatusBarNotification
                        && ((StatusBarNotification) sbn).getPostTime() == stamp;
            }
            @Override public void swipe(boolean towardsEnd) {
                if (!current() || !os3SwipeSelection.swipe(towardsEnd, revision)) return;
                FocusBannerController banner = bannerController;
                if (banner != null) banner.dismiss("focus-swiped");
                log("OS3 focus swipe direction=" + (towardsEnd ? "right" : "left")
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

    private FocusQueueAccessibility.Target captureOS3Accessibility(View view) {
        boolean prompt = false;
        for (View candidate : promptViewsSnapshot()) if (candidate == view) { prompt = true; break; }
        if (!prompt && os3SwipeSelection.manual() && os3SwipeSelection.selected() == null) {
            for (Object fragment : new ArrayList<>(os3ClockVisibility.keySet())) {
                if (os3TimeView(fragment, 0) == view) { prompt = true; break; }
            }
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
                FocusBannerController banner = bannerController;
                if (banner != null) banner.dismiss("queue-automatic");
                try { FocusReflection.callMethod(owner, "update", 0); }
                catch (Throwable failure) { error("OS3 accessible automatic selection", failure); }
            }
        };
    }

    private Object currentPromptBeanMap(Object promptController) {
        if (promptController == null) return null;
        try {
            Object userIdValue = getField(promptController, "mCurrentUserId");
            int userId = userIdValue instanceof Integer ? (Integer) userIdValue : 0;
            return FocusReflection.callMethod(promptController, "getBeanMap", userId);
        } catch (Throwable throwable) {
            return null;
        }
    }

    /**
     * SystemUI 16.03.251211.r 的 FocusedNotifPromptController 按条目 headsUp 门控焦点
     * 交接。接口来源见 Knowledge/rom/os3-prompt-gates-and-ownership.md；小米私有实现
     * 许可未确认。沿用媒体处理入口，另识别本模块当前构造的设备提示。
     */
    private void hookOS3FocusHeadsUpResult() {
        try {
            Class<?> controller = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptController",
                    classLoader);
            Class<?> entryClass = FocusReflection.findClass(
                    "com.android.systemui.statusbar.notification.collection.NotificationEntry",
                    classLoader);
            hookInstaller.exact(controller, "onNotifHeadsUpResult",
                    entryClass, boolean.class, new FocusHookCallback() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!Boolean.TRUE.equals(param.args[1])) return;
                            Object entry = param.args[0];
                            if (isPendingOS3DeviceEntry(entry)) {
                                // 仅归正当前设备提示条目的标记。全局 heads-up 和动画门控仍由 shouldShow 处理。
                                param.args[1] = Boolean.FALSE;
                                String key = notificationEntryKey(entry);
                                if (BuildConfig.DEBUG && firstDiagnosis("os3-device-heads-up|" + key)) {
                                    debug("device stage=os3-prompt result=entry-heads-up-cleared key=" + key);
                                }
                                return;
                            }
                            if (!currentSettings.mediaFocusEnabled) return;
                            String key = notificationEntryKey(entry);
                            if (!TextUtils.isEmpty(key) && mediaNotificationKeys.contains(key)) {
                                param.args[1] = Boolean.FALSE;
                                log("media heads-up suppressed for focus key=" + key);
                            }
                        }
                    });
            log("OS3 focus heads-up result hook installed");
        } catch (Throwable throwable) {
            error("hookOS3FocusHeadsUpResult", throwable);
        }
    }

    private boolean isPendingOS3DeviceEntry(Object entry) {
        Object candidate = notificationEntrySbn(entry);
        if (!(candidate instanceof android.service.notification.StatusBarNotification)) return false;
        android.service.notification.StatusBarNotification sbn =
                (android.service.notification.StatusBarNotification) candidate;
        if (!SYSTEM_UI.equals(sbn.getPackageName()) || sbn.getUid() != android.os.Process.myUid()) return false;
        Notification notification = sbn.getNotification();
        Bundle extras = notification == null ? null : notification.extras;
        if (extras == null || !extras.getBoolean(DeviceNotificationFocusPoster.EXTRA_MODULE_MARKER, false)) return false;
        long sequence = extras.getLong(DeviceNotificationFocusPoster.EXTRA_POST_SEQUENCE, -1L);
        return sequence > 0L && isPendingDeviceFocus(sbn.getId(), sequence);
    }

    private void hookFocusCoordinatorMediaPromotion() {
        try {
            Class<?> listener = FocusReflection.findClass(
                    "com.android.systemui.statusbar.notification.focus.FocusCoordinator$3",
                    classLoader);
            hookInstaller.allMethods(listener, "onEntryAdded", new FocusHookCallback() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(replayingFocusEntry.get())) return;
                    Object entry = param.args == null || param.args.length == 0
                            ? null : param.args[0];
                    promoteMediaEntry(param.thisObject, entry, "onEntryAdded");
                }
            });
            hookInstaller.allMethods(listener, "onEntryUpdated", new FocusHookCallback() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(replayingFocusEntry.get())) return;
                    Object entry = param.args == null || param.args.length == 0
                            ? null : param.args[0];
                    promoteMediaEntry(param.thisObject, entry, "onEntryUpdated");
                }
            });
            hookInstaller.allMethods(listener, "onEntryRemoved", new FocusHookCallback() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Object entry = param.args == null || param.args.length == 0
                            ? null : param.args[0];
                    String key = notificationEntryKey(entry);
                    if (!TextUtils.isEmpty(key)) {
                        activeMediaNotificationKeys.remove(key);
                        mediaNotificationKeys.remove(key);
                        MediaNotificationBannerSource.detachMediaData(key);
                        String packageName = packageNameOfKey(key);
                        if (!TextUtils.isEmpty(packageName)) {
                            dismissedMediaPackages.remove(packageName);
                        }
                    }
                }
            });
            log("OS3 media FocusCoordinator promotion hooks installed");
        } catch (Throwable throwable) {
            error("hookFocusCoordinatorMediaPromotion", throwable);
        }
    }

    private void replayFocusEntryAdded(Object listener, Object entry, String key) {
        try {
            Method onEntryAdded = listener.getClass().getDeclaredMethod(
                    "onEntryAdded", entry.getClass());
            onEntryAdded.setAccessible(true);
            replayingFocusEntry.set(Boolean.TRUE);
            FocusHookBridge.invokeOriginalMethod(onEntryAdded, listener, new Object[]{entry});
            log("replayed FocusCoordinator.onEntryAdded for media key=" + key);
        } catch (Throwable throwable) {
            error("replay FocusCoordinator.onEntryAdded key=" + key, throwable);
        } finally {
            replayingFocusEntry.remove();
        }
    }

    private void promoteMediaEntry(Object listener, Object entry, String stage) {
        if (!currentSettings.mediaFocusEnabled || entry == null) return;
        try {
            Object expanded = notificationEntrySbn(entry);
            FocusData data = inspectExpanded(expanded);
            if (data == null || TextUtils.isEmpty(data.key)) return;

            if (data.mediaContent == null) {
                activeMediaNotificationKeys.remove(data.key);
                mediaNotificationKeys.remove(data.key);
                clearPreMark(expanded, true);
                return;
            }
            if (dismissedMediaPackages.contains(data.packageName)) {
                activeMediaNotificationKeys.remove(data.key);
                mediaNotificationKeys.remove(data.key);
                clearPreMark(expanded, true);
                return;
            }
            activeMediaNotificationKeys.add(data.key);
            mediaNotificationKeys.add(data.key);
            boolean originalFocus = getBooleanField(expanded, "mIsFocusNotification", false);
            if (originalFocus) return;
            preMarkedOriginalFocus.put(expanded, false);
            preMarkedIslands.add(expanded);
            FocusReflection.setBooleanField(expanded, "mIsFocusNotification", true);
            if ("onEntryUpdated".equals(stage) && listener != null) {
                replayFocusEntryAdded(listener, entry, data.key);
            }
            log(stage + " promoted media to Focus key=" + data.key
                    + " package=" + data.packageName);
        } catch (Throwable throwable) {
            error(stage + " promoteMediaEntry", throwable);
        }
    }

    private void hookOS3NotificationRemoval() {
        try {
            Class<?> eventClass = FocusReflection.findClass(classLoader,
                    "com.android.systemui.statusbar.notification.collection.notifcollection.EntryRemovedEvent");
            Set<?> hooks = hookInstaller.allMethods(eventClass, "dispatchToListener",
                    new FocusHookCallback() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Object entry = getField(param.thisObject, "entry");
                            String key = notificationEntryKey(entry);
                            if (TextUtils.isEmpty(key)) return;
                            WeakReference<Object> ref = notificationEntries.get(key);
                            // A delayed removal must not close a newer same-key entry.
                            if (ref == null || ref.get() == entry) removeBannerNotification(key, entry);
                        }
                    });
            log("OS3 banner removal hooks=" + hooks.size());
        } catch (Throwable throwable) {
            error("OS3 banner notification removal", throwable);
        }
    }

    private void removeBannerNotification(String key, Object entry) {
        if (TextUtils.isEmpty(key)) return;
        Object removedNotification = notificationEntrySbn(entry);
        if (removedNotification instanceof StatusBarNotification) {
            focusDisplayWindows.removed(key, ((StatusBarNotification) removedNotification).getPostTime());
        }
        notificationEntries.remove(key);
        os3SwipeSelection.remove(key);
        mediaNotificationKeys.remove(key);
        activeMediaNotificationKeys.remove(key);
        FocusBannerController controller = bannerController;
        if (controller != null) controller.onNotificationRemoved(key);
        Object removed = notificationEntrySbn(entry);
        StatusBarNotification removedSbn = removed instanceof StatusBarNotification
                ? (StatusBarNotification) removed : null;
        removeIslandRuleRequest(key, entry, removedSbn);
        if (mainHandler != null) mainHandler.post(() -> {
            if (marqueeProgress != null && key.equals(marqueeProgress.key)
                    && (removedSbn != null ? marqueeProgress.postTime == removedSbn.getPostTime()
                    : entryForKey(key) == null)) cancelCurrentMarquee();
            for (OS3ClockTimerBinding binding : new ArrayList<>(clockTimerBindings.values())) {
                if (binding.key.equals(key) && (removedSbn == null
                        || binding.postTime <= removedSbn.getPostTime())) binding.close();
            }
        });
        if (nativeBannerRenderer != null) nativeBannerRenderer.onNotificationRemoved(key, removedSbn);
    }

    private boolean showIndependentFocusBanner(View anchor, Object directEntry, String key,
                                               String mode) {
        if (TextUtils.isEmpty(key)) {
            log(mode + " independent banner rejected reason=missing-key");
            return false;
        }
        Object entry = directEntry;
        if (entry == null) {
            WeakReference<Object> ref = notificationEntries.get(key);
            entry = ref == null ? null : ref.get();
        }
        FocusData data = inspectExpanded(notificationEntrySbn(entry));
        return showIndependentFocusBanner(anchor, data, key, mode);
    }

    private boolean showIndependentFocusBanner(View anchor, FocusData data, String key,
                                               String mode) {
        if (!entryAllowed(entryForKey(key))) return false;
        // 媒体焦点仅在“启用媒体焦点通知”开启时才算数：关闭开关后
        // activeMediaNotificationKeys 里可能仍留有旧 key，不应再走媒体横幅或直接流转。
        boolean isMedia = isMediaFocus(data);
        boolean mediaFocus = isMedia && currentSettings.mediaFocusEnabled;
        if (currentSettings.mediaFocusCastDirect && mediaFocus) {
            // 点击媒体焦点直接展开流转界面，替代媒体横幅。
            return openMediaCast(data.key, anchor);
        }
        // 媒体焦点始终可点击：未选“直接展开流转界面”时点击即展开媒体横幅，不再回退到
        // 普通通知的原生模板（媒体通知没有原生 V3 焦点参数，回退必然失败、表现为无反应）。
        boolean mediaBanner = mediaFocus;
        if (!mediaBanner && !currentSettings.independentFocusBanner) {
            // 0.37.12：这条早退原来完全无声，会让"独立横幅没弹出来"无法归因；带上媒体判定与开关值。
            debug(mode + " independent banner skipped key=" + key + " reason=independent-banner-off"
                    + " isMedia=" + isMedia + " mediaFocusEnabled=" + currentSettings.mediaFocusEnabled);
            return false;
        }
        if (mainHandler == null || Looper.myLooper() != mainHandler.getLooper()) {
            log(mode + " independent banner rejected key=" + key + " reason=thread");
            return false;
        }
        if (data == null || data.notification == null || TextUtils.isEmpty(key)) {
            log(mode + " independent banner rejected key=" + key + " reason=notification");
            return false;
        }
        try {
            StatusBarNotification sbn = data.sbn;
            if (sbn == null) {
                WeakReference<Object> ref = notificationEntries.get(key);
                Object candidate = notificationEntrySbn(ref == null ? null : ref.get());
                if (candidate instanceof StatusBarNotification) sbn = (StatusBarNotification) candidate;
            }
            if (sbn == null || !key.equals(sbn.getKey())) {
                log(mode + " native banner rejected key=" + key + " reason=real-sbn-missing-or-stale");
                return false;
            }
            if (mediaBanner) {
                if (!MediaNotificationBannerSource.isAvailable(sbn)) {
                    log(mode + " media banner rejected key=" + key + " reason=no-remote-views");
                    return false;
                }
                log(mode + " media banner click key=" + key + " source=notification-remote-views "
                        + callerFingerprint() + " " + clickSettingsSummary());
                return sharedBannerController().show(anchor, key, sbn, true);
            }
            if (nativeBannerRenderer == null) {
                log(mode + " native banner rejected key=" + key + " reason=real-sbn-or-renderer-missing");
                return false;
            }
            // 设置项表达“统一纯色背景”；关闭时才退回旧版电话横幅使用的普通通知卡片。
            RemoteViewsFocusBannerSource.setForceNormalBackground(
                    !currentSettings.specialBannerNormalBackground);
            Notification bannerNotification = sbn.getNotification();
            Bundle bannerExtras = bannerNotification == null ? null : bannerNotification.extras;
            FocusParamKeys.ValueSource bannerValues =
                    bannerExtras == null ? null : bannerExtras::get;
            debug(mode + " native banner preflight key=" + key + " postTime=" + sbn.getPostTime()
                    + " " + FocusParamKeys.describe(bannerValues)
                    + " " + focusExtrasInventory(bannerExtras));
            log(mode + " native banner click key=" + key + " version="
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
    private FocusBannerController sharedBannerController() {
        if (bannerController == null) {
            bannerController = new FocusBannerController(new FocusBannerController.Logger() {
                @Override public void log(String message) {
                    HyperOS3FocusRestoreHook.this.log(message);
                }
                @Override public void error(String stage, Throwable throwable) {
                    HyperOS3FocusRestoreHook.this.error(stage, throwable);
                }
            }, nativeBannerRenderer, this::openBannerNotification, this::handleBannerMiniWindow);
        }
        return bannerController;
    }

    /** ROM 通知行资格及启动参数见 Knowledge/rom/os3-banner-mini-window.md 和 os4-dynamic-island-banner.md。 */
    private boolean handleBannerMiniWindow(String key, StatusBarNotification expected,
                                           BannerMiniWindowTransition.Source source) {
        boolean launch = source != null;
        boolean os3 = installedHookMode == FocusRestoreSettings.HOOK_MODE_OS3;
        Context context = systemUiContext;
        if ((!os3 && installedHookMode != FocusRestoreSettings.HOOK_MODE_OS4) || Build.VERSION.SDK_INT < 34
                || context == null || Looper.myLooper() != Looper.getMainLooper()
                || expected == null || expected.getNotification() == null) return false;
        Object entry = entryForKey(key);
        Object live = notificationEntrySbn(entry);
        if (!(live instanceof StatusBarNotification) || !entryAllowed(entry)
                || !key.equals(((StatusBarNotification) live).getKey())
                || !NativeFocusTemplateRenderer.sameNotification(expected, (StatusBarNotification) live)) {
            debug("banner mini-window unavailable: entry absent, stale, or blocked key=" + key);
            return false;
        }
        Object row = getField(entry, "row");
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
                Object status = getField(injector, "statusBarStateController");
                if (status == null || !Integer.valueOf(0).equals(FocusReflection.callMethod(status, "getState"))) {
                    debug("banner mini-window unavailable: OS3 status bar state key=" + key);
                    return false;
                }
            }
            Object policy = getField(injector, "appMiniWindowManager");
            Object target = FocusReflection.callMethod(injector, "getMiniWindowTargetPkg");
            Object token = FocusReflection.callMethod(injector, "getPendingIntent");
            PendingIntent contentIntent = expected.getNotification().contentIntent;
            // 只发送本条通知的正文入口，通知更新或 ROM 返回全屏来电入口时退出。
            if (policy == null || !(target instanceof String) || TextUtils.isEmpty((String) target)
                    || contentIntent == null || !contentIntent.isActivity() || !contentIntent.equals(token)) {
                debug("banner mini-window unavailable: native policy or activity content intent missing key=" + key);
                return false;
            }
            Class<?> multiWindow = FocusReflection.findClass(classLoader, "android.util.MiuiMultiWindowUtils");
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
                log("banner mini-window rejected: SystemUI supplied another windowing mode key=" + key);
                return false;
            }
            options.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
            Bundle launchOptions = options.toBundle();
            BannerMiniWindowTransition runner = null;
            if (ValueAnimator.areAnimatorsEnabled() && source.isVisible()) {
                try {
                    int userId = (Integer) FocusReflection.callMethod(expected.getUser(), "getIdentifier");
                    BannerMiniWindowTransition candidate = new BannerMiniWindowTransition(mainHandler,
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
            log("banner mini-window request sent route=" + route + " key=" + key
                    + " package=" + target + " remoteTransitionRequested=" + (runner != null));
            return true;
        } catch (Throwable throwable) {
            error("banner mini-window " + (launch ? "launch" : "eligibility") + " key=" + key, throwable);
            return false;
        }
    }

    private boolean openBannerNotification(String key, StatusBarNotification expected) {
        if (mainHandler == null || Looper.myLooper() != mainHandler.getLooper()
                || TextUtils.isEmpty(key)) return false;
        WeakReference<Object> reference = notificationEntries.get(key);
        Object entry = reference == null ? null : reference.get();
        if (!entryAllowed(entry)) return false;
        Object value = notificationEntrySbn(entry);
        if (!(value instanceof StatusBarNotification)
                || !key.equals(((StatusBarNotification) value).getKey())
                || !NativeFocusTemplateRenderer.sameNotification(expected, (StatusBarNotification) value)) {
            log("banner body click rejected key=" + key + " reason=stale-or-removed-notification");
            // Media notifications render as a media header node; the entry may be absent from the
            // cached row map or its SBN keeps changing. Open the app via the media session intent.
            return openMediaClickIntent(key);
        }
        Object row = getField(entry, "row");
        if (!(row instanceof View)) {
            return openMediaClickIntent(key);
        }
        try {
            // OS4 getEntry() delegates to the row injector; OS3 may still expose mEntry.
            Object boundEntry;
            try { boundEntry = FocusReflection.callMethod(row, "getEntry"); }
            catch (NoSuchMethodError missing) { boundEntry = getField(row, "mEntry"); }
            if (boundEntry != entry) {
                log("banner body click rejected key=" + key + " reason=row-rebound");
                return openMediaClickIntent(key);
            }
            // Preserve the ROM's notification/keyguard/BAL/menu/group policy. No direct PI fallback.
            boolean handled = ((View) row).performClick();
            log("banner body click native-row key=" + key + " handled=" + handled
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

    private boolean openMediaClickIntent(String key) {
        try {
            android.app.PendingIntent intent = MediaNotificationBannerSource.clickIntentFor(key);
            if (intent != null && sendWithBackgroundStart(intent)) {
                log("banner body click media-intent key=" + key + " sent=true");
                return true;
            }
            // The ROM media header launches the app through SystemUI's ActivityStarter; a plain
            // PendingIntent.send() from the background is blocked by background-activity-start
            // rules, so fall back to launching the app's own entry activity with BAL allowed.
            String packageName = packageNameOfKey(key);
            if (!TextUtils.isEmpty(packageName) && systemUiContext != null) {
                android.content.Intent launch = systemUiContext.getPackageManager()
                        .getLaunchIntentForPackage(packageName);
                if (launch != null) {
                    launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                    if (Build.VERSION.SDK_INT >= 34) {
                        android.app.ActivityOptions options = android.app.ActivityOptions.makeBasic();
                        options.setPendingIntentBackgroundActivityStartMode(
                                android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                        systemUiContext.startActivity(launch, options.toBundle());
                    } else {
                        systemUiContext.startActivity(launch);
                    }
                    log("banner body click app-launch key=" + key + " package=" + packageName);
                    return true;
                }
            }
            log("banner body click unavailable key=" + key + " reason=row-and-media-intent");
            return false;
        } catch (Throwable error) {
            error("banner body click media-intent key=" + key, error);
            return false;
        }
    }

    /** Sends a media click intent with background-activity-start allowed where the API supports it. */
    private boolean sendWithBackgroundStart(android.app.PendingIntent intent) {
        try {
            if (Build.VERSION.SDK_INT >= 34 && systemUiContext != null) {
                android.app.ActivityOptions options = android.app.ActivityOptions.makeBasic();
                options.setPendingIntentBackgroundActivityStartMode(
                        android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED);
                intent.send(systemUiContext, 0, null, null, null, null, options.toBundle());
            } else {
                intent.send();
            }
            return true;
        } catch (Throwable throwable) {
            error("banner body click pending intent send", throwable);
            return false;
        }
    }

    private boolean performNotificationRowClick(Object directEntry, String key, String mode) {
        if (TextUtils.isEmpty(key) && directEntry == null) return false;
        Object entry = directEntry;
        WeakReference<Object> reference = notificationEntries.get(key);
        if (entry == null) entry = reference == null ? null : reference.get();
        if (entry == null) {
            notificationEntries.remove(key);
            log(mode + " notification row click unavailable key=" + key + " reason=entry");
            return false;
        }
        if (!entryAllowed(entry)) return false;
        Object row = getField(entry, "row");
        if (!(row instanceof View)) {
            log(mode + " notification row click unavailable key=" + key + " reason=row");
            return false;
        }
        View rowView = (View) row;
        Handler handler = mainHandler;
        if (handler == null) return false;
        if (Looper.myLooper() == handler.getLooper()) {
            boolean clicked = rowView.performClick();
            log(mode + " notification row click key=" + key + " result=" + clicked);
            return clicked;
        }
        final Object expectedEntry = entry;
        final Object expectedSbn = notificationEntrySbn(entry);
        handler.post(() -> {
            Object live = entryForKey(key);
            Object liveSbn = notificationEntrySbn(live);
            if (live != expectedEntry || !entryAllowed(live)
                    || !(expectedSbn instanceof StatusBarNotification)
                    || !(liveSbn instanceof StatusBarNotification)
                    || ((StatusBarNotification) expectedSbn).getPostTime()
                    != ((StatusBarNotification) liveSbn).getPostTime()) return;
            boolean clicked = rowView.performClick();
            log(mode + " notification row click key=" + key + " result=" + clicked);
        });
        log(mode + " notification row click scheduled key=" + key);
        return true;
    }

    private void hookDynamicIslandSystemProperty() {
        try {
            hookInstaller.exact(
                    "android.os.SystemProperties",
                    classLoader,
                    "getBoolean",
                    String.class,
                    boolean.class,
                    new FocusHookCallback() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!IslandCapabilityPolicy.LOCAL_FEATURE_PROPERTY.equals(param.args[0])) return;
                            HookSettings settings = currentSettings;
                            boolean suppressProperty = !BuildConfig.DEBUG || settings.disableIslandProperty;
                            // Debug 只开缓存屏蔽时，仍让只读缓存从初始化器取 false。
                            boolean suppressCache = !suppressProperty && settings.disableIslandFeatureCache
                                    && IslandCapabilityPolicy.isLocalFeatureInitializer(new Throwable().getStackTrace());
                            if (!suppressProperty && !suppressCache) return;
                            param.setResult(false);
                            log("Dynamic Island property override: feature.island.debug=false");
                        }
                    });
        } catch (Throwable t) {
            error("hookDynamicIslandSystemProperty", t);
        }
    }

    private void disableDynamicIslandFeatureCache() {
        if (BuildConfig.DEBUG && !currentSettings.disableIslandFeatureCache) return;
        try {
            Class<?> config = FocusReflection.findClass(classLoader, IslandCapabilityPolicy.LOCAL_FEATURE_CONFIG);
            Field cache = FocusReflection.findField(config, "FEATURE_DYNAMIC_ISLAND");
            if (cache == null) throw new NoSuchFieldException("FEATURE_DYNAMIC_ISLAND");
            // 首次静态读取可能执行 ROM 初始化器，此时属性覆盖已经就绪。
            boolean enabled = cache.getBoolean(null);
            if (enabled && !Modifier.isFinal(cache.getModifiers())) {
                cache.setBoolean(null, false);
                enabled = cache.getBoolean(null);
            }
            if (enabled) {
                log("Dynamic Island feature cache suppression failed: FEATURE_DYNAMIC_ISLAND=true after property hook");
            } else {
                log("Dynamic Island feature cache disabled: FEATURE_DYNAMIC_ISLAND=false");
            }
        } catch (Throwable t) {
            error("verify Dynamic Island feature cache; keeping property and view suppression", t);
        }
    }

    /**
     * 诊断：打印状态栏视图树（类名 / id / 可见性 / 尺寸 / 透明度 / 背景色）。
     *
     * <p>用于定位"屏蔽超级岛后仍然全黑显示脑门"的绘制者：插件岛通路与
     * {@code DisplayCutoutBaseView.drawCutouts} 经日志确认都未被调用，需要直接看视图树。
     */
    private void hookStatusBarTreeDump() {
        hookTreeDump("com.android.systemui.statusbar.phone.MiuiPhoneStatusBarView");
        hookTreeDump("com.android.systemui.statusbar.phone.PhoneStatusBarView");
    }

    private void hookTreeDump(String className) {
        Class<?> owner = FocusReflection.findClass(classLoader, className);
        if (owner == null) {
            log("status bar tree dump skipped: " + className + " missing");
            return;
        }
        hookInstaller.allMethods(owner, "onFinishInflate", new FocusHookCallback() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!(param.thisObject instanceof View)) return;
                View root = (View) param.thisObject;
                root.post(() -> {
                    log("status bar tree root=" + className);
                    dumpViewTree(root, 0, new StringBuilder());
                });
            }
        });
    }

    private void dumpViewTree(View view, int depth, StringBuilder indent) {
        if (view == null || depth > 6) return;
        log(indent + view.getClass().getSimpleName()
                + " id=" + viewId(view)
                + " vis=" + view.getVisibility()
                + " " + view.getWidth() + "x" + view.getHeight()
                + " alpha=" + view.getAlpha()
                + " bg=" + backgroundDescription(view.getBackground())
                + " drawable=" + imageDrawableDescription(view));
        if (!(view instanceof android.view.ViewGroup)) return;
        android.view.ViewGroup group = (android.view.ViewGroup) view;
        indent.append("  ");
        for (int index = 0; index < group.getChildCount(); index++) {
            dumpViewTree(group.getChildAt(index), depth + 1, indent);
        }
        indent.setLength(indent.length() - 2);
    }

    private String viewId(View view) {
        int id = view.getId();
        if (id == View.NO_ID) return "-";
        try {
            return view.getResources().getResourceEntryName(id);
        } catch (Throwable t) {
            return "0x" + Integer.toHexString(id);
        }
    }

    private String backgroundDescription(android.graphics.drawable.Drawable background) {
        if (background == null) return "null";
        if (background instanceof android.graphics.drawable.ColorDrawable) {
            return "Color#"
                    + Integer.toHexString(((android.graphics.drawable.ColorDrawable) background).getColor());
        }
        return background.getClass().getSimpleName();
    }

    private String imageDrawableDescription(View view) {
        if (!(view instanceof android.widget.ImageView)) return "-";
        return backgroundDescription(((android.widget.ImageView) view).getDrawable());
    }

    /**
     * 接口事实来源：K80u SystemUI 17.03.260226.r 的 CommandQueueDelegate.setStatus、
     * DeviceNotificationListenerImpl.handleDeviceNotification、DynamicIslandPluginController.onPluginLoaded。
     * 接口来自小米 SystemUI，私有协议许可未确认。
     * 岛关闭时 ROM 不注册设备通知 listener，所以命令入口与内容模型入口必须同时覆盖。
     */
    private void hookDeviceNotificationConversion() {
        hookDeviceEntry("com.miui.systemui.statusbar.CommandQueueDelegate", "setStatus", true);
        hookDeviceEntry("com.android.systemui.devicenotification.listener.DeviceNotificationListenerImpl",
                "handleDeviceNotification", false);
        hookDeviceNotificationRemoval();
        hookDeviceBatteryUpdates();
    }

    /** 岛关闭后原电池 callback 不注册；从 ROM 全局电池入口取得真实厂商状态，而不是猜广播扩展字段。 */
    private void hookDeviceBatteryUpdates() {
        try {
            Class<?> listener = FocusReflection.findClass(classLoader,
                    "com.android.systemui.devicenotification.listener.DeviceNotificationListenerImpl");
            if (listener != null) hookInstaller.constructors(listener, new FocusHookCallback() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    deviceListenerRef = new WeakReference<>(param.thisObject);
                    debug("device stage=battery listener=captured");
                }
            });
            Class<?> monitor = FocusReflection.findClass(classLoader, "com.android.keyguard.KeyguardUpdateMonitor");
            if (monitor == null) {
                debug("device stage=install battery result=monitor-missing");
                return;
            }
            int count = hookInstaller.allMethods(monitor, "handleBatteryUpdate", new FocusHookCallback() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length == 0 || param.args[0] == null) return;
                    try { handleDeviceBatteryUpdate(param.args[0]); }
                    catch (Throwable error) { HyperOS3FocusRestoreHook.this.error("device battery update", error); }
                }
            }).size();
            debug("device stage=install battery hooks=" + count);
        } catch (Throwable error) { error("device battery hook", error); }
    }

    private synchronized void handleDeviceBatteryUpdate(Object status) throws Exception {
        if (!modeHooksInstalled) return;
        Integer plugged = deviceBatteryInt(status, "plugged");
        Integer state = deviceBatteryInt(status, "status");
        Integer level = deviceBatteryInt(status, "level");
        Integer wire = deviceBatteryInt(status, "wireState");
        Integer speed = deviceBatteryInt(status, "chargeSpeed");
        Integer watts = deviceBatteryInt(status, "maxChargingWattage");
        if (plugged == null || state == null || level == null || wire == null) {
            debug("device stage=battery result=required-field-missing");
            return;
        }
        int chargeSpeed = speed == null ? 0 : speed;
        DeviceChargingEventPolicy.Event event = deviceChargingPolicy.observe(plugged, state,
                chargeSpeed, watts == null ? 0 : watts, wire);
        debug("device stage=battery event=" + event + " plugged=" + plugged + " status=" + state
                + " level=" + level + " wire=" + wire + " speed=" + speed + " watts=" + watts);
        if (event == DeviceChargingEventPolicy.Event.CANCEL) {
            deviceChargeSessionClosed = true;
            cancelDeviceCharge("battery-disconnected");
            return;
        }
        if (event == DeviceChargingEventPolicy.Event.START) {
            deviceChargeSessionClosed = false;
            deviceChargeDeadline = 0L;
        }
        if (installedHookMode != FocusRestoreSettings.HOOK_MODE_OS4) return;
        if (event != DeviceChargingEventPolicy.Event.START && event != DeviceChargingEventPolicy.Event.UPDATE) return;
        // 已超时的充电提示不因普通电池状态变化重新弹出；只有新接电事件启动新提示。
        if (event == DeviceChargingEventPolicy.Event.UPDATE && !"charge".equals(activeDeviceEventId)
                && (deviceChargeSessionClosed || deviceChargeDeadline == 0L
                || SystemClock.elapsedRealtime() >= deviceChargeDeadline)) {
            debug("device stage=battery result=update-without-active-charge");
            return;
        }
        boolean wireless = wire == 10;
        long chargeWindowMs = wireless ? 10000L : 5000L;
        if (event == DeviceChargingEventPolicy.Event.START) {
            deviceChargeDeadline = SystemClock.elapsedRealtime() + chargeWindowMs;
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("notifyId", "charge");
        metadata.put("package_name", "miui.systemui.plugin");
        metadata.put("duration", wireless ? 10000L : 5000L);
        DeviceNotificationPayload payload = null;
        Object listener = deviceListenerRef.get();
        if (listener != null) {
            try {
                Method builder = findChargeModelBuilder(listener.getClass(), status.getClass());
                if (builder == null) {
                    debug("device stage=battery-model result=builder-method-missing runtime="
                            + status.getClass().getName());
                    throw new NoSuchMethodException("structModelForCharge");
                }
                int modelType = chargeSpeed == 0 ? 0 : chargeSpeed == 3 ? 2 : 1;
                Object model = builder.invoke(listener, Integer.toString(level), modelType, status);
                payload = DeviceNotificationPayload.read(model, metadata, true,
                        message -> debug("device stage=battery-model " + message));
                debug("device stage=battery-model result=" + (model == null ? "null" : "rom-builder")
                        + " type=" + modelType);
            } catch (Throwable error) {
                debug("device stage=battery-model result=builder-failed error=" + error);
            }
        } else debug("device stage=battery-model result=listener-unavailable");
        if (payload == null || TextUtils.isEmpty(payload.text)) {
            Context context = systemUiContext;
            if (context == null) {
                debug("device stage=battery-resource result=context-not-ready");
                return;
            }
            String resource = chargeSpeed == 0 ? "strong_toast_charging" : "strong_toast_quick_charging";
            int id = context.getResources().getIdentifier(resource, "string", SYSTEM_UI);
            debug("device stage=battery-resource name=" + resource + " id=" + id);
            if (id == 0 || level < 0 || level > 100) {
                debug("device stage=battery-resource result=resource-or-level-invalid");
                return;
            }
            payload = DeviceNotificationPayload.chargingResource(context.getString(id), level, wireless);
        }
        postDevicePayload(payload, "batteryFallback");
    }

    private Integer deviceBatteryInt(Object status, String field) {
        Object value = readField(status, field);
        if (value instanceof Number) return ((Number) value).intValue();
        debug("device stage=battery-field name=" + field + " result=missing-or-invalid");
        return null;
    }
    private Method findChargeModelBuilder(Class<?> listenerClass, Class<?> statusClass) {
        for (Method method : listenerClass.getDeclaredMethods()) {
            Class<?>[] parameters = method.getParameterTypes();
            if (!"structModelForCharge".equals(method.getName()) || parameters.length != 3
                    || parameters[0] != String.class || parameters[1] != int.class
                    || !parameters[2].isAssignableFrom(statusClass)) continue;
            try { method.setAccessible(true); } catch (Throwable ignored) {
                debug("device stage=battery-model method-access=restricted");
            }
            return method;
        }
        return null;
    }

    private synchronized void cancelDeviceCharge(String reason) {
        debug("device stage=cancel reason=" + reason + " active=" + activeDeviceEventId);
        if (!"charge".equals(activeDeviceEventId)) return;
        if (deviceNotificationFocusPoster != null) deviceNotificationFocusPoster.cancel();
        activeDeviceEventId = null;
        pendingDeviceFocusId = -1;
    }

    private void hookDeviceEntry(String className, String methodName, boolean command) {
        try {
            Class<?> owner = FocusReflection.findClass(classLoader, className);
            if (owner == null) {
                debug("device stage=install entry=" + className + "." + methodName + " result=class-missing");
                return;
            }
            int count = hookInstaller.allMethods(owner, methodName, new FocusHookCallback() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (command && !hasStrongToastAction(param.args)) return;
                    param.setObjectExtra("focusrestore.device.previous", deviceConversionPosted.get());
                    param.setObjectExtra("focusrestore.device.entered", Boolean.TRUE);
                    try {
                        debug("device stage=entry source=" + methodName + " mode=OS" + installedHookMode
                                + " args=" + describeDeviceNotification(param.args));
                        if (!modeHooksInstalled) {
                            debug("device stage=entry source=" + methodName + " result=mode-not-ready");
                            return;
                        }
                        if (Boolean.TRUE.equals(deviceConversionPosted.get())) {
                            debug("device stage=entry source=" + methodName + " result=already-posted-in-command");
                            return;
                        }
                        if (convertDeviceEntry(param.args, command, methodName)) deviceConversionPosted.set(true);
                    } catch (Throwable error) {
                        HyperOS3FocusRestoreHook.this.error("device entry " + methodName, error);
                    }
                }
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!Boolean.TRUE.equals(param.getObjectExtra("focusrestore.device.entered"))) return;
                    Object previous = param.getObjectExtra("focusrestore.device.previous");
                    if (previous == null) deviceConversionPosted.remove();
                    else deviceConversionPosted.set((Boolean) previous);
                    if (param.hasThrowable()) debug("device stage=entry-return source=" + methodName
                            + " romError=" + param.getThrowable());
                }
            }).size();
            debug("device stage=install entry=" + className + "." + methodName + " hooks=" + count);
        } catch (Throwable error) {
            error("device hook " + className + "." + methodName, error);
        }
    }

    private static boolean hasStrongToastAction(Object[] args) {
        if (args != null) for (Object arg : args) if ("strong_toast_action".equals(arg)) return true;
        return false;
    }

    private Map<String, Object> deviceMetadata(Object[] args) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (args == null) return metadata;
        for (Object arg : args) {
            if (!(arg instanceof Bundle)) continue;
            Bundle bundle = (Bundle) arg;
            for (String key : bundle.keySet()) {
                try {
                    Object value = bundle.get(key);
                    metadata.put(key, value);
                    debug("device stage=bundle key=" + key + " type="
                            + (value == null ? "null" : value.getClass().getName())
                            + " value=" + (value instanceof CharSequence ? preview(value.toString())
                            : value instanceof Number || value instanceof Boolean ? value : "<object>"));
                } catch (Throwable error) {
                    debug("device stage=bundle key=" + key + " result=read-failed error=" + error);
                }
            }
        }
        return metadata;
    }

    private boolean convertDeviceEntry(Object[] args, boolean command, String entry) {
        Map<String, Object> metadata = deviceMetadata(args);
        boolean os4 = installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4;
        DeviceNotificationPayload payload = null;
        DeviceNotificationPayload.Logger logger = message -> debug("device stage=payload entry=" + entry + " " + message);
        if (command) {
            // island_param 仅在岛开启时写入；关闭时 param 的旧 guide 仍包含静音/勿扰文本。
            for (String key : new String[]{"island_param", "param"}) {
                Object json = metadata.get(key);
                debug("device stage=json entry=" + entry + " key=" + key
                        + " available=" + (json instanceof String && !((String) json).isEmpty()));
                if (!(json instanceof String)) continue;
                payload = DeviceNotificationPayload.readJson((String) json, metadata, os4, logger);
                if (payload != null && !TextUtils.isEmpty(payload.text)) break;
            }
        } else if (args != null) {
            for (Object model : args) {
                if (model == null || model instanceof Bundle) continue;
                payload = DeviceNotificationPayload.read(model, metadata, os4, logger);
                if (!TextUtils.isEmpty(payload.text)) break;
            }
        }
        if (payload == null || TextUtils.isEmpty(payload.text)) {
            // OS3 充电通知可只有 Bundle.charge 而没有 guide / island JSON。
            DeviceNotificationPayload charge = DeviceNotificationPayload.read(null, metadata, os4, logger);
            if (!TextUtils.isEmpty(charge.text)) payload = charge;
        }
        return postDevicePayload(payload, entry);
    }

    private synchronized boolean postDevicePayload(DeviceNotificationPayload payload, String entry) {
        if (payload == null || TextUtils.isEmpty(payload.text)) {
            debug("device stage=request entry=" + entry + " result=no-text legacy-fallback=available");
            return false;
        }
        // OS3 的 StrongToast 先于电池回调到达；它没有 OS4 那套接电会话状态，不能把上一条
        // 通知到期后的 closed 标记带到下一次充电提示，否则新接电时只剩竖线甚至完全没有焦点提示。
        boolean os4ChargeLifecycle = installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4;
        // 同时记录模式与会话快照，避免把 OS3 的残留标记误判为 OS4 会话拒绝。
        debug("device stage=session entry=" + entry + " mode=" + installedHookMode
                + " event=" + payload.eventId + " active=" + activeDeviceEventId
                + " closed=" + deviceChargeSessionClosed + " deadline=" + deviceChargeDeadline
                + " now=" + SystemClock.elapsedRealtime()
                + " pendingId=" + pendingDeviceFocusId);
        if (os4ChargeLifecycle && "charge".equals(payload.eventId) && deviceChargeSessionClosed) {
            debug("device stage=request entry=" + entry + " result=closed-charge-session");
            return false;
        }
        PendingIntent target = payload.target instanceof PendingIntent ? (PendingIntent) payload.target : null;
        debug("device stage=request entry=" + entry + " source=" + payload.source
                + " text=" + preview(payload.text) + " icon=" + payload.iconName
                + " duration=" + payload.visibleMs + " target=" + (target != null)
                + " targetResult=" + (payload.target == null ? "absent" : target == null ? "unsupported-type" : "accepted"));
        boolean update = os4ChargeLifecycle && "charge".equals(payload.eventId)
                && "charge".equals(activeDeviceEventId);
        boolean chargeRetry = os4ChargeLifecycle && "charge".equals(payload.eventId)
                && !update && deviceChargeDeadline > 0L;
        long now = SystemClock.elapsedRealtime();
        long duration = payload.visibleMs;
        if (update || chargeRetry) {
            duration = deviceChargeDeadline - now;
            if (duration <= 0L) {
                deviceChargeSessionClosed = true;
                cancelDeviceCharge("charge-update-expired");
                return false;
            }
            if (update && now - lastDeviceChargeUpdate < 200L) {
                debug("device stage=request entry=" + entry + " result=charge-update-throttled");
                return true;
            }
        }
        boolean posted = postDeviceFocusNotification(payload.text, payload.iconName, duration,
                target, update, payload.iconPackage, payload.iconCategory, payload.iconFormat, payload.eventId);
        if (posted) {
            if ("charge".equals(activeDeviceEventId) && !"charge".equals(payload.eventId)) {
                deviceChargeSessionClosed = true;
            }
            activeDeviceEventId = payload.eventId;
            if ("charge".equals(payload.eventId)) {
                if (!update && deviceChargeDeadline == 0L) deviceChargeDeadline = now + duration;
                lastDeviceChargeUpdate = now;
            }
        }
        debug("device stage=request entry=" + entry + " result=" + (posted ? "posted" : "failed"));
        return posted;
    }

    private void hookChargeCleanup(String className, String methodName) {
        try {
            Class<?> owner = FocusReflection.findClass(classLoader, className);
            if (owner == null) {
                debug("device stage=install cleanup=" + className + "." + methodName + " result=class-missing");
                return;
            }
            int count = hookInstaller.allMethods(owner, methodName, new FocusHookCallback() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(deviceConversionPosted.get())) {
                        debug("device stage=cleanup source=" + methodName + " result=inside-new-event");
                        return;
                    }
                    cancelDeviceCharge("rom-" + methodName);
                }
            }).size();
            debug("device stage=install cleanup=" + methodName + " hooks=" + count);
        } catch (Throwable error) { error("device cleanup " + methodName, error); }
    }

    private void hookDeviceNotificationRemoval() {
        hookChargeCleanup("com.android.systemui.devicenotification.listener.DeviceNotificationListenerImpl", "clearChargeStatusCache");
        hookChargeCleanup("com.android.systemui.devicenotification.listener.DeviceNotificationListenerImpl", "access$releaseValueAnimation");
        hookChargeCleanup("com.android.systemui.devicenotification.listener.DeviceNotificationListenerImpl$removeChargeIslandRunnable$1", "run");
        try {
            Class<?> owner = FocusReflection.findClass(classLoader,
                    "com.android.systemui.statusbar.notification.DynamicIslandController");
            if (owner == null) {
                debug("device stage=install removal result=controller-missing");
                return;
            }
            int count = hookInstaller.allMethods(owner, "removeDynamicIslandView", new FocusHookCallback() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length == 0 || !"charge".equals(param.args[0])) return;
                    debug("device stage=remove event=charge active=" + activeDeviceEventId
                            + " inCommand=" + Boolean.TRUE.equals(deviceConversionPosted.get())
                            + " romError=" + param.getThrowable());
                    // 新充电事件内部可能先撤旧岛；不能因此取消刚发出的替代通知。
                    if (!"charge".equals(activeDeviceEventId)
                            || Boolean.TRUE.equals(deviceConversionPosted.get())) return;
                    if (deviceNotificationFocusPoster != null) deviceNotificationFocusPoster.cancel();
                    activeDeviceEventId = null;
                    pendingDeviceFocusId = -1;
                }
            }).size();
            debug("device stage=install removal hooks=" + count);
        } catch (Throwable error) {
            error("device removal hook", error);
        }
    }

    private String describeDeviceNotification(Object[] args) {
        StringBuilder text = new StringBuilder();
        for (Object argument : args) {
            if (text.length() > 0) text.append(" | ");
            if (argument instanceof Bundle) {
                Bundle bundle = (Bundle) argument;
                text.append("bundle[");
                for (String key : bundle.keySet()) {
                    Object value = bundle.get(key);
                    if (value instanceof String || value instanceof Integer || value instanceof Long
                            || value instanceof Boolean) {
                        text.append(key).append('=').append(value).append(' ');
                    }
                }
                text.append(']');
            } else if (argument == null) {
                text.append("null");
            } else {
                text.append(argument.getClass().getSimpleName())
                        .append('{').append(describeDeviceNotificationModel(argument)).append('}');
            }
        }
        return text.toString();
    }

    private String describeDeviceNotificationModel(Object model) {
        StringBuilder text = new StringBuilder();
        for (String side : new String[]{"getLeft", "getRight"}) {
            Object sideValue = callGetter(model, side);
            if (sideValue == null) continue;
            Object textParams = callGetter(sideValue, "getTextParams");
            Object content = textParams == null ? null : callGetter(textParams, "getText");
            text.append(side).append('=').append(content).append(' ');
        }
        return text.toString().trim();
    }

    private Object callGetter(Object target, String method) {
        if (target == null) return null;
        try {
            return FocusReflection.callMethod(target, method);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 去掉强提示（StrongToast）里那块横跨状态栏的黑色"脑门"。
     *
     * <p>设备通知（充电/静音/勿扰）在 {@code FEATURE_DYNAMIC_ISLAND=false} 时不再走岛，而是走
     * {@code com.miui.toast.MIUIStrongToast}：它自带名为 {@code StrongToastView} 的独立窗口，
     * 其中 {@code mCutOut} 覆盖挖孔、{@code mRoundRect}（{@code com.miui.toast.view.RoundRect}）
     * 画出两端外反圆角的黑色圆角矩形。拦掉 RoundRect 的绘制即可消除黑底，图标与文字不受影响。
     */
    private void hideStrongToastMask() {
        try {
            Class<?> roundRect = FocusReflection.findClass(classLoader,
                    "com.miui.toast.view.RoundRect");
            if (roundRect == null) {
                log("strong toast mask kept: RoundRect missing");
            } else {
                suppressCutoutDraw(roundRect, "onDraw", "strong-toast-round-rect");
                log("strong toast mask suppressed: RoundRect.onDraw skipped");
            }
        } catch (Throwable t) {
            error("hideStrongToastMask", t);
        }
        suppressStrongToastWindow();
        logStrongToastCalls();
    }

    /**
     * 直接不显示强提示窗口。
     *
     * <p>日志已确认充电时必然走到 {@code showCustomStrongToast → getWindowParam → setValue}，
     * 而 {@code RoundRect.onDraw} 从未被调用，说明那块横跨状态栏的黑条由该窗口内其它视图绘制
     * （候选：{@code mCutOut} / {@code mSTBgFL} / {@code mSTBgCenterIv}）。这里先把窗口整个按掉，
     * 若仍出现黑条，{@code onAttachedToWindow} 上的视图树 dump 会给出确切节点。
     */
    private void suppressStrongToastWindow() {
        Class<?> toast = FocusReflection.findClass(classLoader, "com.miui.toast.MIUIStrongToast");
        if (toast == null) {
            log("strong toast window kept: MIUIStrongToast missing");
            return;
        }
        suppressStrongToastShow(toast, "showCustomStrongToast");
        suppressStrongToastShow(toast, "showStrongToast");
        if (!BuildConfig.DEBUG) return;
        hookInstaller.allMethods(toast, "onAttachedToWindow", new FocusHookCallback() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!(param.thisObject instanceof View)) return;
                View root = (View) param.thisObject;
                root.post(() -> {
                    log("strong toast tree:");
                    dumpViewTree(root, 0, new StringBuilder());
                });
            }
        });
    }

    private void suppressStrongToastShow(Class<?> owner, String name) {
        try {
            int hooked = hookInstaller.allMethods(owner, name, new FocusHookCallback() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    // 先按掉窗口：横幅只是替代呈现，它自己失败不能把强提示放回屏幕。
                    param.setResult(null);
                    try {
                        debug("device stage=legacy source=" + name + " " + describeStrongToast(param.args));
                        showDeviceNotificationBanner(param.args);
                    } catch (Throwable t) {
                        error("device notification banner", t);
                    }
                }
            }).size();
            log("strong toast suppression " + name + " hooks=" + hooked);
        } catch (Throwable t) {
            error("suppressStrongToastShow " + name, t);
        }
    }

    /**
     * 读取强提示自带的状态栏内容模型。
     *
     * <p>{@code StrongToastModel.statusBarGuideModel} 就是 ROM 给状态栏/岛准备的内容
     * （left/center/right 各自的 text/textColor 与 iconResName），岛开着时渲染成岛，
     * 关掉后只剩强提示窗口那块黑底。转焦点通知直接复用这份数据，不再自行拼文案。
     */
    private String describeStrongToast(Object[] args) {
        if (args.length == 0 || args[0] == null) return "<no-model>";
        Object model = args[0];
        StringBuilder text = new StringBuilder("category=")
                .append(readField(model, "strongToastCategory"))
                .append(" charge=").append(readField(model, "charge"))
                .append(" rate=").append(readField(model, "chargeRate"))
                .append(" duration=").append(readField(model, "duration"));
        Object guide = readField(model, "statusBarGuideModel");
        if (guide == null) return text.append(" guide=null").toString();
        for (String side : new String[]{"getLeft", "getCenter", "getRight"}) {
            GuidePart part = readGuidePart(guide, side);
            if (part == null) continue;
            text.append(' ').append(side).append("[text=").append(part.text)
                    .append(" color=").append(part.textColor)
                    .append(" icon=").append(part.iconResName)
                    .append(']');
        }
        return text.toString();
    }

    /** 一条 guide 侧栏（left/center/right）里的文本、颜色与图标名；该侧栏缺失时为 null。 */
    private GuidePart readGuidePart(Object guide, String getter) {
        Object side = callGetter(guide, getter);
        if (side == null) return null;
        String text = null;
        Integer textColor = null;
        String iconResName = null;
        Object textParams = callGetter(side, "getTextParams");
        if (textParams != null) {
            Object value = callGetter(textParams, "getText");
            if (value instanceof String && !((String) value).isEmpty()) text = (String) value;
            Object color = callGetter(textParams, "getTextColor");
            if (color instanceof Integer) textColor = (Integer) color;
        }
        Object iconParams = callGetter(side, "getIconParams");
        if (iconParams != null) {
            Object value = callGetter(iconParams, "getIconResName");
            if (value instanceof String && !((String) value).isEmpty()) {
                iconResName = (String) value;
            }
        }
        return new GuidePart(text, textColor, iconResName);
    }

    private Object readField(Object target, String name) {
        if (target == null) return null;
        try {
            return FocusReflection.getObjectField(target, name);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 把强提示携带的状态栏内容改由系统焦点通知呈现。
     *
     * <p>勿扰/静音取 guide 的文本与图标（左右两侧分工：文本在 left，图标在 right），充电没有
     * guide，取 {@code charge} 文案；停留时长取模型的 {@code duration}，点击动作取 {@code target}。
     * 模块按 ROM 的焦点契约构造一条通知（{@link DeviceNotificationFocusPoster}），由系统自己把它
     * 显示在状态栏焦点位。
     */
    private void showDeviceNotificationBanner(Object[] args) {
        if (!modeHooksInstalled || Boolean.TRUE.equals(deviceConversionPosted.get())) {
            debug("device stage=legacy result=" + (!modeHooksInstalled ? "mode-not-ready" : "already-posted-in-command"));
            return;
        }
        convertDeviceEntry(args, false, "strongToastFallback");
    }

    /**
     * 发一条按 ROM 焦点契约构造的通知，让系统自己显示在状态栏焦点位。
     *
     * <p>没有横幅兜底：这条通路不可用时只记录原因（设备通知呈现本就依赖系统焦点通路）。
     */
    private synchronized boolean postDeviceFocusNotification(String text, String iconResName, long visibleMs,
                                                PendingIntent target, boolean update,
                                                String iconPackage, String iconCategory, String iconFormat,
                                                String eventId) {
        Context context = systemUiContext;
        if (context == null) {
            debug("device stage=post result=context-not-ready");
            return false;
        }
        DeviceNotificationFocusPoster poster = deviceNotificationFocusPoster;
        if (poster == null) {
            poster = new DeviceNotificationFocusPoster(context);
            deviceNotificationFocusPoster = poster;
        }
        if (!poster.isAvailable()) {
            debug("device stage=post result=unavailable");
            return false;
        }
        if (!poster.post(text, iconResName, visibleMs, target, update,
                iconPackage, iconCategory, iconFormat, eventId)) return false;
        deviceFocusPostGeneration = poster.lastPostSequence();
        pendingDeviceFocusId = poster.lastPostedId();
        final long sequence = deviceFocusPostGeneration;
        final DeviceNotificationFocusPoster activePoster = poster;
        final int id = pendingDeviceFocusId;
        Handler handler = mainHandler;
        if (handler != null && BuildConfig.DEBUG) handler.postDelayed(() -> {
            if (sequence == deviceFocusPostGeneration && id == pendingDeviceFocusId
                    && deviceFocusDeliveredGeneration != sequence) {
                debug("device stage=delivery result=not-observed-after-1500ms id=" + id
                        + " sequence=" + sequence + " mode=OS" + installedHookMode);
            }
        }, 1500L);
        if (handler != null) handler.postDelayed(() -> {
            synchronized (HyperOS3FocusRestoreHook.this) {
                if (sequence != deviceFocusPostGeneration || id != pendingDeviceFocusId) return;
                debug("device stage=expiry id=" + id + " sequence=" + sequence
                        + " event=" + activeDeviceEventId);
                boolean expiringCharge = "charge".equals(activeDeviceEventId);
                activePoster.cancel();
                activeDeviceEventId = null;
                pendingDeviceFocusId = -1;
                if (expiringCharge) deviceChargeSessionClosed = true;
            }
        }, update ? Math.max(1L, visibleMs) : Math.max(1000L, visibleMs));
        return true;
    }

    /**
     * 模块构造的焦点通知进入通知管线后记录 ROM 侧的判定结果。
     *
     * <p>标记是模块自己写进 extras 的，不会与系统或第三方通知冲突。
     */
    private synchronized void noteConstructedFocusNotification(StatusBarNotification sbn) {
        Notification notification = sbn.getNotification();
        Bundle extras = notification == null ? null : notification.extras;
        if (extras == null
                || !extras.getBoolean(DeviceNotificationFocusPoster.EXTRA_MODULE_MARKER, false)) {
            return;
        }
        // 没有待确认的投递时忽略：SystemUI 重启后系统会把历史通知重投一遍，那不是本次投递的证据。
        long sequence = extras.getLong(DeviceNotificationFocusPoster.EXTRA_POST_SEQUENCE, -1L);
        if (deviceFocusPostGeneration == 0 || sbn.getId() != pendingDeviceFocusId
                || sequence != deviceFocusPostGeneration) {
            debug("device stage=delivery result=stale-or-untracked id=" + sbn.getId()
                    + " sequence=" + sequence + " expected=" + deviceFocusPostGeneration);
            return;
        }
        if (deviceFocusDeliveredGeneration == sequence) return;
        deviceFocusDeliveredGeneration = sequence;
        debug("device stage=delivery result=observed id=" + sbn.getId() + " sequence=" + sequence);
        // 一次真机日志就要能定位失败点，所以把 ROM 的判定与提示内容一起打出来。
        log("device focus notification delivered key=" + sbn.getKey()
                + describeFocusGates(sbn));
        scheduleFocusPromptTextDump(sbn.getKey());
    }

    /**
     * 诊断构造的焦点通知在 ROM 侧的判定结果。
     *
     * <p>{@code mIsFocusNotification} 看模块写的 extras 有没有被 ROM 认下；{@code showOnStatusBar}
     * 是状态栏显示的闸门；{@code ticker} 与 {@code tickerIcon} 是提示最终显示的文字与图标。
     */
    private String describeFocusGates(StatusBarNotification sbn) {
        StringBuilder text = new StringBuilder(" isFocusNotification=")
                .append(getBooleanField(sbn, "mIsFocusNotification", false));
        try {
            Class<?> utils = FocusReflection.findClass(classLoader,
                    "com.android.systemui.statusbar.notification.utils.FocusUtils");
            if (utils == null) return text.append(" focusUtils=missing").toString();
            Object showOnStatusBar = FocusReflection.callStaticMethod(utils, "showOnStatusBar", sbn);
            // OS4 FocusUtils 已无 getStatusBarTicker；诊断读取已构造的协议字段，不调用缺失接口。
            // 来源：小米 SystemUI 17.03.260226.r / FocusUtils，用户只读 APK MCP；私有许可未确认。
            Object ticker = installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4
                    ? sbn.getNotification().extras.getCharSequence("miui.focus.ticker", "")
                    : FocusReflection.callStaticMethod(utils, "getStatusBarTicker", sbn);
            // OS4 FocusUtils 已无 getStatusBarTickerIcon；直接按 extras 二级键读取，不猜 ROM 方法。
            SelectedFocusIcon tickerIcon = selectFocusIcon(sbn.getNotification(), null,
                    sbn.getPackageName(), sbn, true);
            SelectedFocusIcon darkIcon = selectDarkFocusIcon(sbn.getNotification(), null, tickerIcon);
            text.append(" showOnStatusBar=").append(showOnStatusBar)
                    .append(" ticker=").append(preview(stringValue(ticker)))
                    .append(" tickerIcon=").append(tickerIcon == null ? "none" : tickerIcon.source)
                    .append(" tickerIconDark=").append(darkIcon == null ? "none" : darkIcon.source);
        } catch (Throwable t) {
            text.append(" gates=error:").append(t);
        }
        return text.toString();
    }

    /** guide 侧栏的文本／颜色／图标；{@code StatusBarGuideModel$TextParams} 与 {@code $IconParams} 的可读字段。 */
    private static final class GuidePart {
        final String text;
        final Integer textColor;
        final String iconResName;

        GuidePart(String text, Integer textColor, String iconResName) {
            this.text = text;
            this.textColor = textColor;
            this.iconResName = iconResName;
        }
    }

    /** 诊断：强提示实际走了哪些方法，每个方法名只记一次。 */
    private void logStrongToastCalls() {
        Class<?> toast = FocusReflection.findClass(classLoader, "com.miui.toast.MIUIStrongToast");
        if (toast == null) {
            log("strong toast call trace skipped: MIUIStrongToast missing");
            return;
        }
        int hooked = 0;
        for (java.lang.reflect.Method method : toast.getDeclaredMethods()) {
            if (java.lang.reflect.Modifier.isAbstract(method.getModifiers())) continue;
            try {
                hookInstaller.method(method, new FocusHookCallback() {
                    private boolean reported;

                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (reported) return;
                        reported = true;
                        log("strong toast call " + method.getName());
                    }
                });
                hooked++;
            } catch (Throwable ignored) {
                // 单个方法挂不上不影响其余诊断。
            }
        }
        log("strong toast call trace hooks=" + hooked);
    }

    /**
     * 隐藏系统自身绘制的挖孔覆盖层。
     *
     * <p>0.21.48/0.21.49 的日志证明插件岛通路一次都没走（FEATURE_DYNAMIC_ISLAND=false 已把插件岛关死），
     * 但黑色"脑门"仍在，说明它不是岛画的，而是 {@code DisplayCutoutBaseView} 把
     * {@code DisplayCutout.getCutoutPath()} 涂黑的结果：{@code onDraw} → {@code drawCutouts(Canvas)}，
     * 另有 {@code drawCutoutProtection(Canvas)} 负责相机保护区域。两者都不画，挖孔区就不会再出现黑块。
     */
    private void hideDisplayCutoutPainting() {
        try {
            Class<?> cutoutView = FocusReflection.findClass(classLoader,
                    "com.android.systemui.DisplayCutoutBaseView");
            if (cutoutView == null) {
                log("display cutout painting kept: DisplayCutoutBaseView missing");
                return;
            }
            suppressCutoutDraw(cutoutView, "drawCutouts", "cutout");
            suppressCutoutDraw(cutoutView, "drawCutoutProtection", "protection");
            log("display cutout painting suppressed: drawCutouts/drawCutoutProtection skipped");
        } catch (Throwable t) {
            error("hideDisplayCutoutPainting", t);
        }
    }

    /** 每类只记录第一次命中，避免逐帧刷屏。 */
    private void suppressCutoutDraw(Class<?> owner, String name, String label) {
        hookInstaller.allMethods(owner, name, new FocusHookCallback() {
            private boolean reported;

            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                param.setResult(null);
                if (reported) return;
                reported = true;
                log("display cutout painting suppressed first " + label + " draw skipped");
            }
        });
    }

    /**
     * 屏蔽原生超级岛的视图层，在插件 ClassLoader 就绪后调用。
     *
     * <p>{@code FEATURE_DYNAMIC_ISLAND=false} 只挡住 SystemUI 侧的内容下发与图标归并；岛窗口仍可能被
     * 插件创建出来，此时没有内容、只剩插件 {@code DynamicIslandBackgroundView} 画的那块黑色圆角背景，
     * 表现就是整个状态栏全黑显示"脑门"。所以这里在插件入口拦截：不新增、不更新岛视图，
     * 并把背景透明度钉为 0。add/update 拦截也会阻止依赖视图执行的状态流转，
     * OS4 小爱的展开查询与收起完成由 SuppressedIslandLifecycle 限定范围补齐。
     *
     * <p>岛内容转焦点通知由 {@code islandCompat} 通路负责，这里不做任何转换。
     */
    private void blockDynamicIslandViews(ClassLoader pluginLoader) {
        if (islandViewsBlocked) return;
        try {
            Class<?> contentPlugin = FocusReflection.findClass(pluginLoader,
                    "miui.systemui.notification.NotificationDynamicIslandPluginImpl");
            Class<?> windowView = FocusReflection.findClass(pluginLoader,
                    "miui.systemui.dynamicisland.window.DynamicIslandWindowView");
            Class<?> windowController = FocusReflection.findClass(pluginLoader,
                    "miui.systemui.dynamicisland.window.DynamicIslandWindowViewController");
            Class<?> background = FocusReflection.findClass(pluginLoader,
                    "miui.systemui.dynamicisland.DynamicIslandBackgroundView");
            // APK: miui.systemui.plugin 18.3.2.22.0/code183022200，作者只读 MCP
            // http://192.168.31.20:8787/mcp；OS4 通知插件无 add/update，入口在窗口及控制器。
            // 私有接口版权/许可未确认，仅按接口事实独立适配；可选目标缺失不能中止后续屏蔽。
            int contentAddHooks = suppressIslandViewCall(contentPlugin, "addDynamicIslandView");
            int contentUpdateHooks = suppressIslandViewCall(contentPlugin, "updateDynamicIslandView");
            int contentHooks = contentAddHooks + contentUpdateHooks;
            int viewHooks = suppressIslandViewCall(windowView, "updateDynamicIslandView")
                    + suppressIslandViewCall(windowView, "updateDynamicIslandViewSuspend");
            islandControllerAddHooks = suppressIslandViewCall(windowController, "addDynamicIslandView");
            int controllerUpdateHooks = suppressIslandViewCall(windowController, "updateDynamicIslandView");
            int controllerHooks = islandControllerAddHooks + controllerUpdateHooks;
            // 仅原生岛背景兜底，不触碰 Focus/Compose chips、重要提示宿主或舞台视图树。
            int drawHooks = optionalIslandHooks(background, "onDraw", new FocusHookCallback() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(null);
                }
            });
            int visibilityHooks = optionalIslandHooks(background, "setVisibility", new FocusHookCallback() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length == 1 && param.args[0] instanceof Integer) {
                        param.args[0] = View.GONE;
                    }
                }
            });
            int alphaHooks = optionalIslandHooks(background, "alphaAnimation", new FocusHookCallback() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args.length == 1 && param.args[0] instanceof Float) param.args[0] = 0f;
                }
            });
            // OS4 18.3.2.22.0 的命令实际位于 controller/proxy，通知插件本身无此方法。
            // 接口来源及版本见 SuppressedIslandLifecycle；诊断不改变命令的结果和时序。
            int commandHooks = observeIslandCommands(windowController);
            Class<?> proxy = FocusReflection.findClass(pluginLoader,
                    "miui.systemui.dynamicisland.window.DynamicIslandWindowViewCreator$dynamicIslandContentProxy$2$1");
            commandHooks += observeIslandCommands(proxy);
            islandViewsBlocked = ((contentAddHooks > 0 && contentUpdateHooks > 0)
                    || (islandControllerAddHooks > 0 && controllerUpdateHooks > 0))
                    && drawHooks > 0 && visibilityHooks > 0 && alphaHooks > 0;
            log("Dynamic Island view blocking " + (islandViewsBlocked ? "ready" : "partial")
                    + " contentHooks=" + contentHooks + " viewHooks=" + viewHooks
                    + " controllerHooks=" + controllerHooks + " backgroundHooks="
                    + drawHooks + "/" + visibilityHooks + "/" + alphaHooks);
            debug("island-lifecycle stage=view-install mode=" + (islandViewsBlocked ? "blocked" : "partial")
                    + " contentHooks=" + contentHooks + " viewHooks=" + viewHooks + " controllerHooks=" + controllerHooks
                    + " controllerAddHooks=" + islandControllerAddHooks + " commandHooks=" + commandHooks);
            if (islandControllerAddHooks == 0) {
                log("island lifecycle completion disabled: controller add hook missing");
            }
            if (suppressedIslandLifecycle != null) suppressedIslandLifecycle.diagnose("plugin-ready");
        } catch (Throwable t) {
            error("blockDynamicIslandViews", t);
        }
    }

    /** 可选接口缺失返回零；单个后端失败也不能阻断其他独立屏蔽入口。 */
    private int optionalIslandHooks(Class<?> owner, String name, FocusHookCallback callback) {
        try {
            int count = hookInstaller.optionalAllMethods(owner, name, callback).size();
            debug("island-lifecycle stage=target-install owner="
                    + (owner == null ? "missing" : owner.getName()) + " method=" + name + " hooks=" + count);
            return count;
        } catch (Throwable failure) {
            error("island target install " + (owner == null ? "missing" : owner.getName()) + "#" + name, failure);
            return 0;
        }
    }

    /** 按方法名整组拦截，避免依赖只在插件 ClassLoader 里可见的参数类型。 */
    private int suppressIslandViewCall(Class<?> owner, String name) {
        return optionalIslandHooks(owner, name, new FocusHookCallback() {
            private boolean reported;
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                param.setResult(null);
                if (reported) return;
                reported = true;
                debug("island-lifecycle stage=view-blocked method=" + owner.getSimpleName() + "#" + name);
            }
        });
    }

    private int observeIslandCommands(Class<?> owner) {
        if (!BuildConfig.DEBUG || owner == null) return 0;
        return optionalIslandHooks(owner, "handleDynamicIsland", new FocusHookCallback() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (param.args.length == 0 || !(param.args[0] instanceof Bundle)) return;
                Bundle command = (Bundle) param.args[0];
                String action = command.getString("action_key", "");
                // 高度/宽度/触摸更新会逐帧到达，只记录收起、移除及是否存在岛的请求。
                if (!"action_collapse_expanded".equals(action)
                        && !"action_remove_island".equals(action)
                        && !"action_request_has_island".equals(action)
                        && !"action_request_need_return_island".equals(action)) return;
                debug("island-lifecycle stage=command owner=" + owner.getSimpleName()
                        + " " + islandCommand(command) + " failed=" + param.hasThrowable());
                if (param.hasThrowable()) error("island-lifecycle command " + action, param.getThrowable());
            }
        });
    }

    /** 打印插件命令的 action 与标量参数，用于定位设备通知等真实入口。 */
    private static String islandCommand(Object argument) {
        if (!(argument instanceof Bundle)) return String.valueOf(argument);
        Bundle bundle = (Bundle) argument;
        StringBuilder text = new StringBuilder("action=").append(bundle.getString("action_key"));
        for (String key : bundle.keySet()) {
            if ("action_key".equals(key)) continue;
            Object value = bundle.get(key);
            if (value instanceof String || value instanceof Integer || value instanceof Boolean) {
                text.append(' ').append(key).append('=').append(value);
            }
        }
        return text.toString();
    }

    private void recordOS3FocusDecision(FocusData data, boolean accepted, String displayText) {
        if (os3CaptureSource != null) {
            os3CaptureSource.onFocusDecision(data.key, data.packageName, data.notification, accepted, displayText);
        }
    }

    private void hookShowOnStatusBar() {
        try {
            Class<?> utils = FocusReflection.findClass(
                    "com.android.systemui.statusbar.notification.utils.FocusUtils",
                    classLoader);
            Class<?> expanded = FocusReflection.findClass(
                    "com.android.systemui.statusbar.notification.ExpandedNotification",
                    classLoader);

            hookInstaller.exact(utils, "showOnStatusBar", expanded,
                    new FocusHookCallback() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!currentSettings.islandCompat && !currentSettings.mediaFocusEnabled) return;
                            FocusData data = inspectExpanded(param.args[0]);
                            if (isFocusDisplayExpired(data)) {
                                clearPreMark(param.args[0], true);
                                log("focus display limit reached before show key="
                                        + (data == null ? "null" : data.key));
                                return;
                            }
                            if (data != null && currentSettings.mediaFocusEnabled
                                    && activeMediaNotificationKeys.contains(data.key)) {
                                try {
                                    boolean originalFocus = getBooleanField(param.args[0],
                                            "mIsFocusNotification", false);
                                    preMarkedOriginalFocus.put(param.args[0], originalFocus);
                                    preMarkedIslands.add(param.args[0]);
                                    FocusReflection.setBooleanField(param.args[0],
                                            "mIsFocusNotification", true);
                                    debug("media premark key=" + data.key + " package="
                                            + data.packageName);
                                } catch (Throwable t) {
                                    error("markMediaFocusBeforeShow", t);
                                }
                            }
                            IslandText islandText = (data != null && shouldConvert(data))
                                    ? extractIslandContent(data) : null;
                            if (islandText != null && !TextUtils.isEmpty(islandText.text)) {
                                try {
                                    boolean originalFocus = getBooleanField(param.args[0],
                                            "mIsFocusNotification", false);
                                    preMarkedOriginalFocus.put(param.args[0], originalFocus);
                                    FocusReflection.setBooleanField(param.args[0], "mIsFocusNotification", true);
                                    preMarkedIslands.add(param.args[0]);
                                    log("marked island notification for focus conversion source="
                                            + islandText.source);
                                } catch (Throwable t) {
                                    error("markIslandFocusBeforeShow", t);
                                }
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            FocusData data = inspectExpanded(param.args[0]);
                            if (data == null) return;
                            if (isFocusDisplayExpired(data)) {
                                clearPreMark(param.args[0], true);
                                param.setResult(false);
                                recordOS3FocusDecision(data, false, null);
                                log("focus display limit reached key=" + data.key);
                                return;
                            }

                            boolean original = Boolean.TRUE.equals(param.getResult());
                            if (currentSettings.mediaFocusEnabled
                                    && activeMediaNotificationKeys.contains(data.key)) {
                                try {
                                    FocusReflection.setBooleanField(param.args[0],
                                            "mIsFocusNotification", true);
                                } catch (Throwable t) {
                                    error("markMediaFocus", t);
                                }
                                param.setResult(true);
                                recordOS3FocusDecision(data, true, null);
                                log("media converted to focus key=" + data.key
                                        + " playing=" + (data.mediaContent == null ? "unknown"
                                        : data.mediaContent.playing));
                                return;
                            }
                            IslandText islandText = shouldConvert(data)
                                    ? extractIslandContent(data) : null;
                            if (islandText != null && !TextUtils.isEmpty(islandText.text)) {
                                try {
                                    FocusReflection.setBooleanField(param.args[0], "mIsFocusNotification", true);
                                } catch (Throwable t) {
                                    error("markIslandFocus", t);
                                }
                                param.setResult(true);
                                recordOS3FocusDecision(data, true, islandText.text);
                                log("island converted to focus source=" + islandText.source
                                        + " content=" + islandText.text);
                                return;
                            }
                            clearPreMark(param.args[0], true);
                            boolean fallback = data.isFocus && data.hasMainRv;
                            recordOS3FocusDecision(data, original || fallback, data.ticker);
                            if (!original && fallback) {
                                param.setResult(true);
                                log("showOnStatusBar fallback=true " + data.summary());
                            } else {
                                log("showOnStatusBar=" + original + " " + data.summary());
                            }
                        }
                    });
        } catch (Throwable t) {
            if (os3CaptureSource != null) os3CaptureSource.disable();
            error("hookShowOnStatusBar", t);
        }
    }

    /**
     * 来源：作者授权 OS3 SystemUI 16.03.251211.r / 202501210，MT APK MCP。
     * FocusedNotifPromptView.setIconDrawable(Z) 读 mData 与 mIcon；onDarkChanged 保存
     * mTintColor/mIsLight，调色板回调按 mUseTint 选 mTintColor 或 mLightColor/mDarkColor。
     * 接口来自小米及 Android 上游；ROM 私有许可未确认。
     */
    private void hookOS3DeviceIconTint() {
        try {
            Class<?> prompt = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptView", classLoader);
            for (String method : new String[]{"onFinishInflate", "onAttachedToWindow", "setData",
                    "setIconDrawable", "onDarkChanged", "onLightDarkTintChanged"}) {
                hookInstaller.allMethods(prompt, method, new FocusHookCallback() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (!param.hasThrowable()) {
                            applyOS3IconSize(param.thisObject);
                            applyOS3DividerAppearance(param.thisObject);
                            applyOS3DeviceIconTint(param.thisObject);
                        }
                    }
                });
            }
            Class<?> controller = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptController", classLoader);
            // OS3 updateFromConfigChanged最后重新写mIconWidth，setIconDrawable的after尚早于这次覆盖。
            hookInstaller.allMethods(controller, "updateFromConfigChanged", new FocusHookCallback() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable()) return;
                    Object view = getField(param.thisObject, "mView");
                    if (view == null) return;
                    applyOS3IconSize(view);
                    applyOS3DividerAppearance(view);
                    Object bean = getField(view, "mData");
                    if (bean != null) {
                        try {
                            patchBean(bean, "OS3 configuration icon refresh");
                            FocusReflection.callMethod(view, "setIconDrawable",
                                    getBooleanField(view, "mIsLight", true));
                        } catch (Throwable failure) { error("OS3 configuration icon refresh", failure); }
                    }
                }
            });
        } catch (Throwable failure) { error("hook OS3 device icon tint", failure); }
    }

    private void applyOS3DividerAppearance(Object prompt) {
        if (os3FocusDivider != null && prompt instanceof View) os3FocusDivider.apply((View) prompt);
    }

    private void applyOS3IconSize(Object prompt) {
        try {
            // 原生mContent为mIcon后的兄弟容器，已核实marginStart引用focused_notif_content_start。
            // 只改容器外侧间距，不扫描或修改通知RemoteViews内部的图标/文字布局。
            Object content = getField(prompt, "mContent");
            if (content instanceof View) {
                View view = (View) content;
                ViewGroup.LayoutParams raw = view.getLayoutParams();
                if (raw instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) raw;
                    int gap = FocusSystemDimensions.iconTextGapPx(view.getContext(),
                            currentSettings.focusIconTextGapDp, FocusRestoreSettings.HOOK_MODE_OS3);
                    if (margins.getMarginStart() != gap) {
                        margins.setMarginStart(gap);
                        view.setLayoutParams(margins);
                        FocusReflection.callMethod(prompt, "setNeedUpdateRect", true);
                    }
                }
            }
            Object image = getField(prompt, "mIcon");
            if (!(image instanceof View)) return;
            View icon = (View) image;
            ViewGroup.LayoutParams params = icon.getLayoutParams();
            if (params == null) return;
            int size = FocusIconStyler.statusBarSizePx(icon.getContext(), currentSettings.focusIconSizeDp);
            // 来源：OS3 ROM updateIconRect按mIconWidth修正水平矩形；Controller配置更新会重置它。
            // 控件、像素与定位字段同步，不扫描通知RemoteViews内部图标。
            boolean changed = params.width != size || params.height != size;
            if (changed) {
                params.width = size;
                params.height = size;
                icon.setLayoutParams(params);
            }
            Object width = getField(prompt, "mIconWidth");
            if (width instanceof Integer && (Integer) width != size) {
                FocusReflection.setIntField(prompt, "mIconWidth", size);
                changed = true;
            }
            // 布局完成后由ROM自己的定位链重读实际矩形，避免立即读取旧View尺寸。
            if (changed) FocusReflection.callMethod(prompt, "setNeedUpdateRect", true);
        } catch (Throwable failure) { error("OS3 focus icon size", failure); }
    }

    private void applyOS3DeviceIconTint(Object prompt) {
        FocusData data = inspectBean(getField(prompt, "mData"));
        if (data == null || !isConstructedDevice(data.notification) || data.contentRv != null) return;
        Object image = getField(prompt, "mIcon");
        if (!(image instanceof android.widget.ImageView) || !(prompt instanceof View)) return;
        SelectedFocusIcon selected = selectFocusIcon(data.notification, data.islandParam, data.packageName,
                data.sbn, true);
        if (!getBooleanField(prompt, "mIsLight", true)) {
            selected = selectDarkFocusIcon(data.notification, data.islandParam, selected);
        }
        if (selected == null) return;
        boolean useTint = getBooleanField(prompt, "mUseTint", true);
        String colorField = useTint ? "mTintColor"
                : getBooleanField(prompt, "mIsLight", true) ? "mLightColor" : "mDarkColor";
        Object color = getField(prompt, colorField);
        if (!(color instanceof Integer)) return;
        try {
            // 每次从通知原图重绘，关闭开关立即恢复原色，不叠加之前的着色结果。
            Context iconContext = ((View) prompt).getContext();
            FocusIconStyler.Result styled = FocusIconStyler.loadAtSize(iconContext, selected.icon,
                    false, currentSettings.tintDeviceIcon, (Integer) color,
                    FocusIconStyler.statusBarSizePx(iconContext, currentSettings.focusIconSizeDp));
            if (styled != null) ((android.widget.ImageView) image).setImageDrawable(styled.drawable);
        } catch (Throwable failure) { error("OS3 device icon tint key=" + data.key, failure); }
    }

    private void hookPromptViewSetData() {
        try {
            Class<?> view = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptView",
                    classLoader);
            Class<?> bean = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptController$FocusedNotifBean",
                    classLoader);


            hookInstaller.exact(view, "setData", bean, boolean.class,
                    new FocusHookCallback() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Object bean = param.args[0];
                            // null、换通知、暂停/恢复及同 key 新代次都先撤销旧 tick，防止复用视图串写。
                            stopClockTimer(param.thisObject);
                            releasePromptDescription((View) param.thisObject);
                            synchronized (appliedIslandTexts) { appliedIslandTexts.remove(param.thisObject); }
                            FocusLongPressGesture gesture = promptLongPressGesture(param.thisObject);
                            if (gesture != null) {
                                FocusData previous = inspectBean(getField(param.thisObject, "mData"));
                                FocusData next = inspectBean(bean);
                                if (previous == null || next == null
                                        || !TextUtils.equals(previous.key, next.key)) gesture.invalidateTarget();
                            }
                            patchBean(bean, "before setData");
                            // The application's own RemoteViews are hidden on this prompt view when
                            // this module writes its own text, and the ROM only ever puts them back
                            // through updateRemoteViews — which it does not call for a notification
                            // that carries no miui.focus.rv. The prompt view is reused across
                            // notifications, so a container left GONE for an earlier notification
                            // would blank the pill of any later one this module does not manage.
                            if (!convertedBeans.containsKey(bean)) {
                                String reverted = restoreRemoteViewsPrompt(param.thisObject);
                                if (reverted != null) {
                                    debug("setData reverted a leaked RemoteViews hide " + reverted);
                                }
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.hasThrowable()) {
                                error("setData original", param.getThrowable());
                                return;
                            }
                            if (param.thisObject instanceof View) {
                                synchronized (os3PromptViews) { os3PromptViews.add((View) param.thisObject); }
                                View displayView = (View) param.thisObject;
                                if (FocusReflection.getAdditionalInstanceField(displayView, "focusRestoreDisplayLayout") == null) {
                                    View.OnLayoutChangeListener listener = (v,l,t,r,b,ol,ot,or,ob) -> scheduleOS3DisplayCommit();
                                    displayView.addOnLayoutChangeListener(listener);
                                    FocusReflection.setAdditionalInstanceField(displayView, "focusRestoreDisplayLayout", listener);
                                }
                            }
                            Object bound = getField(param.thisObject, "mData");
                            Object writer = param.args[0];
                            if (bound != null && bound != writer && writer != null
                                    && getField(bound, "sbn") == getField(writer, "sbn")) {
                                promptCopyWriters.put(bound, new WeakReference<>(writer));
                            } else {
                                promptCopyWriters.remove(bound);
                            }
                            FocusData data = inspectBean(bound);
                            log("after setData "
                                    + (data == null ? "bean=null" : data.summary()));
                            reloadSettings(false);
                            applyTextWidth(param.thisObject);
                            // A focus notification that carries no miui.focus.rv of its own never
                            // reaches updateRemoteViews, so this is the only point at which its pill
                            // can be given the parsed island text; without it the pill shows whatever
                            // the ROM derived from a notification whose text lives in the payload.
                            // Idempotent: preferConvertedIslandText reuses the text already applied
                            // to this view and only touches the view tree when that text changes.
                            preferConvertedIslandText(param.thisObject, data);
                            preferMediaText(param.thisObject, data);
                            if (!clockTimerBindings.containsKey(param.thisObject)) {
                                scheduleNativeMarquee(param.thisObject, data);
                            }
                            // 同为 showing=true 时 ROM 不再通知显隐变化；等 setData 调用链结束读当前 bean。
                            scheduleOS3ClockRefresh();
                            scheduleOS3DisplayCommit();
                        }
                    });
        } catch (Throwable t) {
            error("hookPromptViewSetData", t);
        }
    }

    private synchronized boolean reloadSettings(boolean force) {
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
        SETTINGS_EXECUTOR.execute(() -> {
            try {
                synchronized (SETTINGS_READ_LOCK) {
                    readProviderSettings(generation);
                }
            } finally {
                synchronized (HyperOS3FocusRestoreHook.this) {
                    settingsReadQueued = false;
                }
            }
        });
        return hasSuccessfulProviderSettings;
    }

    private boolean readProviderSettings(long generation) {
        try {
            Context context = systemUiContext;
            if (context == null) {
                Object currentApplication = FocusReflection.callStaticMethod(
                        Class.forName("android.app.ActivityThread"), "currentApplication");
                if (currentApplication instanceof Context) {
                    Context application = (Context) currentApplication;
                    Context applicationContext = application.getApplicationContext();
                    context = applicationContext != null ? applicationContext : application;
                    systemUiContext = context;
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
            boolean swipeChanged;
            boolean appearanceChanged;
            boolean marqueeOptimizationChanged;
            boolean islandConversionChanged;
            boolean richTextChanged;
            boolean advancedMaterialChanged;
            boolean iconSelectionChanged;
            boolean hideTimeChanged;
            boolean displayLimitChanged;
            boolean expiredIconSettingChanged;
            synchronized (this) {
                if (generation != settingsReadGeneration) return false;
                swipeChanged = currentSettings.focusSwipeEnabled != next.focusSwipeEnabled;
                appearanceChanged = !sameFocusAppearance(currentSettings, next);
                marqueeOptimizationChanged = currentSettings.marqueeUpdateOptimization != next.marqueeUpdateOptimization;
                iconSelectionChanged = !sameFocusIconSelection(currentSettings, next);
                islandConversionChanged = currentSettings.islandCompat != next.islandCompat
                        || currentSettings.islandTextMode != next.islandTextMode
                        || !TextUtils.equals(currentSettings.generalSeparator, next.generalSeparator)
                        || !TextUtils.equals(currentSettings.sideSeparator, next.sideSeparator)
                        || !currentSettings.islandForcePackages.equals(next.islandForcePackages);
                richTextChanged = currentSettings.islandRichText != next.islandRichText;
                advancedMaterialChanged = currentSettings.advancedMaterialEnabled != next.advancedMaterialEnabled;
                displayLimitChanged = currentSettings.focusMaxDisplaySeconds != next.focusMaxDisplaySeconds
                        || !currentSettings.focusTimeoutExemptPackages.equals(next.focusTimeoutExemptPackages);
                expiredIconSettingChanged = currentSettings.showExpiredFocusIcon != next.showExpiredFocusIcon;
                hideTimeChanged = false;
                for (int kind : new int[]{FocusKind.NORMAL, FocusKind.MEDIA, FocusKind.DEVICE}) {
                    hideTimeChanged |= currentSettings.hideTimeForKind(kind) != next.hideTimeForKind(kind);
                }
                currentSettings = next;
                NativeFocusAppearance.setAdvancedMaterialEnabled(next.advancedMaterialEnabled);
                appliedSettingsGeneration = readGeneration[0];
                if (modeHooksInstalled && next.hookMode != installedHookMode) {
                    log("hook mode change saved configuredMode=OS" + next.hookMode
                            + " installedMode=OS" + installedHookMode
                            + "; restart SystemUI or device to apply");
                }
            }
            if ((displayLimitChanged || expiredIconSettingChanged) && modeHooksInstalled && mainHandler != null) {
                mainHandler.post(() -> {
                    if (displayLimitChanged) updateFocusExpiry();
                    // 关闭时重建一次，撤回仍存活的到期通知在原生列表中的普通图标分类。
                    if (expiredIconSettingChanged || currentSettings.showExpiredFocusIcon) {
                        refreshExpiredFocusIcons();
                    }
                });
            }
            if (advancedMaterialChanged && mainHandler != null) {
                // 设置读取在后台；刷新时使用最新门控，不捕获旧配置，后续无关更新也不丢清理。
                if (!mainHandler.post(() -> {
                    FocusBannerController controller = bannerController;
                    if (controller != null) controller.refreshMaterialSetting();
                })) error("refresh banner material setting", new IllegalStateException("main handler rejected material refresh"));
            }
            if (hideTimeChanged && modeHooksInstalled && mainHandler != null
                    && installedHookMode == FocusRestoreSettings.HOOK_MODE_OS3) {
                mainHandler.post(() -> {
                    if (currentSettings == next) scheduleOS3ClockRefresh();
                });
            }
            if (richTextChanged && modeHooksInstalled && mainHandler != null) {
                mainHandler.post(() -> {
                    if (currentSettings != next) return;
                    refreshConvertedPromptTexts();
                });
            }
            if (islandConversionChanged && modeHooksInstalled && mainHandler != null) {
                mainHandler.post(() -> {
                    // 在主线程按最新配置重算，即使后续无关配置已经替换了 next 也须撤回旧正文。
                    clearIslandRuleOverrides();
                    for (OS3ClockTimerBinding binding : new ArrayList<>(clockTimerBindings.values())) {
                        View prompt = binding.promptRef.get();
                        if (!binding.isCurrent() && prompt != null) {
                            // 关闭转换/移出白名单后交回 ROM，不能只停 tick 却留下最后一秒。
                            Object bean = getField(prompt, "mData");
                            Method setData = findPromptSetDataMethod();
                            if (setData == null) {
                                error("OS3 clock timer settings restore setData=missing", null);
                                continue;
                            }
                            try { setData.invoke(prompt, bean, false); }
                            catch (Throwable failure) { error("OS3 clock timer settings restore", failure); }
                        }
                    }
                    if (installedHookMode == FocusRestoreSettings.HOOK_MODE_OS3) {
                        for (View prompt : promptViewsSnapshot()) {
                            Object bean = getField(prompt, "mData");
                            FocusData data = inspectBean(bean);
                            restoreOriginalBean(bean, data, "islandRuleSettingsChanged");
                            patchBean(bean, "islandRuleSettingsChanged");
                        }
                        refreshConvertedPromptTexts();
                    } else if (os4Controller != null) {
                        os4Controller.refreshCurrentItems("island-rule-settings");
                    }
                });
            }
            if (swipeChanged && modeHooksInstalled && mainHandler != null) {
                mainHandler.post(() -> {
                    // 配置读取在后台；只让最新设置在主线程清手动状态并恢复当前模式的选择。
                    if (currentSettings.focusSwipeEnabled != next.focusSwipeEnabled) return;
                    if (installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4) {
                        if (os4Controller != null) os4Controller.onSwipeSettingChanged();
                    } else {
                        os3SwipeSelection.clear();
                        Object owner = os3SwipeOwner.get();
                        if (owner != null) {
                            try { FocusReflection.callMethod(owner, "update", 0); }
                            catch (Throwable failure) { error("OS3 swipe setting refresh", failure); }
                        }
                    }
                });
            }
            if (iconSelectionChanged && modeHooksInstalled && mainHandler != null
                    && installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4) {
                mainHandler.post(() -> {
                    if (os4Controller != null && sameFocusIconSelection(currentSettings, next)) {
                        os4Controller.refreshCurrentItems("focus-icon-settings");
                    }
                });
            }
            if (marqueeOptimizationChanged && modeHooksInstalled && mainHandler != null) {
                mainHandler.post(() -> {
                    if (currentSettings.marqueeUpdateOptimization != next.marqueeUpdateOptimization) return;
                    if (os4Controller != null) {
                        os4Controller.onAppearanceSettingChanged();
                    } else {
                        cancelCurrentMarquee();
                        resumeMarqueeWhenShown = false;
                        Object controller = os3PromptControllerRef.get();
                        Object view = getField(controller, "mView");
                        if (view instanceof View && ((View) view).isShown()
                                && getBooleanField(controller, "mIsFocusedNotifPromptShowing", false)
                                && !clockTimerBindings.containsKey(view)) {
                            scheduleNativeMarquee(view, inspectBean(getField(view, "mData")));
                        }
                    }
                });
            }
            if (appearanceChanged && modeHooksInstalled && mainHandler != null) {
                mainHandler.post(() -> {
                    // 后台读取结果可能已被下一代设置替代；不让旧尺寸覆盖新设置。
                    if (!sameFocusAppearance(currentSettings, next)) return;
                    if (installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4) {
                        if (os4Controller != null) os4Controller.onAppearanceSettingChanged();
                    } else {
                        for (View prompt : promptViewsSnapshot()) {
                            if (!prompt.isAttachedToWindow()) continue;
                            applyOS3IconSize(prompt);
                            applyOS3DividerAppearance(prompt);
                            Object bean = getField(prompt, "mData");
                            // 隐藏的已挂载焦点可能只通过visibility恢复，也需同步位图；不改变显隐状态。
                            if (bean == null) continue;
                            try {
                                patchBean(bean, "appearance setting refresh");
                                FocusReflection.callMethod(prompt, "setIconDrawable",
                                        getBooleanField(prompt, "mIsLight", true));
                                if (prompt.isShown()) applyTextWidth(prompt);
                            } catch (Throwable failure) { error("OS3 appearance refresh", failure); }
                        }
                    }
                });
            }
            if (!next.independentFocusBanner) {
                FocusBannerController controller = bannerController;
                if (controller != null) controller.dismiss("setting-disabled");
            }
            hasSuccessfulProviderSettings = true;
            logProviderSettingsState(true, null);
            installHooksAfterDeferredSettings();
            reportLoadedStatus();
            if (mainHandler != null && installedHookMode == FocusRestoreSettings.HOOK_MODE_OS3) {
                mainHandler.post(this::scheduleOS3DisplayCommit);
            }
            return true;
        } catch (Throwable t) {
            logProviderSettingsState(false, t.getClass().getSimpleName());
            error("readProviderSettings", t);
            return false;
        }
    }

    private static boolean sameFocusIconSelection(HookSettings first, HookSettings second) {
        return first.autoFallbackSmallIcon == second.autoFallbackSmallIcon
                && first.skipUnadaptedColorSmallIcon == second.skipUnadaptedColorSmallIcon
                && first.adaptiveSmallIconCoverage == second.adaptiveSmallIconCoverage
                && first.adaptiveSmallIconRadius == second.adaptiveSmallIconRadius
                && first.iconDominantColorPercent == second.iconDominantColorPercent
                && first.focusIconPriority == second.focusIconPriority
                && first.tintIslandIcon == second.tintIslandIcon;
    }

    private static boolean sameFocusAppearance(HookSettings first, HookSettings second) {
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
            log("provider settings updated: " + currentSettings.describe());
        } else {
            log("provider settings unavailable: "
                    + (hasSuccessfulProviderSettings ? "keeping cached settings" : "using defaults")
                    + (TextUtils.isEmpty(reason) ? "" : " (" + reason + ")"));
        }
    }

    // Restored 0.7 behavior: constrain the text and its content slot, not the outer prompt.
    private void applyTextWidth(Object promptView) {
        if (promptView instanceof View) applyFocusTouchWidth((View) promptView);
        try {
            Object value = FocusReflection.getObjectField(promptView, "mContentText");
            if (!(value instanceof TextView)) return;
            TextView textView = (TextView) value;
            ViewGroup.LayoutParams params = textView.getLayoutParams();
            if (!currentSettings.limitWidth) {
                OriginalWidthState original;
                synchronized (originalTextWidths) {
                    original = originalTextWidths.remove(textView);
                }
                if (original == null) return;
                boolean changed = textView.getMaxWidth() != original.maxWidth;
                if (changed) textView.setMaxWidth(original.maxWidth);
                if (params != null && original.hasLayoutParams
                        && params.width != original.layoutWidth) {
                    params.width = original.layoutWidth;
                    textView.setLayoutParams(params);
                    changed = true;
                }
                if (changed) textView.requestLayout();
                log("restored system focus text width maxWidth=" + original.maxWidth
                        + " layoutWidth=" + (original.hasLayoutParams
                        ? original.layoutWidth : "unavailable"));
                return;
            }
            float density = textView.getResources().getDisplayMetrics().density;
            int configuredWidthDp = focusWidthDp(textView.getResources().getConfiguration());
            int widthPx = Math.max(1, Math.round(configuredWidthDp * density));
            synchronized (originalTextWidths) {
                OriginalWidthState original = originalTextWidths.get(textView);
                if (original == null) {
                    original = new OriginalWidthState(textView.getMaxWidth(),
                            params == null ? 0 : params.width, params != null, widthPx);
                    originalTextWidths.put(textView, original);
                } else {
                    if (textView.getMaxWidth() != original.lastAppliedWidth) {
                        original.maxWidth = textView.getMaxWidth();
                    }
                    if (params != null && params.width != original.lastAppliedWidth) {
                        original.layoutWidth = params.width;
                        original.hasLayoutParams = true;
                    }
                    original.lastAppliedWidth = widthPx;
                }
            }
            boolean changed = textView.getMaxWidth() != widthPx;
            if (changed) textView.setMaxWidth(widthPx);
            if (params != null && params.width != widthPx) {
                params.width = widthPx;
                textView.setLayoutParams(params);
                changed = true;
            }
            if (changed) textView.requestLayout();
            log("applied 0.7 manual focus text width=" + configuredWidthDp + "dp px=" + widthPx);
        } catch (Throwable t) {
            error("applyTextWidth", t);
        }
    }

    private int focusTouchWidthPx(View view) {
        boolean landscape = view.getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        int dp = FocusTouchWidth.dp(currentSettings.customTouchWidth, landscape,
                currentSettings.touchWidthDp, currentSettings.touchWidthLandscapeDp);
        return Math.round(dp * view.getResources().getDisplayMetrics().density);
    }

    private static final class OriginalFocusTouchWidth {
        final int minimumWidth;
        final boolean clickable;
        boolean clickInstalled;

        OriginalFocusTouchWidth(View content) {
            minimumWidth = content.getMinimumWidth();
            clickable = content.isClickable();
        }
    }

    private void applyFocusTouchWidth(View prompt) {
        try {
            Object contentValue = getField(prompt, "mContent");
            if (!(contentValue instanceof View)) return;
            View content = (View) contentValue;
            String stateKey = "focusRestoreOriginalTouchWidth";
            Object saved = FocusReflection.getAdditionalInstanceField(content, stateKey);
            OriginalFocusTouchWidth original = saved instanceof OriginalFocusTouchWidth
                    ? (OriginalFocusTouchWidth) saved : null;
            if (!currentSettings.customTouchWidth) {
                // 默认模式不接管容器；关闭已开启功能时撤销模块的最小宽度和空白点击。
                if (original != null) {
                    content.setMinimumWidth(original.minimumWidth);
                    if (original.clickInstalled) {
                        content.setOnClickListener(null);
                        content.setClickable(original.clickable);
                    }
                    FocusReflection.removeAdditionalInstanceField(content, stateKey);
                }
                return;
            }
            if (original == null) {
                original = new OriginalFocusTouchWidth(content);
                FocusReflection.setAdditionalInstanceField(content, stateKey, original);
            }
            View icon = getField(prompt, "mIcon") instanceof View ? (View) getField(prompt, "mIcon") : null;
            int decoration = prompt.getPaddingLeft() + prompt.getPaddingRight();
            if (icon != null && icon.getVisibility() != View.GONE) {
                decoration += Math.max(icon.getMeasuredWidth(), icon.getMinimumWidth());
                if (icon.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) icon.getLayoutParams();
                    decoration += margins.leftMargin + margins.rightMargin;
                }
            }
            if (content.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) content.getLayoutParams();
                // 起止值在RTL和尚未完成新一轮layout时也反映刚应用的图文间距。
                decoration += margins.getMarginStart() + margins.getMarginEnd();
            }
            int width = Math.max(original.minimumWidth, focusTouchWidthPx(prompt) - decoration);
            if (content.getMinimumWidth() != width) content.setMinimumWidth(width);
            // OS3 的点击监听原本只在文字/RemoteViews 层，扩容后空白由内容容器走同一入口。
            // 小米 SystemUI 16.03.251211.r：FocusedNotifPromptView.updateContentViewClickable /
            // onFocusNotifPromptClicked；用户只读 APK MCP，私有许可未确认。
            if (getField(prompt, "mData") != null
                    && (!content.hasOnClickListeners() || original.clickInstalled)) {
                content.setOnClickListener(clicked -> {
                    if (!prompt.isShown() || getField(prompt, "mData") == null) return;
                    try { FocusReflection.callMethod(prompt, "onFocusNotifPromptClicked"); }
                    catch (Throwable failure) { error("OS3 expanded focus click", failure); }
                });
                original.clickInstalled = true;
            } else if (getField(prompt, "mData") == null && original.clickInstalled) {
                content.setOnClickListener(null);
                content.setClickable(false);
            }
        } catch (Throwable failure) { error("OS3 apply focus touch width", failure); }
    }

    private int focusWidthDp(android.content.res.Configuration configuration) {
        boolean landscape = configuration != null
                && configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        int value = landscape ? currentSettings.widthLandscapeDp : currentSettings.widthDp;
        log("focus width select orientation=" + (landscape ? "landscape" : "portrait")
                + " widthDp=" + value + " portraitDp=" + currentSettings.widthDp
                + " landscapeDp=" + currentSettings.widthLandscapeDp);
        return value;
    }

    private boolean startNativeMarquee(TextView textView) {
        try {
            if (textView.getVisibility() != View.VISIBLE) return true;
            textView.setSingleLine(true);
            textView.setHorizontallyScrolling(true);
            textView.setEllipsize(TextUtils.TruncateAt.MARQUEE);
            CharSequence content = textView.getText();
            float textWidth = content == null ? 0f
                    : textView.getPaint().measureText(content.toString());
            float visibleContentWidth = getVisibleContentWidth(textView);
            logOS3TextViewport(textView, visibleContentWidth);
            // 装得下就静态显示。0.25.3 真机（竖屏、关闭宽度限制）：textWidth=126.0 与
            // visibleContentWidth=126.0 相等，此时启动 MARQUEE 会把文字推出可见区，界面上只剩
            // 焦点分隔竖线；横屏可见区足够宽才不会出现。空文本同样不启动。
            if (visibleContentWidth > 0f && textWidth <= visibleContentWidth) {
                if (currentSettings.marqueeUpdateOptimization) {
                    clearActiveMarqueeOwnerLocked();
                    // 由宽变窄时 ROM 可能只重新布局，不再调用 setData。
                    registerActiveMarqueeOwner(textView);
                    marqueeFits = true;
                }
                stopNativeMarquee(textView);
                textView.setSelected(false);
                textView.setMarqueeRepeatLimit(0);
                textView.scrollTo(0, 0);
                log("focus text fits; marquee skipped width=" + textView.getWidth()
                        + " textWidth=" + textWidth
                        + " visibleContentWidth=" + visibleContentWidth
                        + describeFocusTextGeometry(textView));
                return textView.getWidth() > 0;
            }
            textView.setFocusable(true);
            textView.setFocusableInTouchMode(true);
            // Re-selecting resets a marquee left in a completed/stale state by
            // the previous RemoteViews update.
            textView.setSelected(false);
            textView.setSelected(true);
            textView.setMarqueeRepeatLimit(MARQUEE_REPEAT_LIMIT);
            FocusReflection.callMethod(textView, "startMarqueeLocal");
            registerActiveMarqueeOwner(textView);
            marqueeFits = false;
            if (hasMarqueeOverflow(textView)) {
                stopNativeMarquee(textView);
                startFallbackMarquee(textView);
            }
            log("started native focus marquee width=" + textView.getWidth()
                    + " measured=" + textView.getMeasuredWidth()
                    + " selected=" + textView.isSelected()
                    + " focused=" + textView.isFocused()
                    + " textWidth=" + textView.getPaint().measureText(textView.getText().toString())
                    + " visibleContentWidth=" + getVisibleContentWidth(textView));
            return textView.getWidth() > 0;
        } catch (Throwable t) {
            error("startNativeMarqueeText", t);
            return true;
        }
    }

    private boolean startNativeMarquee(TextView textView, int attempt) {
        boolean ready = startNativeMarquee(textView);
        log("native focus marquee attempt=" + attempt);
        return ready;
    }

    /**
     * 设备通知的焦点提示显示后，把提示里的文本视图现场打两次（0.3s 与 1.3s）。
     *
     * <p>用来区分"文字颜色/几何不可见"和"显示后被清空"：前者的两次日志相同（都有文字、位置也对），
     * 后者会看到 t0 有文字、t1 变成空 —— 真机上竖屏只剩分隔竖线时，这两次日志的差别就是答案。
     */
    private void scheduleFocusPromptTextDump(String key) {
        mainHandler.postDelayed(() -> dumpFocusPromptTexts(key, "t0"), 300L);
        mainHandler.postDelayed(() -> dumpFocusPromptTexts(key, "t1"), 1_300L);
    }

    private void dumpFocusPromptTexts(String key, String mark) {
        try {
            List<View> prompts = new ArrayList<>(os3PromptViews);
            if (prompts.isEmpty()) {
                log("focus prompt text dump " + mark + " key=" + key + " prompt=none");
                return;
            }
            StringBuilder text = new StringBuilder();
            int[] budget = {4};
            for (View prompt : prompts) {
                // 文本有值不等于宿主可见；只在 Debug 的有限次现场采样记录父层状态。
                if (BuildConfig.DEBUG && prompt != null) {
                    Rect visible = new Rect();
                    boolean globalVisible = prompt.getGlobalVisibleRect(visible);
                    ViewParent parent = prompt.getParent();
                    debug("OS3 prompt host mark=" + mark + " key=" + key
                            + " attached=" + prompt.isAttachedToWindow()
                            + " shown=" + prompt.isShown() + " vis=" + prompt.getVisibility()
                            + " alpha=" + prompt.getAlpha() + " width=" + prompt.getWidth()
                            + " height=" + prompt.getHeight() + " globalVisible=" + globalVisible
                            + " rect=" + visible.toShortString()
                            + " parentAlpha=" + (parent instanceof View ? ((View) parent).getAlpha() : -1f)
                            + " parentVis=" + (parent instanceof View ? ((View) parent).getVisibility() : -1));
                }
                collectFocusTexts(prompt, text, budget);
            }
            log("focus prompt text dump " + mark + " key=" + key
                    + (text.length() == 0 ? " textViews=none" : text.toString()));
        } catch (Throwable t) {
            error("focus prompt text dump", t);
        }
    }

    private void collectFocusTexts(View node, StringBuilder out, int[] budget) {
        if (node == null || budget[0] <= 0) return;
        if (node instanceof TextView) {
            out.append('[').append(describeFocusTextGeometry((TextView) node));
            ViewParent parent = node.getParent();
            if (parent instanceof View) {
                View container = (View) parent;
                out.append(" parentWidth=").append(container.getWidth())
                        .append(" parentScrollX=").append(container.getScrollX());
            }
            out.append(']');
            budget[0]--;
        }
        if (!(node instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) node;
        for (int index = 0; index < group.getChildCount() && budget[0] > 0; index++) {
            collectFocusTexts(group.getChildAt(index), out, budget);
        }
    }

    /**
     * 焦点文本视图的现场状态，用于定位"竖屏只看得到分隔竖线"这一类不可见问题。
     *
     * <p>文字装得下、又没启动跑马灯却仍然看不见时，只可能是这三类原因之一：横向滚动没归零、
     * 颜色/透明度不可见、或者视图位置落在可见区之外。一次日志把三者一起打出来，避免继续靠猜。
     * 0.25.6 起再加 {@code text} / {@code gravity} / {@code layoutAlign}，用来区分"文字没落到视图上"
     * 与"文字在视图上但排布不可见"。
     */
    private String describeFocusTextGeometry(TextView textView) {
        try {
            int[] location = new int[2];
            textView.getLocationOnScreen(location);
            Rect visible = new Rect();
            boolean visibleRectOk = textView.getGlobalVisibleRect(visible);
            StringBuilder text = new StringBuilder()
                    .append(" text=").append(preview(textView.getText() == null
                            ? null : textView.getText().toString()))
                    .append(" scrollX=").append(textView.getScrollX())
                    .append(" alpha=").append(textView.getAlpha())
                    .append(" color=#").append(Integer.toHexString(textView.getCurrentTextColor()))
                    .append(" vis=").append(textView.getVisibility())
                    .append(" gravity=").append(textView.getGravity())
                    .append(" layoutAlign=").append(textView.getLayout() == null
                            ? "none" : textView.getLayout().getAlignment())
                    .append(" left=").append(textView.getLeft())
                    .append(" screenX=").append(location[0])
                    .append(" visibleRect=").append(visibleRectOk ? visible.toShortString() : "none");
            ViewParent parent = textView.getParent();
            if (parent instanceof View) {
                View container = (View) parent;
                text.append(" parentWidth=").append(container.getWidth())
                        .append(" parentScrollX=").append(container.getScrollX())
                        .append(" parentLeft=").append(container.getLeft());
            }
            return text.toString();
        } catch (Throwable t) {
            return " geometry=error:" + t;
        }
    }

    private void logOS3TextViewport(TextView textView, float viewportPx) {
        if (!BuildConfig.DEBUG) return;
        ViewParent parent = textView.getParent();
        ViewParent promptParent = parent instanceof View ? ((View) parent).getParent() : null;
        View prompt = promptParent instanceof View ? (View) promptParent : null;
        Object icon = prompt == null ? null : getField(prompt, "mIcon");
        android.util.DisplayMetrics metrics = textView.getResources().getDisplayMetrics();
        String geometry = "textViewPx=" + textView.getWidth()
                + " measuredTextViewPx=" + textView.getMeasuredWidth()
                + " textViewportPx=" + viewportPx
                + " layoutTextPx=" + (textView.getLayout() == null
                        || textView.getLayout().getLineCount() == 0
                        ? -1f : textView.getLayout().getLineWidth(0))
                + " paddingLeftPx=" + textView.getCompoundPaddingLeft()
                + " paddingRightPx=" + textView.getCompoundPaddingRight()
                + " contentPx=" + (parent instanceof View ? ((View) parent).getWidth() : -1)
                + " promptPx=" + (prompt == null ? -1 : prompt.getWidth())
                + " parentPx=" + (prompt != null && prompt.getParent() instanceof View
                        ? ((View) prompt.getParent()).getWidth() : -1)
                + " iconPx=" + (icon instanceof View ? ((View) icon).getWidth() : -1)
                + " density=" + metrics.density
                + " fontScale=" + textView.getResources().getConfiguration().fontScale
                + " textSizePx=" + textView.getTextSize()
                + " direction=" + textView.getLayoutDirection();
        String stateKey = "focusRestoreTextViewportDiagnostic";
        if (geometry.equals(FocusReflection.getAdditionalInstanceField(textView, stateKey))) return;
        FocusReflection.setAdditionalInstanceField(textView, stateKey, geometry);
        debug("DIAG OS3 focus layout owner=" + System.identityHashCode(textView) + " " + geometry);
    }

    private boolean hasMarqueeOverflow(TextView textView) {
        float textWidth = textView.getPaint().measureText(textView.getText().toString());
        float layoutWidth = textView.getLayout() == null
                ? 0f : textView.getLayout().getLineWidth(0);
        float availableWidth = getVisibleContentWidth(textView);
        return availableWidth > 0f && Math.max(textWidth, layoutWidth) > availableWidth;
    }

    private float getVisibleContentWidth(TextView textView) {
        int[] location = new int[2];
        textView.getLocationOnScreen(location);
        int textScreenLeft = location[0];
        int visibleLeft = textScreenLeft;
        int visibleRight = visibleLeft + textView.getWidth();

        Rect visibleRect = new Rect();
        if (textView.getGlobalVisibleRect(visibleRect) && visibleRect.width() > 0) {
            visibleLeft = Math.max(visibleLeft, visibleRect.left);
            visibleRight = Math.min(visibleRight, visibleRect.right);
        }

        ViewParent ancestor = textView.getParent();
        while (ancestor instanceof View && visibleRight > visibleLeft) {
            View parent = (View) ancestor;
            parent.getLocationOnScreen(location);
            visibleLeft = Math.max(visibleLeft, location[0]);
            visibleRight = Math.min(visibleRight, location[0] + parent.getWidth());
            ancestor = parent.getParent();
        }

        // OS3 原生文字带尾部 padding；父层先裁掉这段留白时，不能再从裁后宽度扣一遍。
        // 来源与尺寸核对：2026-10-31 MT APK MCP，SystemUI 16.03.251211.r，
        // status_bar.xml / FocusedTextView；小米及 Android 上游，私有许可未确认。
        // 只依据布局事实独立计算文字区交集，不改变原生 padding 或持久宽度语义。
        return FocusContentGeometry.visibleTextWidth(textView.getWidth(),
                textView.getCompoundPaddingLeft(), textView.getCompoundPaddingRight(),
                visibleLeft - textScreenLeft, visibleRight - textScreenLeft);
    }

    private void stopNativeMarquee(TextView textView) {
        try {
            Object marquee = getField(textView, "mMarquee");
            if (marquee != null) FocusReflection.callMethod(marquee, "stop");
        } catch (Throwable t) {
            error("stopNativeMarquee", t);
        }
    }

    private synchronized void registerActiveMarqueeOwner(final TextView textView) {
        if (activeMarqueeText == textView && activeMarqueeDetachListener != null) return;
        clearActiveMarqueeOwnerLocked();
        activeMarqueeText = textView;
        activeMarqueeDetachListener = new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {
            }

            @Override public void onViewDetachedFromWindow(View view) {
                synchronized (HyperOS3FocusRestoreHook.this) {
                    if (activeMarqueeText == textView) cancelCurrentMarquee();
                }
            }
        };
        textView.addOnAttachStateChangeListener(activeMarqueeDetachListener);
        if (currentSettings.marqueeUpdateOptimization) textView.addOnLayoutChangeListener(marqueeLayoutListener);
    }

    private void clearActiveMarqueeOwnerLocked() {
        TextView textView = activeMarqueeText;
        if (textView != null && activeMarqueeDetachListener != null) {
            textView.removeOnAttachStateChangeListener(activeMarqueeDetachListener);
            textView.removeOnLayoutChangeListener(marqueeLayoutListener);
        }
        marqueeDistance = 0;
        marqueeFits = false;
        activeMarqueeText = null;
        activeMarqueeDetachListener = null;
        if (fallbackMarqueeAnimator != null) {
            fallbackMarqueeAnimator.cancel();
            fallbackMarqueeAnimator = null;
        }
        if (textView != null) {
            stopNativeMarquee(textView);
            textView.scrollTo(0, 0);
        }
    }

    private void saveMarqueePosition() {
        ValueAnimator animator = fallbackMarqueeAnimator;
        if (marqueeProgress != null && animator != null && animator.isStarted()) {
            marqueeProgress.save((Integer) animator.getAnimatedValue(), animator.getAnimatedFraction());
        }
    }

    private void refreshMarqueeViewport(TextView textView) {
        if (!currentSettings.marqueeUpdateOptimization || activeMarqueeText != textView
                || (!marqueeFits && fallbackMarqueeAnimator == null)
                || marqueeProgress == null || !marqueeProgress.displays(textView.getText())
                || !textView.isAttachedToWindow() || !textView.isShown()) return;
        startFallbackMarquee(textView);
    }

    private void startFallbackMarquee(TextView textView) {
        try {
            float textWidth = textView.getPaint().measureText(textView.getText().toString());
            float layoutWidth = textView.getLayout() == null
                    ? 0f : textView.getLayout().getLineWidth(0);
            textWidth = Math.max(textWidth, layoutWidth);
            float availableWidth = getVisibleContentWidth(textView);
            final int distance = Math.round(textWidth - availableWidth);
            if (availableWidth <= 0f) return;
            if (distance <= 0) {
                if (fallbackMarqueeAnimator != null) {
                    fallbackMarqueeAnimator.cancel();
                    fallbackMarqueeAnimator = null;
                    if (marqueeProgress != null) marqueeProgress.save(0f, 0f);
                    textView.scrollTo(0, 0);
                }
                marqueeFits = true;
                return;
            }
            marqueeFits = false;
            if (fallbackMarqueeAnimator != null) {
                if (marqueeProgress != null && distance == marqueeDistance && fallbackMarqueeAnimator.isStarted()) return;
                saveMarqueePosition();
                fallbackMarqueeAnimator.cancel();
                if (BuildConfig.DEBUG) debug("OS3 marquee viewport distance=" + marqueeDistance + "->" + distance);
            }
            marqueeDistance = distance;
            fallbackMarqueeAnimator = currentSettings.marqueeBounce
                    ? ValueAnimator.ofInt(0, distance, 0)
                    : ValueAnimator.ofInt(0, distance);
            fallbackMarqueeAnimator.setDuration(FocusMarqueeProgress.duration(distance));
            fallbackMarqueeAnimator.setInterpolator(new LinearInterpolator());
            fallbackMarqueeAnimator.setRepeatCount(ValueAnimator.INFINITE);
            fallbackMarqueeAnimator.addUpdateListener(animation -> {
                if (animation == fallbackMarqueeAnimator && activeMarqueeText == textView
                        && textView.getVisibility() == View.VISIBLE) {
                    textView.scrollTo((Integer) animation.getAnimatedValue(), 0);
                }
            });
            if (marqueeProgress != null) fallbackMarqueeAnimator.setCurrentFraction(marqueeProgress.fraction(distance));
            fallbackMarqueeAnimator.start();
            log("started fallback focus marquee textWidth=" + textWidth
                    + " availableWidth=" + availableWidth + " distance=" + distance);
        } catch (Throwable t) {
            error("startFallbackMarquee", t);
        }
    }

    private void hookFocusedTextMarquee() {
        try {
            Class<?> textClass = FocusReflection.findClass(
                    "com.android.systemui.statusbar.widget.FocusedTextView",
                    classLoader);
            hookInstaller.allMethods(textClass, "startMarqueeLocal", new FocusHookCallback() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    // The OEM method copies its private marqueeLimit into
                    // TextView immediately before starting the animator.
                    FocusReflection.setIntField(param.thisObject,
                            "marqueeLimit", MARQUEE_REPEAT_LIMIT);
                }
            });
            log("hooked FocusedTextView.startMarqueeLocal repeatLimit="
                    + MARQUEE_REPEAT_LIMIT);
        } catch (Throwable t) {
            error("hookFocusedTextMarquee", t);
        }
    }

    private synchronized void scheduleNativeMarquee(Object promptView, FocusData data) {
        try {
            Object value = FocusReflection.getObjectField(promptView, "mContentText");
            if (!(value instanceof TextView) || data == null || isFocusDisplayExpired(data)) {
                cancelCurrentMarquee();
                return;
            }
            final TextView textView = (TextView) value;
            AppliedIslandText applied;
            synchronized (appliedIslandTexts) { applied = appliedIslandTexts.get(promptView); }
            boolean rule = applied != null && applied.fromRule;
            HookSettings settings = currentSettings;
            FocusMarqueeProgress old = settings.marqueeUpdateOptimization
                    && (activeMarqueeText == textView || pendingMarqueeText == textView)
                    ? marqueeProgress : null;
            long now = SystemClock.uptimeMillis();
            long postTime = displayGeneration(data);
            // 关闭后沿用 0.67.0 每次重绑从零开始、重新等待启动延迟的方式。
            FocusMarqueeProgress next = !settings.marqueeUpdateOptimization ? null
                    : FocusMarqueeProgress.bind(old, data.key, postTime,
                    textView.getText().toString(), settings.marqueeBounce, settings.marqueeDelayMs,
                    rule, applied != null && fullIslandRulesEnabled(), now);
            if (old != null && next == old) {
                // 同一轮 setData 与 RemoteViews 回调可能连续到达，连首次等待也不能重计。
                if (pendingMarqueeText == textView) return;
                if (activeMarqueeText == textView && textView.isAttachedToWindow()
                        && (fallbackMarqueeAnimator == null || fallbackMarqueeAnimator.isStarted())) {
                    if (!textView.isLayoutRequested()) refreshMarqueeViewport(textView);
                    return;
                }
            }
            saveMarqueePosition();
            clearPendingMarqueeLocked();
            final long generation = ++marqueeGeneration;
            clearActiveMarqueeOwnerLocked();
            marqueeProgress = next;
            textView.scrollTo(next == null ? 0 : Math.round(next.position(Integer.MAX_VALUE)), 0);
            if (BuildConfig.DEBUG && next != null) {
                String reason = old == null ? "target" : !old.matches(data.key, postTime)
                        ? "generation" : "text-or-settings";
                if (firstDiagnosis("marquee|" + data.key + "|" + postTime + "|" + reason)) {
                    debug("OS3 marquee bind reason=" + reason + " key=" + data.key);
                }
            }
            pendingMarqueeText = textView;
            pendingMarqueeRunnable = new Runnable() {
                private int attempts;

                @Override public void run() {
                    synchronized (HyperOS3FocusRestoreHook.this) {
                        if (generation != marqueeGeneration || pendingMarqueeText != textView) return;
                    }
                    if (!textView.isAttachedToWindow()) {
                        waitForMarqueeAttach(textView, generation, this);
                        return;
                    }
                    // 等待期间 ROM 可能复用提示视图。过期或换代时只能撤销本次动画。
                    FocusData bound = inspectBean(getField(promptView, "mData"));
                    if (bound == null || isFocusDisplayExpired(bound)
                            || (next != null && next.postTime > 0 && !next.matches(bound.key, displayGeneration(bound)))
                            || getField(promptView, "mContentText") != textView) {
                        cancelCurrentMarquee();
                        return;
                    }
                    attempts++;
                    if (textView.getText() == null || textView.getText().length() == 0) {
                        if (attempts < 3) {
                            textView.postDelayed(this, 100L);
                        } else {
                            finishPendingMarquee(textView, generation);
                        }
                        return;
                    }
                    boolean ready = startNativeMarquee(textView, attempts);
                    // Wait briefly when RemoteViews has supplied text but the
                    // final one-line layout or Marquee instance is not ready yet.
                    if (!ready && attempts < 3) {
                        textView.postDelayed(this, 100L);
                        return;
                    }
                    // Compatibility mode adds one retry for ROMs that reset
                    // marquee state immediately after the first native start.
                    if (currentSettings.compatRetry && attempts < 2) {
                        textView.postDelayed(this, 150L);
                        return;
                    }
                    finishPendingMarquee(textView, generation);
                }
            };
            long delay = next == null ? settings.marqueeDelayMs : next.remainingDelay(now);
            boolean posted = next == null ? textView.postDelayed(pendingMarqueeRunnable, delay)
                    : mainHandler.postDelayed(pendingMarqueeRunnable, delay);
            if (!posted) {
                cancelCurrentMarquee();
                log("OS3 marquee scheduling rejected; showing static text");
                return;
            }
            log("scheduled native focus marquee delayMs=" + delay);
        } catch (Throwable t) {
            cancelCurrentMarquee();
            error("scheduleNativeMarquee", t);
        }
    }

    private synchronized void cancelCurrentMarquee() {
        marqueeProgress = null;
        clearPendingMarqueeLocked();
        marqueeGeneration++;
        clearActiveMarqueeOwnerLocked();
    }

    private synchronized void waitForMarqueeAttach(final TextView textView,
                                                    final long generation,
                                                    final Runnable startRunnable) {
        if (generation != marqueeGeneration || pendingMarqueeText != textView
                || pendingMarqueeAttachListener != null) return;
        pendingMarqueeAttachListener = new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {
                synchronized (HyperOS3FocusRestoreHook.this) {
                    if (generation != marqueeGeneration || pendingMarqueeText != textView) return;
                    clearMarqueeAttachWaitLocked();
                }
                if (!mainHandler.post(startRunnable)) {
                    finishPendingMarquee(textView, generation);
                    log("OS3 marquee attach resume rejected; showing static text");
                }
            }

            @Override public void onViewDetachedFromWindow(View view) {
            }
        };
        pendingMarqueeAttachTimeout = () -> {
            synchronized (HyperOS3FocusRestoreHook.this) {
                if (generation != marqueeGeneration || pendingMarqueeText != textView) return;
                cancelCurrentMarquee();
            }
            log("focus marquee attach wait timed out");
        };
        textView.addOnAttachStateChangeListener(pendingMarqueeAttachListener);
        if (!mainHandler.postDelayed(pendingMarqueeAttachTimeout, MARQUEE_ATTACH_TIMEOUT_MS)) {
            cancelCurrentMarquee();
            log("OS3 marquee attach timeout rejected; showing static text");
            return;
        }
        log("waiting for focus text attach before marquee");
    }

    private synchronized void finishPendingMarquee(TextView textView, long generation) {
        if (generation != marqueeGeneration || pendingMarqueeText != textView) return;
        clearMarqueeAttachWaitLocked();
        pendingMarqueeText = null;
        pendingMarqueeRunnable = null;
        if (activeMarqueeText == null) marqueeProgress = null;
    }

    private void clearPendingMarqueeLocked() {
        if (pendingMarqueeText != null && pendingMarqueeRunnable != null) {
            pendingMarqueeText.removeCallbacks(pendingMarqueeRunnable);
            mainHandler.removeCallbacks(pendingMarqueeRunnable);
        }
        clearMarqueeAttachWaitLocked();
        pendingMarqueeText = null;
        pendingMarqueeRunnable = null;
    }

    private void clearMarqueeAttachWaitLocked() {
        if (pendingMarqueeText != null && pendingMarqueeAttachListener != null) {
            pendingMarqueeText.removeOnAttachStateChangeListener(pendingMarqueeAttachListener);
        }
        if (pendingMarqueeAttachTimeout != null) {
            mainHandler.removeCallbacks(pendingMarqueeAttachTimeout);
        }
        pendingMarqueeAttachListener = null;
        pendingMarqueeAttachTimeout = null;
    }

    private void hookFocusedParentParams() {
        try {
            Class<?> fragment = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.MiuiCollapsedStatusBarFragment",
                    classLoader);
            hookInstaller.exact(fragment, "updateFocusedParentParams", int.class,
                    new FocusHookCallback() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            applyParentWidth(param.thisObject);
                        }
                    });
            log("hooked updateFocusedParentParams for 0.4 width behavior");
        } catch (Throwable t) {
            error("hookFocusedParentParams", t);
        }
    }

    private void applyParentWidth(Object fragment) {
        try {
            reloadSettings(false);
            Object value = FocusReflection.getObjectField(fragment, "mFocusedNotifParent");
            if (!(value instanceof View)) return;
            View parent = (View) value;
            ViewGroup.LayoutParams params = parent.getLayoutParams();
            if (params == null) return;
            if (currentSettings.limitWidth) {
                int configuredWidthDp = focusWidthDp(parent.getResources().getConfiguration());
                int widthPx = Math.round(configuredWidthDp
                        * parent.getResources().getDisplayMetrics().density);
                synchronized (originalParentWidths) {
                    ParentWidthState original = originalParentWidths.get(parent);
                    if (original == null) {
                        originalParentWidths.put(parent,
                                new ParentWidthState(params.width, widthPx));
                    } else {
                        if (params.width != original.lastAppliedWidth) {
                            original.originalWidth = params.width;
                        }
                        original.lastAppliedWidth = widthPx;
                    }
                }
                if (params.width != widthPx) {
                    params.width = widthPx;
                    parent.setLayoutParams(params);
                    log("applied 0.4 manual focus parent width=" + configuredWidthDp
                            + "dp px=" + widthPx);
                }
            } else {
                ParentWidthState original;
                synchronized (originalParentWidths) {
                    original = originalParentWidths.remove(parent);
                }
                if (original != null && params.width != original.originalWidth) {
                    params.width = original.originalWidth;
                    parent.setLayoutParams(params);
                    log("restored system focus parent width=" + original.originalWidth);
                }
            }
        } catch (Throwable t) {
            error("applyParentWidth", t);
        }
    }

    private boolean hasHigherPriorityFocus(Object promptController, String mediaKey) {
        try {
            // 用户主动切到媒体时，上一帧普通焦点尚未换绑，不能再按上一帧把媒体压回去。
            if (currentSettings.focusSwipeEnabled && os3SwipeSelection.manual()
                    && TextUtils.equals(mediaKey, os3SwipeSelection.selected())) return false;
            FocusData current = inspectBean(getField(promptController, "mCurrentNotifBean"));
            if (current == null || TextUtils.equals(mediaKey, current.key)) return false;
            if (current.isFocus && current.mediaContent == null) {
                log("media Focus yielded to currently displayed ordinary Focus key=" + current.key);
                return true;
            }
        } catch (Throwable throwable) {
            error("hasHigherPriorityFocus", throwable);
        }
        return false;
    }
    private void hookPromptShouldShow() {
        try {
            Class<?> controller = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptController",
                    classLoader);
            Class<?> bean = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptController$FocusedNotifBean",
                    classLoader);

            hookInstaller.exact(controller, "shouldShow", bean, boolean.class,
                    new FocusHookCallback() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            os3PromptControllerRef = new WeakReference<>(param.thisObject);
                            if (currentSettings.islandCompat) patchBean(param.args[0], "before shouldShow");
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.hasThrowable()) return;
                            Object value = param.args[0];
                            FocusData data = inspectBean(value);
                            if (currentSettings.focusSwipeEnabled && os3SwipeSelection.manual()
                                    && (data == null || !os3SwipeSelection.allows(data.key))) {
                                param.setResult(false);
                                return;
                            }
                            boolean result = Boolean.TRUE.equals(param.getResult());
                            log("shouldShow=" + result + (data == null ? " bean=null" : " " + data.summary()));
                            if (data == null) return;
                            boolean deviceCandidate = isConstructedDeviceFocusNotification(data);
                            if (BuildConfig.DEBUG && data.notification != null
                                    && isConstructedDevice(data.notification)
                                    && firstDiagnosis("os3-device-gate|" + data.key + "|" + result)) {
                                debug("device stage=os3-prompt native=" + result + " key=" + data.key
                                        + " moduleCandidate=" + deviceCandidate + " sbn=" + (data.sbn != null)
                                        + " globalHeadsUp=" + Boolean.TRUE.equals(param.args[1])
                                        + " beanHeadsUp=" + getField(value, "headsUp")
                                        + " topActivity=" + getField(param.thisObject, "mTopActivityPackageName"));
                            }
                            if (isFocusDisplayExpired(data)) {
                                if (deviceCandidate) debugOS3DevicePromptBlock(data.key, "expired");
                                param.setResult(false);
                                return;
                            }

                            boolean mediaCandidate = currentSettings.mediaFocusEnabled
                                    && data.mediaContent != null
                                    && activeMediaNotificationKeys.contains(data.key);
                            boolean moduleOverride = mediaCandidate || deviceCandidate
                                    || (currentSettings.islandCompat
                                    && currentSettings.islandForcePackages.contains(data.packageName));
                            if (moduleOverride && !entryAllowed(entryForKey(data.key))) {
                                if (deviceCandidate) debugOS3DevicePromptBlock(data.key, "entry-policy");
                                param.setResult(false);
                                return;
                            }
                            // ROM shouldShow的第二参数就是heads-up总状态；保留原生中断动画让位。
                            if (moduleOverride && !result) {
                                Object animator = getField(param.thisObject, "mInterruptAnimatorController");
                                boolean headsUp = Boolean.TRUE.equals(param.args[1])
                                        || Boolean.TRUE.equals(getField(value, "headsUp"));
                                boolean interrupted = !headsUp && animator != null
                                        && Boolean.TRUE.equals(FocusReflection.callMethod(animator, "isInterruptState"));
                                if (headsUp || animator == null || interrupted) {
                                    if (deviceCandidate) {
                                        debugOS3DevicePromptBlock(data.key, headsUp ? "heads-up"
                                                : interrupted ? "interrupt-animation" : "animator-missing");
                                        if (animator != null) retryOS3DevicePrompt(param.thisObject, data);
                                    }
                                    param.setResult(false);
                                    return;
                                }
                            }
                            boolean mediaExpired = mediaCandidate && isFocusDisplayExpired(data);
                            boolean higherPriority = mediaCandidate
                                    && hasHigherPriorityFocus(param.thisObject, data.key);
                            if (mediaCandidate) {
                                if (mediaExpired || higherPriority) {
                                    log("media shouldShow blocked key=" + data.key
                                            + " expired=" + mediaExpired
                                            + " higherPriority=" + higherPriority);
                                    param.setResult(false);
                                    return;
                                } else {
                                    param.setResult(true);
                                    log("media shouldShow allowed key=" + data.key
                                            + " original=" + result);
                                    return;
                                }
                            }
                            if (result) return;

                            // 模块自己构造的设备焦点沿用已有显式放行与视图交付路径。
                            // shouldShow 还检查顶层应用/锁屏/heads-up 等条件；RemoteViews/ticker
                            // 门槛实际属于 FocusUtils.showOnStatusBar，并非这个方法。
                            if (deviceCandidate) {
                                param.setResult(true);
                                // ROM 的 update() 先按自己当时的 mShouldShow（false）算出"提示无需
                                // 变化"，于是走早退分支，压根不会把这次得到的 bean 交给提示视图；
                                // 同一轮还有一次 setData(null) 把文字视图清空。两者叠加就是 0.25.6
                                // 真机上"竖屏只剩分隔竖线"：文字从未落到视图上，t0/t1 两次 dump 都为空。
                                // 因此放行的同时把这次询问携带的 bean 直接给提示视图。
                                // 注意必须传 param.args[0]（bean 实例）：外层作用域的 bean 是
                                // findClass 拿到的 Class 对象，传它会得到
                                // IllegalArgumentException: … argument 1 has type FocusedNotifBean,
                                // got java.lang.Class<FocusedNotifBean>。
                                applyConstructedDevicePrompt(value, data);
                                log("device focus shouldShow forced=true key=" + data.key);
                                return;
                            }

                            // 保留用户白名单的一次性显式放行。自动补齐的时钟计时器只修复
                            // showOnStatusBar 资格，继续服从此处 ROM 的顶层应用/锁屏等判断。
                            boolean whitelisted = currentSettings.islandCompat
                                    && currentSettings.islandForcePackages.contains(data.packageName);
                            // Bound to the notification generation, not just the key: re-posting the
                            // same id keeps the key but is a new post time, and that must be shown
                            // again instead of being suppressed by the earlier override.

                            if (whitelisted && hasConvertibleIslandContent(data)
                                    && ((currentSettings.focusSwipeEnabled && os3SwipeSelection.manual())
                                    || markForcedShouldShow(data.key, data.sbn))) {
                                param.setResult(true);
                                log("shouldShow forced=true key=" + data.key
                                        + " package=" + data.packageName);
                            } else if (firstDiagnosis("shouldShowNotForced|" + data.key)) {
                                debug("shouldShow not forced key=" + data.key
                                        + " package=" + data.packageName
                                        + " whitelisted=" + whitelisted
                                        + " islandParam=" + data.hasIslandParam);
                            }
                        }
                    });
        } catch (Throwable t) {
            error("hookPromptShouldShow", t);
        }
    }

    private void debugOS3DevicePromptBlock(String key, String reason) {
        if (BuildConfig.DEBUG && firstDiagnosis("os3-device-block|" + key + "|" + reason)) {
            debug("device stage=os3-prompt result=blocked reason=" + reason + " key=" + key);
        }
    }

    private void retryOS3DevicePrompt(Object controller, FocusData data) {
        Handler handler = mainHandler;
        if (handler == null || Looper.myLooper() != handler.getLooper()
                || data.sbn == null || TextUtils.isEmpty(data.key)) return;
        long sequence = data.notification.extras.getLong(DeviceNotificationFocusPoster.EXTRA_POST_SEQUENCE, -1L);
        if (sequence <= 0 || sequence == os3DevicePromptRetrySequence) return;
        int id = data.sbn.getId();
        String key = data.key;
        WeakReference<Object> owner = new WeakReference<>(controller);
        os3DevicePromptRetrySequence = sequence;
        Runnable retry = new Runnable() {
            private int attempts;

            @Override public void run() {
                Object current = owner.get();
                if (current == null || current != os3PromptControllerRef.get()) {
                    debugOS3DevicePromptBlock(key, "retry-controller-changed");
                    return;
                }
                if (!isPendingDeviceFocus(id, sequence)) {
                    debugOS3DevicePromptBlock(key, "retry-superseded");
                    return;
                }
                if (Boolean.TRUE.equals(getField(current, "mShouldShow"))) return;
                Object bean = getField(current, "mCurrentNotifBean");
                FocusData candidate = inspectBean(bean);
                if (!isConstructedDeviceFocusNotification(candidate) || !key.equals(candidate.key)
                        || candidate.notification.extras.getLong(
                        DeviceNotificationFocusPoster.EXTRA_POST_SEQUENCE, -1L) != sequence) {
                    debugOS3DevicePromptBlock(key, "retry-candidate-changed");
                    return;
                }
                if (isFocusDisplayExpired(candidate) || !entryAllowed(entryForKey(key))) {
                    debugOS3DevicePromptBlock(key, "retry-expired-or-entry-policy");
                    return;
                }
                try {
                    // 原生重算会再次执行 shouldShow，并在中断结束后交接仍存活的设备提示。
                    FocusReflection.callMethod(current, "updateVisibilityCore");
                } catch (Throwable error) {
                    error("OS3 device prompt visibility retry", error);
                    return;
                }
                if (!Boolean.TRUE.equals(getField(current, "mShouldShow"))) {
                    if (++attempts < 4) handler.postDelayed(this, 300L);
                    else debug("device stage=os3-prompt result=retry-exhausted key=" + key);
                } else {
                    debug("device stage=os3-prompt result=rechecked key=" + key);
                }
            }
        };
        handler.postDelayed(retry, 300L);
        debug("device stage=os3-prompt result=retry-scheduled key=" + key + " sequence=" + sequence);
    }

    private synchronized boolean isPendingDeviceFocus(int id, long sequence) {
        return id == pendingDeviceFocusId && sequence == deviceFocusPostGeneration;
    }

    /**
     * OS3 隐藏时间。ROM 在焦点显示状态变化时经
     * FocusedNotifPromptController.setIsFocusedNotifPromptShowing 回调
     * MiuiCollapsedStatusBarFragment.onFocusedNotifVisibilityChanged(Z)，随后按
     * StatusBarVisibilityModel.showClock 决定时钟可见性。ROM 的 hideClock 同时处理
     * mClockView（时钟正文）、mClockSeat（时钟座位/占位）和 mFocusedNotLine（焦点分隔线）；
     * 只隐藏 mClockView 会留下占位与分隔线，因此这里按类型把三者一起隐藏。
     *
     * <p>锁屏/解锁会重新 showClock，但不一定再次触发焦点可见性回调；只要焦点仍在显示且命中
     * 隐藏时间，就在 showClock 之后再次隐藏，避免解锁后时钟重新出现。
     */
    private void hookOS3FocusVisibility() {
        try {
            Class<?> controller = FocusReflection.findClass(classLoader,
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptController");
            // 来源：OS3 16.03.251211.r updateVisibilityCore提交显示后调用此setter；资格判断不记时。
            for (String method : new String[]{"setIsFocusedNotifPromptShowing", "updateVisibilityCore"}) {
                hookInstaller.allMethods(controller, method, new FocusHookCallback() {
                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (!param.hasThrowable()) {
                            os3PromptControllerRef = new WeakReference<>(param.thisObject);
                            scheduleOS3DisplayCommit();
                        }
                    }
                });
            }
            Class<?> fragment = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.MiuiCollapsedStatusBarFragment",
                    classLoader);
            hookInstaller.exact(fragment, "onFocusedNotifVisibilityChanged",
                    boolean.class, new FocusHookCallback() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!param.hasThrowable()) updateOS3ClockVisibility(param.thisObject);
                        }
                    });
            hookOS3ClockShowGuard(fragment);
        } catch (Throwable t) {
            error("hookOS3FocusVisibility", t);
        }
    }

    private boolean os3CommitQueued;
    private void scheduleOS3DisplayCommit() {
        if (mainHandler == null || os3CommitQueued) return;
        os3CommitQueued = true;
        mainHandler.post(() -> {
            os3CommitQueued = false;
            Object controller = os3PromptControllerRef.get();
            if (controller == null) return;
            Object showing = getField(controller, "mIsFocusedNotifPromptShowing");
            if (!Boolean.TRUE.equals(showing)) {
                if (currentSettings.marqueeUpdateOptimization && Boolean.FALSE.equals(showing)
                        && marqueeProgress != null) {
                    cancelCurrentMarquee();
                    resumeMarqueeWhenShown = true;
                }
                return;
            }
            Object rawView = getField(controller, "mView");
            FocusData current = inspectBean(getField(controller, "mCurrentNotifBean"));
            if (!(rawView instanceof View) || current == null) return;
            View view = (View) rawView;
            if (!view.isAttachedToWindow() || !view.isShown() || view.getWidth() <= 0 || view.getHeight() <= 0) return;
            markFocusDisplayed(current);
            // ROM 可以只恢复可见性而不调用 setData。仅从当前绑定恢复，不保存旧通知引用。
            if (currentSettings.marqueeUpdateOptimization && resumeMarqueeWhenShown) {
                resumeMarqueeWhenShown = false;
                if (marqueeProgress == null && !clockTimerBindings.containsKey(view)) {
                    FocusData bound = inspectBean(getField(view, "mData"));
                    Object live = bound == null || TextUtils.isEmpty(bound.key) ? null : entryForKey(bound.key);
                    Object sbn = live == null ? null : notificationEntrySbn(live);
                    if (sbn instanceof StatusBarNotification && TextUtils.equals(current.key, bound.key)
                            && displayGeneration(current) == displayGeneration(bound)
                            && ((StatusBarNotification) sbn).getPostTime() == displayGeneration(bound)) {
                        scheduleNativeMarquee(view, bound);
                    }
                }
            }
            if (activeMarqueeText != null && getField(view, "mContentText") == activeMarqueeText) {
                refreshMarqueeViewport(activeMarqueeText);
            }
        });
    }

    /**
     * 锁屏/解锁或状态栏重建时 ROM 会重新 showClock，而焦点仍在显示；此时把时钟/座位/
     * 分隔线再次隐藏。焦点已隐藏时不拦截，让 ROM 正常恢复。
     */
    private void hookOS3ClockShowGuard(Class<?> fragment) {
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
        return Boolean.TRUE.equals(getField(fragment, "mIsFocusedNotifPromptViewShowing"))
                && currentSettings.hideTimeForKind(os3FocusKind());
    }

    private OS3ClockVisibility os3ClockState(Object fragment) {
        OS3ClockVisibility state = os3ClockVisibility.get(fragment);
        if (state == null) {
            state = new OS3ClockVisibility();
            os3ClockVisibility.put(fragment, state);
        }
        return state;
    }

    private void scheduleOS3ClockRefresh() {
        if (mainHandler == null || os3ClockRefreshQueued) return;
        os3ClockRefreshQueued = true;
        mainHandler.post(() -> {
            os3ClockRefreshQueued = false;
            for (Object fragment : new ArrayList<>(os3ClockVisibility.keySet())) {
                View clock = os3TimeView(fragment, 0);
                // 排队期间销毁的视图不复活；新 Fragment 由自己的回调注册。
                if (clock != null && clock.isAttachedToWindow()) updateOS3ClockVisibility(fragment);
            }
        });
    }

    /**
     * 接口来源：作者只读 APK MCP http://192.168.31.21:8787/mcp，小米 SystemUI
     * 16.03.251211.r，MiuiCollapsedStatusBarFragment.updateStatusBarVisibilities/showClock/
     * hideClock 和 MiuiClock.updateClockVisibility。具体实现许可证未确认，仅按接口独立实现。
     * mLastModifiedVisibility.showClock 已包含锁屏、禁用标志与设备布局策略；恢复时不得强制显示。
     */
    private void updateOS3ClockVisibility(final Object fragment) {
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

    /**
     * OS3 “应用缩小到焦点图标”的元素动画拦截。
     *
     * <p>接口来源：作者提供的只读 APK MCP http://192.168.31.21:8787/mcp，
     * 小米 SystemUI 16.03.251211.r；具体实现许可证未确认，仅依据接口事实独立实现。
     * AnimationUtilities 的两个能力方法独立读取字段，必须配齐手机 ROM 的 NONE 语义：
     * supportElementAnimation=false 阻止本地元素入口，hasNoAnimation=true 让
     * FocusedNotifPromptController.notifyNotifBeanChanged 向桌面发送空包名，并让
     * CamouflageImageWindow 的临时图标不绘制；ROM 的启动与收尾流程继续执行。
     *
     * <p>控制器 mView 来自正常焦点 mIcon，不能在 finish 后把可见图标当残留隐藏。
     * 不吞状态机消息，保留 ROM 的状态恢复、临时窗口和图层收尾。
     */
    private void hookElementAnimationIntercept() {
        // 独立安装：某一接口缺失时仍保留另一处拦截，并记录具体失败的方法。
        hookElementAnimationCapability("supportElementAnimation", false);
        hookElementAnimationCapability("hasNoAnimation", true);
        if (VERBOSE_LOG) hookElementAnimationDesktopDiagnosis();
    }

    private void hookElementAnimationCapability(final String methodName, final boolean noneResult) {
        try {
            hookInstaller.exact(
                    "com.android.systemui.statusbar.animation.AnimationUtilities", classLoader,
                    methodName, new FocusHookCallback() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.hasThrowable()) return;
                            HookSettings settings = currentSettings;
                            // 设置尚未加载时按默认值开启拦截，避免首帧动画漏拦。
                            boolean enabled = settings == null || settings.interceptElementAnimation;
                            boolean original = Boolean.TRUE.equals(param.getResult());
                            if (enabled) param.setResult(noneResult);
                            if (VERBOSE_LOG && firstDiagnosis("elementAnim|" + methodName
                                    + "|" + enabled + "|" + original)) {
                                debug("OS3 element animation capability method=" + methodName
                                        + " enabled=" + enabled + " original=" + original
                                        + " result=" + param.getResult());
                            }
                        }
                    });
            debug("OS3 element animation hook installed method=" + methodName);
        } catch (Throwable t) {
            error("hookElementAnimationCapability " + methodName, t);
        }
    }

    /** 只观察桌面出站协议，区分能力已改写与空包名分支实际执行；不修改通知内容。 */
    private void hookElementAnimationDesktopDiagnosis() {
        try {
            hookInstaller.exact(
                    "com.android.systemui.recents.LauncherProxyService", classLoader,
                    "onFocusedNotifUpdate", String.class, Icon.class, Rect.class,
                    new FocusHookCallback() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            HookSettings settings = currentSettings;
                            boolean enabled = settings == null || settings.interceptElementAnimation;
                            boolean packageEmpty = TextUtils.isEmpty((String) param.args[0]);
                            boolean iconPresent = param.args[1] != null;
                            if (firstDiagnosis("elementAnimDesktop|" + enabled
                                    + "|" + packageEmpty + "|" + iconPresent)) {
                                debug("OS3 element animation desktop update enabled=" + enabled
                                        + " packageEmpty=" + packageEmpty + " iconPresent=" + iconPresent
                                        + " rect=" + param.args[2]);
                            }
                        }
                    });
            debug("OS3 element animation desktop diagnosis installed");
        } catch (Throwable t) {
            error("hookElementAnimationDesktopDiagnosis", t);
        }
    }

    private static View os3TimeView(Object fragment, int index) {
        Object value = getField(fragment, OS3_TIME_VIEW_FIELDS[index]);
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
        Object controller = os3PromptControllerRef.get();
        if (controller == null) return FocusKind.NORMAL;
        try {
            Object bean = getField(controller, "mCurrentNotifBean");
            FocusData data = bean == null ? null : inspectBean(bean);
            if (data == null) return FocusKind.NORMAL;
            if (isMediaFocus(data)) return FocusKind.MEDIA;
            if (isConstructedDeviceFocusNotification(data)) return FocusKind.DEVICE;
            return FocusKind.NORMAL;
        } catch (Throwable t) {
            return FocusKind.NORMAL;
        }
    }

    /**
     * 私有接口依据本项目既有 OS3/OS4 SystemUI 观察：NotificationEntry.row、
     * ExpandableNotificationRow.getEntry()/mEntry；精确 ROM 版本、版权所有者与协议未确认。
     * 长按时复核通知身份，打开动作复用本项目横幅正文入口。
     */
    private Runnable captureLongPressRowClick(Object directEntry, String key, String mode) {
        if (TextUtils.isEmpty(key)) return null;
        WeakReference<Object> reference = notificationEntries.get(key);
        Object entry = directEntry != null ? directEntry : reference == null ? null : reference.get();
        Object value = notificationEntrySbn(entry);
        if (!(value instanceof StatusBarNotification) || !key.equals(((StatusBarNotification) value).getKey())) {
            debug(mode + " long press unavailable key=" + key + " reason=entry");
            return null;
        }
        StatusBarNotification expected = (StatusBarNotification) value;
        return () -> {
            try {
                WeakReference<Object> liveReference = notificationEntries.get(key);
                Object live = liveReference == null ? null : liveReference.get();
                Object latest = notificationEntrySbn(live);
                // 按下时保存代次，超时后重新查找；同 key 撤销重发或换绑不能打开新通知。
                if (!currentSettings.longPressNotificationRowClick || live != entry
                        || !entryAllowed(live)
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

    private FocusLongPressGesture promptLongPressGesture(Object prompt) {
        // WeakIdentityMap 的值不能强引用其 View 键，因此这里只保存手势对象的弱引用。
        Object value = FocusReflection.getAdditionalInstanceField(prompt, "focusRestoreLongPress");
        Object gesture = value instanceof WeakReference ? ((WeakReference<?>) value).get() : null;
        return gesture instanceof FocusLongPressGesture ? (FocusLongPressGesture) gesture : null;
    }

    private void hookFocusLongPress() {
        try {
            Class<?> promptClass = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptView", classLoader);
            // getMethod 可定位继承的 dispatchTouchEvent；只处理目标提示视图，避免干预其他通知视图。
            hookInstaller.exact(promptClass, "onConfigurationChanged",
                    android.content.res.Configuration.class, new FocusHookCallback() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            // 旋转不一定触发 setData，横竖屏触控宽度须随配置更新。
                            if (!param.hasThrowable()) {
                                applyOS3IconSize(param.thisObject);
                                applyOS3DividerAppearance(param.thisObject);
                                applyTextWidth(param.thisObject);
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
                        if (!currentSettings.longPressNotificationRowClick) return;
                        gesture = new FocusLongPressGesture(prompt, () -> {
                            FocusData pressed = inspectBean(getField(prompt, "mData"));
                            if (pressed == null) return null;
                            String pressedKey = pressed.key;
                            Runnable click = captureLongPressRowClick(null, pressedKey, "OS3");
                            if (click == null) return null;
                            return () -> {
                                FocusData current = inspectBean(getField(prompt, "mData"));
                                if (current != null && TextUtils.equals(pressedKey, current.key)) click.run();
                                else debug("OS3 long press rejected key=" + pressedKey + " reason=focus-changed");
                            };
                        }, HyperOS3FocusRestoreHook::error);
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
                                currentSettings.longPressNotificationRowClick,
                                Math.round(currentSettings.longPressSeconds * 1000f))) param.setResult(true);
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
    private void hookDisableConvertedFocusClick() {
        try {
            Class<?> promptView = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptView", classLoader);
            if (promptView == null) {
                log("focus click handling skipped: FocusedNotifPromptView missing");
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
                                log("OS3 short press suppressed within long press gesture source=click-entry");
                                return;
                            }
                            Object bean = getField(param.thisObject, "mData");
                            FocusData data = inspectBean(bean);
                            if (isMediaFocus(data)) {
                                // 媒体焦点始终可点击：直接展开流转界面，否则展开媒体横幅。
                                // 这里不再要求横幅总开关，否则媒体横幅选项会被静默失效。
                                param.setResult(null);
                                if (currentSettings.mediaFocusCastDirect) {
                                    openMediaCast(data.key, param.thisObject instanceof View ? (View) param.thisObject : null);
                                } else if (param.thisObject instanceof View) {
                                    showIndependentFocusBanner((View) param.thisObject,
                                            data, data.key, "OS3");
                                }
                                return;
                            }
                            if (currentSettings.independentFocusBanner) {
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
                                    log("OS3 independent banner rejected reason=focusData");
                                }
                                return;
                            }
                            if (currentSettings.allowFocusClick) {
                                boolean clickedRow = currentSettings.notificationRowClickFallback
                                        && data != null
                                        && performNotificationRowClick(null, data.key, "OS3");
                                if (clickedRow) {
                                    param.setResult(null);
                                } else {
                                    // 0.37.12：允许焦点点击但没走通知行兜底时，模块按设计把点击交回
                                    // ROM，原来不留任何日志，无法区分"没接管"和"这个钩子没执行"。
                                    log("OS3 focus click deferred to rom key="
                                            + (data == null ? null : data.key)
                                            + " reason=" + (currentSettings.notificationRowClickFallback
                                                    ? "row-click-failed" : "no-row-click-fallback"));
                                }
                                return;
                            }
                            boolean converted = convertedBeans.containsKey(bean)
                                    || isConvertedNotificationKey(data == null ? null : data.key);
                            boolean focus = data != null && (data.isFocus || data.hasExplicitFocusData);
                            if (focus || converted) {
                                param.setResult(null);
                                log("ignored focus click key=" + (data == null ? null : data.key)
                                        + " converted=" + converted);
                            }
                        }
                    });
            log("disabled converted focus click");
        } catch (Throwable t) {
            error("hookDisableConvertedFocusClick", t);
        }
    }

    /**
     * Records that this notification generation has had its prompt forced visible, returning false on
     * a repeat call. The set is bounded because notification keys are unbounded in principle and this
     * hook runs for every prompt evaluation.
     */
    /**
     * 是否是模块自己构造的设备通知焦点通知。
     *
     * <p>靠模块写进 extras 的标记识别（{@link DeviceNotificationFocusPoster#EXTRA_MODULE_MARKER}），
     * 不会与系统或第三方通知冲突。
     */
    private static boolean isConstructedDeviceFocusNotification(FocusData data) {
        if (data == null || data.sbn == null) return false;
        Notification notification = data.sbn.getNotification();
        Bundle extras = notification == null ? null : notification.extras;
        return extras != null
                && extras.getBoolean(DeviceNotificationFocusPoster.EXTRA_MODULE_MARKER, false);
    }

    /**
     * 把设备通知焦点通知的提示内容写进提示视图，绕开 ROM 那次不会生效的交接。
     *
     * <p>0.25.6 真机（`log/focus-restore.0.25.6.log`）里，静音 / 勿扰关闭 / 充电事件的提示文字视图
     * 在 t0、t1 两次现场 dump 中都是空的，而勿扰开启那次有文字，区别就在提示视图有没有拿到 bean：
     * ROM 的 {@code FocusedNotifPromptController.update(int)} 先按它自己当时的 {@code mShouldShow}
     * 算出"提示不用变化"并走早退分支，于是这次询问携带的 bean 永远不会经由
     * {@code notifyNotifBeanChanged} 落到视图上；同一轮里的 {@code setData(null)} 又把
     * {@code FocusedTextView} 清空，界面上只剩模块按自身状态画的分隔竖线。模块的放行发生在这次
     * 计算之后，补不回那次交接，所以在这里自己写一次。
     *
     * <p>写入分两层，缺一不可：
     * <ol>
     *   <li>把 bean 交给视图（{@code setData}）：视图自己记录的 {@code mData} 随之正确，之后的
     *       布局／点击路径读到的都是这条设备通知；</li>
     *   <li>直接把文字写进 {@code mContentText}：{@code setData} 内部是否真的把文字落到视图上，
     *       取决于它自己的 {@code shouldUpdate} 与动画时间窗（`mLastAnimationTime` 的 5036ms 判定）；
     *       0.25.7 首版只做第 1 层时，真机上写入落在提示动画之后，文字要到 0.3s 之后才出现，
     *       那一瞬间仍然只看得见分隔竖线。直接写一次就没有这个窗口。</li>
     * </ol>
     *
     * <p>只处理模块构造的、自身不带 RemoteViews 的提示文字；ROM 的原生 RemoteViews 渲染优先，
     * 不参与这条通路。
     */
    private void applyConstructedDevicePrompt(Object beanInstance, FocusData data) {
        if (beanInstance == null) return;
        // 文字取自已解析好的 FocusData，而不是在这里重读 bean 字段：0.26.1 真机证明，
        // 这里一旦传错对象（当时把给 findAndHookMethod 用的 Class 当 bean 传了进来），
        // 重读字段会静默拿到 null，而 FocusData 是 shouldShow 那一步已经解析好的结果。
        String text = data == null ? null : data.content;
        Object contentRv = getField(beanInstance, "contentRemoteViews");
        if (!DeviceFocusPromptPolicy.shouldApplyToPromptView(
                contentRv != null, !TextUtils.isEmpty(text), currentSettings.islandCompat)) {
            return;
        }
        Method setData = findPromptSetDataMethod();
        if (setData == null) {
            error("applyConstructedDevicePrompt setData=missing", null);
            return;
        }
        for (View promptView : promptViewsSnapshot()) {
            try {
                // 直接反射调用，不用 FocusReflection.callMethod：后者会把 boolean 装箱成 Boolean，
                // 于是去找 setData(FocusedNotifBean, Boolean) 而永远找不到真正的方法
                //（0.26.0 真机：NoSuchMethodError ...#setData[class java.lang.Class, class java.lang.Boolean]）。
                setData.invoke(promptView, beanInstance, false);
                writePromptText(promptView, text);
                showPromptContentIfHidden(promptView);
            } catch (Throwable t) {
                error("applyConstructedDevicePrompt setData", t);
            }
        }
    }

    /**
     * 保证提示文字与内容容器都可见。只改这两处，提示整体的显示／动画仍由 ROM 决定，避免和它的
     * 动画状态机打架；容器沿用 ROM 自己的 {@code showImmediately}。
     */
    private void writePromptText(View promptView, String text) {
        Object content = getField(promptView, "mContentText");
        if (!(content instanceof TextView)) return;
        TextView textView = (TextView) content;
        CharSequence display = currentSettings.islandRichText
                ? FocusRichText.apply(text) : text;
        if (!FocusRichText.displays(textView.getText(), display)) textView.setText(display);
        if (textView.getVisibility() != View.VISIBLE) textView.setVisibility(View.VISIBLE);
    }

    /**
     * 提示视图的 {@code setData(FocusedNotifBean, boolean)}。
     *
     * <p>按名字 + 形参个数在类层次里查找，不用 {@code FocusReflection.callMethod}：后者拿装箱后的
     * {@code Boolean} 去匹配形参类型，找不到 {@code boolean} 版本，会抛
     * {@code NoSuchMethodError: …#setData[class java.lang.Class, class java.lang.Boolean]}
     * （0.26.0 真机日志）。按个数取到的唯一匹配就是它，再反射调用即可正常传基本类型。
     */
    private Method findPromptSetDataMethod() {
        try {
            Class<?> owner = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptView", classLoader);
            for (Class<?> type = owner; type != null && type != Object.class;
                 type = type.getSuperclass()) {
                for (Method method : type.getDeclaredMethods()) {
                    if ("setData".equals(method.getName())
                            && method.getParameterTypes().length == 2) {
                        method.setAccessible(true);
                        return method;
                    }
                }
            }
        } catch (Throwable t) {
            error("findPromptSetDataMethod", t);
        }
        return null;
    }

    /** 提示视图实例的快照；注册表由 {@code setData} 的 after-hook 维护，读取时先复制避免并发修改。 */
    private List<View> promptViewsSnapshot() {
        synchronized (os3PromptViews) {
            return new ArrayList<>(os3PromptViews);
        }
    }

    /**
     * 兜住 ROM 早退时连可见性也没动的情况：提示整体可见、但内容容器仍停在 hideImmediately 留下的
     * 不可见状态时，用 ROM 自己的显示方法补一次，避免"文字有了却仍然看不见"。
     */
    private void showPromptContentIfHidden(View promptView) {
        Object content = getField(promptView, "mContent");
        if (!(content instanceof View)) return;
        View contentView = (View) content;
        if (contentView.getVisibility() == View.VISIBLE) return;
        Class<?> controller = FocusReflection.findClass(
                "com.android.systemui.statusbar.phone.FocusedNotifPromptController", classLoader);
        if (controller == null) return;
        try {
            FocusReflection.callStaticMethod(controller, "showImmediately", contentView);
        } catch (Throwable t) {
            error("applyConstructedDevicePrompt showImmediately", t);
        }
    }

    private boolean markForcedShouldShow(String key, StatusBarNotification sbn) {
        if (TextUtils.isEmpty(key)) return false;
        String generation = key + "@" + (sbn == null ? 0L : sbn.getPostTime());
        synchronized (forcedShouldShowKeys) {
            if (!forcedShouldShowKeys.add(generation)) return false;
            Iterator<String> oldest = forcedShouldShowKeys.iterator();
            while (forcedShouldShowKeys.size() > MAX_FORCED_SHOULD_SHOW_KEYS && oldest.hasNext()) {
                oldest.next();
                oldest.remove();
            }
            return true;
        }
    }

    private synchronized void rememberConvertedNotificationKey(String key) {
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

    private synchronized boolean isConvertedNotificationKey(String key) {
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

    private void hookRemoteViewsErrors() {
        try {
            Class<?> view = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptView",
                    classLoader);
            hookInstaller.allMethods(view, "updateRemoteViews", new FocusHookCallback() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    restoreRemoteViewsPrompt(param.thisObject);
                    Object bean = getField(param.thisObject, "mData");
                    FocusData data = inspectBean(bean);
                    log("updateRemoteViews begin " + (data == null ? "bean=null" : data.summary()));
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable()) {
                        stopClockTimer(param.thisObject);
                        Throwable failure = param.getThrowable();
                        error("updateRemoteViews throwable", failure);
                        Object bean = getField(param.thisObject, "mData");
                        FocusData data = inspectBean(bean);
                        // The module's own parse is the better fallback: the notification's content
                        // text is frequently empty on a focus notification whose wording lives in the
                        // RemoteViews that just failed, and the app's own layout has already been
                        // hidden by this point, so an empty fallback leaves an empty pill.
                        String fallback = parsedIslandText(data);
                        if (TextUtils.isEmpty(fallback) && data != null) fallback = data.content;
                        if (TextUtils.isEmpty(fallback) && data != null) fallback = data.ticker;
                        CharSequence display = currentSettings.islandRichText
                                ? FocusRichText.apply(fallback) : fallback;
                        RemoteViewsFailurePolicy.Action action = RemoteViewsFailurePolicy.decide(
                                failure, !TextUtils.isEmpty(fallback));
                        if (action == RemoteViewsFailurePolicy.Action.RETHROW) return;
                        param.setResult(null);
                        Object content = getField(param.thisObject, "mContentText");
                        RemoteViewsFailurePolicy.Action appliedAction = action;
                        if (action == RemoteViewsFailurePolicy.Action.TEXT_FALLBACK
                                && content instanceof TextView) {
                            TextView textView = (TextView) content;
                            restoreRemoteViewsPrompt(param.thisObject);
                            hideKnownRemoteViewsContainers(param.thisObject, textView,
                                    data == null ? null : data.key);
                            if (!FocusRichText.displays(textView.getText(), display)) {
                                textView.setText(display);
                            }
                            textView.setVisibility(View.VISIBLE);
                            scheduleNativeMarquee(param.thisObject, data);
                        } else {
                            appliedAction = RemoteViewsFailurePolicy.Action.DROP_CURRENT;
                            if (content instanceof TextView) ((TextView) content).setText(null);
                            hideRemoteViewsPrompt(param.thisObject);
                            cancelCurrentMarquee();
                        }
                        log("updateRemoteViews recovered action=" + appliedAction
                                + " key=" + (data == null ? null : data.key));
                    } else {
                        restoreRemoteViewsPrompt(param.thisObject);
                        FocusData data = inspectBean(getField(param.thisObject, "mData"));
                        // The pill hosts the notification's own RemoteViews next to a text view. For a
                        // converted island notification those RemoteViews show the application's own
                        // wording and cover the text this module produced, so the parsed content was
                        // never visible on the status bar. Prefer our text when we have it.
                        if (!preferConvertedIslandText(param.thisObject, data)) {
                            scheduleNativeMarquee(param.thisObject, data);
                        }
                        logPillTextState(param.thisObject, data);
                        log("updateRemoteViews end");
                    }
                }
            });
        } catch (Throwable t) {
            error("hookRemoteViewsErrors", t);
        }
    }

    /**
     * Shows the text this module parsed out of the island payload instead of the notification's own
     * RemoteViews. Only the known RemoteViews container fields are hidden, so unrelated parts of the
     * pill keep the ROM's behaviour, and when no converted text exists this does nothing at all —
     * the ROM then renders its RemoteViews exactly as before.
     */
    private boolean preferMediaText(Object promptObject, FocusData data) {
        if (!(promptObject instanceof View) || data == null || data.mediaContent == null
                || !currentSettings.mediaFocusEnabled) return false;
        Object content = getField(promptObject, "mContentText");
        if (!(content instanceof TextView)) return false;
        TextView text = (TextView) content;
        String value = data.mediaContent.assembleText(currentSettings.mediaBriefDisplay,
                currentSettings.mediaBriefFields, systemUiContext);
        CharSequence display = currentSettings.islandRichText
                ? FocusRichText.apply(value) : value;
        if (!FocusRichText.displays(text.getText(), display)) text.setText(display);
        text.setVisibility(View.VISIBLE);
        if (firstDiagnosis("mediaText|" + data.key)) {
            debug("media text rendered key=" + data.key + " playing="
                    + data.mediaContent.playing);
        }
        return true;
    }

    private void releasePromptDescription(View prompt) {
        CharSequence written = writtenPromptDescriptions.remove(prompt);
        CharSequence original = originalPromptDescriptions.remove(prompt);
        if (written != null && TextUtils.equals(prompt.getContentDescription(), written)) {
            prompt.setContentDescription(original);
        }
    }

    private void bindPromptDescription(View prompt, CharSequence display) {
        CharSequence current = prompt.getContentDescription();
        // ROM 可能在两次重绘间更新描述；只恢复本模块最后一次写入前的值。
        if (!writtenPromptDescriptions.containsKey(prompt)
                || !TextUtils.equals(current, writtenPromptDescriptions.get(prompt))) {
            originalPromptDescriptions.put(prompt, current);
        }
        if (!TextUtils.equals(current, display)) prompt.setContentDescription(display);
        writtenPromptDescriptions.put(prompt, display);
    }

    private boolean preferConvertedIslandText(Object promptObject, FocusData data) {
        if (!(promptObject instanceof View)) return false;
        if (data == null || !shouldConvert(data)) {
            releasePromptDescription((View) promptObject);
            stopClockTimer(promptObject);
            synchronized (appliedIslandTexts) { appliedIslandTexts.remove(promptObject); }
            return false;
        }
        Object content = getField(promptObject, "mContentText");
        if (!(content instanceof TextView)) { stopClockTimer(promptObject); return false; }
        TextView textView = (TextView) content;

        IslandText ruleText = cachedIslandRuleText(data);
        IslandClockTimer timer = clockTimer(data);
        if (timer != null && mainHandler != null && data.sbn != null && ruleText == null) {
            releasePromptDescription((View) promptObject);
            hideKnownRemoteViewsContainers(promptObject, textView, data.key);
            textView.setVisibility(View.VISIBLE);
            OS3ClockTimerBinding binding = clockTimerBindings.get(promptObject);
            if (binding == null || !binding.matches(data, textView)) {
                stopClockTimer(promptObject);
                cancelCurrentMarquee();
                binding = new OS3ClockTimerBinding((View) promptObject, textView, data, timer);
                clockTimerBindings.put(promptObject, binding);
                binding.start();
                log("OS3 clock timer bound key=" + data.key + " type=" + timer.type
                        + " postTime=" + data.sbn.getPostTime() + " owner=status-bar-text");
            } else binding.ticker.render();
            return true;
        }
        stopClockTimer(promptObject);

        AppliedIslandText applied;
        synchronized (appliedIslandTexts) {
            applied = appliedIslandTexts.get(promptObject);
        }
        String text;
        String source = null;
        boolean reused = applied != null && applied.canReuse(data.content, ruleText == null ? null : ruleText.text);
        if (reused) {
            text = applied.raw;
        } else {
            // setData 的 mData 是浅拷贝。这里只消费结果，不能用视图副本替换已登记的写入者。
            IslandText parsed = ruleText != null ? ruleText : extractIslandContent(data);
            if (parsed == null || TextUtils.isEmpty(parsed.text)) return false;
            text = parsed.text;
            source = parsed.source;
        }

        boolean rich = currentSettings.islandRichText;
        boolean styleChanged = applied != null && applied.rich != rich;
        CharSequence display = reused && !styleChanged ? applied.rendered
                : rich ? FocusRichText.apply(text) : text;

        // updateRemoteViews runs for every layout pass and its before-hook restores the
        // notification's own RemoteViews each time, so the containers must be hidden again here. The
        // text and marquee only need attention when the converted text or its styling changed,
        // otherwise a marquee-driven layout pass would rewrite the view tree and log on every frame.
        hideKnownRemoteViewsContainers(promptObject, textView, data.key);
        boolean wrote = false;
        if (!FocusRichText.displays(textView.getText(), display)) {
            textView.setText(display);
            wrote = true;
        }
        textView.setVisibility(View.VISIBLE);
        bindPromptDescription((View) promptObject, display);
        boolean changed = !reused;
        if (changed || styleChanged || wrote) {
            synchronized (appliedIslandTexts) {
                appliedIslandTexts.put(promptObject,
                        new AppliedIslandText(text, display, rich, ruleText != null));
            }
            scheduleNativeMarquee(promptObject, data);
        }
        if (changed) {
            log("updateRemoteViews prefers converted island text key=" + data.key
                    + " source=" + source + " text=" + preview(text));
        }
        return true;
    }

    /** 彩色字体开关变化后立即重写已显示的提示文字，不必等下一次通知更新。 */
    private void refreshConvertedPromptTexts() {
        for (View prompt : promptViewsSnapshot()) {
            FocusData data = inspectBean(getField(prompt, "mData"));
            if (data != null) preferConvertedIslandText(prompt, data);
        }
    }

    private IslandClockTimer clockTimer(FocusData data) {
        return data == null ? null : IslandClockTimer.parse(data.packageName, data.islandParam);
    }

    private boolean needsClockTimerFallback(FocusData data) {
        // 接口事实：作者提供的 SystemUI 16.03.251211.r，FocusUtils.showOnStatusBar，
        // 经 http://192.168.31.21:8787/mcp 核实要求 Focus 标记及 ticker/rvBar。
        // 版权所有者及私有接口许可未确认；此处仅独立补齐无状态栏内容的时钟资格。
        return installedHookMode != FocusRestoreSettings.HOOK_MODE_OS4 && data != null
                && FocusPriorityPolicy.needsClockTimerFallback(clockTimer(data) != null,
                        data.hasBarRv, !TextUtils.isEmpty(data.ticker));
    }

    private void stopClockTimer(Object prompt) {
        OS3ClockTimerBinding binding = clockTimerBindings.remove(prompt);
        if (binding != null) binding.close();
    }

    /** 独立维护状态栏 TextView；展开横幅仍使用 NativeFocusTimerSession。 */
    private final class OS3ClockTimerBinding implements View.OnAttachStateChangeListener,
            ViewTreeObserver.OnPreDrawListener, FocusTimerTicker.Target {
        final WeakReference<View> promptRef;
        final WeakReference<TextView> textRef;
        final WeakReference<Object> beanRef;
        final String key;
        final long postTime;
        final String payload;
        final FocusTimerTicker ticker;
        ViewTreeObserver observer;
        boolean closed;

        OS3ClockTimerBinding(View prompt, TextView text, FocusData data, IslandClockTimer timer) {
            promptRef = new WeakReference<>(prompt);
            textRef = new WeakReference<>(text);
            beanRef = new WeakReference<>(getField(prompt, "mData"));
            key = data.key;
            postTime = data.sbn.getPostTime();
            payload = data.islandParam;
            ticker = new FocusTimerTicker(timer, new FocusTimerTicker.Scheduler() {
                @Override public long wallNow() { return System.currentTimeMillis(); }
                @Override public long elapsedNow() { return SystemClock.elapsedRealtime(); }
                @Override public void postDelayed(Runnable task, long delay) {
                    mainHandler.postDelayed(task, delay);
                }
                @Override public void remove(Runnable task) { mainHandler.removeCallbacks(task); }
            }, this);
        }

        boolean matches(FocusData data, TextView text) {
            return !closed && textRef.get() == text && key.equals(data.key)
                    && data.sbn != null && postTime == data.sbn.getPostTime()
                    && TextUtils.equals(payload, data.islandParam);
        }

        void start() {
            View prompt = promptRef.get();
            if (prompt == null) { close(); return; }
            prompt.addOnAttachStateChangeListener(this);
            ticker.render();
            if (!closed && prompt.isAttachedToWindow()) onViewAttachedToWindow(prompt);
        }

        @Override public boolean isCurrent() {
            View prompt = promptRef.get();
            Object bean = beanRef.get();
            FocusData data = prompt == null || bean == null || getField(prompt, "mData") != bean
                    ? null : inspectBean(bean);
            boolean valid = !closed && data != null && matches(data, textRef.get())
                    && textRef.get() != null && shouldConvert(data) && !isFocusDisplayExpired(data);
            if (!valid) close();
            return valid;
        }

        @Override public void show(String value) {
            TextView text = textRef.get();
            try {
                if (text != null && !TextUtils.equals(text.getText(), value)) text.setText(value);
            } catch (Throwable failure) {
                // ROM 视图写入失败后终止本代刷新，保留已有内容并记录具体通知。
                close();
                error("OS3 clock timer text update key=" + key, failure);
            }
        }

        @Override public void onViewAttachedToWindow(View view) {
            if (closed) return;
            removeObserver();
            observer = view.getViewTreeObserver();
            observer.addOnPreDrawListener(this);
            onPreDraw();
        }

        @Override public void onViewDetachedFromWindow(View view) {
            removeObserver();
            ticker.setVisible(false);
        }

        @Override public boolean onPreDraw() {
            View prompt = promptRef.get();
            TextView text = textRef.get();
            ticker.setVisible(prompt != null && text != null && prompt.isShown() && text.isShown());
            return true;
        }

        void removeObserver() {
            if (observer != null && observer.isAlive()) observer.removeOnPreDrawListener(this);
            observer = null;
        }

        void close() {
            if (closed) return;
            closed = true;
            ticker.close();
            removeObserver();
            View prompt = promptRef.get();
            if (prompt != null) {
                prompt.removeOnAttachStateChangeListener(this);
                if (clockTimerBindings.get(prompt) == this) clockTimerBindings.remove(prompt);
            }
        }
    }

    /** The island text this module parsed for the notification, or null when there is none to use. */
    private String parsedIslandText(FocusData data) {
        if (data == null || !shouldConvert(data)) return null;
        IslandText parsed = displayIslandContent(data);
        return parsed == null || TextUtils.isEmpty(parsed.text) ? null : parsed.text;
    }

    /**
     * One line per notification reporting what the focus pill displays after this module's write.
     * Hiding the application's RemoteViews without knowing whether our own text landed would leave an
     * empty pill with no way to tell from the log which half happened, so the state is read back and
     * reported directly. Bounded to the first pass per key: {@code updateRemoteViews} runs for every
     * layout pass, and the value only changes when the text or the view does.
     */
    private void logPillTextState(Object promptObject, FocusData data) {
        if (data == null || !firstDiagnosis("pillText|" + data.key)) return;
        Object content = getField(promptObject, "mContentText");
        boolean isTextView = content instanceof TextView;
        CharSequence shown = isTextView ? ((TextView) content).getText() : null;
        debug("pill text state key=" + data.key
                + " writeTarget=" + (isTextView ? "mContentText" : content == null ? "absent" : "not-a-textview")
                + " text=" + preview(shown == null ? null : shown.toString())
                + " textVisibility=" + visibilityName(content)
                + " promptVisibility=" + visibilityName(promptObject)
                + " attached=" + (promptObject instanceof View
                        && ((View) promptObject).isAttachedToWindow()));
    }

    private static String visibilityName(Object view) {
        if (!(view instanceof View)) return "-";
        switch (((View) view).getVisibility()) {
            case View.VISIBLE: return "VISIBLE";
            case View.INVISIBLE: return "INVISIBLE";
            case View.GONE: return "GONE";
            default: return "unexpected";
        }
    }

    private void hideRemoteViewsPrompt(Object promptObject) {
        if (!(promptObject instanceof View)) return;
        View prompt = (View) promptObject;
        synchronized (remoteViewsHiddenPrompts) {
            if (!remoteViewsHiddenPrompts.containsKey(prompt)) {
                remoteViewsHiddenPrompts.put(prompt, prompt.getVisibility());
            }
        }
        prompt.setVisibility(View.GONE);
    }

    /**
     * Reverts this module's own mutations on a prompt view. Returns null when there was nothing to
     * revert (the normal case) or a short description of what was reverted. The description is what
     * makes a leak observable: the normal result is "nothing", so anything else means an earlier
     * notification had left this reused view altered, and the named key says which one.
     */
    private String restoreRemoteViewsPrompt(Object promptObject) {
        if (!(promptObject instanceof View)) return null;
        View prompt = (View) promptObject;
        Integer visibility;
        synchronized (remoteViewsHiddenPrompts) {
            visibility = remoteViewsHiddenPrompts.remove(prompt);
        }
        if (visibility != null) prompt.setVisibility(visibility);
        Map<View, Integer> containers;
        synchronized (remoteViewsHiddenContainers) {
            containers = remoteViewsHiddenContainers.remove(prompt);
        }
        String hiddenFor;
        synchronized (remoteViewsHiddenKeys) {
            hiddenFor = remoteViewsHiddenKeys.remove(prompt);
        }
        if (containers != null) {
            for (Map.Entry<View, Integer> entry : containers.entrySet()) {
                entry.getKey().setVisibility(entry.getValue());
            }
            return "containers=" + containers.size() + " hiddenFor=" + hiddenFor;
        }
        return visibility != null ? "prompt-visibility" : null;
    }

    private void hideKnownRemoteViewsContainers(Object promptObject, TextView contentText, String key) {
        if (!(promptObject instanceof View)) return;
        View prompt = (View) promptObject;
        Map<View, Integer> containers = new WeakHashMap<>();
        int hidden = 0;
        for (String fieldName : REMOTE_VIEWS_CONTAINER_FIELDS) {
            Object value = getField(promptObject, fieldName);
            if (!(value instanceof View)) continue;
            View candidate = (View) value;
            if (candidate == contentText || isViewAncestor(candidate, contentText)
                    || containers.containsKey(candidate)) continue;
            containers.put(candidate, candidate.getVisibility());
            candidate.setVisibility(View.GONE);
            hidden++;
        }
        if (!containers.isEmpty()) {
            synchronized (remoteViewsHiddenContainers) {
                remoteViewsHiddenContainers.put(prompt, containers);
            }
            synchronized (remoteViewsHiddenKeys) {
                remoteViewsHiddenKeys.put(prompt, key);
            }
        }
        log("updateRemoteViews textFallback hiddenRemoteContainers=" + hidden);
    }

    private static boolean isViewAncestor(View ancestor, View child) {
        ViewParent parent = child == null ? null : child.getParent();
        while (parent instanceof View) {
            if (parent == ancestor) return true;
            parent = parent.getParent();
        }
        return false;
    }

    private boolean shouldConvert(FocusData data) {
        if (data == null || !data.hasIslandParam || !currentSettings.islandCompat) {
            // Called from several hooks on every layout pass, so a per-outcome one-shot diagnosis
            // replaces what would otherwise flood the debug log.
            if (firstDiagnosis("shouldConvert|" + (data == null ? "-" : data.key) + "|false")) {
                debug("shouldConvert=false reason=" + (data == null ? "no-data"
                        : !data.hasIslandParam ? "no-island-param" : "island-compat-disabled")
                        + " package=" + (data == null ? "-" : data.packageName));
            }
            return false;
        }
        boolean whitelisted = currentSettings.islandForcePackages.contains(data.packageName);
        boolean smsVerification = isSmsVerificationCode(data);
        boolean clockTimerFallback = needsClockTimerFallback(data);
        boolean convert = FocusPriorityPolicy.shouldConvertIsland(data.isOriginalFocus,
                whitelisted, smsVerification, clockTimerFallback);
        if (firstDiagnosis("shouldConvert|" + data.key + "|" + convert)) {
            debug("shouldConvert=" + convert + " package=" + data.packageName
                    + " isOriginalFocus=" + data.isOriginalFocus
                    + " whitelist=" + whitelisted + " smsVerification=" + smsVerification
                    + " clockTimerFallback=" + clockTimerFallback);
        }
        return convert;
    }

    private boolean isSmsVerificationCode(FocusData data) {
        if (data == null || !"com.android.mms".equals(data.packageName)
                || TextUtils.isEmpty(data.islandParam)
                || !InputLimits.isPayloadAllowed(data.islandParam)) return false;
        try {
            JSONObject root = new JSONObject(data.islandParam);
            return root.optInt("protocol", -1) == 1
                    && "verifyCode".equals(root.optString("scene"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean hasConvertibleIslandContent(FocusData data) {
        if (!currentSettings.islandCompat || data == null || !data.hasIslandParam) return false;
        IslandText text = extractIslandContent(data);
        return text != null && !TextUtils.isEmpty(text.text);
    }

    private void patchMediaBean(Object bean, FocusData data, String stage) {
        String current = stringValue(getField(bean, "content"));
        OriginalBeanState state;
        synchronized (originalBeanStates) {
            state = originalBeanStates.get(bean);
            if (state == null) {
                Object expanded = getField(bean, "sbn");
                Boolean original = preMarkedOriginalFocus.remove(expanded);
                state = new OriginalBeanState(expanded,
                        original != null ? original : getBooleanField(expanded,
                                "mIsFocusNotification", false), current,
                        getField(bean, "icon"), getField(bean, "iconDark"),
                        getField(bean, "drawable"), getField(bean, "drawableDark"));
                originalBeanStates.put(bean, state);
            } else if (!TextUtils.equals(current, state.lastConvertedContent)) {
                state.originalContent = current;
            }
            state.lastConvertedContent = data.mediaContent.assembleText(
                    currentSettings.mediaBriefDisplay, currentSettings.mediaBriefFields,
                    systemUiContext);
        }
        try {
            String mediaText = data.mediaContent.assembleText(currentSettings.mediaBriefDisplay,
                    currentSettings.mediaBriefFields, systemUiContext);
            FocusReflection.setObjectField(bean, "content", mediaText);
            data.content = mediaText;
            data.isFocus = true;
            preMarkedIslands.remove(state.expanded);
            log(stage + " applied media content key=" + data.key
                    + " playing=" + (data.mediaContent == null ? "unknown"
                                        : data.mediaContent.playing));
        } catch (Throwable t) {
            error(stage + " applyMediaContent", t);
        }
    }

    private void patchBean(Object bean, String stage) {
        FocusData data = inspectBean(bean);
        if (data == null) {
            log(stage + " bean=null");
            return;
        }

        OriginalBeanState savedState;
        synchronized (originalBeanStates) {
            savedState = originalBeanStates.get(bean);
        }
        if (savedState != null && savedState.nativeIconOnly) {
            // 原生图标修改没有接管正文或 Focus 标记，Bean 原位更新时不能恢复旧正文。
            restoreOriginalBean(bean, data, stage + "NativeIconRestore");
            savedState = null;
        }
        if (savedState != null) {
            data.isFocus = savedState.originalFocus || data.hasExplicitFocusData;
            data.isOriginalFocus = savedState.originalFocus || data.hasExplicitFocusData;
        }
        if (data.mediaContent != null && activeMediaNotificationKeys.contains(data.key)
                && currentSettings.mediaFocusEnabled) {
            patchMediaBean(bean, data, stage);
        } else {
            boolean convert = shouldConvert(data);
            IslandText islandText = convert ? extractIslandContent(data) : null;
            if (islandText != null && !TextUtils.isEmpty(islandText.text)) {
            try {
                // Keep the OEM value so a reused Bean can be restored when the
                // payload, settings, or notification identity changes.
                String current = stringValue(getField(bean, "content"));
                OriginalBeanState state;
                synchronized (originalBeanStates) {
                    state = originalBeanStates.get(bean);
                    if (state == null) {
                        Object expanded = getField(bean, "sbn");
                        Boolean preMarkedFocus = preMarkedOriginalFocus.remove(expanded);
                        boolean originalFocus = preMarkedFocus != null
                                ? preMarkedFocus : getBooleanField(expanded,
                                "mIsFocusNotification", data.isFocus);
                        state = new OriginalBeanState(expanded, originalFocus, current,
                                getField(bean, "icon"), getField(bean, "iconDark"),
                                getField(bean, "drawable"), getField(bean, "drawableDark"));
                        originalBeanStates.put(bean, state);
                    } else if (!TextUtils.equals(current, state.lastConvertedContent)) {
                        state.originalContent = current;
                    }
                    state.lastConvertedContent = islandText.text;
                }
                FocusReflection.setObjectField(bean, "content", islandText.text);
                Object expanded = state.expanded;
                preMarkedIslands.remove(expanded);
                preMarkedOriginalFocus.remove(expanded);
                data.content = islandText.text;
                data.isFocus = true;
                applyConvertedBeanIcon(bean, state, data, stage);
                convertedBeans.put(bean, Boolean.TRUE);
                rememberConvertedNotificationKey(data.key);
                scheduleOS3BeanRule(bean, data);
                log(stage + " applied island focus source=" + islandText.source
                        + " oemContent=" + preview(current));
            } catch (Throwable t) {
                error(stage + " applyIslandContent", t);
            }
        } else if (convert && hasSelectableIslandIcon(data)) {
            // 仅有图片的岛载荷仍可转换；资格与图标优先级分开，实际显示图标继续按四来源排序。
            String current = stringValue(getField(bean, "content"));
            OriginalBeanState state;
            synchronized (originalBeanStates) {
                state = originalBeanStates.get(bean);
                if (state == null) {
                    Object expanded = getField(bean, "sbn");
                    Boolean preMarkedFocus = preMarkedOriginalFocus.remove(expanded);
                    boolean originalFocus = preMarkedFocus != null
                            ? preMarkedFocus : getBooleanField(expanded,
                            "mIsFocusNotification", data.isFocus);
                    state = new OriginalBeanState(expanded, originalFocus, current,
                            getField(bean, "icon"), getField(bean, "iconDark"),
                            getField(bean, "drawable"), getField(bean, "drawableDark"));
                    originalBeanStates.put(bean, state);
                }
            }
            if (applyConvertedBeanIcon(bean, state, data, stage + "IconOnly")) {
                data.isFocus = true;
                convertedBeans.put(bean, Boolean.TRUE);
                rememberConvertedNotificationKey(data.key);
                scheduleOS3BeanRule(bean, data);
                log(stage + " applied island icon-only focus");
            } else {
                restoreOriginalBean(bean, data, stage);
            }
        } else {
            if (firstDiagnosis(stage + "|" + data.key)) {
                debug(stage + " island not applied key=" + data.key + " package=" + data.packageName
                        + " shouldConvert=" + convert + " parsedText="
                        + (islandText == null ? "none" : "empty"));
            }
            restoreOriginalBean(bean, data, stage);
            Object expanded = getField(bean, "sbn");
            preMarkedIslands.remove(expanded);
            preMarkedOriginalFocus.remove(expanded);
        }
        }

        // OS3 时钟可直接成为原生 Focus；图标设置独立于岛文字转换，原生 RV 内部图标仍由 ROM 管理。
        if (data.isFocus && !convertedBeans.containsKey(bean) && data.contentRv == null
                && data.contentNightRv == null && !data.hasBarRv && !data.hasMainRv) {
            OriginalBeanState iconState;
            synchronized (originalBeanStates) {
                iconState = originalBeanStates.get(bean);
                if (iconState == null) {
                    Object expanded = getField(bean, "sbn");
                    iconState = new OriginalBeanState(expanded, data.isOriginalFocus,
                            stringValue(getField(bean, "content")), getField(bean, "icon"),
                            getField(bean, "iconDark"), getField(bean, "drawable"), getField(bean, "drawableDark"));
                    iconState.nativeIconOnly = true;
                    originalBeanStates.put(bean, iconState);
                }
            }
            applyConvertedBeanIcon(bean, iconState, data, stage + "NativeIcon");
        }

        if (FALLBACK_MAIN_RV_FOR_STATUS_BAR && data.isFocus) {
            try {
                Object contentRv = getField(bean, "contentRemoteViews");
                if (contentRv == null && data.mainRv != null) {
                    FocusReflection.setObjectField(bean, "contentRemoteViews", data.mainRv);
                    data.contentRv = data.mainRv;
                    log(stage + " filled contentRemoteViews from miui.focus.rv");
                }

                Object nightRv = getField(bean, "contentNightRemoteViews");
                if (nightRv == null && data.mainNightRv != null) {
                    FocusReflection.setObjectField(bean, "contentNightRemoteViews", data.mainNightRv);
                    data.contentNightRv = data.mainNightRv;
                    log(stage + " filled contentNightRemoteViews from miui.focus.rvNight");
                }
            } catch (Throwable t) {
                error(stage + " patchBean", t);
            }
        }

        log(stage + " " + data.summary());
    }

    private boolean applyConvertedBeanIcon(Object bean, OriginalBeanState state,
                                        FocusData data, String stage) {
        SelectedFocusIcon light = selectFocusIcon(data.notification, data.islandParam, data.packageName,
                data.sbn, true);
        if (light == null) {
            restoreConvertedBeanIcon(bean, state, stage);
            return false;
        }
        if (systemUiContext == null) return false;
        int iconSizePx = FocusIconStyler.statusBarSizePx(systemUiContext, currentSettings.focusIconSizeDp);
        SelectedFocusIcon dark = selectDarkFocusIcon(data.notification, data.islandParam, light);
        if (dark == null) dark = light;
        final FocusIconStyler.Result styledLight;
        final FocusIconStyler.Result styledDark;
        try {
            styledLight = FocusIconStyler.loadAtSize(systemUiContext, light.icon,
                    light.islandIcon, light.tint, Color.WHITE, iconSizePx, currentSettings.iconDominantColorPercent);
            styledDark = FocusIconStyler.loadAtSize(systemUiContext, dark.icon,
                    dark.islandIcon, dark.tint, Color.BLACK, iconSizePx, currentSettings.iconDominantColorPercent);
            if (styledLight == null || styledDark == null) {
                log(stage + " island focus icon load returned null package=" + data.packageName
                        + " lightType=" + light.icon.getType()
                        + " darkType=" + dark.icon.getType());
                restoreConvertedBeanIcon(bean, state, stage + " nullIslandIcon");
                return false;
            }
        } catch (Throwable throwable) {
            error(stage + " loadIslandIcon", throwable);
            return false;
        }
        Icon lightIcon = styledLight.icon;
        Icon darkIcon = styledDark.icon;
        Drawable drawable = styledLight.drawable;
        Drawable drawableDark = styledDark.drawable;

        refreshOriginalBeanIconState(bean, state);
        boolean success = true;
        if (hasField(bean, "icon")) {
            state.patchedIcon = setObjectField(bean, "icon", lightIcon,
                    stage + " setIcon");
            if (state.patchedIcon) state.lastConvertedIcon = lightIcon;
            else success = false;
        }
        if (hasField(bean, "iconDark")) {
            state.patchedIconDark = setObjectField(bean, "iconDark", darkIcon,
                    stage + " setIconDark");
            if (state.patchedIconDark) state.lastConvertedIconDark = darkIcon;
            else success = false;
        }
        if (hasField(bean, "drawable")) {
            state.patchedDrawable = setObjectField(bean, "drawable", drawable,
                    stage + " setDrawable");
            if (state.patchedDrawable) state.lastConvertedDrawable = drawable;
            else success = false;
        }
        if (hasField(bean, "drawableDark")) {
            state.patchedDrawableDark = setObjectField(bean, "drawableDark", drawableDark,
                    stage + " setDrawableDark");
            if (state.patchedDrawableDark) state.lastConvertedDrawableDark = drawableDark;
            else success = false;
        }
        if (!success) {
            restoreConvertedBeanIcon(bean, state, stage + " rollbackIslandIcon");
            return false;
        }
        log(stage + " applied island focus icon light=" + light.source
                + " dark=" + dark.source + " sizePx=" + iconSizePx
                + " tintRequested=" + light.tint + "/" + dark.tint
                + " tintApplied=" + styledLight.tintApplied + "/" + styledDark.tintApplied
                + " nativeIconOnly=" + state.nativeIconOnly);
        if (light.captureSample != null) {
            debug("small-icon sample=" + light.captureSample + " stage=os3-render tintApplied="
                    + styledLight.tintApplied + "/" + styledDark.tintApplied);
        }
        return true;
    }

    private void refreshOriginalBeanIconState(Object bean, OriginalBeanState state) {
        Object current = getField(bean, "icon");
        if (!state.patchedIcon || current != state.lastConvertedIcon) state.originalIcon = current;
        current = getField(bean, "iconDark");
        if (!state.patchedIconDark || current != state.lastConvertedIconDark) {
            state.originalIconDark = current;
        }
        current = getField(bean, "drawable");
        if (!state.patchedDrawable || current != state.lastConvertedDrawable) {
            state.originalDrawable = current;
        }
        current = getField(bean, "drawableDark");
        if (!state.patchedDrawableDark || current != state.lastConvertedDrawableDark) {
            state.originalDrawableDark = current;
        }
    }

    private boolean restoreConvertedBeanIcon(Object bean, OriginalBeanState state, String stage) {
        refreshOriginalBeanIconState(bean, state);
        boolean success = true;
        if (state.patchedIcon) {
            boolean restored = setObjectField(bean, "icon", state.originalIcon, stage + " icon");
            state.patchedIcon = !restored;
            if (restored) state.lastConvertedIcon = null;
            success &= restored;
        }
        if (state.patchedIconDark) {
            boolean restored = setObjectField(bean, "iconDark", state.originalIconDark,
                    stage + " iconDark");
            state.patchedIconDark = !restored;
            if (restored) state.lastConvertedIconDark = null;
            success &= restored;
        }
        if (state.patchedDrawable) {
            boolean restored = setObjectField(bean, "drawable", state.originalDrawable,
                    stage + " drawable");
            state.patchedDrawable = !restored;
            if (restored) state.lastConvertedDrawable = null;
            success &= restored;
        }
        if (state.patchedDrawableDark) {
            boolean restored = setObjectField(bean, "drawableDark", state.originalDrawableDark,
                    stage + " drawableDark");
            state.patchedDrawableDark = !restored;
            if (restored) state.lastConvertedDrawableDark = null;
            success &= restored;
        }
        return success;
    }

    private void restoreOriginalBean(Object bean, FocusData data, String stage) {
        OriginalBeanState state;
        synchronized (originalBeanStates) {
            state = originalBeanStates.get(bean);
        }
        if (state == null) return;
        if (state.nativeIconOnly) {
            if (restoreConvertedBeanIcon(bean, state, stage + " restoreNativeIcon")) {
                synchronized (originalBeanStates) {
                    if (originalBeanStates.get(bean) == state) originalBeanStates.remove(bean);
                }
            }
            return;
        }
        clearPreMark(state.expanded, false);
        boolean contentRestored = setObjectField(bean, "content", state.originalContent,
                stage + " restoreContent");
        boolean iconRestored = restoreConvertedBeanIcon(bean, state, stage + " restoreIcon");
        boolean focusRestored = true;
        if (state.expanded != null && hasField(state.expanded, "mIsFocusNotification")) {
            try {
                FocusReflection.setBooleanField(state.expanded, "mIsFocusNotification",
                        state.originalFocus);
            } catch (Throwable throwable) {
                focusRestored = false;
                error(stage + " restoreFocusField", throwable);
            }
        }
        if (data != null) {
            if (contentRestored) data.content = state.originalContent;
            if (focusRestored) data.isFocus = state.originalFocus;
        }
        if (contentRestored && iconRestored && focusRestored) {
            synchronized (originalBeanStates) {
                if (originalBeanStates.get(bean) == state) originalBeanStates.remove(bean);
            }
            convertedBeans.remove(bean);
            log(stage + " restored original focus content and icon");
        }
    }

    private static boolean hasField(Object target, String fieldName) {
        if (target == null) return false;
        try {
            return FocusReflection.findFieldIfExists(target.getClass(), fieldName) != null;
        } catch (Throwable throwable) {
            error("probe field " + fieldName, throwable);
            return false;
        }
    }

    private static boolean setObjectField(Object target, String fieldName, Object value,
                                          String stage) {
        try {
            FocusReflection.setObjectField(target, fieldName, value);
            return true;
        } catch (Throwable throwable) {
            error(stage, throwable);
            return false;
        }
    }

    private IslandText extractIslandContent(FocusData data) {
        if (data == null || TextUtils.isEmpty(data.islandParam)) return null;
        IslandPayloadParser.ParsedText parsed = currentSettings.islandTextMode
                == FocusRestoreSettings.ISLAND_TEXT_MODE_COMPACT
                ? IslandPayloadParser.parseCompact(data.islandParam, currentSettings.sideSeparator)
                : null;
        if (parsed == null) {
            parsed = IslandPayloadParser.parse(
                    data.islandParam, currentSettings.generalSeparator, currentSettings.sideSeparator);
        }
        if (parsed == null) {
            debug("island parse failed package=" + data.packageName + " mode="
                    + (currentSettings.islandTextMode == FocusRestoreSettings.ISLAND_TEXT_MODE_COMPACT
                    ? "compact-then-full" : "full")
                    + " " + IslandPayloadParser.describeStructure(data.islandParam));
            debug("island payload package=" + data.packageName + " "
                    + boundedPayload(data.islandParam));
            return null;
        }
        debug("island parse ok package=" + data.packageName + " source=" + parsed.source
                + " textLength=" + parsed.text.length() + " text=" + preview(parsed.text));
        if (firstDiagnosis("payload:" + data.packageName)) {
            debug("island payload package=" + data.packageName + " "
                    + boundedPayload(data.islandParam));
        }
        return new IslandText(parsed.text, parsed.source);
    }

    private void clearIslandRuleOverrides() {
        synchronized (islandRuleRequests) {
            for (RuleRequestState request : islandRuleRequests.values()) cancelIslandRuleRequest(request);
            islandRuleRequests.clear();
        }
        synchronized (islandRuleTextCache) { islandRuleTextCache.clear(); }
        if (os4Controller != null) os4Controller.clearRuleTextSnapshot(-1L);
    }

    private void cancelIslandRuleRequest(RuleRequestState state) {
        IslandRuleTextEngine engine = islandRuleTextEngine;
        if (engine != null && state != null) {
            engine.cancel(state.key, state.identityToken, state.notificationGeneration,
                    state.snapshot, state.snapshotGeneration);
        }
    }

    private void removeIslandRuleRequest(String key, Object owner, StatusBarNotification removedSbn) {
        if (TextUtils.isEmpty(key)) return;
        StatusBarNotification cacheIdentity = removedSbn;
        synchronized (islandRuleRequests) {
            RuleRequestState state = islandRuleRequests.get(key);
            if (state != null && ((owner != null && state.owner == owner)
                    || (removedSbn != null && state.sbn == removedSbn))) {
                islandRuleRequests.remove(key);
                cancelIslandRuleRequest(state);
                if (cacheIdentity == null) cacheIdentity = state.sbn;
            }
        }
        synchronized (islandRuleTextCache) {
            RuleTextCacheEntry cached = islandRuleTextCache.get(key);
            if (cached != null && cacheIdentity != null && cached.identityToken == cacheIdentity) {
                islandRuleTextCache.remove(key);
            }
        }
    }

    private boolean fullIslandRulesEnabled() {
        HookSettings settings = currentSettings;
        return FocusPriorityPolicy.allowsRuleBody(settings.islandCompat, settings.islandTextMode);
    }

    private IslandText displayIslandContent(FocusData data) {
        IslandText custom = cachedIslandRuleText(data);
        return custom != null ? custom : extractIslandContent(data);
    }

    private IslandText cachedIslandRuleText(FocusData data) {
        if (!fullIslandRulesEnabled() || data == null || data.sbn == null || TextUtils.isEmpty(data.islandParam)
                || islandRuleSnapshots == null) return null;
        RuleTextCacheEntry cached;
        synchronized (islandRuleTextCache) { cached = islandRuleTextCache.get(data.key); }
        if (cached == null) return null;
        Object entry = entryForKey(data.key);
        if (cached.matches(data.sbn, notificationEntrySbn(entry), islandRuleSnapshots.current(),
                islandPayloadDigest(data.islandParam)) && !isFocusDisplayExpired(data)
                && !(currentSettings.mediaFocusEnabled && activeMediaNotificationKeys.contains(data.key))
                && entryAllowed(entry)) {
            return new IslandText(cached.text, "islandRule");
        }
        return null;
    }

    private static String islandPayloadDigest(String raw) {
        return raw == null ? "" : IslandRuleRepository.digest(raw.getBytes(StandardCharsets.UTF_8));
    }

    private void scheduleOS3BeanRule(Object bean, FocusData data) {
        if (!fullIslandRulesEnabled() || islandRuleSnapshots == null) return;
        if (data.sbn == null) {
            IslandRuleSetLoader.Snapshot snapshot = islandRuleSnapshots.current();
            if (snapshot != null && snapshot.loaded) debugOS3RuleSkip(data.key, snapshot.generation, "no-active-sbn");
            return;
        }
        scheduleIslandRuleText(bean, data, false, null);
    }

    private void debugOS3RuleSkip(String key, long generation, String reason) {
        if (VERBOSE_LOG && firstDiagnosis("os3-rule|" + key + "|" + generation + "|" + reason)) {
            debug("rule body skipped mode=OS3 key=" + key + " snapshot=" + generation + " reason=" + reason);
        }
    }

    private void scheduleIslandRuleText(final Object owner, final FocusData data, final boolean os4,
            final String expectedDigest) {
        if (!fullIslandRulesEnabled() || owner == null || data == null || data.sbn == null || TextUtils.isEmpty(data.key)
                || TextUtils.isEmpty(data.packageName) || TextUtils.isEmpty(data.islandParam)
                || islandRuleSnapshots == null || islandRuleTextEngine == null) return;
        final IslandRuleSetLoader.Snapshot snapshot = islandRuleSnapshots.current();
        if (snapshot == null || !snapshot.loaded) return;
        final String digest = expectedDigest == null ? islandPayloadDigest(data.islandParam) : expectedDigest;
        if (!os4) {
            RuleTextCacheEntry cached = islandRuleTextCache.get(data.key);
            if (cached != null && cached.matches(data.sbn, notificationEntrySbn(entryForKey(data.key)), snapshot, digest)) return;
        }
        final Object notificationToken = os4 ? owner : data.sbn;
        final long notificationGeneration = os4 && os4Controller != null
                ? os4Controller.ruleCandidateSequence(data.key, owner, digest) : nextRuleGeneration(data.key,
                        notificationToken, digest, snapshot);
        if (notificationGeneration < 0L) return;
        final RuleRequestState state = new RuleRequestState(data.key, owner, notificationToken,
                notificationGeneration, data.sbn, data.packageName, digest, snapshot, os4);
        RuleRequestState prior;
        synchronized (islandRuleRequests) {
            prior = islandRuleRequests.get(data.key);
            if (prior != null && prior.sameAs(state)) return;
            islandRuleRequests.put(data.key, state);
            if (islandRuleRequests.size() > 128) {
                Iterator<Map.Entry<String, RuleRequestState>> it = islandRuleRequests.entrySet().iterator();
                while (islandRuleRequests.size() > 128 && it.hasNext()) {
                    Map.Entry<String, RuleRequestState> eldest = it.next();
                    if (eldest.getValue() == state) continue;
                    it.remove();
                    cancelIslandRuleRequest(eldest.getValue());
                }
            }
        }
        cancelIslandRuleRequest(prior);
        IslandRuleTextEngine.Submission submitted = islandRuleTextEngine.submit(
                new IslandRuleTextEngine.Request(data.key, notificationToken, notificationGeneration,
                        snapshot, snapshot, snapshot.generation, data.packageName, data.islandParam,
                        () -> isIslandRuleRequestCurrent(state), command -> mainHandler.post(command),
                        result -> finishIslandRuleText(state, owner, result)));
        if (submitted != IslandRuleTextEngine.Submission.ACCEPTED
                && submitted != IslandRuleTextEngine.Submission.DEDUPLICATED) {
            debug("rule body request=" + submitted + " mode=" + (os4 ? "OS4" : "OS3")
                    + " key=" + data.key + " snapshot=" + snapshot.generation);
        }
    }

    private long nextRuleGeneration(String key, Object token, String digest,
            IslandRuleSetLoader.Snapshot snapshot) {
        synchronized (islandRuleRequests) {
            RuleRequestState prior = islandRuleRequests.get(key);
            if (prior != null && prior.identityToken == token && prior.payloadDigest.equals(digest)
                    && prior.snapshot == snapshot && !prior.os4) return prior.notificationGeneration;
            return ruleRequestGeneration.incrementAndGet();
        }
    }

    private boolean isIslandRuleRequestCurrent(RuleRequestState state) {
        synchronized (islandRuleRequests) {
            if (islandRuleRequests.get(state.key) != state) return false;
        }
        // OS3 的 owner 是 FocusedNotifBean，ROM 的隐私过滤器只接受活动 NotificationEntry。
        Object entry = state.os4 ? state.owner : entryForKey(state.key);
        if (!fullIslandRulesEnabled() || islandRuleSnapshots == null || islandRuleSnapshots.current() != state.snapshot) return false;
        if (notificationEntrySbn(entry) != state.sbn || !entryAllowed(entry)) {
            if (!state.os4) debugOS3RuleSkip(state.key, state.snapshotGeneration,
                    entry == null ? "entry-missing" : notificationEntrySbn(entry) != state.sbn ? "sbn-changed" : "entry-blocked");
            return false;
        }
        if (!state.os4 && (state.beanSource == null || getField(state.owner, "sbn") != state.beanSource)) {
            debugOS3RuleSkip(state.key, state.snapshotGeneration, "bean-source-changed");
            return false;
        }
        if (state.os4) {
            return os4Controller != null && os4Controller.ruleCandidateSequence(
                    state.key, state.owner, state.payloadDigest) == state.notificationGeneration;
        }
        return true;
    }

    private void finishIslandRuleText(RuleRequestState state, Object owner, IslandRuleTextEngine.Result result) {
        if (result == null) return;
        if (result.outcome != IslandRuleTextEngine.Outcome.SUCCESS || TextUtils.isEmpty(result.customText)) {
            debugRuleResult(state, result, result.reason.name());
            return;
        }
        if (!isIslandRuleRequestCurrent(state)) return;
        if (state.os4) {
            long expectedSequence = state.notificationGeneration;
            String currentDigest = state.payloadDigest;
            boolean applied = os4Controller != null && os4Controller.applyRuleText(state.key, owner,
                    expectedSequence, currentDigest, state.snapshotGeneration, result.customText);
            debugRuleResult(state, result, applied ? "MATCHED" : "OS4_APPLY_REJECTED");
            return;
        }
        FocusData current = inspectBean(owner);
        if (current == null || current.sbn != state.sbn || !state.key.equals(current.key)
                || !state.packageName.equals(current.packageName)
                || !state.payloadDigest.equals(islandPayloadDigest(current.islandParam))
                || !shouldConvert(current)) {
            debugOS3RuleSkip(state.key, state.snapshotGeneration, "notification-changed");
            return;
        }
        // ROM 的 setData 会浅拷贝 Bean，也可在异步回调前重写 content。
        // 结果属于已核验的通知代次；仅发布给对应的焦点消费者，回调不改旧 Bean。
        // 当前提示视图在读取时再次核对其 mData 对应的活动通知和显示门禁。
        synchronized (islandRuleTextCache) {
            islandRuleTextCache.put(state.key, new RuleTextCacheEntry(state.sbn, state.payloadDigest,
                    state.snapshot, result.customText));
            while (islandRuleTextCache.size() > 128) {
                Iterator<String> it = islandRuleTextCache.keySet().iterator();
                if (!it.hasNext()) break;
                String oldest = it.next();
                if (!state.key.equals(oldest)) it.remove();
                else if (it.hasNext()) { it.next(); it.remove(); }
                else break;
            }
        }
        refreshConvertedPromptTexts();
        debugRuleResult(state, result, "MATCHED");
    }

    private void debugRuleResult(RuleRequestState state, IslandRuleTextEngine.Result result, String outcome) {
        if (!BuildConfig.DEBUG || !firstDiagnosis("rule-result|" + state.key + "|"
                + state.sbn.getPostTime() + "|" + state.payloadDigest + "|" + state.snapshotGeneration
                + "|" + outcome)) return;
        debug("rule body outcome=" + outcome + " mode=" + (state.os4 ? "OS4" : "OS3")
                + " key=" + state.key + " snapshot=" + state.snapshotGeneration
                + " revision=" + state.snapshot.ruleSet.revision
                + " notificationGeneration=" + state.notificationGeneration
                + " winner=" + safeRuleId(result.winningRuleId)
                + " events=" + result.ruleEvents.size() + " inputFindings=" + result.inputFindings.size()
                + " droppedEvents=" + result.droppedRuleEvents);
        for (IslandRuleSelection.Event event : result.ruleEvents) {
            debug("rule body event key=" + state.key + " rule=" + safeRuleId(event.ruleId)
                    + " index=" + event.entryIndex + " phase=" + event.phase
                    + " code=" + event.code + " path=" + DebugText.escapeNonAscii(event.path));
        }
        for (IslandRuleContextAdapter.Finding finding : result.inputFindings) {
            debug("rule body input key=" + state.key + " code=" + finding.code + " path=" + finding.path);
        }
    }

    private static String safeRuleId(String id) {
        return id == null ? "none" : id.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /**
     * The raw payload for verbose diagnostics, bounded so one line stays readable. Needed because a
     * wrong join cannot be corrected from the extracted text alone: the observed duplication
     * ({@code D8396·检票口·检票口 检票口}) depends on which fields of which island node held which value.
     */
    private static String boundedPayload(String payload) {
        if (payload == null) return "payload=null";
        String flat = payload.replace('\n', ' ').replace('\r', ' ');
        return flat.length() <= 2000 ? flat : flat.substring(0, 2000) + "...<truncated "
                + flat.length() + " chars>";
    }

    private boolean hasSelectableIslandIcon(FocusData data) {
        if (data == null || data.notification == null) return false;
        return parsedIslandIcon(data.notification, data.islandParam, data.packageName) != null;
    }

    private SelectedFocusIcon selectFocusIcon(Notification notification, String islandParam,
                                               String packageName, StatusBarNotification sbn,
                                               boolean allowFallback) {
        if (notification == null) return null;
        if (isConstructedDevice(notification)) {
            SelectedFocusIcon device = tickerFocusIcon(notification, islandParam, false, true);
            return device != null ? device : usableFocusIcon(notification.getSmallIcon(),
                    currentSettings.tintDeviceIcon, false, "deviceSmallIcon");
        }
        HookSettings settings = currentSettings;
        SmallIconCapture capture = smallIconCapture;
        SmallIconCapture.Selection observation = capture == null ? null
                : capture.forNotification(sbn, packageName, notification, settings);
        SelectedFocusIcon selected = FocusIconPriority.select(settings.focusIconPriority, allowFallback, source -> {
            if (source == FocusIconPriority.ISLAND) return parsedIslandIcon(notification, islandParam, packageName);
            if (source == FocusIconPriority.APP) {
                return usableFocusIcon(applicationIcon(packageName), false, false, "applicationIcon");
            }
            if (source == FocusIconPriority.FOCUS) return tickerFocusIcon(notification, islandParam, false, false);
            return usableFocusIcon(notification.getSmallIcon(), settings.tintIslandIcon, false, "notificationSmallIcon");
        }, candidate -> {
            boolean examine = candidate.tint || settings.autoFallbackSmallIcon || settings.skipUnadaptedColorSmallIcon;
            FocusIconPixels.SmallIconDecision decision = examine
                    ? classifySmallIcon(candidate, sbn, packageName, settings)
                    : FocusIconPixels.SmallIconDecision.KEEP;
            if (decision.preserveColor) candidate.tint = false;
            if (observation != null) {
                observation.examined = examine;
                observation.decision = decision;
            }
            return decision.deferred;
        });
        if (observation != null) {
            String source = selected == null ? "none" : selected.source;
            if (source.startsWith("ticker")) source = "focusTicker";
            else if (selected != null && selected.islandIcon) source = "islandIcon";
            String sample = capture.record(observation, source, settings);
            if (selected != null) selected.captureSample = sample;
        }
        if (selected != null) return selected;
        logFocusIconResolution(notification.extras == null ? null
                : notification.extras.getBundle("miui.focus.pics"), islandParam, packageName, false);
        return null;
    }

    private SelectedFocusIcon selectDarkFocusIcon(Notification notification, String islandParam,
                                                   SelectedFocusIcon light) {
        // 浅深版共用一次来源选择，只有焦点专用图标再读取同来源的深色变体。
        if (light == null || !light.source.startsWith("ticker")) return light;
        SelectedFocusIcon dark = tickerFocusIcon(notification, islandParam, true, isConstructedDevice(notification));
        return dark == null ? light : dark;
    }

    private FocusIconPixels.SmallIconDecision classifySmallIcon(SelectedFocusIcon candidate,
            StatusBarNotification sbn, String packageName, HookSettings settings) {
        Context context = systemUiContext;
        if (context == null || sbn == null || !sbn.getPackageName().equals(packageName)
                || !android.os.Process.myUserHandle().equals(sbn.getUser())
                || "android".equals(packageName) || SYSTEM_UI.equals(packageName)) {
            return FocusIconPixels.SmallIconDecision.KEEP;
        }
        Bitmap bitmap = null;
        try {
            Icon icon = candidate.icon;
            int type = icon.getType();
            if (type != Icon.TYPE_BITMAP && (type != Icon.TYPE_RESOURCE
                    || icon.getResId() == 0 || !packageName.equals(icon.getResPackage()))) {
                return FocusIconPixels.SmallIconDecision.KEEP;
            }
            FocusIconStyler.SmallIconSample sample = FocusIconStyler.renderSmallIcon(context, icon,
                    FocusIconStyler.statusBarSizePx(context, settings.focusIconSizeDp));
            bitmap = sample.bitmap;
            FocusIconPixels.SmallIconAnalysis shape = null;
            FocusIconPixels.SmallIconDecision decision = FocusIconPixels.SmallIconDecision.KEEP;
            if (bitmap != null && sample.squareSource) {
                int[] pixels = sample.readPixels();
                int size = bitmap.getWidth();
                shape = FocusIconPixels.analyzeSmallIcon(pixels, size, bitmap.getHeight());
                decision = FocusIconPixels.smallIconDecision(pixels, size, shape, sample.adaptive, candidate.tint,
                        settings.autoFallbackSmallIcon, settings.skipUnadaptedColorSmallIcon,
                        settings.adaptiveSmallIconCoverage, settings.adaptiveSmallIconRadius,
                        settings.iconDominantColorPercent);
            }
            if (BuildConfig.DEBUG && firstDiagnosis("small-icon|" + packageName + "|" + type
                    + "|" + (type == Icon.TYPE_RESOURCE ? icon.getResId() : 0) + "|" + candidate.tint
                    + "|" + decision)) {
                debug("DIAG small-icon package=" + packageName + " type=" + type + " tint=" + candidate.tint
                        + " " + sample.sourceDiagnostic + (shape != null ? " " + shape.diagnostic()
                        : bitmap != null ? " classification=non-square" : " pixels=unavailable")
                        + " decision=" + decision);
            }
            return decision;
        } catch (RuntimeException failure) {
            if (firstDiagnosis("small-icon-classify|" + packageName)) error("classify small icon", failure);
            return FocusIconPixels.SmallIconDecision.KEEP;
        } finally {
            if (bitmap != null) bitmap.recycle();
        }
    }

    private static boolean isConstructedDevice(Notification notification) {
        return notification != null && notification.extras != null
                && notification.extras.getBoolean(DeviceNotificationFocusPoster.EXTRA_MODULE_MARKER, false);
    }

    private SelectedFocusIcon tickerFocusIcon(Notification notification, String islandParam,
                                               boolean dark, boolean device) {
        Bundle extras = notification.extras;
        Bundle pictures = extras == null ? null : extras.getBundle("miui.focus.pics");
        String reference = extras == null ? null : extras.getString(
                dark ? "miui.focus.pic_ticker_dark" : "miui.focus.pic_ticker");
        SelectedFocusIcon result = usableFocusIcon(iconFromBundle(pictures, reference),
                device && currentSettings.tintDeviceIcon, false, "ticker:" + reference);
        if (result != null) return result;
        reference = IslandPayloadParser.findTickerPictureReference(islandParam, dark);
        return usableFocusIcon(iconFromBundle(pictures, reference), device && currentSettings.tintDeviceIcon,
                false, "tickerPayload:" + reference);
    }

    private SelectedFocusIcon parsedIslandIcon(Notification notification, String islandParam,
                                               String packageName) {
        Bundle pictures = notification.extras == null ? null : notification.extras.getBundle("miui.focus.pics");
        String reference = IslandPayloadParser.findStatusBarIslandPictureReference(islandParam);
        SelectedFocusIcon result = usableFocusIcon(iconFromBundle(pictures, reference),
                currentSettings.tintIslandIcon, true, "island:" + reference);
        if (result != null) return result;
        return usableFocusIcon(islandIconFromPackage(packageName, reference), currentSettings.tintIslandIcon,
                true, "islandDrawable:" + packageName + "/" + reference);
    }

    private SelectedFocusIcon usableFocusIcon(Icon icon, boolean tint, boolean island, String source) {
        if (icon == null || systemUiContext == null) return null;
        try {
            // 非空 Icon 不代表资源可用；真实加载及绘制失败时继续下一来源。
            if (FocusIconStyler.loadAtSize(systemUiContext, icon, island, false, Color.WHITE,
                    FocusIconStyler.statusBarSizePx(systemUiContext, currentSettings.focusIconSizeDp)) == null) return null;
            return new SelectedFocusIcon(icon, tint, island, source);
        } catch (Throwable failure) {
            if (firstDiagnosis("iconLoad|" + source)) error("focus icon candidate source=" + source, failure);
            return null;
        }
    }

    /**
     * 岛图标的兜底：把载荷引用名当资源名，去应用自己的包里找同名 drawable。
     *
     * <p>与设备通知 {@code DeviceNotificationFocusPoster#drawableFromPackage} 同一套思路
     * （`getResourcesForApplication` + `getIdentifier(name, "drawable", pkg)` + 位图化），
     * 目标包换成发通知的应用。设备通知那条路能成立是因为模型直接给的就是 ROM 组件包里的资源名；
     * 岛载荷给的是 {@code miui.focus.pic_*} 这类引用名，第三方应用一般不会用这个名字定义资源，
     * 所以这里只当兜底，命中与否都要能从日志看出来，不能当成"一定修好了"。
     */
    private Icon islandIconFromPackage(String packageName, String reference) {
        String resourceName = IslandPayloadParser.drawableNameFromReference(reference);
        if (resourceName == null || TextUtils.isEmpty(packageName)) return null;
        Context context = systemUiContext;
        if (context == null) return null;
        Drawable drawable = drawableFromOtherPackage(context, packageName, resourceName);
        return drawable == null ? null : drawableToIcon(drawable);
    }

    private static Drawable drawableFromOtherPackage(Context context, String packageName, String name) {
        try {
            Resources resources = context.getPackageManager().getResourcesForApplication(packageName);
            if (resources == null) return null;
            int id = resources.getIdentifier(name, "drawable", packageName);
            return id == 0 ? null : resources.getDrawable(id, null);
        } catch (Throwable throwable) {
            debug("island icon drawable lookup failed package=" + packageName
                    + " name=" + name + " reason=" + throwable.getClass().getSimpleName());
            return null;
        }
    }

    private Icon drawableToIcon(Drawable drawable) {
        if (drawable == null || systemUiContext == null) return null;
        try {
            int size = Math.max(1, Math.round(
                    32f * systemUiContext.getResources().getDisplayMetrics().density));
            Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            drawable.setBounds(0, 0, size, size);
            drawable.draw(new Canvas(bitmap));
            return Icon.createWithBitmap(bitmap);
        } catch (Throwable throwable) {
            error("island icon rasterize", throwable);
            return null;
        }
    }

    /**
     * 诊断：岛图标取不到时，把"载荷要求的引用名"、"通知实际提供的 pics 键"和"按名字查应用资源的结果"
     * 一起打出来。
     *
     * <p>0.27.0 之前这条通路在 OS3 上一次都没有真正跑过：所有 OS3 真机日志里
     * {@code showIslandIcon} 都是 false，`applied island focus icon` 全部是
     * {@code applicationIcon}（唯一一次岛图标解析成功是 0.13.22 的 OS4 日志
     * `light=island:miui.focus.pic_isl…`）。让日志能区分"载荷没引用岛图"、
     * "引用了但通知的 {@code miui.focus.pics} 里没有这个键"、"键在但不是 Icon"、
     * "按引用名去应用包里也没查到"四种情况——它们需要完全不同的修法。
     */
    private void logFocusIconResolution(Bundle pictures, String islandParam, String packageName,
                                        boolean dark) {
        if (!firstDiagnosis("focusIcon|" + dark)) return;
        String tickerReference = IslandPayloadParser.findTickerPictureReference(islandParam, dark);
        String islandReference = IslandPayloadParser.findPictureReference(islandParam, dark);
        StringBuilder keys = new StringBuilder();
        if (pictures != null) {
            for (String key : pictures.keySet()) {
                if (keys.length() > 0) keys.append(',');
                keys.append(key);
            }
        }
        Object islandValue = pictures == null || islandReference == null
                ? null : pictures.get(islandReference);
        String resourceName = IslandPayloadParser.drawableNameFromReference(islandReference);
        boolean drawableFound = false;
        if (resourceName != null && systemUiContext != null && !TextUtils.isEmpty(packageName)) {
            try {
                Resources resources = systemUiContext.getPackageManager()
                        .getResourcesForApplication(packageName);
                drawableFound = resources != null
                        && resources.getIdentifier(resourceName, "drawable", packageName) != 0;
            } catch (Throwable ignored) {
                drawableFound = false;
            }
        }
        debug("focus icon resolution dark=" + dark
                + " package=" + packageName
                + " islandRef=" + islandReference
                + " islandValue=" + (islandValue == null ? "absent" : islandValue.getClass().getSimpleName())
                + " islandDrawable=" + (resourceName == null ? "n/a"
                        : drawableFound ? "found:" + resourceName : "missing:" + resourceName)
                + " tickerRef=" + tickerReference
                + " picsKeys=[" + keys + "]");
    }

    private Icon applicationIcon(String packageName) {
        Context context = systemUiContext;
        if (context == null || TextUtils.isEmpty(packageName)) return null;
        try {
            Class<?> managerClass = FocusReflection.findClass(
                    "com.miui.systemui.graphics.AppIconsManager", classLoader);
            Class<?> interfaces = FocusReflection.findClass(
                    "com.miui.systemui.interfacesmanager.InterfacesImplManager", classLoader);
            if (managerClass != null && interfaces != null) {
                Object manager = FocusReflection.callStaticMethod(interfaces, "getImpl", managerClass);
                int userId = 0;
                try {
                    userId = ((Number) FocusReflection.callStaticMethod(
                            android.os.UserHandle.class, "myUserId")).intValue();
                } catch (Throwable ignored) { }
                Object value = FocusReflection.callMethod(manager, "getAppIconBitmap", userId, packageName);
                if (value instanceof Bitmap && !((Bitmap) value).isRecycled()) {
                    log("application icon source=systemui-theme package=" + packageName);
                    return Icon.createWithBitmap((Bitmap) value);
                }
            }
        } catch (Throwable throwable) {
            log("application icon themed pipeline unavailable package=" + packageName
                    + " reason=" + throwable.getClass().getSimpleName());
        }
        try {
            ApplicationInfo info = context.getPackageManager().getApplicationInfo(packageName, 0);
            Drawable drawable = info.loadIcon(context.getPackageManager());
            if (drawable == null) return null;
            int size = Math.max(1, Math.round(32f * context.getResources().getDisplayMetrics().density));
            Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            drawable.setBounds(0, 0, size, size);
            drawable.draw(new Canvas(bitmap));
            log("application icon source=package-manager package=" + packageName);
            return Icon.createWithBitmap(bitmap);
        } catch (PackageManager.NameNotFoundException exception) {
            log("application icon unavailable package=" + packageName);
            return null;
        } catch (Throwable throwable) {
            error("load application icon package=" + packageName, throwable);
            return null;
        }
    }

    private static Icon iconFromBundle(Bundle pictures, String reference) {
        if (pictures == null || TextUtils.isEmpty(reference)) return null;
        try {
            Parcelable value = pictures.getParcelable(reference);
            return value instanceof Icon ? (Icon) value : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("unused")
    private IslandText extractIslandContentLegacy(FocusData data) {
        if (data == null || TextUtils.isEmpty(data.islandParam)) return null;
        // A notification that already has focus data must use that data as-is.
        if (data.hasExplicitFocusData && !data.hasIslandParam) {
            log("island conversion skipped because explicit focus data already exists");
            return null;
        }
        try {
            JSONObject root = new JSONObject(data.islandParam);
            JSONObject v2 = root.optJSONObject("param_v2");
            if (v2 == null) v2 = root;

            // Older HyperOS focus payloads (notably SMS verification) use protocol 1.
            if (root.optInt("protocol", 3) == 1 || "verifyCode".equals(root.optString("scene"))) {
                String legacy = joinTexts(root, "protocol1", "title", "desc1", "desc2");
                if (!TextUtils.isEmpty(legacy)) {
                    log("island content source=protocol1:" + root.optString("scene", "legacy")
                            + " text=" + legacy);
                    return new IslandText(legacy, "protocol1:" + root.optString("scene", "legacy"));
                }
                return null;
            }

            JSONObject base = v2.optJSONObject("baseInfo");
            JSONObject highlight = v2.optJSONObject("highlightInfo");
            JSONObject highlightV3 = v2.optJSONObject("highlightInfoV3");
            JSONObject chat = v2.optJSONObject("chatInfo");
            JSONObject hint = v2.optJSONObject("hintInfo");

            String source = null;
            String result = joinTexts(base, "title", "subTitle", "specialTitle",
                    "extraTitle", "content", "subContent");
            if (base != null && !TextUtils.isEmpty(result)) {
                // Some HyperOS 3.0.5 builds drop BaseInfo.title while retaining
                // subTitle/content. The same primary title remains in the island
                // imageTextInfo payload, so restore it before displaying the focus text.
                String islandTitle = findPrimaryIslandTitle(v2.optJSONObject("param_island"));
                if (!TextUtils.isEmpty(islandTitle) && !result.startsWith(islandTitle)) {
                    result = joinText(islandTitle, result);
                    log("restored missing baseInfo title from param_island=" + islandTitle);
                }
                String islandExtra = findIslandText(v2.optJSONObject("param_island"));
                String hintExtra = joinTexts(hint, "hintInfo", "title", "content", "subContent");
                result = appendDistinctText(result, hintExtra);
                if (!TextUtils.isEmpty(hintExtra)) {
                    log("merged hintInfo content into baseInfo");
                }
                if (!TextUtils.isEmpty(islandExtra)) {
                    String merged = appendDistinctText(result, islandExtra);
                    if (!TextUtils.equals(result, merged)) {
                        result = merged;
                        log("merged additional param_island content into baseInfo");
                    }
                }
            }
            if (!TextUtils.isEmpty(result)) source = "baseInfo";
            if (TextUtils.isEmpty(result)) {
                result = joinTexts(highlight, "title", "content", "subContent");
                if (!TextUtils.isEmpty(result)) source = "highlightInfo";
            }
            if (TextUtils.isEmpty(result)) {
                result = joinTexts(highlightV3, "primaryText", "secondaryText", "highLightText",
                        "label");
                if (!TextUtils.isEmpty(result)) source = "highlightInfoV3";
            }
            if (TextUtils.isEmpty(result)) {
                result = joinTexts(chat, "title", "content");
                if (!TextUtils.isEmpty(result)) source = "chatInfo";
            }
            if (TextUtils.isEmpty(result)) {
                JSONObject iconText = v2.optJSONObject("iconTextInfo");
                result = joinCompact(firstText(iconText, "title"), firstText(iconText, "content"));
                result = joinCompact(result, firstText(iconText, "subContent"));
                if (!TextUtils.isEmpty(result)) source = "iconTextInfo";
            }
            if (TextUtils.isEmpty(result)) {
                result = joinTexts(v2.optJSONObject("animTextInfo"), "title", "content");
                if (!TextUtils.isEmpty(result)) source = "animTextInfo";
            }
            if (TextUtils.isEmpty(result)) {
                result = joinTexts(v2.optJSONObject("coverInfo"), "title", "content", "subContent");
                if (!TextUtils.isEmpty(result)) source = "coverInfo";
            }
            if (TextUtils.isEmpty(result)) {
                result = joinTexts(hint, "title", "subTitle", "content", "subContent");
                if (!TextUtils.isEmpty(result)) {
                    // aodTitle is the always-on-display label; merging it into focus text duplicated
                    // the title on real payloads. This legacy extractor is currently unused, but the
                    // trap is removed so wiring it back up cannot reintroduce that bug.
                    source = "hintInfo";
                }
            }
            if (TextUtils.isEmpty(result)) {
                JSONObject multiProgress = v2.optJSONObject("multiProgressInfo");
                result = progressText(multiProgress);
                if (!TextUtils.isEmpty(result)) source = "multiProgressInfo";
            }
            if (TextUtils.isEmpty(result)) {
                result = progressText(v2.optJSONObject("progressInfo"));
                if (!TextUtils.isEmpty(result)) source = "progressInfo";
            }
            if (TextUtils.isEmpty(result)) {
                result = joinTexts(v2.optJSONObject("stepInfo"), "title", "content", "subContent", "step");
                if (!TextUtils.isEmpty(result)) source = "stepInfo";
            }
            if (TextUtils.isEmpty(result)) {
                JSONObject island = v2.optJSONObject("param_island");
                result = findIslandText(island);
                if (!TextUtils.isEmpty(result)) source = "param_island";
            }
            if (TextUtils.isEmpty(result)) {
                result = cleanText(v2.optString("ticker", null));
                if (!TextUtils.isEmpty(result)) source = "ticker";
            }
            if (TextUtils.isEmpty(result) && v2 != root) {
                result = cleanText(root.optString("ticker", null));
                if (!TextUtils.isEmpty(result)) source = "custom.ticker";
            }
            if (TextUtils.isEmpty(result)) return null;
            log("island content source=" + source + " text=" + result);
            return new IslandText(result, source);
        } catch (Throwable t) {
            log("island param parse failed");
            return null;
        }
    }

    private String joinTexts(JSONObject object, String ignoredSource, String... keys) {
        if (object == null) return null;
        String result = null;
        for (String key : keys) result = joinText(result, firstText(object, key));
        return result;
    }

    private String progressText(JSONObject object) {
        if (object == null) return null;
        String result = joinText(firstText(object, "title", "content", "label"),
                percentageText(object));
        if (!TextUtils.isEmpty(result)) return result;
        JSONObject nested = object.optJSONObject("progressInfo");
        return nested == null ? null : joinText(firstText(nested, "title", "content", "label"),
                percentageText(nested));
    }

    private static String percentageText(JSONObject object) {
        if (object == null || !object.has("progress")) return null;
        Object value = object.opt("progress");
        if (value == null || value == JSONObject.NULL) return null;
        String text = cleanText(String.valueOf(value));
        return TextUtils.isEmpty(text) ? null : (text.endsWith("%") ? text : text + "%");
    }

    private static String sourceFor(JSONObject v2, String result) {
        if (v2.has("baseInfo")) return "baseInfo";
        if (v2.has("highlightInfo")) return "highlightInfo";
        if (v2.has("chatInfo")) return "chatInfo";
        if (v2.has("hintInfo")) return "hintInfo";
        if (v2.has("multiProgressInfo")) return "multiProgressInfo";
        if (v2.has("param_island")) return "param_island";
        return "ticker";
    }

    private String findIslandText(JSONObject island) {
        if (island == null) return null;
        String result = null;
        result = appendDistinctText(result, joinTexts(island, "param_island", "title", "content", "frontTitle"));

        JSONObject big = island.optJSONObject("bigIslandArea");
        JSONObject left = big == null ? null : big.optJSONObject("imageTextInfoLeft");
        JSONObject text = left == null ? null : firstObject(left, "textInfo", "miui.focus.paramtextInfo");
        String leftText = joinTexts(text, "imageTextInfoLeft", "frontTitle", "title", "content", "subContent");

        // BigIslandArea is explicitly a two-sided payload. The side separator is
        // reserved for the boundary between the left and right areas.
        JSONObject right = big == null ? null : big.optJSONObject("imageTextInfoRight");
        text = right == null ? null : firstObject(right, "textInfo", "miui.focus.paramtextInfo");
        String rightText = joinTexts(text, "imageTextInfoRight", "frontTitle", "title", "content", "subContent");
        String sideText = appendSideText(leftText, rightText);
        result = appendDistinctText(result, sideText);

        result = appendDistinctText(result,
                progressText(big == null ? null : firstObject(big,
                        "progressTextInfo", "fixedWidthDigitInfo", "sameWidthDigitInfo")));
        JSONObject small = island.optJSONObject("smallIslandArea");
        result = appendDistinctText(result,
                joinTexts(small, "smallIslandArea", "title", "content", "subContent"));
        return result;
    }

    private String appendSideText(String first, String second) {
        return appendDistinctText(first, second, currentSettings.sideSeparator);
    }

    private String appendDistinctText(String first, String second) {
        return appendDistinctText(first, second, currentSettings.generalSeparator);
    }

    private static String appendDistinctText(String first, String second, String separator) {
        first = cleanText(first);
        second = cleanText(second);
        if (TextUtils.isEmpty(second)) return first;
        if (TextUtils.isEmpty(first)) return second;
        if (first.equals(second) || first.contains(second)) return first;
        if (second.contains(first)) return second;
        return first + separator + second;
    }

    private static String findPrimaryIslandTitle(JSONObject island) {
        if (island == null) return null;
        JSONObject big = island.optJSONObject("bigIslandArea");
        JSONObject left = big == null ? null : big.optJSONObject("imageTextInfoLeft");
        JSONObject text = left == null ? null : firstObject(left, "textInfo", "miui.focus.paramtextInfo");
        return firstText(text, "title", "frontTitle", "content");
    }

    private static JSONObject firstObject(JSONObject object, String... keys) {
        if (object == null) return null;
        for (String key : keys) {
            JSONObject value = object.optJSONObject(key);
            if (value != null) return value;
        }
        return null;
    }

    private static String firstText(JSONObject object, String... keys) {
        if (object == null) return null;
        for (String key : keys) {
            String value = cleanText(object.optString(key, null));
            if (!TextUtils.isEmpty(value)) return value;
        }
        return null;
    }

    private String joinCompact(String first, String second) {
        first = cleanText(first);
        second = cleanText(second);
        if (TextUtils.isEmpty(first)) return second;
        if (TextUtils.isEmpty(second) || first.equals(second)) return first;
        return InputLimits.limitOutput(first + InputLimits.limitSeparator(currentSettings.generalSeparator) + second);
    }

    private String joinText(String first, String second) {
        first = cleanText(first);
        second = cleanText(second);
        if (TextUtils.isEmpty(first)) return second;
        if (TextUtils.isEmpty(second) || first.equals(second)) return first;
        return InputLimits.limitOutput(first + InputLimits.limitSeparator(currentSettings.generalSeparator) + second);
    }

    private static String cleanText(String value) {
        if (value == null) return null;
        value = InputLimits.limitOutput(value.trim());
        return value.length() == 0 ? null : value;
    }

    private boolean isFocusDisplayExpired(FocusData data) {
        return remainingDisplayMillis(data) == 0L;
    }

    /**
     * Milliseconds left in the user's display window, {@link Long#MAX_VALUE} when unlimited and 0
     * once it has passed. The window starts when FocusRestore actually shows the focus, so a
     * notification that already existed when the limit was configured is still shown once instead
     * of being filtered out forever. A new post time (new notification generation) starts a new
     * window; plain content updates do not extend the current one.
     */
    private long remainingDisplayMillis(FocusData data) {
        if (data == null || TextUtils.isEmpty(data.key)) return Long.MAX_VALUE;
        long limit = displayLimitMillis(currentSettings, data.packageName);
        if (limit == Long.MAX_VALUE) return limit;
        return focusDisplayWindows.remaining(data.key, displayGeneration(data), limit);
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
    private long displayGeneration(FocusData data) {
        if (data == null) return 0L;
        if (data.sbn != null) return data.sbn.getPostTime();
        Object sbn = notificationEntrySbn(entryForKey(data.key));
        return sbn instanceof StatusBarNotification ? ((StatusBarNotification) sbn).getPostTime() : 0L;
    }

    private void markFocusDisplayed(FocusData data) {
        if (data == null || displayLimitMillis(currentSettings, data.packageName) == Long.MAX_VALUE) return;
        if (focusDisplayWindows.displayed(data.key, displayGeneration(data), data.packageName)) {
            scheduleFocusExpiryCheck();
        }
    }

    private void scheduleFocusExpiryCheck() {
        HookSettings settings = currentSettings;
        long next = focusDisplayWindows.nextExpiryAfter(lastFocusExpiryCheck,
                pkg -> displayLimitMillis(settings, pkg));
        if (next == scheduledFocusExpiry) return;
        mainHandler.removeCallbacks(focusExpiryCheck);
        scheduledFocusExpiry = next;
        if (next != Long.MAX_VALUE) {
            mainHandler.postDelayed(focusExpiryCheck, Math.max(0L, next - SystemClock.elapsedRealtime()));
        }
    }

    private void updateFocusExpiry() {
        mainHandler.removeCallbacks(focusExpiryCheck);
        scheduledFocusExpiry = Long.MAX_VALUE;
        lastFocusExpiryCheck = SystemClock.elapsedRealtime();
        // 最近期限同时覆盖已让位、已手动切走的 Focus，通知列表没有新事件时也会自行更新。
        scheduleFocusExpiryCheck();
        if (os4Controller != null) {
            os4Controller.onDisplayLimitChanged();
        } else {
            Object controller = os3PromptControllerRef.get();
            if (controller != null) {
                try { FocusReflection.callMethod(controller, "updateVisibilityCore"); }
                catch (Throwable failure) { error("OS3 display expiry", failure); }
            }
        }
    }

    private void refreshExpiredFocusIcons() {
        try {
            if (expiredFocusIcons != null && expiredFocusIcons.refresh()) {
                debug("focus display expiry requested native notification list rebuild");
            }
        } catch (Throwable failure) {
            error("rebuild native notification icons after display expiry", failure);
        }
    }

    private long remainingDisplayMillis(Object entry) {
        return remainingDisplayMillis(inspectExpanded(notificationEntrySbn(entry)));
    }

    private String keyFromEntry(Object entry) {
        Object value = getField(entry, "key");
        if (value == null) value = getField(entry, "mKey");
        return stringValue(value);
    }

    private HyperOS4FocusController.DisplayItem createOS4DisplayItem(Object entry) {
        rememberNotificationEntry(entry);
        reloadSettings(false);
        Object expanded = notificationEntrySbn(entry);
        if (expanded == null) return null;
        FocusData data = inspectExpanded(expanded);
        if (data == null) return null;
        Object keyValue = getField(entry, "key");
        if (keyValue == null) keyValue = getField(entry, "mKey");
        String key = stringValue(keyValue);
        if (TextUtils.isEmpty(key)) return null;

        Notification notification = null;
        try {
            Object value = FocusReflection.callMethod(expanded, "getNotification");
            if (value instanceof Notification) notification = (Notification) value;
        } catch (Throwable t) {
            error("OS4 getNotification key=" + key, t);
        }
        PendingIntent contentIntent = notification == null ? null : notification.contentIntent;
        boolean constructedDevice = notification != null && notification.extras != null
                && notification.extras.getBoolean(DeviceNotificationFocusPoster.EXTRA_MODULE_MARKER, false);
        if (constructedDevice) debug("device stage=os4-candidate key=" + key
                + " isOriginalFocus=" + data.isOriginalFocus + " ticker=" + preview(data.ticker)
                + " expired=" + isFocusDisplayExpired(data)
                + " " + focusExtrasInventory(notification.extras));

        boolean hasNativeStatusBarContent = OS4FocusPriorityPolicy.hasNativeStatusBarContent(
                data.barRv != null || data.barNightRv != null,
                !TextUtils.isEmpty(data.ticker), data.hasIslandParam);
        log("OS4 classification key=" + key + " package=" + data.packageName
                + " originalFocusField=" + data.originalFocusField
                + " explicitFocus=" + data.explicitFocus
                + " isOriginalFocus=" + data.isOriginalFocus
                + " hasBarRemoteViews=" + (data.barRv != null || data.barNightRv != null)
                + " ticker=" + data.ticker
                + " hasIslandParam=" + data.hasIslandParam
                + " islandParam=" + data.islandParam
                + " nativeStatusBarContent=" + hasNativeStatusBarContent
                + " forcePackage=" + currentSettings.islandForcePackages.contains(data.packageName));
        if (data.mediaContent != null) {
            if (currentSettings.mediaFocusEnabled && !mediaFocusLifecycle.isEligible(data.key)) {
                activeMediaNotificationKeys.remove(data.key);
                debug("OS4 media candidate rejected key=" + data.key + " reason=native-media-selection");
                return null;
            }
            activeMediaNotificationKeys.add(data.key);
        } else {
            activeMediaNotificationKeys.remove(data.key);
        }
        if (currentSettings.mediaFocusEnabled && data.mediaContent != null
                && activeMediaNotificationKeys.contains(data.key)) {
                                     MediaFocusContent media = data.mediaContent;
            SelectedFocusIcon light = selectFocusIcon(notification, null, data.packageName, data.sbn, true);
            SelectedFocusIcon dark = selectDarkFocusIcon(notification, null, light);
            log("OS4 media candidate key=" + key + " package=" + data.packageName
                    + " playing=" + media.playing + " source=MediaStyle");
            return new HyperOS4FocusController.DisplayItem(entry, key, data.packageName,
                    media.assembleText(currentSettings.mediaBriefDisplay,
                            currentSettings.mediaBriefFields, systemUiContext),
                    "mediaStyle", null, null, contentIntent,
                    light == null ? null : light.icon, dark == null ? null : dark.icon,
                    light != null && light.tint, dark != null && dark.tint,
                    light != null && light.islandIcon, dark != null && dark.islandIcon,
                    90, FocusKind.MEDIA, light == null ? null : light.captureSample);
        }

        if (data.isOriginalFocus && hasNativeStatusBarContent) {
            boolean showOnStatusBar = false;
            try {
                Class<?> utils = FocusReflection.findClass(classLoader,
                        "com.android.systemui.statusbar.notification.utils.FocusUtils");
                Object result = FocusReflection.callStaticMethod(utils, "showOnStatusBar", expanded);
                showOnStatusBar = Boolean.TRUE.equals(result);
            } catch (Throwable t) {
                error("OS4 native showOnStatusBar key=" + key, t);
            }
            if (constructedDevice) debug("device stage=os4-gate key=" + key
                    + " showOnStatusBar=" + showOnStatusBar);
            if (!showOnStatusBar) {
                log("OS4 native Focus rejected by showOnStatusBar key=" + key
                        + " " + data.summary());
                return null;
            }
            SelectedFocusIcon focusIcon = selectFocusIcon(notification, data.islandParam, data.packageName,
                    data.sbn, true);
            SelectedFocusIcon focusIconDark = selectDarkFocusIcon(notification, data.islandParam, focusIcon);
            if (constructedDevice) debug("device stage=os4-icon key=" + key
                    + " light=" + (focusIcon == null ? "none" : focusIcon.source)
                    + " dark=" + (focusIconDark == null ? "none" : focusIconDark.source));
            log("OS4 native focus icon key=" + key + " light="
                    + (focusIcon == null ? "none" : focusIcon.source) + " dark="
                    + (focusIconDark == null ? "none" : focusIconDark.source));
            // The ROM's own bar RemoteViews carry the application's wording and cover the text this
            // module parses, which is why the pill showed the notification's own content instead of
            // the island sides and why the focus content mode had no effect on OS4 at all. For a
            // whitelisted package the user has said this app's island content should be the focus
            // text, so the parse wins here exactly as it does on the OS3 pill.
            // 白名单只改变转换优先级，不能绕过内容转换总开关；关闭时继续使用原生 Focus。
            IslandText whitelisted = currentSettings.islandForcePackages.contains(data.packageName)
                    && shouldConvert(data) ? extractIslandContent(data) : null;
            if (whitelisted != null && !TextUtils.isEmpty(whitelisted.text)) {
                log("OS4 whitelist parse wins over native content key=" + key
                        + " source=" + whitelisted.source + " text=" + preview(whitelisted.text));
                return bindOS4RuleCandidate(new HyperOS4FocusController.DisplayItem(entry, key, data.packageName,
                        whitelisted.text, "whitelistParsed:" + whitelisted.source, null, null,
                        contentIntent, focusIcon == null ? null : focusIcon.icon,
                        focusIconDark == null ? null : focusIconDark.icon,
                        focusIcon != null && focusIcon.tint,
                        focusIconDark != null && focusIconDark.tint,
                        focusIcon != null && focusIcon.islandIcon,
                        focusIconDark != null && focusIconDark.islandIcon,
                        OS4FocusPriorityPolicy.PRIORITY_ISLAND_WHITELIST,
                        constructedDevice ? FocusKind.DEVICE : FocusKind.NORMAL,
                        focusIcon == null ? null : focusIcon.captureSample), entry, data);
            }
            return new HyperOS4FocusController.DisplayItem(entry, key, data.packageName,
                    cleanText(data.ticker), "nativeFocus", data.barRv, data.barNightRv,
                    contentIntent, focusIcon == null ? null : focusIcon.icon,
                    focusIconDark == null ? null : focusIconDark.icon,
                    focusIcon != null && focusIcon.tint,
                    focusIconDark != null && focusIconDark.tint,
                    focusIcon != null && focusIcon.islandIcon,
                    focusIconDark != null && focusIconDark.islandIcon,
                    OS4FocusPriorityPolicy.PRIORITY_NATIVE_FOCUS,
                    constructedDevice ? FocusKind.DEVICE : FocusKind.NORMAL,
                    focusIcon == null ? null : focusIcon.captureSample);
        }

        // OS4 may mark an island notification as Focus before it has any native
        // status-bar content. Classify without mutating mIsFocusNotification.
        if (data.hasIslandParam && !hasNativeStatusBarContent) {
            data.isOriginalFocus = false;
        }
        if (!shouldConvert(data)) return null;
        IslandText islandText = displayIslandContent(data);
        if (islandText == null || TextUtils.isEmpty(islandText.text)) return null;
        int priority;
        String source;
        if (currentSettings.islandForcePackages.contains(data.packageName)) {
            priority = OS4FocusPriorityPolicy.PRIORITY_ISLAND_WHITELIST;
            source = "islandWhitelist:" + islandText.source;
        } else if (isSmsVerificationCode(data)) {
            priority = OS4FocusPriorityPolicy.PRIORITY_SMS_VERIFICATION;
            source = "smsVerification:" + islandText.source;
        } else {
            priority = OS4FocusPriorityPolicy.PRIORITY_ISLAND;
            source = "island:" + islandText.source;
        }
        SelectedFocusIcon focusIcon = selectFocusIcon(notification, data.islandParam,
                data.packageName, data.sbn, true);
        SelectedFocusIcon focusIconDark = selectDarkFocusIcon(notification, data.islandParam, focusIcon);
        log("OS4 island focus icon key=" + key + " light="
                + (focusIcon == null ? "none" : focusIcon.source) + " dark="
                + (focusIconDark == null ? "none" : focusIconDark.source));
        return bindOS4RuleCandidate(new HyperOS4FocusController.DisplayItem(entry, key, data.packageName,
                islandText.text, source, null, null, contentIntent,
                focusIcon == null ? null : focusIcon.icon,
                focusIconDark == null ? null : focusIconDark.icon,
                focusIcon != null && focusIcon.tint,
                focusIconDark != null && focusIconDark.tint,
                focusIcon != null && focusIcon.islandIcon,
                focusIconDark != null && focusIconDark.islandIcon, priority,
                constructedDevice ? FocusKind.DEVICE : FocusKind.NORMAL,
                focusIcon == null ? null : focusIcon.captureSample), entry, data);
    }

    private HyperOS4FocusController.DisplayItem bindOS4RuleCandidate(
            HyperOS4FocusController.DisplayItem item, Object entry, FocusData data) {
        if (!fullIslandRulesEnabled() || item == null || data == null || data.sbn == null || !shouldConvert(data)) return item;
        item.rulePayloadDigest = islandPayloadDigest(data.islandParam);
        IslandRuleSetLoader.Snapshot snapshot = islandRuleSnapshots == null ? null : islandRuleSnapshots.current();
        if (snapshot != null && snapshot.loaded) {
            item.ruleNotification = data.sbn;
            item.requestedRuleGeneration = snapshot.generation;
        }
        mainHandler.post(() -> scheduleIslandRuleText(entry, data, true, item.rulePayloadDigest));
        return item;
    }

    private FocusData inspectBean(Object bean) {
        if (bean == null) return null;
        try {
            Object expanded = getField(bean, "sbn");
            FocusData data = inspectExpanded(expanded);
            if (data == null) data = new FocusData();
            synchronized (originalBeanStates) {
                OriginalBeanState saved = originalBeanStates.get(bean);
                if (saved == null && expanded != null) {
                    WeakReference<Object> reference = promptCopyWriters.get(bean);
                    Object writer = reference == null ? null : reference.get();
                    if (writer != null && getField(writer, "sbn") == expanded) saved = originalBeanStates.get(writer);
                }
                // 模块写过的 Focus 标记不能在迟到回调或下一次绘制中反过来阻止自身转换。
                if (saved != null && !saved.nativeIconOnly && saved.expanded == expanded) {
                    data.isOriginalFocus = saved.originalFocus || data.hasExplicitFocusData;
                }
            }
            data.key = stringValue(getField(bean, "notifKey"));
            if (TextUtils.isEmpty(data.packageName)) data.packageName = packageFromKey(data.key);
            // FocusedNotifBean 可以持有包装对象。只认活动 Entry 对应的原通知引用，避免同 key 更新串代。
            if (data.notification != null && !TextUtils.isEmpty(data.key)) {
                Object live = notificationEntrySbn(entryForKey(data.key));
                if (live instanceof StatusBarNotification && live != data.sbn) {
                    StatusBarNotification current = (StatusBarNotification) live;
                    if (data.key.equals(current.getKey()) && current.getPackageName().equals(data.packageName)
                            && current.getNotification() == data.notification) data.sbn = current;
                }
            }
            data.content = stringValue(getField(bean, "content"));
            data.contentRv = asRemoteViews(getField(bean, "contentRemoteViews"));
            data.contentNightRv = asRemoteViews(getField(bean, "contentNightRemoteViews"));
            return data;
        } catch (Throwable t) {
            error("inspectBean", t);
            return null;
        }
    }

    private FocusData inspectExpanded(Object expanded) {
        if (expanded == null) return null;
        try {
            FocusData data = new FocusData();
            if (expanded instanceof StatusBarNotification) data.sbn = (StatusBarNotification) expanded;
            data.packageName = notificationPackageName(expanded);
            // Every key-based decision (the display window, the converted-key set, the click guards)
            // indexes by this. inspectBean reads it from the bean, but the expanded object is also
            // inspected directly, and the ROM's ExpandedNotification is not a StatusBarNotification —
            // so without this the key stayed empty and those decisions were silently inert.
            if (TextUtils.isEmpty(data.key)) {
                Object key = invokeNoArg(expanded, "getKey");
                if (key == null) key = getField(expanded, "key");
                if (key == null) key = getField(expanded, "mKey");
                data.key = stringValue(key);
            }
            boolean preMarked = preMarkedIslands.contains(expanded);
            boolean originalFocusField = getBooleanField(expanded, "mIsFocusNotification", false);
            data.originalFocusField = originalFocusField;
            data.isFocus = originalFocusField;

            Notification notification = null;
            try {
                notification = (Notification) FocusReflection.callMethod(expanded, "getNotification");
            } catch (Throwable ignored) {
                Object sbnNotification = invokeNoArg(expanded, "getNotification");
                if (sbnNotification instanceof Notification) notification = (Notification) sbnNotification;
            }

            data.notification = notification;
            data.mediaContent = MediaFocusContent.from(notification, data.packageName);
            if (data.mediaContent != null && !TextUtils.isEmpty(data.key)) {
                mediaNotificationKeys.add(data.key);
            }
            if (data.mediaContent != null && data.mediaContent.token != null) {
                MediaController controller = MediaFocusContent.controller(systemUiContext,
                        data.mediaContent.token);
                if (controller != null) {
                    data.mediaContent = data.mediaContent.withPlaybackState(controller);
                    if (firstDiagnosis("mediaController|" + data.key)) {
                        debug("media playback state read key=" + data.key
                                + " callback=not-registered; updates follow notification events");
                    }
                } else if (firstDiagnosis("mediaControllerUnavailable|" + data.key)) {
                    debug("media playback state unavailable key=" + data.key
                            + " callback=not-registered");
                }
            }
            if (notification == null || notification.extras == null) return data;
            Bundle extras = notification.extras;
            boolean explicitFocus = extras.getBoolean("miui.focus.isFocus", false);
            data.explicitFocus = explicitFocus;
            data.isFocus = data.isFocus || explicitFocus;
            // Shared key policy: some system apps publish the island schema under
            // miui.focus.param.custom instead of miui.focus.param.
            data.islandParam = FocusParamKeys.pick(extras::get);
            data.hasIslandParam = !TextUtils.isEmpty(data.islandParam);
            String diagnosisKey = data.sbn == null ? null : data.sbn.getKey();
            if (firstDiagnosis(diagnosisKey)) {
                debug("focus extras key=" + diagnosisKey + " package=" + data.packageName
                        + " " + FocusParamKeys.describe(extras::get) + " "
                        + focusExtrasInventory(extras));
            }
            data.ticker = extras.getString("miui.focus.ticker");
            data.mainRv = getRemoteViews(extras, "miui.focus.rv");
            data.mainNightRv = getRemoteViews(extras, "miui.focus.rvNight");
            data.barRv = getRemoteViews(extras, "miui.focus.rvBar");
            data.barNightRv = getRemoteViews(extras, "miui.focus.rvBarNight");
            data.hasMainRv = data.mainRv != null || data.mainNightRv != null;
            data.hasBarRv = data.barRv != null || data.barNightRv != null;
            boolean hasTicker = !TextUtils.isEmpty(data.ticker);
            data.hasExplicitFocusData = FocusPriorityPolicy.hasExplicitFocusData(
                    explicitFocus, data.hasMainRv, data.hasBarRv, hasTicker, data.hasIslandParam);
            data.isOriginalFocus = FocusPriorityPolicy.isOriginalFocus(
                    originalFocusField, explicitFocus, data.hasMainRv, data.hasBarRv,
                    hasTicker, data.hasIslandParam);
            if (preMarked) data.isOriginalFocus = false;
            return data;
        } catch (Throwable t) {
            error("inspectExpanded", t);
            return null;
        }
    }

    private static String notificationPackageName(Object expanded) {
        try {
            Object value = invokeNoArg(expanded, "getPackageName");
            if (value != null) return String.valueOf(value);
        } catch (Throwable ignored) {
        }
        try {
            Object sbn = getField(expanded, "mSbn");
            if (sbn == null) sbn = getField(expanded, "sbn");
            if (sbn != null) {
                Object value = invokeNoArg(sbn, "getPackageName");
                if (value != null) return String.valueOf(value);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String packageFromKey(String key) {
        if (TextUtils.isEmpty(key)) return null;
        String[] parts = key.split("\\|", 5);
        return parts.length > 1 && parts[1].length() > 0 ? parts[1] : null;
    }

    private static RemoteViews getRemoteViews(Bundle extras, String key) {
        try {
            Parcelable value = extras.getParcelable(key);
            return value instanceof RemoteViews ? (RemoteViews) value : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static RemoteViews asRemoteViews(Object value) {
        return value instanceof RemoteViews ? (RemoteViews) value : null;
    }

    private static Object getField(Object target, String name) {
        if (target == null) return null;
        try {
            return FocusReflection.getObjectField(target, name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void clearPreMark(Object expanded, boolean restoreOriginal) {
        if (expanded == null) return;
        Boolean original = preMarkedOriginalFocus.remove(expanded);
        preMarkedIslands.remove(expanded);
        if (restoreOriginal && original != null) {
            try {
                FocusReflection.setBooleanField(expanded, "mIsFocusNotification", original);
            } catch (Throwable t) {
                error("restorePreMarkedFocus", t);
            }
        }
    }

    private static boolean getBooleanField(Object target, String name, boolean fallback) {
        if (target == null) return fallback;
        try {
            return FocusReflection.getBooleanField(target, name);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static Object invokeNoArg(Object target, String method) throws Exception {
        Method value = target.getClass().getMethod(method);
        value.setAccessible(true);
        return value.invoke(target);
    }

    private static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static void log(String value) {
        Log.i(TAG, value);
        FocusHookBridge.log(TAG + ": " + value);
    }

    /**
     * Verbose diagnostics for debug builds only, so release logging keeps its previous volume.
     * The {@code DIAG} marker keeps these greppable in a captured logcat or LSPosed log.
     */
    private static void debug(String value) {
        if (!VERBOSE_LOG) return;
        Log.i(TAG, "DIAG " + value);
        FocusHookBridge.log(TAG + ": DIAG " + value);
    }

    /**
     * Bounded single-line preview with an ASCII-escaped copy for non-ASCII text; see
     * {@link DebugText#preview(String)} for why the escaped form matters in captured logs.
     */
    private static String preview(String value) {
        return DebugText.preview(value);
    }

    /**
     * Every {@code miui.focus.*} extras key with its value kind, so a missing or mistyped key is
     * visible directly instead of being inferred from a later failure.
     */
    private static String focusExtrasInventory(Bundle extras) {
        if (extras == null) return "focusExtras=none";
        StringBuilder text = new StringBuilder("focusExtras=[");
        int count = 0;
        for (String name : extras.keySet()) {
            if (name == null || !name.startsWith("miui.focus.")) continue;
            if (count > 0) text.append(',');
            if (++count > 24) { text.append(",..."); break; }
            Object value = extras.get(name);
            text.append(name).append(':');
            if (value == null) text.append("null");
            else if (value instanceof String) text.append(((String) value).trim().length());
            else if (value instanceof Bundle) text.append("Bundle(").append(((Bundle) value).keySet().size()).append(')');
            else text.append(value.getClass().getSimpleName());
        }
        return text.append(']').toString();
    }

    /**
     * True only the first time a notification key is diagnosed. {@code inspectExpanded} runs on
     * every layout pass, so an unguarded inventory line would flood the log and hide the signal.
     */
    private boolean firstDiagnosis(String key) {
        if (key == null) return false;
        synchronized (diagnosedExtrasKeys) {
            if (!diagnosedExtrasKeys.add(key)) return false;
            while (diagnosedExtrasKeys.size() > MAX_DIAGNOSED_KEYS) {
                Iterator<String> oldest = diagnosedExtrasKeys.iterator();
                oldest.next();
                oldest.remove();
            }
            return true;
        }
    }

    private static void error(String stage, Throwable t) {
        Log.e(TAG, stage, t);
        FocusHookBridge.log(TAG + " ERROR " + stage + ": " + Log.getStackTraceString(t));
    }

    private static final class OriginalWidthState {
        int maxWidth;
        int layoutWidth;
        boolean hasLayoutParams;
        int lastAppliedWidth;

        OriginalWidthState(int maxWidth, int layoutWidth, boolean hasLayoutParams,
                           int lastAppliedWidth) {
            this.maxWidth = maxWidth;
            this.layoutWidth = layoutWidth;
            this.hasLayoutParams = hasLayoutParams;
            this.lastAppliedWidth = lastAppliedWidth;
        }
    }

    private static final class ParentWidthState {
        int originalWidth;
        int lastAppliedWidth;

        ParentWidthState(int originalWidth, int lastAppliedWidth) {
            this.originalWidth = originalWidth;
            this.lastAppliedWidth = lastAppliedWidth;
        }
    }

    private static final class OriginalBeanState {
        final Object expanded;
        final boolean originalFocus;
        String originalContent;
        String lastConvertedContent;
        Object originalIcon;
        Object originalIconDark;
        Object originalDrawable;
        Object originalDrawableDark;
        Object lastConvertedIcon;
        Object lastConvertedIconDark;
        Object lastConvertedDrawable;
        Object lastConvertedDrawableDark;
        boolean patchedIcon;
        boolean patchedIconDark;
        boolean patchedDrawable;
        boolean patchedDrawableDark;
        boolean nativeIconOnly;

        OriginalBeanState(Object expanded, boolean originalFocus, String originalContent,
                          Object originalIcon, Object originalIconDark,
                          Object originalDrawable, Object originalDrawableDark) {
            this.expanded = expanded;
            this.originalFocus = originalFocus;
            this.originalContent = originalContent;
            this.originalIcon = originalIcon;
            this.originalIconDark = originalIconDark;
            this.originalDrawable = originalDrawable;
            this.originalDrawableDark = originalDrawableDark;
        }
    }

    private static final class SelectedFocusIcon {
        final Icon icon;
        boolean tint;
        final boolean islandIcon;
        final String source;
        String captureSample;

        SelectedFocusIcon(Icon icon, boolean tint, boolean islandIcon, String source) {
            this.icon = icon;
            this.tint = tint;
            this.islandIcon = islandIcon;
            this.source = source;
        }
    }

    static final class RuleTextCacheEntry {
        final Object identityToken;
        final String payloadDigest;
        final IslandRuleSetLoader.Snapshot snapshot;
        final String text;

        RuleTextCacheEntry(Object identityToken, String payloadDigest,
                IslandRuleSetLoader.Snapshot snapshot, String text) {
            this.identityToken = identityToken;
            this.payloadDigest = payloadDigest;
            this.snapshot = snapshot;
            this.text = text;
        }

        boolean matches(Object boundSbn, Object liveSbn, IslandRuleSetLoader.Snapshot current, String digest) {
            return boundSbn == identityToken && liveSbn == identityToken && snapshot == current
                    && payloadDigest.equals(digest);
        }
    }

    private static final class RuleRequestState {
        final String key;
        final Object owner;
        final Object identityToken;
        final long notificationGeneration;
        final StatusBarNotification sbn;
        final Object beanSource;
        final String packageName;
        final String payloadDigest;
        final IslandRuleSetLoader.Snapshot snapshot;
        final long snapshotGeneration;
        final boolean os4;

        RuleRequestState(String key, Object owner, Object identityToken, long notificationGeneration,
                StatusBarNotification sbn, String packageName, String payloadDigest,
                IslandRuleSetLoader.Snapshot snapshot, boolean os4) {
            this.key = key;
            this.owner = owner;
            this.identityToken = identityToken;
            this.notificationGeneration = notificationGeneration;
            this.beanSource = os4 ? null : getField(owner, "sbn");
            this.sbn = sbn;
            this.packageName = packageName;
            this.payloadDigest = payloadDigest;
            this.snapshot = snapshot;
            this.snapshotGeneration = snapshot.generation;
            this.os4 = os4;
        }

        boolean sameAs(RuleRequestState other) {
            return other != null && owner == other.owner && beanSource == other.beanSource && identityToken == other.identityToken
                    && notificationGeneration == other.notificationGeneration && os4 == other.os4
                    && snapshot == other.snapshot && key.equals(other.key)
                    && payloadDigest.equals(other.payloadDigest);
        }
    }

    private static final class IslandText {
        final String text;
        final String source;

        IslandText(String text, String source) {
            this.text = text;
            this.source = source;
        }
    }

    /** 缓存已写入提示视图的原始文本、实际显示的字符序列及当时的彩色字体状态。 */
    static final class AppliedIslandText {
        final String raw;
        final CharSequence rendered;
        final boolean rich;
        private final boolean fromRule;

        AppliedIslandText(String raw, CharSequence rendered, boolean rich, boolean fromRule) {
            this.raw = raw;
            this.rendered = rendered;
            this.rich = rich;
            this.fromRule = fromRule;
        }

        boolean canReuse(String beanContent, String currentRuleText) {
            // ROM 的视图副本可以保留旧 content；规则到达、撤回及切模式都按当前来源重新绑定。
            return currentRuleText != null ? fromRule && raw.equals(currentRuleText)
                    : !fromRule && raw.equals(beanContent);
        }
    }

    private static final class FocusData {
        boolean isFocus;
        boolean originalFocusField;
        boolean explicitFocus;
        boolean isOriginalFocus;
        boolean hasMainRv;
        boolean hasBarRv;
        boolean hasIslandParam;
        boolean hasExplicitFocusData;
        String islandParam;
        String key;
        String packageName;
        String ticker;
        String content;
        RemoteViews mainRv;
        RemoteViews mainNightRv;
        RemoteViews barRv;
        RemoteViews barNightRv;
        RemoteViews contentRv;
        RemoteViews contentNightRv;
        Notification notification;
        StatusBarNotification sbn;
        MediaFocusContent mediaContent;

        boolean hasDisplayContent() {
            return hasMainRv || hasBarRv || !TextUtils.isEmpty(ticker)
                    || !TextUtils.isEmpty(content) || contentRv != null;
        }

        String summary() {
            return "key=" + key
                    + " focus=" + isFocus
                    + " ticker=" + !TextUtils.isEmpty(ticker)
                    + " content=" + !TextUtils.isEmpty(content)
                    + " rv=" + (mainRv != null)
                    + " rvNight=" + (mainNightRv != null)
                    + " rvBar=" + (barRv != null)
                    + " rvBarNight=" + (barNightRv != null)
                    + " islandParam=" + hasIslandParam
                    + " contentRv=" + (contentRv != null)
                    + " contentNightRv=" + (contentNightRv != null);
        }
    }
}
