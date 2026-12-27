/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.LinkedHashMap;
import java.util.Map;

import io.github.imkani.focusrestore.FocusIconResolver.SelectedFocusIcon;

import static io.github.imkani.focusrestore.FocusHookDiagnostics.debug;
import static io.github.imkani.focusrestore.FocusHookDiagnostics.error;
import static io.github.imkani.focusrestore.DebugText.preview;
import static io.github.imkani.focusrestore.FocusReflection.booleanFieldOr;
import static io.github.imkani.focusrestore.FocusReflection.fieldOrNull;
import static io.github.imkani.focusrestore.FocusReflection.stringValue;

/** 设备通知的 ROM 接入、投递代次、充电生命周期与 OS3 验证重试。 */
final class DeviceFocusHooks {
    interface Environment {
        ClassLoader loader();
        Context context();
        Handler handler();
        int mode();
        boolean ready();
    }

    void cancelPoster() {
        if (deviceNotificationFocusPoster != null) deviceNotificationFocusPoster.cancel();
    }

    private static final String SYSTEM_UI = "com.android.systemui";
    private final Environment environment;
    private final HookInstaller hookInstaller;
    // 保留原入口监视器，投递、到期及配置补装沿用原锁顺序。
    private final Object eventLock;
    private final FocusIconResolver iconResolver;
    private final FocusHookDiagnostics diagnostics;
    private final FocusExpiryCoordinator expiry;
    private final NotificationEntryIndex entryIndex;
    private final Function<Object, FocusData> promptInspector;
    private final Supplier<Object> currentPromptController;
    private final Predicate<Object> entryAllowed;
    private final Consumer<String> promptDump;

    DeviceFocusHooks(Environment environment, HookInstaller hookInstaller, Object eventLock,
            FocusIconResolver iconResolver, FocusHookDiagnostics diagnostics, FocusExpiryCoordinator expiry,
            NotificationEntryIndex entryIndex, Function<Object, FocusData> promptInspector,
            Supplier<Object> currentPromptController, Predicate<Object> entryAllowed, Consumer<String> promptDump) {
        this.environment = environment;
        this.hookInstaller = hookInstaller;
        this.eventLock = eventLock;
        this.iconResolver = iconResolver;
        this.diagnostics = diagnostics;
        this.expiry = expiry;
        this.entryIndex = entryIndex;
        this.promptInspector = promptInspector;
        this.currentPromptController = currentPromptController;
        this.entryAllowed = entryAllowed;
        this.promptDump = promptDump;
    }

    /** 设备通知的构造焦点通知通路；首次使用时创建。 */
    private DeviceNotificationFocusPoster deviceNotificationFocusPoster;

    /** 跟踪设备通知投递代次，OS3 仅对仍有效的本次投递重试显示。 */
    private long deviceFocusPostGeneration;

    private long deviceFocusDeliveredGeneration = -1;

    private int pendingDeviceFocusId = -1;

    // 主线程负责重试，同代只排一次；新的设备事件仍由原投递生命周期推进。
    private long os3DevicePromptRetrySequence = -1L;

    private String activeDeviceEventId;

    private long deviceChargeDeadline;

    private long lastDeviceChargeUpdate;

    private boolean deviceChargeSessionClosed;

    /** 同一同步命令经过 listener / StrongToast 时只投递一次；不按文案或时间猜测并吞掉后续事件。 */
    private final ThreadLocal<Boolean> deviceConversionPosted = new ThreadLocal<>();

    private volatile WeakReference<Object> deviceListenerRef = new WeakReference<>(null);

    private final DeviceChargingEventPolicy deviceChargingPolicy = new DeviceChargingEventPolicy();

    boolean isPendingOS3DeviceEntry(Object entry) {
        Object candidate = FocusReflection.notificationEntrySbn(entry);
        if (!(candidate instanceof android.service.notification.StatusBarNotification)) return false;
        android.service.notification.StatusBarNotification sbn =
                (android.service.notification.StatusBarNotification) candidate;
        if (!SYSTEM_UI.equals(sbn.getPackageName()) || sbn.getUid() != android.os.Process.myUid()) return false;
        Notification notification = sbn.getNotification();
        Bundle extras = notification == null ? null : notification.extras;
        if (extras == null || !extras.getBoolean(DeviceNotificationFocusPoster.EXTRA_MODULE_MARKER, false)) return false;
        long sequence = extras.getLong(DeviceNotificationFocusPoster.EXTRA_POST_SEQUENCE, -1L);
        return sequence > 0L && isPendingDeviceFocus(sbn.getId(), sequence);
    }

    /**
     * 诊断：打印状态栏视图树（类名 / id / 可见性 / 尺寸 / 透明度 / 背景色）。
     *
     * <p>用于定位"屏蔽超级岛后仍然全黑显示脑门"的绘制者：插件岛通路与
     * {@code DisplayCutoutBaseView.drawCutouts} 经日志确认都未被调用，需要直接看视图树。
     */
    void hookStatusBarTreeDump() {
        hookTreeDump("com.android.systemui.statusbar.phone.MiuiPhoneStatusBarView");
        hookTreeDump("com.android.systemui.statusbar.phone.PhoneStatusBarView");
    }

    private void hookTreeDump(String className) {
        Class<?> owner = FocusReflection.findClass(environment.loader(), className);
        if (owner == null) {
            FocusHookDiagnostics.log("status bar tree dump skipped: " + className + " missing");
            return;
        }
        hookInstaller.allMethods(owner, "onFinishInflate", new FocusHookCallback() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!(param.thisObject instanceof View)) return;
                View root = (View) param.thisObject;
                root.post(() -> {
                    FocusHookDiagnostics.log("status bar tree root=" + className);
                    dumpViewTree(root, 0, new StringBuilder());
                });
            }
        });
    }

    private void dumpViewTree(View view, int depth, StringBuilder indent) {
        if (view == null || depth > 6) return;
        FocusHookDiagnostics.log(indent + view.getClass().getSimpleName()
                + " id=" + viewId(view)
                + " vis=" + view.getVisibility()
                + " " + view.getWidth() + "x" + view.getHeight()
                + " alpha=" + view.getAlpha()
                + " bg=" + backgroundDescription(view.getBackground())
                + " drawable=" + imageDrawableDescription(view));
        if (!(view instanceof android.view.ViewGroup)) return;
        android.view.ViewGroup group = (android.view.ViewGroup) view;
        indent.append("  ");
        for (int index = 0; index < group.getChildCount(); index++) {
            dumpViewTree(group.getChildAt(index), depth + 1, indent);
        }
        indent.setLength(indent.length() - 2);
    }

    private String viewId(View view) {
        int id = view.getId();
        if (id == View.NO_ID) return "-";
        try {
            return view.getResources().getResourceEntryName(id);
        } catch (Throwable t) {
            return "0x" + Integer.toHexString(id);
        }
    }

    private String backgroundDescription(android.graphics.drawable.Drawable background) {
        if (background == null) return "null";
        if (background instanceof android.graphics.drawable.ColorDrawable) {
            return "Color#"
                    + Integer.toHexString(((android.graphics.drawable.ColorDrawable) background).getColor());
        }
        return background.getClass().getSimpleName();
    }

    private String imageDrawableDescription(View view) {
        if (!(view instanceof android.widget.ImageView)) return "-";
        return backgroundDescription(((android.widget.ImageView) view).getDrawable());
    }

    /**
     * 接口事实来源：K80u SystemUI 17.03.260226.r 的 CommandQueueDelegate.setStatus、
     * DeviceNotificationListenerImpl.handleDeviceNotification、DynamicIslandPluginController.onPluginLoaded。
     * 接口来自小米 SystemUI，私有协议许可未确认。
     * 岛关闭时 ROM 不注册设备通知 listener，所以命令入口与内容模型入口必须同时覆盖。
     */
    void hookDeviceNotificationConversion() {
        hookDeviceEntry("com.miui.systemui.statusbar.CommandQueueDelegate", "setStatus", true);
        hookDeviceEntry("com.android.systemui.devicenotification.listener.DeviceNotificationListenerImpl",
                "handleDeviceNotification", false);
        hookDeviceNotificationRemoval();
        hookDeviceBatteryUpdates();
    }

    /** 岛关闭后原电池 callback 不注册；从 ROM 全局电池入口取得真实厂商状态，而不是猜广播扩展字段。 */
    private void hookDeviceBatteryUpdates() {
        try {
            Class<?> listener = FocusReflection.findClass(environment.loader(),
                    "com.android.systemui.devicenotification.listener.DeviceNotificationListenerImpl");
            if (listener != null) hookInstaller.constructors(listener, new FocusHookCallback() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    deviceListenerRef = new WeakReference<>(param.thisObject);
                    debug("device stage=battery listener=captured");
                }
            });
            Class<?> monitor = FocusReflection.findClass(environment.loader(), "com.android.keyguard.KeyguardUpdateMonitor");
            if (monitor == null) {
                debug("device stage=install battery result=monitor-missing");
                return;
            }
            int count = hookInstaller.allMethods(monitor, "handleBatteryUpdate", new FocusHookCallback() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length == 0 || param.args[0] == null) return;
                    try { handleDeviceBatteryUpdate(param.args[0]); }
                    catch (Throwable error) { FocusHookDiagnostics.error("device battery update", error); }
                }
            }).size();
            debug("device stage=install battery hooks=" + count);
        } catch (Throwable error) { error("device battery hook", error); }
    }

    private void handleDeviceBatteryUpdate(Object status) throws Exception {
        synchronized (eventLock) {
            if (!environment.ready()) return;
            Integer plugged = deviceBatteryInt(status, "plugged");
            Integer state = deviceBatteryInt(status, "status");
            Integer level = deviceBatteryInt(status, "level");
            Integer wire = deviceBatteryInt(status, "wireState");
            Integer speed = deviceBatteryInt(status, "chargeSpeed");
            Integer watts = deviceBatteryInt(status, "maxChargingWattage");
            if (plugged == null || state == null || level == null || wire == null) {
                debug("device stage=battery result=required-field-missing");
                return;
            }
            int chargeSpeed = speed == null ? 0 : speed;
            DeviceChargingEventPolicy.Event event = deviceChargingPolicy.observe(plugged, state,
                    chargeSpeed, watts == null ? 0 : watts, wire);
            debug("device stage=battery event=" + event + " plugged=" + plugged + " status=" + state
                    + " level=" + level + " wire=" + wire + " speed=" + speed + " watts=" + watts);
            if (event == DeviceChargingEventPolicy.Event.CANCEL) {
                deviceChargeSessionClosed = true;
                cancelDeviceCharge("battery-disconnected");
                return;
            }
            if (event == DeviceChargingEventPolicy.Event.START) {
                deviceChargeSessionClosed = false;
                deviceChargeDeadline = 0L;
            }
            if (environment.mode() != FocusRestoreSettings.HOOK_MODE_OS4) return;
            if (event != DeviceChargingEventPolicy.Event.START && event != DeviceChargingEventPolicy.Event.UPDATE) return;
            // 已超时的充电提示不因普通电池状态变化重新弹出；只有新接电事件启动新提示。
            if (event == DeviceChargingEventPolicy.Event.UPDATE && !"charge".equals(activeDeviceEventId)
                    && (deviceChargeSessionClosed || deviceChargeDeadline == 0L
                    || SystemClock.elapsedRealtime() >= deviceChargeDeadline)) {
                debug("device stage=battery result=update-without-active-charge");
                return;
            }
            boolean wireless = wire == 10;
            long chargeWindowMs = wireless ? 10000L : 5000L;
            if (event == DeviceChargingEventPolicy.Event.START) {
                deviceChargeDeadline = SystemClock.elapsedRealtime() + chargeWindowMs;
            }
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("notifyId", "charge");
            metadata.put("package_name", "miui.systemui.plugin");
            metadata.put("duration", wireless ? 10000L : 5000L);
            DeviceNotificationPayload payload = null;
            Object listener = deviceListenerRef.get();
            if (listener != null) {
                try {
                    Method builder = findChargeModelBuilder(listener.getClass(), status.getClass());
                    if (builder == null) {
                        debug("device stage=battery-model result=builder-method-missing runtime="
                                + status.getClass().getName());
                        throw new NoSuchMethodException("structModelForCharge");
                    }
                    int modelType = chargeSpeed == 0 ? 0 : chargeSpeed == 3 ? 2 : 1;
                    Object model = builder.invoke(listener, Integer.toString(level), modelType, status);
                    payload = DeviceNotificationPayload.read(model, metadata, true,
                            message -> debug("device stage=battery-model " + message));
                    debug("device stage=battery-model result=" + (model == null ? "null" : "rom-builder")
                            + " type=" + modelType);
                } catch (Throwable error) {
                    debug("device stage=battery-model result=builder-failed error=" + error);
                }
            } else debug("device stage=battery-model result=listener-unavailable");
            if (payload == null || TextUtils.isEmpty(payload.text)) {
                Context context = environment.context();
                if (context == null) {
                    debug("device stage=battery-resource result=context-not-ready");
                    return;
                }
                String resource = chargeSpeed == 0 ? "strong_toast_charging" : "strong_toast_quick_charging";
                int id = context.getResources().getIdentifier(resource, "string", SYSTEM_UI);
                debug("device stage=battery-resource name=" + resource + " id=" + id);
                if (id == 0 || level < 0 || level > 100) {
                    debug("device stage=battery-resource result=resource-or-level-invalid");
                    return;
                }
                payload = DeviceNotificationPayload.chargingResource(context.getString(id), level, wireless);
            }
            postDevicePayload(payload, "batteryFallback");
        }
    }

    private Integer deviceBatteryInt(Object status, String field) {
        Object value = readField(status, field);
        if (value instanceof Number) return ((Number) value).intValue();
        debug("device stage=battery-field name=" + field + " result=missing-or-invalid");
        return null;
    }

    private Method findChargeModelBuilder(Class<?> listenerClass, Class<?> statusClass) {
        for (Method method : listenerClass.getDeclaredMethods()) {
            Class<?>[] parameters = method.getParameterTypes();
            if (!"structModelForCharge".equals(method.getName()) || parameters.length != 3
                    || parameters[0] != String.class || parameters[1] != int.class
                    || !parameters[2].isAssignableFrom(statusClass)) continue;
            try { method.setAccessible(true); } catch (Throwable ignored) {
                debug("device stage=battery-model method-access=restricted");
            }
            return method;
        }
        return null;
    }

    private void cancelDeviceCharge(String reason) {
        synchronized (eventLock) {
            debug("device stage=cancel reason=" + reason + " active=" + activeDeviceEventId);
            if (!"charge".equals(activeDeviceEventId)) return;
            if (deviceNotificationFocusPoster != null) deviceNotificationFocusPoster.cancel();
            activeDeviceEventId = null;
            pendingDeviceFocusId = -1;
        }
    }

    private void hookDeviceEntry(String className, String methodName, boolean command) {
        try {
            Class<?> owner = FocusReflection.findClass(environment.loader(), className);
            if (owner == null) {
                debug("device stage=install entry=" + className + "." + methodName + " result=class-missing");
                return;
            }
            int count = hookInstaller.allMethods(owner, methodName, new FocusHookCallback() {
                @Override protected void beforeHookedMethod(MethodHookParam param) {
                    if (command && !hasStrongToastAction(param.args)) return;
                    param.setObjectExtra("focusrestore.device.previous", deviceConversionPosted.get());
                    param.setObjectExtra("focusrestore.device.entered", Boolean.TRUE);
                    try {
                        debug("device stage=entry source=" + methodName + " mode=OS" + environment.mode()
                                + " args=" + describeDeviceNotification(param.args));
                        if (!environment.ready()) {
                            debug("device stage=entry source=" + methodName + " result=mode-not-ready");
                            return;
                        }
                        if (Boolean.TRUE.equals(deviceConversionPosted.get())) {
                            debug("device stage=entry source=" + methodName + " result=already-posted-in-command");
                            return;
                        }
                        if (convertDeviceEntry(param.args, command, methodName)) deviceConversionPosted.set(true);
                    } catch (Throwable error) {
                        FocusHookDiagnostics.error("device entry " + methodName, error);
                    }
                }
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (!Boolean.TRUE.equals(param.getObjectExtra("focusrestore.device.entered"))) return;
                    Object previous = param.getObjectExtra("focusrestore.device.previous");
                    if (previous == null) deviceConversionPosted.remove();
                    else deviceConversionPosted.set((Boolean) previous);
                    if (param.hasThrowable()) debug("device stage=entry-return source=" + methodName
                            + " romError=" + param.getThrowable());
                }
            }).size();
            debug("device stage=install entry=" + className + "." + methodName + " hooks=" + count);
        } catch (Throwable error) {
            error("device hook " + className + "." + methodName, error);
        }
    }

    private static boolean hasStrongToastAction(Object[] args) {
        if (args != null) for (Object arg : args) if ("strong_toast_action".equals(arg)) return true;
        return false;
    }

    private Map<String, Object> deviceMetadata(Object[] args) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (args == null) return metadata;
        for (Object arg : args) {
            if (!(arg instanceof Bundle)) continue;
            Bundle bundle = (Bundle) arg;
            for (String key : bundle.keySet()) {
                try {
                    Object value = bundle.get(key);
                    metadata.put(key, value);
                    debug("device stage=bundle key=" + key + " type="
                            + (value == null ? "null" : value.getClass().getName())
                            + " value=" + (value instanceof CharSequence ? preview(value.toString())
                            : value instanceof Number || value instanceof Boolean ? value : "<object>"));
                } catch (Throwable error) {
                    debug("device stage=bundle key=" + key + " result=read-failed error=" + error);
                }
            }
        }
        return metadata;
    }

    private boolean convertDeviceEntry(Object[] args, boolean command, String entry) {
        Map<String, Object> metadata = deviceMetadata(args);
        boolean os4 = environment.mode() == FocusRestoreSettings.HOOK_MODE_OS4;
        DeviceNotificationPayload payload = null;
        DeviceNotificationPayload.Logger logger = message -> debug("device stage=payload entry=" + entry + " " + message);
        if (command) {
            // island_param 仅在岛开启时写入；关闭时 param 的旧 guide 仍包含静音/勿扰文本。
            for (String key : new String[]{"island_param", "param"}) {
                Object json = metadata.get(key);
                debug("device stage=json entry=" + entry + " key=" + key
                        + " available=" + (json instanceof String && !((String) json).isEmpty()));
                if (!(json instanceof String)) continue;
                payload = DeviceNotificationPayload.readJson((String) json, metadata, os4, logger);
                if (payload != null && !TextUtils.isEmpty(payload.text)) break;
            }
        } else if (args != null) {
            for (Object model : args) {
                if (model == null || model instanceof Bundle) continue;
                payload = DeviceNotificationPayload.read(model, metadata, os4, logger);
                if (!TextUtils.isEmpty(payload.text)) break;
            }
        }
        if (payload == null || TextUtils.isEmpty(payload.text)) {
            // OS3 充电通知可只有 Bundle.charge 而没有 guide / island JSON。
            DeviceNotificationPayload charge = DeviceNotificationPayload.read(null, metadata, os4, logger);
            if (!TextUtils.isEmpty(charge.text)) payload = charge;
        }
        return postDevicePayload(payload, entry);
    }

    private boolean postDevicePayload(DeviceNotificationPayload payload, String entry) {
        synchronized (eventLock) {
            if (payload == null || TextUtils.isEmpty(payload.text)) {
                debug("device stage=request entry=" + entry + " result=no-text legacy-fallback=available");
                return false;
            }
            // OS3 的 StrongToast 先于电池回调到达；它没有 OS4 那套接电会话状态，不能把上一条
            // 通知到期后的 closed 标记带到下一次充电提示，否则新接电时只剩竖线甚至完全没有焦点提示。
            boolean os4ChargeLifecycle = environment.mode() == FocusRestoreSettings.HOOK_MODE_OS4;
            // 同时记录模式与会话快照，避免把 OS3 的残留标记误判为 OS4 会话拒绝。
            debug("device stage=session entry=" + entry + " mode=" + environment.mode()
                    + " event=" + payload.eventId + " active=" + activeDeviceEventId
                    + " closed=" + deviceChargeSessionClosed + " deadline=" + deviceChargeDeadline
                    + " now=" + SystemClock.elapsedRealtime()
                    + " pendingId=" + pendingDeviceFocusId);
            if (os4ChargeLifecycle && "charge".equals(payload.eventId) && deviceChargeSessionClosed) {
                debug("device stage=request entry=" + entry + " result=closed-charge-session");
                return false;
            }
            PendingIntent target = payload.target instanceof PendingIntent ? (PendingIntent) payload.target : null;
            debug("device stage=request entry=" + entry + " source=" + payload.source
                    + " text=" + preview(payload.text) + " icon=" + payload.iconName
                    + " duration=" + payload.visibleMs + " target=" + (target != null)
                    + " targetResult=" + (payload.target == null ? "absent" : target == null ? "unsupported-type" : "accepted"));
            boolean update = os4ChargeLifecycle && "charge".equals(payload.eventId)
                    && "charge".equals(activeDeviceEventId);
            boolean chargeRetry = os4ChargeLifecycle && "charge".equals(payload.eventId)
                    && !update && deviceChargeDeadline > 0L;
            long now = SystemClock.elapsedRealtime();
            long duration = payload.visibleMs;
            if (update || chargeRetry) {
                duration = deviceChargeDeadline - now;
                if (duration <= 0L) {
                    deviceChargeSessionClosed = true;
                    cancelDeviceCharge("charge-update-expired");
                    return false;
                }
                if (update && now - lastDeviceChargeUpdate < 200L) {
                    debug("device stage=request entry=" + entry + " result=charge-update-throttled");
                    return true;
                }
            }
            boolean posted = postDeviceFocusNotification(payload.text, payload.iconName, duration,
                    target, update, payload.iconPackage, payload.iconCategory, payload.iconFormat, payload.eventId);
            if (posted) {
                if ("charge".equals(activeDeviceEventId) && !"charge".equals(payload.eventId)) {
                    deviceChargeSessionClosed = true;
                }
                activeDeviceEventId = payload.eventId;
                if ("charge".equals(payload.eventId)) {
                    if (!update && deviceChargeDeadline == 0L) deviceChargeDeadline = now + duration;
                    lastDeviceChargeUpdate = now;
                }
            }
            debug("device stage=request entry=" + entry + " result=" + (posted ? "posted" : "failed"));
            return posted;
        }
    }

    private void hookChargeCleanup(String className, String methodName) {
        try {
            Class<?> owner = FocusReflection.findClass(environment.loader(), className);
            if (owner == null) {
                debug("device stage=install cleanup=" + className + "." + methodName + " result=class-missing");
                return;
            }
            int count = hookInstaller.allMethods(owner, methodName, new FocusHookCallback() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(deviceConversionPosted.get())) {
                        debug("device stage=cleanup source=" + methodName + " result=inside-new-event");
                        return;
                    }
                    cancelDeviceCharge("rom-" + methodName);
                }
            }).size();
            debug("device stage=install cleanup=" + methodName + " hooks=" + count);
        } catch (Throwable error) { error("device cleanup " + methodName, error); }
    }

    private void hookDeviceNotificationRemoval() {
        hookChargeCleanup("com.android.systemui.devicenotification.listener.DeviceNotificationListenerImpl", "clearChargeStatusCache");
        hookChargeCleanup("com.android.systemui.devicenotification.listener.DeviceNotificationListenerImpl", "access$releaseValueAnimation");
        hookChargeCleanup("com.android.systemui.devicenotification.listener.DeviceNotificationListenerImpl$removeChargeIslandRunnable$1", "run");
        try {
            Class<?> owner = FocusReflection.findClass(environment.loader(),
                    "com.android.systemui.statusbar.notification.DynamicIslandController");
            if (owner == null) {
                debug("device stage=install removal result=controller-missing");
                return;
            }
            int count = hookInstaller.allMethods(owner, "removeDynamicIslandView", new FocusHookCallback() {
                @Override protected void afterHookedMethod(MethodHookParam param) {
                    if (param.args.length == 0 || !"charge".equals(param.args[0])) return;
                    debug("device stage=remove event=charge active=" + activeDeviceEventId
                            + " inCommand=" + Boolean.TRUE.equals(deviceConversionPosted.get())
                            + " romError=" + param.getThrowable());
                    // 新充电事件内部可能先撤旧岛；不能因此取消刚发出的替代通知。
                    if (!"charge".equals(activeDeviceEventId)
                            || Boolean.TRUE.equals(deviceConversionPosted.get())) return;
                    if (deviceNotificationFocusPoster != null) deviceNotificationFocusPoster.cancel();
                    activeDeviceEventId = null;
                    pendingDeviceFocusId = -1;
                }
            }).size();
            debug("device stage=install removal hooks=" + count);
        } catch (Throwable error) {
            error("device removal hook", error);
        }
    }

    private String describeDeviceNotification(Object[] args) {
        StringBuilder text = new StringBuilder();
        for (Object argument : args) {
            if (text.length() > 0) text.append(" | ");
            if (argument instanceof Bundle) {
                Bundle bundle = (Bundle) argument;
                text.append("bundle[");
                for (String key : bundle.keySet()) {
                    Object value = bundle.get(key);
                    if (value instanceof String || value instanceof Integer || value instanceof Long
                            || value instanceof Boolean) {
                        text.append(key).append('=').append(value).append(' ');
                    }
                }
                text.append(']');
            } else if (argument == null) {
                text.append("null");
            } else {
                text.append(argument.getClass().getSimpleName())
                        .append('{').append(describeDeviceNotificationModel(argument)).append('}');
            }
        }
        return text.toString();
    }

    private String describeDeviceNotificationModel(Object model) {
        StringBuilder text = new StringBuilder();
        for (String side : new String[]{"getLeft", "getRight"}) {
            Object sideValue = callGetter(model, side);
            if (sideValue == null) continue;
            Object textParams = callGetter(sideValue, "getTextParams");
            Object content = textParams == null ? null : callGetter(textParams, "getText");
            text.append(side).append('=').append(content).append(' ');
        }
        return text.toString().trim();
    }

    private Object callGetter(Object target, String method) {
        if (target == null) return null;
        try {
            return FocusReflection.callMethod(target, method);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 去掉强提示（StrongToast）里那块横跨状态栏的黑色"脑门"。
     *
     * <p>设备通知（充电/静音/勿扰）在 {@code FEATURE_DYNAMIC_ISLAND=false} 时不再走岛，而是走
     * {@code com.miui.toast.MIUIStrongToast}：它自带名为 {@code StrongToastView} 的独立窗口，
     * 其中 {@code mCutOut} 覆盖挖孔、{@code mRoundRect}（{@code com.miui.toast.view.RoundRect}）
     * 画出两端外反圆角的黑色圆角矩形。拦掉 RoundRect 的绘制即可消除黑底，图标与文字不受影响。
     */
    void hideStrongToastMask() {
        try {
            Class<?> roundRect = FocusReflection.findClass(environment.loader(),
                    "com.miui.toast.view.RoundRect");
            if (roundRect == null) {
                FocusHookDiagnostics.log("strong toast mask kept: RoundRect missing");
            } else {
                suppressCutoutDraw(roundRect, "onDraw", "strong-toast-round-rect");
                FocusHookDiagnostics.log("strong toast mask suppressed: RoundRect.onDraw skipped");
            }
        } catch (Throwable t) {
            error("hideStrongToastMask", t);
        }
        suppressStrongToastWindow();
        logStrongToastCalls();
    }

    /**
     * 直接不显示强提示窗口。
     *
     * <p>日志已确认充电时必然走到 {@code showCustomStrongToast → getWindowParam → setValue}，
     * 而 {@code RoundRect.onDraw} 从未被调用，说明那块横跨状态栏的黑条由该窗口内其它视图绘制
     * （候选：{@code mCutOut} / {@code mSTBgFL} / {@code mSTBgCenterIv}）。这里先把窗口整个按掉，
     * 若仍出现黑条，{@code onAttachedToWindow} 上的视图树 dump 会给出确切节点。
     */
    private void suppressStrongToastWindow() {
        Class<?> toast = FocusReflection.findClass(environment.loader(), "com.miui.toast.MIUIStrongToast");
        if (toast == null) {
            FocusHookDiagnostics.log("strong toast window kept: MIUIStrongToast missing");
            return;
        }
        suppressStrongToastShow(toast, "showCustomStrongToast");
        suppressStrongToastShow(toast, "showStrongToast");
        if (!BuildConfig.DEBUG) return;
        hookInstaller.allMethods(toast, "onAttachedToWindow", new FocusHookCallback() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!(param.thisObject instanceof View)) return;
                View root = (View) param.thisObject;
                root.post(() -> {
                    FocusHookDiagnostics.log("strong toast tree:");
                    dumpViewTree(root, 0, new StringBuilder());
                });
            }
        });
    }

    private void suppressStrongToastShow(Class<?> owner, String name) {
        try {
            int hooked = hookInstaller.allMethods(owner, name, new FocusHookCallback() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    // 先按掉窗口：横幅只是替代呈现，它自己失败不能把强提示放回屏幕。
                    param.setResult(null);
                    try {
                        debug("device stage=legacy source=" + name + " " + describeStrongToast(param.args));
                        showDeviceNotificationBanner(param.args);
                    } catch (Throwable t) {
                        error("device notification banner", t);
                    }
                }
            }).size();
            FocusHookDiagnostics.log("strong toast suppression " + name + " hooks=" + hooked);
        } catch (Throwable t) {
            error("suppressStrongToastShow " + name, t);
        }
    }

    /**
     * 读取强提示自带的状态栏内容模型。
     *
     * <p>{@code StrongToastModel.statusBarGuideModel} 就是 ROM 给状态栏/岛准备的内容
     * （left/center/right 各自的 text/textColor 与 iconResName），岛开着时渲染成岛，
     * 关掉后只剩强提示窗口那块黑底。转焦点通知直接复用这份数据，不再自行拼文案。
     */
    private String describeStrongToast(Object[] args) {
        if (args.length == 0 || args[0] == null) return "<no-model>";
        Object model = args[0];
        StringBuilder text = new StringBuilder("category=")
                .append(readField(model, "strongToastCategory"))
                .append(" charge=").append(readField(model, "charge"))
                .append(" rate=").append(readField(model, "chargeRate"))
                .append(" duration=").append(readField(model, "duration"));
        Object guide = readField(model, "statusBarGuideModel");
        if (guide == null) return text.append(" guide=null").toString();
        for (String side : new String[]{"getLeft", "getCenter", "getRight"}) {
            GuidePart part = readGuidePart(guide, side);
            if (part == null) continue;
            text.append(' ').append(side).append("[text=").append(part.text)
                    .append(" color=").append(part.textColor)
                    .append(" icon=").append(part.iconResName)
                    .append(']');
        }
        return text.toString();
    }

    /** 一条 guide 侧栏（left/center/right）里的文本、颜色与图标名；该侧栏缺失时为 null。 */
    private GuidePart readGuidePart(Object guide, String getter) {
        Object side = callGetter(guide, getter);
        if (side == null) return null;
        String text = null;
        Integer textColor = null;
        String iconResName = null;
        Object textParams = callGetter(side, "getTextParams");
        if (textParams != null) {
            Object value = callGetter(textParams, "getText");
            if (value instanceof String && !((String) value).isEmpty()) text = (String) value;
            Object color = callGetter(textParams, "getTextColor");
            if (color instanceof Integer) textColor = (Integer) color;
        }
        Object iconParams = callGetter(side, "getIconParams");
        if (iconParams != null) {
            Object value = callGetter(iconParams, "getIconResName");
            if (value instanceof String && !((String) value).isEmpty()) {
                iconResName = (String) value;
            }
        }
        return new GuidePart(text, textColor, iconResName);
    }

    private Object readField(Object target, String name) {
        if (target == null) return null;
        try {
            return FocusReflection.getObjectField(target, name);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 把强提示携带的状态栏内容改由系统焦点通知呈现。
     *
     * <p>勿扰/静音取 guide 的文本与图标（左右两侧分工：文本在 left，图标在 right），充电没有
     * guide，取 {@code charge} 文案；停留时长取模型的 {@code duration}，点击动作取 {@code target}。
     * 模块按 ROM 的焦点契约构造一条通知（{@link DeviceNotificationFocusPoster}），由系统自己把它
     * 显示在状态栏焦点位。
     */
    private void showDeviceNotificationBanner(Object[] args) {
        if (!environment.ready() || Boolean.TRUE.equals(deviceConversionPosted.get())) {
            debug("device stage=legacy result=" + (!environment.ready() ? "mode-not-ready" : "already-posted-in-command"));
            return;
        }
        convertDeviceEntry(args, false, "strongToastFallback");
    }

    /**
     * 发一条按 ROM 焦点契约构造的通知，让系统自己显示在状态栏焦点位。
     *
     * <p>没有横幅兜底：这条通路不可用时只记录原因（设备通知呈现本就依赖系统焦点通路）。
     */
    private boolean postDeviceFocusNotification(String text, String iconResName, long visibleMs,
                                                PendingIntent target, boolean update,
                                                String iconPackage, String iconCategory, String iconFormat,
                                                String eventId) {
        synchronized (eventLock) {
            Context context = environment.context();
            if (context == null) {
                debug("device stage=post result=context-not-ready");
                return false;
            }
            DeviceNotificationFocusPoster poster = deviceNotificationFocusPoster;
            if (poster == null) {
                poster = new DeviceNotificationFocusPoster(context);
                deviceNotificationFocusPoster = poster;
            }
            if (!poster.isAvailable()) {
                debug("device stage=post result=unavailable");
                return false;
            }
            if (!poster.post(text, iconResName, visibleMs, target, update,
                    iconPackage, iconCategory, iconFormat, eventId)) return false;
            deviceFocusPostGeneration = poster.lastPostSequence();
            pendingDeviceFocusId = poster.lastPostedId();
            final long sequence = deviceFocusPostGeneration;
            final DeviceNotificationFocusPoster activePoster = poster;
            final int id = pendingDeviceFocusId;
            Handler handler = environment.handler();
            if (handler != null && BuildConfig.DEBUG) handler.postDelayed(() -> {
                if (sequence == deviceFocusPostGeneration && id == pendingDeviceFocusId
                        && deviceFocusDeliveredGeneration != sequence) {
                    debug("device stage=delivery result=not-observed-after-1500ms id=" + id
                            + " sequence=" + sequence + " mode=OS" + environment.mode());
                }
            }, 1500L);
            if (handler != null) handler.postDelayed(() -> {
                synchronized (eventLock) {
                    if (sequence != deviceFocusPostGeneration || id != pendingDeviceFocusId) return;
                    debug("device stage=expiry id=" + id + " sequence=" + sequence
                            + " event=" + activeDeviceEventId);
                    boolean expiringCharge = "charge".equals(activeDeviceEventId);
                    activePoster.cancel();
                    activeDeviceEventId = null;
                    pendingDeviceFocusId = -1;
                    if (expiringCharge) deviceChargeSessionClosed = true;
                }
            }, update ? Math.max(1L, visibleMs) : Math.max(1000L, visibleMs));
            return true;
        }
    }

    /**
     * 模块构造的焦点通知进入通知管线后记录 ROM 侧的判定结果。
     *
     * <p>标记是模块自己写进 extras 的，不会与系统或第三方通知冲突。
     */
    void noteConstructedFocusNotification(StatusBarNotification sbn) {
        synchronized (eventLock) {
            Notification notification = sbn.getNotification();
            Bundle extras = notification == null ? null : notification.extras;
            if (extras == null
                    || !extras.getBoolean(DeviceNotificationFocusPoster.EXTRA_MODULE_MARKER, false)) {
                return;
            }
            // 没有待确认的投递时忽略：SystemUI 重启后系统会把历史通知重投一遍，那不是本次投递的证据。
            long sequence = extras.getLong(DeviceNotificationFocusPoster.EXTRA_POST_SEQUENCE, -1L);
            if (deviceFocusPostGeneration == 0 || sbn.getId() != pendingDeviceFocusId
                    || sequence != deviceFocusPostGeneration) {
                debug("device stage=delivery result=stale-or-untracked id=" + sbn.getId()
                        + " sequence=" + sequence + " expected=" + deviceFocusPostGeneration);
                return;
            }
            if (deviceFocusDeliveredGeneration == sequence) return;
            deviceFocusDeliveredGeneration = sequence;
            debug("device stage=delivery result=observed id=" + sbn.getId() + " sequence=" + sequence);
            // 一次真机日志就要能定位失败点，所以把 ROM 的判定与提示内容一起打出来。
            FocusHookDiagnostics.log("device focus notification delivered key=" + sbn.getKey()
                    + describeFocusGates(sbn));
            promptDump.accept(sbn.getKey());
        }
    }

    /**
     * 诊断构造的焦点通知在 ROM 侧的判定结果。
     *
     * <p>{@code mIsFocusNotification} 看模块写的 extras 有没有被 ROM 认下；{@code showOnStatusBar}
     * 是状态栏显示的闸门；{@code ticker} 与 {@code tickerIcon} 是提示最终显示的文字与图标。
     */
    private String describeFocusGates(StatusBarNotification sbn) {
        StringBuilder text = new StringBuilder(" isFocusNotification=")
                .append(booleanFieldOr(sbn, "mIsFocusNotification", false));
        try {
            Class<?> utils = FocusReflection.findClass(environment.loader(),
                    "com.android.systemui.statusbar.notification.utils.FocusUtils");
            if (utils == null) return text.append(" focusUtils=missing").toString();
            Object showOnStatusBar = FocusReflection.callStaticMethod(utils, "showOnStatusBar", sbn);
            // OS4 FocusUtils 已无 getStatusBarTicker；诊断读取已构造的协议字段，不调用缺失接口。
            // 来源：小米 SystemUI 17.03.260226.r / FocusUtils，用户只读 APK MCP；私有许可未确认。
            Object ticker = environment.mode() == FocusRestoreSettings.HOOK_MODE_OS4
                    ? sbn.getNotification().extras.getCharSequence("miui.focus.ticker", "")
                    : FocusReflection.callStaticMethod(utils, "getStatusBarTicker", sbn);
            // OS4 FocusUtils 已无 getStatusBarTickerIcon；直接按 extras 二级键读取，不猜 ROM 方法。
            SelectedFocusIcon tickerIcon = iconResolver.selectFocusIcon(sbn.getNotification(), null,
                    sbn.getPackageName(), sbn, true);
            SelectedFocusIcon darkIcon = iconResolver.selectDarkFocusIcon(sbn.getNotification(), null, tickerIcon);
            text.append(" showOnStatusBar=").append(showOnStatusBar)
                    .append(" ticker=").append(preview(stringValue(ticker)))
                    .append(" tickerIcon=").append(tickerIcon == null ? "none" : tickerIcon.source)
                    .append(" tickerIconDark=").append(darkIcon == null ? "none" : darkIcon.source);
        } catch (Throwable t) {
            text.append(" gates=error:").append(t);
        }
        return text.toString();
    }

    /** guide 侧栏的文本／颜色／图标；{@code StatusBarGuideModel$TextParams} 与 {@code $IconParams} 的可读字段。 */
    private static final class GuidePart {
        final String text;
        final Integer textColor;
        final String iconResName;

        GuidePart(String text, Integer textColor, String iconResName) {
            this.text = text;
            this.textColor = textColor;
            this.iconResName = iconResName;
        }
    }

    /** 诊断：强提示实际走了哪些方法，每个方法名只记一次。 */
    private void logStrongToastCalls() {
        Class<?> toast = FocusReflection.findClass(environment.loader(), "com.miui.toast.MIUIStrongToast");
        if (toast == null) {
            FocusHookDiagnostics.log("strong toast call trace skipped: MIUIStrongToast missing");
            return;
        }
        int hooked = 0;
        for (java.lang.reflect.Method method : toast.getDeclaredMethods()) {
            if (java.lang.reflect.Modifier.isAbstract(method.getModifiers())) continue;
            try {
                hookInstaller.method(method, new FocusHookCallback() {
                    private boolean reported;

                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (reported) return;
                        reported = true;
                        FocusHookDiagnostics.log("strong toast call " + method.getName());
                    }
                });
                hooked++;
            } catch (Throwable ignored) {
                // 单个方法挂不上不影响其余诊断。
            }
        }
        FocusHookDiagnostics.log("strong toast call trace hooks=" + hooked);
    }

    /**
     * 隐藏系统自身绘制的挖孔覆盖层。
     *
     * <p>0.21.48/0.21.49 的日志证明插件岛通路一次都没走（FEATURE_DYNAMIC_ISLAND=false 已把插件岛关死），
     * 但黑色"脑门"仍在，说明它不是岛画的，而是 {@code DisplayCutoutBaseView} 把
     * {@code DisplayCutout.getCutoutPath()} 涂黑的结果：{@code onDraw} → {@code drawCutouts(Canvas)}，
     * 另有 {@code drawCutoutProtection(Canvas)} 负责相机保护区域。两者都不画，挖孔区就不会再出现黑块。
     */
    void hideDisplayCutoutPainting() {
        try {
            Class<?> cutoutView = FocusReflection.findClass(environment.loader(),
                    "com.android.systemui.DisplayCutoutBaseView");
            if (cutoutView == null) {
                FocusHookDiagnostics.log("display cutout painting kept: DisplayCutoutBaseView missing");
                return;
            }
            suppressCutoutDraw(cutoutView, "drawCutouts", "cutout");
            suppressCutoutDraw(cutoutView, "drawCutoutProtection", "protection");
            FocusHookDiagnostics.log("display cutout painting suppressed: drawCutouts/drawCutoutProtection skipped");
        } catch (Throwable t) {
            error("hideDisplayCutoutPainting", t);
        }
    }

    /** 每类只记录第一次命中，避免逐帧刷屏。 */
    private void suppressCutoutDraw(Class<?> owner, String name, String label) {
        hookInstaller.allMethods(owner, name, new FocusHookCallback() {
            private boolean reported;

            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                param.setResult(null);
                if (reported) return;
                reported = true;
                FocusHookDiagnostics.log("display cutout painting suppressed first " + label + " draw skipped");
            }
        });
    }

    void debugOS3DevicePromptBlock(String key, String reason) {
        if (BuildConfig.DEBUG && diagnostics.firstDiagnosis("os3-device-block|" + key + "|" + reason)) {
            debug("device stage=os3-prompt result=blocked reason=" + reason + " key=" + key);
        }
    }

    void retryOS3DevicePrompt(Object controller, FocusData data) {
        Handler handler = environment.handler();
        if (handler == null || Looper.myLooper() != handler.getLooper()
                || data.sbn == null || TextUtils.isEmpty(data.key)) return;
        long sequence = data.notification.extras.getLong(DeviceNotificationFocusPoster.EXTRA_POST_SEQUENCE, -1L);
        if (sequence <= 0 || sequence == os3DevicePromptRetrySequence) return;
        int id = data.sbn.getId();
        String key = data.key;
        WeakReference<Object> owner = new WeakReference<>(controller);
        os3DevicePromptRetrySequence = sequence;
        Runnable retry = new Runnable() {
            private int attempts;

            @Override public void run() {
                Object current = owner.get();
                if (current == null || current != currentPromptController.get()) {
                    debugOS3DevicePromptBlock(key, "retry-controller-changed");
                    return;
                }
                if (!isPendingDeviceFocus(id, sequence)) {
                    debugOS3DevicePromptBlock(key, "retry-superseded");
                    return;
                }
                if (Boolean.TRUE.equals(fieldOrNull(current, "mShouldShow"))) return;
                Object bean = fieldOrNull(current, "mCurrentNotifBean");
                FocusData candidate = promptInspector.apply(bean);
                if (!isConstructedDeviceFocusNotification(candidate) || !key.equals(candidate.key)
                        || candidate.notification.extras.getLong(
                        DeviceNotificationFocusPoster.EXTRA_POST_SEQUENCE, -1L) != sequence) {
                    debugOS3DevicePromptBlock(key, "retry-candidate-changed");
                    return;
                }
                if (expiry.isFocusDisplayExpired(candidate) || !entryAllowed.test(entryIndex.find(key))) {
                    debugOS3DevicePromptBlock(key, "retry-expired-or-entry-policy");
                    return;
                }
                try {
                    // 原生重算会再次执行 shouldShow，并在中断结束后交接仍存活的设备提示。
                    FocusReflection.callMethod(current, "updateVisibilityCore");
                } catch (Throwable error) {
                    error("OS3 device prompt visibility retry", error);
                    return;
                }
                if (!Boolean.TRUE.equals(fieldOrNull(current, "mShouldShow"))) {
                    if (++attempts < 4) handler.postDelayed(this, 300L);
                    else debug("device stage=os3-prompt result=retry-exhausted key=" + key);
                } else {
                    debug("device stage=os3-prompt result=rechecked key=" + key);
                }
            }
        };
        handler.postDelayed(retry, 300L);
        debug("device stage=os3-prompt result=retry-scheduled key=" + key + " sequence=" + sequence);
    }

    private boolean isPendingDeviceFocus(int id, long sequence) {
        synchronized (eventLock) {
            return id == pendingDeviceFocusId && sequence == deviceFocusPostGeneration;
        }
    }

    /**
     * 是否是模块自己构造的设备通知焦点通知。
     *
     * <p>靠模块写进 extras 的标记识别（{@link DeviceNotificationFocusPoster#EXTRA_MODULE_MARKER}），
     * 不会与系统或第三方通知冲突。
     */
    static boolean isConstructedDeviceFocusNotification(FocusData data) {
        if (data == null || data.sbn == null) return false;
        Notification notification = data.sbn.getNotification();
        Bundle extras = notification == null ? null : notification.extras;
        return extras != null
                && extras.getBoolean(DeviceNotificationFocusPoster.EXTRA_MODULE_MARKER, false);
    }
}
