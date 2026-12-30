/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 持有双存储、保存代次和串行写入生命周期。 */
final class SettingsPersistence {
    private Boolean publishedCaptureEnabled;
    private static final String TAG = FocusHookDiagnostics.TAG;

    interface Completion {
        void finished(long generation, FocusRestoreSettings snapshot,
                boolean credentialSaved, boolean hookSaved, boolean skipped);
    }

    private final Activity activity;
    private final Completion completion;

    SettingsPersistence(Activity activity, Completion completion) {
        this.activity = activity;
        this.completion = completion;
        preferences = activity.getSharedPreferences(FocusRestoreSettings.PREFS_NAME, Context.MODE_PRIVATE);
        hookPreferences = FocusRestoreSettings.hookPreferences(activity);
    }

    FocusRestoreSettings load() {
        return FocusRestoreSettings.fromPreferences(preferences);
    }

    FocusRestoreSettings.PreferenceReader hookSnapshot() {
        return new FocusRestoreSettings.PreferenceReader(hookPreferences);
    }

    int detectedSystemVersion() {
        return detectedSystemVersion;
    }

    long generation() {
        return settingsGeneration;
    }

    void saveState(Bundle outState) {
        synchronized (saveLock) {
            outState.putBoolean("m3.savePending", saveWorkerRunning || queuedSettings != null);
        }
        // 页面恢复时按持久化代次拒绝重放旧设置。
        outState.putLong("m3.generation", settingsGeneration);
    }

    boolean isLatestWrite(long generation) {
        synchronized (saveLock) {
            return generation == settingsGeneration && queuedSettings == null;
        }
    }

    void executeRead(Runnable task) {
        saveExecutor.execute(task);
    }

    void enqueueNoticeWrite(Runnable task) {
        Future<?> write = saveExecutor.submit(task);
        synchronized (saveLock) {
            // 与设置保存共用队列，离开页面时沿用有限等待。
            saveFuture = write;
        }
    }

    void close() {
        // 已确认的设置提交继续排空；文件 IO 的取消不撤销已经接受的设置保存。
        saveExecutor.shutdown();
    }

    void awaitPendingWrite() {
        Future<?> pendingSave;
        synchronized (saveLock) {
            pendingSave = saveFuture;
        }
        if (pendingSave != null && !pendingSave.isDone()) {
            try {
                pendingSave.get(1500L, TimeUnit.MILLISECONDS);
            } catch (TimeoutException timeout) {
                android.util.Log.w(TAG, "settings save still pending after onStop timeout", timeout);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                android.util.Log.w(TAG, "settings save wait interrupted", interrupted);
            } catch (Exception failure) {
                android.util.Log.e(TAG, "settings save wait failed", failure);
            }
        }
    }

    private static final Object STORE_WRITE_LOCK = new Object();
    private static long lastAllocatedGeneration;
    private final SharedPreferences preferences;
    private final SharedPreferences hookPreferences;
    private final Object saveLock = new Object();

    private final ExecutorService saveExecutor = Executors.newSingleThreadExecutor(command -> {
        Thread thread = new Thread(command, TAG + "-save");
        thread.setDaemon(true);
        return thread;
    });

    private FocusRestoreSettings queuedSettings;
    private long queuedSettingsGeneration;
    private volatile long settingsGeneration;
    private boolean saveWorkerRunning;
    private Future<?> saveFuture;
    private int detectedSystemVersion = -1;

    void initialize() {
        synchronized (STORE_WRITE_LOCK) {
            long credentialGeneration = FocusRestoreSettings.generation(preferences);
            long hookGeneration = FocusRestoreSettings.generation(hookPreferences);
            settingsGeneration = Math.max(credentialGeneration, hookGeneration);
            if (!FocusRestoreSettings.hasHookSettings(hookPreferences)) {
                FocusRestoreSettings initial = FocusRestoreSettings.fromPreferences(preferences);
                // 只在两份存储都没有用户设置时探测；旧配置缺模式键也保留原 OS3 语义。
                // 但"两份都读成空"也可能是用户尚未解锁时的瞬时状态（凭据存储此时不可读），
                // 真机 0.37.1 日志已出现：同一进程先 provider ready=false，随后 settings initialized
                // 把默认值写进两份存储。未解锁时一律不初始化，避免默认值覆盖真实配置。
                if (!userUnlocked()) {
                    android.util.Log.i(TAG, "settings init deferred: user locked; keeping stored settings");
                    return;
                }
                if (preferences.getAll().isEmpty() && hookPreferences.getAll().isEmpty()) {
                    detectedSystemVersion = InitialHookMode.detect();
                    int initialMode = detectedSystemVersion == 0
                            ? FocusRestoreSettings.DEFAULT_HOOK_MODE : detectedSystemVersion;
                    initial = FocusRestoreSettings.edit(initial).hookMode(initialMode).build();
                    android.util.Log.i(TAG, "initial HyperOS version=" + detectedSystemVersion
                            + " configuredMode=OS" + initialMode);
                }
                settingsGeneration = nextSettingsGenerationLocked();
                boolean credentialSaved = initial.save(preferences, settingsGeneration);
                boolean hookSaved = initial.save(hookPreferences, settingsGeneration);
                if (credentialSaved && hookSaved) publishCaptureConfiguration(initial);
                android.util.Log.i(TAG, "settings initialized generation=" + settingsGeneration
                        + " credential=" + credentialSaved + " deviceProtected=" + hookSaved
                        + " " + initial.describe());
                return;
            }
            if (credentialGeneration == hookGeneration && credentialGeneration > 0L) return;
            FocusRestoreSettings newest = hookGeneration > credentialGeneration
                    ? FocusRestoreSettings.fromPreferences(hookPreferences)
                    : FocusRestoreSettings.fromPreferences(preferences);
            settingsGeneration = nextSettingsGenerationLocked();
            boolean credentialSaved = newest.save(preferences, settingsGeneration);
            boolean hookSaved = newest.save(hookPreferences, settingsGeneration);
            if (credentialSaved && hookSaved) publishCaptureConfiguration(newest);
            android.util.Log.i(TAG, "settings reconciled generation=" + settingsGeneration
                    + " source=" + (hookGeneration > credentialGeneration
                    ? "deviceProtected" : "credential")
                    + " credential=" + credentialSaved + " deviceProtected=" + hookSaved
                    + " " + newest.describe());
        }
    }

    /**
     * 用户是否已解锁。未解锁时凭据存储不可读，两份存储都可能读成空，
     * 此时任何"两库都空即视为首次安装"的判断都不成立。
     */
    private boolean userUnlocked() {
        try {
            android.os.UserManager users =
                    (android.os.UserManager) activity.getSystemService(android.content.Context.USER_SERVICE);
            return users == null || users.isUserUnlocked();
        } catch (Throwable unsupported) {
            // 查询失败时按已解锁处理，保持原有行为，不因新增守卫改变旧 ROM 的初始化。
            return true;
        }
    }

    private long nextSettingsGenerationLocked() {
        long persisted = Math.max(FocusRestoreSettings.generation(preferences),
                FocusRestoreSettings.generation(hookPreferences));
        long floor = Math.max(Math.max(lastAllocatedGeneration, settingsGeneration),
                Math.max(persisted, System.currentTimeMillis()));
        lastAllocatedGeneration = floor == Long.MAX_VALUE ? Long.MAX_VALUE : floor + 1L;
        return lastAllocatedGeneration;
    }

    long persistedGeneration() {
        return Math.max(FocusRestoreSettings.generation(preferences),
                FocusRestoreSettings.generation(hookPreferences));
    }

    /**
     * True when the saved activity snapshot predates the last committed settings write, which means
     * the snapshot is history and must not be replayed over the store.
     */
    boolean isSnapshottedAfterStore(Bundle state) {
        return FocusRestoreSettings.snapshotIsStale(
                state.getLong("m3.generation", -1L), persistedGeneration());
    }

    /**
     * Replays a save that the previous process never finished. A snapshot whose generation is
     * already committed has nothing to replay, so it is deliberately skipped.
     */
    void resumeInterruptedSave(Bundle state, Runnable saveSettings) {
        if (!state.getBoolean("m3.savePending", false)) return;
        long snapshotGeneration = state.getLong("m3.generation", -1L);
        long persisted = persistedGeneration();
        if (!FocusRestoreSettings.snapshotNeedsReplay(snapshotGeneration, persisted)) {
            android.util.Log.i(TAG, "restored snapshot needs no save snapshotGeneration="
                    + snapshotGeneration + " persistedGeneration=" + persisted);
            return;
        }
        android.util.Log.i(TAG, "replaying interrupted save snapshotGeneration="
                + snapshotGeneration + " persistedGeneration=" + persisted);
        saveSettings.run();
    }

    long queueSettingsSave(FocusRestoreSettings snapshot) {
        long generation;
        synchronized (STORE_WRITE_LOCK) {
            generation = settingsGeneration = nextSettingsGenerationLocked();
        }
        synchronized (saveLock) {
            queuedSettings = snapshot;
            queuedSettingsGeneration = generation;
            if (saveWorkerRunning) return generation;
            saveWorkerRunning = true;
        }
        android.util.Log.i(TAG, "settings save queued generation=" + generation + " "
                + snapshot.describe());
        Future<?> future = saveExecutor.submit(this::drainSettingsSaves);
        synchronized (saveLock) {
            saveFuture = future;
        }
        return generation;
    }

    private void drainSettingsSaves() {
        while (true) {
            FocusRestoreSettings snapshot;
            long generation;
            synchronized (saveLock) {
                snapshot = queuedSettings;
                generation = queuedSettingsGeneration;
                queuedSettings = null;
                if (snapshot == null) {
                    saveWorkerRunning = false;
                    return;
                }
            }
            boolean credentialSaved;
            boolean hookSaved;
            boolean stale;
            synchronized (STORE_WRITE_LOCK) {
                long persisted = Math.max(FocusRestoreSettings.generation(preferences),
                        FocusRestoreSettings.generation(hookPreferences));
                stale = persisted > generation;
                if (stale) {
                    credentialSaved = false;
                    hookSaved = false;
                } else {
                    credentialSaved = saveSnapshotToStore(snapshot, preferences, generation, "credential");
                    hookSaved = saveSnapshotToStore(snapshot, hookPreferences, generation, "deviceProtected");
                    if (credentialSaved && hookSaved) publishCaptureConfiguration(snapshot);
                }
            }
            android.util.Log.i(TAG, "settings saved generation=" + generation
                    + " stale=" + stale + " credential=" + credentialSaved
                    + " deviceProtected=" + hookSaved + " " + snapshot.describe());
            activity.runOnUiThread(() -> completion.finished(
                    generation, snapshot, credentialSaved, hookSaved, stale));
        }
    }

    private boolean saveSnapshotToStore(FocusRestoreSettings snapshot, SharedPreferences store,
            long generation, String storage) {
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                if (snapshot.save(store, generation)) return true;
            } catch (RuntimeException failure) {
                android.util.Log.e(TAG, "settings commit failed storage=" + storage
                        + " generation=" + generation + " attempt=" + attempt, failure);
            }
        }
        return false;
    }

    private void publishCaptureConfiguration(FocusRestoreSettings snapshot) {
        boolean enabled = snapshot.islandCompat && snapshot.islandCaptureEnabled;
        if (Boolean.valueOf(enabled).equals(publishedCaptureEnabled)) return;
        // 两库同代保存后再通知，SystemUI 只重读捕获所需的两列。
        try {
            activity.getContentResolver().notifyChange(SettingsProvider.CAPTURE_CONFIGURATION_URI, null, 0);
            publishedCaptureEnabled = enabled;
        } catch (RuntimeException unavailable) {
            android.util.Log.w(TAG, "capture configuration notification failed", unavailable);
        }
    }
}
