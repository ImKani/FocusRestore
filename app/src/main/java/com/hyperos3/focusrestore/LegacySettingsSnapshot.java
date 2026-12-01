/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package com.hyperos3.focusrestore;

import android.content.SharedPreferences;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** 在旧版仍能读取原设置时生成 API 102 可消费的应用私有快照。 */
final class LegacySettingsSnapshot {
    private static final String FILE_NAME = "focusrestore-legacy-settings-v1.json";

    private LegacySettingsSnapshot() { }

    static void write(android.content.Context context, SharedPreferences settings, Logger logger) {
        if (context == null || settings == null || logger == null) return;
        if (!FocusRestoreSettings.hasHookSettings(settings)) {
            logger.log("settings migration snapshot skipped reason=settings-not-ready");
            return;
        }
        AtomicFile file = new AtomicFile(new File(context.getNoBackupFilesDir(), FILE_NAME));
        try {
            for (int attempt = 0; attempt < 2; attempt++) {
                long generation = FocusRestoreSettings.generation(settings);
                byte[] encoded = SettingsBackupCodec.encode(FocusRestoreSettings.fromPreferences(settings));
                if (generation != FocusRestoreSettings.generation(settings)) continue;
                FileOutputStream output = null;
                try {
                    output = file.startWrite();
                    output.write(encoded);
                    output.getFD().sync();
                    file.finishWrite(output);
                    output = null;
                    if (!java.util.Arrays.equals(encoded, file.readFully())) {
                        throw new IOException("settings migration snapshot verification failed");
                    }
                    logger.log("settings migration snapshot saved generation=" + generation);
                    return;
                } finally {
                    if (output != null) file.failWrite(output);
                }
            }
            throw new IOException("settings changed during migration snapshot");
        } catch (IOException | RuntimeException failure) {
            logger.log("settings migration snapshot failed reason=" + failure.getClass().getName());
        }
    }

    interface Logger {
        void log(String message);
    }
}
