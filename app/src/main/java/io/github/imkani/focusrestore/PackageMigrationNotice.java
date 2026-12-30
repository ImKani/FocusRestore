/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.widget.Button;
import android.widget.LinearLayout;

/** 换包名期间只引导系统文件选择器和旧版应用信息，不代读私有数据或执行卸载。 */
final class PackageMigrationNotice {
    private static final String TAG = FocusHookDiagnostics.TAG;
    private static final String IMPORTED = "migration.zipSaved";
    private final Activity activity;
    private final SettingsUi ui;
    private final SettingsNavigation navigation;
    private OldPackage state;
    private boolean zipSaved;
    private int page;
    private LinearLayout content;
    private LinearLayout panel;

    PackageMigrationNotice(Activity activity, SettingsUi ui, SettingsNavigation navigation, Bundle saved) {
        this.activity = activity;
        this.ui = ui;
        this.navigation = navigation;
        state = OldPackage.inspect(activity.getPackageManager());
        zipSaved = state == OldPackage.INSTALLED && saved != null && saved.getBoolean(IMPORTED);
    }

    void save(Bundle outState) {
        outState.putBoolean(IMPORTED, zipSaved);
    }

    boolean blocked() {
        return state.blocksActivation();
    }

    boolean canReviewRemoval() {
        return zipSaved;
    }

    void resume() {
        OldPackage previous = state;
        state = OldPackage.inspect(activity.getPackageManager());
        if (state == previous) return;
        zipSaved = false;
        render();
        if (previous == OldPackage.INSTALLED && state == OldPackage.ABSENT) {
            ui.showFeedback("旧版已卸载，请在 LSPosed 启用新版并重启系统界面");
        }
    }

    void bind(LinearLayout root, int page) {
        this.page = page;
        content = root;
        render();
    }

    void detach() {
        content = null;
        panel = null;
    }

    void resetImport() {
        if (!zipSaved) return;
        zipSaved = false;
        render();
    }

    static boolean completeArchive(SettingsRestoreCoordinator.Outcome outcome) {
        // 仅设置 JSON、单库提交、过期保存和未确认持久化的规则都不能提示用户卸载。
        return outcome.completion == SettingsRestoreCoordinator.Completion.SETTINGS_SAVED
                && outcome.rules != null
                && outcome.rules.warning != SettingsRestoreCoordinator.RuleWarning.DURABILITY_UNCERTAIN;
    }

    void onImportResult(SettingsRestoreCoordinator.Outcome outcome) {
        zipSaved = state == OldPackage.INSTALLED && completeArchive(outcome);
        render();
    }

    private void render() {
        if (content == null) return;
        // ZIP 导入后仍留在高级页处理规则授权，直接在该页也展示下一步。
        boolean visible = blocked() && (page == 0 || (page == 1 && zipSaved));
        if (panel != null) {
            content.removeView(panel);
            panel = null;
        }
        if (!visible) return;
        panel = ui.panel();
        content.addView(panel, 0, ui.matchWrap(ui.dp(12)));
        if (state == OldPackage.UNKNOWN) {
            ui.addSettingSummary(panel, "无法确认旧版安装状态，新版暂不启用。请检查应用列表权限后重新打开设置。");
            return;
        }
        ui.addSettingSubheading(panel, "检测到旧版 FocusRestore");
        String instructions = zipSaved
                ? "已导入完整备份。请核对设置和规则，再到应用信息中卸载旧版。"
                : "请在旧版「关于 → 备份和恢复」导出 ZIP，再回到新版导入。核对设置和规则后再卸载旧版。";
        ui.addSettingSummary(panel, instructions + "两版共存时，系统界面启动不会加载新版功能。");
        ui.addSettingSummary(panel, "卸载旧版后，请在 LSPosed 启用新版，勾选「系统界面」并重启系统界面。");
        ui.addSettingSummary(panel, "旧版包名  " + OldPackage.NAME);
        ui.addSettingDivider(panel);
        if (zipSaved) {
            Button details = ui.actionButton("查看旧版应用信息", ui.COLOR_PRIMARY, Color.WHITE);
            details.setOnClickListener(view -> openOld(true));
            panel.addView(details, ui.matchWrap(0));
        } else {
            Button open = ui.actionButton("打开旧版设置", ui.COLOR_SURFACE_HIGH, ui.COLOR_PRIMARY);
            open.setOnClickListener(view -> openOld(false));
            panel.addView(open, ui.matchWrap(ui.dp(8)));
            Button restore = ui.actionButton("前往导入备份", ui.COLOR_PRIMARY, Color.WHITE);
            restore.setOnClickListener(view -> navigation.navigateToSetting(SettingsSearchIndex.IMPORT_BACKUP));
            panel.addView(restore, ui.matchWrap(0));
        }
    }

    // Google Android SDK 31+ https://developer.android.com/reference/android/provider/Settings#ACTION_APPLICATION_DETAILS_SETTINGS
    private void openOld(boolean details) {
        resume();
        if (state != OldPackage.INSTALLED) return;
        try {
            PackageManager pm = activity.getPackageManager();
            if (!details && pm.checkSignatures(BuildConfig.APPLICATION_ID, OldPackage.NAME)
                    != PackageManager.SIGNATURE_MATCH) {
                ui.showFeedback("旧版签名不同，请自行确认来源并手动导出备份");
                return;
            }
            Intent intent = details
                    ? new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", OldPackage.NAME, null))
                    : pm.getLaunchIntentForPackage(OldPackage.NAME);
            if (intent == null) {
                ui.showFeedback("请从 LSPosed 打开旧版设置");
                return;
            }
            activity.startActivity(intent);
        } catch (RuntimeException failure) {
            Log.w(TAG, "open old package failed details=" + details, failure);
            ui.showFeedback(details ? "请在系统应用管理中查找旧版" : "请从 LSPosed 打开旧版设置");
        }
    }
}
