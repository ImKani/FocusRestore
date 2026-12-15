/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package com.hyperos3.focusrestore;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import com.hyperos3.focusrestore.FocusIconResolver.SelectedFocusIcon;
import com.hyperos3.focusrestore.IslandRuleTextCoordinator.IslandText;

import static com.hyperos3.focusrestore.FocusHookDiagnostics.debug;
import static com.hyperos3.focusrestore.FocusHookDiagnostics.error;
import static com.hyperos3.focusrestore.DebugText.preview;
import static com.hyperos3.focusrestore.FocusReflection.booleanFieldOr;
import static com.hyperos3.focusrestore.FocusReflection.fieldOrNull;
import static com.hyperos3.focusrestore.FocusReflection.stringValue;

/** 管理 OS3 Bean 原值和副本身份，按原条件接管、回退或应用图标。 */
final class OS3BeanBinding {
    private final HookSettingsCoordinator settingsCoordinator;
    private final FocusHookDiagnostics diagnostics;
    private final FocusIconResolver iconResolver;
    private final IslandRuleTextCoordinator rules;
    private final NotificationEntryIndex entryIndex;
    private final Supplier<Context> context;
    private final Function<Object, FocusData> readExpanded;
    private final Predicate<FocusData> shouldConvert;
    private final Predicate<String> isActiveMedia;
    private final Consumer<String> rememberConverted;

    OS3BeanBinding(HookSettingsCoordinator settingsCoordinator, FocusHookDiagnostics diagnostics,
            FocusIconResolver iconResolver, IslandRuleTextCoordinator rules, NotificationEntryIndex entryIndex,
            Supplier<Context> context, Function<Object, FocusData> readExpanded, Predicate<FocusData> shouldConvert,
            Predicate<String> isActiveMedia, Consumer<String> rememberConverted) {
        this.settingsCoordinator = settingsCoordinator;
        this.diagnostics = diagnostics;
        this.iconResolver = iconResolver;
        this.rules = rules;
        this.entryIndex = entryIndex;
        this.context = context;
        this.readExpanded = readExpanded;
        this.shouldConvert = shouldConvert;
        this.isActiveMedia = isActiveMedia;
        this.rememberConverted = rememberConverted;
    }

    void linkPromptCopy(Object copy, Object writer) {
        if (copy != null && copy != writer && writer != null
                && fieldOrNull(copy, "sbn") == fieldOrNull(writer, "sbn")) {
            promptCopyWriters.put(copy, new WeakReference<>(writer));
        } else {
            promptCopyWriters.remove(copy);
        }
    }

    boolean wasPreMarked(Object expanded) { return preMarkedIslands.contains(expanded); }

    void markIsland(Object expanded) { preMarkedIslands.add(expanded); }

    void rememberOriginalFocus(Object expanded, boolean original) {
        preMarkedOriginalFocus.put(expanded, original);
    }

    boolean converted(Object bean) { return convertedBeans.containsKey(bean); }

    // OS3 rejects the legacy miui.focus.rv when used as contentRemoteViews.
    private static final boolean FALLBACK_MAIN_RV_FOR_STATUS_BAR = false;

    // 转换标记只在接管成功后设置，媒体和原生图标则可单独留有恢复状态。
    private final WeakIdentityMap<Boolean> convertedBeans = new WeakIdentityMap<>();

    private final Map<Object, Boolean> preMarkedOriginalFocus = Collections.synchronizedMap(
            new WeakHashMap<>());

    private final Set<Object> preMarkedIslands = Collections.synchronizedSet(
            Collections.newSetFromMap(new WeakHashMap<>()));

    private final WeakIdentityMap<OriginalBeanState> originalBeanStates = new WeakIdentityMap<>();

    private final WeakIdentityMap<WeakReference<Object>> promptCopyWriters = new WeakIdentityMap<>();

    private void patchMediaBean(Object bean, FocusData data, String stage) {
        String current = stringValue(fieldOrNull(bean, "content"));
        OriginalBeanState state;
        synchronized (originalBeanStates) {
            state = originalBeanStates.get(bean);
            if (state == null) {
                Object expanded = fieldOrNull(bean, "sbn");
                Boolean original = preMarkedOriginalFocus.remove(expanded);
                state = new OriginalBeanState(expanded,
                        original != null ? original : booleanFieldOr(expanded,
                                "mIsFocusNotification", false), current,
                        fieldOrNull(bean, "icon"), fieldOrNull(bean, "iconDark"),
                        fieldOrNull(bean, "drawable"), fieldOrNull(bean, "drawableDark"));
                originalBeanStates.put(bean, state);
            } else if (!TextUtils.equals(current, state.lastConvertedContent)) {
                state.originalContent = current;
            }
            state.lastConvertedContent = data.mediaContent.assembleText(
                    settingsCoordinator.current().mediaBriefDisplay, settingsCoordinator.current().mediaBriefFields,
                    context.get());
        }
        try {
            String mediaText = data.mediaContent.assembleText(settingsCoordinator.current().mediaBriefDisplay,
                    settingsCoordinator.current().mediaBriefFields, context.get());
            FocusReflection.setObjectField(bean, "content", mediaText);
            data.content = mediaText;
            data.isFocus = true;
            preMarkedIslands.remove(state.expanded);
            FocusHookDiagnostics.log(stage + " applied media content key=" + data.key
                    + " playing=" + (data.mediaContent == null ? "unknown"
                                        : data.mediaContent.playing));
        } catch (Throwable t) {
            error(stage + " applyMediaContent", t);
        }
    }

    void patchBean(Object bean, String stage) {
        FocusData data = inspectBean(bean);
        if (data == null) {
            FocusHookDiagnostics.log(stage + " bean=null");
            return;
        }

        OriginalBeanState savedState;
        synchronized (originalBeanStates) {
            savedState = originalBeanStates.get(bean);
        }
        if (savedState != null && savedState.nativeIconOnly) {
            // 原生图标修改没有接管正文或 Focus 标记，Bean 原位更新时不能恢复旧正文。
            restoreOriginalBean(bean, data, stage + "NativeIconRestore");
            savedState = null;
        }
        if (savedState != null) {
            data.isFocus = savedState.originalFocus || data.hasExplicitFocusData;
            data.isOriginalFocus = savedState.originalFocus || data.hasExplicitFocusData;
        }
        if (data.mediaContent != null && isActiveMedia.test(data.key)
                && settingsCoordinator.current().mediaFocusEnabled) {
            patchMediaBean(bean, data, stage);
        } else {
            boolean convert = shouldConvert.test(data);
            IslandText islandText = convert ? rules.extractIslandContent(data) : null;
            if (islandText != null && !TextUtils.isEmpty(islandText.text)) {
            try {
                // Keep the OEM value so a reused Bean can be restored when the
                // payload, settings, or notification identity changes.
                String current = stringValue(fieldOrNull(bean, "content"));
                OriginalBeanState state;
                synchronized (originalBeanStates) {
                    state = originalBeanStates.get(bean);
                    if (state == null) {
                        Object expanded = fieldOrNull(bean, "sbn");
                        Boolean preMarkedFocus = preMarkedOriginalFocus.remove(expanded);
                        boolean originalFocus = preMarkedFocus != null
                                ? preMarkedFocus : booleanFieldOr(expanded,
                                "mIsFocusNotification", data.isFocus);
                        state = new OriginalBeanState(expanded, originalFocus, current,
                                fieldOrNull(bean, "icon"), fieldOrNull(bean, "iconDark"),
                                fieldOrNull(bean, "drawable"), fieldOrNull(bean, "drawableDark"));
                        originalBeanStates.put(bean, state);
                    } else if (!TextUtils.equals(current, state.lastConvertedContent)) {
                        state.originalContent = current;
                    }
                    state.lastConvertedContent = islandText.text;
                }
                FocusReflection.setObjectField(bean, "content", islandText.text);
                Object expanded = state.expanded;
                preMarkedIslands.remove(expanded);
                preMarkedOriginalFocus.remove(expanded);
                data.content = islandText.text;
                data.isFocus = true;
                applyConvertedBeanIcon(bean, state, data, stage);
                convertedBeans.put(bean, Boolean.TRUE);
                rememberConverted.accept(data.key);
                rules.scheduleOS3BeanRule(bean, data);
                FocusHookDiagnostics.log(stage + " applied island focus source=" + islandText.source
                        + " oemContent=" + preview(current));
            } catch (Throwable t) {
                error(stage + " applyIslandContent", t);
            }
        } else if (convert && iconResolver.hasSelectableIslandIcon(
                data.notification, data.islandParam, data.packageName)) {
            // 仅有图片的岛载荷仍可转换；资格与图标优先级分开，实际显示图标继续按四来源排序。
            String current = stringValue(fieldOrNull(bean, "content"));
            OriginalBeanState state;
            synchronized (originalBeanStates) {
                state = originalBeanStates.get(bean);
                if (state == null) {
                    Object expanded = fieldOrNull(bean, "sbn");
                    Boolean preMarkedFocus = preMarkedOriginalFocus.remove(expanded);
                    boolean originalFocus = preMarkedFocus != null
                            ? preMarkedFocus : booleanFieldOr(expanded,
                            "mIsFocusNotification", data.isFocus);
                    state = new OriginalBeanState(expanded, originalFocus, current,
                            fieldOrNull(bean, "icon"), fieldOrNull(bean, "iconDark"),
                            fieldOrNull(bean, "drawable"), fieldOrNull(bean, "drawableDark"));
                    originalBeanStates.put(bean, state);
                }
            }
            if (applyConvertedBeanIcon(bean, state, data, stage + "IconOnly")) {
                data.isFocus = true;
                convertedBeans.put(bean, Boolean.TRUE);
                rememberConverted.accept(data.key);
                rules.scheduleOS3BeanRule(bean, data);
                FocusHookDiagnostics.log(stage + " applied island icon-only focus");
            } else {
                restoreOriginalBean(bean, data, stage);
            }
        } else {
            if (diagnostics.firstDiagnosis(stage + "|" + data.key)) {
                debug(stage + " island not applied key=" + data.key + " package=" + data.packageName
                        + " shouldConvert=" + convert + " parsedText="
                        + (islandText == null ? "none" : "empty"));
            }
            restoreOriginalBean(bean, data, stage);
            Object expanded = fieldOrNull(bean, "sbn");
            preMarkedIslands.remove(expanded);
            preMarkedOriginalFocus.remove(expanded);
        }
        }

        // OS3 时钟可直接成为原生 Focus；图标设置独立于岛文字转换，原生 RV 内部图标仍由 ROM 管理。
        if (data.isFocus && !convertedBeans.containsKey(bean) && data.contentRv == null
                && data.contentNightRv == null && !data.hasBarRv && !data.hasMainRv) {
            OriginalBeanState iconState;
            synchronized (originalBeanStates) {
                iconState = originalBeanStates.get(bean);
                if (iconState == null) {
                    Object expanded = fieldOrNull(bean, "sbn");
                    iconState = new OriginalBeanState(expanded, data.isOriginalFocus,
                            stringValue(fieldOrNull(bean, "content")), fieldOrNull(bean, "icon"),
                            fieldOrNull(bean, "iconDark"), fieldOrNull(bean, "drawable"), fieldOrNull(bean, "drawableDark"));
                    iconState.nativeIconOnly = true;
                    originalBeanStates.put(bean, iconState);
                }
            }
            applyConvertedBeanIcon(bean, iconState, data, stage + "NativeIcon");
        }

        if (FALLBACK_MAIN_RV_FOR_STATUS_BAR && data.isFocus) {
            try {
                Object contentRv = fieldOrNull(bean, "contentRemoteViews");
                if (contentRv == null && data.mainRv != null) {
                    FocusReflection.setObjectField(bean, "contentRemoteViews", data.mainRv);
                    data.contentRv = data.mainRv;
                    FocusHookDiagnostics.log(stage + " filled contentRemoteViews from miui.focus.rv");
                }

                Object nightRv = fieldOrNull(bean, "contentNightRemoteViews");
                if (nightRv == null && data.mainNightRv != null) {
                    FocusReflection.setObjectField(bean, "contentNightRemoteViews", data.mainNightRv);
                    data.contentNightRv = data.mainNightRv;
                    FocusHookDiagnostics.log(stage + " filled contentNightRemoteViews from miui.focus.rvNight");
                }
            } catch (Throwable t) {
                error(stage + " patchBean", t);
            }
        }

        FocusHookDiagnostics.log(stage + " " + data.summary());
    }

    private boolean applyConvertedBeanIcon(Object bean, OriginalBeanState state,
                                        FocusData data, String stage) {
        SelectedFocusIcon light = iconResolver.selectFocusIcon(data.notification, data.islandParam, data.packageName,
                data.sbn, true);
        if (light == null) {
            restoreConvertedBeanIcon(bean, state, stage);
            return false;
        }
        if (context.get() == null) return false;
        int iconSizePx = FocusIconStyler.statusBarSizePx(context.get(), settingsCoordinator.current().focusIconSizeDp);
        SelectedFocusIcon dark = iconResolver.selectDarkFocusIcon(data.notification, data.islandParam, light);
        if (dark == null) dark = light;
        final FocusIconStyler.Result styledLight;
        final FocusIconStyler.Result styledDark;
        try {
            styledLight = FocusIconStyler.loadAtSize(context.get(), light.icon,
                    light.islandIcon, light.tint, Color.WHITE, iconSizePx, settingsCoordinator.current().iconDominantColorPercent);
            styledDark = FocusIconStyler.loadAtSize(context.get(), dark.icon,
                    dark.islandIcon, dark.tint, Color.BLACK, iconSizePx, settingsCoordinator.current().iconDominantColorPercent);
            if (styledLight == null || styledDark == null) {
                FocusHookDiagnostics.log(stage + " island focus icon load returned null package=" + data.packageName
                        + " lightType=" + light.icon.getType()
                        + " darkType=" + dark.icon.getType());
                restoreConvertedBeanIcon(bean, state, stage + " nullIslandIcon");
                return false;
            }
        } catch (Throwable throwable) {
            error(stage + " loadIslandIcon", throwable);
            return false;
        }
        Icon lightIcon = styledLight.icon;
        Icon darkIcon = styledDark.icon;
        Drawable drawable = styledLight.drawable;
        Drawable drawableDark = styledDark.drawable;

        refreshOriginalBeanIconState(bean, state);
        boolean success = true;
        if (hasField(bean, "icon")) {
            state.patchedIcon = setObjectField(bean, "icon", lightIcon,
                    stage + " setIcon");
            if (state.patchedIcon) state.lastConvertedIcon = lightIcon;
            else success = false;
        }
        if (hasField(bean, "iconDark")) {
            state.patchedIconDark = setObjectField(bean, "iconDark", darkIcon,
                    stage + " setIconDark");
            if (state.patchedIconDark) state.lastConvertedIconDark = darkIcon;
            else success = false;
        }
        if (hasField(bean, "drawable")) {
            state.patchedDrawable = setObjectField(bean, "drawable", drawable,
                    stage + " setDrawable");
            if (state.patchedDrawable) state.lastConvertedDrawable = drawable;
            else success = false;
        }
        if (hasField(bean, "drawableDark")) {
            state.patchedDrawableDark = setObjectField(bean, "drawableDark", drawableDark,
                    stage + " setDrawableDark");
            if (state.patchedDrawableDark) state.lastConvertedDrawableDark = drawableDark;
            else success = false;
        }
        if (!success) {
            restoreConvertedBeanIcon(bean, state, stage + " rollbackIslandIcon");
            return false;
        }
        FocusHookDiagnostics.log(stage + " applied island focus icon light=" + light.source
                + " dark=" + dark.source + " sizePx=" + iconSizePx
                + " tintRequested=" + light.tint + "/" + dark.tint
                + " tintApplied=" + styledLight.tintApplied + "/" + styledDark.tintApplied
                + " nativeIconOnly=" + state.nativeIconOnly);
        if (light.captureSample != null) {
            debug("small-icon sample=" + light.captureSample + " stage=os3-render tintApplied="
                    + styledLight.tintApplied + "/" + styledDark.tintApplied);
        }
        return true;
    }

    private void refreshOriginalBeanIconState(Object bean, OriginalBeanState state) {
        Object current = fieldOrNull(bean, "icon");
        if (!state.patchedIcon || current != state.lastConvertedIcon) state.originalIcon = current;
        current = fieldOrNull(bean, "iconDark");
        if (!state.patchedIconDark || current != state.lastConvertedIconDark) {
            state.originalIconDark = current;
        }
        current = fieldOrNull(bean, "drawable");
        if (!state.patchedDrawable || current != state.lastConvertedDrawable) {
            state.originalDrawable = current;
        }
        current = fieldOrNull(bean, "drawableDark");
        if (!state.patchedDrawableDark || current != state.lastConvertedDrawableDark) {
            state.originalDrawableDark = current;
        }
    }

    private boolean restoreConvertedBeanIcon(Object bean, OriginalBeanState state, String stage) {
        refreshOriginalBeanIconState(bean, state);
        boolean success = true;
        if (state.patchedIcon) {
            boolean restored = setObjectField(bean, "icon", state.originalIcon, stage + " icon");
            state.patchedIcon = !restored;
            if (restored) state.lastConvertedIcon = null;
            success &= restored;
        }
        if (state.patchedIconDark) {
            boolean restored = setObjectField(bean, "iconDark", state.originalIconDark,
                    stage + " iconDark");
            state.patchedIconDark = !restored;
            if (restored) state.lastConvertedIconDark = null;
            success &= restored;
        }
        if (state.patchedDrawable) {
            boolean restored = setObjectField(bean, "drawable", state.originalDrawable,
                    stage + " drawable");
            state.patchedDrawable = !restored;
            if (restored) state.lastConvertedDrawable = null;
            success &= restored;
        }
        if (state.patchedDrawableDark) {
            boolean restored = setObjectField(bean, "drawableDark", state.originalDrawableDark,
                    stage + " drawableDark");
            state.patchedDrawableDark = !restored;
            if (restored) state.lastConvertedDrawableDark = null;
            success &= restored;
        }
        return success;
    }

    void restoreOriginalBean(Object bean, FocusData data, String stage) {
        OriginalBeanState state;
        synchronized (originalBeanStates) {
            state = originalBeanStates.get(bean);
        }
        if (state == null) return;
        if (state.nativeIconOnly) {
            if (restoreConvertedBeanIcon(bean, state, stage + " restoreNativeIcon")) {
                synchronized (originalBeanStates) {
                    if (originalBeanStates.get(bean) == state) originalBeanStates.remove(bean);
                }
            }
            return;
        }
        clearPreMark(state.expanded, false);
        boolean contentRestored = setObjectField(bean, "content", state.originalContent,
                stage + " restoreContent");
        boolean iconRestored = restoreConvertedBeanIcon(bean, state, stage + " restoreIcon");
        boolean focusRestored = true;
        if (state.expanded != null && hasField(state.expanded, "mIsFocusNotification")) {
            try {
                FocusReflection.setBooleanField(state.expanded, "mIsFocusNotification",
                        state.originalFocus);
            } catch (Throwable throwable) {
                focusRestored = false;
                error(stage + " restoreFocusField", throwable);
            }
        }
        if (data != null) {
            if (contentRestored) data.content = state.originalContent;
            if (focusRestored) data.isFocus = state.originalFocus;
        }
        if (contentRestored && iconRestored && focusRestored) {
            synchronized (originalBeanStates) {
                if (originalBeanStates.get(bean) == state) originalBeanStates.remove(bean);
            }
            convertedBeans.remove(bean);
            FocusHookDiagnostics.log(stage + " restored original focus content and icon");
        }
    }

    private static boolean hasField(Object target, String fieldName) {
        if (target == null) return false;
        try {
            return FocusReflection.findFieldIfExists(target.getClass(), fieldName) != null;
        } catch (Throwable throwable) {
            error("probe field " + fieldName, throwable);
            return false;
        }
    }

    private static boolean setObjectField(Object target, String fieldName, Object value,
                                          String stage) {
        try {
            FocusReflection.setObjectField(target, fieldName, value);
            return true;
        } catch (Throwable throwable) {
            error(stage, throwable);
            return false;
        }
    }

    FocusData inspectBean(Object bean) {
        if (bean == null) return null;
        try {
            Object expanded = fieldOrNull(bean, "sbn");
            FocusData data = readExpanded.apply(expanded);
            if (data == null) data = new FocusData();
            synchronized (originalBeanStates) {
                OriginalBeanState saved = originalBeanStates.get(bean);
                if (saved == null && expanded != null) {
                    WeakReference<Object> reference = promptCopyWriters.get(bean);
                    Object writer = reference == null ? null : reference.get();
                    if (writer != null && fieldOrNull(writer, "sbn") == expanded) saved = originalBeanStates.get(writer);
                }
                // 模块写过的 Focus 标记不能在迟到回调或下一次绘制中反过来阻止自身转换。
                if (saved != null && !saved.nativeIconOnly && saved.expanded == expanded) {
                    data.isOriginalFocus = saved.originalFocus || data.hasExplicitFocusData;
                }
            }
            data.key = stringValue(fieldOrNull(bean, "notifKey"));
            if (TextUtils.isEmpty(data.packageName)) data.packageName = FocusData.packageFromKey(data.key);
            // FocusedNotifBean 可以持有包装对象。只认活动 Entry 对应的原通知引用，避免同 key 更新串代。
            if (data.notification != null && !TextUtils.isEmpty(data.key)) {
                Object live = FocusReflection.notificationEntrySbn(entryIndex.find(data.key));
                if (live instanceof StatusBarNotification && live != data.sbn) {
                    StatusBarNotification current = (StatusBarNotification) live;
                    if (data.key.equals(current.getKey()) && current.getPackageName().equals(data.packageName)
                            && current.getNotification() == data.notification) data.sbn = current;
                }
            }
            data.content = stringValue(fieldOrNull(bean, "content"));
            data.contentRv = FocusData.asRemoteViews(fieldOrNull(bean, "contentRemoteViews"));
            data.contentNightRv = FocusData.asRemoteViews(fieldOrNull(bean, "contentNightRemoteViews"));
            return data;
        } catch (Throwable t) {
            error("inspectBean", t);
            return null;
        }
    }

    void clearPreMark(Object expanded, boolean restoreOriginal) {
        if (expanded == null) return;
        Boolean original = preMarkedOriginalFocus.remove(expanded);
        preMarkedIslands.remove(expanded);
        if (restoreOriginal && original != null) {
            try {
                FocusReflection.setBooleanField(expanded, "mIsFocusNotification", original);
            } catch (Throwable t) {
                error("restorePreMarkedFocus", t);
            }
        }
    }

    private static final class OriginalBeanState {
        final Object expanded;
        final boolean originalFocus;
        String originalContent;
        String lastConvertedContent;
        Object originalIcon;
        Object originalIconDark;
        Object originalDrawable;
        Object originalDrawableDark;
        Object lastConvertedIcon;
        Object lastConvertedIconDark;
        Object lastConvertedDrawable;
        Object lastConvertedDrawableDark;
        boolean patchedIcon;
        boolean patchedIconDark;
        boolean patchedDrawable;
        boolean patchedDrawableDark;
        boolean nativeIconOnly;

        OriginalBeanState(Object expanded, boolean originalFocus, String originalContent,
                          Object originalIcon, Object originalIconDark,
                          Object originalDrawable, Object originalDrawableDark) {
            this.expanded = expanded;
            this.originalFocus = originalFocus;
            this.originalContent = originalContent;
            this.originalIcon = originalIcon;
            this.originalIconDark = originalIconDark;
            this.originalDrawable = originalDrawable;
            this.originalDrawableDark = originalDrawableDark;
        }
    }
}
