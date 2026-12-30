/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore — https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import android.content.ContentProviderClient;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.os.UserHandle;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;

/** 只转交已生效的匹配结果。复用状态上报线程，主线程不解析字段、不访问 Provider。 */
final class IslandRuleSampleReporter {
    private static final String TAG = "FocusRestoreRules";
    private static final long MAX_WAIT_MS = 5_000;
    private final Context context;
    private final Executor worker;
    private final IslandRulePublisher publisher;
    private final Map<String, Pending> pending = new LinkedHashMap<>();
    private final Map<String, String> accepted = new HashMap<>();
    private IslandRuleSetLoader.Snapshot source;
    private long generation;
    private boolean running;
    private int queuedChars;
    private String lastFailure;

    IslandRuleSampleReporter(Context context, Executor worker, IslandRulePublisher publisher) {
        this.context = context;
        this.worker = worker;
        this.publisher = publisher;
    }

    private static final class Pending {
        final String winner, pkg, raw, digest;
        final int mode;
        final BooleanSupplier allowed;
        final long started = SystemClock.elapsedRealtime();

        Pending(String winner, String pkg, String raw, String digest, int mode, BooleanSupplier allowed) {
            this.winner = winner;
            this.pkg = pkg;
            this.raw = raw;
            this.digest = digest;
            this.mode = mode;
            this.allowed = allowed;
        }
    }

    synchronized void reset() {
        source = null;
        pending.clear();
        queuedChars = 0;
        accepted.clear();
    }

    synchronized void offer(IslandRuleSetLoader.Snapshot snapshot, StatusBarNotification sbn, String pkg,
            String winner, String raw, String digest, int mode, long saved, BooleanSupplier allowed) {
        if (mode == FocusRestoreSettings.SAMPLE_OFF || saved <= 0 || winner == null || sbn == null
                || !pkg.equals(sbn.getPackageName()) || !Process.myUserHandle().equals(sbn.getUser())
                || !Process.myUserHandle().equals(UserHandle.getUserHandleForUid(sbn.getUid()))) return;
        if (snapshot != source || generation != saved) {
            reset();
            source = snapshot;
            generation = saved;
        }
        // 同一规则短时间内连续刷新时，补空保留首次，持续更新保留最新，避免积压整份通知。
        if (mode == FocusRestoreSettings.SAMPLE_REDACTED
                && (accepted.containsKey(winner) || pending.containsKey(winner))) return;
        Pending prior = pending.get(winner);
        if (prior == null && pending.size() >= IslandRuleRepository.MAX_ACTIVE) return;
        int nextChars = queuedChars + raw.length() - (prior == null ? 0 : prior.raw.length());
        // 不让多个大通知占满系统界面的后台队列。超额仅放弃本次示例，正文已经生效。
        if (nextChars > 4 * InputLimits.MAX_PAYLOAD_CHARS) return;
        queuedChars = nextChars;
        pending.put(winner, new Pending(winner, pkg, raw, digest, mode, allowed));
        if (!running) {
            running = true;
            worker.execute(this::next);
        }
    }

    private void next() {
        Pending work;
        IslandRuleSetLoader.Snapshot snapshot;
        long saved;
        synchronized (this) {
            if (pending.isEmpty()) { running = false; return; }
            work = pending.remove(pending.keySet().iterator().next());
            queuedChars -= work.raw.length();
            snapshot = source;
            saved = generation;
        }
        try {
            if (deliver(work, snapshot, saved)) {
                synchronized (this) {
                    if (source == snapshot && generation == saved) accepted.put(work.winner, work.digest);
                }
                lastFailure = null;
            }
        } catch (IOException | PackageManager.NameNotFoundException | RemoteException | RuntimeException
                | LinkageError unavailable) {
            String reason = unavailable.getClass().getSimpleName();
            if (!reason.equals(lastFailure)) Log.w(TAG, "sample delivery skipped: " + reason);
            lastFailure = reason;
        } finally {
            synchronized (this) {
                if (pending.isEmpty()) running = false;
                else worker.execute(this::next);
            }
        }
    }

    private boolean deliver(Pending work, IslandRuleSetLoader.Snapshot snapshot, long saved)
            throws IOException, PackageManager.NameNotFoundException, RemoteException {
        synchronized (this) {
            if (snapshot != source || generation != saved) return false;
            String last = accepted.get(work.winner);
            if (last != null && (work.mode == FocusRestoreSettings.SAMPLE_REDACTED || last.equals(work.digest))) {
                return true;
            }
        }
        IslandRulePublisher.Head head = publisher.appliedFor(snapshot);
        if (head == null || !work.allowed.getAsBoolean() || SystemClock.elapsedRealtime() - work.started > MAX_WAIT_MS
                || !IslandRuleProvider.sameForegroundUser(context)) return false;
        IslandRuleSample sample = IslandCapturePreview.matchedSample(work.raw);
        if (sample == null) return false;
        byte[] fields = sample.encode(true);
        // 发出任何示例之前核对 App 包名、版本、作者证书、Provider 及所在用户。
        try (ContentProviderClient client = context.getContentResolver()
                .acquireUnstableContentProviderClient(IslandCaptureProvider.URI)) {
            IslandCaptureSystemUi.verifyApp(context);
            if (client == null || !head.sameAs(publisher.appliedFor(snapshot)) || !work.allowed.getAsBoolean()
                    || SystemClock.elapsedRealtime() - work.started > MAX_WAIT_MS) return false;
            Bundle response = client.call(IslandRuleSampleReport.METHOD, null,
                    IslandRuleSampleReport.encode(head, work.winner, work.pkg, work.mode, saved, fields));
            return response != null && response.getBoolean("accepted");
        }
    }
}
