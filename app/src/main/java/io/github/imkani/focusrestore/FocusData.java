/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.app.Notification;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.widget.RemoteViews;

/** 双系统读取后的单条通知数据，作用域由各调用方限定。 */
final class FocusData {
    boolean isFocus;
    boolean originalFocusField;
    boolean explicitFocus;
    boolean isOriginalFocus;
    boolean hasMainRv;
    boolean hasBarRv;
    boolean hasIslandParam;
    boolean hasExplicitFocusData;
    String islandParam;
    String key;
    String packageName;
    String ticker;
    String content;
    RemoteViews mainRv;
    RemoteViews mainNightRv;
    RemoteViews barRv;
    RemoteViews barNightRv;
    RemoteViews contentRv;
    RemoteViews contentNightRv;
    Notification notification;
    StatusBarNotification sbn;
    MediaFocusContent mediaContent;

    boolean hasDisplayContent() {
        return hasMainRv || hasBarRv || !TextUtils.isEmpty(ticker)
                || !TextUtils.isEmpty(content) || contentRv != null;
    }

    String summary() {
        return "key=" + key
                + " focus=" + isFocus
                + " ticker=" + !TextUtils.isEmpty(ticker)
                + " content=" + !TextUtils.isEmpty(content)
                + " rv=" + (mainRv != null)
                + " rvNight=" + (mainNightRv != null)
                + " rvBar=" + (barRv != null)
                + " rvBarNight=" + (barNightRv != null)
                + " islandParam=" + hasIslandParam
                + " contentRv=" + (contentRv != null)
                + " contentNightRv=" + (contentNightRv != null);
    }

    static String packageFromKey(String key) {
        if (TextUtils.isEmpty(key)) return null;
        String[] parts = key.split("\\|", 5);
        return parts.length > 1 && parts[1].length() > 0 ? parts[1] : null;
    }

    static RemoteViews asRemoteViews(Object value) {
        return value instanceof RemoteViews ? (RemoteViews) value : null;
    }

    static String mediaPackageFromKey(String key) {
        if (TextUtils.isEmpty(key)) return null;
        int first = key.indexOf('|');
        if (first < 0) return null;
        int second = key.indexOf('|', first + 1);
        return second > first + 1 ? key.substring(first + 1, second) : null;
    }
}
