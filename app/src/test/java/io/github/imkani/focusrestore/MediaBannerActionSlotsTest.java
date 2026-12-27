/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani.
 * Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.UnaryOperator;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertSame;

public class MediaBannerActionSlotsTest {
    @Test public void semanticActionsFollowShadeSlotOrder() {
        Buttons buttons = new Buttons();
        buttons.custom0 = "收藏";
        buttons.prevOrCustom = "上一首";
        buttons.playOrPause = "播放";
        buttons.nextOrCustom = "下一首";
        buttons.custom1 = "循环";
        assertArrayEquals(new Object[]{"收藏", "上一首", "播放", "下一首", "循环"},
                slots(new Data(buttons, null)));
    }

    @Test public void updatesKeepPlaybackCenteredWhenOtherButtonsAppearOrDisappear() {
        Buttons first = new Buttons();
        first.playOrPause = "播放";
        first.nextOrCustom = "下一首";
        assertArrayEquals(new Object[]{null, null, "播放", "下一首", null},
                slots(new Data(first, null)));

        Buttons updated = new Buttons();
        updated.prevOrCustom = "后退十秒";
        updated.playOrPause = "暂停";
        assertArrayEquals(new Object[]{null, "后退十秒", "暂停", null, null},
                slots(new Data(updated, null)));
    }

    @Test public void emptySemanticSlotsDoNotResurfaceOldNotificationActions() {
        Data data = new Data(new Buttons(), Collections.singletonList("旧动作"));
        assertArrayEquals(new Object[5], MediaNotificationBannerSource.actionSlots(data, actions -> {
            throw new AssertionError("语义动作存在时不应转换通知动作");
        }));
    }

    @Test public void nonSemanticActionsKeepOrderAndStopAtFiveSlots() {
        Data data = new Data(null, Arrays.asList("一", null, "三", "四", "五", "六"));
        assertArrayEquals(new Object[]{"一", null, "三", "四", "五"}, slots(data));
    }

    @Test public void compactIndicesAloneDoNotCreateButtons() {
        assertArrayEquals(new Object[5], slots(null));
        assertArrayEquals(new Object[5], slots(new Data(null, Collections.emptyList())));
    }

    @Test public void notificationActionsUseOnlyTheConvertedCallbacks() {
        Data data = new Data(null, Arrays.asList("待转换一", "待转换二"));
        Object callback = new Object();
        assertArrayEquals(new Object[]{callback, null, null, null, null},
                MediaNotificationBannerSource.actionSlots(data, actions -> {
                    assertSame(data.actions, actions);
                    return Collections.singletonList(callback);
                }));
        assertArrayEquals(new Object[5], MediaNotificationBannerSource.actionSlots(
                data, actions -> Collections.emptyList()));
    }

    private static Object[] slots(Data data) {
        return MediaNotificationBannerSource.actionSlots(data, UnaryOperator.identity());
    }

    public static final class Data {
        public final Buttons semanticActions;
        public final List<?> actions;
        public final List<Integer> actionsToShowInCompact = Arrays.asList(1, 2, 3);

        Data(Buttons semanticActions, List<?> actions) {
            this.semanticActions = semanticActions;
            this.actions = actions;
        }
    }

    public static final class Buttons {
        public Object custom0;
        public Object prevOrCustom;
        public Object playOrPause;
        public Object nextOrCustom;
        public Object custom1;
    }
}
