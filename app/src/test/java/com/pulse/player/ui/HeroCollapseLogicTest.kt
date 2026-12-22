package com.pulse.player.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class HeroCollapseLogicTest {
    @Test fun `position only slow and fast same`() {
        // 同一位置比例恒定，与到达该位置的速度无关
        assertEquals(1f, HeroCollapseLogic.fraction(0, 600), 0.001f)
        assertEquals(0.5f, HeroCollapseLogic.fraction(300, 600), 0.001f)
        assertEquals(0f, HeroCollapseLogic.fraction(600, 600), 0.001f)
        assertEquals(0f, HeroCollapseLogic.fraction(5000, 600), 0.001f)
        // 慢滑逐像素回顶：比例单调恢复，顶部必全展开
        var prev = 0f
        for (offset in (600 downTo 0 step 7) + 0) {
            val f = HeroCollapseLogic.fraction(offset, 600)
            assertEquals(true, f >= prev)
            prev = f
        }
        assertEquals(1f, prev, 0.001f)
    }
    @Test fun `height and alpha sync`() {
        assertEquals(1000, HeroCollapseLogic.heightFor(1000, 1f))
        assertEquals(500, HeroCollapseLogic.heightFor(1000, 0.5f))
        assertEquals(0, HeroCollapseLogic.heightFor(1000, 0f))
        assertEquals(600, HeroCollapseLogic.collapseDistance(1000))
    }
}
