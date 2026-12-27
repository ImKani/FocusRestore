/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import io.github.imkani.focusrestore.MediaNotificationBannerSource.SeekSession;

import org.junit.Test;

import static io.github.imkani.focusrestore.MediaNotificationBannerSource.sameSource;
import static org.junit.Assert.*;

public class MediaBannerUpdateTest {
    @Test public void remoteViewsRequireSameNotificationTimeAndTemplate() {
        Object views = new Object();
        assertTrue(sameSource(views, views, true, true));
        assertFalse(sameSource(views, new Object(), true, true));
        assertFalse(sameSource(views, views, true, false));
        assertFalse(sameSource(views, views, false, true));
        assertFalse(sameSource(views, null, false, false));
        assertFalse(sameSource(null, views, false, false));
        assertTrue(sameSource(null, null, false, false));
    }

    @Test public void equalSessionRetainsDragAndOnlyOneSeekIsDispatched() {
        SeekSession<String, Object> session = new SeekSession<>();
        Object controller = new Object();
        assertTrue(session.bind("A", token -> controller));
        session.beginDrag();
        assertFalse(session.bind(new String("A"), token -> { throw new AssertionError(); }));
        assertTrue(session.dragging());
        assertSame(controller, session.finishDrag());
        assertNull(session.finishDrag());
    }

    @Test public void lateTokenAndRetryDoNotClaimAnEarlierGesture() {
        SeekSession<String, Object> session = new SeekSession<>();
        Object controller = new Object();
        session.beginDrag();
        assertTrue(session.bind("A", token -> null));
        assertFalse(session.bind("A", token -> controller));
        assertNull(session.finishDrag());
        session.beginDrag();
        assertSame(controller, session.finishDrag());
        session.beginDrag();
        session.cancelDrag();
        assertNull(session.finishDrag());
    }

    @Test public void failedSwitchNeverKeepsTheOldPlayer() {
        SeekSession<String, Object> session = new SeekSession<>();
        session.bind("A", token -> new Object());
        session.beginDrag();
        assertTrue(session.bind("B", token -> null));
        assertNull(session.controller());
        assertNull(session.finishDrag());
        Object retry = new Object();
        assertFalse(session.bind("B", token -> retry));
        assertSame(retry, session.controller());
    }

    @Test public void replacingRemovingAndClosingSessionInvalidateDrag() {
        SeekSession<String, Object> session = new SeekSession<>();
        Object a = new Object(), b = new Object();
        session.bind("A", token -> a);
        session.beginDrag();
        assertTrue(session.bind("B", token -> b));
        assertSame(b, session.controller());
        session.bind("A", token -> a);
        assertNull(session.finishDrag());
        session.beginDrag();
        session.bind(null, token -> { throw new AssertionError(); });
        assertNull(session.controller());
        assertNull(session.finishDrag());
        session.bind("B", token -> b);
        session.beginDrag();
        session.clear();
        session.clear();
        assertNull(session.controller());
        assertNull(session.finishDrag());
    }
}
