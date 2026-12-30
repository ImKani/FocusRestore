/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore — https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** 单一发布者。任务、来源和 lease 在同一锁内检查，候选始终在锁外构造。 */
final class IslandRulePublisher {
    static final long ATTEMPT_MS = 5_000;
    static final long LEASE_MS = 30_000;
    private final IslandRuleSetCache cache = new IslandRuleSetCache();
    private final IslandRuleSetLoader loader = new IslandRuleSetLoader();
    private final LongSupplier clock;
    private Task latest;
    private Head applied;
    private long expires;

    static final class Head {
        final String session;
        final long revision;

        final String sampleToken;

        Head(String session, long revision) {
            this(session, revision, null);
        }

        Head(String session, long revision, String sampleToken) {
            this.sampleToken = sampleToken;
            this.session = Objects.requireNonNull(session);
            this.revision = revision;
        }

        boolean sameAs(Head other) {
            return other != null && session.equals(other.session) && revision == other.revision
                    && Objects.equals(sampleToken, other.sampleToken);
        }
    }

    static final class Task {
        final long generation;
        final long deadline;
        private Head target;

        private Task(long generation, long deadline) {
            this.generation = generation;
            this.deadline = deadline;
        }
    }

    IslandRulePublisher(LongSupplier clock) { this.clock = clock; }

    synchronized Task begin() {
        expire();
        if (!cache.current().loaded) cache.invalidate();
        latest = new Task(cache.current().generation, clock.getAsLong() + ATTEMPT_MS);
        return latest;
    }

    synchronized void invalidate() {
        latest = null;
        applied = null;
        expires = 0;
        cache.invalidate();
    }

    synchronized boolean target(Task task, Head head) {
        if (!live(task) || task.target != null || head == null || head.revision <= 0) return false;
        task.target = head;
        return true;
    }

    IslandRuleSetLoader.Snapshot load(Task task, long revision, List<IslandRuleSetLoader.Source> sources) {
        return loader.load(task.generation, revision, sources);
    }

    synchronized boolean finish(Task task, Head confirmed, IslandRuleSetLoader.Snapshot candidate) {
        if (!live(task) || task.target == null || !task.target.sameAs(confirmed)
                || candidate == null || candidate.ruleSet.revision != confirmed.revision) return false;
        boolean sameHead = applied != null && applied.sameAs(confirmed);
        if (!cache.publishVerified(task.generation, candidate, sameHead)) return false;
        latest = null;
        applied = confirmed;
        expires = clock.getAsLong() + LEASE_MS;
        return true;
    }

    synchronized void fail(Task task) {
        if (task == latest) latest = null;
    }

    synchronized IslandRuleSetLoader.Snapshot current() {
        expire();
        return cache.current();
    }

    synchronized Head appliedFor(IslandRuleSetLoader.Snapshot expected) {
        return current() == expected ? applied : null;
    }

    synchronized Head applied() {
        expire();
        return applied;
    }

    static final class Applied {
        final Head head;
        final long expires;

        Applied(Head head, long expires) {
            this.head = head;
            this.expires = expires;
        }
    }

    synchronized Applied status() {
        expire();
        return new Applied(applied, expires);
    }

    private static final class DispatchState {
        final IslandRuleSetLoader.Snapshot snapshot;
        final long remainingMillis;

        DispatchState(IslandRuleSetLoader.Snapshot snapshot, long remainingMillis) {
            this.snapshot = snapshot;
            this.remainingMillis = remainingMillis;
        }
    }

    private synchronized DispatchState dispatchState() {
        long now = clock.getAsLong();
        expire(now);
        return new DispatchState(cache.current(), applied == null ? 0L : expires - now);
    }

    /** 由主线程管理派发和唯一的租期回调，读取槽位阻塞时也能撤下旧正文。 */
    static final class SnapshotDispatch {
        interface Timer {
            void schedule(Runnable callback, long delayMillis);
            void cancel(Runnable callback);
        }

        private final IslandRulePublisher publisher;
        private final Timer timer;
        private final Runnable leaseExpiry = this::update;
        private Consumer<IslandRuleSetLoader.Snapshot> listener;
        private IslandRuleSetLoader.Snapshot delivered;

        SnapshotDispatch(IslandRulePublisher publisher, Timer timer) {
            this.publisher = publisher;
            this.timer = timer;
        }

        void setListener(Consumer<IslandRuleSetLoader.Snapshot> listener) {
            this.listener = listener;
            delivered = null;
            update();
        }

        void update() {
            DispatchState state = publisher.dispatchState();
            timer.cancel(leaseExpiry);
            if (state.remainingMillis > 0L) timer.schedule(leaseExpiry, state.remainingMillis);
            if (listener == null || state.snapshot == delivered) return;
            // 重试会推进未就绪快照的代次，正文已回退时无需重复派发。
            if (delivered != null && !delivered.loaded && !state.snapshot.loaded) return;
            delivered = state.snapshot;
            listener.accept(state.snapshot);
        }
    }

    private boolean live(Task task) {
        return task != null && task == latest && clock.getAsLong() < task.deadline;
    }

    private void expire() {
        if (applied != null) expire(clock.getAsLong());
    }

    private void expire(long now) {
        if (applied != null && now >= expires) invalidate();
    }
}
