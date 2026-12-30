/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Bundle;
import android.widget.LinearLayout;

import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

public final class SettingsActivity extends Activity {
    private SettingsUi ui;
    private SettingsPersistence persistence;
    private SettingsHomePage home;
    private SettingsAboutPage about;
    private SettingsAdvancedPage advanced;
    private SettingsNavigation navigation;
    private final SettingsModal modal = new SettingsModal();

    SettingsUi ui() { return ui; }
    private static final String TAG = FocusHookDiagnostics.TAG;
    private volatile boolean destroyed;
    private IslandRuleImportUi ruleImportUi;
    private IslandRulePackUi rulePackUi;
    private IslandCaptureUi islandCaptureUi;
    private boolean resumed;
    private boolean savedCaptureEnabled;
    private SettingsBackupUi backup;
    private PackageMigrationNotice migration;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        boolean systemNight = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        setTheme(systemNight ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(savedInstanceState);
        BooleanSupplier isDestroyed = () -> destroyed;
        BooleanSupplier isResumed = () -> resumed;
        Runnable editChanged = this::markPending;
        Runnable captureInputs = this::captureCurrentInputs;
        Runnable releasePage = this::clearPageControls;
        Runnable save = this::saveSettings;
        ui = new SettingsUi(this, editChanged);
        SettingsPackagePicker packagePicker = new SettingsPackagePicker(this, ui, modal);
        navigation = new SettingsNavigation(this, ui, isDestroyed, () -> backup.savingImport(),
                captureInputs, releasePage, this::buildPage, () -> advanced.finishDrags());
        migration = new PackageMigrationNotice(this, ui, navigation, savedInstanceState);
        ruleImportUi = new IslandRuleImportUi(this);
        LongConsumer authorizeRuleRevision = revision -> ruleImportUi.afterCommit(revision, false);
        rulePackUi = new IslandRulePackUi(this, authorizeRuleRevision);
        rulePackUi.restore(savedInstanceState);
        islandCaptureUi = new IslandCaptureUi(this, ruleImportUi);
        ui.configureSystemBars(getWindow());
        persistence = new SettingsPersistence(this, this::onSettingsWritten);
        persistence.initialize();
        home = new SettingsHomePage(this, ui, persistence, isDestroyed, isResumed,
                () -> advanced.updateModeSpecificControls(), editChanged);
        advanced = new SettingsAdvancedPage(this, ui, navigation, packagePicker, modal, home::hookMode,
                ruleImportUi, rulePackUi, islandCaptureUi, isDestroyed, editChanged, save);
        backup = new SettingsBackupUi(this, ui, navigation, persistence, modal, migration, captureInputs,
                this::pendingSettings, releasePage, this::applySettingsSnapshot,
                advanced::conversionEnabled, isDestroyed, isResumed, authorizeRuleRevision);
        about = new SettingsAboutPage(ui, navigation, backup, editChanged);
        setContentView(navigation.createContent());
        FocusRestoreSettings settings = loadSettings();
        savedCaptureEnabled = settings.islandCaptureEnabled;
        if (savedInstanceState != null) {
            restorePendingState(savedInstanceState, settings);
            backup.restoreState(savedInstanceState);
        }
        navigation.showPage(navigation.page());
        home.loadOsCompatibilityNotice();
        navigation.reopenSearch(savedInstanceState);
        if (savedInstanceState != null) persistence.resumeInterruptedSave(savedInstanceState, save);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        backup.setResumed(true);
        migration.resume();
        home.resume(migration.blocked());
        backup.confirmSettingsImport();
        ruleImportUi.resume();
        rulePackUi.resume();
        islandCaptureUi.resume();
        backup.maybeRequestArchiveAuthorization();
        AppListPermission.explainOnce(this, ui, modal);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == AppListPermission.REQUEST && !destroyed && !isFinishing()) {
            AppListPermission.result(ui, permissions, grantResults);
        }
    }

    @Override
    protected void onPause() {
        ruleImportUi.pause();
        rulePackUi.pause();
        islandCaptureUi.pause();
        home.pause();
        resumed = false;
        backup.setResumed(false);
        // 合并保存的文本框输入必须在离开页面前落盘，否则最后一次输入会丢。
        advanced.flushTextSave();
        navigation.finishTransitions();
        advanced.finishDrags();
        navigation.clearSearchHighlight();
        super.onPause();
    }

    @Override
    protected void onStop() {
        persistence.awaitPendingWrite();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        backup.invalidatePublication();
        ruleImportUi.destroy();
        rulePackUi.destroy();
        islandCaptureUi.destroy();
        advanced.close();
        backup.close();
        modal.dismiss();
        navigation.closeSearch();
        clearPageControls();
        ui.closeFeedback();
        // 已确认的设置提交继续排空；文件 IO 的取消不撤销已经接受的设置保存。
        persistence.close();
        super.onDestroy();
    }

    private void buildPage(int page, LinearLayout content) {
        migration.bind(content, page);
        if (page == 0) {
            home.build(content, advanced.forceCount(), advanced.timeoutCount(), migration.blocked());
            home.bindSearch(navigation);
        } else if (page == 1) {
            advanced.build(content);
        } else {
            about.build(content);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent result) {
        super.onActivityResult(requestCode, resultCode, result);
        if (requestCode == IslandRulePackUi.REQUEST_IMPORT || requestCode == IslandRulePackUi.REQUEST_EXPORT) {
            rulePackUi.onDocumentResult(requestCode, resultCode, result);
            return;
        }
        backup.onDocumentResult(requestCode, resultCode, result);
    }

    private FocusRestoreSettings loadSettings() {
        FocusRestoreSettings settings = persistence.load();
        home.onModePersisted(settings.hookMode);
        android.util.Log.i(TAG, "settings loaded " + settings.describe());
        applySettingsSnapshot(settings);
        DesktopIconController.sync(this, settings.showDesktopIcon, settings.useLegacyLogo);
        return settings;
    }

    private void captureCurrentInputs() {
        advanced.captureInputs();
    }

    private void clearPageControls() {
        migration.detach();
        navigation.cancelPendingLayout();
        ui.clearPageActions();
        ruleImportUi.unbind();
        rulePackUi.unbind();
        islandCaptureUi.unbind();
        navigation.clearNavigationTargets();
        // 切页先捕获输入再解绑。导入只解绑，避免离焦时读回旧文本。
        navigation.detachPageListeners();
        home.detach();
        advanced.detach();
        about.detach();
        backup.detach();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        rulePackUi.save(outState);
        captureCurrentInputs();
        navigation.save(outState);
        home.save(outState);
        advanced.save(outState);
        about.save(outState);
        persistence.saveState(outState);
        migration.save(outState);
        backup.saveState(outState);
        super.onSaveInstanceState(outState);
    }

    private void restorePendingState(Bundle state, FocusRestoreSettings settings) {
        navigation.restore(state);
        if (persistence.isSnapshottedAfterStore(state)) {
            // 忽略早于已保存代次的页面快照，防止写回已被替换的值。
            android.util.Log.i(TAG, "ignoring stale activity snapshot snapshotGeneration="
                    + state.getLong("m3.generation", -1L) + " persistedGeneration="
                    + persistence.persistedGeneration() + " loaded=" + settings.describe());
            return;
        }
        home.restore(state);
        advanced.restore(state);
        about.restore(state);
    }

    private void applySettingsSnapshot(FocusRestoreSettings snapshot) {
        home.load(snapshot);
        advanced.load(snapshot);
        about.load(snapshot);
    }

    private FocusRestoreSettings pendingSettings() {
        FocusRestoreSettings.Editor editor = FocusRestoreSettings.edit();
        home.apply(editor);
        advanced.apply(editor);
        about.apply(editor);
        return editor.build();
    }

    private void saveSettings() {
        if (destroyed || navigation.isRebuilding() || backup.savingImport()) return;
        captureCurrentInputs();
        FocusRestoreSettings settings = pendingSettings();
        advanced.refreshSavedLists(settings);
        persistence.queueSettingsSave(settings);
    }

    private void onSettingsWritten(long generation, FocusRestoreSettings snapshot,
            boolean credentialSaved, boolean hookSaved, boolean skipped) {
        boolean success = credentialSaved && hookSaved;
        if (destroyed) return;
        boolean captureChanged = success && savedCaptureEnabled != snapshot.islandCaptureEnabled;
        // 仅跟随双存储已保存的模式，恢复或手动切换失败时仍按原保存值提示。
        if (success) {
            home.onModePersisted(snapshot.hookMode);
            savedCaptureEnabled = snapshot.islandCaptureEnabled;
        }
        if (backup.onSettingsWritten(generation, snapshot, credentialSaved, hookSaved, skipped)) return;
        if (!persistence.isLatestWrite(generation)) return;
        if (!skipped) {
            if (success) {
                boolean launcherSynced = DesktopIconController.sync(this,
                        snapshot.showDesktopIcon, snapshot.useLegacyLogo);
                if (!launcherSynced) ui.showFeedback("设置已保存，但桌面图标更新失败；请重新打开设置页重试");
                else if (migration.blocked()) ui.showFeedback("已保存设置，新版暂不启用");
                else ui.showFeedback(captureChanged ? "常驻捕获设置已保存"
                        : "设置已保存，请重启系统界面生效");
            } else {
                ui.showFeedback("设置保存失败，请检查存储状态后重试");
            }
        }
    }

    private void markPending() {
        ui.refreshDefaultActions();
        saveSettings();
    }
}
