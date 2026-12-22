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
    @Test fun `unknown size defaults 16-9`() {
        assertEquals(607, AdaptiveLayoutLogic.videoAreaHeight(1080, 2400, 0, 0, true, true, 720))
    }
}
