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
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListPopupWindow;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** 应用名单弹窗及其筛选、排序、选中项和本机缓存。 */
final class SettingsPackagePicker {
    private final Activity activity;
    private final SettingsUi ui;
    private final SettingsModal modal;

    SettingsPackagePicker(Activity activity, SettingsUi ui, SettingsModal modal) {
        this.activity = activity;
        this.ui = ui;
        this.modal = modal;
    }

    private List<ApplicationInfo> dialogAllApps = new ArrayList<>();
    private List<ApplicationInfo> dialogVisibleApps = new ArrayList<>();
    private Set<String> dialogSelectedPackages;
    private ListView dialogListView;
    private ForcePackageAdapter dialogAdapter;
    private EditText dialogSearchInput;
    private Button dialogFilterButton;
    private Button dialogSortButton;
    private int dialogAppFilter;
    private Button dialogSelectAllButton;
    private Button dialogInvertButton;
    private Button dialogSortDirectionButton;
    private ListPopupWindow dialogChoicePopup;
    private TextView dialogEmptyView;
    private boolean dialogAppsLoaded;
    private boolean dialogDirectionDescending = true;
    private int dialogAppSort;
    private long dialogListRefreshGeneration;
    private java.util.Map<String, Integer> dialogVisibleOrderSnapshot;
    private static final String APP_CACHE_SEPARATOR = "\u001e";
    private final Map<String, String> appLabels = new java.util.HashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private Button refreshButton;
    private Thread refreshWorker;
    private final Runnable timeout = () -> finishRefresh(null, "获取应用列表超时，请重试");

    Dialog showPackagePicker(String title, Set<String> selected,
                                     Consumer<Set<String>> onDone) {
        if (modal.isShowing()) return null;
        dialogAllApps = AppListPermission.missing(activity) ? new ArrayList<>() : readCachedApps();
        dialogSelectedPackages = new HashSet<>(selected);
        dialogAppsLoaded = !dialogAllApps.isEmpty();

        final Dialog dialog = new Dialog(activity);
        modal.showing(dialog, this::clearDialogState);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(createPackagePickerView(dialog, title, onDone));
        Window window = dialog.getWindow();
        if (window != null) window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dialog.show();
        filterDialogApps();
        window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            int width = (int) (activity.getResources().getDisplayMetrics().widthPixels * 0.92f);
            int height = (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.82f);
            window.setLayout(width, height);
        }
        return dialog;
    }

    private View createPackagePickerView(Dialog dialog, String caption,
                                         Consumer<Set<String>> onDone) {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(ui.roundedBg(ui.COLOR_SURFACE_HIGH, 12));
        if (Build.VERSION.SDK_INT >= 29) root.setForceDarkAllowed(false);
        root.setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16));
        TextView title = ui.text(caption, 18, ui.COLOR_TEXT_PRIMARY);
        title.setTypeface(title.getTypeface(), Typeface.BOLD);
        root.addView(title, ui.matchWrap(ui.dp(8)));

        FrameLayout searchBox = new FrameLayout(activity);
        dialogSearchInput = ui.input("搜索应用名称或包名");
        // 弹窗底色是 COLOR_SURFACE_HIGH，列表行是 COLOR_SURFACE，搜索框跟列表行取同一色才不会糊在一起。
        dialogSearchInput.setBackground(ui.roundedBg(ui.COLOR_SURFACE, 12));
        dialogSearchInput.setTextSize(16);
        dialogSearchInput.setContentDescription("搜索应用名称或包名");
        searchBox.addView(dialogSearchInput, new FrameLayout.LayoutParams(-1, ui.dp(48)));
        Button clearSearch = new Button(activity);
        clearSearch.setText("×");
        clearSearch.setTextSize(20);
        clearSearch.setAllCaps(false);
        clearSearch.setTextColor(ui.COLOR_TEXT_SECONDARY);
        clearSearch.setBackgroundColor(Color.TRANSPARENT);
        ui.flattenButton(clearSearch);
        clearSearch.setContentDescription("清除搜索内容");
        clearSearch.setVisibility(View.GONE);
        FrameLayout.LayoutParams clearParams = new FrameLayout.LayoutParams(ui.dp(48), ui.dp(48), Gravity.END | Gravity.CENTER_VERTICAL);
        searchBox.addView(clearSearch, clearParams);
        dialogSearchInput.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                clearSearch.setVisibility(s.length() == 0 ? View.GONE : View.VISIBLE);
                filterDialogApps();
            }
            public void afterTextChanged(Editable s) { }
        });
        clearSearch.setOnClickListener(v -> { dialogSearchInput.setText(""); dialogSearchInput.requestFocus(); });
        root.addView(searchBox, ui.matchWrap(ui.dp(6)));

        LinearLayout options = new LinearLayout(activity);
        options.setOrientation(LinearLayout.VERTICAL);
        dialogDirectionDescending = false;
        dialogAppSort = 0;
        dialogAppFilter = 0;
        dialogVisibleOrderSnapshot = null;
        LinearLayout filterControl = new LinearLayout(activity);
        filterControl.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout filterIconBox = new FrameLayout(activity);
        ImageView filterIcon = new ImageView(activity);
        filterIcon.setImageResource(R.drawable.ic_rule_filter);
        filterIcon.setImageTintList(ColorStateList.valueOf(ui.COLOR_TEXT_SECONDARY));
        filterIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        filterIconBox.addView(filterIcon,
                new FrameLayout.LayoutParams(ui.dp(16), ui.dp(16), Gravity.CENTER));
        filterControl.addView(filterIconBox, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(40)));
        filterControl.setBackground(ui.roundedBg(ui.COLOR_SURFACE_HIGH, 10));
        dialogFilterButton = new Button(activity);
        dialogFilterButton.setText("用户应用+已启用");
        dialogFilterButton.setAllCaps(false);
        dialogFilterButton.setTextSize(14);
        dialogFilterButton.setTextColor(ui.COLOR_TEXT_PRIMARY);
        dialogFilterButton.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        dialogFilterButton.setBackgroundColor(Color.TRANSPARENT);
        dialogFilterButton.setPadding(ui.dp(6), 0, ui.dp(8), 0);
        dialogFilterButton.setOnClickListener(view -> showPackagePickerChoices(dialogFilterButton,
                new String[] {"用户应用+已启用", "用户应用", "系统应用", "全部应用"}, dialogAppFilter, position -> {
                    dialogAppFilter = position;
                    dialogFilterButton.setText(new String[] {"用户应用+已启用", "用户应用", "系统应用", "全部应用"}[position]);
                    filterDialogApps();
                }));
        filterControl.addView(dialogFilterButton,
                new LinearLayout.LayoutParams(0, ui.dp(44), 1f));
        LinearLayout criteria = new LinearLayout(activity);
        criteria.setGravity(Gravity.CENTER_VERTICAL);
        criteria.addView(filterControl, new LinearLayout.LayoutParams(0, ui.dp(44), 1f));
        LinearLayout sortControl = new LinearLayout(activity);
        sortControl.setGravity(Gravity.CENTER_VERTICAL);
        sortControl.setBackground(ui.roundedBg(ui.COLOR_SURFACE_HIGH, 10));
        Button direction = iconOnlyButton(R.drawable.ic_rule_sort, "切换排序方向", () -> {
            dialogDirectionDescending = !dialogDirectionDescending;
            directionLabelUpdate();
            filterDialogApps();
        });
        dialogSortDirectionButton = direction;
        directionLabelUpdate();
        direction.setBackground(ui.roundedBg(ui.nightMode ? 0xFF20272C : 0xFFF7FAFC, 10));
        dialogSortButton = new Button(activity);
        dialogSortButton.setText("应用名");
        dialogSortButton.setAllCaps(false);
        dialogSortButton.setTextSize(14);
        dialogSortButton.setTextColor(ui.COLOR_TEXT_PRIMARY);
        dialogSortButton.setBackgroundColor(Color.TRANSPARENT);
        dialogSortButton.setPadding(ui.dp(6), 0, ui.dp(2), 0);
        dialogSortButton.setOnClickListener(view -> showPackagePickerChoices(dialogSortButton,
                new String[] {"应用名", "包名"}, dialogAppSort, position -> {
                    dialogAppSort = position;
                    dialogSortButton.setText(position == 0 ? "应用名" : "包名");
                    filterDialogApps();
                }));
        LinearLayout.LayoutParams sortLabelParams = new LinearLayout.LayoutParams(0, ui.dp(44), 1f);
        sortControl.addView(dialogSortButton, sortLabelParams);
        sortControl.addView(direction, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(44)));
        LinearLayout.LayoutParams sortControlParams = new LinearLayout.LayoutParams(0, ui.dp(44), 1f);
        sortControlParams.leftMargin = ui.dp(12);
        criteria.addView(sortControl, sortControlParams);
        options.addView(criteria, ui.matchWrap(ui.dp(4)));
        Button refresh = textIconButton(R.drawable.ic_rule_refresh, "刷新", this::loadDialogApps);
        refreshButton = refresh;
        dialogSelectAllButton = textIconButton(R.drawable.ic_rule_select_all, "全选", this::toggleVisibleDialogSelection);
        dialogInvertButton = textIconButton(R.drawable.ic_rule_invert, "反选", this::invertVisibleDialogApps);
        LinearLayout actions = new LinearLayout(activity);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.addView(dialogInvertButton, new LinearLayout.LayoutParams(0, ui.dp(40), 1f));
        actions.addView(dialogSelectAllButton, new LinearLayout.LayoutParams(0, ui.dp(40), 1f));
        actions.addView(refresh, new LinearLayout.LayoutParams(0, ui.dp(40), 1f));
        options.addView(actions, ui.matchWrap(ui.dp(4)));
        root.addView(options, ui.matchWrap(ui.dp(4)));

        dialogListView = new ListView(activity);
        dialogListView.setDivider(new ColorDrawable(ui.COLOR_SURFACE_HIGH));
        dialogListView.setDividerHeight(ui.dp(6));
        dialogAdapter = new ForcePackageAdapter();
        dialogListView.setAdapter(dialogAdapter);
        dialogListView.setVisibility(View.GONE);
        dialogListView.setOnItemClickListener((parent, view, position, id) -> {
            ApplicationInfo app = dialogVisibleApps.get(position);
            preserveDialogVisibleOrder();
            if (dialogSelectedPackages.contains(app.packageName)) {
                dialogSelectedPackages.remove(app.packageName);
            } else if (dialogSelectedPackages.size() >= InputLimits.MAX_FORCE_PACKAGES) {
                ui.showFeedback("最多选择 " + InputLimits.MAX_FORCE_PACKAGES + " 个应用");
            } else {
                dialogSelectedPackages.add(app.packageName);
            }
            filterDialogApps();
        });
        root.addView(dialogListView, new LinearLayout.LayoutParams(-1, 0, 1f));

        dialogEmptyView = ui.text(AppListPermission.missing(activity)
                ? "未开启应用列表权限。点“刷新”前往应用信息，授权后再刷新。"
                : "尚未加载应用，请点击“刷新”", 14, ui.COLOR_TEXT_SECONDARY);
        dialogEmptyView.setGravity(Gravity.CENTER);
        root.addView(dialogEmptyView, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout buttons = new LinearLayout(activity);
        buttons.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Button cancel = new Button(activity);
        cancel.setText("取消"); cancel.setAllCaps(false); cancel.setTextColor(ui.COLOR_TEXT_SECONDARY);
        cancel.setBackgroundColor(Color.TRANSPARENT); ui.flattenButton(cancel); cancel.setOnClickListener(v -> dialog.dismiss());
        cancel.setMinHeight(ui.dp(40));
        cancel.setPadding(ui.dp(16), 0, ui.dp(16), 0);
        buttons.addView(cancel, new LinearLayout.LayoutParams(-2, ui.dp(40)));
        Button done = ui.actionButton("完成", ui.COLOR_PRIMARY, Color.WHITE);
        done.setOnClickListener(v -> {
            onDone.accept(new HashSet<>(dialogSelectedPackages));
            dialog.dismiss();
        });
        LinearLayout.LayoutParams doneParams = new LinearLayout.LayoutParams(-2, ui.dp(40));
        doneParams.leftMargin = ui.dp(8);
        buttons.addView(done, doneParams);
        root.addView(buttons, ui.matchWrap(0));
        return root;
    }

    private void clearDialogState() {
        cancelRefresh();
        refreshButton = null;
        appLabels.clear();
        dialogAllApps = new ArrayList<>();
        dialogVisibleApps = new ArrayList<>();
        dialogSelectedPackages = null;
        dialogListView = null;
        dialogAdapter = null;
        dialogSearchInput = null;
        dialogFilterButton = null;
        dialogSortButton = null;
        dialogSelectAllButton = null;
        dialogInvertButton = null;
        dialogSortDirectionButton = null;
        if (dialogChoicePopup != null) dialogChoicePopup.dismiss();
        dialogChoicePopup = null;
        dialogEmptyView = null;
        dialogAppsLoaded = false;
        dialogListRefreshGeneration++;
        dialogVisibleOrderSnapshot = null;
    }

    private void loadDialogApps() {
        if (refreshWorker != null || refreshButton == null) return;
        if (AppListPermission.missing(activity)) {
            AppListPermission.openSettings(activity, ui);
            return;
        }
        refreshButton.setEnabled(false);
        if (dialogVisibleApps.isEmpty()) dialogEmptyView.setText("正在加载应用…");
        PackageManager manager = activity.getApplicationContext().getPackageManager();
        refreshWorker = new Thread(() -> {
            Thread owner = Thread.currentThread();
            try {
                AppList result = new AppList(manager);
                if (!owner.isInterrupted()) main.post(() -> {
                    if (owner == refreshWorker) finishRefresh(result, null);
                });
            } catch (RuntimeException failure) {
                android.util.Log.w(FocusHookDiagnostics.TAG, "application list refresh failed", failure);
                main.post(() -> {
                    if (owner == refreshWorker) finishRefresh(null, "应用列表读取失败，请检查权限后重试");
                });
            }
        }, "FocusRestore-app-list");
        main.postDelayed(timeout, 15000L);
        refreshWorker.start();
    }

    private void cancelRefresh() {
        main.removeCallbacks(timeout);
        if (refreshWorker != null) refreshWorker.interrupt();
        refreshWorker = null;
    }

    private void finishRefresh(AppList result, String failure) {
        cancelRefresh();
        if (refreshButton == null || activity.isDestroyed() || activity.isFinishing()) return;
        refreshButton.setEnabled(true);
        // 弹窗关闭、超时、权限被收回时，都不允许旧任务覆盖现有名单或本机缓存。
        if (result == null || AppListPermission.missing(activity)) {
            String message = failure != null ? failure : "请开启应用列表权限后刷新";
            if (dialogVisibleApps.isEmpty()) dialogEmptyView.setText(message);
            ui.showFeedback(message);
            return;
        }
        activity.getSharedPreferences(FocusRestoreSettings.PREFS_NAME, Context.MODE_PRIVATE).edit()
                .putString(FocusRestoreSettings.KEY_ISLAND_APP_CACHE, result.encoded).apply();
        dialogVisibleOrderSnapshot = null;
        dialogAllApps = result.apps;
        appLabels.clear();
        appLabels.putAll(result.labels);
        dialogAppsLoaded = true;
        filterDialogApps(false);
    }

    private List<ApplicationInfo> readCachedApps() {
        appLabels.clear();
        String encoded = activity.getSharedPreferences(FocusRestoreSettings.PREFS_NAME, Context.MODE_PRIVATE)
                .getString(FocusRestoreSettings.KEY_ISLAND_APP_CACHE, "");
        List<ApplicationInfo> result = new ArrayList<>();
        if (encoded.length() == 0) return result;
        for (String record : encoded.split("\\n")) {
            String[] fields = record.split(java.util.regex.Pattern.quote(APP_CACHE_SEPARATOR), -1);
            if (fields.length < 3) continue;
            try {
                ApplicationInfo app = new ApplicationInfo();
                app.packageName = fields[0];
                app.name = fields[1];
                app.flags = Integer.parseInt(fields[2]);
                app.enabled = fields.length < 4 || Boolean.parseBoolean(fields[3]);
                appLabels.put(app.packageName, fields[1]);
                result.add(app);
            } catch (Throwable ignored) {
            }
        }
        return result;
    }

    private static final class AppList {
        final List<ApplicationInfo> apps = new ArrayList<>();
        final Map<String, String> labels = new java.util.HashMap<>();
        final String encoded;

        AppList(PackageManager manager) {
            StringBuilder result = new StringBuilder();
            for (ApplicationInfo app : manager.getInstalledApplications(0)) {
                if (Thread.currentThread().isInterrupted()) break;
                if (app == null || app.packageName == null) continue;
                String label = String.valueOf(app.loadLabel(manager));
                apps.add(app);
                labels.put(app.packageName, label);
                if (result.length() > 0) result.append('\n');
                result.append(app.packageName).append(APP_CACHE_SEPARATOR)
                        .append(label.replace(APP_CACHE_SEPARATOR, " ").replace('\n', ' ').replace('\r', ' '))
                        .append(APP_CACHE_SEPARATOR).append(app.flags)
                        .append(APP_CACHE_SEPARATOR).append(app.enabled);
            }
            encoded = result.toString();
        }
    }

    private void filterDialogApps() {
        filterDialogApps(true);
    }

    private void filterDialogApps(boolean preserveScroll) {
        if (!dialogAppsLoaded || dialogAdapter == null) return;
        final ListView list = dialogListView;
        final long refreshGeneration = ++dialogListRefreshGeneration;
        final int firstVisible = preserveScroll && list != null ? list.getFirstVisiblePosition() : 0;
        View firstChild = preserveScroll && list != null ? list.getChildAt(0) : null;
        final int firstChildTop = firstChild == null ? 0 : firstChild.getTop();
        String query = dialogSearchInput == null ? "" : dialogSearchInput.getText().toString().toLowerCase(Locale.ROOT).trim();
        dialogVisibleApps = new ArrayList<>();
        for (ApplicationInfo app : dialogAllApps) {
            boolean system = (app.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
            boolean allowedByType = dialogAppFilter == 0 ? (!system || dialogSelectedPackages.contains(app.packageName))
                    : dialogAppFilter == 1 ? !system
                    : dialogAppFilter == 2 ? system : true;
            if (!allowedByType) continue;
            String label = appLabels.get(app.packageName);
            if (label == null) {
                label = String.valueOf(app.loadLabel(activity.getPackageManager()));
                appLabels.put(app.packageName, label);
            }
            if (query.length() > 0 && !label.toLowerCase(Locale.ROOT).contains(query)
                    && !app.packageName.toLowerCase(Locale.ROOT).contains(query)) continue;
            dialogVisibleApps.add(app);
        }
        Collections.sort(dialogVisibleApps, (a, b) -> {
            if (dialogVisibleOrderSnapshot != null) {
                Integer aPosition = dialogVisibleOrderSnapshot.get(a.packageName);
                Integer bPosition = dialogVisibleOrderSnapshot.get(b.packageName);
                if (aPosition != null && bPosition != null && !aPosition.equals(bPosition)) {
                    return aPosition.compareTo(bPosition);
                }
            } else {
                boolean aSelected = dialogSelectedPackages.contains(a.packageName);
                boolean bSelected = dialogSelectedPackages.contains(b.packageName);
                if (aSelected != bSelected) return aSelected ? -1 : 1;
            }
            String aLabel = appLabels.get(a.packageName);
            String bLabel = appLabels.get(b.packageName);
            if (aLabel == null) aLabel = String.valueOf(a.loadLabel(activity.getPackageManager()));
            if (bLabel == null) bLabel = String.valueOf(b.loadLabel(activity.getPackageManager()));
            String aSort = dialogAppSort == 0 ? aLabel : a.packageName;
            String bSort = dialogAppSort == 0 ? bLabel : b.packageName;
            int compared = aSort.compareToIgnoreCase(bSort);
            if (compared == 0) compared = a.packageName.compareToIgnoreCase(b.packageName);
            return dialogDirectionDescending ? -compared : compared;
        });
        dialogAdapter.notifyDataSetChanged();
        boolean empty = dialogVisibleApps.isEmpty();
        dialogListView.setVisibility(empty ? View.GONE : View.VISIBLE);
        if (preserveScroll && !empty && list != null) {
            list.post(() -> {
                if (dialogListView == list && dialogListRefreshGeneration == refreshGeneration
                        && dialogAppsLoaded && !dialogVisibleApps.isEmpty()) {
                    list.setSelectionFromTop(Math.min(firstVisible, dialogVisibleApps.size() - 1), firstChildTop);
                }
            });
        }
        dialogEmptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (empty) dialogEmptyView.setText(dialogAppsLoaded ? "没有找到匹配的应用" : "尚未加载应用，请点击“刷新”");
        if (dialogSelectAllButton != null) dialogSelectAllButton.setEnabled(!empty);
        if (dialogInvertButton != null) dialogInvertButton.setEnabled(!empty);
        if (dialogSelectAllButton != null) {
            boolean allVisibleSelected = !empty;
            for (ApplicationInfo app : dialogVisibleApps) {
                if (!dialogSelectedPackages.contains(app.packageName)) {
                    allVisibleSelected = false;
                    break;
                }
            }
            dialogSelectAllButton.setText(allVisibleSelected ? "清除" : "全选");
            setButtonIcon(dialogSelectAllButton, allVisibleSelected
                    ? R.drawable.ic_rule_clear_box : R.drawable.ic_rule_select_all);
            dialogSelectAllButton.setContentDescription(allVisibleSelected ? "清除当前结果选择" : "全选当前结果");
        }
    }

    private void directionLabelUpdate() {
        if (dialogSortDirectionButton == null) return;
        setButtonIcon(dialogSortDirectionButton, dialogDirectionDescending
                ? R.drawable.ic_rule_sort_reverse : R.drawable.ic_rule_sort);
        dialogSortDirectionButton.setContentDescription("切换" + (dialogAppSort == 0 ? "应用名" : "包名") + "排序方向 · "
                + (dialogDirectionDescending ? "倒序" : "顺序"));
    }

    private void showPackagePickerChoices(View anchor, String[] options, int selected, IntConsumer onSelected) {
        if (!modal.hasWindow() || !anchor.isAttachedToWindow()) return;
        if (dialogChoicePopup != null) dialogChoicePopup.dismiss();
        ListPopupWindow popup = ui.createChoicePopup(anchor, options, selected, onSelected);
        dialogChoicePopup = popup;
        popup.setOnDismissListener(() -> { if (dialogChoicePopup == popup) dialogChoicePopup = null; });
        try {
            popup.show();
            ui.afterShowChoicePopup(popup);
        } catch (RuntimeException unavailable) {
            dialogChoicePopup = null;
            popup.dismiss();
        }
    }

    private void selectVisibleDialogApps() {
        if (dialogSelectedPackages == null) return;
        preserveDialogVisibleOrder();
        int added = 0;
        for (ApplicationInfo app : dialogVisibleApps) {
            if (dialogSelectedPackages.contains(app.packageName)) continue;
            if (dialogSelectedPackages.size() >= InputLimits.MAX_FORCE_PACKAGES) break;
            dialogSelectedPackages.add(app.packageName);
            added++;
        }
        if (added == 0 && !dialogVisibleApps.isEmpty()
                && dialogSelectedPackages.size() >= InputLimits.MAX_FORCE_PACKAGES) {
            ui.showFeedback("最多选择 " + InputLimits.MAX_FORCE_PACKAGES + " 个应用");
        }
        filterDialogApps();
    }

    private void toggleVisibleDialogSelection() {
        if (dialogSelectedPackages == null || dialogVisibleApps.isEmpty()) return;
        boolean allVisibleSelected = true;
        for (ApplicationInfo app : dialogVisibleApps) {
            if (!dialogSelectedPackages.contains(app.packageName)) {
                allVisibleSelected = false;
                break;
            }
        }
        if (allVisibleSelected) clearVisibleDialogApps();
        else selectVisibleDialogApps();
    }

    private void preserveDialogVisibleOrder() {
        if (dialogVisibleOrderSnapshot != null) return;
        dialogVisibleOrderSnapshot = new java.util.HashMap<>();
        for (int index = 0; index < dialogVisibleApps.size(); index++) {
            dialogVisibleOrderSnapshot.put(dialogVisibleApps.get(index).packageName, index);
        }
    }

    private void invertVisibleDialogApps() {
        if (dialogSelectedPackages == null) return;
        preserveDialogVisibleOrder();
        boolean limitReached = false;
        for (ApplicationInfo app : dialogVisibleApps) {
            if (dialogSelectedPackages.contains(app.packageName)) dialogSelectedPackages.remove(app.packageName);
            else if (dialogSelectedPackages.size() < InputLimits.MAX_FORCE_PACKAGES) {
                dialogSelectedPackages.add(app.packageName);
            } else limitReached = true;
        }
        filterDialogApps();
        if (limitReached) {
            ui.showFeedback("最多选择 " + InputLimits.MAX_FORCE_PACKAGES + " 个应用");
        }
    }

    private void clearVisibleDialogApps() {
        if (dialogSelectedPackages == null) return;
        preserveDialogVisibleOrder();
        for (ApplicationInfo app : dialogVisibleApps) dialogSelectedPackages.remove(app.packageName);
        filterDialogApps();
    }

    private Button iconOnlyButton(int icon, String label, Runnable action) {
        Button button = new Button(activity);
        ui.flattenButton(button);
        button.setBackgroundColor(Color.TRANSPARENT);
        setButtonIcon(button, icon);
        button.setOnClickListener(view -> action.run());
        button.setContentDescription(label);
        return button;
    }

    private Button textIconButton(int icon, String label, Runnable action) {
        Button button = iconOnlyButton(icon, label, action);
        button.setText(label);
        button.setTextSize(13);
        button.setAllCaps(false);
        button.setTextColor(ui.COLOR_TEXT_PRIMARY);
        button.setCompoundDrawablePadding(ui.dp(3));
        button.setPadding(ui.dp(6), 0, ui.dp(8), 0);
        button.setBackground(ui.roundedBg(ui.COLOR_SURFACE_HIGH, 10));
        button.setMinHeight(ui.dp(IslandRuleEditorUi.ACTION_HEIGHT));
        button.setPadding(ui.dp(12), 0, ui.dp(12), 0);
        return button;
    }

    private void setButtonIcon(Button button, int resource) {
        android.graphics.drawable.Drawable icon = activity.getDrawable(resource);
        if (icon == null) return;
        icon = icon.mutate();
        int size = ui.dp(16);
        icon.setBounds(0, 0, size, size);
        icon.setTint(ui.COLOR_TEXT_SECONDARY);
        button.setCompoundDrawables(icon, null, null, null);
        button.setCompoundDrawablePadding(0);
    }

    private final class ForcePackageAdapter extends BaseAdapter {
        public int getCount() { return dialogVisibleApps.size(); }
        public ApplicationInfo getItem(int position) { return dialogVisibleApps.get(position); }
        public long getItemId(int position) { return position; }
        public View getView(int position, View convertView, android.view.ViewGroup parent) {
            LinearLayout row;
            CheckBox choice;
            TextView name;
            TextView packageName;
            if (convertView instanceof LinearLayout && ((LinearLayout) convertView).getChildCount() == 2
                    && ((LinearLayout) convertView).getChildAt(0) instanceof CheckBox) {
                row = (LinearLayout) convertView;
                choice = (CheckBox) row.getChildAt(0);
                LinearLayout textBox = (LinearLayout) row.getChildAt(1);
                name = (TextView) textBox.getChildAt(0);
                packageName = (TextView) textBox.getChildAt(1);
            } else {
                row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPaddingRelative(ui.dp(4), 0, ui.dp(4), 0);
                choice = new CheckBox(activity);
                choice.setClickable(false);
                choice.setFocusable(false);
                choice.setGravity(Gravity.CENTER);
                choice.setPadding(0, 0, 0, 0);
                choice.setButtonTintList(new ColorStateList(new int[][] {
                        new int[] {android.R.attr.state_checked}, new int[0]},
                        new int[] {ui.COLOR_PRIMARY, ui.COLOR_TEXT_SECONDARY}));
                row.addView(choice, new LinearLayout.LayoutParams(ui.dp(40), ui.dp(48)));
                LinearLayout textBox = new LinearLayout(activity);
                textBox.setOrientation(LinearLayout.VERTICAL);
                textBox.setPadding(ui.dp(4), ui.dp(8), ui.dp(12), ui.dp(8));
                name = ui.text("", 15, ui.COLOR_TEXT_PRIMARY);
                name.setTypeface(name.getTypeface(), Typeface.BOLD);
                packageName = ui.text("", 12, ui.COLOR_TEXT_SECONDARY);
                textBox.addView(name, ui.matchWrap(1));
                textBox.addView(packageName, ui.matchWrap(0));
                row.addView(textBox, new LinearLayout.LayoutParams(0, -2, 1f));
            }
            ApplicationInfo app = getItem(position);
            String label = appLabels.get(app.packageName);
            if (label == null) {
                label = String.valueOf(app.loadLabel(activity.getPackageManager()));
                appLabels.put(app.packageName, label);
            }
            name.setText(label);
            packageName.setText(app.packageName);
            boolean selected = dialogSelectedPackages.contains(app.packageName);
            choice.setChecked(selected);
            row.setBackground(ui.roundedBg(selected ? ui.COLOR_PRIMARY_LIGHT : ui.COLOR_SURFACE, 12));
            row.setElevation(0);
            row.setContentDescription((selected ? "已选 " : "未选 ") + label + " · " + app.packageName);
            android.view.ViewGroup.LayoutParams params = row.getLayoutParams();
            if (params instanceof LinearLayout.LayoutParams) {
                ((LinearLayout.LayoutParams) params).setMargins(0, ui.dp(3), 0, ui.dp(3));
            }
            return row;
        }
    }
}
