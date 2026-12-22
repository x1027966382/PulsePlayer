package com.pulse.player.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbLogicTest {

    @Test
    fun `纯黑帧判黑`() {
        assertTrue(ThumbLogic.isNearBlack(IntArray(144) { 0xFF000000.toInt() }))
    }

    @Test
    fun `正常画面不判黑`() {
        assertFalse(ThumbLogic.isNearBlack(IntArray(144) { 0xFF808080.toInt() }))
        assertFalse(ThumbLogic.isNearBlack(intArrayOf()))
    }

    @Test
    fun `编号两位数`() {
        assertEquals("01", ThumbLogic.indexLabel(0))
        assertEquals("09", ThumbLogic.indexLabel(8))
        assertEquals("100", ThumbLogic.indexLabel(99))
    }
}
