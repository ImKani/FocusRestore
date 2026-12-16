/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package com.hyperos3.focusrestore;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/** 持有双存储、迁移、保存代次和串行写入生命周期。 */
final class SettingsPersistence {
    private Boolean publishedCaptureEnabled;
    private static final String TAG = "HyperOS3FocusRestore";

    interface Completion {
        void finished(long generation, FocusRestoreSettings snapshot,
                boolean credentialSaved, boolean hookSaved, boolean skipped);
    }

    private final Activity activity;
    private final SettingsUi ui;
    private final BooleanSupplier resumed;
    private final Completion completion;
    private boolean closed;

    SettingsPersistence(Activity activity, SettingsUi ui, BooleanSupplier resumed, Completion completion) {
        this.activity = activity;
        this.ui = ui;
        this.resumed = resumed;
        this.completion = completion;
        preferences = activity.getSharedPreferences(FocusRestoreSettings.PREFS_NAME, Context.MODE_PRIVATE);
        hookPreferences = FocusRestoreSettings.hookPreferences(activity);
    }

    void initialize() {
        if (!prepareLegacySettingsMigration()) reconcileSettingsStores();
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

    void dismissMigration() {
        if (legacyMigrationDialog != null) legacyMigrationDialog.dismiss();
    }

    void close() {
        closed = true;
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
    private FocusRestoreSettings legacyMigration;
    private Dialog legacyMigrationDialog;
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

    private boolean prepareLegacySettingsMigration() {
        if (!userUnlocked()) return false;
        synchronized (STORE_WRITE_LOCK) {
            try {
                legacyMigration = LegacySettingsMigration.read(activity);
                if (legacyMigration == null) return false;
                if (LegacySettingsMigration.conflicts(legacyMigration, preferences)
                        || LegacySettingsMigration.conflicts(legacyMigration, hookPreferences)) {
                    if (BuildConfig.DEBUG) android.util.Log.i(TAG, "DIAG settings migration result=confirmation-required");
                    return false;
                }
                if (!applyLegacySettingsLocked()) legacyMigration = null;
                return true;
            } catch (java.io.IOException | RuntimeException failure) {
                android.util.Log.w(TAG, "settings migration read failed", failure);
                return false;
            }
        }
    }

    void confirmLegacySettingsMigration() {
        if (closed || activity.isFinishing() || !resumed.getAsBoolean()
                || legacyMigration == null || legacyMigrationDialog != null) return;
        final FocusRestoreSettings incoming = legacyMigration;
        final long expectedGeneration = settingsGeneration;
        final long expectedPersisted = persistedGeneration();
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(createLegacyMigrationDialogView(dialog, incoming, expectedGeneration, expectedPersisted));
        legacyMigrationDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (legacyMigrationDialog == dialog) legacyMigrationDialog = null;
        });
        Window window = dialog.getWindow();
        if (window != null) window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dialog.show();
        if (window != null) {
            window.setLayout((int) (activity.getResources().getDisplayMetrics().widthPixels * 0.86f),
                    WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    private View createLegacyMigrationDialogView(Dialog dialog, FocusRestoreSettings incoming,
            long expectedGeneration, long expectedPersisted) {
        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(ui.roundedBg(ui.COLOR_SURFACE_HIGH, 12));
        panel.setForceDarkAllowed(false);
        panel.setPadding(ui.dp(20), ui.dp(18), ui.dp(16), ui.dp(16));

        TextView title = ui.text("迁移 FocusRestore 旧版设置", 18, ui.COLOR_TEXT_PRIMARY);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        panel.addView(title, ui.matchWrap(ui.dp(8)));
        TextView message = ui.text("恢复旧设置会替换当前设置，已保存的规则会保留。永久忽略会保留当前设置并丢弃这份旧版快照。",
                14, ui.COLOR_TEXT_SECONDARY);
        message.setLineSpacing(0f, 1.15f);
        panel.addView(message, ui.matchWrap(ui.dp(12)));

        LinearLayout actions = new LinearLayout(activity);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        Button ignore = ui.actionButton("永久忽略", Color.TRANSPARENT, IslandRuleEditorUi.dangerColor());
        ignore.setPaddingRelative(ui.dp(4), 0, ui.dp(4), 0);
        ignore.setOnClickListener(view -> {
            dialog.dismiss();
            synchronized (STORE_WRITE_LOCK) {
                if (legacyMigration == incoming) removeLegacySnapshot();
            }
        });
        actions.addView(ignore, new LinearLayout.LayoutParams(-2, -2));
        actions.addView(new View(activity), new LinearLayout.LayoutParams(0, 0, 1f));
        Button later = ui.actionButton("稍后处理", Color.TRANSPARENT, ui.COLOR_TEXT_SECONDARY);
        later.setPaddingRelative(ui.dp(4), 0, ui.dp(4), 0);
        later.setOnClickListener(view -> dialog.dismiss());
        actions.addView(later, new LinearLayout.LayoutParams(-2, -2));
        Button restore = ui.actionButton("恢复旧设置", ui.COLOR_PRIMARY, Color.WHITE);
        restore.setPaddingRelative(ui.dp(8), 0, ui.dp(8), 0);
        restore.setOnClickListener(view -> {
            dialog.dismiss();
            boolean applied;
            synchronized (STORE_WRITE_LOCK) {
                // 对话框打开期间，已排队的 UI 保存或恢复也可能推进代次。
                if (legacyMigration != incoming || settingsGeneration != expectedGeneration
                        || persistedGeneration() != expectedPersisted) {
                    ui.showFeedback("设置已有变化，请重新确认迁移");
                    activity.getWindow().getDecorView().post(this::confirmLegacySettingsMigration);
                    return;
                }
                applied = applyLegacySettingsLocked();
            }
            if (applied) activity.recreate();
            else ui.showFeedback("旧设置保存未完成，下次打开时可重试");
        });
        LinearLayout.LayoutParams restoreParams = new LinearLayout.LayoutParams(-2, -2);
        restoreParams.setMarginStart(ui.dp(8));
        actions.addView(restore, restoreParams);
        panel.addView(actions, ui.matchWrap(0));

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(panel);
        return scroll;
    }

    private boolean applyLegacySettingsLocked() {
        long generation = nextSettingsGenerationLocked();
        boolean credentialSaved = saveSnapshotToStore(legacyMigration, preferences, generation, "credential");
        boolean deviceSaved = saveSnapshotToStore(legacyMigration, hookPreferences, generation, "deviceProtected");
        if (BuildConfig.DEBUG || !credentialSaved || !deviceSaved) {
            android.util.Log.i(TAG, "DIAG settings migration stage=save generation=" + generation
                    + " credential=" + credentialSaved + " deviceProtected=" + deviceSaved);
        }
        if (!credentialSaved || !deviceSaved) return false;
        settingsGeneration = generation;
        publishCaptureConfiguration(legacyMigration);
        removeLegacySnapshot();
        return true;
    }

    private void removeLegacySnapshot() {
        try {
            LegacySettingsMigration.discard(activity);
            legacyMigration = null;
        } catch (java.io.IOException | RuntimeException failure) {
            android.util.Log.w(TAG, "settings migration snapshot cleanup failed", failure);
            ui.showFeedback("迁移文件清理失败，下次打开时可重试");
        }
    }

    private void reconcileSettingsStores() {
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
