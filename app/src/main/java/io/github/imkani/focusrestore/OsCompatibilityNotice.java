/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

enum OsCompatibilityNotice {
    OS3_WITH_OS4(FocusRestoreSettings.HOOK_MODE_OS3, FocusRestoreSettings.HOOK_MODE_OS4),
    OS4_WITH_OS3(FocusRestoreSettings.HOOK_MODE_OS4, FocusRestoreSettings.HOOK_MODE_OS3);

    final int systemVersion;
    final int configuredMode;

    OsCompatibilityNotice(int systemVersion, int configuredMode) {
        this.systemVersion = systemVersion;
        this.configuredMode = configuredMode;
    }

    static OsCompatibilityNotice forSystemVersion(int systemVersion) {
        if (systemVersion == OS3_WITH_OS4.systemVersion) return OS3_WITH_OS4;
        if (systemVersion == OS4_WITH_OS3.systemVersion) return OS4_WITH_OS3;
        return null;
    }

    boolean shouldShow(int savedMode, boolean dismissed) {
        return savedMode == configuredMode && !dismissed;
    }

    boolean isDismissed(File directory) throws IOException {
        Path marker = marker(directory);
        try {
            if (Files.readAttributes(marker, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
                    .isRegularFile()) return true;
            throw new IOException("Compatibility notice marker is not a regular file: " + marker.getFileName());
        } catch (NoSuchFileException missing) {
            return false;
        }
    }

    void dismiss(File directory) throws IOException {
        // 文件存在即代表忽略。每个组合原子创建自己的标记，避免多次保存互相覆盖。
        try {
            Files.createFile(marker(directory));
        } catch (FileAlreadyExistsException existing) {
            if (!isDismissed(directory)) throw existing;
        }
    }

    private Path marker(File directory) {
        return directory.toPath().resolve("dismissed_os_compat_notices_v1_os" + systemVersion
                + "_mode" + configuredMode);
    }
}
