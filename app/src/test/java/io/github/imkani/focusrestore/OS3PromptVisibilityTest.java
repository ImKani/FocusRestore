/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import android.view.View;
import io.github.imkani.focusrestore.OS3PromptBinding.HiddenContainers;
import org.junit.Test;

import static org.junit.Assert.*;

public class OS3PromptVisibilityTest {
    @Test public void repeatedSetDataAndRuleRefreshKeepOriginalRestorationTargets() {
        HiddenContainers<Object> hidden = new HiddenContainers<>("A", false);
        Object container = new Object(), text = new Object();
        hidden.remember(container, View.VISIBLE);
        hidden.rememberText(text, View.GONE);
        for (int i = 0; i < 3; i++) {
            hidden.remember(container, View.GONE);
            hidden.rememberText(text, View.VISIBLE);
        }
        assertEquals(Integer.valueOf(View.VISIBLE), hidden.restoreContainer(container, View.GONE));
        assertEquals(Integer.valueOf(View.GONE), hidden.restoreText(text, View.VISIBLE));
    }

    @Test public void externalChangesWinAndReplacementViewsDoNotInheritVisibility() {
        HiddenContainers<Object> hidden = new HiddenContainers<>("A", false);
        Object container = new Object(), text = new Object(), second = new Object();
        hidden.remember(container, View.VISIBLE);
        hidden.rememberText(text, View.GONE);
        assertNull(hidden.restoreContainer(container, View.INVISIBLE));
        assertNull(hidden.restoreText(text, View.INVISIBLE));
        assertNull(hidden.restoreText(second, View.VISIBLE));
        assertNull(hidden.restoreContainer(second, View.GONE));
        hidden.remember(container, View.INVISIBLE);
        hidden.remember(second, View.GONE);
        assertEquals(Integer.valueOf(View.INVISIBLE), hidden.restoreContainer(container, View.GONE));
        assertEquals(Integer.valueOf(View.GONE), hidden.restoreContainer(second, View.GONE));
    }
}
