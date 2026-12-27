/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import android.graphics.Bitmap;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import java.util.function.IntBinaryOperator;

/** 只在动效起点读取独立模板已有的背景。0 表示没有可靠颜色。 */
final class BannerBackdrop {
    private static final int GRID = 5;
    private int remaining = 12;
    private boolean sampled;

    static int read(View root) {
        return new BannerBackdrop().layers(root, 0);
    }

    static int media(ImageView backdrop, int scrim) {
        // 使用正在显示的 CENTER_CROP 封面与原遮罩。背景经过模糊，按可见区域均色估计。
        int art = new BannerBackdrop().image(backdrop, true);
        return (art >>> 24) == 0 ? 0 : over(scrim, art);
    }

    private int layers(View view, int depth) {
        int color = 0;
        if (view instanceof ImageView) {
            color = image((ImageView) view, false);
        } else if (view instanceof ViewGroup && depth < 4) {
            ViewGroup group = (ViewGroup) view;
            // 从上往下只看铺满卡片的层，避免外壳底图占用上层特殊背景的采样机会。
            for (int i = group.getChildCount() - 1; i >= 0 && remaining > 0; i--) {
                remaining--;
                View child = group.getChildAt(i);
                if (child.getVisibility() != View.VISIBLE || child.getAlpha() <= 0f
                        || !covers(view.getWidth(), child.getLeft(), child.getRight())
                        || !covers(view.getHeight(), child.getTop(), child.getBottom())) continue;
                color = over(color, scaleAlpha(layers(child, depth + 1), child.getAlpha()));
                if ((color >>> 24) == 255) return color;
            }
        }
        return (color >>> 24) == 255 ? color : over(color, drawable(view, view.getBackground(), false, false));
    }

    static boolean covers(int size, int start, int end) {
        return size > 0 && start <= size / 20 && end >= size - size / 20;
    }

    private int image(ImageView view, boolean blurred) {
        if (view.getColorFilter() != null || view.getImageTintList() != null) return 0;
        Drawable image = view.getDrawable();
        if (image == null) return 0;
        boolean crop = view.getScaleType() == ImageView.ScaleType.CENTER_CROP;
        // 有些 ImageView 占满整行却只居中画一个图标。无法确认铺满时保留容器色。
        if (!crop && view.getScaleType() != ImageView.ScaleType.FIT_XY) {
            RectF area = new RectF(image.getBounds());
            view.getImageMatrix().mapRect(area);
            area.offset(view.getPaddingLeft(), view.getPaddingTop());
            if (!covers(view.getWidth(), Math.round(area.left), Math.round(area.right))
                    || !covers(view.getHeight(), Math.round(area.top), Math.round(area.bottom))) return 0;
        }
        return drawable(view, image, crop, blurred);
    }

    private int drawable(View view, Drawable background, boolean crop, boolean blurred) {
        Drawable current = background == null ? null : background.getCurrent();
        if (current == null || current.getAlpha() == 0 || current.getColorFilter() != null) return 0;
        if (current instanceof BitmapDrawable) {
            if (sampled) return 0;
            Bitmap bitmap = ((BitmapDrawable) current).getBitmap();
            // 硬件图不允许 CPU 读取，不能为动画在主线程复制或回读整张图。
            if (bitmap == null || bitmap.isRecycled() || bitmap.getConfig() == Bitmap.Config.HARDWARE
                    || bitmap.getConfig() == Bitmap.Config.ALPHA_8) return 0;
            sampled = true;
            int color = sample(bitmap.getWidth(), bitmap.getHeight(), crop ? view.getWidth() : 0,
                    crop ? view.getHeight() : 0, blurred, bitmap::getPixel);
            return scaleAlpha(color, current.getAlpha() / 255f);
        }
        if (current instanceof GradientDrawable) {
            int[] stops = ((GradientDrawable) current).getColors();
            int color = stops != null && stops.length > 0 ? average(stops, -1)
                    : NativeFocusAppearance.fillColor(view, current);
            return scaleAlpha(color, current.getAlpha() / 255f);
        }
        return NativeFocusAppearance.fillColor(view, current);
    }

    static int sample(int width, int height, int frameWidth, int frameHeight,
                      boolean blurred, IntBinaryOperator pixel) {
        if (width <= 0 || height <= 0) return 0;
        int spanX = width;
        int spanY = height;
        if (frameWidth > 0 && frameHeight > 0) {
            float scale = Math.max((float) frameWidth / width, (float) frameHeight / height);
            spanX = Math.max(1, Math.min(width, Math.round(frameWidth / scale)));
            spanY = Math.max(1, Math.min(height, Math.round(frameHeight / scale)));
        }
        int[] samples = new int[GRID * GRID];
        int[] weights = blurred ? null : new int[64];
        int total = 0;
        int dominant = 0;
        for (int y = 0; y < GRID; y++) {
            int sy = (height - spanY) / 2 + (2 * y + 1) * spanY / (2 * GRID);
            for (int x = 0; x < GRID; x++) {
                int sx = (width - spanX) / 2 + (2 * x + 1) * spanX / (2 * GRID);
                int color = pixel.applyAsInt(sx, sy);
                samples[y * GRID + x] = color;
                int alpha = color >>> 24;
                total += alpha;
                if (weights != null) {
                    int bin = bucket(color);
                    weights[bin] += alpha;
                    if (weights[bin] > weights[dominant]) dominant = bin;
                }
            }
        }
        // 少量不透明像素无法代表整张图。非模糊图优先取占过半权重的色组，混色图按透明度加权。
        if (total < samples.length * 32) return 0;
        int bin = weights != null && weights[dominant] * 2 > total ? dominant : -1;
        return average(samples, bin);
    }

    private static int bucket(int color) {
        return ((color >>> 18) & 48) | ((color >>> 12) & 12) | ((color >>> 6) & 3);
    }

    private static int average(int[] colors, int bin) {
        int total = 0, weight = 0, r = 0, g = 0, b = 0;
        for (int color : colors) {
            int alpha = color >>> 24;
            total += alpha;
            if (bin >= 0 && bucket(color) != bin) continue;
            weight += alpha;
            r += alpha * ((color >>> 16) & 255);
            g += alpha * ((color >>> 8) & 255);
            b += alpha * (color & 255);
        }
        if (weight == 0) return 0;
        return (total / colors.length << 24) | (r / weight << 16) | (g / weight << 8) | b / weight;
    }

    private static int scaleAlpha(int color, float scale) {
        return (Math.round((color >>> 24) * scale) << 24) | (color & 0xffffff);
    }

    static int over(int foreground, int background) {
        int alpha = foreground >>> 24;
        if (alpha == 0) return background;
        if (alpha == 255 || (background >>> 24) == 0) return foreground;
        int front = alpha * 255;
        int back = (background >>> 24) * (255 - alpha);
        int sum = front + back;
        int result = ((sum + 127) / 255) << 24;
        for (int shift = 0; shift <= 16; shift += 8) {
            int channel = ((foreground >>> shift) & 255) * front + ((background >>> shift) & 255) * back;
            result |= ((channel + sum / 2) / sum) << shift;
        }
        return result;
    }
}
