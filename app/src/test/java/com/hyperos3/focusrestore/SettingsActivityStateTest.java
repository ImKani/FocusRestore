/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package com.hyperos3.focusrestore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Test;

/**
 * Source-level guard for the settings screen state plumbing.
 *
 * <p>Every {@code pending*} field has to travel three paths: it must be loaded from the store, be
 * written into the saved activity state, and be read back from it. Dropping one of those steps is
 * invisible to the compiler and once shipped a build in which the island conversion switch looked
 * disabled after every restart, so all three paths are asserted here.
 */
public class SettingsActivityStateTest {
    private static final Pattern PENDING_FIELD = Pattern.compile("(?m)^    private [^;=\n]+? (pending[A-Z]\\w*)[; =]");
    private static final Pattern BUNDLE_PUT =
            Pattern.compile("(?:outState|state)\\.put\\w+\\(\"(m3\\.[^\"]+)\"");
    private static final Pattern BUNDLE_GET =
            Pattern.compile("state\\.get\\w+\\(\"(m3\\.[^\"]+)\"");
    private static final String[] EDIT_OWNERS = {
        "SettingsHomePage", "SettingsAboutPage", "SettingsAdvancedPage",
        "SettingsDisplaySection", "SettingsAppearanceSection", "SettingsMediaSection",
        "SettingsGestureSection", "SettingsPersistence"
    };

    @Test
    public void modeInitializationIsLimitedToEmptyStoresAndExpandedGroupsAreUiState() throws Exception {
        String source = readSources("SettingsPersistence");
        int emptyStores = source.indexOf("if (preferences.getAll().isEmpty() && hookPreferences.getAll().isEmpty()) {");
        assertTrue(emptyStores >= 0);
        String initialization = source.substring(emptyStores, source.indexOf("\n                }", emptyStores));
        assertTrue(initialization.contains("detectedSystemVersion = InitialHookMode.detect();"));
        assertTrue(initialization.contains(".hookMode(initialMode)"));

        String home = readSources("SettingsHomePage");
        int noticeStart = home.indexOf("void loadOsCompatibilityNotice() {");
        assertTrue(noticeStart >= 0);
        String noticeLoader = home.substring(noticeStart, home.indexOf("\n    }", noticeStart));
        assertTrue(noticeLoader.contains("persistence.executeRead("));
        assertTrue(noticeLoader.contains("initialVersion < 0 ? InitialHookMode.detect() : initialVersion"));
        assertFalse(noticeLoader.contains(".hookMode("));
        source = readSources("SettingsNavigation");
        assertTrue(source.contains("outState.putStringArrayList(\"ui.expandedSections\""));
        assertTrue(source.contains("state.getStringArrayList(\"ui.expandedSections\")"));
        assertTrue(source.contains("content.setVisibility(expanded ? View.VISIBLE : View.GONE)"));
    }

    /**
     * 未解锁时凭据存储不可读，两份存储会同时读成空；此时"两库都空即视为首次安装"的判断会把
     * 默认值写进两份存储并覆盖真实配置。0.37.1 真机日志出现过该顺序：同一进程先记录
     * provider ready=false，紧接着 settings initialized 写入全默认值，所以初始化必须先判解锁。
     */
    @Test
    public void settingsInitializationIsGatedOnUserUnlock() throws Exception {
        String source = readSources("SettingsPersistence");
        assertTrue(source.contains("private boolean userUnlocked()"));
        assertTrue(source.contains("isUserUnlocked()"));
        assertTrue(source.contains("settings init deferred: user locked"));
        int guard = source.indexOf("if (!userUnlocked()) {");
        int initialization = source.indexOf("preferences.getAll().isEmpty()");
        assertTrue("unlock guard must exist before the store initialization", guard >= 0);
        assertTrue("store initialization must follow the unlock guard", initialization > guard);
    }

    @Test
    public void everyPendingSettingIsLoadedSavedAndRestored() throws Exception {
        String source = readSources(EDIT_OWNERS);
        Set<String> fields = new TreeSet<>();
        for (String owner : EDIT_OWNERS) {
            String file = readSources(owner);
            Matcher declared = PENDING_FIELD.matcher(file);
            while (declared.find()) {
                String field = declared.group(1);
                assertTrue("重复持有待保存字段 " + field, fields.add(field));
                assertTrue(field + " 未从已保存配置加载",
                        Pattern.compile("\\b" + field + " = [^;]*settings\\.").matcher(file).find());
                assertTrue(field + " 未写入 Bundle",
                        Pattern.compile("\\.put\\w+\\(\"m3\\.[^\"]+\",[^;]*\\b" + field + "\\b").matcher(file).find());
                String restore = methodSource(file, "void restore(");
                // 名单先读旧 Bundle 的列表，再清理包名并写回草稿。
                if ("pendingForcePackages".equals(field) || "pendingTimeoutExemptPackages".equals(field)) {
                    String key = "pendingForcePackages".equals(field) ? "m3.packages" : "m3.timeoutExempt";
                    assertTrue(restore.contains("state.getStringArrayList(\"" + key + "\")"));
                    assertTrue(restore.contains(field + " = new HashSet<>(InputLimits.sanitizePackages("));
                } else {
                    assertTrue(field + " 未从 Bundle 恢复",
                            Pattern.compile("\\b" + field + " = [^;]*\\bstate\\.get\\w+").matcher(restore).find());
                }
                assertTrue(field + " 未写入编辑快照",
                        Pattern.compile("\\beditor\\.\\w+\\([^;]*\\b" + field + "\\b").matcher(file).find());
            }
        }
        assertTrue("必须检查设置页的待保存字段", fields.size() > 10);

        Set<String> written = keys(BUNDLE_PUT, source);
        Set<String> restored = keys(BUNDLE_GET, source);
        // 旧间距key只读取迁移，不再写入；其余所有字段仍必须严格三路径一致。
        restored.remove("m3.focusDividerStartDp");
        restored.remove("m3.focusDividerEndDp");
        // 废弃岛图开关仅读取旧 Activity 状态以迁移顺序，不再写回。
        restored.remove("m3.showIslandIcon");
        assertFalse(written.contains("m3.showIslandIcon"));
        assertFalse(fields.contains("pendingShowIslandIcon"));
        assertTrue(source.contains("FocusIconPriority.migrate("));
        assertTrue("saved activity state should carry keys", written.size() > 10);
        assertEquals("saved and restored activity state keys must match", written, restored);

        // The two settings regressions that actually shipped.
        assertTrue("island conversion switch must be part of the pending fields",
                fields.contains("pendingIslandCompat"));
        assertTrue("island conversion switch must survive a restart", written.contains("m3.island"));
        assertTrue("long press switch must survive a restart",
                written.contains("m3.longPressNotificationRowClick"));
        assertTrue("long press duration must survive a restart",
                written.contains("m3.longPressSeconds"));
        assertTrue("long press switch must be saved to the snapshot", source.contains(
                ".longPressNotificationRowClick(pendingLongPressNotificationRowClick)"));
        assertTrue("long press duration must be saved to the snapshot", source.contains(
                ".longPressSeconds(pendingLongPressSeconds)"));
        // 长按开关不允许加入短按互斥链；时长只依赖长按自身。
        assertTrue(source.contains("setControlEnabled(longPressNotificationRowClickSwitch, true)"));
        assertTrue(source.contains("setControlEnabled(longPressSecondsSeekBar, pendingLongPressNotificationRowClick)"));
        assertTrue(!source.contains("pendingLongPressNotificationRowClick = false"));
        assertTrue(source.contains("长按焦点通知模拟通知列表点击（实验性）"));
        assertTrue(source.contains("长按直接打开通知，独立于短按。"));
        assertTrue("focus text mode must survive a restart",
                written.contains("m3.islandTextMode"));
        assertTrue("rich text switch must reflect the loaded value",
                source.contains("islandRichTextSwitch.setChecked(pendingIslandRichText)"));
        assertTrue(source.contains("islandRichTextSwitch = ui.createSwitch(\"渲染彩色字体（<font color>）\")"));
        assertTrue(written.contains("m3.showDesktopIcon"));
        assertTrue(written.contains("m3.useLegacyLogo"));
        String activity = readSources("SettingsActivity");
        assertTrue(activity.contains("DesktopIconController.sync(this,"));
        assertTrue(activity.contains("snapshot.showDesktopIcon"));
        assertTrue(activity.contains("settings.showDesktopIcon"));
        String about = methodSource(readSources("SettingsAboutPage"), "void build(");
        assertTrue(about.contains("showDesktopIconSwitch.setOnCheckedChangeListener"));
        assertTrue(about.contains("pendingShowDesktopIcon = checked;"));
        assertTrue(about.contains("useLegacyLogoSwitch.setOnCheckedChangeListener"));
        assertTrue(about.contains("pendingUseLegacyLogo = checked;"));
        assertEquals(2, about.split("changed\\.run\\(\\)", -1).length - 1);
    }

    @Test
    public void advancedMaterialStateSurvivesRecreationAndStaysSeparateFromBackgroundChoice() throws Exception {
        String source = readSources("SettingsGestureSection");
        assertTrue(source.contains("pendingAdvancedMaterialEnabled = settings.advancedMaterialEnabled"));
        assertTrue(source.contains("outState.putBoolean(\"m3.advancedMaterialEnabled\", pendingAdvancedMaterialEnabled)"));
        assertTrue(source.contains("state.getBoolean(\"m3.advancedMaterialEnabled\", pendingAdvancedMaterialEnabled)"));
        assertTrue(source.contains(".advancedMaterialEnabled(pendingAdvancedMaterialEnabled)"));
        assertTrue(source.contains("advancedMaterialSwitch.setChecked(pendingAdvancedMaterialEnabled)"));
        assertTrue(source.contains("bannerSubEnabled && !pendingSpecialBannerNormalBackground"));
        assertTrue(source.contains("searchTarget(\"advancedMaterial\", advancedMaterialSwitch)"));
        assertTrue(source.contains("advancedMaterialSwitch = null"));
    }

    @Test
    public void appearanceStateControlsAndCleanupRemainAvailableOnOs3() throws Exception {
        String source = readSources("SettingsAppearanceSection", "SettingsNavigation");
        for (String field : new String[]{"focusIconSizeDp", "focusIconTextGapDp", "focusDividerStartDp", "focusDividerEndDp",
                "focusDividerWidthDp", "focusDividerStyle"}) {
            String pending = "pending" + Character.toUpperCase(field.charAt(0)) + field.substring(1);
            String wireField = field.equals("focusDividerStartDp") || field.equals("focusDividerEndDp")
                    ? field.replace("Dp", "OffsetDp") : field;
            assertTrue(source.contains("outState.putInt(\"m3." + wireField + "\", " + pending + ")"));
            assertTrue(source.contains("state.getInt(\"m3." + wireField + "\", " + pending + ")"));
            assertTrue(source.contains("." + field + "(" + pending + ")"));
        }
        for (String control : new String[]{"focusIconSizeSeekBar", "focusIconTextGapSeekBar", "focusDividerStartSeekBar", "focusDividerEndSeekBar",
                "focusDividerWidthSeekBar", "focusDividerStyleField"}) assertTrue(source.contains(control + " = null;"));
        assertTrue(source.contains("showFocusDividerSwitch = ui.createSwitch("));
        assertFalse(source.contains("setControlEnabled(showFocusDividerSwitch,"));
        assertTrue(!source.contains("显示焦点分隔线（HyperOS 4）"));
        assertTrue(source.contains("focusIconOrderContainer.setPadding(0, ui.dp(6), 0, ui.dp(6))"));
        assertTrue(!source.contains("protected void onMeasure"));
        assertTrue(!source.contains("class DisclosureChevronDrawable"));
        assertTrue(!source.contains("arrow.setText(expanded ? \"▲\" : \"▼\")"));
        assertTrue(source.contains("arrow.setImageResource(R.drawable.ic_section_chevron)"));
        assertTrue(source.contains("arrow.setRotation(expanded ? 180f : 0f)"));
        assertTrue(source.contains("systemDimensionDp(\"focused_notif_icon_size\", 16f)"));
        assertTrue(source.contains("FocusSystemDimensions.iconTextGapDp(activity, hookMode.getAsInt())"));
        int gapSlider = source.indexOf("focusIconTextGapSeekBar = appearanceSlider(iconPanel, \"图标与文字间距\", 0, 24,");
        int iconGroup = source.indexOf("addCollapsibleSection(root, \"图标与分隔线\", iconPanel)");
        assertTrue("gap slider belongs to the icon group", gapSlider >= 0 && iconGroup > gapSlider);
        String gapControl = source.substring(gapSlider, source.indexOf("addSettingSubheading(iconPanel, \"焦点分隔线\")", gapSlider));
        assertTrue(gapControl.contains("pendingFocusIconTextGapDp, value -> pendingFocusIconTextGapDp = value"));
        assertEquals(2, gapControl.split("FocusRestoreSettings.DEFAULT_FOCUS_ICON_TEXT_GAP_DP", -1).length - 1);
        assertTrue(source.contains("FocusRestoreSettings.AUTO_FOCUS_DIVIDER_SPACING_DP"));
        assertTrue(source.contains("if (value != automatic) { label.setText(value + \" dp\"); return; }"));
        assertTrue(source.contains("label.setText(number + \" dp\")"));
        int start = source.indexOf("private SeekBar appearanceSlider(");
        int end = source.indexOf("private void setAppearanceValue(", start);
        assertTrue("appearance slider must exist", start >= 0 && end > start);
        String appearance = source.substring(start, end);
        assertTrue(appearance.contains("if (defaultValue != automatic)"));
        assertTrue(appearance.contains("defaultAction(\"默认\", label, () -> {"));
        assertTrue(appearance.contains("current[0] = defaultValue;\n                apply.accept(defaultValue);"));
        assertTrue(appearance.contains("() -> current[0] == defaultValue, () -> slider.isEnabled()"));
        assertTrue(appearance.contains("defaultAction(defaultValue == automatic ? \"跟随系统（默认）\" : \"跟随系统\""));
        assertTrue(appearance.contains("current[0] = automatic; apply.accept(automatic);"));
        assertTrue(appearance.contains("() -> current[0] == automatic, () -> slider.isEnabled()"));
        // 自动仍是独立配置；滑块回显只显示系统尺寸，不能把它保存为明确值。
        assertTrue(appearance.contains("final int[] current = {initial}"));
        assertTrue(appearance.contains("float displayed = value == automatic ? systemDp : value"));
        assertTrue(appearance.contains("slider.setProgress(Math.max(0, Math.min(max - min, Math.round(displayed) - min)))"));
        assertTrue(appearance.contains("if (!fromUser) return;"));
        assertTrue(appearance.contains("update.accept(value);"));
        assertTrue(appearance.contains("setAppearanceValue(valueLabel, value, automatic, systemDp)"));
        assertTrue(source.contains("if (view instanceof SeekBar) ((SeekBar) view).setOnSeekBarChangeListener(null)"));
    }

    @Test
    public void numericValueDefaultsStayIndividualAndCleanedUp() throws Exception {
        String source = readSources("SettingsUi", "SettingsAdvancedPage", "SettingsDisplaySection",
                "SettingsGestureSection", "SettingsActivity");
        int rowStart = source.indexOf("LinearLayout valueRow(");
        int rowEnd = source.indexOf("private int numericValueWidth(", rowStart);
        assertTrue("numeric value row must exist", rowStart >= 0 && rowEnd > rowStart);
        String row = source.substring(rowStart, rowEnd);
        assertTrue(row.contains("val.setSingleLine(true)"));
        assertTrue(row.contains("numericValueWidth(val), ViewGroup.LayoutParams.WRAP_CONTENT"));
        assertTrue(!row.contains("setBackground"));
        assertTrue(!row.contains("setMinimumHeight"));
        assertTrue(!source.contains("bindValueReset("));
        assertTrue(!source.contains("valueResetTaps"));
        assertTrue(!source.contains("getDoubleTapTimeout()"));
        assertTrue(methodSource(source, "void clearPageControls()").contains("ui.clearPageActions()"));
        assertTrue(source.contains("void clearPageActions() { defaultActionRefreshers.clear(); }"));
        assertTrue(source.contains("focusMaxDisplayValue = null;"));
        String[] fields = {"pendingWidthDp", "pendingWidthLandscapeDp", "pendingTouchWidthDp",
                "pendingTouchWidthLandscapeDp", "pendingLongPressSeconds", "pendingDelayMs",
                "pendingFocusMaxDisplaySeconds"};
        String[] defaults = {"DEFAULT_WIDTH_DP", "FocusRestoreSettings.DEFAULT_WIDTH_LANDSCAPE_DP",
                "FocusRestoreSettings.DEFAULT_TOUCH_WIDTH_DP", "FocusRestoreSettings.DEFAULT_TOUCH_WIDTH_LANDSCAPE_DP",
                "FocusRestoreSettings.DEFAULT_LONG_PRESS_SECONDS", "DEFAULT_MARQUEE_DELAY_MS",
                "FocusRestoreSettings.DEFAULT_FOCUS_MAX_DISPLAY_SECONDS"};
        String[] enabled = {"pendingManual", "pendingManual", "pendingCustomTouchWidth",
                "pendingCustomTouchWidth", "pendingLongPressNotificationRowClick", "true", "true"};
        for (int index = 0; index < fields.length; index++) {
            String assignment = fields[index] + " = " + defaults[index];
            assertTrue("individual default callback missing: " + fields[index], Pattern.compile(
                    "addDefaultRange\\([^\\n]*, \\(\\) -> \\{\\s*" + Pattern.quote(assignment)
                            + ";[^}]*\\}, \\(\\) -> " + Pattern.quote(fields[index] + " == " + defaults[index])
                            + ", \\(\\) -> " + Pattern.quote(enabled[index]) + "\\);")
                    .matcher(source).find());
        }
        int start = source.indexOf("TextView defaultAction(");
        int end = source.indexOf("LinearLayout rangeRow", start);
        assertTrue("default action must exist", start >= 0 && end > start);
        String action = source.substring(start, end);
        assertTrue(action.contains("if (!enabled.getAsBoolean()) return"));
        assertTrue(action.contains("reset.run();"));
        assertEquals("reset saves exactly once", 1, action.split("onDefaultReset\\.run\\(\\)", -1).length - 1);
        assertTrue(action.contains("action.setTextColor(selected.getAsBoolean() ? COLOR_PRIMARY : COLOR_TEXT_PRIMARY)"));
        assertTrue(action.contains("action.setSelected(selected.getAsBoolean())"));
        assertTrue(action.contains("setControlEnabled(action, enabled.getAsBoolean())"));
        assertTrue(action.contains("defaultActionRefreshers.add(refresh)"));
        assertTrue(action.contains("for (Runnable refresh : defaultActionRefreshers) refresh.run()"));
        assertTrue(action.contains("row.addView(defaultAction(\"默认\", label, reset, selected, enabled), 1)"));
        assertTrue(source.contains("private void markPending() {\n        ui.refreshDefaultActions();"));
        assertTrue(!action.contains("postDelayed"));
        assertTrue(source.contains("setChildrenEnabled(touchWidthOptionsPanel, pendingCustomTouchWidth)"));
        assertTrue(source.contains("setChildrenEnabled(landscapeWidthValueRow, enabled)"));
        assertTrue(!source.contains("ic_reset"));
    }

    @Test
    public void pagePositionIsRestoredBeforeDrawingAndSavedAcrossRecreation() throws Exception {
        String source = readSources("SettingsNavigation");
        int show = source.indexOf("void showPage(int page, SettingsSearchIndex.Entry destination)");
        int clear = source.indexOf("private void detachPageListeners(View view)", show);
        assertTrue(show >= 0 && clear > show);
        String navigation = source.substring(show, clear);
        assertTrue(navigation.indexOf("scroll.setVisibility(View.INVISIBLE)") < navigation.indexOf("pageContainer.addView(scroll"));
        assertTrue(navigation.contains("observer.addOnGlobalLayoutListener(this)"));
        assertTrue(navigation.contains("return revealWhenReady(++frames >= MAX_FRAMES);"));
        assertTrue(navigation.contains("MAX_FRAMES = 3"));
        assertTrue(navigation.contains("if (!deadline && maxY < savedY) return false;"));
        int reveal = navigation.indexOf("scroll.setVisibility(View.VISIBLE)");
        assertTrue(reveal > navigation.indexOf("located = positionSearchTarget(scroll, target)"));
        assertTrue(reveal > navigation.indexOf("scroll.scrollTo(0, Math.min(savedY, maxY))"));
        assertTrue(navigation.contains("pageFirstDraw == this && pageScroll == scroll && currentPage == page"));
        assertTrue(navigation.contains("pageScroll != null && pageFirstDraw == null && pageScroll.isLaidOut()"));
        assertTrue(navigation.contains("observer.removeOnGlobalLayoutListener(this)"));
        assertTrue(navigation.contains("observer.removeOnPreDrawListener(this)"));
        assertTrue(navigation.contains("onViewDetachedFromWindow(View view) { close(); }"));
        assertTrue(methodSource(source, "void cancelPendingLayout()").contains("if (pageFirstDraw != null) pageFirstDraw.close();"));
        assertTrue(source.contains("showPage(entry.page, entry);"));
        assertTrue(source.contains("outState.putIntArray(\"ui.scrollPositions\", scrollPositions.clone());"));
        assertTrue(source.contains("state.getIntArray(\"ui.scrollPositions\")"));
    }

    @Test
    public void offsetBundleMigrationPreservesLegacyAutomaticAndNewNegativeOne() throws Exception {
        String source = readSources("SettingsAppearanceSection");
        for (String side : new String[]{"Start", "End"}) {
            assertTrue(source.contains("state.containsKey(\"m3.focusDivider" + side + "OffsetDp\")"));
            assertTrue(source.contains("state.containsKey(\"m3.focusDivider" + side + "Dp\")"));
            assertTrue(source.contains("state.getInt(\"m3.focusDivider" + side + "Dp\", -1)"));
        }
        assertTrue(source.contains("FocusRestoreSettings.migrateLegacyDividerSpacing("));
        assertTrue(!source.contains("outState.putInt(\"m3.focusDividerStartDp\""));
        assertTrue(source.contains("\"分隔线前间距（时间侧）\", -24, 24,"));
        assertTrue(source.contains("\"分隔线后间距（焦点侧）\", -24, 24,"));
    }

    @Test
    public void adapterViewsUseItemListenersDuringPageCleanup() throws Exception {
        String source = readSources("SettingsNavigation");
        String cleanup = methodSource(source, "void detachPageListeners(View view)");
        // 源码守卫只防本次接口误用，不能代替 Android Spinner 切页/销毁实测。
        assertTrue("ordinary click cleanup must exclude AdapterView", cleanup.contains(
                "} else {\n            view.setOnClickListener(null);\n        }"));
        assertTrue(cleanup.contains("if (view instanceof AdapterView)"));
        assertTrue(cleanup.contains("adapter.setOnItemSelectedListener(null)"));
        assertTrue("Spinner also prohibits item click listeners", !cleanup.contains("setOnItemClickListener"));
        assertTrue(cleanup.contains("detachPageListeners(group.getChildAt(index))"));
    }

    @Test
    public void importConfirmationUsesSettingsDialogStyle() throws Exception {
        String source = readSources("SettingsBackupUi");
        String dialog = methodSource(source, "View createImportConfirmDialogView(");
        assertTrue(dialog.contains("roundedBg(ui.COLOR_SURFACE_HIGH, 12)"));
        assertTrue(dialog.contains("actionButton(\"取消\", Color.TRANSPARENT, ui.COLOR_TEXT_SECONDARY)"));
        assertTrue(dialog.contains("actionButton(includesRules ? \"确认替换\" : \"确认覆盖\", ui.COLOR_PRIMARY, Color.WHITE)"));
    }

    @Test
    public void importedLauncherIconUsesTheSnapshotAcknowledgedByBothStores() throws Exception {
        String activity = methodSource(readSources("SettingsActivity"), "void onSettingsWritten(");
        assertTrue(activity.contains("backup.onSettingsWritten(generation, snapshot,"));
        String backup = methodSource(readSources("SettingsBackupUi"), "boolean onSettingsWritten(");
        int match = backup.indexOf("if (generation == importSaveGeneration)");
        int ack = backup.indexOf("restore.settingsSaveFinished(");
        int completed = backup.indexOf("!= SettingsRestoreCoordinator.Completion.SETTINGS_SAVED");
        int launcher = backup.indexOf("|| DesktopIconController.sync(activity, snapshot.showDesktopIcon, snapshot.useLegacyLogo)");
        assertTrue(match >= 0 && ack > match && completed > ack && launcher > completed);
    }

    private static Set<String> keys(Pattern pattern, String source) {
        Set<String> result = new LinkedHashSet<>();
        Matcher matcher = pattern.matcher(source);
        while (matcher.find()) result.add(matcher.group(1));
        return result;
    }

    @Test
    public void searchBindingsMatchTheExistingIndexCoverage() throws Exception {
        String index = readSources("SettingsSearchIndex");
        Set<String> indexed = keys(Pattern.compile("(?:add\\(entries, |new Entry\\()\"([^\"]+)\""), index);
        assertTrue(indexed.size() > 50);
        // 第 07 轮的关于页已有这两个索引项，定位失败时仍使用原分组提示。
        Set<String> previouslyUnbound = new LinkedHashSet<>();
        previouslyUnbound.add("showDesktopIcon");
        previouslyUnbound.add("legacyLogo");
        Matcher binding = Pattern.compile("navigation\\.searchTarget\\(\"([^\"]+)\"")
                .matcher(readSources(EDIT_OWNERS) + readSources("SettingsBackupUi"));
        Set<String> bound = new LinkedHashSet<>();
        while (binding.find()) assertTrue("重复绑定搜索目标 " + binding.group(1), bound.add(binding.group(1)));
        assertTrue(indexed.containsAll(bound));
        indexed.removeAll(bound);
        assertEquals(previouslyUnbound, indexed);
    }

    @Test
    public void modeDependentStateIsReconciledBeforeBindingRuleAndGestureControls() throws Exception {
        String page = readSources("SettingsAdvancedPage");
        String build = methodSource(page, "void build(LinearLayout root)");
        int reconcile = build.indexOf("updateModeSpecificControls();");
        assertTrue(reconcile > build.indexOf("display.build(root);"));
        assertTrue(reconcile < build.indexOf("buildRuleSection(root);"));
        assertTrue(reconcile < build.indexOf("gestures.buildInteractionSection(root);"));
        String update = methodSource(page, "void updateExperimentalControls()");
        assertTrue(update.contains("islandCaptureUi.setConversionEnabled(modeEnabled);"));
        assertTrue(update.contains("gestures.updateControls();"));
        assertTrue(methodSource(readSources("SettingsHomePage"), "void updateModeButtons()")
                .contains("onModeUpdated.run();"));
        assertTrue(readSources("SettingsActivity").contains("() -> advanced.updateModeSpecificControls()"));
    }

    /**
     * 文本框输入必须合并保存。真机 0.37.1 日志逐字符提交（7 秒窗口内最多 57 次保存，共 66 次），
     * 并逐字符把 islandSideSeparator 落盘成 `'的*@&@*…` 这类半截值；守卫要求 debounce 与
     * "离开页面前冲刷"同时存在，否则最后一次输入会丢。
     */
    @Test
    public void textFieldInputIsCoalescedAndFlushed() throws Exception {
        String source = readSources("SettingsAdvancedPage", "SettingsDisplaySection");
        assertTrue(source.contains("private void scheduleTextSave()"));
        assertTrue(source.contains("postDelayed(textSaveRunnable, TEXT_SAVE_DEBOUNCE_MS)"));
        assertTrue(source.contains("void flushTextSave()"));
        assertTrue(source.contains("focusMaxDisplayInput.hasFocus()) onTextEdited.run()"));
        // 暂停与销毁两条路径都不能丢最后一次输入。
        assertTrue(readSources("SettingsActivity").contains("advanced.flushTextSave();"));
        assertTrue(source.contains("this::scheduleTextSave"));
        assertTrue(source.contains("textSaveHandler.removeCallbacks(textSaveRunnable);"));
        // 逐字符直接保存是本次修复前的形态，不得回归。
        assertTrue(source.contains("if (field.hasFocus()) scheduleTextSave();"));
    }

    private static String methodSource(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue("缺少方法 " + signature, start >= 0);
        return source.substring(start, source.indexOf("\n    }", start));
    }

    private static String readSources(String... owners) throws Exception {
        StringBuilder files = new StringBuilder();
        for (String owner : owners) files.append(readSettingsSource(owner)).append('\n');
        return files.toString();
    }

    private static String readSettingsSource(String owner) throws Exception {
        String relative = "src/main/java/com/hyperos3/focusrestore/" + owner + ".java";
        File directory = new File(System.getProperty("user.dir", "."));
        StringBuilder tried = new StringBuilder();
        for (int depth = 0; depth < 4 && directory != null; depth++) {
            for (File base : new File[]{directory, new File(directory, "app")}) {
                File candidate = new File(base, relative);
                if (candidate.isFile()) {
                    // 工作区可能按 core.autocrlf 使用 CRLF；结构守卫应忽略换行编码。
                    return new String(Files.readAllBytes(candidate.toPath()),
                            StandardCharsets.UTF_8).replace("\r\n", "\n");
                }
                tried.append(candidate.getPath()).append(", ");
            }
            directory = directory.getParentFile();
        }
        throw new AssertionError(owner + ".java 未找到，已查找 " + tried);
    }
}
