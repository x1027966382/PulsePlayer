package com.pulse.player.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class HeroCollapseLogicTest {
    @Test fun `recent shows at both roots not in folders`() {
        // 本地根、网络根（服务器列表）都显示，切标签不留空位
        assertEquals(true, HeroCollapseLogic.shouldShowRecent(true, false, false))
        // 进本地文件夹 / 服务器目录隐藏
        assertEquals(false, HeroCollapseLogic.shouldShowRecent(true, true, false))
        assertEquals(false, HeroCollapseLogic.shouldShowRecent(true, false, true))
        // 无记录不显示（不占空位）
        assertEquals(false, HeroCollapseLogic.shouldShowRecent(false, false, false))
    }
}
