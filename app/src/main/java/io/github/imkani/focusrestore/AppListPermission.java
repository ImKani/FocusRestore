/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.provider.Settings;
import android.util.Log;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/**
 * 小米澎湃 OS 开发者平台《获取应用列表权限的适配说明》（2024-09-25，MIUI 13 起）
 * https://dev.mi.com/xiaomihyperos/documentation/detail?pId=1619
 * 只采用权限名和声明方判断，申请与提示使用 Android Framework。
 */
final class AppListPermission {
    static final int REQUEST = 4201;
    static final String NAME = "com.android.permission.GET_INSTALLED_APPS";
    private static final String TAG = FocusHookDiagnostics.TAG;
    private static final String DECIDED = "appListExplained";
    private static final String DENIED = "未开启应用列表权限，名单可能不完整。可在应用信息中开启。";

    private AppListPermission() { }

    static boolean requiresGrant(String owner, boolean granted) {
        return "com.lbe.security.miui".equals(owner) && !granted;
    }

    static boolean missing(Context context) {
        try {
            PermissionInfo info = context.getPackageManager().getPermissionInfo(NAME, 0);
            return info != null && requiresGrant(info.packageName,
                    context.checkSelfPermission(NAME) == PackageManager.PERMISSION_GRANTED);
        } catch (PackageManager.NameNotFoundException unsupported) {
            return false;
        } catch (RuntimeException failure) {
            Log.w(TAG, "cannot check application list permission, skip automatic request", failure);
            return false;
        }
    }

    static void explainOnce(Activity activity, SettingsUi ui, SettingsModal modal) {
        if (modal.isShowing() || activity.isFinishing() || activity.isDestroyed()) return;
        // 只记录本次安装的选择。换机恢复 ZIP 不应跳过本机说明，也不能恢复授权。
        SharedPreferences local = activity.getSharedPreferences("local_permissions", Context.MODE_PRIVATE);
        if (local.getBoolean(DECIDED, false)) return;
        Runnable acknowledge = () -> local.edit().putBoolean(DECIDED, true).apply();
        if (!missing(activity)) {
            acknowledge.run();
            return;
        }
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout panel = ui.panel();
        ui.addSettingSubheading(panel, "获取应用列表");
        ui.addSettingSummary(panel, "选择强制转换和显示时间豁免应用时，需要读取本机应用名称和包名。名单缓存在本机，拒绝后仍可使用其他设置。");
        ui.addSettingDivider(panel);
        Button allow = ui.actionButton("申请权限", ui.COLOR_PRIMARY, Color.WHITE);
        allow.setOnClickListener(view -> {
            acknowledge.run();
            dialog.dismiss();
            if (!missing(activity)) return;
            try {
                activity.requestPermissions(new String[]{NAME}, REQUEST);
            } catch (RuntimeException unavailable) {
                Log.w(TAG, "application list permission request unavailable", unavailable);
                ui.showFeedback(DENIED);
            }
        });
        panel.addView(allow, ui.matchWrap(ui.dp(8)));
        Button skip = ui.actionButton("暂不开启", ui.COLOR_SURFACE_HIGH, ui.COLOR_PRIMARY);
        skip.setOnClickListener(view -> dialog.cancel());
        panel.addView(skip, ui.matchWrap(0));
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(panel);
        dialog.setContentView(scroll);
        dialog.setOnCancelListener(ignored -> acknowledge.run());
        modal.showing(dialog, null);
        Window window = dialog.getWindow();
        if (window != null) window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        dialog.show();
        if (window != null) window.setLayout((int) (activity.getResources().getDisplayMetrics().widthPixels * 0.86f),
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    static void result(SettingsUi ui, String[] permissions, int[] grants) {
        boolean allowed = permissions.length == 1 && NAME.equals(permissions[0])
                && grants.length == 1 && grants[0] == PackageManager.PERMISSION_GRANTED;
        ui.showFeedback(allowed ? "已开启应用列表权限" : DENIED);
    }

    static void openSettings(Activity activity, SettingsUi ui) {
        ui.showFeedback(DENIED);
        try {
            activity.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", activity.getPackageName(), null)));
        } catch (RuntimeException failure) {
            Log.w(TAG, "application settings unavailable", failure);
        }
    }
}
