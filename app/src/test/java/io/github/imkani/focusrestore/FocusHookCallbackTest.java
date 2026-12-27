/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import org.junit.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Arrays;

import io.github.libxposed.api.XposedInterface;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class FocusHookCallbackTest {
    private static final class Target {
        int transform(int value) { return value; }
    }

    @Test public void callbackMapsMutableArgumentsAndAfterResultToTheChain() throws Throwable {
        Method method = Target.class.getDeclaredMethod("transform", int.class);
        Target receiver = new Target();
        int[] proceeded = {0};
        FocusHookCallback callback = new FocusHookCallback() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                param.args[0] = 4;
                param.setObjectExtra("phase", "before");
            }

            @Override protected void afterHookedMethod(MethodHookParam param) {
                assertEquals("before", param.getObjectExtra("phase"));
                param.setResult(((Integer) param.getResult()) * 3);
            }
        };

        Object result = callback.intercept(chain(method, receiver, new Object[]{2},
                args -> {
                    proceeded[0]++;
                    return args[0];
                }));

        assertEquals(12, result);
        assertEquals(1, proceeded[0]);
    }

    @Test public void settingResultBeforeProceedSkipsTheOriginalCall() throws Throwable {
        Method method = Target.class.getDeclaredMethod("transform", int.class);
        int[] proceeded = {0};
        FocusHookCallback callback = new FocusHookCallback() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                param.setResult(7);
            }
        };

        Object result = callback.intercept(chain(method, new Target(), new Object[]{2}, args -> {
            proceeded[0]++;
            return args[0];
        }));

        assertEquals(7, result);
        assertEquals(0, proceeded[0]);
    }

    @Test public void originalExceptionIsVisibleToAfterCallbackAndPropagates() throws Throwable {
        Method method = Target.class.getDeclaredMethod("transform", int.class);
        IllegalStateException original = new IllegalStateException("origin");
        boolean[] observed = {false};
        FocusHookCallback callback = new FocusHookCallback() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                observed[0] = param.hasThrowable() && param.getThrowable() == original;
            }
        };

        try {
            callback.intercept(chain(method, new Target(), new Object[]{2}, args -> {
                throw original;
            }));
        } catch (IllegalStateException failure) {
            assertSame(original, failure);
        }

        assertTrue(observed[0]);
    }

    private static XposedInterface.Chain chain(Method method, Object receiver, Object[] initialArgs,
                                                Proceed proceed) {
        return (XposedInterface.Chain) Proxy.newProxyInstance(
                XposedInterface.Chain.class.getClassLoader(),
                new Class<?>[]{XposedInterface.Chain.class},
                (proxy, called, values) -> {
                    switch (called.getName()) {
                        case "getExecutable": return method;
                        case "getThisObject": return receiver;
                        case "getArgs": return Arrays.asList(initialArgs);
                        case "getArg": return initialArgs[(Integer) values[0]];
                        case "proceed":
                            Object[] args = values == null || values.length == 0
                                    ? initialArgs : (Object[]) values[0];
                            return proceed.call(args);
                        case "toString": return "TestChain";
                        case "hashCode": return System.identityHashCode(proxy);
                        case "equals": return proxy == values[0];
                        default: throw new UnsupportedOperationException(called.getName());
                    }
                });
    }

    private interface Proceed {
        Object call(Object[] args) throws Throwable;
    }
}
