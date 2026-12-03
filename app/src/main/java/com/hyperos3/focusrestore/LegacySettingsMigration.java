/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package com.hyperos3.focusrestore;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.io.IOException;
import java.util.Arrays;

/** 读取旧 API 过渡版写入的应用私有快照，内容沿用现有设置 JSON。 */
final class LegacySettingsMigration {
    private static final String SNAPSHOT = "focusrestore-legacy-settings-v1.json";

    private LegacySettingsMigration() { }

    static FocusRestoreSettings read(Context context) throws IOException {
        try (InputStream input = file(context).openRead()) {
            return SettingsBackupCodec.read(input);
        } catch (FileNotFoundException missing) {
            // 文件尚未创建时沿用正常启动。已存在但读不到时保留现场并报告。
            if (file(context).getBaseFile().exists()) throw missing;
            return null;
        }
    }

    static boolean conflicts(FocusRestoreSettings incoming, SharedPreferences store) throws IOException {
        return FocusRestoreSettings.hasUserSettings(store)
                && !Arrays.equals(SettingsBackupCodec.encode(incoming),
                        SettingsBackupCodec.encode(FocusRestoreSettings.fromPreferences(store)));
    }

    static void discard(Context context) throws IOException {
        AtomicFile snapshot = file(context);
        snapshot.delete();
        if (snapshot.getBaseFile().exists()) throw new IOException("snapshot-could-not-be-removed");
    }

    private static AtomicFile file(Context context) {
        return new AtomicFile(new File(context.getNoBackupFilesDir(), SNAPSHOT));
    }
}
