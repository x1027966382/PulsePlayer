package com.pulse.player.player

import org.junit.Assert.assertEquals
import org.junit.Test

class AdaptiveLayoutLogicTest {
    // 竖屏全屏盒 1080x2400：控制区浮层，不再预留高度压小视频区
    @Test fun `portrait fullscreen landscape video fills width centered`() {
        val (w, h) = AdaptiveLayoutLogic.fitSize(1080, 2400, 1920, 1080) // 16:9
        assertEquals(1080 to 607, w to h)
        assertEquals(896, AdaptiveLayoutLogic.centerTopMargin(2400, h))
    }
    @Test fun `portrait fullscreen vertical video fills screen`() {
        // 9:16 竖版占满宽、高 1920 居中；9:21 超长竖版占满高
        assertEquals(1080 to 1920, AdaptiveLayoutLogic.fitSize(1080, 2400, 1080, 1920))
        assertEquals(240, AdaptiveLayoutLogic.centerTopMargin(2400, 1920))
        assertEquals(1028 to 2400, AdaptiveLayoutLogic.fitSize(1080, 2400, 1080, 2520))
        assertEquals(0, AdaptiveLayoutLogic.centerTopMargin(2400, 2400))
    }
    @Test fun `fitSize all aspect ratios fullscreen box`() {
        assertEquals(1080 to 810, AdaptiveLayoutLogic.fitSize(1080, 2400, 1440, 1080)) // 4:3
        assertEquals(1080 to 462, AdaptiveLayoutLogic.fitSize(1080, 2400, 2560, 1097)) // 超宽 21:9
        assertEquals(1080 to 607, AdaptiveLayoutLogic.fitSize(1080, 2400, 0, 0)) // 未知按 16:9
    }
    @Test fun `landscape fullscreen unchanged`() {
        assertEquals(1920 to 1080, AdaptiveLayoutLogic.fitSize(2400, 1080, 1920, 1080))
        assertEquals(0, AdaptiveLayoutLogic.centerTopMargin(1080, 1080))
    }
}
