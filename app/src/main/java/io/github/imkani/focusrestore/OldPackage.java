/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.util.Log;

import java.util.function.Supplier;

/** 同一 Android 用户下，旧包即使停用或尚未解锁，也不能让两套 Hook 同时安装。 */
enum OldPackage {
    ABSENT, INSTALLED, UNKNOWN;

    static final String NAME = "com.hyperos3.focusrestore";
    static final String CHECK = "check_old_package_absent";
    private static final String TAG = FocusHookDiagnostics.TAG;

    static OldPackage inspect(PackageManager manager) {
        try {
            manager.getApplicationInfo(NAME, PackageManager.MATCH_DISABLED_COMPONENTS
                    | PackageManager.MATCH_DIRECT_BOOT_AWARE | PackageManager.MATCH_DIRECT_BOOT_UNAWARE);
            return INSTALLED;
        } catch (PackageManager.NameNotFoundException absent) {
            return ABSENT;
        } catch (RuntimeException failure) {
            Log.w(TAG, "old package lookup failed, activation suspended", failure);
            return UNKNOWN;
        }
    }

    // 新包的 <queries> 不适用于宿主。宿主没有完整可见性时，交给新包复核。
    // Google Android SDK 31+ https://developer.android.com/training/package-visibility/declaring
    static OldPackage forSystemUi(Context context) {
        try {
            OldPackage local = inspect(context.getPackageManager());
            return confirm(local, context.checkSelfPermission(Manifest.permission.QUERY_ALL_PACKAGES)
                    == PackageManager.PERMISSION_GRANTED, () -> {
                Bundle result = context.getContentResolver().call(SettingsProvider.URI, CHECK, null, null);
                if (result == null || !result.containsKey(CHECK)) return UNKNOWN;
                return result.getBoolean(CHECK) ? ABSENT : INSTALLED;
            });
        } catch (RuntimeException failure) {
            Log.w(TAG, "old package recheck unavailable, activation suspended", failure);
            return UNKNOWN;
        }
    }

    static OldPackage confirm(OldPackage local, boolean canListPackages, Supplier<OldPackage> recheck) {
        return local == ABSENT && !canListPackages ? recheck.get() : local;
    }

    boolean blocksActivation() {
        return this != ABSENT;
    }
}
