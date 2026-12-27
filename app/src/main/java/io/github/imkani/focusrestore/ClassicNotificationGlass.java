/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.function.BiFunction;
import java.util.function.Consumer;

/**
 * 依据作者提供的「小米17ultra.OS4.系统界面.apk」中 com.android.systemui
 * 17.03.260226.r / 202602260 的 DEX 接口独立实现。出处为小米 HyperOS 4 系统界面
 * MiuiSystemUI.apk，具体权利人及私有许可未确认。仅使用下列两个状态计算的入参合同。
 */
final class ClassicNotificationGlass {
    private static final String ROW = "com.android.systemui.statusbar.notification.style.domain."
            + "NotificationMaterialStateInteractor$materialTypeState$1";
    private static final String PANEL = "com.miui.systemui.shade.blur."
            + "ShadeBlendBlurControllerImpl$isBionicsEnabled$1";
    private volatile boolean ready;

    static void install(ClassLoader loader) {
        try {
            // 同版本号也有不同实现。仅接入已核对的两处，不改全局控制中心状态或快捷设置布局。
            Class<?> row = FocusReflection.findClass(loader, ROW);
            Class<?> panel = FocusReflection.findClass(loader, PANEL);
            if (row == null || panel == null) throw new ClassNotFoundException(row == null ? ROW : PANEL);
            Object glass = material(row, "com.miui.systemui.material.MaterialType", "GLASS");
            Object bionics = material(panel,
                    "com.miui.interfaces.controlcenter.data.repository.MaterialMode$Bionics", "INSTANCE");
            new ClassicNotificationGlass().installPair(row, panel, glass, bionics,
                    new HookInstaller()::method, FocusHookDiagnostics::debug);
        } catch (Throwable failure) {
            FocusHookDiagnostics.error("OS4 classic notification glass unavailable, keeping native material", failure);
            return;
        }
        FocusHookDiagnostics.debug("OS4 classic notification glass installed row+panel");
    }

    private static Object material(Class<?> owner, String expected, String name) throws ReflectiveOperationException {
        Class<?> type = owner.getDeclaredField("L$0").getType();
        if (!expected.equals(type.getName())) throw new NoSuchFieldException(owner.getName() + ".L$0");
        // 多种面板材质经优化后共用 Bionics 类，只认玻璃对应的单例。
        Field field = type.getDeclaredField(name);
        if (!Modifier.isStatic(field.getModifiers()) || field.getType() != type) {
            throw new NoSuchFieldException(expected + "." + name);
        }
        field.setAccessible(true);
        Object value = field.get(null);
        if (value == null) throw new IllegalStateException("Null material " + field);
        return value;
    }

    private static Method target(Class<?> owner, Class<?>... types) throws NoSuchMethodException {
        Method method = owner.getDeclaredMethod("invoke", types);
        if (Modifier.isStatic(method.getModifiers()) || method.getReturnType() != Object.class) {
            throw new NoSuchMethodException(method.toString());
        }
        return method;
    }

    void installPair(Class<?> row, Class<?> panel, Object glass, Object bionics,
                     BiFunction<Method, FocusHookCallback, FocusHookHandle> hook, Consumer<String> debug) {
        Method rowMethod;
        Method panelMethod;
        try {
            rowMethod = target(row, Object.class, Object.class, Object.class, Object.class, Object.class);
            panelMethod = target(panel, Object.class, Object.class, Object.class, Object.class);
        } catch (NoSuchMethodException failure) {
            throw new IllegalStateException("Unexpected OS4 material flow", failure);
        }
        FocusHookHandle first = hook.apply(rowMethod, new MaterialInput(true, glass, debug));
        try {
            hook.apply(panelMethod, new MaterialInput(false, bionics, debug));
            // 安装中途或回滚失败时，已注册的回调也不得单独改变通知材质。
            ready = true;
        } catch (RuntimeException | Error failure) {
            try {
                first.unhook();
            } catch (Throwable cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private final class MaterialInput extends FocusHookCallback {
        private final boolean row;
        private final Object material;
        private final Consumer<String> debug;
        private boolean reported;

        MaterialInput(boolean row, Object material, Consumer<String> debug) {
            this.row = row;
            this.material = material;
            this.debug = debug;
        }

        @Override protected void beforeHookedMethod(MethodHookParam param) {
            if (!ready) return;
            Object[] args = param.args;
            // 通知依次为材质、模糊、默认主题、控制中心、续体。面板为默认主题、控制中心、材质、续体。
            // 面板的模糊开关与展开比例由后续原生流实时处理，不在这里固定半径。
            if (row) {
                if (args[0] != material || !Boolean.TRUE.equals(args[1]) || !Boolean.TRUE.equals(args[2])) return;
            } else if (!Boolean.TRUE.equals(args[0]) || args[2] != material) {
                return;
            }
            int index = row ? 3 : 1;
            if (!Boolean.FALSE.equals(args[index])) return;
            args[index] = Boolean.TRUE;
            if (BuildConfig.DEBUG && !reported) {
                reported = true;
                debug.accept("OS4 classic notification glass input adjusted stage=" + (row ? "row" : "panel"));
            }
        }
    }
}
