/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.content.Context;
import android.os.Handler;
import android.text.TextUtils;
import android.view.View;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.github.imkani.focusrestore.FocusHookDiagnostics.debug;
import static io.github.imkani.focusrestore.FocusHookDiagnostics.error;
import static io.github.imkani.focusrestore.FocusHookDiagnostics.log;
import static io.github.imkani.focusrestore.FocusReflection.booleanFieldOr;
import static io.github.imkani.focusrestore.FocusReflection.fieldOrNull;
import static io.github.imkani.focusrestore.FocusReflection.stringValue;

/** 管理媒体候选生命周期、ROM 播放器和音频输出路由。 */
final class MediaFocusCoordinator {
    private final HookInstaller hookInstaller;
    private final HookSettingsCoordinator settingsCoordinator;
    private final NotificationEntryIndex entryIndex;
    private final OS3BeanBinding beans;
    private final Supplier<ClassLoader> loader;
    private final Supplier<Context> systemContext;
    private final Supplier<Handler> uiHandler;
    private final IntSupplier mode;
    private final Supplier<HyperOS4FocusController> currentOs4;
    private final Supplier<FocusBannerController> currentBanner;
    private final Supplier<Object> currentOs3Controller;
    private final Supplier<Class<?>> os3Class;
    private final Consumer<Object> rememberOs3Controller;
    private final Consumer<Class<?>> rememberOs3Class;
    private final Function<Object, FocusData> readNotification;
    private final Function<Object, Object> promptBeanMap;

    MediaFocusCoordinator(HookInstaller hookInstaller, HookSettingsCoordinator settingsCoordinator,
            NotificationEntryIndex entryIndex, OS3BeanBinding beans, Supplier<ClassLoader> loader,
            Supplier<Context> systemContext, Supplier<Handler> uiHandler, IntSupplier mode,
            Supplier<HyperOS4FocusController> currentOs4, Supplier<FocusBannerController> currentBanner,
            Supplier<Object> currentOs3Controller, Supplier<Class<?>> os3Class,
            Consumer<Object> rememberOs3Controller, Consumer<Class<?>> rememberOs3Class,
            Function<Object, FocusData> readNotification, Function<Object, Object> promptBeanMap) {
        this.hookInstaller = hookInstaller;
        this.settingsCoordinator = settingsCoordinator;
        this.entryIndex = entryIndex;
        this.beans = beans;
        this.loader = loader;
        this.systemContext = systemContext;
        this.uiHandler = uiHandler;
        this.mode = mode;
        this.currentOs4 = currentOs4;
        this.currentBanner = currentBanner;
        this.currentOs3Controller = currentOs3Controller;
        this.os3Class = os3Class;
        this.rememberOs3Controller = rememberOs3Controller;
        this.rememberOs3Class = rememberOs3Class;
        this.readNotification = readNotification;
        this.promptBeanMap = promptBeanMap;
    }

    boolean isActive(String key) { return activeMediaNotificationKeys.contains(key); }

    boolean wasObserved(String key) { return mediaNotificationKeys.contains(key); }

    void observe(String key) { mediaNotificationKeys.add(key); }

    void onNotificationRemoved(String key) {
        mediaNotificationKeys.remove(key);
        activeMediaNotificationKeys.remove(key);
    }

    // OS4 的 Entry 更新只读原生 top 的资格，不能自行恢复被划掉的媒体。
    boolean updateOS4Candidate(String key, MediaFocusContent content) {
        if (content != null) {
            if (settingsCoordinator.current().mediaFocusEnabled && !mediaFocusLifecycle.isEligible(key)) {
                activeMediaNotificationKeys.remove(key);
                return false;
            }
            activeMediaNotificationKeys.add(key);
        } else {
            activeMediaNotificationKeys.remove(key);
        }
        return true;
    }

    /** Keys observed as media notifications; bean callbacks can temporarily lose the media token. */
    private final Set<String> mediaNotificationKeys = Collections.synchronizedSet(new HashSet<>());

    private final Set<String> activeMediaNotificationKeys = Collections.synchronizedSet(new HashSet<>());

    /** OS4 跟随原生 top 媒体及岛的首次播放/暂停保留规则，不由 Entry 更新复活。 */
    private final MediaFocusLifecycleState mediaFocusLifecycle = new MediaFocusLifecycleState();

    /** Packages whose media notification the user dismissed from the shade (ROM lastDismissPkg). */
    private final Set<String> dismissedMediaPackages = Collections.synchronizedSet(new HashSet<>());

    /** Latest OS3 media view controller, owner of the ROM's media output (cast) picker. */
    private volatile WeakReference<Object> mediaViewControllerRef = new WeakReference<>(null);

    /** Latest MiPlayPluginManager, owner of the MIUI 妙播 transfer panel plugin. */
    private volatile WeakReference<Object> miPlayPluginManagerRef = new WeakReference<>(null);

    private final ThreadLocal<Boolean> replayingFocusEntry = new ThreadLocal<>();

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
     * 出处：作者工作区的只读 APK 样本。
     * 上述 ROM 接口的具体版权所有者及私有协议许可未确认。
     */
    void hookMediaOutputEntry() {
        try {
            Class<?> controller = FocusReflection.findClass(
                    "com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaViewControllerImpl",
                    loader.get());
            hookInstaller.allMethods(controller, "bindMediaData", new FocusHookCallback() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    mediaViewControllerRef = new WeakReference<>(param.thisObject);
                }
            });
            MediaNotificationBannerSource.setSeamlessOpener(this::openMediaPicker);
            FocusHookDiagnostics.log("media output picker hook installed");
        } catch (Throwable throwable) {
            error("hookMediaOutputEntry", throwable);
        }
    }

    private boolean openMediaOutputPicker(String key, Object mediaData, View anchor) {
        if (mediaData == null) return false;
        try {
            Object controller = mediaViewControllerRef.get();
            if (controller == null) {
                FocusHookDiagnostics.log("media output picker unavailable key=" + key + " reason=controller");
                return false;
            }
            Object lazy = fieldOrNull(controller, "mediaOutputDialogManager");
            if (lazy == null) {
                FocusHookDiagnostics.log("media output picker unavailable key=" + key + " reason=manager-field");
                return false;
            }
            Object manager = FocusReflection.callMethod(lazy, "get");
            if (manager == null) return false;
            String packageName = stringValue(fieldOrNull(mediaData, "packageName"));
            Object token = fieldOrNull(mediaData, "token");
            Object uidValue = fieldOrNull(mediaData, "appUid");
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
                        "com.android.systemui.animation.LaunchableView", loader.get());
                if (launchableView != null && launchableView.isInstance(anchor)) anchorView = anchor;
            }
            // OS4 接口多一个布尔参数，ROM 自身传 false；按已安装模式选择，保留 OS3 的旧接口。
            Method createAndShow;
            if (mode.getAsInt() == FocusRestoreSettings.HOOK_MODE_OS4) {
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
            FocusHookDiagnostics.log("media output picker opened key=" + key + " package=" + packageName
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
    void hookMiPlayProbe() {
        try {
            Class<?> manager = FocusReflection.findClass(
                    "com.android.systemui.controlcenter.phone.controls.MiPlayPluginManager",
                    loader.get());
            hookInstaller.allMethods(manager, "onPluginConnected", new FocusHookCallback() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    miPlayPluginManagerRef = new WeakReference<>(param.thisObject);
                    FocusHookDiagnostics.log("MiPlay probe plugin connected " + describeMiPlayPlugin(param.thisObject));
                }
            });
            Class<?> modal = FocusReflection.findClass(
                    "com.android.systemui.statusbar.notification.modal.ModalQSControlDetail",
                    loader.get());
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
            FocusHookDiagnostics.log("MiPlay probe hooks installed");
        } catch (Throwable throwable) {
            error("hookMiPlayProbe", throwable);
        }
    }

    private String describeMiPlayPlugin(Object manager) {
        Object plugin = fieldOrNull(manager, "mMiPlayPlugin");
        if (plugin == null) return "plugin=absent";
        String cta = systemContext.get() == null
                ? "unknown" : String.valueOf(callQuietly(plugin, "isInterconnectionCTAAgree",
                        systemContext.get()));
        return "plugin=" + plugin.getClass().getName()
                + " supportAudio=" + callQuietly(plugin, "supportMiPlayAudio")
                + " casting=" + callQuietly(plugin, "isAudioCasting")
                + " cta=" + cta;
    }

    /** True when the focus carries media content that is currently an active media notification. */
    boolean isMediaFocus(FocusData data) {
        // OS3 的短按直达流转和时钟分类也会读这个判断，停用后不能只看上次登记的 key。
        return settingsCoordinator.current().mediaFocusEnabled && data != null && data.mediaContent != null
                && activeMediaNotificationKeys.contains(data.key);
    }

    /** Opens the configured cast UI for a media notification key without showing the banner. */
    boolean openMediaCast(String key, View anchor) {
        Object mediaData = MediaNotificationBannerSource.mediaDataFor(key);
        if (mediaData == null) {
            FocusHookDiagnostics.log("media cast direct rejected key=" + key + " reason=no-media-data");
            return false;
        }
        return openMediaPicker(key, mediaData, anchor);
    }

    /** Routes the seamless-transfer tap to the picker the user selected in settings. */
    private boolean openMediaPicker(String key, Object mediaData, View anchor) {
        boolean opened = settingsCoordinator.current() != null
                && settingsCoordinator.current().mediaFocusCastPicker == FocusRestoreSettings.CAST_PICKER_MIPLAY
                && NativeMediaTransferEntry.open(mediaViewControllerRef.get(), anchor,
                        new NativeMediaTransferEntry.Logger() {
                            @Override public void log(String message) { debug(message + " key=" + key); }
                            @Override public void error(String stage, Throwable failure) {
                                FocusHookDiagnostics.error(stage + " key=" + key, failure);
                            }
                        });
        if (!opened) {
            if (settingsCoordinator.current() != null
                    && settingsCoordinator.current().mediaFocusCastPicker == FocusRestoreSettings.CAST_PICKER_MIPLAY) {
                FocusHookDiagnostics.log("MiPlay panel unavailable key=" + key + " fallback=native");
            }
            opened = openMediaOutputPicker(key, mediaData, anchor);
        }
        // 保留失败时的横幅供重试；成功打开流转后只留下流转界面，避免两个窗口叠在一起。
        FocusBannerController controller = currentBanner.get();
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
    void hookOS4MediaFocusSelection() {
        if (mode.getAsInt() != FocusRestoreSettings.HOOK_MODE_OS4) return;
        try {
            Class<?> controller = FocusReflection.findClass(
                    "com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaNotificationControllerImpl",
                    loader.get());
            hookInstaller.allMethods(controller, "access$setTopMediaData", new FocusHookCallback() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args == null || param.args.length < 2) return;
                        Object data = param.args[1];
                        String next = data == null ? null : stringValue(fieldOrNull(data, "notificationKey"));
                        Object repository = fieldOrNull(param.args[0], "mediaDismissRepository");
                        String dismissed = stringValue(fieldOrNull(repository, "lastDismissPkg"));
                        String pkg = data == null ? null : stringValue(fieldOrNull(data, "packageName"));
                        if (!TextUtils.isEmpty(dismissed) && dismissed.equals(pkg)) next = null;
                        String previous = mediaFocusLifecycle.selectedKey();
                        mediaFocusLifecycle.onTopChanged(next,
                                data != null && Boolean.TRUE.equals(fieldOrNull(data, "isPlaying")));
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
                    loader.get());
            hookInstaller.exact(repository, "setLastDismissPkg", String.class,
                    new FocusHookCallback() {
                        @Override protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                String pkg = stringValue(param.args[0]);
                                if (TextUtils.isEmpty(pkg)) return;
                                // 5 秒仓库清理不代表卡片恢复；仅后续原生 top 回调能够重新选择。
                                dismissedMediaPackages.add(pkg);
                                String selected = mediaFocusLifecycle.selectedKey();
                                if (pkg.equals(FocusData.mediaPackageFromKey(selected))) {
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

    void refreshOS4MediaSettings() {
        HyperOS4FocusController controller = currentOs4.get();
        if (controller != null) controller.refreshMediaSettings(mediaFocusLifecycle.selectedKey());
    }

    private void refreshOS4MediaFocus(String key) {
        if (TextUtils.isEmpty(key)) return;
        if (!mediaFocusLifecycle.isEligible(key)) {
            activeMediaNotificationKeys.remove(key);
            FocusBannerController banner = currentBanner.get();
            if (banner != null) banner.dismissForNotification(key, "media-card-ineligible");
        }
        if (currentOs4.get() != null) currentOs4.get().refreshMediaEntry(key);
    }

    void hookMediaNotificationLifecycle() {
        hookOS4MediaFocusSelection();
        try {            Class<?> listener = FocusReflection.findClass(
                    "com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaNotificationControllerImpl$mediaDataListener$1",
                    loader.get());
            Class<?> mediaData = FocusReflection.findClass(
                    "com.android.systemui.media.controls.shared.model.MediaData", loader.get());
            FocusHookCallback mediaDataLoadedHook = new FocusHookCallback() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            String key = param.args == null || param.args.length == 0
                                    ? null : stringValue(param.args[0]);
                            Object loadedData = param.args == null || param.args.length < 3
                                    ? null : param.args[2];
                            if (TextUtils.isEmpty(key) || loadedData == null) return;
                            Object notificationController = fieldOrNull(param.thisObject, "this$0");
                            // 仅捕获 ROM 的 MediaData 供媒体横幅渲染；显示触发仍完全由
                            // 通知栏媒体 NotificationEntry 的添加/更新/移除生命周期决定。
                            MediaNotificationBannerSource.attachMediaData(
                                    key, loadedData, notificationController);
                            FocusBannerController bannerControllerRef = currentBanner.get();
                            if (bannerControllerRef != null) {
                                bannerControllerRef.refreshMediaContent(key);
                            }
                            // 用户划掉媒体通知时 ROM 只把该包记入 lastDismissPkg，媒体 Entry
                            // 仍在集合中，所以焦点必须跟随这一状态主动隐藏。
                            String lastDismissPkg = null;
                            try {
                                Object dismissOwner = mode.getAsInt() == FocusRestoreSettings.HOOK_MODE_OS4
                                        ? fieldOrNull(notificationController, "mediaDismissRepository")
                                        : notificationController;
                                lastDismissPkg = stringValue(fieldOrNull(dismissOwner, "lastDismissPkg"));
                            } catch (Throwable ignored) {
                                lastDismissPkg = null;
                            }
                            String packageName = stringValue(fieldOrNull(loadedData, "packageName"));
                            if (TextUtils.isEmpty(packageName)) {
                                debug("media data captured key=" + key);
                                return;
                            }
                            if (!TextUtils.isEmpty(lastDismissPkg)
                                    && lastDismissPkg.equals(packageName)) {
                                if (dismissedMediaPackages.add(packageName)) {
                                    FocusHookDiagnostics.log("media notification dismissed pkg=" + packageName);
                                    hideDismissedMediaFocus(packageName);
                                }
                            } else if (dismissedMediaPackages.remove(packageName)) {
                                FocusHookDiagnostics.log("media notification restored pkg=" + packageName);
                            }
                            debug("media data captured key=" + key);
                        }
                    };
            try {
                // OS3 exposes the MediaDataManager.Listener callback with an extra
                // immediately flag; OS4's listener uses the three-argument contract.
                hookInstaller.exact(listener, "onMediaDataLoaded", String.class,
                        String.class, mediaData, boolean.class, mediaDataLoadedHook);
                FocusHookDiagnostics.log("media data loaded hook signature=OS3");
            } catch (Throwable os3SignatureMissing) {
                hookInstaller.exact(listener, "onMediaDataLoaded", String.class,
                        String.class, mediaData, mediaDataLoadedHook);
                FocusHookDiagnostics.log("media data loaded hook signature=OS4");
            }
            hookInstaller.exact(listener, "onMediaDataRemoved", String.class,
                    boolean.class, new FocusHookCallback() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            String key = param.args == null || param.args.length == 0
                                    ? null : stringValue(param.args[0]);
                            if (TextUtils.isEmpty(key)) return;
                            MediaNotificationBannerSource.detachMediaData(key);
                            if (mode.getAsInt() == FocusRestoreSettings.HOOK_MODE_OS4) {
                                mediaFocusLifecycle.onRemoved(key);
                                refreshOS4MediaFocus(key);
                            }
                            debug("media data dropped key=" + key);
                        }
                    });
            FocusHookDiagnostics.log("media notification lifecycle hooks installed");
        } catch (Throwable throwable) {
            error("hookMediaNotificationLifecycle", throwable);
        }
    }

    /**
     * Hides the media Focus for every tracked notification of a package the user dismissed from
     * the shade. The ROM keeps the media entry in the collection after the dismiss (it only
     * records {@code lastDismissPkg}), so the removal must be driven explicitly here.
     */
    private void hideDismissedMediaFocus(final String packageName) {
        if (TextUtils.isEmpty(packageName) || uiHandler.get() == null) return;
        uiHandler.get().post(new Runnable() {
            @Override public void run() {
                try {
                    if (!dismissedMediaPackages.contains(packageName)) return;
                    List<String> dismissedKeys = new ArrayList<>();
                    synchronized (mediaNotificationKeys) {
                        for (String key : mediaNotificationKeys) {
                            if (packageName.equals(FocusData.mediaPackageFromKey(key))
                                    && (mode.getAsInt() != FocusRestoreSettings.HOOK_MODE_OS4
                                    || !mediaFocusLifecycle.isEligible(key))) dismissedKeys.add(key);
                        }
                        for (String key : dismissedKeys) {
                            mediaNotificationKeys.remove(key);
                            activeMediaNotificationKeys.remove(key);
                            MediaNotificationBannerSource.detachMediaData(key);
                            Object entry = entryIndex.find(key);
                            if (entry != null) beans.clearPreMark(FocusReflection.notificationEntrySbn(entry), true);
                        }
                    }
                    Object controller = currentOs3Controller.get();
                    Class<?> controllerClass = os3Class.get();
                    for (String key : dismissedKeys) {
                        if (mode.getAsInt() == FocusRestoreSettings.HOOK_MODE_OS4) {
                            refreshOS4MediaFocus(key);
                            continue;
                        }
                        Object entry = entryIndex.find(key);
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
                        FocusHookDiagnostics.log("media Focus hidden for dismissed pkg=" + packageName
                                + " keys=" + dismissedKeys.size());
                    }
                } catch (Throwable throwable) {
                    error("hideDismissedMediaFocus pkg=" + packageName, throwable);
                }
            }
        });
    }

    void hookMediaFocusedBeanRemoval() {
        try {
            Class<?> controller = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptController",
                    loader.get());
            rememberOs3Class.accept(controller);
            hookInstaller.allMethods(controller,
                    "-$$Nest$mremoveFocusedNotifBean", new FocusHookCallback() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.args != null && param.args.length >= 2) {
                                rememberOs3Controller.accept(param.args[0]);
                            }
                            if (!settingsCoordinator.current().mediaFocusEnabled || param.args == null
                                    || param.args.length < 2) return;
                            Object entry = param.args[1];
                            String key = NotificationEntryIndex.keyOf(entry);
                            if (!TextUtils.isEmpty(key) && mediaNotificationKeys.contains(key)) {
                                param.setResult(null);
                                FocusHookDiagnostics.log("blocked media removeFocusedNotifBean key=" + key);
                            }
                        }
                    });
            FocusHookDiagnostics.log("OS3 media FocusedNotifBean removal hook installed");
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
    void hookMediaFocusYield() {
        try {
            Class<?> controller = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptController",
                    loader.get());
            hookInstaller.allMethods(controller, "update", new FocusHookCallback() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!settingsCoordinator.current().mediaFocusEnabled) return;
                    Object map = promptBeanMap.apply(param.thisObject);
                    if (!(map instanceof Map)) return;
                    boolean hasOrdinary = false;
                    for (Object value : ((Map<?, ?>) map).values()) {
                        FocusData candidate = beans.inspectBean(value);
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
                        FocusData candidate = beans.inspectBean(bean);
                        if (candidate != null && candidate.mediaContent != null) {
                            mediaBeans.add(bean);
                            iterator.remove();
                        }
                    }
                    if (!mediaBeans.isEmpty()) {
                        param.setObjectExtra(MEDIA_YIELD_EXTRA, mediaBeans);
                        FocusHookDiagnostics.log("media Focus yielded during update beans=" + mediaBeans.size());
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object extra = param.getObjectExtra(MEDIA_YIELD_EXTRA);
                    if (!(extra instanceof List)) return;
                    Object map = promptBeanMap.apply(param.thisObject);
                    if (!(map instanceof Map)) return;
                    for (Object bean : (List<?>) extra) {
                        FocusData data = beans.inspectBean(bean);
                        if (data == null || TextUtils.isEmpty(data.key)) continue;
                        ((Map<Object, Object>) map).put(data.key, bean);
                    }
                }
            });
            FocusHookDiagnostics.log("OS3 media Focus yield hook installed");
        } catch (Throwable throwable) {
            error("hookMediaFocusYield", throwable);
        }
    }

    void hookFocusCoordinatorMediaPromotion() {
        try {
            Class<?> listener = FocusReflection.findClass(
                    "com.android.systemui.statusbar.notification.focus.FocusCoordinator$3",
                    loader.get());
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
                    String key = NotificationEntryIndex.keyOf(entry);
                    if (!TextUtils.isEmpty(key)) {
                        activeMediaNotificationKeys.remove(key);
                        mediaNotificationKeys.remove(key);
                        MediaNotificationBannerSource.detachMediaData(key);
                        String packageName = FocusData.mediaPackageFromKey(key);
                        if (!TextUtils.isEmpty(packageName)) {
                            dismissedMediaPackages.remove(packageName);
                        }
                    }
                }
            });
            FocusHookDiagnostics.log("OS3 media FocusCoordinator promotion hooks installed");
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
            FocusHookDiagnostics.log("replayed FocusCoordinator.onEntryAdded for media key=" + key);
        } catch (Throwable throwable) {
            error("replay FocusCoordinator.onEntryAdded key=" + key, throwable);
        } finally {
            replayingFocusEntry.remove();
        }
    }

    private void promoteMediaEntry(Object listener, Object entry, String stage) {
        if (!settingsCoordinator.current().mediaFocusEnabled || entry == null) return;
        try {
            Object expanded = FocusReflection.notificationEntrySbn(entry);
            FocusData data = readNotification.apply(expanded);
            if (data == null || TextUtils.isEmpty(data.key)) return;

            if (data.mediaContent == null) {
                activeMediaNotificationKeys.remove(data.key);
                mediaNotificationKeys.remove(data.key);
                beans.clearPreMark(expanded, true);
                return;
            }
            if (dismissedMediaPackages.contains(data.packageName)) {
                activeMediaNotificationKeys.remove(data.key);
                mediaNotificationKeys.remove(data.key);
                beans.clearPreMark(expanded, true);
                return;
            }
            activeMediaNotificationKeys.add(data.key);
            mediaNotificationKeys.add(data.key);
            boolean originalFocus = booleanFieldOr(expanded, "mIsFocusNotification", false);
            if (originalFocus) return;
            beans.rememberOriginalFocus(expanded, false);
            beans.markIsland(expanded);
            FocusReflection.setBooleanField(expanded, "mIsFocusNotification", true);
            if ("onEntryUpdated".equals(stage) && listener != null) {
                replayFocusEntryAdded(listener, entry, data.key);
            }
            FocusHookDiagnostics.log(stage + " promoted media to Focus key=" + data.key
                    + " package=" + data.packageName);
        } catch (Throwable throwable) {
            error(stage + " promoteMediaEntry", throwable);
        }
    }
}
