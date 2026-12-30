/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 * API source: libxposed/api 102.0.0, Apache-2.0, XposedInterface Hooker/Chain,
 * HookBuilder/HookHandle, and Origin invoker APIs.
 * https://github.com/libxposed/api
 */
package io.github.imkani.focusrestore;

import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.LinkedHashSet;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;

/** The module-owned bridge between feature installers and libxposed API 102. */
final class FocusHookBridge {
    private static final String TAG = FocusHookDiagnostics.TAG;
    private static volatile XposedInterface xposed;

    private FocusHookBridge() { }

    static void attach(XposedInterface api) {
        xposed = api;
    }

    static FocusHookHandle hookMethod(Member target, FocusHookCallback callback) {
        XposedInterface api = requireApi();
        FocusHookHandle handle = new FocusHookHandle(api
                .hook((java.lang.reflect.Executable) target)
                .setPriority(callback.priority)
                .intercept(callback));
        return handle;
    }

    static Set<FocusHookHandle> hookAllMethods(Class<?> owner, String name,
                                                FocusHookCallback callback) {
        Set<FocusHookHandle> handles = new LinkedHashSet<>();
        if (owner == null) return handles;
        for (Method method : owner.getDeclaredMethods()) {
            if (name.equals(method.getName())) handles.add(hookMethod(method, callback));
        }
        return handles;
    }

    static Set<FocusHookHandle> hookAllConstructors(Class<?> owner,
                                                     FocusHookCallback callback) {
        Set<FocusHookHandle> handles = new LinkedHashSet<>();
        if (owner == null) return handles;
        for (Constructor<?> constructor : owner.getDeclaredConstructors()) {
            handles.add(hookMethod(constructor, callback));
        }
        return handles;
    }

    static Object invokeOriginalMethod(Method method, Object receiver, Object[] args)
            throws Throwable {
        XposedInterface api = requireApi();
        return api.getInvoker(method)
                .setType(XposedInterface.Invoker.Type.ORIGIN)
                .invoke(receiver, args);
    }

    static void log(String message) {
        XposedInterface api = xposed;
        if (api == null) {
            Log.e(TAG, message);
        } else {
            api.log(Log.ERROR, TAG, message);
        }
    }

    static void log(String message, Throwable failure) {
        XposedInterface api = xposed;
        if (api == null) {
            Log.e(TAG, message, failure);
        } else {
            api.log(Log.ERROR, TAG, message, failure);
        }
    }

    static void log(Throwable failure) {
        XposedInterface api = xposed;
        if (api == null) {
            Log.e(TAG, "Hook callback failure", failure);
        } else {
            api.log(Log.ERROR, TAG, "Hook callback failure", failure);
        }
    }

    private static XposedInterface requireApi() {
        XposedInterface api = xposed;
        if (api == null) throw new IllegalStateException("libxposed API is not attached");
        return api;
    }
}
