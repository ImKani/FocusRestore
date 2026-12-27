/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.app.Dialog;

/** 协调设置页共用的单个编辑弹窗，关闭时释放其视图状态。 */
final class SettingsModal {
    private Dialog active;

    boolean isShowing() { return active != null; }

    boolean hasWindow() { return active != null && active.getWindow() != null; }

    void showing(Dialog dialog, Runnable cleanup) {
        active = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (active != dialog) return;
            active = null;
            if (cleanup != null) cleanup.run();
        });
    }

    void dismiss() {
        if (active != null) active.dismiss();
    }
}
