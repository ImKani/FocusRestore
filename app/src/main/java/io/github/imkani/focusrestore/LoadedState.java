/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

/** 展示加载事实，安装就绪不等于ROM功能或画面验收。 */
final class LoadedState {
    static String describe(boolean alive, int loadedCode, int expectedCode, int loadedMode, int savedMode,
                           boolean ready, long applied, long saved, boolean privacyReady, boolean chipsReady) {
        if (!alive) return "暂未获取系统界面加载状态。";
        String mode = loadedMode == 3 || loadedMode == 4 ? "已加载 HyperOS " + loadedMode + " · " : "";
        // 旧进程可能缺少能力字段，先说明重载原因，避免误报显示策略故障。
        if (loadedCode != expectedCode) return mode + "仍在运行其他版本，请重启系统界面。";
        if (loadedMode != savedMode) return mode + "重启系统界面后切换到 HyperOS " + savedMode + "。";
        if (!ready) return mode + "核心功能加载不完整，请检查系统兼容性。";
        if (!privacyReady) return mode + "显示策略尚未就绪，焦点暂不可用。";
        if (loadedMode == 4 && !chipsReady) return mode + "正在等待系统提示状态就绪，焦点暂不可用。";
        if (applied < saved) return mode + "配置已保存，等待系统界面读取。";
        return mode + "配置已读取";
    }
}
