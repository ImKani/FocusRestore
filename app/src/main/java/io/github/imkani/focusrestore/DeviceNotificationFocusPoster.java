/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

/*
 * 接口与资源来源：HyperOS 3 SystemUI APK os3系统界面_16.03.251211.r.apk 的 com.android.systemui
 * 16.03.251211.r（source go/retraceme 517ab4bb…ce5979）与系统界面组件包 miui.systemui.plugin
 * 17.1.4.71.0 的资源表；分析记录见 Notes/analysis/0.25.0-构造焦点通知方案.md。
 * OS4 K80u SystemUI 17.03.260226.r 的 miui.systemui.plugin 18.3.2.22.0 / 18.3.2.76.0
 * 资源表含勿扰、静音四个同名 Drawable：miui_statusbar_dnd_mode_on/off、
 * miui_statusbar_silent_mode_on、miui_statuebar_silent_mode_off；样本来自作者提供的
 * 只读 MT MCP 192.168.31.135:8787/mcp。资源位于 res/wsL.xml、res/d78.xml、
 * res/y6B.xml、res/QcV.xml，均为 30dp Vector Drawable。版权所有者为小米，具体资源许可未确认。
 * 不复制系统资源；独立实现按资源名在 ROM 插件 Resources 中动态查找，解析失败再回退项目静态图标。
 * OS3/SystemUI 与插件来源及历史分析记录见下文原有记录。
 * 上述 SystemUI / MIUI 资源及私有协议的具体版权所有者、许可未确认。
 * 投递包含诊断、图标安全降级与请求序号；OS4 通知运行时图标效果仍待设备验证。
 */

package io.github.imkani.focusrestore;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;

/**
 * 设备通知的"构造焦点通知"通路：模块自己发一条通知，让 ROM 把它当焦点通知显示在状态栏焦点位。
 *
 * <p>ROM 完全按 {@code Notification} 对象判定焦点身份（{@code NotificationEntry.setSbn} 里就是
 * {@code FocusUtils.isFocusNotification(notification)}），因此不需要注入 ROM 内部结构，只要 extras
 * 命中契约：
 *
 * <ul>
 *   <li>{@code FocusUtils.isFocusNotification}：{@code miui.focus.isFocus=true}，或
 *       {@code miui.focus.rv} 是 RemoteViews；</li>
 *   <li>{@code FocusUtils.showOnStatusBar}：焦点身份 + {@code miui.focus.ticker} 非空（或
 *       {@code miui.focus.rvBar}）；{@code FocusedNotifPromptController.onNotifHeadsUpResult} 也在
 *       {@code FEATURE_DYNAMIC_ISLAND=false}（模块已强制关闭）且该闸门通过时才建提示；</li>
 *   <li>{@code FocusUtils.getStatusBarTickerIcon}：{@code miui.focus.pics} 里由
 *       {@code miui.focus.pic_ticker} 指名的 Icon，作为焦点提示的图标。</li>
 * </ul>
 *
 * <p>投递走系统公开 API，但通知属于 {@code com.android.systemui} 这个包（模块代码运行在 SystemUI
 * 进程内），所以外包图标转成 Bitmap 的 Icon；小图标位图失败时使用框架资源 id。
 * 系统接受 notify 不代表实际显示，仍需通过 {@link #EXTRA_MODULE_MARKER} 确认通知管线；无横幅兜底。
 */
final class DeviceNotificationFocusPoster {
    private static final String TAG = FocusHookDiagnostics.TAG;
    private static final String SYSTEM_UI_PACKAGE = "com.android.systemui";
    /** ROM 侧设备通知图标（miui_statusbar_dnd_mode_on 等）实际所在的包。 */
    private static final String PLUGIN_PACKAGE = "miui.systemui.plugin";
    /** 焦点身份开关；{@code FocusUtils.isFocusNotification} 读它。 */
    private static final String EXTRA_IS_FOCUS = "miui.focus.isFocus";
    /** 状态栏焦点提示的文字；{@code FocusUtils.getStatusBarTicker} 读它。 */
    private static final String EXTRA_TICKER = "miui.focus.ticker";
    /** 提示图标：名字 → Icon 的 Bundle，以及指向其中一项的名字。 */
    private static final String EXTRA_PICS = "miui.focus.pics";
    private static final String EXTRA_PIC_TICKER = "miui.focus.pic_ticker";
    private static final String EXTRA_PIC_TICKER_DARK = "miui.focus.pic_ticker_dark";
    private static final String PIC_TICKER_NAME = "ticker";
    static final String EXTRA_MODULE_MARKER = "focusrestore.device.notification";
    static final String EXTRA_POST_SEQUENCE = "focusrestore.device.sequence";

    private static final String CHANNEL_ID = "focusrestore_device_notification";
    private static final String NOTIFICATION_TAG = "focusrestore.device-notification";
    /**
     * 通知 id 的取值区间。
     *
     * <p>同 tag 同 id 的重复投递在 ROM 里只是"更新同一条通知"，不会重新触发状态栏焦点提示（0.25.1
     * 真机日志里多次 posted/delivered 之后没有对应的提示 setData）。每次事件换一个新 id 并取消上一条，
     * 系统就会当成新通知，提示每次都会重新出现。
     */
    private static final int NOTIFICATION_ID_BASE = 0x0F0C0517;
    private static final int NOTIFICATION_ID_MAX = NOTIFICATION_ID_BASE + 0x100;
    /** 焦点提示图标位图边长；ROM 的焦点提示图标视图是 48x48px，这里给足 24dp。 */
    private static final int ICON_SIZE_DP = 24;
    private static final long MIN_TIMEOUT_MS = 1_000L;
    /** 模型没有下发时长时（静音 / 勿扰的 duration 为 0）使用的停留时长，与原强提示一致。 */
    static final long DEFAULT_VISIBLE_MS = 5000L;

    /**
     * 模型只给充电事件下发时长，静音 / 勿扰为 0；为 0 或缺失时沿用默认停留时长。
     *
     * <p>返回值同时用于通知计时和日志，因此日志里的 {@code duration} 是实际生效值。
     */
    static long visibleMsFrom(Long modelDuration) {
        return modelDuration != null && modelDuration > 0 ? modelDuration : DEFAULT_VISIBLE_MS;
    }

    private final Context context;
    private final NotificationManager notificationManager;
    private boolean channelChecked;
    /** 当前通知 id 与上一条 id：换 id 让每次事件都算新通知，同时保证通知栏里只留一条。 */
    private int notificationId = NOTIFICATION_ID_BASE;
    private int previousNotificationId = -1;

    private long postSequence;

    DeviceNotificationFocusPoster(Context context) {
        this.context = context;
        this.notificationManager =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
    }

    /** 本机通知总开关；不可用时只记录原因，没有横幅兜底。 */
    boolean isAvailable() {
        if (notificationManager == null) {
            diag("availability service=missing");
            return false;
        }
        try {
            boolean enabled = notificationManager.areNotificationsEnabled();
            diag("availability enabled=" + enabled);
            return enabled;
        } catch (Throwable error) {
            failure("availability", error);
            return false;
        }
    }

    int lastPostedId() {
        return previousNotificationId;
    }

    long lastPostSequence() {
        return postSequence;
    }

    /** true 仅代表交给系统，不代表 ROM 已显示；投递失败没有横幅兜底。 */
    boolean post(String text, String iconResName, long visibleMs, PendingIntent target) {
        return post(text, iconResName, visibleMs, target, false);
    }

    boolean post(String text, String iconResName, long visibleMs, PendingIntent target,
                 boolean updateExisting) {
        return post(text, iconResName, visibleMs, target, updateExisting, null, null, null, null);
    }

    // 此处运行在 SystemUI 宿主并使用其通知权限，不以模块 Manifest 判断；isAvailable 检查宿主开关，
    // notify 的权限竞态仍由下方带阶段的异常处理降级，不向设置进程增加通知权限。
    @SuppressLint("NotificationPermission")
    boolean post(String text, String iconResName, long visibleMs, PendingIntent target,
                 boolean updateExisting, String sourcePackage, String category, String format,
                 String eventId) {
        if (notificationManager == null || text == null || text.trim().isEmpty()) {
            diag("post rejected service=" + (notificationManager != null)
                    + " text=" + DebugText.preview(text));
            return false;
        }
        boolean updating = updateExisting && previousNotificationId != -1;
        int id = updating ? previousNotificationId : nextNotificationId();
        long sequence = postSequence + 1;
        // 更新传入的是原事件剩余期限，不能再套一秒下限而延长总窗口。
        long timeout = Math.max(updating ? 1L : MIN_TIMEOUT_MS, visibleMs);
        String stage = "availability";
        try {
            if (!isAvailable()) return false;
            stage = "channel";
            if (!ensureChannel()) return false;
            stage = "icon";
            // 同一请求只解析一次；smallIcon 与焦点提示复用位图，避免重复解码 ROM 资源。
            Icon icon = tickerIcon(iconResName, sourcePackage, category, format);
            if (icon == null) {
                int fallback = "charge".equals(eventId) ? android.R.drawable.ic_lock_idle_charging
                        : android.R.drawable.ic_dialog_info;
                icon = frameworkFallbackIcon(fallback);
            }
            Notification.Builder builder = new Notification.Builder(context, CHANNEL_ID).setSmallIcon(icon);
            stage = "build";
            builder.setContentTitle(text)
                    .setContentText(text)
                    .setShowWhen(false)
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(updating)
                    // 渠道已是低重要度；避免同时出声、振动或额外横幅。
                    .setSound(null)
                    .setVibrate(null)
                    .setDefaults(0)
                    .setTimeoutAfter(timeout);
            if (target != null) builder.setContentIntent(target);
            Notification notification = builder.build();
            Bundle extras = notification.extras;
            if (extras == null) notification.extras = extras = new Bundle();
            extras.putBoolean(EXTRA_IS_FOCUS, true);
            extras.putString(EXTRA_TICKER, text);
            extras.putBoolean(EXTRA_MODULE_MARKER, true);
            extras.putLong(EXTRA_POST_SEQUENCE, sequence);
            Bundle pictures = new Bundle();
            pictures.putParcelable(PIC_TICKER_NAME, icon);
            extras.putBundle(EXTRA_PICS, pictures);
            // 保留旧契约与暗色选择键，不凭单个 dex 搜索结果删除动态/插件读取的字段。
            extras.putString(EXTRA_PIC_TICKER, PIC_TICKER_NAME);
            extras.putString(EXTRA_PIC_TICKER_DARK, PIC_TICKER_NAME);
            diag("build id=" + id + " sequence=" + sequence + " update=" + updating
                    + " extras=" + DebugText.escapeNonAscii(extras.keySet().toString())
                    + " smallIcon=" + iconDescription(notification.getSmallIcon())
                    + " tickerIcon=" + iconDescription(icon) + " target=" + (target != null)
                    + " timeout=" + timeout + " text=" + DebugText.preview(text));
            // 动画帧更新同一通知不重新提醒；独立事件换 id 才能触发新焦点提示。
            if (!updating && previousNotificationId != -1) {
                stage = "cancel-previous";
                diag("cancel-before previousId=" + previousNotificationId + " nextId=" + id
                        + " sequence=" + sequence);
                notificationManager.cancel(NOTIFICATION_TAG, previousNotificationId);
                previousNotificationId = -1;
            }
            stage = "notify";
            diag("notify-before id=" + id + " sequence=" + sequence + " update=" + updating);
            notificationManager.notify(NOTIFICATION_TAG, id, notification);
            previousNotificationId = id;
            notificationId = id;
            postSequence = sequence;
            diag("notify-accepted id=" + id + " sequence=" + sequence
                    + " duration=" + timeout + " icon=" + DebugText.preview(iconResName));
            return true;
        } catch (Throwable error) {
            failure("post stage=" + stage + " id=" + id + " sequence=" + sequence
                    + " previousId=" + previousNotificationId + " icon="
                    + DebugText.preview(iconResName), error);
            return false;
        }
    }

    /** 下一个通知 id：在固定区间内循环，避免长时间运行后 id 无限增长。 */
    private int nextNotificationId() {
        int next = notificationId + 1;
        return next > NOTIFICATION_ID_MAX ? NOTIFICATION_ID_BASE : next;
    }

    /** 取消本模块构造的焦点通知；可安全重复调用。 */
    void cancel() {
        if (notificationManager == null) {
            diag("cancel service=missing");
            return;
        }
        try {
            diag("cancel-before id=" + previousNotificationId + " sequence=" + postSequence);
            if (previousNotificationId != -1) {
                notificationManager.cancel(NOTIFICATION_TAG, previousNotificationId);
                previousNotificationId = -1;
            }
            diag("cancel-complete sequence=" + postSequence);
        } catch (Throwable error) {
            failure("cancel id=" + previousNotificationId + " sequence=" + postSequence, error);
        }
    }

    /** 每次检查渠道阻止状态；仅创建成功后缓存，异常允许下次请求重试。 */
    private boolean ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return true;
        try {
            NotificationChannel channel = notificationManager.getNotificationChannel(CHANNEL_ID);
            diag("channel exists=" + (channel != null) + " checked=" + channelChecked);
            if (channel == null) {
                channelChecked = false;
                channel = new NotificationChannel(CHANNEL_ID, "设备通知焦点提示",
                        NotificationManager.IMPORTANCE_LOW);
                channel.setShowBadge(false);
                channel.enableVibration(false);
                channel.setSound(null, null);
                notificationManager.createNotificationChannel(channel);
                channel = notificationManager.getNotificationChannel(CHANNEL_ID);
                diag("channel created exists=" + (channel != null));
            }
            if (channel == null) return false;
            channelChecked = true;
            boolean blocked = channel.getImportance() == NotificationManager.IMPORTANCE_NONE;
            diag("channel id=" + CHANNEL_ID + " importance=" + channel.getImportance()
                    + " blocked=" + blocked);
            return !blocked;
        } catch (Throwable error) {
            channelChecked = false;
            failure("channel id=" + CHANNEL_ID, error);
            return false;
        }
    }

    /** 模型动画不能作为静态 Drawable；静态资源按来源查找后回退旧 ROM 两包。 */
    private Icon tickerIcon(String name, String sourcePackage, String category, String format) {
        if (format != null && !format.isEmpty() && !"png".equalsIgnoreCase(format)
                && !"svg".equalsIgnoreCase(format)) {
            diag("icon animation-fallback format=" + DebugText.preview(format)
                    + " source=" + DebugText.preview(sourcePackage));
            Icon nativeIcon = nativeDeviceModeIcon(name, sourcePackage);
            if (nativeIcon != null) return nativeIcon;
            return deviceModeFallbackIcon(name);
        }
        String packageName = "android.miui".equals(sourcePackage) ? "android" : sourcePackage;
        String resourceType = category == null || category.isEmpty() ? "drawable" : category;
        Drawable drawable = null;
        // 来源字段来自 ROM 模型，但仍校验长度与包名字符，避免无界输入进入包管理器。
        if (packageName != null && packageName.length() <= 255
                && packageName.matches("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)*")
                && resourceType.length() <= 64 && resourceType.matches("[A-Za-z0-9_]+")) {
            drawable = drawableFromPackage(packageName, name, resourceType);
        } else if (packageName != null) {
            diag("icon source-rejected package=" + DebugText.preview(packageName)
                    + " category=" + DebugText.preview(resourceType));
        }
        if (drawable == null && !(PLUGIN_PACKAGE.equals(packageName) && "drawable".equals(resourceType))) {
            drawable = drawableFromPackage(PLUGIN_PACKAGE, name, "drawable");
        }
        if (drawable == null && !(SYSTEM_UI_PACKAGE.equals(packageName) && "drawable".equals(resourceType))) {
            drawable = drawableFromPackage(SYSTEM_UI_PACKAGE, name, "drawable");
        }
        Bitmap bitmap = drawable == null ? null : rasterize(drawable);
        if (bitmap != null) return Icon.createWithBitmap(bitmap);
        return deviceModeFallbackIcon(name);
    }

    private Icon deviceModeFallbackIcon(String name) {
        String drawableName = deviceModeFallbackName(name);
        if (drawableName == null) return null;
        Drawable drawable = drawableFromPackage(BuildConfig.APPLICATION_ID, drawableName, "drawable");
        Bitmap bitmap = drawable == null ? null : rasterize(drawable);
        if (BuildConfig.DEBUG) diag("icon fallback=mode-static source=" + DebugText.preview(name)
                + " drawable=" + drawableName + " resolved=" + (bitmap != null));
        return bitmap == null ? null : Icon.createWithBitmap(bitmap);
    }

    private Icon nativeDeviceModeIcon(String name, String sourcePackage) {
        String resourceName = deviceModeNativeName(name);
        if (resourceName == null || !PLUGIN_PACKAGE.equals(sourcePackage)) return null;
        Drawable drawable = drawableFromPackage(PLUGIN_PACKAGE, resourceName, "drawable");
        if (drawable == null || !"android.graphics.drawable.VectorDrawable".equals(
                drawable.getClass().getName())) {
            if (BuildConfig.DEBUG) diag("icon native-static rejected name=" + resourceName
                    + " drawable=" + (drawable == null ? "null" : drawable.getClass().getName()));
            return null;
        }
        Bitmap bitmap = rasterize(drawable);
        if (bitmap == null) return null;
        if (BuildConfig.DEBUG) diag("icon native-static source=" + PLUGIN_PACKAGE
                + " name=" + resourceName + " drawable=" + drawable.getClass().getName());
        return Icon.createWithBitmap(bitmap);
    }

    static String deviceModeNativeName(String name) {
        if (name == null) return null;
        switch (name) {
            case "disturb_mode_on":
            case "miui_statusbar_dnd_mode_on":
                return "miui_statusbar_dnd_mode_on";
            case "disturb_mode_off":
            case "miui_statusbar_dnd_mode_off":
                return "miui_statusbar_dnd_mode_off";
            case "silent_mode_on":
            case "miui_statusbar_silent_mode_on":
                return "miui_statusbar_silent_mode_on";
            case "silent_mode_off":
            case "miui_statuebar_silent_mode_off":
                return "miui_statuebar_silent_mode_off";
            default:
                return null;
        }
    }

    private Icon frameworkFallbackIcon(int id) {
        try {
            Drawable drawable = context.getDrawable(id);
            Bitmap bitmap = drawable == null ? null : rasterize(drawable);
            if (bitmap != null) {
                diag("icon fallback=framework-bitmap id=" + id);
                return Icon.createWithBitmap(bitmap);
            }
        } catch (Throwable error) {
            failure("icon framework-fallback id=" + id, error);
        }
        diag("icon fallback=framework-resource id=" + id);
        return Icon.createWithResource("android", id);
    }

    // 别名来自 OS4 17.03.260226.r 和 OS3 16.03.251211.r 的设备通知模型实机日志。
    // 系统资源只在已核实的模式图标解析失败时尝试，仍不可用则使用项目自绘静态图标。
    static String deviceModeFallbackName(String name) {
        if (name == null) return null;
        switch (name) {
            case "silent_mode_on":
            case "miui_statusbar_silent_mode_on":
                return "ic_device_silent_on";
            case "silent_mode_off":
            case "miui_statuebar_silent_mode_off":
                return "ic_device_silent_off";
            case "disturb_mode_on":
            case "miui_statusbar_dnd_mode_on":
                return "ic_device_dnd_on";
            case "disturb_mode_off":
            case "miui_statusbar_dnd_mode_off":
                return "ic_device_dnd_off";
            default:
                return null;
        }
    }

    private Drawable drawableFromPackage(String packageName, String name, String resourceType) {
        if (name == null || name.isEmpty() || name.length() > 255) {
            diag("icon lookup-skipped package=" + packageName + " name=" + DebugText.preview(name));
            return null;
        }
        try {
            Resources resources = context.getPackageManager().getResourcesForApplication(packageName);
            if (resources == null) {
                diag("icon resources-missing package=" + packageName);
                return null;
            }
            int id = resources.getIdentifier(name, resourceType, packageName);
            diag("icon lookup package=" + packageName + " name=" + DebugText.preview(name)
                    + " requestedType=" + resourceType + " id=" + id
                    + " actualType=" + (id == 0 ? "missing" : resources.getResourceTypeName(id)));
            if (id == 0) return null;
            Drawable drawable = resources.getDrawable(id, null);
            diag("icon load package=" + packageName + " id=" + id + " drawable="
                    + (drawable == null ? "null" : drawable.getClass().getName()));
            return drawable;
        } catch (Throwable error) {
            failure("icon lookup package=" + packageName + " name=" + DebugText.preview(name)
                    + " type=" + resourceType, error);
            return null;
        }
    }

    private Bitmap rasterize(Drawable drawable) {
        Bitmap bitmap = null;
        try {
            int size = Math.max(1, Math.round(ICON_SIZE_DP
                    * context.getResources().getDisplayMetrics().density));
            bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            drawable.setBounds(0, 0, size, size);
            drawable.draw(new Canvas(bitmap));
            diag("icon bitmap width=" + size + " height=" + size + " config=" + bitmap.getConfig());
            return bitmap;
        } catch (Throwable error) {
            failure("icon rasterize drawable=" + drawable.getClass().getName(), error);
            if (bitmap != null) bitmap.recycle();
            return null;
        }
    }

    private static String iconDescription(Icon icon) {
        if (icon == null) return "null";
        // getType 从 API 28 起公开；项目最低 API 27 仅记录类名而不调用新接口。
        return Build.VERSION.SDK_INT >= 28 ? "type=" + icon.getType() : icon.getClass().getName();
    }

    private static void diag(String message) {
        if (BuildConfig.DEBUG) Log.i(TAG, "DIAG device " + message);
    }

    private static void failure(String stage, Throwable error) {
        // Release 保留必要错误但不输出输入详情；Debug 保留阶段和完整异常原因。
        if (BuildConfig.DEBUG) {
            Log.i(TAG, "DIAG device " + stage + " failed=" + DebugText.preview(error.toString()), error);
        } else {
            Log.w(TAG, "device focus notification failed: " + error.getClass().getName());
        }
    }
}
