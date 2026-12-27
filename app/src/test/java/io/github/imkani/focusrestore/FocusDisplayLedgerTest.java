/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;
import org.junit.Test;
import static org.junit.Assert.*;
public class FocusDisplayLedgerTest {
    long now;
    @Test public void waitingDoesNotStartAndUpdatesDoNotExtend() {
        FocusDisplayLedger ledger=new FocusDisplayLedger(()->now);
        now=90000; assertEquals(1000,ledger.remaining("k",1,1000));
        assertTrue(ledger.displayed("k",1,"app")); now+=500;
        assertFalse(ledger.displayed("k",1,"app")); assertEquals(500,ledger.remaining("k",1,1000));
        now+=10000; assertEquals(0,ledger.remaining("k",1,1000));
        assertEquals(Long.MAX_VALUE,ledger.remaining("k",1,Long.MAX_VALUE));
        assertEquals(0,ledger.remaining("k",1,1000));
    }
    @Test public void newGenerationAndStaleRemovalAreIsolated() {
        FocusDisplayLedger ledger=new FocusDisplayLedger(()->now);
        ledger.displayed("k",1,"app"); now=5000;
        assertTrue(ledger.displayed("k",2,"app")); now+=400;
        ledger.removed("k",1); assertEquals(600,ledger.remaining("k",2,1000));
        ledger.removed("k",2); assertEquals(1000,ledger.remaining("k",2,1000));
    }
    @Test public void largeLiveSetCannotReviveExpiredGeneration() {
        FocusDisplayLedger ledger=new FocusDisplayLedger(()->now);
        for (int i=0;i<500;i++) ledger.displayed("k"+i,1,"app");
        now=100000;
        for (int i=0;i<500;i++) assertEquals(0,ledger.remaining("k"+i,1,1000));
    }

    @Test public void nextExpiryIncludesPreviouslyDisplayedEntriesAndSkipsExemptOrRemovedEntries() {
        FocusDisplayLedger ledger = new FocusDisplayLedger(() -> now);
        ledger.displayed("first", 1, "app");
        now = 100;
        ledger.displayed("exempt", 1, "exempt");
        now = 200;
        ledger.displayed("second", 1, "app");
        java.util.function.ToLongFunction<String> limit = pkg -> pkg.equals("exempt") ? Long.MAX_VALUE : 1000;
        assertEquals(1000, ledger.nextExpiryAfter(now, limit));
        assertEquals(1200, ledger.nextExpiryAfter(1000, limit));
        ledger.removed("second", 1);
        assertEquals(Long.MAX_VALUE, ledger.nextExpiryAfter(1000, limit));
    }

    @Test public void expirySnapshotUsesOneTimeForTheWholeNativeSort() {
        FocusDisplayLedger ledger = new FocusDisplayLedger(() -> now);
        ledger.displayed("focus", 1, "app");
        now = 1010;
        assertEquals(1, ledger.remainingAt("focus", 1, 1000, 999));
        assertEquals(0, ledger.remainingAt("focus", 1, 1000, 1000));
        assertEquals(1000, ledger.remainingAt("focus", 2, 1000, 1000));
    }
}
