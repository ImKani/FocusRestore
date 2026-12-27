/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

/** 仅保存绘制进度与本次过渡色。反向时不持有上一帧的模板、窗口或封面。 */
final class BannerReveal {
    float bounds;
    float content;
    int color;

    BannerReveal copy() {
        BannerReveal snapshot = new BannerReveal();
        snapshot.bounds = bounds;
        snapshot.content = content;
        snapshot.color = color;
        return snapshot;
    }

    void advance(BannerReveal start, boolean opening, float shapeProgress, float textProgress) {
        float end = opening ? 1f : 0f;
        bounds = start.bounds + (end - start.bounds) * shapeProgress;
        content = start.content + (end - start.content) * textProgress;
    }

    void finish() {
        bounds = content = 1f;
        color = 0;
    }

    float templateAlpha(float original) {
        return original * bounds * contentOpacity();
    }

    int surfaceAlpha(float original) {
        // 底色在正文下方以 SRC_OVER 合成。峰值限制为半幅，防止交接中段先变淡再变实。
        return Math.round((color >>> 24) * original * bounds * (1f - contentOpacity()) * 0.5f);
    }

    private float contentOpacity() {
        // 正文刚出现时更快显色，末段放缓。反向沿用同一曲线，当前位置和透明度连续。
        return content + 0.5f * content * (1f - content);
    }
}
