/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Animatable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableContainer;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.Icon;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.TransitionDrawable;

/** 等比绘制图标，岛图标保留安全边距；单色岛图随前景着色，多色岛图保留原色。 */
final class FocusIconStyler {
    private static boolean sizeFallbackLogged;
    static final class Result {
        final Icon icon;
        final Drawable drawable;
        final boolean tintApplied;

        Result(Icon icon, Drawable drawable, boolean tintApplied) {
            this.icon = icon;
            this.drawable = drawable;
            this.tintApplied = tintApplied;
        }
    }

    private FocusIconStyler() { }

    static int statusBarSizePx(Context context, int customSizeDp) {
        if (customSizeDp == 0) return statusBarSizePx(context);
        int sizeDp = Math.max(1, Math.min(32, customSizeDp));
        return Math.max(1, Math.min(256,
                Math.round(sizeDp * context.getResources().getDisplayMetrics().density)));
    }

    static int statusBarSizePx(Context context) {
        Resources resources = context.getResources();
        int fallback = Math.max(1, Math.min(128,
                Math.round(16f * resources.getDisplayMetrics().density)));
        // 来源：作者授权的小米 SystemUI OS3 16.03.251211.r/code202501210 与
        // OS4 17.03.260226.r/code202602260，MT APK MCP。两者 focused_notif_icon_size
        // 均为16dp；OS3 status_bar.xml 的 centerInside 不会放大13dp图片。
        // 独立按当前ROM资源绘制，缺资源按已核实16dp降级；私有许可未确认，未复制实现。
        try {
            int id = resources.getIdentifier("focused_notif_icon_size", "dimen", "com.android.systemui");
            if (id != 0) {
                int size = resources.getDimensionPixelSize(id);
                if (size > 0) return Math.min(128, size);
            }
            logSizeFallback(fallback, null);
        } catch (RuntimeException failure) {
            logSizeFallback(fallback, failure);
        }
        return fallback;
    }

    private static synchronized void logSizeFallback(int fallback, RuntimeException failure) {
        if (sizeFallbackLogged) return;
        sizeFallbackLogged = true;
        android.util.Log.w(FocusHookDiagnostics.TAG,
                "Focus icon size resource unavailable; fallbackPx=" + fallback, failure);
    }

    static Result load(Context context, Icon source, boolean islandIcon,
                       boolean tint, int tintColor, int sizeDp) {
        if (context == null) return null;
        return loadAtSize(context, source, islandIcon, tint, tintColor,
                Math.round(sizeDp * context.getResources().getDisplayMetrics().density));
    }

    static final class SmallIconSample {
        final Bitmap bitmap;
        final String sourceDiagnostic;
        final boolean squareSource;
        final boolean adaptive;

        SmallIconSample(Bitmap bitmap, String sourceDiagnostic, boolean squareSource, boolean adaptive) {
            this.bitmap = bitmap;
            this.sourceDiagnostic = sourceDiagnostic;
            this.squareSource = squareSource;
            this.adaptive = adaptive;
        }

        FocusIconPixels.SmallIconAnalysis analyze() {
            int width = bitmap.getWidth();
            int height = bitmap.getHeight();
            return FocusIconPixels.analyzeSmallIcon(readPixels(), width, height);
        }

        int[] readPixels() {
            int width = bitmap.getWidth();
            int height = bitmap.getHeight();
            int[] pixels = new int[width * height];
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
            return pixels;
        }
    }

    static SmallIconSample renderSmallIcon(Context context, Icon source, int renderSize) {
        Drawable drawable = source.loadDrawable(context);
        if (drawable == null) return new SmallIconSample(null, "sampleStatus=drawable-unavailable", false, false);
        String drawableType = "drawable=" + drawable.getClass().getSimpleName();
        if (!hasStableSmallIconFrame(drawable, 0)) {
            return new SmallIconSample(null, drawableType + " sampleStatus=unstable-drawable", false, false);
        }
        int width = drawable.getIntrinsicWidth();
        int height = drawable.getIntrinsicHeight();
        if (drawable instanceof BitmapDrawable) {
            Bitmap original = ((BitmapDrawable) drawable).getBitmap();
            if (original == null || original.isRecycled()) {
                return new SmallIconSample(null, drawableType + " sampleStatus=bitmap-unavailable", false, false);
            }
            // 保留位图原始采样分辨率，避免缩小后丢掉透明边缘或细节。
            width = original.getWidth();
            height = original.getHeight();
        }
        // 大图等比采样，无固有尺寸的素材沿用实际渲染的方形边界。
        int[] size = FocusIconPixels.smallIconSampleSize(width, height, renderSize);
        Bitmap sample = Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888);
        try {
            sample.setDensity(Bitmap.DENSITY_NONE);
            drawable.setBounds(0, 0, size[0], size[1]);
            drawable.draw(new Canvas(sample));
            boolean noIntrinsicSize = width <= 0 || height <= 0;
            String sampleMode = noIntrinsicSize ? "render-bounds"
                    : width == size[0] && height == size[1] ? "intrinsic" : "scaled";
            return new SmallIconSample(sample, drawableType + " sourceSize=" + width + "x" + height
                    + " sampleMode=" + sampleMode, noIntrinsicSize || width == height,
                    drawable instanceof AdaptiveIconDrawable);
        } catch (RuntimeException failure) {
            sample.recycle();
            throw failure;
        }
    }

    private static boolean hasStableSmallIconFrame(Drawable drawable, int depth) {
        if (drawable == null || depth >= 12 || drawable instanceof Animatable
                || drawable instanceof RippleDrawable || drawable instanceof TransitionDrawable) return false;
        if (drawable instanceof AdaptiveIconDrawable) {
            AdaptiveIconDrawable adaptive = (AdaptiveIconDrawable) drawable;
            return hasStableSmallIconFrame(adaptive.getBackground(), depth + 1)
                    && hasStableSmallIconFrame(adaptive.getForeground(), depth + 1);
        }
        // 包裹层本身可能是静态的，仍需检查它实际绘制的子图层。
        if (drawable instanceof LayerDrawable) {
            LayerDrawable layers = (LayerDrawable) drawable;
            for (int index = 0; index < layers.getNumberOfLayers(); index++) {
                if (!hasStableSmallIconFrame(layers.getDrawable(index), depth + 1)) return false;
            }
        }
        if (drawable instanceof DrawableWrapper) {
            return hasStableSmallIconFrame(((DrawableWrapper) drawable).getDrawable(), depth + 1);
        }
        if (drawable instanceof DrawableContainer) {
            return hasStableSmallIconFrame(drawable.getCurrent(), depth + 1);
        }
        return true;
    }

    static Result loadAtSize(Context context, Icon source, boolean islandIcon,
                             boolean tint, int tintColor, int sizePx) {
        return loadAtSize(context, source, islandIcon, tint, tintColor, sizePx,
                FocusRestoreSettings.DEFAULT_ICON_DOMINANT_COLOR_PERCENT);
    }

    static Result loadAtSize(Context context, Icon source, boolean islandIcon,
                             boolean tint, int tintColor, int sizePx, int dominantColorPercent) {
        if (context == null || source == null) return null;
        Drawable drawable = source.loadDrawable(context);
        if (drawable == null) return null;
        float density = context.getResources().getDisplayMetrics().density;
        int size = Math.max(1, Math.min(256, sizePx));
        // 不再扩张黑色描边：它会填掉透明孔洞，浅色背景下与黑色主体合成一团。
        // 岛图标留 1dp 透明安全边距，并按原比例居中，避免外缘贴边及非方形图失真。
        int padding = islandIcon ? Math.min((size - 1) / 2,
                Math.max(1, Math.round(density))) : 0;
        int[] bounds = FocusIconPixels.bounds(size, padding,
                drawable.getIntrinsicWidth(), drawable.getIntrinsicHeight());
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        // 位图像素已经按目标 Context 换算，避免进程默认密度再次改变 Drawable 的固有尺寸。
        bitmap.setDensity(context.getResources().getDisplayMetrics().densityDpi);
        Canvas canvas = new Canvas(bitmap);
        drawable.setBounds(bounds[0], bounds[1], bounds[2], bounds[3]);
        drawable.draw(canvas);
        boolean tintApplied = false;
        if (tint) {
            int[] pixels = new int[size * size];
            bitmap.getPixels(pixels, 0, size, 0, 0, size, size);
            FocusIconPixels.Analysis analysis = islandIcon
                    ? FocusIconPixels.analyze(pixels, size, bounds, dominantColorPercent) : null;
            tintApplied = FocusIconPixels.tint(pixels, tintColor, analysis);
            if (BuildConfig.DEBUG && analysis != null) {
                android.util.Log.i(FocusHookDiagnostics.TAG, "DIAG island-icon-pixels sizePx=" + size
                        + " " + analysis.diagnostic() + " dominantThreshold=" + dominantColorPercent
                        + " tintRequested=true tintApplied=" + tintApplied);
            }
            if (tintApplied) bitmap.setPixels(pixels, 0, size, 0, 0, size, size);
        }
        return new Result(Icon.createWithBitmap(bitmap),
                new BitmapDrawable(context.getResources(), bitmap), tintApplied);
    }
}
