/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package com.hyperos3.focusrestore;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.transition.ChangeBounds;
import android.transition.Transition;
import android.transition.TransitionListenerAdapter;
import android.transition.TransitionManager;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.AnimationUtils;
import android.view.animation.Interpolator;
import android.widget.AdapterView;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/** 设置页容器、分组和滚动状态，协调切页与搜索首帧定位。 */
final class SettingsNavigation {
    private static final String TAG = "HyperOS3FocusRestore";
    private final List<Runnable> pageListenerCleanup = new ArrayList<>();
    private final Activity activity;
    private final SettingsUi ui;
    private final BooleanSupplier destroyed;
    private final Runnable captureInputs;
    private final Runnable closePage;
    private final BiConsumer<Integer, LinearLayout> buildPage;
    private final Runnable endDrag;
    private final SettingsSearchUi search;

    SettingsNavigation(Activity activity, SettingsUi ui, BooleanSupplier destroyed, BooleanSupplier saveBlocked,
            Runnable captureInputs, Runnable closePage, BiConsumer<Integer, LinearLayout> buildPage, Runnable endDrag) {
        this.activity = activity;
        this.ui = ui;
        this.destroyed = destroyed;
        this.captureInputs = captureInputs;
        this.closePage = closePage;
        this.buildPage = buildPage;
        this.endDrag = endDrag;
        search = new SettingsSearchUi(activity, ui, destroyed, saveBlocked, () -> {
            captureInputs.run();
            endDrag.run();
        }, this::navigateToSetting);
    }

    int page() { return currentPage; }

    boolean isRebuilding() { return rebuildingPage; }

    void setEnabled(boolean enabled) {
        if (navButtons != null) for (ImageButton button : navButtons) button.setEnabled(enabled);
    }

    void finishTransitions() {
        if (sectionTransitionRoot != null) TransitionManager.endTransitions(sectionTransitionRoot);
        sectionAnimating = false;
    }

    void closeSearch() { search.close(); }

    void clearSearchHighlight() { search.clearSettingsSearchHighlight(); }

    void reopenSearch(Bundle state) { search.reopen(state); }

    void cancelPendingLayout() {
        if (pageFirstDraw != null) pageFirstDraw.close();
    }

    void clearNavigationTargets() {
        search.clearSettingsSearchHighlight();
        searchTargets.clear();
        // 切页、导入或销毁时释放尚未完成的分组过渡。
        finishTransitions();
        sectionTransitionRoot = null;
    }

    void detachPageListeners() {
        for (Runnable cleanup : pageListenerCleanup) cleanup.run();
        pageListenerCleanup.clear();
        if (pageContainer != null) detachPageListeners(pageContainer);
    }

    void onPageRelease(Runnable cleanup) { pageListenerCleanup.add(cleanup); }

    void save(Bundle outState) {
        rememberPageScroll();
        outState.putInt("m3.page", currentPage);
        outState.putIntArray("ui.scrollPositions", scrollPositions.clone());
        search.save(outState);
        outState.putStringArrayList("ui.expandedSections", new ArrayList<>(expandedSections));
    }

    void restore(Bundle state) {
        currentPage = Math.max(0, Math.min(2, state.getInt("m3.page", 0)));
        int[] positions = state.getIntArray("ui.scrollPositions");
        if (positions != null && positions.length == scrollPositions.length) {
            for (int i = 0; i < positions.length; i++) scrollPositions[i] = Math.max(0, positions[i]);
        }
        ArrayList<String> expanded = state.getStringArrayList("ui.expandedSections");
        if (expanded != null) expandedSections.addAll(expanded);
        // 仅迁移本次界面的展开状态，不触碰持久设置或配置备份。
        migrateExpandedSection("显示宽度与时长", "焦点显示");
        migrateExpandedSection("图标与分隔线", "焦点图标", "焦点分隔线", "设备通知图标");
        migrateExpandedSection("点击与手势", "点击行为");
        migrateExpandedSection("媒体焦点（实验性）", "媒体焦点显示");
        migrateExpandedSection("状态栏显示", "隐藏状态栏时间");
        migrateExpandedSection("滚动与兼容", "状态栏动画");
        migrateExpandedSection("内容解析与拼接", "内容连接符");
    }

    private static final long SECTION_ANIM_MS = 220L;
    private LinearLayout sectionTransitionRoot;
    private boolean sectionAnimating;
    private boolean rebuildingPage;
    private LinearLayout pageContainer;
    private LinearLayout bottomNav;
    private ImageButton[] navButtons;
    private int currentPage;
    private ScrollView pageScroll;
    private PageFirstDraw pageFirstDraw;
    private final int[] scrollPositions = new int[3];
    private final Set<String> expandedSections = new HashSet<>();
    private final Map<String, View> searchTargets = new java.util.HashMap<>();

    View createContent() {
        FrameLayout root = new FrameLayout(activity);
        root.setBackgroundColor(ui.COLOR_BACKGROUND);
        if (Build.VERSION.SDK_INT >= 29) root.setForceDarkAllowed(false);

        LinearLayout shell = new LinearLayout(activity);
        shell.setOrientation(LinearLayout.VERTICAL);
        root.addView(shell, new FrameLayout.LayoutParams(-1, -1));

        ui.applyTopInsets(shell);
        shell.addView(createTopBar(), new LinearLayout.LayoutParams(-1, -2));
        pageContainer = new LinearLayout(activity);
        pageContainer.setOrientation(LinearLayout.VERTICAL);
        shell.addView(pageContainer, new LinearLayout.LayoutParams(-1, 0, 1f));
        bottomNav = (LinearLayout) createBottomNavigation();
        ui.applyBottomInsets(bottomNav);
        shell.addView(bottomNav, new LinearLayout.LayoutParams(-1, -2));
        return root;
    }

    private View createTopBar() {
        LinearLayout bar = new LinearLayout(activity);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setMinimumHeight(ui.dp(64));
        bar.setPadding(ui.dp(16), ui.dp(8), ui.dp(12), ui.dp(8));
        bar.setBackgroundColor(ui.COLOR_SURFACE);
        if (Build.VERSION.SDK_INT >= 21) bar.setElevation(ui.dp(2));
        ImageView icon = new ImageView(activity);
        Drawable appIcon = activity.getApplicationInfo().loadIcon(activity.getPackageManager());
        icon.setImageDrawable(appIcon);
        icon.setElevation(0);
        bar.addView(icon, new LinearLayout.LayoutParams(ui.dp(30), ui.dp(30)));
        TextView brand = ui.text("FocusRestore", 19, ui.COLOR_TEXT_PRIMARY);
        brand.setTypeface(brand.getTypeface(), Typeface.BOLD);
        LinearLayout.LayoutParams brandParams = new LinearLayout.LayoutParams(0, -2, 1f);
        brandParams.leftMargin = ui.dp(10);
        bar.addView(brand, brandParams);
        ImageButton search = new ImageButton(activity);
        search.setImageDrawable(new SettingsSearchIconDrawable(ui.COLOR_TEXT_PRIMARY,
                activity.getResources().getDisplayMetrics().density));
        search.setScaleType(ImageView.ScaleType.CENTER);
        search.setPadding(0, 0, 0, 0);
        search.setContentDescription("搜索设置");
        search.setTooltipText("搜索设置");
        search.setBackground(new RippleDrawable(ColorStateList.valueOf(ui.COLOR_NAV_SELECTED),
                null, ui.roundedBg(Color.WHITE, 24)));
        search.setOnClickListener(view -> this.search.showSettingsSearch());
        bar.addView(search, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
        return bar;
    }

    private View createBottomNavigation() {
        LinearLayout nav = new LinearLayout(activity);
        nav.setMinimumHeight(ui.dp(72));
        nav.setGravity(Gravity.CENTER);
        nav.setBackgroundColor(ui.COLOR_BACKGROUND);
        nav.setPadding(0, ui.dp(8), 0, ui.dp(8));
        String[] names = {"主页", "高级", "关于"};
        navButtons = new ImageButton[names.length];
        for (int i = 0; i < names.length; i++) {
            final int page = i;
            FrameLayout segment = new FrameLayout(activity);
            ImageButton item = new ImageButton(activity);
            item.setContentDescription(names[i]);
            item.setMinimumHeight(ui.dp(48));
            item.setMinimumWidth(ui.dp(68));
            item.setPadding(0, 0, 0, 0);
            item.setScaleType(ImageView.ScaleType.CENTER);
            item.setBackground(ui.roundedBg(Color.TRANSPARENT, 22));
            item.setImageResource(navIcon(page, false));
            ui.flattenButton(item);
            item.setOnClickListener(v -> {
                if (page != currentPage) showPage(page);
            });
            navButtons[i] = item;
            segment.addView(item, new FrameLayout.LayoutParams(ui.dp(68), ui.dp(48), Gravity.CENTER));
            nav.addView(segment, new LinearLayout.LayoutParams(0, ui.dp(56), 1f));
        }
        return nav;
    }

    private void navigateToSetting(SettingsSearchIndex.Entry entry) {
        ScrollView scroll = pageScroll;
        View target = searchTargets.get(entry.id);
        if (entry.page == currentPage && pageFirstDraw == null && !sectionAnimating && scroll != null
                && !scroll.isLayoutRequested() && target != null && target.isLaidOut()
                && target.isShown() && target.isAttachedToWindow()) {
            // 已布局的目标直接定位，保留当前输入控件与焦点。
            View located = search.positionSearchTarget(scroll, target);
            scrollPositions[currentPage] = scroll.getScrollY();
            search.showSearchLocation(target, located);
            return;
        }
        // 目标需要展开或重建时，由首帧布局恢复定位。
        expandedSections.add(entry.section);
        showPage(entry.page, entry);
    }

    void searchTarget(String id, View target) {
        if (target != null) searchTargets.put(id, target);
    }

    void showPage(int page) {
        showPage(page, null);
    }

    void showPage(int page, SettingsSearchIndex.Entry destination) {
        captureInputs.run();
        rememberPageScroll();
        closePage.run();
        rebuildingPage = true;
        try {
            currentPage = page;
            pageContainer.removeAllViews();
            updateNavButtons(page);
            ScrollView scroll = new ScrollView(activity);
            pageScroll = scroll;
            scroll.setFillViewport(true);
            scroll.setVisibility(View.INVISIBLE);
            LinearLayout content = new LinearLayout(activity);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(24));
            buildPage.accept(page, content);
            scroll.addView(content);
            pageContainer.addView(scroll, new LinearLayout.LayoutParams(-1, -1));
            pageFirstDraw = new PageFirstDraw(scroll, page, destination);
            pageFirstDraw.start();
        } finally {
            rebuildingPage = false;
        }
    }

    void rememberPageScroll() {
        // 快速切页时，尚未首绘的新视图仍在初始位置，不能覆盖此前记录。
        if (pageScroll != null && pageFirstDraw == null && pageScroll.isLaidOut()
                && pageScroll.getVisibility() == View.VISIBLE) {
            scrollPositions[currentPage] = pageScroll.getScrollY();
        }
    }

    private final class PageFirstDraw implements ViewTreeObserver.OnGlobalLayoutListener,
            ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
        private static final int MAX_FRAMES = 3;
        final ScrollView scroll;
        final int page;
        final SettingsSearchIndex.Entry destination;
        private ViewTreeObserver observer;
        private int frames;

        PageFirstDraw(ScrollView scroll, int page, SettingsSearchIndex.Entry destination) {
            this.scroll = scroll;
            this.page = page;
            this.destination = destination;
        }

        void start() {
            scroll.addOnAttachStateChangeListener(this);
            if (scroll.isAttachedToWindow()) onViewAttachedToWindow(scroll);
        }

        @Override public void onGlobalLayout() {
            revealWhenReady(false);
        }

        @Override public boolean onPreDraw() {
            // 全局布局不保证再次回调。取消这帧绘制由 ViewRoot 调度下一帧，保留上一屏直到恢复结束。
            return revealWhenReady(++frames >= MAX_FRAMES);
        }

        private boolean revealWhenReady(boolean deadline) {
            boolean current = pageFirstDraw == this && pageScroll == scroll && currentPage == page;
            if (!current || destroyed.getAsBoolean() || !scroll.isAttachedToWindow()) {
                close();
                return true;
            }
            View target = destination == null ? null : searchTargets.get(destination.id);
            View child = scroll.getChildAt(0);
            if (!deadline && (child == null || !child.isLaidOut() || scroll.getHeight() <= 0)) return false;
            View located = null;
            if (target != null) {
                located = search.positionSearchTarget(scroll, target);
            } else {
                int viewport = scroll.getHeight() - scroll.getPaddingTop() - scroll.getPaddingBottom();
                // 与 ScrollView 的滚动边界一致，内容不足时给尚在变化的高度留出后续布局帧。
                int maxY = child == null ? 0 : Math.max(0, child.getHeight() - viewport);
                int savedY = scrollPositions[page];
                if (!deadline && maxY < savedY) return false;
                scroll.scrollTo(0, Math.min(savedY, maxY));
            }
            scroll.setVisibility(View.VISIBLE);
            scrollPositions[page] = scroll.getScrollY();
            close();
            if (located != null) {
                search.showSearchLocation(target, located);
            } else if (destination != null) {
                android.util.Log.w(TAG, "settings search target missing id=" + destination.id);
                ui.showFeedback("暂时无法定位这项设置，请在“" + destination.section + "”中查看。");
            }
            return true;
        }

        @Override public void onViewAttachedToWindow(View view) {
            observer = scroll.getViewTreeObserver();
            observer.addOnGlobalLayoutListener(this);
            observer.addOnPreDrawListener(this);
        }

        @Override public void onViewDetachedFromWindow(View view) { close(); }

        void close() {
            if (observer != null && observer.isAlive()) {
                observer.removeOnGlobalLayoutListener(this);
                observer.removeOnPreDrawListener(this);
            }
            observer = null;
            scroll.removeOnAttachStateChangeListener(this);
            if (pageFirstDraw == this) pageFirstDraw = null;
        }
    }

    private void detachPageListeners(View view) {
        // AdapterView 禁止普通点击监听，即使传 null 也会抛异常。
        if (view instanceof AdapterView) {
            AdapterView<?> adapter = (AdapterView<?>) view;
            adapter.setOnItemSelectedListener(null);
        } else {
            view.setOnClickListener(null);
        }
        view.setOnFocusChangeListener(null);
        if (view instanceof Switch) ((Switch) view).setOnCheckedChangeListener(null);
        if (view instanceof SeekBar) ((SeekBar) view).setOnSeekBarChangeListener(null);
        if (view instanceof SettingsUi.ChoiceButton) ((SettingsUi.ChoiceButton) view).clearOptionListener();
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) detachPageListeners(group.getChildAt(index));
        }
    }

    // Android framework（AOSP，Apache-2.0）公共接口，独立组合调用，未复制实现：
    // https://developer.android.com/reference/android/transition/TransitionManager
    // beginDelayedTransition/ChangeBounds 为 API 19，endTransitions 为 API 23；本项目最低 API 27。
    void addCollapsibleSection(LinearLayout root, String title, LinearLayout content) {
        LinearLayout card = ui.panel();
        card.setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(4));
        LinearLayout header = new LinearLayout(activity);
        header.setMinimumHeight(ui.dp(48));
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(ui.text(title, 15, ui.COLOR_TEXT_PRIMARY),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ImageView arrow = new ImageView(activity);
        arrow.setScaleType(ImageView.ScaleType.CENTER);
        arrow.setImageResource(R.drawable.ic_section_chevron);
        arrow.setImageTintList(ColorStateList.valueOf(ui.COLOR_TEXT_PRIMARY));
        header.addView(arrow, new LinearLayout.LayoutParams(ui.dp(32), ui.dp(40)));
        content.setBackground(null);
        content.setPadding(0, ui.dp(8), 0, ui.dp(12));
        // API 27 下限可直接使用 framework transition；初次构建仍直接同步状态。
        card.setClipChildren(true);
        Runnable refresh = () -> {
            boolean expanded = expandedSections.contains(title);
            content.setVisibility(expanded ? View.VISIBLE : View.GONE);
            arrow.setRotation(expanded ? 180f : 0f);
            header.setContentDescription(title + (expanded ? "，已展开，点击收起" : "，已收起，点击展开"));
        };
        header.setOnClickListener(view -> {
            if (sectionAnimating) return;
            endDrag.run();
            boolean expanded = !expandedSections.remove(title);
            if (expanded) expandedSections.add(title);
            arrow.animate().cancel();
            if (!root.isLaidOut() || !root.isAttachedToWindow() || !ValueAnimator.areAnimatorsEnabled()) {
                refresh.run();
                return;
            }
            Interpolator interpolator = AnimationUtils.loadInterpolator(activity,
                    android.R.interpolator.fast_out_slow_in);
            ChangeBounds bounds = new ChangeBounds();
            bounds.setDuration(SECTION_ANIM_MS);
            bounds.setInterpolator(interpolator);
            // 同级卡片一起移动；只捕获页面直接子项，避免扫描选择器等内部控件。
            for (int index = 0; index < root.getChildCount(); index++) {
                bounds.addTarget(root.getChildAt(index));
            }
            bounds.addListener(new TransitionListenerAdapter() {
                @Override
                public void onTransitionEnd(Transition transition) {
                    sectionAnimating = false;
                    transition.removeListener(this);
                }

                @Override
                public void onTransitionCancel(Transition transition) {
                    sectionAnimating = false;
                }
            });
            sectionTransitionRoot = root;
            // 下一帧捕获结束布局前也拦截连点，避免多个区块争用同一布局过渡。
            sectionAnimating = true;
            TransitionManager.beginDelayedTransition(root, bounds);
            content.setVisibility(expanded ? View.VISIBLE : View.GONE);
            arrow.animate().rotation(expanded ? 180f : 0f).setDuration(SECTION_ANIM_MS)
                    .setInterpolator(interpolator).start();
            header.setContentDescription(title + (expanded ? "，已展开，点击收起" : "，已收起，点击展开"));
        });
        pageListenerCleanup.add(() -> {
            arrow.animate().cancel();
            refresh.run();
        });
        card.addView(header, ui.matchWrap(0));
        card.addView(content, ui.matchWrap(0));
        refresh.run();
        root.addView(card, ui.matchWrap(ui.dp(8)));
    }

    private void migrateExpandedSection(String title, String... oldTitles) {
        for (String oldTitle : oldTitles) {
            if (expandedSections.remove(oldTitle)) expandedSections.add(title);
        }
    }

    /** Icon for a navigation page; the mapping lives in one place now that there are three pages. */
    private static int navIcon(int page, boolean active) {
        if (page == 0) return active ? R.drawable.nav_home_on : R.drawable.nav_home_off;
        if (page == 1) return active ? R.drawable.nav_advanced_on : R.drawable.nav_advanced_off;
        return active ? R.drawable.nav_about_on : R.drawable.nav_about_off;
    }

    private static String navName(int page) {
        return page == 0 ? "主页" : page == 1 ? "高级" : "关于";
    }

    private void updateNavButtons(int selected) {
        if (navButtons == null) return;
        for (int i = 0; i < navButtons.length; i++) {
            ImageButton button = navButtons[i];
            boolean active = i == selected;
            button.setSelected(active);
            button.setBackground(ui.roundedBg(active ? ui.COLOR_NAV_SELECTED : Color.TRANSPARENT, 22));
            button.setImageResource(navIcon(i, active));
            button.setImageTintList(ColorStateList.valueOf(
                    active ? ui.COLOR_TEXT_PRIMARY : ui.COLOR_TEXT_SECONDARY));
            button.setContentDescription(navName(i) + (active ? "，已选择" : "，未选择"));
            ui.flattenButton(button);
        }
    }
}
