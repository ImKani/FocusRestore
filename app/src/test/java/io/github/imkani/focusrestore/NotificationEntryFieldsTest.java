/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import java.lang.reflect.Method;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class NotificationEntryFieldsTest {
    private static class LegacyEntry {
        final Object mKey;
        final Object sbn;

        LegacyEntry(Object key, Object sbn) {
            this.mKey = key;
            this.sbn = sbn;
        }
    }

    private static final class Entry extends LegacyEntry {
        final Object key;
        final Object mSbn;

        Entry(Object key, Object mKey, Object mSbn, Object sbn) {
            super(mKey, sbn);
            this.key = key;
            this.mSbn = mSbn;
        }
    }

    @Test
    public void bothModesPreferPrimaryKeyEvenWhenItIsEmpty() throws Exception {
        assertKeys(new Entry("primary", "legacy", null, null), "primary", "primary");
        assertKeys(new Entry("", "legacy", null, null), "", "");
    }

    @Test
    public void bothModesUseInheritedAliasOnlyWhenPrimaryIsMissingOrNull() throws Exception {
        assertKeys(new LegacyEntry("legacy", null), "legacy", "legacy");
        assertKeys(new Entry(null, "legacy", null, null), "legacy", "legacy");
    }

    @Test
    public void nonStringKeyKeepsEachModesExistingInterpretation() throws Exception {
        assertKeys(new Entry(17, "legacy", null, null), null, "17");
    }

    @Test
    public void sharedSbnLookupKeepsTheExactObjectAndDoesNotSkipNonNullPrimary() throws Exception {
        Object primary = new Object();
        Object legacy = new Object();
        assertSame(primary, FocusReflection.notificationEntrySbn(new Entry(null, null, primary, legacy)));
        assertSame(legacy, FocusReflection.notificationEntrySbn(new Entry(null, null, null, legacy)));
        assertSame(legacy, FocusReflection.notificationEntrySbn(new LegacyEntry(null, legacy)));
    }

    @Test
    public void missingEntryDoesNotInventAKeyOrOs4Generation() throws Exception {
        assertKeys(null, null, null);
        assertKeys(new Object(), null, null);
        assertKeys(Entry.class, null, null);
        assertNull(FocusReflection.notificationEntrySbn(new Object()));
        assertEquals(-1L, controllerMethod("notificationStamp", new Object()));
        assertEquals(-1L, controllerMethod("notificationStamp", new LegacyEntry(null, new Object())));
    }

    @Test
    public void indexBoundsAndSameKeyReplacementKeepTheOriginalRemovalContract() {
        NotificationEntryIndex index = new NotificationEntryIndex((key, notification) -> {});
        Entry oldest = new Entry("oldest", null, null, null);
        index.remember(oldest);
        for (int number = 0; number < 256; number++) {
            index.remember(new Entry("item" + number, null, null, null));
        }
        assertNull(index.find("oldest"));
        assertTrue(index.permitsRemoval("oldest", oldest));

        Entry previous = new Entry("same", null, null, null);
        Entry replacement = new Entry("same", null, null, null);
        index.remember(previous);
        index.remember(replacement);
        assertFalse(index.permitsRemoval("same", previous));
        assertTrue(index.matches("same", replacement));
        assertSame(replacement, index.find("same"));
        index.remove("same");
        assertNull(index.find("same"));
    }

    private static void assertKeys(Object entry, String os3, String os4) throws Exception {
        assertEquals(os3, NotificationEntryIndex.keyOf(entry));
        assertEquals(os4, controllerMethod("entryKey", entry));
    }

    private static Object controllerMethod(String method, Object entry) throws Exception {
        Method target = HyperOS4FocusController.class.getDeclaredMethod(method, Object.class);
        target.setAccessible(true);
        return target.invoke(null, entry);
    }
}
