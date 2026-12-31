/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.app.Application;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.graphics.drawable.Icon;
import android.graphics.Rect;
import android.media.session.MediaController;
import android.os.Bundle;
import android.os.Handler;
import android.os.Parcelable;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.view.View;
import android.widget.RemoteViews;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.WeakHashMap;

import org.json.JSONObject;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

import io.github.imkani.focusrestore.FocusIconResolver.SelectedFocusIcon;
import io.github.imkani.focusrestore.IslandRuleTextCoordinator.IslandText;

import static io.github.imkani.focusrestore.FocusHookDiagnostics.debug;
import static io.github.imkani.focusrestore.FocusHookDiagnostics.error;
import static io.github.imkani.focusrestore.FocusHookDiagnostics.focusExtrasInventory;
import static io.github.imkani.focusrestore.FocusHookDiagnostics.log;
import static io.github.imkani.focusrestore.DebugText.preview;
import static io.github.imkani.focusrestore.FocusHookDiagnostics.TAG;
import static io.github.imkani.focusrestore.FocusHookDiagnostics.VERBOSE_LOG;
import static io.github.imkani.focusrestore.FocusIconResolver.isConstructedDevice;
import static io.github.imkani.focusrestore.FocusReflection.booleanFieldOr;
import static io.github.imkani.focusrestore.FocusReflection.fieldOrNull;
import static io.github.imkani.focusrestore.FocusReflection.invokeNoArg;
import static io.github.imkani.focusrestore.FocusReflection.stringValue;

/**
 * libxposed/api 102.0.0 (Apache-2.0) entry using XposedModule.onPackageLoaded and
 * PackageLoadedParam. Framework lifecycle and class-loader contract:
 * https://libxposed.github.io/api/io/github/libxposed/api/XposedModuleInterface.PackageLoadedParam.html
 */
public final class FocusRestoreHook extends XposedModule {
    private static final String SYSTEM_UI = "com.android.systemui";

    /**
     * Notification keys whose focus prompt this module has already forced visible once. Forcing
     * {@code shouldShow} on every false leaves a stale icon after the user clicks the prompt, so the
     * override is deliberately one-shot: it pushes the converted notification onto the status bar and
     * then hands the prompt lifecycle back to HyperOS.
     */
    private final Set<String> forcedShouldShowKeys = Collections.synchronizedSet(new LinkedHashSet<>());
    private static final int MAX_FORCED_SHOULD_SHOW_KEYS = 64;

    private static final Set<ClassLoader> INSTALLED_CLASS_LOADERS =
            Collections.newSetFromMap(new WeakHashMap<ClassLoader, Boolean>());
    private static final Object INSTALL_LOCK = new Object();
    private static final ExecutorService SETTINGS_EXECUTOR =
            Executors.newSingleThreadExecutor(command -> {
                Thread thread = new Thread(command, TAG + "-settings");
                thread.setDaemon(true);
                return thread;
            });

    private final HookSettingsCoordinator settingsCoordinator = new HookSettingsCoordinator(this,
            SETTINGS_EXECUTOR, () -> this.systemUiContext, context -> this.systemUiContext = context,
            () -> this.modeHooksInstalled ? this.installedHookMode : 0, this::onSettingsChanged,
            this::onSettingsRead);

    private final FocusHookDiagnostics diagnostics = new FocusHookDiagnostics();
    private final NotificationEntryIndex entryIndex = new NotificationEntryIndex(this::onNotificationEntryChanged);

    private final FocusExpiryCoordinator expiry = new FocusExpiryCoordinator(
            settingsCoordinator::current, () -> this.mainHandler, entryIndex, this::onDisplayLimitChanged);

    private ClassLoader classLoader;
    /** Island view blocking is installed per plugin loader and re-armed when the plugin unloads. */
    private volatile boolean islandViewsBlocked;
    private volatile int islandControllerAddHooks;
    private SuppressedIslandLifecycle suppressedIslandLifecycle;
    private IslandCapabilityPublication islandCapabilityPublication;
    private volatile Context systemUiContext;
    private final HookInstaller hookInstaller = new HookInstaller();
    private boolean modeCommonHooksInstalled;
    private boolean modeHooksInstalled;
    private int installedHookMode;
    private HyperOS4FocusController os4Controller;
    private Handler mainHandler;
    private final FocusIconResolver iconResolver = new FocusIconResolver(
            () -> classLoader, () -> systemUiContext, settingsCoordinator::current,
            new FocusIconResolver.Diagnostics() {
                @Override public boolean firstDiagnosis(String key) {
                    return FocusRestoreHook.this.diagnostics.firstDiagnosis(key);
                }
                @Override public void log(String message) { FocusHookDiagnostics.log(message); }
                @Override public void debug(String message) { FocusHookDiagnostics.debug(message); }
                @Override public void error(String stage, Throwable failure) {
                    FocusHookDiagnostics.error(stage, failure);
                }
            });
    private final IslandRuleTextCoordinator rules = new IslandRuleTextCoordinator(settingsCoordinator,
            () -> this.mainHandler, () -> this.os4Controller, diagnostics, entryIndex, expiry,
            this::entryAllowed, key -> this.media.isActive(key), this::shouldConvert,
            bean -> this.beans.inspectBean(bean),
            this::onRuleSnapshotChanged, () -> this.promptBinding.refreshConvertedPromptTexts());

    private final OS3MarqueeController marquee = new OS3MarqueeController(this, settingsCoordinator::current,
            () -> this.mainHandler, expiry, entryIndex, diagnostics, bean -> this.beans.inspectBean(bean),
            prompt -> this.promptBinding.marqueeTextSource(prompt),
            rules::fullIslandRulesEnabled, () -> this.promptBinding.promptViewsSnapshot());

    private final DeviceFocusHooks deviceFocus = new DeviceFocusHooks(new DeviceFocusHooks.Environment() {
        @Override public ClassLoader loader() { return classLoader; }
        @Override public Context context() { return systemUiContext; }
        @Override public Handler handler() { return mainHandler; }
        @Override public int mode() { return installedHookMode; }
        @Override public boolean ready() { return modeHooksInstalled; }
    }, hookInstaller, this, iconResolver, diagnostics, expiry, entryIndex, bean -> this.beans.inspectBean(bean),
            () -> this.os3PromptControllerRef.get(), this::entryAllowed, marquee::scheduleFocusPromptTextDump);

    private final OS3PromptLayout promptLayout = new OS3PromptLayout(settingsCoordinator);

    private final OS3BeanBinding beans = new OS3BeanBinding(settingsCoordinator, diagnostics, iconResolver,
            rules, entryIndex, () -> this.systemUiContext, this::inspectExpanded, this::shouldConvert,
            key -> this.media.isActive(key), key -> this.actions.rememberConvertedNotificationKey(key));

    private final FocusActionRouter actions = new FocusActionRouter(this, hookInstaller, settingsCoordinator,
            entryIndex, () -> this.promptBinding, beans, promptLayout, () -> this.classLoader, () -> this.systemUiContext,
            () -> this.mainHandler, () -> this.installedHookMode, this::inspectExpanded, this::entryAllowed,
            data -> this.media.isMediaFocus(data), (key, anchor) -> this.media.openMediaCast(key, anchor));

    private final OS3PromptBinding promptBinding = new OS3PromptBinding(hookInstaller, beans, settingsCoordinator,
            diagnostics, iconResolver, expiry, rules, marquee, () -> this.classLoader,
            () -> this.systemUiContext, () -> this.mainHandler, () -> this.installedHookMode,
            this::shouldConvert, key -> this.media.isActive(key),
            promptLayout::applyTextWidth, actions::promptLongPressGesture,
            this::scheduleOS3DisplayCommit, () -> this.clockController.scheduleOS3ClockRefresh());

    private final OS3ClockController clockController = new OS3ClockController(hookInstaller,
            settingsCoordinator, () -> this.mainHandler, () -> this.os3PromptControllerRef.get(),
            beans, data -> this.media.isMediaFocus(data));

    private final MediaFocusCoordinator media = new MediaFocusCoordinator(hookInstaller, settingsCoordinator,
            entryIndex, beans, () -> this.classLoader, () -> this.systemUiContext, () -> this.mainHandler,
            () -> this.installedHookMode, () -> this.os4Controller, actions::currentBanner,
            () -> this.os3PromptControllerRef.get(), () -> this.os3PromptControllerClass,
            owner -> this.os3PromptControllerRef = new WeakReference<>(owner),
            type -> this.os3PromptControllerClass = type, this::inspectExpanded, OS3SwipeCoordinator::currentPromptBeanMap);

    private final OS3SwipeCoordinator swipe = new OS3SwipeCoordinator(settingsCoordinator, beans, promptBinding,
            clockController, expiry, media, entryIndex, actions, this::entryAllowed);

    private RomFocusVisibility visibilityPolicy;
    private final android.os.IBinder loadedProcessToken = new android.os.Binder();
    private String lastLoadedReport;
    private android.database.ContentObserver loadedStatusRequests;
    /** Latest OS3 prompt controller, used to actively remove a dismissed media Focus bean. */
    private volatile WeakReference<Object> os3PromptControllerRef = new WeakReference<>(null);
    private volatile Class<?> os3PromptControllerClass;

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
        // 入口还没有 Context。只监听 attach，在宿主初始化前确认旧包不在，再接入功能。
        hookApplicationAttach();
    }

    private void installStartupHooks() {
        FocusHookDiagnostics.log("entry loaded in " + SYSTEM_UI + "/" + Application.getProcessName()
                + " module=" + BuildConfig.APPLICATION_ID
                + " version=" + BuildConfig.VERSION_NAME + " code=" + BuildConfig.VERSION_CODE
                + " debug=" + BuildConfig.DEBUG + " pid=" + android.os.Process.myPid()
                + " bannerEngine=native-template-v1");
        // ROM 会把本地 FEATURE_DYNAMIC_ISLAND 写成全局属性；先记录未经模块覆盖的原生能力。
        islandCapabilityPublication = new IslandCapabilityPublication(new IslandCapabilityPublication.Host() {
            @Override public boolean localSuppression() {
                return !BuildConfig.DEBUG || settingsCoordinator.current().disableIslandProperty || settingsCoordinator.current().disableIslandFeatureCache;
            }
            @Override public void debug(String message) { FocusHookDiagnostics.debug(message); }
            @Override public void error(String stage, Throwable failure) { FocusHookDiagnostics.error(stage, failure); }
        });
        islandCapabilityPublication.install(classLoader);
        hookDynamicIslandSystemProperty();
        disableDynamicIslandFeatureCache();
        actions.hookNativeBannerPlugin(this::blockDynamicIslandViews, deviceFocus::cancelPoster, () -> {
            islandViewsBlocked = false;
            islandControllerAddHooks = 0;
        });
        NativeBannerMaterial.install(classLoader);
        if (!io.github.imkani.focusrestore.BuildConfig.DEBUG
                || settingsCoordinator.current().disableIslandFeatureCache) {
            deviceFocus.hideDisplayCutoutPainting();
            deviceFocus.hideStrongToastMask();
            deviceFocus.hookDeviceNotificationConversion();
            if (BuildConfig.DEBUG) deviceFocus.hookStatusBarTreeDump();
        }
        FocusHookDiagnostics.log("loading in " + SYSTEM_UI + "/" + Application.getProcessName()
                + " awaiting persisted hook mode; default=OS"
                + FocusRestoreSettings.DEFAULT_HOOK_MODE);
    }

    private void logCapabilities(int hookMode) {
        Class<?> focusUtils = FocusReflection.findClass(classLoader,
                "com.android.systemui.statusbar.notification.utils.FocusUtils");
        if (hookMode == FocusRestoreSettings.HOOK_MODE_OS4) {
            Class<?> pipeline = FocusReflection.findClass(classLoader,
                    "com.android.systemui.statusbar.notification.collection.NotifPipeline");
            Class<?> statusBar = FocusReflection.findClass(classLoader,
                    "com.android.systemui.statusbar.phone.MiuiPhoneStatusBarView");
            FocusHookDiagnostics.log("capabilities configuredMode=OS4 installedMode=OS4 "
                    + FocusReflection.capability(focusUtils, "showOnStatusBar")
                    + " " + FocusReflection.capability(pipeline, "addCollectionListener")
                    + " " + FocusReflection.capability(statusBar, "onFinishInflate"));
            return;
        }
        Class<?> promptView = FocusReflection.findClass(classLoader,
                "com.android.systemui.statusbar.phone.FocusedNotifPromptView");
        Class<?> focusedText = FocusReflection.findClass(classLoader,
                "com.android.systemui.statusbar.widget.FocusedTextView");
        FocusHookDiagnostics.log("capabilities configuredMode=OS3 installedMode=OS3 "
                + FocusReflection.capability(focusUtils, "showOnStatusBar")
                + " " + FocusReflection.capability(promptView, "setData")
                + " " + FocusReflection.capability(promptView, "onFocusNotifPromptClicked")
                + " " + FocusReflection.capability(focusedText, "startMarqueeLocal"));
    }

    private synchronized void installConfiguredModeHooks() {
        if (modeHooksInstalled) {
            FocusHookDiagnostics.log("mode hooks already installed installedMode=OS" + installedHookMode
                    + " configuredMode=OS" + settingsCoordinator.current().hookMode);
            return;
        }
        // 选定模式与安装就绪分开；部分安装重试仍沿用首次模式，不重装已成功的句柄。
        if (installedHookMode == 0) {
            HookSettings initial = settingsCoordinator.current();
            installedHookMode = initial.hookMode;
            // 两条材质流在 SystemUI 启动时订阅，随首次模式一并确定，避免重试或设置刷新时只改一侧。
            if (installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4 && initial.classicNotificationGlass) {
                ClassicNotificationGlass.install(classLoader);
            }
        }
        NativeFocusAppearance.setInstalledHookMode(installedHookMode);
        if (systemUiContext == null) {
            FocusHookDiagnostics.log("mode installation deferred: SystemUI context unavailable");
            return;
        }
        if (installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4) {
            NativeHunGlassParameterCapture.install(classLoader);
        }
        installVisibilityPolicy();
        entryIndex.install(classLoader, hookInstaller);
        expiry.installExpiredFocusIcons(classLoader, hookInstaller,
                installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4);
        FocusHookDiagnostics.log("installing configuredMode=OS" + installedHookMode
                + " settings=" + settingsCoordinator.current().describe());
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
        installModeCommonHooks();
        modeHooksInstalled = installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4
                ? os4Controller != null && os4Controller.isInstalled()
                : hookInstaller.has("com.android.systemui.statusbar.notification.utils.FocusUtils", "showOnStatusBar")
                && hookInstaller.has("com.android.systemui.statusbar.phone.FocusedNotifPromptController", "shouldShow")
                && hookInstaller.has("com.android.systemui.statusbar.phone.FocusedNotifPromptView", "setData");
        if (modeHooksInstalled) settingsCoordinator.cancelDeferredSettingsLoad();
        FocusHookDiagnostics.log("mode installation ready=" + modeHooksInstalled + " installedMode=OS" + installedHookMode
                + " handles=" + hookInstaller.count() + " failures=" + hookInstaller.failedCount()
                + " detail=" + hookInstaller.failures());
        reportLoadedStatus();
    }

    private void installVisibilityPolicy() {
        if (visibilityPolicy != null) return;
        loadedStatusRequests = new android.database.ContentObserver(mainHandler) {
            @Override public void onChange(boolean selfChange) {
                SETTINGS_EXECUTOR.execute(() -> {
                    synchronized (FocusRestoreHook.this) { lastLoadedReport = null; }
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
            @Override public void log(String message) { FocusHookDiagnostics.debug(message); }
            @Override public void error(String stage, Throwable failure) {
                FocusHookDiagnostics.error(stage, failure);
            }
        });
        visibilityPolicy.install();
    }

    private void onDisplayLimitChanged() {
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

    private void installModeCommonHooks() {
        if (modeCommonHooksInstalled) return;
        try {
            FocusQueueAccessibility.install(hookInstaller, view -> installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4
                    ? (os4Controller == null ? null : os4Controller.captureAccessibility(view))
                    : swipe.captureOS3Accessibility(view));
        } catch (Throwable failure) { error("queue accessibility installation", failure); }
        FocusSwipeTouchHandler.install(classLoader, (root, bounds) ->
                installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4
                        ? (os4Controller == null ? null : os4Controller.captureSwipe(root, bounds))
                        : swipe.captureOS3Swipe(root, bounds), promptLayout::focusTouchWidthPx, new FocusSwipeTouchHandler.Logger() {
            @Override public void log(String message) { FocusHookDiagnostics.log(message); }
            @Override public void error(String stage, Throwable failure) {
                FocusHookDiagnostics.error(stage, failure);
            }
        });
        new FocusScrollToTopGuard(this::isVisibleFocusRegion, new FocusScrollToTopGuard.Logger() {
            @Override public void log(String message) { FocusHookDiagnostics.log(message); }
            @Override public void error(String stage, Throwable error) {
                FocusHookDiagnostics.error(stage, error);
            }
        }).install(classLoader, installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4);
        modeCommonHooksInstalled = true;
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
        String signature = installedHookMode + ":" + modeHooksInstalled + ":" + handles + ":" + failures + ":" + settingsCoordinator.generation() + ":" + privacyReady + ":" + chipsReady;
        if (signature.equals(lastLoadedReport)) return;
        if (BuildConfig.DEBUG && failures > 0 && diagnostics.firstDiagnosis("install-summary|" + installedHookMode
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
        report.putLong("config_generation", settingsCoordinator.generation());
        try {
            context.getContentResolver().call(SettingsProvider.URI, RuntimeStatus.REPORT, null, report);
            lastLoadedReport = signature;
        } catch (Throwable failure) { error("publish loaded status", failure); }
    }

    private boolean entryAllowed(Object entry) {
        return visibilityPolicy != null && visibilityPolicy.blocked(entry) == null;
    }

    private void onVisibilityPolicyChanged() {
        SETTINGS_EXECUTOR.execute(this::reportLoadedStatus);
        FocusBannerController banner = actions.currentBanner();
        if (banner != null) banner.dismiss("visibility-policy-changed");
        if (os4Controller != null) {
            os4Controller.onVisibilityPolicyChanged();
            if (mainHandler != null) mainHandler.post(() -> {
                rules.clearIslandRuleOverrides();
                os4Controller.refreshCurrentItems("rule-visibility-policy");
            });
        } else if (installedHookMode == FocusRestoreSettings.HOOK_MODE_OS3 && mainHandler != null) {
            mainHandler.post(() -> {
                rules.clearIslandRuleOverrides();
                for (View prompt : promptBinding.promptViewsSnapshot()) {
                    Object bean = fieldOrNull(prompt, "mData");
                    FocusData data = beans.inspectBean(bean);
                    beans.restoreOriginalBean(bean, data, "rule-visibility-policy");
                    beans.patchBean(bean, "rule-visibility-policy");
                }
                promptBinding.refreshConvertedPromptTexts();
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
                HookSettings settings = settingsCoordinator.current();
                return SuppressedIslandPolicy.active(
                        installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4, BuildConfig.DEBUG,
                        settings.disableIslandProperty, settings.disableIslandFeatureCache,
                        islandViewsBlocked, islandControllerAddHooks);
            }
            @Override public void debug(String message) { FocusHookDiagnostics.debug(message); }
            @Override public void error(String stage, Throwable failure) {
                FocusHookDiagnostics.error(stage, failure);
            }
        });
        suppressedIslandLifecycle.install(classLoader, systemUiContext, mainHandler);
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
            synchronized (FocusRestoreHook.this) {
                if (modeHooksInstalled) return;
                FocusHookDiagnostics.log("installing configured mode hooks after a successful settings read");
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
        return promptBinding.isVisibleFocusRegion(x, y, displayId);
    }

    private IslandCaptureOs3Source os3CaptureSource;
    private boolean os3CaptureInstalled;
    private void onRuleSnapshotChanged() {
        for (View prompt : promptBinding.promptViewsSnapshot()) {
            Object bean = fieldOrNull(prompt, "mData");
            if (bean == null) continue;
            FocusData data = beans.inspectBean(bean);
            beans.restoreOriginalBean(bean, data, "islandRuleSnapshotChanged");
            beans.patchBean(bean, "islandRuleSnapshotChanged");
        }
        if (installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4 && os4Controller != null) {
            os4Controller.refreshCurrentItems("island-rule-snapshot");
        }
        promptBinding.refreshConvertedPromptTexts();
    }

    private void installOS3Hooks() {
        Context context = systemUiContext;
        if (context != null) {
            rules.ensureIslandRuleSnapshots(context, mainHandler);
        }
        if (context != null && !os3CaptureInstalled) {
            os3CaptureInstalled = true;
            IslandCaptureSystemUi capture = IslandCaptureSystemUi.create(context, mainHandler, 3);
            if (capture != null) os3CaptureSource = IslandCaptureOs3Source.install(context, classLoader, hookInstaller, capture);
        }
        media.hookFocusCoordinatorMediaPromotion();
        hookOS3NotificationRemoval();
        hookShowOnStatusBar();
        media.hookMediaFocusedBeanRemoval();
        swipe.hookOS3SwipeSelection(classLoader, hookInstaller);
        media.hookMediaFocusYield();
        media.hookMediaNotificationLifecycle();
        hookOS3FocusHeadsUpResult();
        media.hookMediaOutputEntry();
        media.hookMiPlayProbe();
        promptLayout.hookFocusedParentParams(classLoader, hookInstaller);
        marquee.hookFocusedTextMarquee(classLoader, hookInstaller);
        promptBinding.hookPromptViewSetData();
        promptBinding.installDivider();
        promptBinding.hookOS3DeviceIconTint();
        hookPromptShouldShow();
        hookOS3FocusVisibility();
        hookElementAnimationIntercept();
        actions.hookOS3TouchEntry();
        actions.hookDisableConvertedFocusClick();
        actions.hookFocusLongPress();
        promptBinding.hookRemoteViewsErrors();
        FocusHookDiagnostics.log("installedMode=OS3");
    }

    private void installOS4Hooks() {
        Context context = systemUiContext;
        if (context == null) {
            error("installOS4Hooks", new IllegalStateException("SystemUI context unavailable"));
            return;
        }
        rules.ensureIslandRuleSnapshots(context, mainHandler);
        if (os4Controller == null) {
        IslandCaptureSystemUi capture = IslandCaptureSystemUi.create(context, mainHandler, 4);
        expiry.clear();
        os4Controller = new HyperOS4FocusController(classLoader, context,
                new HyperOS4FocusController.ItemFactory() {
                    @Override public void onCapturePipelineRegistered(boolean supported) {
                        rules.clearIslandRuleOverrides();
                        if (capture != null) capture.pipelineRegistered(supported);
                    }

                    @Override public void onRuleEntryRemoved(Object notificationEntry, String key) {
                        Object value = FocusReflection.notificationEntrySbn(notificationEntry);
                        rules.removeIslandRuleRequest(key, notificationEntry,
                                value instanceof StatusBarNotification ? (StatusBarNotification) value : null);
                    }

                    @Override public void onCaptureEntry(Object owner, Object entry, String displayText) {
                        if (capture != null) capture.onEntry(owner, entry, () -> fieldOrNull(entry, "mSbn"), displayText);
                    }
                    @Override
                    public HyperOS4FocusController.DisplayItem create(Object notificationEntry) {
                        return createOS4DisplayItem(notificationEntry);
                    }

                    @Override public boolean isAllowed(Object notificationEntry) {
                        return entryAllowed(notificationEntry);
                    }

                    @Override public String blockedReason(Object notificationEntry) {
                        return visibilityPolicy == null ? "privacy-policy-unavailable"
                                : visibilityPolicy.blocked(notificationEntry);
                    }

                    @Override
                    public long expiryRemainingMillis(HyperOS4FocusController.DisplayItem item) {
                        return expiry.remainingDisplayMillis(item.key, item.postTime, item.packageName);
                    }

                    @Override
                    public void onDisplayed(HyperOS4FocusController.DisplayItem item) {
                        expiry.markFocusDisplayed(item.key, item.postTime, item.packageName);
                    }

                    @Override
                    public HookSettings settings() {
                        return settingsCoordinator.current();
                    }

                    @Override
                    public boolean clickNotificationRow(Object notificationEntry, String key) {
                        return actions.performNotificationRowClick(notificationEntry, key, "OS4");
                    }

                    @Override
                    public Runnable captureNotificationRowClick(Object notificationEntry, String key) {
                        return actions.captureLongPressRowClick(notificationEntry, key, "OS4");
                    }

                    @Override
                    public boolean showFocusBanner(View anchor, Object notificationEntry, String key) {
                        return actions.showIndependentFocusBanner(anchor, notificationEntry, key, "OS4");
                    }

                    @Override
                    public void onNotificationRemoved(Object notificationEntry, String key) {
                                                if (entryIndex.permitsRemoval(key, notificationEntry)) removeBannerNotification(key, notificationEntry);
                    }

                    @Override
                    public void dismissFocusBanner(String reason) {
                        FocusBannerController controller = actions.currentBanner();
                        if (controller != null) controller.dismiss(reason);
                    }

                    @Override public void onCapabilitiesChanged() {
                        SETTINGS_EXECUTOR.execute(FocusRestoreHook.this::reportLoadedStatus);
                    }
                }, new HyperOS4FocusController.Logger() {
                    @Override
                    public void log(String message) {
                        FocusHookDiagnostics.log(message);
                    }

                    @Override
                    public void error(String stage, Throwable throwable) {
                        FocusHookDiagnostics.error(stage, throwable);
                    }
                });
        }
        os4Controller.install();
        media.hookMediaNotificationLifecycle();
        media.hookMediaOutputEntry();
        media.hookMiPlayProbe();
        FocusHookDiagnostics.log("installedMode=OS4");
    }

    private void onNotificationEntryChanged(String key, StatusBarNotification notification) {
        // 交付确认与横幅宿主无关：重启后还没画过横幅时也必须能确认构造的焦点通知已经生效。
        deviceFocus.noteConstructedFocusNotification(notification);
        if (BuildConfig.DEBUG && "com.miui.voiceassist".equals(notification.getPackageName())
                && diagnostics.firstDiagnosis("xiaoai-session|" + key + "|" + notification.getPostTime())) {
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
                    + " propertySuppressed=" + settingsCoordinator.current().disableIslandProperty
                    + " featureSuppressed=" + settingsCoordinator.current().disableIslandFeatureCache);
        }
        FocusBannerController controller = actions.currentBanner();
        if (controller != null) controller.onNotificationChanged(key, notification);
    }

    private void hookApplicationAttach() {
        try {
            hookInstaller.exact(Application.class, "attach", Context.class,
                    new FocusHookCallback() {
                        private boolean checked;

                        @Override
                        protected synchronized void beforeHookedMethod(MethodHookParam param) {
                            if (checked || !(param.args[0] instanceof Context)) return;
                            Context context = (Context) param.args[0];
                            if (!SYSTEM_UI.equals(context.getPackageName())) return;
                            checked = true;
                            OldPackage state = OldPackage.forSystemUi(context);
                            if (state.blocksActivation()) {
                                FocusHookDiagnostics.log("module inactive oldPackage=" + state
                                        + " module=" + BuildConfig.APPLICATION_ID);
                                return;
                            }
                            installStartupHooks();
                            param.setObjectExtra("startupAllowed", true);
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.hasThrowable() || !Boolean.TRUE.equals(param.getObjectExtra("startupAllowed"))) return;
                            if (param.args[0] instanceof Context) {
                                Context attachedContext = (Context) param.args[0];
                                Context applicationContext = attachedContext.getApplicationContext();
                                systemUiContext = applicationContext != null
                                        ? applicationContext : attachedContext;
                                mainHandler = new Handler(attachedContext.getMainLooper());
                                iconResolver.onSystemUiAttached(systemUiContext, mainHandler);
                                FocusHookDiagnostics.log("SystemUI attach context available class="
                                        + systemUiContext.getClass().getName()
                                        + " applicationContext=" + (applicationContext != null)
                                        + "; loading persisted hook mode");
                                if (settingsCoordinator.reloadSettings(true)) {
                                    installConfiguredModeHooks();
                                } else {
                                    FocusHookDiagnostics.log("mode hooks deferred: persisted settings unavailable; retrying for up to 60 seconds");
                                    settingsCoordinator.startDeferredSettingsLoad(mainHandler, FocusRestoreHook.this::installConfiguredModeHooks);
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            error("hookApplicationAttach", t);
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
                            if (deviceFocus.isPendingOS3DeviceEntry(entry)) {
                                // 仅归正当前设备提示条目的标记。全局 heads-up 和动画门控仍由 shouldShow 处理。
                                param.args[1] = Boolean.FALSE;
                                String key = NotificationEntryIndex.keyOf(entry);
                                if (BuildConfig.DEBUG && diagnostics.firstDiagnosis("os3-device-heads-up|" + key)) {
                                    debug("device stage=os3-prompt result=entry-heads-up-cleared key=" + key);
                                }
                                return;
                            }
                            if (!settingsCoordinator.current().mediaFocusEnabled) return;
                            String key = NotificationEntryIndex.keyOf(entry);
                            if (!TextUtils.isEmpty(key) && media.wasObserved(key)) {
                                param.args[1] = Boolean.FALSE;
                                FocusHookDiagnostics.log("media heads-up suppressed for focus key=" + key);
                            }
                        }
                    });
            FocusHookDiagnostics.log("OS3 focus heads-up result hook installed");
        } catch (Throwable throwable) {
            error("hookOS3FocusHeadsUpResult", throwable);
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
                            Object entry = fieldOrNull(param.thisObject, "entry");
                            String key = NotificationEntryIndex.keyOf(entry);
                            if (TextUtils.isEmpty(key)) return;
                                                        // A delayed removal must not close a newer same-key entry.
                            if (entryIndex.permitsRemoval(key, entry)) removeBannerNotification(key, entry);
                        }
                    });
            FocusHookDiagnostics.log("OS3 banner removal hooks=" + hooks.size());
        } catch (Throwable throwable) {
            error("OS3 banner notification removal", throwable);
        }
    }

    private void removeBannerNotification(String key, Object entry) {
        if (TextUtils.isEmpty(key)) return;
        Object removedNotification = FocusReflection.notificationEntrySbn(entry);
        if (removedNotification instanceof StatusBarNotification) {
            expiry.removed(key, (StatusBarNotification) removedNotification);
        }
        entryIndex.remove(key);
        swipe.onNotificationRemoved(key);
        media.onNotificationRemoved(key);
        FocusBannerController controller = actions.currentBanner();
        if (controller != null) controller.onNotificationRemoved(key);
        Object removed = FocusReflection.notificationEntrySbn(entry);
        StatusBarNotification removedSbn = removed instanceof StatusBarNotification
                ? (StatusBarNotification) removed : null;
        rules.removeIslandRuleRequest(key, entry, removedSbn);
        if (mainHandler != null) mainHandler.post(() -> {
            marquee.onNotificationRemoved(key, removedSbn);
            promptBinding.closeRemovedClockTimers(key, removedSbn);
            if (installedHookMode == FocusRestoreSettings.HOOK_MODE_OS3 && promptBinding.hasMultiplePrompts()
                    && entryIndex.find(key) == null) {
                // 移除不能重新提交首显计时。队列执行前若已重发或切换，交给新一轮正常绑定。
                Object owner = os3PromptControllerRef.get();
                Object view = fieldOrNull(owner, "mView");
                if (view instanceof View && key.equals(fieldOrNull(fieldOrNull(view, "mData"), "notifKey"))) {
                    promptBinding.syncStatusBars(owner, (View) view, null, null);
                }
            }
        });
        actions.onSourceRemoved(key, removedSbn);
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
                            HookSettings settings = settingsCoordinator.current();
                            boolean suppressProperty = !BuildConfig.DEBUG || settings.disableIslandProperty;
                            // Debug 只开缓存屏蔽时，仍让只读缓存从初始化器取 false。
                            boolean suppressCache = !suppressProperty && settings.disableIslandFeatureCache
                                    && IslandCapabilityPolicy.isLocalFeatureInitializer(new Throwable().getStackTrace());
                            if (!suppressProperty && !suppressCache) return;
                            param.setResult(false);
                            FocusHookDiagnostics.log("Dynamic Island property override: feature.island.debug=false");
                        }
                    });
        } catch (Throwable t) {
            error("hookDynamicIslandSystemProperty", t);
        }
    }

    private void disableDynamicIslandFeatureCache() {
        if (BuildConfig.DEBUG && !settingsCoordinator.current().disableIslandFeatureCache) return;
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
                FocusHookDiagnostics.log("Dynamic Island feature cache suppression failed: FEATURE_DYNAMIC_ISLAND=true after property hook");
            } else {
                FocusHookDiagnostics.log("Dynamic Island feature cache disabled: FEATURE_DYNAMIC_ISLAND=false");
            }
        } catch (Throwable t) {
            error("verify Dynamic Island feature cache; keeping property and view suppression", t);
        }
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
            // APK: miui.systemui.plugin 18.3.2.22.0/code183022200，作者提供的只读 APK 样本。
            // OS4 通知插件无 add/update，入口在窗口及控制器。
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
            FocusHookDiagnostics.log("Dynamic Island view blocking " + (islandViewsBlocked ? "ready" : "partial")
                    + " contentHooks=" + contentHooks + " viewHooks=" + viewHooks
                    + " controllerHooks=" + controllerHooks + " backgroundHooks="
                    + drawHooks + "/" + visibilityHooks + "/" + alphaHooks);
            debug("island-lifecycle stage=view-install mode=" + (islandViewsBlocked ? "blocked" : "partial")
                    + " contentHooks=" + contentHooks + " viewHooks=" + viewHooks + " controllerHooks=" + controllerHooks
                    + " controllerAddHooks=" + islandControllerAddHooks + " commandHooks=" + commandHooks);
            if (islandControllerAddHooks == 0) {
                FocusHookDiagnostics.log("island lifecycle completion disabled: controller add hook missing");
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
                            if (!settingsCoordinator.current().islandCompat && !settingsCoordinator.current().mediaFocusEnabled) return;
                            FocusData data = inspectExpanded(param.args[0]);
                            if (expiry.isFocusDisplayExpired(data)) {
                                beans.clearPreMark(param.args[0], true);
                                FocusHookDiagnostics.log("focus display limit reached before show key="
                                        + (data == null ? "null" : data.key));
                                return;
                            }
                            if (data != null && settingsCoordinator.current().mediaFocusEnabled
                                    && media.isActive(data.key)) {
                                try {
                                    boolean originalFocus = booleanFieldOr(param.args[0],
                                            "mIsFocusNotification", false);
                                    beans.rememberOriginalFocus(param.args[0], originalFocus);
                                    beans.markIsland(param.args[0]);
                                    FocusReflection.setBooleanField(param.args[0],
                                            "mIsFocusNotification", true);
                                    debug("media premark key=" + data.key + " package="
                                            + data.packageName);
                                } catch (Throwable t) {
                                    error("markMediaFocusBeforeShow", t);
                                }
                            }
                            IslandText islandText = (data != null && shouldConvert(data))
                                    ? rules.extractIslandContent(data) : null;
                            if (islandText != null && !TextUtils.isEmpty(islandText.text)) {
                                try {
                                    boolean originalFocus = booleanFieldOr(param.args[0],
                                            "mIsFocusNotification", false);
                                    beans.rememberOriginalFocus(param.args[0], originalFocus);
                                    FocusReflection.setBooleanField(param.args[0], "mIsFocusNotification", true);
                                    beans.markIsland(param.args[0]);
                                    FocusHookDiagnostics.log("marked island notification for focus conversion source="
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
                            if (expiry.isFocusDisplayExpired(data)) {
                                beans.clearPreMark(param.args[0], true);
                                param.setResult(false);
                                recordOS3FocusDecision(data, false, null);
                                FocusHookDiagnostics.log("focus display limit reached key=" + data.key);
                                return;
                            }

                            boolean original = Boolean.TRUE.equals(param.getResult());
                            if (settingsCoordinator.current().mediaFocusEnabled
                                    && media.isActive(data.key)) {
                                try {
                                    FocusReflection.setBooleanField(param.args[0],
                                            "mIsFocusNotification", true);
                                } catch (Throwable t) {
                                    error("markMediaFocus", t);
                                }
                                param.setResult(true);
                                recordOS3FocusDecision(data, true, null);
                                FocusHookDiagnostics.log("media converted to focus key=" + data.key
                                        + " playing=" + (data.mediaContent == null ? "unknown"
                                        : data.mediaContent.playing));
                                return;
                            }
                            IslandText islandText = shouldConvert(data)
                                    ? rules.extractIslandContent(data) : null;
                            if (islandText != null && !TextUtils.isEmpty(islandText.text)) {
                                try {
                                    FocusReflection.setBooleanField(param.args[0], "mIsFocusNotification", true);
                                } catch (Throwable t) {
                                    error("markIslandFocus", t);
                                }
                                param.setResult(true);
                                recordOS3FocusDecision(data, true, islandText.text);
                                FocusHookDiagnostics.log("island converted to focus source=" + islandText.source
                                        + " content=" + islandText.text);
                                return;
                            }
                            beans.clearPreMark(param.args[0], true);
                            boolean fallback = data.isFocus && data.hasMainRv;
                            recordOS3FocusDecision(data, original || fallback, data.ticker);
                            if (!original && fallback) {
                                param.setResult(true);
                                FocusHookDiagnostics.log("showOnStatusBar fallback=true " + data.summary());
                            } else {
                                FocusHookDiagnostics.log("showOnStatusBar=" + original + " " + data.summary());
                            }
                        }
                    });
        } catch (Throwable t) {
            if (os3CaptureSource != null) os3CaptureSource.disable();
            error("hookShowOnStatusBar", t);
        }
    }

    private void onSettingsChanged(HookSettings next, HookSettingsCoordinator.Change change) {
        if ((change.displayLimitChanged || change.expiredIconSettingChanged) && modeHooksInstalled && mainHandler != null) {
            mainHandler.post(() -> {
                if (change.displayLimitChanged) expiry.updateFocusExpiry();
                // 关闭时重建一次，撤回仍存活的到期通知在原生列表中的普通图标分类。
                if (change.expiredIconSettingChanged || settingsCoordinator.current().showExpiredFocusIcon) {
                    expiry.refreshExpiredFocusIcons();
                }
            });
        }
        if ((change.mediaContentChanged || change.hostChanged) && modeHooksInstalled && mainHandler != null
                && installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4) {
            // 暂停的媒体可能不再重发通知。执行时读取当前 top 和设置，不能重放排队时的旧选择。
            if (!mainHandler.post(() -> {
                if (os4Controller == null) return;
                if (change.mediaContentChanged) media.refreshOS4MediaSettings();
                if (change.hostChanged) os4Controller.onAppearanceSettingChanged();
            })) error("OS4 settings refresh", new IllegalStateException("main handler rejected settings refresh"));
        }
        if (change.advancedMaterialChanged && mainHandler != null) {
            // 设置读取在后台；刷新时使用最新门控，不捕获旧配置，后续无关更新也不丢清理。
            if (!mainHandler.post(() -> {
                FocusBannerController controller = actions.currentBanner();
                if (controller != null) controller.refreshMaterialSetting();
            })) error("refresh banner material setting", new IllegalStateException("main handler rejected material refresh"));
        }
        if (change.hideTimeChanged && modeHooksInstalled && mainHandler != null
                && installedHookMode == FocusRestoreSettings.HOOK_MODE_OS3) {
            mainHandler.post(() -> {
                if (settingsCoordinator.current() == next) clockController.scheduleOS3ClockRefresh();
            });
        }
        if (change.richTextChanged && modeHooksInstalled && mainHandler != null) {
            mainHandler.post(() -> {
                if (settingsCoordinator.current() != next) return;
                promptBinding.refreshConvertedPromptTexts();
            });
        }
        if (change.islandConversionChanged && modeHooksInstalled && mainHandler != null) {
            mainHandler.post(() -> {
                // 在主线程按最新配置重算，即使后续无关配置已经替换了 next 也须撤回旧正文。
                rules.clearIslandRuleOverrides();
                promptBinding.restoreInactiveClockTimers();
                if (installedHookMode == FocusRestoreSettings.HOOK_MODE_OS3) {
                    for (View prompt : promptBinding.promptViewsSnapshot()) {
                        Object bean = fieldOrNull(prompt, "mData");
                        FocusData data = beans.inspectBean(bean);
                        beans.restoreOriginalBean(bean, data, "islandRuleSettingsChanged");
                        beans.patchBean(bean, "islandRuleSettingsChanged");
                    }
                    promptBinding.refreshConvertedPromptTexts();
                } else if (os4Controller != null) {
                    os4Controller.refreshCurrentItems("island-rule-settings");
                }
            });
        }
        if (change.swipeChanged && modeHooksInstalled && mainHandler != null) {
            mainHandler.post(() -> {
                // 配置读取在后台；只让最新设置在主线程清手动状态并恢复当前模式的选择。
                if (settingsCoordinator.current().focusSwipeEnabled != next.focusSwipeEnabled) return;
                if (installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4) {
                    if (os4Controller != null) os4Controller.onSwipeSettingChanged();
                } else {
                    swipe.onSettingChanged();
                }
            });
        }
        if (change.iconSelectionChanged && modeHooksInstalled && mainHandler != null
                && installedHookMode == FocusRestoreSettings.HOOK_MODE_OS4) {
            mainHandler.post(() -> {
                if (os4Controller != null && HookSettingsCoordinator.sameFocusIconSelection(settingsCoordinator.current(), next)) {
                    os4Controller.refreshCurrentItems("focus-icon-settings");
                }
            });
        }
        if (change.marqueeOptimizationChanged && modeHooksInstalled && mainHandler != null
                && installedHookMode == FocusRestoreSettings.HOOK_MODE_OS3) {
            mainHandler.post(() -> {
                if (settingsCoordinator.current().marqueeUpdateOptimization != next.marqueeUpdateOptimization) return;
                marquee.cancelCurrentMarquee();
                marquee.clearVisibilityResume();
                Object controller = os3PromptControllerRef.get();
                Object view = fieldOrNull(controller, "mView");
                if (view instanceof View && ((View) view).isShown()
                        && booleanFieldOr(controller, "mIsFocusedNotifPromptShowing", false)
                        && !promptBinding.hasClockTimer(view)) {
                    marquee.scheduleNativeMarquee(view, beans.inspectBean(fieldOrNull(view, "mData")));
                }
            });
        }
        if (change.appearanceChanged && modeHooksInstalled && mainHandler != null
                && installedHookMode == FocusRestoreSettings.HOOK_MODE_OS3) {
            mainHandler.post(() -> {
                // 后台读取结果可能已被下一代设置替代；不让旧尺寸覆盖新设置。
                if (!HookSettingsCoordinator.sameFocusAppearance(settingsCoordinator.current(), next)) return;
                for (View prompt : promptBinding.promptViewsSnapshot()) {
                    if (!prompt.isAttachedToWindow()) continue;
                    promptBinding.applyOS3IconSize(prompt);
                    promptBinding.applyOS3DividerAppearance(prompt);
                    Object bean = fieldOrNull(prompt, "mData");
                    // 隐藏的已挂载焦点可能只通过visibility恢复，也需同步位图；不改变显隐状态。
                    if (bean == null) continue;
                    try {
                        beans.patchBean(bean, "appearance setting refresh");
                        FocusReflection.callMethod(prompt, "setIconDrawable",
                                booleanFieldOr(prompt, "mIsLight", true));
                        if (prompt.isShown()) promptLayout.applyTextWidth(prompt);
                    } catch (Throwable failure) { error("OS3 appearance refresh", failure); }
                }
            });
        }
        if (change.hostChanged && mainHandler != null) {
            if (!mainHandler.post(() -> {
                FocusBannerController controller = actions.currentBanner();
                if (controller == null) return;
                HookSettings current = settingsCoordinator.current();
                controller.dismissDisabled(current.independentFocusBanner, current.mediaFocusEnabled);
            })) error("banner settings", new IllegalStateException("main handler rejected banner settings"));
        }
    }

    private void onSettingsRead() {
        installHooksAfterDeferredSettings();
        reportLoadedStatus();
        if (mainHandler != null && installedHookMode == FocusRestoreSettings.HOOK_MODE_OS3) {
            mainHandler.post(this::scheduleOS3DisplayCommit);
        }
    }

    private boolean hasHigherPriorityFocus(Object promptController, String mediaKey) {
        try {
            // 用户主动切到媒体时，上一帧普通焦点尚未换绑，不能再按上一帧把媒体压回去。
            if (settingsCoordinator.current().focusSwipeEnabled && swipe.manual()
                    && TextUtils.equals(mediaKey, swipe.selected())) return false;
            FocusData current = beans.inspectBean(fieldOrNull(promptController, "mCurrentNotifBean"));
            if (current == null || TextUtils.equals(mediaKey, current.key)) return false;
            if (current.isFocus && current.mediaContent == null) {
                FocusHookDiagnostics.log("media Focus yielded to currently displayed ordinary Focus key=" + current.key);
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
                            if (settingsCoordinator.current().islandCompat) beans.patchBean(param.args[0], "before shouldShow");
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.hasThrowable()) return;
                            Object value = param.args[0];
                            FocusData data = beans.inspectBean(value);
                            if (settingsCoordinator.current().focusSwipeEnabled && swipe.manual()
                                    && (data == null || !swipe.allows(data.key))) {
                                param.setResult(false);
                                return;
                            }
                            boolean result = Boolean.TRUE.equals(param.getResult());
                            FocusHookDiagnostics.log("shouldShow=" + result + (data == null ? " bean=null" : " " + data.summary()));
                            if (data == null) return;
                            boolean deviceCandidate = DeviceFocusHooks.isConstructedDeviceFocusNotification(data);
                            if (BuildConfig.DEBUG && data.notification != null
                                    && isConstructedDevice(data.notification)
                                    && diagnostics.firstDiagnosis("os3-device-gate|" + data.key + "|" + result)) {
                                debug("device stage=os3-prompt native=" + result + " key=" + data.key
                                        + " moduleCandidate=" + deviceCandidate + " sbn=" + (data.sbn != null)
                                        + " globalHeadsUp=" + Boolean.TRUE.equals(param.args[1])
                                        + " beanHeadsUp=" + fieldOrNull(value, "headsUp")
                                        + " topActivity=" + fieldOrNull(param.thisObject, "mTopActivityPackageName"));
                            }
                            if (expiry.isFocusDisplayExpired(data)) {
                                if (deviceCandidate) deviceFocus.debugOS3DevicePromptBlock(data.key, "expired");
                                param.setResult(false);
                                return;
                            }

                            boolean mediaCandidate = settingsCoordinator.current().mediaFocusEnabled
                                    && data.mediaContent != null
                                    && media.isActive(data.key);
                            boolean moduleOverride = mediaCandidate || deviceCandidate
                                    || (settingsCoordinator.current().islandCompat
                                    && settingsCoordinator.current().islandForcePackages.contains(data.packageName));
                            if (moduleOverride && !entryAllowed(entryIndex.find(data.key))) {
                                if (deviceCandidate) deviceFocus.debugOS3DevicePromptBlock(data.key, "entry-policy");
                                param.setResult(false);
                                return;
                            }
                            // ROM shouldShow的第二参数就是heads-up总状态；保留原生中断动画让位。
                            if (moduleOverride && !result) {
                                Object animator = fieldOrNull(param.thisObject, "mInterruptAnimatorController");
                                boolean headsUp = Boolean.TRUE.equals(param.args[1])
                                        || Boolean.TRUE.equals(fieldOrNull(value, "headsUp"));
                                boolean interrupted = !headsUp && animator != null
                                        && Boolean.TRUE.equals(FocusReflection.callMethod(animator, "isInterruptState"));
                                if (headsUp || animator == null || interrupted) {
                                    if (deviceCandidate) {
                                        deviceFocus.debugOS3DevicePromptBlock(data.key, headsUp ? "heads-up"
                                                : interrupted ? "interrupt-animation" : "animator-missing");
                                        if (animator != null) deviceFocus.retryOS3DevicePrompt(param.thisObject, data);
                                    }
                                    param.setResult(false);
                                    return;
                                }
                            }
                            boolean mediaExpired = mediaCandidate && expiry.isFocusDisplayExpired(data);
                            boolean higherPriority = mediaCandidate
                                    && hasHigherPriorityFocus(param.thisObject, data.key);
                            if (mediaCandidate) {
                                if (mediaExpired || higherPriority) {
                                    FocusHookDiagnostics.log("media shouldShow blocked key=" + data.key
                                            + " expired=" + mediaExpired
                                            + " higherPriority=" + higherPriority);
                                    param.setResult(false);
                                    return;
                                } else {
                                    param.setResult(true);
                                    FocusHookDiagnostics.log("media shouldShow allowed key=" + data.key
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
                                promptBinding.applyConstructedDevicePrompt(value, data);
                                FocusHookDiagnostics.log("device focus shouldShow forced=true key=" + data.key);
                                return;
                            }

                            // 保留用户白名单的一次性显式放行。自动补齐的时钟计时器只修复
                            // showOnStatusBar 资格，继续服从此处 ROM 的顶层应用/锁屏等判断。
                            boolean whitelisted = settingsCoordinator.current().islandCompat
                                    && settingsCoordinator.current().islandForcePackages.contains(data.packageName);
                            // Bound to the notification generation, not just the key: re-posting the
                            // same id keeps the key but is a new post time, and that must be shown
                            // again instead of being suppressed by the earlier override.

                            if (whitelisted && hasConvertibleIslandContent(data)
                                    && ((settingsCoordinator.current().focusSwipeEnabled && swipe.manual())
                                    || markForcedShouldShow(data.key, data.sbn))) {
                                param.setResult(true);
                                FocusHookDiagnostics.log("shouldShow forced=true key=" + data.key
                                        + " package=" + data.packageName);
                            } else if (VERBOSE_LOG && diagnostics.firstDiagnosis("shouldShowNotForced|" + data.key)) {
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
                            if (!param.hasThrowable()) clockController.updateOS3ClockVisibility(param.thisObject);
                        }
                    });
            clockController.hookOS3ClockShowGuard(fragment);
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
            Object showing = fieldOrNull(controller, "mIsFocusedNotifPromptShowing");
            Object rawView = fieldOrNull(controller, "mView");
            FocusData current = Boolean.TRUE.equals(showing)
                    ? beans.inspectBean(fieldOrNull(controller, "mCurrentNotifBean")) : null;
            // 合并到已有主线程提交。换代、移除或隐私策略变更后不能把排队时的旧内容写入另一栏。
            if (rawView instanceof View && promptBinding.hasMultiplePrompts()) {
                Object entry = current == null || TextUtils.isEmpty(current.key) ? null : entryIndex.find(current.key);
                Object live = entry != null && entryAllowed(entry) && !expiry.isFocusDisplayExpired(current)
                        ? FocusReflection.notificationEntrySbn(entry) : null;
                promptBinding.syncStatusBars(controller, (View) rawView, current, live);
            }
            if (!Boolean.TRUE.equals(showing)) {
                if (settingsCoordinator.current().marqueeUpdateOptimization && Boolean.FALSE.equals(showing)
                        && marquee.tracksProgress()) {
                    marquee.pauseForHiddenPrompt();
                }
                return;
            }
            if (!(rawView instanceof View) || current == null) return;
            View view = (View) rawView;
            if (!view.isAttachedToWindow() || !view.isShown() || view.getWidth() <= 0 || view.getHeight() <= 0) return;
            expiry.markFocusDisplayed(current);
            // ROM 可以只恢复可见性而不调用 setData。仅从当前绑定恢复，不保存旧通知引用。
            if (settingsCoordinator.current().marqueeUpdateOptimization && marquee.takeVisibilityResume()) {
                if (!marquee.tracksProgress() && !promptBinding.hasClockTimer(view)) {
                    FocusData bound = beans.inspectBean(fieldOrNull(view, "mData"));
                    Object live = bound == null || TextUtils.isEmpty(bound.key) ? null : entryIndex.find(bound.key);
                    Object sbn = live == null ? null : FocusReflection.notificationEntrySbn(live);
                    if (sbn instanceof StatusBarNotification && TextUtils.equals(current.key, bound.key)
                            && expiry.displayGeneration(current) == expiry.displayGeneration(bound)
                            && ((StatusBarNotification) sbn).getPostTime() == expiry.displayGeneration(bound)) {
                        marquee.scheduleNativeMarquee(view, bound);
                    }
                }
            }
            marquee.onPromptLayout(view);
        });
    }

    /**
     * OS3 “应用缩小到焦点图标”的元素动画拦截。
     *
     * <p>接口来源：作者提供的只读 APK 样本，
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
                            HookSettings settings = settingsCoordinator.current();
                            // 设置尚未加载时按默认值开启拦截，避免首帧动画漏拦。
                            boolean enabled = settings == null || settings.interceptElementAnimation;
                            boolean original = Boolean.TRUE.equals(param.getResult());
                            if (enabled) param.setResult(noneResult);
                            if (VERBOSE_LOG && diagnostics.firstDiagnosis("elementAnim|" + methodName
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
                            HookSettings settings = settingsCoordinator.current();
                            boolean enabled = settings == null || settings.interceptElementAnimation;
                            boolean packageEmpty = TextUtils.isEmpty((String) param.args[0]);
                            boolean iconPresent = param.args[1] != null;
                            if (diagnostics.firstDiagnosis("elementAnimDesktop|" + enabled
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

    /**
     * Records that this notification generation has had its prompt forced visible, returning false on
     * a repeat call. The set is bounded because notification keys are unbounded in principle and this
     * hook runs for every prompt evaluation.
     */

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

    private boolean shouldConvert(FocusData data) {
        if (data == null || !data.hasIslandParam || !settingsCoordinator.current().islandCompat) {
            // Called from several hooks on every layout pass, so a per-outcome one-shot diagnosis
            // replaces what would otherwise flood the debug log.
            if (VERBOSE_LOG && diagnostics.firstDiagnosis("shouldConvert|" + (data == null ? "-" : data.key) + "|false")) {
                debug("shouldConvert=false reason=" + (data == null ? "no-data"
                        : !data.hasIslandParam ? "no-island-param" : "island-compat-disabled")
                        + " package=" + (data == null ? "-" : data.packageName));
            }
            return false;
        }
        boolean whitelisted = settingsCoordinator.current().islandForcePackages.contains(data.packageName);
        boolean smsVerification = isSmsVerificationCode(data);
        boolean clockTimerFallback = promptBinding.needsClockTimerFallback(data);
        boolean convert = FocusPriorityPolicy.shouldConvertIsland(data.isOriginalFocus,
                whitelisted, smsVerification, clockTimerFallback);
        if (VERBOSE_LOG && diagnostics.firstDiagnosis("shouldConvert|" + data.key + "|" + convert)) {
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
        if (!settingsCoordinator.current().islandCompat || data == null || !data.hasIslandParam) return false;
        IslandText text = rules.extractIslandContent(data);
        return text != null && !TextUtils.isEmpty(text.text);
    }

    private static String cleanText(String value) {
        if (value == null) return null;
        value = InputLimits.limitOutput(value.trim());
        return value.length() == 0 ? null : value;
    }

    private HyperOS4FocusController.DisplayItem createOS4DisplayItem(Object entry) {
        entryIndex.remember(entry);
        settingsCoordinator.reloadSettings(false);
        Object expanded = FocusReflection.notificationEntrySbn(entry);
        if (expanded == null) return null;
        FocusData data = inspectExpanded(expanded);
        if (data == null) return null;
        String key = stringValue(FocusReflection.notificationEntryKeyValue(entry));
        if (TextUtils.isEmpty(key)) return null;

        // 图标、点击和正文取自同一次读取，避免重复反射拿到另一代通知。
        Notification notification = data.notification;
        PendingIntent contentIntent = notification == null ? null : notification.contentIntent;
        boolean constructedDevice = notification != null && notification.extras != null
                && notification.extras.getBoolean(DeviceNotificationFocusPoster.EXTRA_MODULE_MARKER, false);
        if (VERBOSE_LOG && constructedDevice) debug("device stage=os4-candidate key=" + key
                + " isOriginalFocus=" + data.isOriginalFocus + " ticker=" + preview(data.ticker)
                + " expired=" + expiry.isFocusDisplayExpired(data)
                + " " + focusExtrasInventory(notification.extras));

        boolean hasNativeStatusBarContent = OS4FocusPriorityPolicy.hasNativeStatusBarContent(
                data.barRv != null || data.barNightRv != null,
                !TextUtils.isEmpty(data.ticker), data.hasIslandParam);
        FocusHookDiagnostics.log("OS4 classification key=" + key + " package=" + data.packageName
                + " originalFocusField=" + data.originalFocusField
                + " explicitFocus=" + data.explicitFocus
                + " isOriginalFocus=" + data.isOriginalFocus
                + " hasBarRemoteViews=" + (data.barRv != null || data.barNightRv != null)
                + " ticker=" + data.ticker
                + " hasIslandParam=" + data.hasIslandParam
                + " islandParam=" + data.islandParam
                + " nativeStatusBarContent=" + hasNativeStatusBarContent
                + " forcePackage=" + settingsCoordinator.current().islandForcePackages.contains(data.packageName));
        if (!media.updateOS4Candidate(data.key, data.mediaContent)) {
            debug("OS4 media candidate rejected key=" + data.key + " reason=native-media-selection");
            return null;
        }
        if (settingsCoordinator.current().mediaFocusEnabled && data.mediaContent != null
                && media.isActive(data.key)) {
                                     MediaFocusContent media = data.mediaContent;
            SelectedFocusIcon light = iconResolver.selectFocusIcon(notification, null, data.packageName, data.sbn, true);
            SelectedFocusIcon dark = iconResolver.selectDarkFocusIcon(notification, null, light);
            FocusHookDiagnostics.log("OS4 media candidate key=" + key + " package=" + data.packageName
                    + " playing=" + media.playing + " source=MediaStyle");
            return new HyperOS4FocusController.DisplayItem(entry, key, data.packageName,
                    media.assembleText(settingsCoordinator.current().mediaBriefDisplay,
                            settingsCoordinator.current().mediaBriefFields, systemUiContext),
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
            if (VERBOSE_LOG && constructedDevice) debug("device stage=os4-gate key=" + key
                    + " showOnStatusBar=" + showOnStatusBar);
            if (!showOnStatusBar) {
                FocusHookDiagnostics.log("OS4 native Focus rejected by showOnStatusBar key=" + key
                        + " " + data.summary());
                return null;
            }
            SelectedFocusIcon focusIcon = iconResolver.selectFocusIcon(notification, data.islandParam, data.packageName,
                    data.sbn, true);
            SelectedFocusIcon focusIconDark = iconResolver.selectDarkFocusIcon(notification, data.islandParam, focusIcon);
            if (VERBOSE_LOG && constructedDevice) debug("device stage=os4-icon key=" + key
                    + " light=" + (focusIcon == null ? "none" : focusIcon.source)
                    + " dark=" + (focusIconDark == null ? "none" : focusIconDark.source));
            FocusHookDiagnostics.log("OS4 native focus icon key=" + key + " light="
                    + (focusIcon == null ? "none" : focusIcon.source) + " dark="
                    + (focusIconDark == null ? "none" : focusIconDark.source));
            // The ROM's own bar RemoteViews carry the application's wording and cover the text this
            // module parses, which is why the pill showed the notification's own content instead of
            // the island sides and why the focus content mode had no effect on OS4 at all. For a
            // whitelisted package the user has said this app's island content should be the focus
            // text, so the parse wins here exactly as it does on the OS3 pill.
            // 白名单只改变转换优先级，不能绕过内容转换总开关；关闭时继续使用原生 Focus。
            IslandText whitelisted = settingsCoordinator.current().islandForcePackages.contains(data.packageName)
                    && shouldConvert(data) ? rules.extractIslandContent(data) : null;
            if (whitelisted != null && !TextUtils.isEmpty(whitelisted.text)) {
                FocusHookDiagnostics.log("OS4 whitelist parse wins over native content key=" + key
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
        IslandText islandText = rules.displayIslandContent(data);
        if (islandText == null || TextUtils.isEmpty(islandText.text)) return null;
        int priority;
        String source;
        if (settingsCoordinator.current().islandForcePackages.contains(data.packageName)) {
            priority = OS4FocusPriorityPolicy.PRIORITY_ISLAND_WHITELIST;
            source = "islandWhitelist:" + islandText.source;
        } else if (isSmsVerificationCode(data)) {
            priority = OS4FocusPriorityPolicy.PRIORITY_SMS_VERIFICATION;
            source = "smsVerification:" + islandText.source;
        } else {
            priority = OS4FocusPriorityPolicy.PRIORITY_ISLAND;
            source = "island:" + islandText.source;
        }
        SelectedFocusIcon focusIcon = iconResolver.selectFocusIcon(notification, data.islandParam,
                data.packageName, data.sbn, true);
        SelectedFocusIcon focusIconDark = iconResolver.selectDarkFocusIcon(notification, data.islandParam, focusIcon);
        FocusHookDiagnostics.log("OS4 island focus icon key=" + key + " light="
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
        // 两个调用点均已确认允许转换，不重复解析短信、计时器与白名单条件。
        if (!rules.fullIslandRulesEnabled() || data.sbn == null) return item;
        IslandRuleSetLoader.Snapshot snapshot = rules.currentSnapshot();
        // 空快照切换时会重算现有候选，无须在通知主线程做摘要和空任务。
        if (!IslandRuleTextCoordinator.hasActiveRules(snapshot)) return item;
        item.rulePayloadDigest = IslandRuleTextCoordinator.islandPayloadDigest(data.islandParam);
        item.ruleNotification = data.sbn;
        item.requestedRuleGeneration = snapshot.generation;
        if (!mainHandler.post(() -> rules.scheduleIslandRuleText(entry, data, item))) {
            error("OS4 rule scheduling", new IllegalStateException("main handler rejected rule request"));
        }
        return item;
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
                if (key == null) key = fieldOrNull(expanded, "key");
                if (key == null) key = fieldOrNull(expanded, "mKey");
                data.key = stringValue(key);
            }
            boolean preMarked = beans.wasPreMarked(expanded);
            boolean originalFocusField = booleanFieldOr(expanded, "mIsFocusNotification", false);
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
                media.observe(data.key);
            }
            if (data.mediaContent != null && data.mediaContent.token != null) {
                MediaController controller = MediaFocusContent.controller(systemUiContext,
                        data.mediaContent.token);
                if (controller != null) {
                    data.mediaContent = data.mediaContent.withPlaybackState(controller);
                    if (VERBOSE_LOG && diagnostics.firstDiagnosis("mediaController|" + data.key)) {
                        debug("media playback state read key=" + data.key
                                + " callback=not-registered; updates follow notification events");
                    }
                } else if (VERBOSE_LOG && diagnostics.firstDiagnosis("mediaControllerUnavailable|" + data.key)) {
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
            if (VERBOSE_LOG && diagnostics.firstDiagnosis(diagnosisKey)) {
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
            Object sbn = fieldOrNull(expanded, "mSbn");
            if (sbn == null) sbn = fieldOrNull(expanded, "sbn");
            if (sbn != null) {
                Object value = invokeNoArg(sbn, "getPackageName");
                if (value != null) return String.valueOf(value);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static RemoteViews getRemoteViews(Bundle extras, String key) {
        try {
            Parcelable value = extras.getParcelable(key);
            return value instanceof RemoteViews ? (RemoteViews) value : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
