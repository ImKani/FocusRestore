/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import static io.github.imkani.focusrestore.FocusRestoreSettings.MAX_LANDSCAPE_WIDTH_DP;
import static io.github.imkani.focusrestore.FocusRestoreSettings.MAX_WIDTH_DP;
import static io.github.imkani.focusrestore.FocusRestoreSettings.MIN_WIDTH_DP;

import android.app.Activity;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Locale;
import java.util.function.IntSupplier;

/** 高级页的横幅、短按互斥、长按、滑动和触控宽度。 */
final class SettingsGestureSection {
    private final Activity activity;
    private final SettingsUi ui;
    private final SettingsNavigation navigation;
    private final IntSupplier hookMode;
    private final Runnable changed;
    private final Runnable updateInterdependentControls;

    SettingsGestureSection(Activity activity, SettingsUi ui, SettingsNavigation navigation, IntSupplier hookMode,
            Runnable changed, Runnable updateInterdependentControls) {
        this.activity = activity;
        this.ui = ui;
        this.navigation = navigation;
        this.hookMode = hookMode;
        this.changed = changed;
        this.updateInterdependentControls = updateInterdependentControls;
    }

    boolean bannerEnabled() {
        return pendingIndependentFocusBanner;
    }

    private Switch allowFocusClickSwitch;
    private Switch notificationRowClickFallbackSwitch;
    private Switch independentFocusBannerSwitch;
    private Switch advancedMaterialSwitch;
    private Switch longPressNotificationRowClickSwitch;
    private Switch focusSwipeEnabledSwitch;
    private Switch adaptiveFocusWidthSwitch;
    private Switch customTouchWidthSwitch;
    private LinearLayout touchWidthOptionsPanel;
    private SeekBar touchWidthSeekBar;
    private SeekBar touchWidthLandscapeSeekBar;
    private TextView touchWidthValue;
    private TextView touchWidthLandscapeValue;
    private SeekBar longPressSecondsSeekBar;
    private TextView longPressSecondsValue;
    private TextView longPressSecondsLabel;
    private TextView legacyClickSummary;
    private SettingsUi.ChoiceButton bannerBackgroundField;
    private boolean pendingSpecialBannerNormalBackground;
    private boolean pendingAdvancedMaterialEnabled;
    private boolean pendingAllowFocusClick;
    private boolean pendingNotificationRowClickFallback;
    private boolean pendingIndependentFocusBanner;
    private boolean pendingLongPressNotificationRowClick;
    private boolean pendingFocusSwipeEnabled;
    private boolean pendingCustomTouchWidth;
    private boolean pendingAdaptiveFocusWidth;
    private int pendingTouchWidthDp;
    private int pendingTouchWidthLandscapeDp;
    private float pendingLongPressSeconds;

    void buildInteractionSection(LinearLayout root) {
        LinearLayout interactionPanel = ui.panel();
        ui.addSettingSubheading(interactionPanel, "短按");
        independentFocusBannerSwitch = ui.createSwitch("点击焦点通知展开横幅（实验性）");
        interactionPanel.addView(independentFocusBannerSwitch, ui.matchWrap(ui.dp(4)));
        interactionPanel.addView(ui.text(
                "点击外侧收起横幅。",
                13, ui.COLOR_TEXT_SECONDARY), ui.matchWrap(ui.dp(8)));
        ui.addSettingDivider(interactionPanel);

        bannerBackgroundField = ui.choiceButton("通知横幅背景",
                new String[]{"统一使用纯色背景", "使用普通通知背景"},
                pendingSpecialBannerNormalBackground ? 0 : 1,
                position -> selectBannerBackground(position == 0));
        interactionPanel.addView(bannerBackgroundField, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(interactionPanel, "需开启上方“点击展开横幅”。媒体使用封面背景，点击方式见“媒体焦点”。");
        advancedMaterialSwitch = ui.createSwitch("高级材质接入（实验性）");
        interactionPanel.addView(advancedMaterialSwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(interactionPanel, "默认关闭。仅在选择“使用普通通知背景”后生效，尝试跟随系统模糊或玻璃材质；关闭或系统不支持时保留原背景。玻璃边缘效果仍待验证。");
        ui.addSettingSubheading(interactionPanel, "长按");
        // 长按直接走通知列表点击，不能归入短按横幅子项或旧点击互斥链。
        longPressNotificationRowClickSwitch = ui.createSwitch("长按焦点通知模拟通知列表点击（实验性）");
        interactionPanel.addView(longPressNotificationRowClickSwitch, ui.matchWrap(ui.dp(4)));
        interactionPanel.addView(ui.text(
                "长按直接打开通知，独立于短按。",
                13, ui.COLOR_TEXT_SECONDARY), ui.matchWrap(ui.dp(4)));
        LinearLayout longPressRow = ui.valueRow("长按时间", String.format(Locale.US,
                "%.1f 秒", pendingLongPressSeconds));
        longPressSecondsLabel = (TextView) longPressRow.getChildAt(0);
        longPressSecondsValue = (TextView) longPressRow.getChildAt(1);
        interactionPanel.addView(longPressRow, ui.matchWrap(ui.dp(4)));
        longPressSecondsSeekBar = new SeekBar(activity);
        ui.styleSeekBar(longPressSecondsSeekBar);
        // 与宽度限制共用控件样式；每格 0.1 秒，端点严格对应 0.2 和 10 秒。
        longPressSecondsSeekBar.setMax(98);
        longPressSecondsSeekBar.setProgress(Math.round(pendingLongPressSeconds * 10f) - 2);
        longPressSecondsSeekBar.setContentDescription("长按时间");
        interactionPanel.addView(longPressSecondsSeekBar, ui.matchWrap(ui.dp(2)));
        ui.addDefaultRange(interactionPanel, "0.2 秒", "10 秒", "长按时间", () -> {
            pendingLongPressSeconds = FocusRestoreSettings.DEFAULT_LONG_PRESS_SECONDS;
            longPressSecondsSeekBar.setProgress(Math.round(pendingLongPressSeconds * 10f) - 2);
            longPressSecondsValue.setText(String.format(Locale.US, "%.1f 秒", pendingLongPressSeconds));
        }, () -> pendingLongPressSeconds == FocusRestoreSettings.DEFAULT_LONG_PRESS_SECONDS, () -> pendingLongPressNotificationRowClick);
        ui.addSettingSubheading(interactionPanel, "左右滑动");
        focusSwipeEnabledSwitch = ui.createSwitch("左右滑动切换和收起焦点通知（实验性）");
        interactionPanel.addView(focusSwipeEnabledSwitch, ui.matchWrap(ui.dp(4)));
        adaptiveFocusWidthSwitch = ui.createSwitch("空间不足时仅显示焦点图标（OS4，实验性）");
        interactionPanel.addView(adaptiveFocusWidthSwitch, ui.matchWrap(ui.dp(4)));
        interactionPanel.addView(ui.text(
                "左右滑动切换；空白位置收起，再滑可恢复。通知仍保留。",
                13, ui.COLOR_TEXT_SECONDARY), ui.matchWrap(ui.dp(8)));
        ui.addSettingSubheading(interactionPanel, "旧版点击兼容");
        legacyClickSummary = ui.addSettingSummary(interactionPanel, "");
        allowFocusClickSwitch = ui.createSwitch("旧版：打开通知内容（实验性）");
        notificationRowClickFallbackSwitch = ui.createSwitch(
                "直接打开失败时模拟通知列表点击（实验性）");
        interactionPanel.addView(allowFocusClickSwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(interactionPanel, "需先关闭“点击展开横幅”；不影响独立的长按功能。");
        ui.addSettingDivider(interactionPanel);
        interactionPanel.addView(notificationRowClickFallbackSwitch, ui.matchWrap(0));
        ui.addSettingSummary(interactionPanel, "仅用于旧版直接打开的失败兜底，需同时开启上方“旧版：打开通知内容”。");
        navigation.addCollapsibleSection(root, "点击与手势", interactionPanel);
    }

    void buildTouchSection(LinearLayout root) {
        LinearLayout touchPanel = ui.panel();
        customTouchWidthSwitch = ui.createSwitch("自定义焦点触控范围");
        touchPanel.addView(customTouchWidthSwitch, ui.matchWrap(ui.dp(4)));
        touchPanel.addView(ui.text("关闭时使用实际显示区域；开启后扩展操作范围，不改变显示宽度。",
                13, ui.COLOR_TEXT_SECONDARY), ui.matchWrap(ui.dp(8)));
        touchWidthOptionsPanel = new LinearLayout(activity);
        touchWidthOptionsPanel.setOrientation(LinearLayout.VERTICAL);
        LinearLayout touchPortraitRow = ui.valueRow("竖屏触控宽度", pendingTouchWidthDp + " dp");
        touchWidthValue = (TextView) touchPortraitRow.getChildAt(1);
        touchWidthOptionsPanel.addView(touchPortraitRow, ui.matchWrap(0));
        touchWidthSeekBar = new SeekBar(activity);
        ui.styleSeekBar(touchWidthSeekBar);
        touchWidthSeekBar.setMax(MAX_WIDTH_DP - MIN_WIDTH_DP);
        touchWidthSeekBar.setProgress(pendingTouchWidthDp - MIN_WIDTH_DP);
        touchWidthSeekBar.setContentDescription("竖屏触控宽度");
        touchWidthOptionsPanel.addView(touchWidthSeekBar, ui.matchWrap(ui.dp(2)));
        ui.addDefaultRange(touchWidthOptionsPanel, MIN_WIDTH_DP + " dp", MAX_WIDTH_DP + " dp", "竖屏触控宽度", () -> {
            pendingTouchWidthDp = FocusRestoreSettings.DEFAULT_TOUCH_WIDTH_DP;
            touchWidthSeekBar.setProgress(pendingTouchWidthDp - MIN_WIDTH_DP);
            touchWidthValue.setText(pendingTouchWidthDp + " dp");
        }, () -> pendingTouchWidthDp == FocusRestoreSettings.DEFAULT_TOUCH_WIDTH_DP, () -> pendingCustomTouchWidth);
        ui.addSettingDivider(touchWidthOptionsPanel);
        LinearLayout touchLandscapeRow = ui.valueRow("横屏触控宽度", pendingTouchWidthLandscapeDp + " dp");
        touchWidthLandscapeValue = (TextView) touchLandscapeRow.getChildAt(1);
        touchWidthOptionsPanel.addView(touchLandscapeRow, ui.matchWrap(0));
        touchWidthLandscapeSeekBar = new SeekBar(activity);
        ui.styleSeekBar(touchWidthLandscapeSeekBar);
        touchWidthLandscapeSeekBar.setMax(MAX_LANDSCAPE_WIDTH_DP - MIN_WIDTH_DP);
        touchWidthLandscapeSeekBar.setProgress(pendingTouchWidthLandscapeDp - MIN_WIDTH_DP);
        touchWidthLandscapeSeekBar.setContentDescription("横屏触控宽度");
        touchWidthOptionsPanel.addView(touchWidthLandscapeSeekBar, ui.matchWrap(ui.dp(2)));
        ui.addDefaultRange(touchWidthOptionsPanel, MIN_WIDTH_DP + " dp", MAX_LANDSCAPE_WIDTH_DP + " dp", "横屏触控宽度", () -> {
            pendingTouchWidthLandscapeDp = FocusRestoreSettings.DEFAULT_TOUCH_WIDTH_LANDSCAPE_DP;
            touchWidthLandscapeSeekBar.setProgress(pendingTouchWidthLandscapeDp - MIN_WIDTH_DP);
            touchWidthLandscapeValue.setText(pendingTouchWidthLandscapeDp + " dp");
        }, () -> pendingTouchWidthLandscapeDp == FocusRestoreSettings.DEFAULT_TOUCH_WIDTH_LANDSCAPE_DP, () -> pendingCustomTouchWidth);
        touchPanel.addView(touchWidthOptionsPanel, ui.matchWrap(0));
        navigation.addCollapsibleSection(root, "触控范围", touchPanel);
        customTouchWidthSwitch.setChecked(pendingCustomTouchWidth);
        updateTouchWidthControls();
    }

    private void installTouchWidthListener(SeekBar bar, boolean landscape) {
        if (bar == null) return;
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                int width = MIN_WIDTH_DP + progress;
                if (landscape) {
                    pendingTouchWidthLandscapeDp = width;
                    touchWidthLandscapeValue.setText(width + " dp");
                } else {
                    pendingTouchWidthDp = width;
                    touchWidthValue.setText(width + " dp");
                }
                ui.refreshDefaultActions();
            }
            public void onStartTrackingTouch(SeekBar seekBar) { }
            public void onStopTrackingTouch(SeekBar seekBar) { changed.run(); }
        });
    }

    private void updateTouchWidthControls() {
        ui.setControlEnabled(touchWidthOptionsPanel, pendingCustomTouchWidth);
        if (touchWidthOptionsPanel != null) ui.setChildrenEnabled(touchWidthOptionsPanel, pendingCustomTouchWidth);
        if (touchWidthSeekBar != null) touchWidthSeekBar.setEnabled(pendingCustomTouchWidth);
        if (touchWidthLandscapeSeekBar != null) touchWidthLandscapeSeekBar.setEnabled(pendingCustomTouchWidth);
    }

    private void selectBannerBackground(boolean solid) {
        if (pendingSpecialBannerNormalBackground == solid) return;
        pendingSpecialBannerNormalBackground = solid;
        updateInterdependentControls.run();
        changed.run();
    }

    private void syncBannerBackgroundField() {
        if (bannerBackgroundField == null) return;
        bannerBackgroundField.setSelectedPosition(pendingSpecialBannerNormalBackground ? 0 : 1);
    }

    void updateControls() {
        boolean nativeBannerEnabled = pendingIndependentFocusBanner;
        if (nativeBannerEnabled) {
            pendingAllowFocusClick = false;
            pendingNotificationRowClickFallback = false;
            if (allowFocusClickSwitch != null && allowFocusClickSwitch.isChecked()) {
                allowFocusClickSwitch.setChecked(false);
            }
            if (notificationRowClickFallbackSwitch != null
                    && notificationRowClickFallbackSwitch.isChecked()) {
                notificationRowClickFallbackSwitch.setChecked(false);
            }
        }
        // 子项都归属“点击焦点通知展开横幅”；两个媒体子项还要求“启用媒体焦点通知”同时开启。
        // 标题文字与控件一起压色，和“旧版：打开通知内容”的置灰表现一致。
        boolean bannerSubEnabled = nativeBannerEnabled;
        if (legacyClickSummary != null) legacyClickSummary.setText(nativeBannerEnabled
                ? "“点击展开横幅”已开启，以下两项已关闭并置灰；关闭横幅后可使用旧版点击。"
                : "旧版点击与“点击展开横幅”互斥；开启横幅会关闭以下两项，不影响长按。");
        ui.setControlEnabled(bannerBackgroundField,
                bannerSubEnabled);
        // 只置灰，不因切换背景或关闭横幅清掉独立保存的材质选择。
        ui.setControlEnabled(advancedMaterialSwitch,
                bannerSubEnabled && !pendingSpecialBannerNormalBackground);
        // 长按开关始终可用，仅时长输入依赖它自身，不随短按开关清除或置灰。
        ui.setControlEnabled(longPressNotificationRowClickSwitch, true);
        ui.setControlEnabled(focusSwipeEnabledSwitch, true);
        ui.setControlEnabled(adaptiveFocusWidthSwitch, hookMode.getAsInt() == FocusRestoreSettings.HOOK_MODE_OS4);
        ui.setControlEnabled(longPressSecondsLabel, pendingLongPressNotificationRowClick);
        ui.setControlEnabled(longPressSecondsSeekBar, pendingLongPressNotificationRowClick);
        ui.setControlEnabled(longPressSecondsValue, pendingLongPressNotificationRowClick);
        ui.setControlEnabled(independentFocusBannerSwitch, true);
        ui.setControlEnabled(allowFocusClickSwitch, !nativeBannerEnabled);
        // 关闭旧版直接打开时，失败兜底不会执行；只置灰，不清掉用户已保存的选择。
        ui.setControlEnabled(notificationRowClickFallbackSwitch,
                !nativeBannerEnabled && pendingAllowFocusClick);
    }

    void save(Bundle outState) {
        outState.putBoolean("m3.specialBackground", pendingSpecialBannerNormalBackground);
        outState.putBoolean("m3.advancedMaterialEnabled", pendingAdvancedMaterialEnabled);
        outState.putBoolean("m3.click", pendingAllowFocusClick);
        outState.putBoolean("m3.rowClickFallback", pendingNotificationRowClickFallback);
        outState.putBoolean("m3.independentFocusBanner", pendingIndependentFocusBanner);
        outState.putBoolean("m3.longPressNotificationRowClick", pendingLongPressNotificationRowClick);
        outState.putFloat("m3.longPressSeconds", pendingLongPressSeconds);
        outState.putBoolean("m3.focusSwipeEnabled", pendingFocusSwipeEnabled);
        outState.putBoolean("m3.adaptiveFocusWidth", pendingAdaptiveFocusWidth);
        outState.putBoolean("m3.customTouchWidth", pendingCustomTouchWidth);
        outState.putInt("m3.touchWidth", pendingTouchWidthDp);
        outState.putInt("m3.touchWidthLandscape", pendingTouchWidthLandscapeDp);
    }

    void restore(Bundle state) {
        pendingSpecialBannerNormalBackground = state.getBoolean("m3.specialBackground", pendingSpecialBannerNormalBackground);
        pendingAdvancedMaterialEnabled = state.getBoolean("m3.advancedMaterialEnabled", pendingAdvancedMaterialEnabled);
        pendingAllowFocusClick = state.getBoolean("m3.click", pendingAllowFocusClick);
        pendingNotificationRowClickFallback = state.getBoolean("m3.rowClickFallback",
                pendingNotificationRowClickFallback);
        pendingIndependentFocusBanner = state.getBoolean("m3.independentFocusBanner",
                pendingIndependentFocusBanner);
        // 旧 Bundle 没有新字段时保留刚加载的配置，避免旋转后清除用户选择。
        pendingLongPressNotificationRowClick = state.getBoolean("m3.longPressNotificationRowClick",
                pendingLongPressNotificationRowClick);
        pendingLongPressSeconds = FocusRestoreSettings.normalizeLongPressSeconds(
                state.getFloat("m3.longPressSeconds", pendingLongPressSeconds));
        pendingFocusSwipeEnabled = state.getBoolean("m3.focusSwipeEnabled", pendingFocusSwipeEnabled);
        pendingAdaptiveFocusWidth = state.getBoolean("m3.adaptiveFocusWidth", pendingAdaptiveFocusWidth);
        pendingCustomTouchWidth = state.getBoolean("m3.customTouchWidth", pendingCustomTouchWidth);
        pendingTouchWidthDp = state.getInt("m3.touchWidth", pendingTouchWidthDp);
        pendingTouchWidthLandscapeDp = state.getInt("m3.touchWidthLandscape", pendingTouchWidthLandscapeDp);
    }

    void load(FocusRestoreSettings settings) {
        pendingSpecialBannerNormalBackground = settings.specialBannerNormalBackground;
        pendingAdvancedMaterialEnabled = settings.advancedMaterialEnabled;
        pendingAllowFocusClick = settings.allowFocusClick;
        pendingNotificationRowClickFallback = settings.notificationRowClickFallback;
        pendingIndependentFocusBanner = settings.independentFocusBanner;
        pendingLongPressNotificationRowClick = settings.longPressNotificationRowClick;
        pendingLongPressSeconds = settings.longPressSeconds;
        pendingFocusSwipeEnabled = settings.focusSwipeEnabled;
        pendingAdaptiveFocusWidth = settings.adaptiveFocusWidth;
        pendingCustomTouchWidth = settings.customTouchWidth;
        pendingTouchWidthDp = settings.touchWidthDp;
        pendingTouchWidthLandscapeDp = settings.touchWidthLandscapeDp;
    }

    void apply(FocusRestoreSettings.Editor editor) {
        editor.specialBannerNormalBackground(pendingSpecialBannerNormalBackground);
        editor.advancedMaterialEnabled(pendingAdvancedMaterialEnabled);
        editor.allowFocusClick(pendingAllowFocusClick);
        editor.notificationRowClickFallback(pendingNotificationRowClickFallback);
        editor.independentFocusBanner(pendingIndependentFocusBanner);
        editor.longPressNotificationRowClick(pendingLongPressNotificationRowClick);
        editor.longPressSeconds(pendingLongPressSeconds);
        editor.focusSwipeEnabled(pendingFocusSwipeEnabled);
        editor.adaptiveFocusWidth(pendingAdaptiveFocusWidth);
        editor.customTouchWidth(pendingCustomTouchWidth);
        editor.touchWidthDp(pendingTouchWidthDp);
        editor.touchWidthLandscapeDp(pendingTouchWidthLandscapeDp);
    }

    void detach() {
        allowFocusClickSwitch = null;
        notificationRowClickFallbackSwitch = null;
        independentFocusBannerSwitch = null;
        advancedMaterialSwitch = null;
        longPressNotificationRowClickSwitch = null;
        focusSwipeEnabledSwitch = null;
        adaptiveFocusWidthSwitch = null;
        customTouchWidthSwitch = null;
        touchWidthOptionsPanel = null;
        touchWidthSeekBar = null;
        touchWidthLandscapeSeekBar = null;
        touchWidthValue = null;
        touchWidthLandscapeValue = null;
        longPressSecondsSeekBar = null;
        longPressSecondsValue = null;
        longPressSecondsLabel = null;
        legacyClickSummary = null;
        bannerBackgroundField = null;
    }

    void bindSearch() {
        navigation.searchTarget("banner", independentFocusBannerSwitch);
        navigation.searchTarget("bannerBackground", bannerBackgroundField);
        navigation.searchTarget("advancedMaterial", advancedMaterialSwitch);
        navigation.searchTarget("longPress", longPressNotificationRowClickSwitch);
        navigation.searchTarget("longPressTime", longPressSecondsLabel);
        navigation.searchTarget("swipe", focusSwipeEnabledSwitch);
        navigation.searchTarget("adaptiveWidth", adaptiveFocusWidthSwitch);
        navigation.searchTarget("legacyClick", allowFocusClickSwitch);
        navigation.searchTarget("rowClick", notificationRowClickFallbackSwitch);
        navigation.searchTarget("touch", customTouchWidthSwitch);
        navigation.searchTarget("touchWidth", touchWidthSeekBar);
        navigation.searchTarget("touchLandscape", touchWidthLandscapeSeekBar);
    }

    void installListeners() {
        if (customTouchWidthSwitch != null) {
            customTouchWidthSwitch.setOnCheckedChangeListener((button, checked) -> {
                pendingCustomTouchWidth = checked;
                updateTouchWidthControls();
                changed.run();
            });
        }
        installTouchWidthListener(touchWidthSeekBar, false);
        installTouchWidthListener(touchWidthLandscapeSeekBar, true);
        if (allowFocusClickSwitch != null) allowFocusClickSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingAllowFocusClick = c;
            if (c) {
                pendingIndependentFocusBanner = false;
                if (independentFocusBannerSwitch != null) independentFocusBannerSwitch.setChecked(false);
            }
            updateInterdependentControls.run();
            changed.run();
        });
        if (notificationRowClickFallbackSwitch != null) {
            notificationRowClickFallbackSwitch.setOnCheckedChangeListener((b, c) -> {
                pendingNotificationRowClickFallback = c;
                if (c) {
                    pendingIndependentFocusBanner = false;
                    if (independentFocusBannerSwitch != null) independentFocusBannerSwitch.setChecked(false);
                }
                updateInterdependentControls.run();
                changed.run();
            });
        }
        if (focusSwipeEnabledSwitch != null) {
            focusSwipeEnabledSwitch.setOnCheckedChangeListener((button, checked) -> {
                pendingFocusSwipeEnabled = checked;
                changed.run();
            });
        }
        if (adaptiveFocusWidthSwitch != null) {
            adaptiveFocusWidthSwitch.setOnCheckedChangeListener((button, checked) -> {
                pendingAdaptiveFocusWidth = checked;
                changed.run();
            });
        }
        if (longPressNotificationRowClickSwitch != null) {
            longPressNotificationRowClickSwitch.setOnCheckedChangeListener((b, c) -> {
                pendingLongPressNotificationRowClick = c;
                updateInterdependentControls.run();
                changed.run();
            });
        }
        if (longPressSecondsSeekBar != null) {
            longPressSecondsSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    // 只在用户拖动时改值，避免旧配置在页面重建时被静默舍入。
                    if (!fromUser) return;
                    pendingLongPressSeconds = (progress + 2) / 10f;
                    longPressSecondsValue.setText(String.format(Locale.US,
                            "%.1f 秒", pendingLongPressSeconds));
                    changed.run();
                }
                public void onStartTrackingTouch(SeekBar bar) { }
                public void onStopTrackingTouch(SeekBar bar) { changed.run(); }
            });
        }
        if (independentFocusBannerSwitch != null) {
            independentFocusBannerSwitch.setOnCheckedChangeListener((b, c) -> {
                pendingIndependentFocusBanner = c;
                if (c) {
                    pendingAllowFocusClick = false;
                    pendingNotificationRowClickFallback = false;
                    if (allowFocusClickSwitch != null) allowFocusClickSwitch.setChecked(false);
                    if (notificationRowClickFallbackSwitch != null) {
                        notificationRowClickFallbackSwitch.setChecked(false);
                    }
                }
                updateInterdependentControls.run();
                changed.run();
            });
        }
        if (advancedMaterialSwitch != null) advancedMaterialSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingAdvancedMaterialEnabled = c;
            updateInterdependentControls.run();
            changed.run();
        });
    }

    void syncControls() {
        allowFocusClickSwitch.setChecked(pendingAllowFocusClick);
        notificationRowClickFallbackSwitch.setChecked(pendingNotificationRowClickFallback);
        independentFocusBannerSwitch.setChecked(pendingIndependentFocusBanner);
        advancedMaterialSwitch.setChecked(pendingAdvancedMaterialEnabled);
        longPressNotificationRowClickSwitch.setChecked(pendingLongPressNotificationRowClick);
        focusSwipeEnabledSwitch.setChecked(pendingFocusSwipeEnabled);
        adaptiveFocusWidthSwitch.setChecked(pendingAdaptiveFocusWidth);
        syncBannerBackgroundField();
    }
}
