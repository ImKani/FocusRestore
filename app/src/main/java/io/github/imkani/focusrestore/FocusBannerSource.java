/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.content.Context;
import android.service.notification.StatusBarNotification;
import android.view.View;

/**
 * Content source for the independent focus banner.
 *
 * <p>Two implementations exist, because the ROM renders focus notifications by two unrelated paths:
 *
 * <ul>
 *   <li>{@code NativeFocusTemplateRenderer.Render} mirrors {@code
 *       TemplateFactoryV3.createStandardTemplateView} for notifications that carry {@code
 *       miui.focus.param} (the ROM's {@code focusType=PARAMS}).</li>
 *   <li>{@link RemoteViewsFocusBannerSource} inflates the notification's own {@code miui.focus.rv}
 *       for notifications the ROM renders through {@code
 *       FocusNotifPreHandler.buildNoParamsFocusNotification} ({@code focusType=CUSTOM}), which never
 *       produces a standard template.</li>
 * </ul>
 *
 * <p>The host only depends on this interface, so the banner lifecycle (display, keyguard, rotation,
 * touch-outside, timeouts) stays in one place.
 */
interface FocusBannerSource {
    /** The independent, unattached root view this source owns. */
    View view();

    /** 在完成布局和材质准备后按实际可见背景取色，透明值交由宿主回退。 */
    default int backdropColor() { return BannerBackdrop.read(view()); }

    /** 可应用材质的模块自建外壳；封面背景等来源默认不参与。 */
    default View materialTarget() { return null; }

    /** 缺少真实行状态或透明/自定义/公开内容时保留旧配方；媒体默认排除。 */
    default boolean hunMaterialEligible() { return false; }

    /** 原生模板创建时的文字主题是否仍适用于当前材质。 */
    default boolean isAppearanceCurrent(boolean materialFailed) { return true; }

    /** Context the root view was built with; used for validation only. */
    Context context();

    /** Preferred banner width in px; the host clamps it to the safe display area. */
    int widthPx();

    /** Minimum height in px; zero means the content decides. */
    int minHeightPx();

    /** Diagnostic label describing where this content came from. */
    String source();

    /** Diagnostic summary of the current layout state. */
    String layoutSummary();

    /**
     * Called once the root view is attached to the banner window. The native template uses this to
     * bind its timer session; a source without one simply does nothing.
     */
    void onAttached();

    /** Whether this source still describes the given notification and has not been closed. */
    boolean isCurrent(StatusBarNotification actual);

    /** Releases everything this source owns. Must be safe to call more than once. */
    void close();
}
