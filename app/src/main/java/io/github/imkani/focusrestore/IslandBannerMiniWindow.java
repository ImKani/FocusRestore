/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;

import org.json.JSONObject;

import java.util.Arrays;
import java.util.List;

/** 超级岛小窗资格，适配范围见 Knowledge/rom/os3-banner-mini-window.md 和 os4-dynamic-island-banner.md。 */
final class IslandBannerMiniWindow {
    private IslandBannerMiniWindow() { }

    static String blockedReason(Context context, ClassLoader plugin, Class<?> multiWindow, Object rowPolicy,
                                StatusBarNotification sbn, String target, PendingIntent pending,
                                boolean os3) throws Exception {
        // 普通通知沿用通知行应用名单。只有明确带岛内容的通知进入这里。
        Notification notification = sbn.getNotification();
        Bundle extras = notification.extras;
        String param = extras == null ? null : FocusParamKeys.pick(extras::get);
        if (param == null || !InputLimits.isPayloadAllowed(param)) return "no-island-payload";
        JSONObject v2;
        try { v2 = new JSONObject(param).optJSONObject("param_v2"); }
        catch (org.json.JSONException invalid) { return "invalid-island-payload"; }
        if (v2 == null || v2.optJSONObject("param_island") == null
                || v2.optJSONObject("param_island").optBoolean("dismissIsland")) return "no-island-content";
        if (plugin == null) return "island-plugin-unavailable";

        // 独立横幅只复用原通知应用的 Activity，不接管跨包、代理或全屏来电入口。
        if (!target.equals(sbn.getPackageName()) || !target.equals(pending.getCreatorPackage())
                || !sbn.getUser().equals(pending.getCreatorUserHandle())) return "different-intent-owner";
        Object launch = FocusReflection.callMethod(pending, "getIntent");
        if (!(launch instanceof Intent)) return "activity-intent-unavailable";
        Intent intent = (Intent) launch;
        android.content.pm.ResolveInfo resolved = context.getPackageManager().resolveActivity(intent, 0);
        if (resolved == null || resolved.activityInfo == null
                || !target.equals(resolved.activityInfo.packageName)) return "different-activity-target";

        Class<?> promoted = FocusReflection.findClass(plugin,
                "miui.systemui.util.liveupdate.PromotedNotificationParamUtils");
        if (!Boolean.FALSE.equals(FocusReflection.callStaticMethod(promoted,
                "isNotificationPromotedOngoing", sbn))) return "promoted-notification";
        Class<?> common = FocusReflection.findClass(plugin, "miui.systemui.util.CommonUtils");
        if (!supportsScreenSize(common, context, os3)) return "tiny-screen";
        if (!Boolean.FALSE.equals(FocusReflection.getObjectField(rowPolicy, "isDeskModeOn"))) return "desk-mode";
        if (!Boolean.TRUE.equals(FocusReflection.callStaticMethod(multiWindow, "supportFreeform"))
                || !Boolean.TRUE.equals(FocusReflection.callStaticMethod(multiWindow,
                        "packageSupportFreeform", context, target))) return "freeform-unsupported";
        if (os3 && !Boolean.TRUE.equals(FocusReflection.callStaticMethod(multiWindow,
                "multiFreeFormSupported", context))) {
            // OS3 岛入口在设备不支持多个小窗时也会拒绝当前的多窗口状态。
            Object window = FocusReflection.getObjectField(context.getResources().getConfiguration(),
                    "windowConfiguration");
            if (window == null || !Boolean.FALSE.equals(FocusReflection.callStaticMethod(window.getClass(),
                    "inMultiWindowMode", FocusReflection.callMethod(window, "getWindowingMode")))) {
                return "multi-window-mode";
            }
        }

        Resources resources = context.getPackageManager().getResourcesForApplication("miui.systemui.plugin");
        int excluded = resources.getIdentifier("unsupported_expanded_view_slide_packages", "array", "miui.systemui.plugin");
        if (excluded == 0 || Arrays.asList(resources.getStringArray(excluded)).contains(target)) return "island-package-policy";
        Class<?> utils = FocusReflection.findClass(plugin, "miui.systemui.dynamicisland.DynamicIslandUtils");
        Object island = FocusReflection.getStaticObjectField(utils, "INSTANCE");
        // 在独立窗口中统一要求可调整尺寸，覆盖插件名单中对 Activity 尺寸能力的额外要求。
        if (!Boolean.TRUE.equals(FocusReflection.callMethod(island, "activitySupportFreeform", context, intent))
                || !Boolean.FALSE.equals(FocusReflection.callMethod(island, "isSplitPkg", target, context))
                || !Boolean.FALSE.equals(FocusReflection.callMethod(island, "isPinMode", target, intent))) {
            return "activity-window-policy";
        }

        ActivityManager tasks = context.getSystemService(ActivityManager.class);
        if (tasks == null || tasks.getLockTaskModeState() != ActivityManager.LOCK_TASK_MODE_NONE) return "lock-task";
        List<ActivityManager.RunningTaskInfo> running = tasks.getRunningTasks(8);
        if (running == null || running.isEmpty()) return "task-state-unavailable";
        for (int index = 0; index < running.size(); index++) {
            ActivityManager.RunningTaskInfo task = running.get(index);
            if (task.topActivity == null || !target.equals(task.topActivity.getPackageName())) continue;
            Object config = FocusReflection.getObjectField(task, "configuration");
            Object windowConfig = FocusReflection.getObjectField(config, "windowConfiguration");
            Object mode = FocusReflection.callMethod(windowConfig, "getWindowingMode");
            if (!Integer.valueOf(1).equals(mode) || index == 0) return "target-window-already-active";
        }

        return appLockBlockReason(context, sbn, target);
    }

    static boolean supportsScreenSize(Class<?> common, Context context, boolean os3) {
        // OS3 插件只接受 Context，OS4 的第二个参数按原版传 true。
        Object tiny = os3 ? FocusReflection.callStaticMethod(common, "isTinyScreen", context)
                : FocusReflection.callStaticMethod(common, "isTinyScreen", context, true);
        return Boolean.FALSE.equals(tiny);
    }

    // 小米 SystemUI 使用的服务名不在 Android SDK 的服务常量列表里。
    @SuppressLint("WrongConstant")
    private static String appLockBlockReason(Context context, StatusBarNotification sbn, String target) {
        Object security = context.getSystemService("security");
        Object userId = FocusReflection.callMethod(sbn.getUser(), "getIdentifier");
        if (!(userId instanceof Integer)) return "notification-user-unavailable";
        if (security == null || !Boolean.FALSE.equals(FocusReflection.callMethod(security,
                "getApplicationAccessControlEnabledAsUser", target, userId))
                && !Boolean.TRUE.equals(FocusReflection.callMethod(security,
                        "checkAccessControlPassAsUser", target, userId))) return "app-locked";
        return null;
    }
}
