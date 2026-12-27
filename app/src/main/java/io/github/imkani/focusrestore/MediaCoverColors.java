/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

/** 封面可能在不同按钮下同时出现纯黑和纯白。按系统日夜给遮罩和前景配对，避免逐帧取样。 */
final class MediaCoverColors {
    private static final MediaCoverColors LIGHT = new MediaCoverColors(0xACFFFFFF, 0xFF000000);
    private static final MediaCoverColors DARK = new MediaCoverColors(0xAD000000, 0xFFFFFFFF);

    final int scrim;
    final int primary;
    final int secondary;
    final int track;

    private MediaCoverColors(int scrim, int primary) {
        this.scrim = scrim;
        this.primary = primary;
        secondary = (primary & 0x00FFFFFF) | 0xD9000000;
        track = (primary & 0x00FFFFFF) | 0x55000000;
    }

    static MediaCoverColors forBackdrop(boolean hasBackdrop, boolean night) {
        return hasBackdrop ? (night ? DARK : LIGHT) : null;
    }
}
