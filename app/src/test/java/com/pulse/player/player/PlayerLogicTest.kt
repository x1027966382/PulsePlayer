package com.pulse.player.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerLogicTest {
    private val options = floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    @Test fun normalizeSpeed() {
        assertEquals(1.5f, PlayerLogic.normalizeSpeed(1.5f, options, 1.0f))
        assertEquals(1.0f, PlayerLogic.normalizeSpeed(1.33f, options, 1.0f))
        assertEquals(1.0f, PlayerLogic.normalizeSpeed(0f, options, 1.0f))
    }

    @Test fun sleepMinutes() {
        assertEquals(15, PlayerLogic.sleepMinutes(1))
        assertEquals(90, PlayerLogic.sleepMinutes(5))
        assertNull(PlayerLogic.sleepMinutes(0))
        assertNull(PlayerLogic.sleepMinutes(6))
        assertNull(PlayerLogic.sleepMinutes(99))
    }

    @Test fun playlistFallbackSingle() {
        val p = PlayerLogic.normalizePlaylist(null, null, null, 3, "u1", "t1", "s1")
        assertEquals(listOf("u1"), p.uris)
        assertEquals(listOf("t1"), p.titles)
        assertEquals(listOf("s1"), p.servers)
        assertEquals(0, p.index)

        val empty = PlayerLogic.normalizePlaylist(emptyList(), null, null, 0, "u1", "t1", null)
        assertEquals(listOf(""), empty.servers)
    }

    @Test fun playlistPadsAndClamps() {
        val p = PlayerLogic.normalizePlaylist(
            uris = listOf("a", "b", "c"),
            titles = listOf("A"),
            servers = null,
            index = 99,
            fallbackUri = "x", fallbackTitle = "x", fallbackServer = null
        )
        assertEquals(listOf("A", "未命名", "未命名"), p.titles)
        assertEquals(listOf("", "", ""), p.servers)
        assertEquals(2, p.index)

        val neg = PlayerLogic.normalizePlaylist(
            listOf("a", "b"), listOf("A", "B", "extra"), listOf("s"), -5, "x", "x", null
        )
        assertEquals(0, neg.index)
        // 标题比 uri 长时原样保留（与拆分前一致）
        assertEquals(3, neg.titles.size)
        assertEquals(listOf("s", ""), neg.servers)
    }
}
