/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.transition.Fade;
import android.transition.TransitionManager;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.util.function.BooleanSupplier;

/** 主页维护模式编辑、运行状态观察和兼容提示。 */
final class SettingsHomePage {
    private static final String TAG = FocusHookDiagnostics.TAG;
    private final Activity activity;
    private final SettingsUi ui;
    private final SettingsPersistence persistence;
    private final Runnable changed;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final BooleanSupplier destroyed;
    private final BooleanSupplier resumed;
    private final Runnable onModeUpdated;
    private int pendingHookMode;

    SettingsHomePage(Activity activity, SettingsUi ui, SettingsPersistence persistence,
            BooleanSupplier destroyed, BooleanSupplier resumed, Runnable onModeUpdated, Runnable changed) {
        this.activity = activity;
        this.ui = ui;
        this.persistence = persistence;
        this.destroyed = destroyed;
        this.resumed = resumed;
        this.onModeUpdated = onModeUpdated;
        this.changed = changed;
    }

    void resume(boolean blocked) {
        if (loadedStatusText != null) loadedStatusText.setVisibility(blocked ? View.GONE : View.VISIBLE);
        activity.getContentResolver().registerContentObserver(RuntimeStatus.URI, false, loadedStatusObserver);
        refreshLoadedStatus();
    }

    void pause() {
        activity.getContentResolver().unregisterContentObserver(loadedStatusObserver);
    }

    void detach() {
        if (modeGroup != null) TransitionManager.endTransitions(modeGroup);
        modeGroup = null;
        os3ModeButton = null;
        os4ModeButton = null;
        loadedStatusText = null;
        osCompatibilityPanel = null;
        osCompatibilityText = null;
    }

    void bindSearch(SettingsNavigation navigation) {
        navigation.searchTarget("mode", modeGroup);
    }

    int hookMode() {
        return pendingHookMode;
    }

    void load(FocusRestoreSettings settings) {
        pendingHookMode = settings.hookMode;
    }

    void onModePersisted(int mode) {
        if (savedHookMode == mode) return;
        savedHookMode = mode;
        refreshOsCompatibilityNotice();
    }

    void save(Bundle state) {
        state.putInt("m3.mode", pendingHookMode);
    }

    void restore(Bundle state) {
        pendingHookMode = state.getInt("m3.mode", pendingHookMode);
    }

    void apply(FocusRestoreSettings.Editor editor) {
        editor.hookMode(pendingHookMode);
    }

    private TextView loadedStatusText;
    private boolean loadedStatusPending, loadedStatusDirty;
    private LinearLayout osCompatibilityPanel;
    private TextView osCompatibilityText;
    private int savedHookMode;
    private OsCompatibilityNotice osCompatibilityNotice;
    private boolean osCompatibilityDismissed;
    private boolean savingOsCompatibilityDismissal;

    private final android.database.ContentObserver loadedStatusObserver = new android.database.ContentObserver(handler) {
        @Override public void onChange(boolean selfChange) { refreshLoadedStatus(); }
    };

    private void refreshLoadedStatus() {
        if (!resumed.getAsBoolean() || destroyed.getAsBoolean() || loadedStatusText == null
                || loadedStatusText.getVisibility() != View.VISIBLE) return;
        if (loadedStatusPending) { loadedStatusDirty = true; return; }
        loadedStatusPending = true;
        final TextView target = loadedStatusText;
        persistence.executeRead(() -> {
            Bundle status = null;
            try { status = activity.getContentResolver().call(SettingsProvider.URI, RuntimeStatus.GET, null, null); }
            catch (RuntimeException failure) { android.util.Log.w("FocusRestore", "Read loaded status failed", failure); }
            final Bundle result = status;
            FocusRestoreSettings.PreferenceReader snapshot = persistence.hookSnapshot();
            final long saved = snapshot.generation();
            final int mode = snapshot.hookMode();
            handler.post(() -> {
                loadedStatusPending = false;
                if (!destroyed.getAsBoolean() && resumed.getAsBoolean() && loadedStatusText == target) {
                    boolean alive = result != null && result.containsKey("pid");
                    String description = LoadedState.describe(alive, alive ? result.getInt("version_code") : 0,
                            BuildConfig.VERSION_CODE, alive ? result.getInt("mode") : 0, mode,
                            alive && result.getBoolean("ready"), alive ? result.getLong("config_generation") : 0, saved,
                            alive && result.getBoolean("privacy_ready"), alive && result.getBoolean("chips_ready"));
                    target.setText(description);
                }
                if (loadedStatusDirty) { loadedStatusDirty = false; refreshLoadedStatus(); }
            });
        });
    }

    void loadOsCompatibilityNotice() {
        // 首次初始化如果已探测过就复用结果。已有配置的属性读取与文件检查在后台执行。
        final int initialVersion = persistence.detectedSystemVersion();
        persistence.executeRead(() -> {
            if (destroyed.getAsBoolean()) return;
            int version = initialVersion < 0 ? InitialHookMode.detect() : initialVersion;
            OsCompatibilityNotice notice = OsCompatibilityNotice.forSystemVersion(version);
            boolean dismissed = false;
            if (notice != null) {
                try {
                    dismissed = notice.isDismissed(activity.getNoBackupFilesDir());
                } catch (IOException | RuntimeException failure) {
                    android.util.Log.w(TAG, "read OS compatibility notice dismissal", failure);
                }
            }
            final boolean storedDismissal = dismissed;
            handler.post(() -> {
                if (destroyed.getAsBoolean()) return;
                osCompatibilityNotice = notice;
                osCompatibilityDismissed = storedDismissal;
                refreshOsCompatibilityNotice();
            });
        });
    }

    private void refreshOsCompatibilityNotice() {
        if (osCompatibilityPanel == null) return;
        OsCompatibilityNotice notice = osCompatibilityNotice;
        boolean show = notice != null && !savingOsCompatibilityDismissal
                && notice.shouldShow(savedHookMode, osCompatibilityDismissed);
        if (show) {
            osCompatibilityText.setText("检测到本机为 HyperOS " + notice.systemVersion
                    + "，当前保存的适配模式为 HyperOS " + notice.configuredMode
                    + "。调整模式后需重启系统界面或设备。");
        }
        osCompatibilityPanel.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void dismissOsCompatibilityNotice() {
        final OsCompatibilityNotice notice = osCompatibilityNotice;
        if (notice == null || savingOsCompatibilityDismissal
                || !notice.shouldShow(savedHookMode, osCompatibilityDismissed)) return;
        savingOsCompatibilityDismissal = true;
        refreshOsCompatibilityNotice();
        persistence.enqueueNoticeWrite(() -> {
            boolean saved = false;
            try {
                notice.dismiss(activity.getNoBackupFilesDir());
                saved = true;
            } catch (IOException | RuntimeException failure) {
                android.util.Log.e(TAG, "save OS compatibility notice dismissal", failure);
            }
            final boolean stored = saved;
            handler.post(() -> {
                if (destroyed.getAsBoolean()) return;
                osCompatibilityDismissed = stored;
                savingOsCompatibilityDismissal = false;
                refreshOsCompatibilityNotice();
                if (!stored && resumed.getAsBoolean()) ui.showFeedback("未能保存忽略记录，请重试。");
            });
        });
    }

    private LinearLayout modeGroup;
    private TextView os3ModeButton;
    private TextView os4ModeButton;

    void build(LinearLayout root, int forceCount, int timeoutCount, boolean blocked) {
        root.addView(ui.sectionHeader("系统界面版本"), ui.matchWrap(ui.dp(8)));
        LinearLayout modePanel = ui.panel();
        modeGroup = new LinearLayout(activity);
        modeGroup.setOrientation(LinearLayout.HORIZONTAL);
        modeGroup.setBackground(ui.roundedBg(ui.COLOR_SURFACE_HIGH, 12));
        modeGroup.setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4));
        os3ModeButton = createModeButton("HyperOS 3", FocusRestoreSettings.HOOK_MODE_OS3);
        os4ModeButton = createModeButton("HyperOS 4", FocusRestoreSettings.HOOK_MODE_OS4);
        modeGroup.addView(os3ModeButton, new LinearLayout.LayoutParams(0, -2, 1f));
        modeGroup.addView(os4ModeButton, new LinearLayout.LayoutParams(0, -2, 1f));
        modePanel.addView(modeGroup, ui.matchWrap(ui.dp(8)));
        modePanel.addView(ui.text("切换后重启系统界面或设备生效", 13, ui.COLOR_TEXT_SECONDARY),
                ui.matchWrap(0));
        loadedStatusText = ui.text("正在读取当前加载状态…", 13, ui.COLOR_TEXT_SECONDARY);
        loadedStatusText.setVisibility(blocked ? View.GONE : View.VISIBLE);
        modePanel.addView(loadedStatusText, ui.matchWrap(ui.dp(8)));
        root.addView(modePanel, ui.matchWrap(ui.dp(12)));
        refreshLoadedStatus();

        osCompatibilityPanel = ui.panel();
        // 浅色警示底需要更深的红字，保证 14sp 正文对比度。
        int noticeColor = ui.nightMode ? IslandRuleEditorUi.dangerColor() : 0xFF9C2924;
        int noticeBackground = ui.nightMode ? IslandRuleEditorUi.dangerSurface(ui.COLOR_SURFACE_HIGH) : 0xFFFFE9E6;
        osCompatibilityPanel.setBackground(ui.roundedBg(noticeBackground, 12));
        osCompatibilityText = ui.text("", 14, noticeColor);
        osCompatibilityPanel.addView(osCompatibilityText, ui.matchWrap(ui.dp(8)));

        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        int dismissBackground = IslandRuleEditorUi.mixColor(noticeBackground, Color.WHITE, ui.nightMode ? 0.10f : 0.40f);
        Button dismiss = ui.actionButton("忽略", dismissBackground, ui.COLOR_TEXT_PRIMARY);
        dismiss.setMinHeight(ui.dp(36));
        dismiss.setOnClickListener(view -> dismissOsCompatibilityNotice());
        Button adjust = ui.actionButton("调整", ui.COLOR_PRIMARY, Color.WHITE);
        adjust.setMinHeight(ui.dp(36));
        adjust.setOnClickListener(view -> {
            OsCompatibilityNotice notice = osCompatibilityNotice;
            if (notice == null || !notice.shouldShow(savedHookMode, osCompatibilityDismissed)) return;
            selectHookMode(notice.systemVersion);
        });
        actions.addView(dismiss, new LinearLayout.LayoutParams(-2, -2));
        actions.addView(new View(activity), new LinearLayout.LayoutParams(0, 0, 1f));
        actions.addView(adjust, new LinearLayout.LayoutParams(-2, -2));
        osCompatibilityPanel.addView(actions, ui.matchWrap(0));
        root.addView(osCompatibilityPanel, ui.matchWrap(ui.dp(12)));
        refreshOsCompatibilityNotice();
        updateModeButtons();

        root.addView(ui.sectionHeader("设备信息"), ui.matchWrap(ui.dp(8)));
        LinearLayout devicePanel = ui.panel();
        addOverviewValue(devicePanel, "Android 版本", android.os.Build.VERSION.RELEASE
                + "(API " + android.os.Build.VERSION.SDK_INT + ")");
        addOverviewValue(devicePanel, "系统界面版本", systemUiVersion());
        addOverviewValue(devicePanel, "设备型号", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL);
        ui.addSettingSummary(devicePanel, "系统界面版本来自已安装的 com.android.systemui；以上信息仅展示，不会自动切换适配模式。");
        root.addView(devicePanel, ui.matchWrap(ui.dp(12)));

        root.addView(ui.sectionHeader("白名单概览"), ui.matchWrap(ui.dp(8)));
        LinearLayout whitelistPanel = ui.panel();
        addOverviewValue(whitelistPanel, "强制转换白名单", forceCount + " 个应用");
        addOverviewValue(whitelistPanel, "超时豁免白名单", timeoutCount + " 个应用");
        ui.addSettingSummary(whitelistPanel, "按当前配置中的应用数统计；在高级页管理，两份名单互相独立。");
        root.addView(whitelistPanel, ui.matchWrap(ui.dp(12)));
    }

    private String systemUiVersion() {
        try {
            android.content.pm.PackageInfo info = activity.getPackageManager().getPackageInfo("com.android.systemui", 0);
            String name = info.versionName;
            if (name == null || name.isEmpty()) name = "未知版本";
            // API 31 下限支持长版本码，避免高位版本信息被截断。
            return name + "(" + info.getLongVersionCode() + ")";
        } catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException failure) {
            android.util.Log.w(TAG, "read SystemUI package version failed", failure);
            return "读取失败";
        }
    }

    /** 长版本号可自然换行，不沿用参数滑块的单行数值布局。 */
    private void addOverviewValue(LinearLayout panel, String label, String value) {
        panel.addView(ui.text(label, 13, ui.COLOR_TEXT_SECONDARY), ui.matchWrap(ui.dp(8)));
        TextView detail = ui.text(value == null || value.isEmpty() ? "未知" : value, 17, ui.COLOR_TEXT_PRIMARY);
        detail.setTextIsSelectable(true);
        panel.addView(detail, ui.matchWrap(ui.dp(4)));
    }

    private TextView createModeButton(String label, int mode) {
        TextView button = ui.text(label, 14, ui.COLOR_TEXT_SECONDARY);
        button.setMinHeight(ui.dp(40));
        button.setGravity(Gravity.CENTER);
        button.setPadding(ui.dp(8), 0, ui.dp(8), 0);
        button.setFocusable(true);
        button.setOnClickListener(view -> selectHookMode(mode));
        return button;
    }

    private void selectHookMode(int mode) {
        if (pendingHookMode == mode) {
            // 保存失败时提示仍在，允许点击调整后重试写入。
            if (savedHookMode != mode) changed.run();
            return;
        }
        if (modeGroup != null) {
            TransitionManager.endTransitions(modeGroup);
            Fade fade = new Fade();
            fade.setDuration(120L);
            TransitionManager.beginDelayedTransition(modeGroup, fade);
            // 换入展示选项，让 Fade 捕获过渡。
            os3ModeButton.setOnClickListener(null);
            os4ModeButton.setOnClickListener(null);
            modeGroup.removeAllViews();
            os3ModeButton = createModeButton("HyperOS 3", FocusRestoreSettings.HOOK_MODE_OS3);
            os4ModeButton = createModeButton("HyperOS 4", FocusRestoreSettings.HOOK_MODE_OS4);
            modeGroup.addView(os3ModeButton, new LinearLayout.LayoutParams(0, -2, 1f));
            modeGroup.addView(os4ModeButton, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        pendingHookMode = mode;
        updateModeButtons();
        changed.run();
    }

    private void updateModeButtons() {
        styleModeButton(os3ModeButton, pendingHookMode == FocusRestoreSettings.HOOK_MODE_OS3);
        styleModeButton(os4ModeButton, pendingHookMode == FocusRestoreSettings.HOOK_MODE_OS4);
        onModeUpdated.run();
    }

    private void styleModeButton(TextView button, boolean selected) {
        if (button == null) return;
        button.setSelected(selected);
        button.setContentDescription(button.getText() + (selected ? "，已选择" : "，未选择"));
        button.setTextColor(selected ? ui.COLOR_PRIMARY : ui.COLOR_TEXT_SECONDARY);
        button.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
        button.setBackground(ui.roundedBg(selected ? ui.COLOR_PRIMARY_LIGHT : Color.TRANSPARENT, 8));
    }
}
