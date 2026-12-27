/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.graphics.Color;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

/** 关于页及桌面入口设置。 */
final class SettingsAboutPage {
    private final SettingsUi ui;
    private final SettingsNavigation navigation;
    private final SettingsBackupUi backup;
    private final Runnable changed;
    private boolean pendingShowDesktopIcon;
    private boolean pendingUseLegacyLogo;

    SettingsAboutPage(SettingsUi ui, SettingsNavigation navigation, SettingsBackupUi backup, Runnable changed) {
        this.ui = ui;
        this.navigation = navigation;
        this.backup = backup;
        this.changed = changed;
    }

    void detach() {
        showDesktopIconSwitch = null;
        useLegacyLogoSwitch = null;
    }

    void load(FocusRestoreSettings settings) {
        pendingShowDesktopIcon = settings.showDesktopIcon;
        pendingUseLegacyLogo = settings.useLegacyLogo;
        if (showDesktopIconSwitch != null) showDesktopIconSwitch.setChecked(pendingShowDesktopIcon);
        if (useLegacyLogoSwitch != null) useLegacyLogoSwitch.setChecked(pendingUseLegacyLogo);
    }

    void save(Bundle outState) {
        outState.putBoolean("m3.showDesktopIcon", pendingShowDesktopIcon);
        outState.putBoolean("m3.useLegacyLogo", pendingUseLegacyLogo);
    }

    void restore(Bundle state) {
        pendingShowDesktopIcon = state.getBoolean("m3.showDesktopIcon", pendingShowDesktopIcon);
        pendingUseLegacyLogo = state.getBoolean("m3.useLegacyLogo", pendingUseLegacyLogo);
    }

    void apply(FocusRestoreSettings.Editor editor) {
        editor.showDesktopIcon(pendingShowDesktopIcon).useLegacyLogo(pendingUseLegacyLogo);
    }

    private Switch showDesktopIconSwitch;
    private Switch useLegacyLogoSwitch;

    /** The 关于 page: app information, links and licence, kept off the settings and advanced pages. */
    void build(LinearLayout root) {
        root.addView(ui.sectionHeader("关于"), ui.matchWrap(ui.dp(8)));
        LinearLayout aboutPanel = ui.panel();
        TextView about = ui.text("FocusRestore\n\n用于 HyperOS 3/4 的实验性 LSPosed 模块，尝试恢复 HyperOS 2 的焦点通知状态栏显示路径。\n\n本模块通过 LSPosed Hook 介入系统界面，存在 ROM 版本差异、系统崩溃、状态栏显示异常、功能失效、数据丢失或其他不可控风险。使用前请自行备份，并自行承担使用风险。\n\n作者：ImKani", 15, ui.COLOR_TEXT_PRIMARY);
        aboutPanel.addView(about, ui.matchWrap(ui.dp(8)));
        aboutPanel.addView(ui.text("当前版本：v" + BuildConfig.VERSION_NAME, 14, ui.COLOR_TEXT_SECONDARY), ui.matchWrap(0));
        ui.addSettingSummary(aboutPanel, "包名  " + BuildConfig.APPLICATION_ID);
        root.addView(aboutPanel, ui.matchWrap(ui.dp(12)));

        LinearLayout launcherPanel = ui.panel();
        showDesktopIconSwitch = ui.createSwitch("显示桌面图标");
        showDesktopIconSwitch.setChecked(pendingShowDesktopIcon);
        showDesktopIconSwitch.setOnCheckedChangeListener((button, checked) -> {
            pendingShowDesktopIcon = checked;
            changed.run();
        });
        launcherPanel.addView(showDesktopIconSwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(launcherPanel, "开启后可从桌面打开 FocusRestore 设置；关闭后仍可从 LSPosed 进入。");
        ui.addSettingDivider(launcherPanel);
        useLegacyLogoSwitch = ui.createSwitch("使用旧版 Logo");
        useLegacyLogoSwitch.setChecked(pendingUseLegacyLogo);
        useLegacyLogoSwitch.setOnCheckedChangeListener((button, checked) -> {
            pendingUseLegacyLogo = checked;
            changed.run();
        });
        launcherPanel.addView(useLegacyLogoSwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(launcherPanel, "仅影响桌面图标；关闭时使用当前 Logo。需先开启桌面图标。");
        navigation.addCollapsibleSection(root, SettingsSearchIndex.DESKTOP_ICON_SECTION, launcherPanel);
        navigation.searchTarget("showDesktopIcon", showDesktopIconSwitch);
        navigation.searchTarget("legacyLogo", useLegacyLogoSwitch);

        backup.buildPanel(root);

        root.addView(ui.sectionHeader("链接"), ui.matchWrap(ui.dp(8)));
        LinearLayout links = ui.panel();
        Button github = ui.actionButton("GitHub 项目页", ui.COLOR_PRIMARY, Color.WHITE);
        github.setOnClickListener(v -> ui.openExternalLink("https://github.com/ImKani/FocusRestore"));
        links.addView(github, ui.matchWrap(ui.dp(8)));
        Button coolapk = ui.actionButton("酷安主页", ui.COLOR_SURFACE_HIGH, ui.COLOR_PRIMARY);
        coolapk.setOnClickListener(v -> ui.openExternalLink("https://www.coolapk.com/u/1205658"));
        links.addView(coolapk, ui.matchWrap(0));
        root.addView(links, ui.matchWrap(ui.dp(12)));

        root.addView(ui.sectionHeader("许可证"), ui.matchWrap(ui.dp(8)));
        LinearLayout license = ui.panel();
        license.addView(ui.text("GNU General Public License v3.0 only（GPL-3.0-only）", 15, ui.COLOR_TEXT_SECONDARY), ui.matchWrap(0));
        root.addView(license, ui.matchWrap(ui.dp(12)));
    }
}
