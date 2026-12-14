/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. Project: FocusRestore
 * Source: https://github.com/ImKani/FocusRestore
 */
package com.hyperos3.focustestnotifier;

import org.json.JSONException;
import org.json.JSONObject;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** 合成样本仅沿用已核查的字段结构，不携带真实订单、应用内容或设备身份。 */
final class NotificationTestCases {
    static final int TICKER = 0;
    static final int ISLAND = 1;
    static final int SMALL_ONLY = 2;
    static final int WHITE_BLOCK_SMALL = 3;
    static final int CUSTOM_ICONS = 4;
    static final String ISLAND_PICTURE = "miui.focus.pic_test_island";
    static final Spec HIGH_FREQUENCY_FOCUS = new Spec(12, "焦点通知 · 跑马灯刷新对照",
            "2 秒后开始，每 250 毫秒更新同一条焦点。前 15 秒正文固定，第 15～35 秒只改距离，第 35 秒换成「新正文开始」，60 秒后清除。",
            MarqueeStep.UNCHANGED.text,
            "", false, false, TICKER);

    enum MarqueeStep {
        UNCHANGED(0, distanceText(300)),
        PARTIAL_275(15, distanceText(275)),
        PARTIAL_120(20, distanceText(120)),
        PARTIAL_95(25, distanceText(95)),
        PARTIAL_80(30, distanceText(80)),
        REPLACEMENT(35, "新正文开始｜厨房计时器提醒，烤盘已经冷却，请检查电源并收好隔热手套。");

        static final long DURATION_MS = 60_000L;
        private static final MarqueeStep[] STEPS = values();
        final long startMs;
        final String text;

        MarqueeStep(int startSeconds, String text) {
            this.startMs = startSeconds * 1000L;
            this.text = text;
        }

        static MarqueeStep at(long elapsedMs) {
            // 依时钟选当前内容，系统忙时跳过错过的刷新。
            for (int i = STEPS.length - 1; i > 0; i--) {
                if (elapsedMs >= STEPS[i].startMs) return STEPS[i];
            }
            return UNCHANGED;
        }

        private static String distanceText(int meters) {
            return "测试列车正在穿过蓝色隧道，距出口还有 " + meters
                    + " 米。经过标记后请观察右侧文字能否沿当前方向继续滚动。";
        }
    }
    static final class Spec {
        final int id;
        final String label;
        final String hint;
        final String left;
        final String right;
        final boolean plain;
        final boolean nativeFocus;
        final int icons;

        Spec(int id, String label, String hint, String left, String right,
             boolean plain, boolean nativeFocus, int icons) {
            this.id = id; this.label = label; this.hint = hint;
            this.left = left; this.right = right;
            this.plain = plain; this.nativeFocus = nativeFocus; this.icons = icons;
        }

        @Override public String toString() { return label; }

        boolean usesWhiteBlockSmallIcon() { return icons == WHITE_BLOCK_SMALL; }

        boolean hasTickerIcon() { return icons == TICKER || usesWhiteBlockSmallIcon(); }

        String payload() { return payload(false); }

        String payload(boolean customIsland) {
            return payload(left, customIsland);
        }

        String payload(String leftText, boolean customIsland) {
            if (plain || nativeFocus) return null;
            try {
                JSONObject leftInfo = new JSONObject().put("textInfo", new JSONObject().put("title", leftText));
                JSONObject big = new JSONObject().put("imageTextInfoLeft", leftInfo);
                JSONObject island = new JSONObject().put("islandProperty", 1)
                        .put("bigIslandArea", big).put("smallIslandArea", new JSONObject());
                if (!right.isEmpty()) big.put("imageTextInfoRight",
                        new JSONObject().put("textInfo", new JSONObject().put("title", right)));
                if (icons == ISLAND || (icons == CUSTOM_ICONS && customIsland)) {
                    JSONObject picture = new JSONObject().put("type", 1).put("pic", ISLAND_PICTURE);
                    leftInfo.put("type", 1).put("picInfo", picture);
                    island.put("smallIslandArea", new JSONObject().put("picInfo", picture));
                }
                // 小米指南（2026-01-29）区分正文与岛摘要；插件18.3.2.22.0的
                // TemplateFactoryV3.chooseModule(area_a)只从正文模块选A区，不能用
                // param_island代替。缺baseInfo时checkAreaA会写show_notification=false。
                // 证据：Knowledge/sources/decompiled/notification-tests-20261101。
                JSONObject base = new JSONObject().put("type", 2).put("title", leftText);
                if (!right.isEmpty()) base.put("content", right);
                return new JSONObject().put("param_v2", new JSONObject().put("protocol", 1)
                        .put("business", "focusrestore_test").put("baseInfo", base)
                        .put("isShowNotification", true).put("islandFirstFloat", false)
                        .put("aodTitle", label).put("reopen", "reopen")
                        .put("updatable", true).put("enableFloat", false)
                        .put("param_island", island)).toString();
            } catch (JSONException failure) {
                throw new IllegalStateException("Cannot construct notification test id=" + id, failure);
            }
        }
    }

    static final List<Spec> ALL = Collections.unmodifiableList(Arrays.asList(
            new Spec(1, "普通通知（对照）", "只发送普通通知，应保留在通知栏，不主动转换成焦点。",
                    "普通通知对照", "", true, false, SMALL_ONLY),
            new Spec(2, "原生焦点布局", "使用自带焦点布局，检查原生显示；一般不经过超级岛文字转换。",
                    "原生焦点测试", "", false, true, TICKER),
            new Spec(4, "超级岛 · 长文字滚动", "检查限宽、滚动延迟与往返效果；实际可见范围以状态栏为准。",
                    "这是一条用于检查焦点通知最大宽度、文字裁切和滚动效果的长文字，请回到桌面观察完整滚动过程。",
                    "", false, false, TICKER),
            new Spec(5, "超级岛 · 左右分区", "左侧为“起点”，右侧为“终点”；用于对照内容模式和两种连接符。",
                    "起点", "终点", false, false, TICKER),
            new Spec(6, "超级岛 · 彩色文字", "开启彩色字体时“绿色文字”按绿色渲染，关闭后保留原始标记。",
                    "普通文字 <font color='#0FAD50'>绿色文字</font>", "", false, false, TICKER),
            new Spec(7, "图标来源 · 优先级", "同时提供三角焦点图标、圆形通知小图标及本应用图标，按当前优先级选择一个。",
                    "图标优先级测试", "", false, false, TICKER),
            new Spec(8, "图标来源 · 超级岛", "提供菱形岛图标，不提供焦点专用图标；开启岛图标优先时应选择菱形。",
                    "超级岛图标测试", "", false, false, ISLAND),
            new Spec(9, "图标来源 · 缺少焦点图标", "只保留圆形通知小图标和本应用图标，观察缺少焦点图标时的回退。",
                    "图标回退测试", "", false, false, SMALL_ONLY),
            new Spec(10, "图标降级 · 纯白小方块",
                    "将通知小图标排第一、焦点专用图标排第二。关闭自动跳过时看方块，开启后重发看三角。",
                    "小图标白块降级测试", "", false, false, WHITE_BLOCK_SMALL),
            new Spec(11, "自定义图标", "可单独选择图片，也可组合测试图标优先级。",
                    "自定义图标测试", "", false, false, CUSTOM_ICONS),
            HIGH_FREQUENCY_FOCUS
    ));

    static Spec at(int position) { return ALL.get(Math.max(0, Math.min(ALL.size() - 1, position))); }
    private NotificationTestCases() { }
}
