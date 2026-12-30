/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.app.Activity;
import android.app.Dialog;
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
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/** 图标顺序、自适应小图标和焦点分隔线的控件及待保存值。 */
final class SettingsAppearanceSection {
    private static final String TAG = FocusHookDiagnostics.TAG;
    private final Activity activity;
    private final SettingsUi ui;
    private final SettingsNavigation navigation;
    private final SettingsModal modal;
    private final IntSupplier hookMode;
    private final BooleanSupplier destroyed;
    private final Runnable changed;

    SettingsAppearanceSection(Activity activity, SettingsUi ui, SettingsNavigation navigation,
            SettingsModal modal, IntSupplier hookMode, BooleanSupplier destroyed, Runnable changed) {
        this.activity = activity;
        this.ui = ui;
        this.navigation = navigation;
        this.modal = modal;
        this.hookMode = hookMode;
        this.destroyed = destroyed;
        this.changed = changed;
    }

    void finishDrag() {
        if (focusIconDragHandler != null) focusIconDragHandler.finish(false);
    }

    private boolean appearanceResourceFailureLogged;
    private Switch showFocusDividerSwitch;
    private SeekBar focusIconSizeSeekBar;
    private SeekBar focusIconTextGapSeekBar;
    private SeekBar focusDividerStartSeekBar;
    private SeekBar focusDividerEndSeekBar;
    private SeekBar focusDividerWidthSeekBar;
    private SettingsUi.ChoiceButton focusDividerStyleField;
    private LinearLayout focusDividerOptionsPanel;
    private Switch tintIslandIconSwitch;
    private Switch autoFallbackSmallIconSwitch;
    private Switch skipUnadaptedColorSmallIconSwitch;
    private View adaptiveSmallIconThresholdsButton;
    private static final String[] ICON_TYPE_LABELS = {"应用图标", "焦点专用图标", "通知小图标", "超级岛解析图标"};
    private LinearLayout focusIconOrderContainer;
    private SettingsSortRows focusIconDragHandler;
    private Switch tintDeviceIconSwitch;
    private TextView dividerSummary;
    private boolean pendingShowFocusDivider;
    private boolean pendingTintIslandIcon;
    private boolean pendingAutoFallbackSmallIcon;
    private boolean pendingSkipUnadaptedColorSmallIcon;
    private boolean pendingUseSmallIconFallback;
    private int pendingFocusIconPriority;
    private int pendingFocusIconSizeDp;
    private int pendingAdaptiveSmallIconCoverage;
    private int pendingAdaptiveSmallIconRadius;
    private int pendingIconDominantColorPercent;
    private int pendingFocusIconTextGapDp;
    private int pendingFocusDividerStartDp;
    private int pendingFocusDividerEndDp;
    private int pendingFocusDividerWidthDp;
    private int pendingFocusDividerStyle;
    private boolean pendingTintDeviceIcon;

    private void buildFocusDividerControls(LinearLayout panel) {
        focusDividerStyleField = ui.choiceButton("分隔线样式", new String[]{"竖线 │", "圆点 ·", "斜线 /", "短横线 −"},
                pendingFocusDividerStyle, position -> {
                    if (pendingFocusDividerStyle == position) return;
                    pendingFocusDividerStyle = position;
                    changed.run();
                });
        panel.addView(focusDividerStyleField, ui.matchWrap(ui.dp(4)));
        float nativeStart = FocusSystemDimensions.dimensionDp(activity,
                "status_bar_notification_padding_end", 4f, hookMode.getAsInt());
        float nativeEnd = FocusSystemDimensions.dimensionDp(activity,
                "focused_notif_view_padding_start", 6f, hookMode.getAsInt());
        float nativeWidth = FocusSystemDimensions.dimensionDp(activity,
                "line_width", 1.3799744f, hookMode.getAsInt());
        ui.addSettingDivider(panel);
        focusDividerStartSeekBar = appearanceSlider(panel, "分隔线前间距（时间侧）", -24, 24,
                pendingFocusDividerStartDp, value -> pendingFocusDividerStartDp = value,
                FocusRestoreSettings.AUTO_FOCUS_DIVIDER_SPACING_DP,
                FocusRestoreSettings.DEFAULT_FOCUS_DIVIDER_START_DP, nativeStart);
        ui.addSettingDivider(panel);
        focusDividerEndSeekBar = appearanceSlider(panel, "分隔线后间距（焦点侧）", -24, 24,
                pendingFocusDividerEndDp, value -> pendingFocusDividerEndDp = value,
                FocusRestoreSettings.AUTO_FOCUS_DIVIDER_SPACING_DP,
                FocusRestoreSettings.DEFAULT_FOCUS_DIVIDER_END_DP, nativeEnd);
        ui.addSettingDivider(panel);
        focusDividerWidthSeekBar = appearanceSlider(panel, "分隔线粗细", 1, 4,
                pendingFocusDividerWidthDp, value -> pendingFocusDividerWidthDp = value, 0, 0, nativeWidth);
        panel.addView(ui.text("负间距允许重叠；点击下方文字恢复默认或跟随系统。",
                13, ui.COLOR_TEXT_SECONDARY), ui.matchWrap(ui.dp(4)));
    }

    private SeekBar appearanceSlider(LinearLayout panel, String label, int min, int max, int initial,
            IntConsumer update, int automatic, int defaultValue, float systemDp) {
        LinearLayout row = ui.valueRow(label, "");
        TextView valueLabel = (TextView) row.getChildAt(1);
        panel.addView(row, ui.matchWrap(ui.dp(4)));
        SeekBar slider = new SeekBar(activity);
        ui.styleSeekBar(slider);
        slider.setMax(max - min);
        slider.setContentDescription(label);
        IntConsumer apply = value -> {
            update.accept(value);
            float displayed = value == automatic ? systemDp : value;
            // 自动是独立状态；滑块只显示实际数值，定位时绝不把自动值写回设置。
            slider.setProgress(Math.max(0, Math.min(max - min, Math.round(displayed) - min)));
            setAppearanceValue(valueLabel, value, automatic, systemDp);
        };
        final int[] current = {initial};
        apply.accept(initial);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar bar, int position, boolean fromUser) {
                if (!fromUser) return;
                int value = min + position;
                current[0] = value;
                update.accept(value);
                setAppearanceValue(valueLabel, value, automatic, systemDp);
                ui.refreshDefaultActions();
                changed.run();
            }
            public void onStartTrackingTouch(SeekBar bar) {
                // 点在当前自动位置也可改为明确数值，无需先挪动一格。
                int value = min + bar.getProgress();
                current[0] = value;
                update.accept(value);
                setAppearanceValue(valueLabel, value, automatic, systemDp);
                ui.refreshDefaultActions();
            }
            public void onStopTrackingTouch(SeekBar bar) { changed.run(); }
        });
        panel.addView(slider, ui.matchWrap(ui.dp(2)));
        LinearLayout endpoints = ui.rangeRow(min + " dp", max + " dp");
        LinearLayout actions = new LinearLayout(activity);
        actions.setGravity(Gravity.CENTER);
        if (defaultValue != automatic) {
            actions.addView(ui.defaultAction("默认", label, () -> {
                current[0] = defaultValue;
                apply.accept(defaultValue);
            }, () -> current[0] == defaultValue, () -> slider.isEnabled()));
        }
        actions.addView(ui.defaultAction(defaultValue == automatic ? "跟随系统（默认）" : "跟随系统",
                label, () -> { current[0] = automatic; apply.accept(automatic); },
                () -> current[0] == automatic, () -> slider.isEnabled()));
        endpoints.addView(actions, 1);
        panel.addView(endpoints, ui.matchWrap(0));
        return slider;
    }

    private void setAppearanceValue(TextView label, int value, int automatic, float systemDp) {
        if (value != automatic) { label.setText(value + " dp"); return; }
        String number = String.format(Locale.US, "%.2f", systemDp).replaceAll("\\.?0+$", "");
        label.setText(number + " dp");
    }

    private float systemDimensionDp(String name, float fallback) {
        // 来源：作者授权的 OS3/OS4 SystemUI，已核实资源名见 FocusIconStyler / OS3FocusDivider。
        // 普通设置进程读取已安装 SystemUI 的资源；不可读时显示已核实参考 ROM 值并记录降级。
        try {
            android.content.res.Resources resources = activity.getPackageManager()
                    .getResourcesForApplication("com.android.systemui");
            int id = resources.getIdentifier(name, "dimen", "com.android.systemui");
            if (id != 0) return resources.getDimension(id) / resources.getDisplayMetrics().density;
            throw new IllegalStateException("missing SystemUI dimension: " + name);
        } catch (Exception failure) {
            if (!appearanceResourceFailureLogged) {
                appearanceResourceFailureLogged = true;
                android.util.Log.w(TAG, "settings appearance dimension unavailable; showing reference ROM defaults", failure);
            }
            return fallback;
        }
    }

    void build(LinearLayout root) {
        LinearLayout iconPanel = ui.panel();
        ui.addSettingSubheading(iconPanel, "图标来源");
        iconPanel.addView(ui.text("焦点图标优先级（按住拖动排序）", 15, ui.COLOR_TEXT_PRIMARY), ui.matchWrap(ui.dp(4)));
        focusIconOrderContainer = new LinearLayout(activity);
        // 首尾换位按手指到行中心判定，无需预留半行高的大留白。
        focusIconOrderContainer.setPadding(0, ui.dp(6), 0, ui.dp(6));
        focusIconOrderContainer.setOrientation(LinearLayout.VERTICAL);
        iconPanel.addView(focusIconOrderContainer, ui.matchWrap(ui.dp(8)));
        rebuildFocusIconOrderRows();
        focusIconDragHandler = new SettingsSortRows(ui, focusIconOrderContainer, this::moveFocusIcon);
        iconPanel.addView(ui.text("以下两个开关仅处理通知小图标（smallIcon）。如果显示为白块，可降低通知小图标的优先级，或开启对应的跳过选项。",
                13, ui.COLOR_TEXT_SECONDARY), ui.matchWrap(ui.dp(8)));
        autoFallbackSmallIconSwitch = ui.createSwitch("自动跳过呈白块的通知小图标");
        iconPanel.addView(autoFallbackSmallIconSwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(iconPanel, "通知小图标原图为纯白实心块，或反色后只剩实心轮廓时，按上方顺序尝试下一个可用图标。识别出的彩色图案由下方开关处理。");
        skipUnadaptedColorSmallIconSwitch = ui.createSwitch("跳过未适配的彩色通知小图标");
        iconPanel.addView(skipUnadaptedColorSmallIconSwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(iconPanel, "如果反色会让通知小图标丢失彩色图案，关闭时保留原色，开启时按上方顺序尝试下一个可用图标。");
        Button thresholdButton = ui.actionButton("图标识别阈值", ui.COLOR_SURFACE_HIGH, ui.COLOR_PRIMARY);
        thresholdButton.setOnClickListener(view -> showAdaptiveSmallIconThresholds());
        adaptiveSmallIconThresholdsButton = thresholdButton;
        iconPanel.addView(thresholdButton, ui.matchWrap(ui.dp(4)));
        tintIslandIconSwitch = ui.createSwitch("超级岛解析图标与通知小图标跟随状态栏反色");
        ui.addSettingDivider(iconPanel);
        ui.addSettingSubheading(iconPanel, "图标颜色");
        iconPanel.addView(tintIslandIconSwitch, ui.matchWrap(ui.dp(4)));
        iconPanel.addView(ui.text("应用图标保留原色；焦点专用图标沿用通知浅深版本。",
                13, ui.COLOR_TEXT_SECONDARY), ui.matchWrap(ui.dp(8)));
        ui.addSettingDivider(iconPanel);
        tintDeviceIconSwitch = ui.createSwitch("设备通知图标跟随状态栏反色");
        iconPanel.addView(tintDeviceIconSwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(iconPanel, "仅影响设备通知图标；关闭保留原色，不参与上方图标排序。");
        ui.addSettingSubheading(iconPanel, "图标尺寸与间距");
        focusIconSizeSeekBar = appearanceSlider(iconPanel, "焦点图标尺寸", 1, 32,
                pendingFocusIconSizeDp, value -> pendingFocusIconSizeDp = value, 0,
                FocusRestoreSettings.DEFAULT_FOCUS_ICON_SIZE_DP,
                systemDimensionDp("focused_notif_icon_size", 16f));
        ui.addSettingDivider(iconPanel);
        focusIconTextGapSeekBar = appearanceSlider(iconPanel, "图标与文字间距", 0, 24,
                pendingFocusIconTextGapDp, value -> pendingFocusIconTextGapDp = value,
                FocusRestoreSettings.DEFAULT_FOCUS_ICON_TEXT_GAP_DP,
                FocusRestoreSettings.DEFAULT_FOCUS_ICON_TEXT_GAP_DP,
                FocusSystemDimensions.iconTextGapDp(activity, hookMode.getAsInt()));
        ui.addSettingSubheading(iconPanel, "焦点分隔线");
        showFocusDividerSwitch = ui.createSwitch("显示焦点分隔线");
        iconPanel.addView(showFocusDividerSwitch, ui.matchWrap(ui.dp(4)));
        dividerSummary = ui.addSettingSummary(iconPanel, "");
        focusDividerOptionsPanel = new LinearLayout(activity);
        focusDividerOptionsPanel.setOrientation(LinearLayout.VERTICAL);
        buildFocusDividerControls(focusDividerOptionsPanel);
        iconPanel.addView(focusDividerOptionsPanel, ui.matchWrap(ui.dp(8)));
        navigation.addCollapsibleSection(root, "图标与分隔线", iconPanel);
    }

    private void rebuildFocusIconOrderRows() {
        if (focusIconOrderContainer == null) return;
        focusIconOrderContainer.removeAllViews();
        int[] order = FocusIconPriority.order(pendingFocusIconPriority);
        for (int slot = 0; slot < order.length; slot++) {
            String label = ICON_TYPE_LABELS[order[slot]];
            LinearLayout row = SettingsSortRows.card(ui, ui.text((slot + 1) + ". " + label, 15, ui.COLOR_TEXT_PRIMARY));
            row.setContentDescription(label + "，第 " + (slot + 1) + " 位，按住可拖动排序");
            SettingsSortRows.accessibleMoves(row, slot, order.length, this::moveFocusIcon);
            focusIconOrderContainer.addView(row, ui.matchWrap(ui.dp(4)));
        }
    }

    private void moveFocusIcon(int from, int to) {
        int[] order = FocusIconPriority.order(pendingFocusIconPriority);
        int moved = order[from];
        if (from < to) System.arraycopy(order, from + 1, order, from, to - from);
        else if (from > to) System.arraycopy(order, to, order, to + 1, from - to);
        order[to] = moved;
        int priority = FocusIconPriority.indexOf(order);
        if (priority < 0 || priority == pendingFocusIconPriority) return;
        pendingFocusIconPriority = priority;
        pendingUseSmallIconFallback = FocusIconPriority.smallFirst(priority);
        rebuildFocusIconOrderRows();
        changed.run();
    }

    private void showAdaptiveSmallIconThresholds() {
        if (destroyed.getAsBoolean() || activity.isFinishing() || modal.isShowing()) return;
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(ui.roundedBg(ui.COLOR_SURFACE_HIGH, 12));
        panel.setForceDarkAllowed(false);
        panel.setPadding(ui.dp(20), ui.dp(18), ui.dp(16), ui.dp(16));
        TextView title = ui.text("图标识别阈值", 18, ui.COLOR_TEXT_PRIMARY);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        panel.addView(title, ui.matchWrap(ui.dp(8)));
        ui.addSettingSummary(panel, "自适应小图标的覆盖率和半径须同时满足。");
        SeekBar coverage = smallIconPercentSlider(panel, "最低不透明覆盖率",
                FocusRestoreSettings.MIN_ADAPTIVE_SMALL_ICON_COVERAGE, pendingAdaptiveSmallIconCoverage);
        SeekBar radius = smallIconPercentSlider(panel, "中心不透明区域半径",
                FocusRestoreSettings.MIN_ADAPTIVE_SMALL_ICON_RADIUS, pendingAdaptiveSmallIconRadius);
        SeekBar dominant = smallIconPercentSlider(panel, "单色主色占比",
                FocusRestoreSettings.MIN_ICON_DOMINANT_COLOR_PERCENT, pendingIconDominantColorPercent);
        ui.addSettingSummary(panel, "数值越高，越容易识别为彩色。用于超级岛图标和满足实心判定的通知小图标。");

        LinearLayout actions = new LinearLayout(activity);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button reset = ui.actionButton("恢复默认", Color.TRANSPARENT, ui.COLOR_PRIMARY);
        reset.setOnClickListener(view -> {
            coverage.setProgress(FocusRestoreSettings.DEFAULT_ADAPTIVE_SMALL_ICON_COVERAGE
                    - FocusRestoreSettings.MIN_ADAPTIVE_SMALL_ICON_COVERAGE);
            radius.setProgress(FocusRestoreSettings.DEFAULT_ADAPTIVE_SMALL_ICON_RADIUS
                    - FocusRestoreSettings.MIN_ADAPTIVE_SMALL_ICON_RADIUS);
            dominant.setProgress(FocusRestoreSettings.DEFAULT_ICON_DOMINANT_COLOR_PERCENT
                    - FocusRestoreSettings.MIN_ICON_DOMINANT_COLOR_PERCENT);
        });
        actions.addView(reset, new LinearLayout.LayoutParams(-2, ui.dp(40)));
        actions.addView(new View(activity), new LinearLayout.LayoutParams(0, 0, 1f));
        Button cancel = ui.actionButton("取消", Color.TRANSPARENT, ui.COLOR_TEXT_SECONDARY);
        cancel.setOnClickListener(view -> dialog.dismiss());
        actions.addView(cancel, new LinearLayout.LayoutParams(-2, ui.dp(40)));
        Button apply = ui.actionButton("应用", ui.COLOR_PRIMARY, Color.WHITE);
        // 底部有三个操作，缩小横向留白以适配窄屏和大字号。
        for (Button button : new Button[]{reset, cancel, apply}) {
            button.setPaddingRelative(ui.dp(10), 0, ui.dp(10), 0);
        }
        apply.setOnClickListener(view -> {
            pendingAdaptiveSmallIconCoverage = coverage.getProgress()
                    + FocusRestoreSettings.MIN_ADAPTIVE_SMALL_ICON_COVERAGE;
            pendingAdaptiveSmallIconRadius = radius.getProgress()
                    + FocusRestoreSettings.MIN_ADAPTIVE_SMALL_ICON_RADIUS;
            pendingIconDominantColorPercent = dominant.getProgress()
                    + FocusRestoreSettings.MIN_ICON_DOMINANT_COLOR_PERCENT;
            dialog.dismiss();
            changed.run();
        });
        LinearLayout.LayoutParams applyParams = new LinearLayout.LayoutParams(-2, ui.dp(40));
        applyParams.setMarginStart(ui.dp(8));
        actions.addView(apply, applyParams);
        panel.addView(actions, ui.matchWrap(ui.dp(12)));

        modal.showing(dialog, null);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(panel);
        dialog.setContentView(scroll);
        Window window = dialog.getWindow();
        if (window != null) window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dialog.show();
        if (window != null) {
            int width = (int) (activity.getResources().getDisplayMetrics().widthPixels * 0.86f);
            window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    private SeekBar smallIconPercentSlider(LinearLayout panel, String label, int min, int value) {
        LinearLayout row = ui.valueRow(label, value + "%");
        TextView valueLabel = (TextView) row.getChildAt(1);
        panel.addView(row, ui.matchWrap(ui.dp(8)));
        SeekBar slider = new SeekBar(activity);
        ui.styleSeekBar(slider);
        slider.setContentDescription(label);
        slider.setMax(100 - min);
        slider.setProgress(value - min);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                valueLabel.setText((progress + min) + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        panel.addView(slider, ui.matchWrap(ui.dp(2)));
        panel.addView(ui.rangeRow(min + "%", "100%"), ui.matchWrap(ui.dp(4)));
        return slider;
    }

    private void updateFocusDividerControls() {
        if (focusDividerOptionsPanel == null) return;
        if (dividerSummary != null) dividerSummary.setText(pendingShowFocusDivider
                ? "样式与尺寸仅影响时间和焦点之间的分隔线；启用隐藏时间时，该分隔线也会隐藏。"
                : "需先开启“显示焦点分隔线”，才能调整下方样式与尺寸；关闭后保留配置。");
        focusDividerOptionsPanel.setAlpha(pendingShowFocusDivider ? 1f : 0.42f);
        ui.setChildrenEnabled(focusDividerOptionsPanel, pendingShowFocusDivider);
    }
    void save(Bundle outState) {
        outState.putBoolean("m3.divider", pendingShowFocusDivider);
        outState.putInt("m3.focusIconSizeDp", pendingFocusIconSizeDp);
        outState.putInt("m3.adaptiveSmallIconCoverage", pendingAdaptiveSmallIconCoverage);
        outState.putInt("m3.adaptiveSmallIconRadius", pendingAdaptiveSmallIconRadius);
        outState.putInt("m3.iconDominantColorPercent", pendingIconDominantColorPercent);
        outState.putInt("m3.focusIconTextGapDp", pendingFocusIconTextGapDp);
        outState.putInt("m3.focusDividerStartOffsetDp", pendingFocusDividerStartDp);
        outState.putInt("m3.focusDividerEndOffsetDp", pendingFocusDividerEndDp);
        outState.putInt("m3.focusDividerWidthDp", pendingFocusDividerWidthDp);
        outState.putInt("m3.focusDividerStyle", pendingFocusDividerStyle);
        outState.putBoolean("m3.tintIslandIcon", pendingTintIslandIcon);
        outState.putBoolean("m3.autoFallbackSmallIcon", pendingAutoFallbackSmallIcon);
        outState.putBoolean("m3.skipUnadaptedColorSmallIcon", pendingSkipUnadaptedColorSmallIcon);
        outState.putBoolean("m3.useSmallIconFallback", pendingUseSmallIconFallback);
        outState.putInt("m3.focusIconPriority", pendingFocusIconPriority);
        outState.putBoolean("m3.tintDeviceIcon", pendingTintDeviceIcon);
    }

    void restore(Bundle state) {
        pendingShowFocusDivider = state.getBoolean("m3.divider", pendingShowFocusDivider);
        // 旧 Bundle 缺外观字段时保留已加载值；恢复数据也须遵守可保存范围。
        pendingFocusIconSizeDp = FocusRestoreSettings.normalizeFocusIconSizeDp(
                state.getInt("m3.focusIconSizeDp", pendingFocusIconSizeDp));
        pendingAdaptiveSmallIconCoverage = FocusRestoreSettings.normalizeAdaptiveSmallIconCoverage(
                state.getInt("m3.adaptiveSmallIconCoverage", pendingAdaptiveSmallIconCoverage));
        pendingAdaptiveSmallIconRadius = FocusRestoreSettings.normalizeAdaptiveSmallIconRadius(
                state.getInt("m3.adaptiveSmallIconRadius", pendingAdaptiveSmallIconRadius));
        pendingIconDominantColorPercent = FocusRestoreSettings.normalizeIconDominantColorPercent(
                state.getInt("m3.iconDominantColorPercent", pendingIconDominantColorPercent));
        pendingFocusIconTextGapDp = FocusRestoreSettings.normalizeFocusIconTextGapDp(
                state.getInt("m3.focusIconTextGapDp", pendingFocusIconTextGapDp));
        pendingFocusDividerStartDp = state.containsKey("m3.focusDividerStartOffsetDp")
                ? FocusRestoreSettings.normalizeFocusDividerSpacingDp(
                        state.getInt("m3.focusDividerStartOffsetDp", pendingFocusDividerStartDp))
                : state.containsKey("m3.focusDividerStartDp")
                        ? FocusRestoreSettings.migrateLegacyDividerSpacing(
                                state.getInt("m3.focusDividerStartDp", -1)) : pendingFocusDividerStartDp;
        pendingFocusDividerEndDp = state.containsKey("m3.focusDividerEndOffsetDp")
                ? FocusRestoreSettings.normalizeFocusDividerSpacingDp(
                        state.getInt("m3.focusDividerEndOffsetDp", pendingFocusDividerEndDp))
                : state.containsKey("m3.focusDividerEndDp")
                        ? FocusRestoreSettings.migrateLegacyDividerSpacing(
                                state.getInt("m3.focusDividerEndDp", -1)) : pendingFocusDividerEndDp;
        pendingFocusDividerWidthDp = FocusRestoreSettings.normalizeFocusDividerWidthDp(
                state.getInt("m3.focusDividerWidthDp", pendingFocusDividerWidthDp));
        pendingFocusDividerStyle = FocusRestoreSettings.normalizeFocusDividerStyle(
                state.getInt("m3.focusDividerStyle", pendingFocusDividerStyle));
        // 旧 Activity 状态的开关只用于一次性迁移首尾位置，不恢复或保存该开关。
        pendingFocusIconPriority = FocusIconPriority.migrate(
                state.getInt("m3.focusIconPriority", pendingFocusIconPriority),
                state.getBoolean("m3.showIslandIcon", false));
        pendingTintDeviceIcon = state.getBoolean("m3.tintDeviceIcon", pendingTintDeviceIcon);
        pendingTintIslandIcon = state.getBoolean("m3.tintIslandIcon", pendingTintIslandIcon);
        pendingAutoFallbackSmallIcon = state.getBoolean("m3.autoFallbackSmallIcon", pendingAutoFallbackSmallIcon);
        pendingSkipUnadaptedColorSmallIcon = state.getBoolean("m3.skipUnadaptedColorSmallIcon",
                pendingSkipUnadaptedColorSmallIcon);
        pendingUseSmallIconFallback = state.getBoolean("m3.useSmallIconFallback",
                pendingUseSmallIconFallback);
    }

    void load(FocusRestoreSettings settings) {
        pendingShowFocusDivider = settings.showFocusDivider;
        pendingFocusIconSizeDp = settings.focusIconSizeDp;
        pendingAdaptiveSmallIconCoverage = settings.adaptiveSmallIconCoverage;
        pendingAdaptiveSmallIconRadius = settings.adaptiveSmallIconRadius;
        pendingIconDominantColorPercent = settings.iconDominantColorPercent;
        pendingFocusIconTextGapDp = settings.focusIconTextGapDp;
        pendingFocusDividerStartDp = settings.focusDividerStartDp;
        pendingFocusDividerEndDp = settings.focusDividerEndDp;
        pendingFocusDividerWidthDp = settings.focusDividerWidthDp;
        pendingFocusDividerStyle = settings.focusDividerStyle;
        pendingTintIslandIcon = settings.tintIslandIcon;
        pendingAutoFallbackSmallIcon = settings.autoFallbackSmallIcon;
        pendingSkipUnadaptedColorSmallIcon = settings.skipUnadaptedColorSmallIcon;
        pendingUseSmallIconFallback = settings.useSmallIconFallback;
        pendingFocusIconPriority = settings.focusIconPriority;
        pendingTintDeviceIcon = settings.tintDeviceIcon;
    }

    void apply(FocusRestoreSettings.Editor editor) {
        editor.showFocusDivider(pendingShowFocusDivider);
        editor.focusIconSizeDp(pendingFocusIconSizeDp);
        editor.adaptiveSmallIconCoverage(pendingAdaptiveSmallIconCoverage);
        editor.adaptiveSmallIconRadius(pendingAdaptiveSmallIconRadius);
        editor.iconDominantColorPercent(pendingIconDominantColorPercent);
        editor.focusIconTextGapDp(pendingFocusIconTextGapDp);
        editor.focusDividerStartDp(pendingFocusDividerStartDp);
        editor.focusDividerEndDp(pendingFocusDividerEndDp);
        editor.focusDividerWidthDp(pendingFocusDividerWidthDp);
        editor.focusDividerStyle(pendingFocusDividerStyle);
        editor.tintIslandIcon(pendingTintIslandIcon);
        editor.autoFallbackSmallIcon(pendingAutoFallbackSmallIcon);
        editor.skipUnadaptedColorSmallIcon(pendingSkipUnadaptedColorSmallIcon);
        editor.useSmallIconFallback(pendingUseSmallIconFallback);
        editor.focusIconPriority(pendingFocusIconPriority);
        editor.tintDeviceIcon(pendingTintDeviceIcon);
    }

    void detach() {
        showFocusDividerSwitch = null;
        focusIconSizeSeekBar = null;
        focusIconTextGapSeekBar = null;
        focusDividerStartSeekBar = null;
        focusDividerEndSeekBar = null;
        focusDividerWidthSeekBar = null;
        focusDividerStyleField = null;
        focusDividerOptionsPanel = null;
        tintIslandIconSwitch = null;
        autoFallbackSmallIconSwitch = null;
        skipUnadaptedColorSmallIconSwitch = null;
        adaptiveSmallIconThresholdsButton = null;
        if (focusIconDragHandler != null) focusIconDragHandler.unbind();
        focusIconDragHandler = null;
        focusIconOrderContainer = null;
        tintDeviceIconSwitch = null;
        dividerSummary = null;
    }

    void bindSearch() {
        navigation.searchTarget("iconOrder", focusIconOrderContainer);
        navigation.searchTarget("iconTint", tintIslandIconSwitch);
        navigation.searchTarget("autoFallbackSmallIcon", autoFallbackSmallIconSwitch);
        navigation.searchTarget("skipUnadaptedColorSmallIcon", skipUnadaptedColorSmallIconSwitch);
        navigation.searchTarget("adaptiveSmallIconThresholds", adaptiveSmallIconThresholdsButton);
        navigation.searchTarget("deviceTint", tintDeviceIconSwitch);
        navigation.searchTarget("iconSize", focusIconSizeSeekBar);
        navigation.searchTarget("iconGap", focusIconTextGapSeekBar);
        navigation.searchTarget("divider", showFocusDividerSwitch);
        navigation.searchTarget("dividerStyle", focusDividerStyleField);
        navigation.searchTarget("dividerStart", focusDividerStartSeekBar);
        navigation.searchTarget("dividerEnd", focusDividerEndSeekBar);
        navigation.searchTarget("dividerWidth", focusDividerWidthSeekBar);
    }

    void installListeners() {
        if (tintIslandIconSwitch != null) tintIslandIconSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingTintIslandIcon = c;
            changed.run();
        });
        if (autoFallbackSmallIconSwitch != null) autoFallbackSmallIconSwitch.setOnCheckedChangeListener((button, checked) -> {
            pendingAutoFallbackSmallIcon = checked;
            changed.run();
        });
        if (skipUnadaptedColorSmallIconSwitch != null) {
            skipUnadaptedColorSmallIconSwitch.setOnCheckedChangeListener((button, checked) -> {
                pendingSkipUnadaptedColorSmallIcon = checked;
                changed.run();
            });
        }
        if (tintDeviceIconSwitch != null) tintDeviceIconSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingTintDeviceIcon = c;
            changed.run();
        });
        if (showFocusDividerSwitch != null) showFocusDividerSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingShowFocusDivider = c;
            updateFocusDividerControls();
            changed.run();
        });
    }

    void syncControls() {
        showFocusDividerSwitch.setChecked(pendingShowFocusDivider);
        tintIslandIconSwitch.setChecked(pendingTintIslandIcon);
        autoFallbackSmallIconSwitch.setChecked(pendingAutoFallbackSmallIcon);
        skipUnadaptedColorSmallIconSwitch.setChecked(pendingSkipUnadaptedColorSmallIcon);
        tintDeviceIconSwitch.setChecked(pendingTintDeviceIcon);
        updateFocusDividerControls();
    }
}
