/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class SmallIconCaptureTest {
    private final SmallIconCapture.Subscription capture = new SmallIconCapture.Subscription();
    private final List<String> writes = new ArrayList<>();

    @Test
    public void startupRetriesAreBoundedAndUnlockInvalidatesOldCallbacks() {
        int boot = capture.restart();
        assertEquals(1000, capture.nextDelay(boot));
        assertEquals(5000, capture.nextDelay(boot));
        assertEquals(20000, capture.nextDelay(boot));
        assertEquals(0, capture.nextDelay(boot));
        int unlocked = capture.restart();
        assertEquals(-1, capture.nextDelay(boot));
        assertEquals(1000, capture.nextDelay(unlocked));
        assertTrue(capture.publish(unlocked, "new", "target"));
        assertFalse(capture.publish(boot, "old", "other"));
        assertEquals("new", capture.active.id);
        assertEquals("target", capture.active.target);
    }

    @Test
    public void idleOrIncompleteSessionNeverAcceptsAnOldSelection() {
        capture.publish(capture.restart(), "one", "target");
        SmallIconCapture.Session old = capture.active;
        int idle = capture.restart();
        assertNull(capture.active);
        assertNull(capture.record(old, "key", writes::add));
        assertTrue(capture.publish(idle, "", ""));
        assertNull(capture.active);
        capture.publish(capture.restart(), "one", "");
        assertNull(capture.active);
        capture.publish(capture.restart(), "", "target");
        assertNull(capture.active);
        capture.publish(capture.restart(), "one", "target");
        assertNull(capture.record(old, "key", writes::add));
        assertTrue(writes.isEmpty());
    }

    @Test
    public void failedWritesCanRetryWithoutRemovingNewerSamples() {
        capture.publish(capture.restart(), "one", "target");
        String first = capture.record(capture.active, "key", writes::add);
        assertEquals(first, capture.record(capture.active, "key", writes::add));
        assertEquals(1, writes.size());
        capture.failed("key", first);
        String second = capture.record(capture.active, "key", writes::add);
        assertNotEquals(first, second);
        capture.publish(capture.restart(), "one", "target");
        assertEquals(second, capture.record(capture.active, "key", writes::add));
        capture.publish(capture.restart(), "two", "target");
        String third = capture.record(capture.active, "key", writes::add);
        capture.failed("key", second);
        assertEquals(third, capture.record(capture.active, "key", writes::add));
        assertEquals(3, writes.size());
    }

    @Test
    public void repeatedProviderFailuresCannotCauseUnlimitedWork() {
        capture.publish(capture.restart(), "one", "target");
        for (int i = 0; i < 24; i++) {
            String sample = capture.record(capture.active, "key", writes::add);
            assertNotNull(sample);
            capture.failed("key", sample);
        }
        assertNull(capture.record(capture.active, "key", writes::add));
        assertEquals(24, writes.size());
        capture.publish(capture.restart(), "two", "target");
        assertNotNull(capture.record(capture.active, "key", writes::add));
    }
}
