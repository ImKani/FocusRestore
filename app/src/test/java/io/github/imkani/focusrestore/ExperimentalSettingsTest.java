/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.content.SharedPreferences;
import android.database.Cursor;

import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ExperimentalSettingsTest {
    @Test
    public void classicGlassDefaultsOffAndSurvivesModeChangesAndBothStores() {
        assertFalse(FocusRestoreSettings.defaults().classicNotificationGlass);
        assertFalse(HookSettings.defaults().classicNotificationGlass);
        for (int mode : new int[]{FocusRestoreSettings.HOOK_MODE_OS3, FocusRestoreSettings.HOOK_MODE_OS4}) {
            SharedPreferences credential = memoryPreferences(new HashMap<>());
            SharedPreferences device = memoryPreferences(new HashMap<>());
            for (boolean enabled : new boolean[]{true, false}) {
                FocusRestoreSettings selected = FocusRestoreSettings.edit().hookMode(mode)
                        .classicNotificationGlass(enabled).advancedMaterialEnabled(!enabled).build();
                for (SharedPreferences store : new SharedPreferences[]{credential, device}) {
                    assertTrue(FocusRestoreSettings.edit(selected).build().save(store));
                    assertEquals(enabled, store.getAll().get("classic_notification_glass"));
                    HookSettings hook = HookSettings.fromSettings(FocusRestoreSettings.fromPreferences(store));
                    assertEquals(mode, hook.hookMode);
                    assertEquals(enabled, hook.classicNotificationGlass);
                    assertEquals(!enabled, hook.advancedMaterialEnabled);
                }
            }
        }
    }

    @Test
    public void advancedMaterialRoundTripsIndependentlyThroughBothStoresAndHookSettings() {
        for (boolean ordinaryBackground : new boolean[]{false, true}) {
            Map<String, Object> credentialValues = new HashMap<>();
            Map<String, Object> deviceValues = new HashMap<>();
            SharedPreferences credential = memoryPreferences(credentialValues);
            SharedPreferences device = memoryPreferences(deviceValues);
            // 同一存储先开后关，检查 false 会覆盖旧 true，而不重置普通背景或岛转换。
            for (boolean enabled : new boolean[]{true, false}) {
                FocusRestoreSettings selected = FocusRestoreSettings.edit()
                        .advancedMaterialEnabled(enabled)
                        .specialBannerNormalBackground(ordinaryBackground)
                        .islandCompat(false).disableIslandProperty(true)
                        .disableIslandFeatureCache(true).independentFocusBanner(true).build();
                FocusRestoreSettings copied = FocusRestoreSettings.edit(selected).build();
                assertEquals(enabled, copied.advancedMaterialEnabled);
                assertTrue(copied.describe().contains("advancedMaterialEnabled=" + enabled));
                for (SharedPreferences store : new SharedPreferences[]{credential, device}) {
                    assertTrue(copied.save(store));
                    assertEquals(enabled, store.getAll().get("advanced_material_enabled"));
                    FocusRestoreSettings loaded = FocusRestoreSettings.fromPreferences(store);
                    assertEquals(enabled, loaded.advancedMaterialEnabled);
                    assertEquals(ordinaryBackground, loaded.specialBannerNormalBackground);
                    for (HookSettings hook : new HookSettings[]{HookSettings.fromSettings(loaded),
                            HookSettings.fromCursor(SettingsContractTest.namedCursor(
                                    SettingsContract.COLUMNS, SettingsContract.toRow(loaded, "")))}) {
                        assertEquals(enabled, hook.advancedMaterialEnabled);
                        assertEquals(ordinaryBackground, hook.specialBannerNormalBackground);
                        assertFalse(hook.islandCompat);
                        assertTrue(hook.disableIslandProperty);
                        assertTrue(hook.disableIslandFeatureCache);
                        assertTrue(hook.independentFocusBanner);
                    }
                }
            }
        }
    }

    @Test
    public void missingOrWrongTypedAdvancedMaterialPreferenceStaysOffWithoutMigratingOldBackground() {
        assertFalse(FocusRestoreSettings.DEFAULT_ADVANCED_MATERIAL_ENABLED);
        assertFalse(FocusRestoreSettings.defaults().advancedMaterialEnabled);
        assertFalse(HookSettings.defaults().advancedMaterialEnabled);
        for (boolean ordinaryBackground : new boolean[]{false, true}) {
            for (Object value : new Object[]{null, 1, "true"}) {
                Map<String, Object> values = new HashMap<>();
                values.put("special_banner_normal_background", ordinaryBackground);
                if (value != null) values.put("advanced_material_enabled", value);
                Map<String, Object> before = new HashMap<>(values);
                FocusRestoreSettings loaded = FocusRestoreSettings.fromPreferences(memoryPreferences(values));
                assertFalse(loaded.advancedMaterialEnabled);
                assertEquals(ordinaryBackground, loaded.specialBannerNormalBackground);
                assertEquals("Reading old preferences must not opt into material", before, values);
            }
        }
    }

    @Test public void adaptiveWidthDefaultAndAllContractsRemainIndependent() throws Exception {
        assertFalse(FocusRestoreSettings.defaults().adaptiveFocusWidth);
        FocusRestoreSettings selected = FocusRestoreSettings.edit().adaptiveFocusWidth(true).build();
        SharedPreferences store = memoryPreferences(new HashMap<>());
        assertTrue(selected.save(store));
        assertTrue(FocusRestoreSettings.fromPreferences(store).adaptiveFocusWidth);
        assertTrue(SettingsBackupCodec.decode(SettingsBackupCodec.encode(selected)).adaptiveFocusWidth);
        HookSettings hook = HookSettings.fromCursor(SettingsContractTest.namedCursor(SettingsContract.COLUMNS,
                SettingsContract.toRow(selected, "")));
        assertTrue(hook.adaptiveFocusWidth);
        assertFalse(hook.focusSwipeEnabled);
        assertFalse(SettingsBackupCodec.decode("{\"format\":\"FocusRestore.settings\",\"formatVersion\":1,\"appVersion\":\"0.42.1(319)\",\"settings\":{}}"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)).adaptiveFocusWidth);
    }
    @Test
    public void missingBannerBackgroundColumnUsesTheUserSettingDefault() {
        HookSettings missing = HookSettings.fromCursor(SettingsContractTest.namedCursor(
                new String[]{"limit_text_width", "text_width_dp", "marquee_delay_ms"},
                new Object[]{1, 160, 1000}));
        assertEquals(FocusRestoreSettings.DEFAULT_SPECIAL_BANNER_NORMAL_BACKGROUND,
                missing.specialBannerNormalBackground);
        FocusRestoreSettings saved = FocusRestoreSettings.edit().specialBannerNormalBackground(false).build();
        assertFalse(HookSettings.fromCursor(SettingsContractTest.namedCursor(
                SettingsContract.COLUMNS, SettingsContract.toRow(saved, ""))).specialBannerNormalBackground);
    }

    @Test
    public void newDefaultsApplyOnlyToMissingFieldsAndKeepSavedChoices() throws Exception {
        Map<String, Object> empty = new HashMap<>();
        FocusRestoreSettings defaults = FocusRestoreSettings.fromPreferences(memoryPreferences(empty));
        assertEquals(160, defaults.widthDp);
        assertEquals(600, defaults.widthLandscapeDp);
        assertTrue(defaults.islandCompat);
        assertTrue(defaults.islandRichText);
        assertTrue(defaults.limitWidth);
        assertTrue(defaults.independentFocusBanner);
        assertEquals(0, defaults.focusIconSizeDp);
        assertFalse(defaults.customTouchWidth);
        assertEquals(defaults.widthDp, defaults.touchWidthDp);
        assertEquals(defaults.widthLandscapeDp, defaults.touchWidthLandscapeDp);
        assertTrue("loading defaults must not initialize storage", empty.isEmpty());

        FocusRestoreSettings previous = FocusRestoreSettings.edit().widthLandscapeDp(160)
                .touchWidthLandscapeDp(160).islandCompat(false).limitWidth(false)
                .independentFocusBanner(false).focusIconSizeDp(8).hookMode(4).build();
        SharedPreferences store = memoryPreferences(new HashMap<>());
        assertTrue(previous.save(store));
        for (FocusRestoreSettings restored : new FocusRestoreSettings[]{
                FocusRestoreSettings.fromPreferences(store),
                SettingsBackupCodec.decode(SettingsBackupCodec.encode(previous))}) {
            assertEquals(160, restored.widthLandscapeDp);
            assertEquals(160, restored.touchWidthLandscapeDp);
            assertFalse(restored.islandCompat);
            assertFalse(restored.limitWidth);
            assertFalse(restored.independentFocusBanner);
            assertEquals(8, restored.focusIconSizeDp);
            assertEquals(4, restored.hookMode);
        }
        Map<String, Object> portraitOnly = new HashMap<>();
        portraitOnly.put(FocusRestoreSettings.KEY_WIDTH_DP, 244);
        assertEquals(244, FocusRestoreSettings.fromPreferences(memoryPreferences(portraitOnly)).widthLandscapeDp);
    }

    @Test
    public void colorFallbackUsesItsOwnPreferenceAndDefaultsOff() {
        SharedPreferences store = memoryPreferences(new HashMap<>());
        assertFalse(FocusRestoreSettings.fromPreferences(store).skipUnadaptedColorSmallIcon);
        FocusRestoreSettings.edit().skipUnadaptedColorSmallIcon(true).build().save(store);
        FocusRestoreSettings saved = FocusRestoreSettings.fromPreferences(store);
        assertTrue(saved.skipUnadaptedColorSmallIcon);
        assertFalse(saved.autoFallbackSmallIcon);
    }

    @Test
    public void adaptiveSmallIconThresholdsRoundTripThroughPreferencesBackupAndProvider() throws Exception {
        SharedPreferences store = memoryPreferences(new HashMap<>());
        FocusRestoreSettings defaults = FocusRestoreSettings.fromPreferences(store);
        assertEquals(82, defaults.adaptiveSmallIconCoverage);
        assertEquals(98, defaults.adaptiveSmallIconRadius);
        FocusRestoreSettings chosen = FocusRestoreSettings.edit()
                .adaptiveSmallIconCoverage(85).adaptiveSmallIconRadius(96).build();
        assertTrue(chosen.save(store));
        for (FocusRestoreSettings restored : new FocusRestoreSettings[]{
                FocusRestoreSettings.fromPreferences(store),
                SettingsBackupCodec.decode(SettingsBackupCodec.encode(chosen))}) {
            HookSettings hook = HookSettings.fromCursor(SettingsContractTest.namedCursor(
                    SettingsContract.COLUMNS, SettingsContract.toRow(restored, "")));
            assertEquals(85, hook.adaptiveSmallIconCoverage);
            assertEquals(96, hook.adaptiveSmallIconRadius);
        }
        HookSettings legacy = HookSettings.fromCursor(SettingsContractTest.namedCursor(SettingsContractTest.LEGACY_COLUMNS,
                SettingsContract.toRow(chosen, "", SettingsContractTest.LEGACY_COLUMNS)));
        assertEquals(82, legacy.adaptiveSmallIconCoverage);
        assertEquals(98, legacy.adaptiveSmallIconRadius);
    }

    @Test
    public void smallIconSizesRoundTripThroughPreferencesBackupAndProvider() throws Exception {
        SharedPreferences store = memoryPreferences(new HashMap<>());
        for (int size = 1; size < 8; size++) {
            FocusRestoreSettings chosen = FocusRestoreSettings.edit().focusIconSizeDp(size).build();
            assertTrue(chosen.save(store));
            for (FocusRestoreSettings restored : new FocusRestoreSettings[]{
                    FocusRestoreSettings.fromPreferences(store),
                    SettingsBackupCodec.decode(SettingsBackupCodec.encode(chosen))}) {
                assertEquals(size, restored.focusIconSizeDp);
                HookSettings hook = HookSettings.fromCursor(SettingsContractTest.namedCursor(
                        SettingsContract.COLUMNS, SettingsContract.toRow(restored, "")));
                assertEquals(size, hook.focusIconSizeDp);
            }
        }
    }

    @Test
    public void iconChoicesAndIndependentTintRoundTripWithoutChangingPriority() throws Exception {
        assertEquals(FocusIconPriority.DEFAULT_ORDER, FocusRestoreSettings.defaults().focusIconPriority);
        assertArrayEquals(new int[]{0, 1, 3, 2}, FocusIconPriority.order(
                FocusRestoreSettings.fromPreferences(memoryPreferences(new HashMap<>())).focusIconPriority));
        assertTrue(FocusRestoreSettings.defaults().tintDeviceIcon);
        for (int priority = 0; priority < FocusRestoreSettings.ICON_ORDER_COUNT; priority++) {
            int expected = FocusIconPriority.migrate(priority, false);
            for (int mask = 0; mask < 4; mask++) {
                FocusRestoreSettings settings = FocusRestoreSettings.edit().focusIconPriority(priority)
                        .tintIslandIcon((mask & 1) != 0).tintDeviceIcon((mask & 2) != 0).build();
                Map<String, Object> values = new HashMap<>();
                values.put("show_island_icon", true); // 保存要清除废弃状态，不能让它再次影响排序。
                SharedPreferences store = memoryPreferences(values);
                assertTrue(settings.save(store));
                assertFalse(values.containsKey("show_island_icon"));
                for (FocusRestoreSettings copy : new FocusRestoreSettings[]{
                        FocusRestoreSettings.edit(settings).build(), FocusRestoreSettings.fromPreferences(store),
                        SettingsBackupCodec.decode(SettingsBackupCodec.encode(settings))}) {
                    assertEquals(expected, copy.focusIconPriority);
                    assertEquals(FocusIconPriority.smallFirst(expected), copy.useSmallIconFallback);
                    assertEquals(settings.tintIslandIcon, copy.tintIslandIcon);
                    assertEquals(settings.tintDeviceIcon, copy.tintDeviceIcon);
                    HookSettings hook = HookSettings.fromCursor(SettingsContractTest.namedCursor(
                            SettingsContract.COLUMNS, SettingsContract.toRow(copy, "")));
                    assertEquals(expected, hook.focusIconPriority);
                    assertEquals(settings.tintDeviceIcon, hook.tintDeviceIcon);
                }
            }
        }
    }

    @Test
    public void missingPriorityMigratesLegacyFlagsOnceAndExplicitPriorityWins() {
        Map<String, Object> metadata = new HashMap<>();
        assertEquals(6, FocusRestoreSettings.fromPreferences(memoryPreferences(metadata)).focusIconPriority);
        metadata.put("island_app_cache", "cached");
        metadata.put("hook_settings_ready", true);
        metadata.put("settings_generation", 4L);
        assertEquals(6, FocusRestoreSettings.fromPreferences(memoryPreferences(metadata)).focusIconPriority);
        for (int old = -1; old < 6; old++) for (boolean small : new boolean[]{false, true}) {
            for (boolean island : new boolean[]{false, true}) {
                Map<String, Object> values = legacyPreferences();
                values.put("use_small_icon_fallback", small);
                values.put("show_island_icon", island);
                if (old >= 0) values.put("focus_icon_priority", old);
                int raw = old >= 0 ? old : small ? 2 : island ? 1 : 0;
                int expected = FocusIconPriority.migrate(raw, island);
                SharedPreferences store = memoryPreferences(values);
                FocusRestoreSettings migrated = FocusRestoreSettings.fromPreferences(store);
                assertEquals(expected, migrated.focusIconPriority);
                int[] order = FocusIconPriority.order(expected);
                assertEquals(3, order[island ? 0 : 3]);
                HookSettings oldProvider = HookSettings.fromCursor(SettingsContractTest.namedCursor(
                        new String[]{"limit_text_width", "text_width_dp", "marquee_delay_ms",
                                "focus_icon_priority", "show_island_icon"},
                        new Object[]{0, 244, 1700, raw, island ? 1 : 0}));
                assertEquals(expected, oldProvider.focusIconPriority);
                assertTrue(migrated.save(store));
                assertFalse("retired switch must be removed on save", values.containsKey("show_island_icon"));
                values.put("show_island_icon", !island);
                values.put("use_small_icon_fallback", !small);
                assertEquals(expected, FocusRestoreSettings.fromPreferences(store).focusIconPriority);
            }
        }
        assertEquals(FocusIconPriority.migrate(0, false),
                FocusRestoreSettings.edit().focusIconPriority(-1).build().focusIconPriority);
        assertEquals(6, FocusRestoreSettings.edit().focusIconPriority(6).build().focusIconPriority);
    }

    @Test
    public void allIconPermutationsKeepExactFallbackOrderAndAreIsolatedFromCallers() {
        int[][] expected = {{0, 1, 2}, {1, 0, 2}, {2, 0, 1},
                {0, 2, 1}, {1, 2, 0}, {2, 1, 0}};
        for (int priority = 0; priority < expected.length; priority++) {
            assertArrayEquals(expected[priority], FocusIconPriority.order(priority));
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int priority = 6; priority < 30; priority++) {
            int[] order = FocusIconPriority.order(priority);
            assertEquals(4, order.length);
            int[] sorted = order.clone(); java.util.Arrays.sort(sorted);
            assertArrayEquals(new int[]{0, 1, 2, 3}, sorted);
            assertTrue(seen.add(java.util.Arrays.toString(order)));
            assertEquals(priority, FocusIconPriority.indexOf(order));
            order[0] = -1;
            assertTrue(FocusIconPriority.order(priority)[0] >= 0);
        }
        assertEquals(24, seen.size());
        assertEquals(-1, FocusIconPriority.indexOf(new int[]{0, 0, 2, 3}));
        assertEquals(-1, FocusIconPriority.indexOf(new int[]{0, 1}));
        assertEquals(-1, FocusIconPriority.indexOf(null));
        for (int invalid : new int[]{Integer.MIN_VALUE, -1, 30, Integer.MAX_VALUE}) {
            assertArrayEquals(expected[0], FocusIconPriority.order(invalid));
        }
    }
    @Test
    public void customTouchWidthIsOptionalAndIndependentAcrossStoresProviderAndBackup() throws Exception {
        FocusRestoreSettings defaults = FocusRestoreSettings.defaults();
        assertFalse(defaults.customTouchWidth);
        assertFalse(HookSettings.defaults().customTouchWidth);
        assertEquals(160, defaults.touchWidthDp);
        assertEquals(600, defaults.touchWidthLandscapeDp);
        FocusRestoreSettings legacy = FocusRestoreSettings.fromPreferences(memoryPreferences(legacyPreferences()));
        assertFalse(legacy.customTouchWidth);
        assertEquals(160, legacy.touchWidthDp);
        assertEquals(600, legacy.touchWidthLandscapeDp);
        Map<String, Object> first = new HashMap<>();
        Map<String, Object> second = new HashMap<>();
        for (boolean enabled : new boolean[]{true, false}) {
            FocusRestoreSettings settings = FocusRestoreSettings.edit().limitWidth(false)
                    .widthDp(244).widthLandscapeDp(1200).customTouchWidth(enabled)
                    .touchWidthDp(100).touchWidthLandscapeDp(720).build();
            assertTouchWidths(FocusRestoreSettings.edit(settings).build(), enabled);
            assertTouchWidths(SettingsBackupCodec.decode(SettingsBackupCodec.encode(settings)), enabled);
            for (Map<String, Object> values : new Map[]{first, second}) {
                SharedPreferences store = memoryPreferences(values);
                assertTrue(settings.save(store));
                FocusRestoreSettings loaded = FocusRestoreSettings.fromPreferences(store);
                assertTouchWidths(loaded, enabled);
                for (HookSettings hook : new HookSettings[]{HookSettings.fromSettings(loaded),
                        HookSettings.fromCursor(SettingsContractTest.namedCursor(SettingsContract.COLUMNS,
                                SettingsContract.toRow(loaded, "legacy")))}) {
                    assertEquals(enabled, hook.customTouchWidth);
                    assertEquals(100, hook.touchWidthDp);
                    assertEquals(720, hook.touchWidthLandscapeDp);
                    assertFalse(hook.limitWidth);
                    assertEquals(244, hook.widthDp);
                    assertEquals(1200, hook.widthLandscapeDp);
                }
            }
            HookSettings old = HookSettings.fromCursor(SettingsContractTest.namedCursor(
                    SettingsContractTest.LEGACY_COLUMNS, SettingsContract.toRow(settings, "legacy",
                    SettingsContractTest.LEGACY_COLUMNS)));
            assertFalse(old.customTouchWidth);
            assertEquals(160, old.touchWidthDp);
            assertEquals(600, old.touchWidthLandscapeDp);
        }
    }

    @Test
    public void touchWidthBoundsDoNotChangeDisplayWidthOrEnableTheFeature() {
        FocusRestoreSettings settings = FocusRestoreSettings.edit().widthDp(244).widthLandscapeDp(1200)
                .touchWidthDp(-1).touchWidthLandscapeDp(Integer.MAX_VALUE).build();
        assertFalse(settings.customTouchWidth);
        assertEquals(80, settings.touchWidthDp);
        assertEquals(1600, settings.touchWidthLandscapeDp);
        assertEquals(244, settings.widthDp);
        assertEquals(1200, settings.widthLandscapeDp);
        FocusRestoreSettings reverse = FocusRestoreSettings.edit().touchWidthDp(Integer.MAX_VALUE)
                .touchWidthLandscapeDp(-1).build();
        assertEquals(400, reverse.touchWidthDp);
        assertEquals(80, reverse.touchWidthLandscapeDp);
    }

    @Test
    public void appearanceSurvivesBothStoresCopyBackupAndNamedProvider() throws Exception {
        SharedPreferences first = memoryPreferences(new HashMap<>());
        SharedPreferences second = memoryPreferences(new HashMap<>());
        // 先保存自定义再恢复自动，防止关闭或归零后只更新 UI 而存储仍残留旧值。
        for (boolean custom : new boolean[]{true, false}) {
            FocusRestoreSettings settings = FocusRestoreSettings.edit().hookMode(3).showFocusDivider(false)
                    .focusIconSizeDp(custom ? 8 : 0).focusIconTextGapDp(custom ? 24 : -1).focusDividerStartDp(custom ? -1 : -25)
                    .focusDividerEndDp(custom ? 24 : -25).focusDividerWidthDp(custom ? 4 : 0)
                    .focusDividerStyle(custom ? 2 : 0).build();
            for (SharedPreferences store : new SharedPreferences[]{first, second}) {
                assertTrue(settings.save(store));
                FocusRestoreSettings loaded = FocusRestoreSettings.fromPreferences(store);
                for (FocusRestoreSettings copy : new FocusRestoreSettings[]{loaded,
                        FocusRestoreSettings.edit(loaded).build(), SettingsBackupCodec.decode(SettingsBackupCodec.encode(loaded))}) {
                    HookSettings hook = HookSettings.fromCursor(SettingsContractTest.namedCursor(SettingsContract.COLUMNS, SettingsContract.toRow(copy, "")));
                    assertEquals(settings.focusIconSizeDp, copy.focusIconSizeDp);
                    assertEquals(settings.focusIconTextGapDp, copy.focusIconTextGapDp);
                    assertEquals(settings.focusIconTextGapDp, hook.focusIconTextGapDp);
                    assertEquals(settings.focusDividerStartDp, copy.focusDividerStartDp);
                    assertEquals(settings.focusDividerEndDp, copy.focusDividerEndDp);
                    assertEquals(settings.focusDividerWidthDp, copy.focusDividerWidthDp);
                    assertEquals(settings.focusDividerStyle, copy.focusDividerStyle);
                    assertEquals(settings.focusIconSizeDp, hook.focusIconSizeDp);
                    assertEquals(settings.focusDividerStartDp, hook.focusDividerStartDp);
                    assertEquals(settings.focusDividerEndDp, hook.focusDividerEndDp);
                    assertEquals(settings.focusDividerWidthDp, hook.focusDividerWidthDp);
                    assertEquals(settings.focusDividerStyle, hook.focusDividerStyle);
                    assertFalse(copy.showFocusDivider);
                    assertEquals(3, copy.hookMode);
                }
                assertEquals(settings.focusIconSizeDp, store.getInt("focus_icon_size_dp", -99));
                assertEquals(settings.focusDividerWidthDp, store.getInt("focus_divider_width_dp", -99));
            }
        }
        FocusRestoreSettings legacy = FocusRestoreSettings.fromPreferences(memoryPreferences(legacyPreferences()));
        assertEquals(0, legacy.focusIconSizeDp);
        assertEquals(-25, legacy.focusDividerStartDp);
        assertEquals(-25, legacy.focusDividerEndDp);
        assertEquals(0, legacy.focusDividerWidthDp);
        assertEquals(0, legacy.focusDividerStyle);
    }

    @Test
    public void iconTextGapAllValuesRoundTripWithoutChangingIconSizeOrDivider() throws Exception {
        SharedPreferences first = memoryPreferences(new HashMap<>());
        SharedPreferences second = memoryPreferences(new HashMap<>());
        assertEquals(-1, FocusRestoreSettings.defaults().focusIconTextGapDp);
        assertEquals(-1, HookSettings.defaults().focusIconTextGapDp);
        for (int gap = -1; gap <= 24; gap++) {
            FocusRestoreSettings chosen = FocusRestoreSettings.edit().focusIconSizeDp(8)
                    .focusIconTextGapDp(gap).focusDividerEndDp(12).build();
            for (SharedPreferences store : new SharedPreferences[]{first, second}) {
                assertTrue(chosen.save(store));
                assertEquals(gap, store.getInt(FocusRestoreSettings.KEY_FOCUS_ICON_TEXT_GAP_DP, -99));
                for (FocusRestoreSettings copy : new FocusRestoreSettings[]{FocusRestoreSettings.fromPreferences(store),
                        FocusRestoreSettings.edit(chosen).build(), SettingsBackupCodec.decode(SettingsBackupCodec.encode(chosen))}) {
                    assertEquals(gap, copy.focusIconTextGapDp);
                    assertEquals(8, copy.focusIconSizeDp);
                    assertEquals(12, copy.focusDividerEndDp);
                    assertEquals(gap, HookSettings.fromSettings(copy).focusIconTextGapDp);
                    assertEquals(gap, HookSettings.fromCursor(SettingsContractTest.namedCursor(
                            SettingsContract.COLUMNS, SettingsContract.toRow(copy, ""))).focusIconTextGapDp);
                }
            }
        }
        assertEquals(-1, FocusRestoreSettings.normalizeFocusIconTextGapDp(Integer.MIN_VALUE));
        assertEquals(24, FocusRestoreSettings.normalizeFocusIconTextGapDp(Integer.MAX_VALUE));
    }

    @Test
    public void appearanceBoundsAndSliderStepsAlwaysProduceSaveableValues() {
        for (int progress = 0; progress <= 32; progress++) {
            int size = FocusRestoreSettings.focusIconSizeFromProgress(progress);
            assertEquals(progress, size);
            assertEquals(progress, FocusRestoreSettings.focusIconSizeToProgress(size));
        }
        assertEquals(-25, FocusRestoreSettings.AUTO_FOCUS_DIVIDER_SPACING_DP);
        for (int progress = 0; progress <= 49; progress++) {
            int spacing = FocusRestoreSettings.focusDividerSpacingFromProgress(progress);
            assertEquals(progress == 0 ? -25 : progress - 25, spacing);
            assertEquals(progress, FocusRestoreSettings.focusDividerSpacingToProgress(spacing));
            FocusRestoreSettings settings = FocusRestoreSettings.edit()
                    .focusDividerStartDp(spacing).focusDividerEndDp(spacing).build();
            SharedPreferences store = memoryPreferences(new HashMap<>());
            assertTrue(settings.save(store));
            assertEquals(spacing, FocusRestoreSettings.fromPreferences(store).focusDividerStartDp);
            assertEquals(spacing, FocusRestoreSettings.fromPreferences(store).focusDividerEndDp);
        }
        assertEquals(24, FocusRestoreSettings.focusDividerSpacingToProgress(-1));
        assertEquals(25, FocusRestoreSettings.focusDividerSpacingToProgress(0));
        for (int invalid : new int[]{Integer.MIN_VALUE, -1}) assertEquals(0, FocusRestoreSettings.normalizeFocusIconSizeDp(invalid));
        assertEquals(32, FocusRestoreSettings.normalizeFocusIconSizeDp(Integer.MAX_VALUE));
        FocusRestoreSettings bounded = FocusRestoreSettings.edit().focusDividerStartDp(-26).focusDividerEndDp(25)
                .focusDividerWidthDp(5).focusDividerStyle(4).build();
        assertEquals(-25, bounded.focusDividerStartDp);
        assertEquals(24, bounded.focusDividerEndDp);
        assertEquals(4, bounded.focusDividerWidthDp);
        assertEquals(0, bounded.focusDividerStyle);
        assertEquals(0, FocusRestoreSettings.edit().focusDividerWidthDp(-1).build().focusDividerWidthDp);
    }

    @Test
    public void dividerOffsetsMigrateLegacyPreferencesAndNewKeysWinWithoutRewritingOnRead() throws Exception {
        for (int old : new int[]{-1, 0, 24}) {
            Map<String, Object> values = legacyPreferences();
            values.put("focus_divider_start_dp", old);
            values.put("focus_divider_end_dp", old);
            Map<String, Object> before = new HashMap<>(values);
            SharedPreferences store = memoryPreferences(values);
            FocusRestoreSettings migrated = FocusRestoreSettings.fromPreferences(store);
            int expected = old == -1 ? -25 : old;
            assertEquals(expected, migrated.focusDividerStartDp);
            assertEquals(expected, migrated.focusDividerEndDp);
            assertEquals(before, values);
            assertTrue(migrated.save(store));
            assertEquals(expected, values.get("focus_divider_start_offset_dp"));
            assertEquals(expected, values.get("focus_divider_end_offset_dp"));
            assertEquals(old, values.get("focus_divider_start_dp"));
            assertEquals(old, values.get("focus_divider_end_dp"));
        }
        SharedPreferences store = memoryPreferences(new HashMap<>());
        for (int offset : new int[]{-24, -1, 0, 24, -25}) {
            FocusRestoreSettings settings = FocusRestoreSettings.edit()
                    .focusDividerStartDp(offset).focusDividerEndDp(offset).build();
            assertTrue(settings.save(store));
            assertEquals(offset, store.getInt("focus_divider_start_offset_dp", 99));
            assertEquals(offset, store.getInt("focus_divider_end_offset_dp", 99));
            assertEquals(offset < 0 ? -1 : offset, store.getInt("focus_divider_start_dp", 99));
            assertEquals(offset < 0 ? -1 : offset, store.getInt("focus_divider_end_dp", 99));
            // 新旧键并存时，旧 Hook 的自动降级值不能吞掉真实负间距。
            for (FocusRestoreSettings copy : new FocusRestoreSettings[]{FocusRestoreSettings.fromPreferences(store),
                    FocusRestoreSettings.edit(settings).build(),
                    SettingsBackupCodec.decode(SettingsBackupCodec.encode(settings))}) {
                assertEquals(offset, copy.focusDividerStartDp);
                assertEquals(offset, copy.focusDividerEndDp);
                HookSettings hook = HookSettings.fromCursor(SettingsContractTest.namedCursor(
                        SettingsContract.COLUMNS, SettingsContract.toRow(copy, "")));
                assertEquals(offset, hook.focusDividerStartDp);
                assertEquals(offset, hook.focusDividerEndDp);
            }
        }
        Map<String, Object> mixed = legacyPreferences();
        mixed.put("focus_divider_start_dp", 24);
        mixed.put("focus_divider_end_dp", -1);
        mixed.put("focus_divider_start_offset_dp", -1);
        mixed.put("focus_divider_end_offset_dp", 0);
        FocusRestoreSettings preferred = FocusRestoreSettings.fromPreferences(memoryPreferences(mixed));
        assertEquals(-1, preferred.focusDividerStartDp);
        assertEquals(0, preferred.focusDividerEndDp);
    }

    private static void assertTouchWidths(FocusRestoreSettings settings, boolean enabled) {
        assertEquals(enabled, settings.customTouchWidth);
        assertEquals(100, settings.touchWidthDp);
        assertEquals(720, settings.touchWidthLandscapeDp);
        assertFalse(settings.limitWidth);
        assertEquals(244, settings.widthDp);
        assertEquals(1200, settings.widthLandscapeDp);
    }

    @Test
    public void swipeIsOptionalAndRoundTripsThroughBothStoresAndNamedProvider() throws Exception {
        assertFalse(FocusRestoreSettings.defaults().focusSwipeEnabled);
        assertFalse(HookSettings.defaults().focusSwipeEnabled);
        assertFalse(FocusRestoreSettings.fromPreferences(memoryPreferences(legacyPreferences())).focusSwipeEnabled);
        Map<String, Object> first = new HashMap<>();
        Map<String, Object> second = new HashMap<>();
        for (boolean enabled : new boolean[]{true, false}) {
            FocusRestoreSettings settings = FocusRestoreSettings.edit().focusSwipeEnabled(enabled).build();
            assertEquals(enabled, FocusRestoreSettings.edit(settings).build().focusSwipeEnabled);
            assertEquals(enabled, HookSettings.fromSettings(settings).focusSwipeEnabled);
            for (Map<String, Object> values : new Map[]{first, second}) {
                SharedPreferences store = memoryPreferences(values);
                assertTrue(settings.save(store));
                FocusRestoreSettings loaded = FocusRestoreSettings.fromPreferences(store);
                assertEquals(enabled, loaded.focusSwipeEnabled);
                assertEquals(enabled, HookSettings.fromCursor(SettingsContractTest.namedCursor(
                        SettingsContract.COLUMNS, SettingsContract.toRow(loaded, "legacy"))).focusSwipeEnabled);
            }
            assertEquals(enabled, SettingsBackupCodec.decode(SettingsBackupCodec.encode(settings)).focusSwipeEnabled);
            assertFalse(HookSettings.fromCursor(SettingsContractTest.namedCursor(
                    SettingsContractTest.LEGACY_COLUMNS, SettingsContract.toRow(settings, "legacy",
                    SettingsContractTest.LEGACY_COLUMNS))).focusSwipeEnabled);
        }
        assertFalse(SettingsBackupCodec.decode(SettingsBackupCodec.encode(FocusRestoreSettings.defaults()))
                .focusSwipeEnabled);
    }

    @Test
    public void longPressDefaultsAndLegacyColumnsStayOff() {
        // 旧配置和旧 33 列不能继承短按开启状态，空列也必须安全关闭。
        assertFalse(FocusRestoreSettings.defaults().longPressNotificationRowClick);
        assertFalse(HookSettings.defaults().longPressNotificationRowClick);
        assertEquals(0.5f, HookSettings.defaults().longPressSeconds, 0f);
        FocusRestoreSettings legacy = FocusRestoreSettings.fromPreferences(
                memoryPreferences(legacyPreferences()));
        assertFalse(legacy.longPressNotificationRowClick);
        assertEquals(0.5f, legacy.longPressSeconds, 0f);
        Object[] row = legacyProviderRow(FocusRestoreSettings.edit()
                .allowFocusClick(true).notificationRowClickFallback(true)
                .independentFocusBanner(true).longPressNotificationRowClick(true)
                .longPressSeconds(2.75f).build(), "legacy");
        for (Object[] old : new Object[][]{Arrays.copyOf(row, 33), Arrays.copyOf(row, 35)}) {
            if (old.length == 35) {
                old[33] = null;
                old[34] = null;
            }
            HookSettings hook = HookSettings.fromCursor(positionedCursor(old));
            assertFalse(hook.longPressNotificationRowClick);
            assertEquals(0.5f, hook.longPressSeconds, 0f);
            assertTrue(hook.allowFocusClick);
            assertTrue(hook.notificationRowClickFallback);
            assertTrue(hook.independentFocusBanner);
        }
    }

    @Test
    public void longPressRoundTripsIndependentlyThroughBothStoresAndProvider() {
        Map<String, Object> credentialValues = legacyPreferences();
        Map<String, Object> deviceValues = legacyPreferences();
        SharedPreferences credential = memoryPreferences(credentialValues);
        SharedPreferences device = memoryPreferences(deviceValues);
        // 开关组合包含短按全部关闭；长按开关和时长均不得被短按状态修改。
        for (int mask = 0; mask < 16; mask++) {
            boolean enabled = (mask & 8) != 0;
            FocusRestoreSettings settings = FocusRestoreSettings.edit()
                    .allowFocusClick((mask & 1) != 0)
                    .notificationRowClickFallback((mask & 2) != 0)
                    .independentFocusBanner((mask & 4) != 0)
                    .longPressNotificationRowClick(enabled).longPressSeconds(2.75f).build();
            FocusRestoreSettings copied = FocusRestoreSettings.edit(settings).build();
            assertEquals(enabled, copied.longPressNotificationRowClick);
            assertEquals(2.75f, copied.longPressSeconds, 0f);
            assertTrue(copied.describe().contains("longPressNotificationRowClick=" + enabled));
            for (SharedPreferences store : new SharedPreferences[]{credential, device}) {
                assertTrue(copied.save(store, mask + 1L));
                FocusRestoreSettings loaded = FocusRestoreSettings.fromPreferences(store);
                assertEquals(enabled, loaded.longPressNotificationRowClick);
                assertEquals(2.75f, loaded.longPressSeconds, 0f);
                Object[] row = legacyProviderRow(loaded, "legacy");
                assertEquals(35, row.length);
                assertEquals(enabled ? 1 : 0, row[33]);
                assertEquals(2.75f, (Float) row[34], 0f);
                for (HookSettings hook : new HookSettings[]{HookSettings.fromSettings(loaded),
                        HookSettings.fromCursor(positionedCursor(row))}) {
                    assertEquals(enabled, hook.longPressNotificationRowClick);
                    assertEquals(2.75f, hook.longPressSeconds, 0f);
                    assertEquals((mask & 1) != 0, hook.allowFocusClick);
                    assertEquals((mask & 2) != 0, hook.notificationRowClickFallback);
                    assertEquals((mask & 4) != 0, hook.independentFocusBanner);
                    assertTrue(hook.describe().contains("longPressSeconds=2.75"));
                }
            }
        }
        // 在同一存储关闭已开启选项，必须覆盖 true，同时保留用户时长。
        assertTrue(FocusRestoreSettings.edit().longPressSeconds(2.75f).build().save(credential));
        assertEquals(Boolean.FALSE, credentialValues.get("long_press_notification_row_click"));
        assertEquals(2.75f, FocusRestoreSettings.fromPreferences(credential).longPressSeconds, 0f);
    }

    @Test
    public void longPressDurationNormalizesBoundsAndCompatiblePreferenceTypes() {
        assertEquals(0.2f, FocusRestoreSettings.normalizeLongPressSeconds(-1f), 0f);
        assertEquals(0.2f, FocusRestoreSettings.normalizeLongPressSeconds(0.2f), 0f);
        assertEquals(10f, FocusRestoreSettings.normalizeLongPressSeconds(10f), 0f);
        assertEquals(10f, FocusRestoreSettings.normalizeLongPressSeconds(20f), 0f);
        for (float invalid : new float[]{Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
            assertEquals(0.5f, FocusRestoreSettings.normalizeLongPressSeconds(invalid), 0f);
        }
        for (String invalid : new String[]{null, "", "bad", "NaN", "Infinity"}) {
            assertEquals(0.5f, FocusRestoreSettings.parseLongPressSeconds(invalid), 0f);
        }
        assertEquals(0.2f, FocusRestoreSettings.parseLongPressSeconds("0.1"), 0f);
        assertEquals(10f, FocusRestoreSettings.parseLongPressSeconds("11"), 0f);
        assertEquals(1.25f, FocusRestoreSettings.parseLongPressSeconds(" 1.25 "), 0f);
        for (Object duration : new Object[]{2, 2f, "2"}) {
            Map<String, Object> values = legacyPreferences();
            values.put("long_press_seconds", duration);
            Map<String, Object> before = new HashMap<>(values);
            assertEquals(2f, FocusRestoreSettings.fromPreferences(memoryPreferences(values))
                    .longPressSeconds, 0f);
            assertEquals(before, values);
        }
        for (float seconds : new float[]{0.1f, 0.2f, 10f, 11f, Float.NaN, Float.POSITIVE_INFINITY}) {
            Object[] row = legacyProviderRow(FocusRestoreSettings.defaults(), "legacy");
            row[34] = seconds;
            assertEquals(FocusRestoreSettings.normalizeLongPressSeconds(seconds),
                    HookSettings.fromCursor(positionedCursor(row)).longPressSeconds, 0f);
        }
    }

    @Test
    public void iconFallbackAndBannerDefaultsMatchStatusBarPolicy() {
        FocusRestoreSettings settings = FocusRestoreSettings.defaults();
        assertTrue(settings.tintIslandIcon);
        assertFalse(settings.useSmallIconFallback);
        assertFalse(settings.notificationRowClickFallback);
        assertTrue(settings.independentFocusBanner);
        assertTrue(HookSettings.defaults().independentFocusBanner);
    }

    @Test
    public void bannerAndLegacyClickSettingsRemainIndependent() {
        for (int mask = 0; mask < 8; mask++) {
            boolean allowClick = (mask & 1) != 0;
            boolean rowFallback = (mask & 2) != 0;
            boolean banner = (mask & 4) != 0;
            FocusRestoreSettings settings = FocusRestoreSettings.edit()
                    .hookMode(FocusRestoreSettings.HOOK_MODE_OS4)
                    .marqueeBounce(true)
                    .islandCompat(false)
                    .disableIslandProperty(true)
                    .disableIslandFeatureCache(true)
                    .allowFocusClick(allowClick)
                    .hideNotificationIcons(true)
                    .showFocusDivider(true)
                    .tintIslandIcon(true)
                    .useSmallIconFallback(false)
                    .notificationRowClickFallback(rowFallback)
                    .independentFocusBanner(banner)
                    .islandGeneralSeparator("·")
                    .islandSideSeparator("·")
                    .build();
            assertEquals(allowClick, settings.allowFocusClick);
            assertEquals(rowFallback, settings.notificationRowClickFallback);
            assertEquals(banner, settings.independentFocusBanner);
            HookSettings hook = HookSettings.fromCursor(positionedCursor(
                    legacyProviderRow(settings, "·")));
            assertEquals(allowClick, hook.allowFocusClick);
            assertEquals(rowFallback, hook.notificationRowClickFallback);
            assertEquals(banner, hook.independentFocusBanner);
        }
    }

    @Test
    public void missingOrDisabledBannerDoesNotResetExistingPreferences() {
        for (Boolean banner : new Boolean[]{null, false}) {
            Map<String, Object> values = legacyPreferences();
            if (banner != null) values.put("independent_focus_banner", banner);
            Map<String, Object> before = new HashMap<>(values);
            FocusRestoreSettings settings = FocusRestoreSettings.fromPreferences(
                    memoryPreferences(values));
            assertEquals(banner == null || banner, settings.independentFocusBanner);
            assertEquals(FocusRestoreSettings.HOOK_MODE_OS4, settings.hookMode);
            assertFalse(settings.limitWidth);
            assertEquals(244, settings.widthDp);
            assertEquals(1700, settings.marqueeDelayMs);
            assertTrue(settings.compatRetry);
            assertFalse(settings.marqueeBounce);
            assertTrue(settings.islandCompat);
            assertTrue(settings.allowFocusClick);
            assertTrue(settings.notificationRowClickFallback);
            assertEquals("general", settings.islandGeneralSeparator);
            assertEquals("side", settings.islandSideSeparator);
            assertEquals(Collections.singleton("com.example.focus"), settings.islandForcePackages);
            assertEquals("Reading preferences must not migrate or rewrite values", before, values);
        }
    }

    @Test
    public void bannerSaveRoundTripsThroughBothStoresAndProviderRow() {
        Map<String, Object> credentialValues = legacyPreferences();
        Map<String, Object> deviceValues = legacyPreferences();
        SharedPreferences credential = memoryPreferences(credentialValues);
        SharedPreferences device = memoryPreferences(deviceValues);
        long generation = 40L;
        // Save on then off into the same stores: disabling must overwrite an existing true value.
        for (boolean enabled : new boolean[]{true, false}) {
            Map<String, Object> input = legacyPreferences();
            input.put("independent_focus_banner", enabled);
            FocusRestoreSettings settings = FocusRestoreSettings.fromPreferences(
                    memoryPreferences(input));
            generation++;
            assertTrue(settings.save(credential, generation));
            assertTrue(settings.save(device, generation));
            assertEquals(enabled, credentialValues.get("independent_focus_banner"));
            assertEquals(enabled, deviceValues.get("independent_focus_banner"));
            assertEquals(Boolean.FALSE, credentialValues.get("expand_island_on_click"));
            assertEquals(Boolean.FALSE, deviceValues.get("expand_island_on_click"));
            for (SharedPreferences store : new SharedPreferences[]{credential, device}) {
                assertTrue(FocusRestoreSettings.hasHookSettings(store));
                assertEquals(generation, FocusRestoreSettings.generation(store));
                FocusRestoreSettings restored = FocusRestoreSettings.fromPreferences(store);
                assertEquals(enabled, restored.independentFocusBanner);
                Object[] providerRow = legacyProviderRow(restored,
                        store.getString("island_separator", null));
                assertEquals(0, providerRow[18]);
                assertEquals(enabled ? 1 : 0, providerRow[21]);
                HookSettings hook = HookSettings.fromCursor(positionedCursor(providerRow));
                assertEquals(enabled, hook.independentFocusBanner);
                assertTrue(hook.allowFocusClick);
                assertTrue(hook.notificationRowClickFallback);
                assertEquals(244, hook.widthDp);
                assertEquals("general", hook.generalSeparator);
                assertEquals("side", hook.sideSeparator);
                assertEquals(Collections.singleton("com.example.focus"), hook.islandForcePackages);
            }
        }
    }

    @Test
    public void legacyShortCursorsUseCurrentBannerDefault() {
        Object[] legacyRow = legacyWireRow();
        for (int count : new int[]{3, 7, 19, 20, 21}) {
            HookSettings settings = HookSettings.fromCursor(positionedCursor(
                    Arrays.copyOf(legacyRow, count)));
            assertTrue("Legacy column count " + count, settings.independentFocusBanner);
            assertEquals(244, settings.widthDp);
            assertEquals(1700, settings.marqueeDelayMs);
            assertEquals(count > 6, settings.allowFocusClick);
            assertEquals(count > 20, settings.notificationRowClickFallback);
        }
    }

    @Test
    public void bannerColumnReadsTrueFalseAndNullWithoutChangingLegacyClicks() {
        for (Object value : new Object[]{1, 0, null}) {
            Object[] row = Arrays.copyOf(legacyWireRow(), 22);
            row[18] = 1; // Retired values must not override the current banner column or default.
            row[21] = value;
            HookSettings settings = HookSettings.fromCursor(positionedCursor(row));
            assertEquals(value == null || Integer.valueOf(1).equals(value), settings.independentFocusBanner);
            assertTrue(settings.allowFocusClick);
            assertTrue(settings.notificationRowClickFallback);
            assertEquals("general", settings.generalSeparator);
        }
    }

    @Test
    public void providerKeepsLegacyValuesAndRetiredColumnWhenBannerChanges() {
        for (boolean enabled : new boolean[]{false, true}) {
            Map<String, Object> values = legacyPreferences();
            values.put("independent_focus_banner", enabled);
            FocusRestoreSettings settings = FocusRestoreSettings.fromPreferences(
                    memoryPreferences(values));
            Object[] row = legacyProviderRow(settings, "legacy");
            assertEquals(SettingsContractTest.LEGACY_COLUMNS.length, row.length);
            assertArrayEquals(legacyWireRow(), Arrays.copyOf(row, 21));
            assertEquals(enabled ? 1 : 0, row[21]);
        }
    }

    @Test
    public void ruleSampleModeNeedsCurrentLocalGenerationAndFullConversion() {
        Map<String, Object> values = legacyPreferences();
        SharedPreferences preferences = memoryPreferences(values);
        assertEquals(0, FocusRestoreSettings.fromPreferences(preferences).ruleSampleMode);
        for (int mode : new int[]{-1, 0, 1, 2, 3, Integer.MAX_VALUE}) {
            int expected = mode == 1 || mode == 2 ? mode : 0;
            FocusRestoreSettings saved = FocusRestoreSettings.edit().ruleSampleMode(mode).build();
            assertTrue(saved.save(preferences, 42));
            FocusRestoreSettings restored = FocusRestoreSettings.fromPreferences(preferences);
            assertEquals(expected, restored.ruleSampleMode);
            assertEquals(expected, HookSettings.fromSettings(restored).ruleSampleMode);
            assertEquals(expected, HookSettings.fromCursor(SettingsContractTest.namedCursor(
                    SettingsContract.COLUMNS, SettingsContract.toRow(restored, ""))).ruleSampleMode);
            assertEquals(0, HookSettings.fromCursor(positionedCursor(legacyProviderRow(restored, ""))).ruleSampleMode);
            FocusRestoreSettings.PreferenceReader reader = new FocusRestoreSettings.PreferenceReader(preferences);
            assertEquals(expected != 0, reader.permitsRuleSamples(mode, 42));
            assertFalse(reader.permitsRuleSamples(mode, 41));
        }
        assertTrue(FocusRestoreSettings.edit().ruleSampleMode(2).islandCompat(false).build().save(preferences, 43));
        assertFalse(new FocusRestoreSettings.PreferenceReader(preferences).permitsRuleSamples(2, 43));
        assertTrue(FocusRestoreSettings.edit().ruleSampleMode(2).islandTextMode(
                FocusRestoreSettings.ISLAND_TEXT_MODE_COMPACT).build().save(preferences, 44));
        assertFalse(new FocusRestoreSettings.PreferenceReader(preferences).permitsRuleSamples(2, 44));
    }

    @Test
    public void islandTextModeAndFocusDisplayLimitSurviveSaveReloadAndProvider() {
        FocusRestoreSettings saved = FocusRestoreSettings.edit()
                .hookMode(FocusRestoreSettings.HOOK_MODE_OS4)
                .marqueeBounce(true)
                .islandCompat(true)
                .islandTextMode(FocusRestoreSettings.ISLAND_TEXT_MODE_COMPACT)
                .focusMaxDisplaySeconds(7.25f)
                .showExpiredFocusIcon(false)
                .islandGeneralSeparator("·")
                .islandSideSeparator("·")
                .build();
        Map<String, Object> values = legacyPreferences();
        assertEquals(7.25f, saved.focusMaxDisplaySeconds, 0.0001f);

        assertTrue(saved.save(memoryPreferences(values), 12L));

        // Same values must come back from the app store after a restart.
        FocusRestoreSettings reloaded = FocusRestoreSettings.fromPreferences(
                memoryPreferences(values));
        assertEquals(FocusRestoreSettings.ISLAND_TEXT_MODE_COMPACT, reloaded.islandTextMode);
        assertEquals(7.25f, reloaded.focusMaxDisplaySeconds, 0.0001f);
        assertFalse(reloaded.showExpiredFocusIcon);

        // ...and reach SystemUI through the provider wire format.
        Object[] row = legacyProviderRow(reloaded, "·");
        assertEquals(SettingsContractTest.LEGACY_COLUMNS.length, row.length);
        HookSettings hook = HookSettings.fromCursor(positionedCursor(row));
        assertEquals(FocusRestoreSettings.ISLAND_TEXT_MODE_COMPACT, hook.islandTextMode);
        assertEquals(7.25f, hook.focusMaxDisplaySeconds, 0.0001f);
        assertTrue(hook.showExpiredFocusIcon);
    }

    @Test
    public void focusDisplayLimitParsesTextAndNormalizesRange() {
        assertEquals(0f, FocusRestoreSettings.parseMaxDisplaySeconds("", 3f), 0.0001f);
        assertEquals(0f, FocusRestoreSettings.parseMaxDisplaySeconds("0", 3f), 0.0001f);
        // The supported range is 2 - 3600 seconds (up to 60 minutes), so sub-second input is raised
        // to the minimum rather than being kept.
        assertEquals(2f, FocusRestoreSettings.MIN_FOCUS_MAX_DISPLAY_SECONDS, 0.0001f);
        assertEquals(3600f, FocusRestoreSettings.MAX_FOCUS_MAX_DISPLAY_SECONDS, 0.0001f);
        assertEquals(2f, FocusRestoreSettings.parseMaxDisplaySeconds("0.50", 3f), 0.0001f);
        assertEquals(12.34f, FocusRestoreSettings.parseMaxDisplaySeconds("12.34", 3f), 0.0001f);
        // Out-of-range and unparsable text must never silently disable or blow past the limit.
        assertEquals(FocusRestoreSettings.MIN_FOCUS_MAX_DISPLAY_SECONDS,
                FocusRestoreSettings.parseMaxDisplaySeconds("0.001", 3f), 0.0001f);
        assertEquals(FocusRestoreSettings.MAX_FOCUS_MAX_DISPLAY_SECONDS,
                FocusRestoreSettings.parseMaxDisplaySeconds("999999", 3f), 0.0001f);
        assertEquals(3f, FocusRestoreSettings.parseMaxDisplaySeconds("abc", 3f), 0.0001f);
        // A value written by the previous build as an int must still load as seconds.
        Map<String, Object> legacy = legacyPreferences();
        legacy.put("focus_max_display_seconds", 30);
        assertEquals(30f, FocusRestoreSettings.fromPreferences(memoryPreferences(legacy))
                .focusMaxDisplaySeconds, 0.0001f);
        assertEquals("7.25", FocusRestoreSettings.formatMaxDisplaySeconds(7.25f));
        assertEquals("0", FocusRestoreSettings.formatMaxDisplaySeconds(0f));
    }

    @Test
    public void staleActivitySnapshotNeverOverridesNewerStoredSettings() {
        // The island-conversion switch regression: a snapshot captured before the last save must
        // never be replayed over the store, otherwise the switch turns itself back off.
        assertTrue(FocusRestoreSettings.snapshotIsStale(7L, 8L));
        assertFalse(FocusRestoreSettings.snapshotIsStale(8L, 8L));
        assertFalse(FocusRestoreSettings.snapshotIsStale(9L, 8L));
        assertFalse(FocusRestoreSettings.snapshotIsStale(-1L, 8L));
        // A save interrupted by process death still has to be replayed.
        assertTrue(FocusRestoreSettings.snapshotNeedsReplay(9L, 8L));
        assertFalse(FocusRestoreSettings.snapshotNeedsReplay(8L, 8L));
        assertFalse(FocusRestoreSettings.snapshotNeedsReplay(7L, 8L));
        assertFalse(FocusRestoreSettings.snapshotNeedsReplay(-1L, 8L));
    }

    @Test
    public void editorSetsEveryFieldAndSurvivesTheStore() {
        FocusRestoreSettings all = FocusRestoreSettings.edit()
                .hookMode(FocusRestoreSettings.HOOK_MODE_OS4)
                .limitWidth(false)
                .widthDp(244)
                .marqueeDelayMs(1700)
                .compatRetry(true)
                .marqueeBounce(false)
                .marqueeUpdateOptimization(false)
                .islandCompat(true)
                .islandRichText(false)
                .disableIslandProperty(false)
                .disableIslandFeatureCache(false)
                .allowFocusClick(true)
                .hideNotificationIcons(false)
                .showFocusDivider(false)
                .tintIslandIcon(false)
                .useSmallIconFallback(true)
                .notificationRowClickFallback(true)
                .independentFocusBanner(true)
                .islandTextMode(FocusRestoreSettings.ISLAND_TEXT_MODE_COMPACT)
                .focusMaxDisplaySeconds(12.5f)
                .islandGeneralSeparator("general")
                .islandSideSeparator("side")
                .islandForcePackages(Collections.singleton("com.example.focus"))
                .focusTimeoutExemptPackages(Collections.singleton("com.example.travel"))
                .build();

        assertEquals(FocusRestoreSettings.HOOK_MODE_OS4, all.hookMode);
        assertFalse(all.limitWidth);
        assertEquals(244, all.widthDp);
        assertEquals(1700, all.marqueeDelayMs);
        assertTrue(all.compatRetry);
        assertFalse(all.marqueeBounce);
        assertFalse(all.marqueeUpdateOptimization);
        assertTrue(all.islandCompat);
        assertFalse(all.islandRichText);
        assertFalse(all.disableIslandProperty);
        assertFalse(all.disableIslandFeatureCache);
        assertTrue(all.allowFocusClick);
        assertFalse(all.hideNotificationIcons);
        assertFalse(all.showFocusDivider);
        assertFalse(all.tintIslandIcon);
        assertTrue(all.useSmallIconFallback);
        assertTrue(all.notificationRowClickFallback);
        assertTrue(all.independentFocusBanner);
        assertEquals(FocusRestoreSettings.ISLAND_TEXT_MODE_COMPACT, all.islandTextMode);
        assertEquals(12.5f, all.focusMaxDisplaySeconds, 0.0001f);
        assertEquals("general", all.islandGeneralSeparator);
        assertEquals("side", all.islandSideSeparator);
        assertEquals(Collections.singleton("com.example.focus"), all.islandForcePackages);
        assertEquals(Collections.singleton("com.example.travel"), all.focusTimeoutExemptPackages);

        // SystemUI must see the very same values, including the fields added in 0.13.48.
        HookSettings hook = HookSettings.fromCursor(positionedCursor(
                legacyProviderRow(all, "general")));
        assertTrue(hook.islandCompat);
        assertEquals(FocusRestoreSettings.ISLAND_TEXT_MODE_COMPACT, hook.islandTextMode);
        assertEquals(12.5f, hook.focusMaxDisplaySeconds, 0.0001f);
        assertEquals(FocusRestoreSettings.HOOK_MODE_OS4, hook.hookMode);
        assertEquals("side", hook.sideSeparator);
        // The timeout exemption list has to survive the wire format as its own column, independent of
        // the focus whitelist.
        assertEquals(Collections.singleton("com.example.travel"), hook.focusTimeoutExemptPackages);
        assertEquals(Collections.singleton("com.example.focus"), hook.islandForcePackages);

        // defaults() and HookSettings.defaults() must not drift apart either.
        HookSettings hookDefaults = HookSettings.defaults();
        FocusRestoreSettings defaults = FocusRestoreSettings.defaults();
        assertEquals(defaults.islandCompat, hookDefaults.islandCompat);
        assertEquals(defaults.islandRichText, hookDefaults.islandRichText);
        assertEquals(defaults.islandTextMode, hookDefaults.islandTextMode);
        assertEquals(defaults.focusMaxDisplaySeconds, hookDefaults.focusMaxDisplaySeconds, 0.0001f);
        assertEquals(defaults.tintIslandIcon, hookDefaults.tintIslandIcon);
        assertEquals(defaults.focusTimeoutExemptPackages, hookDefaults.focusTimeoutExemptPackages);
    }

    /** Fixed pre-banner wire fixture, independent of current schema constants. */
    private static Object[] legacyWireRow() {
        return new Object[]{0, 244, 1700, 1, 1, "legacy", 1, "general", "side",
                "com.example.focus", 0, 0, 0, 4, 0, 0, 1, 0, 0, 1, 1};
    }

    private static Map<String, Object> legacyPreferences() {
        Map<String, Object> values = new HashMap<>();
        values.put("hook_mode", 4);
        values.put("limit_text_width", false);
        values.put("text_width_dp", 244);
        values.put("marquee_delay_ms", 1700);
        values.put("compat_retry", true);
        values.put("marquee_bounce", false);
        values.put("island_compat", true);
        values.put("disable_island_property", false);
        values.put("disable_island_feature_cache", false);
        values.put("allow_focus_click", true);
        values.put("hide_notification_icons", false);
        values.put("show_focus_divider", false);
        values.put("show_island_icon", true);
        values.put("tint_island_icon", false);
        values.put("expand_island_on_click", true);
        values.put("use_small_icon_fallback", true);
        values.put("notification_row_click_fallback", true);
        values.put("island_separator", "legacy");
        values.put("island_general_separator", "general");
        values.put("island_side_separator", "side");
        values.put("island_force_packages", Collections.singleton("com.example.focus"));
        return values;
    }

    private static Object[] legacyProviderRow(FocusRestoreSettings settings, String separator) {
        return SettingsContract.toRow(settings, separator, SettingsContractTest.LEGACY_COLUMNS);
    }

    /** Historical fixtures keep their original column names even when the current schema moves. */
    private static Cursor positionedCursor(Object[] row) {
        return SettingsContractTest.namedCursor(
                Arrays.copyOf(SettingsContractTest.LEGACY_COLUMNS, row.length), row);
    }

    private static SharedPreferences memoryPreferences(Map<String, Object> values) {
        return (SharedPreferences) Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getBoolean":
                        case "getInt":
                        case "getLong":
                        case "getFloat":
                        case "getString":
                        case "getStringSet":
                            return values.containsKey(args[0]) ? values.get(args[0]) : args[1];
                        case "contains":
                            return values.containsKey(args[0]);
                        case "getAll":
                            return new HashMap<>(values);
                        case "edit":
                            Map<String, Object> pending = new HashMap<>();
                            java.util.Set<String> removed = new java.util.HashSet<>();
                            return Proxy.newProxyInstance(SharedPreferences.Editor.class.getClassLoader(),
                                    new Class<?>[]{SharedPreferences.Editor.class}, (editor, operation, fields) -> {
                                        switch (operation.getName()) {
                                            case "putBoolean":
                                            case "putInt":
                                            case "putLong":
                                            case "putFloat":
                                            case "putString":
                                            case "putStringSet":
                                                removed.remove(fields[0]);
                                                pending.put((String) fields[0], fields[1]);
                                                return editor;
                                            case "remove":
                                                pending.remove(fields[0]);
                                                removed.add((String) fields[0]);
                                                return editor;
                                            case "commit":
                                                for (String key : removed) values.remove(key);
                                                values.putAll(pending);
                                                return true;
                                            default: throw new AssertionError(
                                                    "Unexpected Editor call: " + operation.getName());
                                        }
                                    });
                        default: throw new AssertionError(
                                "Unexpected SharedPreferences call: " + method.getName());
                    }
                });
    }
}
