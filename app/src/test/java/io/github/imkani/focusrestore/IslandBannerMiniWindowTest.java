/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.content.Context;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class IslandBannerMiniWindowTest {
    @Test
    public void os3UsesSingleArgumentScreenCheck() {
        assertTrue(IslandBannerMiniWindow.supportsScreenSize(Os3Phone.class, null, true));
        assertFalse(IslandBannerMiniWindow.supportsScreenSize(Os3TinyScreen.class, null, true));
    }

    @Test
    public void os4KeepsItsSecondScreenCheckArgument() {
        assertTrue(IslandBannerMiniWindow.supportsScreenSize(Os4Phone.class, null, false));
    }

    private static final class Os3Phone {
        static boolean isTinyScreen(Context context) { return false; }
    }

    private static final class Os3TinyScreen {
        static boolean isTinyScreen(Context context) { return true; }
    }

    private static final class Os4Phone {
        static boolean isTinyScreen(Context context, boolean checkScreenSize) {
            return !checkScreenSize;
        }
    }
}
