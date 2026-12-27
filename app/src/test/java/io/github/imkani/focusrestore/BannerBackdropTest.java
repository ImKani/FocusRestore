/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import org.junit.Test;
import static org.junit.Assert.*;

public class BannerBackdropTest {
    @Test public void cropDiscardsLetterboxEdgesAndBoundsSamplingCost() {
        int[] reads = {0};
        assertEquals(0xff13426a, BannerBackdrop.sample(1200, 1200, 900, 300, true, (x, y) -> {
            reads[0]++;
            return y >= 400 && y < 800 ? 0xff13426a : 0xffffffff;
        }));
        assertEquals(25, reads[0]);
        assertEquals(0xff423556, BannerBackdrop.sample(1500, 500, 100, 200, false,
                (x, y) -> x >= 625 && x < 875 ? 0xff423556 : 0xff000000));
    }

    @Test public void tinyAndEmptyBitmapsNeverReadOutsideBounds() {
        assertEquals(0xff112233, BannerBackdrop.sample(1, 1, 1200, 20, false, (x, y) -> {
            assertEquals(0, x);
            assertEquals(0, y);
            return 0xff112233;
        }));
        assertEquals(0, BannerBackdrop.sample(0, 3, 5, 5, true, (x, y) -> {
            throw new AssertionError("empty bitmap");
        }));
    }

    @Test public void solidRegionWinsWhileBlurUsesWeightedMix() {
        for (boolean blurred : new boolean[]{false, true}) {
            int color = BannerBackdrop.sample(5, 5, 0, 0, blurred,
                    (x, y) -> x < 3 ? 0xffff0000 : 0xff0000ff);
            assertEquals(blurred ? 0xff990066 : 0xffff0000, color);
        }
    }

    @Test public void transparentPixelsDoNotTurnTheCardBlack() {
        assertEquals(0, BannerBackdrop.sample(5, 5, 0, 0, true,
                (x, y) -> x == 2 && y == 2 ? 0xffffffff : 0));
        assertEquals(0x99336699, BannerBackdrop.sample(5, 5, 0, 0, false,
                (x, y) -> x < 3 ? 0xff336699 : 0x00ffffff));
        assertEquals(0xff112233, BannerBackdrop.over(0x00ffffff, 0xff112233));
        assertEquals(0xc0aa0055, BannerBackdrop.over(0x80ff0000, 0x800000ff));
    }

    @Test public void mediaMaskFollowsExistingLightAndDarkCoverPalette() {
        int red = 0xffff0000;
        assertEquals(0xffffacac, BannerBackdrop.over(MediaCoverColors.forBackdrop(true, false).scrim, red));
        assertEquals(0xff520000, BannerBackdrop.over(MediaCoverColors.forBackdrop(true, true).scrim, red));
    }

    @Test public void onlyFullSizeBackgroundsContribute() {
        assertTrue(BannerBackdrop.covers(300, 0, 300));
        assertTrue(BannerBackdrop.covers(300, 5, 295));
        assertFalse(BannerBackdrop.covers(300, 0, 54));
        assertFalse(BannerBackdrop.covers(300, 70, 300));
        assertFalse(BannerBackdrop.covers(0, 0, 0));
    }

    @Test public void materialNeverRaisesTheOpacityOfAThemeColor() {
        for (int a = 0; a <= 255; a++) {
            int color = (a << 24) | 0x123456;
            assertEquals(color, NativeBannerMaterial.transitionTint(color, false));
            assertEquals((Math.min(51, a) << 24) | 0x123456, NativeBannerMaterial.transitionTint(color, true));
        }
    }
}
