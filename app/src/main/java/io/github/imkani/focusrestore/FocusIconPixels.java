/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

/** 与 Android 无关的图标像素与等比尺寸规则。 */
final class FocusIconPixels {
    static final int MAX_SMALL_ICON_SAMPLE_SIZE = 256;

    enum SmallIconDecision {
        KEEP(false, false),
        KEEP_ORIGINAL_COLOR(true, false),
        DEFER_COLOR(true, true),
        DEFER_WHITE_BLOCK(false, true);

        final boolean preserveColor;
        final boolean deferred;

        SmallIconDecision(boolean preserveColor, boolean deferred) {
            this.preserveColor = preserveColor;
            this.deferred = deferred;
        }
    }

    static SmallIconDecision smallIconDecision(int[] pixels, int size, SmallIconAnalysis shape,
                                               boolean adaptive, boolean tint, boolean skipWhiteBlock,
                                               boolean skipColor) {
        return smallIconDecision(pixels, size, shape, adaptive, tint, skipWhiteBlock, skipColor,
                FocusRestoreSettings.DEFAULT_ADAPTIVE_SMALL_ICON_COVERAGE,
                FocusRestoreSettings.DEFAULT_ADAPTIVE_SMALL_ICON_RADIUS);
    }

    static SmallIconDecision smallIconDecision(int[] pixels, int size, SmallIconAnalysis shape,
                                               boolean adaptive, boolean tint, boolean skipWhiteBlock,
                                               boolean skipColor, int adaptiveCoverage, int adaptiveRadius) {
        return smallIconDecision(pixels, size, shape, adaptive, tint, skipWhiteBlock, skipColor,
                adaptiveCoverage, adaptiveRadius, FocusRestoreSettings.DEFAULT_ICON_DOMINANT_COLOR_PERCENT);
    }

    static SmallIconDecision smallIconDecision(int[] pixels, int size, SmallIconAnalysis shape,
                                               boolean adaptive, boolean tint, boolean skipWhiteBlock,
                                               boolean skipColor, int adaptiveCoverage, int adaptiveRadius,
                                               int dominantColorPercent) {
        boolean solidWhenTinted = shape.isSolidBlockAfterTint(adaptive, adaptiveCoverage, adaptiveRadius);
        // 彩色细节可由半透明像素绘制。按可见轮廓检查大色块，白块仍使用完全不透明的判定。
        if ((tint || skipColor) && (solidWhenTinted || shape.isFilledColorArtwork(adaptive))
                && shape.chromatic * 10L >= shape.opaque
                && !analyze(pixels, size, new int[]{0, 0, size, size}, dominantColorPercent).monochrome) {
            return skipColor ? SmallIconDecision.DEFER_COLOR : SmallIconDecision.KEEP_ORIGINAL_COLOR;
        }
        if (skipWhiteBlock && (tint ? solidWhenTinted : shape.isPureWhiteSquare())) {
            return SmallIconDecision.DEFER_WHITE_BLOCK;
        }
        return SmallIconDecision.KEEP;
    }

    static int[] smallIconSampleSize(int width, int height, int renderSize) {
        if (width <= 0 || height <= 0) {
            int size = Math.max(1, Math.min(MAX_SMALL_ICON_SAMPLE_SIZE, renderSize));
            return new int[]{size, size};
        }
        if (Math.max(width, height) <= MAX_SMALL_ICON_SAMPLE_SIZE) return new int[]{width, height};
        int[] fitted = bounds(MAX_SMALL_ICON_SAMPLE_SIZE, 0, width, height);
        return new int[]{fitted[2] - fitted[0], fitted[3] - fitted[1]};
    }

    static SmallIconAnalysis analyzeSmallIcon(int[] pixels, int width, int height) {
        int opaque = 0;
        int visible = 0;
        int white = 0;
        int chromatic = 0;
        int nonOpaqueInsideCircle = 0;
        int transparentInsideCircle = 0;
        long nearestNonOpaqueDistanceSquared = Long.MAX_VALUE;
        long nearestTransparentDistanceSquared = Long.MAX_VALUE;
        boolean square = width > 0 && width == height && (long) width * height == pixels.length;
        int inset = square ? width / 2 : 0;
        long diameterSquared = (long) width * width;
        for (int index = 0; index < pixels.length; index++) {
            int pixel = pixels[index];
            int alpha = pixel >>> 24;
            // 手机管家屏幕共享图标四周有淡阴影（168px 图各 6px，最大 alpha 28）。
            // 仅排除四边共有的近透明窄边，不移动中心、不裁切绘制和导出的原图。
            if (inset > 0 && alpha >= 32) {
                int x = index % width;
                int y = index / width;
                inset = Math.min(inset, Math.min(Math.min(x, width - 1 - x), Math.min(y, height - 1 - y)));
            }
            if (alpha >= 128) visible++;
            if (alpha == 255) {
                opaque++;
                int red = (pixel >>> 16) & 255;
                int green = (pixel >>> 8) & 255;
                int blue = pixel & 255;
                // 小幅色偏或纯灰阶内部细节沿用原实心块选项。
                if (Math.max(red, Math.max(green, blue)) - Math.min(red, Math.min(green, blue)) >= 24) {
                    chromatic++;
                }
            } else if (square) {
                // 以像素中心计算内接圆，保留有孔洞或透明描边的通知蒙版。
                long x = 2L * (index % width) + 1 - width;
                long y = 2L * (index / width) + 1 - width;
                long distanceSquared = x * x + y * y;
                if (distanceSquared <= diameterSquared) {
                    nonOpaqueInsideCircle++;
                    if (alpha < 128) transparentInsideCircle++;
                }
                nearestNonOpaqueDistanceSquared = Math.min(nearestNonOpaqueDistanceSquared, distanceSquared);
                if (alpha < 128) {
                    nearestTransparentDistanceSquared = Math.min(nearestTransparentDistanceSquared, distanceSquared);
                }
            }
            if (pixel == 0xffffffff) white++;
        }
        // 大面积留白可能是独立的小符号，不能将其放大为实心块。
        if (inset * 10 > width) inset = 0;
        return new SmallIconAnalysis(width, height, pixels.length, opaque, visible, white, chromatic,
                nonOpaqueInsideCircle, transparentInsideCircle, nearestNonOpaqueDistanceSquared,
                nearestTransparentDistanceSquared, inset);
    }

    static final class SmallIconAnalysis {
        final int width, height, total, opaque, visible, white, chromatic;
        final int nonOpaqueInsideCircle, transparentInsideCircle;
        final long nearestNonOpaqueDistanceSquared, nearestTransparentDistanceSquared;
        final int inset, contentArea;

        SmallIconAnalysis(int width, int height, int total, int opaque, int visible, int white,
                          int chromatic, int nonOpaqueInsideCircle, int transparentInsideCircle,
                          long nearestNonOpaqueDistanceSquared, long nearestTransparentDistanceSquared, int inset) {
            this.width = width;
            this.height = height;
            this.total = total;
            this.opaque = opaque;
            this.visible = visible;
            this.white = white;
            this.chromatic = chromatic;
            this.nonOpaqueInsideCircle = nonOpaqueInsideCircle;
            this.transparentInsideCircle = transparentInsideCircle;
            this.nearestNonOpaqueDistanceSquared = nearestNonOpaqueDistanceSquared;
            this.nearestTransparentDistanceSquared = nearestTransparentDistanceSquared;
            this.inset = inset;
            int side = width - 2 * inset;
            this.contentArea = inset == 0 ? total : side * side;
        }

        boolean isPureWhiteSquare() {
            return isSquare() && white == total;
        }

        boolean isFilledColorArtwork(boolean adaptive) {
            // 距离使用两倍坐标，内接圆半径的平方恰好等于正方形面积。自适应蒙版仍按整图计算。
            int area = adaptive ? total : contentArea;
            return isSquare() && visible * 10L >= area * 9L && nearestTransparentDistanceSquared > area;
        }

        boolean isSolidBlockAfterTint(boolean adaptive) {
            return isSolidBlockAfterTint(adaptive, FocusRestoreSettings.DEFAULT_ADAPTIVE_SMALL_ICON_COVERAGE,
                    FocusRestoreSettings.DEFAULT_ADAPTIVE_SMALL_ICON_RADIUS);
        }

        boolean isSolidBlockAfterTint(boolean adaptive, int adaptiveCoverage, int adaptiveRadius) {
            if (!isSquare()) return false;
            if (adaptive) {
                // 可调整的圆角遮罩判据仍要求中心区域完整，避免填平有透明孔洞的图标。
                return opaque * 100L >= total * (long) adaptiveCoverage
                        && (nearestNonOpaqueDistanceSquared == Long.MAX_VALUE
                        || nearestNonOpaqueDistanceSquared * 10_000L > total * (long) adaptiveRadius * adaptiveRadius);
            }
            // 实测圆角应用图标的透明度集中在四角，着色后内部颜色全部消失。
            return opaque * 10L >= contentArea * 9L && nearestNonOpaqueDistanceSquared > contentArea;
        }

        private boolean isSquare() {
            return width > 0 && width == height && (long) width * height == total;
        }

        String diagnostic() {
            return "size=" + width + "x" + height + " opaque=" + opaque + "/" + total + " white=" + white
                    + " chromatic=" + chromatic + " nonOpaqueInsideCircle=" + nonOpaqueInsideCircle
                    + " visible=" + visible + "/" + total + " transparentInsideCircle=" + transparentInsideCircle
                    + " edgeInset=" + inset;
        }
    }

    private FocusIconPixels() { }

    static int recolor(int pixel, int color) {
        // 只换 RGB，不扩张 alpha；透明孔洞和抗锯齿边缘必须保留。
        return (pixel & 0xff000000) | (color & 0x00ffffff);
    }

    /** 近似单色解析岛图统一跟随状态栏前景，多色素材保留原色和内部细节。 */
    static boolean tint(int[] pixels, int size, int[] bounds, boolean islandIcon, int color) {
        return tint(pixels, color, islandIcon ? analyze(pixels, size, bounds) : null);
    }

    static boolean tint(int[] pixels, int color, Analysis analysis) {
        if (analysis != null && !analysis.monochrome) return false;
        for (int index = 0; index < pixels.length; index++) pixels[index] = recolor(pixels[index], color);
        return true;
    }

    /** 只统计本次加载的绘制区域，不把模块安全边距或动态资源名当作素材身份。 */
    static Analysis analyze(int[] pixels, int size, int[] bounds) {
        return analyze(pixels, size, bounds, FocusRestoreSettings.DEFAULT_ICON_DOMINANT_COLOR_PERCENT);
    }

    static Analysis analyze(int[] pixels, int size, int[] bounds, int dominantColorPercent) {
        if (pixels == null || size <= 0 || (long) size * size != pixels.length
                || bounds == null || bounds.length != 4) return Analysis.empty();
        int left = Math.max(0, bounds[0]);
        int top = Math.max(0, bounds[1]);
        int right = Math.min(size, bounds[2]);
        int bottom = Math.min(size, bounds[3]);
        if (left >= right || top >= bottom) return Analysis.empty();
        int total = (right - left) * (bottom - top);
        int[] histogram = new int[4096];
        int valid = 0;
        for (int y = top; y < bottom; y++) {
            for (int x = left; x < right; x++) {
                int pixel = pixels[y * size + x];
                if ((pixel >>> 24) < 128) continue;
                int bucket = (((pixel >>> 16) & 255) >>> 4) << 8
                        | (((pixel >>> 8) & 255) >>> 4) << 4 | (pixel & 255) >>> 4;
                histogram[bucket]++;
                valid++;
            }
        }
        int best = 0, bestCount = 0;
        for (int bucket = 0; bucket < histogram.length; bucket++) {
            if (histogram[bucket] > bestCount) {
                best = bucket;
                bestCount = histogram[bucket];
            }
        }
        // >>4 对应宽度16的桶，中心为桶号*16+8；*17+8会把末桶推到255之外。
        int redCenter = ((best >>> 8) & 15) * 16 + 8;
        int greenCenter = ((best >>> 4) & 15) * 16 + 8;
        int blueCenter = (best & 15) * 16 + 8;
        int near = 0, maxDistanceSquared = 0;
        long redSum = 0, greenSum = 0, blueSum = 0;
        for (int y = top; y < bottom; y++) {
            for (int x = left; x < right; x++) {
                int pixel = pixels[y * size + x];
                if ((pixel >>> 24) < 128) continue;
                int red = (pixel >>> 16) & 255;
                int green = (pixel >>> 8) & 255;
                int blue = pixel & 255;
                int dr = red - redCenter, dg = green - greenCenter, db = blue - blueCenter;
                int distanceSquared = dr * dr + dg * dg + db * db;
                maxDistanceSquared = Math.max(maxDistanceSquared, distanceSquared);
                if (distanceSquared <= 64 * 64) {
                    redSum += red; greenSum += green; blueSum += blue;
                    near++;
                }
            }
        }
        int average = near == 0 ? 0 : (int) (redSum / near) << 16
                | (int) (greenSum / near) << 8 | (int) (blueSum / near);
        // 阈值表示判定为单色所需的最低主色近邻比例。
        boolean monochrome = valid > 0 && (long) valid * 20 >= total
                && (long) near * 100 >= (long) valid * dominantColorPercent;
        return new Analysis(total, valid, bestCount, near, average, maxDistanceSquared, monochrome);
    }

    static final class Analysis {
        final int total, valid, bestCount, near, average, maxDistanceSquared;
        final boolean monochrome;

        Analysis(int total, int valid, int bestCount, int near, int average,
                 int maxDistanceSquared, boolean monochrome) {
            this.total = total; this.valid = valid; this.bestCount = bestCount;
            this.near = near; this.average = average;
            this.maxDistanceSquared = maxDistanceSquared; this.monochrome = monochrome;
        }

        static Analysis empty() { return new Analysis(0, 0, 0, 0, 0, 0, false); }

        String diagnostic() {
            String reason = total == 0 ? "invalid-bounds" : valid == 0 ? "no-foreground"
                    : (long) valid * 20 < total ? "coverage-below-5pct"
                    : !monochrome ? "outside-dominant-cluster" : "dominant-cluster";
            return String.format(java.util.Locale.ROOT,
                    "valid=%d total=%d bestCount=%d near=%d nearRatio=%.4f avg=#%06X maxDist=%.2f coverage=%.4f monochrome=%s reason=%s",
                    valid, total, bestCount, near, valid == 0 ? 0d : (double) near / valid,
                    average, Math.sqrt(maxDistanceSquared), total == 0 ? 0d : (double) valid / total,
                    monochrome, reason);
        }
    }

    static int[] bounds(int size, int padding, int width, int height) {
        int available = Math.max(1, size - 2 * padding);
        if (width <= 0 || height <= 0) width = height = available;
        float scale = Math.min((float) available / width, (float) available / height);
        int fittedWidth = Math.max(1, Math.round(width * scale));
        int fittedHeight = Math.max(1, Math.round(height * scale));
        int left = (size - fittedWidth) / 2;
        int top = (size - fittedHeight) / 2;
        return new int[]{left, top, left + fittedWidth, top + fittedHeight};
    }
}
