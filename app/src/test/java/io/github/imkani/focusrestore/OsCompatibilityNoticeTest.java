/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import java.io.File;
import java.io.IOException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class OsCompatibilityNoticeTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();

    @Test
    public void onlyKnownMismatchesWithoutDismissalAreShown() {
        assertNull(OsCompatibilityNotice.forSystemVersion(0));
        assertNull(OsCompatibilityNotice.forSystemVersion(5));
        OsCompatibilityNotice os3 = OsCompatibilityNotice.forSystemVersion(3);
        assertFalse(os3.shouldShow(3, false));
        assertTrue(os3.shouldShow(4, false));
        assertFalse(os3.shouldShow(4, true));
        OsCompatibilityNotice os4 = OsCompatibilityNotice.forSystemVersion(4);
        assertFalse(os4.shouldShow(4, false));
        assertTrue(os4.shouldShow(3, false));
        assertFalse(os4.shouldShow(3, true));
    }

    @Test
    public void dismissalSurvivesRereadAndOnlyAppliesToTheSameCombinationAndDevice() throws IOException {
        File phone = files.newFolder();
        File otherPhone = files.newFolder();
        OsCompatibilityNotice os3 = OsCompatibilityNotice.forSystemVersion(3);
        assertFalse(os3.isDismissed(phone));

        os3.dismiss(phone);
        os3.dismiss(phone);

        assertTrue(OsCompatibilityNotice.forSystemVersion(3).isDismissed(new File(phone.getPath())));
        assertFalse(OsCompatibilityNotice.forSystemVersion(4).isDismissed(phone));
        assertFalse(os3.isDismissed(otherPhone));
        OsCompatibilityNotice.forSystemVersion(4).dismiss(phone);
        assertTrue(os3.isDismissed(phone));
        assertTrue(OsCompatibilityNotice.forSystemVersion(4).isDismissed(phone));
    }

    @Test
    public void failedWriteCanBeRetriedWithoutMarkingNoticeDismissed() throws IOException {
        File missingDirectory = new File(files.getRoot(), "not-created");
        OsCompatibilityNotice os4 = OsCompatibilityNotice.forSystemVersion(4);
        assertThrows(IOException.class, () -> os4.dismiss(missingDirectory));
        assertFalse(os4.isDismissed(missingDirectory));
        assertTrue(missingDirectory.mkdir());
        os4.dismiss(missingDirectory);
        assertTrue(os4.isDismissed(missingDirectory));
    }
}
