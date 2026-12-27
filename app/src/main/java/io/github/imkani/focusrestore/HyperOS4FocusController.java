/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.animation.ValueAnimator;
import android.app.PendingIntent;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.Icon;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.RemoteViews;
import android.widget.TextView;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;


/**
 * HyperOS 4 notification state and status-bar rendering bridge.
 *
 * Private API facts are based on the observed HyperOS/SystemUI interfaces
 * NotifPipeline, NotifCollectionListener, MiuiPhoneStatusBarView and the
 * notificationIcons resource. Exact ROM/plugin version, owner license and
 * undocumented method contracts are unconfirmed. This project writes independent
 * hooks against those observed contracts and does not copy SystemUI implementation.
 */
final class HyperOS4FocusController {
    interface ItemFactory {
        default void onCapturePipelineRegistered(boolean supported) { }
        default void onRuleEntryRemoved(Object notificationEntry, String key) { }
        default void onCaptureEntry(Object owner, Object entry, String displayText) { }
        DisplayItem create(Object notificationEntry);
        boolean isAllowed(Object notificationEntry);
        default String blockedReason(Object notificationEntry) {
            return isAllowed(notificationEntry) ? null : "entry-policy";
        }
        /** Milliseconds until the display limit is reached, or {@link Long#MAX_VALUE} when unlimited. */
        long expiryRemainingMillis(DisplayItem item);
        /** Called once when this entry actually starts being displayed; starts the display window. */
        void onDisplayed(DisplayItem item);
        HookSettings settings();
        boolean clickNotificationRow(Object notificationEntry, String key);
        Runnable captureNotificationRowClick(Object notificationEntry, String key);
        boolean showFocusBanner(View anchor, Object notificationEntry, String key);
        void onNotificationRemoved(Object notificationEntry, String key);
        void dismissFocusBanner(String reason);
        void onCapabilitiesChanged();
    }

    interface Logger {
        void log(String message);
        void error(String stage, Throwable throwable);
    }

    private enum EntryChange { COLLECTION, ACTIVE_POST, REFRESH }

    enum ShortPress {
        NONE, CONTENT, ROW, BANNER;

        static ShortPress resolve(int kind, HookSettings settings) {
            // 媒体子项置灰时仍会保存，普通与设备焦点不能据此拦截旧版点击。
            if (settings.independentFocusBanner || (kind == FocusKind.MEDIA && settings.mediaFocusEnabled
                    && (settings.mediaFocusNativeBanner || settings.mediaFocusCastDirect))) return BANNER;
            if (!settings.allowFocusClick) return NONE;
            return settings.notificationRowClickFallback ? ROW : CONTENT;
        }
    }

    static final class DisplayItem {
        final Object notificationEntry;
        final long postTime;
        final String key;
        final String packageName;
        String text;
        final String baseText;
        String source;
        final String baseSource;
        String rulePayloadDigest;
        Object ruleNotification;
        long requestedRuleGeneration = -1L;
        long ruleSnapshotGeneration = -1L;
        final RemoteViews remoteViews;
        final RemoteViews remoteViewsNight;
        final PendingIntent contentIntent;
        final Icon icon;
        final Icon iconDark;
        final boolean tintIcon;
        final boolean tintIconDark;
        final boolean islandIcon;
        final boolean islandIconDark;
        final int priority;
        final int kind;
        final String iconCaptureSample;
        long updateSequence;
        long prioritySequence;
        private long activeEntrySequence;

        DisplayItem(Object notificationEntry, String key, String packageName, String text, String source,
                    RemoteViews remoteViews, RemoteViews remoteViewsNight,
                    PendingIntent contentIntent, Icon icon, Icon iconDark,
                    boolean tintIcon, boolean tintIconDark,
                    boolean islandIcon, boolean islandIconDark, int priority, int kind, String iconCaptureSample) {
            this.notificationEntry = notificationEntry;
            this.postTime = notificationStamp(notificationEntry);
            this.key = key;
            this.packageName = packageName;
            this.text = text;
            this.baseText = text;
            this.source = source;
            this.baseSource = source;
            this.remoteViews = remoteViews;
            this.remoteViewsNight = remoteViewsNight;
            this.contentIntent = contentIntent;
            this.icon = icon;
            this.iconDark = iconDark;
            this.tintIcon = tintIcon;
            this.tintIconDark = tintIconDark;
            this.islandIcon = islandIcon;
            this.islandIconDark = islandIconDark;
            this.priority = priority;
            this.kind = kind;
            this.iconCaptureSample = iconCaptureSample;
        }

        boolean hasContent() {
            return remoteViews != null || remoteViewsNight != null || !TextUtils.isEmpty(text);
        }

        void recordCollectionUpdate(DisplayItem previous, long sequence, boolean collectionEvent) {
            boolean continuous = previous != null && previous.notificationEntry == notificationEntry
                    && previous.key.equals(key);
            // 重算也要让排队的旧规则失效，但不能按 Map 遍历顺序抢占同级焦点。
            updateSequence = sequence;
            prioritySequence = continuous && !collectionEvent ? previous.prioritySequence : sequence;
            activeEntrySequence = continuous ? previous.activeEntrySequence : sequence;
        }

        static int compareForDisplay(DisplayItem first, DisplayItem second) {
            return OS4FocusPriorityPolicy.compare(second.priority, second.prioritySequence,
                    first.priority, first.prioritySequence);
        }

        boolean canStartRule(DisplayItem current, Object liveSbn, long generation) {
            // 排队时绑定本次候选。同一 Entry 和相同载荷也可能已经换了通知。
            return current == this && updateSequence > 0 && ruleNotification != null
                    && liveSbn == ruleNotification && requestedRuleGeneration == generation;
        }

        boolean sharesActiveEntry(DisplayItem previous) {
            return previous != null && activeEntrySequence != 0
                    && activeEntrySequence == previous.activeEntrySequence
                    && notificationEntry == previous.notificationEntry && key.equals(previous.key);
        }

        void inheritRuleText(DisplayItem old) {
            // 重复绑定时只接受同一条活动通知、同一规则快照和完全相同的输入。
            // 新候选保留自己的 baseText 以便撤销，异步结果照常校验新序号。
            if (old == null || old.notificationEntry != notificationEntry || !old.key.equals(key)
                    || old.postTime != postTime || old.ruleSnapshotGeneration < 0
                    || old.ruleSnapshotGeneration != requestedRuleGeneration
                    || ruleNotification == null || ruleNotification != old.ruleNotification
                    || rulePayloadDigest == null || !rulePayloadDigest.equals(old.rulePayloadDigest)) return;
            text = old.text;
            source = old.source;
            ruleSnapshotGeneration = old.ruleSnapshotGeneration;
        }
    }

    private final HookInstaller hookInstaller = new HookInstaller();
    private boolean auxiliaryHooksAttempted;
    private final ClassLoader classLoader;
    private final Context context;
    private final ItemFactory itemFactory;
    private final Logger logger;
    private final Map<String, DisplayItem> items = new LinkedHashMap<>();
    private final FocusSwipeSelection swipeSelection = new FocusSwipeSelection();
    private final FocusSelectionDiagnostics selectionDiagnostics = new FocusSelectionDiagnostics();
    private final Set<Object> registeredPipelines = Collections.newSetFromMap(
            new WeakHashMap<Object, Boolean>());
    private volatile Object activePipeline;
    private long updateSequence;
    private ViewGroup statusBarRoot;
    private View.OnAttachStateChangeListener statusBarAttachListener;
    private ViewGroup primarySlot;
    private FocusHostView focusHost;
    private long statusBarGeneration;
    private long renderGeneration;
    private long hostMissingDiagnosticGeneration = -1L;
    private int hostMissingDiagnosticCandidates = -1;
    private boolean renderPosted;
    private FocusHostView renderPostHost;
    private TextView statusBarClock;
    private final VisibilityOwnership<View> visibilityOwner = new VisibilityOwnership<>(new VisibilityOwnership.Access<View>() {
        @Override public int get(View target) { return target.getVisibility(); }
        @Override public void set(View target, int visibility) { target.setVisibility(visibility); }
    });
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile Object nativeHomeModel;
    private volatile NativeChipPolicy nativeChipPolicy = NativeChipPolicy.unknown();
    private final Map<ViewGroup, java.lang.ref.WeakReference<Object>> nativeBindings = new WeakHashMap<>();
    private boolean nativeChipReadQueued, nativeChipFailureLogged;
    private long remoteViewsApplyCount, remoteViewsApplyNanos, renderReuseCount;
    private final NotificationIconHider notificationIconHider;
    /** notificationIcons 资源 id；渲染时用它重新解析容器，避免只依赖 onFinishInflate 时的一次性绑定。 */
    private int notificationIconsId;
    private Object darkDispatcher;
    private Object darkReceiver;
    private Class<?> darkDispatcherClass;
    private int currentTint = Color.WHITE;

    HyperOS4FocusController(ClassLoader classLoader, Context context,
                            ItemFactory itemFactory, Logger logger) {
        this.classLoader = classLoader;
        this.context = context;
        this.itemFactory = itemFactory;
        this.logger = logger;
        this.notificationIconHider = new NotificationIconHider(new NotificationIconHider.Logger() {
            @Override public void log(String message) { HyperOS4FocusController.this.logger.log("OS4 " + message); }
            @Override public void error(String stage, Throwable throwable) {
                HyperOS4FocusController.this.logger.error("OS4 " + stage, throwable);
            }
        });
    }

    void install() {
        hookVisibilityWrites();
        hookNativeChipBinding();
        hookNotifPipeline();
        hookStatusBarView();
        if (!auxiliaryHooksAttempted) {
            notificationIconHider.install();
            hookClockTint();
            auxiliaryHooksAttempted = true;
        }
    }

    private void hookVisibilityWrites() {
        try {
            hookInstaller.exact(View.class, "setVisibility", int.class, new FocusHookCallback() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    param.args[0] = visibilityOwner.nativeWrite((View) param.thisObject, (Integer) param.args[0]);
                }
            });
        } catch (Throwable failure) { logger.error("OS4 visibility ownership", failure); }
    }

    boolean isInstalled() {
        return hookInstaller.has("com.android.systemui.statusbar.notification.collection.NotifPipeline", "<init>")
                && hookInstaller.has("android.view.View", "setVisibility")
                && hookInstaller.has("com.android.systemui.statusbar.phone.MiuiPhoneStatusBarView", "onFinishInflate");
    }

    int installedHandles() { return hookInstaller.count(); }
    int failedHooks() { return hookInstaller.failedCount(); }
    String hookFailures() { return hookInstaller.failures(); }
    boolean nativeChipsReady() { return nativeChipPolicy.ready; }

    /**
     * 来源：OS4 17.03.260226.r StatusBarRootKt工厂invoke创建旧槽旁的ComposeView，
     * Lambda6读取f$0.ongoingActivityChips$delegate.$internalState；作者只读MT MCP，2026-11-04。
     * 小米/Android上游私有实现许可与具体版权所有者未确认；独立读取接口，不接管Compose树或协程。
     */
    private void hookNativeChipBinding() {
        try {
            Class<?> factory = FocusReflection.findClass(classLoader,
                    "com.android.systemui.statusbar.pipeline.shared.ui.composable.StatusBarRootKt$$ExternalSyntheticLambda3");
            hookInstaller.exact(factory, "invoke", Object.class, new FocusHookCallback() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.hasThrowable() || !(param.getResult() instanceof ViewGroup)) return;
                    Object model = field(param.thisObject, "f$3");
                    synchronized (nativeBindings) { nativeBindings.put((ViewGroup) param.getResult(), new java.lang.ref.WeakReference<>(model)); }
                    if (param.getResult() != statusBarRoot) return;
                    nativeHomeModel = model;
                    scheduleNativeChipRead();
                }
            });
            Class<?> composer = FocusReflection.findClass(classLoader,
                    "com.android.systemui.statusbar.pipeline.shared.ui.composable.StatusBarRootKt$$ExternalSyntheticLambda6");
            hookInstaller.exact(composer, "invoke", Object.class, Object.class, new FocusHookCallback() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!param.hasThrowable() && field(param.thisObject, "f$0") == nativeHomeModel) scheduleNativeChipRead();
                }
            });
        } catch (Throwable failure) { logger.error("OS4 native chips binding unavailable", failure); }
    }

    private synchronized void scheduleNativeChipRead() {
        if (nativeChipReadQueued) return;
        nativeChipReadQueued = true;
        mainHandler.post(() -> {
            synchronized (HyperOS4FocusController.this) { nativeChipReadQueued = false; }
            if (nativeHomeModel == null || statusBarRoot == null) return;
            NativeChipPolicy next;
            try {
                Object delegate = FocusReflection.getObjectField(nativeHomeModel, "ongoingActivityChips$delegate");
                Object state = FocusReflection.getObjectField(delegate, "$internalState");
                Object model = FocusReflection.callMethod(state, "getValue");
                boolean allowed = FocusReflection.getBooleanField(model, "areChipsAllowed");
                Object chips = FocusReflection.getObjectField(model, "chips");
                Object raw = FocusReflection.getObjectField(chips, "active");
                if (!(raw instanceof Collection)) throw new IllegalStateException("Native active chips unavailable");
                Set<String> keys = new java.util.HashSet<>();
                boolean important = false;
                for (Object chip : (Collection<?>) raw) {
                    if (FocusReflection.getBooleanField(chip, "isHidden")) continue;
                    important |= FocusReflection.getBooleanField(chip, "isImportantForPrivacy")
                            || FocusReflection.getBooleanField(chip, "isScreenShareNotification");
                    Object key = FocusReflection.getObjectField(chip, "notificationKey");
                    if (key instanceof String) keys.add((String) key);
                }
                next = new NativeChipPolicy(true, allowed, important, keys);
                nativeChipFailureLogged = false;
            } catch (Throwable failure) {
                next = NativeChipPolicy.unknown();
                if (!nativeChipFailureLogged) { nativeChipFailureLogged = true; logger.error("OS4 native chips snapshot", failure); }
            }
            if (next.equals(nativeChipPolicy)) return;
            nativeChipPolicy = next;
            logger.log("OS4 native chips ready=" + next.ready + " allowed=" + next.allowed
                    + " important=" + next.important + " notifications=" + next.notificationKeys.size());
            onVisibilityPolicyChanged();
            itemFactory.onCapabilitiesChanged();
        });
    }

    private boolean currentlyAllowed(Object entry, String key) {
        return nativeChipPolicy.allows(key) && itemFactory.isAllowed(entry);
    }

    private void hookNotifPipeline() {
        try {
            Class<?> pipelineClass = FocusReflection.findClass(classLoader,
                    "com.android.systemui.statusbar.notification.collection.NotifPipeline");
            hookInstaller.constructors(pipelineClass, new FocusHookCallback() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    registerPipeline(param.thisObject);
                }
            });
            logger.log("OS4 notifPipelineListener=hooked");
        } catch (Throwable throwable) {
            logger.error("OS4 hookNotifPipeline", throwable);
        }
    }

    private static boolean supportsCaptureCallbacks(Class<?> listener) {
        boolean add = false;
        boolean update = false;
        for (Method callback : listener.getMethods()) {
            Class<?>[] args = callback.getParameterTypes();
            if (callback.getReturnType() != void.class || args.length == 0
                    || !"com.android.systemui.statusbar.notification.collection.NotificationEntry".equals(args[0].getName())) continue;
            if ("onEntryAdded".equals(callback.getName()) && args.length == 1) add = true;
            if ("onEntryUpdated".equals(callback.getName()) && args.length == 2
                    && "UpdateSource".equals(args[1].getSimpleName())) update = true;
        }
        return add && update;
    }

    private void registerPipeline(Object pipeline) {
        if (pipeline == null) return;
        synchronized (registeredPipelines) {
            if (!registeredPipelines.add(pipeline)) return;
        }
        boolean captureCallbacks;
        try {
            Class<?> listenerClass = FocusReflection.findClass(classLoader,
                    "com.android.systemui.statusbar.notification.collection.notifcollection.NotifCollectionListener");
            captureCallbacks = supportsCaptureCallbacks(listenerClass);
            Object listener = Proxy.newProxyInstance(classLoader, new Class<?>[]{listenerClass},
                    new NotificationListener(pipeline));
            Method addListener = pipeline.getClass().getMethod("addCollectionListener", listenerClass);
            addListener.invoke(pipeline, listener);
        } catch (Throwable throwable) {
            synchronized (registeredPipelines) {
                registeredPipelines.remove(pipeline);
            }
            logger.error("OS4 registerNotifPipeline", throwable);
            return;
        }
        synchronized (items) {
            activePipeline = pipeline;
            selectionDiagnostics.clear();
            items.clear();
            swipeSelection.clear();
        }
        itemFactory.onCapturePipelineRegistered(captureCallbacks);
        itemFactory.dismissFocusBanner("pipeline-replaced");
        logger.log("OS4 notifPipelineListener=registered activeOwner="
                + System.identityHashCode(pipeline));
        renderBest();
        try {
            Object existing = FocusReflection.callMethod(pipeline, "getAllNotifs");
            if (existing instanceof Collection) {
                for (Object entry : new ArrayList<>((Collection<?>) existing)) {
                    updateEntry(entry, "initial", pipeline, EntryChange.COLLECTION);
                }
            }
        } catch (Throwable throwable) {
            logger.error("OS4 initialNotifSnapshot", throwable);
        }
    }

    private final class NotificationListener implements InvocationHandler {
        private final Object owner;

        NotificationListener(Object owner) {
            this.owner = owner;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String name = method.getName();
            if ("toString".equals(name)) return "HyperOS4FocusRestoreNotifListener";
            if ("hashCode".equals(name)) return System.identityHashCode(proxy);
            if ("equals".equals(name)) return args != null && args.length == 1 && proxy == args[0];
            if (owner != activePipeline) return null;
            try {
                if (("onEntryAdded".equals(name) || "onEntryUpdated".equals(name)
                        || "onEntryBind".equals(name)) && args != null && args.length > 0) {
                    boolean activePost = ("onEntryAdded".equals(name) && args.length == 1)
                            || ("onEntryUpdated".equals(name) && args.length == 2);
                    updateEntry(args[0], name, owner, activePost ? EntryChange.ACTIVE_POST : EntryChange.COLLECTION);
                } else if (("onEntryRemoved".equals(name) || "onEntryCleanUp".equals(name))
                        && args != null && args.length > 0) {
                    removeEntry(args[0], name, owner);
                }
            } catch (Throwable throwable) {
                logger.error("OS4 listener " + name, throwable);
            }
            return null;
        }
    }

    private void updateEntry(Object entry, String stage, Object owner, EntryChange change) {
        if (entry == null || owner != activePipeline) return;
        DisplayItem item = itemFactory.create(entry);
        String key = item == null ? entryKey(entry) : item.key;
        boolean removed = false;
        Object removedEntry = null;
        synchronized (items) {
            if (owner != activePipeline) return;
            if (item == null || TextUtils.isEmpty(key) || !item.hasContent()) {
                DisplayItem previous = TextUtils.isEmpty(key) ? null : items.remove(key);
                removed = previous != null;
                removedEntry = previous == null ? null : previous.notificationEntry;
            } else {
                DisplayItem previous = items.get(key);
                item.recordCollectionUpdate(previous, ++updateSequence, change != EntryChange.REFRESH);
                if (itemFactory.settings().marqueeUpdateOptimization) item.inheritRuleText(previous);
                items.put(key, item);
                logger.log("OS4 candidate " + stage + " key=" + key
                        + " priority=" + item.priority + " source=" + item.source
                        + " remoteViews=" + (item.remoteViews != null)
                        + " remoteViewsNight=" + (item.remoteViewsNight != null)
                        + " text=" + item.text);
            }
        }
        if (change == EntryChange.ACTIVE_POST && owner == activePipeline && item != null && !TextUtils.isEmpty(key) && item.hasContent()) {
            itemFactory.onCaptureEntry(owner, entry, item.baseText);
        }
        if (removed && !TextUtils.isEmpty(key)) {
            itemFactory.onRuleEntryRemoved(removedEntry == null ? entry : removedEntry, key);
        }
        renderBest();
    }

    void refreshCurrentItems(String stage) {
        final Object owner;
        final List<Object> entries = new ArrayList<>();
        synchronized (items) {
            owner = activePipeline;
            if (owner == null) return;
            for (DisplayItem item : items.values()) entries.add(item.notificationEntry);
        }
        for (Object entry : entries) updateEntry(entry, stage, owner, EntryChange.REFRESH);
    }

    boolean canStartRule(DisplayItem expected, long generation) {
        synchronized (items) {
            return expected.canStartRule(items.get(expected.key),
                    FocusReflection.notificationEntrySbn(expected.notificationEntry), generation);
        }
    }

    long ruleCandidateSequence(String key, Object entry, String payloadDigest) {
        synchronized (items) {
            DisplayItem item = items.get(key);
            return item != null && item.notificationEntry == entry
                    && payloadDigest != null && payloadDigest.equals(item.rulePayloadDigest)
                    ? item.updateSequence : -1L;
        }
    }

    boolean applyRuleText(String key, Object entry, long expectedSequence, String payloadDigest,
            long snapshotGeneration, String text) {
        synchronized (items) {
            DisplayItem item = items.get(key);
            if (item == null || item.notificationEntry != entry || item.updateSequence != expectedSequence
                    || payloadDigest == null || !payloadDigest.equals(item.rulePayloadDigest)
                    || text == null || text.isEmpty()) return false;
            item.text = text;
            item.source = "islandRule";
            item.ruleSnapshotGeneration = snapshotGeneration;
        }
        renderBest();
        return true;
    }

    void clearRuleTextSnapshot(long currentGeneration) {
        boolean changed = false;
        synchronized (items) {
            for (DisplayItem item : items.values()) {
                if (item.ruleSnapshotGeneration >= 0L
                        && (currentGeneration < 0L || item.ruleSnapshotGeneration != currentGeneration)) {
                    item.text = item.baseText;
                    item.source = item.baseSource;
                    item.ruleSnapshotGeneration = -1L;
                    changed = true;
                }
            }
        }
        if (changed) renderBest();
    }

    void refreshMediaSettings(String selectedKey) {
        Object owner = activePipeline;
        if (owner == null) return;
        List<DisplayItem> media = new ArrayList<>();
        synchronized (items) {
            for (DisplayItem item : items.values()) {
                if (item.kind == FocusKind.MEDIA) media.add(item);
            }
        }
        boolean seen = false;
        for (DisplayItem item : media) {
            if (item.key.equals(selectedKey)) seen = true;
            // 关闭时也要让存量候选重新经过原生 Focus/岛转换判断，不能直接删除真实通知。
            updateEntry(item.notificationEntry, "media-settings", owner, EntryChange.REFRESH);
        }
        if (!seen && selectedKey != null && itemFactory.settings().mediaFocusEnabled) {
            refreshMediaEntry(selectedKey);
        }
    }

    void refreshMediaEntry(String key) {
        if (TextUtils.isEmpty(key)) return;
        // 媒体卡片生命周期独立于通知集合；重算候选，不能伪造 EntryRemoved 清掉真实通知。
        mainHandler.post(() -> {
            Object owner = activePipeline;
            if (owner == null) return;
            try {
                // 在执行时查真实集合，兼顾弱引用缓存容量上限和排队期间 Entry 移除/替换。
                Object existing = FocusReflection.callMethod(owner, "getAllNotifs");
                if (!(existing instanceof Collection)) return;
                for (Object candidate : new ArrayList<>((Collection<?>) existing)) {
                    if (key.equals(entryKey(candidate))) {
                        updateEntry(candidate, "media-lifecycle", owner, EntryChange.REFRESH);
                        return;
                    }
                }
            } catch (Throwable throwable) {
                logger.error("OS4 refreshMediaEntry key=" + key, throwable);
            }
        });
    }

    private void removeEntry(Object entry, String stage, Object owner) {
        if (owner != activePipeline) return;
        String key = entryKey(entry);
        if (TextUtils.isEmpty(key)) return;
        synchronized (items) {
            if (owner != activePipeline) return;
            DisplayItem current = items.get(key);
            if (current != null && current.notificationEntry != entry) return;
            items.remove(key);
            selectionDiagnostics.removed(key);
            swipeSelection.remove(key);
        }
        itemFactory.onRuleEntryRemoved(entry, key);
        itemFactory.onNotificationRemoved(entry, key);
        logger.log("OS4 candidate " + stage + " key=" + key);
        renderBest();
    }

    private static String entryKey(Object entry) {
        Object value = FocusReflection.notificationEntryKeyValue(entry);
        return value == null ? null : String.valueOf(value);
    }

    private void hookStatusBarView() {
        try {
            Class<?> statusBarView = FocusReflection.findClass(classLoader,
                    "com.android.systemui.statusbar.phone.MiuiPhoneStatusBarView");
            hookInstaller.allMethods(statusBarView, "onFinishInflate", new FocusHookCallback() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (param.thisObject instanceof ViewGroup) {
                        attachStatusBar((ViewGroup) param.thisObject);
                    }
                }
            });
            hookInstaller.allMethods(statusBarView, "onConfigurationChanged", new FocusHookCallback() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    renderBest();
                }
            });
            logger.log("OS4 statusBarPrimarySlot=hooked");
        } catch (Throwable throwable) {
            logger.error("OS4 hookStatusBarView", throwable);
        }
    }

    private void hookClockTint() {
        try {
            Class<?> clockClass = FocusReflection.findClass(classLoader,
                    "com.android.systemui.statusbar.views.MiuiClock");
            Set<FocusHookHandle> hooks = hookInstaller.allMethods(
                    clockClass, "onDarkChanged", new FocusHookCallback() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.thisObject == statusBarClock) {
                                updateTint(((TextView) param.thisObject).getCurrentTextColor(),
                                        "MiuiClock.onDarkChanged");
                            }
                        }
                    });
            logger.log("OS4 clockTintHook=" + (hooks.isEmpty() ? "missing" : "hooked")
                    + " count=" + hooks.size());
        } catch (Throwable throwable) {
            logger.error("OS4 hookClockTint", throwable);
        }
    }

    private synchronized void attachStatusBar(final ViewGroup statusBarView) {
        try {
            int primaryId = context.getResources().getIdentifier(
                    "ongoing_activity_chip_primary", "id", "com.android.systemui");
            View view = primaryId == 0 ? null : statusBarView.findViewById(primaryId);
            ViewGroup resolvedSlot = view instanceof ViewGroup ? (ViewGroup) view : null;
            if (resolvedSlot != null && !"com.android.systemui.statusbar.chips.ui.view.PriOngoingActivityChip"
                    .equals(resolvedSlot.getClass().getName())) {
                logger.log("OS4 legacy slot type unsupported; preserving native host=" + resolvedSlot.getClass().getName());
                resolvedSlot = null;
            }
            if (statusBarRoot == statusBarView && focusHost != null
                    && primarySlot == resolvedSlot && resolvedSlot != null
                    && focusHost.getParent() == resolvedSlot
                    && isDescendantOf(resolvedSlot, statusBarView)) {
                renderBest();
                return;
            }
            teardownStatusBar(true);
            statusBarRoot = statusBarView;
            statusBarAttachListener = new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View view) {
                    if (view == statusBarRoot && focusHost == null) {
                        attachStatusBar(statusBarView);
                    }
                }

                @Override public void onViewDetachedFromWindow(View view) {
                    if (view == statusBarRoot) teardownStatusBar(false);
                }
            };
            statusBarView.addOnAttachStateChangeListener(statusBarAttachListener);

            if (resolvedSlot == null) {
                logger.log("OS4 statusBarPrimarySlot=missing id=" + primaryId);
                return;
            }
            ViewGroup slot = resolvedSlot;
            FocusHostView host = new FocusHostView(slot.getContext());
            host.setId(View.generateViewId());
            host.setVisibility(View.GONE);
            slot.addView(host, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
            primarySlot = slot;
            focusHost = host;
            synchronized (nativeBindings) {
                java.lang.ref.WeakReference<Object> binding = nativeBindings.get(statusBarView);
                nativeHomeModel = binding == null ? null : binding.get();
            }
            if (nativeHomeModel != null) scheduleNativeChipRead();
            notificationIconsId = statusBarView.getResources().getIdentifier(
                    "notificationIcons", "id", context.getPackageName());
            View resolvedNotificationIcons = notificationIconsId == 0
                    ? null : statusBarView.findViewById(notificationIconsId);
            notificationIconHider.bindRoot(resolvedNotificationIcons instanceof ViewGroup
                    ? (ViewGroup) resolvedNotificationIcons : null, notificationIconsId);
            resolveStatusBarClock();
            registerDarkReceiver();
            // HyperOS 4 hides this legacy XML slot before installing its Compose
            // chip. Preserve that inactive state so the XML defaults (phone icon,
            // 00:00:00 chronometer and background) never leak between candidates.
            visibilityOwner.constrain(slot, View.GONE);
            logger.log("OS4 statusBarPrimarySlot=attached id=" + primaryId
                    + " legacyInactiveVisibility=GONE children=" + slot.getChildCount());
            renderBest();
        } catch (Throwable throwable) {
            logger.error("OS4 attachStatusBar", throwable);
            teardownStatusBar(false);
        }
    }

    private synchronized void teardownStatusBar(boolean removeAttachListener) {
        statusBarGeneration++;
        nativeHomeModel = null;
        nativeChipPolicy = NativeChipPolicy.unknown();
        renderGeneration++;
        renderPosted = false;
        renderPostHost = null;
        notificationIconHider.clear();
        visibilityOwner.releaseAll();
        unregisterDarkReceiver();
        FocusHostView host = focusHost;
        focusHost = null;
        primarySlot = null;
        statusBarClock = null;
        notificationIconsId = 0;
        if (host != null) {
            host.clearContent();
            if (host.getParent() instanceof ViewGroup) {
                ((ViewGroup) host.getParent()).removeView(host);
            }
        }
        if (removeAttachListener) {
            ViewGroup root = statusBarRoot;
            if (root != null && statusBarAttachListener != null) {
                root.removeOnAttachStateChangeListener(statusBarAttachListener);
            }
            statusBarAttachListener = null;
            statusBarRoot = null;
        }
    }

    private synchronized void renderBest() {
        renderGeneration++;
        FocusHostView host = focusHost;
        if (host == null) {
            if (BuildConfig.DEBUG && (hostMissingDiagnosticGeneration != statusBarGeneration
                    || hostMissingDiagnosticCandidates != items.size())) {
                hostMissingDiagnosticGeneration = statusBarGeneration;
                hostMissingDiagnosticCandidates = items.size();
                logger.log("DIAG device stage=os4-render result=host-missing candidates=" + items.size()
                        + " hostGeneration=" + statusBarGeneration
                        + " root=" + (statusBarRoot != null) + " slot=" + (primarySlot != null)
                        + " pipeline=" + (activePipeline != null));
            }
            return;
        }
        if (renderPosted && renderPostHost == host) return;
        renderPosted = true;
        renderPostHost = host;
        if (!host.post(() -> drainRender(host))) {
            renderPosted = false;
            renderPostHost = null;
            logger.log("OS4 render post rejected hostDetached=true");
        }
    }

    private void drainRender(FocusHostView host) {
        final long generation;
        synchronized (this) {
            if (!renderPosted || renderPostHost != host || host != focusHost) return;
            renderPosted = false;
            renderPostHost = null;
            generation = renderGeneration;
        }
        final DisplayItem best;
        final int storedCount, eligibleCount;
        final boolean manualSelection;
        final String queueSelection;
        synchronized (items) {
            ArrayList<DisplayItem> eligible = new ArrayList<>();
            for (DisplayItem candidate : items.values()) {
                // 不让排队期间被原位换代的 Entry 借用旧正文或旧首显期限。
                if (candidate.postTime != notificationStamp(candidate.notificationEntry)) continue;
                long remaining = itemFactory.expiryRemainingMillis(candidate);
                boolean expired = remaining == 0L;
                boolean nativeAllowed = nativeChipPolicy.allows(candidate.key);
                // 保持原来的短路门控；只把实际阻挡阶段写清，不额外调用被前序门控挡住的隐私接口。
                String blocked = expired ? "not-checked-expired" : !nativeAllowed ? "not-checked-native-chips"
                        : itemFactory.blockedReason(candidate.notificationEntry);
                if (BuildConfig.DEBUG) {
                    String decision = selectionDiagnostics.changed(candidate.key, candidate.postTime,
                            remaining, nativeAllowed, blocked);
                    if (decision != null) logger.log("DIAG " + decision);
                }
                if (expired || !nativeAllowed || blocked != null) continue;
                eligible.add(candidate);
            }
            storedCount = items.size();
            eligibleCount = eligible.size();
            eligible.sort(DisplayItem::compareForDisplay);
            ArrayList<String> keys = new ArrayList<>();
            for (DisplayItem candidate : eligible) keys.add(candidate.key);
            String automatic = keys.isEmpty() ? null : keys.get(0);
            String selected;
            if (itemFactory.settings().focusSwipeEnabled) selected = swipeSelection.reconcile(keys, automatic);
            else { swipeSelection.clear(); selected = automatic; }
            // 过期淘汰只作用于 eligible；手动选择可能仍停在这个 key 上，
            // 未复检就会把刚过期的候选重新渲染并再次 onDisplayed，显示窗口被错误重启。
            DisplayItem resolved = selected == null ? null : items.get(selected);
            if (resolved != null) {
                boolean stillEligible = false;
                for (DisplayItem candidate : eligible) {
                    if (candidate == resolved) { stillEligible = true; break; }
                }
                if (!stillEligible) resolved = null;
            }
            best = resolved;
            manualSelection = swipeSelection.manual();
            queueSelection = selected;
        }
        if (BuildConfig.DEBUG) logger.log("DIAG device stage=os4-select key="
                + (best == null ? "none" : best.key) + " stored=" + storedCount + " eligible=" + eligibleCount
                + " manual=" + manualSelection + " selected=" + queueSelection
                + " generation=" + generation + " version=" + BuildConfig.VERSION_NAME
                + " code=" + BuildConfig.VERSION_CODE + " pid=" + android.os.Process.myPid());
        boolean committed = render(host, best, generation);
        if (best != null && committed) {
            // View提交后等待布局；失败和已失效的渲染不得启动期限。
            host.postOnAnimation(() -> commitDisplayed(host, best, generation));
        }
    }

    private void commitDisplayed(FocusHostView host, DisplayItem item, long generation) {
        synchronized (items) { if (items.get(item.key) != item) return; }
        if (!isRenderCurrent(host, generation) || !host.isAttachedToWindow() || !host.isShown()
                || host.getWidth() <= 0 || host.getHeight() <= 0
                || host.currentNotificationEntry != item.notificationEntry
                || notificationStamp(item.notificationEntry) != item.postTime
                || !currentlyAllowed(item.notificationEntry, item.key)) return;
        itemFactory.onDisplayed(item);
    }

    void onDisplayLimitChanged() {
        renderBest();
    }

    private synchronized boolean isRenderCurrent(FocusHostView host, long generation) {
        return host == focusHost && generation == renderGeneration;
    }

    // 规则结果与撤销都会原位改正文。复用要求上一次真正绑定到视图的文本也一致。
    static boolean canReuseContent(Object boundItem, Object item, HookSettings boundSettings, HookSettings settings,
            Object boundConfiguration, Object configuration, String boundText, String text) {
        return boundItem == item && (boundSettings == settings
                || (settings.marqueeUpdateOptimization && settings.sameHostSettings(boundSettings)))
                && configuration.equals(boundConfiguration)
                && java.util.Objects.equals(boundText, text);
    }

    private boolean render(FocusHostView host, DisplayItem item, long generation) {
        if (!isRenderCurrent(host, generation)) return false;
        if (item != null && !currentlyAllowed(item.notificationEntry, item.key)) {
            renderBest();
            return false;
        }
        if (item == null) {
            synchronized (this) {
                if (host != focusHost || generation != renderGeneration) return false;
                host.clearContent();
                host.setVisibility(View.GONE);
                ViewGroup slot = primarySlot;
                visibilityOwner.releaseAll();
                notificationIconHider.request(false);
                setClockHidden(false);
                logger.log("OS4 focus hidden; no eligible notification legacySlot=GONE"
                        + " notificationIconsRestored=true");
            }
            return false;
        }
        HookSettings settings = itemFactory.settings();
        Configuration configuration = host.getResources().getConfiguration();
        // RemoteViews 可能携带新的命令或计时器，保留它原有的快照引用校验。
        boolean sameSnapshotOrText = host.renderedSettings == settings
                || (item.remoteViews == null && item.remoteViewsNight == null);
        if (sameSnapshotOrText && canReuseContent(host.renderedItem, item, host.renderedSettings, settings,
                host.renderedConfiguration, configuration, host.renderedText, item.text)) {
            if (BuildConfig.DEBUG && (++renderReuseCount & (renderReuseCount - 1)) == 0) {
                logger.log("DIAG OS4 render reused=" + renderReuseCount + " rvApply=" + remoteViewsApplyCount
                        + " rvApplyNanos=" + remoteViewsApplyNanos);
            }
            return true;
        }
        if (host.canUpdatePlainContent(item, settings, configuration)) {
            synchronized (this) {
                if (host != focusHost || generation != renderGeneration
                        || !currentlyAllowed(item.notificationEntry, item.key)) return false;
                host.updatePlainContent(item, settings);
                host.renderedText = item.text;
                host.renderedItem = item;
                host.renderedSettings = settings;
                if (BuildConfig.DEBUG && (++renderReuseCount & (renderReuseCount - 1)) == 0) {
                    logger.log("DIAG OS4 plain focus reused=" + renderReuseCount + " key=" + item.key);
                }
                return true;
            }
        }
        boolean night = (host.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        RemoteViews selected = night
                ? (item.remoteViewsNight != null ? item.remoteViewsNight : item.remoteViews)
                : (item.remoteViews != null ? item.remoteViews : item.remoteViewsNight);
        View content = null;
        if (selected != null) {
            long started = BuildConfig.DEBUG ? android.os.SystemClock.elapsedRealtimeNanos() : 0L;
            try {
                content = selected.apply(host.getContext(), host);
            } catch (Throwable throwable) {
                logger.error("OS4 applyRemoteViews key=" + item.key, throwable);
            } finally {
                if (BuildConfig.DEBUG) {
                    remoteViewsApplyCount++;
                    long elapsed = android.os.SystemClock.elapsedRealtimeNanos() - started;
                    remoteViewsApplyNanos += elapsed;
                    logger.log("DIAG OS4 render rvApply=" + remoteViewsApplyCount + " elapsedNanos=" + elapsed
                            + " totalNanos=" + remoteViewsApplyNanos + " reused=" + renderReuseCount + " key=" + item.key);
                }
            }
        }
        if (content == null && !TextUtils.isEmpty(item.text)) {
            TextView textView = new TextView(host.getContext());
            textView.setText(settings.islandRichText
                    ? FocusRichText.apply(item.text) : item.text);
            textView.setTextSize(14f);
            textView.setTextColor(currentTint);
            textView.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            textView.setSingleLine(true);
            textView.setEllipsize(null);
            textView.setIncludeFontPadding(false);
            content = textView;
        }
        if (!isRenderCurrent(host, generation)) return false;
        if (content == null) {
            boolean removed = false;
            synchronized (items) {
                if (items.get(item.key) == item) {
                    items.remove(item.key);
                    removed = true;
                }
            }
            logger.log("OS4 candidate renderFailed key=" + item.key
                    + " removedCurrent=" + removed);
            if (removed) renderBest();
            return false;
        }
        synchronized (this) {
            if (host != focusHost || generation != renderGeneration
                    || !currentlyAllowed(item.notificationEntry, item.key)) return false;
            hideOriginalChildren();
            setNotificationIconsHidden(settings.hideNotificationIcons);
            setClockHidden(settings.hideTimeForKind(item.kind));
            host.setVisibility(View.VISIBLE);
            host.showContent(content, item, settings);
            host.renderedText = item.text;
            host.renderedItem = item;
            host.renderedSettings = settings;
            host.renderedConfiguration = new Configuration(configuration);
            if (BuildConfig.DEBUG) host.post(() -> {
                if (!isRenderCurrent(host, generation)) return;
                android.graphics.Rect visible = new android.graphics.Rect();
                logger.log("DIAG device stage=os4-layout key=" + item.key
                        + " attached=" + host.isAttachedToWindow() + " shown=" + host.isShown()
                        + " size=" + host.getWidth() + "x" + host.getHeight()
                        + " globalVisible=" + host.getGlobalVisibleRect(visible)
                        + " rect=" + visible + " text=" + DebugText.preview(item.text));
            });
            logger.log("OS4 focus shown key=" + item.key + " package=" + item.packageName
                    + " source=" + item.source + " priority=" + item.priority
                    + " widthDp=" + settings.widthDp + " limit=" + settings.limitWidth
                    + " maxWidthPx=" + host.maxWidthPx
                    + " hideNotificationIcons=" + settings.hideNotificationIcons
                    + " showFocusDivider=" + settings.showFocusDivider
                    + " tint=0x" + Integer.toHexString(currentTint)
                    + " legacyClick=" + settings.allowFocusClick
                    + " rowClickFallback=" + settings.notificationRowClickFallback
                    + " independentFocusBanner=" + settings.independentFocusBanner);
            return true;
        }
    }

    private void resolveStatusBarClock() {
        ViewGroup root = statusBarRoot;
        if (root == null) return;
        int id = root.getResources().getIdentifier("clock", "id", context.getPackageName());
        View view = id == 0 ? null : root.findViewById(id);
        if (view != statusBarClock) visibilityOwner.release(statusBarClock);
        statusBarClock = view instanceof TextView ? (TextView) view : null;
        if (statusBarClock != null) {
            currentTint = statusBarClock.getCurrentTextColor();
            logger.log("OS4 statusBarClock=resolved tint=0x"
                    + Integer.toHexString(currentTint));
        } else {
            logger.log("OS4 statusBarClock=missing id=" + id);
        }
    }

    /**
     * 隐藏/恢复状态栏时钟。隐藏前记录原始可见性，恢复时还原本来的状态而不是强行为 VISIBLE，
     * 避免覆盖 ROM 自己对该时钟的可见性控制。
     */
    private void setClockHidden(boolean hidden) {
        TextView clock = statusBarClock;
        if (clock == null) return;
        if (hidden) visibilityOwner.constrain(clock, View.GONE);
        else visibilityOwner.release(clock);
    }

    private void registerDarkReceiver() {
        unregisterDarkReceiver();
        try {
            darkDispatcherClass = FocusReflection.findClass(classLoader,
                    "com.android.systemui.plugins.DarkIconDispatcher");
            Class<?> receiverClass = FocusReflection.findClass(classLoader,
                    "com.android.systemui.plugins.DarkIconDispatcher$DarkReceiver");
            Class<?> dependencyClass = FocusReflection.findClass(classLoader,
                    "com.android.systemui.Dependency");
            // 小米 SystemUI 17.03.260226.r 移除了静态 get(Class)，改用相同缓存的实例入口。
            // 作者提供的只读 APK 样本：Dependency.sDependency /
            // getDependencyInner(Object)，私有接口许可未确认。
            if (FocusReflection.hasMethod(dependencyClass, "get", Class.class)) {
                Method getter = dependencyClass.getDeclaredMethod("get", Class.class);
                getter.setAccessible(true);
                darkDispatcher = getter.invoke(null, darkDispatcherClass);
            } else {
                Object dependency = FocusReflection.getStaticObjectField(dependencyClass, "sDependency");
                if (dependency == null) throw new IllegalStateException("Dependency.sDependency unavailable");
                Method getter = dependencyClass.getDeclaredMethod("getDependencyInner", Object.class);
                getter.setAccessible(true);
                darkDispatcher = getter.invoke(dependency, darkDispatcherClass);
            }
            if (!darkDispatcherClass.isInstance(darkDispatcher)) {
                throw new IllegalStateException("DarkIconDispatcher dependency type mismatch");
            }
            final long ownerGeneration = statusBarGeneration;
            darkReceiver = Proxy.newProxyInstance(classLoader,
                    new Class<?>[]{receiverClass}, new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            String name = method.getName();
                            Integer normalTint = OS4DarkTintCallback.normalTint(name, args);
                            if (normalTint != null) {
                                if (proxy != darkReceiver || ownerGeneration != statusBarGeneration) {
                                    return null;
                                }
                                int tint = resolveTint(args[0], normalTint);
                                updateTint(tint, "DarkIconDispatcher." + name);
                            } else if ("hashCode".equals(name)) {
                                return System.identityHashCode(proxy);
                            } else if ("equals".equals(name)) {
                                return args != null && args.length == 1 && proxy == args[0];
                            } else if ("toString".equals(name)) {
                                return "FocusRestoreDarkReceiver";
                            }
                            return null;
                        }
                    });
            FocusReflection.callMethod(darkDispatcher, "addDarkReceiver", darkReceiver);
            try {
                FocusReflection.callMethod(darkDispatcher, "applyDark", darkReceiver);
            } catch (Throwable throwable) {
                logger.error("OS4 applyInitialDark", throwable);
            }
            logger.log("OS4 darkReceiver=registered dispatcher="
                    + darkDispatcher.getClass().getName());
        } catch (Throwable throwable) {
            darkDispatcher = null;
            darkReceiver = null;
            darkDispatcherClass = null;
            logger.error("OS4 registerDarkReceiver", throwable);
        }
    }

    private int resolveTint(Object areas, int fallbackTint) {
        View tintReference = statusBarClock != null ? statusBarClock : focusHost;
        if (tintReference == null || darkDispatcherClass == null) return fallbackTint;
        try {
            Object value = FocusReflection.callStaticMethod(
                    darkDispatcherClass, "getTint", areas, tintReference, fallbackTint);
            return value instanceof Integer ? (Integer) value : fallbackTint;
        } catch (Throwable throwable) {
            logger.error("OS4 resolveDarkTint", throwable);
            return fallbackTint;
        }
    }

    private void unregisterDarkReceiver() {
        if (darkDispatcher == null || darkReceiver == null) return;
        try {
            FocusReflection.callMethod(darkDispatcher, "removeDarkReceiver", darkReceiver);
        } catch (Throwable throwable) {
            logger.error("OS4 unregisterDarkReceiver", throwable);
        } finally {
            darkDispatcher = null;
            darkReceiver = null;
            darkDispatcherClass = null;
        }
    }

    private void updateTint(int tint, String source) {
        if (currentTint == tint) return;
        currentTint = tint;
        FocusHostView host = focusHost;
        if (host != null) {
            applyTint(host);
            host.updateDividerTint();
            host.refreshTintedIcon();
        }
        logger.log("OS4 tint updated source=" + source + " tint=0x"
                + Integer.toHexString(tint));
    }

    private void applyTint(View view) {
        if (view instanceof TextView) {
            ((TextView) view).setTextColor(currentTint);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) {
                applyTint(group.getChildAt(index));
            }
        }
    }

    private void setNotificationIconsHidden(boolean hidden) {
        if (hidden) {
            // OS4 状态栏通知区可能在 onFinishInflate 之后被重建或替换，因此每次渲染都重新
            // 解析当前容器并交给唯一 owner，避免只依赖一次性 bindRoot 导致隐藏失效。
            ViewGroup icons = resolveNotificationIcons();
            if (icons != null) {
                notificationIconHider.bindRoot(icons, notificationIconsId);
            }
        }
        notificationIconHider.request(hidden);
    }

    private ViewGroup resolveNotificationIcons() {
        ViewGroup root = statusBarRoot;
        if (root == null || notificationIconsId == 0) return null;
        View resolved = root.findViewById(notificationIconsId);
        if (!(resolved instanceof ViewGroup) || resolved == root) return null;
        return (ViewGroup) resolved;
    }

    private static boolean isDescendantOf(View view, ViewGroup ancestor) {
        if (view == null || ancestor == null) return false;
        View current = view;
        while (current != null) {
            if (current == ancestor) return true;
            Object parent = current.getParent();
            current = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

    private void hideOriginalChildren() {
        ViewGroup slot = primarySlot;
        FocusHostView host = focusHost;
        if (slot == null || host == null) return;
        for (int index = 0; index < slot.getChildCount(); index++) {
            View child = slot.getChildAt(index);
            if (child != host) visibilityOwner.constrain(child, View.GONE);
        }
        visibilityOwner.constrain(slot, View.VISIBLE);
    }

    private static Object field(Object target, String name) {
        if (target == null) return null;
        try {
            return FocusReflection.getObjectField(target, name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    boolean isVisibleFocusRegion(float x, float y, int displayId) {
        FocusHostView host = focusHost;
        return host != null && host.content != null && !TextUtils.isEmpty(host.currentItemKey)
                && FocusScrollToTopGuard.containsVisible(host, x, y, displayId);
    }

    FocusSwipeTouchHandler.Target captureSwipe(View root, Rect bounds) {
        if (!itemFactory.settings().focusSwipeEnabled) return null;
        FocusHostView host = focusHost;
        if (host == null || !isDescendantOf(host, (ViewGroup) root)
                || !swipeSelection.hasCandidates()) return null;
        final String key = host.currentItemKey;
        final Object entry = host.currentNotificationEntry;
        final long stamp = notificationStamp(entry);
        final long revision = swipeSelection.revision();
        final long barGeneration = statusBarGeneration;
        if (key != null) {
            if (!host.getGlobalVisibleRect(bounds) || host.longPressGesture.consumed()
                    || stamp < 0 || !TextUtils.equals(key, swipeSelection.selected())) return null;
        } else if (!swipeSelection.manual() || swipeSelection.selected() != null) return null;
        return new FocusSwipeTouchHandler.Target() {
            @Override public boolean current() {
                if (!itemFactory.settings().focusSwipeEnabled || host != focusHost
                        || barGeneration != statusBarGeneration
                        || revision != swipeSelection.revision() || !host.isAttachedToWindow()
                        || host.longPressGesture.consumed()) return false;
                if (key == null) return swipeSelection.selected() == null;
                synchronized (items) {
                    DisplayItem live = items.get(key);
                    return live != null && live.notificationEntry == entry
                            && entry == host.currentNotificationEntry
                            && TextUtils.equals(key, host.currentItemKey)
                            && stamp == live.postTime && stamp == notificationStamp(entry)
                            && itemFactory.expiryRemainingMillis(live) != 0L
                            && currentlyAllowed(entry, key);
                }
            }
            @Override public void swipe(boolean towardsEnd) {
                if (!current() || !swipeSelection.swipe(towardsEnd, revision)) return;
                itemFactory.dismissFocusBanner("focus-swiped");
                logger.log("OS4 focus swipe direction=" + (towardsEnd ? "right" : "left")
                        + " from=" + key + " to=" + swipeSelection.selected()
                        + " notificationRetained=true");
                renderBest();
            }
        };
    }

    private static long notificationStamp(Object entry) {
        Object sbn = FocusReflection.notificationEntrySbn(entry);
        return sbn instanceof StatusBarNotification ? ((StatusBarNotification) sbn).getPostTime() : -1L;
    }

    FocusQueueAccessibility.Target captureAccessibility(View view) {
        if (view != focusHost && !(view == statusBarClock && swipeSelection.manual()
                && swipeSelection.selected() == null)) return null;
        if (!view.isShown() || statusBarRoot == null) return null;
        FocusSwipeTouchHandler.Target swipe = captureSwipe(statusBarRoot, new Rect());
        if (swipe == null) return null;
        long revision = swipeSelection.revision();
        return new FocusQueueAccessibility.Target() {
            @Override public boolean current() { return swipe.current(); }
            @Override public void swipe(boolean previous) { swipe.swipe(previous); }
            @Override public String description() { return swipeSelection.positionDescription(); }
            @Override public void automatic() {
                if (!current() || !swipeSelection.automatic(revision)) return;
                itemFactory.dismissFocusBanner("queue-automatic");
                renderBest();
            }
        };
    }

    static boolean canKeepMarquee(FocusMarqueeProgress progress, HookSettings settings,
            String key, long postTime, String renderedText, String text) {
        return progress != null && settings.marqueeUpdateOptimization
                && progress.matches(key, postTime) && java.util.Objects.equals(renderedText, text);
    }

    void onVisibilityPolicyChanged() {
        synchronized (this) {
            renderGeneration++;
            FocusHostView host = focusHost;
            if (host != null) {
                // 收起通知栏时原生提示的显示策略可能变化。仍获准显示的同一条正文
                // 交给正常选取和重绑流程，避免先清空再从头滚动。失去资格则立即隐藏。
                DisplayItem item = host.renderedItem;
                if (item != null && canKeepMarquee(host.marqueeProgress, itemFactory.settings(),
                        item.key, item.postTime, host.renderedText, item.text) && host.hasCurrentBinding()) {
                    host.cancelContentGesture();
                } else {
                    host.clearContent();
                    host.setVisibility(View.GONE);
                }
            }
        }
        itemFactory.dismissFocusBanner("visibility-policy-changed");
        renderBest();
    }

    void onAppearanceSettingChanged() {
        renderBest();
    }

    void onSwipeSettingChanged() {
        swipeSelection.clear();
        renderBest();
    }

    private final class FocusHostView extends FrameLayout {
        private boolean iconOnly;
        private String renderedText;
        private DisplayItem renderedItem;
        private HookSettings renderedSettings;
        private Configuration renderedConfiguration;
        private boolean currentTarget() {
            return isShown() && hasCurrentBinding();
        }

        // 父视图临时隐藏不代表通知失效，点击仍须通过 currentTarget 的可见性校验。
        private boolean hasCurrentBinding() {
            DisplayItem item = renderedItem;
            if (item == null || !isAttachedToWindow()
                    || item.postTime != notificationStamp(item.notificationEntry)
                    || itemFactory.expiryRemainingMillis(item) == 0L
                    || !currentlyAllowed(item.notificationEntry, item.key)) return false;
            synchronized (items) { return items.get(item.key) == item; }
        }
        private ValueAnimator animator;
        private int animationDistance;
        private float animationDirection;
        private Runnable pendingAnimation;
        private final FocusMarqueeLayout marqueeLayout = new FocusMarqueeLayout();
        private FocusMarqueeProgress marqueeProgress;
        private long marqueeDelayMs;
        private boolean marqueeBounce;
        private int lastWidthMeasureSpec;
        private int naturalWidthPx;
        private View content;
        private View divider;
        private ImageView iconView;
        private boolean tintCurrentIcon;
        private boolean currentIslandIcon;
        private Icon currentIcon;
        private int currentIconSizePx;
        private int contentInsetPx;
        private int dividerInsetPx;
        private int overlapStartPx;
        private boolean dividerOverlap;
        private ViewGroup overlapParent;
        private boolean parentClipChildren;
        private boolean parentClipToPadding;
        private int maxWidthPx = Integer.MAX_VALUE;
        private int touchWidthPx;
        private int displayWidthPx;
        private boolean blockClicks = true;
        private boolean bannerClicks;
        private final int bannerTouchSlop;
        private float bannerDownX;
        private float bannerDownY;
        private boolean bannerGestureCancelled;
        private boolean expandedBlankGesture;
        private boolean notificationRowClicks;
        private boolean longPressClicks;
        private final FocusLongPressGesture longPressGesture;
        private String currentItemKey;
        private Object currentNotificationEntry;
        private PendingIntent currentContentIntent;

        FocusHostView(Context context) {
            super(context);
            bannerTouchSlop = android.view.ViewConfiguration.get(context).getScaledTouchSlop();
            setClipChildren(true);
            setClipToPadding(true);
            longPressGesture = new FocusLongPressGesture(this, () -> {
                Object entry = currentNotificationEntry;
                String key = currentItemKey;
                Runnable click = itemFactory.captureNotificationRowClick(entry, key);
                if (click == null) return null;
                return () -> {
                    if (itemFactory.settings().longPressNotificationRowClick
                            && entry == currentNotificationEntry && TextUtils.equals(key, currentItemKey)) {
                        synchronized (items) {
                            DisplayItem live = items.get(key);
                            if (live == null || live.notificationEntry != entry) return;
                        }
                        click.run();
                    } else {
                        if (BuildConfig.DEBUG) logger.log("DIAG OS4 long press rejected key=" + key
                                + " reason=focus-changed");
                    }
                };
            }, logger::error);
        }

        void showContent(View nextContent, DisplayItem item, HookSettings settings) {
            ShortPress press = ShortPress.resolve(item.kind, settings);
            boolean bannerClickMode = press == ShortPress.BANNER;
            boolean sameBannerTarget = ((bannerClicks && bannerClickMode)
                    || (longPressClicks && settings.longPressNotificationRowClick))
                    && currentNotificationEntry == item.notificationEntry
                    && TextUtils.equals(currentItemKey, item.key);
            // 仍完整重绑图标、点击、无障碍和手势，仅模块自己的文字可继承位置。
            // RemoteViews 根也可能是 TextView，不能凭控件类型跨模板复用。
            boolean plain = settings.marqueeUpdateOptimization && item.remoteViews == null && item.remoteViewsNight == null
                    && nextContent instanceof TextView;
            FocusMarqueeProgress old = plain && item.sharesActiveEntry(renderedItem)
                    ? marqueeProgress : null;
            if (old != null) saveMarqueePosition();
            clearContent(sameBannerTarget);
            if (plain) {
                marqueeProgress = FocusMarqueeProgress.updateLiveText(old, item.key, item.postTime,
                        ((TextView) nextContent).getText().toString(), settings.marqueeBounce,
                        settings.marqueeDelayMs, item.ruleSnapshotGeneration >= 0, item.rulePayloadDigest != null,
                        SystemClock.uptimeMillis());
                if (BuildConfig.DEBUG && marqueeProgress != old) {
                    String reason = old == null ? "target" : !old.matches(item.key, item.postTime)
                            ? "generation" : "text-or-settings";
                    logger.log("DIAG OS4 marquee bind reason=" + reason + " key=" + item.key);
                }
            }
            longPressClicks = settings.longPressNotificationRowClick;
            bannerClicks = bannerClickMode;
            blockClicks = press == ShortPress.NONE;
            notificationRowClicks = press == ShortPress.ROW;
            currentItemKey = item.key;
            currentNotificationEntry = item.notificationEntry;
            currentContentIntent = item.contentIntent;
            setClickable(!blockClicks);
            setFocusable(!blockClicks);
            setContentDescription(bannerClicks ? "展开焦点通知："
                    + (TextUtils.isEmpty(item.text) ? item.packageName : item.text) : null);
            float density = getResources().getDisplayMetrics().density;
            boolean landscape = getResources().getConfiguration().orientation
                    == Configuration.ORIENTATION_LANDSCAPE;
            int configuredWidthDp = landscape ? settings.widthLandscapeDp : settings.widthDp;
            touchWidthPx = Math.round(FocusTouchWidth.dp(settings.customTouchWidth,
                    landscape, settings.touchWidthDp, settings.touchWidthLandscapeDp) * density);
            maxWidthPx = settings.limitWidth
                    ? Math.max(1, Math.round(configuredWidthDp * density)) : Integer.MAX_VALUE;
            logger.log("OS4 focus width select orientation=" + (landscape ? "landscape" : "portrait")
                    + " widthDp=" + configuredWidthDp + " portraitDp=" + settings.widthDp
                    + " landscapeDp=" + settings.widthLandscapeDp);
            if (settings.showFocusDivider && !settings.hideTimeForKind(item.kind)) {
                float nativeWidthPx = FocusSystemDimensions.dimensionDp(getContext(),
                        "line_width", 1.3799744f, FocusRestoreSettings.HOOK_MODE_OS4) * density;
                FocusDividerDrawable decoration = new FocusDividerDrawable(density,
                        settings.focusDividerStyle, settings.focusDividerWidthDp, currentTint, nativeWidthPx);
                int start = Math.round((settings.focusDividerStartDp == FocusRestoreSettings.AUTO_FOCUS_DIVIDER_SPACING_DP
                        ? FocusSystemDimensions.dimensionDp(getContext(), "status_bar_notification_padding_end",
                                4f, FocusRestoreSettings.HOOK_MODE_OS4) : settings.focusDividerStartDp) * density);
                int end = Math.round((settings.focusDividerEndDp == FocusRestoreSettings.AUTO_FOCUS_DIVIDER_SPACING_DP
                        ? FocusSystemDimensions.dimensionDp(getContext(), "focused_notif_view_padding_start",
                                6f, FocusRestoreSettings.HOOK_MODE_OS4) : settings.focusDividerEndDp) * density);
                contentInsetPx = FocusContentGeometry.focusStart(start, decoration.getIntrinsicWidth(), end);
                dividerOverlap = start < 0 || end < 0;
                overlapStartPx = Math.min(0, Math.min(start, contentInsetPx));
                applyOverlapClipping(dividerOverlap);
                divider = new View(getContext());
                divider.setBackground(decoration);
                divider.setAlpha(0.45f);
                LayoutParams dividerParams = new LayoutParams(
                        decoration.getIntrinsicWidth(), decoration.getIntrinsicHeight(),
                        Gravity.CENTER_VERTICAL | Gravity.START);
                dividerParams.setMarginStart(start);
                addView(divider, dividerParams);
            }
            dividerInsetPx = contentInsetPx;
            if (nextContent instanceof TextView) updatePlainIcon(item, settings);
            if (item.iconCaptureSample != null && !(nextContent instanceof TextView)) {
                logger.log("DIAG small-icon sample=" + item.iconCaptureSample + " stage=os4-remote-views");
            }
            content = nextContent;
            LayoutParams params = new LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER_VERTICAL | Gravity.START);
            params.setMarginStart(contentInsetPx);
            addView(nextContent, params);
            applyTint(nextContent);
            if (!(nextContent instanceof ViewGroup)) bindClick(nextContent, item);
            marqueeDelayMs = Math.max(0L, Math.min(5000L, settings.marqueeDelayMs));
            marqueeBounce = settings.marqueeBounce;
            requestLayout();
        }

        boolean canUpdatePlainContent(DisplayItem item, HookSettings settings, Configuration configuration) {
            return settings.marqueeUpdateOptimization && marqueeProgress != null && content instanceof TextView
                    && isAttachedToWindow() && isShown() && item.sharesActiveEntry(renderedItem)
                    && item.kind == renderedItem.kind && item.remoteViews == null && item.remoteViewsNight == null
                    && !TextUtils.isEmpty(item.text) && settings.sameHostSettings(renderedSettings)
                    && configuration.equals(renderedConfiguration);
        }

        void updatePlainContent(DisplayItem item, HookSettings settings) {
            TextView textView = (TextView) content;
            CharSequence bound = textView.getText();
            boolean rawChanged = !TextUtils.equals(renderedText, item.text);
            CharSequence text = bound;
            if (rawChanged) text = settings.islandRichText ? FocusRichText.apply(item.text) : item.text;
            if (rawChanged && !marqueeProgress.displays(text)) saveMarqueePosition();
            // 同文也记录最新代次，避免后续改变时沿用过期的规则等待窗口。
            FocusMarqueeProgress next = FocusMarqueeProgress.updateLiveText(marqueeProgress,
                    item.key, item.postTime, text.toString(), settings.marqueeBounce,
                    settings.marqueeDelayMs, item.ruleSnapshotGeneration >= 0,
                    item.rulePayloadDigest != null, SystemClock.uptimeMillis());
            if (rawChanged && !FocusRichText.displays(bound, text)) textView.setText(text);
            // 部分更新让当前动画继续，布局变化时才调整范围。整段替换从可见开头重新计时。
            if (next != marqueeProgress) {
                resetMarquee();
                requestLayout();
            }
            marqueeProgress = next;
            if (rawChanged && bannerClicks) setContentDescription("展开焦点通知：" + item.text);
            boolean clickChanged = !java.util.Objects.equals(currentContentIntent, item.contentIntent);
            if (clickChanged) cancelContentGesture();
            currentContentIntent = item.contentIntent;
            updatePlainIcon(item, settings);
            if (clickChanged) {
                bindClick(textView, item);
                if (iconView != null) bindClick(iconView, item);
            }
            LayoutParams params = (LayoutParams) textView.getLayoutParams();
            if (params.getMarginStart() != contentInsetPx) {
                params.setMarginStart(contentInsetPx);
                textView.setLayoutParams(params);
            }
        }

        private void updatePlainIcon(DisplayItem item, HookSettings settings) {
            boolean usingDark = isNightMode() && item.iconDark != null;
            Icon icon = usingDark ? item.iconDark : item.icon;
            boolean tint = usingDark ? item.tintIconDark : item.tintIcon;
            boolean island = usingDark ? item.islandIconDark : item.islandIcon;
            // 保留原图标及布局。无法确认图标相同时，只更新图标自己的 View。
            boolean existing = iconView != null;
            if (existing && currentIcon == icon && tintCurrentIcon == tint && currentIslandIcon == island
                    && item.iconCaptureSample == null) return;
            contentInsetPx = dividerInsetPx;
            int size = 0;
            if (icon != null) {
                try {
                    size = FocusIconStyler.statusBarSizePx(getContext(), settings.focusIconSizeDp);
                    FocusIconStyler.Result result = FocusIconStyler.loadAtSize(getContext(),
                            icon, island, tint, currentTint, size, settings.iconDominantColorPercent);
                    if (result == null) throw new IllegalStateException("Icon.loadDrawable returned null");
                    if (!existing) {
                        iconView = new ImageView(getContext());
                        iconView.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                        LayoutParams params = new LayoutParams(size, size, Gravity.CENTER_VERTICAL | Gravity.START);
                        params.setMarginStart(dividerInsetPx);
                        addView(iconView, content == null ? getChildCount() : indexOfChild(content), params);
                        bindClick(iconView, item);
                    }
                    iconView.setImageDrawable(result.drawable);
                    currentIcon = icon;
                    currentIconSizePx = size;
                    tintCurrentIcon = tint;
                    currentIslandIcon = island;
                    int gap = FocusSystemDimensions.iconTextGapPx(getContext(),
                            settings.focusIconTextGapDp, FocusRestoreSettings.HOOK_MODE_OS4);
                    contentInsetPx = FocusContentGeometry.textStart(dividerInsetPx, size, gap);
                    if (!existing) logger.log("OS4 focus icon attached key=" + item.key
                            + " tintRequested=" + tint + " tintApplied=" + result.tintApplied
                            + " island=" + island + " sizePx=" + size);
                    if (item.iconCaptureSample != null) {
                        logger.log("DIAG small-icon sample=" + item.iconCaptureSample
                                + " stage=os4-render tintApplied=" + result.tintApplied);
                    }
                    return;
                } catch (Throwable failure) {
                    logger.error("OS4 load focus icon key=" + item.key, failure);
                }
            }
            if (iconView != null) removeView(iconView);
            iconView = null;
            currentIcon = null;
            currentIconSizePx = 0;
            tintCurrentIcon = false;
            currentIslandIcon = false;
        }

        private void bindClick(View target, DisplayItem item) {
            if (bannerClicks || blockClicks) return;
            if (notificationRowClicks) {
                target.setOnClickListener(view -> {
                    if (currentTarget()) itemFactory.clickNotificationRow(currentNotificationEntry, currentItemKey);
                });
            } else if (item.contentIntent != null) {
                target.setOnClickListener(view -> {
                    if (currentTarget() && currentContentIntent != null) send(currentContentIntent, currentItemKey);
                });
            } else {
                target.setOnClickListener(null);
                target.setClickable(false);
            }
        }

        private boolean isNightMode() {
            return (getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        }

        private void applyOverlapClipping(boolean overlap) {
            setClipChildren(!overlap);
            setClipToPadding(!overlap);
            if (overlap && overlapParent == null && getParent() instanceof ViewGroup) {
                overlapParent = (ViewGroup) getParent();
                parentClipChildren = overlapParent.getClipChildren();
                parentClipToPadding = overlapParent.getClipToPadding();
                // 负间距由用户明确选择，允许在时间与焦点之间重叠，不改变外层状态栏裁切。
                overlapParent.setClipChildren(false);
                overlapParent.setClipToPadding(false);
            } else if (!overlap && overlapParent != null) {
                overlapParent.setClipChildren(parentClipChildren);
                overlapParent.setClipToPadding(parentClipToPadding);
                overlapParent = null;
            }
        }

        private void cancelContentGesture() {
            longPressGesture.invalidateTarget();
            cancelPendingInputEvents();
            setPressed(false);
            if (content instanceof TextView) content.setPressed(false);
            if (iconView != null) iconView.setPressed(false);
            bannerGestureCancelled = true;
        }

        void clearContent() {
            clearContent(false);
        }

        private void clearContent(boolean preserveBannerGesture) {
            renderedText = null;
            renderedItem = null;
            renderedSettings = null;
            renderedConfiguration = null;
            if (!preserveBannerGesture) cancelContentGesture();
            resetMarquee();
            marqueeProgress = null;
            removeAllViews();
            content = null;
            divider = null;
            iconView = null;
            tintCurrentIcon = false;
            currentIslandIcon = false;
            currentIcon = null;
            currentIconSizePx = 0;
            displayWidthPx = 0;
            naturalWidthPx = 0;
            contentInsetPx = 0;
            dividerInsetPx = 0;
            overlapStartPx = 0;
            dividerOverlap = false;
            applyOverlapClipping(false);
            bannerClicks = false;
            notificationRowClicks = false;
            longPressClicks = false;
            currentItemKey = null;
            currentNotificationEntry = null;
            currentContentIntent = null;
            setClickable(false);
            setFocusable(false);
            setContentDescription(null);
        }

        private void saveMarqueePosition() {
            if (marqueeProgress != null && animator != null && animator.isStarted()) {
                marqueeProgress.save((Float) animator.getAnimatedValue(), animator.getAnimatedFraction());
            }
        }

        private void pauseMarquee() {
            // 状态栏短暂收窄或被父层隐藏时保留像素位置和往返方向，旧布局的回调不能再启动。
            marqueeLayout.clear();
            saveMarqueePosition();
            cancelMarquee();
        }

        private void resetMarquee() {
            marqueeLayout.clear();
            cancelMarquee();
            if (content != null) content.setTranslationX(0f);
        }

        private void cancelMarquee() {
            if (pendingAnimation != null) {
                removeCallbacks(pendingAnimation);
                pendingAnimation = null;
            }
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
        }

        private void startScroll(boolean bounce, View child, long revision) {
            // 旧内容或旧测量的回调不能消费新一轮视口，也不能清掉新回调的引用。
            if (!marqueeLayout.isCurrent(child, revision) || content != child) return;
            pendingAnimation = null;
            if (!isAttachedToWindow() || !isShown()) return;
            if (iconOnly) return;
            android.view.accessibility.AccessibilityManager accessibility = getContext().getSystemService(
                    android.view.accessibility.AccessibilityManager.class);
            if (!ValueAnimator.areAnimatorsEnabled()
                    || (accessibility != null && accessibility.isTouchExplorationEnabled())) {
                child.setTranslationX(0f);
                return;
            }
            if (isLayoutRequested() || child.isLayoutRequested()) {
                // 等现有布局请求完成后由 onLayout 重新安排，不轮询也不使用尚未更新的宽度。
                marqueeLayout.clear();
                return;
            }
            int distance = scrollDistance(child);
            if (distance <= 0) {
                child.setTranslationX(0f);
                logger.log("OS4 marquee not needed contentWidth=" + child.getMeasuredWidth()
                        + " hostWidth=" + getWidth() + " maxWidthPx=" + maxWidthPx
                        + " contentInsetPx=" + contentInsetPx);
                return;
            }
            float direction = getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? 1f : -1f;
            animator = bounce
                    ? ValueAnimator.ofFloat(0f, direction * distance, 0f)
                    : ValueAnimator.ofFloat(0f, direction * distance);
            animationDistance = distance;
            animationDirection = direction;
            animator.setDuration(marqueeProgress == null ? FocusMarqueeProgress.duration(distance)
                    : marqueeProgress.durationAtCurrentSpeed(distance));
            animator.setInterpolator(new LinearInterpolator());
            animator.setRepeatCount(ValueAnimator.INFINITE);
            animator.addUpdateListener(value -> {
                if (animator == value && content == child
                        && getVisibility() == View.VISIBLE) {
                    child.setTranslationX((Float) value.getAnimatedValue());
                }
            });
            if (marqueeProgress != null) animator.setCurrentFraction(marqueeProgress.fraction(distance));
            animator.start();
            logger.log("OS4 marquee started distance=" + distance + " bounce=" + bounce
                    + " contentWidth=" + child.getMeasuredWidth()
                    + " hostWidth=" + getWidth() + " maxWidthPx=" + maxWidthPx);
        }

        private int scrollDistance(View child) {
            int availableWidth = Math.max(1, displayWidthPx - contentInsetPx);
            int distance = child.getMeasuredWidth() - availableWidth;
            if (distance <= 0 && child instanceof TextView) {
                TextView text = (TextView) child;
                distance = Math.round(text.getPaint().measureText(String.valueOf(text.getText())))
                        - availableWidth + text.getPaddingLeft() + text.getPaddingRight();
            }
            return distance;
        }

        void updateDividerTint() {
            if (divider != null && divider.getBackground() instanceof FocusDividerDrawable) {
                ((FocusDividerDrawable) divider.getBackground()).setColor(currentTint);
            }
        }

        void refreshTintedIcon() {
            if (iconView == null || currentIcon == null || !tintCurrentIcon) return;
            try {
                FocusIconStyler.Result result = FocusIconStyler.loadAtSize(getContext(), currentIcon,
                        currentIslandIcon, true, currentTint, currentIconSizePx,
                        itemFactory.settings().iconDominantColorPercent);
                if (result != null) iconView.setImageDrawable(result.drawable);
            } catch (Throwable throwable) {
                logger.error("OS4 refresh tinted island icon", throwable);
            }
        }

        @Override
        protected void onConfigurationChanged(Configuration newConfig) {
            super.onConfigurationChanged(newConfig);
            renderBest();
        }

        @Override
        protected boolean drawChild(Canvas canvas, View child, long drawingTime) {
            if (child != content) {
                return super.drawChild(canvas, child, drawingTime);
            }
            // 负间距允许分隔线/整组焦点向时间靠近，不代表允许跑马灯穿过固定图标。
            // 起点为负也保留该边界，由宿主dispatchDraw处理外侧允许的绘制区域。
            int boundary = FocusContentGeometry.textClipBoundary(getWidth(), contentInsetPx,
                    getLayoutDirection() == View.LAYOUT_DIRECTION_RTL);
            int saveCount = canvas.save();
            try {
                if (getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) {
                    canvas.clipRect(0, 0, boundary, getHeight());
                } else {
                    canvas.clipRect(boundary, 0, getWidth(), getHeight());
                }
                return super.drawChild(canvas, child, drawingTime);
            } finally {
                canvas.restoreToCount(saveCount);
            }
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent event) {
            if (!currentTarget()) {
                longPressGesture.invalidateTarget();
                return true;
            }
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                expandedBlankGesture = FocusContentGeometry.outsideTextViewport(event.getX(),
                        getWidth(), displayWidthPx, contentInsetPx,
                        getLayoutDirection() == View.LAYOUT_DIRECTION_RTL);
            }
            HookSettings settings = itemFactory.settings();
            try {
                if (longPressGesture.onEvent(event, longPressClicks
                        && settings.longPressNotificationRowClick,
                        Math.round(settings.longPressSeconds * 1000f))) return true;
                boolean handled = super.dispatchTouchEvent(event);
                return handled || longPressGesture.tracking();
            } finally {
                if (event.getActionMasked() == MotionEvent.ACTION_UP
                        || event.getActionMasked() == MotionEvent.ACTION_CANCEL) expandedBlankGesture = false;
            }
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent event) {
            // 正文起侧和扩展空白交给宿主点击，避免误点已被裁掉的RemoteViews按钮。
            return blockClicks || bannerClicks || notificationRowClicks || expandedBlankGesture
                    || super.onInterceptTouchEvent(event);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (blockClicks) return true;
            // 两种短按入口共用系统点击状态，CANCEL 后不能再因 UP 打开换绑的新通知。
            if (bannerClicks || notificationRowClicks) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    bannerDownX = event.getX();
                    bannerDownY = event.getY();
                    bannerGestureCancelled = false;
                } else if (action == MotionEvent.ACTION_CANCEL) {
                    bannerGestureCancelled = true;
                } else if (!bannerGestureCancelled
                        && (action == MotionEvent.ACTION_POINTER_DOWN
                        || (action == MotionEvent.ACTION_MOVE
                        && (Math.abs(event.getX() - bannerDownX) > bannerTouchSlop
                        || Math.abs(event.getY() - bannerDownY) > bannerTouchSlop)))) {
                    bannerGestureCancelled = true;
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    try { super.onTouchEvent(cancel); }
                    finally { cancel.recycle(); }
                    return true;
                } else if (bannerGestureCancelled) {
                    return true;
                }
                // Let the host's normal click/accessibility path perform the request.
                return super.onTouchEvent(event);
            }
            return super.onTouchEvent(event);
        }

        @Override
        public boolean performClick() {
            if (!currentTarget()) return true;
            if (bannerClicks) {
                super.performClick();
                Object entry = currentNotificationEntry;
                String key = currentItemKey;
                boolean current;
                synchronized (items) {
                    DisplayItem item = items.get(key);
                    current = item != null && item.notificationEntry == entry;
                }
                if (current) {
                    boolean accepted = itemFactory.showFocusBanner(this, entry, key);
                    logger.log("OS4 independent banner request key=" + key
                            + " accepted=" + accepted);
                } else {
                    logger.log("OS4 independent banner rejected key=" + key + " reason=stale-entry");
                }
                return true;
            }
            if (notificationRowClicks) {
                super.performClick();
                if (!itemFactory.clickNotificationRow(currentNotificationEntry, currentItemKey)
                        && currentContentIntent != null) {
                    send(currentContentIntent, currentItemKey);
                }
                return true;
            }
            // 旧版直接打开也覆盖容器空白区域；沿用同一条 intent，不复制子控件逻辑。
            if (!blockClicks && currentContentIntent != null) {
                super.performClick();
                send(currentContentIntent, currentItemKey);
                return true;
            }
            return super.performClick();
        }

        @Override
        protected void onDetachedFromWindow() {
            clearContent();
            super.onDetachedFromWindow();
        }

        @Override protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            DisplayItem item = renderedItem;
            long generation = renderGeneration;
            if (marqueeProgress != null) {
                if (visibility != View.VISIBLE) pauseMarquee();
                else if (isShown()) requestLayout();
            }
            if (visibility == View.VISIBLE && item != null) {
                postOnAnimation(() -> commitDisplayed(this, item, generation));
            }
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            lastWidthMeasureSpec = widthMeasureSpec;
            int unlimitedWidth = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            super.onMeasure(unlimitedWidth, heightMeasureSpec);
            naturalWidthPx = getMeasuredWidth();
            int availableWidth = Integer.MAX_VALUE;
            int mode = MeasureSpec.getMode(widthMeasureSpec);
            if (mode != MeasureSpec.UNSPECIFIED) {
                availableWidth = MeasureSpec.getSize(widthMeasureSpec);
            }
            int budget = Math.min(maxWidthPx, availableWidth);
            iconOnly = FocusAdaptiveWidth.iconOnly(itemFactory.settings().adaptiveFocusWidth,
                    iconView != null && content instanceof TextView, budget, contentInsetPx,
                    content instanceof TextView ? Math.round(((TextView) content).getTextSize() * 3f) : 0);
            if (content != null && content instanceof TextView) content.setVisibility(iconOnly ? View.INVISIBLE : View.VISIBLE);
            // 默认按原有显示宽度布局；自定义触控只补空白，不扩大正文或滚动视口。
            displayWidthPx = FocusTouchWidth.measured(getMeasuredWidth(), 0,
                    maxWidthPx, availableWidth);
            int width = FocusTouchWidth.measured(getMeasuredWidth(), touchWidthPx,
                    maxWidthPx, availableWidth);
            if (iconOnly) {
                width = Math.max(1, Math.min(budget, contentInsetPx));
                displayWidthPx = width;
            }
            setMeasuredDimension(width, getMeasuredHeight());
        }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            DisplayItem displayed = renderedItem;
            if (displayed != null) commitDisplayed(this, displayed, renderGeneration);
            View child = content;
            if (child == null) return;
            if (iconOnly || displayWidthPx <= 0 || getWidth() <= 0
                    || (marqueeProgress != null && !isShown())) {
                if (marqueeProgress != null) pauseMarquee();
                else resetMarquee();
                return;
            }
            long revision = marqueeLayout.update(child, child.getMeasuredWidth(),
                    displayWidthPx, contentInsetPx, getWidth());
            if (revision == 0L) return;
            float direction = getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? 1f : -1f;
            int distance = marqueeProgress == null ? 0 : scrollDistance(child);
            if (marqueeProgress != null && animator != null && animator.isStarted()
                    && animationDistance == distance && animationDirection == direction) return;
            // 旧布局回调仍作废。首帧先放在新视口允许的位置，避免排队启动期间闪回开头。
            saveMarqueePosition();
            cancelMarquee();
            long delay = marqueeDelayMs;
            if (marqueeProgress != null) {
                child.setTranslationX(direction * marqueeProgress.position(distance));
                delay = marqueeProgress.remainingDelay(SystemClock.uptimeMillis());
            } else {
                child.setTranslationX(0f);
            }
            if (BuildConfig.DEBUG) logger.log("DIAG OS4 focus layout key=" + currentItemKey
                    + " revision=" + revision + " naturalContentPx=" + child.getMeasuredWidth()
                    + " naturalGroupPx=" + naturalWidthPx
                    + " displayPx=" + displayWidthPx + " hostPx=" + getWidth()
                    + " contentViewportPx=" + Math.max(0, displayWidthPx - contentInsetPx)
                    + " contentType=" + child.getClass().getName()
                    + " textViewportPx=" + (child instanceof TextView
                            ? FocusContentGeometry.visibleTextWidth(child.getMeasuredWidth(),
                                    ((TextView) child).getCompoundPaddingLeft(),
                                    ((TextView) child).getCompoundPaddingRight(), 0,
                                    Math.max(0, displayWidthPx - contentInsetPx)) : -1)
                    + " iconPx=" + (iconView == null ? 0 : currentIconSizePx)
                    + " contentInsetPx=" + contentInsetPx
                    + " touchPx=" + touchWidthPx + " maxPx=" + maxWidthPx
                    + " density=" + getResources().getDisplayMetrics().density
                    + " fontScale=" + getResources().getConfiguration().fontScale
                    + " direction=" + getLayoutDirection()
                    + " textSizePx=" + (child instanceof TextView ? ((TextView) child).getTextSize() : -1f)
                    + " parentWidthSpec=" + MeasureSpec.toString(lastWidthMeasureSpec));
            pendingAnimation = () -> startScroll(marqueeBounce, child, revision);
            if (!postDelayed(pendingAnimation, delay)) {
                pendingAnimation = null;
                marqueeLayout.clear();
                child.setTranslationX(0f);
                logger.log("OS4 marquee scheduling rejected; showing static text");
                return;
            }
            logger.log("OS4 marquee scheduled key=" + currentItemKey + " delayMs=" + delay
                    + " bounce=" + marqueeBounce);
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            int save = canvas.save();
            try {
                int width = Math.min(getWidth(), displayWidthPx);
                if (getLayoutDirection() == View.LAYOUT_DIRECTION_RTL) {
                    canvas.clipRect(getWidth() - width, 0, getWidth() - overlapStartPx, getHeight());
                } else {
                    canvas.clipRect(overlapStartPx, 0, width, getHeight());
                }
                super.dispatchDraw(canvas);
            } finally {
                canvas.restoreToCount(save);
            }
        }
    }

    private void send(PendingIntent intent, String key) {
        FocusHostView host = focusHost;
        if (host == null || !TextUtils.equals(key, host.currentItemKey) || !host.currentTarget()) return;
        try {
            intent.send();
            logger.log("OS4 focus click sent key=" + key);
        } catch (PendingIntent.CanceledException exception) {
            logger.error("OS4 focus click canceled key=" + key, exception);
        }
    }
}
