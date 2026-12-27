/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.app.Notification;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.Handler;
import android.os.Parcelable;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;

import java.util.function.Supplier;

/** 两版状态栏共用的图标来源解析，视图绑定和回收仍由各自的显示入口负责。 */
final class FocusIconResolver {
    interface Diagnostics {
        boolean firstDiagnosis(String key);
        void log(String message);
        void debug(String message);
        void error(String stage, Throwable failure);
    }

    private final Supplier<ClassLoader> classLoaderSource;
    private final Supplier<Context> contextSource;
    private final Supplier<HookSettings> settingsSource;
    private final Diagnostics diagnostics;
    private SmallIconCapture smallIconCapture;

    FocusIconResolver(Supplier<ClassLoader> classLoaderSource, Supplier<Context> contextSource,
                      Supplier<HookSettings> settingsSource, Diagnostics diagnostics) {
        this.classLoaderSource = classLoaderSource;
        this.contextSource = contextSource;
        this.settingsSource = settingsSource;
        this.diagnostics = diagnostics;
    }

    void onSystemUiAttached(Context context, Handler handler) {
        if (BuildConfig.DEBUG && smallIconCapture == null) {
            smallIconCapture = new SmallIconCapture(context, handler);
        }
    }

    boolean hasSelectableIslandIcon(Notification notification, String islandParam, String packageName) {
        return notification != null && parsedIslandIcon(notification, islandParam, packageName) != null;
    }

    SelectedFocusIcon selectFocusIcon(Notification notification, String islandParam,
                                     String packageName, StatusBarNotification sbn,
                                     boolean allowFallback) {
        if (notification == null) return null;
        if (isConstructedDevice(notification)) {
            SelectedFocusIcon device = tickerFocusIcon(notification, islandParam, false, true);
            return device != null ? device : usableFocusIcon(notification.getSmallIcon(),
                    settingsSource.get().tintDeviceIcon, false, "deviceSmallIcon");
        }
        HookSettings settings = settingsSource.get();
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

    SelectedFocusIcon selectDarkFocusIcon(Notification notification, String islandParam,
                                         SelectedFocusIcon light) {
        // 浅深版共用一次来源选择，只有焦点专用图标再读取同来源的深色变体。
        if (light == null || !light.source.startsWith("ticker")) return light;
        SelectedFocusIcon dark = tickerFocusIcon(notification, islandParam, true, isConstructedDevice(notification));
        return dark == null ? light : dark;
    }

    private FocusIconPixels.SmallIconDecision classifySmallIcon(SelectedFocusIcon candidate,
            StatusBarNotification sbn, String packageName, HookSettings settings) {
        Context context = contextSource.get();
        if (context == null || sbn == null || !sbn.getPackageName().equals(packageName)
                || !android.os.Process.myUserHandle().equals(sbn.getUser())
                || "android".equals(packageName) || "com.android.systemui".equals(packageName)) {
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
            if (BuildConfig.DEBUG && diagnostics.firstDiagnosis("small-icon|" + packageName + "|" + type
                    + "|" + (type == Icon.TYPE_RESOURCE ? icon.getResId() : 0) + "|" + candidate.tint
                    + "|" + decision)) {
                diagnostics.debug("DIAG small-icon package=" + packageName + " type=" + type + " tint=" + candidate.tint
                        + " " + sample.sourceDiagnostic + (shape != null ? " " + shape.diagnostic()
                        : bitmap != null ? " classification=non-square" : " pixels=unavailable")
                        + " decision=" + decision);
            }
            return decision;
        } catch (RuntimeException failure) {
            if (diagnostics.firstDiagnosis("small-icon-classify|" + packageName)) {
                diagnostics.error("classify small icon", failure);
            }
            return FocusIconPixels.SmallIconDecision.KEEP;
        } finally {
            if (bitmap != null) bitmap.recycle();
        }
    }

    static boolean isConstructedDevice(Notification notification) {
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
                device && settingsSource.get().tintDeviceIcon, false, "ticker:" + reference);
        if (result != null) return result;
        reference = IslandPayloadParser.findTickerPictureReference(islandParam, dark);
        return usableFocusIcon(iconFromBundle(pictures, reference), device && settingsSource.get().tintDeviceIcon,
                false, "tickerPayload:" + reference);
    }

    private SelectedFocusIcon parsedIslandIcon(Notification notification, String islandParam,
                                               String packageName) {
        Bundle pictures = notification.extras == null ? null : notification.extras.getBundle("miui.focus.pics");
        String reference = IslandPayloadParser.findStatusBarIslandPictureReference(islandParam);
        SelectedFocusIcon result = usableFocusIcon(iconFromBundle(pictures, reference),
                settingsSource.get().tintIslandIcon, true, "island:" + reference);
        if (result != null) return result;
        return usableFocusIcon(islandIconFromPackage(packageName, reference), settingsSource.get().tintIslandIcon,
                true, "islandDrawable:" + packageName + "/" + reference);
    }

    private SelectedFocusIcon usableFocusIcon(Icon icon, boolean tint, boolean island, String source) {
        if (icon == null) return null;
        Context context = contextSource.get();
        if (context == null) return null;
        try {
            // 非空 Icon 不代表资源可用；真实加载及绘制失败时继续下一来源。
            if (FocusIconStyler.loadAtSize(context, icon, island, false, Color.WHITE,
                    FocusIconStyler.statusBarSizePx(context, settingsSource.get().focusIconSizeDp)) == null) return null;
            return new SelectedFocusIcon(icon, tint, island, source);
        } catch (Throwable failure) {
            if (diagnostics.firstDiagnosis("iconLoad|" + source)) {
                diagnostics.error("focus icon candidate source=" + source, failure);
            }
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
        Context context = contextSource.get();
        if (context == null) return null;
        Drawable drawable = drawableFromOtherPackage(context, packageName, resourceName);
        return drawable == null ? null : drawableToIcon(drawable);
    }

    private Drawable drawableFromOtherPackage(Context context, String packageName, String name) {
        try {
            Resources resources = context.getPackageManager().getResourcesForApplication(packageName);
            if (resources == null) return null;
            int id = resources.getIdentifier(name, "drawable", packageName);
            return id == 0 ? null : resources.getDrawable(id, null);
        } catch (Throwable throwable) {
            diagnostics.debug("island icon drawable lookup failed package=" + packageName
                    + " name=" + name + " reason=" + throwable.getClass().getSimpleName());
            return null;
        }
    }

    private Icon drawableToIcon(Drawable drawable) {
        if (drawable == null) return null;
        Context context = contextSource.get();
        if (context == null) return null;
        try {
            int size = Math.max(1, Math.round(
                    32f * context.getResources().getDisplayMetrics().density));
            Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            drawable.setBounds(0, 0, size, size);
            drawable.draw(new Canvas(bitmap));
            return Icon.createWithBitmap(bitmap);
        } catch (Throwable throwable) {
            diagnostics.error("island icon rasterize", throwable);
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
        if (!BuildConfig.DEBUG || !diagnostics.firstDiagnosis("focusIcon|" + dark)) return;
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
        Context context = resourceName == null ? null : contextSource.get();
        if (context != null && !TextUtils.isEmpty(packageName)) {
            try {
                Resources resources = context.getPackageManager()
                        .getResourcesForApplication(packageName);
                drawableFound = resources != null
                        && resources.getIdentifier(resourceName, "drawable", packageName) != 0;
            } catch (Throwable ignored) {
                drawableFound = false;
            }
        }
        diagnostics.debug("focus icon resolution dark=" + dark
                + " package=" + packageName
                + " islandRef=" + islandReference
                + " islandValue=" + (islandValue == null ? "absent" : islandValue.getClass().getSimpleName())
                + " islandDrawable=" + (resourceName == null ? "n/a"
                        : drawableFound ? "found:" + resourceName : "missing:" + resourceName)
                + " tickerRef=" + tickerReference
                + " picsKeys=[" + keys + "]");
    }

    /**
     * ROM 接口沿用既有核验：小米 SystemUI OS3 16.03.251211.r、OS4 17.03.260226.r，
     * 用户提供的 APK 由本地 MT MCP 只读检查，见工作区 Notes/analysis/0.33.2-主题应用图标与OS3点击复核.md。
     * 通过 InterfacesImplManager.getImpl 获取 AppIconsManager，调用 getAppIconBitmap(int,String)。
     * 私有接口许可及具体版权所有者未确认，只复用已核验接口，失败回退包管理器图标。
     */
    private Icon applicationIcon(String packageName) {
        Context context = contextSource.get();
        if (context == null || TextUtils.isEmpty(packageName)) return null;
        try {
            Class<?> managerClass = FocusReflection.findClass(
                    "com.miui.systemui.graphics.AppIconsManager", classLoaderSource.get());
            Class<?> interfaces = FocusReflection.findClass(
                    "com.miui.systemui.interfacesmanager.InterfacesImplManager", classLoaderSource.get());
            if (managerClass != null && interfaces != null) {
                Object manager = FocusReflection.callStaticMethod(interfaces, "getImpl", managerClass);
                int userId = 0;
                try {
                    userId = ((Number) FocusReflection.callStaticMethod(
                            android.os.UserHandle.class, "myUserId")).intValue();
                } catch (Throwable ignored) { }
                Object value = FocusReflection.callMethod(manager, "getAppIconBitmap", userId, packageName);
                if (value instanceof Bitmap && !((Bitmap) value).isRecycled()) {
                    diagnostics.log("application icon source=systemui-theme package=" + packageName);
                    return Icon.createWithBitmap((Bitmap) value);
                }
            }
        } catch (Throwable throwable) {
            diagnostics.log("application icon themed pipeline unavailable package=" + packageName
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
            diagnostics.log("application icon source=package-manager package=" + packageName);
            return Icon.createWithBitmap(bitmap);
        } catch (PackageManager.NameNotFoundException exception) {
            diagnostics.log("application icon unavailable package=" + packageName);
            return null;
        } catch (Throwable throwable) {
            diagnostics.error("load application icon package=" + packageName, throwable);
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

    static final class SelectedFocusIcon {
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
}
