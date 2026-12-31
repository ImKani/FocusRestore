/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.content.Context;
import android.os.Handler;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import io.github.imkani.focusrestore.FocusIconResolver.SelectedFocusIcon;
import io.github.imkani.focusrestore.IslandRuleTextCoordinator.IslandText;

import static io.github.imkani.focusrestore.FocusHookDiagnostics.debug;
import static io.github.imkani.focusrestore.FocusHookDiagnostics.error;
import static io.github.imkani.focusrestore.FocusHookDiagnostics.log;
import static io.github.imkani.focusrestore.DebugText.preview;
import static io.github.imkani.focusrestore.FocusIconResolver.isConstructedDevice;
import static io.github.imkani.focusrestore.FocusReflection.booleanFieldOr;
import static io.github.imkani.focusrestore.FocusReflection.fieldOrNull;

/** OS3 提示 View、RemoteViews、计时及文字绑定的所有者。 */
final class OS3PromptBinding {
    private final HookInstaller hookInstaller;
    private final OS3BeanBinding beans;
    private final HookSettingsCoordinator settingsCoordinator;
    private final FocusHookDiagnostics diagnostics;
    private final FocusIconResolver iconResolver;
    private final FocusExpiryCoordinator expiry;
    private final IslandRuleTextCoordinator rules;
    private final OS3MarqueeController marquee;
    private final Supplier<ClassLoader> loader;
    private final Supplier<Context> context;
    private final Supplier<Handler> handler;
    private final IntSupplier mode;
    private final Predicate<FocusData> shouldConvert;
    private final Predicate<String> isActiveMedia;
    private final Consumer<Object> layoutPrompt;
    private final Function<Object, FocusLongPressGesture> longPressGesture;
    private final Runnable displayCommit;
    private final Runnable refreshClock;

    OS3PromptBinding(HookInstaller hookInstaller, OS3BeanBinding beans, HookSettingsCoordinator settingsCoordinator,
            FocusHookDiagnostics diagnostics, FocusIconResolver iconResolver, FocusExpiryCoordinator expiry,
            IslandRuleTextCoordinator rules, OS3MarqueeController marquee,
            Supplier<ClassLoader> loader, Supplier<Context> context, Supplier<Handler> handler, IntSupplier mode,
            Predicate<FocusData> shouldConvert,
            Predicate<String> isActiveMedia, Consumer<Object> layoutPrompt,
            Function<Object, FocusLongPressGesture> longPressGesture, Runnable displayCommit, Runnable refreshClock) {
        this.hookInstaller = hookInstaller;
        this.beans = beans;
        this.settingsCoordinator = settingsCoordinator;
        this.diagnostics = diagnostics;
        this.iconResolver = iconResolver;
        this.expiry = expiry;
        this.rules = rules;
        this.marquee = marquee;
        this.loader = loader;
        this.context = context;
        this.handler = handler;
        this.mode = mode;
        this.shouldConvert = shouldConvert;
        this.isActiveMedia = isActiveMedia;
        this.layoutPrompt = layoutPrompt;
        this.longPressGesture = longPressGesture;
        this.displayCommit = displayCommit;
        this.refreshClock = refreshClock;
    }

    void installDivider() {
        if (os3FocusDivider == null) {
            os3FocusDivider = new OS3FocusDivider(settingsCoordinator::current, FocusHookDiagnostics::error);
            os3FocusDivider.install(loader.get());
        }
    }

    boolean hasClockTimer(Object prompt) { return clockTimerBindings.containsKey(prompt); }

    void restoreInactiveClockTimers() {
        for (OS3ClockTimerBinding binding : new ArrayList<>(clockTimerBindings.values())) {
            View prompt = binding.promptRef.get();
            if (!binding.isCurrent() && prompt != null) {
                // 关闭转换/移出白名单后交回 ROM，不能只停 tick 却留下最后一秒。
                Object bean = fieldOrNull(prompt, "mData");
                Method setData = findPromptSetDataMethod();
                if (setData == null) {
                    error("OS3 clock timer settings restore setData=missing", null);
                    continue;
                }
                try { setData.invoke(prompt, bean, false); }
                catch (Throwable failure) { error("OS3 clock timer settings restore", failure); }
            }
        }
    }

    void closeRemovedClockTimers(String key, StatusBarNotification removed) {
        for (OS3ClockTimerBinding binding : new ArrayList<>(clockTimerBindings.values())) {
            if (binding.key.equals(key) && (removed == null || binding.postTime <= removed.getPostTime())) {
                binding.close();
            }
        }
    }

    boolean isVisibleFocusRegion(float x, float y, int displayId) {
        synchronized (os3PromptViews) {
            for (View prompt : os3PromptViews) {
                if (prompt == null || fieldOrNull(prompt, "mData") == null) continue;
                Object content = fieldOrNull(prompt, "mContent");
                Object icon = fieldOrNull(prompt, "mIcon");
                if ((content instanceof View && FocusScrollToTopGuard.containsVisible((View) content, x, y, displayId))
                        || (icon instanceof View && FocusScrollToTopGuard.containsVisible((View) icon, x, y, displayId))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Island text most recently applied to each prompt view. {@code updateRemoteViews} runs on every
     * layout pass (the marquee animation alone causes many), so this lets a repeat pass skip both the
     * payload re-parse and the redundant view writes.
     */
    private final Map<Object, AppliedIslandText> appliedIslandTexts = new WeakHashMap<>();

    private final Map<View, CharSequence> originalPromptDescriptions = new WeakHashMap<>();

    private final Map<View, CharSequence> writtenPromptDescriptions = new WeakHashMap<>();

    /** UI 线程拥有；值只弱引用视图，避免 WeakHashMap 的值反向保活键。 */
    private final Map<Object, OS3ClockTimerBinding> clockTimerBindings = new WeakHashMap<>();

    private static final String[] REMOTE_VIEWS_CONTAINER_FIELDS = {
            "mRemoteView", "mRemoteViews", "mRemoteViewContainer",
            "mContentRemoteView", "mContentRemoteViews", "mCustomViewContainer"
    };

    private OS3FocusDivider os3FocusDivider;

    private final Set<View> os3PromptViews = Collections.newSetFromMap(new WeakHashMap<>());
    private final OS3StatusBarPair statusBars = new OS3StatusBarPair();
    private Method pairSetData;

    boolean hasMultiplePrompts() {
        synchronized (os3PromptViews) { return os3PromptViews.size() > 1; }
    }

    void syncStatusBars(Object controller, View source, FocusData selected, Object live) {
        try {
            for (View target : promptViewsSnapshot()) {
                if (target == source || target == null || !target.isAttachedToWindow()) continue;
                if (pairSetData == null) pairSetData = findPromptSetDataMethod();
                statusBars.update(source, target, controller, selected, live, pairSetData, marquee);
            }
        } catch (Throwable failure) { error("OS3 status bar pair lookup; keep native owner", failure); }
    }

    OS3MarqueeController.TextSource marqueeTextSource(Object prompt) {
        AppliedIslandText applied;
        synchronized (appliedIslandTexts) { applied = appliedIslandTexts.get(prompt); }
        if (applied == null) return OS3MarqueeController.TextSource.NATIVE;
        return applied.fromRule ? OS3MarqueeController.TextSource.RULE : OS3MarqueeController.TextSource.CONVERTED;
    }

    private final Map<View, Integer> remoteViewsHiddenPrompts =
            Collections.synchronizedMap(new WeakHashMap<>());

    // 只有主线程读写。子视图反向引用父视图，保存强引用会让弱键失效。
    private final Map<View, HiddenContainers<View>> remoteViewsHiddenContainers = new WeakHashMap<>();

    static final class HiddenContainers<T> {
        final Map<T, Integer> original = new WeakHashMap<>();
        final String key;
        final boolean fallback;
        private WeakReference<T> text;
        private int textVisibility;

        HiddenContainers(String key, boolean fallback) {
            this.key = key;
            this.fallback = fallback;
        }

        void remember(T target, int current) {
            // updateRemoteViews、setData 和规则回写可能连续隐藏同一容器。
            // 模块写入的 GONE 不覆盖先前值，ROM 重新设置的显隐仍优先。
            if (current != View.GONE || !original.containsKey(target)) original.put(target, current);
        }

        void rememberText(T target, int current) {
            if (text == null || text.get() != target || current != View.VISIBLE) {
                text = new WeakReference<>(target);
                textVisibility = current;
            }
        }

        Integer restoreText(T target, int current) {
            return text != null && text.get() == target && current == View.VISIBLE ? textVisibility : null;
        }

        Integer restoreContainer(T target, int current) {
            return current == View.GONE ? original.get(target) : null;
        }
    }

    /**
     * 来源：作者授权 OS3 SystemUI 16.03.251211.r / 202501210，MT APK MCP。
     * FocusedNotifPromptView.setIconDrawable(Z) 读 mData 与 mIcon；onDarkChanged 保存
     * mTintColor/mIsLight，调色板回调按 mUseTint 选 mTintColor 或 mLightColor/mDarkColor。
     * 接口来自小米及 Android 上游；ROM 私有许可未确认。
     */
    void hookOS3DeviceIconTint() {
        try {
            Class<?> prompt = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptView", loader.get());
            for (String method : new String[]{"onFinishInflate", "onAttachedToWindow", "setData",
                    "setIconDrawable", "onDarkChanged", "onLightDarkTintChanged"}) {
                hookInstaller.allMethods(prompt, method, new FocusHookCallback() {
                    @Override protected void beforeHookedMethod(MethodHookParam param) {
                        if ("setIconDrawable".equals(method)) statusBars.isolateIcons(param.thisObject);
                    }

                    @Override protected void afterHookedMethod(MethodHookParam param) {
                        if (!param.hasThrowable()) {
                            applyOS3IconSize(param.thisObject);
                            applyOS3DividerAppearance(param.thisObject);
                            applyOS3DeviceIconTint(param.thisObject);
                        }
                    }
                });
            }
            Class<?> controller = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptController", loader.get());
            // OS3 updateFromConfigChanged最后重新写mIconWidth，setIconDrawable的after尚早于这次覆盖。
            hookInstaller.allMethods(controller, "updateFromConfigChanged", new FocusHookCallback() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable()) return;
                    Object view = fieldOrNull(param.thisObject, "mView");
                    if (view == null) return;
                    applyOS3IconSize(view);
                    applyOS3DividerAppearance(view);
                    Object bean = fieldOrNull(view, "mData");
                    if (bean != null) {
                        try {
                            beans.patchBean(bean, "OS3 configuration icon refresh");
                            FocusReflection.callMethod(view, "setIconDrawable",
                                    booleanFieldOr(view, "mIsLight", true));
                        } catch (Throwable failure) { error("OS3 configuration icon refresh", failure); }
                    }
                }
            });
        } catch (Throwable failure) { error("hook OS3 device icon tint", failure); }
    }

    void applyOS3DividerAppearance(Object prompt) {
        if (os3FocusDivider != null && prompt instanceof View) os3FocusDivider.apply((View) prompt);
    }

    void applyOS3IconSize(Object prompt) {
        try {
            // 原生mContent为mIcon后的兄弟容器，已核实marginStart引用focused_notif_content_start。
            // 只改容器外侧间距，不扫描或修改通知RemoteViews内部的图标/文字布局。
            Object content = fieldOrNull(prompt, "mContent");
            if (content instanceof View) {
                View view = (View) content;
                ViewGroup.LayoutParams raw = view.getLayoutParams();
                if (raw instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) raw;
                    int gap = FocusSystemDimensions.iconTextGapPx(view.getContext(),
                            settingsCoordinator.current().focusIconTextGapDp, FocusRestoreSettings.HOOK_MODE_OS3);
                    if (margins.getMarginStart() != gap) {
                        margins.setMarginStart(gap);
                        view.setLayoutParams(margins);
                        FocusReflection.callMethod(prompt, "setNeedUpdateRect", true);
                    }
                }
            }
            Object image = fieldOrNull(prompt, "mIcon");
            if (!(image instanceof View)) return;
            View icon = (View) image;
            ViewGroup.LayoutParams params = icon.getLayoutParams();
            if (params == null) return;
            int size = FocusIconStyler.statusBarSizePx(icon.getContext(), settingsCoordinator.current().focusIconSizeDp);
            // 来源：OS3 ROM updateIconRect按mIconWidth修正水平矩形；Controller配置更新会重置它。
            // 控件、像素与定位字段同步，不扫描通知RemoteViews内部图标。
            boolean changed = params.width != size || params.height != size;
            if (changed) {
                params.width = size;
                params.height = size;
                icon.setLayoutParams(params);
            }
            Object width = fieldOrNull(prompt, "mIconWidth");
            if (width instanceof Integer && (Integer) width != size) {
                FocusReflection.setIntField(prompt, "mIconWidth", size);
                changed = true;
            }
            // 布局完成后由ROM自己的定位链重读实际矩形，避免立即读取旧View尺寸。
            if (changed) FocusReflection.callMethod(prompt, "setNeedUpdateRect", true);
        } catch (Throwable failure) { error("OS3 focus icon size", failure); }
    }

    void applyOS3DeviceIconTint(Object prompt) {
        FocusData data = beans.inspectBean(fieldOrNull(prompt, "mData"));
        if (data == null || !isConstructedDevice(data.notification) || data.contentRv != null) return;
        Object image = fieldOrNull(prompt, "mIcon");
        if (!(image instanceof android.widget.ImageView) || !(prompt instanceof View)) return;
        SelectedFocusIcon selected = iconResolver.selectFocusIcon(data.notification, data.islandParam, data.packageName,
                data.sbn, true);
        if (!booleanFieldOr(prompt, "mIsLight", true)) {
            selected = iconResolver.selectDarkFocusIcon(data.notification, data.islandParam, selected);
        }
        if (selected == null) return;
        boolean useTint = booleanFieldOr(prompt, "mUseTint", true);
        String colorField = useTint ? "mTintColor"
                : booleanFieldOr(prompt, "mIsLight", true) ? "mLightColor" : "mDarkColor";
        Object color = fieldOrNull(prompt, colorField);
        if (!(color instanceof Integer)) return;
        try {
            // 每次从通知原图重绘，关闭开关立即恢复原色，不叠加之前的着色结果。
            Context iconContext = ((View) prompt).getContext();
            FocusIconStyler.Result styled = FocusIconStyler.loadAtSize(iconContext, selected.icon,
                    false, settingsCoordinator.current().tintDeviceIcon, (Integer) color,
                    FocusIconStyler.statusBarSizePx(iconContext, settingsCoordinator.current().focusIconSizeDp));
            if (styled != null) ((android.widget.ImageView) image).setImageDrawable(styled.drawable);
        } catch (Throwable failure) { error("OS3 device icon tint key=" + data.key, failure); }
    }

    void hookPromptViewSetData() {
        try {
            Class<?> view = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptView",
                    loader.get());
            Class<?> bean = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptController$FocusedNotifBean",
                    loader.get());

            hookInstaller.exact(view, "setData", bean, boolean.class,
                    new FocusHookCallback() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Object bean = param.args[0];
                            // null、换通知、暂停/恢复及同 key 新代次都先撤销旧 tick，防止复用视图串写。
                            stopClockTimer(param.thisObject);
                            releasePromptDescription((View) param.thisObject);
                            synchronized (appliedIslandTexts) { appliedIslandTexts.remove(param.thisObject); }
                            FocusLongPressGesture gesture = longPressGesture.apply(param.thisObject);
                            if (gesture != null) {
                                FocusData previous = beans.inspectBean(fieldOrNull(param.thisObject, "mData"));
                                FocusData next = beans.inspectBean(bean);
                                if (previous == null || next == null
                                        || !TextUtils.equals(previous.key, next.key)) gesture.invalidateTarget();
                            }
                            // 补绑只消费控制器已处理的 bean，不重复选图或申请异步规则。
                            if (!statusBars.writing(param.thisObject)) beans.patchBean(bean, "before setData");
                            // The application's own RemoteViews are hidden on this prompt view when
                            // this module writes its own text, and the ROM only ever puts them back
                            // through updateRemoteViews — which it does not call for a notification
                            // that carries no miui.focus.rv. The prompt view is reused across
                            // notifications, so a container left GONE for an earlier notification
                            // would blank the pill of any later one this module does not manage.
                            if (!beans.converted(bean)) {
                                String reverted = restoreRemoteViewsPrompt(param.thisObject);
                                if (reverted != null) {
                                    debug("setData reverted a leaked RemoteViews hide " + reverted);
                                }
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.hasThrowable()) {
                                error("setData original", param.getThrowable());
                                return;
                            }
                            if (param.thisObject instanceof View) {
                                synchronized (os3PromptViews) { os3PromptViews.add((View) param.thisObject); }
                                View displayView = (View) param.thisObject;
                                if (FocusReflection.getAdditionalInstanceField(displayView, "focusRestoreDisplayLayout") == null) {
                                    View.OnLayoutChangeListener listener = (v,l,t,r,b,ol,ot,or,ob) -> displayCommit.run();
                                    displayView.addOnLayoutChangeListener(listener);
                                    FocusReflection.setAdditionalInstanceField(displayView, "focusRestoreDisplayLayout", listener);
                                }
                            }
                            Object bound = fieldOrNull(param.thisObject, "mData");
                            Object writer = param.args[0];
                            beans.linkPromptCopy(bound, writer);
                            FocusData data = beans.inspectBean(bound);
                            FocusHookDiagnostics.log("after setData "
                                    + (data == null ? "bean=null" : data.summary()));
                            settingsCoordinator.reloadSettings(false);
                            layoutPrompt.accept(param.thisObject);
                            // A focus notification that carries no miui.focus.rv of its own never
                            // reaches updateRemoteViews, so this is the only point at which its pill
                            // can be given the parsed island text; without it the pill shows whatever
                            // the ROM derived from a notification whose text lives in the payload.
                            // Idempotent: preferConvertedIslandText reuses the text already applied
                            // to this view and only touches the view tree when that text changes.
                            preferConvertedIslandText(param.thisObject, data);
                            preferMediaText(param.thisObject, data);
                            if (statusBars.writing(param.thisObject)) return;
                            if (!clockTimerBindings.containsKey(param.thisObject)) {
                                marquee.scheduleNativeMarquee(param.thisObject, data);
                            }
                            // 同为 showing=true 时 ROM 不再通知显隐变化；等 setData 调用链结束读当前 bean。
                            refreshClock.run();
                            displayCommit.run();
                        }
                    });
        } catch (Throwable t) {
            error("hookPromptViewSetData", t);
        }
    }

    /**
     * 把设备通知焦点通知的提示内容写进提示视图，绕开 ROM 那次不会生效的交接。
     *
     * <p>0.25.6 真机（`log/focus-restore.0.25.6.log`）里，静音 / 勿扰关闭 / 充电事件的提示文字视图
     * 在 t0、t1 两次现场 dump 中都是空的，而勿扰开启那次有文字，区别就在提示视图有没有拿到 bean：
     * ROM 的 {@code FocusedNotifPromptController.update(int)} 先按它自己当时的 {@code mShouldShow}
     * 算出"提示不用变化"并走早退分支，于是这次询问携带的 bean 永远不会经由
     * {@code notifyNotifBeanChanged} 落到视图上；同一轮里的 {@code setData(null)} 又把
     * {@code FocusedTextView} 清空，界面上只剩模块按自身状态画的分隔竖线。模块的放行发生在这次
     * 计算之后，补不回那次交接，所以在这里自己写一次。
     *
     * <p>写入分两层，缺一不可：
     * <ol>
     *   <li>把 bean 交给视图（{@code setData}）：视图自己记录的 {@code mData} 随之正确，之后的
     *       布局／点击路径读到的都是这条设备通知；</li>
     *   <li>直接把文字写进 {@code mContentText}：{@code setData} 内部是否真的把文字落到视图上，
     *       取决于它自己的 {@code shouldUpdate} 与动画时间窗（`mLastAnimationTime` 的 5036ms 判定）；
     *       0.25.7 首版只做第 1 层时，真机上写入落在提示动画之后，文字要到 0.3s 之后才出现，
     *       那一瞬间仍然只看得见分隔竖线。直接写一次就没有这个窗口。</li>
     * </ol>
     *
     * <p>只处理模块构造的、自身不带 RemoteViews 的提示文字；ROM 的原生 RemoteViews 渲染优先，
     * 不参与这条通路。
     */
    void applyConstructedDevicePrompt(Object beanInstance, FocusData data) {
        if (beanInstance == null) return;
        // 文字取自已解析好的 FocusData，而不是在这里重读 bean 字段：0.26.1 真机证明，
        // 这里一旦传错对象（当时把给 findAndHookMethod 用的 Class 当 bean 传了进来），
        // 重读字段会静默拿到 null，而 FocusData 是 shouldShow 那一步已经解析好的结果。
        String text = data == null ? null : data.content;
        Object contentRv = fieldOrNull(beanInstance, "contentRemoteViews");
        if (!DeviceFocusPromptPolicy.shouldApplyToPromptView(
                contentRv != null, !TextUtils.isEmpty(text), settingsCoordinator.current().islandCompat)) {
            return;
        }
        Method setData = findPromptSetDataMethod();
        if (setData == null) {
            error("applyConstructedDevicePrompt setData=missing", null);
            return;
        }
        for (View promptView : promptViewsSnapshot()) {
            try {
                // 直接反射调用，不用 FocusReflection.callMethod：后者会把 boolean 装箱成 Boolean，
                // 于是去找 setData(FocusedNotifBean, Boolean) 而永远找不到真正的方法
                //（0.26.0 真机：NoSuchMethodError ...#setData[class java.lang.Class, class java.lang.Boolean]）。
                setData.invoke(promptView, beanInstance, false);
                writePromptText(promptView, text);
                showPromptContentIfHidden(promptView);
            } catch (Throwable t) {
                error("applyConstructedDevicePrompt setData", t);
            }
        }
    }

    /**
     * 保证提示文字与内容容器都可见。只改这两处，提示整体的显示／动画仍由 ROM 决定，避免和它的
     * 动画状态机打架；容器沿用 ROM 自己的 {@code showImmediately}。
     */
    void writePromptText(View promptView, String text) {
        Object content = fieldOrNull(promptView, "mContentText");
        if (!(content instanceof TextView)) return;
        TextView textView = (TextView) content;
        CharSequence display = settingsCoordinator.current().islandRichText
                ? FocusRichText.apply(text) : text;
        if (!FocusRichText.displays(textView.getText(), display)) textView.setText(display);
        if (textView.getVisibility() != View.VISIBLE) textView.setVisibility(View.VISIBLE);
    }

    /**
     * 提示视图的 {@code setData(FocusedNotifBean, boolean)}。
     *
     * <p>按名字 + 形参个数在类层次里查找，不用 {@code FocusReflection.callMethod}：后者拿装箱后的
     * {@code Boolean} 去匹配形参类型，找不到 {@code boolean} 版本，会抛
     * {@code NoSuchMethodError: …#setData[class java.lang.Class, class java.lang.Boolean]}
     * （0.26.0 真机日志）。按个数取到的唯一匹配就是它，再反射调用即可正常传基本类型。
     */
    Method findPromptSetDataMethod() {
        try {
            Class<?> owner = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptView", loader.get());
            for (Class<?> type = owner; type != null && type != Object.class;
                 type = type.getSuperclass()) {
                for (Method method : type.getDeclaredMethods()) {
                    if ("setData".equals(method.getName())
                            && method.getParameterTypes().length == 2) {
                        method.setAccessible(true);
                        return method;
                    }
                }
            }
        } catch (Throwable t) {
            error("findPromptSetDataMethod", t);
        }
        return null;
    }

    /** 提示视图实例的快照；注册表由 {@code setData} 的 after-hook 维护，读取时先复制避免并发修改。 */
    List<View> promptViewsSnapshot() {
        synchronized (os3PromptViews) {
            return new ArrayList<>(os3PromptViews);
        }
    }

    /**
     * 兜住 ROM 早退时连可见性也没动的情况：提示整体可见、但内容容器仍停在 hideImmediately 留下的
     * 不可见状态时，用 ROM 自己的显示方法补一次，避免"文字有了却仍然看不见"。
     */
    void showPromptContentIfHidden(View promptView) {
        Object content = fieldOrNull(promptView, "mContent");
        if (!(content instanceof View)) return;
        View contentView = (View) content;
        if (contentView.getVisibility() == View.VISIBLE) return;
        Class<?> controller = FocusReflection.findClass(
                "com.android.systemui.statusbar.phone.FocusedNotifPromptController", loader.get());
        if (controller == null) return;
        try {
            FocusReflection.callStaticMethod(controller, "showImmediately", contentView);
        } catch (Throwable t) {
            error("applyConstructedDevicePrompt showImmediately", t);
        }
    }

    void hookRemoteViewsErrors() {
        try {
            Class<?> view = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.FocusedNotifPromptView",
                    loader.get());
            hookInstaller.allMethods(view, "updateRemoteViews", new FocusHookCallback() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    restoreRemoteViewsPrompt(param.thisObject);
                    Object bean = fieldOrNull(param.thisObject, "mData");
                    FocusData data = beans.inspectBean(bean);
                    FocusHookDiagnostics.log("updateRemoteViews begin " + (data == null ? "bean=null" : data.summary()));
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable()) {
                        stopClockTimer(param.thisObject);
                        Throwable failure = param.getThrowable();
                        error("updateRemoteViews throwable", failure);
                        Object bean = fieldOrNull(param.thisObject, "mData");
                        FocusData data = beans.inspectBean(bean);
                        // The module's own parse is the better fallback: the notification's content
                        // text is frequently empty on a focus notification whose wording lives in the
                        // RemoteViews that just failed, and the app's own layout has already been
                        // hidden by this point, so an empty fallback leaves an empty pill.
                        String fallback = parsedIslandText(data);
                        if (TextUtils.isEmpty(fallback) && data != null) fallback = data.content;
                        if (TextUtils.isEmpty(fallback) && data != null) fallback = data.ticker;
                        CharSequence display = settingsCoordinator.current().islandRichText
                                ? FocusRichText.apply(fallback) : fallback;
                        RemoteViewsFailurePolicy.Action action = RemoteViewsFailurePolicy.decide(
                                failure, !TextUtils.isEmpty(fallback));
                        if (action == RemoteViewsFailurePolicy.Action.RETHROW) return;
                        param.setResult(null);
                        Object content = fieldOrNull(param.thisObject, "mContentText");
                        RemoteViewsFailurePolicy.Action appliedAction = action;
                        if (action == RemoteViewsFailurePolicy.Action.TEXT_FALLBACK
                                && content instanceof TextView) {
                            TextView textView = (TextView) content;
                            restoreRemoteViewsPrompt(param.thisObject);
                            hideKnownRemoteViewsContainers(param.thisObject, textView,
                                    data == null ? null : data.key, true);
                            if (!FocusRichText.displays(textView.getText(), display)) {
                                textView.setText(display);
                            }
                            textView.setVisibility(View.VISIBLE);
                            marquee.scheduleNativeMarquee(param.thisObject, data);
                        } else {
                            appliedAction = RemoteViewsFailurePolicy.Action.DROP_CURRENT;
                            if (content instanceof TextView) ((TextView) content).setText(null);
                            hideRemoteViewsPrompt(param.thisObject);
                            marquee.cancelCurrentMarquee();
                        }
                        FocusHookDiagnostics.log("updateRemoteViews recovered action=" + appliedAction
                                + " key=" + (data == null ? null : data.key));
                    } else {
                        restoreRemoteViewsPrompt(param.thisObject);
                        FocusData data = beans.inspectBean(fieldOrNull(param.thisObject, "mData"));
                        // The pill hosts the notification's own RemoteViews next to a text view. For a
                        // converted island notification those RemoteViews show the application's own
                        // wording and cover the text this module produced, so the parsed content was
                        // never visible on the status bar. Prefer our text when we have it.
                        if (!preferConvertedIslandText(param.thisObject, data)) {
                            marquee.scheduleNativeMarquee(param.thisObject, data);
                        }
                        logPillTextState(param.thisObject, data);
                        FocusHookDiagnostics.log("updateRemoteViews end");
                    }
                }
            });
        } catch (Throwable t) {
            error("hookRemoteViewsErrors", t);
        }
    }

    /**
     * Shows the text this module parsed out of the island payload instead of the notification's own
     * RemoteViews. Only the known RemoteViews container fields are hidden, so unrelated parts of the
     * pill keep the ROM's behaviour, and when no converted text exists this does nothing at all —
     * the ROM then renders its RemoteViews exactly as before.
     */
    boolean preferMediaText(Object promptObject, FocusData data) {
        if (!(promptObject instanceof View) || data == null || data.mediaContent == null
                || !settingsCoordinator.current().mediaFocusEnabled) return false;
        Object content = fieldOrNull(promptObject, "mContentText");
        if (!(content instanceof TextView)) return false;
        TextView text = (TextView) content;
        String value = data.mediaContent.assembleText(settingsCoordinator.current().mediaBriefDisplay,
                settingsCoordinator.current().mediaBriefFields, context.get());
        CharSequence display = settingsCoordinator.current().islandRichText
                ? FocusRichText.apply(value) : value;
        if (!FocusRichText.displays(text.getText(), display)) text.setText(display);
        text.setVisibility(View.VISIBLE);
        if (BuildConfig.DEBUG && diagnostics.firstDiagnosis("mediaText|" + data.key)) {
            debug("media text rendered key=" + data.key + " playing="
                    + data.mediaContent.playing);
        }
        return true;
    }

    private void releasePromptDescription(View prompt) {
        CharSequence written = writtenPromptDescriptions.remove(prompt);
        CharSequence original = originalPromptDescriptions.remove(prompt);
        if (written != null && TextUtils.equals(prompt.getContentDescription(), written)) {
            prompt.setContentDescription(original);
        }
    }

    private void bindPromptDescription(View prompt, CharSequence display) {
        CharSequence current = prompt.getContentDescription();
        // ROM 可能在两次重绘间更新描述；只恢复本模块最后一次写入前的值。
        if (!writtenPromptDescriptions.containsKey(prompt)
                || !TextUtils.equals(current, writtenPromptDescriptions.get(prompt))) {
            originalPromptDescriptions.put(prompt, current);
        }
        if (!TextUtils.equals(current, display)) prompt.setContentDescription(display);
        writtenPromptDescriptions.put(prompt, display);
    }

    private void releaseConvertedText(View prompt) {
        releasePromptDescription(prompt);
        stopClockTimer(prompt);
        synchronized (appliedIslandTexts) { appliedIslandTexts.remove(prompt); }
        HiddenContainers<View> hidden = remoteViewsHiddenContainers.get(prompt);
        // 关闭转换只撤回转换本身，应用布局加载失败的文字兜底仍由下次原生绑定接管。
        if (hidden != null && !hidden.fallback) restoreRemoteViewsPrompt(prompt);
    }

    boolean preferConvertedIslandText(Object promptObject, FocusData data) {
        if (!(promptObject instanceof View)) return false;
        if (data == null || !shouldConvert.test(data)) {
            releaseConvertedText((View) promptObject);
            return false;
        }
        Object content = fieldOrNull(promptObject, "mContentText");
        if (!(content instanceof TextView)) {
            releaseConvertedText((View) promptObject);
            return false;
        }
        TextView textView = (TextView) content;

        IslandText ruleText = rules.cachedIslandRuleText(data);
        IslandClockTimer timer = clockTimer(data);
        if (timer != null && handler.get() != null && data.sbn != null && ruleText == null) {
            releasePromptDescription((View) promptObject);
            hideKnownRemoteViewsContainers(promptObject, textView, data.key, false);
            textView.setVisibility(View.VISIBLE);
            OS3ClockTimerBinding binding = clockTimerBindings.get(promptObject);
            if (binding == null || !binding.matches(data, textView)) {
                stopClockTimer(promptObject);
                marquee.cancelCurrentMarquee();
                binding = new OS3ClockTimerBinding((View) promptObject, textView, data, timer);
                clockTimerBindings.put(promptObject, binding);
                binding.start();
                FocusHookDiagnostics.log("OS3 clock timer bound key=" + data.key + " type=" + timer.type
                        + " postTime=" + data.sbn.getPostTime() + " owner=status-bar-text");
            } else binding.ticker.render();
            return true;
        }
        stopClockTimer(promptObject);

        AppliedIslandText applied;
        synchronized (appliedIslandTexts) {
            applied = appliedIslandTexts.get(promptObject);
        }
        String text;
        String source = null;
        boolean reused = applied != null && applied.canReuse(data.content, ruleText == null ? null : ruleText.text);
        if (reused) {
            text = applied.raw;
        } else {
            // setData 的 mData 是浅拷贝。这里只消费结果，不能用视图副本替换已登记的写入者。
            IslandText parsed = ruleText != null ? ruleText : rules.extractIslandContent(data);
            if (parsed == null || TextUtils.isEmpty(parsed.text)) {
                releaseConvertedText((View) promptObject);
                return false;
            }
            text = parsed.text;
            source = parsed.source;
        }

        boolean rich = settingsCoordinator.current().islandRichText;
        boolean styleChanged = applied != null && applied.rich != rich;
        CharSequence display = reused && !styleChanged ? applied.rendered
                : rich ? FocusRichText.apply(text) : text;

        // updateRemoteViews runs for every layout pass and its before-hook restores the
        // notification's own RemoteViews each time, so the containers must be hidden again here. The
        // text and marquee only need attention when the converted text or its styling changed,
        // otherwise a marquee-driven layout pass would rewrite the view tree and log on every frame.
        hideKnownRemoteViewsContainers(promptObject, textView, data.key, false);
        boolean wrote = false;
        if (!FocusRichText.displays(textView.getText(), display)) {
            textView.setText(display);
            wrote = true;
        }
        textView.setVisibility(View.VISIBLE);
        bindPromptDescription((View) promptObject, display);
        boolean changed = !reused;
        if (changed || styleChanged || wrote) {
            synchronized (appliedIslandTexts) {
                appliedIslandTexts.put(promptObject,
                        new AppliedIslandText(text, display, rich, ruleText != null));
            }
            marquee.scheduleNativeMarquee(promptObject, data);
        }
        if (changed) {
            FocusHookDiagnostics.log("updateRemoteViews prefers converted island text key=" + data.key
                    + " source=" + source + " text=" + preview(text));
        }
        return true;
    }

    /** 彩色字体开关变化后立即重写已显示的提示文字，不必等下一次通知更新。 */
    void refreshConvertedPromptTexts() {
        for (View prompt : promptViewsSnapshot()) {
            FocusData data = beans.inspectBean(fieldOrNull(prompt, "mData"));
            if (data != null) preferConvertedIslandText(prompt, data);
        }
    }

    private IslandClockTimer clockTimer(FocusData data) {
        return data == null ? null : IslandClockTimer.parse(data.packageName, data.islandParam);
    }

    boolean needsClockTimerFallback(FocusData data) {
        // 接口事实：作者提供的 SystemUI 16.03.251211.r，FocusUtils.showOnStatusBar，
        // 经只读 APK 样本核实要求 Focus 标记及 ticker/rvBar。
        // 版权所有者及私有接口许可未确认；此处仅独立补齐无状态栏内容的时钟资格。
        return mode.getAsInt() != FocusRestoreSettings.HOOK_MODE_OS4 && data != null
                && FocusPriorityPolicy.needsClockTimerFallback(clockTimer(data) != null,
                        data.hasBarRv, !TextUtils.isEmpty(data.ticker));
    }

    void stopClockTimer(Object prompt) {
        OS3ClockTimerBinding binding = clockTimerBindings.remove(prompt);
        if (binding != null) binding.close();
    }

    /** 独立维护状态栏 TextView；展开横幅仍使用 NativeFocusTimerSession。 */
    private final class OS3ClockTimerBinding implements View.OnAttachStateChangeListener,
            ViewTreeObserver.OnPreDrawListener, FocusTimerTicker.Target {
        final WeakReference<View> promptRef;
        final WeakReference<TextView> textRef;
        final WeakReference<Object> beanRef;
        final String key;
        final long postTime;
        final String payload;
        final FocusTimerTicker ticker;
        ViewTreeObserver observer;
        boolean closed;

        OS3ClockTimerBinding(View prompt, TextView text, FocusData data, IslandClockTimer timer) {
            promptRef = new WeakReference<>(prompt);
            textRef = new WeakReference<>(text);
            beanRef = new WeakReference<>(fieldOrNull(prompt, "mData"));
            key = data.key;
            postTime = data.sbn.getPostTime();
            payload = data.islandParam;
            ticker = new FocusTimerTicker(timer, new FocusTimerTicker.Scheduler() {
                @Override public long wallNow() { return System.currentTimeMillis(); }
                @Override public long elapsedNow() { return SystemClock.elapsedRealtime(); }
                @Override public void postDelayed(Runnable task, long delay) {
                    handler.get().postDelayed(task, delay);
                }
                @Override public void remove(Runnable task) { handler.get().removeCallbacks(task); }
            }, this);
        }

        boolean matches(FocusData data, TextView text) {
            return !closed && textRef.get() == text && key.equals(data.key)
                    && data.sbn != null && postTime == data.sbn.getPostTime()
                    && TextUtils.equals(payload, data.islandParam);
        }

        void start() {
            View prompt = promptRef.get();
            if (prompt == null) { close(); return; }
            prompt.addOnAttachStateChangeListener(this);
            ticker.render();
            if (!closed && prompt.isAttachedToWindow()) onViewAttachedToWindow(prompt);
        }

        @Override public boolean isCurrent() {
            View prompt = promptRef.get();
            Object bean = beanRef.get();
            FocusData data = prompt == null || bean == null || fieldOrNull(prompt, "mData") != bean
                    ? null : beans.inspectBean(bean);
            boolean valid = !closed && data != null && matches(data, textRef.get())
                    && textRef.get() != null && shouldConvert.test(data) && !expiry.isFocusDisplayExpired(data);
            if (!valid) close();
            return valid;
        }

        @Override public void show(String value) {
            TextView text = textRef.get();
            try {
                if (text != null && !TextUtils.equals(text.getText(), value)) text.setText(value);
            } catch (Throwable failure) {
                // ROM 视图写入失败后终止本代刷新，保留已有内容并记录具体通知。
                close();
                error("OS3 clock timer text update key=" + key, failure);
            }
        }

        @Override public void onViewAttachedToWindow(View view) {
            if (closed) return;
            removeObserver();
            observer = view.getViewTreeObserver();
            observer.addOnPreDrawListener(this);
            onPreDraw();
        }

        @Override public void onViewDetachedFromWindow(View view) {
            removeObserver();
            ticker.setVisible(false);
        }

        @Override public boolean onPreDraw() {
            View prompt = promptRef.get();
            TextView text = textRef.get();
            ticker.setVisible(prompt != null && text != null && prompt.isShown() && text.isShown());
            return true;
        }

        void removeObserver() {
            if (observer != null && observer.isAlive()) observer.removeOnPreDrawListener(this);
            observer = null;
        }

        void close() {
            if (closed) return;
            closed = true;
            ticker.close();
            removeObserver();
            View prompt = promptRef.get();
            if (prompt != null) {
                prompt.removeOnAttachStateChangeListener(this);
                if (clockTimerBindings.get(prompt) == this) clockTimerBindings.remove(prompt);
            }
        }
    }

    /** The island text this module parsed for the notification, or null when there is none to use. */
    private String parsedIslandText(FocusData data) {
        if (data == null || !shouldConvert.test(data)) return null;
        IslandText parsed = rules.displayIslandContent(data);
        return parsed == null || TextUtils.isEmpty(parsed.text) ? null : parsed.text;
    }

    /**
     * One line per notification reporting what the focus pill displays after this module's write.
     * Hiding the application's RemoteViews without knowing whether our own text landed would leave an
     * empty pill with no way to tell from the log which half happened, so the state is read back and
     * reported directly. Bounded to the first pass per key: {@code updateRemoteViews} runs for every
     * layout pass, and the value only changes when the text or the view does.
     */
    private void logPillTextState(Object promptObject, FocusData data) {
        if (!BuildConfig.DEBUG || data == null || !diagnostics.firstDiagnosis("pillText|" + data.key)) return;
        Object content = fieldOrNull(promptObject, "mContentText");
        boolean isTextView = content instanceof TextView;
        CharSequence shown = isTextView ? ((TextView) content).getText() : null;
        debug("pill text state key=" + data.key
                + " writeTarget=" + (isTextView ? "mContentText" : content == null ? "absent" : "not-a-textview")
                + " text=" + preview(shown == null ? null : shown.toString())
                + " textVisibility=" + visibilityName(content)
                + " promptVisibility=" + visibilityName(promptObject)
                + " attached=" + (promptObject instanceof View
                        && ((View) promptObject).isAttachedToWindow()));
    }

    private static String visibilityName(Object view) {
        if (!(view instanceof View)) return "-";
        switch (((View) view).getVisibility()) {
            case View.VISIBLE: return "VISIBLE";
            case View.INVISIBLE: return "INVISIBLE";
            case View.GONE: return "GONE";
            default: return "unexpected";
        }
    }

    private void hideRemoteViewsPrompt(Object promptObject) {
        if (!(promptObject instanceof View)) return;
        View prompt = (View) promptObject;
        synchronized (remoteViewsHiddenPrompts) {
            if (!remoteViewsHiddenPrompts.containsKey(prompt)) {
                remoteViewsHiddenPrompts.put(prompt, prompt.getVisibility());
            }
        }
        prompt.setVisibility(View.GONE);
    }

    /**
     * Reverts this module's own mutations on a prompt view. Returns null when there was nothing to
     * revert (the normal case) or a short description of what was reverted. The description is what
     * makes a leak observable: the normal result is "nothing", so anything else means an earlier
     * notification had left this reused view altered, and the named key says which one.
     */
    private String restoreRemoteViewsPrompt(Object promptObject) {
        if (!(promptObject instanceof View)) return null;
        View prompt = (View) promptObject;
        Integer visibility;
        synchronized (remoteViewsHiddenPrompts) {
            visibility = remoteViewsHiddenPrompts.remove(prompt);
        }
        if (visibility != null && prompt.getVisibility() == View.GONE) prompt.setVisibility(visibility);
        HiddenContainers<View> hidden = remoteViewsHiddenContainers.remove(prompt);
        if (hidden == null) return visibility != null ? "prompt-visibility" : null;
        for (View target : hidden.original.keySet()) {
            Integer saved = hidden.restoreContainer(target, target.getVisibility());
            if (saved != null && saved != View.GONE) target.setVisibility(saved);
        }
        View text = hidden.text == null ? null : hidden.text.get();
        if (text != null) {
            Integer saved = hidden.restoreText(text, text.getVisibility());
            if (saved != null && saved != View.VISIBLE) text.setVisibility(saved);
        }
        return "containers=" + hidden.original.size() + " hiddenFor=" + hidden.key;
    }

    private void hideKnownRemoteViewsContainers(Object promptObject, TextView contentText, String key,
                                                boolean fallback) {
        if (!(promptObject instanceof View)) return;
        View prompt = (View) promptObject;
        HiddenContainers<View> hidden = remoteViewsHiddenContainers.get(prompt);
        if (hidden != null && !TextUtils.equals(key, hidden.key)) {
            restoreRemoteViewsPrompt(prompt);
            hidden = null;
        }
        for (String fieldName : REMOTE_VIEWS_CONTAINER_FIELDS) {
            Object value = fieldOrNull(promptObject, fieldName);
            if (!(value instanceof View)) continue;
            View candidate = (View) value;
            if (candidate == contentText || isViewAncestor(candidate, contentText)) continue;
            if (hidden == null) {
                hidden = new HiddenContainers<>(key, fallback);
                remoteViewsHiddenContainers.put(prompt, hidden);
            }
            int current = candidate.getVisibility();
            hidden.remember(candidate, current);
            if (current != View.GONE) candidate.setVisibility(View.GONE);
        }
        if (hidden != null) hidden.rememberText(contentText, contentText.getVisibility());
        FocusHookDiagnostics.log("updateRemoteViews textFallback hiddenRemoteContainers="
                + (hidden == null ? 0 : hidden.original.size()));
    }

    private static boolean isViewAncestor(View ancestor, View child) {
        ViewParent parent = child == null ? null : child.getParent();
        while (parent instanceof View) {
            if (parent == ancestor) return true;
            parent = parent.getParent();
        }
        return false;
    }

    /** 缓存已写入提示视图的原始文本、实际显示的字符序列及当时的彩色字体状态。 */
    static final class AppliedIslandText {
        final String raw;
        final CharSequence rendered;
        final boolean rich;
        private final boolean fromRule;

        AppliedIslandText(String raw, CharSequence rendered, boolean rich, boolean fromRule) {
            this.raw = raw;
            this.rendered = rendered;
            this.rich = rich;
            this.fromRule = fromRule;
        }

        boolean canReuse(String beanContent, String currentRuleText) {
            // ROM 的视图副本可以保留旧 content；规则到达、撤回及切模式都按当前来源重新绑定。
            return currentRuleText != null ? fromRule && raw.equals(currentRuleText)
                    : !fromRule && raw.equals(beanContent);
        }
    }
}
