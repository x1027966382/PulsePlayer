package com.pulse.player.data

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackIndexLogicTest {

    @Test fun touchMovesToFrontAndEvictsOldest() {
        val (kept, evicted) = PlaybackIndexLogic.touch(listOf("a", "b", "c"), "b", 3)
        assertEquals(listOf("b", "a", "c"), kept)
        assertEquals(emptyList<String>(), evicted)

        val (kept2, evicted2) = PlaybackIndexLogic.touch(listOf("a", "b", "c"), "d", 3)
        assertEquals(listOf("d", "a", "b"), kept2)
        assertEquals(listOf("c"), evicted2)
    }

    @Test fun touchFromEmpty() {
        val (kept, evicted) = PlaybackIndexLogic.touch(emptyList(), "x", 300)
        assertEquals(listOf("x"), kept)
        assertEquals(emptyList<String>(), evicted)
    }

    @Test fun seedPutsRecentsFirstAndDedupes() {
        val seeded = PlaybackIndexLogic.seed(
            existing = listOf("old1", "recent2", "old2", "recent1"),
            recentFirst = listOf("recent1", "recent2", "gone")
        )
        assertEquals(listOf("recent1", "recent2", "old1", "old2"), seeded)
    }
}
