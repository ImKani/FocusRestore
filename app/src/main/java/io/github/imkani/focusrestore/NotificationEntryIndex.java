/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.service.notification.StatusBarNotification;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

import static io.github.imkani.focusrestore.FocusHookDiagnostics.error;
import static io.github.imkani.focusrestore.FocusHookDiagnostics.log;

/** 维护 SystemUI Entry 的弱引用索引，并按原 Hook 时机通知消费者。 */
final class NotificationEntryIndex {
    private final java.util.function.BiConsumer<String, StatusBarNotification> onChanged;
    private final Map<String, WeakReference<Object>> notificationEntries =
            Collections.synchronizedMap(new LinkedHashMap<>());

    NotificationEntryIndex(java.util.function.BiConsumer<String, StatusBarNotification> onChanged) {
        this.onChanged = onChanged;
    }

    void install(ClassLoader classLoader, HookInstaller hookInstaller) {
        try {
            Class<?> entryClass = FocusReflection.findClass(classLoader,
                    "com.android.systemui.statusbar.notification.collection.NotificationEntry");
            hookInstaller.constructors(entryClass, new FocusHookCallback() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    remember(param.thisObject);
                }
            });
            hookInstaller.allMethods(entryClass, "setSbn", new FocusHookCallback() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    remember(param.thisObject);
                }
            });
            log("notification entry row fallback hooks installed");
        } catch (Throwable throwable) {
            error("hookNotificationEntries", throwable);
        }
    }

    void remember(Object entry) {
        if (entry == null) return;
        try {
            // OS4 exposes the key as a field; getKey() is absent on the tested ROM.
            String key = keyOf(entry);
            if (key == null || key.isEmpty()) return;
            synchronized (notificationEntries) {
                notificationEntries.put(key, new WeakReference<>(entry));
                Iterator<Map.Entry<String, WeakReference<Object>>> it =
                        notificationEntries.entrySet().iterator();
                while (notificationEntries.size() > 256 && it.hasNext()) {
                    it.next();
                    it.remove();
                }
            }
            Object sbn = FocusReflection.notificationEntrySbn(entry);
            if (sbn instanceof android.service.notification.StatusBarNotification) {
                android.service.notification.StatusBarNotification notification =
                        (android.service.notification.StatusBarNotification) sbn;
                onChanged.accept(key, notification);
            }
        } catch (Throwable throwable) {
            error("remember notification entry", throwable);
        }
    }

    static String keyOf(Object entry) {
        if (entry == null) return null;
        Object key = FocusReflection.notificationEntryKeyValue(entry);
        if (key instanceof String) return (String) key;
        Object sbn = FocusReflection.notificationEntrySbn(entry);
        return sbn instanceof android.service.notification.StatusBarNotification
                ? ((android.service.notification.StatusBarNotification) sbn).getKey() : null;
    }

    Object find(String key) {
        WeakReference<Object> reference = notificationEntries.get(key);
        return reference == null ? null : reference.get();
    }

    boolean permitsRemoval(String key, Object entry) {
        WeakReference<Object> reference = notificationEntries.get(key);
        return reference == null || reference.get() == entry;
    }

    boolean matches(String key, Object expected) {
        WeakReference<Object> reference = notificationEntries.get(key);
        return reference != null && reference.get() == expected;
    }

    void remove(String key) { notificationEntries.remove(key); }
}
