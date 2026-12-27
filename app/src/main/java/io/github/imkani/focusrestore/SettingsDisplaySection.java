/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.app.Activity;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

/** 高级页的转换、显示宽度、到期和两份应用名单。 */
final class SettingsDisplaySection {
    private static final int DEFAULT_WIDTH_DP = FocusRestoreSettings.DEFAULT_WIDTH_DP;
    private static final int MIN_WIDTH_DP = FocusRestoreSettings.MIN_WIDTH_DP;
    private static final int MAX_WIDTH_DP = FocusRestoreSettings.MAX_WIDTH_DP;
    private static final int MAX_LANDSCAPE_WIDTH_DP = FocusRestoreSettings.MAX_LANDSCAPE_WIDTH_DP;
    private final Activity activity;
    private final SettingsUi ui;
    private final SettingsNavigation navigation;
    private final SettingsPackagePicker packagePicker;
    private final Runnable changed;
    private final Runnable onConversionChanged;
    private final Runnable onTextEdited;

    SettingsDisplaySection(Activity activity, SettingsUi ui, SettingsNavigation navigation,
            SettingsPackagePicker packagePicker, Runnable changed, Runnable onConversionChanged,
            Runnable onTextEdited) {
        this.activity = activity;
        this.ui = ui;
        this.navigation = navigation;
        this.packagePicker = packagePicker;
        this.changed = changed;
        this.onConversionChanged = onConversionChanged;
        this.onTextEdited = onTextEdited;
    }

    boolean conversionEnabled() {
        return pendingIslandCompat;
    }

    int forceCount() {
        return pendingForcePackages.size();
    }

    int timeoutCount() {
        return pendingTimeoutExemptPackages.size();
    }

    void refreshSavedLists(FocusRestoreSettings settings) {
        pendingForcePackages = new HashSet<>(settings.islandForcePackages);
        updateForcePackagesButton();
        pendingTimeoutExemptPackages = new HashSet<>(settings.focusTimeoutExemptPackages);
        updateTimeoutExemptButton();
    }

    private Switch manualWidthSwitch;
    private SeekBar widthSeekBar;
    private SeekBar landscapeWidthSeekBar;
    private TextView widthValue;
    private View widthValueRow;
    private View landscapeWidthValueRow;
    private Switch islandCompatSwitch;
    private EditText focusMaxDisplayInput;
    private TextView focusMaxDisplayValue;
    private Switch showExpiredFocusIconSwitch;
    private int pendingWidthLandscapeDp;
    private boolean pendingManual;
    private boolean pendingIslandCompat;
    private int pendingWidthDp;
    private float pendingFocusMaxDisplaySeconds;
    private boolean pendingShowExpiredFocusIcon;
    private boolean focusMaxDisplaySyncing;
    private Set<String> pendingForcePackages = new HashSet<>();
    private Set<String> pendingTimeoutExemptPackages = new HashSet<>();
    private Button forcePackagesButton;
    private Button timeoutExemptButton;

    void build(LinearLayout root) {
        LinearLayout islandPanel = ui.panel();
        islandCompatSwitch = ui.createSwitch("转换超级岛内容为焦点通知");
        islandPanel.addView(islandCompatSwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(islandPanel, "尝试转换符合条件的超级岛内容，原生焦点默认优先。解析方式和连接符见高级页“内容解析与拼接”。");
        ui.addSettingDivider(islandPanel);

        forcePackagesButton = new Button(activity);
        forcePackagesButton.setText(forcePackagesLabel());
        forcePackagesButton.setAllCaps(false);
        forcePackagesButton.setTextSize(14);
        ui.flattenButton(forcePackagesButton);
        forcePackagesButton.setMinHeight(ui.dp(52));
        forcePackagesButton.setOnClickListener(v -> showForcePackagesDialog(false));
        islandPanel.addView(forcePackagesButton, ui.matchWrap(0));
        ui.addSettingSummary(islandPanel, "需开启上方转换开关；名单内应用有可转换内容时优先转换，与超时豁免名单独立。");
        navigation.addCollapsibleSection(root, "超级岛转换", islandPanel);

        LinearLayout focusPanel = ui.panel();
        manualWidthSwitch = ui.createSwitch("限制焦点通知宽度");
        focusPanel.addView(manualWidthSwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(focusPanel, "开启后按下方数值限制显示宽度；关闭后跟随系统。触控范围在高级页独立设置。");
        LinearLayout widthRow = ui.valueRow("最大宽度", pendingWidthDp + " dp");
        widthValueRow = widthRow;
        widthValue = (TextView) widthRow.getChildAt(1);
        focusPanel.addView(widthRow, ui.matchWrap(0));
        widthSeekBar = new SeekBar(activity);
        ui.styleSeekBar(widthSeekBar);
        widthSeekBar.setMax(MAX_WIDTH_DP - MIN_WIDTH_DP);
        // 与 appearanceSlider 一致，读屏需要可区分的用途标签。
        widthSeekBar.setContentDescription("最大宽度");
        focusPanel.addView(widthSeekBar, ui.matchWrap(ui.dp(2)));
        ui.addDefaultRange(focusPanel, MIN_WIDTH_DP + " dp", MAX_WIDTH_DP + " dp", "最大宽度", () -> {
            pendingWidthDp = DEFAULT_WIDTH_DP;
            widthSeekBar.setProgress(DEFAULT_WIDTH_DP - MIN_WIDTH_DP);
            widthValue.setText(pendingWidthDp + " dp");
        }, () -> pendingWidthDp == DEFAULT_WIDTH_DP, () -> pendingManual);
        ui.addSettingDivider(focusPanel);
        LinearLayout landscapeWidthRow = ui.valueRow("横屏最大宽度", pendingWidthLandscapeDp + " dp");
        landscapeWidthValueRow = landscapeWidthRow;
        focusPanel.addView(landscapeWidthRow, ui.matchWrap(ui.dp(2)));
        landscapeWidthSeekBar = new SeekBar(activity);
        ui.styleSeekBar(landscapeWidthSeekBar);
        landscapeWidthSeekBar.setMax(MAX_LANDSCAPE_WIDTH_DP - MIN_WIDTH_DP);
        landscapeWidthSeekBar.setContentDescription("横屏最大宽度");
        landscapeWidthSeekBar.setProgress(pendingWidthLandscapeDp - MIN_WIDTH_DP);
        landscapeWidthSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                pendingWidthLandscapeDp = MIN_WIDTH_DP + value;
                ui.refreshDefaultActions();
                ((TextView) landscapeWidthRow.getChildAt(1)).setText(pendingWidthLandscapeDp + " dp");
                if (fromUser) changed.run();
            }
            public void onStartTrackingTouch(SeekBar bar) { }
            public void onStopTrackingTouch(SeekBar bar) { }
        });
        focusPanel.addView(landscapeWidthSeekBar, ui.matchWrap(ui.dp(2)));
        ui.addDefaultRange(focusPanel, MIN_WIDTH_DP + " dp", MAX_LANDSCAPE_WIDTH_DP + " dp", "横屏最大宽度", () -> {
            pendingWidthLandscapeDp = FocusRestoreSettings.DEFAULT_WIDTH_LANDSCAPE_DP;
            landscapeWidthSeekBar.setProgress(pendingWidthLandscapeDp - MIN_WIDTH_DP);
            ((TextView) landscapeWidthRow.getChildAt(1)).setText(pendingWidthLandscapeDp + " dp");
        }, () -> pendingWidthLandscapeDp == FocusRestoreSettings.DEFAULT_WIDTH_LANDSCAPE_DP, () -> pendingManual);
        ui.addSettingSubheading(focusPanel, "显示时长");
        LinearLayout maxDisplayRow = ui.valueRow("最大显示时间（秒）", maxDisplayValue());
        focusMaxDisplayValue = (TextView) maxDisplayRow.getChildAt(1);
        focusPanel.addView(maxDisplayRow, ui.matchWrap(ui.dp(4)));
        focusMaxDisplayInput = ui.input("0 = 不限制，2 - 3600 秒");
        focusMaxDisplayInput.setInputType(InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        focusMaxDisplayInput.setText(FocusRestoreSettings.formatMaxDisplaySeconds(
                pendingFocusMaxDisplaySeconds));
        focusPanel.addView(focusMaxDisplayInput, ui.matchWrap(ui.dp(4)));
        ui.addDefaultRange(focusPanel, "", "", "最大显示时间", () -> {
            pendingFocusMaxDisplaySeconds = FocusRestoreSettings.DEFAULT_FOCUS_MAX_DISPLAY_SECONDS;
            syncFocusMaxDisplayInput();
        }, () -> pendingFocusMaxDisplaySeconds == FocusRestoreSettings.DEFAULT_FOCUS_MAX_DISPLAY_SECONDS, () -> true);
        focusPanel.addView(ui.text(
                "到期收起焦点并保留原通知。时长支持两位小数。",
                13, ui.COLOR_TEXT_SECONDARY), ui.matchWrap(ui.dp(6)));
        ui.addSettingDivider(focusPanel);
        showExpiredFocusIconSwitch = ui.createSwitch("超时后显示普通通知图标");
        showExpiredFocusIconSwitch.setChecked(pendingShowExpiredFocusIcon);
        focusPanel.addView(showExpiredFocusIconSwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(focusPanel, "焦点收起后，交由系统按普通通知的优先级和数量上限显示小图标。");
        ui.addSettingDivider(focusPanel);
        timeoutExemptButton = new Button(activity);
        timeoutExemptButton.setText(timeoutExemptLabel());
        timeoutExemptButton.setAllCaps(false);
        timeoutExemptButton.setTextSize(14);
        ui.flattenButton(timeoutExemptButton);
        timeoutExemptButton.setMinHeight(ui.dp(52));
        timeoutExemptButton.setOnClickListener(v -> showForcePackagesDialog(true));
        focusPanel.addView(timeoutExemptButton, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(focusPanel, "名单内应用不受本模块的最大显示时间限制，仍按系统原有规则显示。");

        navigation.addCollapsibleSection(root, "显示宽度与时长", focusPanel);

        manualWidthSwitch.setChecked(pendingManual);
        widthSeekBar.setProgress(pendingWidthDp - MIN_WIDTH_DP);
        widthValue.setText(pendingWidthDp + " dp");
        islandCompatSwitch.setChecked(pendingIslandCompat);
        updateWidthControls();
        updateForcePackagesButton();
        updateTimeoutExemptButton();
    }

    private String forcePackagesLabel() {
        return pendingForcePackages.isEmpty()
                ? "强制转换白名单（未选择）"
                : "强制转换白名单（已选 " + pendingForcePackages.size() + " 个应用）";
    }

    private void updateForcePackagesButton() {
        if (forcePackagesButton == null) return;
        boolean enabled = pendingIslandCompat;
        forcePackagesButton.setEnabled(enabled);
        forcePackagesButton.setAlpha(enabled ? 1f : 0.38f);
        forcePackagesButton.setText(forcePackagesLabel());
        forcePackagesButton.setTextColor(enabled ? ui.COLOR_PRIMARY : ui.COLOR_TEXT_SECONDARY);
        forcePackagesButton.setBackground(ui.roundedBg(enabled ? ui.COLOR_PRIMARY_LIGHT : ui.COLOR_SURFACE_HIGH, 12));
    }

    private String timeoutExemptLabel() {
        return pendingTimeoutExemptPackages.isEmpty()
                ? "最大显示时间豁免应用（未选择）"
                : "最大显示时间豁免应用（已选 " + pendingTimeoutExemptPackages.size() + " 个应用）";
    }

    private void updateTimeoutExemptButton() {
        if (timeoutExemptButton == null) return;
        timeoutExemptButton.setText(timeoutExemptLabel());
        timeoutExemptButton.setTextColor(ui.COLOR_TEXT_SECONDARY);
        timeoutExemptButton.setBackground(ui.roundedBg(ui.COLOR_SURFACE_HIGH, 12));
    }

    /** Rewrites the seconds field with the normalized value without re-entering its watcher. */
    private void syncFocusMaxDisplayInput() {
        if (focusMaxDisplayInput == null || focusMaxDisplaySyncing) return;
        pendingFocusMaxDisplaySeconds =
                FocusRestoreSettings.normalizeMaxDisplaySeconds(pendingFocusMaxDisplaySeconds);
        String text = FocusRestoreSettings.formatMaxDisplaySeconds(pendingFocusMaxDisplaySeconds);
        updateMaxDisplayValue();
        if (text.contentEquals(focusMaxDisplayInput.getText().toString())) return;
        focusMaxDisplaySyncing = true;
        try {
            focusMaxDisplayInput.setText(text);
            focusMaxDisplayInput.setSelection(text.length());
        } finally {
            focusMaxDisplaySyncing = false;
        }
    }

    private String maxDisplayValue() {
        return pendingFocusMaxDisplaySeconds <= 0f ? "不限制"
                : FocusRestoreSettings.formatMaxDisplaySeconds(pendingFocusMaxDisplaySeconds) + " 秒";
    }

    private void updateMaxDisplayValue() {
        ui.refreshDefaultActions();
        if (focusMaxDisplayValue != null) focusMaxDisplayValue.setText(maxDisplayValue());
    }

    private void updateWidthControls() {
        boolean enabled = pendingManual;
        // 横竖屏显示宽度共用限制开关，关闭时都禁用编辑并保留已保存值。
        if (widthSeekBar != null) { widthSeekBar.setEnabled(enabled); widthSeekBar.setAlpha(enabled ? 1f : 0.38f); }
        if (landscapeWidthSeekBar != null) { landscapeWidthSeekBar.setEnabled(enabled); landscapeWidthSeekBar.setAlpha(enabled ? 1f : 0.38f); }
        if (widthValueRow != null) { widthValueRow.setEnabled(enabled); widthValueRow.setAlpha(enabled ? 1f : 0.38f); }
        if (landscapeWidthValueRow != null) { landscapeWidthValueRow.setEnabled(enabled); landscapeWidthValueRow.setAlpha(enabled ? 1f : 0.38f); }
        if (widthValueRow != null) ui.setChildrenEnabled(widthValueRow, enabled);
        if (landscapeWidthValueRow != null) ui.setChildrenEnabled(landscapeWidthValueRow, enabled);
        if (widthValue != null) { widthValue.setEnabled(enabled); widthValue.setAlpha(enabled ? 1f : 0.38f); }
    }

    private void showForcePackagesDialog(boolean exempt) {
        if (!exempt && !pendingIslandCompat) return;
        packagePicker.showPackagePicker(exempt ? "最大显示时间豁免应用" : "强制转换超级岛应用",
                exempt ? pendingTimeoutExemptPackages : pendingForcePackages, selected -> {
                    Set<String> sanitized = new HashSet<>(InputLimits.sanitizePackages(selected));
                    if (exempt) {
                        pendingTimeoutExemptPackages = sanitized;
                        updateTimeoutExemptButton();
                    } else {
                        pendingForcePackages = sanitized;
                        updateForcePackagesButton();
                    }
                    changed.run();
                });
    }
    void save(Bundle outState) {
        outState.putBoolean("m3.manual", pendingManual);
        outState.putInt("m3.width", pendingWidthDp);
        outState.putInt("m3.widthLandscape", pendingWidthLandscapeDp);
        outState.putBoolean("m3.island", pendingIslandCompat);
        outState.putFloat("m3.focusMaxSeconds", pendingFocusMaxDisplaySeconds);
        outState.putBoolean("m3.showExpiredFocusIcon", pendingShowExpiredFocusIcon);
        outState.putStringArrayList("m3.packages", new ArrayList<>(pendingForcePackages));
        outState.putStringArrayList("m3.timeoutExempt",
                new ArrayList<>(pendingTimeoutExemptPackages));
    }

    void restore(Bundle state) {
        pendingManual = state.getBoolean("m3.manual", pendingManual);
        pendingWidthDp = state.getInt("m3.width", pendingWidthDp);
        pendingWidthLandscapeDp = state.getInt("m3.widthLandscape", pendingWidthLandscapeDp);
        pendingIslandCompat = state.getBoolean("m3.island", pendingIslandCompat);
        pendingFocusMaxDisplaySeconds = state.getFloat("m3.focusMaxSeconds",
                pendingFocusMaxDisplaySeconds);
        pendingShowExpiredFocusIcon = state.getBoolean("m3.showExpiredFocusIcon", pendingShowExpiredFocusIcon);
        ArrayList<String> packages = state.getStringArrayList("m3.packages");
        if (packages != null) {
            pendingForcePackages = new HashSet<>(InputLimits.sanitizePackages(
                    new java.util.LinkedHashSet<>(packages)));
        }
        ArrayList<String> timeoutExempt = state.getStringArrayList("m3.timeoutExempt");
        if (timeoutExempt != null) {
            pendingTimeoutExemptPackages = new HashSet<>(InputLimits.sanitizePackages(
                    new java.util.LinkedHashSet<>(timeoutExempt)));
        }
    }

    void load(FocusRestoreSettings settings) {
        pendingManual = settings.limitWidth;
        pendingWidthDp = settings.widthDp;
        pendingWidthLandscapeDp = settings.widthLandscapeDp;
        pendingIslandCompat = settings.islandCompat;
        pendingFocusMaxDisplaySeconds = settings.focusMaxDisplaySeconds;
        pendingShowExpiredFocusIcon = settings.showExpiredFocusIcon;
        pendingForcePackages = new HashSet<>(settings.islandForcePackages);
        pendingTimeoutExemptPackages = new HashSet<>(settings.focusTimeoutExemptPackages);
    }

    void apply(FocusRestoreSettings.Editor editor) {
        editor.limitWidth(pendingManual);
        editor.widthDp(pendingWidthDp);
        editor.widthLandscapeDp(pendingWidthLandscapeDp);
        editor.islandCompat(pendingIslandCompat);
        editor.focusMaxDisplaySeconds(pendingFocusMaxDisplaySeconds);
        editor.showExpiredFocusIcon(pendingShowExpiredFocusIcon);
        editor.islandForcePackages(pendingForcePackages);
        editor.focusTimeoutExemptPackages(pendingTimeoutExemptPackages);
    }

    void captureInputs() {
        if (focusMaxDisplayInput != null) {
            pendingFocusMaxDisplaySeconds = FocusRestoreSettings.parseMaxDisplaySeconds(
                    focusMaxDisplayInput.getText().toString(), pendingFocusMaxDisplaySeconds);
        }
    }

    void detach() {
        manualWidthSwitch = null;
        widthSeekBar = null;
        landscapeWidthSeekBar = null;
        widthValue = null;
        widthValueRow = null;
        landscapeWidthValueRow = null;
        islandCompatSwitch = null;
        focusMaxDisplayInput = null;
        focusMaxDisplayValue = null;
        showExpiredFocusIconSwitch = null;
        forcePackagesButton = null;
        timeoutExemptButton = null;
    }

    void bindSearch() {
        navigation.searchTarget("island", islandCompatSwitch);
        navigation.searchTarget("forcePackages", forcePackagesButton);
        navigation.searchTarget("limitWidth", manualWidthSwitch);
        navigation.searchTarget("width", widthValueRow);
        navigation.searchTarget("landscapeWidth", landscapeWidthValueRow);
        navigation.searchTarget("maxDisplay", focusMaxDisplayInput);
        navigation.searchTarget("showExpiredFocusIcon", showExpiredFocusIconSwitch);
        navigation.searchTarget("timeoutExempt", timeoutExemptButton);
    }

    void installListeners() {
        if (manualWidthSwitch != null) manualWidthSwitch.setOnCheckedChangeListener((b, checked) -> {
            pendingManual = checked; updateWidthControls(); changed.run();
        });
        if (widthSeekBar != null) widthSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean user) {
                int w = MIN_WIDTH_DP + p;
                if (widthValue != null) widthValue.setText(w + " dp");
                if (user) pendingWidthDp = w;
                ui.refreshDefaultActions();
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { changed.run(); }
        });
        if (islandCompatSwitch != null) islandCompatSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingIslandCompat = c;
            updateForcePackagesButton();
            onConversionChanged.run();
            changed.run();
        });
        if (focusMaxDisplayInput != null) {
            focusMaxDisplayInput.setOnFocusChangeListener((v, hasFocus) -> {
                if (!hasFocus) syncFocusMaxDisplayInput();
            });
            EditText input = focusMaxDisplayInput;
            TextWatcher watcher = new TextWatcher() {
                public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
                public void onTextChanged(CharSequence s, int start, int before, int count) {
                    if (focusMaxDisplaySyncing) return;
                    float parsed = FocusRestoreSettings.parseMaxDisplaySeconds(
                            s.toString(), pendingFocusMaxDisplaySeconds);
                    if (parsed == pendingFocusMaxDisplaySeconds) return;
                    pendingFocusMaxDisplaySeconds = parsed;
                    updateMaxDisplayValue();
                    if (focusMaxDisplayInput.hasFocus()) onTextEdited.run();
                }
                public void afterTextChanged(Editable s) { }
            };
            input.addTextChangedListener(watcher);
            navigation.onPageRelease(() -> input.removeTextChangedListener(watcher));
        }
        if (showExpiredFocusIconSwitch != null) {
            showExpiredFocusIconSwitch.setOnCheckedChangeListener((button, checked) -> {
                pendingShowExpiredFocusIcon = checked;
                changed.run();
            });
        }
    }
}
