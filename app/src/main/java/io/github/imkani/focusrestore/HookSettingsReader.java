/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;

/** Reads one complete settings snapshot from the module provider. */
final class HookSettingsReader {
    private static final String TAG = FocusHookDiagnostics.TAG;
    /** 读取失败只需定位一次原因，避免每次设置刷新都重复同一条诊断。 */
    private static boolean failureLogged;

    private HookSettingsReader() {
    }

    static HookSettings read(Context context) {
        return read(context, null);
    }

    static HookSettings read(Context context, java.util.function.LongConsumer generation) {
        if (context == null) return null;
        Cursor cursor = null;
        try {
            ContentResolver resolver = context.getContentResolver();
            // 不指定列顺序：新版按功能分组，旧 Provider 仍可返回旧顺序，由字段名识别。
            cursor = resolver.query(SettingsProvider.URI, null, null, null, null);
            if (cursor == null || !cursor.moveToFirst()) return null;
            HookSettings settings = HookSettings.fromCursor(cursor);
            if (generation != null) {
                generation.accept(cursor.getExtras().getLong(SettingsContract.EXTRA_SAVED_GENERATION, 0L));
            }
            return settings;
        } catch (RuntimeException failure) {
            // 不静默吞掉：缺列或类型不符时保留可定位原因，只记录一次。
            if (!failureLogged) {
                failureLogged = true;
                android.util.Log.w(TAG, "provider settings read failed", failure);
            }
            return null;
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (RuntimeException ignored) {
                }
            }
        }
    }
}
