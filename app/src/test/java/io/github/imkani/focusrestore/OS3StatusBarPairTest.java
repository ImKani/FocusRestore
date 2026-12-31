/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore
 * https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import org.junit.Test;
import static org.junit.Assert.*;
import static io.github.imkani.focusrestore.OS3StatusBarPair.*;

public class OS3StatusBarPairTest {
    private final Object controller = new Object();
    private final Object sbn = new Object();

    @Test public void bothWindowCreationOrdersWork() {
        assertTrue(paired(0, 0, 0, 1, controller, controller));
        assertTrue(paired(0, 0, 1, 0, controller, controller));
    }

    @Test public void unrelatedWindowsAndUnknownTokensAreExcluded() {
        assertFalse(paired(0, 0, 0, 0, controller, controller));
        assertFalse(paired(0, 0, -1, 1, controller, controller));
        assertFalse(paired(0, 0, 1, 2, controller, controller));
        assertFalse(paired(0, 0, 1, 0, controller, new Object()));
        assertFalse(paired(0, 0, 1, 0, null, null));
        assertFalse(paired(1, 1, 1, 0, controller, controller));
        assertFalse(paired(0, 1, 1, 0, controller, controller));
    }

    @Test public void selectedCopyAndLiveEntryMustAgree() {
        assertTrue(current("a", "a", "a", 1, 1, sbn, sbn));
        assertFalse(current(null, null, null, 1, 1, sbn, sbn));
        assertFalse(current("a", "b", "a", 1, 1, sbn, sbn));
        assertFalse(current("a", "a", null, 1, 1, sbn, sbn));
        assertFalse(current("a", "a", "b", 1, 1, sbn, sbn));
        assertFalse(current("a", "a", "a", 1, 2, sbn, sbn));
        assertFalse(current("a", "a", "a", 0, 0, sbn, sbn));
        assertFalse(current("a", "a", "a", 1, 1, sbn, new Object()));
        assertFalse(current("a", "a", "a", 1, 1, null, null));
    }

    @Test public void layoutDoesNotRebindButSameKeyUpdateDoes() {
        OS3StatusBarPair pair = new OS3StatusBarPair();
        Object source = new Object(), other = new Object();
        assertEquals(Action.BIND, pair.decide(true, source, null));
        pair.remember(source, other);
        assertEquals(Action.KEEP, pair.decide(true, source, other));
        assertEquals(Action.BIND, pair.decide(true, new Object(), other));
        assertEquals(Action.BIND, pair.decide(true, source, new Object()));
    }

    @Test public void removalOnlyClearsTheCopyWeStillOwnOnce() {
        OS3StatusBarPair pair = new OS3StatusBarPair();
        Object source = new Object(), other = new Object();
        pair.remember(source, other);
        assertEquals(Action.IGNORE, pair.decide(false, source, new Object()));
        assertEquals(Action.CLEAR, pair.decide(false, null, other));
        pair.remember(null, null);
        assertEquals(Action.IGNORE, pair.decide(false, null, other));
        assertEquals(Action.IGNORE, pair.decide(false, null, null));
    }
}
