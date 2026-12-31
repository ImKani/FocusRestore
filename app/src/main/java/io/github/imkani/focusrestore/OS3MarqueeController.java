/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.animation.ValueAnimator;
import android.graphics.Rect;
import android.os.Handler;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.view.animation.LinearInterpolator;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.List;

import static io.github.imkani.focusrestore.FocusHookDiagnostics.debug;
import static io.github.imkani.focusrestore.FocusHookDiagnostics.error;
import static io.github.imkani.focusrestore.DebugText.preview;
import static io.github.imkani.focusrestore.FocusReflection.fieldOrNull;

/** 管理 OS3 原生及备用跑马灯的唯一所有者、启动代次和解绑回收。 */
final class OS3MarqueeController {
    enum TextSource { NATIVE, CONVERTED, RULE }

    private final Object stateLock;
    private final Supplier<HookSettings> settingsSource;
    private final Supplier<Handler> handler;
    private final FocusExpiryCoordinator expiry;
    private final NotificationEntryIndex entryIndex;
    private final FocusHookDiagnostics diagnostics;
    private final Function<Object, FocusData> inspectBean;
    private final Function<Object, TextSource> textSource;
    private final BooleanSupplier rulesEnabled;
    private final Supplier<List<View>> prompts;

    OS3MarqueeController(Object stateLock, Supplier<HookSettings> settings, Supplier<Handler> handler,
            FocusExpiryCoordinator expiry, NotificationEntryIndex entryIndex, FocusHookDiagnostics diagnostics,
            Function<Object, FocusData> inspectBean, Function<Object, TextSource> textSource,
            BooleanSupplier rulesEnabled, Supplier<List<View>> prompts) {
        this.stateLock = stateLock;
        this.settingsSource = settings;
        this.handler = handler;
        this.expiry = expiry;
        this.entryIndex = entryIndex;
        this.diagnostics = diagnostics;
        this.inspectBean = inspectBean;
        this.textSource = textSource;
        this.rulesEnabled = rulesEnabled;
        this.prompts = prompts;
    }

    boolean tracksProgress() { return marqueeProgress != null; }

    void pauseForHiddenPrompt() {
        cancelCurrentMarquee();
        resumeMarqueeWhenShown = true;
    }

    void clearVisibilityResume() { resumeMarqueeWhenShown = false; }

    boolean takeVisibilityResume() {
        if (!resumeMarqueeWhenShown) return false;
        resumeMarqueeWhenShown = false;
        return true;
    }

    void onPromptLayout(View view) {
        if (activeMarqueeText != null && fieldOrNull(view, "mContentText") == activeMarqueeText) {
            refreshMarqueeViewport(activeMarqueeText);
        }
    }

    void onNotificationRemoved(String key, StatusBarNotification removed) {
        if (marqueeProgress != null && key.equals(marqueeProgress.key)
                && (removed != null ? marqueeProgress.postTime == removed.getPostTime()
                : entryIndex.find(key) == null)) cancelCurrentMarquee();
    }

    private static final long MARQUEE_ATTACH_TIMEOUT_MS = 2000L;

    // FocusedTextView.startMarqueeLocal() copies this value into TextView.
    // -1 keeps long lyrics moving instead of stopping after one pass.
    private static final int MARQUEE_REPEAT_LIMIT = -1;

    private TextView pendingMarqueeText;

    private Runnable pendingMarqueeRunnable;

    private View.OnAttachStateChangeListener pendingMarqueeAttachListener;

    private Runnable pendingMarqueeAttachTimeout;

    private TextView activeMarqueeText;
    private WeakReference<TextView> leader = new WeakReference<>(null);
    private WeakReference<TextView> follower = new WeakReference<>(null);

    void followText(Object from, Object to) {
        leader = new WeakReference<>(from instanceof TextView ? (TextView) from : null);
        follower = new WeakReference<>(to instanceof TextView ? (TextView) to : null);
        if (from instanceof TextView && to instanceof TextView) {
            TextView target = (TextView) to;
            if (target.getMaxLines() != 1) target.setSingleLine(true);
            if (!target.isHorizontallyScrollable()) target.setHorizontallyScrolling(true);
            target.scrollTo(((TextView) from).getScrollX(), 0);
        }
    }

    private void scrollText(TextView text, int x) {
        text.scrollTo(x, 0);
        TextView other = follower.get();
        if (other != null && leader.get() == text && other.isAttachedToWindow()) other.scrollTo(x, 0);
    }

    private View.OnAttachStateChangeListener activeMarqueeDetachListener;

    private ValueAnimator fallbackMarqueeAnimator;

    private FocusMarqueeProgress marqueeProgress;

    private int marqueeDistance;

    private boolean marqueeFits;

    private boolean resumeMarqueeWhenShown;

    private final View.OnLayoutChangeListener marqueeLayoutListener =
            (v, l, t, r, b, ol, ot, or, ob) -> refreshMarqueeViewport((TextView) v);

    private long marqueeGeneration;

    private boolean startNativeMarquee(TextView textView) {
        try {
            if (textView.getVisibility() != View.VISIBLE) return true;
            textView.setSingleLine(true);
            textView.setHorizontallyScrolling(true);
            textView.setEllipsize(TextUtils.TruncateAt.MARQUEE);
            CharSequence content = textView.getText();
            float textWidth = content == null ? 0f
                    : textView.getPaint().measureText(content.toString());
            float visibleContentWidth = getVisibleContentWidth(textView);
            logOS3TextViewport(textView, visibleContentWidth);
            // 装得下就静态显示。0.25.3 真机（竖屏、关闭宽度限制）：textWidth=126.0 与
            // visibleContentWidth=126.0 相等，此时启动 MARQUEE 会把文字推出可见区，界面上只剩
            // 焦点分隔竖线；横屏可见区足够宽才不会出现。空文本同样不启动。
            if (visibleContentWidth > 0f && textWidth <= visibleContentWidth) {
                if (settingsSource.get().marqueeUpdateOptimization) {
                    clearActiveMarqueeOwnerLocked();
                    // 由宽变窄时 ROM 可能只重新布局，不再调用 setData。
                    registerActiveMarqueeOwner(textView);
                    marqueeFits = true;
                }
                stopNativeMarquee(textView);
                textView.setSelected(false);
                textView.setMarqueeRepeatLimit(0);
                scrollText(textView, 0);
                FocusHookDiagnostics.log("focus text fits; marquee skipped width=" + textView.getWidth()
                        + " textWidth=" + textWidth
                        + " visibleContentWidth=" + visibleContentWidth
                        + describeFocusTextGeometry(textView));
                return textView.getWidth() > 0;
            }
            textView.setFocusable(true);
            textView.setFocusableInTouchMode(true);
            // Re-selecting resets a marquee left in a completed/stale state by
            // the previous RemoteViews update.
            textView.setSelected(false);
            textView.setSelected(true);
            textView.setMarqueeRepeatLimit(MARQUEE_REPEAT_LIMIT);
            FocusReflection.callMethod(textView, "startMarqueeLocal");
            registerActiveMarqueeOwner(textView);
            marqueeFits = false;
            if (hasMarqueeOverflow(textView)) {
                stopNativeMarquee(textView);
                startFallbackMarquee(textView);
            }
            FocusHookDiagnostics.log("started native focus marquee width=" + textView.getWidth()
                    + " measured=" + textView.getMeasuredWidth()
                    + " selected=" + textView.isSelected()
                    + " focused=" + textView.isFocused()
                    + " textWidth=" + textView.getPaint().measureText(textView.getText().toString())
                    + " visibleContentWidth=" + getVisibleContentWidth(textView));
            return textView.getWidth() > 0;
        } catch (Throwable t) {
            error("startNativeMarqueeText", t);
            return true;
        }
    }

    private boolean startNativeMarquee(TextView textView, int attempt) {
        boolean ready = startNativeMarquee(textView);
        FocusHookDiagnostics.log("native focus marquee attempt=" + attempt);
        return ready;
    }

    /**
     * 设备通知的焦点提示显示后，把提示里的文本视图现场打两次（0.3s 与 1.3s）。
     *
     * <p>用来区分"文字颜色/几何不可见"和"显示后被清空"：前者的两次日志相同（都有文字、位置也对），
     * 后者会看到 t0 有文字、t1 变成空 —— 真机上竖屏只剩分隔竖线时，这两次日志的差别就是答案。
     */
    void scheduleFocusPromptTextDump(String key) {
        handler.get().postDelayed(() -> dumpFocusPromptTexts(key, "t0"), 300L);
        handler.get().postDelayed(() -> dumpFocusPromptTexts(key, "t1"), 1_300L);
    }

    private void dumpFocusPromptTexts(String key, String mark) {
        try {
            List<View> prompts = this.prompts.get();
            if (prompts.isEmpty()) {
                FocusHookDiagnostics.log("focus prompt text dump " + mark + " key=" + key + " prompt=none");
                return;
            }
            StringBuilder text = new StringBuilder();
            int[] budget = {4};
            for (View prompt : prompts) {
                // 文本有值不等于宿主可见；只在 Debug 的有限次现场采样记录父层状态。
                if (BuildConfig.DEBUG && prompt != null) {
                    Rect visible = new Rect();
                    boolean globalVisible = prompt.getGlobalVisibleRect(visible);
                    ViewParent parent = prompt.getParent();
                    debug("OS3 prompt host mark=" + mark + " key=" + key
                            + " bar=" + OS3StatusBarPair.index(prompt)
                            + " view=" + Integer.toHexString(System.identityHashCode(prompt))
                            + " owner=" + (fieldOrNull(fieldOrNull(prompt, "mController"), "mView") == prompt)
                            + " bound=" + fieldOrNull(fieldOrNull(prompt, "mData"), "notifKey")
                            + " icon=" + childState(fieldOrNull(prompt, "mIcon"))
                            + " content=" + childState(fieldOrNull(prompt, "mContent"))
                            + " attached=" + prompt.isAttachedToWindow()
                            + " shown=" + prompt.isShown() + " vis=" + prompt.getVisibility()
                            + " alpha=" + prompt.getAlpha() + " width=" + prompt.getWidth()
                            + " height=" + prompt.getHeight() + " globalVisible=" + globalVisible
                            + " rect=" + visible.toShortString()
                            + " parentAlpha=" + (parent instanceof View ? ((View) parent).getAlpha() : -1f)
                            + " parentVis=" + (parent instanceof View ? ((View) parent).getVisibility() : -1));
                }
                collectFocusTexts(prompt, text, budget);
            }
            FocusHookDiagnostics.log("focus prompt text dump " + mark + " key=" + key
                    + (text.length() == 0 ? " textViews=none" : text.toString()));
        } catch (Throwable t) {
            error("focus prompt text dump", t);
        }
    }

    private static String childState(Object child) {
        if (!(child instanceof View)) return "missing";
        View view = (View) child;
        return view.getVisibility() + "/" + view.getAlpha() + "/" + view.getWidth();
    }

    private void collectFocusTexts(View node, StringBuilder out, int[] budget) {
        if (node == null || budget[0] <= 0) return;
        if (node instanceof TextView) {
            out.append('[').append(describeFocusTextGeometry((TextView) node));
            ViewParent parent = node.getParent();
            if (parent instanceof View) {
                View container = (View) parent;
                out.append(" parentWidth=").append(container.getWidth())
                        .append(" parentScrollX=").append(container.getScrollX());
            }
            out.append(']');
            budget[0]--;
        }
        if (!(node instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) node;
        for (int index = 0; index < group.getChildCount() && budget[0] > 0; index++) {
            collectFocusTexts(group.getChildAt(index), out, budget);
        }
    }

    /**
     * 焦点文本视图的现场状态，用于定位"竖屏只看得到分隔竖线"这一类不可见问题。
     *
     * <p>文字装得下、又没启动跑马灯却仍然看不见时，只可能是这三类原因之一：横向滚动没归零、
     * 颜色/透明度不可见、或者视图位置落在可见区之外。一次日志把三者一起打出来，避免继续靠猜。
     * 0.25.6 起再加 {@code text} / {@code gravity} / {@code layoutAlign}，用来区分"文字没落到视图上"
     * 与"文字在视图上但排布不可见"。
     */
    private String describeFocusTextGeometry(TextView textView) {
        try {
            int[] location = new int[2];
            textView.getLocationOnScreen(location);
            Rect visible = new Rect();
            boolean visibleRectOk = textView.getGlobalVisibleRect(visible);
            StringBuilder text = new StringBuilder()
                    .append(" text=").append(preview(textView.getText() == null
                            ? null : textView.getText().toString()))
                    .append(" scrollX=").append(textView.getScrollX())
                    .append(" alpha=").append(textView.getAlpha())
                    .append(" color=#").append(Integer.toHexString(textView.getCurrentTextColor()))
                    .append(" vis=").append(textView.getVisibility())
                    .append(" gravity=").append(textView.getGravity())
                    .append(" layoutAlign=").append(textView.getLayout() == null
                            ? "none" : textView.getLayout().getAlignment())
                    .append(" left=").append(textView.getLeft())
                    .append(" screenX=").append(location[0])
                    .append(" visibleRect=").append(visibleRectOk ? visible.toShortString() : "none");
            ViewParent parent = textView.getParent();
            if (parent instanceof View) {
                View container = (View) parent;
                text.append(" parentWidth=").append(container.getWidth())
                        .append(" parentScrollX=").append(container.getScrollX())
                        .append(" parentLeft=").append(container.getLeft());
            }
            return text.toString();
        } catch (Throwable t) {
            return " geometry=error:" + t;
        }
    }

    private void logOS3TextViewport(TextView textView, float viewportPx) {
        if (!BuildConfig.DEBUG) return;
        ViewParent parent = textView.getParent();
        ViewParent promptParent = parent instanceof View ? ((View) parent).getParent() : null;
        View prompt = promptParent instanceof View ? (View) promptParent : null;
        Object icon = prompt == null ? null : fieldOrNull(prompt, "mIcon");
        android.util.DisplayMetrics metrics = textView.getResources().getDisplayMetrics();
        String geometry = "textViewPx=" + textView.getWidth()
                + " measuredTextViewPx=" + textView.getMeasuredWidth()
                + " textViewportPx=" + viewportPx
                + " layoutTextPx=" + (textView.getLayout() == null
                        || textView.getLayout().getLineCount() == 0
                        ? -1f : textView.getLayout().getLineWidth(0))
                + " paddingLeftPx=" + textView.getCompoundPaddingLeft()
                + " paddingRightPx=" + textView.getCompoundPaddingRight()
                + " contentPx=" + (parent instanceof View ? ((View) parent).getWidth() : -1)
                + " promptPx=" + (prompt == null ? -1 : prompt.getWidth())
                + " parentPx=" + (prompt != null && prompt.getParent() instanceof View
                        ? ((View) prompt.getParent()).getWidth() : -1)
                + " iconPx=" + (icon instanceof View ? ((View) icon).getWidth() : -1)
                + " density=" + metrics.density
                + " fontScale=" + textView.getResources().getConfiguration().fontScale
                + " textSizePx=" + textView.getTextSize()
                + " direction=" + textView.getLayoutDirection();
        String stateKey = "focusRestoreTextViewportDiagnostic";
        if (geometry.equals(FocusReflection.getAdditionalInstanceField(textView, stateKey))) return;
        FocusReflection.setAdditionalInstanceField(textView, stateKey, geometry);
        debug("DIAG OS3 focus layout owner=" + System.identityHashCode(textView) + " " + geometry);
    }

    private boolean hasMarqueeOverflow(TextView textView) {
        float textWidth = textView.getPaint().measureText(textView.getText().toString());
        float layoutWidth = textView.getLayout() == null
                ? 0f : textView.getLayout().getLineWidth(0);
        float availableWidth = getVisibleContentWidth(textView);
        return availableWidth > 0f && Math.max(textWidth, layoutWidth) > availableWidth;
    }

    private float getVisibleContentWidth(TextView textView) {
        int[] location = new int[2];
        textView.getLocationOnScreen(location);
        int textScreenLeft = location[0];
        int visibleLeft = textScreenLeft;
        int visibleRight = visibleLeft + textView.getWidth();

        Rect visibleRect = new Rect();
        if (textView.getGlobalVisibleRect(visibleRect) && visibleRect.width() > 0) {
            visibleLeft = Math.max(visibleLeft, visibleRect.left);
            visibleRight = Math.min(visibleRight, visibleRect.right);
        }

        ViewParent ancestor = textView.getParent();
        while (ancestor instanceof View && visibleRight > visibleLeft) {
            View parent = (View) ancestor;
            parent.getLocationOnScreen(location);
            visibleLeft = Math.max(visibleLeft, location[0]);
            visibleRight = Math.min(visibleRight, location[0] + parent.getWidth());
            ancestor = parent.getParent();
        }

        // OS3 原生文字带尾部 padding；父层先裁掉这段留白时，不能再从裁后宽度扣一遍。
        // 来源与尺寸核对：2026-10-31 MT APK MCP，SystemUI 16.03.251211.r，
        // status_bar.xml / FocusedTextView；小米及 Android 上游，私有许可未确认。
        // 只依据布局事实独立计算文字区交集，不改变原生 padding 或持久宽度语义。
        return FocusContentGeometry.visibleTextWidth(textView.getWidth(),
                textView.getCompoundPaddingLeft(), textView.getCompoundPaddingRight(),
                visibleLeft - textScreenLeft, visibleRight - textScreenLeft);
    }

    private void stopNativeMarquee(TextView textView) {
        try {
            Object marquee = fieldOrNull(textView, "mMarquee");
            if (marquee != null) FocusReflection.callMethod(marquee, "stop");
        } catch (Throwable t) {
            error("stopNativeMarquee", t);
        }
    }

    private void registerActiveMarqueeOwner(final TextView textView) {
        synchronized (stateLock) {
            if (activeMarqueeText == textView && activeMarqueeDetachListener != null) return;
            clearActiveMarqueeOwnerLocked();
            activeMarqueeText = textView;
            activeMarqueeDetachListener = new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View view) {
                }

                @Override public void onViewDetachedFromWindow(View view) {
                    synchronized (stateLock) {
                        if (activeMarqueeText == textView) cancelCurrentMarquee();
                    }
                }
            };
            textView.addOnAttachStateChangeListener(activeMarqueeDetachListener);
            if (settingsSource.get().marqueeUpdateOptimization) textView.addOnLayoutChangeListener(marqueeLayoutListener);
        }
    }

    private void clearActiveMarqueeOwnerLocked() {
        TextView textView = activeMarqueeText;
        if (textView != null && activeMarqueeDetachListener != null) {
            textView.removeOnAttachStateChangeListener(activeMarqueeDetachListener);
            textView.removeOnLayoutChangeListener(marqueeLayoutListener);
        }
        marqueeDistance = 0;
        marqueeFits = false;
        activeMarqueeText = null;
        activeMarqueeDetachListener = null;
        if (fallbackMarqueeAnimator != null) {
            fallbackMarqueeAnimator.cancel();
            fallbackMarqueeAnimator = null;
        }
        if (textView != null) {
            stopNativeMarquee(textView);
            scrollText(textView, 0);
        }
    }

    private void saveMarqueePosition() {
        ValueAnimator animator = fallbackMarqueeAnimator;
        if (marqueeProgress != null && animator != null && animator.isStarted()) {
            marqueeProgress.save((Integer) animator.getAnimatedValue(), animator.getAnimatedFraction());
        }
    }

    private void refreshMarqueeViewport(TextView textView) {
        if (!settingsSource.get().marqueeUpdateOptimization || activeMarqueeText != textView
                || (!marqueeFits && fallbackMarqueeAnimator == null)
                || marqueeProgress == null || !marqueeProgress.displays(textView.getText())
                || !textView.isAttachedToWindow() || !textView.isShown()) return;
        startFallbackMarquee(textView);
    }

    private void startFallbackMarquee(TextView textView) {
        try {
            float textWidth = textView.getPaint().measureText(textView.getText().toString());
            float layoutWidth = textView.getLayout() == null
                    ? 0f : textView.getLayout().getLineWidth(0);
            textWidth = Math.max(textWidth, layoutWidth);
            float availableWidth = getVisibleContentWidth(textView);
            final int distance = Math.round(textWidth - availableWidth);
            if (availableWidth <= 0f) return;
            if (distance <= 0) {
                if (fallbackMarqueeAnimator != null) {
                    fallbackMarqueeAnimator.cancel();
                    fallbackMarqueeAnimator = null;
                    if (marqueeProgress != null) marqueeProgress.save(0f, 0f);
                    scrollText(textView, 0);
                }
                marqueeFits = true;
                return;
            }
            marqueeFits = false;
            if (fallbackMarqueeAnimator != null) {
                if (marqueeProgress != null && distance == marqueeDistance && fallbackMarqueeAnimator.isStarted()) return;
                saveMarqueePosition();
                fallbackMarqueeAnimator.cancel();
                if (BuildConfig.DEBUG) debug("OS3 marquee viewport distance=" + marqueeDistance + "->" + distance);
            }
            marqueeDistance = distance;
            fallbackMarqueeAnimator = settingsSource.get().marqueeBounce
                    ? ValueAnimator.ofInt(0, distance, 0)
                    : ValueAnimator.ofInt(0, distance);
            fallbackMarqueeAnimator.setDuration(FocusMarqueeProgress.duration(distance));
            fallbackMarqueeAnimator.setInterpolator(new LinearInterpolator());
            fallbackMarqueeAnimator.setRepeatCount(ValueAnimator.INFINITE);
            fallbackMarqueeAnimator.addUpdateListener(animation -> {
                if (animation == fallbackMarqueeAnimator && activeMarqueeText == textView
                        && textView.getVisibility() == View.VISIBLE) {
                    scrollText(textView, (Integer) animation.getAnimatedValue());
                }
            });
            if (marqueeProgress != null) fallbackMarqueeAnimator.setCurrentFraction(marqueeProgress.fraction(distance));
            fallbackMarqueeAnimator.start();
            FocusHookDiagnostics.log("started fallback focus marquee textWidth=" + textWidth
                    + " availableWidth=" + availableWidth + " distance=" + distance);
        } catch (Throwable t) {
            error("startFallbackMarquee", t);
        }
    }

    void hookFocusedTextMarquee(ClassLoader classLoader, HookInstaller hookInstaller) {
        try {
            Class<?> textClass = FocusReflection.findClass(
                    "com.android.systemui.statusbar.widget.FocusedTextView",
                    classLoader);
            hookInstaller.allMethods(textClass, "startMarqueeLocal", new FocusHookCallback() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    // The OEM method copies its private marqueeLimit into
                    // TextView immediately before starting the animator.
                    FocusReflection.setIntField(param.thisObject,
                            "marqueeLimit", MARQUEE_REPEAT_LIMIT);
                }
            });
            FocusHookDiagnostics.log("hooked FocusedTextView.startMarqueeLocal repeatLimit="
                    + MARQUEE_REPEAT_LIMIT);
        } catch (Throwable t) {
            error("hookFocusedTextMarquee", t);
        }
    }

    void scheduleNativeMarquee(Object promptView, FocusData data) {
        // 同一控制器的另一栏只跟随滚动，不能从 setData / RemoteViews 回调夺走动画所有权。
        Object controller = fieldOrNull(promptView, "mController");
        Object owner = fieldOrNull(controller, "mView");
        if (owner instanceof View && promptView instanceof View
                && OS3StatusBarPair.isPeer((View) owner, (View) promptView, controller)) return;
        synchronized (stateLock) {
            try {
                Object value = FocusReflection.getObjectField(promptView, "mContentText");
                if (!(value instanceof TextView) || data == null || expiry.isFocusDisplayExpired(data)) {
                    cancelCurrentMarquee();
                    return;
                }
                final TextView textView = (TextView) value;
                TextSource source = textSource.apply(promptView);
                HookSettings settings = settingsSource.get();
                FocusMarqueeProgress old = settings.marqueeUpdateOptimization
                        && (activeMarqueeText == textView || pendingMarqueeText == textView)
                        ? marqueeProgress : null;
                long now = SystemClock.uptimeMillis();
                long postTime = expiry.displayGeneration(data);
                // 关闭后沿用 0.67.0 每次重绑从零开始、重新等待启动延迟的方式。
                FocusMarqueeProgress next = !settings.marqueeUpdateOptimization ? null
                        : FocusMarqueeProgress.bind(old, data.key, postTime,
                        textView.getText().toString(), settings.marqueeBounce, settings.marqueeDelayMs,
                        source == TextSource.RULE, source != TextSource.NATIVE && rulesEnabled.getAsBoolean(), now);
                if (old != null && next == old) {
                    // 同一轮 setData 与 RemoteViews 回调可能连续到达，连首次等待也不能重计。
                    if (pendingMarqueeText == textView) return;
                    if (activeMarqueeText == textView && textView.isAttachedToWindow()
                            && (fallbackMarqueeAnimator == null || fallbackMarqueeAnimator.isStarted())) {
                        if (!textView.isLayoutRequested()) refreshMarqueeViewport(textView);
                        return;
                    }
                }
                saveMarqueePosition();
                clearPendingMarqueeLocked();
                final long generation = ++marqueeGeneration;
                clearActiveMarqueeOwnerLocked();
                marqueeProgress = next;
                scrollText(textView, next == null ? 0 : Math.round(next.position(Integer.MAX_VALUE)));
                if (BuildConfig.DEBUG && next != null) {
                    String reason = old == null ? "target" : !old.matches(data.key, postTime)
                            ? "generation" : "text-or-settings";
                    if (diagnostics.firstDiagnosis("marquee|" + data.key + "|" + postTime + "|" + reason)) {
                        debug("OS3 marquee bind reason=" + reason + " key=" + data.key);
                    }
                }
                pendingMarqueeText = textView;
                pendingMarqueeRunnable = new Runnable() {
                    private int attempts;

                    @Override public void run() {
                        synchronized (stateLock) {
                            if (generation != marqueeGeneration || pendingMarqueeText != textView) return;
                        }
                        if (!textView.isAttachedToWindow()) {
                            waitForMarqueeAttach(textView, generation, this);
                            return;
                        }
                        // 等待期间 ROM 可能复用提示视图。过期或换代时只能撤销本次动画。
                        FocusData bound = inspectBean.apply(fieldOrNull(promptView, "mData"));
                        if (bound == null || expiry.isFocusDisplayExpired(bound)
                                || (next != null && next.postTime > 0 && !next.matches(bound.key, expiry.displayGeneration(bound)))
                                || fieldOrNull(promptView, "mContentText") != textView) {
                            cancelCurrentMarquee();
                            return;
                        }
                        attempts++;
                        if (textView.getText() == null || textView.getText().length() == 0) {
                            if (attempts < 3) {
                                textView.postDelayed(this, 100L);
                            } else {
                                finishPendingMarquee(textView, generation);
                            }
                            return;
                        }
                        boolean ready = startNativeMarquee(textView, attempts);
                        // Wait briefly when RemoteViews has supplied text but the
                        // final one-line layout or Marquee instance is not ready yet.
                        if (!ready && attempts < 3) {
                            textView.postDelayed(this, 100L);
                            return;
                        }
                        // Compatibility mode adds one retry for ROMs that reset
                        // marquee state immediately after the first native start.
                        if (settingsSource.get().compatRetry && attempts < 2) {
                            textView.postDelayed(this, 150L);
                            return;
                        }
                        finishPendingMarquee(textView, generation);
                    }
                };
                long delay = next == null ? settings.marqueeDelayMs : next.remainingDelay(now);
                boolean posted = next == null ? textView.postDelayed(pendingMarqueeRunnable, delay)
                        : handler.get().postDelayed(pendingMarqueeRunnable, delay);
                if (!posted) {
                    cancelCurrentMarquee();
                    FocusHookDiagnostics.log("OS3 marquee scheduling rejected; showing static text");
                    return;
                }
                FocusHookDiagnostics.log("scheduled native focus marquee delayMs=" + delay);
            } catch (Throwable t) {
                cancelCurrentMarquee();
                error("scheduleNativeMarquee", t);
            }
        }
    }

    void cancelCurrentMarquee() {
        synchronized (stateLock) {
            marqueeProgress = null;
            clearPendingMarqueeLocked();
            marqueeGeneration++;
            clearActiveMarqueeOwnerLocked();
        }
    }

    private void waitForMarqueeAttach(final TextView textView,
                                                    final long generation,
                                                    final Runnable startRunnable) {
        synchronized (stateLock) {
            if (generation != marqueeGeneration || pendingMarqueeText != textView
                    || pendingMarqueeAttachListener != null) return;
            pendingMarqueeAttachListener = new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View view) {
                    synchronized (stateLock) {
                        if (generation != marqueeGeneration || pendingMarqueeText != textView) return;
                        clearMarqueeAttachWaitLocked();
                    }
                    if (!handler.get().post(startRunnable)) {
                        finishPendingMarquee(textView, generation);
                        FocusHookDiagnostics.log("OS3 marquee attach resume rejected; showing static text");
                    }
                }

                @Override public void onViewDetachedFromWindow(View view) {
                }
            };
            pendingMarqueeAttachTimeout = () -> {
                synchronized (stateLock) {
                    if (generation != marqueeGeneration || pendingMarqueeText != textView) return;
                    cancelCurrentMarquee();
                }
                FocusHookDiagnostics.log("focus marquee attach wait timed out");
            };
            textView.addOnAttachStateChangeListener(pendingMarqueeAttachListener);
            if (!handler.get().postDelayed(pendingMarqueeAttachTimeout, MARQUEE_ATTACH_TIMEOUT_MS)) {
                cancelCurrentMarquee();
                FocusHookDiagnostics.log("OS3 marquee attach timeout rejected; showing static text");
                return;
            }
            FocusHookDiagnostics.log("waiting for focus text attach before marquee");
        }
    }

    private void finishPendingMarquee(TextView textView, long generation) {
        synchronized (stateLock) {
            if (generation != marqueeGeneration || pendingMarqueeText != textView) return;
            clearMarqueeAttachWaitLocked();
            pendingMarqueeText = null;
            pendingMarqueeRunnable = null;
            if (activeMarqueeText == null) marqueeProgress = null;
        }
    }

    private void clearPendingMarqueeLocked() {
        if (pendingMarqueeText != null && pendingMarqueeRunnable != null) {
            pendingMarqueeText.removeCallbacks(pendingMarqueeRunnable);
            handler.get().removeCallbacks(pendingMarqueeRunnable);
        }
        clearMarqueeAttachWaitLocked();
        pendingMarqueeText = null;
        pendingMarqueeRunnable = null;
    }

    private void clearMarqueeAttachWaitLocked() {
        if (pendingMarqueeText != null && pendingMarqueeAttachListener != null) {
            pendingMarqueeText.removeOnAttachStateChangeListener(pendingMarqueeAttachListener);
        }
        if (pendingMarqueeAttachTimeout != null) {
            handler.get().removeCallbacks(pendingMarqueeAttachTimeout);
        }
        pendingMarqueeAttachListener = null;
        pendingMarqueeAttachTimeout = null;
    }
}
