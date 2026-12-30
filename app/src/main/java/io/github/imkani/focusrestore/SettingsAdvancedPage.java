/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import static io.github.imkani.focusrestore.FocusRestoreSettings.DEFAULT_MARQUEE_DELAY_MS;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

/** 组装高级页，管理手势、文字解析、规则入口、触控及兼容设置。 */
final class SettingsAdvancedPage {
    private final Activity activity;
    private final SettingsUi ui;
    private final SettingsNavigation navigation;
    private final IntSupplier hookMode;
    private final IslandRuleImportUi ruleImportUi;
    private final IslandRulePackUi rulePackUi;
    private final IslandCaptureUi islandCaptureUi;
    private final Runnable changed;
    private final Runnable submit;
    private final SettingsDisplaySection display;
    private final SettingsAppearanceSection appearance;
    private final SettingsMediaSection media;
    private final SettingsGestureSection gestures;

    SettingsAdvancedPage(Activity activity, SettingsUi ui, SettingsNavigation navigation,
            SettingsPackagePicker packagePicker, SettingsModal modal, IntSupplier hookMode,
            IslandRuleImportUi ruleImportUi, IslandRulePackUi rulePackUi, IslandCaptureUi islandCaptureUi,
            BooleanSupplier destroyed, Runnable changed, Runnable submit) {
        this.activity = activity;
        this.ui = ui;
        this.navigation = navigation;
        this.hookMode = hookMode;
        this.ruleImportUi = ruleImportUi;
        this.rulePackUi = rulePackUi;
        this.islandCaptureUi = islandCaptureUi;
        this.changed = changed;
        this.submit = submit;
        textSaveRunnable = () -> {
            textSavePending = false;
            submit.run();
        };
        Runnable refreshControls = this::updateExperimentalControls;
        display = new SettingsDisplaySection(activity, ui, navigation, packagePicker, changed,
                refreshControls, this::scheduleTextSave);
        appearance = new SettingsAppearanceSection(activity, ui, navigation, modal, hookMode, destroyed, changed);
        gestures = new SettingsGestureSection(activity, ui, navigation, hookMode, changed, refreshControls);
        media = new SettingsMediaSection(activity, ui, navigation, refreshControls, destroyed, changed);
    }

    boolean conversionEnabled() {
        return display.conversionEnabled();
    }

    int forceCount() {
        return display.forceCount();
    }

    int timeoutCount() {
        return display.timeoutCount();
    }

    void finishDrags() {
        appearance.finishDrag();
        media.finishDrag();
    }

    void close() {
        // 已离开页面的输入由 onPause 冲刷，销毁后禁止排队回调再次提交。
        textSaveHandler.removeCallbacks(textSaveRunnable);
        textSavePending = false;
    }

    void refreshSavedLists(FocusRestoreSettings settings) {
        display.refreshSavedLists(settings);
    }

    private static final int MARQUEE_DELAY_STEP_MS = 100;

    /** 文本框输入合并保存；字段与 Handler 同生命周期，onDestroy 时清空回调。 */
    private static final long TEXT_SAVE_DEBOUNCE_MS = 400L;
    private final Handler textSaveHandler = new Handler(Looper.getMainLooper());
    private boolean textSavePending;
    private final Runnable textSaveRunnable;
    private SeekBar delaySeekBar;
    private TextView delayValue;
    private Switch compatRetrySwitch;
    private Switch marqueeBounceSwitch;
    private Switch marqueeUpdateOptimizationSwitch;
    private boolean pendingMarqueeUpdateOptimization;
    private Switch islandRichTextSwitch;
    private SettingsUi.ChoiceButton islandTextModeField;
    private Switch disableIslandPropertySwitch;
    private Switch disableIslandFeatureCacheSwitch;
    private Switch hideNotificationIconsSwitch;
    private TextView contentModeSummary;
    private EditText generalSeparatorInput;
    private EditText sideSeparatorInput;
    private LinearLayout ruleSectionPanel;
    private TextView ruleSectionSummary;
    private SettingsUi.ChoiceButton ruleSampleModeField;
    private int pendingRuleSampleMode;
    private Switch islandCaptureSwitch;
    private Switch hideTimeNormalSwitch;
    private Switch hideTimeMediaSwitch;
    private Switch hideTimeDeviceSwitch;
    private Switch interceptElementAnimationSwitch;
    private Switch classicNotificationGlassSwitch;
    private boolean pendingHideTimeNormal;
    private boolean pendingHideTimeMedia;
    private boolean pendingHideTimeDevice;
    private boolean pendingInterceptElementAnimation = FocusRestoreSettings.DEFAULT_INTERCEPT_ELEMENT_ANIMATION;
    private boolean pendingClassicNotificationGlass = FocusRestoreSettings.DEFAULT_CLASSIC_NOTIFICATION_GLASS;
    private boolean pendingCompatRetry;
    private boolean pendingMarqueeBounce;
    private boolean pendingIslandRichText;
    private boolean pendingIslandCaptureEnabled;
    private boolean pendingDisableIslandProperty;
    private boolean pendingDisableIslandFeatureCache;
    private boolean pendingHideNotificationIcons;
    private int pendingDelayMs;
    private int pendingIslandTextMode;
    private String pendingGeneralSeparator;
    private String pendingSideSeparator;

    void build(LinearLayout root) {
        display.build(root);
        // 规则页绑定前同步转换状态，点击控件创建前处理旧配置中的短按互斥。
        updateModeSpecificControls();
        appearance.build(root);
        buildContentSection(root);
        buildRuleSection(root);
        gestures.buildInteractionSection(root);
        media.build(root);
        buildStatusBarSection(root);
        gestures.buildTouchSection(root);
        buildScrollCompatibilitySection(root);
        buildDebugSection(root);
        appearance.syncControls();
        media.syncControls();
        syncControls();
        display.installListeners();
        appearance.installListeners();
        media.installListeners();
        installListeners();
        ui.refreshDefaultActions();
        display.bindSearch();
        appearance.bindSearch();
        media.bindSearch();
        bindSearch();
    }

    private void buildContentSection(LinearLayout root) {
        LinearLayout contentPanel = ui.panel();
        islandTextModeField = ui.choiceButton("焦点内容模式", new String[]{"展开全文本解析", "药丸左右拼接"},
                pendingIslandTextMode, this::selectIslandTextMode);
        contentPanel.addView(islandTextModeField, ui.matchWrap(ui.dp(4)));
        contentModeSummary = ui.addSettingSummary(contentPanel, "");
        ui.addSettingDivider(contentPanel);
        islandRichTextSwitch = ui.createSwitch("渲染彩色字体（<font color>）");
        contentPanel.addView(islandRichTextSwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(contentPanel, "按文本里的 <font color='#RRGGBB'> 标记显示对应颜色；关闭后保留原始标记文本。");
        ui.addSettingDivider(contentPanel);
        contentPanel.addView(ui.text("普通内容连接符", 15, ui.COLOR_TEXT_PRIMARY), ui.matchWrap(ui.dp(4)));
        generalSeparatorInput = ui.input("默认：·，允许留空");
        generalSeparatorInput.setText(pendingGeneralSeparator);
        contentPanel.addView(generalSeparatorInput, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(contentPanel, "用于模块拼接普通文字片段；允许留空，不改写通知自带的文本布局。");
        ui.addSettingDivider(contentPanel);
        contentPanel.addView(ui.text("左右区域连接符", 15, ui.COLOR_TEXT_PRIMARY), ui.matchWrap(ui.dp(4)));
        sideSeparatorInput = ui.input("默认：·，允许留空");
        sideSeparatorInput.setText(pendingSideSeparator);
        contentPanel.addView(sideSeparatorInput, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(contentPanel, "用于超级岛左、右区域文字之间的拼接，允许留空。");
        navigation.addCollapsibleSection(root, "内容解析与拼接", contentPanel);
    }

    private void buildRuleSection(LinearLayout root) {
        LinearLayout rulePanel = ui.panel();
        ruleSectionSummary = ui.text("以下入口仅在开启主页“转换超级岛内容为焦点通知”后可用。",
                14, ui.COLOR_TEXT_SECONDARY);
        rulePanel.addView(ruleSectionSummary, ui.matchWrap(ui.dp(8)));
        Button manager = ui.actionButton("查看和编辑已保存规则", ui.COLOR_SURFACE_HIGH, ui.COLOR_PRIMARY);
        TextView ruleStatus = ui.text("", 13, ui.COLOR_TEXT_SECONDARY);
        Button projection = ui.actionButton("允许 SystemUI 读取应用范围和所选字段路径", ui.COLOR_SURFACE_HIGH, ui.COLOR_PRIMARY);
        rulePanel.addView(manager, ui.matchWrap(ui.dp(8)));
        rulePanel.addView(ruleStatus, ui.matchWrap(ui.dp(8)));
        rulePanel.addView(projection, ui.matchWrap(ui.dp(8)));
        ruleSampleModeField = ui.choiceButton("匹配后回填示例", new String[]{"关", "仅补已脱敏的空示例", "每次匹配都更新"},
                pendingRuleSampleMode, mode -> {
                    pendingRuleSampleMode = FocusRestoreSettings.normalizeRuleSampleMode(mode);
                    changed.run();
                });
        rulePanel.addView(ruleSampleModeField, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(rulePanel, "仅在规则成功生成焦点正文时，保存该通知全部可选字段的示例，包括未选中的字段。"
                + "无需开启常驻捕获。示例可能包含私人信息，完整备份会保留，规则包默认脱敏。关闭后保留已有示例。"
                + "使用共享 UID 授权时，共享该系统身份的组件也可能提交示例。");
        ui.addSettingSubheading(rulePanel, "最近记录");
        islandCaptureSwitch = ui.createSwitch("常驻捕获");
        rulePanel.addView(islandCaptureSwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(rulePanel, "设备重启后需首次解锁才能开始采集。"
                + "开启常驻捕获后，锁屏和息屏期间也会记录，FocusRestore 无需在后台常驻。"
                + "解锁后可查看记录或保存规则。");
        Button startCapture = ui.actionButton("开启临时捕获", ui.COLOR_SURFACE_HIGH, ui.COLOR_PRIMARY);
        TextView captureStatus = ui.text("", 13, ui.COLOR_TEXT_SECONDARY);
        Button recentCapture = ui.actionButton("从最近记录新增或更新规则", ui.COLOR_SURFACE_HIGH, ui.COLOR_PRIMARY);
        Button endCapture = ui.actionButton("结束临时捕获并清空记录", ui.COLOR_SURFACE_HIGH, ui.COLOR_PRIMARY);
        for (View control : new View[] {startCapture, captureStatus, recentCapture, endCapture}) {
            rulePanel.addView(control, ui.matchWrap(ui.dp(8)));
        }
        ui.addSettingSubheading(rulePanel, "规则包迁移");
        rulePanel.addView(ui.text("导入会先预览新增规则，同类型规则可逐条选择替换。导出默认清除示例文字。",
                13, ui.COLOR_TEXT_SECONDARY), ui.matchWrap(ui.dp(8)));
        Button importPack = ui.actionButton("导入规则", ui.COLOR_SURFACE_HIGH, ui.COLOR_PRIMARY);
        Button exportPack = ui.actionButton("导出规则包", ui.COLOR_SURFACE_HIGH, ui.COLOR_PRIMARY);
        TextView packStatus = ui.text("", 13, ui.COLOR_TEXT_SECONDARY);
        Button cancelPack = ui.actionButton("取消规则包操作", ui.COLOR_SURFACE_HIGH, ui.COLOR_PRIMARY);
        for (View control : new View[] {importPack, exportPack, packStatus, cancelPack}) {
            rulePanel.addView(control, ui.matchWrap(ui.dp(8)));
        }
        navigation.addCollapsibleSection(root, "自定义规则", rulePanel);
        rulePackUi.bind(importPack, exportPack, cancelPack, packStatus);
        ruleImportUi.bind(ruleStatus, projection, manager, () -> {
            if (!islandCaptureUi.openRecent()) ui.showFeedback("请先开启捕获并等待新的焦点通知。");
        });
        islandCaptureUi.setBackgroundEnabled(pendingIslandCaptureEnabled);
        islandCaptureUi.bind(startCapture, endCapture, captureStatus, recentCapture);
        ruleSectionPanel = rulePanel;
        navigation.searchTarget("rules", manager);
        navigation.searchTarget("ruleSample", ruleSampleModeField);
        navigation.searchTarget("ruleCapture", islandCaptureSwitch);
        navigation.searchTarget("ruleImport", importPack);
        navigation.searchTarget("ruleExport", exportPack);
    }

    private void buildStatusBarSection(LinearLayout root) {
        LinearLayout timePanel = ui.panel();
        hideNotificationIconsSwitch = ui.createSwitch("隐藏其他通知图标（HyperOS 4）");
        timePanel.addView(hideNotificationIconsSwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(timePanel, "仅在 HyperOS 4 焦点显示期间隐藏其他通知图标；焦点收起后恢复。");
        ui.addSettingSubheading(timePanel, "隐藏状态栏时间");
        ui.addSettingSummary(timePanel, "以下三项独立控制对应焦点显示期间的时钟；隐藏时同步隐藏时间旁的分隔线，焦点收起后恢复。");
        hideTimeNormalSwitch = ui.createSwitch("普通焦点隐藏时间");
        hideTimeMediaSwitch = ui.createSwitch("媒体焦点隐藏时间");
        hideTimeDeviceSwitch = ui.createSwitch("设备通知隐藏时间");
        timePanel.addView(hideTimeNormalSwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingDivider(timePanel);
        timePanel.addView(hideTimeMediaSwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingDivider(timePanel);
        timePanel.addView(hideTimeDeviceSwitch, ui.matchWrap(0));
        navigation.addCollapsibleSection(root, "状态栏显示", timePanel);
    }

    private void buildScrollCompatibilitySection(LinearLayout root) {
        LinearLayout delayPanel = ui.panel();
        ui.addSettingSubheading(delayPanel, "文字滚动");
        marqueeUpdateOptimizationSwitch = ui.createSwitch("优化通知刷新时的滚动");
        delayPanel.addView(marqueeUpdateOptimizationSwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(delayPanel, "默认开启。刷新同一条通知时尽量保持滚动。关闭后使用 0.67.0 的滚动刷新方式。");
        ui.addSettingDivider(delayPanel);
        marqueeBounceSwitch = ui.createSwitch("启用往返滚动");
        compatRetrySwitch = ui.createSwitch("兼容重试模式（OS3）");
        delayPanel.addView(marqueeBounceSwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(delayPanel, "开启后文字在两端之间往返滚动；启动延迟用于控制开始滚动前的等待时间。");
        ui.addSettingDivider(delayPanel);
        LinearLayout delayRow = ui.valueRow("滚动启动延迟", "0.2 秒");
        delayValue = (TextView) delayRow.getChildAt(1);
        delayPanel.addView(delayRow, ui.matchWrap(0));
        delaySeekBar = new SeekBar(activity);
        ui.styleSeekBar(delaySeekBar);
        delaySeekBar.setMax(FocusRestoreSettings.MAX_MARQUEE_DELAY_MS / MARQUEE_DELAY_STEP_MS);
        delaySeekBar.setContentDescription("滚动启动延迟");
        delayPanel.addView(delaySeekBar, ui.matchWrap(ui.dp(2)));
        ui.addDefaultRange(delayPanel, "0 秒", (FocusRestoreSettings.MAX_MARQUEE_DELAY_MS / 1000) + " 秒", "滚动启动延迟", () -> {
            pendingDelayMs = DEFAULT_MARQUEE_DELAY_MS;
            delaySeekBar.setProgress(pendingDelayMs / MARQUEE_DELAY_STEP_MS);
            delayValue.setText(String.format(Locale.US, "%.1f 秒", pendingDelayMs / 1000f));
        }, () -> pendingDelayMs == DEFAULT_MARQUEE_DELAY_MS, () -> true);
        ui.addSettingSubheading(delayPanel, "兼容处理");
        delayPanel.addView(compatRetrySwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(delayPanel, "仅适用于 OS3，默认关闭。文字滚动启动后立即停止时，可尝试开启一次额外重试。");
        ui.addSettingDivider(delayPanel);
        interceptElementAnimationSwitch = ui.createSwitch("拦截应用退出/点击时的元素动画（OS3）");
        delayPanel.addView(interceptElementAnimationSwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(delayPanel, "仅适用于 OS3，默认开启。拦截应用与焦点图标之间的元素转场；关闭后恢复系统判断。仍可能出现图标残留。");
        ui.addSettingDivider(delayPanel);
        classicNotificationGlassSwitch = ui.createSwitch("恢复经典控制中心通知玻璃材质（OS4）");
        delayPanel.addView(classicNotificationGlassSwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(delayPanel, "已使用经典控制中心时，尝试恢复通知卡片的玻璃效果。需使用默认主题并开启系统模糊和玻璃材质。更改后请重启系统界面。");
        navigation.addCollapsibleSection(root, "滚动与兼容", delayPanel);
    }

    private void buildDebugSection(LinearLayout root) {
        if (BuildConfig.DEBUG) {
            LinearLayout debugPanel = ui.panel();
            disableIslandPropertySwitch = ui.createSwitch("覆盖 feature.island.debug");
            disableIslandFeatureCacheSwitch = ui.createSwitch("禁用 FEATURE_DYNAMIC_ISLAND");
            debugPanel.addView(disableIslandPropertySwitch, ui.matchWrap(ui.dp(4)));
            ui.addSettingDivider(debugPanel);
            debugPanel.addView(disableIslandFeatureCacheSwitch, ui.matchWrap(0));
            navigation.addCollapsibleSection(root, "内部兼容开关", debugPanel);
            disableIslandPropertySwitch.setChecked(pendingDisableIslandProperty);
            disableIslandFeatureCacheSwitch.setChecked(pendingDisableIslandFeatureCache);
        }
    }

    private void updateExperimentalControls() {
        boolean modeEnabled = display.conversionEnabled();
        ui.setControlEnabled(islandTextModeField,
                modeEnabled);
        if (ruleSectionPanel != null) {
            ruleSectionPanel.setAlpha(modeEnabled ? 1f : 0.42f);
            ruleSectionPanel.setEnabled(modeEnabled);
            for (int index = 0; index < ruleSectionPanel.getChildCount(); index++) {
                View child = ruleSectionPanel.getChildAt(index);
                if (!islandCaptureUi.ownsControl(child)) ui.setChildrenEnabled(child, modeEnabled);
            }
            if (ruleSectionSummary != null) ruleSectionSummary.setText(modeEnabled
                    ? "以下入口用于管理当前超级岛转换的自定义规则。"
                    : "需先开启主页“转换超级岛内容为焦点通知”才能使用规则与最近记录。");
        }
        islandCaptureUi.setConversionEnabled(modeEnabled);
        ui.setControlEnabled(islandRichTextSwitch, modeEnabled);
        if (contentModeSummary != null) contentModeSummary.setText(modeEnabled
                ? "全文本优先显示规则选中的字段。没有有效结果时使用内置全文。左右拼接只取两侧并去重。"
                : "需先开启主页“转换超级岛内容为焦点通知”，才能调整此模式。");
        gestures.updateControls();
        media.updateForBanner(gestures.bannerEnabled());
    }

    private void selectIslandTextMode(int mode) {
        if (pendingIslandTextMode == mode) return;
        pendingIslandTextMode = mode;
        syncIslandTextModeField();
        changed.run();
    }

    private void syncIslandTextModeField() {
        if (islandTextModeField == null) return;
        islandTextModeField.setSelectedPosition(
                pendingIslandTextMode == FocusRestoreSettings.ISLAND_TEXT_MODE_COMPACT ? 1 : 0);
    }

    private void addPageTextWatcher(EditText field, TextWatcher watcher) {
        field.addTextChangedListener(watcher);
        navigation.onPageRelease(() -> field.removeTextChangedListener(watcher));
    }

    /** Keeps a separator field's pending value in sync and saves after typing settles. */
    private TextWatcher separatorWatcher(EditText field, boolean general) {
        return new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (general) pendingGeneralSeparator = s.toString();
                else pendingSideSeparator = s.toString();
                if (field.hasFocus()) scheduleTextSave();
            }
            public void afterTextChanged(Editable s) { }
        };
    }

    /**
     * 文本输入合并保存。
     *
     * <p>真机 0.37.1 日志显示逐字符提交：7 秒窗口内最多 57 次 {@code settings save queued}（本次日志
     * 共 66 次），并逐字符把 {@code islandSideSeparator} 落盘成 {@code '的*@&@*…} 这类半截值。
     * 这里把文本框输入合并成停止输入后 400ms 提交一次；{@code onPause} 强制冲刷，保证离开页面前
     * 最后一次输入不会丢，{@code onDestroy} 丢弃已不可能再提交的回调。
     */
    private void scheduleTextSave() {
        textSavePending = true;
        textSaveHandler.removeCallbacks(textSaveRunnable);
        textSaveHandler.postDelayed(textSaveRunnable, TEXT_SAVE_DEBOUNCE_MS);
    }

    /** 立即提交尚未落盘的文本输入；无待提交内容时不做任何事。 */
    void flushTextSave() {
        if (!textSavePending) return;
        textSaveHandler.removeCallbacks(textSaveRunnable);
        textSavePending = false;
        submit.run();
    }

    void updateModeSpecificControls() {
        boolean os4 = hookMode.getAsInt() == FocusRestoreSettings.HOOK_MODE_OS4;
        ui.setControlEnabled(hideNotificationIconsSwitch, os4);
        ui.setControlEnabled(interceptElementAnimationSwitch, !os4);
        ui.setControlEnabled(classicNotificationGlassSwitch, os4);
        // 保留容器只对 OS4 的左侧图标容器有意义，并且必须依附于总隐藏开关。
        updateExperimentalControls();
    }
    void save(Bundle outState) {
        gestures.save(outState);
        display.save(outState);
        appearance.save(outState);
        media.save(outState);
        outState.putBoolean("m3.hideTimeNormal", pendingHideTimeNormal);
        outState.putBoolean("m3.hideTimeMedia", pendingHideTimeMedia);
        outState.putBoolean("m3.hideTimeDevice", pendingHideTimeDevice);
        outState.putBoolean("m3.interceptElementAnimation", pendingInterceptElementAnimation);
        outState.putBoolean("m3.classicNotificationGlass", pendingClassicNotificationGlass);
        outState.putInt("m3.delay", pendingDelayMs);
        outState.putBoolean("m3.retry", pendingCompatRetry);
        outState.putBoolean("m3.bounce", pendingMarqueeBounce);
        outState.putBoolean("m3.marqueeUpdateOptimization", pendingMarqueeUpdateOptimization);
        outState.putBoolean("m3.islandRichText", pendingIslandRichText);
        outState.putInt("m3.ruleSampleMode", pendingRuleSampleMode);
        outState.putBoolean("m3.islandCaptureEnabled", pendingIslandCaptureEnabled);
        outState.putInt("m3.islandTextMode", pendingIslandTextMode);
        outState.putBoolean("m3.property", pendingDisableIslandProperty);
        outState.putBoolean("m3.cache", pendingDisableIslandFeatureCache);
        outState.putBoolean("m3.hide", pendingHideNotificationIcons);
        outState.putString("m3.general", pendingGeneralSeparator);
        outState.putString("m3.side", pendingSideSeparator);
    }

    void restore(Bundle state) {
        gestures.restore(state);
        display.restore(state);
        appearance.restore(state);
        media.restore(state);
        pendingHideTimeNormal = state.getBoolean("m3.hideTimeNormal", pendingHideTimeNormal);
        pendingHideTimeMedia = state.getBoolean("m3.hideTimeMedia", pendingHideTimeMedia);
        pendingHideTimeDevice = state.getBoolean("m3.hideTimeDevice", pendingHideTimeDevice);
        pendingInterceptElementAnimation = state.getBoolean("m3.interceptElementAnimation",
                pendingInterceptElementAnimation);
        pendingClassicNotificationGlass = state.getBoolean("m3.classicNotificationGlass",
                pendingClassicNotificationGlass);
        pendingDelayMs = state.getInt("m3.delay", pendingDelayMs);
        pendingCompatRetry = state.getBoolean("m3.retry", pendingCompatRetry);
        pendingMarqueeBounce = state.getBoolean("m3.bounce", pendingMarqueeBounce);
        pendingMarqueeUpdateOptimization = state.getBoolean("m3.marqueeUpdateOptimization", pendingMarqueeUpdateOptimization);
        pendingIslandRichText = state.getBoolean("m3.islandRichText", pendingIslandRichText);
        pendingRuleSampleMode = FocusRestoreSettings.normalizeRuleSampleMode(
                state.getInt("m3.ruleSampleMode", pendingRuleSampleMode));
        pendingIslandCaptureEnabled = state.getBoolean("m3.islandCaptureEnabled", pendingIslandCaptureEnabled);
        pendingIslandTextMode = state.getInt("m3.islandTextMode", pendingIslandTextMode);
        pendingDisableIslandProperty = state.getBoolean("m3.property", pendingDisableIslandProperty);
        pendingDisableIslandFeatureCache = state.getBoolean("m3.cache", pendingDisableIslandFeatureCache);
        pendingHideNotificationIcons = state.getBoolean("m3.hide", pendingHideNotificationIcons);
        pendingGeneralSeparator = state.getString("m3.general", pendingGeneralSeparator);
        pendingSideSeparator = state.getString("m3.side", pendingSideSeparator);
    }

    void load(FocusRestoreSettings settings) {
        gestures.load(settings);
        display.load(settings);
        appearance.load(settings);
        media.load(settings);
        pendingHideTimeNormal = settings.hideTimeNormal;
        pendingHideTimeMedia = settings.hideTimeMedia;
        pendingHideTimeDevice = settings.hideTimeDevice;
        pendingInterceptElementAnimation = settings.interceptElementAnimation;
        pendingClassicNotificationGlass = settings.classicNotificationGlass;
        pendingDelayMs = settings.marqueeDelayMs;
        pendingCompatRetry = settings.compatRetry;
        pendingMarqueeBounce = settings.marqueeBounce;
        pendingMarqueeUpdateOptimization = settings.marqueeUpdateOptimization;
        pendingIslandRichText = settings.islandRichText;
        pendingRuleSampleMode = settings.ruleSampleMode;
        pendingIslandCaptureEnabled = settings.islandCaptureEnabled;
        pendingIslandTextMode = settings.islandTextMode;
        pendingDisableIslandProperty = settings.disableIslandProperty;
        pendingDisableIslandFeatureCache = settings.disableIslandFeatureCache;
        pendingHideNotificationIcons = settings.hideNotificationIcons;
        pendingGeneralSeparator = settings.islandGeneralSeparator;
        pendingSideSeparator = settings.islandSideSeparator;
    }

    void apply(FocusRestoreSettings.Editor editor) {
        gestures.apply(editor);
        display.apply(editor);
        appearance.apply(editor);
        media.apply(editor);
        editor.hideTimeNormal(pendingHideTimeNormal);
        editor.hideTimeMedia(pendingHideTimeMedia);
        editor.hideTimeDevice(pendingHideTimeDevice);
        editor.interceptElementAnimation(pendingInterceptElementAnimation);
        editor.classicNotificationGlass(pendingClassicNotificationGlass);
        editor.marqueeDelayMs(pendingDelayMs);
        editor.compatRetry(pendingCompatRetry);
        editor.marqueeBounce(pendingMarqueeBounce);
        editor.marqueeUpdateOptimization(pendingMarqueeUpdateOptimization);
        editor.islandRichText(pendingIslandRichText);
        editor.ruleSampleMode(pendingRuleSampleMode);
        editor.islandCaptureEnabled(pendingIslandCaptureEnabled);
        editor.disableIslandProperty(pendingDisableIslandProperty);
        editor.disableIslandFeatureCache(pendingDisableIslandFeatureCache);
        editor.hideNotificationIcons(pendingHideNotificationIcons);
        editor.islandTextMode(pendingIslandTextMode);
        editor.islandGeneralSeparator(pendingGeneralSeparator);
        editor.islandSideSeparator(pendingSideSeparator);
    }

    void captureInputs() {
        display.captureInputs();
        if (generalSeparatorInput != null) pendingGeneralSeparator = generalSeparatorInput.getText().toString();
        if (sideSeparatorInput != null) pendingSideSeparator = sideSeparatorInput.getText().toString();
    }

    void detach() {
        gestures.detach();
        display.detach();
        appearance.detach();
        media.detach();
        delaySeekBar = null;
        delayValue = null;
        compatRetrySwitch = null;
        marqueeBounceSwitch = null;
        marqueeUpdateOptimizationSwitch = null;
        islandRichTextSwitch = null;
        islandTextModeField = null;
        disableIslandPropertySwitch = null;
        disableIslandFeatureCacheSwitch = null;
        hideNotificationIconsSwitch = null;
        contentModeSummary = null;
        generalSeparatorInput = null;
        sideSeparatorInput = null;
        ruleSectionPanel = null;
        ruleSectionSummary = null;
        ruleSampleModeField = null;
        islandCaptureSwitch = null;
        hideTimeNormalSwitch = null;
        hideTimeMediaSwitch = null;
        hideTimeDeviceSwitch = null;
        interceptElementAnimationSwitch = null;
        classicNotificationGlassSwitch = null;
    }

    void bindSearch() {
        gestures.bindSearch();
        navigation.searchTarget("contentMode", islandTextModeField);
        navigation.searchTarget("richText", islandRichTextSwitch);
        navigation.searchTarget("generalSeparator", generalSeparatorInput);
        navigation.searchTarget("sideSeparator", sideSeparatorInput);
        navigation.searchTarget("hideIcons", hideNotificationIconsSwitch);
        navigation.searchTarget("hideTimeNormal", hideTimeNormalSwitch);
        navigation.searchTarget("hideTimeMedia", hideTimeMediaSwitch);
        navigation.searchTarget("hideTimeDevice", hideTimeDeviceSwitch);
        navigation.searchTarget("bounce", marqueeBounceSwitch);
        navigation.searchTarget("marquee_update_optimization", marqueeUpdateOptimizationSwitch);
        navigation.searchTarget("delay", delaySeekBar);
        navigation.searchTarget("retry", compatRetrySwitch);
        navigation.searchTarget("elementAnimation", interceptElementAnimationSwitch);
        navigation.searchTarget("classicNotificationGlass", classicNotificationGlassSwitch);
        navigation.searchTarget("debugProperty", disableIslandPropertySwitch);
        navigation.searchTarget("debugFeature", disableIslandFeatureCacheSwitch);
    }

    void installListeners() {
        gestures.installListeners();
        if (delaySeekBar != null) delaySeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                int d = p * MARQUEE_DELAY_STEP_MS;
                if (delayValue != null) delayValue.setText(String.format(Locale.US, "%.1f 秒", d / 1000f));
                if (user) pendingDelayMs = d;
                ui.refreshDefaultActions();
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { changed.run(); }
        });
        if (compatRetrySwitch != null) compatRetrySwitch.setOnCheckedChangeListener((b, c) -> { pendingCompatRetry = c; changed.run(); });
        if (marqueeBounceSwitch != null) marqueeBounceSwitch.setOnCheckedChangeListener((b, c) -> { pendingMarqueeBounce = c; changed.run(); });
        if (marqueeUpdateOptimizationSwitch != null) {
            marqueeUpdateOptimizationSwitch.setOnCheckedChangeListener((button, checked) -> {
                pendingMarqueeUpdateOptimization = checked;
                changed.run();
            });
        }
        if (islandRichTextSwitch != null) islandRichTextSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingIslandRichText = c;
            changed.run();
        });
        if (islandCaptureSwitch != null) islandCaptureSwitch.setOnCheckedChangeListener((button, checked) -> {
            pendingIslandCaptureEnabled = checked;
            islandCaptureUi.setBackgroundEnabled(checked);
            changed.run();
        });
        if (generalSeparatorInput != null) {
            addPageTextWatcher(generalSeparatorInput, separatorWatcher(generalSeparatorInput, true));
        }
        if (sideSeparatorInput != null) {
            addPageTextWatcher(sideSeparatorInput, separatorWatcher(sideSeparatorInput, false));
        }
        if (disableIslandPropertySwitch != null) disableIslandPropertySwitch.setOnCheckedChangeListener((b, c) -> { pendingDisableIslandProperty = c; changed.run(); });
        if (disableIslandFeatureCacheSwitch != null) disableIslandFeatureCacheSwitch.setOnCheckedChangeListener((b, c) -> { pendingDisableIslandFeatureCache = c; changed.run(); });
        if (hideNotificationIconsSwitch != null) hideNotificationIconsSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingHideNotificationIcons = c;
            updateModeSpecificControls();
            changed.run();
        });
        if (hideTimeNormalSwitch != null) hideTimeNormalSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingHideTimeNormal = c;
            changed.run();
        });
        if (hideTimeMediaSwitch != null) hideTimeMediaSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingHideTimeMedia = c;
            changed.run();
        });
        if (hideTimeDeviceSwitch != null) hideTimeDeviceSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingHideTimeDevice = c;
            changed.run();
        });
        if (interceptElementAnimationSwitch != null) {
            interceptElementAnimationSwitch.setOnCheckedChangeListener((b, c) -> {
                pendingInterceptElementAnimation = c;
                changed.run();
            });
        }
        classicNotificationGlassSwitch.setOnCheckedChangeListener((b, checked) -> {
            pendingClassicNotificationGlass = checked;
            changed.run();
        });
    }

    void syncControls() {
        gestures.syncControls();
        hideNotificationIconsSwitch.setChecked(pendingHideNotificationIcons);
        islandRichTextSwitch.setChecked(pendingIslandRichText);
        ruleSampleModeField.setSelectedPosition(pendingRuleSampleMode);
        islandCaptureSwitch.setChecked(pendingIslandCaptureEnabled);
        islandCaptureUi.setBackgroundEnabled(pendingIslandCaptureEnabled);
        syncIslandTextModeField();
        hideTimeNormalSwitch.setChecked(pendingHideTimeNormal);
        hideTimeMediaSwitch.setChecked(pendingHideTimeMedia);
        hideTimeDeviceSwitch.setChecked(pendingHideTimeDevice);
        interceptElementAnimationSwitch.setChecked(pendingInterceptElementAnimation);
        classicNotificationGlassSwitch.setChecked(pendingClassicNotificationGlass);
        marqueeBounceSwitch.setChecked(pendingMarqueeBounce);
        marqueeUpdateOptimizationSwitch.setChecked(pendingMarqueeUpdateOptimization);
        compatRetrySwitch.setChecked(pendingCompatRetry);
        delaySeekBar.setProgress(pendingDelayMs / MARQUEE_DELAY_STEP_MS);
        delayValue.setText(String.format(Locale.US, "%.1f 秒", pendingDelayMs / 1000f));
        updateModeSpecificControls();
    }
}
