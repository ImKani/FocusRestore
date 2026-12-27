/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore — https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import java.io.IOException;

import org.junit.Test;

import static io.github.imkani.focusrestore.IslandCaptureUiState.Command.END;
import static io.github.imkani.focusrestore.IslandCaptureUiState.Command.POLL;
import static io.github.imkani.focusrestore.IslandCaptureUiState.Command.START;
import static org.junit.Assert.*;

public class IslandCaptureUiStateTest {
    private final IslandCaptureUiState<Object> state = new IslandCaptureUiState<>();
    private final Object first = new Object();
    private final Object second = new Object();

    @Test public void pollingAndActionsRequireEnabledBoundResumedPage() {
        state.bind();
        state.resume();
        assertNull(state.begin(POLL));
        assertTrue(state.setConversionEnabled(true));
        assertFalse(state.setConversionEnabled(true));
        assertFalse(state.canStart());

        IslandCaptureUiState.Request<Object> poll = state.begin(POLL);
        assertNotNull(poll);
        assertNull(state.begin(POLL));
        assertFalse(state.canStart());
        assertTrue(state.complete(poll, first, first, ready(5, 0), -1));
        assertTrue(state.canStart());
        IslandCaptureUiState.Request<Object> start = state.begin(START);
        assertSame(first, start.registration);
        assertEquals(5L, start.generation);
        assertFalse(state.canStart());
        assertFalse(state.canOpenRecent());
        assertTrue(state.complete(start, first, first, ready(6, 6), -1));
        assertTrue(state.canEnd());
        assertFalse(state.canOpenRecent());
        poll(first, ready(6, 6), 2);
        assertTrue(state.canOpenRecent());
    }

    @Test public void toggleDropsOldPollAndWaitsForItToDrainBeforePollingAgain() {
        open();
        poll(first, ready(5, 5), 2);
        IslandCaptureUiState.Request<Object> old = state.begin(POLL);
        assertTrue(state.setConversionEnabled(false));
        assertFalse(old.valid());
        assertFalse(state.canEnd());
        assertFalse(state.canOpenRecent());
        assertNull(state.status());
        assertNull(state.begin(POLL));
        assertTrue(state.setConversionEnabled(true));
        assertNull(state.begin(POLL));
        assertFalse(state.complete(old, first, first, ready(5, 5), 7));
        assertNull(state.status());
        poll(first, ready(5, 5), 2);
        assertTrue(state.canEnd()); // 关闭入口未结束后端会话，重新打开可查询同代。
        assertEquals(2, state.previewCount());
    }

    @Test public void rebindingAndPausingDropOldCommandResultsWithoutBlockingNextPage() {
        open();
        poll(first, ready(10, 10), 1);
        IslandCaptureUiState.Request<Object> end = state.begin(END);
        assertEquals(10L, end.generation);
        state.unbind();
        state.bind();
        assertFalse(end.valid());
        assertNull(state.begin(POLL));
        assertFalse(state.complete(end, first, first, ready(11, 0), -1));

        IslandCaptureUiState.Request<Object> poll = state.begin(POLL);
        state.pause();
        assertFalse(poll.valid());
        assertFalse(state.complete(poll, first, first, ready(11, 0), -1));
        assertFalse(state.idle());
        state.resume();
        poll(first, ready(11, 0), -1);
        assertTrue(state.canStart());
        state.destroy();
        state.resume();
        assertNull(state.begin(POLL));
    }

    @Test public void oldBridgeReplyCannotRestoreStatusOrPreviewOrReleaseNewWork() {
        open();
        poll(first, ready(20, 20), 1);
        IslandCaptureUiState.Request<Object> oldEnd = state.begin(END);
        assertFalse(state.complete(oldEnd, first, second, ready(21, 0), -1));
        assertNull(state.registration());
        assertFalse(state.canEnd());
        IslandCaptureUiState.Request<Object> newPoll = state.begin(POLL);
        assertFalse(state.complete(oldEnd, first, first, ready(21, 0), -1));
        assertNull(state.begin(POLL));
        assertTrue(state.complete(newPoll, second, second, ready(1, 1), 3));
        assertSame(second, state.registration());
        assertEquals(3, state.previewCount());
        assertTrue(state.canEnd());
    }

    @Test public void regressionWithinSameRegistrationCannotReplaceNewerGeneration() {
        open();
        poll(first, ready(23, 23), 3);
        IslandCaptureUiState.Request<Object> work = state.begin(POLL);
        assertFalse(state.complete(work, first, first, ready(22, 0), -1));
        assertEquals(23L, state.status().generation);
        assertEquals(3, state.previewCount());
        IslandCaptureUiState.Request<Object> end = state.begin(END);
        assertTrue(state.complete(end, first, first, ready(24, 24), -1));
        assertEquals(24L, state.status().generation);
        assertTrue(state.canEnd());
    }

    @Test public void explicitEndResultDiffersFromLegacyAcknowledgementAndInvalidPayload() throws Exception {
        assertEquals(IslandCaptureUiState.EndResult.REJECTED, IslandCaptureUiState.EndResult.fromReply(4, 0));
        assertEquals(IslandCaptureUiState.EndResult.ENDED, IslandCaptureUiState.EndResult.fromReply(4, 1));
        assertEquals(IslandCaptureUiState.EndResult.UNKNOWN, IslandCaptureUiState.EndResult.fromReply(0, 0));
        assertThrows(IOException.class, () -> IslandCaptureUiState.EndResult.fromReply(4, -1));
        assertThrows(IOException.class, () -> IslandCaptureUiState.EndResult.fromReply(8, 1));
    }

    private void open() {
        state.bind();
        state.resume();
        state.setConversionEnabled(true);
    }

    private void poll(Object registration, IslandCaptureRuntime.Status result, int count) {
        IslandCaptureUiState.Request<Object> request = state.begin(POLL);
        assertNotNull(request);
        assertTrue(state.complete(request, registration, registration, result, count));
    }

    private static IslandCaptureRuntime.Status ready(long epoch, long generation) {
        return new IslandCaptureRuntime.Status(true, epoch, generation, null);
    }
}
