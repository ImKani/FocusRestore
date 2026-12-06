/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */
package com.hyperos3.focustestnotifier;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.graphics.drawable.Icon;
import android.net.Uri;

import java.io.IOException;
import java.util.EnumMap;

final class CustomTestIcons {
    private static final int MAX_ICON_EDGE = 256;

    enum Slot {
        SMALL("通知小图标（smallIcon）"),
        TICKER("焦点专用图标"),
        ISLAND("岛图标");

        final String label;

        Slot(String label) { this.label = label; }
    }

    final Icon small;
    final Icon ticker;
    final Icon island;

    CustomTestIcons(ContentResolver resolver, EnumMap<Slot, Uri> selected) {
        small = load(resolver, selected.get(Slot.SMALL), Slot.SMALL);
        ticker = load(resolver, selected.get(Slot.TICKER), Slot.TICKER);
        island = load(resolver, selected.get(Slot.ISLAND), Slot.ISLAND);
    }

    private static Icon load(ContentResolver resolver, Uri uri, Slot slot) {
        if (uri == null) return null;
        try {
            Bitmap bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri),
                    (decoder, info, source) -> {
                        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                        int width = info.getSize().getWidth();
                        int height = info.getSize().getHeight();
                        int edge = Math.max(width, height);
                        // 保留图片透明度和比例，小图不放大。限制位图大小以适应通知 IPC。
                        if (edge > MAX_ICON_EDGE) {
                            decoder.setTargetSize(Math.max(1, (int) ((long) width * MAX_ICON_EDGE / edge)),
                                    Math.max(1, (int) ((long) height * MAX_ICON_EDGE / edge)));
                        }
                    });
            return Icon.createWithBitmap(bitmap);
        } catch (IOException | RuntimeException failure) {
            throw new IllegalArgumentException("无法读取" + slot.label + "，请重新选择图片", failure);
        }
    }
}
