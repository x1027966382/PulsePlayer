package com.pulse.player.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveLayoutLogicTest {
    @Test fun `portrait 16-9 fits width`() {
        assertEquals(607, AdaptiveLayoutLogic.videoAreaHeight(1080, 2400, 1920, 1080, true, true, 720))
    }
    @Test fun `portrait vertical video capped not cropped`() {
        assertEquals(1680, AdaptiveLayoutLogic.videoAreaHeight(1080, 2400, 1080, 1920, true, true, 720))
    }
    @Test fun `landscape and zoom are fullscreen`() {
        assertEquals(-1, AdaptiveLayoutLogic.videoAreaHeight(2400, 1080, 1920, 1080, false, true, 720))
        assertEquals(-1, AdaptiveLayoutLogic.videoAreaHeight(1080, 2400, 1920, 1080, true, false, 720))
        assertTrue(AdaptiveLayoutLogic.controlsBelowVideo(true, true))
        assertFalse(AdaptiveLayoutLogic.controlsBelowVideo(false, true))
    }
    @Test fun `fitSize all aspect ratios portrait box`() {
        // 竖屏可用区 1080x1770
        assertEquals(1080 to 607, AdaptiveLayoutLogic.fitSize(1080, 1770, 1920, 1080)) // 16:9 占满宽
        assertEquals(1080 to 810, AdaptiveLayoutLogic.fitSize(1080, 1770, 1440, 1080)) // 4:3
        assertEquals(995 to 1770, AdaptiveLayoutLogic.fitSize(1080, 1770, 1080, 1920)) // 竖版占满高
        assertEquals(1080 to 462, AdaptiveLayoutLogic.fitSize(1080, 1770, 2560, 1097)) // 超宽 21:9
        assertEquals(1080 to 607, AdaptiveLayoutLogic.fitSize(1080, 1770, 0, 0)) // 未知按 16:9
    }
    @Test fun `unknown size defaults 16-9`() {
        assertEquals(607, AdaptiveLayoutLogic.videoAreaHeight(1080, 2400, 0, 0, true, true, 720))
    }
}
