/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

/** Reflection for optional private SystemUI APIs and module-owned object state. */
final class FocusReflection {
    private static final WeakIdentityMap<Map<String, Object>> ADDITIONAL_FIELDS =
            new WeakIdentityMap<>();
    // 只复用查找成功的无参实例方法。Method 也须弱引用，否则会经声明类留住插件加载器。
    private static final Map<Class<?>, Map<String, WeakReference<Method>>> NO_ARG_METHODS =
            new WeakHashMap<>();

    private FocusReflection() { }

    static Class<?> findClass(ClassLoader loader, String name) {
        try {
            return Class.forName(name, false, loader);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Class<?> findClass(String name, ClassLoader loader) {
        return findClass(loader, name);
    }

    static Class<?> findFirstClass(ClassLoader loader, String... names) {
        for (String name : names) {
            Class<?> value = findClass(loader, name);
            if (value != null) return value;
        }
        return null;
    }

    static boolean hasMethod(Class<?> owner, String name, Class<?>... parameterTypes) {
        if (owner == null) return false;
        try {
            findMethodExact(owner, name, (Object[]) parameterTypes);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean hasField(Class<?> owner, String name) {
        return findFieldIfExists(owner, name) != null;
    }

    static Field findField(Class<?> owner, String name) {
        if (owner == null || name == null) return null;
        try {
            Field field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Field findFieldIfExists(Class<?> owner, String name) {
        for (Class<?> current = owner; current != null; current = current.getSuperclass()) {
            Field field = findField(current, name);
            if (field != null) return field;
        }
        return null;
    }

    static Method findMethodExact(Class<?> owner, String name, Object... parameterTypes) {
        if (owner == null) throw new IllegalArgumentException("missing class for " + name);
        Class<?>[] types = new Class<?>[parameterTypes.length];
        for (int i = 0; i < parameterTypes.length; i++) {
            Object type = parameterTypes[i];
            if (type instanceof Class<?>) {
                types[i] = (Class<?>) type;
            } else if (type instanceof String) {
                try {
                    types[i] = Class.forName((String) type, false, owner.getClassLoader());
                } catch (ClassNotFoundException failure) {
                    throw new IllegalArgumentException("missing parameter type " + type, failure);
                }
            } else {
                throw new IllegalArgumentException("invalid parameter type for " + name);
            }
        }
        for (Class<?> current = owner; current != null; current = current.getSuperclass()) {
            try {
                Method method = current.getDeclaredMethod(name, types);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {
                // Continue through the class hierarchy.
            }
        }
        try {
            Method method = owner.getMethod(name, types);
            method.setAccessible(true);
            return method;
        } catch (NoSuchMethodException ignored) {
            // Public interface methods are included by getMethod.
        }
        throw new IllegalArgumentException("missing method " + owner.getName() + "#" + name);
    }

    static Object callMethod(Object receiver, String name, Object... args) {
        if (receiver == null) throw new IllegalArgumentException("missing receiver for " + name);
        Class<?> owner = receiver.getClass();
        Method method = args.length == 0 ? noArgMethod(owner, name, args)
                : resolveMethod(owner, name, false, args);
        return invoke(method, receiver, args);
    }

    private static Method noArgMethod(Class<?> owner, String name, Object[] args) {
        synchronized (NO_ARG_METHODS) {
            Map<String, WeakReference<Method>> methods = NO_ARG_METHODS.get(owner);
            WeakReference<Method> ref = methods == null ? null : methods.get(name);
            Method cached = ref == null ? null : ref.get();
            if (cached != null) return cached;
        }
        // 不在锁内查找或执行宿主方法。重名类、父类方法和接口默认方法沿用原有选择顺序。
        Method resolved = resolveMethod(owner, name, false, args);
        synchronized (NO_ARG_METHODS) {
            NO_ARG_METHODS.computeIfAbsent(owner, ignored -> new HashMap<>())
                    .put(name, new WeakReference<>(resolved));
        }
        return resolved;
    }

    static Object callStaticMethod(Class<?> owner, String name, Object... args) {
        if (owner == null) throw new IllegalArgumentException("missing class for " + name);
        return invoke(resolveMethod(owner, name, true, args), null, args);
    }

    static Object newInstance(Class<?> owner, Object... args) {
        if (owner == null) throw new IllegalArgumentException("missing class for constructor");
        for (Constructor<?> constructor : owner.getDeclaredConstructors()) {
            if (!matches(constructor.getParameterTypes(), args)) continue;
            try {
                constructor.setAccessible(true);
                return constructor.newInstance(args);
            } catch (InvocationTargetException failure) {
                throw new InvocationTargetError(failure.getCause());
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("cannot construct " + owner.getName(), failure);
            }
        }
        throw new IllegalArgumentException("missing constructor " + owner.getName());
    }

    static Object getObjectField(Object owner, String name) {
        return getField(owner, name);
    }

    /**
     * 两版沿用 NotificationEntry 的 key/mKey 和 mSbn/sbn 读取顺序。
     * 来源为工作区已核对的小米 SystemUI OS3 16.03.251211.r、OS4 17.03.260226.r，
     * 见 Knowledge/rom/systemui-content-chain.md 与 Notes/analysis/FocusRestore-0.67.0-复刻/02-双系统与通知链.md。
     * ROM 的具体版权所有者和私有许可未确认；旧字段名沿用模块兼容路径，返回原对象供调用方判断身份。
     */
    static Object notificationEntryKeyValue(Object entry) {
        return firstEntryField(entry, "key", "mKey");
    }

    static Object notificationEntrySbn(Object entry) {
        return firstEntryField(entry, "mSbn", "sbn");
    }

    private static Object firstEntryField(Object entry, String primary, String alias) {
        if (entry == null) return null;
        boolean staticField = entry instanceof Class<?>;
        Class<?> type = staticField ? (Class<?>) entry : entry.getClass();
        Object receiver = staticField ? null : entry;
        Object value = readOptionalEntryField(type, receiver, primary);
        // 只在读不到原值时尝试旧名；类型和空字符串由各 ROM 的原调用方判断。
        return value != null ? value : readOptionalEntryField(type, receiver, alias);
    }

    private static Object readOptionalEntryField(Class<?> type, Object receiver, String name) {
        try {
            Field field = findFieldIfExists(type, name);
            if (field == null || (receiver == null && !Modifier.isStatic(field.getModifiers()))) return null;
            return field.get(receiver);
        } catch (IllegalAccessException | IllegalArgumentException | SecurityException | LinkageError unavailable) {
            // 可选字段不可读时沿用原缺省路径；后续身份和隐私校验仍按当前调用方执行。
            return null;
        }
    }

    static boolean getBooleanField(Object owner, String name) {
        return Boolean.TRUE.equals(getField(owner, name));
    }

    static int getIntField(Object owner, String name) {
        Object value = getField(owner, name);
        return value instanceof Number ? ((Number) value).intValue() : 0;
    }

    static void setObjectField(Object owner, String name, Object value) {
        setField(owner, name, value);
    }

    static void setBooleanField(Object owner, String name, boolean value) {
        setField(owner, name, value);
    }

    static void setIntField(Object owner, String name, int value) {
        setField(owner, name, value);
    }

    static Object getStaticObjectField(Class<?> owner, String name) {
        return getField(owner, name);
    }

    static Object getAdditionalInstanceField(Object owner, String name) {
        synchronized (ADDITIONAL_FIELDS) {
            Map<String, Object> fields = ADDITIONAL_FIELDS.get(owner);
            return fields == null ? null : fields.get(name);
        }
    }

    static Object setAdditionalInstanceField(Object owner, String name, Object value) {
        if (owner == null) throw new IllegalArgumentException("missing additional-field owner");
        synchronized (ADDITIONAL_FIELDS) {
            Map<String, Object> fields = ADDITIONAL_FIELDS.get(owner);
            if (fields == null) {
                fields = Collections.synchronizedMap(new HashMap<>());
                ADDITIONAL_FIELDS.put(owner, fields);
            }
            return fields.put(name, value);
        }
    }

    static Object removeAdditionalInstanceField(Object owner, String name) {
        synchronized (ADDITIONAL_FIELDS) {
            Map<String, Object> fields = ADDITIONAL_FIELDS.get(owner);
            if (fields == null) return null;
            Object removed = fields.remove(name);
            if (fields.isEmpty()) ADDITIONAL_FIELDS.remove(owner);
            return removed;
        }
    }

    static FocusHookHandle findAndHookMethod(Class<?> owner, String name,
                                              Object... parameterTypesAndCallback) {
        FocusHookCallback callback = (FocusHookCallback) parameterTypesAndCallback[
                parameterTypesAndCallback.length - 1];
        Method method = findMethodExact(owner, name,
                java.util.Arrays.copyOf(parameterTypesAndCallback,
                        parameterTypesAndCallback.length - 1));
        return FocusHookBridge.hookMethod(method, callback);
    }

    static String capability(Class<?> owner, String name, Class<?>... parameterTypes) {
        boolean available = parameterTypes.length == 0 ? hasAnyMethod(owner, name)
                : hasMethod(owner, name, parameterTypes);
        return name + "=" + (available ? "available" : "missing");
    }

    private static Object getField(Object owner, String name) {
        if (owner == null) throw new IllegalArgumentException("missing field owner " + name);
        boolean staticField = owner instanceof Class<?>;
        Class<?> type = staticField ? (Class<?>) owner : owner.getClass();
        Field field = findFieldIfExists(type, name);
        if (field == null) throw new IllegalArgumentException("missing field " + type.getName() + "#" + name);
        try {
            return field.get(staticField ? null : owner);
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException("cannot read field " + type.getName() + "#" + name, failure);
        }
    }

    private static void setField(Object owner, String name, Object value) {
        if (owner == null) throw new IllegalArgumentException("missing field owner " + name);
        boolean staticField = owner instanceof Class<?>;
        Class<?> type = staticField ? (Class<?>) owner : owner.getClass();
        Field field = findFieldIfExists(type, name);
        if (field == null) throw new IllegalArgumentException("missing field " + type.getName() + "#" + name);
        try {
            field.set(staticField ? null : owner, value);
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException("cannot write field " + type.getName() + "#" + name, failure);
        }
    }

    private static Method resolveMethod(Class<?> owner, String name, boolean requireStatic,
                                       Object[] args) {
        Method match = null;
        int bestScore = Integer.MAX_VALUE;
        for (Class<?> current = owner; current != null; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (!name.equals(method.getName())
                        || Modifier.isStatic(method.getModifiers()) != requireStatic) continue;
                int score = matchScore(method.getParameterTypes(), args);
                if (score >= 0 && score < bestScore) {
                    match = method;
                    bestScore = score;
                }
            }
        }
        for (Method method : owner.getMethods()) {
            if (!name.equals(method.getName())
                    || Modifier.isStatic(method.getModifiers()) != requireStatic) continue;
            int score = matchScore(method.getParameterTypes(), args);
            if (score >= 0 && score < bestScore) {
                match = method;
                bestScore = score;
            }
        }
        if (match == null) throw new IllegalArgumentException(
                "missing method " + owner.getName() + "#" + name);
        match.setAccessible(true);
        return match;
    }

    private static boolean matches(Class<?>[] parameterTypes, Object[] args) {
        return matchScore(parameterTypes, args) >= 0;
    }

    private static int matchScore(Class<?>[] parameterTypes, Object[] args) {
        if (parameterTypes.length != args.length) return -1;
        int score = 0;
        for (int i = 0; i < parameterTypes.length; i++) {
            if (args[i] == null) {
                if (parameterTypes[i].isPrimitive()) return -1;
                score += 20 - typeDepth(parameterTypes[i]);
                continue;
            }
            Class<?> expected = wrap(parameterTypes[i]);
            Class<?> actual = args[i].getClass();
            if (!expected.isAssignableFrom(actual)) return -1;
            if (expected != actual) score += assignabilityDistance(actual, expected);
        }
        return score;
    }

    private static int assignabilityDistance(Class<?> actual, Class<?> expected) {
        if (expected == Object.class) return 100;
        int distance = 1;
        for (Class<?> current = actual.getSuperclass(); current != null;
             current = current.getSuperclass(), distance++) {
            if (current == expected) return distance;
        }
        return 4;
    }

    private static int typeDepth(Class<?> type) {
        int depth = 0;
        for (Class<?> current = type; current != null; current = current.getSuperclass()) depth++;
        return depth;
    }

    private static Class<?> wrap(Class<?> type) {
        if (!type.isPrimitive()) return type;
        if (type == boolean.class) return Boolean.class;
        if (type == byte.class) return Byte.class;
        if (type == char.class) return Character.class;
        if (type == short.class) return Short.class;
        if (type == int.class) return Integer.class;
        if (type == long.class) return Long.class;
        if (type == float.class) return Float.class;
        if (type == double.class) return Double.class;
        return Void.class;
    }

    private static Object invoke(Method method, Object receiver, Object[] args) {
        try {
            return method.invoke(receiver, args);
        } catch (InvocationTargetException failure) {
            throw new InvocationTargetError(failure.getCause());
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("cannot invoke " + method, failure);
        }
    }

    private static boolean hasAnyMethod(Class<?> owner, String name) {
        if (owner == null) return false;
        for (Class<?> current = owner; current != null; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (name.equals(method.getName())) return true;
            }
        }
        return false;
    }

    static final class InvocationTargetError extends Error {
        private static final long serialVersionUID = 1L;

        InvocationTargetError(Throwable cause) {
            super(cause);
        }
    }

    static Object fieldOrNull(Object target, String name) {
        if (target == null) return null;
        try {
            return FocusReflection.getObjectField(target, name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean booleanFieldOr(Object target, String name, boolean fallback) {
        if (target == null) return fallback;
        try {
            return FocusReflection.getBooleanField(target, name);
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    static Object invokeNoArg(Object target, String method) throws Exception {
        Method value = target.getClass().getMethod(method);
        value.setAccessible(true);
        return value.invoke(target);
    }

    static String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

}
