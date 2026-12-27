/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListPopupWindow;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/** 设置界面共用的 Framework 主题、控件及即时反馈。 */
final class SettingsUi {
    private final Activity context;
    private final Runnable onDefaultReset;
    final boolean nightMode;
    final int COLOR_PRIMARY;
    final int COLOR_PRIMARY_LIGHT;
    final int COLOR_BACKGROUND;
    final int COLOR_TEXT_PRIMARY;
    final int COLOR_TEXT_SECONDARY;
    final int COLOR_DIVIDER;
    final int COLOR_SURFACE;
    final int COLOR_SURFACE_HIGH;
    final int COLOR_NAV_SELECTED;

    SettingsUi(Activity context, Runnable onDefaultReset) {
        this.context = context;
        this.onDefaultReset = onDefaultReset;
        nightMode = (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        COLOR_PRIMARY = nightMode ? 0xFF52758C : 0xFF3E5F7A;
        COLOR_PRIMARY_LIGHT = nightMode ? 0xFF2D4657 : 0xFFC7DCEB;
        COLOR_BACKGROUND = nightMode ? 0xFF101417 : 0xFFF2F5F8;
        COLOR_TEXT_PRIMARY = nightMode ? 0xFFE5E9EC : 0xFF191C1E;
        COLOR_TEXT_SECONDARY = nightMode ? 0xFFB8C1C7 : 0xFF42474B;
        COLOR_DIVIDER = nightMode ? 0xFF495057 : 0xFFC2C7CB;
        COLOR_SURFACE = nightMode ? 0xFF181D21 : 0xFFF7FAFC;
        COLOR_SURFACE_HIGH = nightMode ? 0xFF20272C : 0xFFE9EEF2;
        COLOR_NAV_SELECTED = nightMode ? 0xFF304B5D : 0xFFD6E4EE;
    }

    void clearPageActions() { defaultActionRefreshers.clear(); }

    void closeFeedback() {
        if (feedbackToast != null) feedbackToast.cancel();
        feedbackToast = null;
    }

    private Toast feedbackToast;
    private final List<Runnable> defaultActionRefreshers = new ArrayList<>();

    LinearLayout panel() {
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(16), dp(16), dp(16), dp(16));
        panel.setBackground(roundedBg(COLOR_SURFACE, 12));
        panel.setElevation(0);
        return panel;
    }

    TextView sectionHeader(String value) {
        TextView header = text(value, 14, COLOR_TEXT_SECONDARY);
        header.setTypeface(header.getTypeface(), Typeface.BOLD);
        header.setPadding(dp(4), dp(4), dp(4), dp(2));
        return header;
    }

    /** 细线只划分完整设置单元，标题、控件和说明不拆开；不参与触摸或读屏。 */
    void addSettingDivider(LinearLayout panel) {
        View divider = new View(context);
        divider.setBackgroundColor(COLOR_DIVIDER);
        divider.setAlpha(0.5f);
        divider.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, 1);
        params.setMargins(dp(4), dp(12), dp(4), dp(12));
        panel.addView(divider, params);
    }

    void addSettingSubheading(LinearLayout panel, String title) {
        if (panel.getChildCount() > 0) addSettingDivider(panel);
        TextView heading = text(title, 14, COLOR_PRIMARY);
        heading.setTypeface(heading.getTypeface(), Typeface.BOLD);
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        panel.addView(heading, matchWrap(dp(8)));
    }

    TextView addSettingSummary(LinearLayout panel, String value) {
        TextView summary = text(value, 13, COLOR_TEXT_SECONDARY);
        summary.setLineSpacing(dp(2), 1f);
        panel.addView(summary, matchWrap(dp(4)));
        return summary;
    }

    Switch createSwitch(String label) {
        Switch control = new Switch(context);
        control.setText(label);
        control.setTextSize(15);
        control.setMinHeight(dp(48));
        control.setPadding(0, 0, 0, 0);
        styleSwitch(control);
        return control;
    }

    Button actionButton(String label, int background, int foreground) {
        Button button = new Button(context);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(14);
        button.setTypeface(button.getTypeface(), Typeface.BOLD);
        button.setTextColor(foreground);
        button.setBackground(roundedBg(background, 12));
        flattenButton(button);
        button.setMinHeight(dp(40));
        button.setPadding(dp(24), 0, dp(24), 0);
        return button;
    }

    EditText input(String hint) {
        EditText e = new EditText(context);
        e.setSingleLine(true);
        e.setTextSize(14);
        e.setHint(hint);
        e.setTextColor(COLOR_TEXT_PRIMARY);
        e.setHintTextColor(COLOR_TEXT_SECONDARY);
        e.setPadding(dp(12), 0, dp(12), 0);
        styleControlSurface(e);
        return e;
    }

    void showFeedback(String message) {
        if (feedbackToast != null) feedbackToast.cancel();
        feedbackToast = Toast.makeText(context, message, Toast.LENGTH_SHORT);
        feedbackToast.show();
    }

    LinearLayout valueRow(String label, String value) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(text(label, 15, COLOR_TEXT_PRIMARY),
                new LinearLayout.LayoutParams(0, -2, 1f));
        TextView val = text(value, 13, COLOR_PRIMARY);
        val.setPadding(dp(4), 0, dp(4), 0);
        val.setSingleLine(true);
        val.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        row.addView(val, new LinearLayout.LayoutParams(numericValueWidth(val), ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private int numericValueWidth(TextView valueView) {
        // 两页共用最长合法显示值的文字宽度，避免随数值变化跳动；按当前字号测量。
        String[] widestValues = {"跟随系统", "不限制", "1600 dp", "-24 dp",
                "10.0 秒", "3599.99 秒", "3600 秒"};
        float textWidth = 0f;
        for (String candidate : widestValues) {
            textWidth = Math.max(textWidth, valueView.getPaint().measureText(candidate));
        }
        return (int) Math.ceil(textWidth) + valueView.getPaddingStart() + valueView.getPaddingEnd();
    }

    /** 默认操作沿用对应设置的启用条件；颜色反映真实配置，滑动和恢复后同步更新。 */
    TextView defaultAction(String caption, String label, Runnable reset,
            BooleanSupplier selected, BooleanSupplier enabled) {
        TextView action = text(caption, 12, COLOR_TEXT_PRIMARY);
        action.setGravity(Gravity.CENTER);
        action.setMinimumHeight(dp(32));
        action.setPadding(dp(8), 0, dp(8), 0);
        action.setContentDescription(label + "，设为" + caption);
        Runnable refresh = () -> {
            action.setTextColor(selected.getAsBoolean() ? COLOR_PRIMARY : COLOR_TEXT_PRIMARY);
            action.setSelected(selected.getAsBoolean());
            setControlEnabled(action, enabled.getAsBoolean());
        };
        defaultActionRefreshers.add(refresh);
        action.setOnClickListener(view -> {
            if (!enabled.getAsBoolean()) return;
            reset.run();
            onDefaultReset.run();
        });
        refresh.run();
        return action;
    }

    void addDefaultRange(LinearLayout panel, String left, String right, String label,
            Runnable reset, BooleanSupplier selected, BooleanSupplier enabled) {
        LinearLayout row = rangeRow(left, right);
        row.addView(defaultAction("默认", label, reset, selected, enabled), 1);
        panel.addView(row, matchWrap(dp(4)));
    }

    void refreshDefaultActions() {
        for (Runnable refresh : defaultActionRefreshers) refresh.run();
    }

    LinearLayout rangeRow(String left, String right) {
        LinearLayout row = new LinearLayout(context);
        row.addView(text(left, 12, COLOR_TEXT_SECONDARY),
                new LinearLayout.LayoutParams(0, -2, 1f));
        TextView r = text(right, 12, COLOR_TEXT_SECONDARY);
        r.setGravity(Gravity.END);
        row.addView(r, new LinearLayout.LayoutParams(0, -2, 1f));
        return row;
    }

    Drawable roundedBg(int color, float radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp((int) radiusDp));
        return drawable;
    }

    void flattenButton(View button) {
        if (button == null) return;
        button.setElevation(0);
        button.setTranslationZ(0f);
        if (Build.VERSION.SDK_INT >= 21) button.setStateListAnimator(null);
    }

    /** 单选设置项：普通按钮，外观沿用原单选项的整行样式，点击打开系统列表弹层。 */
    final class ChoiceButton extends Button {
        private final String label;
        private final String[] options;
        private final TextPaint labelPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint valuePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Paint indicatorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path indicatorPath = new Path();
        private int selectedPosition;
        private IntConsumer onSelected;
        private ListPopupWindow popup;

        ChoiceButton(String label, String[] options, int initialPosition, IntConsumer onSelected) {
            super(context);
            if (options == null || options.length == 0) throw new IllegalArgumentException("empty choice options");
            this.label = label;
            this.options = options.clone();
            this.onSelected = onSelected;
            labelPaint.setColor(COLOR_TEXT_PRIMARY);
            labelPaint.setTextSize(sp(15));
            valuePaint.setColor(COLOR_TEXT_SECONDARY);
            valuePaint.setTextSize(sp(14));
            indicatorPaint.setColor(COLOR_TEXT_SECONDARY);
            setBackground(roundedBg(COLOR_SURFACE_HIGH, 12));
            setPadding(dp(12), dp(8), dp(12), dp(8));
            float textHeight = Math.max(labelPaint.descent() - labelPaint.ascent(),
                    valuePaint.descent() - valuePaint.ascent());
            int minHeight = Math.max(dp(52), (int) Math.ceil(textHeight) + getPaddingTop() + getPaddingBottom());
            setMinHeight(minHeight);
            setMinimumHeight(minHeight);
            setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            setSaveEnabled(false);
            setFocusable(true);
            flattenButton(this);
            setSelectedPosition(initialPosition);
            setOnClickListener(view -> showOptions());
        }

        void setSelectedPosition(int position) {
            if (position < 0 || position >= options.length) position = 0;
            selectedPosition = position;
            setContentDescription(label + "，" + options[position]);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float centerY = getHeight() / 2f;
            float labelBaseline = centerY - (labelPaint.ascent() + labelPaint.descent()) / 2f;
            float valueBaseline = centerY - (valuePaint.ascent() + valuePaint.descent()) / 2f;
            boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            float indicatorWidth = dp(12);
            float gap = dp(6);
            float startX = getPaddingLeft();
            float endX = getWidth() - getPaddingRight();
            drawIndicator(canvas, rtl ? startX : endX - indicatorWidth, centerY, indicatorWidth);
            float textStart = rtl ? startX + indicatorWidth + gap : startX;
            float textEnd = rtl ? endX : endX - indicatorWidth - gap;
            float available = Math.max(0, textEnd - textStart);
            // 沿用原单选项的左右分栏：标签在起始侧，当前值靠近指示器；空间不足时各自省略。
            CharSequence value = TextUtils.ellipsize(options[selectedPosition], valuePaint,
                    available * 0.6f, TextUtils.TruncateAt.END);
            float valueWidth = valuePaint.measureText(value.toString());
            float labelMax = Math.max(0, available - valueWidth - gap);
            CharSequence title = TextUtils.ellipsize(label, labelPaint, labelMax, TextUtils.TruncateAt.END);
            float titleWidth = labelPaint.measureText(title.toString());
            canvas.drawText(title.toString(), rtl ? textEnd - titleWidth : textStart,
                    labelBaseline, labelPaint);
            canvas.drawText(value.toString(), rtl ? textStart : textEnd - valueWidth,
                    valueBaseline, valuePaint);
        }

        private void drawIndicator(Canvas canvas, float left, float centerY, float width) {
            float centerX = left + width / 2f;
            float half = dp(4);
            float gap = dp(2);
            float triangle = dp(4);
            indicatorPath.rewind();
            indicatorPath.moveTo(centerX, centerY - gap - triangle);
            indicatorPath.lineTo(centerX - half, centerY - gap);
            indicatorPath.lineTo(centerX + half, centerY - gap);
            indicatorPath.close();
            indicatorPath.moveTo(centerX - half, centerY + gap);
            indicatorPath.lineTo(centerX + half, centerY + gap);
            indicatorPath.lineTo(centerX, centerY + gap + triangle);
            indicatorPath.close();
            canvas.drawPath(indicatorPath, indicatorPaint);
        }

        private float sp(int value) {
            return value * context.getResources().getDisplayMetrics().scaledDensity;
        }

        private void showOptions() {
            if (!isEnabled() || onSelected == null || !isAttachedToWindow()) return;
            dismissPopup();
            ListPopupWindow menu = createChoicePopup(this, options, selectedPosition, position -> {
                if (popup == null || !isEnabled() || onSelected == null) return;
                boolean changed = position != selectedPosition;
                IntConsumer listener = onSelected;
                setSelectedPosition(position);
                dismissPopup();
                if (changed) listener.accept(position);
            });
            popup = menu;
            menu.setOnDismissListener(() -> { if (popup == menu) popup = null; });
            try {
                menu.show();
                afterShowChoicePopup(menu);
            } catch (RuntimeException unavailable) {
                popup = null;
                menu.dismiss();
            }
        }

        private void dismissPopup() {
            ListPopupWindow menu = popup;
            popup = null;
            if (menu != null) menu.dismiss();
        }

        void clearOptionListener() {
            setOnClickListener(null);
            onSelected = null;
            dismissPopup();
        }

        @Override public void setEnabled(boolean enabled) {
            super.setEnabled(enabled);
            if (!enabled) dismissPopup();
        }

        @Override protected void onDetachedFromWindow() {
            dismissPopup();
            super.onDetachedFromWindow();
        }
    }

    ListPopupWindow createChoicePopup(View anchor, String[] options, int selected, IntConsumer onSelected) {
        ListPopupWindow menu = new ListPopupWindow(context);
        menu.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return options.length; }
            @Override public String getItem(int position) { return options[position]; }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View recycled, ViewGroup parent) {
                TextView item = recycled instanceof TextView ? (TextView) recycled : new TextView(context);
                item.setText(options[position]);
                item.setTextColor(position == selected ? COLOR_PRIMARY : COLOR_TEXT_PRIMARY);
                item.setGravity(Gravity.CENTER);
                item.setPadding(dp(16), dp(8), dp(16), dp(8));
                item.setMinHeight(dp(48));
                item.setTypeface(null, position == selected ? Typeface.BOLD : Typeface.NORMAL);
                return item;
            }
        });
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTextSize(14f * context.getResources().getDisplayMetrics().scaledDensity);
        paint.setTypeface(Typeface.defaultFromStyle(Typeface.BOLD));
        float widest = 0;
        for (String option : options) widest = Math.max(widest, paint.measureText(option));
        int width = Math.min(Math.max(1, context.getResources().getDisplayMetrics().widthPixels - dp(32)),
                Math.max(dp(48), (int) Math.ceil(widest) + dp(32)));
        int height = Math.min(dp(48) * options.length + dp(8),
                context.getResources().getDisplayMetrics().heightPixels / 2);
        menu.setAnchorView(anchor);
        menu.setModal(true);
        menu.setDropDownGravity(Gravity.END);
        menu.setVerticalOffset(dp(4));
        menu.setWidth(width);
        menu.setHeight(height);
        menu.setBackgroundDrawable(roundedBg(COLOR_SURFACE_HIGH, 12));
        // 与 PopupMenu 类似的淡入和轻微缩放，替代默认的下拉展开位移。
        menu.setAnimationStyle(R.style.FocusRestorePopupAnimation);
        menu.setOnItemClickListener((parent, view, position, id) -> onSelected.accept(position));
        return menu;
    }

    void afterShowChoicePopup(ListPopupWindow menu) {
        ListView list = menu.getListView();
        if (list == null) return;
        list.setPadding(0, dp(4), 0, dp(4));
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
    }

    ChoiceButton choiceButton(String label, String[] options, int selected, IntConsumer onSelected) {
        return new ChoiceButton(label, options, selected, onSelected);
    }

    void setChildrenEnabled(View view, boolean enabled) {
        view.setEnabled(enabled);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) {
                setChildrenEnabled(group.getChildAt(index), enabled);
            }
        }
    }

    void setControlEnabled(View control, boolean enabled) {
        if (control == null) return;
        control.setEnabled(enabled);
        control.setAlpha(enabled ? 1f : 0.42f);
    }

    /**
     * 统一输入框的外观，与系统版本切换按钮同一套视觉：
     * {@code COLOR_SURFACE_HIGH} 底色、12dp 圆角、40dp 高。
     */
    void styleControlSurface(View control) {
        if (control == null) return;
        control.setBackground(roundedBg(COLOR_SURFACE_HIGH, 12));
        control.setMinimumHeight(dp(40));
    }

    void applyRootInsets(View view) {
        final int left = view.getPaddingLeft();
        final int top = view.getPaddingTop();
        final int right = view.getPaddingRight();
        final int bottom = view.getPaddingBottom();
        view.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 23) {
                int bottomInset = insets.getSystemWindowInsetBottom();
                if (Build.VERSION.SDK_INT >= 29) {
                    bottomInset = Math.max(bottomInset,
                            insets.getSystemGestureInsets().bottom);
                }
                v.setPadding(left, top + insets.getSystemWindowInsetTop(), right,
                        bottom + bottomInset);
            }
            return insets;
        });
        view.requestApplyInsets();
    }

    void applyTopInsets(View view) {
        final int left = view.getPaddingLeft();
        final int top = view.getPaddingTop();
        final int right = view.getPaddingRight();
        final int bottom = view.getPaddingBottom();
        view.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 23) {
                v.setPadding(left, top + insets.getSystemWindowInsetTop(), right, bottom);
            }
            return insets;
        });
        view.requestApplyInsets();
    }

    void applyBottomInsets(View view) {
        final int left = view.getPaddingLeft();
        final int top = view.getPaddingTop();
        final int right = view.getPaddingRight();
        final int bottom = view.getPaddingBottom();
        view.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 23) {
                v.setPadding(left, top, right, bottom + insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        view.requestApplyInsets();
    }

    void styleSeekBar(SeekBar s) { if (Build.VERSION.SDK_INT >= 21) { s.setProgressTintList(ColorStateList.valueOf(COLOR_PRIMARY)); s.setThumbTintList(ColorStateList.valueOf(COLOR_PRIMARY)); } }

    void styleSwitch(Switch s) { if (Build.VERSION.SDK_INT >= 21) { int[][] states = {new int[]{android.R.attr.state_checked}, new int[]{}}; int offThumb = nightMode ? 0xFF8A949A : Color.rgb(189,193,198); int offTrack = nightMode ? 0xFF3A4248 : Color.rgb(218,220,224); s.setThumbTintList(new ColorStateList(states, new int[]{Color.WHITE, offThumb})); s.setTrackTintList(new ColorStateList(states, new int[]{COLOR_PRIMARY, offTrack})); } }

    void openExternalLink(String url) { try { context.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (ActivityNotFoundException e) { showFeedback("设备没有可用的浏览器，无法打开链接"); } }

    void configureSystemBars(Window w) { w.setStatusBarColor(COLOR_BACKGROUND); w.setNavigationBarColor(COLOR_BACKGROUND); if (Build.VERSION.SDK_INT >= 23) { int f = 0; if (!nightMode) { f = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR; if (Build.VERSION.SDK_INT >= 26) f |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR; } w.getDecorView().setSystemUiVisibility(f); } }

    TextView text(String value, int size, int color) { TextView v = new TextView(context); v.setText(value); v.setTextSize(size); v.setTextColor(color); return v; }

    LinearLayout.LayoutParams matchWrap(int margin) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.bottomMargin = margin; return p; }

    int dp(int value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }
}
