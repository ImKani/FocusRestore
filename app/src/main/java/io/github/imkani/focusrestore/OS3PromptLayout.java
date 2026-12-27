/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

import static io.github.imkani.focusrestore.FocusHookDiagnostics.error;
import static io.github.imkani.focusrestore.FocusReflection.fieldOrNull;

/** 记录 OS3 文字、父容器和触控宽度的原值，按当前配置恢复或限制。 */
final class OS3PromptLayout {
    private final HookSettingsCoordinator settingsCoordinator;

    OS3PromptLayout(HookSettingsCoordinator settingsCoordinator) {
        this.settingsCoordinator = settingsCoordinator;
    }

    private final Map<TextView, OriginalWidthState> originalTextWidths =
            Collections.synchronizedMap(new WeakHashMap<>());

    private final Map<View, ParentWidthState> originalParentWidths =
            Collections.synchronizedMap(new WeakHashMap<>());

    // Restored 0.7 behavior: constrain the text and its content slot, not the outer prompt.
    void applyTextWidth(Object promptView) {
        if (promptView instanceof View) applyFocusTouchWidth((View) promptView);
        try {
            Object value = FocusReflection.getObjectField(promptView, "mContentText");
            if (!(value instanceof TextView)) return;
            TextView textView = (TextView) value;
            ViewGroup.LayoutParams params = textView.getLayoutParams();
            if (!settingsCoordinator.current().limitWidth) {
                OriginalWidthState original;
                synchronized (originalTextWidths) {
                    original = originalTextWidths.remove(textView);
                }
                if (original == null) return;
                boolean changed = textView.getMaxWidth() != original.maxWidth;
                if (changed) textView.setMaxWidth(original.maxWidth);
                if (params != null && original.hasLayoutParams
                        && params.width != original.layoutWidth) {
                    params.width = original.layoutWidth;
                    textView.setLayoutParams(params);
                    changed = true;
                }
                if (changed) textView.requestLayout();
                FocusHookDiagnostics.log("restored system focus text width maxWidth=" + original.maxWidth
                        + " layoutWidth=" + (original.hasLayoutParams
                        ? original.layoutWidth : "unavailable"));
                return;
            }
            float density = textView.getResources().getDisplayMetrics().density;
            int configuredWidthDp = focusWidthDp(textView.getResources().getConfiguration());
            int widthPx = Math.max(1, Math.round(configuredWidthDp * density));
            synchronized (originalTextWidths) {
                OriginalWidthState original = originalTextWidths.get(textView);
                if (original == null) {
                    original = new OriginalWidthState(textView.getMaxWidth(),
                            params == null ? 0 : params.width, params != null, widthPx);
                    originalTextWidths.put(textView, original);
                } else {
                    if (textView.getMaxWidth() != original.lastAppliedWidth) {
                        original.maxWidth = textView.getMaxWidth();
                    }
                    if (params != null && params.width != original.lastAppliedWidth) {
                        original.layoutWidth = params.width;
                        original.hasLayoutParams = true;
                    }
                    original.lastAppliedWidth = widthPx;
                }
            }
            boolean changed = textView.getMaxWidth() != widthPx;
            if (changed) textView.setMaxWidth(widthPx);
            if (params != null && params.width != widthPx) {
                params.width = widthPx;
                textView.setLayoutParams(params);
                changed = true;
            }
            if (changed) textView.requestLayout();
            FocusHookDiagnostics.log("applied 0.7 manual focus text width=" + configuredWidthDp + "dp px=" + widthPx);
        } catch (Throwable t) {
            error("applyTextWidth", t);
        }
    }

    int focusTouchWidthPx(View view) {
        boolean landscape = view.getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        int dp = FocusTouchWidth.dp(settingsCoordinator.current().customTouchWidth, landscape,
                settingsCoordinator.current().touchWidthDp, settingsCoordinator.current().touchWidthLandscapeDp);
        return Math.round(dp * view.getResources().getDisplayMetrics().density);
    }

    private static final class OriginalFocusTouchWidth {
        final int minimumWidth;
        final boolean clickable;
        boolean clickInstalled;

        OriginalFocusTouchWidth(View content) {
            minimumWidth = content.getMinimumWidth();
            clickable = content.isClickable();
        }
    }

    private void applyFocusTouchWidth(View prompt) {
        try {
            Object contentValue = fieldOrNull(prompt, "mContent");
            if (!(contentValue instanceof View)) return;
            View content = (View) contentValue;
            String stateKey = "focusRestoreOriginalTouchWidth";
            Object saved = FocusReflection.getAdditionalInstanceField(content, stateKey);
            OriginalFocusTouchWidth original = saved instanceof OriginalFocusTouchWidth
                    ? (OriginalFocusTouchWidth) saved : null;
            if (!settingsCoordinator.current().customTouchWidth) {
                // 默认模式不接管容器；关闭已开启功能时撤销模块的最小宽度和空白点击。
                if (original != null) {
                    content.setMinimumWidth(original.minimumWidth);
                    if (original.clickInstalled) {
                        content.setOnClickListener(null);
                        content.setClickable(original.clickable);
                    }
                    FocusReflection.removeAdditionalInstanceField(content, stateKey);
                }
                return;
            }
            if (original == null) {
                original = new OriginalFocusTouchWidth(content);
                FocusReflection.setAdditionalInstanceField(content, stateKey, original);
            }
            View icon = fieldOrNull(prompt, "mIcon") instanceof View ? (View) fieldOrNull(prompt, "mIcon") : null;
            int decoration = prompt.getPaddingLeft() + prompt.getPaddingRight();
            if (icon != null && icon.getVisibility() != View.GONE) {
                decoration += Math.max(icon.getMeasuredWidth(), icon.getMinimumWidth());
                if (icon.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) icon.getLayoutParams();
                    decoration += margins.leftMargin + margins.rightMargin;
                }
            }
            if (content.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) content.getLayoutParams();
                // 起止值在RTL和尚未完成新一轮layout时也反映刚应用的图文间距。
                decoration += margins.getMarginStart() + margins.getMarginEnd();
            }
            int width = Math.max(original.minimumWidth, focusTouchWidthPx(prompt) - decoration);
            if (content.getMinimumWidth() != width) content.setMinimumWidth(width);
            // OS3 的点击监听原本只在文字/RemoteViews 层，扩容后空白由内容容器走同一入口。
            // 小米 SystemUI 16.03.251211.r：FocusedNotifPromptView.updateContentViewClickable /
            // onFocusNotifPromptClicked；用户只读 APK MCP，私有许可未确认。
            if (fieldOrNull(prompt, "mData") != null
                    && (!content.hasOnClickListeners() || original.clickInstalled)) {
                content.setOnClickListener(clicked -> {
                    if (!prompt.isShown() || fieldOrNull(prompt, "mData") == null) return;
                    try { FocusReflection.callMethod(prompt, "onFocusNotifPromptClicked"); }
                    catch (Throwable failure) { error("OS3 expanded focus click", failure); }
                });
                original.clickInstalled = true;
            } else if (fieldOrNull(prompt, "mData") == null && original.clickInstalled) {
                content.setOnClickListener(null);
                content.setClickable(false);
            }
        } catch (Throwable failure) { error("OS3 apply focus touch width", failure); }
    }

    private int focusWidthDp(android.content.res.Configuration configuration) {
        boolean landscape = configuration != null
                && configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        int value = landscape ? settingsCoordinator.current().widthLandscapeDp : settingsCoordinator.current().widthDp;
        FocusHookDiagnostics.log("focus width select orientation=" + (landscape ? "landscape" : "portrait")
                + " widthDp=" + value + " portraitDp=" + settingsCoordinator.current().widthDp
                + " landscapeDp=" + settingsCoordinator.current().widthLandscapeDp);
        return value;
    }

    void hookFocusedParentParams(ClassLoader classLoader, HookInstaller hookInstaller) {
        try {
            Class<?> fragment = FocusReflection.findClass(
                    "com.android.systemui.statusbar.phone.MiuiCollapsedStatusBarFragment",
                    classLoader);
            hookInstaller.exact(fragment, "updateFocusedParentParams", int.class,
                    new FocusHookCallback() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            applyParentWidth(param.thisObject);
                        }
                    });
            FocusHookDiagnostics.log("hooked updateFocusedParentParams for 0.4 width behavior");
        } catch (Throwable t) {
            error("hookFocusedParentParams", t);
        }
    }

    private void applyParentWidth(Object fragment) {
        try {
            settingsCoordinator.reloadSettings(false);
            Object value = FocusReflection.getObjectField(fragment, "mFocusedNotifParent");
            if (!(value instanceof View)) return;
            View parent = (View) value;
            ViewGroup.LayoutParams params = parent.getLayoutParams();
            if (params == null) return;
            if (settingsCoordinator.current().limitWidth) {
                int configuredWidthDp = focusWidthDp(parent.getResources().getConfiguration());
                int widthPx = Math.round(configuredWidthDp
                        * parent.getResources().getDisplayMetrics().density);
                synchronized (originalParentWidths) {
                    ParentWidthState original = originalParentWidths.get(parent);
                    if (original == null) {
                        originalParentWidths.put(parent,
                                new ParentWidthState(params.width, widthPx));
                    } else {
                        if (params.width != original.lastAppliedWidth) {
                            original.originalWidth = params.width;
                        }
                        original.lastAppliedWidth = widthPx;
                    }
                }
                if (params.width != widthPx) {
                    params.width = widthPx;
                    parent.setLayoutParams(params);
                    FocusHookDiagnostics.log("applied 0.4 manual focus parent width=" + configuredWidthDp
                            + "dp px=" + widthPx);
                }
            } else {
                ParentWidthState original;
                synchronized (originalParentWidths) {
                    original = originalParentWidths.remove(parent);
                }
                if (original != null && params.width != original.originalWidth) {
                    params.width = original.originalWidth;
                    parent.setLayoutParams(params);
                    FocusHookDiagnostics.log("restored system focus parent width=" + original.originalWidth);
                }
            }
        } catch (Throwable t) {
            error("applyParentWidth", t);
        }
    }

    private static final class OriginalWidthState {
        int maxWidth;
        int layoutWidth;
        boolean hasLayoutParams;
        int lastAppliedWidth;

        OriginalWidthState(int maxWidth, int layoutWidth, boolean hasLayoutParams,
                           int lastAppliedWidth) {
            this.maxWidth = maxWidth;
            this.layoutWidth = layoutWidth;
            this.hasLayoutParams = hasLayoutParams;
            this.lastAppliedWidth = lastAppliedWidth;
        }
    }

    private static final class ParentWidthState {
        int originalWidth;
        int lastAppliedWidth;

        ParentWidthState(int originalWidth, int lastAppliedWidth) {
            this.originalWidth = originalWidth;
            this.lastAppliedWidth = lastAppliedWidth;
        }
    }
}
