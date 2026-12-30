/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import android.app.Notification;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.PatternMatcher;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** 对接同作者签名的 XiaoAiWindowProbe CaptureProvider 私有诊断协议（0.5.0 起，核对至 0.9.0）。 */
final class SmallIconCapture {
    private static final String TAG = FocusHookDiagnostics.TAG;
    private static final String PROBE_PACKAGE = "com.hyperos3.xiaoaiwindowprobe";
    private static final Uri URI = Uri.parse("content://com.hyperos3.xiaoaiwindowprobe.capture/small-icons");
    private static final int MAX_ATTEMPTS = 24;
    private static final int MAX_PNG_BYTES = 300 * 1024;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Context context;
    private final Handler handler;
    private final ContentObserver observer;
    private final Subscription subscription = new Subscription();
    private boolean observing;

    SmallIconCapture(Context context, Handler handler) {
        this.context = context;
        this.handler = handler;
        observer = new ContentObserver(handler) {
            @Override public void onChange(boolean selfChange) { restart(false); }
        };
        // Debug 下随 SystemUI 进程注册一次。开机未解锁、探针晚安装时可能还找不到 Provider。
        BroadcastReceiver changes = new BroadcastReceiver() {
            @Override public void onReceive(Context ignored, Intent intent) { restart(true); }
        };
        IntentFilter unlock = new IntentFilter(Intent.ACTION_USER_UNLOCKED);
        IntentFilter packages = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        packages.addAction(Intent.ACTION_PACKAGE_REPLACED);
        packages.addAction(Intent.ACTION_PACKAGE_REMOVED);
        packages.addAction(Intent.ACTION_PACKAGE_CHANGED);
        packages.addDataScheme("package");
        packages.addDataSchemeSpecificPart(PROBE_PACKAGE, PatternMatcher.PATTERN_LITERAL);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(changes, unlock, null, handler, Context.RECEIVER_NOT_EXPORTED);
                context.registerReceiver(changes, packages, null, handler, Context.RECEIVER_NOT_EXPORTED);
            } else {
                context.registerReceiver(changes, unlock, null, handler);
                context.registerReceiver(changes, packages, null, handler);
            }
        } catch (RuntimeException failure) {
            Log.w(TAG, "DIAG small-icon capture event registration failed, trying initial subscription", failure);
        }
        restart(false);
    }

    private void restart(boolean reconnect) {
        int generation = subscription.restart();
        worker.execute(() -> {
            if (!subscription.current(generation)) return;
            if (reconnect && observing) {
                try {
                    context.getContentResolver().unregisterContentObserver(observer);
                    observing = false;
                } catch (RuntimeException failure) {
                    Log.w(TAG, "DIAG small-icon capture unsubscribe failed, keeping observer", failure);
                }
            }
            refresh(generation);
        });
    }

    private boolean trustedProvider() {
        PackageManager manager = context.getPackageManager();
        ProviderInfo provider = manager.resolveContentProvider(URI.getAuthority(), 0);
        return provider != null && PROBE_PACKAGE.equals(provider.packageName)
                && manager.checkSignatures(BuildConfig.APPLICATION_ID, PROBE_PACKAGE) == PackageManager.SIGNATURE_MATCH;
    }

    private void refresh(int generation) {
        if (!subscription.current(generation)) return;
        String stage = "provider";
        try {
            if (!trustedProvider()) {
                retry(generation, "provider-missing-or-untrusted", null);
                return;
            }
            ContentResolver resolver = context.getContentResolver();
            if (!observing) {
                stage = "subscribe";
                resolver.registerContentObserver(URI, false, observer);
                observing = true;
            }
            stage = "status";
            Bundle status = resolver.call(URI, "smallIconStatus", null, null);
            if (status == null) {
                retry(generation, "status-unavailable", null);
                return;
            }
            String id = status.getString("session", "");
            String target = status.getString("package", "");
            if (subscription.publish(generation, id, target)) {
                FocusHookDiagnostics.debug("small-icon capture subscribed=true "
                        + (id.isEmpty() || target.isEmpty() ? "session=idle" : "session=active package=" + target));
            }
        } catch (RuntimeException failure) {
            retry(generation, stage, failure);
        }
    }

    private void retry(int generation, String stage, RuntimeException failure) {
        int delay = subscription.nextDelay(generation);
        if (delay < 0) return;
        Log.w(TAG, "DIAG small-icon capture stage=" + stage
                + (delay == 0 ? " waiting-for-event" : " retryMs=" + delay), failure);
        if (delay > 0) handler.postDelayed(() -> {
            if (subscription.current(generation)) worker.execute(() -> refresh(generation));
        }, delay);
    }

    Selection forNotification(StatusBarNotification sbn, String packageName, Notification notification,
                              HookSettings settings) {
        Session session = subscription.active;
        if (session == null || sbn == null || !session.target.equals(packageName)
                || !packageName.equals(sbn.getPackageName())
                || !android.os.Process.myUserHandle().equals(sbn.getUser())) return null;
        return new Selection(session, sbn.getKey(), sbn.getPostTime(), notification.getSmallIcon(),
                settings.tintIslandIcon, FocusIconStyler.statusBarSizePx(context, settings.focusIconSizeDp));
    }

    String record(Selection selection, String source, HookSettings settings) {
        Icon icon = selection.icon;
        String identity = icon == null ? "missing" : icon.getType() == Icon.TYPE_RESOURCE
                ? icon.getResPackage() + ":" + icon.getResId() : Integer.toString(System.identityHashCode(icon));
        String key = selection.key + "|" + selection.postTime + "|" + identity
                + "|" + selection.tint + "|" + settings.focusIconPriority + "|" + source
                + "|" + settings.autoFallbackSmallIcon + "|" + settings.skipUnadaptedColorSmallIcon
                + "|" + selection.examined + "|" + selection.decision;
        return subscription.record(selection.session, key, sample -> worker.execute(() -> {
            FocusHookDiagnostics.debug("small-icon sample=" + sample + " stage=queued");
            if (!writeSample(selection, sample, source, settings)) subscription.failed(key, sample);
        }));
    }

    private boolean writeSample(Selection selection, String sample, String source, HookSettings settings) {
        if (subscription.active != selection.session) return false;
        String shape = "pixels=unavailable sampleStatus=unsupported-icon-type";
        byte[] png = null;
        Bitmap bitmap = null;
        try {
            Icon icon = selection.icon;
            if (icon != null && (icon.getType() == Icon.TYPE_RESOURCE || icon.getType() == Icon.TYPE_BITMAP
                    || icon.getType() == Icon.TYPE_ADAPTIVE_BITMAP || icon.getType() == Icon.TYPE_DATA)) {
                FocusIconStyler.SmallIconSample rendered = FocusIconStyler.renderSmallIcon(context, icon,
                        selection.renderSize);
                bitmap = rendered.bitmap;
                if (bitmap != null) {
                    shape = rendered.analyze().diagnostic() + " " + rendered.sourceDiagnostic;
                    ByteArrayOutputStream output = new ByteArrayOutputStream();
                    if (bitmap.compress(Bitmap.CompressFormat.PNG, 100, output) && output.size() <= MAX_PNG_BYTES) {
                        png = output.toByteArray();
                    } else {
                        shape += " pngStatus=encode-failed";
                    }
                } else {
                    shape = "pixels=unavailable " + rendered.sourceDiagnostic;
                }
            }
        } catch (RuntimeException failure) {
            shape = "pixels=load-failed";
            Log.w(TAG, "DIAG small-icon sample=" + sample + " render failed", failure);
        } finally {
            if (bitmap != null) bitmap.recycle();
        }
        String decision = "postTime=" + selection.postTime + " type="
                + (selection.icon == null ? "none" : selection.icon.getType()) + " " + shape
                + " tintRequested=" + selection.tint + " fallbackEnabled=" + settings.autoFallbackSmallIcon
                + " skipColorEnabled=" + settings.skipUnadaptedColorSmallIcon
                + " examined=" + selection.examined + " decision=" + selection.decision
                + " deferred=" + selection.decision.deferred
                + " downgraded=" + (selection.decision.deferred && !"notificationSmallIcon".equals(source))
                + " priority=" + settings.focusIconPriority + " selected=" + source;
        try {
            if (!trustedProvider()) {
                Log.w(TAG, "DIAG small-icon sample=" + sample + " provider missing or untrusted");
                return false;
            }
            ContentResolver resolver = context.getContentResolver();
            Bundle payload = new Bundle();
            payload.putString("session", selection.session.id);
            payload.putString("package", selection.session.target);
            payload.putString("sample", sample);
            payload.putLong("elapsed", selection.elapsed);
            payload.putString("decision", decision);
            if (png != null) payload.putByteArray("png", png);
            if (subscription.active != selection.session) return false;
            Bundle result = resolver.call(URI, "appendSmallIcon", null, payload);
            boolean stored = result != null && result.getBoolean("stored", false);
            FocusHookDiagnostics.debug("small-icon sample=" + sample + " stage=write png=" + (png != null)
                    + " stored=" + stored + (result == null ? " result=unavailable" : ""));
            return stored;
        } catch (RuntimeException failure) {
            Log.w(TAG, "DIAG small-icon sample=" + sample + " write failed", failure);
            return false;
        }
    }

    static final class Subscription {
        private static final int[] DELAYS_MS = {1000, 5000, 20000};
        private final Map<String, String> samples = new LinkedHashMap<>();
        private String sampleSession;
        private int attempts;
        private int generation, retries;
        volatile Session active;

        // 会话通知和重连事件立即作废旧选择，迟到的查询结果与延时任务不能恢复旧会话。
        synchronized int restart() {
            active = null;
            retries = 0;
            return ++generation;
        }

        synchronized boolean current(int token) { return token == generation; }

        synchronized int nextDelay(int token) {
            if (!current(token)) return -1;
            return retries < DELAYS_MS.length ? DELAYS_MS[retries++] : 0;
        }

        synchronized boolean publish(int token, String id, String target) {
            if (!current(token)) return false;
            active = id.isEmpty() || target.isEmpty() ? null : new Session(id, target);
            if (!id.equals(sampleSession)) {
                sampleSession = id;
                samples.clear();
                attempts = 0;
            }
            return true;
        }

        synchronized String record(Session session, String key, Consumer<String> enqueue) {
            if (active == null || active != session) return null;
            String existing = samples.get(key);
            if (existing != null || attempts >= MAX_ATTEMPTS) return existing;
            String sample = UUID.randomUUID().toString().replace("-", "");
            samples.put(key, sample);
            attempts++;
            enqueue.accept(sample);
            return sample;
        }

        synchronized void failed(String key, String sample) {
            // 仅释放这次失败的去重键，下一次选图可重试。总尝试数仍受会话上限约束。
            samples.remove(key, sample);
        }
    }

    static final class Session {
        final String id, target;

        Session(String id, String target) {
            this.id = id;
            this.target = target;
        }
    }

    static final class Selection {
        private final Session session;
        private final String key;
        private final long postTime;
        private final long elapsed = SystemClock.elapsedRealtimeNanos();
        private final Icon icon;
        private final boolean tint;
        private final int renderSize;
        boolean examined;
        FocusIconPixels.SmallIconDecision decision = FocusIconPixels.SmallIconDecision.KEEP;

        private Selection(Session session, String key, long postTime, Icon icon, boolean tint, int renderSize) {
            this.session = session;
            this.key = key;
            this.postTime = postTime;
            this.icon = icon;
            this.tint = tint;
            this.renderSize = renderSize;
        }
    }
}
