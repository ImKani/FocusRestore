/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.junit.Assert.*;

public class BannerRevealTest {
    @Test public void edgesPreserveTheTemplateAlphaAndLeaveNoSolidUnderlay() {
        BannerReveal frame = new BannerReveal();
        frame.color = 0xff112233;
        assertEquals(0, frame.surfaceAlpha(1f));
        assertEquals(0f, frame.templateAlpha(1f), 0f);
        frame.advance(frame.copy(), true, 0.6f, 0f);
        assertTrue(frame.surfaceAlpha(1f) > 0);
        assertEquals(0f, frame.templateAlpha(1f), 0f);
        frame.advance(frame.copy(), true, 1f, 1f);
        assertEquals(0, frame.surfaceAlpha(0.7f));
        assertEquals(0.7f, frame.templateAlpha(0.7f), 0f);
        frame.advance(frame.copy(), false, 1f, 1f);
        assertEquals(0, frame.surfaceAlpha(0.7f));
        assertEquals(0f, frame.templateAlpha(0.7f), 0f);
    }

    @Test public void compositeOpacityHasNoMidMotionDipOrFlash() {
        for (int tint : new int[]{0xff456789, 0x33456789, 0x10456789}) {
            for (float original : new float[]{1f, 0.63f, 0f}) {
                BannerReveal frame = new BannerReveal();
                frame.color = tint;
                for (boolean opening : new boolean[]{true, false}) {
                    BannerReveal start = frame.copy();
                    float previous = opacity(start, original);
                    for (int i = 0; i <= 200; i++) {
                        float time = i / 200f;
                        float shape = opening ? 1f - (1f - time) * (1f - time) : time * time;
                        float content = opening ? Math.max(0f, (time - 0.14f) / 0.86f)
                                : Math.min(1f, time * 1.65f);
                        frame.advance(start, opening, shape, content);
                        float current = opacity(frame, original);
                        // Paint 以 8 位 alpha 量化，允许一个色阶的舍入误差。
                        assertTrue((opening ? current - previous : previous - current) >= -1f / 255f);
                        assertTrue(current <= original + 1f / 255f);
                        previous = current;
                    }
                }
            }
        }
    }

    @Test public void contentBecomesVisibleEarlierAndEasesIntoItsOriginalAlpha() {
        BannerReveal frame = new BannerReveal();
        BannerReveal start = frame.copy();
        frame.advance(start, true, 1f, 0.25f);
        float firstQuarter = frame.templateAlpha(0.8f);
        assertEquals(0.275f, firstQuarter, 0.0001f);
        frame.advance(start, true, 1f, 0.75f);
        float thirdQuarter = frame.templateAlpha(0.8f);
        frame.advance(start, true, 1f, 1f);
        assertEquals(0.8f, frame.templateAlpha(0.8f), 0f);
        assertTrue(firstQuarter > frame.templateAlpha(0.8f) - thirdQuarter);
    }

    private static float opacity(BannerReveal frame, float original) {
        float template = frame.templateAlpha(original);
        return template + (1f - template) * frame.surfaceAlpha(original) / 255f;
    }

    @Test public void interruptedOpeningAndReopenContinueTheExactFrame() {
        BannerReveal frame = new BannerReveal();
        frame.color = 0xccabcdef;
        frame.advance(frame.copy(), true, 0.82f, 0.31f);
        BannerReveal interrupted = frame.copy();
        frame.advance(interrupted, false, 0f, 0f);
        assertSameFrame(interrupted, frame);
        frame.advance(interrupted, false, 0.3f, 0.7f);
        assertTrue(frame.templateAlpha(1f) < interrupted.templateAlpha(1f));
        BannerReveal resume = frame.copy();
        BannerReveal next = resume.copy();
        frame.finish();
        next.advance(resume, true, 0f, 0f);
        assertSameFrame(resume, next);
        assertEquals(0xccabcdef, next.color);
        next.finish();
        assertEquals(0, next.color);
        assertEquals(1f, next.bounds, 0f);
        assertEquals(1f, next.content, 0f);
        assertEquals(0.54f, next.templateAlpha(0.54f), 0f);
    }

    private static void assertSameFrame(BannerReveal expected, BannerReveal actual) {
        assertEquals(expected.bounds, actual.bounds, 0f);
        assertEquals(expected.content, actual.content, 0f);
        assertEquals(expected.color, actual.color);
        assertEquals(expected.templateAlpha(0.64f), actual.templateAlpha(0.64f), 0f);
        assertEquals(expected.surfaceAlpha(0.64f), actual.surfaceAlpha(0.64f));
    }

    @Test public void sourceGuardColorReadStaysOutOfFrameAndUpdateCallbacks() throws Exception {
        String code = new String(Files.readAllBytes(Paths.get(
                "app/src/main/java/io/github/imkani/focusrestore/FocusBannerController.java")), StandardCharsets.UTF_8);
        int start = code.indexOf("private void animateReveal(");
        int read = code.indexOf("if (reveal.color == 0) reveal.color = resolveRevealColor();", start);
        int tick = code.indexOf("motion.addUpdateListener", start);
        assertTrue(read > start && tick > read);
        assertEquals(2, code.split("resolveRevealColor\\(\\)", -1).length - 1);
        assertTrue(code.contains("if (revealAnimator != animator || banner != BannerFrame.this || removalPending) return;"));
        assertTrue(code.contains("BannerHunEligibility.sameGeneration(currentKey, currentSbn.getPostTime()"));
        assertTrue(code.contains("previous.view().setAlpha(templateAlpha)"));
    }
}
