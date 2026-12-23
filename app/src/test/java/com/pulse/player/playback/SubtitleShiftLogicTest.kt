package com.pulse.player.playback

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Test

class SubtitleShiftLogicTest {

    @Test fun shiftsAllEvents() {
        val segments = SubtitleShiftLogic.segments(listOf(1_000_000L, 3_000_000L, 5_000_000L), 500_000L)
        assertEquals(
            listOf(
                Triple(1_000_000L, 1_500_000L, 2_000_000L),
                Triple(3_000_000L, 3_500_000L, 2_000_000L),
                Triple(5_000_000L, 5_500_000L, C.TIME_UNSET)
            ),
            segments
        )
    }

    @Test fun negativeDelayClampsAtZero() {
        val segments = SubtitleShiftLogic.segments(listOf(200_000L, 2_000_000L), -500_000L)
        assertEquals(Triple(200_000L, 0L, 1_800_000L), segments[0])
        assertEquals(1_500_000L, segments[1].second)
    }

    @Test fun dedupsAndDropsNegative() {
        val segments = SubtitleShiftLogic.segments(listOf(-1L, 2_000_000L, 2_000_000L, 1_000_000L), 0L)
        assertEquals(listOf(1_000_000L, 2_000_000L), segments.map { it.first })
        assertEquals(emptyList<Triple<Long, Long, Long>>(), SubtitleShiftLogic.segments(emptyList(), 100L))
    }
}
