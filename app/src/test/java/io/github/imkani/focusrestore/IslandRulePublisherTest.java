/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore — https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import static org.junit.Assert.*;

public class IslandRulePublisherTest {
    private final AtomicLong clock = new AtomicLong(100);
    private final IslandRulePublisher publisher = new IslandRulePublisher(clock::get);

    private static IslandRulePublisher.Head head(String session, long revision) {
        return new IslandRulePublisher.Head(session, revision);
    }

    private IslandRulePublisher.Task begin(IslandRulePublisher.Head target) {
        IslandRulePublisher.Task task = publisher.begin();
        assertFalse(publisher.current().loaded);
        assertTrue(publisher.target(task, target));
        return task;
    }

    private IslandRuleSetLoader.Snapshot empty(IslandRulePublisher.Task task, long revision) {
        return publisher.load(task, revision, Collections.emptyList());
    }

    @Test public void committedEmptyIsValidButUninitializedAndUnknownHeadsAreNot() {
        IslandRulePublisher.Task task = publisher.begin();
        assertFalse(publisher.target(task, head("app", 0)));
        assertFalse(publisher.target(task, null));
        IslandRulePublisher.Head target = head("app", 9);
        assertTrue(publisher.target(task, target));
        assertFalse(publisher.finish(task, target, empty(task, 8)));
        assertTrue(publisher.finish(task, target, empty(task, 9)));
        assertTrue(publisher.current().loaded);
        assertEquals(9, publisher.current().ruleSet.revision);
        assertTrue(publisher.current().orderedActiveEntries.isEmpty());
    }

    @Test public void remainderOfPartiallyLoadedCandidateNeverBecomesVisible() throws Exception {
        byte[] valid = Files.readAllBytes(Paths.get("app/src/test/resources/island-rules", "rule-travel.valid.json"));
        IslandRulePublisher.Head target = head("app", 1);
        IslandRulePublisher.Task task = begin(target);
        IslandRuleSetLoader.Snapshot partial = publisher.load(task, 1, Arrays.asList(
                new IslandRuleSetLoader.Source("good", 1, true, () -> new ByteArrayInputStream(valid)),
                new IslandRuleSetLoader.Source("bad", 1, true, () -> new ByteArrayInputStream(new byte[]{'x'}))));
        assertTrue(partial.loaded);
        assertEquals(1, partial.orderedActiveEntries.size());
        assertEquals(1, partial.failures.size());
        assertFalse(publisher.finish(task, target, partial));
        assertFalse(publisher.current().loaded);
        assertTrue(publisher.current().orderedActiveEntries.isEmpty());
    }

    @Test public void reconnectAndLateCompletionBothRequireCurrentSessionAndGeneration() {
        IslandRulePublisher.Head oldApp = head("old", 1), newApp = head("new", 1);
        IslandRulePublisher.Task stale = begin(oldApp);
        assertFalse(publisher.finish(stale, newApp, empty(stale, 1)));
        IslandRulePublisher.Task fresh = begin(newApp);
        assertFalse(publisher.finish(fresh, newApp, empty(stale, 1)));
        assertTrue(publisher.finish(fresh, newApp, empty(fresh, 1)));
        assertFalse(publisher.finish(stale, oldApp, empty(stale, 1)));
        publisher.fail(stale);
        assertSame(newApp, publisher.applied());
    }

    @Test public void lateNotificationTriggersFreshLookupAndCannotSupplyRevision() {
        IslandRulePublisher.Head prior = head("app", 1), latest = head("app", 2);
        IslandRulePublisher.Task stale = begin(prior);
        publisher.invalidate();
        assertFalse(publisher.target(stale, prior));
        IslandRulePublisher.Task fresh = begin(latest);
        assertFalse(publisher.finish(stale, prior, empty(stale, 1)));
        assertTrue(publisher.finish(fresh, latest, empty(fresh, 2)));
        publisher.invalidate();
        IslandRulePublisher.Task recheck = begin(latest);
        assertTrue(publisher.finish(recheck, latest, empty(recheck, 2)));
        assertEquals(2, publisher.current().ruleSet.revision);
    }

    @Test public void sameHeadRejectsPartialAndStaleCandidatesWithoutExtendingLease() {
        IslandRulePublisher.Head target = head("app", 2);
        IslandRulePublisher.Task stale = begin(target);
        IslandRuleSetLoader.Snapshot staleCandidate = empty(stale, 2);
        IslandRulePublisher.Task first = begin(target);
        IslandRuleSetLoader.Snapshot verified = empty(first, 2);
        assertTrue(publisher.finish(first, target, verified));
        long originalExpiry = publisher.status().expires;

        clock.addAndGet(15_000);
        IslandRulePublisher.Task retry = publisher.begin();
        assertTrue(publisher.target(retry, target));
        IslandRuleSetLoader.Snapshot rejected = publisher.load(retry, 2, Collections.singletonList(
                new IslandRuleSetLoader.Source("broken", 1, true, () -> new ByteArrayInputStream(new byte[]{'x'}))));
        assertFalse(rejected.failures.isEmpty());
        assertFalse(publisher.finish(retry, target, rejected));
        assertFalse(publisher.finish(retry, target, staleCandidate));
        assertSame(verified, publisher.current());
        assertEquals(originalExpiry, publisher.status().expires);
        clock.set(originalExpiry);
        assertFalse(publisher.current().loaded);
        assertNull(publisher.status().head);
    }

    @Test public void fullyVerifiedSameHeadRenewsLeaseAndKeepsPublishedSnapshotIdentity() {
        IslandRulePublisher.Head target = head("app", 2);
        IslandRulePublisher.Task first = begin(target);
        IslandRuleSetLoader.Snapshot verified = empty(first, 2);
        assertTrue(publisher.finish(first, target, verified));
        long originalExpiry = publisher.status().expires;
        clock.addAndGet(15_000);
        IslandRulePublisher.Task retry = publisher.begin();
        assertTrue(publisher.target(retry, target));
        assertTrue(publisher.finish(retry, target, empty(retry, 2)));
        assertSame(verified, publisher.current());
        assertEquals(originalExpiry + 15_000, publisher.status().expires);
    }

    @Test public void failedPeriodicRefreshKeepsCurrentSnapshotUntilLeaseExpires() {
        IslandRulePublisher.Head head = head("app", 4);
        IslandRulePublisher.Task first = begin(head);
        assertTrue(publisher.finish(first, head, empty(first, 4)));
        clock.addAndGet(15_000);
        IslandRulePublisher.Task retry = publisher.begin();
        assertTrue(publisher.current().loaded);
        publisher.fail(retry);
        assertTrue(publisher.current().loaded);
        clock.set(publisher.status().expires);
        assertFalse(publisher.current().loaded);
    }

    @Test public void missedNotificationsRecoverByReconciliationAndLeaseExpiresWithoutIt() {
        IslandRulePublisher.Head prior = head("app", 1), latest = head("app", 2);
        IslandRulePublisher.Task first = begin(prior);
        assertTrue(publisher.finish(first, prior, empty(first, 1)));
        clock.addAndGet(15_000);
        IslandRulePublisher.Task poll = publisher.begin();
        assertTrue(publisher.current().loaded);
        assertTrue(publisher.target(poll, latest));
        assertSame("previous verified snapshot remains live while polling", prior,
                publisher.applied());
        assertTrue(publisher.current().loaded);
        assertTrue(publisher.finish(poll, latest, empty(poll, 2)));
        assertEquals(2, publisher.current().ruleSet.revision);
        clock.set(publisher.status().expires);
        assertFalse(publisher.current().loaded);
        assertNull(publisher.applied());
        IslandRulePublisher.Task reconnect = begin(latest);
        clock.set(reconnect.deadline);
        assertFalse(publisher.finish(reconnect, latest, empty(reconnect, 2)));
        assertFalse(publisher.current().loaded);
    }

    @Test public void leaseExpiryIsDeliveredOnceWhileBothReaderSlotsAreBlocked() throws Exception {
        FakeTimer timer = new FakeTimer();
        IslandRulePublisher.SnapshotDispatch dispatch = new IslandRulePublisher.SnapshotDispatch(publisher, timer);
        List<IslandRuleSetLoader.Snapshot> updates = new ArrayList<>();
        dispatch.setListener(updates::add);
        assertFalse(updates.get(0).loaded);

        IslandRulePublisher.Head head = head("app", 1);
        ExecutorService readers = Executors.newFixedThreadPool(2);
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch secondEntered = new CountDownLatch(1);
        CountDownLatch releaseReaders = new CountDownLatch(1);
        try {
            IslandRulePublisher.Task first = begin(head);
            Future<Boolean> old = blockReader(readers, first, head, firstEntered, releaseReaders);
            assertTrue(firstEntered.await(5, TimeUnit.SECONDS));
            clock.set(first.deadline);
            publisher.fail(first);

            // 第一槽的 Binder 调用尚未返回，第二槽仍可完成一次校验。
            IslandRulePublisher.Task verified = begin(head);
            IslandRuleSetLoader.Snapshot loaded = empty(verified, head.revision);
            assertTrue(readers.submit(() -> publisher.finish(verified, head, loaded)).get(5, TimeUnit.SECONDS));
            dispatch.update();
            assertSame(loaded, updates.get(1));
            long expires = timer.deadline;

            clock.addAndGet(15_000);
            IslandRulePublisher.Task second = publisher.begin();
            assertTrue(publisher.target(second, head));
            Future<Boolean> late = blockReader(readers, second, head, secondEntered, releaseReaders);
            assertTrue(secondEntered.await(5, TimeUnit.SECONDS));
            clock.set(second.deadline);
            publisher.fail(second);
            dispatch.update();
            assertEquals(2, updates.size());
            assertEquals(expires, timer.deadline);

            clock.set(expires - 1);
            timer.runDue();
            assertEquals(2, updates.size());
            clock.set(expires);
            timer.runDue();
            assertFalse(old.isDone());
            assertFalse(late.isDone());
            assertEquals(3, updates.size());
            assertFalse(updates.get(2).loaded);
            assertNull(timer.pending);

            // 忙碌的周期对账仍可能推进空快照代次，但只能回退一次。
            IslandRulePublisher.Task busy = publisher.begin();
            publisher.fail(busy);
            assertNotSame(updates.get(2), publisher.current());
            dispatch.update();
            assertEquals(3, updates.size());

            releaseReaders.countDown();
            assertFalse(old.get(5, TimeUnit.SECONDS));
            assertFalse(late.get(5, TimeUnit.SECONDS));
            assertNull(publisher.applied());
            IslandRulePublisher.Head revised = head("app", 2);
            IslandRulePublisher.Task fresh = begin(revised);
            IslandRuleSetLoader.Snapshot reloaded = empty(fresh, revised.revision);
            assertTrue(publisher.finish(fresh, revised, reloaded));
            dispatch.update();
            assertEquals(4, updates.size());
            assertSame(reloaded, updates.get(3));
        } finally {
            releaseReaders.countDown();
            readers.shutdownNow();
        }
    }

    @Test public void sameHeadRenewalMovesDispatchDeadlineWithoutRedeliveringSnapshot() {
        FakeTimer timer = new FakeTimer();
        IslandRulePublisher.SnapshotDispatch dispatch = new IslandRulePublisher.SnapshotDispatch(publisher, timer);
        List<IslandRuleSetLoader.Snapshot> updates = new ArrayList<>();
        IslandRulePublisher.Head head = head("app", 1);
        IslandRulePublisher.Task first = begin(head);
        IslandRuleSetLoader.Snapshot loaded = empty(first, head.revision);
        assertTrue(publisher.finish(first, head, loaded));
        dispatch.setListener(updates::add);
        long originalExpiry = timer.deadline;
        Runnable originalCallback = timer.pending;

        clock.addAndGet(15_000);
        IslandRulePublisher.Task renewal = publisher.begin();
        assertTrue(publisher.target(renewal, head));
        assertTrue(publisher.finish(renewal, head, empty(renewal, head.revision)));
        // 派发续租结果前收到旧回调也必须重新检查当前租期。
        clock.set(originalExpiry);
        originalCallback.run();
        assertEquals(Collections.singletonList(loaded), updates);
        assertEquals(originalExpiry + 15_000, timer.deadline);

        clock.set(timer.deadline);
        assertFalse(publisher.current().loaded); // 热路径先惰性失效，仍须通知主线程消费者。
        timer.runDue();
        assertEquals(2, updates.size());
        assertFalse(updates.get(1).loaded);
    }

    private Future<Boolean> blockReader(ExecutorService readers, IslandRulePublisher.Task task,
            IslandRulePublisher.Head head, CountDownLatch entered, CountDownLatch release) {
        return readers.submit(() -> {
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("reader release timed out");
            return publisher.finish(task, head, empty(task, head.revision));
        });
    }

    private final class FakeTimer implements IslandRulePublisher.SnapshotDispatch.Timer {
        Runnable pending;
        long deadline;

        @Override public void schedule(Runnable callback, long delayMillis) {
            assertNull(pending);
            pending = callback;
            deadline = clock.get() + delayMillis;
        }

        @Override public void cancel(Runnable callback) {
            if (pending == callback) pending = null;
        }

        void runDue() {
            if (pending == null || clock.get() < deadline) return;
            Runnable callback = pending;
            pending = null;
            callback.run();
        }
    }
}
