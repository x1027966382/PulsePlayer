package com.pulse.player.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerFormatTest {
    @Test fun time() {
        assertEquals("0:00", PlayerFormat.formatTime(0))
        assertEquals("1:05", PlayerFormat.formatTime(65_000))
        assertEquals("1:02:03", PlayerFormat.formatTime(3_723_000))
    }
    @Test fun speedAndLabels() {
        assertEquals("2x", PlayerFormat.formatSpeed(2f))
        assertEquals("1.5x", PlayerFormat.formatSpeed(1.5f))
        assertEquals("MKV / WebM", PlayerFormat.containerLabel("video/x-matroska"))
        assertEquals("5.1 声道", PlayerFormat.channelLabel(6))
        assertEquals("2.50 Mbps", PlayerFormat.bitrateLabel(2_500_000))
        assertEquals("800 kbps", PlayerFormat.bitrateLabel(800_000))
    }
}
