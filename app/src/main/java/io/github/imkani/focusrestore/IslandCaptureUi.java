/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore — https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import android.content.Context;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import io.github.imkani.focusrestore.IslandCaptureProvider.BridgeRegistration;
import io.github.imkani.focusrestore.IslandCaptureRuntime.Status;
import io.github.imkani.focusrestore.IslandCaptureUiState.Command;
import io.github.imkani.focusrestore.IslandCaptureUiState.Request;

/** 设置页只持有捕获会话和最近记录入口；不再从设置页写出任何文件。 */
final class IslandCaptureUi {
    private static final long REFRESH_MS = 1_500;
    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService commands = Executors.newSingleThreadExecutor();
    private final IslandCaptureUiState<BridgeRegistration> state = new IslandCaptureUiState<>();
    private final Runnable poll = this::refresh;
    private final IslandCaptureEditorUi recent;
    private Button startButton;
    private Button endButton;
    private TextView statusView;
    private Button recentButton;
    private boolean backgroundEnabled;
    private String message;

    IslandCaptureUi(SettingsActivity activity, IslandRuleImportUi ruleImport) {
        app = activity.getApplicationContext();
        recent = new IslandCaptureEditorUi(activity, text -> {
            if (!state.pageActive()) return;
            message = text;
            render();
        }, ruleImport);
    }

    void setConversionEnabled(boolean enabled) {
        boolean changed = state.setConversionEnabled(enabled);
        if (changed) resetPage();
        // 设置页会统一刷新规则区控件，随后由捕获状态恢复各按钮实际可用性。
        render();
        if (changed) refresh();
    }

    boolean ownsControl(View control) {
        return control == startButton || control == endButton || control == recentButton;
    }

    void setBackgroundEnabled(boolean enabled) {
        if (backgroundEnabled == enabled) return;
        backgroundEnabled = enabled;
        recent.close();
        message = null;
        render();
    }

    void bind(Button start, Button end, TextView view, Button recentButton) {
        unbind();
        startButton = start;
        endButton = end;
        statusView = view;
        this.recentButton = recentButton;
        recentButton.setOnClickListener(v -> openRecent());
        start.setOnClickListener(v -> mutate(Command.START));
        end.setOnClickListener(v -> mutate(Command.END));
        state.bind();
        render();
        refresh();
    }

    boolean openRecent() {
        if (!checkRegistration() || !state.canOpenRecent()) return false;
        Status status = state.status();
        recent.open(state.registration().bridge, status.generation, Boolean.TRUE.equals(status.background));
        return true;
    }

    void unbind() {
        state.unbind();
        resetPage();
        if (startButton != null) startButton.setOnClickListener(null);
        if (endButton != null) endButton.setOnClickListener(null);
        if (recentButton != null) recentButton.setOnClickListener(null);
        startButton = endButton = recentButton = null;
        statusView = null;
    }

    void resume() {
        state.resume();
        render();
        refresh();
    }

    void pause() {
        state.pause();
        resetPage();
        render();
    }

    void destroy() {
        state.destroy();
        unbind();
        recent.destroy();
        commands.shutdownNow();
    }

    private void resetPage() {
        // 页面或总开关失效只撤销本地访问，后端仍按现有条件结束会话。
        main.removeCallbacks(poll);
        recent.close();
        message = null;
    }

    private void refresh() {
        Request<BridgeRegistration> request = state.begin(Command.POLL);
        if (request == null) return;
        main.removeCallbacks(poll);
        if (state.discardRegistration(currentRegistration(state.registration()))) message = null;
        reconcileRecent();
        render();
        commands.execute(() -> {
            BridgeRegistration registration = null;
            Status live = null;
            int count = -1;
            if (request.valid()) {
                try {
                    IBinder bridge = IslandCaptureProvider.bridge(app);
                    registration = IslandCaptureProvider.currentRegistration(bridge);
                    if (request.valid() && registration != null) live = IslandCaptureIpc.status(bridge);
                } catch (IOException | RuntimeException failure) {
                    // Provider 注册与 SystemUI 发布之间可能短暂不可用。
                    try { IslandCaptureProvider.requestBridge(app); }
                    catch (RuntimeException unavailable) { /* 下次刷新再试。 */ }
                }
                if (request.valid() && registration != null && live != null && live.ready && live.generation > 0) {
                    try { count = IslandCaptureIpc.previewList(registration, live.generation).size(); }
                    catch (IOException | RuntimeException unavailable) { /* 预览门禁独立于最近记录状态。 */ }
                }
            }
            postResult(request, registration, live, count, null);
        });
    }

    private void mutate(Command command) {
        if (backgroundEnabled) return;
        if (!checkRegistration()) return;
        Request<BridgeRegistration> request = state.begin(command);
        if (request == null) return;
        main.removeCallbacks(poll);
        if (command == Command.END) recent.close();
        render();
        commands.execute(() -> {
            BridgeRegistration registration = request.registration;
            Status live = null;
            String feedback = null;
            if (request.valid() && currentRegistration(registration) == registration) {
                long started = 0;
                IslandCaptureUiState.EndResult ended = null;
                try {
                    if (command == Command.START) started = IslandCaptureIpc.start(registration.bridge, request.generation);
                    else ended = IslandCaptureIpc.end(registration.bridge, request.generation);
                } catch (IOException | RuntimeException failure) {
                    feedback = "捕获会话不可用，请重新检查连接。";
                }
                if (request.valid() && currentRegistration(registration) == registration) {
                    try { live = IslandCaptureIpc.status(registration.bridge); }
                    catch (IOException | RuntimeException unavailable) { /* 命令结果与后续状态分别处理。 */ }
                }
                if (feedback == null) feedback = command == Command.START ? startFeedback(started, live) : endFeedback(ended, live);
            }
            postResult(request, registration, live, -1, feedback);
        });
    }

    private static String startFeedback(long started, Status live) {
        if (started <= 0) return "未能开启捕获，请查看当前捕获状态。";
        if (live == null) return "开启请求已处理，正在重新检查捕获状态。";
        return live.generation == started ? "捕获已开启，请触发要查看的焦点通知。" : "捕获会话已变化，请查看当前状态。";
    }

    private static String endFeedback(IslandCaptureUiState.EndResult result, Status live) {
        switch (result) {
            case ENDED:
                if (live == null) return "该捕获会话已结束，正在检查当前状态。";
                return live.generation > 0 ? "原捕获会话已结束，当前是新的捕获会话。"
                        : "捕获已结束，本次样本已清除。";
            case REJECTED: return "会话已失效或变更，这次结束请求未生效。";
            default: return "连接未确认结束结果，请查看当前捕获状态。";
        }
    }

    private void postResult(Request<BridgeRegistration> request, BridgeRegistration registration,
            Status live, int count, String feedback) {
        main.post(() -> {
            BridgeRegistration previous = state.registration();
            Status prior = state.status();
            boolean accepted = state.complete(request, registration, currentRegistration(registration), live, count);
            if (previous != state.registration() || sessionChanged(prior, state.status())) message = null;
            if (accepted && feedback != null) message = feedback;
            reconcileRecent();
            render();
            if (state.idle()) {
                main.removeCallbacks(poll);
                main.postDelayed(poll, REFRESH_MS);
            }
        });
    }

    private static boolean sessionChanged(Status before, Status after) {
        return before == null ? after != null : after == null || before.epoch != after.epoch;
    }

    private void reconcileRecent() {
        BridgeRegistration registration = state.registration();
        if (state.pageActive() && registration != null) {
            recent.onStatus(registration.bridge, state.status(), state.previewCount() >= 0);
        } else recent.close();
    }

    private boolean checkRegistration() {
        BridgeRegistration known = state.registration();
        if (!state.discardRegistration(currentRegistration(known))) return true;
        message = null;
        recent.close();
        render();
        refresh();
        return false;
    }

    private static BridgeRegistration currentRegistration(BridgeRegistration registration) {
        return registration == null ? null : IslandCaptureProvider.currentRegistration(registration.bridge);
    }

    private void render() {
        if (statusView == null) return;
        startButton.setVisibility(backgroundEnabled ? View.GONE : View.VISIBLE);
        endButton.setVisibility(backgroundEnabled ? View.GONE : View.VISIBLE);
        startButton.setEnabled(state.canStart());
        endButton.setEnabled(state.canEnd());
        recentButton.setEnabled(state.canOpenRecent());
        Status status = state.status();
        int count = state.previewCount();
        String preview = count < 0 ? "" : " · " + count + " 条最近记录";
        String mode = status != null && status.mode != 0 ? "OS" + status.mode + " " : "";
        String capture = !state.conversionEnabled() ? "请先开启超级岛内容转换。"
                : mode + captureStatusText(status, preview);
        statusView.setText(message == null ? capture : capture + "\n" + message);
    }

    private String captureStatusText(Status status, String preview) {
        if (status == null) return "捕获连接未建立。请确认 SystemUI 已加载模块。";
        if (backgroundEnabled && status.background == null) return "当前系统界面仍是旧版，请重新加载系统界面。";
        if (state.active()) {
            if (Boolean.TRUE.equals(status.background)) return "常驻捕获中" + preview;
            if (!backgroundEnabled) return "临时捕获中" + preview;
        }
        switch (status.availability) {
            case READY: return backgroundEnabled ? "正在等待常驻捕获设置生效。" : "捕获已关闭";
            case WAITING_SOURCE: return "已连接，正在等待活动通知入口就绪。";
            case UNSUPPORTED_SOURCE: return "当前 SystemUI 的活动通知入口不受支持。";
            case LOCKED: return "解锁并点亮屏幕后可查看记录。";
            case USER_UNAVAILABLE: return "当前用户未通过捕获授权，请使用前台主用户。";
            case OBSERVER_UNAVAILABLE: return "锁屏或用户状态监听不可用。";
            default: return "捕获连接未建立。请确认 SystemUI 已加载模块。";
        }
    }
}
