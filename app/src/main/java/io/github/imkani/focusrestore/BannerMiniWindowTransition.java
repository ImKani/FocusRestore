/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Parcel;
import android.os.Parcelable;
import android.os.Process;
import android.util.Log;
import android.view.SurfaceControl;
import android.view.animation.PathInterpolator;

import java.util.List;

/** 单次下拉的小窗入场。AOSP Binder 合同和 Xiaomi 起止矩形来源见 os4-dynamic-island-banner。 */
final class BannerMiniWindowTransition extends Binder {
    interface Source {
        Rect bounds();
        boolean isVisible();
        void progress(float contentAlpha);
        void finish(String reason);
    }

    private static final String TAG = "FocusRestoreMiniWindow";
    private static final String DESCRIPTOR = "android.window.IRemoteTransition";
    private static final int TRANSIT_OPEN = 1;
    private static final int TRANSIT_TO_FRONT = 3;
    private static final long START_TIMEOUT_MS = 1000L;
    private static final long DURATION_MS = 440L;
    private final Handler main;
    private final String targetPackage;
    private final int userId;
    private final Rect from;
    private final int startCode;
    private final int mergeCode;
    private final int consumedCode;
    private final Parcelable.Creator<?> infoCreator;
    private final Class<?> callbackStub;
    private Source source;
    private ValueAnimator motion;
    private IBinder activeToken;
    private boolean consumed;
    private final Runnable timeout = () -> finishSource("runner-timeout");

    BannerMiniWindowTransition(Handler main, String targetPackage, int userId, Source source) throws Exception {
        this.main = main;
        this.targetPackage = targetPackage;
        this.userId = userId;
        this.source = source;
        from = source.bounds();
        if (from.isEmpty()) throw new IllegalArgumentException("empty banner bounds");
        Class<?> stub = Class.forName(DESCRIPTOR + "$Stub");
        startCode = (Integer) FocusReflection.getStaticObjectField(stub, "TRANSACTION_startAnimation");
        mergeCode = (Integer) FocusReflection.getStaticObjectField(stub, "TRANSACTION_mergeAnimation");
        Object consumed = FocusReflection.getStaticObjectField(stub, "TRANSACTION_onTransitionConsumed");
        consumedCode = consumed instanceof Integer ? (Integer) consumed : -1;
        infoCreator = (Parcelable.Creator<?>) FocusReflection.getStaticObjectField(
                Class.forName("android.window.TransitionInfo"), "CREATOR");
        callbackStub = Class.forName("android.window.IRemoteTransitionFinishedCallback$Stub");
        if (infoCreator == null || startCode <= 0) throw new IllegalStateException("missing transition Binder contract");
        attachInterface(null, DESCRIPTOR);
    }

    void attachTo(ActivityOptions options) throws Exception {
        Object shellInterface = FocusReflection.callStaticMethod(Class.forName(DESCRIPTOR + "$Stub"), "asInterface", this);
        Object remote = FocusReflection.newInstance(Class.forName("android.window.RemoteTransition"), shellInterface);
        FocusReflection.callMethod(remote, "setDebugName", "FocusRestoreMiniWindow");
        FocusReflection.callMethod(options, "setRemoteTransition", remote);
    }

    void awaitStart() { main.postDelayed(timeout, START_TIMEOUT_MS); }

    @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
            throws android.os.RemoteException {
        if (code != startCode && code != mergeCode && code != consumedCode) {
            return super.onTransact(code, data, reply, flags);
        }
        if (Binder.getCallingUid() != Process.myUid()) return false;
        data.enforceInterface(DESCRIPTOR);
        // 独立的单任务入场不接手随后到来的其他转场。
        if (code == mergeCode) return true;
        IBinder token = data.readStrongBinder();
        if (code == startCode) {
            Object info = data.readTypedObject(infoCreator);
            SurfaceControl.Transaction initial = data.readTypedObject(SurfaceControl.Transaction.CREATOR);
            IBinder callback = data.readStrongBinder();
            main.post(() -> start(token, info, initial, callback));
        } else {
            main.post(() -> {
                if (activeToken != null && !activeToken.equals(token)) return;
                consumed = true;
                finishSource("runner-consumed");
                if (motion != null) motion.cancel();
            });
        }
        return true;
    }

    private void start(IBinder token, Object info, SurfaceControl.Transaction initial, IBinder callback) {
        main.removeCallbacks(timeout);
        if (source == null || !source.isVisible() || motion != null) {
            complete(initial, callback, "source-unavailable");
            return;
        }
        Target target;
        try { target = findTarget(info); }
        catch (Throwable failure) {
            Log.w(TAG, "resolve freeform task", failure);
            complete(initial, callback, "target-unavailable");
            return;
        }
        if (target == null || initial == null || callback == null) {
            complete(initial, callback, "target-unavailable");
            return;
        }
        try (SurfaceControl.Transaction firstFrame = new SurfaceControl.Transaction()) {
            writeFrame(firstFrame, target, 0f);
            initial.merge(firstFrame);
            initial.apply();
        } catch (Throwable failure) {
            Log.w(TAG, "prepare freeform animation", failure);
            complete(initial, callback, "prepare-failed");
            return;
        }
        initial.close();
        activeToken = token;
        Log.i(TAG, "runner start taskId=" + target.taskId + " from=" + from + " to=" + target.end);
        SurfaceControl.Transaction frames = new SurfaceControl.Transaction();
        ValueAnimator animation = ValueAnimator.ofFloat(0f, 1f);
        motion = animation;
        animation.setDuration(DURATION_MS);
        animation.setInterpolator(new PathInterpolator(0.2f, 0.9f, 0.3f, 1f));
        animation.addUpdateListener(value -> {
            if (source == null || !source.isVisible() || !target.leash.isValid()) {
                value.cancel();
                return;
            }
            try {
                float progress = value.getAnimatedFraction();
                writeFrame(frames, target, progress);
                frames.apply();
                source.progress(1f - Math.min(1f, progress * 1.6f));
            } catch (Throwable failure) {
                Log.w(TAG, "apply freeform frame", failure);
                value.cancel();
            }
        });
        animation.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override public void onAnimationCancel(Animator animator) { cancelled = true; }

            @Override public void onAnimationEnd(Animator animator) {
                if (motion != animator) return;
                motion = null;
                activeToken = null;
                if (source != null && target.leash.isValid()) {
                    try {
                        writeFrame(frames, target, 1f);
                        frames.apply();
                    } catch (Throwable failure) { Log.w(TAG, "restore final freeform frame", failure); }
                }
                frames.close();
                if (!consumed) complete(null, callback, cancelled ? "runner-cancelled" : "runner-finished");
            }
        });
        animation.start();
    }

    private Target findTarget(Object info) {
        Object value = FocusReflection.callMethod(info, "getChanges");
        if (!(value instanceof List)) return null;
        for (Object change : (List<?>) value) {
            Object mode = FocusReflection.callMethod(change, "getMode");
            if (!Integer.valueOf(TRANSIT_OPEN).equals(mode)
                    && !Integer.valueOf(TRANSIT_TO_FRONT).equals(mode)) continue;
            if (FocusReflection.callMethod(change, "getParent") != null) continue;
            Object task = FocusReflection.callMethod(change, "getTaskInfo");
            if (!(task instanceof ActivityManager.RunningTaskInfo)) continue;
            ActivityManager.RunningTaskInfo running = (ActivityManager.RunningTaskInfo) task;
            if (running.topActivity == null || !targetPackage.equals(running.topActivity.getPackageName())
                    || !Integer.valueOf(userId).equals(FocusReflection.getObjectField(running, "userId"))
                    || !Integer.valueOf(0).equals(FocusReflection.getObjectField(running, "displayId"))) continue;
            Object configuration = FocusReflection.getObjectField(running, "configuration");
            Object window = FocusReflection.getObjectField(configuration, "windowConfiguration");
            if (!Integer.valueOf(5).equals(FocusReflection.callMethod(window, "getWindowingMode"))) continue;
            Object stack = FocusReflection.getObjectField(running, "miuiFreeFormStackInfo");
            Object scale = FocusReflection.getObjectField(stack, "freeFormScale");
            Object raw = FocusReflection.callMethod(change, "getEndAbsBounds");
            Object rootIndex = FocusReflection.callMethod(info, "findRootIndex", 0);
            if (!(rootIndex instanceof Integer) || (Integer) rootIndex < 0) return null;
            Object root = FocusReflection.callMethod(info, "getRoot", rootIndex);
            Object offset = FocusReflection.callMethod(root, "getOffset");
            Object leash = FocusReflection.callMethod(change, "getLeash");
            if (!(scale instanceof Float) || !(raw instanceof Rect) || !(offset instanceof Point)
                    || !(leash instanceof SurfaceControl)) return null;
            Rect full = (Rect) raw;
            float factor = (Float) scale;
            if (full.isEmpty() || !(factor > 0f && factor <= 1f) || !((SurfaceControl) leash).isValid()) return null;
            return new Target((SurfaceControl) leash, running.taskId, full, (Point) offset, factor);
        }
        return null;
    }

    private void writeFrame(SurfaceControl.Transaction transaction, Target target, float progress) {
        if (Build.VERSION.SDK_INT < 33) throw new IllegalStateException("surface transform unavailable");
        float width = from.width() + (target.end.width() - from.width()) * progress;
        float height = from.height() + (target.end.height() - from.height()) * progress;
        float x = from.left + (target.end.left - from.left) * progress - target.rootOffset.x;
        float y = from.top + (target.end.top - from.top) * progress - target.rootOffset.y;
        transaction.setVisibility(target.leash, true).setCrop(target.leash, target.crop)
                .setPosition(target.leash, x, y).setScale(target.leash,
                        width / target.crop.width(), height / target.crop.height())
                .setAlpha(target.leash, Math.min(1f, progress * 1.75f));
    }

    private void complete(SurfaceControl.Transaction initial, IBinder callback, String reason) {
        try {
            if (initial != null) initial.apply();
        } catch (Throwable failure) { Log.w(TAG, "apply original transition", failure); }
        finally {
            if (initial != null) initial.close();
            try {
                if (callback != null) {
                    Object finish = FocusReflection.callStaticMethod(callbackStub, "asInterface", callback);
                    FocusReflection.callMethod(finish, "onTransitionFinished", null, null);
                }
            } catch (Throwable failure) { Log.w(TAG, "notify Shell transition finished", failure); }
            finishSource(reason);
        }
    }

    private void finishSource(String reason) {
        main.removeCallbacks(timeout);
        Source previous = source;
        source = null;
        Log.i(TAG, reason);
        if (previous != null) previous.finish(reason);
    }

    private static final class Target {
        final SurfaceControl leash;
        final int taskId;
        final Rect end;
        final Rect crop;
        final Point rootOffset;

        Target(SurfaceControl leash, int taskId, Rect full, Point rootOffset, float scale) {
            this.leash = leash;
            this.taskId = taskId;
            end = new Rect(full.left, full.top, full.left + Math.round(full.width() * scale),
                    full.top + Math.round(full.height() * scale));
            crop = new Rect(0, 0, full.width(), full.height());
            this.rootOffset = rootOffset;
        }
    }
}
