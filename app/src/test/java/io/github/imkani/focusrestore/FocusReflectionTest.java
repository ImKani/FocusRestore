/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class FocusReflectionTest {
    private static class Overloads {
        String select(Object value) { return "object"; }
        String select(CharSequence value) { return "sequence"; }
        String select(String value) { return "string"; }
        long combine(int left, long right) { return left + right; }
    }

    private interface DefaultMethod {
        default String value() { return "interface"; }
    }

    private static final class ImplementsDefault implements DefaultMethod { }
    private static final class Counter {
        int count;
        private int value() { return ++count; }
        private int value(int n) { return n; }
        private static int other() { return 9; }
    }

    @Test public void repeatedLookupKeepsLiveInstanceOverloadsAndClassIdentity() {
        Counter first = new Counter();
        Counter second = new Counter();
        for (int i = 1; i <= 30; i++) {
            assertEquals(i, FocusReflection.callMethod(first, "value"));
            assertEquals("interface", FocusReflection.callMethod(new ImplementsDefault(), "value"));
            assertEquals(100, FocusReflection.callMethod(first, "value", 100));
        }
        assertEquals(1, FocusReflection.callMethod(second, "value"));
        assertEquals(9, FocusReflection.callStaticMethod(Counter.class, "other"));
        try {
            FocusReflection.callMethod(first, "other");
            fail("a static method was invoked as an instance member");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("other"));
        }
    }
    private static class Parent {
        Parent(String value) { }
    }
    private static final class Child extends Parent {
        Child() { super("child"); }
    }

    @Test public void callsMostSpecificOverloadAndSupportsPrimitiveArguments() {
        Overloads target = new Overloads();
        assertEquals("string", FocusReflection.callMethod(target, "select", "focus"));
        assertEquals("sequence", FocusReflection.callMethod(target, "select", new StringBuilder()));
        assertEquals(7L, FocusReflection.callMethod(target, "combine", 3, 4L));
    }

    @Test public void callsPublicInterfaceDefaultMethod() {
        assertEquals("interface", FocusReflection.callMethod(new ImplementsDefault(), "value"));
    }

    @Test public void constructorLookupNeverInstantiatesASuperclassInstead() {
        try {
            FocusReflection.newInstance(Child.class, "wrong constructor");
            fail("a superclass constructor cannot construct the requested child type");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains(Child.class.getName()));
        }
    }

    @Test public void additionalFieldsUseObjectIdentityAndCanBeRemoved() {
        String first = new String("same");
        String second = new String("same");
        Object value = new Object();

        FocusReflection.setAdditionalInstanceField(first, "state", value);

        assertSame(value, FocusReflection.getAdditionalInstanceField(first, "state"));
        assertNull(FocusReflection.getAdditionalInstanceField(second, "state"));
        assertSame(value, FocusReflection.removeAdditionalInstanceField(first, "state"));
        assertNull(FocusReflection.getAdditionalInstanceField(first, "state"));
    }
}
