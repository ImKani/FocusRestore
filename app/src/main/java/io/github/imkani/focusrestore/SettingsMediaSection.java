/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** 媒体设置、字段选择和行拖动的生命周期。 */
final class SettingsMediaSection {
    private final Activity activity;
    private final SettingsUi ui;
    private final SettingsNavigation navigation;
    private final Runnable updateInterdependentControls;
    private final BooleanSupplier closed;
    private final Runnable changed;

    SettingsMediaSection(Activity activity, SettingsUi ui, SettingsNavigation navigation, Runnable updateInterdependentControls,
            BooleanSupplier closed, Runnable changed) {
        this.activity = activity;
        this.ui = ui;
        this.navigation = navigation;
        this.updateInterdependentControls = updateInterdependentControls;
        this.closed = closed;
        this.changed = changed;
    }

    void finishDrag() {
        if (mediaFieldDragHandler != null) mediaFieldDragHandler.finish(false);
    }

    private TextView mediaClickSummary;
    private TextView mediaBriefSummary;
    private Switch mediaFocusSwitch;
    private SettingsUi.ChoiceButton mediaFocusClickField;
    private SettingsUi.ChoiceButton mediaFocusCastPickerField;
    private Switch mediaBriefDisplaySwitch;
    private LinearLayout mediaBriefFieldsContainer;
    private final LinearLayout[] mediaBriefFieldRows = new LinearLayout[MediaBriefFields.FIELD_COUNT];
    private MediaFieldDragHandler mediaFieldDragHandler;
    private boolean pendingMediaFocusEnabled;
    private boolean pendingMediaFocusNativeBanner;
    private int pendingMediaFocusCastPicker = FocusRestoreSettings.DEFAULT_MEDIA_FOCUS_CAST_PICKER;
    private boolean pendingMediaFocusCastDirect = FocusRestoreSettings.DEFAULT_MEDIA_FOCUS_CAST_DIRECT;
    private boolean pendingMediaBriefDisplay;
    private java.util.List<Integer> pendingMediaBriefFields = MediaBriefFields.defaultOrder();

    void build(LinearLayout root) {
        LinearLayout mediaPanel = ui.panel();
        mediaFocusSwitch = ui.createSwitch("启用媒体焦点通知（实验性）");
        mediaPanel.addView(mediaFocusSwitch, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(mediaPanel, "在状态栏显示当前媒体。关闭后保留下方配置；实际显示和横幅兼容性因 ROM 而异。");
        ui.addSettingSubheading(mediaPanel, "显示内容");
        mediaBriefDisplaySwitch = ui.createSwitch("媒体焦点简短显示");
        mediaPanel.addView(mediaBriefDisplaySwitch, ui.matchWrap(ui.dp(4)));
        mediaBriefSummary = ui.addSettingSummary(mediaPanel, "");
        mediaBriefFieldsContainer = new LinearLayout(activity);
        mediaBriefFieldsContainer.setOrientation(LinearLayout.VERTICAL);
        mediaBriefFieldsContainer.setPadding(0, ui.dp(6), 0, ui.dp(6));
        mediaPanel.addView(mediaBriefFieldsContainer, ui.matchWrap(ui.dp(8)));
        rebuildMediaBriefFieldRows();
        mediaFieldDragHandler = new MediaFieldDragHandler();
        mediaBriefFieldsContainer.setOnTouchListener(mediaFieldDragHandler);
        ui.addSettingSubheading(mediaPanel, "点击与流转");
        mediaClickSummary = ui.addSettingSummary(mediaPanel, "");

        mediaFocusClickField = ui.choiceButton("点击媒体焦点通知",
                new String[]{"展开媒体横幅", "直接展开流转界面"},
                pendingMediaFocusCastDirect ? 1 : 0,
                position -> selectMediaFocusClick(position == 1));
        mediaPanel.addView(mediaFocusClickField, ui.matchWrap(ui.dp(4)));
        ui.addSettingDivider(mediaPanel);

        mediaFocusCastPickerField = ui.choiceButton("无缝流转入口",
                new String[]{"小米妙播", "安卓原生"},
                pendingMediaFocusCastPicker == FocusRestoreSettings.CAST_PICKER_MIPLAY ? 0 : 1,
                position -> selectMediaFocusCastPicker(position == 0
                        ? FocusRestoreSettings.CAST_PICKER_MIPLAY
                        : FocusRestoreSettings.CAST_PICKER_NATIVE));
        mediaPanel.addView(mediaFocusCastPickerField, ui.matchWrap(ui.dp(4)));
        ui.addSettingSummary(mediaPanel, "适用于直接展开流转及媒体横幅内的流转入口；妙播不可用时回退安卓原生。");
        navigation.addCollapsibleSection(root, "媒体焦点（实验性）", mediaPanel);
    }

    private void rebuildMediaBriefFieldRows() {
        if (mediaBriefFieldsContainer == null) return;
        mediaBriefFieldsContainer.removeAllViews();
        java.util.List<Integer> order = orderedMediaFields();
        int index = 0;
        for (int field : order) {
            mediaBriefFieldRows[index++] = mediaBriefFieldRow(field);
            mediaBriefFieldsContainer.addView(mediaBriefFieldRows[index - 1], ui.matchWrap(ui.dp(2)));
        }
        for (int i = index; i < MediaBriefFields.FIELD_COUNT; i++) mediaBriefFieldRows[i] = null;
    }

    private java.util.List<Integer> orderedMediaFields() {
        java.util.List<Integer> order = new java.util.ArrayList<>(MediaBriefFields.FIELD_COUNT);
        for (int field : pendingMediaBriefFields) {
            if (field >= 0 && field < MediaBriefFields.FIELD_COUNT && !order.contains(field)) {
                order.add(field);
            }
        }
        for (int field = 0; field < MediaBriefFields.FIELD_COUNT; field++) {
            if (!order.contains(field)) order.add(field);
        }
        return order;
    }

    private LinearLayout mediaBriefFieldRow(int field) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setTag(field);
        Switch toggle = new Switch(activity);
        toggle.setText(MediaBriefFields.label(field));
        toggle.setTextSize(15);
        ui.styleSwitch(toggle);
        // 先置位再挂监听，重建行时不触发 markPending。
        toggle.setChecked(pendingMediaBriefFields.contains(field));
        toggle.setOnCheckedChangeListener((button, checked) -> {
            refreshMediaBriefFields();
            changed.run();
        });
        row.addView(toggle, new LinearLayout.LayoutParams(0, ui.dp(48), 1f));
        TextView grip = ui.text("≡", 17, ui.COLOR_TEXT_SECONDARY);
        grip.setGravity(Gravity.CENTER);
        grip.setPadding(ui.dp(10), 0, ui.dp(10), 0);
        row.addView(grip, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(48)));
        return row;
    }

    /** 按当前行顺序收集勾选字段，作为持久化的有序列表。 */
    private void refreshMediaBriefFields() {
        java.util.List<Integer> fields = new java.util.ArrayList<>(MediaBriefFields.FIELD_COUNT);
        for (LinearLayout row : mediaBriefFieldRows) {
            if (row == null) continue;
            Switch toggle = (Switch) row.getChildAt(0);
            if (toggle != null && toggle.isChecked()) {
                int field = (Integer) row.getTag();
                if (!fields.contains(field)) fields.add(field);
            }
        }
        pendingMediaBriefFields = fields;
    }

    private void updateMediaBriefControls() {
        if (mediaBriefFieldsContainer == null) return;
        boolean editable = pendingMediaFocusEnabled && pendingMediaBriefDisplay;
        ui.setControlEnabled(mediaBriefDisplaySwitch, pendingMediaFocusEnabled);
        if (mediaBriefSummary != null) mediaBriefSummary.setText(!pendingMediaFocusEnabled
                ? "需先开启“启用媒体焦点通知”。关闭媒体时保留字段选择与顺序。"
                : !pendingMediaBriefDisplay
                        ? "开启后可勾选字段并按住行拖动排序，仅影响状态栏内容，不影响媒体横幅。"
                        : "按下方顺序显示勾选的字段；按住行拖动排序。仅影响状态栏内容，不影响媒体横幅。");
        mediaBriefFieldsContainer.setAlpha(editable ? 1f : 0.38f);
        for (LinearLayout row : mediaBriefFieldRows) {
            if (row == null) continue;
            Switch toggle = (Switch) row.getChildAt(0);
            if (toggle != null) toggle.setEnabled(editable);
        }
    }

    private final class MediaFieldDragHandler implements View.OnTouchListener {
        private final int touchSlop = ViewConfiguration.get(activity).getScaledTouchSlop();
        private int pointerId = -1;
        private LinearLayout touchedRow;
        private boolean dragging;
        private float downY, pointerOffset;
        private final Runnable armDrag = () -> {
            if (closed.getAsBoolean() || touchedRow == null || mediaFieldDragHandler != this
                    || !pendingMediaFocusEnabled || !pendingMediaBriefDisplay
                    || mediaBriefFieldsContainer == null
                    || !mediaBriefFieldsContainer.isAttachedToWindow()) return;
            dragging = true;
            mediaBriefFieldsContainer.getParent().requestDisallowInterceptTouchEvent(true);
            touchedRow.setElevation(ui.dp(6));
            touchedRow.setAlpha(0.94f);
            touchedRow.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        };

        @Override
        public boolean onTouch(View view, MotionEvent event) {
            if (!pendingMediaFocusEnabled || !pendingMediaBriefDisplay) return false;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                finish(false);
                for (LinearLayout row : mediaBriefFieldRows) {
                    if (row != null && event.getY() >= row.getTop() && event.getY() < row.getBottom()) {
                        touchedRow = row;
                        break;
                    }
                }
                if (touchedRow == null) return false;
                pointerId = event.getPointerId(0);
                downY = event.getY();
                pointerOffset = downY - touchedRow.getTop();
                view.postDelayed(armDrag, ViewConfiguration.getLongPressTimeout());
                return true;
            }
            if (touchedRow == null) return false;
            if (action == MotionEvent.ACTION_CANCEL || event.getPointerCount() != 1
                    || event.findPointerIndex(pointerId) < 0) {
                finish(false);
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                if (!dragging) {
                    if (Math.abs(event.getY() - downY) > touchSlop) finish(false);
                    return true;
                }
                moveRow(event.getY());
                return true;
            }
            if (action == MotionEvent.ACTION_UP) {
                if (dragging) moveRow(event.getY());
                finish(dragging);
                return true;
            }
            return true;
        }

        private int draggingSlot() {
            for (int slot = 0; slot < mediaBriefFieldRows.length; slot++) {
                if (mediaBriefFieldRows[slot] == touchedRow) return slot;
            }
            return -1;
        }

        private float slotTop(int slot) {
            float top = mediaBriefFieldsContainer.getPaddingTop();
            for (int index = 0; index < slot; index++) {
                LinearLayout row = mediaBriefFieldRows[index];
                LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) row.getLayoutParams();
                top += params.topMargin + row.getHeight() + params.bottomMargin;
            }
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams)
                    mediaBriefFieldRows[slot].getLayoutParams();
            return top + params.topMargin;
        }

        private void moveRow(float pointerY) {
            int slot = draggingSlot();
            if (slot < 0) return;
            float[] slotCenters = new float[MediaBriefFields.FIELD_COUNT];
            for (int index = 0; index < slotCenters.length; index++) {
                slotCenters[index] = slotTop(index) + mediaBriefFieldRows[index].getHeight() / 2f;
            }
            int target = FocusIconDragGeometry.targetSlot(pointerY, pointerOffset,
                    touchedRow.getHeight(), slot, slotCenters);
            while (slot > target) {
                mediaBriefFieldRows[slot] = mediaBriefFieldRows[slot - 1];
                mediaBriefFieldRows[--slot] = touchedRow;
            }
            while (slot < target) {
                mediaBriefFieldRows[slot] = mediaBriefFieldRows[slot + 1];
                mediaBriefFieldRows[++slot] = touchedRow;
            }
            float top = Math.max(0f, Math.min(pointerY - pointerOffset,
                    mediaBriefFieldsContainer.getHeight() - touchedRow.getHeight()));
            for (int index = 0; index < mediaBriefFieldRows.length; index++) {
                LinearLayout row = mediaBriefFieldRows[index];
                if (row == null) continue;
                row.setTranslationY((row == touchedRow ? top : slotTop(index)) - row.getTop());
            }
        }

        void finish(boolean commit) {
            if (mediaBriefFieldsContainer == null) return;
            mediaBriefFieldsContainer.removeCallbacks(armDrag);
            if (touchedRow == null) return;
            if (commit && dragging) refreshMediaBriefFields();
            for (LinearLayout row : mediaBriefFieldRows) {
                if (row == null) continue;
                row.setTranslationY(0f);
                row.setElevation(0f);
                row.setAlpha(1f);
            }
            touchedRow = null;
            pointerId = -1;
            if (dragging) {
                rebuildMediaBriefFieldRows();
                updateMediaBriefControls();
                mediaBriefFieldsContainer.getParent().requestDisallowInterceptTouchEvent(false);
                if (commit) changed.run();
            }
            dragging = false;
        }
    }

    private void selectMediaFocusClick(boolean castDirect) {
        if (pendingMediaFocusCastDirect == castDirect) return;
        pendingMediaFocusCastDirect = castDirect;
        changed.run();
    }

    private void syncMediaFocusClickField() {
        if (mediaFocusClickField == null) return;
        mediaFocusClickField.setSelectedPosition(pendingMediaFocusCastDirect ? 1 : 0);
    }

    private void selectMediaFocusCastPicker(int picker) {
        int normalized = FocusRestoreSettings.normalizeCastPicker(picker);
        if (pendingMediaFocusCastPicker == normalized) return;
        pendingMediaFocusCastPicker = normalized;
        changed.run();
    }

    private void syncMediaFocusCastPickerField() {
        if (mediaFocusCastPickerField == null) return;
        mediaFocusCastPickerField.setSelectedPosition(
                pendingMediaFocusCastPicker == FocusRestoreSettings.CAST_PICKER_MIPLAY ? 0 : 1);
    }
    void save(Bundle outState) {
        outState.putBoolean("m3.mediaFocus", pendingMediaFocusEnabled);
        outState.putBoolean("m3.mediaFocusNativeBanner", pendingMediaFocusNativeBanner);
        outState.putInt("m3.mediaFocusCastPicker", pendingMediaFocusCastPicker);
        outState.putBoolean("m3.mediaFocusCastDirect", pendingMediaFocusCastDirect);
        outState.putBoolean("m3.mediaBriefDisplay", pendingMediaBriefDisplay);
        outState.putString("m3.mediaBriefFields", MediaBriefFields.encode(pendingMediaBriefFields));
    }

    void restore(Bundle state) {
        pendingMediaFocusEnabled = state.getBoolean("m3.mediaFocus", pendingMediaFocusEnabled);
        pendingMediaFocusNativeBanner = state.getBoolean("m3.mediaFocusNativeBanner",
                pendingMediaFocusNativeBanner);
        pendingMediaFocusCastPicker = FocusRestoreSettings.normalizeCastPicker(
                state.getInt("m3.mediaFocusCastPicker", pendingMediaFocusCastPicker));
        pendingMediaFocusCastDirect = state.getBoolean("m3.mediaFocusCastDirect",
                pendingMediaFocusCastDirect);
        pendingMediaBriefDisplay = state.getBoolean("m3.mediaBriefDisplay", pendingMediaBriefDisplay);
        pendingMediaBriefFields = MediaBriefFields.parseOrKeepLoaded(
                state.getString("m3.mediaBriefFields"), pendingMediaBriefFields);
    }

    void load(FocusRestoreSettings settings) {
        pendingMediaFocusEnabled = settings.mediaFocusEnabled;
        pendingMediaFocusNativeBanner = settings.mediaFocusNativeBanner;
        pendingMediaFocusCastPicker = settings.mediaFocusCastPicker;
        pendingMediaFocusCastDirect = settings.mediaFocusCastDirect;
        pendingMediaBriefDisplay = settings.mediaBriefDisplay;
        pendingMediaBriefFields = new java.util.ArrayList<>(settings.mediaBriefFields);
    }

    void apply(FocusRestoreSettings.Editor editor) {
        editor.mediaFocusEnabled(pendingMediaFocusEnabled);
        editor.mediaFocusNativeBanner(pendingMediaFocusNativeBanner);
        editor.mediaFocusCastPicker(pendingMediaFocusCastPicker);
        editor.mediaFocusCastDirect(pendingMediaFocusCastDirect);
        editor.mediaBriefDisplay(pendingMediaBriefDisplay);
        editor.mediaBriefFields(pendingMediaBriefFields);
    }

    void detach() {
        mediaClickSummary = null;
        mediaBriefSummary = null;
        mediaFocusSwitch = null;
        mediaFocusClickField = null;
        mediaFocusCastPickerField = null;
        mediaBriefDisplaySwitch = null;
        if (mediaFieldDragHandler != null) mediaFieldDragHandler.finish(false);
        mediaFieldDragHandler = null;
        if (mediaBriefFieldsContainer != null) mediaBriefFieldsContainer.setOnTouchListener(null);
        mediaBriefFieldsContainer = null;
        java.util.Arrays.fill(mediaBriefFieldRows, null);
    }

    void bindSearch() {
        navigation.searchTarget("media", mediaFocusSwitch);
        navigation.searchTarget("mediaBrief", mediaBriefDisplaySwitch);
        navigation.searchTarget("mediaFields", mediaBriefFieldsContainer);
        navigation.searchTarget("mediaClick", mediaFocusClickField);
        navigation.searchTarget("mediaCast", mediaFocusCastPickerField);
    }

    void installListeners() {
        if (mediaFocusSwitch != null) mediaFocusSwitch.setOnCheckedChangeListener((b, c) -> {
            pendingMediaFocusEnabled = c;
            // 两个媒体子项额外依赖本开关，立即重算可用状态。
            updateInterdependentControls.run();
            changed.run();
        });
        if (mediaBriefDisplaySwitch != null) mediaBriefDisplaySwitch.setOnCheckedChangeListener((b, c) -> {
            pendingMediaBriefDisplay = c;
            updateMediaBriefControls();
            changed.run();
        });
    }

    void syncControls() {
        mediaFocusSwitch.setChecked(pendingMediaFocusEnabled);
        syncMediaFocusClickField();
        syncMediaFocusCastPickerField();
        mediaBriefDisplaySwitch.setChecked(pendingMediaBriefDisplay);
        updateMediaBriefControls();
    }

    void updateForBanner(boolean nativeBannerEnabled) {
        boolean mediaSubEnabled = nativeBannerEnabled && pendingMediaFocusEnabled;
        if (mediaClickSummary != null) mediaClickSummary.setText(mediaSubEnabled
                ? "以下两项用于媒体短按；由“点击与手势”中的“点击展开横幅”开关启用。"
                : !pendingMediaFocusEnabled && !nativeBannerEnabled
                        ? "需同时开启“启用媒体焦点通知”和“点击与手势 → 点击展开横幅”。"
                        : !pendingMediaFocusEnabled
                                ? "需先开启本组“启用媒体焦点通知”。"
                                : "需先开启“点击与手势 → 点击展开横幅”。");
        ui.setControlEnabled(mediaFocusClickField,
                mediaSubEnabled);
        ui.setControlEnabled(mediaFocusCastPickerField, mediaSubEnabled);
        if ((!pendingMediaFocusEnabled || !pendingMediaBriefDisplay) && mediaFieldDragHandler != null) {
            mediaFieldDragHandler.finish(false);
        }
        updateMediaBriefControls();
    }
}
