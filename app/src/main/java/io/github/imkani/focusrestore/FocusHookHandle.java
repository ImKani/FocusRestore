/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import io.github.libxposed.api.XposedInterface;

/** Owns the API 102 handle so feature lifecycles can release hooks idempotently. */
final class FocusHookHandle {
    private final XposedInterface.HookHandle handle;

    FocusHookHandle(XposedInterface.HookHandle handle) {
        this.handle = handle;
    }

    void unhook() {
        handle.unhook();
    }
}
