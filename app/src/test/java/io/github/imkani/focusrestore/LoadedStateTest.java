/*
 * SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;
import org.junit.Test;
import static org.junit.Assert.*;
public class LoadedStateTest {
    @Test public void distinguishesUnknownOldBinaryModeAndPendingConfiguration() {
        assertTrue(LoadedState.describe(false,0,321,0,4,false,0,5,false,false).contains("暂未获取"));
        assertTrue(LoadedState.describe(true,320,321,4,4,true,5,5,false,false).contains("其他版本"));
        assertTrue(LoadedState.describe(true,321,321,3,4,true,5,5,false,false).contains("切换到 HyperOS 4"));
        assertTrue(LoadedState.describe(true,321,321,4,4,false,5,5,false,false).contains("核心功能"));
        assertTrue(LoadedState.describe(true,321,321,4,4,true,4,5,true,true).contains("等待系统界面读取"));
    }
    @Test public void readinessUsesActualModeAndCapabilities() {
        assertTrue(LoadedState.describe(true,321,321,4,4,true,5,5,false,false).contains("显示策略"));
        assertTrue(LoadedState.describe(true,321,321,4,4,true,5,5,true,false).contains("系统提示"));
        assertEquals("已加载 HyperOS 3 · 配置已读取", LoadedState.describe(true,321,321,3,3,true,5,5,true,false));
        assertEquals("已加载 HyperOS 4 · 配置已读取", LoadedState.describe(true,321,321,4,4,true,5,5,true,true));
    }
}
