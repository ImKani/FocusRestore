/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 搜索弹窗、输入、结果位置及高亮的生命周期。 */
final class SettingsSearchUi {
    private final Activity activity;
    private final SettingsUi ui;
    private final BooleanSupplier destroyed;
    private final BooleanSupplier saveBlocked;
    private final Runnable beforeOpen;
    private final Consumer<SettingsSearchIndex.Entry> select;

    SettingsSearchUi(Activity activity, SettingsUi ui, BooleanSupplier destroyed, BooleanSupplier saveBlocked,
            Runnable beforeOpen, Consumer<SettingsSearchIndex.Entry> select) {
        this.activity = activity;
        this.ui = ui;
        this.destroyed = destroyed;
        this.saveBlocked = saveBlocked;
        this.beforeOpen = beforeOpen;
        this.select = select;
    }

    void save(Bundle outState) {
        outState.putBoolean("ui.settingsSearchOpen", settingsSearchDialog != null
                && settingsSearchDialog.isShowing());
        outState.putString("ui.settingsSearchQuery", settingsSearchQuery);
    }

    void reopen(Bundle state) {
        if (state != null && state.getBoolean("ui.settingsSearchOpen", false)) {
            settingsSearchQuery = state.getString("ui.settingsSearchQuery", "");
            showSettingsSearch();
        }
    }

    void close() {
        if (settingsSearchDialog != null) settingsSearchDialog.dismiss();
    }

    private Dialog settingsSearchDialog;
    private String settingsSearchQuery = "";
    private View searchHighlightTarget;
    private Drawable searchHighlightOriginal;
    private Runnable clearSearchHighlight;

    void showSettingsSearch() {
        if (destroyed.getAsBoolean() || activity.isFinishing() || settingsSearchDialog != null) return;
        if (saveBlocked.getAsBoolean()) {
            ui.showFeedback("正在导入配置，请稍候。");
            return;
        }
        beforeOpen.run();
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(12));
        root.setBackground(ui.roundedBg(ui.COLOR_SURFACE_HIGH, 16));
        if (Build.VERSION.SDK_INT >= 29) root.setForceDarkAllowed(false);
        TextView title = ui.text("搜索设置", 18, ui.COLOR_TEXT_PRIMARY);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        root.addView(title, ui.matchWrap(ui.dp(12)));
        LinearLayout searchRow = new LinearLayout(activity);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        EditText query = ui.input("搜索名称或关键词，如图标、间距、妙播");
        query.setSingleLine(true);
        query.setInputType(InputType.TYPE_CLASS_TEXT);
        query.setFilters(new InputFilter[]{new InputFilter.LengthFilter(256)});
        query.setContentDescription("搜索设置名称或关键词");
        query.setBackground(ui.roundedBg(ui.COLOR_SURFACE, 10));
        query.setText(settingsSearchQuery);
        query.setSelection(query.length());
        searchRow.addView(query, new LinearLayout.LayoutParams(0, ui.dp(48), 1f));
        Button clear = ui.actionButton("清空", Color.TRANSPARENT, ui.COLOR_TEXT_SECONDARY);
        clear.setContentDescription("清空设置搜索内容");
        clear.setPadding(ui.dp(12), 0, ui.dp(12), 0);
        clear.setEnabled(query.length() > 0);
        searchRow.addView(clear, new LinearLayout.LayoutParams(-2, ui.dp(48)));
        root.addView(searchRow, ui.matchWrap(ui.dp(8)));
        TextView status = ui.text("", 13, ui.COLOR_TEXT_SECONDARY);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status, ui.matchWrap(ui.dp(4)));
        FrameLayout results = new FrameLayout(activity);
        ListView list = new ListView(activity);
        list.setDivider(new ColorDrawable(ui.COLOR_DIVIDER));
        list.setDividerHeight(1);
        list.setBackgroundColor(Color.TRANSPARENT);
        TextView empty = ui.text("没有找到相关设置，试试“宽度”“长按”或“媒体”。", 14, ui.COLOR_TEXT_SECONDARY);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(ui.dp(16), ui.dp(24), ui.dp(16), ui.dp(24));
        results.addView(list, new FrameLayout.LayoutParams(-1, -1));
        results.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        list.setEmptyView(empty);
        SettingsSearchAdapter adapter = new SettingsSearchAdapter();
        list.setAdapter(adapter);
        root.addView(results, new LinearLayout.LayoutParams(-1, 0, 1f));
        Runnable filter = () -> {
            adapter.update(query.getText().toString());
            status.setText(query.length() == 0 ? "全部设置 · 点击结果定位"
                    : "找到 " + adapter.getCount() + " 项设置");
            clear.setEnabled(query.length() > 0);
        };
        TextWatcher watcher = new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                settingsSearchQuery = s.toString();
                filter.run();
            }
            public void afterTextChanged(Editable value) { }
        };
        query.addTextChangedListener(watcher);
        clear.setOnClickListener(view -> { query.setText(""); query.requestFocus(); });
        Button close = ui.actionButton("关闭", Color.TRANSPARENT, ui.COLOR_PRIMARY);
        close.setOnClickListener(view -> dialog.dismiss());
        close.setMinimumHeight(ui.dp(48));
        root.addView(close, new LinearLayout.LayoutParams(-1, -2));
        list.setOnItemClickListener((parent, view, position, id) -> {
            SettingsSearchIndex.Entry entry = adapter.getItem(position);
            InputMethodManager keyboard = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (keyboard != null) keyboard.hideSoftInputFromWindow(query.getWindowToken(), 0);
            dialog.dismiss();
            select.accept(entry);
        });
        dialog.setContentView(root);
        settingsSearchDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            query.removeTextChangedListener(watcher);
            clear.setOnClickListener(null);
            close.setOnClickListener(null);
            list.setOnItemClickListener(null);
            list.setAdapter(null);
            if (settingsSearchDialog == dialog) settingsSearchDialog = null;
        });
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        filter.run();
        query.requestFocus();
        dialog.show();
        window = dialog.getWindow();
        if (window != null) {
            android.util.DisplayMetrics metrics = activity.getResources().getDisplayMetrics();
            window.setLayout(Math.max(1, Math.min(ui.dp(560), metrics.widthPixels - ui.dp(24))),
                    Math.max(1, (int) (metrics.heightPixels * 0.78f)));
        }
    }

    private final class SettingsSearchAdapter extends BaseAdapter {
        private List<SettingsSearchIndex.Entry> entries = Collections.emptyList();

        void update(String query) {
            entries = SettingsSearchIndex.search(query, BuildConfig.DEBUG);
            notifyDataSetChanged();
        }

        @Override public int getCount() { return entries.size(); }
        @Override public SettingsSearchIndex.Entry getItem(int position) { return entries.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            LinearLayout row;
            if (recycled instanceof LinearLayout) {
                row = (LinearLayout) recycled;
            } else {
                row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(ui.dp(10), ui.dp(12), ui.dp(10), ui.dp(12));
                row.setMinimumHeight(ui.dp(64));
                row.addView(ui.text("", 15, ui.COLOR_TEXT_PRIMARY), ui.matchWrap(ui.dp(4)));
                row.addView(ui.text("", 12, ui.COLOR_TEXT_SECONDARY), ui.matchWrap(0));
            }
            SettingsSearchIndex.Entry entry = getItem(position);
            ((TextView) row.getChildAt(0)).setText(entry.title);
            ((TextView) row.getChildAt(1)).setText(entry.location());
            return row;
        }
    }

    void showSearchLocation(View target, View located) {
        if (located != target || !target.isEnabled()) ui.showFeedback("已定位；此项需先开启所属功能。");
        highlightSettingsSearchTarget(located);
    }

    View positionSearchTarget(ScrollView scroll, View target) {
        // 首帧定位时页面可能仍不可见，只检查目标到滚动容器之间的局部显隐。
        View visibleTarget = target;
        for (View node = target; node != scroll && node.getParent() instanceof View;
                node = (View) node.getParent()) {
            if (node.getVisibility() != View.VISIBLE) visibleTarget = (View) node.getParent();
        }
        android.graphics.Rect rect = new android.graphics.Rect();
        visibleTarget.getDrawingRect(rect);
        scroll.offsetDescendantRectToMyCoords(visibleTarget, rect);
        scroll.scrollTo(0, Math.max(0, rect.top - ui.dp(64)));
        return visibleTarget;
    }

    void highlightSettingsSearchTarget(View target) {
        clearSettingsSearchHighlight();
        searchHighlightTarget = target;
        searchHighlightOriginal = target.getForeground();
        GradientDrawable highlight = new GradientDrawable();
        highlight.setColor(Color.TRANSPARENT);
        highlight.setCornerRadius(ui.dp(8));
        highlight.setStroke(ui.dp(2), ui.COLOR_PRIMARY);
        target.setForeground(highlight);
        clearSearchHighlight = this::clearSettingsSearchHighlight;
        target.postDelayed(clearSearchHighlight, 1800L);
        target.announceForAccessibility("已定位设置");
    }

    void clearSettingsSearchHighlight() {
        if (searchHighlightTarget != null) {
            if (clearSearchHighlight != null) searchHighlightTarget.removeCallbacks(clearSearchHighlight);
            searchHighlightTarget.setForeground(searchHighlightOriginal);
        }
        searchHighlightTarget = null;
        searchHighlightOriginal = null;
        clearSearchHighlight = null;
    }
}
