/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.util.Log;

/** Keeps the optional desktop launcher aliases in sync with the saved app settings. */
final class DesktopIconController {
    private static final String TAG = FocusHookDiagnostics.TAG;
    private static final String MODERN_ALIAS = "DesktopLauncherModern";
    private static final String LEGACY_ALIAS = "DesktopLauncherLegacy";

    private DesktopIconController() { }

    /**
     * Uses Android SDK 35 PackageManager.setComponentEnabledSetting (Google, Android API 31+)
     * to select one manifest-declared desktop alias. No third-party implementation is used.
     */
    static boolean sync(Context context, boolean showIcon, boolean useLegacyLogo) {
        PackageManager manager = context.getPackageManager();
        String packageName = context.getPackageName();
        ComponentName modern = new ComponentName(packageName, packageName + "." + MODERN_ALIAS);
        ComponentName legacy = new ComponentName(packageName, packageName + "." + LEGACY_ALIAS);
        int previousModern = manager.getComponentEnabledSetting(modern);
        int previousLegacy = manager.getComponentEnabledSetting(legacy);
        try {
            int modernState = showIcon && !useLegacyLogo
                    ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    : PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
            int legacyState = showIcon && useLegacyLogo
                    ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    : PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
            manager.setComponentEnabledSetting(modern, modernState,
                    PackageManager.DONT_KILL_APP);
            manager.setComponentEnabledSetting(legacy, legacyState,
                    PackageManager.DONT_KILL_APP);
            return true;
        } catch (RuntimeException failure) {
            restore(manager, legacy, previousLegacy);
            restore(manager, modern, previousModern);
            Log.e(TAG, "desktop icon component update failed", failure);
            return false;
        }
    }

    private static void restore(PackageManager manager, ComponentName component, int state) {
        try {
            manager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP);
        } catch (RuntimeException restoreFailure) {
            Log.e(TAG, "desktop icon component rollback failed component=" + component,
                    restoreFailure);
        }
    }
}
