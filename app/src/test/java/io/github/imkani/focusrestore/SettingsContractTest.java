/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.database.Cursor;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

public class SettingsContractTest {
    // 独立历史 fixture，不能借当前 COLUMNS 给旧位置数据重新命名。
    static final String[] LEGACY_COLUMNS = {
            "limit_text_width", "text_width_dp", "marquee_delay_ms", "compat_retry",
            "island_compat", "island_separator", "allow_focus_click",
            "island_general_separator", "island_side_separator", "island_force_packages",
            "disable_island_property", "disable_island_feature_cache", "marquee_bounce",
            "hook_mode", "hide_notification_icons", "show_focus_divider",
            "show_island_icon", "tint_island_icon", "expand_island_on_click",
            "use_small_icon_fallback", "notification_row_click_fallback", "independent_focus_banner",
            "island_text_mode", "focus_max_display_seconds", "focus_timeout_exempt_packages",
            "width_landscape_dp", "special_banner_normal_background", "notification_icon_hide_mode",
            "island_custom_rules", "media_focus_enabled", "media_focus_native_banner",
            "media_focus_cast_picker", "media_focus_cast_direct",
            "long_press_notification_row_click", "long_press_seconds"
    };

    @Test
    public void defaultColumnsAreGroupedAndEncodingIndicesMatchNames() {
        assertArrayEquals(new String[]{
                "hook_mode", "compat_retry", "disable_island_property", "disable_island_feature_cache",
                "limit_text_width", "text_width_dp", "width_landscape_dp", "marquee_delay_ms", "marquee_bounce", "marquee_update_optimization",
                "island_compat", "island_text_mode", "island_general_separator", "island_side_separator",
                "island_force_packages", "island_rich_text", "island_capture_enabled", "rule_sample_mode",
                "hide_notification_icons", "show_focus_divider",
                "focus_icon_size_dp", "focus_icon_text_gap_dp", "focus_divider_start_offset_dp", "focus_divider_end_offset_dp", "focus_divider_width_dp", "focus_divider_style",
                "show_island_icon", "tint_island_icon",
                "use_small_icon_fallback", "focus_icon_priority", "tint_device_icon",
                "auto_fallback_small_icon", "skip_unadapted_color_small_icon",
                "adaptive_small_icon_coverage", "adaptive_small_icon_radius", "icon_dominant_color_percent",
                "independent_focus_banner", "special_banner_normal_background", "advanced_material_enabled", "os4_glass_hun_blend_enabled", "allow_focus_click",
                "notification_row_click_fallback", "long_press_notification_row_click", "long_press_seconds",
                "focus_swipe_enabled", "adaptive_focus_width",
                "custom_touch_width", "touch_width_dp", "touch_width_landscape_dp",
                "focus_max_display_seconds", "show_expired_focus_icon", "focus_timeout_exempt_packages",
                "media_focus_enabled", "media_focus_native_banner", "media_focus_cast_picker", "media_focus_cast_direct",
                "hide_time_normal", "hide_time_media", "hide_time_device", "media_brief_display", "media_brief_fields",
                "intercept_element_animation", "classic_notification_glass",
                "island_separator", "expand_island_on_click", "notification_icon_hide_mode", "island_custom_rules",
                "show_desktop_icon", "use_legacy_logo"
        }, SettingsContract.columnsForProjection(null));
        int[] fields = {
                SettingsContract.HOOK_MODE, SettingsContract.COMPAT_RETRY,
                SettingsContract.DISABLE_ISLAND_PROPERTY, SettingsContract.DISABLE_ISLAND_FEATURE_CACHE,
                SettingsContract.LIMIT_TEXT_WIDTH, SettingsContract.TEXT_WIDTH_DP, SettingsContract.WIDTH_LANDSCAPE_DP,
                SettingsContract.MARQUEE_DELAY_MS, SettingsContract.MARQUEE_BOUNCE, SettingsContract.MARQUEE_UPDATE_OPTIMIZATION,
                SettingsContract.ISLAND_COMPAT, SettingsContract.ISLAND_TEXT_MODE,
                SettingsContract.ISLAND_GENERAL_SEPARATOR, SettingsContract.ISLAND_SIDE_SEPARATOR,
                SettingsContract.ISLAND_FORCE_PACKAGES, SettingsContract.ISLAND_RICH_TEXT,
                SettingsContract.ISLAND_CAPTURE_ENABLED, SettingsContract.RULE_SAMPLE_MODE,
                SettingsContract.HIDE_NOTIFICATION_ICONS, SettingsContract.SHOW_FOCUS_DIVIDER,
                SettingsContract.FOCUS_ICON_SIZE_DP, SettingsContract.FOCUS_ICON_TEXT_GAP_DP, SettingsContract.FOCUS_DIVIDER_START_DP, SettingsContract.FOCUS_DIVIDER_END_DP, SettingsContract.FOCUS_DIVIDER_WIDTH_DP, SettingsContract.FOCUS_DIVIDER_STYLE,
                SettingsContract.SHOW_ISLAND_ICON,
                SettingsContract.TINT_ISLAND_ICON, SettingsContract.USE_SMALL_ICON_FALLBACK,
                SettingsContract.FOCUS_ICON_PRIORITY, SettingsContract.TINT_DEVICE_ICON,
                SettingsContract.AUTO_FALLBACK_SMALL_ICON, SettingsContract.SKIP_UNADAPTED_COLOR_SMALL_ICON,
                SettingsContract.ADAPTIVE_SMALL_ICON_COVERAGE, SettingsContract.ADAPTIVE_SMALL_ICON_RADIUS,
                SettingsContract.ICON_DOMINANT_COLOR_PERCENT,
                SettingsContract.INDEPENDENT_FOCUS_BANNER, SettingsContract.SPECIAL_BANNER_NORMAL_BACKGROUND,
                SettingsContract.ADVANCED_MATERIAL_ENABLED, SettingsContract.OS4_GLASS_HUN_BLEND_ENABLED,
                SettingsContract.ALLOW_FOCUS_CLICK, SettingsContract.NOTIFICATION_ROW_CLICK_FALLBACK,
                SettingsContract.LONG_PRESS_NOTIFICATION_ROW_CLICK, SettingsContract.LONG_PRESS_SECONDS,
                SettingsContract.FOCUS_SWIPE_ENABLED, SettingsContract.ADAPTIVE_FOCUS_WIDTH,
                SettingsContract.CUSTOM_TOUCH_WIDTH, SettingsContract.TOUCH_WIDTH_DP,
                SettingsContract.TOUCH_WIDTH_LANDSCAPE_DP,
                SettingsContract.FOCUS_MAX_DISPLAY_SECONDS, SettingsContract.SHOW_EXPIRED_FOCUS_ICON,
                SettingsContract.FOCUS_TIMEOUT_EXEMPT_PACKAGES,
                SettingsContract.MEDIA_FOCUS_ENABLED, SettingsContract.MEDIA_FOCUS_NATIVE_BANNER,
                SettingsContract.MEDIA_FOCUS_CAST_PICKER, SettingsContract.MEDIA_FOCUS_CAST_DIRECT,
                SettingsContract.HIDE_TIME_NORMAL, SettingsContract.HIDE_TIME_MEDIA,
                SettingsContract.HIDE_TIME_DEVICE, SettingsContract.MEDIA_BRIEF_DISPLAY,
                SettingsContract.MEDIA_BRIEF_FIELDS, SettingsContract.INTERCEPT_ELEMENT_ANIMATION,
                SettingsContract.CLASSIC_NOTIFICATION_GLASS,
                SettingsContract.LEGACY_ISLAND_SEPARATOR, SettingsContract.EXPAND_ISLAND_ON_CLICK,
                SettingsContract.NOTIFICATION_ICON_HIDE_MODE, SettingsContract.ISLAND_CUSTOM_RULES,
                SettingsContract.SHOW_DESKTOP_ICON, SettingsContract.USE_LEGACY_LOGO
        };
        assertEquals(69, SettingsContract.COLUMNS.length);
        assertEquals(SettingsContract.FOCUS_DIVIDER_START_OFFSET_DP, SettingsContract.FOCUS_DIVIDER_START_DP);
        assertEquals(SettingsContract.FOCUS_DIVIDER_END_OFFSET_DP, SettingsContract.FOCUS_DIVIDER_END_DP);
        assertEquals(SettingsContract.COLUMNS.length, fields.length);
        for (int index = 0; index < fields.length; index++) assertEquals(index, fields[index]);
    }

    @Test
    public void classicNotificationGlassUsesNamedColumnAndOlderProvidersDefaultOff() {
        String[] columns = {"classic_notification_glass", "text_width_dp", "advanced_material_enabled",
                "limit_text_width", "marquee_delay_ms", "intercept_element_animation"};
        for (boolean enabled : new boolean[]{false, true}) {
            FocusRestoreSettings settings = FocusRestoreSettings.edit().classicNotificationGlass(enabled)
                    .advancedMaterialEnabled(!enabled).interceptElementAnimation(false).build();
            Object[] row = SettingsContract.toRow(settings, "", columns);
            assertEquals(enabled ? 1 : 0, row[0]);
            HookSettings hook = HookSettings.fromCursor(namedCursor(columns, row));
            assertEquals(enabled, hook.classicNotificationGlass);
            assertEquals(!enabled, hook.advancedMaterialEnabled);
            assertFalse(hook.interceptElementAnimation);
            assertFalse(HookSettings.fromCursor(namedCursor(LEGACY_COLUMNS,
                    SettingsContract.toRow(settings, "", LEGACY_COLUMNS))).classicNotificationGlass);
        }
    }

    @Test
    public void backgroundCaptureUsesNamedProjectionAndDefaultsOff() {
        FocusRestoreSettings enabled = FocusRestoreSettings.edit().islandCaptureEnabled(true).build();
        String[] projection = {"island_capture_enabled", "island_compat"};
        assertArrayEquals(projection, SettingsContract.columnsForProjection(projection));
        assertArrayEquals(new Object[]{1, 1}, SettingsContract.toRow(enabled, "", projection));
        assertArrayEquals(new Object[]{0, 1}, SettingsContract.toRow(FocusRestoreSettings.defaults(), "", projection));
    }

    @Test
    public void marqueeOptimizationCanBeDisabledAndOlderProvidersDefaultOn() {
        FocusRestoreSettings off = FocusRestoreSettings.edit().marqueeUpdateOptimization(false).build();
        String[] columns = {"text_width_dp", "marquee_update_optimization", "limit_text_width", "marquee_delay_ms"};
        Object[] row = SettingsContract.toRow(off, "legacy", columns);
        assertEquals(0, row[1]);
        assertFalse(HookSettings.fromCursor(namedCursor(columns, row)).marqueeUpdateOptimization);
        assertTrue(HookSettings.fromCursor(namedCursor(LEGACY_COLUMNS,
                SettingsContract.toRow(off, "legacy", LEGACY_COLUMNS))).marqueeUpdateOptimization);
    }

    @Test
    public void advancedMaterialColumnRoundTripsByNameWhileLegacyProjectionKeepsItsMeaning() {
        String[] projection = {"text_width_dp", "advanced_material_enabled", "marquee_delay_ms",
                "limit_text_width", "special_banner_normal_background"};
        for (boolean enabled : new boolean[]{false, true}) {
            FocusRestoreSettings settings = FocusRestoreSettings.edit().advancedMaterialEnabled(enabled)
                    .specialBannerNormalBackground(true).widthDp(244).marqueeDelayMs(1700).build();
            assertArrayEquals(projection, SettingsContract.columnsForProjection(projection));
            Object[] row = SettingsContract.toRow(settings, "", projection);
            assertArrayEquals(new Object[]{244, enabled ? 1 : 0, 1700, 1, 1}, row);
            HookSettings hook = HookSettings.fromCursor(namedCursor(projection, row));
            assertEquals(enabled, hook.advancedMaterialEnabled);
            assertTrue(hook.specialBannerNormalBackground);
            assertEquals(244, hook.widthDp);
            assertEquals(1700, hook.marqueeDelayMs);
            Object[] legacy = SettingsContract.toRow(settings, "", LEGACY_COLUMNS);
            assertEquals(1, legacy[26]);
            assertFalse(HookSettings.fromCursor(namedCursor(LEGACY_COLUMNS, legacy)).advancedMaterialEnabled);
        }
    }

    @Test
    public void desktopIconSettingsAppendNamedProviderColumnsWithoutChangingOldFields() {
        String[] projection = {"show_desktop_icon", "use_legacy_logo", "hook_mode"};
        FocusRestoreSettings enabled = FocusRestoreSettings.edit()
                .showDesktopIcon(true).useLegacyLogo(true).build();
        assertArrayEquals(projection, SettingsContract.columnsForProjection(projection));
        assertArrayEquals(new Object[]{1, 1, FocusRestoreSettings.DEFAULT_HOOK_MODE},
                SettingsContract.toRow(enabled, "", projection));
        assertEquals(0, SettingsContract.toRow(FocusRestoreSettings.defaults(), "")
                [SettingsContract.SHOW_DESKTOP_ICON]);
        assertEquals(0, SettingsContract.toRow(FocusRestoreSettings.defaults(), "")
                [SettingsContract.USE_LEGACY_LOGO]);
    }

    @Test
    public void removedHunOptionKeepsLegacyProjectionWithoutChangingMaterialParents() {
        String[] projection = {"advanced_material_enabled", "os4_glass_hun_blend_enabled",
                "special_banner_normal_background", "text_width_dp", "limit_text_width", "marquee_delay_ms"};
        for (boolean enabled : new boolean[]{false, true}) {
            FocusRestoreSettings settings = FocusRestoreSettings.edit().advancedMaterialEnabled(enabled)
                    .specialBannerNormalBackground(false).limitWidth(true).widthDp(244).marqueeDelayMs(1700).build();
            Object[] row = SettingsContract.toRow(settings, "", projection);
            assertArrayEquals(new Object[]{enabled ? 1 : 0, 1, 0, 244, 1, 1700}, row);
            HookSettings hook = HookSettings.fromCursor(namedCursor(projection, row));
            assertEquals(enabled, hook.advancedMaterialEnabled);
            assertFalse(hook.specialBannerNormalBackground);
        }
    }

    @Test
    public void missingOrNullAdvancedMaterialColumnDoesNotInheritOrdinaryBackground() {
        FocusRestoreSettings enabled = FocusRestoreSettings.edit().advancedMaterialEnabled(true)
                .specialBannerNormalBackground(true).build();
        Object[] row = SettingsContract.toRow(enabled, "");
        row[SettingsContract.ADVANCED_MATERIAL_ENABLED] = null;
        HookSettings nullColumn = HookSettings.fromCursor(namedCursor(SettingsContract.COLUMNS, row));
        assertFalse(nullColumn.advancedMaterialEnabled);
        assertTrue(nullColumn.specialBannerNormalBackground);
        String[] missingColumns = SettingsContract.COLUMNS.clone();
        missingColumns[SettingsContract.ADVANCED_MATERIAL_ENABLED] = "future_setting";
        HookSettings missing = HookSettings.fromCursor(namedCursor(missingColumns,
                SettingsContract.toRow(enabled, "")));
        assertFalse(missing.advancedMaterialEnabled);
        assertTrue(missing.specialBannerNormalBackground);
    }

    @Test
    public void historicalProjectionsPreserveEveryPositionAndWireValue() {
        FocusRestoreSettings settings = distinctiveSettings();
        Object[] legacyRow = {0, 244, 1700, 1, 1, "legacy", 1, "general", "side",
                "com.example.focus", 0, 0, 0, 4, 0, 0, 1, 0, 0, 1, 1, 1, 1, 12.5f,
                "com.example.travel", 388, 1, 0, "", 1, 0, 2, 1, 1, 2.75f};
        for (int count : new int[]{3, 7, 9, 19, 20, 21, 22, 27, 29, 33, 35}) {
            String[] request = Arrays.copyOf(LEGACY_COLUMNS, count);
            String[] columns = SettingsContract.columnsForProjection(request);
            assertArrayEquals(request, columns);
            Object[] response = SettingsContract.toRow(settings, "legacy", columns);
            assertArrayEquals(Arrays.copyOf(legacyRow, count), response);
            // 模拟仍在运行的旧 Hook 直接读取前三个位置，不能只用新版按名 decoder 自证。
            Cursor oldHookCursor = namedCursor(columns, response);
            assertEquals(0, oldHookCursor.getInt(0));
            assertEquals(244, oldHookCursor.getInt(1));
            assertEquals(1700, oldHookCursor.getInt(2));
        }
    }

    @Test
    public void autoFallbackIsEncodedAndMissingLegacyColumnDefaultsToOff() throws Exception {
        FocusRestoreSettings settings = FocusRestoreSettings.edit().autoFallbackSmallIcon(true).build();
        Object[] row = SettingsContract.toRow(settings, "");
        assertEquals(1, row[SettingsContract.AUTO_FALLBACK_SMALL_ICON]);
        assertTrue(HookSettings.fromCursor(namedCursor(SettingsContract.COLUMNS, row)).autoFallbackSmallIcon);
        assertTrue(HookSettings.fromSettings(settings).autoFallbackSmallIcon);
        assertFalse(HookSettings.fromCursor(namedCursor(LEGACY_COLUMNS,
                SettingsContract.toRow(settings, "", LEGACY_COLUMNS))).autoFallbackSmallIcon);
    }

    @Test
    public void colorFallbackIsIndependentAndMissingColumnDefaultsToOff() throws Exception {
        FocusRestoreSettings settings = FocusRestoreSettings.edit().skipUnadaptedColorSmallIcon(true).build();
        String[] columns = {"skip_unadapted_color_small_icon", "auto_fallback_small_icon"};
        Object[] row = SettingsContract.toRow(settings, "", columns);
        assertArrayEquals(new Object[]{1, 0}, row);
        HookSettings hook = HookSettings.fromCursor(namedCursor(SettingsContract.COLUMNS,
                SettingsContract.toRow(settings, "")));
        assertTrue(hook.skipUnadaptedColorSmallIcon);
        assertFalse(hook.autoFallbackSmallIcon);
        assertTrue(HookSettings.fromSettings(settings).skipUnadaptedColorSmallIcon);
        assertFalse(HookSettings.fromCursor(namedCursor(LEGACY_COLUMNS,
                SettingsContract.toRow(settings, "", LEGACY_COLUMNS))).skipUnadaptedColorSmallIcon);
    }

    @Test
    public void namedReaderAcceptsCurrentLegacyAndReversedColumns() throws Exception {
        FocusRestoreSettings settings = distinctiveSettings();
        HookSettings expected = HookSettings.fromSettings(settings);
        assertSnapshotsEqual(expected, HookSettings.fromCursor(namedCursor(SettingsContract.COLUMNS,
                SettingsContract.toRow(settings, "legacy"))));
        assertSnapshotsEqual(expected, HookSettings.fromCursor(namedCursor(LEGACY_COLUMNS,
                SettingsContract.toRow(settings, "legacy", LEGACY_COLUMNS))));
        String[] reversed = SettingsContract.COLUMNS.clone();
        for (int left = 0, right = reversed.length - 1; left < right; left++, right--) {
            String column = reversed[left];
            reversed[left] = reversed[right];
            reversed[right] = column;
        }
        assertSnapshotsEqual(expected, HookSettings.fromCursor(namedCursor(reversed,
                SettingsContract.toRow(settings, "legacy", reversed))));
    }

    @Test
    public void namedReaderIgnoresExtraFieldsAndRetiredPayloads() throws Exception {
        FocusRestoreSettings settings = distinctiveSettings();
        String[] columns = Arrays.copyOf(LEGACY_COLUMNS, 36);
        Object[] row = Arrays.copyOf(SettingsContract.toRow(settings, "legacy", LEGACY_COLUMNS), 36);
        columns[35] = "future_setting";
        row[35] = "unrecognized payload";
        row[18] = 1;
        row[27] = 2;
        row[28] = "must not execute";
        assertSnapshotsEqual(HookSettings.fromSettings(settings),
                HookSettings.fromCursor(namedCursor(columns, row)));
    }

    @Test
    public void missingAndNullOptionalFieldsUseIdenticalFallbacks() throws Exception {
        FocusRestoreSettings settings = distinctiveSettings();
        Object[] row = SettingsContract.toRow(settings, "legacy");
        for (int field = 0; field < SettingsContract.COLUMNS.length; field++) {
            if (field == SettingsContract.LIMIT_TEXT_WIDTH || field == SettingsContract.TEXT_WIDTH_DP
                    || field == SettingsContract.MARQUEE_DELAY_MS) continue;
            Object[] nullRow = row.clone();
            nullRow[field] = null;
            String[] missingColumns = SettingsContract.COLUMNS.clone();
            missingColumns[field] = "unknown_optional_field";
            HookSettings missing = HookSettings.fromCursor(namedCursor(missingColumns, row));
            HookSettings nulled = HookSettings.fromCursor(namedCursor(SettingsContract.COLUMNS, nullRow));
            assertSnapshotsEqual(nulled, missing);
            assertEquals(244, missing.widthDp);
            assertEquals(1700, missing.marqueeDelayMs);
        }
        String[] sparseColumns = {"long_press_seconds", "marquee_delay_ms", "island_separator",
                "text_width_dp", "allow_focus_click", "limit_text_width"};
        HookSettings sparse = HookSettings.fromCursor(namedCursor(sparseColumns,
                new Object[]{null, 1700, "old", 244, 1, 0}));
        assertEquals(244, sparse.widthLandscapeDp);
        assertEquals("old", sparse.generalSeparator);
        assertEquals("old", sparse.sideSeparator);
        assertTrue(sparse.allowFocusClick);
        assertFalse(sparse.longPressNotificationRowClick);
        assertEquals(0.5f, sparse.longPressSeconds, 0f);
        assertEquals(FocusRestoreSettings.DEFAULT_HOOK_MODE, sparse.hookMode);
        assertEquals(FocusRestoreSettings.DEFAULT_MEDIA_FOCUS_CAST_PICKER, sparse.mediaFocusCastPicker);
        assertFalse(sparse.compatRetry);
        assertTrue(sparse.islandCompat);
        assertEquals(FocusRestoreSettings.DEFAULT_SPECIAL_BANNER_NORMAL_BACKGROUND,
                sparse.specialBannerNormalBackground);
        assertFalse(sparse.mediaFocusEnabled);
        assertEquals(FocusRestoreSettings.DEFAULT_MARQUEE_BOUNCE, sparse.marqueeBounce);
        assertTrue(sparse.marqueeUpdateOptimization);
        assertEquals(FocusRestoreSettings.DEFAULT_DISABLE_ISLAND_PROPERTY, sparse.disableIslandProperty);
        assertEquals(FocusRestoreSettings.DEFAULT_DISABLE_ISLAND_FEATURE_CACHE, sparse.disableIslandFeatureCache);
        assertEquals(FocusRestoreSettings.DEFAULT_HIDE_NOTIFICATION_ICONS, sparse.hideNotificationIcons);
        assertEquals(FocusRestoreSettings.DEFAULT_SHOW_FOCUS_DIVIDER, sparse.showFocusDivider);
        assertEquals(FocusRestoreSettings.DEFAULT_FOCUS_ICON_SIZE_DP, sparse.focusIconSizeDp);
        assertEquals(-1, sparse.focusIconTextGapDp);
        assertEquals(FocusRestoreSettings.DEFAULT_FOCUS_DIVIDER_START_DP, sparse.focusDividerStartDp);
        assertEquals(FocusRestoreSettings.DEFAULT_FOCUS_DIVIDER_END_DP, sparse.focusDividerEndDp);
        assertEquals(FocusRestoreSettings.DEFAULT_FOCUS_DIVIDER_WIDTH_DP, sparse.focusDividerWidthDp);
        assertEquals(FocusRestoreSettings.DEFAULT_FOCUS_DIVIDER_STYLE, sparse.focusDividerStyle);

        assertArrayEquals(new int[]{0, 1, 2, 3}, FocusIconPriority.order(sparse.focusIconPriority));
        assertEquals(1, SettingsContract.toRow(FocusRestoreSettings.defaults(), "")[SettingsContract.SHOW_ISLAND_ICON]);
        assertEquals(FocusRestoreSettings.DEFAULT_TINT_ISLAND_ICON, sparse.tintIslandIcon);
        assertEquals(FocusRestoreSettings.DEFAULT_USE_SMALL_ICON_FALLBACK, sparse.useSmallIconFallback);
        assertEquals(FocusRestoreSettings.DEFAULT_NOTIFICATION_ROW_CLICK_FALLBACK, sparse.notificationRowClickFallback);
        assertEquals(FocusRestoreSettings.DEFAULT_INDEPENDENT_FOCUS_BANNER, sparse.independentFocusBanner);
        assertEquals(FocusRestoreSettings.DEFAULT_MEDIA_FOCUS_NATIVE_BANNER, sparse.mediaFocusNativeBanner);
        assertEquals(FocusRestoreSettings.DEFAULT_MEDIA_FOCUS_CAST_DIRECT, sparse.mediaFocusCastDirect);
        assertEquals(FocusRestoreSettings.DEFAULT_ISLAND_TEXT_MODE, sparse.islandTextMode);
        assertEquals(FocusRestoreSettings.DEFAULT_FOCUS_MAX_DISPLAY_SECONDS, sparse.focusMaxDisplaySeconds, 0f);
        assertEquals(Collections.emptySet(), sparse.islandForcePackages);
        assertEquals(Collections.emptySet(), sparse.focusTimeoutExemptPackages);
    }

    @Test
    public void widthAndDelayBoundariesAgreeAcrossEditorBackupAndProvider() throws Exception {
        int[][] cases = {{-1, -10, 80, 80, 0}, {400, 5000, 400, 400, 5000},
                {800, 123, 400, 800, 123}, {2000, 5001, 400, 1600, 5000}};
        for (int[] sample : cases) {
            int rawWidth = sample[0];
            int rawDelay = sample[1];
            FocusRestoreSettings configured = FocusRestoreSettings.edit()
                    .widthDp(rawWidth).widthLandscapeDp(rawWidth)
                    .touchWidthDp(rawWidth).touchWidthLandscapeDp(rawWidth)
                    .marqueeDelayMs(rawDelay).build();
            assertEquals(sample[2], configured.widthDp);
            assertEquals(sample[3], configured.widthLandscapeDp);
            assertEquals(sample[4], configured.marqueeDelayMs);

            FocusRestoreSettings restored = SettingsBackupCodec.decode(SettingsBackupCodec.encode(configured));
            assertSnapshotsEqual(HookSettings.fromSettings(configured), HookSettings.fromSettings(restored));

            String[] columns = {"marquee_delay_ms", "width_landscape_dp", "text_width_dp",
                    "touch_width_landscape_dp", "touch_width_dp", "limit_text_width"};
            HookSettings cursor = HookSettings.fromCursor(namedCursor(columns,
                    new Object[]{rawDelay, rawWidth, rawWidth, rawWidth, rawWidth, 1}));
            assertEquals(configured.widthDp, cursor.widthDp);
            assertEquals(configured.widthLandscapeDp, cursor.widthLandscapeDp);
            assertEquals(configured.touchWidthDp, cursor.touchWidthDp);
            assertEquals(configured.touchWidthLandscapeDp, cursor.touchWidthLandscapeDp);
            assertEquals(configured.marqueeDelayMs, cursor.marqueeDelayMs);
        }
    }

    @Test
    public void legacyWidthFallbackUsesRawPortraitButMissingTouchWidthsUseTheirOwnDefaults() {
        HookSettings legacy = HookSettings.fromCursor(namedCursor(
                new String[]{"limit_text_width", "text_width_dp", "marquee_delay_ms"},
                new Object[]{1, 800, 200}));
        assertEquals(400, legacy.widthDp);
        assertEquals(800, legacy.widthLandscapeDp);
        assertEquals(160, legacy.touchWidthDp);
        assertEquals(600, legacy.touchWidthLandscapeDp);
    }

    @Test
    public void namedSecondsColumnRetainsLegacyNumericAndStringEncoding() {
        for (Object seconds : new Object[]{30, 30f, "30"}) {
            Object[] row = SettingsContract.toRow(distinctiveSettings(), "legacy");
            row[SettingsContract.FOCUS_MAX_DISPLAY_SECONDS] = seconds;
            assertEquals(30f, HookSettings.fromCursor(namedCursor(SettingsContract.COLUMNS, row))
                    .focusMaxDisplaySeconds, 0f);
        }
        Object[] row = SettingsContract.toRow(distinctiveSettings(), "legacy");
        row[SettingsContract.FOCUS_MAX_DISPLAY_SECONDS] = "invalid";
        assertEquals(FocusRestoreSettings.DEFAULT_FOCUS_MAX_DISPLAY_SECONDS,
                HookSettings.fromCursor(namedCursor(SettingsContract.COLUMNS, row)).focusMaxDisplaySeconds, 0f);
    }

    @Test
    public void missingOrNullRequiredNamesRejectSnapshotEvenWithManyColumns() {
        for (int field : new int[]{SettingsContract.LIMIT_TEXT_WIDTH, SettingsContract.TEXT_WIDTH_DP,
                SettingsContract.MARQUEE_DELAY_MS}) {
            for (boolean absent : new boolean[]{false, true}) {
                String[] columns = SettingsContract.COLUMNS.clone();
                Object[] row = SettingsContract.toRow(distinctiveSettings(), "legacy");
                if (absent) columns[field] = "unknown_required_field";
                else row[field] = null;
                try {
                    HookSettings.fromCursor(namedCursor(columns, row));
                    fail("Missing required field accepted: " + SettingsContract.COLUMNS[field]);
                } catch (IllegalArgumentException expected) {
                    assertTrue(expected.getMessage().contains(SettingsContract.COLUMNS[field]));
                }
            }
        }
    }

    @Test
    public void projectionClonesRequestsAndSupportsSubsetsDuplicatesAndEmptySelection() {
        String[] request = {"long_press_seconds", "text_width_dp", "text_width_dp", "island_custom_rules"};
        String[] columns = SettingsContract.columnsForProjection(request);
        request[0] = "mutated";
        assertArrayEquals(new String[]{"long_press_seconds", "text_width_dp", "text_width_dp", "island_custom_rules"}, columns);
        assertArrayEquals(new Object[]{2.75f, 244, 244, ""},
                SettingsContract.toRow(distinctiveSettings(), "legacy", columns));
        assertEquals(0, SettingsContract.columnsForProjection(new String[0]).length);
        assertEquals(0, SettingsContract.toRow(distinctiveSettings(), "legacy", new String[0]).length);
        String[] defaults = SettingsContract.columnsForProjection(null);
        defaults[0] = "mutated";
        assertEquals("hook_mode", SettingsContract.COLUMNS[0]);
    }

    @Test
    public void unknownOrNullProjectionNamesAreRejected() {
        for (String column : new String[]{"unknown", null}) {
            try {
                SettingsContract.columnsForProjection(new String[]{"text_width_dp", column});
                fail("Invalid projection accepted");
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("unknown settings column"));
            }
        }
    }

    @Test
    public void retiredIconModeDoesNotChangeLegacyHideSwitch() {
        for (boolean hidden : new boolean[]{false, true}) {
            FocusRestoreSettings settings = FocusRestoreSettings.edit().hideNotificationIcons(hidden).build();
            Object[] row = SettingsContract.toRow(settings, "");
            assertEquals(hidden ? 1 : 0, row[SettingsContract.HIDE_NOTIFICATION_ICONS]);
            assertEquals(0, row[SettingsContract.NOTIFICATION_ICON_HIDE_MODE]);
            assertEquals(hidden, HookSettings.fromSettings(settings).hideNotificationIcons);
        }
    }

    @Test
    public void richTextChoiceRoundTripsByNameAndLegacyColumnsDefaultOn() {
        FocusRestoreSettings off = FocusRestoreSettings.edit().islandRichText(false).build();
        Object[] row = SettingsContract.toRow(off, "");
        assertEquals(0, row[SettingsContract.ISLAND_RICH_TEXT]);
        HookSettings current = HookSettings.fromCursor(namedCursor(SettingsContract.COLUMNS, row));
        assertFalse(current.islandRichText);
        HookSettings legacy = HookSettings.fromCursor(namedCursor(LEGACY_COLUMNS,
                SettingsContract.toRow(off, "", LEGACY_COLUMNS)));
        assertTrue(legacy.islandRichText);
        assertTrue(FocusRestoreSettings.defaults().islandRichText);
    }

    @Test
    public void castPickerChoiceRoundTripsThroughContract() {
        for (int picker : new int[]{FocusRestoreSettings.CAST_PICKER_NATIVE, FocusRestoreSettings.CAST_PICKER_MIPLAY}) {
            FocusRestoreSettings settings = FocusRestoreSettings.edit().mediaFocusCastPicker(picker).build();
            Object[] row = SettingsContract.toRow(settings, "");
            assertEquals(picker, row[SettingsContract.MEDIA_FOCUS_CAST_PICKER]);
            assertEquals(picker, HookSettings.fromCursor(namedCursor(SettingsContract.COLUMNS, row)).mediaFocusCastPicker);
        }
        assertEquals(FocusRestoreSettings.CAST_PICKER_NATIVE, FocusRestoreSettings.normalizeCastPicker(0));
        assertEquals(FocusRestoreSettings.CAST_PICKER_NATIVE, FocusRestoreSettings.normalizeCastPicker(7));
    }

    @Test
    public void directCastReplacesTheMediaBanner() {
        FocusRestoreSettings direct = FocusRestoreSettings.edit().mediaFocusNativeBanner(true).mediaFocusCastDirect(true).build();
        assertTrue(direct.mediaFocusCastDirect);
        assertFalse(direct.mediaFocusNativeBanner);
        assertFalse(HookSettings.fromSettings(direct).mediaFocusNativeBanner);
        FocusRestoreSettings banner = FocusRestoreSettings.edit().mediaFocusNativeBanner(true).mediaFocusCastDirect(false).build();
        assertTrue(banner.mediaFocusNativeBanner);
        assertFalse(banner.mediaFocusCastDirect);
    }

    @Test
    public void appearanceFieldsFollowNamesEvenWhenReorderedOrProjected() {
        FocusRestoreSettings settings = FocusRestoreSettings.edit().focusIconSizeDp(32).focusIconTextGapDp(24)
                .focusDividerStartDp(24).focusDividerEndDp(0).focusDividerWidthDp(4).focusDividerStyle(3).build();
        String[] projection = {"focus_divider_style", "focus_icon_size_dp", "focus_divider_end_offset_dp",
                "focus_divider_start_offset_dp", "focus_divider_width_dp", "focus_divider_style", "focus_icon_text_gap_dp"};
        assertArrayEquals(new Object[]{3, 32, 0, 24, 4, 3, 24}, SettingsContract.toRow(settings, "", projection));
        HookSettings hook = HookSettings.fromCursor(namedCursor(SettingsContract.COLUMNS, SettingsContract.toRow(settings, "")));
        assertEquals(32, hook.focusIconSizeDp);
        assertEquals(24, hook.focusIconTextGapDp);
        assertEquals(24, hook.focusDividerStartDp);
        assertEquals(0, hook.focusDividerEndDp);
        assertEquals(4, hook.focusDividerWidthDp);
        assertEquals(3, hook.focusDividerStyle);
        HookSettings legacy = HookSettings.fromCursor(namedCursor(LEGACY_COLUMNS, SettingsContract.toRow(settings, "", LEGACY_COLUMNS)));
        assertEquals(0, legacy.focusIconSizeDp);
        assertEquals(-1, legacy.focusIconTextGapDp);
        assertEquals(-25, legacy.focusDividerStartDp);
        assertEquals(-25, legacy.focusDividerEndDp);
        assertEquals(0, legacy.focusDividerWidthDp);
        assertEquals(0, legacy.focusDividerStyle);
    }

    @Test
    public void iconTextGapNamedReaderNormalizesOnlyItsOwnField() {
        String[] columns = {"focus_icon_text_gap_dp", "marquee_delay_ms", "text_width_dp",
                "focus_icon_size_dp", "limit_text_width", "focus_divider_end_offset_dp"};
        for (Object gap : new Object[]{null, Integer.MIN_VALUE, -1, 0, 24, Integer.MAX_VALUE}) {
            HookSettings hook = HookSettings.fromCursor(namedCursor(columns,
                    new Object[]{gap, 1000, 160, 8, 1, 12}));
            int expected = gap == null ? -1 : FocusRestoreSettings.normalizeFocusIconTextGapDp((Integer) gap);
            assertEquals(expected, hook.focusIconTextGapDp);
            assertEquals(8, hook.focusIconSizeDp);
            assertEquals(12, hook.focusDividerEndDp);
        }
    }

    @Test
    public void dividerProjectionDowngradesNegativeOffsetsOnlyForLegacyNames() {
        String[] projection = {"focus_divider_end_dp", "focus_divider_start_offset_dp",
                "focus_divider_start_dp", "focus_divider_end_offset_dp", "focus_divider_start_dp"};
        assertArrayEquals(projection, SettingsContract.columnsForProjection(projection));
        for (int offset : new int[]{-25, -24, -1, 0, 24}) {
            FocusRestoreSettings settings = FocusRestoreSettings.edit()
                    .focusDividerStartDp(offset).focusDividerEndDp(offset).build();
            int legacy = offset < 0 ? -1 : offset;
            assertArrayEquals(new Object[]{legacy, offset, legacy, offset, legacy},
                    SettingsContract.toRow(settings, "", projection));
            Object[] row = SettingsContract.toRow(settings, "");
            assertEquals(offset, row[SettingsContract.FOCUS_DIVIDER_START_DP]);
            assertEquals(offset, row[SettingsContract.FOCUS_DIVIDER_END_DP]);
            HookSettings current = HookSettings.fromCursor(namedCursor(SettingsContract.COLUMNS, row));
            assertEquals(offset, current.focusDividerStartDp);
            assertEquals(offset, current.focusDividerEndDp);
        }
    }

    @Test
    public void dividerNamedCursorMigratesLegacyAutoAndPrefersCurrentOffsets() {
        String[] legacyColumns = {"focus_divider_end_dp", "text_width_dp", "limit_text_width",
                "focus_divider_start_dp", "marquee_delay_ms"};
        for (int old : new int[]{-1, 0, 24}) {
            HookSettings hook = HookSettings.fromCursor(namedCursor(legacyColumns,
                    new Object[]{old, 160, 1, old, 1000}));
            assertEquals(old == -1 ? -25 : old, hook.focusDividerStartDp);
            assertEquals(old == -1 ? -25 : old, hook.focusDividerEndDp);
        }
        String[] mixedColumns = {"focus_divider_end_dp", "focus_divider_start_offset_dp",
                "text_width_dp", "focus_divider_end_offset_dp", "limit_text_width",
                "focus_divider_start_dp", "marquee_delay_ms"};
        for (int offset : new int[]{-25, -24, -1, 0, 24}) {
            HookSettings current = HookSettings.fromCursor(namedCursor(mixedColumns,
                    new Object[]{24, offset, 160, offset, 1, -1, 1000}));
            assertEquals(offset, current.focusDividerStartDp);
            assertEquals(offset, current.focusDividerEndDp);
        }
        // 新列为 null 与缺列均允许旧列迁移，其他字段仍按列名读取。
        HookSettings fallback = HookSettings.fromCursor(namedCursor(mixedColumns,
                new Object[]{0, null, 160, null, 1, -1, 1000}));
        assertEquals(-25, fallback.focusDividerStartDp);
        assertEquals(0, fallback.focusDividerEndDp);
        assertEquals(160, fallback.widthDp);
    }

    @Test
    public void expiredFocusIconDefaultsOnAndProviderPreservesOptOut() {
        FocusRestoreSettings enabled = FocusRestoreSettings.defaults();
        assertTrue(enabled.showExpiredFocusIcon);
        assertTrue(HookSettings.fromSettings(enabled).showExpiredFocusIcon);
        assertTrue(HookSettings.fromCursor(namedCursor(LEGACY_COLUMNS,
                SettingsContract.toRow(enabled, "legacy", LEGACY_COLUMNS))).showExpiredFocusIcon);

        FocusRestoreSettings disabled = FocusRestoreSettings.edit().showExpiredFocusIcon(false).build();
        String[] projection = {"text_width_dp", "show_expired_focus_icon", "limit_text_width", "marquee_delay_ms"};
        Object[] row = SettingsContract.toRow(disabled, "legacy", projection);
        assertEquals(0, row[1]);
        assertFalse(HookSettings.fromCursor(namedCursor(projection, row)).showExpiredFocusIcon);
        assertFalse(HookSettings.fromSettings(disabled).showExpiredFocusIcon);
    }

    private static FocusRestoreSettings distinctiveSettings() {
        return FocusRestoreSettings.edit().hookMode(4).limitWidth(false).widthDp(244).widthLandscapeDp(388)
                .marqueeDelayMs(1700).compatRetry(true).marqueeBounce(false).islandCompat(true)
                .disableIslandProperty(false).disableIslandFeatureCache(false).allowFocusClick(true)
                .hideNotificationIcons(false).showFocusDivider(false).tintIslandIcon(false)
                .focusIconPriority(FocusIconPriority.migrate(2, true))
                .useSmallIconFallback(true).notificationRowClickFallback(true).independentFocusBanner(true)
                .specialBannerNormalBackground(true).longPressNotificationRowClick(true).longPressSeconds(2.75f)
                .islandTextMode(1).focusMaxDisplaySeconds(12.5f).islandGeneralSeparator("general").islandSideSeparator("side")
                .showDesktopIcon(true).useLegacyLogo(true)
                .islandForcePackages(Collections.singleton("com.example.focus"))
                .focusTimeoutExemptPackages(Collections.singleton("com.example.travel"))
                .mediaFocusEnabled(true).mediaFocusNativeBanner(false).mediaFocusCastPicker(2).mediaFocusCastDirect(true).build();
    }

    private static void assertSnapshotsEqual(HookSettings expected, HookSettings actual) throws Exception {
        for (Field field : HookSettings.class.getDeclaredFields()) {
            assertEquals(field.getName(), field.get(expected), field.get(actual));
        }
    }

    static Cursor namedCursor(String[] columns, Object[] row) {
        assertEquals(columns.length, row.length);
        return (Cursor) Proxy.newProxyInstance(Cursor.class.getClassLoader(), new Class<?>[]{Cursor.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getColumnIndex": return Arrays.asList(columns).indexOf(args[0]);
                        case "getColumnCount": return columns.length;
                        case "isNull": return row[(Integer) args[0]] == null;
                        case "getInt": return ((Number) row[(Integer) args[0]]).intValue();
                        case "getFloat": return ((Number) row[(Integer) args[0]]).floatValue();
                        case "getString": return String.valueOf(row[(Integer) args[0]]);
                        default: throw new AssertionError("Unexpected Cursor call: " + method.getName());
                    }
                });
    }
}
