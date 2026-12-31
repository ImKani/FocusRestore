/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore
 * https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import android.graphics.drawable.Drawable;
import android.service.notification.StatusBarNotification;
import android.view.View;
import android.view.ViewParent;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;

import static io.github.imkani.focusrestore.FocusHookDiagnostics.debug;
import static io.github.imkani.focusrestore.FocusHookDiagnostics.error;
import static io.github.imkani.focusrestore.FocusReflection.fieldOrNull;

/**
 * 小米 SystemUI 16.03.251211.r / 202501210，作者提供的用户反馈 APK（MT MCP
 * http://192.168.31.223:8787/mcp）。私有接口具体权属、许可未确认，仅据接口独立实现。
 * StatusBarTokenRepository 在主屏可建两栏。MiuiPhoneStatusBarView.initDependence
 * 对同一控制器依次 setView，notifyNotifBeanChanged 只更新最后的 mView，显隐回调却发给各栏。
 * 只补另一个原生宿主的绑定，不改控制器指针、窗口、焦点根显隐或 FakeStatusView。
 */
final class OS3StatusBarPair {
    private WeakReference<View> peer = new WeakReference<>(null);
    private WeakReference<Object> sourceCopy = new WeakReference<>(null);
    private WeakReference<Object> peerCopy = new WeakReference<>(null);
    private View writing;
    private boolean reportedFailure;
    private String lastDiagnostic;

    static boolean paired(int display, int otherDisplay, int index, int otherIndex,
                          Object controller, Object otherController) {
        return controller != null && controller == otherController && display == 0 && otherDisplay == 0
                && ((index == 0 && otherIndex == 1) || (index == 1 && otherIndex == 0));
    }

    static boolean current(String key, Object boundKey, String liveKey, long post, long livePost,
                           Object selectedSbn, Object boundSbn) {
        return key != null && !key.isEmpty() && key.equals(boundKey) && key.equals(liveKey)
                && post > 0 && post == livePost && selectedSbn != null && selectedSbn == boundSbn;
    }

    enum Action { BIND, KEEP, CLEAR, IGNORE }

    Action decide(boolean valid, Object bound, Object previous) {
        // ROM 每次 setData 都新建 mData，不能仅按相同通知 key 合并进度和文字更新。
        boolean owned = previous != null && peerCopy.get() == previous;
        if (!valid) return owned ? Action.CLEAR : Action.IGNORE;
        return owned && sourceCopy.get() == bound ? Action.KEEP : Action.BIND;
    }

    void remember(Object source, Object target) {
        sourceCopy = new WeakReference<>(source);
        peerCopy = new WeakReference<>(target);
    }

    static boolean isPeer(View source, View target, Object controller) {
        return source != target && source.isAttachedToWindow() && target.isAttachedToWindow()
                && source.getDisplay() != null && target.getDisplay() != null
                && fieldOrNull(source, "mController") == controller && fieldOrNull(controller, "mView") == source
                && paired(source.getDisplay().getDisplayId(), target.getDisplay().getDisplayId(),
                        index(source), index(target), controller, fieldOrNull(target, "mController"));
    }

    static int index(View prompt) {
        if (!prompt.isAttachedToWindow() || prompt.getDisplay() == null) return -1;
        for (ViewParent p = prompt.getParent(); p instanceof View; p = p.getParent()) {
            if (!"com.android.systemui.statusbar.phone.MiuiPhoneStatusBarView".equals(p.getClass().getName())) continue;
            if (fieldOrNull(p, "mFocusedNotifPromptView") != prompt) return -1;
            Object token = fieldOrNull(p, "mToken");
            Object index = fieldOrNull(token, "statusBarIndex");
            return index instanceof Integer && Integer.valueOf(prompt.getDisplay().getDisplayId())
                    .equals(fieldOrNull(token, "displayId")) ? (Integer) index : -1;
        }
        return -1;
    }

    boolean writing(Object prompt) { return writing != null && writing == prompt; }

    // setData 在 ROM 内浅拷贝。另一个 ImageView 不应夺走原图标的 Drawable.Callback。
    void isolateIcons(Object target) {
        if (!writing(target)) return;
        Object copy = fieldOrNull(target, "mData");
        for (String name : new String[]{"drawable", "drawableDark"}) {
            Object icon = fieldOrNull(copy, name);
            if (!(icon instanceof Drawable)) continue;
            Drawable.ConstantState state = ((Drawable) icon).getConstantState();
            if (state != null) FocusReflection.setObjectField(copy, name,
                    state.newDrawable(writing.getResources()).mutate());
        }
    }

    void update(View source, View target, Object controller, FocusData selected, Object live,
                Method setData, OS3MarqueeController marquee) {
        if (writing != null) return;
        if (!isPeer(source, target, controller)) {
            if (BuildConfig.DEBUG && selected != null) report("unmatched", source, target, selected.key);
            return;
        }
        Object bound = fieldOrNull(source, "mData");
        Object previous = peer.get() == target ? fieldOrNull(target, "mData") : null;
        Object writer = fieldOrNull(controller, "mCurrentNotifBean");
        StatusBarNotification sbn = live instanceof StatusBarNotification ? (StatusBarNotification) live : null;
        boolean valid = selected != null && selected.sbn != null && sbn != null
                && current(selected.key, fieldOrNull(bound, "notifKey"), sbn.getKey(),
                    selected.sbn.getPostTime(), sbn.getPostTime(), fieldOrNull(writer, "sbn"), fieldOrNull(bound, "sbn"));
        Action action = decide(valid, bound, previous);
        if (action == Action.IGNORE) {
            if (BuildConfig.DEBUG && selected != null) report(sbn == null ? "not-eligible" : "stale", source, target, selected.key);
            return;
        }
        try {
            if (action != Action.KEEP) {
                if (setData == null) throw new IllegalStateException("missing setData");
                writing = target;
                // 走 ROM 的独立 mData 和 RemoteViews 容器，不跨窗口移动子 View。
                setData.invoke(target, valid ? writer : null, false);
                Object copy = fieldOrNull(target, "mData");
                if (valid && (copy == null || !selected.key.equals(fieldOrNull(copy, "notifKey"))
                        || fieldOrNull(copy, "sbn") != fieldOrNull(bound, "sbn"))) {
                    throw new IllegalStateException("peer did not bind selected notification");
                }
                peer = new WeakReference<>(valid ? target : null);
                remember(valid ? bound : null, valid ? copy : null);
                marquee.followText(fieldOrNull(source, "mContentText"), valid ? fieldOrNull(target, "mContentText") : null);
                if (BuildConfig.DEBUG) report(valid ? "bind" : "clear", source, target, fieldOrNull(copy, "notifKey"));
            }
            if (!valid) return;
            // 首次 setView 可能在没有通知时 hideImmediately。只恢复源栏正在显示的对应子层。
            restoreChild(controller, source, target, "mIcon");
            restoreChild(controller, source, target, "mContent");
        } catch (Throwable failure) {
            if (!reportedFailure) error("OS3 paired prompt binding; keep native owner", failure);
            reportedFailure = true;
        } finally {
            writing = null;
        }
    }

    private void report(String action, View source, View target, Object key) {
        String message = "OS3 paired prompt action=" + action + " from=" + index(source)
                + " to=" + index(target) + " key=" + key;
        if (!message.equals(lastDiagnostic)) debug(message);
        lastDiagnostic = message;
    }

    private static void restoreChild(Object controller, View source, View target, String name) {
        Object from = fieldOrNull(source, name), to = fieldOrNull(target, name);
        if (!(from instanceof View) || !(to instanceof View)) return;
        View child = (View) to;
        if (((View) from).getVisibility() == View.VISIBLE && (child.getVisibility() == View.INVISIBLE
                || (child.getVisibility() == View.VISIBLE && child.getAlpha() == 0f))) {
            FocusReflection.callStaticMethod(controller.getClass(), "showImmediately", child);
        }
    }
}
