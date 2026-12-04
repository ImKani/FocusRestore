/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */
package com.hyperos3.focusrestore;

import android.content.ContentResolver;
import android.app.Notification;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 对接同作者签名的 XiaoAiWindowProbe 0.5.0 CaptureProvider 私有诊断协议。 */
final class SmallIconCapture {
    private static final String TAG = "HyperOS3FocusRestore";
    private static final String PROBE_PACKAGE = "com.hyperos3.xiaoaiwindowprobe";
    private static final Uri URI = Uri.parse("content://com.hyperos3.xiaoaiwindowprobe.capture/small-icons");
    private static final int MAX_SAMPLES = 24;
    private static final int MAX_PNG_BYTES = 300 * 1024;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<String, String> samples = new LinkedHashMap<>();
    private final Context context;
    private volatile Session active;
    private String sampleSession;

    SmallIconCapture(Context context, Handler handler) {
        this.context = context;
        worker.execute(() -> {
            try {
                if (!trustedProvider()) return;
                context.getContentResolver().registerContentObserver(URI, false, new ContentObserver(handler) {
                    @Override public void onChange(boolean selfChange) { worker.execute(SmallIconCapture.this::refresh); }
                });
                refresh();
            } catch (RuntimeException failure) {
                Log.w(TAG, "DIAG small-icon capture subscription failed", failure);
            }
        });
    }

    private boolean trustedProvider() {
        PackageManager manager = context.getPackageManager();
        ProviderInfo provider = manager.resolveContentProvider(URI.getAuthority(), 0);
        return provider != null && PROBE_PACKAGE.equals(provider.packageName)
                && manager.checkSignatures(BuildConfig.APPLICATION_ID, PROBE_PACKAGE) == PackageManager.SIGNATURE_MATCH;
    }

    private void refresh() {
        try {
            if (!trustedProvider()) {
                active = null;
                return;
            }
            Bundle status = context.getContentResolver().call(URI, "smallIconStatus", null, null);
            String session = status == null ? null : status.getString("session");
            String target = status == null ? null : status.getString("package");
            Session previous = active;
            if (session == null || target == null) {
                active = null;
            } else if (previous == null || !previous.id.equals(session) || !previous.target.equals(target)) {
                active = new Session(session, target);
            }
        } catch (IllegalArgumentException unavailable) {
            // 旧探针不识别图标协议，原日志抓取仍可使用。
            active = null;
        } catch (RuntimeException failure) {
            active = null;
            Log.w(TAG, "DIAG small-icon capture status failed", failure);
        }
    }

    Selection forNotification(StatusBarNotification sbn, String packageName, Notification notification,
                              HookSettings settings) {
        Session session = active;
        if (session == null || sbn == null || !session.target.equals(packageName)
                || !packageName.equals(sbn.getPackageName())
                || !android.os.Process.myUserHandle().equals(sbn.getUser())) return null;
        return new Selection(session, sbn.getKey(), sbn.getPostTime(), notification.getSmallIcon(),
                settings.tintIslandIcon, FocusIconStyler.statusBarSizePx(context, settings.focusIconSizeDp));
    }

    synchronized String record(Selection selection, String source, HookSettings settings) {
        Session current = active;
        if (current == null || !current.id.equals(selection.session.id)) return null;
        if (!current.id.equals(sampleSession)) {
            sampleSession = current.id;
            samples.clear();
        }
        Icon icon = selection.icon;
        String identity = icon == null ? "missing" : icon.getType() == Icon.TYPE_RESOURCE
                ? icon.getResPackage() + ":" + icon.getResId() : Integer.toString(System.identityHashCode(icon));
        String key = selection.key + "|" + selection.postTime + "|" + identity
                + "|" + selection.tint + "|" + settings.focusIconPriority + "|" + source
                + "|" + settings.autoFallbackSmallIcon + "|" + settings.skipUnadaptedColorSmallIcon
                + "|" + selection.examined + "|" + selection.decision;
        String existing = samples.get(key);
        if (existing != null || samples.size() >= MAX_SAMPLES) return existing;
        String sample = UUID.randomUUID().toString().replace("-", "");
        samples.put(key, sample);
        worker.execute(() -> writeSample(selection, sample, source, settings));
        return sample;
    }

    private void writeSample(Selection selection, String sample, String source, HookSettings settings) {
        Session current = active;
        if (current == null || !current.id.equals(selection.session.id)) return;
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
            if (!trustedProvider()) return;
            ContentResolver resolver = context.getContentResolver();
            Bundle payload = new Bundle();
            payload.putString("session", selection.session.id);
            payload.putString("package", selection.session.target);
            payload.putString("sample", sample);
            payload.putLong("elapsed", selection.elapsed);
            payload.putString("decision", decision);
            if (png != null) payload.putByteArray("png", png);
            resolver.call(URI, "appendSmallIcon", null, payload);
        } catch (RuntimeException failure) {
            Log.w(TAG, "DIAG small-icon sample=" + sample + " write failed", failure);
        }
    }

    private static final class Session {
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
