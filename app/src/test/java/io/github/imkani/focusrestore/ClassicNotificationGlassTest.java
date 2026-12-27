/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

import io.github.libxposed.api.XposedInterface;
import static org.junit.Assert.*;

public class ClassicNotificationGlassTest {
    private final Object glass = new Object();
    private final Object bionics = new Object();
    private final Object continuation = new Object();
    private final List<FocusHookCallback> callbacks = new ArrayList<>();
    private final List<String> diagnostics = new ArrayList<>();
    private int removed;

    private static final class Row {
        public Object invoke(Object style, Object blur, Object theme, Object control, Object next) {
            return control;
        }
    }

    private static final class Panel {
        public Object invoke(Object theme, Object control, Object mode, Object next) {
            return control;
        }
    }

    private FocusHookHandle register(Method method, FocusHookCallback callback) {
        assertEquals("invoke", method.getName());
        callbacks.add(callback);
        return new FocusHookHandle((XposedInterface.HookHandle) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{XposedInterface.HookHandle.class},
                (proxy, called, args) -> {
                    if (!"unhook".equals(called.getName())) throw new AssertionError(called);
                    removed++;
                    return null;
                }));
    }

    private Object[] invoke(int index, Object... initial) throws Throwable {
        XposedInterface.Chain chain = (XposedInterface.Chain) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{XposedInterface.Chain.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getExecutable": return (index == 0 ? Row.class : Panel.class).getDeclaredMethods()[0];
                        case "getThisObject": return index == 0 ? new Row() : new Panel();
                        case "getArgs": return Arrays.asList(initial);
                        case "proceed": return args[0];
                        default: throw new AssertionError(method);
                    }
                });
        return (Object[]) callbacks.get(index).intercept(chain);
    }

    @Test public void onlyChangesClassicFlagForGlassAndDefaultTheme() throws Throwable {
        new ClassicNotificationGlass().installPair(Row.class, Panel.class, glass, bionics,
                this::register, diagnostics::add);
        Object otherMaterial = new Object();
        for (boolean classic : new boolean[]{true, false}) {
            for (boolean theme : new boolean[]{true, false}) {
                for (boolean selected : new boolean[]{true, false}) {
                    Object mode = selected ? bionics : otherMaterial;
                    assertArrayEquals(new Object[]{theme, !classic || (theme && selected), mode, continuation},
                            invoke(1, theme, !classic, mode, continuation));
                    for (boolean blur : new boolean[]{true, false}) {
                        Object type = selected ? glass : otherMaterial;
                        assertArrayEquals(new Object[]{type, blur, theme, !classic || (theme && selected && blur),
                                continuation}, invoke(0, type, blur, theme, !classic, continuation));
                    }
                }
            }
        }
        assertFalse((Boolean) invoke(0, glass, null, true, false, continuation)[3]);
        assertFalse((Boolean) invoke(1, true, false, null, continuation)[1]);
        assertNull(invoke(1, true, null, bionics, continuation)[1]);
        assertEquals(0, removed);
    }

    @Test public void missingPanelSignatureInstallsNeitherMethod() {
        try {
            new ClassicNotificationGlass().installPair(Row.class, Row.class, glass, bionics,
                    this::register, diagnostics::add);
            fail("wrong panel arity");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getCause() instanceof NoSuchMethodException);
        }
        assertTrue(callbacks.isEmpty());
    }

    @Test public void panelFailureUnhooksRowAndLeavesCallbackInert() throws Throwable {
        IllegalStateException rejected = new IllegalStateException("panel rejected");
        try {
            new ClassicNotificationGlass().installPair(Row.class, Panel.class, glass, bionics,
                    (method, callback) -> {
                        if (method.getDeclaringClass() == Panel.class) throw rejected;
                        return register(method, callback);
                    }, diagnostics::add);
            fail("expected hook failure");
        } catch (IllegalStateException expected) {
            assertSame(rejected, expected);
        }
        assertEquals(1, removed);
        assertFalse((Boolean) invoke(0, glass, true, true, false, continuation)[3]);
        assertTrue(diagnostics.isEmpty());
    }
}
