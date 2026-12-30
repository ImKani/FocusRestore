/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Centralized persisted settings and compatibility defaults. */
public final class FocusRestoreSettings {
    private static final String LOG_TAG = FocusHookDiagnostics.TAG;
    private static final Object PREFERENCE_DIAGNOSTIC_LOCK = new Object();
    /** 每个字段只记录首次类型异常，避免刷新/Provider轮询反复刷日志。 */
    private static final Set<String> DIAGNOSED_PREFERENCE_KEYS = new HashSet<>();

    public static final String PREFS_NAME = BuildConfig.APPLICATION_ID + "_preferences";

    public static final String KEY_LIMIT_WIDTH = "limit_text_width";
    public static final String KEY_WIDTH_DP = "text_width_dp";
    public static final String KEY_WIDTH_LANDSCAPE_DP = "text_width_landscape_dp";
    public static final String KEY_SPECIAL_BANNER_NORMAL_BACKGROUND = "special_banner_normal_background";
    public static final String KEY_ADVANCED_MATERIAL_ENABLED = "advanced_material_enabled";
    public static final String KEY_NOTIFICATION_ICON_HIDE_MODE = "notification_icon_hide_mode";
    public static final String KEY_MEDIA_FOCUS_ENABLED = "media_focus_enabled";
    public static final String KEY_MEDIA_FOCUS_NATIVE_BANNER = "media_focus_native_banner";
    /** Which picker the media banner's seamless-transfer icon opens. */
    public static final String KEY_MEDIA_FOCUS_CAST_PICKER = "media_focus_cast_picker";
    /** Clicks a media focus straight into the cast UI instead of the media banner. */
    public static final String KEY_MEDIA_FOCUS_CAST_DIRECT = "media_focus_cast_direct";
    /** 焦点显示时按类型隐藏状态栏时间；隐藏时间时同步隐藏分隔线。 */
    public static final String KEY_HIDE_TIME_NORMAL = "hide_time_normal";
    public static final String KEY_HIDE_TIME_MEDIA = "hide_time_media";
    public static final String KEY_HIDE_TIME_DEVICE = "hide_time_device";
    /** 媒体焦点简短显示开关及字段顺序。 */
    public static final String KEY_MEDIA_BRIEF_DISPLAY = "media_brief_display";
    public static final String KEY_MEDIA_BRIEF_FIELDS = "media_brief_fields";
    /** 拦截 OS3 “应用缩小到焦点图标”的元素动画；默认开启，可能仍残留图标。 */
    public static final String KEY_INTERCEPT_ELEMENT_ANIMATION = "intercept_element_animation";
    public static final String KEY_MARQUEE_DELAY_MS = "marquee_delay_ms";
    public static final String KEY_COMPAT_RETRY = "compat_retry";
    public static final String KEY_CLASSIC_NOTIFICATION_GLASS = "classic_notification_glass";
    public static final String KEY_MARQUEE_BOUNCE = "marquee_bounce";
    public static final String KEY_MARQUEE_UPDATE_OPTIMIZATION = "marquee_update_optimization";
    public static final String KEY_ISLAND_COMPAT = "island_compat";
    public static final String KEY_RULE_SAMPLE_MODE = "rule_sample_mode";
    public static final int SAMPLE_OFF = 0;
    public static final int SAMPLE_REDACTED = 1;
    public static final int SAMPLE_ALWAYS = 2;
    public static final String KEY_ISLAND_CAPTURE_ENABLED = "island_capture_enabled";
    /** 解析超级岛文本里的 font color 标记并以对应颜色显示。 */
    public static final String KEY_ISLAND_RICH_TEXT = "island_rich_text";
    public static final String KEY_ISLAND_SEPARATOR = "island_separator";
    public static final String KEY_ALLOW_FOCUS_CLICK = "allow_focus_click";
    public static final String KEY_ISLAND_GENERAL_SEPARATOR = "island_general_separator";
    public static final String KEY_ISLAND_SIDE_SEPARATOR = "island_side_separator";
    public static final String KEY_ISLAND_FORCE_PACKAGES = "island_force_packages";
    /** Apps that keep the system's own focus duration instead of the configured display limit. */
    public static final String KEY_FOCUS_TIMEOUT_EXEMPT_PACKAGES = "focus_timeout_exempt_packages";
    public static final String KEY_ISLAND_APP_CACHE = "island_app_cache";
    public static final String KEY_DISABLE_ISLAND_PROPERTY = "disable_island_property";
    public static final String KEY_DISABLE_ISLAND_FEATURE_CACHE = "disable_island_feature_cache";
    public static final String KEY_HOOK_MODE = "hook_mode";
    public static final String KEY_HIDE_NOTIFICATION_ICONS = "hide_notification_icons";
    public static final String KEY_FOCUS_ICON_SIZE_DP = "focus_icon_size_dp";
    public static final String KEY_FOCUS_ICON_TEXT_GAP_DP = "focus_icon_text_gap_dp";
    public static final String KEY_FOCUS_DIVIDER_START_DP = "focus_divider_start_dp";
    public static final String KEY_FOCUS_DIVIDER_END_DP = "focus_divider_end_dp";
    public static final String KEY_FOCUS_DIVIDER_START_OFFSET_DP = "focus_divider_start_offset_dp";
    public static final String KEY_FOCUS_DIVIDER_END_OFFSET_DP = "focus_divider_end_offset_dp";
    public static final String KEY_FOCUS_DIVIDER_WIDTH_DP = "focus_divider_width_dp";
    public static final String KEY_FOCUS_DIVIDER_STYLE = "focus_divider_style";
    public static final String KEY_SHOW_FOCUS_DIVIDER = "show_focus_divider";
    public static final String KEY_SHOW_ISLAND_ICON = "show_island_icon";
    public static final String KEY_TINT_ISLAND_ICON = "tint_island_icon";
    public static final String KEY_AUTO_FALLBACK_SMALL_ICON = "auto_fallback_small_icon";
    public static final String KEY_SKIP_UNADAPTED_COLOR_SMALL_ICON = "skip_unadapted_color_small_icon";
    public static final String KEY_ADAPTIVE_SMALL_ICON_COVERAGE = "adaptive_small_icon_coverage";
    public static final String KEY_ICON_DOMINANT_COLOR_PERCENT = "icon_dominant_color_percent";
    public static final String KEY_ADAPTIVE_SMALL_ICON_RADIUS = "adaptive_small_icon_radius";
    public static final String KEY_EXPAND_ISLAND_ON_CLICK = "expand_island_on_click";
    public static final String KEY_FOCUS_ICON_PRIORITY = "focus_icon_priority";
    public static final String KEY_TINT_DEVICE_ICON = "tint_device_icon";
    public static final String KEY_USE_SMALL_ICON_FALLBACK = "use_small_icon_fallback";
    public static final String KEY_NOTIFICATION_ROW_CLICK_FALLBACK = "notification_row_click_fallback";
    public static final String KEY_INDEPENDENT_FOCUS_BANNER = "independent_focus_banner";
    public static final String KEY_LONG_PRESS_NOTIFICATION_ROW_CLICK = "long_press_notification_row_click";
    public static final String KEY_LONG_PRESS_SECONDS = "long_press_seconds";
    public static final String KEY_FOCUS_SWIPE_ENABLED = "focus_swipe_enabled";
    public static final String KEY_ADAPTIVE_FOCUS_WIDTH = "adaptive_focus_width";
    public static final String KEY_CUSTOM_TOUCH_WIDTH = "custom_touch_width";
    public static final String KEY_TOUCH_WIDTH_DP = "touch_width_dp";
    public static final String KEY_TOUCH_WIDTH_LANDSCAPE_DP = "touch_width_landscape_dp";
    public static final String KEY_ISLAND_TEXT_MODE = "island_text_mode";
    public static final String KEY_FOCUS_MAX_DISPLAY_SECONDS = "focus_max_display_seconds";
    public static final String KEY_SHOW_EXPIRED_FOCUS_ICON = "show_expired_focus_icon";
    public static final String KEY_SHOW_DESKTOP_ICON = "show_desktop_icon";
    public static final String KEY_USE_LEGACY_LOGO = "use_legacy_logo";
    static final String KEY_HOOK_SETTINGS_READY = "hook_settings_ready";
    static final String KEY_SETTINGS_GENERATION = "settings_generation";
    public static final String PACKAGE_SET_SEPARATOR = "\u001f";

    public static final int HOOK_MODE_OS3 = 3;
    public static final int HOOK_MODE_OS4 = 4;
    public static final int DEFAULT_HOOK_MODE = HOOK_MODE_OS3;

    public static final boolean DEFAULT_LIMIT_WIDTH = true;
    public static final int DEFAULT_WIDTH_DP = 160;
    public static final int MIN_WIDTH_DP = 80;
    public static final int MAX_WIDTH_DP = 400;
    public static final int MAX_LANDSCAPE_WIDTH_DP = 1600;
    public static final int DEFAULT_WIDTH_LANDSCAPE_DP = 600;
    public static final boolean DEFAULT_SPECIAL_BANNER_NORMAL_BACKGROUND = true;
    public static final boolean DEFAULT_ADVANCED_MATERIAL_ENABLED = false;
    public static final boolean DEFAULT_MEDIA_FOCUS_ENABLED = false;
    public static final boolean DEFAULT_MEDIA_FOCUS_NATIVE_BANNER = false;
    /** 1 uses the Android picker; 2 uses MIUI 妙播. */
    public static final int CAST_PICKER_NATIVE = 1;
    public static final int CAST_PICKER_MIPLAY = 2;
    public static final int DEFAULT_MEDIA_FOCUS_CAST_PICKER = CAST_PICKER_MIPLAY;
    public static final boolean DEFAULT_MEDIA_FOCUS_CAST_DIRECT = false;
    public static final boolean DEFAULT_HIDE_TIME_NORMAL = false;
    public static final boolean DEFAULT_HIDE_TIME_MEDIA = false;
    public static final boolean DEFAULT_HIDE_TIME_DEVICE = false;
    public static final boolean DEFAULT_MEDIA_BRIEF_DISPLAY = false;
    public static final boolean DEFAULT_INTERCEPT_ELEMENT_ANIMATION = true;
    public static final int DEFAULT_MARQUEE_DELAY_MS = 200;
    static final int MAX_MARQUEE_DELAY_MS = 5000;
    public static final boolean DEFAULT_COMPAT_RETRY = false;
    public static final boolean DEFAULT_CLASSIC_NOTIFICATION_GLASS = false;
    public static final boolean DEFAULT_MARQUEE_BOUNCE = true;
    public static final boolean DEFAULT_MARQUEE_UPDATE_OPTIMIZATION = true;
    public static final boolean DEFAULT_ISLAND_COMPAT = true;
    public static final boolean DEFAULT_ISLAND_CAPTURE_ENABLED = false;
    public static final boolean DEFAULT_ISLAND_RICH_TEXT = true;
    public static final boolean DEFAULT_DISABLE_ISLAND_PROPERTY = true;
    public static final boolean DEFAULT_DISABLE_ISLAND_FEATURE_CACHE = true;
    public static final boolean DEFAULT_ALLOW_FOCUS_CLICK = false;
    public static final boolean DEFAULT_HIDE_NOTIFICATION_ICONS = true;
    public static final int DEFAULT_FOCUS_ICON_SIZE_DP = 0;
    /** -1 follows the system; non-negative values set the icon-to-text gap in dp. */
    public static final int DEFAULT_FOCUS_ICON_TEXT_GAP_DP = -1;
    public static final int MAX_FOCUS_ICON_TEXT_GAP_DP = 24;
    public static final int AUTO_FOCUS_DIVIDER_SPACING_DP = -25;
    public static final int DEFAULT_FOCUS_DIVIDER_START_DP = AUTO_FOCUS_DIVIDER_SPACING_DP;
    public static final int DEFAULT_FOCUS_DIVIDER_END_DP = AUTO_FOCUS_DIVIDER_SPACING_DP;
    public static final int DEFAULT_FOCUS_DIVIDER_WIDTH_DP = 0;
    public static final int DEFAULT_FOCUS_DIVIDER_STYLE = 0;
    public static final boolean DEFAULT_SHOW_FOCUS_DIVIDER = true;
    public static final boolean DEFAULT_TINT_ISLAND_ICON = true;
    public static final boolean DEFAULT_AUTO_FALLBACK_SMALL_ICON = false;
    public static final boolean DEFAULT_SKIP_UNADAPTED_COLOR_SMALL_ICON = false;
    static final int MIN_ADAPTIVE_SMALL_ICON_COVERAGE = 79;
    static final int DEFAULT_ADAPTIVE_SMALL_ICON_COVERAGE = 82;
    static final int MIN_ADAPTIVE_SMALL_ICON_RADIUS = 90;
    static final int DEFAULT_ADAPTIVE_SMALL_ICON_RADIUS = 98;
    static final int MIN_ICON_DOMINANT_COLOR_PERCENT = 80;
    static final int DEFAULT_ICON_DOMINANT_COLOR_PERCENT = 95;
    public static final int ICON_APP_FIRST = 0;
    public static final int ICON_FOCUS_FIRST = 1;
    public static final int ICON_SMALL_FIRST = 2;
    public static final int ICON_ORDER_COUNT = 30;
    public static final int DEFAULT_FOCUS_ICON_PRIORITY = FocusIconPriority.DEFAULT_ORDER;
    public static final boolean DEFAULT_TINT_DEVICE_ICON = true;
    public static final boolean DEFAULT_USE_SMALL_ICON_FALLBACK = false;
    public static final boolean DEFAULT_NOTIFICATION_ROW_CLICK_FALLBACK = false;
    public static final boolean DEFAULT_INDEPENDENT_FOCUS_BANNER = true;
    public static final boolean DEFAULT_LONG_PRESS_NOTIFICATION_ROW_CLICK = false;
    public static final boolean DEFAULT_FOCUS_SWIPE_ENABLED = false;
    public static final boolean DEFAULT_ADAPTIVE_FOCUS_WIDTH = false;
    public static final boolean DEFAULT_CUSTOM_TOUCH_WIDTH = false;
    public static final int DEFAULT_TOUCH_WIDTH_DP = DEFAULT_WIDTH_DP;
    public static final int DEFAULT_TOUCH_WIDTH_LANDSCAPE_DP = DEFAULT_WIDTH_LANDSCAPE_DP;
    public static final float DEFAULT_LONG_PRESS_SECONDS = 0.5f;
    public static final float MIN_LONG_PRESS_SECONDS = 0.2f;
    public static final float MAX_LONG_PRESS_SECONDS = 10f;
    public static final String DEFAULT_ISLAND_SEPARATOR = "·";
    /** Seconds, so the settings input can accept two decimal places. Zero means unlimited. */
    public static final float DEFAULT_FOCUS_MAX_DISPLAY_SECONDS = 0f;
    public static final boolean DEFAULT_SHOW_EXPIRED_FOCUS_ICON = true;
    public static final float MIN_FOCUS_MAX_DISPLAY_SECONDS = 2f;
    public static final float MAX_FOCUS_MAX_DISPLAY_SECONDS = 3600f;
    public static final int ISLAND_TEXT_MODE_FULL = 0;
    public static final int ISLAND_TEXT_MODE_COMPACT = 1;
    public static final int DEFAULT_ISLAND_TEXT_MODE = ISLAND_TEXT_MODE_FULL;
    public static final boolean DEFAULT_SHOW_DESKTOP_ICON = false;
    public static final boolean DEFAULT_USE_LEGACY_LOGO = false;

    public final int hookMode;
    public final boolean limitWidth;
    public final int widthDp;
    public final int marqueeDelayMs;
    public final int widthLandscapeDp;
    public final boolean specialBannerNormalBackground;
    public final boolean advancedMaterialEnabled;
    public final boolean mediaFocusEnabled;
    public final boolean mediaFocusNativeBanner;
    public final int mediaFocusCastPicker;
    public final boolean mediaFocusCastDirect;
    public final boolean hideTimeNormal;
    public final boolean hideTimeMedia;
    public final boolean hideTimeDevice;
    public final boolean mediaBriefDisplay;
    public final java.util.List<Integer> mediaBriefFields;
    public final boolean interceptElementAnimation;
    public final boolean compatRetry;
    public final boolean classicNotificationGlass;
    public final boolean marqueeBounce;
    public final boolean marqueeUpdateOptimization;
    public final boolean islandCompat;
    public final int ruleSampleMode;
    public final boolean islandCaptureEnabled;
    public final boolean islandRichText;
    public final boolean disableIslandProperty;
    public final boolean disableIslandFeatureCache;
    public final boolean allowFocusClick;
    public final boolean hideNotificationIcons;
    public final boolean showFocusDivider;
    public final int focusIconSizeDp;
    public final int focusIconTextGapDp;
    public final int focusDividerStartDp;
    public final int focusDividerEndDp;
    public final int focusDividerWidthDp;
    public final int focusDividerStyle;

    public final boolean tintIslandIcon;
    public final boolean autoFallbackSmallIcon;
    public final boolean skipUnadaptedColorSmallIcon;
    public final int adaptiveSmallIconCoverage;
    public final int adaptiveSmallIconRadius;
    public final int iconDominantColorPercent;
    public final int focusIconPriority;
    public final boolean tintDeviceIcon;
    public final boolean useSmallIconFallback;
    public final boolean notificationRowClickFallback;
    public final boolean independentFocusBanner;
    public final boolean longPressNotificationRowClick;
    public final float longPressSeconds;
    public final boolean focusSwipeEnabled;
    public final boolean adaptiveFocusWidth;
    public final boolean customTouchWidth;
    public final int touchWidthDp;
    public final int touchWidthLandscapeDp;
    public final int islandTextMode;
    public final float focusMaxDisplaySeconds;
    public final boolean showExpiredFocusIcon;
    public final boolean showDesktopIcon;
    public final boolean useLegacyLogo;
    public final String islandGeneralSeparator;
    public final String islandSideSeparator;
    public final Set<String> islandForcePackages;
    public final Set<String> focusTimeoutExemptPackages;

    private FocusRestoreSettings(Editor editor) {
        this.hookMode = normalizeHookMode(editor.hookMode);
        this.limitWidth = editor.limitWidth;
        this.widthDp = normalizePortraitWidthDp(editor.widthDp);
        this.marqueeDelayMs = normalizeMarqueeDelayMs(editor.marqueeDelayMs);
        this.widthLandscapeDp = normalizeLandscapeWidthDp(editor.widthLandscapeDp);
        this.specialBannerNormalBackground = editor.specialBannerNormalBackground;
        this.advancedMaterialEnabled = editor.advancedMaterialEnabled;
        this.mediaFocusEnabled = editor.mediaFocusEnabled;
        this.mediaFocusCastPicker = normalizeCastPicker(editor.mediaFocusCastPicker);
        // 二选一：直接展开流转界面时不再走媒体横幅。
        this.mediaFocusCastDirect = editor.mediaFocusCastDirect;
        this.mediaFocusNativeBanner = editor.mediaFocusNativeBanner && !this.mediaFocusCastDirect;
        this.hideTimeNormal = editor.hideTimeNormal;
        this.hideTimeMedia = editor.hideTimeMedia;
        this.hideTimeDevice = editor.hideTimeDevice;
        this.mediaBriefDisplay = editor.mediaBriefDisplay;
        this.mediaBriefFields = MediaBriefFields.normalize(editor.mediaBriefFields);
        this.interceptElementAnimation = editor.interceptElementAnimation;
        this.compatRetry = editor.compatRetry;
        this.classicNotificationGlass = editor.classicNotificationGlass;
        this.marqueeBounce = editor.marqueeBounce;
        this.marqueeUpdateOptimization = editor.marqueeUpdateOptimization;
        this.islandCompat = editor.islandCompat;
        this.ruleSampleMode = normalizeRuleSampleMode(editor.ruleSampleMode);
        this.islandCaptureEnabled = editor.islandCaptureEnabled;
        this.islandRichText = editor.islandRichText;
        this.disableIslandProperty = editor.disableIslandProperty;
        this.disableIslandFeatureCache = editor.disableIslandFeatureCache;
        this.allowFocusClick = editor.allowFocusClick;
        this.hideNotificationIcons = editor.hideNotificationIcons;
        this.showFocusDivider = editor.showFocusDivider;
        this.focusIconSizeDp = normalizeFocusIconSizeDp(editor.focusIconSizeDp);
        this.focusIconTextGapDp = normalizeFocusIconTextGapDp(editor.focusIconTextGapDp);
        this.focusDividerStartDp = normalizeFocusDividerSpacingDp(editor.focusDividerStartDp);
        this.focusDividerEndDp = normalizeFocusDividerSpacingDp(editor.focusDividerEndDp);
        this.focusDividerWidthDp = normalizeFocusDividerWidthDp(editor.focusDividerWidthDp);
        this.focusDividerStyle = normalizeFocusDividerStyle(editor.focusDividerStyle);

        this.tintIslandIcon = editor.tintIslandIcon;
        this.autoFallbackSmallIcon = editor.autoFallbackSmallIcon;
        this.skipUnadaptedColorSmallIcon = editor.skipUnadaptedColorSmallIcon;
        this.adaptiveSmallIconCoverage = normalizeAdaptiveSmallIconCoverage(editor.adaptiveSmallIconCoverage);
        this.adaptiveSmallIconRadius = normalizeAdaptiveSmallIconRadius(editor.adaptiveSmallIconRadius);
        this.iconDominantColorPercent = normalizeIconDominantColorPercent(editor.iconDominantColorPercent);
        // 旧开关只在读取旧数据时迁移位置，当前模型不再保存启用状态。
        this.focusIconPriority = editor.focusIconPriority == null
                ? editor.useSmallIconFallback ? FocusIconPriority.migrate(ICON_SMALL_FIRST, false)
                        : DEFAULT_FOCUS_ICON_PRIORITY
                : FocusIconPriority.migrate(editor.focusIconPriority, false);
        this.tintDeviceIcon = editor.tintDeviceIcon;
        this.useSmallIconFallback = FocusIconPriority.smallFirst(this.focusIconPriority);
        this.notificationRowClickFallback = editor.notificationRowClickFallback;
        this.independentFocusBanner = editor.independentFocusBanner;
        this.longPressNotificationRowClick = editor.longPressNotificationRowClick;
        this.longPressSeconds = normalizeLongPressSeconds(editor.longPressSeconds);
        this.focusSwipeEnabled = editor.focusSwipeEnabled;
        this.adaptiveFocusWidth = editor.adaptiveFocusWidth;
        this.customTouchWidth = editor.customTouchWidth;
        this.touchWidthDp = normalizePortraitWidthDp(editor.touchWidthDp);
        this.touchWidthLandscapeDp = normalizeLandscapeWidthDp(editor.touchWidthLandscapeDp);
        this.islandTextMode = normalizeIslandTextMode(editor.islandTextMode);
        this.focusMaxDisplaySeconds = normalizeMaxDisplaySeconds(editor.focusMaxDisplaySeconds);
        this.showExpiredFocusIcon = editor.showExpiredFocusIcon;
        this.showDesktopIcon = editor.showDesktopIcon;
        this.useLegacyLogo = editor.useLegacyLogo;
        this.islandGeneralSeparator = normalizeIslandSeparator(editor.islandGeneralSeparator);
        this.islandSideSeparator = normalizeIslandSeparator(editor.islandSideSeparator);
        this.islandForcePackages = immutablePackages(editor.islandForcePackages);
        this.focusTimeoutExemptPackages = immutablePackages(editor.focusTimeoutExemptPackages);
    }

    /**
     * Named-field editor for this immutable snapshot.
     *
     * <p>The previous API took twenty-two positional arguments, so a forgotten or swapped value
     * still compiled and silently produced a wrong snapshot; naming every field makes that class of
     * mistake impossible.
     */
    public static final class Editor {
        private int hookMode = DEFAULT_HOOK_MODE;
        private boolean limitWidth = DEFAULT_LIMIT_WIDTH;
        private int widthDp = DEFAULT_WIDTH_DP;
        private int widthLandscapeDp = DEFAULT_WIDTH_LANDSCAPE_DP;
        private boolean specialBannerNormalBackground = DEFAULT_SPECIAL_BANNER_NORMAL_BACKGROUND;
        private boolean advancedMaterialEnabled = DEFAULT_ADVANCED_MATERIAL_ENABLED;
        private boolean mediaFocusEnabled = DEFAULT_MEDIA_FOCUS_ENABLED;
        private boolean mediaFocusNativeBanner = DEFAULT_MEDIA_FOCUS_NATIVE_BANNER;
        private int mediaFocusCastPicker = DEFAULT_MEDIA_FOCUS_CAST_PICKER;
        private boolean mediaFocusCastDirect = DEFAULT_MEDIA_FOCUS_CAST_DIRECT;
        private boolean hideTimeNormal = DEFAULT_HIDE_TIME_NORMAL;
        private boolean hideTimeMedia = DEFAULT_HIDE_TIME_MEDIA;
        private boolean hideTimeDevice = DEFAULT_HIDE_TIME_DEVICE;
        private boolean mediaBriefDisplay = DEFAULT_MEDIA_BRIEF_DISPLAY;
        private java.util.List<Integer> mediaBriefFields = MediaBriefFields.defaultOrder();
        private boolean interceptElementAnimation = DEFAULT_INTERCEPT_ELEMENT_ANIMATION;
        private int marqueeDelayMs = DEFAULT_MARQUEE_DELAY_MS;
        private boolean compatRetry = DEFAULT_COMPAT_RETRY;
        private boolean classicNotificationGlass = DEFAULT_CLASSIC_NOTIFICATION_GLASS;
        private boolean marqueeBounce = DEFAULT_MARQUEE_BOUNCE;
        private boolean marqueeUpdateOptimization = DEFAULT_MARQUEE_UPDATE_OPTIMIZATION;
        private boolean islandCompat = DEFAULT_ISLAND_COMPAT;
        private int ruleSampleMode = SAMPLE_OFF;
        private boolean islandCaptureEnabled = DEFAULT_ISLAND_CAPTURE_ENABLED;
        private boolean islandRichText = DEFAULT_ISLAND_RICH_TEXT;
        private boolean disableIslandProperty = DEFAULT_DISABLE_ISLAND_PROPERTY;
        private boolean disableIslandFeatureCache = DEFAULT_DISABLE_ISLAND_FEATURE_CACHE;
        private boolean allowFocusClick = DEFAULT_ALLOW_FOCUS_CLICK;
        private boolean hideNotificationIcons = DEFAULT_HIDE_NOTIFICATION_ICONS;
        private boolean showFocusDivider = DEFAULT_SHOW_FOCUS_DIVIDER;
        private int focusIconSizeDp = DEFAULT_FOCUS_ICON_SIZE_DP;
        private int focusIconTextGapDp = DEFAULT_FOCUS_ICON_TEXT_GAP_DP;
        private int focusDividerStartDp = DEFAULT_FOCUS_DIVIDER_START_DP;
        private int focusDividerEndDp = DEFAULT_FOCUS_DIVIDER_END_DP;
        private int focusDividerWidthDp = DEFAULT_FOCUS_DIVIDER_WIDTH_DP;
        private int focusDividerStyle = DEFAULT_FOCUS_DIVIDER_STYLE;

        private boolean tintIslandIcon = DEFAULT_TINT_ISLAND_ICON;
        private boolean autoFallbackSmallIcon = DEFAULT_AUTO_FALLBACK_SMALL_ICON;
        private boolean skipUnadaptedColorSmallIcon = DEFAULT_SKIP_UNADAPTED_COLOR_SMALL_ICON;
        private int adaptiveSmallIconCoverage = DEFAULT_ADAPTIVE_SMALL_ICON_COVERAGE;
        private int adaptiveSmallIconRadius = DEFAULT_ADAPTIVE_SMALL_ICON_RADIUS;
        private int iconDominantColorPercent = DEFAULT_ICON_DOMINANT_COLOR_PERCENT;
        private Integer focusIconPriority;
        private boolean tintDeviceIcon = DEFAULT_TINT_DEVICE_ICON;
        private boolean useSmallIconFallback = DEFAULT_USE_SMALL_ICON_FALLBACK;
        private boolean notificationRowClickFallback = DEFAULT_NOTIFICATION_ROW_CLICK_FALLBACK;
        private boolean independentFocusBanner = DEFAULT_INDEPENDENT_FOCUS_BANNER;
        private boolean longPressNotificationRowClick = DEFAULT_LONG_PRESS_NOTIFICATION_ROW_CLICK;
        private float longPressSeconds = DEFAULT_LONG_PRESS_SECONDS;
        private boolean focusSwipeEnabled = DEFAULT_FOCUS_SWIPE_ENABLED;
        private boolean adaptiveFocusWidth = DEFAULT_ADAPTIVE_FOCUS_WIDTH;
        private boolean customTouchWidth = DEFAULT_CUSTOM_TOUCH_WIDTH;
        private int touchWidthDp = DEFAULT_TOUCH_WIDTH_DP;
        private int touchWidthLandscapeDp = DEFAULT_TOUCH_WIDTH_LANDSCAPE_DP;
        private int islandTextMode = DEFAULT_ISLAND_TEXT_MODE;
        private float focusMaxDisplaySeconds = DEFAULT_FOCUS_MAX_DISPLAY_SECONDS;
        private boolean showExpiredFocusIcon = DEFAULT_SHOW_EXPIRED_FOCUS_ICON;
        private boolean showDesktopIcon = DEFAULT_SHOW_DESKTOP_ICON;
        private boolean useLegacyLogo = DEFAULT_USE_LEGACY_LOGO;
        private String islandGeneralSeparator = DEFAULT_ISLAND_SEPARATOR;
        private String islandSideSeparator = DEFAULT_ISLAND_SEPARATOR;
        private Set<String> islandForcePackages = Collections.emptySet();
        private Set<String> focusTimeoutExemptPackages = Collections.emptySet();

        private Editor() {
        }

        private Editor(FocusRestoreSettings source) {
            this.hookMode = source.hookMode;
            this.limitWidth = source.limitWidth;
            this.widthDp = source.widthDp;
            this.widthLandscapeDp = source.widthLandscapeDp;
            this.specialBannerNormalBackground = source.specialBannerNormalBackground;
            this.advancedMaterialEnabled = source.advancedMaterialEnabled;
            this.mediaFocusEnabled = source.mediaFocusEnabled;
            this.mediaFocusNativeBanner = source.mediaFocusNativeBanner;
            this.mediaFocusCastPicker = source.mediaFocusCastPicker;
            this.mediaFocusCastDirect = source.mediaFocusCastDirect;
            this.hideTimeNormal = source.hideTimeNormal;
            this.hideTimeMedia = source.hideTimeMedia;
            this.hideTimeDevice = source.hideTimeDevice;
            this.mediaBriefDisplay = source.mediaBriefDisplay;
            this.mediaBriefFields = source.mediaBriefFields;
            this.interceptElementAnimation = source.interceptElementAnimation;
            this.marqueeDelayMs = source.marqueeDelayMs;
            this.compatRetry = source.compatRetry;
            this.classicNotificationGlass = source.classicNotificationGlass;
            this.marqueeBounce = source.marqueeBounce;
            this.marqueeUpdateOptimization = source.marqueeUpdateOptimization;
            this.islandCompat = source.islandCompat;
            this.ruleSampleMode = source.ruleSampleMode;
            this.islandCaptureEnabled = source.islandCaptureEnabled;
            this.islandRichText = source.islandRichText;
            this.disableIslandProperty = source.disableIslandProperty;
            this.disableIslandFeatureCache = source.disableIslandFeatureCache;
            this.allowFocusClick = source.allowFocusClick;
            this.hideNotificationIcons = source.hideNotificationIcons;
            this.showFocusDivider = source.showFocusDivider;
            this.focusIconSizeDp = source.focusIconSizeDp;
            this.focusIconTextGapDp = source.focusIconTextGapDp;
            this.focusDividerStartDp = source.focusDividerStartDp;
            this.focusDividerEndDp = source.focusDividerEndDp;
            this.focusDividerWidthDp = source.focusDividerWidthDp;
            this.focusDividerStyle = source.focusDividerStyle;

            this.tintIslandIcon = source.tintIslandIcon;
            this.autoFallbackSmallIcon = source.autoFallbackSmallIcon;
            this.skipUnadaptedColorSmallIcon = source.skipUnadaptedColorSmallIcon;
            this.adaptiveSmallIconCoverage = source.adaptiveSmallIconCoverage;
            this.adaptiveSmallIconRadius = source.adaptiveSmallIconRadius;
            this.iconDominantColorPercent = source.iconDominantColorPercent;
            this.focusIconPriority = source.focusIconPriority;
            this.tintDeviceIcon = source.tintDeviceIcon;
            this.useSmallIconFallback = source.useSmallIconFallback;
            this.notificationRowClickFallback = source.notificationRowClickFallback;
            this.independentFocusBanner = source.independentFocusBanner;
            this.longPressNotificationRowClick = source.longPressNotificationRowClick;
            this.longPressSeconds = source.longPressSeconds;
            this.focusSwipeEnabled = source.focusSwipeEnabled;
            this.adaptiveFocusWidth = source.adaptiveFocusWidth;
            this.customTouchWidth = source.customTouchWidth;
            this.touchWidthDp = source.touchWidthDp;
            this.touchWidthLandscapeDp = source.touchWidthLandscapeDp;
            this.islandTextMode = source.islandTextMode;
            this.focusMaxDisplaySeconds = source.focusMaxDisplaySeconds;
            this.showExpiredFocusIcon = source.showExpiredFocusIcon;
            this.showDesktopIcon = source.showDesktopIcon;
            this.useLegacyLogo = source.useLegacyLogo;
            this.islandGeneralSeparator = source.islandGeneralSeparator;
            this.islandSideSeparator = source.islandSideSeparator;
            this.islandForcePackages = source.islandForcePackages;
            this.focusTimeoutExemptPackages = source.focusTimeoutExemptPackages;
        }

        public Editor hookMode(int value) { this.hookMode = value; return this; }
        public Editor limitWidth(boolean value) { this.limitWidth = value; return this; }
        public Editor widthDp(int value) { this.widthDp = value; return this; }
        public Editor marqueeDelayMs(int value) { this.marqueeDelayMs = value; return this; }
        public Editor widthLandscapeDp(int value) { this.widthLandscapeDp = value; return this; }
        public Editor specialBannerNormalBackground(boolean value) { this.specialBannerNormalBackground = value; return this; }
        public Editor advancedMaterialEnabled(boolean value) { this.advancedMaterialEnabled = value; return this; }
        public Editor mediaFocusEnabled(boolean value) { this.mediaFocusEnabled = value; return this; }
        public Editor mediaFocusNativeBanner(boolean value) { this.mediaFocusNativeBanner = value; return this; }
        public Editor mediaFocusCastPicker(int value) { this.mediaFocusCastPicker = value; return this; }
        public Editor mediaFocusCastDirect(boolean value) { this.mediaFocusCastDirect = value; return this; }
        public Editor hideTimeNormal(boolean value) { this.hideTimeNormal = value; return this; }
        public Editor hideTimeMedia(boolean value) { this.hideTimeMedia = value; return this; }
        public Editor hideTimeDevice(boolean value) { this.hideTimeDevice = value; return this; }
        public Editor mediaBriefDisplay(boolean value) { this.mediaBriefDisplay = value; return this; }
        public Editor mediaBriefFields(java.util.List<Integer> value) {
            this.mediaBriefFields = MediaBriefFields.normalize(value);
            return this;
        }
        public Editor interceptElementAnimation(boolean value) {
            this.interceptElementAnimation = value;
            return this;
        }
        public Editor compatRetry(boolean value) { this.compatRetry = value; return this; }
        public Editor classicNotificationGlass(boolean value) { this.classicNotificationGlass = value; return this; }
        public Editor marqueeBounce(boolean value) { this.marqueeBounce = value; return this; }
        public Editor marqueeUpdateOptimization(boolean value) { this.marqueeUpdateOptimization = value; return this; }
        public Editor islandCompat(boolean value) { this.islandCompat = value; return this; }
        public Editor ruleSampleMode(int value) { this.ruleSampleMode = value; return this; }
        public Editor islandCaptureEnabled(boolean value) { this.islandCaptureEnabled = value; return this; }
        public Editor islandRichText(boolean value) { this.islandRichText = value; return this; }
        public Editor disableIslandProperty(boolean value) {
            this.disableIslandProperty = value; return this;
        }
        public Editor disableIslandFeatureCache(boolean value) {
            this.disableIslandFeatureCache = value; return this;
        }
        public Editor allowFocusClick(boolean value) { this.allowFocusClick = value; return this; }
        public Editor hideNotificationIcons(boolean value) {
            this.hideNotificationIcons = value; return this;
        }
        public Editor focusIconSizeDp(int value) { this.focusIconSizeDp = value; return this; }
        public Editor focusIconTextGapDp(int value) { this.focusIconTextGapDp = value; return this; }
        public Editor focusDividerStartDp(int value) { this.focusDividerStartDp = value; return this; }
        public Editor focusDividerEndDp(int value) { this.focusDividerEndDp = value; return this; }
        public Editor focusDividerWidthDp(int value) { this.focusDividerWidthDp = value; return this; }
        public Editor focusDividerStyle(int value) { this.focusDividerStyle = value; return this; }
        public Editor showFocusDivider(boolean value) { this.showFocusDivider = value; return this; }
        public Editor tintIslandIcon(boolean value) { this.tintIslandIcon = value; return this; }
        public Editor autoFallbackSmallIcon(boolean value) { this.autoFallbackSmallIcon = value; return this; }
        public Editor skipUnadaptedColorSmallIcon(boolean value) { this.skipUnadaptedColorSmallIcon = value; return this; }
        public Editor adaptiveSmallIconCoverage(int value) { this.adaptiveSmallIconCoverage = value; return this; }
        public Editor adaptiveSmallIconRadius(int value) { this.adaptiveSmallIconRadius = value; return this; }
        public Editor iconDominantColorPercent(int value) { this.iconDominantColorPercent = value; return this; }
        public Editor focusIconPriority(int value) { this.focusIconPriority = value; return this; }
        public Editor tintDeviceIcon(boolean value) { this.tintDeviceIcon = value; return this; }
        public Editor useSmallIconFallback(boolean value) {
            this.useSmallIconFallback = value; return this;
        }
        public Editor notificationRowClickFallback(boolean value) {
            this.notificationRowClickFallback = value; return this;
        }
        public Editor independentFocusBanner(boolean value) {
            this.independentFocusBanner = value; return this;
        }
        public Editor longPressNotificationRowClick(boolean value) {
            this.longPressNotificationRowClick = value; return this;
        }
        public Editor longPressSeconds(float value) { this.longPressSeconds = value; return this; }
        public Editor focusSwipeEnabled(boolean value) { this.focusSwipeEnabled = value; return this; }
        public Editor adaptiveFocusWidth(boolean value) { this.adaptiveFocusWidth = value; return this; }
        public Editor customTouchWidth(boolean value) { this.customTouchWidth = value; return this; }
        public Editor touchWidthDp(int value) { this.touchWidthDp = value; return this; }
        public Editor touchWidthLandscapeDp(int value) { this.touchWidthLandscapeDp = value; return this; }
        public Editor islandTextMode(int value) { this.islandTextMode = value; return this; }
        public Editor focusMaxDisplaySeconds(float value) {
            this.focusMaxDisplaySeconds = value; return this;
        }
        public Editor showExpiredFocusIcon(boolean value) {
            this.showExpiredFocusIcon = value; return this;
        }
        public Editor showDesktopIcon(boolean value) { this.showDesktopIcon = value; return this; }
        public Editor useLegacyLogo(boolean value) { this.useLegacyLogo = value; return this; }
        public Editor islandGeneralSeparator(String value) {
            this.islandGeneralSeparator = value; return this;
        }
        public Editor islandSideSeparator(String value) {
            this.islandSideSeparator = value; return this;
        }
        public Editor islandForcePackages(Set<String> value) {
            this.islandForcePackages = value; return this;
        }
        public Editor focusTimeoutExemptPackages(Set<String> value) {
            this.focusTimeoutExemptPackages = value; return this;
        }

        public FocusRestoreSettings build() {
            return new FocusRestoreSettings(this);
        }
    }

    /** An editor pre-filled with the compatibility defaults. */
    public static Editor edit() {
        return new Editor();
    }

    /** An editor pre-filled with an existing snapshot. */
    public static Editor edit(FocusRestoreSettings source) {
        return new Editor(source);
    }

    public static FocusRestoreSettings defaults() {
        return edit().build();
    }

    public static SharedPreferences hookPreferences(Context context) {
        Context storage = context.createDeviceProtectedStorageContext();
        return storage.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    static boolean hasHookSettings(SharedPreferences preferences) {
        return new PreferenceReader(preferences).ready();
    }

    static long generation(SharedPreferences preferences) {
        return new PreferenceReader(preferences).generation();
    }

    /** 一次操作只读一份存储快照，设置与就绪标记、代次必须对应。 */
    static final class PreferenceReader {
        private final Map<String, ?> values;

        PreferenceReader(SharedPreferences preferences) {
            if (preferences == null) throw new IllegalArgumentException("preferences unavailable");
            Map<String, ?> snapshot;
            try {
                snapshot = preferences.getAll();
            } catch (RuntimeException failure) {
                diagnosePreferenceFallback("<snapshot>", "readable preference map",
                        failure.getClass().getName());
                // 整个存储不可读不等于未配置；上层应保留缓存/拒绝初始化，不能写入一整套默认值。
                throw failure;
            }
            if (snapshot == null) throw new IllegalStateException("preference snapshot unavailable");
            values = snapshot;
        }

        boolean ready() {
            return getBoolean(KEY_HOOK_SETTINGS_READY, false);
        }

        long generation() {
            return Math.max(0L, getLong(KEY_SETTINGS_GENERATION, 0L));
        }

        boolean permitsRuleSamples(int mode, long saved) {
            if (saved <= 0 || generation() != saved || !ready()
                    || normalizeRuleSampleMode(mode) == SAMPLE_OFF) return false;
            // 回填只校验授权所需字段，不在每次命中时构造两份完整配置和应用名单。
            return getInt(KEY_RULE_SAMPLE_MODE, SAMPLE_OFF) == mode
                    && FocusPriorityPolicy.allowsRuleBody(getBoolean(KEY_ISLAND_COMPAT, DEFAULT_ISLAND_COMPAT),
                            getInt(KEY_ISLAND_TEXT_MODE, DEFAULT_ISLAND_TEXT_MODE));
        }

        int hookMode() {
            return normalizeHookMode(getInt(KEY_HOOK_MODE, DEFAULT_HOOK_MODE));
        }

        /** Provider 的历史列保留原值，供缺少新列的旧 Hook 读取。 */
        String legacyIslandSeparator() {
            return getString(KEY_ISLAND_SEPARATOR, DEFAULT_ISLAND_SEPARATOR);
        }

        FocusRestoreSettings settings() {
            return fromPreferenceReader(this);
        }

        private boolean contains(String key) {
            return values.containsKey(key);
        }

        private boolean hasUserSettings() {
            for (String key : values.keySet()) {
                if (!KEY_ISLAND_APP_CACHE.equals(key) && !KEY_HOOK_SETTINGS_READY.equals(key)
                        && !KEY_SETTINGS_GENERATION.equals(key)) return true;
            }
            return false;
        }

        private boolean getBoolean(String key, boolean fallback) {
            if (!contains(key)) return fallback;
            Object raw = values.get(key);
            if (raw instanceof Boolean) return (Boolean) raw;
            diagnosePreferenceFallback(key, "Boolean", actualType(raw));
            return fallback;
        }

        private int getInt(String key, int fallback) {
            Integer value = getInteger(key);
            return value == null ? fallback : value;
        }

        private Integer getInteger(String key) {
            if (!contains(key)) return null;
            Object raw = values.get(key);
            if (raw instanceof Integer) return (Integer) raw;
            diagnosePreferenceFallback(key, "Integer", actualType(raw));
            return null;
        }

        private long getLong(String key, long fallback) {
            if (!contains(key)) return fallback;
            Object raw = values.get(key);
            if (raw instanceof Long) return (Long) raw;
            diagnosePreferenceFallback(key, "Long", actualType(raw));
            return fallback;
        }

        private String getString(String key, String fallback) {
            if (!contains(key)) return fallback;
            Object raw = values.get(key);
            if (raw instanceof String) return (String) raw;
            diagnosePreferenceFallback(key, "String", actualType(raw));
            return fallback;
        }

        private Set<String> getStringSet(String key, Set<String> fallback) {
            if (!contains(key)) return fallback;
            Object raw = values.get(key);
            if (!(raw instanceof Set)) {
                diagnosePreferenceFallback(key, "Set<String>", actualType(raw));
                return fallback;
            }
            Set<String> copy = new HashSet<>();
            for (Object item : (Set<?>) raw) {
                if (item != null && !(item instanceof String)) {
                    diagnosePreferenceFallback(key, "Set<String>",
                            "Set item " + actualType(item));
                    return fallback;
                }
                copy.add((String) item);
            }
            return copy;
        }

        private float readLongPressSeconds() {
            Object raw = values.get(KEY_LONG_PRESS_SECONDS);
            if (raw instanceof Number) {
                return normalizeLongPressSeconds(((Number) raw).floatValue());
            }
            if (raw instanceof String) {
                try {
                    return normalizeLongPressSeconds(Float.parseFloat(((String) raw).trim()));
                } catch (NumberFormatException invalid) {
                    diagnosePreferenceFallback(KEY_LONG_PRESS_SECONDS,
                            "Number or numeric String", "invalid String");
                    return DEFAULT_LONG_PRESS_SECONDS;
                }
            }
            if (contains(KEY_LONG_PRESS_SECONDS)) {
                diagnosePreferenceFallback(KEY_LONG_PRESS_SECONDS,
                        "Number or numeric String", actualType(raw));
            }
            return DEFAULT_LONG_PRESS_SECONDS;
        }

        private float readMaxDisplaySeconds() {
            Object raw = values.get(KEY_FOCUS_MAX_DISPLAY_SECONDS);
            if (raw instanceof Number) {
                return normalizeMaxDisplaySeconds(((Number) raw).floatValue());
            }
            if (raw instanceof String) {
                String text = (String) raw;
                if (text.trim().length() == 0) return DEFAULT_FOCUS_MAX_DISPLAY_SECONDS;
                try {
                    Float.parseFloat(text.trim());
                } catch (NumberFormatException invalid) {
                    diagnosePreferenceFallback(KEY_FOCUS_MAX_DISPLAY_SECONDS,
                            "Number or numeric String", "invalid String");
                    return DEFAULT_FOCUS_MAX_DISPLAY_SECONDS;
                }
                return parseMaxDisplaySeconds(text, DEFAULT_FOCUS_MAX_DISPLAY_SECONDS);
            }
            if (contains(KEY_FOCUS_MAX_DISPLAY_SECONDS)) {
                diagnosePreferenceFallback(KEY_FOCUS_MAX_DISPLAY_SECONDS,
                        "Number or numeric String", actualType(raw));
            }
            return DEFAULT_FOCUS_MAX_DISPLAY_SECONDS;
        }
    }

    private static String actualType(Object value) {
        return value == null ? "null" : value.getClass().getName();
    }

    private static void diagnosePreferenceFallback(String key, String expected, String actual) {
        synchronized (PREFERENCE_DIAGNOSTIC_LOCK) {
            if (!DIAGNOSED_PREFERENCE_KEYS.add(key)) return;
        }
        try {
            android.util.Log.w(LOG_TAG, "settings preference read fallback key=" + key
                    + " expected=" + expected + " actual=" + actual
                    + " using field fallback");
        } catch (RuntimeException loggerUnavailable) {
            // Android's local JVM stubs may not implement Log; reading must still return its default.
        }
    }

    public static FocusRestoreSettings fromPreferences(SharedPreferences preferences) {
        return new PreferenceReader(preferences).settings();
    }

    private static FocusRestoreSettings fromPreferenceReader(PreferenceReader values) {
        String legacy = values.legacyIslandSeparator();
        Integer storedWidthDp = values.getInteger(KEY_WIDTH_DP);
        int widthDp = storedWidthDp == null ? DEFAULT_WIDTH_DP : storedWidthDp;
        int landscapeFallback = storedWidthDp == null
                ? DEFAULT_WIDTH_LANDSCAPE_DP : storedWidthDp;
        int legacyStart = values.getInt(KEY_FOCUS_DIVIDER_START_DP, -1);
        int legacyEnd = values.getInt(KEY_FOCUS_DIVIDER_END_DP, -1);
        int startOffset = values.contains(KEY_FOCUS_DIVIDER_START_OFFSET_DP)
                ? values.getInt(KEY_FOCUS_DIVIDER_START_OFFSET_DP, DEFAULT_FOCUS_DIVIDER_START_DP)
                : migrateLegacyDividerSpacing(legacyStart);
        int endOffset = values.contains(KEY_FOCUS_DIVIDER_END_OFFSET_DP)
                ? values.getInt(KEY_FOCUS_DIVIDER_END_OFFSET_DP, DEFAULT_FOCUS_DIVIDER_END_DP)
                : migrateLegacyDividerSpacing(legacyEnd);
        // 缓存和就绪标记不代表旧用户配置，避免新装首次缓存写入改变默认排序。
        boolean freshInstall = !values.hasUserSettings();
        boolean previouslyEnabled = values.getBoolean(KEY_SHOW_ISLAND_ICON, false);
        boolean useSmallIconFallback = values.getBoolean(KEY_USE_SMALL_ICON_FALLBACK,
                DEFAULT_USE_SMALL_ICON_FALLBACK);
        int legacyPriority = legacyIconPriority(useSmallIconFallback, previouslyEnabled);
        int iconPriority = freshInstall ? DEFAULT_FOCUS_ICON_PRIORITY
                : FocusIconPriority.migrate(values.getInt(KEY_FOCUS_ICON_PRIORITY, legacyPriority),
                        previouslyEnabled);
        return edit()
                .hookMode(values.hookMode())
                .limitWidth(values.getBoolean(KEY_LIMIT_WIDTH, DEFAULT_LIMIT_WIDTH))
                .widthDp(widthDp)
                .widthLandscapeDp(values.getInt(KEY_WIDTH_LANDSCAPE_DP, landscapeFallback))
                .specialBannerNormalBackground(values.getBoolean(
                        KEY_SPECIAL_BANNER_NORMAL_BACKGROUND,
                        DEFAULT_SPECIAL_BANNER_NORMAL_BACKGROUND))
                // 旧配置即使启用了普通通知背景，也不能隐式开启新增的高级材质接入。
                .advancedMaterialEnabled(values.getBoolean(
                        KEY_ADVANCED_MATERIAL_ENABLED, DEFAULT_ADVANCED_MATERIAL_ENABLED))
                .mediaFocusEnabled(values.getBoolean(KEY_MEDIA_FOCUS_ENABLED,
                        DEFAULT_MEDIA_FOCUS_ENABLED))
                .mediaFocusNativeBanner(values.getBoolean(KEY_MEDIA_FOCUS_NATIVE_BANNER,
                        DEFAULT_MEDIA_FOCUS_NATIVE_BANNER))
                .mediaFocusCastPicker(normalizeCastPicker(values.getInt(
                        KEY_MEDIA_FOCUS_CAST_PICKER, DEFAULT_MEDIA_FOCUS_CAST_PICKER)))
                .mediaFocusCastDirect(values.getBoolean(KEY_MEDIA_FOCUS_CAST_DIRECT,
                        DEFAULT_MEDIA_FOCUS_CAST_DIRECT))
                .hideTimeNormal(values.getBoolean(KEY_HIDE_TIME_NORMAL,
                        DEFAULT_HIDE_TIME_NORMAL))
                .hideTimeMedia(values.getBoolean(KEY_HIDE_TIME_MEDIA,
                        DEFAULT_HIDE_TIME_MEDIA))
                .hideTimeDevice(values.getBoolean(KEY_HIDE_TIME_DEVICE,
                        DEFAULT_HIDE_TIME_DEVICE))
                .mediaBriefDisplay(values.getBoolean(KEY_MEDIA_BRIEF_DISPLAY,
                        DEFAULT_MEDIA_BRIEF_DISPLAY))
                .mediaBriefFields(MediaBriefFields.parse(values.getString(
                        KEY_MEDIA_BRIEF_FIELDS, MediaBriefFields.DEFAULT_ENCODED)))
                .interceptElementAnimation(values.getBoolean(KEY_INTERCEPT_ELEMENT_ANIMATION,
                        DEFAULT_INTERCEPT_ELEMENT_ANIMATION))
                .marqueeDelayMs(values.getInt(KEY_MARQUEE_DELAY_MS, DEFAULT_MARQUEE_DELAY_MS))
                .compatRetry(values.getBoolean(KEY_COMPAT_RETRY, DEFAULT_COMPAT_RETRY))
                .classicNotificationGlass(values.getBoolean(KEY_CLASSIC_NOTIFICATION_GLASS,
                        DEFAULT_CLASSIC_NOTIFICATION_GLASS))
                .marqueeBounce(values.getBoolean(KEY_MARQUEE_BOUNCE, DEFAULT_MARQUEE_BOUNCE))
                .marqueeUpdateOptimization(values.getBoolean(KEY_MARQUEE_UPDATE_OPTIMIZATION, DEFAULT_MARQUEE_UPDATE_OPTIMIZATION))
                .islandCompat(values.getBoolean(KEY_ISLAND_COMPAT, DEFAULT_ISLAND_COMPAT))
                .ruleSampleMode(values.getInt(KEY_RULE_SAMPLE_MODE, SAMPLE_OFF))
                .islandCaptureEnabled(values.getBoolean(KEY_ISLAND_CAPTURE_ENABLED, DEFAULT_ISLAND_CAPTURE_ENABLED))
                .islandRichText(values.getBoolean(KEY_ISLAND_RICH_TEXT, DEFAULT_ISLAND_RICH_TEXT))
                .disableIslandProperty(values.getBoolean(KEY_DISABLE_ISLAND_PROPERTY,
                        DEFAULT_DISABLE_ISLAND_PROPERTY))
                .disableIslandFeatureCache(values.getBoolean(KEY_DISABLE_ISLAND_FEATURE_CACHE,
                        DEFAULT_DISABLE_ISLAND_FEATURE_CACHE))
                .allowFocusClick(values.getBoolean(KEY_ALLOW_FOCUS_CLICK,
                        DEFAULT_ALLOW_FOCUS_CLICK))
                .hideNotificationIcons(values.getBoolean(KEY_HIDE_NOTIFICATION_ICONS,
                        DEFAULT_HIDE_NOTIFICATION_ICONS))
                .focusIconSizeDp(values.getInt(KEY_FOCUS_ICON_SIZE_DP,
                        DEFAULT_FOCUS_ICON_SIZE_DP))
                .focusIconTextGapDp(values.getInt(KEY_FOCUS_ICON_TEXT_GAP_DP,
                        DEFAULT_FOCUS_ICON_TEXT_GAP_DP))
                .focusDividerStartDp(startOffset)
                .focusDividerEndDp(endOffset)
                .focusDividerWidthDp(values.getInt(KEY_FOCUS_DIVIDER_WIDTH_DP,
                        DEFAULT_FOCUS_DIVIDER_WIDTH_DP))
                .focusDividerStyle(values.getInt(KEY_FOCUS_DIVIDER_STYLE,
                        DEFAULT_FOCUS_DIVIDER_STYLE))
                .showFocusDivider(values.getBoolean(KEY_SHOW_FOCUS_DIVIDER,
                        DEFAULT_SHOW_FOCUS_DIVIDER))
                .autoFallbackSmallIcon(values.getBoolean(KEY_AUTO_FALLBACK_SMALL_ICON,
                        DEFAULT_AUTO_FALLBACK_SMALL_ICON))
                .skipUnadaptedColorSmallIcon(values.getBoolean(KEY_SKIP_UNADAPTED_COLOR_SMALL_ICON,
                        DEFAULT_SKIP_UNADAPTED_COLOR_SMALL_ICON))
                .adaptiveSmallIconCoverage(values.getInt(KEY_ADAPTIVE_SMALL_ICON_COVERAGE,
                        DEFAULT_ADAPTIVE_SMALL_ICON_COVERAGE))
                .adaptiveSmallIconRadius(values.getInt(KEY_ADAPTIVE_SMALL_ICON_RADIUS,
                        DEFAULT_ADAPTIVE_SMALL_ICON_RADIUS))
                .iconDominantColorPercent(values.getInt(KEY_ICON_DOMINANT_COLOR_PERCENT,
                        DEFAULT_ICON_DOMINANT_COLOR_PERCENT))
                .tintIslandIcon(values.getBoolean(KEY_TINT_ISLAND_ICON,
                        DEFAULT_TINT_ISLAND_ICON))
                .useSmallIconFallback(useSmallIconFallback)
                .focusIconPriority(iconPriority)
                .tintDeviceIcon(values.getBoolean(KEY_TINT_DEVICE_ICON,
                        DEFAULT_TINT_DEVICE_ICON))
                .notificationRowClickFallback(values.getBoolean(
                        KEY_NOTIFICATION_ROW_CLICK_FALLBACK,
                        DEFAULT_NOTIFICATION_ROW_CLICK_FALLBACK))
                .independentFocusBanner(values.getBoolean(KEY_INDEPENDENT_FOCUS_BANNER,
                        DEFAULT_INDEPENDENT_FOCUS_BANNER))
                // 旧配置没有长按字段时保持关闭，不从短按或旧点击开关推导。
                .longPressNotificationRowClick(values.getBoolean(
                        KEY_LONG_PRESS_NOTIFICATION_ROW_CLICK,
                        DEFAULT_LONG_PRESS_NOTIFICATION_ROW_CLICK))
                .longPressSeconds(values.readLongPressSeconds())
                .focusSwipeEnabled(values.getBoolean(KEY_FOCUS_SWIPE_ENABLED,
                        DEFAULT_FOCUS_SWIPE_ENABLED))
                .adaptiveFocusWidth(values.getBoolean(KEY_ADAPTIVE_FOCUS_WIDTH,
                        DEFAULT_ADAPTIVE_FOCUS_WIDTH))
                // 旧配置未存储独立触控设置，保持实际显示区域模式，不继承显示宽度。
                .customTouchWidth(values.getBoolean(KEY_CUSTOM_TOUCH_WIDTH,
                        DEFAULT_CUSTOM_TOUCH_WIDTH))
                .touchWidthDp(values.getInt(KEY_TOUCH_WIDTH_DP, DEFAULT_TOUCH_WIDTH_DP))
                .touchWidthLandscapeDp(values.getInt(KEY_TOUCH_WIDTH_LANDSCAPE_DP,
                        DEFAULT_TOUCH_WIDTH_LANDSCAPE_DP))
                .islandTextMode(values.getInt(KEY_ISLAND_TEXT_MODE, DEFAULT_ISLAND_TEXT_MODE))
                .focusMaxDisplaySeconds(values.readMaxDisplaySeconds())
                .showExpiredFocusIcon(values.getBoolean(KEY_SHOW_EXPIRED_FOCUS_ICON, DEFAULT_SHOW_EXPIRED_FOCUS_ICON))
                .showDesktopIcon(values.getBoolean(KEY_SHOW_DESKTOP_ICON,
                        DEFAULT_SHOW_DESKTOP_ICON))
                .useLegacyLogo(values.getBoolean(KEY_USE_LEGACY_LOGO, DEFAULT_USE_LEGACY_LOGO))
                .islandGeneralSeparator(values.getString(KEY_ISLAND_GENERAL_SEPARATOR, legacy))
                .islandSideSeparator(values.getString(KEY_ISLAND_SIDE_SEPARATOR, legacy))
                .islandForcePackages(values.getStringSet(KEY_ISLAND_FORCE_PACKAGES,
                        Collections.<String>emptySet()))
                .focusTimeoutExemptPackages(values.getStringSet(
                        KEY_FOCUS_TIMEOUT_EXEMPT_PACKAGES,
                        Collections.<String>emptySet()))
                .build();
    }

    String describe() {
        return "hookMode=OS" + hookMode + " limit=" + limitWidth + " widthDp=" + widthDp
                + " widthLandscapeDp=" + widthLandscapeDp
                + " specialBannerNormalBackground=" + specialBannerNormalBackground
                + " advancedMaterialEnabled=" + advancedMaterialEnabled
                + " delayMs=" + marqueeDelayMs + " compatRetry=" + compatRetry
                + " classicNotificationGlass=" + classicNotificationGlass
                + " marqueeBounce=" + marqueeBounce + " islandCompat=" + islandCompat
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
                + " longPressNotificationRowClick=" + longPressNotificationRowClick
                + " longPressSeconds=" + longPressSeconds
                + " focusSwipeEnabled=" + focusSwipeEnabled
                + " adaptiveFocusWidth=" + adaptiveFocusWidth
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
                + " showDesktopIcon=" + showDesktopIcon
                + " useLegacyLogo=" + useLegacyLogo
                + " forcePackages=" + islandForcePackages
                + " timeoutExemptPackages=" + focusTimeoutExemptPackages
                + " islandSeparator=" + displaySeparator(islandGeneralSeparator)
                + " islandSideSeparator=" + displaySeparator(islandSideSeparator);
    }

    public boolean save(SharedPreferences preferences) {
        return save(preferences, generation(preferences) + 1L);
    }

    public boolean save(SharedPreferences preferences, long generation) {
        return preferences.edit()
                .putInt(KEY_HOOK_MODE, hookMode)
                .putBoolean(KEY_LIMIT_WIDTH, limitWidth)
                .putInt(KEY_WIDTH_DP, widthDp)
                .putInt(KEY_WIDTH_LANDSCAPE_DP, widthLandscapeDp)
                .putBoolean(KEY_SPECIAL_BANNER_NORMAL_BACKGROUND, specialBannerNormalBackground)
                .putBoolean(KEY_ADVANCED_MATERIAL_ENABLED, advancedMaterialEnabled)
                .putBoolean(KEY_MEDIA_FOCUS_ENABLED, mediaFocusEnabled)
                .putBoolean(KEY_MEDIA_FOCUS_NATIVE_BANNER, mediaFocusNativeBanner)
                .putInt(KEY_MEDIA_FOCUS_CAST_PICKER, mediaFocusCastPicker)
                .putBoolean(KEY_MEDIA_FOCUS_CAST_DIRECT, mediaFocusCastDirect)
                .putBoolean(KEY_HIDE_TIME_NORMAL, hideTimeNormal)
                .putBoolean(KEY_HIDE_TIME_MEDIA, hideTimeMedia)
                .putBoolean(KEY_HIDE_TIME_DEVICE, hideTimeDevice)
                .putBoolean(KEY_MEDIA_BRIEF_DISPLAY, mediaBriefDisplay)
                .putString(KEY_MEDIA_BRIEF_FIELDS, MediaBriefFields.encode(mediaBriefFields))
                .putBoolean(KEY_INTERCEPT_ELEMENT_ANIMATION, interceptElementAnimation)
                .putInt(KEY_MARQUEE_DELAY_MS, marqueeDelayMs)
                .putBoolean(KEY_COMPAT_RETRY, compatRetry)
                .putBoolean(KEY_CLASSIC_NOTIFICATION_GLASS, classicNotificationGlass)
                .putBoolean(KEY_MARQUEE_BOUNCE, marqueeBounce)
                .putBoolean(KEY_MARQUEE_UPDATE_OPTIMIZATION, marqueeUpdateOptimization)
                .putBoolean(KEY_ISLAND_COMPAT, islandCompat)
                .putInt(KEY_RULE_SAMPLE_MODE, ruleSampleMode)
                .putBoolean(KEY_ISLAND_CAPTURE_ENABLED, islandCaptureEnabled)
                .putBoolean(KEY_ISLAND_RICH_TEXT, islandRichText)
                .putBoolean(KEY_DISABLE_ISLAND_PROPERTY, disableIslandProperty)
                .putBoolean(KEY_DISABLE_ISLAND_FEATURE_CACHE, disableIslandFeatureCache)
                .putBoolean(KEY_ALLOW_FOCUS_CLICK, allowFocusClick)
                .putBoolean(KEY_HIDE_NOTIFICATION_ICONS, hideNotificationIcons)
                .putBoolean(KEY_SHOW_FOCUS_DIVIDER, showFocusDivider)
                .putInt(KEY_FOCUS_ICON_SIZE_DP, focusIconSizeDp)
                .putInt(KEY_FOCUS_ICON_TEXT_GAP_DP, focusIconTextGapDp)
                .putInt(KEY_FOCUS_DIVIDER_START_OFFSET_DP, focusDividerStartDp)
                 .putInt(KEY_FOCUS_DIVIDER_START_DP, legacyDividerSpacing(focusDividerStartDp))
                .putInt(KEY_FOCUS_DIVIDER_END_OFFSET_DP, focusDividerEndDp)
                 .putInt(KEY_FOCUS_DIVIDER_END_DP, legacyDividerSpacing(focusDividerEndDp))
                .putInt(KEY_FOCUS_DIVIDER_WIDTH_DP, focusDividerWidthDp)
                .putInt(KEY_FOCUS_DIVIDER_STYLE, focusDividerStyle)
                .remove(KEY_SHOW_ISLAND_ICON)
                .putBoolean(KEY_TINT_ISLAND_ICON, tintIslandIcon)
                .putBoolean(KEY_AUTO_FALLBACK_SMALL_ICON, autoFallbackSmallIcon)
                .putBoolean(KEY_SKIP_UNADAPTED_COLOR_SMALL_ICON, skipUnadaptedColorSmallIcon)
                .putInt(KEY_ADAPTIVE_SMALL_ICON_COVERAGE, adaptiveSmallIconCoverage)
                .putInt(KEY_ADAPTIVE_SMALL_ICON_RADIUS, adaptiveSmallIconRadius)
                .putInt(KEY_ICON_DOMINANT_COLOR_PERCENT, iconDominantColorPercent)
                .putBoolean(KEY_EXPAND_ISLAND_ON_CLICK, false)
                .putInt(KEY_FOCUS_ICON_PRIORITY, focusIconPriority)
                .putBoolean(KEY_TINT_DEVICE_ICON, tintDeviceIcon)
                .putBoolean(KEY_USE_SMALL_ICON_FALLBACK, useSmallIconFallback)
                .putBoolean(KEY_NOTIFICATION_ROW_CLICK_FALLBACK, notificationRowClickFallback)
                .putBoolean(KEY_INDEPENDENT_FOCUS_BANNER, independentFocusBanner)
                .putBoolean(KEY_LONG_PRESS_NOTIFICATION_ROW_CLICK, longPressNotificationRowClick)
                .putFloat(KEY_LONG_PRESS_SECONDS, longPressSeconds)
                .putBoolean(KEY_FOCUS_SWIPE_ENABLED, focusSwipeEnabled)
                .putBoolean(KEY_ADAPTIVE_FOCUS_WIDTH, adaptiveFocusWidth)
                .putBoolean(KEY_CUSTOM_TOUCH_WIDTH, customTouchWidth)
                .putInt(KEY_TOUCH_WIDTH_DP, touchWidthDp)
                .putInt(KEY_TOUCH_WIDTH_LANDSCAPE_DP, touchWidthLandscapeDp)
                .putInt(KEY_ISLAND_TEXT_MODE, islandTextMode)
                .putFloat(KEY_FOCUS_MAX_DISPLAY_SECONDS, focusMaxDisplaySeconds)
                .putBoolean(KEY_SHOW_EXPIRED_FOCUS_ICON, showExpiredFocusIcon)
                .putBoolean(KEY_SHOW_DESKTOP_ICON, showDesktopIcon)
                .putBoolean(KEY_USE_LEGACY_LOGO, useLegacyLogo)
                .putString(KEY_ISLAND_GENERAL_SEPARATOR, islandGeneralSeparator)
                .putString(KEY_ISLAND_SIDE_SEPARATOR, islandSideSeparator)
                .putString(KEY_ISLAND_SEPARATOR, islandGeneralSeparator)
                .putStringSet(KEY_ISLAND_FORCE_PACKAGES, islandForcePackages)
                .putStringSet(KEY_FOCUS_TIMEOUT_EXEMPT_PACKAGES, focusTimeoutExemptPackages)
                .putLong(KEY_SETTINGS_GENERATION, Math.max(0L, generation))
                .putBoolean(KEY_HOOK_SETTINGS_READY, true)
                .commit();
    }

    // 0 继续表示跟随 ROM；新增 1～7dp 不改变已保存数值的单位和含义。
    static int normalizeAdaptiveSmallIconCoverage(int value) {
        return value < MIN_ADAPTIVE_SMALL_ICON_COVERAGE || value > 100 ? DEFAULT_ADAPTIVE_SMALL_ICON_COVERAGE : value;
    }

    static int normalizeIconDominantColorPercent(int value) {
        return value < MIN_ICON_DOMINANT_COLOR_PERCENT || value > 100 ? DEFAULT_ICON_DOMINANT_COLOR_PERCENT : value;
    }

    static int normalizeAdaptiveSmallIconRadius(int value) {
        return value < MIN_ADAPTIVE_SMALL_ICON_RADIUS || value > 100 ? DEFAULT_ADAPTIVE_SMALL_ICON_RADIUS : value;
    }

    static int normalizeFocusIconSizeDp(int value) {
        return value < 0 ? DEFAULT_FOCUS_ICON_SIZE_DP : Math.min(32, value);
    }

    static int normalizeFocusIconTextGapDp(int value) {
        return value < 0 ? DEFAULT_FOCUS_ICON_TEXT_GAP_DP
                : Math.min(MAX_FOCUS_ICON_TEXT_GAP_DP, value);
    }

    static int normalizeFocusDividerSpacingDp(int value) { return clamp(value, AUTO_FOCUS_DIVIDER_SPACING_DP, 24); }
    static int migrateLegacyDividerSpacing(int value) {
        // 旧范围只有-1（自动）和0～24；越界负值也沿用旧版回退自动的语义。
        return value < 0 ? AUTO_FOCUS_DIVIDER_SPACING_DP : Math.min(24, value);
    }

    static int legacyDividerSpacing(int value) {
        return value < 0 ? -1 : Math.min(24, value);
    }

    static int normalizeFocusDividerWidthDp(int value) { return clamp(value, 0, 4); }
    static int normalizeFocusDividerStyle(int value) { return value >= 0 && value <= 3 ? value : 0; }

    // 滑动条首格为自动，后续每格只对应可保存的实际尺寸。
    static int focusIconSizeFromProgress(int progress) { return clamp(progress, 0, 32); }
    static int focusIconSizeToProgress(int value) { return normalizeFocusIconSizeDp(value); }

    // 滑动条首格为自动，后续每格对应 -24～24 dp。
    static int focusDividerSpacingFromProgress(int progress) { return progress <= 0 ? AUTO_FOCUS_DIVIDER_SPACING_DP : clamp(progress, 1, 49) - 25; }
    static int focusDividerSpacingToProgress(int value) {
        int normalized = normalizeFocusDividerSpacingDp(value);
        return normalized == AUTO_FOCUS_DIVIDER_SPACING_DP ? 0 : normalized + 25;
    }

    // 非有限值不能进入手势计时；有限越界值夹紧，避免立即触发或永不触发。
    static float normalizeLongPressSeconds(float seconds) {
        if (Float.isNaN(seconds) || Float.isInfinite(seconds)) return DEFAULT_LONG_PRESS_SECONDS;
        return Math.max(MIN_LONG_PRESS_SECONDS, Math.min(MAX_LONG_PRESS_SECONDS, seconds));
    }

    static float parseLongPressSeconds(String text) {
        if (text == null) return DEFAULT_LONG_PRESS_SECONDS;
        try {
            return normalizeLongPressSeconds(Float.parseFloat(text.trim()));
        } catch (NumberFormatException invalid) {
            return DEFAULT_LONG_PRESS_SECONDS;
        }
    }

    static float readLongPressSeconds(SharedPreferences preferences) {
        // 原始类型读取继续兼容旧整数和手动字符串，不回写迁移。
        return new PreferenceReader(preferences).readLongPressSeconds();
    }

    static int normalizeRuleSampleMode(int value) {
        // 缺字段或未知枚举不能隐式开启本机通知文字保存。
        return value == SAMPLE_REDACTED || value == SAMPLE_ALWAYS ? value : SAMPLE_OFF;
    }

    static int normalizeIslandTextMode(int value) {
        return value == ISLAND_TEXT_MODE_COMPACT ? ISLAND_TEXT_MODE_COMPACT : ISLAND_TEXT_MODE_FULL;
    }

    /** Keeps the cast picker inside its two known states, falling back to the Android picker. */
    static int normalizeCastPicker(int value) {
        return value == CAST_PICKER_MIPLAY ? CAST_PICKER_MIPLAY : CAST_PICKER_NATIVE;
    }

    /**
     * True when an activity state snapshot predates the last committed write, so replaying it would
     * resurrect values the user already replaced.
     */
    static boolean snapshotIsStale(long snapshotGeneration, long persistedGeneration) {
        return snapshotGeneration >= 0L && persistedGeneration > snapshotGeneration;
    }

    /** True when a snapshot holds changes that never reached the store. */
    static boolean snapshotNeedsReplay(long snapshotGeneration, long persistedGeneration) {
        return snapshotGeneration >= 0L && persistedGeneration < snapshotGeneration;
    }

    /** Zero keeps the unlimited behaviour; anything else is clamped and rounded to two decimals. */
    static float normalizeMaxDisplaySeconds(float value) {
        if (Float.isNaN(value) || value <= 0f) return DEFAULT_FOCUS_MAX_DISPLAY_SECONDS;
        float clamped = Math.min(MAX_FOCUS_MAX_DISPLAY_SECONDS,
                Math.max(MIN_FOCUS_MAX_DISPLAY_SECONDS, value));
        return Math.round(clamped * 100f) / 100f;
    }

    /** Text as typed in the settings field; empty means unlimited, invalid text keeps the fallback. */
    static float parseMaxDisplaySeconds(String text, float fallback) {
        if (text == null) return fallback;
        String trimmed = text.trim();
        if (trimmed.length() == 0) return DEFAULT_FOCUS_MAX_DISPLAY_SECONDS;
        try {
            return normalizeMaxDisplaySeconds(Float.parseFloat(trimmed));
        } catch (NumberFormatException invalid) {
            return fallback;
        }
    }

    static String formatMaxDisplaySeconds(float seconds) {
        float normalized = normalizeMaxDisplaySeconds(seconds);
        if (normalized <= 0f) return "0";
        if (normalized == Math.round(normalized)) return String.valueOf(Math.round(normalized));
        String text = String.format(Locale.US, "%.2f", normalized);
        while (text.endsWith("0")) text = text.substring(0, text.length() - 1);
        if (text.endsWith(".")) text = text.substring(0, text.length() - 1);
        return text;
    }

    /**
     * Reads the persisted value without assuming its boxed type so a value written by an older
     * build (int) or a hand-edited preference (string) cannot crash the settings screen.
     */
    static float readMaxDisplaySeconds(SharedPreferences preferences) {
        return new PreferenceReader(preferences).readMaxDisplaySeconds();
    }

    private static Set<String> immutablePackages(Set<String> packages) {
        return InputLimits.sanitizePackages(packages);
    }

    static String normalizeIslandSeparator(String value) {
        return InputLimits.limitSeparator(
                value == null ? DEFAULT_ISLAND_SEPARATOR : value);
    }

    private static String displaySeparator(String value) {
        return value.length() == 0 ? "<empty>" : value;
    }

    static int normalizeHookMode(int value) {
        return value == HOOK_MODE_OS4 ? HOOK_MODE_OS4 : HOOK_MODE_OS3;
    }

    static int normalizePortraitWidthDp(int value) {
        return clamp(value, MIN_WIDTH_DP, MAX_WIDTH_DP);
    }

    static int normalizeLandscapeWidthDp(int value) {
        return clamp(value, MIN_WIDTH_DP, MAX_LANDSCAPE_WIDTH_DP);
    }

    static int normalizeMarqueeDelayMs(int value) {
        return clamp(value, 0, MAX_MARQUEE_DELAY_MS);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
    public static int normalizeIconPriority(int value) {
        return value >= ICON_APP_FIRST && value < ICON_ORDER_COUNT ? value : ICON_APP_FIRST;
    }

    static int legacyIconPriority(boolean small, boolean island) {
        return small ? ICON_SMALL_FIRST : island ? ICON_FOCUS_FIRST : ICON_APP_FIRST;
    }
}
