/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.database.Cursor;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** Immutable SystemUI-side settings snapshot. */
final class HookSettings {
    final int hookMode;
    final boolean limitWidth;
    final int widthDp;
    final int marqueeDelayMs;
    final int widthLandscapeDp;
    final boolean specialBannerNormalBackground;
    final boolean advancedMaterialEnabled;
    final boolean mediaFocusEnabled;
    final boolean mediaFocusNativeBanner;
    final int mediaFocusCastPicker;
    final boolean mediaFocusCastDirect;
    final boolean hideTimeNormal;
    final boolean hideTimeMedia;
    final boolean hideTimeDevice;
    final boolean mediaBriefDisplay;
    final java.util.List<Integer> mediaBriefFields;
    final boolean interceptElementAnimation;
    final boolean compatRetry;
    final boolean classicNotificationGlass;
    final boolean marqueeBounce;
    final boolean marqueeUpdateOptimization;
    final boolean islandCompat;
    final boolean islandRichText;
    final boolean disableIslandProperty;
    final boolean disableIslandFeatureCache;
    final boolean allowFocusClick;
    final boolean hideNotificationIcons;
    final boolean showFocusDivider;
    final int focusIconSizeDp;
    final int focusIconTextGapDp;
    final int focusDividerStartDp;
    final int focusDividerEndDp;
    final int focusDividerWidthDp;
    final int focusDividerStyle;

    final boolean tintIslandIcon;
    final boolean autoFallbackSmallIcon;
    final boolean skipUnadaptedColorSmallIcon;
    final int adaptiveSmallIconCoverage;
    final int adaptiveSmallIconRadius;
    final int iconDominantColorPercent;
    final boolean useSmallIconFallback;
    final int focusIconPriority;
    final boolean tintDeviceIcon;
    final boolean notificationRowClickFallback;
    final boolean independentFocusBanner;
    final boolean longPressNotificationRowClick;
    final float longPressSeconds;
    final boolean focusSwipeEnabled;
    final boolean adaptiveFocusWidth;
    final boolean customTouchWidth;
    final int touchWidthDp;
    final int touchWidthLandscapeDp;
    final int islandTextMode;
    final int ruleSampleMode;
    final float focusMaxDisplaySeconds;
    final boolean showExpiredFocusIcon;
    final String generalSeparator;
    final String sideSeparator;
    final Set<String> islandForcePackages;
    final Set<String> focusTimeoutExemptPackages;

    private HookSettings(int hookMode, boolean limitWidth, int widthDp, int widthLandscapeDp,
                          boolean specialBannerNormalBackground, boolean advancedMaterialEnabled,
                          boolean mediaFocusEnabled, boolean mediaFocusNativeBanner,
                          int mediaFocusCastPicker, boolean mediaFocusCastDirect, int marqueeDelayMs,
                         boolean compatRetry, boolean marqueeBounce, boolean marqueeUpdateOptimization, boolean islandCompat,
                         boolean islandRichText, boolean disableIslandProperty, boolean disableIslandFeatureCache,
                         boolean allowFocusClick, boolean hideNotificationIcons,
                         boolean showFocusDivider,
                         int focusIconSizeDp, int focusIconTextGapDp, int focusDividerStartDp, int focusDividerEndDp,
                         int focusDividerWidthDp, int focusDividerStyle,
                         boolean tintIslandIcon, boolean autoFallbackSmallIcon, boolean skipUnadaptedColorSmallIcon,
                         int adaptiveSmallIconCoverage, int adaptiveSmallIconRadius, int iconDominantColorPercent,
                         boolean useSmallIconFallback,
                         int focusIconPriority, boolean tintDeviceIcon,
                         boolean notificationRowClickFallback, boolean independentFocusBanner,
                          boolean longPressNotificationRowClick, float longPressSeconds, boolean focusSwipeEnabled, boolean adaptiveFocusWidth,
                         boolean customTouchWidth, int touchWidthDp, int touchWidthLandscapeDp,
                         int islandTextMode, int ruleSampleMode, float focusMaxDisplaySeconds, boolean showExpiredFocusIcon,
                         String generalSeparator,
                         String sideSeparator, Set<String> forcePackages,
                         Set<String> timeoutExemptPackages,
                         boolean hideTimeNormal, boolean hideTimeMedia, boolean hideTimeDevice,
                         boolean mediaBriefDisplay, java.util.List<Integer> mediaBriefFields,
                         boolean interceptElementAnimation, boolean classicNotificationGlass) {
        this.hookMode = FocusRestoreSettings.normalizeHookMode(hookMode);
        this.limitWidth = limitWidth;
        this.widthDp = FocusRestoreSettings.normalizePortraitWidthDp(widthDp);
        this.widthLandscapeDp = FocusRestoreSettings.normalizeLandscapeWidthDp(widthLandscapeDp);
        this.specialBannerNormalBackground = specialBannerNormalBackground;
        this.advancedMaterialEnabled = advancedMaterialEnabled;
        this.mediaFocusEnabled = mediaFocusEnabled;
        this.mediaFocusCastPicker = FocusRestoreSettings.normalizeCastPicker(mediaFocusCastPicker);
        this.mediaFocusCastDirect = mediaFocusCastDirect;
        // 二选一：直接展开流转界面时不再走媒体横幅。
        this.mediaFocusNativeBanner = mediaFocusNativeBanner && !mediaFocusCastDirect;
        this.marqueeDelayMs = FocusRestoreSettings.normalizeMarqueeDelayMs(marqueeDelayMs);
        this.compatRetry = compatRetry;
        this.marqueeBounce = marqueeBounce;
        this.marqueeUpdateOptimization = marqueeUpdateOptimization;
        this.islandCompat = islandCompat;
        this.islandRichText = islandRichText;
        this.disableIslandProperty = disableIslandProperty;
        this.disableIslandFeatureCache = disableIslandFeatureCache;
        this.allowFocusClick = allowFocusClick;
        this.hideNotificationIcons = hideNotificationIcons;
        this.showFocusDivider = showFocusDivider;
        this.focusIconSizeDp = FocusRestoreSettings.normalizeFocusIconSizeDp(focusIconSizeDp);
        this.focusIconTextGapDp = FocusRestoreSettings.normalizeFocusIconTextGapDp(focusIconTextGapDp);
        this.focusDividerStartDp = FocusRestoreSettings.normalizeFocusDividerSpacingDp(focusDividerStartDp);
        this.focusDividerEndDp = FocusRestoreSettings.normalizeFocusDividerSpacingDp(focusDividerEndDp);
        this.focusDividerWidthDp = FocusRestoreSettings.normalizeFocusDividerWidthDp(focusDividerWidthDp);
        this.focusDividerStyle = FocusRestoreSettings.normalizeFocusDividerStyle(focusDividerStyle);

        this.tintIslandIcon = tintIslandIcon;
        this.autoFallbackSmallIcon = autoFallbackSmallIcon;
        this.skipUnadaptedColorSmallIcon = skipUnadaptedColorSmallIcon;
        this.adaptiveSmallIconCoverage = FocusRestoreSettings.normalizeAdaptiveSmallIconCoverage(adaptiveSmallIconCoverage);
        this.adaptiveSmallIconRadius = FocusRestoreSettings.normalizeAdaptiveSmallIconRadius(adaptiveSmallIconRadius);
        this.iconDominantColorPercent = FocusRestoreSettings.normalizeIconDominantColorPercent(iconDominantColorPercent);
        this.useSmallIconFallback = useSmallIconFallback;
        this.focusIconPriority = FocusIconPriority.migrate(focusIconPriority, false);
        this.tintDeviceIcon = tintDeviceIcon;
        this.notificationRowClickFallback = notificationRowClickFallback;
        this.independentFocusBanner = independentFocusBanner;
        this.longPressNotificationRowClick = longPressNotificationRowClick;
        this.longPressSeconds = FocusRestoreSettings.normalizeLongPressSeconds(longPressSeconds);
        this.focusSwipeEnabled = focusSwipeEnabled;
        this.adaptiveFocusWidth = adaptiveFocusWidth;
        this.customTouchWidth = customTouchWidth;
        this.touchWidthDp = FocusRestoreSettings.normalizePortraitWidthDp(touchWidthDp);
        this.touchWidthLandscapeDp = FocusRestoreSettings.normalizeLandscapeWidthDp(touchWidthLandscapeDp);
        this.ruleSampleMode = FocusRestoreSettings.normalizeRuleSampleMode(ruleSampleMode);
        this.islandTextMode = FocusRestoreSettings.normalizeIslandTextMode(islandTextMode);
        this.focusMaxDisplaySeconds =
                FocusRestoreSettings.normalizeMaxDisplaySeconds(focusMaxDisplaySeconds);
        this.showExpiredFocusIcon = showExpiredFocusIcon;
        this.generalSeparator = FocusRestoreSettings.normalizeIslandSeparator(generalSeparator);
        this.sideSeparator = FocusRestoreSettings.normalizeIslandSeparator(sideSeparator);
        this.islandForcePackages = immutablePackages(forcePackages);
        this.focusTimeoutExemptPackages = immutablePackages(timeoutExemptPackages);
        this.hideTimeNormal = hideTimeNormal;
        this.hideTimeMedia = hideTimeMedia;
        this.hideTimeDevice = hideTimeDevice;
        this.mediaBriefDisplay = mediaBriefDisplay;
        this.mediaBriefFields = MediaBriefFields.normalize(mediaBriefFields);
        this.interceptElementAnimation = interceptElementAnimation;
        this.classicNotificationGlass = classicNotificationGlass;
    }

    // Provider 每次读取都会产生新快照。只比较 OS4 宿主实际绑定的属性；
    // 通知对象、正文和系统 Configuration 仍由渲染端独立校验。
    boolean sameHostSettings(HookSettings other) {
        return other != null && limitWidth == other.limitWidth && widthDp == other.widthDp
                && widthLandscapeDp == other.widthLandscapeDp && adaptiveFocusWidth == other.adaptiveFocusWidth
                && customTouchWidth == other.customTouchWidth && touchWidthDp == other.touchWidthDp
                && touchWidthLandscapeDp == other.touchWidthLandscapeDp
                && hideTimeNormal == other.hideTimeNormal && hideTimeDevice == other.hideTimeDevice
                && hideTimeMedia == other.hideTimeMedia && hideNotificationIcons == other.hideNotificationIcons
                && showFocusDivider == other.showFocusDivider && focusDividerStyle == other.focusDividerStyle
                && focusDividerWidthDp == other.focusDividerWidthDp
                && focusDividerStartDp == other.focusDividerStartDp && focusDividerEndDp == other.focusDividerEndDp
                && focusIconSizeDp == other.focusIconSizeDp && focusIconTextGapDp == other.focusIconTextGapDp
                && iconDominantColorPercent == other.iconDominantColorPercent && islandRichText == other.islandRichText
                && marqueeDelayMs == other.marqueeDelayMs && marqueeBounce == other.marqueeBounce
                && marqueeUpdateOptimization == other.marqueeUpdateOptimization
                && mediaFocusEnabled == other.mediaFocusEnabled
                && independentFocusBanner == other.independentFocusBanner
                && mediaFocusNativeBanner == other.mediaFocusNativeBanner && mediaFocusCastDirect == other.mediaFocusCastDirect
                && allowFocusClick == other.allowFocusClick && notificationRowClickFallback == other.notificationRowClickFallback
                && longPressNotificationRowClick == other.longPressNotificationRowClick;
    }

    static HookSettings defaults() {
        return fromSettings(FocusRestoreSettings.defaults());
    }

    /**
     * Maps a stored snapshot onto the SystemUI-side view. Keeping the single positional mapping
     * here means the hook defaults cannot drift away from the settings defaults.
     */
    static HookSettings fromSettings(FocusRestoreSettings source) {
        return new HookSettings(source.hookMode, source.limitWidth, source.widthDp,
                source.widthLandscapeDp, source.specialBannerNormalBackground, source.advancedMaterialEnabled,
                source.mediaFocusEnabled, source.mediaFocusNativeBanner,
                source.mediaFocusCastPicker, source.mediaFocusCastDirect,
                source.marqueeDelayMs, source.compatRetry, source.marqueeBounce, source.marqueeUpdateOptimization,
                source.islandCompat, source.islandRichText, source.disableIslandProperty,
                source.disableIslandFeatureCache, source.allowFocusClick,
                source.hideNotificationIcons, source.showFocusDivider,
                source.focusIconSizeDp, source.focusIconTextGapDp, source.focusDividerStartDp, source.focusDividerEndDp,
                source.focusDividerWidthDp, source.focusDividerStyle,
                source.tintIslandIcon, source.autoFallbackSmallIcon, source.skipUnadaptedColorSmallIcon,
                source.adaptiveSmallIconCoverage, source.adaptiveSmallIconRadius, source.iconDominantColorPercent,
                source.useSmallIconFallback,
                source.focusIconPriority, source.tintDeviceIcon,
                source.notificationRowClickFallback, source.independentFocusBanner,
                source.longPressNotificationRowClick, source.longPressSeconds, source.focusSwipeEnabled, source.adaptiveFocusWidth,
                source.customTouchWidth, source.touchWidthDp, source.touchWidthLandscapeDp,
                source.islandTextMode, source.ruleSampleMode, source.focusMaxDisplaySeconds, source.showExpiredFocusIcon,
                source.islandGeneralSeparator, source.islandSideSeparator,
                source.islandForcePackages, source.focusTimeoutExemptPackages,
                source.hideTimeNormal, source.hideTimeMedia, source.hideTimeDevice,
                source.mediaBriefDisplay, source.mediaBriefFields,
                source.interceptElementAnimation, source.classicNotificationGlass);
    }

    static HookSettings fromCursor(Cursor cursor) {
        if (cursor == null) throw new IllegalArgumentException("settings cursor is null");
        // 旧、新 Provider 的列顺序不同；只用名称定位，缺少必需字段时拒绝整个快照。
        int limitWidthIndex = requiredColumn(cursor, SettingsContract.LIMIT_TEXT_WIDTH);
        int widthIndex = requiredColumn(cursor, SettingsContract.TEXT_WIDTH_DP);
        int delayIndex = requiredColumn(cursor, SettingsContract.MARQUEE_DELAY_MS);
        boolean limitWidth = cursor.getInt(limitWidthIndex) != 0;
        int widthDp = cursor.getInt(widthIndex);
        int marqueeDelayMs = cursor.getInt(delayIndex);
        String legacySeparator = readString(cursor, SettingsContract.LEGACY_ISLAND_SEPARATOR,
                FocusRestoreSettings.DEFAULT_ISLAND_SEPARATOR);
        int maxDisplayIndex = valueColumn(cursor, SettingsContract.FOCUS_MAX_DISPLAY_SECONDS);
        float focusMaxDisplaySeconds = maxDisplayIndex >= 0
                ? maxDisplaySeconds(cursor, maxDisplayIndex)
                : FocusRestoreSettings.DEFAULT_FOCUS_MAX_DISPLAY_SECONDS;

        return new HookSettings(
                readInt(cursor, SettingsContract.HOOK_MODE, FocusRestoreSettings.DEFAULT_HOOK_MODE),
                limitWidth, widthDp,
                // 旧配置没有横屏列时沿用竖屏宽度，而非重置为新版默认宽度。
                readInt(cursor, SettingsContract.WIDTH_LANDSCAPE_DP, widthDp),
                readBoolean(cursor, SettingsContract.SPECIAL_BANNER_NORMAL_BACKGROUND, FocusRestoreSettings.DEFAULT_SPECIAL_BANNER_NORMAL_BACKGROUND),
                // 旧 Provider 无此列时单独保持关闭，不继承普通通知背景。
                readBoolean(cursor, SettingsContract.ADVANCED_MATERIAL_ENABLED,
                        FocusRestoreSettings.DEFAULT_ADVANCED_MATERIAL_ENABLED),
                readBoolean(cursor, SettingsContract.MEDIA_FOCUS_ENABLED, false),
                readBoolean(cursor, SettingsContract.MEDIA_FOCUS_NATIVE_BANNER,
                        FocusRestoreSettings.DEFAULT_MEDIA_FOCUS_NATIVE_BANNER),
                readInt(cursor, SettingsContract.MEDIA_FOCUS_CAST_PICKER,
                        FocusRestoreSettings.DEFAULT_MEDIA_FOCUS_CAST_PICKER),
                readBoolean(cursor, SettingsContract.MEDIA_FOCUS_CAST_DIRECT,
                        FocusRestoreSettings.DEFAULT_MEDIA_FOCUS_CAST_DIRECT),
                marqueeDelayMs,
                readBoolean(cursor, SettingsContract.COMPAT_RETRY, false),
                readBoolean(cursor, SettingsContract.MARQUEE_BOUNCE,
                        FocusRestoreSettings.DEFAULT_MARQUEE_BOUNCE),
                readBoolean(cursor, SettingsContract.MARQUEE_UPDATE_OPTIMIZATION, FocusRestoreSettings.DEFAULT_MARQUEE_UPDATE_OPTIMIZATION),
                readBoolean(cursor, SettingsContract.ISLAND_COMPAT, FocusRestoreSettings.DEFAULT_ISLAND_COMPAT),
                readBoolean(cursor, SettingsContract.ISLAND_RICH_TEXT,
                        FocusRestoreSettings.DEFAULT_ISLAND_RICH_TEXT),
                readBoolean(cursor, SettingsContract.DISABLE_ISLAND_PROPERTY,
                        FocusRestoreSettings.DEFAULT_DISABLE_ISLAND_PROPERTY),
                readBoolean(cursor, SettingsContract.DISABLE_ISLAND_FEATURE_CACHE,
                        FocusRestoreSettings.DEFAULT_DISABLE_ISLAND_FEATURE_CACHE),
                readBoolean(cursor, SettingsContract.ALLOW_FOCUS_CLICK, false),
                readBoolean(cursor, SettingsContract.HIDE_NOTIFICATION_ICONS,
                        FocusRestoreSettings.DEFAULT_HIDE_NOTIFICATION_ICONS),
                readBoolean(cursor, SettingsContract.SHOW_FOCUS_DIVIDER,
                        FocusRestoreSettings.DEFAULT_SHOW_FOCUS_DIVIDER),
                // 缺外观列时使用明确默认值，不推导自其他设置。
                readInt(cursor, SettingsContract.FOCUS_ICON_SIZE_DP, FocusRestoreSettings.DEFAULT_FOCUS_ICON_SIZE_DP),
                readInt(cursor, SettingsContract.FOCUS_ICON_TEXT_GAP_DP, FocusRestoreSettings.DEFAULT_FOCUS_ICON_TEXT_GAP_DP),
                readDivider(cursor, true),
                readDivider(cursor, false),
                readInt(cursor, SettingsContract.FOCUS_DIVIDER_WIDTH_DP, FocusRestoreSettings.DEFAULT_FOCUS_DIVIDER_WIDTH_DP),
                readInt(cursor, SettingsContract.FOCUS_DIVIDER_STYLE, FocusRestoreSettings.DEFAULT_FOCUS_DIVIDER_STYLE),
                readBoolean(cursor, SettingsContract.TINT_ISLAND_ICON,
                        FocusRestoreSettings.DEFAULT_TINT_ISLAND_ICON),
                readBoolean(cursor, SettingsContract.AUTO_FALLBACK_SMALL_ICON,
                        FocusRestoreSettings.DEFAULT_AUTO_FALLBACK_SMALL_ICON),
                readBoolean(cursor, SettingsContract.SKIP_UNADAPTED_COLOR_SMALL_ICON,
                        FocusRestoreSettings.DEFAULT_SKIP_UNADAPTED_COLOR_SMALL_ICON),
                readInt(cursor, SettingsContract.ADAPTIVE_SMALL_ICON_COVERAGE,
                        FocusRestoreSettings.DEFAULT_ADAPTIVE_SMALL_ICON_COVERAGE),
                readInt(cursor, SettingsContract.ADAPTIVE_SMALL_ICON_RADIUS,
                        FocusRestoreSettings.DEFAULT_ADAPTIVE_SMALL_ICON_RADIUS),
                readInt(cursor, SettingsContract.ICON_DOMINANT_COLOR_PERCENT,
                        FocusRestoreSettings.DEFAULT_ICON_DOMINANT_COLOR_PERCENT),
                readBoolean(cursor, SettingsContract.USE_SMALL_ICON_FALLBACK,
                        FocusRestoreSettings.DEFAULT_USE_SMALL_ICON_FALLBACK),
                FocusIconPriority.migrate(readInt(cursor, SettingsContract.FOCUS_ICON_PRIORITY,
                        FocusRestoreSettings.legacyIconPriority(
                                readBoolean(cursor, SettingsContract.USE_SMALL_ICON_FALLBACK, false),
                                readBoolean(cursor, SettingsContract.SHOW_ISLAND_ICON, false))),
                        readBoolean(cursor, SettingsContract.SHOW_ISLAND_ICON, false)),
                readBoolean(cursor, SettingsContract.TINT_DEVICE_ICON,
                        FocusRestoreSettings.DEFAULT_TINT_DEVICE_ICON),
                readBoolean(cursor, SettingsContract.NOTIFICATION_ROW_CLICK_FALLBACK,
                        FocusRestoreSettings.DEFAULT_NOTIFICATION_ROW_CLICK_FALLBACK),
                readBoolean(cursor, SettingsContract.INDEPENDENT_FOCUS_BANNER,
                        FocusRestoreSettings.DEFAULT_INDEPENDENT_FOCUS_BANNER),
                // 旧版缺长按字段时保持关闭，不能从短按开关推导开启。
                readBoolean(cursor, SettingsContract.LONG_PRESS_NOTIFICATION_ROW_CLICK, false),
                readFloat(cursor, SettingsContract.LONG_PRESS_SECONDS,
                        FocusRestoreSettings.DEFAULT_LONG_PRESS_SECONDS),
                // 缺新列的旧 Provider 保持关闭，滑动不能从短按或长按设置推导开启。
                readBoolean(cursor, SettingsContract.FOCUS_SWIPE_ENABLED, false),
                readBoolean(cursor, SettingsContract.ADAPTIVE_FOCUS_WIDTH, false),
                // 缺少独立触控列时沿用0.32.0实际边界，不能从显示宽度推导开启。
                readBoolean(cursor, SettingsContract.CUSTOM_TOUCH_WIDTH, false),
                readInt(cursor, SettingsContract.TOUCH_WIDTH_DP, FocusRestoreSettings.DEFAULT_TOUCH_WIDTH_DP),
                readInt(cursor, SettingsContract.TOUCH_WIDTH_LANDSCAPE_DP,
                        FocusRestoreSettings.DEFAULT_TOUCH_WIDTH_LANDSCAPE_DP),
                readInt(cursor, SettingsContract.ISLAND_TEXT_MODE,
                        FocusRestoreSettings.DEFAULT_ISLAND_TEXT_MODE),
                readInt(cursor, SettingsContract.RULE_SAMPLE_MODE, FocusRestoreSettings.SAMPLE_OFF),
                focusMaxDisplaySeconds,
                readBoolean(cursor, SettingsContract.SHOW_EXPIRED_FOCUS_ICON,
                        FocusRestoreSettings.DEFAULT_SHOW_EXPIRED_FOCUS_ICON),
                readString(cursor, SettingsContract.ISLAND_GENERAL_SEPARATOR, legacySeparator),
                readString(cursor, SettingsContract.ISLAND_SIDE_SEPARATOR, legacySeparator),
                splitPackages(readString(cursor, SettingsContract.ISLAND_FORCE_PACKAGES, "")),
                splitPackages(readString(cursor, SettingsContract.FOCUS_TIMEOUT_EXEMPT_PACKAGES, "")),
                readBoolean(cursor, SettingsContract.HIDE_TIME_NORMAL,
                        FocusRestoreSettings.DEFAULT_HIDE_TIME_NORMAL),
                readBoolean(cursor, SettingsContract.HIDE_TIME_MEDIA,
                        FocusRestoreSettings.DEFAULT_HIDE_TIME_MEDIA),
                readBoolean(cursor, SettingsContract.HIDE_TIME_DEVICE,
                        FocusRestoreSettings.DEFAULT_HIDE_TIME_DEVICE),
                readBoolean(cursor, SettingsContract.MEDIA_BRIEF_DISPLAY,
                        FocusRestoreSettings.DEFAULT_MEDIA_BRIEF_DISPLAY),
                MediaBriefFields.parse(readString(cursor, SettingsContract.MEDIA_BRIEF_FIELDS,
                        MediaBriefFields.DEFAULT_ENCODED)),
                readBoolean(cursor, SettingsContract.INTERCEPT_ELEMENT_ANIMATION,
                        FocusRestoreSettings.DEFAULT_INTERCEPT_ELEMENT_ANIMATION),
                readBoolean(cursor, SettingsContract.CLASSIC_NOTIFICATION_GLASS,
                        FocusRestoreSettings.DEFAULT_CLASSIC_NOTIFICATION_GLASS));
    }

    /** 按来源分类返回该类型是否要隐藏状态栏时间。 */
    boolean hideTimeForKind(int kind) {
        switch (kind) {
            case FocusKind.MEDIA: return hideTimeMedia;
            case FocusKind.DEVICE: return hideTimeDevice;
            default: return hideTimeNormal;
        }
    }

    String describe() {
        return "hookMode=OS" + hookMode + " limit=" + limitWidth + " widthDp=" + widthDp
                + " delayMs=" + marqueeDelayMs + " compatRetry=" + compatRetry
                + " classicNotificationGlass=" + classicNotificationGlass
                + " marqueeBounce=" + marqueeBounce
                + " marqueeUpdateOptimization=" + marqueeUpdateOptimization
                + " islandCompat=" + islandCompat
                + " islandRichText=" + islandRichText
                + " disableIslandProperty=" + disableIslandProperty
                + " disableIslandFeatureCache=" + disableIslandFeatureCache
                + " allowFocusClick=" + allowFocusClick
                + " hideNotificationIcons=" + hideNotificationIcons
                + " showFocusDivider=" + showFocusDivider
                + " focusIconSizeDp=" + focusIconSizeDp
                + " focusIconTextGapDp=" + focusIconTextGapDp
                + " focusDividerStartDp=" + focusDividerStartDp
                + " focusDividerEndDp=" + focusDividerEndDp
                + " focusDividerWidthDp=" + focusDividerWidthDp
                + " focusDividerStyle=" + focusDividerStyle
                + " tintIslandIcon=" + tintIslandIcon
                + " autoFallbackSmallIcon=" + autoFallbackSmallIcon
                + " skipUnadaptedColorSmallIcon=" + skipUnadaptedColorSmallIcon
                + " adaptiveSmallIconCoverage=" + adaptiveSmallIconCoverage
                + " adaptiveSmallIconRadius=" + adaptiveSmallIconRadius
                + " expandIslandOnClick=false(deprecated)"
                + " focusIconPriority=" + focusIconPriority + " tintDeviceIcon=" + tintDeviceIcon
                + " useSmallIconFallback=" + useSmallIconFallback
                + " notificationRowClickFallback=" + notificationRowClickFallback
                + " independentFocusBanner=" + independentFocusBanner
                + " advancedMaterialEnabled=" + advancedMaterialEnabled
                + " longPressNotificationRowClick=" + longPressNotificationRowClick
                + " longPressSeconds=" + longPressSeconds
                + " focusSwipeEnabled=" + focusSwipeEnabled
                + " customTouchWidth=" + customTouchWidth
                + " touchWidthDp=" + touchWidthDp + " touchWidthLandscapeDp=" + touchWidthLandscapeDp
                + " mediaFocusCastPicker=" + mediaFocusCastPicker
                + " mediaFocusCastDirect=" + mediaFocusCastDirect
                + " hideTimeNormal=" + hideTimeNormal
                + " hideTimeMedia=" + hideTimeMedia
                + " hideTimeDevice=" + hideTimeDevice
                + " mediaBriefDisplay=" + mediaBriefDisplay
                + " mediaBriefFields=" + MediaBriefFields.encode(mediaBriefFields)
                + " interceptElementAnimation=" + interceptElementAnimation
                + " islandTextMode=" + islandTextMode
                + " focusMaxDisplaySeconds=" + focusMaxDisplaySeconds
                + " showExpiredFocusIcon=" + showExpiredFocusIcon
                + " forcePackages=" + islandForcePackages
                + " timeoutExemptPackages=" + focusTimeoutExemptPackages
                + " islandSeparator=" + displaySeparator(generalSeparator)
                + " islandSideSeparator=" + displaySeparator(sideSeparator);
    }

    /** Reads the seconds column without assuming int/float/string storage from older builds. */
    private static float maxDisplaySeconds(Cursor cursor, int index) {
        try {
            return FocusRestoreSettings.normalizeMaxDisplaySeconds(cursor.getFloat(index));
        } catch (Throwable ignored) {
            // Column stored as int or string; fall through to the safer readers below.
        }
        try {
            return FocusRestoreSettings.normalizeMaxDisplaySeconds(cursor.getInt(index));
        } catch (Throwable ignored) {
            // Not an integer column either.
        }
        try {
            return FocusRestoreSettings.parseMaxDisplaySeconds(cursor.getString(index),
                    FocusRestoreSettings.DEFAULT_FOCUS_MAX_DISPLAY_SECONDS);
        } catch (Throwable ignored) {
            return FocusRestoreSettings.DEFAULT_FOCUS_MAX_DISPLAY_SECONDS;
        }
    }

    private static int readDivider(Cursor cursor, boolean start) {
        int current = start ? SettingsContract.FOCUS_DIVIDER_START_OFFSET_DP
                : SettingsContract.FOCUS_DIVIDER_END_OFFSET_DP;
        int index = valueColumn(cursor, current);
        if (index >= 0) {
            return FocusRestoreSettings.normalizeFocusDividerSpacingDp(cursor.getInt(index));
        }
        String legacy = start ? FocusRestoreSettings.KEY_FOCUS_DIVIDER_START_DP
                : FocusRestoreSettings.KEY_FOCUS_DIVIDER_END_DP;
        index = cursor.getColumnIndex(legacy);
        if (index >= 0 && !cursor.isNull(index)) {
            return FocusRestoreSettings.migrateLegacyDividerSpacing(cursor.getInt(index));
        }
        return start ? FocusRestoreSettings.DEFAULT_FOCUS_DIVIDER_START_DP
                : FocusRestoreSettings.DEFAULT_FOCUS_DIVIDER_END_DP;
    }
    private static int valueColumn(Cursor cursor, int field) {
        int index = cursor.getColumnIndex(SettingsContract.COLUMNS[field]);
        return index >= 0 && !cursor.isNull(index) ? index : -1;
    }

    private static int requiredColumn(Cursor cursor, int field) {
        int index = valueColumn(cursor, field);
        if (index < 0) {
            throw new IllegalArgumentException("required settings column missing or null: "
                    + SettingsContract.COLUMNS[field]);
        }
        return index;
    }

    private static boolean readBoolean(Cursor cursor, int field, boolean fallback) {
        int index = valueColumn(cursor, field);
        return index >= 0 ? cursor.getInt(index) != 0 : fallback;
    }

    private static int readInt(Cursor cursor, int field, int fallback) {
        int index = valueColumn(cursor, field);
        return index >= 0 ? cursor.getInt(index) : fallback;
    }

    private static float readFloat(Cursor cursor, int field, float fallback) {
        int index = valueColumn(cursor, field);
        return index >= 0 ? cursor.getFloat(index) : fallback;
    }

    private static String readString(Cursor cursor, int field, String fallback) {
        int index = valueColumn(cursor, field);
        return index >= 0 ? cursor.getString(index) : fallback;
    }

    private static Set<String> splitPackages(String value) {
        if (value == null || value.length() == 0) return Collections.emptySet();
        HashSet<String> result = new HashSet<>();
        String[] parts = value.split(java.util.regex.Pattern.quote(
                FocusRestoreSettings.PACKAGE_SET_SEPARATOR));
        for (String part : parts) {
            if (part != null && part.trim().length() > 0) result.add(part.trim());
        }
        return result;
    }

    private static Set<String> immutablePackages(Set<String> packages) {
        return InputLimits.sanitizePackages(packages);
    }

    private static String displaySeparator(String value) {
        return value.length() == 0 ? "<empty>" : value;
    }

}
