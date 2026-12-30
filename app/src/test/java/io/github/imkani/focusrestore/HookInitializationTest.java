/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

public class HookInitializationTest {
    @Test
    public void diagnosticsUseTheModuleLogTag() {
        assertEquals("FocusRestore", FocusHookDiagnostics.TAG);
    }

    @Test
    public void entryPointConstructionDoesNotRequireAndroidLooper() {
        assertNotNull(new FocusRestoreHook());
    }
}