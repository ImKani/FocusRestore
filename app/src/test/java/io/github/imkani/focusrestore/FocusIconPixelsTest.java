/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */

package io.github.imkani.focusrestore;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

public class FocusIconPixelsTest {
    @Test
    public void opaqueColorfulSquareOnlyQualifiesWhenTintWouldEraseItsColors() {
        int[] colorful = {0xffffffff, 0xff00aaff, 0xff663311, 0xffcc0000};
        FocusIconPixels.SmallIconAnalysis block = FocusIconPixels.analyzeSmallIcon(colorful, 2, 2);
        assertFalse(block.isPureWhiteSquare());
        assertTrue(block.isSolidBlockAfterTint(false));
        assertTrue(FocusIconPixels.tint(colorful, 2, new int[]{0, 0, 2, 2}, false, 0xffffffff));
        assertArrayEquals(new int[]{-1, -1, -1, -1}, colorful);
    }

    @Test
    public void solidWhiteStillQualifiesAndTransparencyIsPreserved() {
        assertTrue(FocusIconPixels.analyzeSmallIcon(new int[]{-1, -1, -1, -1}, 2, 2).isPureWhiteSquare());
        assertFalse(FocusIconPixels.analyzeSmallIcon(new int[]{-1, -1, 0, -1}, 2, 2).isSolidBlockAfterTint(false));
        assertFalse(FocusIconPixels.analyzeSmallIcon(new int[]{-1, -1, 0xfeffffff, -1}, 2, 2).isSolidBlockAfterTint(false));
        assertFalse(FocusIconPixels.analyzeSmallIcon(new int[]{-1, -1, 0xfffefefe, -1}, 2, 2).isPureWhiteSquare());
        assertFalse(FocusIconPixels.analyzeSmallIcon(new int[0], 0, 0).isSolidBlockAfterTint(false));
    }

    @Test
    public void largeAndUnspecifiedDrawablesHaveBoundedSampleSizes() {
        assertArrayEquals(new int[]{256, 256}, FocusIconPixels.smallIconSampleSize(512, 512, 42));
        assertArrayEquals(new int[]{256, 128}, FocusIconPixels.smallIconSampleSize(512, 256, 42));
        assertArrayEquals(new int[]{42, 42}, FocusIconPixels.smallIconSampleSize(-1, 20, 42));
        assertArrayEquals(new int[]{48, 48}, FocusIconPixels.smallIconSampleSize(48, 48, 42));
    }

    @Test
    public void opaqueRectangularAndIncompleteSamplesDoNotQualify() {
        int[] white = {-1, -1, -1, -1};
        assertFalse(FocusIconPixels.analyzeSmallIcon(white, 4, 1).isSolidBlockAfterTint(false));
        assertFalse(FocusIconPixels.analyzeSmallIcon(white, 3, 3).isSolidBlockAfterTint(false));
    }

    @Test
    public void roundedSquareAtNinetyPercentOpacityOnlyQualifiesWithTint() {
        int[] pixels = new int[100];
        Arrays.fill(pixels, 0xff3388bb);
        for (int corner : new int[]{0, 1, 2, 7, 8, 9, 90, 91, 98, 99}) pixels[corner] = 0;

        FocusIconPixels.SmallIconAnalysis roundedSquare = FocusIconPixels.analyzeSmallIcon(pixels, 10, 10);
        assertEquals(90, roundedSquare.opaque);
        assertTrue(roundedSquare.isSolidBlockAfterTint(false));
        assertFalse(roundedSquare.isPureWhiteSquare());

        pixels[97] = 0x803388bb;
        assertFalse(FocusIconPixels.analyzeSmallIcon(pixels, 10, 10).isSolidBlockAfterTint(false));
    }

    @Test
    public void transparencyAtCenterOrAtMiddleOfEdgePreventsSkipping() {
        int[] pixels = new int[100];
        Arrays.fill(pixels, 0xff3388bb);
        pixels[55] = 0;
        assertFalse(FocusIconPixels.analyzeSmallIcon(pixels, 10, 10).isSolidBlockAfterTint(false));
        pixels[55] = 0xff3388bb;
        pixels[5] = 0xfe3388bb;
        assertFalse(FocusIconPixels.analyzeSmallIcon(pixels, 10, 10).isSolidBlockAfterTint(false));
    }

    @Test
    public void faintPaddingDoesNotEraseColorOrChangeTheSample() {
        int[] pixels = paddedSquare(168, 6, 0x1c000000);
        int[] original = pixels.clone();
        FocusIconPixels.SmallIconAnalysis shape = FocusIconPixels.analyzeSmallIcon(pixels, 168, 168);
        assertEquals(6, shape.inset);
        assertEquals(168 * 168, shape.total);
        assertTrue(shape.transparentInsideCircle > 0);
        assertTrue(shape.isSolidBlockAfterTint(false));
        for (boolean skipWhite : new boolean[]{false, true}) {
            for (boolean skipColor : new boolean[]{false, true}) {
                assertEquals(skipColor ? FocusIconPixels.SmallIconDecision.DEFER_COLOR
                                : FocusIconPixels.SmallIconDecision.KEEP_ORIGINAL_COLOR,
                        FocusIconPixels.smallIconDecision(pixels, 168, shape, false, true, skipWhite, skipColor));
            }
        }
        assertEquals(FocusIconPixels.SmallIconDecision.KEEP,
                FocusIconPixels.smallIconDecision(pixels, 168, shape, false, false, true, false));
        assertEquals(FocusIconPixels.SmallIconDecision.KEEP,
                FocusIconPixels.smallIconDecision(pixels, 168, shape, true, true, true, true, 100, 100));
        assertArrayEquals(original, pixels);
    }

    @Test
    public void paddedColorArtworkKeepsTranslucentDetailButRejectsHoles() {
        int[] pixels = paddedSquare(40, 3, 0);
        pixels[820] = 0x80ffffff;
        FocusIconPixels.SmallIconAnalysis shape = FocusIconPixels.analyzeSmallIcon(pixels, 40, 40);
        assertFalse(shape.isSolidBlockAfterTint(false));
        assertEquals(FocusIconPixels.SmallIconDecision.KEEP_ORIGINAL_COLOR,
                FocusIconPixels.smallIconDecision(pixels, 40, shape, false, true, true, false));
        for (int hole : new int[]{820, 3 * 40 + 20}) {
            pixels[hole] = 0;
            shape = FocusIconPixels.analyzeSmallIcon(pixels, 40, 40);
            assertEquals(FocusIconPixels.SmallIconDecision.KEEP,
                    FocusIconPixels.smallIconDecision(pixels, 40, shape, false, true, true, true));
            pixels[hole] = -1;
        }
    }

    @Test
    public void substantialMarginsAndVisibleEdgesAreNotTreatedAsPadding() {
        for (int[] pixels : new int[][]{paddedSquare(40, 5, 0), paddedSquare(40, 3, 0x20000000)}) {
            FocusIconPixels.SmallIconAnalysis shape = FocusIconPixels.analyzeSmallIcon(pixels, 40, 40);
            assertEquals(0, shape.inset);
            assertEquals(FocusIconPixels.SmallIconDecision.KEEP,
                    FocusIconPixels.smallIconDecision(pixels, 40, shape, false, true, true, true));
        }
    }

    private static int[] paddedSquare(int size, int padding, int edge) {
        int[] pixels = new int[size * size];
        Arrays.fill(pixels, edge);
        for (int y = padding; y < size - padding; y++) {
            Arrays.fill(pixels, y * size + padding, y * size + size / 2, 0xff009977);
            Arrays.fill(pixels, y * size + size / 2, (y + 1) * size - padding, 0xffffffff);
        }
        return pixels;
    }

    @Test
    public void adaptiveMaskAllowsOuterAntialiasingButRejectsCirclesAndInteriorHoles() {
        int size = 100;
        int[] pixels = new int[size * size];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                // 大圆角方形约覆盖 86%，中心像素保持完整。
                int dx = Math.max(0, Math.abs(2 * x + 1 - size) - 20);
                int dy = Math.max(0, Math.abs(2 * y + 1 - size) - 20);
                if (dx * dx + dy * dy <= 80 * 80) {
                    pixels[y * size + x] = x < size / 2 ? 0xffff6600 : 0xffffffff;
                }
            }
        }
        pixels[50] = 0xfeffffff;
        FocusIconPixels.SmallIconAnalysis shape = FocusIconPixels.analyzeSmallIcon(pixels, size, size);
        assertFalse(shape.isSolidBlockAfterTint(false));
        assertTrue(shape.isSolidBlockAfterTint(true));
        assertFalse(shape.isSolidBlockAfterTint(true, 95, 98));
        assertFalse(shape.isSolidBlockAfterTint(true, 82, 100));
        assertEquals(FocusIconPixels.SmallIconDecision.KEEP_ORIGINAL_COLOR,
                FocusIconPixels.smallIconDecision(pixels, size, shape, true, true, true, false));
        assertEquals(FocusIconPixels.SmallIconDecision.DEFER_COLOR,
                FocusIconPixels.smallIconDecision(pixels, size, shape, true, true, true, true));
        pixels[50 * size + 50] = 0;
        assertFalse(FocusIconPixels.analyzeSmallIcon(pixels, size, size).isSolidBlockAfterTint(true));

        Arrays.fill(pixels, 0);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int dx = 2 * x + 1 - size;
                int dy = 2 * y + 1 - size;
                if (dx * dx + dy * dy <= size * size) pixels[y * size + x] = 0xffff6600;
            }
        }
        assertFalse(FocusIconPixels.analyzeSmallIcon(pixels, size, size).isSolidBlockAfterTint(true));
    }

    @Test
    public void translucentWeatherArtworkUsesTheColorOptionEvenWithStrictWhiteBlockSettings() {
        int[] pixels = new int[100];
        Arrays.fill(pixels, 0xff0099ee);
        for (int corner : new int[]{0, 1, 8, 9, 90, 91, 98, 99}) pixels[corner] = 0;
        for (int y = 3; y < 7; y++) Arrays.fill(pixels, y * 10 + 3, y * 10 + 7, 0xc0fff299);

        FocusIconPixels.SmallIconAnalysis shape = FocusIconPixels.analyzeSmallIcon(pixels, 10, 10);
        assertEquals(76, shape.opaque);
        assertEquals(92, shape.visible);
        assertFalse(shape.isSolidBlockAfterTint(true, 100, 100));
        assertEquals(FocusIconPixels.SmallIconDecision.DEFER_COLOR,
                FocusIconPixels.smallIconDecision(pixels, 10, shape, true, true, true, true, 100, 100));
        assertEquals(FocusIconPixels.SmallIconDecision.KEEP_ORIGINAL_COLOR,
                FocusIconPixels.smallIconDecision(pixels, 10, shape, true, true, true, false, 100, 100));

        pixels[55] = 0;
        shape = FocusIconPixels.analyzeSmallIcon(pixels, 10, 10);
        assertEquals(FocusIconPixels.SmallIconDecision.KEEP,
                FocusIconPixels.smallIconDecision(pixels, 10, shape, true, true, true, true, 100, 100));
    }

    @Test
    public void deferredSmallIconUsesTheNextAvailableSourceInTheConfiguredOrder() {
        int order = FocusIconPriority.indexOf(new int[]{
                FocusIconPriority.SMALL, FocusIconPriority.ISLAND, FocusIconPriority.FOCUS, FocusIconPriority.APP
        });
        assertEquals(Integer.valueOf(FocusIconPriority.ISLAND), FocusIconPriority.select(order, true,
                source -> source, candidate -> true));
        assertEquals(Integer.valueOf(FocusIconPriority.FOCUS), FocusIconPriority.select(order, true,
                source -> source == FocusIconPriority.ISLAND ? null : source, candidate -> true));
        assertEquals(Integer.valueOf(FocusIconPriority.SMALL), FocusIconPriority.select(order, true,
                source -> source == FocusIconPriority.SMALL ? source : null, candidate -> true));
        assertEquals(Integer.valueOf(FocusIconPriority.SMALL), FocusIconPriority.select(order, true,
                source -> source, candidate -> false));
        assertEquals(Integer.valueOf(FocusIconPriority.ISLAND), FocusIconPriority.select(order, false,
                source -> source, candidate -> { throw new AssertionError("small icon should not be inspected"); }));
    }

    @Test
    public void islandOnlyLookupDoesNotLoadOtherSourcesOnMiss() {
        List<Integer> loaded = new ArrayList<>();
        Object selected = FocusIconPriority.select(FocusIconPriority.DEFAULT_ORDER, false, source -> {
            loaded.add(source);
            return null;
        }, candidate -> { throw new AssertionError("仅查岛图时不应分析通知小图标"); });
        assertNull(selected);
        assertEquals(Collections.singletonList(FocusIconPriority.ISLAND), loaded);
    }

    @Test
    public void fallbackChecksSourcesLazilyAndStopsAtFirstUsableCandidate() {
        int order = FocusIconPriority.indexOf(new int[]{
                FocusIconPriority.SMALL, FocusIconPriority.ISLAND, FocusIconPriority.FOCUS, FocusIconPriority.APP
        });
        Object focusIcon = new Object();
        Object smallIcon = new Object();
        List<Integer> loaded = new ArrayList<>();
        Object selected = FocusIconPriority.select(order, true, source -> {
            loaded.add(source);
            if (source == FocusIconPriority.SMALL) return smallIcon;
            return source == FocusIconPriority.FOCUS ? focusIcon : null;
        }, candidate -> candidate == smallIcon);
        assertSame(focusIcon, selected);
        assertEquals(Arrays.asList(FocusIconPriority.SMALL, FocusIconPriority.ISLAND, FocusIconPriority.FOCUS), loaded);
    }

    @Test
    public void coloredBlocksKeepColorOrDeferIndependentlyOfWhiteBlockOption() {
        int[] pixels = new int[100];
        Arrays.fill(pixels, 0, 50, 0xffffffff);
        Arrays.fill(pixels, 50, 100, 0xff0099cc);
        FocusIconPixels.SmallIconAnalysis shape = FocusIconPixels.analyzeSmallIcon(pixels, 10, 10);
        assertEquals(FocusIconPixels.SmallIconDecision.KEEP_ORIGINAL_COLOR,
                FocusIconPixels.smallIconDecision(pixels, 10, shape, false, true, true, false));
        assertEquals(FocusIconPixels.SmallIconDecision.DEFER_COLOR,
                FocusIconPixels.smallIconDecision(pixels, 10, shape, false, true, false, true));
        assertEquals(FocusIconPixels.SmallIconDecision.DEFER_COLOR,
                FocusIconPixels.smallIconDecision(pixels, 10, shape, false, false, false, true));
        assertTrue(FocusIconPixels.SmallIconDecision.DEFER_COLOR.preserveColor);
        assertEquals(FocusIconPixels.SmallIconDecision.KEEP,
                FocusIconPixels.smallIconDecision(pixels, 10, shape, false, false, true, false));
        pixels[55] = 0;
        assertEquals(FocusIconPixels.SmallIconDecision.KEEP,
                FocusIconPixels.smallIconDecision(pixels, 10, FocusIconPixels.analyzeSmallIcon(pixels, 10, 10),
                        false, true, true, true));
    }

    @Test
    public void solidWhiteAndGrayscaleBlocksUseTheWhiteBlockOption() {
        int[] pixels = new int[100];
        Arrays.fill(pixels, 0, 50, 0xff222222);
        Arrays.fill(pixels, 50, 100, 0xffffffff);
        FocusIconPixels.SmallIconAnalysis shape = FocusIconPixels.analyzeSmallIcon(pixels, 10, 10);
        assertEquals(FocusIconPixels.SmallIconDecision.KEEP,
                FocusIconPixels.smallIconDecision(pixels, 10, shape, false, true, false, true));
        assertEquals(FocusIconPixels.SmallIconDecision.DEFER_WHITE_BLOCK,
                FocusIconPixels.smallIconDecision(pixels, 10, shape, false, true, true, false));
        Arrays.fill(pixels, 0xffffffff);
        assertEquals(FocusIconPixels.SmallIconDecision.DEFER_WHITE_BLOCK,
                FocusIconPixels.smallIconDecision(pixels, 10, FocusIconPixels.analyzeSmallIcon(pixels, 10, 10),
                        false, false, true, true));
    }
    @Test public void recoloringPreservesHoleAndAntialiasAlpha() {
        assertEquals(0, FocusIconPixels.recolor(0, 0xff000000) >>> 24);
        assertEquals(0, FocusIconPixels.recolor(0, 0xffffffff) >>> 24);
        assertEquals(0x80ffffff, FocusIconPixels.recolor(0x80123456, 0xffffffff));
        assertEquals(0x80000000, FocusIconPixels.recolor(0x80123456, 0xff000000));
        assertEquals(0xff000000, FocusIconPixels.recolor(0xffffffff, 0xff000000));
    }
    @Test public void transparentIslandMaskUsesTintAndKeepsAntialiasAlpha() {
        int[] pixels = {0, 0x80ffffff, 0, 0xffffffff};
        assertTrue(FocusIconPixels.tint(pixels, 2, new int[]{0, 0, 2, 2}, true, 0xff000000));
        assertArrayEquals(new int[]{0, 0x80000000, 0, 0xff000000}, pixels);
    }
    @Test public void opaqueIslandKeepsInternalDetailsForBothForegroundColors() {
        int[] original = {0xffeeeeee, 0xff111111, 0xff111111, 0xffeeeeee};
        for (int color : new int[]{0xff000000, 0xffffffff}) {
            int[] pixels = original.clone();
            assertFalse(FocusIconPixels.tint(pixels, 2, new int[]{0, 0, 2, 2}, true, color));
            assertArrayEquals(original, pixels);
        }
    }
    @Test public void opaqueSingleColorIslandIsAdaptedWithoutTintingGeneratedPaddingAlpha() {
        int[] pixels = new int[16];
        pixels[5] = pixels[6] = pixels[9] = pixels[10] = 0xffffffff;
        assertTrue(FocusIconPixels.tint(pixels, 4, new int[]{1, 1, 3, 3}, true, 0xff000000));
        for (int index = 0; index < pixels.length; index++) {
            assertEquals(index == 5 || index == 6 || index == 9 || index == 10
                    ? 0xff000000 : 0, pixels[index]);
        }
    }
    @Test public void multicolorIslandWithTransparentCornersIsNotFlattened() {
        int[] pixels = {0, 0xffee0000, 0xff0000ee, 0};
        int[] original = pixels.clone();
        assertFalse(FocusIconPixels.tint(pixels, 2, new int[]{0, 0, 2, 2}, true, 0xff000000));
        assertArrayEquals(original, pixels);
    }
    @Test public void notificationAndDeviceTintContractRemainsUnchanged() {
        int[] pixels = {0xffffffff, 0x80123456, 0xff000000, 0};
        assertTrue(FocusIconPixels.tint(pixels, 2, new int[]{0, 0, 2, 2}, false, 0xff000000));
        assertArrayEquals(new int[]{0xff000000, 0x80000000, 0xff000000, 0}, pixels);
    }
    @Test public void emptyOrLowCoverageIslandIsKeptWithoutInventingAShape() {
        int[] pixels = {0, 0x40123456, 0, 0};
        int[] original = pixels.clone();
        assertFalse(FocusIconPixels.tint(pixels, 2, new int[]{0, 0, 2, 2}, true, 0xffffffff));
        assertArrayEquals(original, pixels);
        assertFalse(FocusIconPixels.tint(new int[0], 0, new int[]{0, 0, 0, 0}, true, 0xffffffff));
    }

    @Test public void matchingBlackAndWhiteMasksStillUseAdaptiveTint() {
        for (int color : new int[]{0xff000000, 0xffffffff}) {
            int[] pixels = {0, color, 0, color};
            assertTrue(FocusIconPixels.tint(pixels, 2, new int[]{0, 0, 2, 2}, true, color));
            assertArrayEquals(new int[]{color & 0x00ffffff, color,
                    color & 0x00ffffff, color}, pixels);
        }
    }
    @Test public void lowContrastBlackMaskBecomesWhiteWithoutChangingAlpha() {
        int[] pixels = {0, 0x80000000, 0xff000000, 0};
        assertTrue(FocusIconPixels.tint(pixels, 2, new int[]{0, 0, 2, 2}, true, 0xffffffff));
        assertArrayEquals(new int[]{0x00ffffff, 0x80ffffff, 0xffffffff, 0x00ffffff}, pixels);
    }
    @Test public void grayMasksAreAdaptedToBothForegroundsRegardlessOfOldContrast() {
        for (int gray : new int[]{0xff333333, 0xff777777, 0xffcccccc}) {
            for (int color : new int[]{0xff000000, 0xffffffff}) {
                int[] pixels = {0, gray, gray, 0};
                assertTrue(FocusIconPixels.tint(pixels, 2, new int[]{0, 0, 2, 2}, true, color));
                assertArrayEquals(new int[]{color & 0x00ffffff, color,
                        color, color & 0x00ffffff}, pixels);
            }
        }
    }
    @Test public void singleHueMasksAlwaysAdaptAndKeepAlpha() {
        for (int hue : new int[]{0x00ff0000, 0x0000ff00, 0x000000ff, 0x00ff00ff}) {
            for (int color : new int[]{0xff000000, 0xffffffff}) {
                int[] pixels = {0, 0x80000000 | hue, 0xff000000 | hue, 0x40000000 | hue};
                assertTrue(FocusIconPixels.tint(pixels, 2, new int[]{0, 0, 2, 2}, true, color));
                assertArrayEquals(new int[]{color & 0x00ffffff, 0x80000000 | (color & 0x00ffffff),
                        color, 0x40000000 | (color & 0x00ffffff)}, pixels);
            }
        }
    }
    @Test public void opaqueColoredArtworkKeepsItsContrastingPattern() {
        int[] original = {0xff008800, 0xffffffff, 0xffffffff, 0xff008800};
        for (int color : new int[]{0xff000000, 0xffffffff}) {
            int[] pixels = original.clone();
            assertFalse(FocusIconPixels.tint(pixels, 2, new int[]{0, 0, 2, 2}, true, color));
            assertArrayEquals(original, pixels);
        }
    }
    @Test public void multicolorIsKeptEvenWhenOneColorHasPoorContrast() {
        int[] pixels = {0, 0xffffffff, 0xffff0000, 0};
        int[] original = pixels.clone();
        assertFalse(FocusIconPixels.tint(pixels, 2, new int[]{0, 0, 2, 2}, true, 0xff000000));
        assertArrayEquals(original, pixels);
    }

    @Test public void blueGradientFormsOneDominantClusterWithoutChangingAnalysisInput() {
        int[] pixels = new int[100];
        java.util.Arrays.fill(pixels, 0xff2196f3);
        java.util.Arrays.fill(pixels, 80, 100, 0xff1976d2);
        int[] original = pixels.clone();
        FocusIconPixels.Analysis result = FocusIconPixels.analyze(pixels, 10, new int[]{0, 0, 10, 10});
        assertTrue(result.monochrome);
        assertEquals(100, result.valid);
        assertEquals(80, result.bestCount);
        assertEquals(100, result.near);
        assertEquals(0x1f8fec, result.average);
        assertArrayEquals(original, pixels);
        System.out.println("synthetic-blue-gradient " + result.diagnostic());
    }
    @Test public void dominantClusterUsesTheConfiguredBoundaryInBothPaths() {
        int[] pixels = new int[100];
        java.util.Arrays.fill(pixels, 0xff2196f3);
        java.util.Arrays.fill(pixels, 90, 100, 0xffffffff);
        int[] bounds = {0, 0, 10, 10};
        FocusIconPixels.Analysis accepted = FocusIconPixels.analyze(pixels, 10, bounds, 90);
        assertTrue(accepted.monochrome);
        assertEquals(90, accepted.near);
        assertEquals(0x2196f3, accepted.average);
        assertTrue(accepted.maxDistanceSquared > 64 * 64);
        assertFalse(FocusIconPixels.analyze(pixels, 10, bounds).monochrome);
        FocusIconPixels.SmallIconAnalysis shape = FocusIconPixels.analyzeSmallIcon(pixels, 10, 10);
        assertEquals(FocusIconPixels.SmallIconDecision.KEEP_ORIGINAL_COLOR,
                FocusIconPixels.smallIconDecision(pixels, 10, shape, false, true, false, false, 90, 98, 95));
        assertEquals(FocusIconPixels.SmallIconDecision.KEEP,
                FocusIconPixels.smallIconDecision(pixels, 10, shape, false, true, false, false, 90, 98, 90));
        pixels[89] = 0xffffffff;
        FocusIconPixels.Analysis rejected = FocusIconPixels.analyze(pixels, 10, bounds, 90);
        assertFalse(rejected.monochrome);
        assertEquals(89, rejected.near);
        assertTrue(rejected.diagnostic().contains("reason=outside-dominant-cluster"));
    }
    @Test public void blueAndWhiteArtworkWithTwentyPercentDetailRemainsUntouched() {
        int[] pixels = new int[100];
        java.util.Arrays.fill(pixels, 0xff2196f3);
        java.util.Arrays.fill(pixels, 80, 100, 0xffffffff);
        int[] original = pixels.clone();
        assertFalse(FocusIconPixels.tint(pixels, 10, new int[]{0, 0, 10, 10}, true, 0xff000000));
        assertArrayEquals(original, pixels);
    }
    @Test public void alphaThresholdAndFivePercentCoverageAreIndependentOfRgbNoise() {
        int[] pixels = new int[100];
        java.util.Arrays.fill(pixels, 0x7fffffff);
        java.util.Arrays.fill(pixels, 0, 5, 0x802196f3);
        FocusIconPixels.Analysis accepted = FocusIconPixels.analyze(pixels, 10, new int[]{0, 0, 10, 10});
        assertTrue(accepted.monochrome);
        assertEquals(5, accepted.valid);
        pixels[4] = 0x7f2196f3;
        FocusIconPixels.Analysis rejected = FocusIconPixels.analyze(pixels, 10, new int[]{0, 0, 10, 10});
        assertFalse(rejected.monochrome);
        assertEquals(4, rejected.valid);
        assertTrue(rejected.diagnostic().contains("reason=coverage-below-5pct"));
    }
    @Test public void upperQuantizationBucketUsesSixteenWideCenters() {
        int[] pixels = new int[100];
        java.util.Arrays.fill(pixels, 0xfff0f0f0);
        java.util.Arrays.fill(pixels, 80, 100, 0xffdcdcdc);
        FocusIconPixels.Analysis result = FocusIconPixels.analyze(pixels, 10, new int[]{0, 0, 10, 10});
        assertTrue(result.monochrome);
        assertEquals(100, result.near);
        assertEquals(0xececec, result.average);
    }
    @Test public void generatedPaddingDoesNotReduceOriginalArtworkCoverage() {
        int[] pixels = new int[400];
        pixels[189] = pixels[190] = pixels[209] = pixels[210] = 0xff2196f3;
        FocusIconPixels.Analysis result = FocusIconPixels.analyze(pixels, 20, new int[]{9, 9, 11, 11});
        assertTrue(result.monochrome);
        assertEquals(4, result.total);
        assertEquals(4, result.valid);
    }
    @Test public void dominantGradientTintPreservesAlphaAndUsesRequestedForegroundNotAverage() {
        int[] pixels = {0, 0x802196f3, 0xff1976d2, 0x402196f3};
        assertTrue(FocusIconPixels.tint(pixels, 2, new int[]{0, 0, 2, 2}, true, 0xffffffff));
        assertArrayEquals(new int[]{0x00ffffff, 0x80ffffff, 0xffffffff, 0x40ffffff}, pixels);
    }
    @Test public void emptyAndInvalidAnalysisHaveExplicitReasonsAndNoDivisionByZero() {
        FocusIconPixels.Analysis empty = FocusIconPixels.analyze(new int[4], 2, new int[]{0, 0, 2, 2});
        assertFalse(empty.monochrome);
        assertTrue(empty.diagnostic().contains("reason=no-foreground"));
        assertTrue(empty.diagnostic().contains("nearRatio=0.0000"));
        assertFalse(FocusIconPixels.analyze(null, 2, new int[]{0, 0, 2, 2}).monochrome);
        assertTrue(FocusIconPixels.analyze(new int[4], 2, new int[]{2, 2, 0, 0})
                .diagnostic().contains("reason=invalid-bounds"));
    }

    @Test public void squareLeavesSafeMargin() {
        assertArrayEquals(new int[]{3, 3, 36, 36}, FocusIconPixels.bounds(39, 3, 24, 24));
    }
    @Test public void nonSquareKeepsAspectAndCenters() {
        assertArrayEquals(new int[]{2, 11, 38, 29}, FocusIconPixels.bounds(40, 2, 48, 24));
    }
    @Test public void unknownDimensionsAndTinyBoxAreSafe() {
        assertArrayEquals(new int[]{2, 2, 38, 38}, FocusIconPixels.bounds(40, 2, -1, -1));
        assertArrayEquals(new int[]{0, 0, 1, 1}, FocusIconPixels.bounds(1, 0, 24, 24));
    }
}
