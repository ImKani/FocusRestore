/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import android.os.Looper;
import android.service.notification.StatusBarNotification;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * ROM 接口来源见 Knowledge/rom/expired-focus-notification-icons.md。
 * 按当前通知代次临时取消焦点排序及图标分类，继续使用 SystemUI 的筛选、排序和绑定。
 */
final class ExpiredFocusNotificationIcons {
    private static final String NOTIFICATION = "com.android.systemui.statusbar.notification.";
    private static final String COLLECTION = NOTIFICATION + "collection.";

    private final HookInstaller installer;
    private final Supplier<Predicate<StatusBarNotification>> expirySnapshot;
    private Predicate<StatusBarNotification> expired;
    private Field entrySbn;
    private Field focusFlag;
    private Field promotedContent;
    private Field listBuilder;
    private Method representativeEntry;
    private Method rebuild;
    private WeakReference<Object> pipeline = new WeakReference<>(null);
    private boolean available;

    ExpiredFocusNotificationIcons(HookInstaller installer,
            Supplier<Predicate<StatusBarNotification>> expirySnapshot) {
        this.installer = installer;
        this.expirySnapshot = expirySnapshot;
    }

    void install(ClassLoader loader, boolean os4) {
        Class<?> entry = FocusReflection.findClass(COLLECTION + "NotificationEntry", loader);
        Class<?> listEntry = FocusReflection.findClass(COLLECTION + "ListEntry", loader);
        Class<?> pipelineEntry = FocusReflection.findClass(COLLECTION + "PipelineEntry", loader);
        Class<?> pipelineType = FocusReflection.findClass(COLLECTION + "NotifPipeline", loader);
        Class<?> builder = FocusReflection.findClass(COLLECTION + "ShadeListBuilder", loader);
        String coordinator = NOTIFICATION + "focus.FocusCoordinator";
        Method promote = FocusReflection.findMethodExact(FocusReflection.findClass(
                coordinator + (os4 ? "$2" : "$1"), loader), "shouldPromoteToTopLevel", entry);
        Method section = os4 ? FocusReflection.findMethodExact(FocusReflection.findClass(
                coordinator + "$1", loader), "isInSection", pipelineEntry) : null;
        Method compare = FocusReflection.findMethodExact(FocusReflection.findClass(COLLECTION
                + "legacy.NotificationRankingManagerInjectorImplKt$miuiRankingComparator$1", loader),
                "compare", pipelineEntry, pipelineEntry);
        Method toModel = FocusReflection.findMethodExact(FocusReflection.findClass(NOTIFICATION
                + "domain.interactor.ActiveNotificationsStoreBuilder", loader), "toModel", entry);
        entrySbn = requiredField(entry, "mSbn");
        focusFlag = requiredField(entrySbn.getType(), "mIsFocusNotification");
        promotedContent = os4 ? requiredField(entry, "mPromotedNotificationContentModels") : null;
        listBuilder = requiredField(pipelineType, "mShadeListBuilder");
        representativeEntry = FocusReflection.findMethodExact(os4 ? listEntry : pipelineEntry,
                "getRepresentativeEntry");
        rebuild = FocusReflection.findMethodExact(builder, "rebuildListIfBefore", int.class);

        installer.exact(builder, "buildList", new FocusHookCallback() {
            @Override protected void beforeHookedMethod(MethodHookParam param) {
                if (!available || Looper.myLooper() != Looper.getMainLooper()) return;
                param.setObjectExtra("previousExpiry", expired);
                expired = expirySnapshot.get();
            }
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!available || Looper.myLooper() != Looper.getMainLooper()) return;
                @SuppressWarnings("unchecked")
                Predicate<StatusBarNotification> previous =
                        (Predicate<StatusBarNotification>) param.getObjectExtra("previousExpiry");
                expired = previous;
            }
        });
        installer.method(promote, new WithoutFocusFlag(false, false));
        if (section != null) installer.method(section, new WithoutFocusFlag(true, false));
        installer.method(compare, new WithoutFocusFlag(true, false));
        installer.method(toModel, new WithoutFocusFlag(false, os4));
        installer.constructors(pipelineType, new FocusHookCallback() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!param.hasThrowable()) pipeline = new WeakReference<>(param.thisObject);
            }
        });
        available = true;
    }

    private static Field requiredField(Class<?> type, String name) {
        Field result = FocusReflection.findField(type, name);
        if (result == null) throw new IllegalStateException("Missing notification field " + name);
        return result;
    }

    boolean refresh() throws ReflectiveOperationException {
        Object owner = pipeline.get();
        if (!available || owner == null) return false;
        // 从主线程消息触发 idle 阶段的原生重建，复用系统现有通知集合及渲染回调。
        rebuild.invoke(listBuilder.get(owner), 0);
        return true;
    }

    private final class WithoutFocusFlag extends FocusHookCallback {
        private final boolean representative;
        private final boolean buildingStatusModel;

        WithoutFocusFlag(boolean representative, boolean buildingStatusModel) {
            this.representative = representative;
            this.buildingStatusModel = buildingStatusModel;
        }

        @Override protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
            if (Looper.myLooper() != Looper.getMainLooper() || expired == null) return;
            List<StatusBarNotification> masked = null;
            for (Object argument : param.args) {
                Object entry = argument;
                if (representative) {
                    if (!representativeEntry.getDeclaringClass().isInstance(argument)) continue;
                    entry = representativeEntry.invoke(argument);
                }
                if (entry == null) continue;
                Object sbn = entrySbn.get(entry);
                if (!(sbn instanceof StatusBarNotification) || !focusFlag.getBoolean(sbn)
                        || !expired.test((StatusBarNotification) sbn)) continue;
                if (masked == null) {
                    masked = new ArrayList<>(param.args.length);
                    param.setObjectExtra("focusFlags", masked);
                }
                masked.add((StatusBarNotification) sbn);
                focusFlag.setBoolean(sbn, false);
                if (buildingStatusModel) {
                    // 模型也由原生 chips 消费。已到期的 Focus 仅参加普通图标，不再创建另一条 chips。
                    Object content = promotedContent.get(entry);
                    if (content != null) {
                        param.setObjectExtra("promotedContent", content);
                        promotedContent.set(entry, null);
                    }
                }
            }
        }

        @Override protected void afterHookedMethod(MethodHookParam param) throws Throwable {
            @SuppressWarnings("unchecked")
            List<StatusBarNotification> masked = (List<StatusBarNotification>) param.getObjectExtra("focusFlags");
            if (masked == null) return;
            // 原生方法抛异常时也恢复通知身份，通知行、点击和其他 Focus 消费方继续读原字段。
            for (StatusBarNotification sbn : masked) focusFlag.setBoolean(sbn, true);
            Object content = param.getObjectExtra("promotedContent");
            if (content != null) promotedContent.set(param.args[0], content);
        }
    }
}
