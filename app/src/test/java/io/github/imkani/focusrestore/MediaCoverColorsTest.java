/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import org.junit.Test;

import static org.junit.Assert.*;

public class MediaCoverColorsTest {
    @Test public void brightDarkAndMixedArtStayReadableUnderBothMasks() {
        for (boolean night : new boolean[]{false, true}) {
            assertNull(MediaCoverColors.forBackdrop(false, night));
            MediaCoverColors colors = MediaCoverColors.forBackdrop(true, night);
            assertEquals(night ? 0xffffffff : 0xff000000, colors.primary);
            for (int channel = 0; channel <= 255; channel++) {
                // 黑白前景与遮罩对每一通道单调，覆盖最暗、最亮和中间亮度。
                int background = over(colors.scrim, channel);
                assertTrue(contrast(background, over(colors.primary, background)) >= 4.5);
                assertTrue(contrast(background, over(colors.secondary, background)) >= 4.5);
                assertTrue(contrast(over(colors.track, background), colors.primary & 255) >= 3.0);
            }
        }
    }

    @Test public void timeLabelsKeepUnlimitedMinutesAndZeroPaddedSeconds() {
        assertEquals("0:00", MediaNotificationBannerSource.formatTime(-1));
        assertEquals("0:00", MediaNotificationBannerSource.formatTime(999));
        assertEquals("0:09", MediaNotificationBannerSource.formatTime(9999));
        assertEquals("0:10", MediaNotificationBannerSource.formatTime(10000));
        assertEquals("1:00", MediaNotificationBannerSource.formatTime(60000));
        assertEquals("123:59", MediaNotificationBannerSource.formatTime(7439000));
    }

    private static int over(int argb, int base) {
        int alpha = argb >>> 24;
        return ((argb & 255) * alpha + base * (255 - alpha) + 127) / 255;
    }

    private static double contrast(int a, int b) {
        return (linear(Math.max(a, b)) + 0.05) / (linear(Math.min(a, b)) + 0.05);
    }

    private static double linear(int value) {
        double c = value / 255.0;
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }
}
