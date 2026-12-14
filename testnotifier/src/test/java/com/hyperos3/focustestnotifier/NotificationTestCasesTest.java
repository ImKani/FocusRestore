/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */
package com.hyperos3.focustestnotifier;

import org.json.JSONObject;
import org.junit.Test;
import java.util.HashSet;
import java.util.Set;
import static org.junit.Assert.*;

/** 使用主项目已有的离线JUnit/JSON依赖运行，不给工具增加运行时或构建依赖。 */
public class NotificationTestCasesTest {
    @Test public void samplesKeepUniqueIdsAndImmutableOrder() {
        assertEquals(11, NotificationTestCases.ALL.size());
        Set<Integer> ids = new HashSet<>();
        for (NotificationTestCases.Spec spec : NotificationTestCases.ALL) {
            assertTrue(ids.add(spec.id));
            assertFalse(spec.label.isEmpty());
            assertFalse(spec.hint.isEmpty());
        }
        assertThrows(UnsupportedOperationException.class, () -> NotificationTestCases.ALL.clear());
    }
    @Test public void plainAndNativeAreIndependentControls() {
        assertTrue(NotificationTestCases.at(0).plain);
        assertNull(NotificationTestCases.at(0).payload());
        assertTrue(NotificationTestCases.at(1).nativeFocus);
        assertNull(NotificationTestCases.at(1).payload());
    }
    @Test public void everyIslandSampleProvidesRomAreaABody() throws Exception {
        for (NotificationTestCases.Spec spec : NotificationTestCases.ALL) {
            if (spec.payload() == null) continue;
            JSONObject v2 = new JSONObject(spec.payload()).getJSONObject("param_v2");
            JSONObject base = v2.getJSONObject("baseInfo");
            assertEquals(2, base.getInt("type"));
            assertEquals(spec.left, base.getString("title"));
            assertFalse(base.getString("title").trim().isEmpty());
            assertTrue(v2.getBoolean("isShowNotification"));
            assertFalse(v2.getBoolean("enableFloat"));
            assertFalse(v2.getBoolean("islandFirstFloat"));
            assertEquals("reopen", v2.getString("reopen"));
            assertNotNull(v2.getJSONObject("param_island").getJSONObject("smallIslandArea"));
        }
    }
    @Test public void onlyIslandIconCaseContainsPictureReference() throws Exception {
        for (NotificationTestCases.Spec spec : NotificationTestCases.ALL) {
            if (spec.payload() == null) continue;
            JSONObject island = new JSONObject(spec.payload()).getJSONObject("param_v2").getJSONObject("param_island");
            assertEquals(spec.icons == NotificationTestCases.ISLAND,
                    island.getJSONObject("smallIslandArea").has("picInfo"));
        }
    }

    @Test public void customIslandImageIsReferencedOnlyWhenSelected() throws Exception {
        NotificationTestCases.Spec custom = NotificationTestCases.at(9);
        assertEquals(NotificationTestCases.CUSTOM_ICONS, custom.icons);
        assertFalse(custom.hasTickerIcon());
        JSONObject defaultIsland = new JSONObject(custom.payload()).getJSONObject("param_v2")
                .getJSONObject("param_island");
        assertFalse(defaultIsland.getJSONObject("smallIslandArea").has("picInfo"));
        JSONObject withImage = new JSONObject(custom.payload(true)).getJSONObject("param_v2")
                .getJSONObject("param_island");
        assertEquals(NotificationTestCases.ISLAND_PICTURE, withImage.getJSONObject("smallIslandArea")
                .getJSONObject("picInfo").getString("pic"));
        assertEquals(NotificationTestCases.ISLAND_PICTURE, withImage.getJSONObject("bigIslandArea")
                .getJSONObject("imageTextInfoLeft").getJSONObject("picInfo").getString("pic"));
        NotificationTestCases.Spec normal = NotificationTestCases.at(5);
        assertEquals(normal.payload(), normal.payload(true));
    }
    @Test public void sidesAreAvailableInBothBodyAndIsland() throws Exception {
        JSONObject v2 = new JSONObject(NotificationTestCases.at(3).payload()).getJSONObject("param_v2");
        assertEquals("起点", v2.getJSONObject("baseInfo").getString("title"));
        assertEquals("终点", v2.getJSONObject("baseInfo").getString("content"));
        assertEquals("终点", v2.getJSONObject("param_island").getJSONObject("bigIslandArea")
                .getJSONObject("imageTextInfoRight").getJSONObject("textInfo").getString("title"));
    }
    @Test public void longTextAndColorRemainActualInputs() {
        assertTrue(NotificationTestCases.at(2).left.length() > NotificationTestCases.at(5).left.length() * 5);
        assertTrue(NotificationTestCases.at(4).payload().contains("<font color='#0FAD50'>"));
        assertFalse(NotificationTestCases.at(4).payload().contains("com.miui.voiceassist"));
    }
    @Test public void restoredPositionIsBounded() {
        assertSame(NotificationTestCases.ALL.get(0), NotificationTestCases.at(-1));
        assertSame(NotificationTestCases.HIGH_FREQUENCY_FOCUS, NotificationTestCases.at(Integer.MAX_VALUE));
    }
    @Test public void marqueeSampleUpdatesBothFocusTextSourcesWithTheSameBody() throws Exception {
        NotificationTestCases.Spec sample = NotificationTestCases.HIGH_FREQUENCY_FOCUS;
        assertFalse(sample.plain);
        assertFalse(sample.nativeFocus);
        assertTrue(sample.left.length() >= 40);
        assertEquals(sample.payload(), sample.payload(NotificationTestCases.MarqueeStep.UNCHANGED.text, false));
        for (NotificationTestCases.MarqueeStep step : NotificationTestCases.MarqueeStep.values()) {
            JSONObject v2 = new JSONObject(sample.payload(step.text, false)).getJSONObject("param_v2");
            assertEquals("focusrestore_test", v2.getString("business"));
            assertEquals(step.text, v2.getJSONObject("baseInfo").getString("title"));
            assertEquals(step.text, v2.getJSONObject("param_island").getJSONObject("bigIslandArea")
                    .getJSONObject("imageTextInfoLeft").getJSONObject("textInfo").getString("title"));
        }
    }
    @Test public void marqueeTimelineHasStablePartialAndFullReplacementIntervals() {
        NotificationTestCases.MarqueeStep[] steps = NotificationTestCases.MarqueeStep.values();
        assertEquals(6, steps.length);
        long[] boundaries = {0, 15_000, 20_000, 25_000, 30_000, 35_000, 60_000};
        for (int i = 0; i < steps.length; i++) {
            assertSame(steps[i], NotificationTestCases.MarqueeStep.at(boundaries[i]));
            assertSame(steps[i], NotificationTestCases.MarqueeStep.at(boundaries[i + 1] - 1));
        }
        assertEquals(60_000, NotificationTestCases.MarqueeStep.DURATION_MS);
        for (int i = 1; i < steps.length - 1; i++) {
            assertNotEquals(steps[i - 1].text, steps[i].text);
            assertEquals(steps[0].text.replaceAll("[0-9]+", "#"), steps[i].text.replaceAll("[0-9]+", "#"));
        }
        assertEquals(steps[2].text.length() - 1, steps[3].text.length());
        assertTrue(steps[5].text.startsWith("新正文开始"));
        assertFalse(steps[5].text.contains("测试列车"));
    }
    @Test public void whiteBlockSampleProvidesATickerFallback() {
        for (NotificationTestCases.Spec spec : NotificationTestCases.ALL) {
            assertEquals(spec.id == 10, spec.usesWhiteBlockSmallIcon());
        }
        NotificationTestCases.Spec whiteBlock = NotificationTestCases.at(8);
        assertTrue(whiteBlock.hasTickerIcon());
        assertNotNull(whiteBlock.payload());
        assertFalse(whiteBlock.nativeFocus);
    }
}
