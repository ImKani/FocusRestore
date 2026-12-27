/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.res.Configuration;
import org.junit.Test;

/** Pure JVM coverage for the material opt-in; no Android reflection or pixel rendering. */
public class NativeFocusAppearanceTest {
    @Test public void hunBlendRequiresInstalledOs4GlassAndBothMaterialGates() {
        try {
            for (int mode : new int[]{0, FocusRestoreSettings.HOOK_MODE_OS3, FocusRestoreSettings.HOOK_MODE_OS4}) {
                NativeFocusAppearance.setInstalledHookMode(mode);
                for (boolean advanced : new boolean[]{false, true}) {
                    NativeFocusAppearance.setAdvancedMaterialEnabled(advanced);
                    for (boolean normal : new boolean[]{false, true}) {
                        NativeFocusAppearance.setUseNormalNotificationBackground(normal);
                        for (boolean glass : new boolean[]{false, true}) {
                            org.junit.Assert.assertEquals(mode == FocusRestoreSettings.HOOK_MODE_OS4
                                            && advanced && normal && glass,
                                    NativeFocusAppearance.useOs4GlassHunBlend(glass));
                        }
                    }
                }
            }
        } finally {
            NativeFocusAppearance.setInstalledHookMode(0);
            NativeFocusAppearance.setAdvancedMaterialEnabled(false);
            NativeFocusAppearance.setUseNormalNotificationBackground(false);
        }
    }

    @Test public void onlyCustomBackgroundKeepsTheGlassDarkOverride() {
        try {
            for (int mode : new int[]{0, FocusRestoreSettings.HOOK_MODE_OS3, FocusRestoreSettings.HOOK_MODE_OS4}) {
                NativeFocusAppearance.setInstalledHookMode(mode);
                for (boolean advanced : new boolean[]{false, true}) {
                    NativeFocusAppearance.setAdvancedMaterialEnabled(advanced);
                    for (boolean normal : new boolean[]{false, true}) {
                        NativeFocusAppearance.setUseNormalNotificationBackground(normal);
                        for (boolean systemDark : new boolean[]{false, true}) {
                            for (boolean glass : new boolean[]{false, true}) {
                                for (boolean failed : new boolean[]{false, true}) {
                                    for (boolean custom : new boolean[]{false, true}) {
                                        boolean expected = systemDark || (custom && mode == FocusRestoreSettings.HOOK_MODE_OS4
                                                && advanced && normal && glass && !failed);
                                        assertEquals(expected, NativeFocusAppearance.useDarkTemplate(
                                                systemDark, custom, failed, () -> glass));
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            NativeFocusAppearance.setInstalledHookMode(0);
            NativeFocusAppearance.setAdvancedMaterialEnabled(false);
            NativeFocusAppearance.setUseNormalNotificationBackground(false);
        }
    }

    @Test public void coldStartAndThemeSwitchDoNotWaitForGlassSamples() {
        try {
            NativeFocusAppearance.setInstalledHookMode(FocusRestoreSettings.HOOK_MODE_OS4);
            NativeFocusAppearance.setAdvancedMaterialEnabled(true);
            NativeFocusAppearance.setUseNormalNotificationBackground(true);
            boolean eligible = BannerHunEligibility.allows(true, false, false, false);
            java.util.function.BooleanSupplier unexpectedRead = () -> {
                throw new AssertionError("ordinary template must not depend on glass state");
            };
            // 依次覆盖日间首条、夜间切换、切回日间与重启后首条。
            for (int mode : new int[]{16, 32, 16, 16}) {
                boolean night = NativeFocusAppearance.systemDark(mode, false);
                assertEquals(mode == Configuration.UI_MODE_NIGHT_YES, night);
                boolean cold = BannerMaterialRecipe.freezeEligibility(eligible, false, false);
                assertFalse(cold);
                assertEquals(night, NativeFocusAppearance.useDarkTemplate(night, false, false, unexpectedRead));
                assertEquals(BannerMaterialRecipe.LEGACY,
                        BannerMaterialRecipe.choose(cold, false, true, true));
                boolean sampled = BannerMaterialRecipe.freezeEligibility(eligible, false, true);
                assertTrue(sampled);
                assertEquals(BannerMaterialRecipe.OS4_CAPTURED_HUN,
                        BannerMaterialRecipe.choose(sampled, false, true, true));
                assertEquals(night, NativeFocusAppearance.useDarkTemplate(night, false, true, unexpectedRead));
            }
        } finally {
            NativeFocusAppearance.setInstalledHookMode(0);
            NativeFocusAppearance.setAdvancedMaterialEnabled(false);
            NativeFocusAppearance.setUseNormalNotificationBackground(false);
        }
    }

    @Test public void unknownNightModeUsesDarkLastUnlessBackgroundIsCustom() {
        for (boolean custom : new boolean[]{false, true}) {
            int type = Configuration.UI_MODE_TYPE_NORMAL;
            assertFalse(NativeFocusAppearance.systemDark(type | Configuration.UI_MODE_NIGHT_NO, custom));
            assertTrue(NativeFocusAppearance.systemDark(type | Configuration.UI_MODE_NIGHT_YES, custom));
            assertEquals(!custom, NativeFocusAppearance.systemDark(type | Configuration.UI_MODE_NIGHT_UNDEFINED, custom));
            assertEquals(!custom, NativeFocusAppearance.systemDark(type | Configuration.UI_MODE_NIGHT_MASK, custom));
        }
        boolean unknown = NativeFocusAppearance.systemDark(Configuration.UI_MODE_NIGHT_UNDEFINED, false);
        assertTrue(RemoteViewsFocusBannerSource.chooseDarkVariant(unknown, true, true));
        assertFalse(RemoteViewsFocusBannerSource.chooseDarkVariant(unknown, true, false));
    }

    @Test public void focusHunThemedFallbackIsRestrictedToOptedInOs3() {
        try {
            NativeFocusAppearance.setAdvancedMaterialEnabled(true);
            NativeFocusAppearance.setUseNormalNotificationBackground(true);
            NativeFocusAppearance.setInstalledHookMode(FocusRestoreSettings.HOOK_MODE_OS3);
            org.junit.Assert.assertEquals("notification_focus_heads_up_bg", NativeFocusAppearance.backgroundName(true));
            org.junit.Assert.assertEquals("notification_item_bg", NativeFocusAppearance.backgroundName(false));
            NativeFocusAppearance.setInstalledHookMode(FocusRestoreSettings.HOOK_MODE_OS4);
            org.junit.Assert.assertEquals("notification_item_bg", NativeFocusAppearance.backgroundName(true));
            NativeFocusAppearance.setInstalledHookMode(FocusRestoreSettings.HOOK_MODE_OS3);
            NativeFocusAppearance.setAdvancedMaterialEnabled(false);
            org.junit.Assert.assertEquals("notification_item_bg", NativeFocusAppearance.backgroundName(true));
        } finally {
            NativeFocusAppearance.setInstalledHookMode(0);
            NativeFocusAppearance.setAdvancedMaterialEnabled(false);
            NativeFocusAppearance.setUseNormalNotificationBackground(false);
        }
    }

    @Test public void advancedMaterialRequiresBothExplicitOptInAndNormalBackground() {
        try {
            NativeFocusAppearance.setAdvancedMaterialEnabled(false);
            NativeFocusAppearance.setUseNormalNotificationBackground(true);
            assertFalse(NativeFocusAppearance.useNativeMaterial());
            NativeFocusAppearance.setAdvancedMaterialEnabled(true);
            assertTrue(NativeFocusAppearance.useNativeMaterial());
            NativeFocusAppearance.setUseNormalNotificationBackground(false);
            assertFalse(NativeFocusAppearance.useNativeMaterial());
            NativeFocusAppearance.setAdvancedMaterialEnabled(false);
            assertFalse(NativeFocusAppearance.useNativeMaterial());
        } finally {
            NativeFocusAppearance.setAdvancedMaterialEnabled(false);
            NativeFocusAppearance.setUseNormalNotificationBackground(false);
        }
    }
}
