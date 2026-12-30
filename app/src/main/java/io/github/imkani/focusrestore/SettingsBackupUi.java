/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.app.Activity;
import android.app.Dialog;
import android.content.ContentResolver;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.Supplier;

/** 持有系统文档选择、备份读写、恢复确认和规则发布生命周期。 */
final class SettingsBackupUi {
    private static final String TAG = FocusHookDiagnostics.TAG;
    private final Activity activity;
    private final SettingsUi ui;
    private final SettingsNavigation navigation;
    private final SettingsPersistence persistence;
    private final SettingsModal modal;
    private final PackageMigrationNotice migration;
    private final Runnable captureInputs;
    private final Supplier<FocusRestoreSettings> exportSnapshot;
    private final Runnable clearControls;
    private final Consumer<FocusRestoreSettings> applySnapshot;
    private final BooleanSupplier islandEnabled;
    private final LongConsumer onAuthorizedRevision;
    private final BooleanSupplier destroyed;
    private final BooleanSupplier resumed;

    SettingsBackupUi(Activity activity, SettingsUi ui, SettingsNavigation navigation,
            SettingsPersistence persistence, SettingsModal modal, PackageMigrationNotice migration, Runnable captureInputs,
            Supplier<FocusRestoreSettings> exportSnapshot,
            Runnable clearControls, Consumer<FocusRestoreSettings> applySnapshot,
            BooleanSupplier islandEnabled, BooleanSupplier destroyed, BooleanSupplier resumed,
            LongConsumer onAuthorizedRevision) {
        this.activity = activity;
        this.ui = ui;
        this.navigation = navigation;
        this.persistence = persistence;
        this.modal = modal;
        this.migration = migration;
        this.captureInputs = captureInputs;
        this.exportSnapshot = exportSnapshot;
        this.clearControls = clearControls;
        this.applySnapshot = applySnapshot;
        this.islandEnabled = islandEnabled;
        this.destroyed = destroyed;
        this.resumed = resumed;
        this.onAuthorizedRevision = onAuthorizedRevision;
    }

    void setResumed(boolean resumed) {
        restore.setResumed(resumed);
    }

    boolean savingImport() {
        return importSaveGeneration >= 0L;
    }

    void invalidatePublication() {
        restore.destroy();
    }

    private static final int REQUEST_IMPORT_SETTINGS = 4101;
    private static final int REQUEST_EXPORT_SETTINGS = 4102;
    private static final long BACKUP_IO_TIMEOUT_MS = 60_000L;

    private final ExecutorService backupExecutor = Executors.newSingleThreadExecutor(command -> {
        Thread thread = new Thread(command, TAG + "-backup");
        thread.setDaemon(true);
        return thread;
    });

    private final Handler backupHandler = new Handler(Looper.getMainLooper());
    private final Object backupStreamLock = new Object();
    private volatile long backupOperation;
    private Future<?> backupFuture;
    private CancellationSignal backupCancellation;
    private Closeable backupStream;
    private Runnable backupTimeout;
    private boolean backupBusy;
    private boolean backupImporting;
    private boolean archiveImporting;
    private int backupRequestCode;
    private long importSaveGeneration = -1L;
    private FocusRestoreSettings importCandidate;
    private IslandRuleRepository.PendingReplacement importRules;
    private final SettingsRestoreCoordinator restore = new SettingsRestoreCoordinator();
    private SettingsRestoreCoordinator.Token restoreToken;
    private Dialog importDialog;
    private Button importSettingsButton;
    private Button exportSettingsButton;
    private Button cancelBackupButton;
    private TextView backupStatus;
    private String backupStatusText = "ZIP 恢复会替换当前设置和规则。";

    private void chooseBackupDocument(boolean importing) {
        if (backupBusy || destroyed.getAsBoolean()) return;
        backupBusy = true;
        restoreToken = null;
        backupImporting = importing;
        backupRequestCode = importing ? REQUEST_IMPORT_SETTINGS : REQUEST_EXPORT_SETTINGS;
        backupStatusText = importing ? "请选择要导入的备份压缩包。" : "请选择备份压缩包保存位置。";
        updateBackupControls();
        Intent intent = new Intent(importing ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        if (importing) {
            // 文档提供方可能把 ZIP 标为压缩包或二进制；格式由完整校验决定，不依赖 MIME。
            intent.setType("*/*");
        } else {
            intent.setType("application/zip");
            intent.putExtra(Intent.EXTRA_TITLE, SettingsArchiveCodec.defaultFileName(System.currentTimeMillis()));
        }
        try {
            activity.startActivityForResult(intent, backupRequestCode);
        } catch (RuntimeException failure) {
            android.util.Log.e(TAG, "backup document picker unavailable", failure);
            finishBackup("无法打开系统文件选择器，请检查可用的文档应用。", true);
        }
    }

    private void startBackupIo(Uri uri, FocusRestoreSettings exported) {
        final long operation = ++backupOperation;
        final boolean importing = backupImporting;
        final CancellationSignal cancellation = new CancellationSignal();
        backupCancellation = cancellation;
        backupStatusText = importing ? "正在读取并校验备份压缩包…" : "正在导出备份压缩包…";
        updateBackupControls();
        backupTimeout = () -> {
            if (!backupIsCurrent(operation)) return;
            cancelBackupIo();
            finishBackup(importing ? "读取备份超时，当前设置和规则未修改。" : "导出备份超时，文件可能不完整。", true);
        };
        backupHandler.postDelayed(backupTimeout, BACKUP_IO_TIMEOUT_MS);
        ContentResolver resolver = activity.getApplicationContext().getContentResolver();
        backupFuture = backupExecutor.submit(() -> {
            try {
                if (importing) {
                    SettingsArchiveCodec.Decoded decoded = readBackupDocument(resolver, uri, cancellation, operation);
                    final IslandRuleRepository.PendingReplacement replacement = decoded.rules == null ? null
                            : IslandRuleImportUi.repository(activity.getApplicationContext()).prepareReplaceAll(
                                    new ByteArrayInputStream(decoded.rules), IslandRuleImportUi.environment(activity.getApplicationContext()));
                    activity.runOnUiThread(() -> {
                        if (!backupIsCurrent(operation)) {
                            closeArchiveRules(replacement);
                            return;
                        }
                        clearBackupTimeout();
                        importCandidate = decoded.settings;
                        importRules = replacement;
                        backupStatusText = replacement != null
                                ? "配置与规则校验通过，等待确认替换。"
                                : "配置校验通过，等待确认覆盖。";
                        updateBackupControls();
                        if (resumed.getAsBoolean()) confirmSettingsImport();
                    });
                } else {
                    byte[] rules = exportRulePackForBackup();
                    byte[] encoded = SettingsArchiveCodec.encode(exported, rules);
                    writeBackupDocument(resolver, uri, cancellation, operation, encoded);
                    activity.runOnUiThread(() -> {
                        if (backupIsCurrent(operation)) finishBackup("备份压缩包已导出。", true);
                    });
                }
            } catch (IOException | RuntimeException failure) {
                if (Thread.currentThread().isInterrupted() || cancellation.isCanceled()) return;
                android.util.Log.e(TAG, importing ? "backup import read/validate failed" : "backup export write failed", failure);
                String reason = failure instanceof SettingsBackupCodec.InvalidBackupException
                        ? failure.getMessage() : archiveFailure(failure, "无法访问文档或读写失败");
                activity.runOnUiThread(() -> {
                    if (!backupIsCurrent(operation)) return;
                    finishBackup(importing ? "导入失败：" + reason + "。当前设置和规则未修改。"
                            : "导出失败：" + reason + "，文件可能不完整。", true);
                });
            }
        });
    }

    private SettingsArchiveCodec.Decoded readBackupDocument(ContentResolver resolver, Uri uri,
            CancellationSignal cancellation, long operation) throws IOException {
        ParcelFileDescriptor descriptor = resolver.openFileDescriptor(uri, "r", cancellation);
        if (descriptor == null) throw new IOException("document provider returned no read descriptor");
        InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(descriptor);
        try (InputStream owned = input) {
            registerBackupStream(input, operation);
            return SettingsArchiveCodec.decode(input);
        } finally {
            releaseBackupStream(input);
        }
    }

    private void writeBackupDocument(ContentResolver resolver, Uri uri, CancellationSignal cancellation,
            long operation, byte[] encoded) throws IOException {
        ParcelFileDescriptor descriptor = resolver.openFileDescriptor(uri, "wt", cancellation);
        if (descriptor == null) throw new IOException("document provider returned no write descriptor");
        OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(descriptor);
        try (OutputStream owned = output) {
            registerBackupStream(output, operation);
            for (int offset = 0; offset < encoded.length; offset += 8192) {
                if (Thread.currentThread().isInterrupted() || !backupIsCurrent(operation)) {
                    throw new java.io.InterruptedIOException("backup export cancelled");
                }
                output.write(encoded, offset, Math.min(8192, encoded.length - offset));
            }
            output.flush();
        } finally {
            releaseBackupStream(output);
        }
    }

    private void registerBackupStream(Closeable stream, long operation) throws IOException {
        synchronized (backupStreamLock) {
            if (destroyed.getAsBoolean() || operation != backupOperation || Thread.currentThread().isInterrupted()) {
                throw new java.io.InterruptedIOException("backup operation expired");
            }
            backupStream = stream;
        }
    }

    private void releaseBackupStream(Closeable stream) {
        synchronized (backupStreamLock) {
            if (backupStream == stream) backupStream = null;
        }
    }

    private boolean backupIsCurrent(long operation) {
        return !destroyed.getAsBoolean() && operation == backupOperation;
    }

    private void clearBackupTimeout() {
        if (backupTimeout != null) backupHandler.removeCallbacks(backupTimeout);
        backupTimeout = null;
    }

    private void cancelBackupIo() {
        ++backupOperation;
        clearBackupTimeout();
        if (backupFuture != null) backupFuture.cancel(true);
        backupFuture = null;
        final CancellationSignal cancellation = backupCancellation;
        backupCancellation = null;
        final Closeable stream;
        synchronized (backupStreamLock) {
            stream = backupStream;
            backupStream = null;
        }
        if (cancellation != null || stream != null) {
            // 部分文档提供方的 close/cancel 也会阻塞，不能在主线程释放文件句柄。
            Thread closer = new Thread(() -> {
                if (cancellation != null) {
                    try { cancellation.cancel(); }
                    catch (RuntimeException failure) { android.util.Log.w(TAG, "backup provider cancellation failed", failure); }
                }
                if (stream != null) {
                    try { stream.close(); }
                    catch (IOException failure) { android.util.Log.w(TAG, "backup cancelled stream close failed", failure); }
                }
            }, TAG + "-backup-close");
            closer.setDaemon(true);
            closer.start();
        }
    }

    void confirmSettingsImport() {
        if (destroyed.getAsBoolean() || activity.isFinishing() || !resumed.getAsBoolean()
                || importCandidate == null || importDialog != null) return;
        modal.dismiss();
        navigation.closeSearch();
        captureInputs.run();
        final FocusRestoreSettings imported = importCandidate;
        final IslandRuleRepository.PendingReplacement rules = importRules;
        final SettingsRestoreCoordinator.Token token = restore.beginConfirmation(
                rules != null, persistence.generation(), persistence.persistedGeneration());
        if (token == null) return;
        restoreToken = token;
        final Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(createImportConfirmDialogView(dialog, imported, rules, token));
        importDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (importDialog == dialog) importDialog = null;
            if (!destroyed.getAsBoolean() && importCandidate == imported) {
                importCandidate = null;
                finishBackup("导入已取消，当前设置未修改。", false);
            }
        });
        Window window = dialog.getWindow();
        if (window != null) window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dialog.show();
        window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setLayout((int) (activity.getResources().getDisplayMetrics().widthPixels * 0.86f),
                    WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    private View createImportConfirmDialogView(final Dialog dialog,
            final FocusRestoreSettings imported, final IslandRuleRepository.PendingReplacement replacement,
            final SettingsRestoreCoordinator.Token token) {
        boolean includesRules = replacement != null;
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(ui.roundedBg(ui.COLOR_SURFACE_HIGH, 12));
        if (Build.VERSION.SDK_INT >= 29) root.setForceDarkAllowed(false);
        // 与应用名单按钮保持相同的右/下留白，避免文字按钮的透明内边距显得偏左。
        root.setPadding(ui.dp(20), ui.dp(18), ui.dp(16), ui.dp(16));

        TextView title = ui.text(includesRules ? "替换全部设置和规则？" : "覆盖当前配置？", 18, ui.COLOR_TEXT_PRIMARY);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        root.addView(title, ui.matchWrap(ui.dp(8)));
        TextView message = ui.text(includesRules
                ? "此压缩包将替换全部当前设置和自定义规则，无法撤销；不做规则预览。导入后请重启系统界面生效。"
                : "此文件将替换全部当前用户设置，未包含的设置恢复默认值。导入后请重启系统界面生效。",
                14, ui.COLOR_TEXT_SECONDARY);
        message.setLineSpacing(0f, 1.15f);
        root.addView(message, ui.matchWrap(ui.dp(12)));

        if (includesRules && replacement.hasNonPortableLocalRules) {
            root.addView(ui.text("现有仓库包含无法导出到规则包的规则，替换时也会删除。",
                    14, ui.COLOR_TEXT_SECONDARY), ui.matchWrap(ui.dp(12)));
        }
        LinearLayout actions = new LinearLayout(activity);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button cancel = ui.actionButton("取消", Color.TRANSPARENT, ui.COLOR_TEXT_SECONDARY);
        cancel.setOnClickListener(v -> {
            importCandidate = null;
            dialog.dismiss();
            finishBackup("导入已取消，当前设置未修改。", false);
        });
        actions.addView(cancel, new LinearLayout.LayoutParams(-2, ui.dp(40)));
        Button confirm = ui.actionButton(includesRules ? "确认替换" : "确认覆盖", ui.COLOR_PRIMARY, Color.WHITE);
        confirm.setOnClickListener(v -> {
            if (destroyed.getAsBoolean() || imported != importCandidate) return;
            SettingsRestoreCoordinator.Outcome outcome = restore.confirm(token, persistence.generation(), persistence.persistedGeneration());
            if (outcome == null) return;
            if (outcome.completion == SettingsRestoreCoordinator.Completion.SETTINGS_CHANGED_BEFORE_SAVE) {
                importCandidate = null;
                dialog.dismiss();
                finishBackup("确认期间设置已改变，请重新导入并确认覆盖。", true);
                return;
            }
            importCandidate = null;
            importRules = null;
            migration.resetImport();
            dialog.dismiss();
            if (replacement != null) {
                startArchiveImport(imported, replacement, token);
            } else {
                applyImportedSettings(imported, 2, token);
            }
        });
        LinearLayout.LayoutParams confirmParams = new LinearLayout.LayoutParams(-2, ui.dp(40));
        confirmParams.leftMargin = ui.dp(8);
        actions.addView(confirm, confirmParams);
        root.addView(actions, ui.matchWrap(0));
        return root;
    }

    private void applyImportedSettings(FocusRestoreSettings imported, int page, SettingsRestoreCoordinator.Token token) {
        archiveImporting = false;
        // 不调用旧输入捕获；先解除页面监听，再赋导入快照和分配新的保存代次。
        clearControls.run();
        // 复用界面既有优先级；保存和待显示快照必须是同一份归一结果。
        FocusRestoreSettings normalizedImport = imported.independentFocusBanner
                ? FocusRestoreSettings.edit(imported).allowFocusClick(false)
                        .notificationRowClickFallback(false).build()
                : imported;
        applySnapshot.accept(normalizedImport);
        importSaveGeneration = persistence.queueSettingsSave(normalizedImport);
        restore.settingsSaveQueued(token, importSaveGeneration);
        backupStatusText = "正在保存导入配置…";
        navigation.showPage(page);
        navigation.setEnabled(false);
        updateBackupControls();
    }

    private void startArchiveImport(FocusRestoreSettings imported, IslandRuleRepository.PendingReplacement replacement,
            SettingsRestoreCoordinator.Token token) {
        final long operation = ++backupOperation;
        archiveImporting = true;
        backupStatusText = "正在替换全部规则…";
        updateBackupControls();
        final android.content.Context app = activity.getApplicationContext();
        backupFuture = backupExecutor.submit(() -> {
            try (IslandRuleRepository.PendingReplacement owned = replacement) {
                if (!backupIsCurrent(operation)) return;
                IslandRuleRepository.ReplacementResult result = IslandRuleArchivePublication.commit(
                        IslandRuleImportUi.repository(app), owned, IslandRuleImportUi.environment(app),
                        new IslandRuleRepository.CommitAuthorization() {
                            @Override public void consume() throws IOException {
                                if (!backupIsCurrent(operation)) {
                                    throw new java.io.InterruptedIOException("archive publication no longer current");
                                }
                            }

                            @Override public void publish(IslandRuleRepository.ManifestPublication publication) throws IOException {
                                if (!restore.tryStartRulePublication(token, persistence.generation(), persistence.persistedGeneration())) {
                                    throw new java.io.InterruptedIOException("archive publication no longer current");
                                }
                                publication.publish();
                            }
                        }, () -> app.getContentResolver().notifyChange(IslandRuleProvider.HEAD, null, 0),
                        () -> app.getContentResolver().notifyChange(IslandRuleProjectionProvider.URI, null, 0),
                        (channel, revision, failure) -> android.util.Log.w(TAG,
                                "archive rule notification failed channel=" + channel + " revision=" + revision, failure));
                activity.runOnUiThread(() -> {
                    if (!backupIsCurrent(operation)) return;
                    SettingsRestoreCoordinator.Outcome outcome = restore.rulesFinished(token, archiveCommit(result),
                            persistence.generation(), persistence.persistedGeneration());
                    if (outcome == null) return;
                    if (outcome.phase == SettingsRestoreCoordinator.Phase.READY_TO_SAVE_SETTINGS) {
                        applyImportedSettings(imported, 1, token);
                    } else {
                        finishSettingsChanged(outcome);
                    }
                });
            } catch (IOException | RuntimeException failure) {
                android.util.Log.e(TAG, "archive rule replacement failed", failure);
                String reason = IslandRulePackSaf.failure(failure);
                activity.runOnUiThread(() -> {
                    if (!backupIsCurrent(operation)) return;
                    SettingsRestoreCoordinator.Outcome outcome = restore.rulesFailed(token);
                    if (outcome != null) {
                        finishBackup("导入规则失败：" + reason + " 当前设置未修改。", true);
                    } else {
                        SettingsRestoreCoordinator.Outcome stopped = restore.outcome(token);
                        if (stopped != null && stopped.completion
                                == SettingsRestoreCoordinator.Completion.SETTINGS_CHANGED_BEFORE_SAVE) {
                            finishSettingsChanged(stopped);
                        }
                    }
                });
            }
        });
    }

    private static String archiveFailure(Throwable failure, String fallback) {
        if (failure instanceof IslandRuleRepository.UnsupportedPackExport) {
            return "本地规则包含当前规则包无法表示的配置，未导出备份";
        }
        if (failure instanceof IslandRuleRepository.ReplacementRowFailure) {
            IslandRuleRepository.ReplacementRowFailure row = (IslandRuleRepository.ReplacementRowFailure) failure;
            return "第 " + (row.declarationIndex + 1) + " 条规则未通过校验（" + row.failureCode + "）";
        }
        if (failure instanceof IslandRulePack.Failure || failure instanceof IslandRuleRepository.Failure) {
            return IslandRulePackSaf.failure(failure);
        }
        return fallback;
    }

    private static SettingsRestoreCoordinator.RuleCommit archiveCommit(IslandRuleRepository.ReplacementResult result) {
        SettingsRestoreCoordinator.RuleWarning warning = SettingsRestoreCoordinator.RuleWarning.NONE;
        if (result.warning == IslandRuleRepository.Code.DURABILITY_UNCERTAIN) {
            warning = SettingsRestoreCoordinator.RuleWarning.DURABILITY_UNCERTAIN;
        } else if (result.warning == IslandRuleRepository.Code.COMMITTED_CLEANUP_FAILED) {
            warning = SettingsRestoreCoordinator.RuleWarning.COMMITTED_CLEANUP_FAILED;
        }
        return new SettingsRestoreCoordinator.RuleCommit(result.changed, result.revision,
                result.confirmableRevision(), warning);
    }

    private static String archiveWarning(SettingsRestoreCoordinator.RuleCommit rules) {
        if (rules == null) return "";
        if (rules.warning == SettingsRestoreCoordinator.RuleWarning.DURABILITY_UNCERTAIN) {
            return " 规则已切换，持久性待确认。";
        }
        if (rules.warning == SettingsRestoreCoordinator.RuleWarning.COMMITTED_CLEANUP_FAILED) {
            return " 规则已保存，旧文件清理失败。";
        }
        return "";
    }

    private void finishSettingsChanged(SettingsRestoreCoordinator.Outcome outcome) {
        String message = outcome.rules != null && outcome.rules.changed
                ? "替换规则期间设置已改变，设置未应用。规则已替换。"
                : "导入期间设置已改变，设置未应用。";
        finishBackup(message + archiveWarning(outcome.rules), true);
    }

    void maybeRequestArchiveAuthorization() {
        if (!resumed.getAsBoolean() || backupBusy || navigation.page() != 1 || !islandEnabled.getAsBoolean()) return;
        long revision = restore.takeAuthorizationRevision(restoreToken, persistence.generation(), persistence.persistedGeneration(), true);
        if (revision > 0L) onAuthorizedRevision.accept(revision);
    }

    private void closeArchiveRules(IslandRuleRepository.PendingReplacement rules) {
        if (rules == null) return;
        if (!backupExecutor.isShutdown()) {
            backupExecutor.execute(rules::close);
            return;
        }
        // 销毁后到达的解码回调仍负责释放候选，避免在主线程等待仓库锁。
        Thread worker = new Thread(rules::close, TAG + "-backup-close");
        worker.setDaemon(true);
        worker.start();
    }

    private byte[] exportRulePackForBackup() throws IOException {
        IslandRuleRepository repository = IslandRuleImportUi.repository(activity.getApplicationContext());
        try {
            return repository.exportPackSnapshot(true).bytes;
        } catch (IslandRuleRepository.Failure failure) {
            if (failure.code != IslandRuleRepository.Code.UNINITIALIZED) throw failure;
            // 没有规则时仍导出合法空包，备份才能完整表达“清空规则”。
            return IslandRulePack.encode(Collections.emptyList(), true);
        }
    }

    private void finishBackup(String message, boolean feedback) {
        ++backupOperation;
        clearBackupTimeout();
        backupBusy = false;
        backupRequestCode = 0;
        archiveImporting = false;
        backupCancellation = null;
        backupFuture = null;
        importCandidate = null;
        closeArchiveRules(importRules);
        importRules = null;
        restore.cancel(restoreToken);
        backupStatusText = message;
        navigation.setEnabled(true);
        updateBackupControls();
        if (feedback && !destroyed.getAsBoolean() && !activity.isFinishing()) ui.showFeedback(message);
    }

    private void updateBackupControls() {
        if (importSettingsButton != null) importSettingsButton.setEnabled(!backupBusy);
        if (exportSettingsButton != null) exportSettingsButton.setEnabled(!backupBusy);
        if (backupStatus != null) backupStatus.setText(backupStatusText);
        if (cancelBackupButton != null) cancelBackupButton.setVisibility(
                backupBusy && !archiveImporting && backupRequestCode == 0 && importCandidate == null
                        && importSaveGeneration < 0L ? View.VISIBLE : View.GONE);
    }

    void buildPanel(LinearLayout root) {
        LinearLayout backupPanel = ui.panel();
        backupPanel.addView(ui.text("导出用户设置和可移植规则为 ZIP（含规则示例文本）。导入 ZIP 会整库替换，规则无需逐条选择。",
                14, ui.COLOR_TEXT_SECONDARY), ui.matchWrap(ui.dp(8)));
        exportSettingsButton = ui.actionButton("导出配置压缩包", ui.COLOR_PRIMARY, Color.WHITE);
        exportSettingsButton.setOnClickListener(v -> chooseBackupDocument(false));
        backupPanel.addView(exportSettingsButton, ui.matchWrap(ui.dp(8)));
        importSettingsButton = ui.actionButton("导入配置压缩包", ui.COLOR_SURFACE_HIGH, ui.COLOR_PRIMARY);
        importSettingsButton.setOnClickListener(v -> chooseBackupDocument(true));
        backupPanel.addView(importSettingsButton, ui.matchWrap(ui.dp(8)));
        backupStatus = ui.text(backupStatusText, 13, ui.COLOR_TEXT_SECONDARY);
        backupPanel.addView(backupStatus, ui.matchWrap(ui.dp(8)));
        cancelBackupButton = ui.actionButton("取消文件操作", ui.COLOR_SURFACE_HIGH, ui.COLOR_PRIMARY);
        cancelBackupButton.setOnClickListener(v -> {
            boolean importing = backupImporting;
            cancelBackupIo();
            finishBackup(importing ? "导入已取消，当前设置未修改。" : "导出已取消，文件可能不完整。", true);
        });
        backupPanel.addView(cancelBackupButton, ui.matchWrap(0));
        navigation.addCollapsibleSection(root, SettingsSearchIndex.BACKUP_SECTION, backupPanel);
        updateBackupControls();
        navigation.searchTarget("export", exportSettingsButton);
        navigation.searchTarget("import", importSettingsButton);
    }

    void onDocumentResult(int requestCode, int resultCode, Intent result) {
        if (requestCode != REQUEST_IMPORT_SETTINGS && requestCode != REQUEST_EXPORT_SETTINGS) return;
        if (destroyed.getAsBoolean() || requestCode != backupRequestCode) return;
        backupRequestCode = 0;
        if (resultCode != Activity.RESULT_OK) {
            finishBackup("已取消文件选择，当前设置未修改。", false);
            return;
        }
        Uri uri = result == null ? null : result.getData();
        if (uri == null || !"content".equals(uri.getScheme())) {
            finishBackup("文件选择器没有返回可用的文档。", true);
            return;
        }
        backupImporting = requestCode == REQUEST_IMPORT_SETTINGS;
        captureInputs.run();
        // 主线程只固定不可变快照；编码、打开文档和读写都交给独立 IO 队列。
        FocusRestoreSettings exported = backupImporting ? null : exportSnapshot.get();
        startBackupIo(uri, exported);
    }

    void restoreState(Bundle savedInstanceState) {
        backupRequestCode = savedInstanceState.getInt("backup.request", 0);
        backupBusy = backupRequestCode != 0;
        if (savedInstanceState.getBoolean("backup.interrupted", false)) {
            backupStatusText = savedInstanceState.getBoolean("backup.restoreInProgress", false)
                    ? "恢复期间页面已重建，请检查当前设置和规则后再试。"
                    : "配置操作已因页面重建中断，请重新操作；导出文件可能不完整。";
        }
    }

    void saveState(Bundle outState) {
        outState.putInt("backup.request", backupRequestCode);
        outState.putBoolean("backup.interrupted", backupBusy && backupRequestCode == 0);
        outState.putBoolean("backup.restoreInProgress", archiveImporting || importSaveGeneration >= 0L);
    }

    void detach() {
        importSettingsButton = null;
        exportSettingsButton = null;
        cancelBackupButton = null;
        backupStatus = null;
    }

    void close() {
        if (archiveImporting) ++backupOperation;
        else cancelBackupIo();
        if (importDialog != null) importDialog.dismiss();
        importDialog = null;
        importCandidate = null;
        closeArchiveRules(importRules);
        importRules = null;
        // 已排队的提交和清理必须拿到候选才能释放；发布门会拒绝已销毁页面的提交。
        backupExecutor.shutdown();
        archiveImporting = false;
    }

    boolean onSettingsWritten(long generation, FocusRestoreSettings snapshot,
            boolean credentialSaved, boolean hookSaved, boolean skipped) {
        // 排队到主线程后必须重查代次，旧保存结果不能盖掉导入结果。
        if (generation == importSaveGeneration) {
            importSaveGeneration = -1L;
            SettingsRestoreCoordinator.SettingsWrite actual = new SettingsRestoreCoordinator.SettingsWrite(
                    generation, credentialSaved, hookSaved, skipped);
            SettingsRestoreCoordinator.Outcome outcome = restore.settingsSaveFinished(
                    restoreToken, actual, persistence.generation(), persistence.persistedGeneration());
            if (outcome == null) return true;
            migration.onImportResult(outcome);
            // 图标跟随通过双存储校验的导入快照，避免读到后续页面草稿。
            boolean launcherSynced = outcome.completion
                    != SettingsRestoreCoordinator.Completion.SETTINGS_SAVED
                    || DesktopIconController.sync(activity, snapshot.showDesktopIcon, snapshot.useLegacyLogo);
            String message;
            switch (outcome.completion) {
                case SETTINGS_SUPERSEDED:
                    message = "导入配置已被更新的设置替代，请检查当前配置。";
                    break;
                case SETTINGS_SAVED:
                    if (!launcherSynced) message = "配置已保存，但桌面图标更新失败，请重新打开设置页重试。";
                    else if (!migration.blocked()) message = "配置已导入并保存，请重启系统界面生效。";
                    else if (outcome.rules == null) message = "仅导入了设置，未导入规则。新版暂不启用。";
                    else if (migration.canReviewRemoval()) message = "完整备份已导入，请核对设置和规则后卸载旧版。";
                    else message = "配置已保存，请核对设置和规则。新版暂不启用。";
                    break;
                default:
                    message = "配置保存失败，可能部分生效。请检查存储状态后重试。";
                    break;
            }
            if (outcome.completion != SettingsRestoreCoordinator.Completion.SETTINGS_SAVED
                    && outcome.rules != null && outcome.rules.changed && archiveWarning(outcome.rules).isEmpty()) {
                message += " 规则已替换。";
            }
            finishBackup(message + archiveWarning(outcome.rules), true);
            maybeRequestArchiveAuthorization();
            return true;
        }
        return false;
    }
}
