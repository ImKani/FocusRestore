/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import java.lang.reflect.Member;
import java.util.HashMap;
import java.util.Map;

import io.github.libxposed.api.XposedInterface;

/** Adapts existing before/after feature callbacks to the API 102 interceptor chain. */
abstract class FocusHookCallback implements XposedInterface.Hooker {
    final int priority;

    FocusHookCallback() {
        this(XposedInterface.PRIORITY_DEFAULT);
    }

    FocusHookCallback(int priority) {
        this.priority = priority;
    }

    protected void beforeHookedMethod(MethodHookParam param) throws Throwable { }
    protected void afterHookedMethod(MethodHookParam param) throws Throwable { }

    @Override
    public final Object intercept(XposedInterface.Chain chain) throws Throwable {
        MethodHookParam param = new MethodHookParam(chain);
        try {
            beforeHookedMethod(param);
        } catch (Throwable failure) {
            FocusHookBridge.log("before hook callback failed for " + param.method, failure);
        }

        if (!param.returnEarly) {
            try {
                param.result = chain.proceed(param.args);
                param.throwable = null;
            } catch (Throwable failure) {
                param.throwable = failure;
            }
        }

        try {
            afterHookedMethod(param);
        } catch (Throwable failure) {
            FocusHookBridge.log("after hook callback failed for " + param.method, failure);
        }

        if (param.throwable != null) throw param.throwable;
        return param.result;
    }

    static final class MethodHookParam {
        final Member method;
        final Object thisObject;
        final Object[] args;
        private Map<String, Object> extras;
        private Object result;
        private Throwable throwable;
        private boolean returnEarly;

        MethodHookParam(XposedInterface.Chain chain) {
            method = chain.getExecutable();
            thisObject = chain.getThisObject();
            args = chain.getArgs().toArray();
        }

        Object getResult() { return result; }
        Throwable getThrowable() { return throwable; }
        boolean hasThrowable() { return throwable != null; }

        void setResult(Object value) {
            result = value;
            throwable = null;
            returnEarly = true;
        }

        void setThrowable(Throwable failure) {
            throwable = failure;
            returnEarly = true;
        }

        Object getObjectExtra(String key) { return extras == null ? null : extras.get(key); }
        Object setObjectExtra(String key, Object value) {
            if (extras == null) extras = new HashMap<>();
            return extras.put(key, value);
        }
    }
}
