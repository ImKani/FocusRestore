/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */
package com.hyperos3.focustestnotifier;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.EnumMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** 独立手动测试工具，合成样本与既有捕获载荷分组展示。 */
public class MainActivity extends Activity {
    private static final String TAG = "HyperOS3FocusRestore";
    private static final int REQUEST_POST_NOTIFICATIONS = 1001;
    private static final int FIRST_ICON_PICK_REQUEST = 1010;
    private static final long POST_DELAY_MS = 2000L;
    private static final CustomTestIcons.Slot[] ICON_SLOTS = CustomTestIcons.Slot.values();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService iconLoader = Executors.newSingleThreadExecutor();
    private final EnumMap<CustomTestIcons.Slot, Uri> iconUris = new EnumMap<>(CustomTestIcons.Slot.class);
    private final EnumMap<CustomTestIcons.Slot, Button> iconButtons = new EnumMap<>(CustomTestIcons.Slot.class);
    private Future<?> pendingIconLoad;
    private int postGeneration;
    private Runnable pendingPost;
    private FocusRefreshTask runningRefresh;
    private CheckBox clearFirst;
    private int samplePosition;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) {
            samplePosition = state.getInt("samplePosition", 0);
            for (CustomTestIcons.Slot slot : ICON_SLOTS) {
                String savedUri = state.getString("iconUri." + slot.name());
                if (savedUri != null) iconUris.put(slot, Uri.parse(savedUri));
            }
        }
        samplePosition = NotificationTestCases.ALL.indexOf(NotificationTestCases.at(samplePosition));
        setContentView(buildUi(state == null || state.getBoolean("clearFirst", true)));
    }

    private View buildUi(boolean clearBeforePost) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(16));
        root.addView(text("FocusRestore 焦点通知测试 " + BuildConfig.VERSION_NAME, 20, true));
        root.addView(text("包名：" + getPackageName()
                + "\n测试模块转换时，请开启超级岛内容转换，并将本工具加入“强制转换超级岛应用”。"
                + "ROM可能给模板加上原生焦点标记；发送成功仅表示已提交通知。", 13, false));
        clearFirst = new CheckBox(this);
        clearFirst.setText("发送前先清除本工具其它测试通知（推荐）");
        clearFirst.setChecked(clearBeforePost);
        root.addView(clearFirst, matchWrap());
        root.addView(text("点击发送后等待 2 秒，可按 Home 回桌面观察首次横幅。", 13, false));
        root.addView(text("布局与图标样本", 18, true));
        ArrayAdapter<NotificationTestCases.Spec> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, NotificationTestCases.ALL);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        Spinner choice = new Spinner(this);
        choice.setAdapter(adapter);
        choice.setSelection(samplePosition);
        choice.setContentDescription("测试通知类型");
        final TextView hint = text(NotificationTestCases.at(samplePosition).hint, 13, false);
        LinearLayout customIcons = new LinearLayout(this);
        customIcons.setOrientation(LinearLayout.VERTICAL);
        for (CustomTestIcons.Slot slot : ICON_SLOTS) {
            Button slotButton = button(customIcons, slot.label, () -> chooseIcon(slot));
            iconButtons.put(slot, slotButton);
            updateIconButton(slot);
        }
        customIcons.setVisibility(NotificationTestCases.at(samplePosition).icons == NotificationTestCases.CUSTOM_ICONS
                ? View.VISIBLE : View.GONE);
        choice.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                samplePosition = position;
                NotificationTestCases.Spec spec = NotificationTestCases.at(position);
                hint.setText(spec.hint);
                customIcons.setVisibility(spec.icons == NotificationTestCases.CUSTOM_ICONS ? View.VISIBLE : View.GONE);
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });
        root.addView(choice, matchWrap());
        root.addView(hint, matchWrap());
        root.addView(customIcons, matchWrap());
        button(root, "发送所选样本", () -> {
            final NotificationTestCases.Spec spec = NotificationTestCases.at(samplePosition);
            if (spec == NotificationTestCases.HIGH_FREQUENCY_FOCUS) schedulePost(this::startFocusRefresh);
            else if (spec.icons == NotificationTestCases.CUSTOM_ICONS) prepareCustomPost(spec);
            else schedulePost(() -> NotificationTestSender.post(this, spec));
        });
        root.addView(text("关闭发送前清除后，多类样本可并存测试左右切换。媒体与设备通知请用真实播放或连接场景。", 13, false));
        button(root, "取消全部测试通知", () -> {
            cancelPending();
            try {
                clearNotifications();
                feedback("已请求清除本工具的测试通知。");
            } catch (RuntimeException failure) { failed("clear", failure); }
        });
        button(root, "通知权限设置", () -> {
            try {
                startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
            } catch (RuntimeException failure) { failed("notification-settings", failure); }
        });
        root.addView(text("既有协议回归样本", 18, true));
        root.addView(text("保留出行、外卖、RemoteViews及其它协议样本。完整/紧凑模式决定解析结果，历史预期以当前ROM表现核对。", 13, false));
        for (final FocusTestNotifier.Spec spec : FocusTestNotifier.specs()) {
            button(root, spec.label, () -> schedulePost(() -> {
                FocusTestNotifier.post(this, spec);
                return "已提交通知：" + spec.label;
            }));
            root.addView(text("预期：" + spec.expected, 12, false));
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        return scroll;
    }

    private void chooseIcon(CustomTestIcons.Slot slot) {
        if (!iconUris.containsKey(slot)) {
            openIconPicker(slot);
            return;
        }
        new AlertDialog.Builder(this).setTitle(slot.label)
                .setPositiveButton("更换图片", (dialog, which) -> openIconPicker(slot))
                .setNegativeButton("清除", (dialog, which) -> {
                    cancelPending();
                    iconUris.remove(slot);
                    updateIconButton(slot);
                }).show();
    }

    private void openIconPicker(CustomTestIcons.Slot slot) {
        cancelPending();
        try {
            Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
            startActivityForResult(picker, FIRST_ICON_PICK_REQUEST + slot.ordinal());
        } catch (RuntimeException failure) {
            Log.w(TAG, "notification-test image picker unavailable slot=" + slot, failure);
            feedback("无法打开系统图片选择器。");
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent result) {
        super.onActivityResult(requestCode, resultCode, result);
        int index = requestCode - FIRST_ICON_PICK_REQUEST;
        if (index < 0 || index >= ICON_SLOTS.length || resultCode != RESULT_OK || result == null) return;
        Uri uri = result.getData();
        if (uri == null || !"content".equals(uri.getScheme())) {
            feedback("无法读取所选图片，请重新选择。");
            return;
        }
        CustomTestIcons.Slot slot = ICON_SLOTS[index];
        iconUris.put(slot, uri);
        updateIconButton(slot);
    }

    private void updateIconButton(CustomTestIcons.Slot slot) {
        int label = iconUris.containsKey(slot) ? R.string.custom_icon_selected : R.string.custom_icon_pick;
        iconButtons.get(slot).setText(getString(label, slot.label));
    }

    private void prepareCustomPost(NotificationTestCases.Spec spec) {
        cancelPending();
        if (iconUris.isEmpty()) {
            feedback("请至少选择一张图标图片。");
            return;
        }
        int generation = postGeneration;
        EnumMap<CustomTestIcons.Slot, Uri> selected = new EnumMap<>(iconUris);
        // 文档提供方可阻塞读取。后台解码结束后才开始 2 秒倒计时，过期结果不能发出通知。
        pendingIconLoad = iconLoader.submit(() -> {
            try {
                CustomTestIcons icons = new CustomTestIcons(getContentResolver(), selected);
                handler.post(() -> {
                    if (generation != postGeneration || isFinishing()) return;
                    pendingIconLoad = null;
                    schedulePost(() -> NotificationTestSender.post(this, spec, icons));
                });
            } catch (IllegalArgumentException failure) {
                handler.post(() -> {
                    if (generation != postGeneration || isFinishing()) return;
                    pendingIconLoad = null;
                    Log.w(TAG, "notification-test image decode failed reason="
                            + failure.getCause().getClass().getSimpleName());
                    feedback(failure.getMessage());
                });
            }
        });
    }

    private interface PostAction { String post(); }

    private void schedulePost(PostAction action) {
        // 新发送、权限申请和清理都使旧排队发送失效；不在授权回调自动补发。
        cancelPending();
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != PackageManager.PERMISSION_GRANTED) {
            try {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQUEST_POST_NOTIFICATIONS);
                feedback("允许通知后请再次点击发送；若不再提示，请打开通知权限设置。");
            } catch (RuntimeException failure) { failed("request-permission", failure); }
            return;
        }
        try {
            android.app.NotificationManager manager = getSystemService(android.app.NotificationManager.class);
            if (manager == null || !manager.areNotificationsEnabled()) {
                feedback("请在通知权限设置中允许本工具发送通知。");
                return;
            }
            if (clearFirst.isChecked()) clearNotifications();
            pendingPost = () -> {
                pendingPost = null;
                if (isFinishing() || isDestroyed()) return;
                try { feedback(action.post()); }
                catch (RuntimeException failure) { failed("post", failure); }
            };
            // 回桌面允许排队发送继续，销毁页面或主动取消时清除待发任务。
            if (handler.postDelayed(pendingPost, POST_DELAY_MS)) {
                feedback("2 秒后发送，可按 Home 回桌面。");
            } else {
                pendingPost = null;
                feedback("排队发送失败，请重新点击发送。");
            }
        } catch (RuntimeException failure) { failed("prepare-post", failure); }
    }

    private void clearNotifications() {
        FocusTestNotifier.cancelAll(this);
        NotificationTestSender.clear(this);
    }

    private String startFocusRefresh() {
        NotificationTestSender.FocusRefresh sender = new NotificationTestSender.FocusRefresh(this);
        if (sender.unavailable != null) return sender.unavailable;
        FocusRefreshTask task = new FocusRefreshTask(sender);
        runningRefresh = task;
        try {
            task.postNext();
        } catch (RuntimeException failure) {
            stopFocusRefresh();
            throw failure;
        }
        return "已开始高频刷新，60 秒后自动清除该样本。";
    }

    private void stopFocusRefresh() {
        FocusRefreshTask task = runningRefresh;
        if (task == null) return;
        runningRefresh = null;
        handler.removeCallbacks(task);
        try { task.sender.cancel(); }
        catch (RuntimeException failure) { Log.w(TAG, "notification-test focus refresh cleanup failed", failure); }
    }

    private final class FocusRefreshTask implements Runnable {
        final NotificationTestSender.FocusRefresh sender;
        final long deadline = SystemClock.elapsedRealtime() + NotificationTestSender.FocusRefresh.DURATION_MS;

        FocusRefreshTask(NotificationTestSender.FocusRefresh sender) { this.sender = sender; }

        @Override public void run() {
            // 回桌面仍继续测试。任务被替换、清理或 Activity 销毁后，旧回调不能再发通知。
            if (runningRefresh != this) return;
            if (isFinishing() || isDestroyed()) {
                stopFocusRefresh();
                return;
            }
            try { postNext(); }
            catch (RuntimeException failure) {
                stopFocusRefresh();
                failed("focus-refresh", failure);
            }
        }

        void postNext() {
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0) {
                stopFocusRefresh();
                return;
            }
            sender.post(remaining);
            // 主线程忙或设备休眠时不补发错过的刷新，避免一醒来集中提交。
            long delay = Math.min(NotificationTestSender.FocusRefresh.INTERVAL_MS,
                    Math.max(0L, deadline - SystemClock.elapsedRealtime()));
            if (!handler.postDelayed(this, delay)) throw new IllegalStateException("Focus refresh scheduling rejected");
        }
    }

    private void cancelPending() {
        stopFocusRefresh();
        postGeneration++;
        if (pendingIconLoad != null) pendingIconLoad.cancel(true);
        pendingIconLoad = null;
        if (pendingPost != null) handler.removeCallbacks(pendingPost);
        pendingPost = null;
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putInt("samplePosition", samplePosition);
        state.putBoolean("clearFirst", clearFirst.isChecked());
        for (CustomTestIcons.Slot slot : iconUris.keySet()) {
            state.putString("iconUri." + slot.name(), iconUris.get(slot).toString());
        }
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        cancelPending();
        iconLoader.shutdownNow();
        super.onDestroy();
    }

    private void failed(String stage, RuntimeException failure) {
        Log.e(TAG, "notification-test tool failed stage=" + stage, failure);
        feedback("操作失败（" + stage + "），请检查权限和通知渠道，详见日志。");
    }
    private void feedback(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }
    private Button button(LinearLayout root, String label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setOnClickListener(view -> action.run());
        root.addView(button, matchWrap());
        return button;
    }
    private TextView text(String value, int size, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        if (bold) view.setTypeface(view.getTypeface(), android.graphics.Typeface.BOLD);
        view.setTextIsSelectable(true);
        view.setPadding(0, dp(4), 0, dp(8));
        return view;
    }
    private static ViewGroup.LayoutParams matchWrap() {
        return new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
