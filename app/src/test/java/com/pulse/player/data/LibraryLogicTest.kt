package com.pulse.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryLogicTest {

    @Test fun favoriteRoundTrip() {
        val item = FavoriteItem(
            uri = "smb://nas/share/电影 一.mkv",
            title = "电影 | 一.mkv",
            serverId = "srv1",
            size = 123L,
            duration = 456L,
            addedAt = 789L
        )
        assertEquals(item, LibraryLogic.decodeFavorite(LibraryLogic.encodeFavorite(item)))
        assertNull(LibraryLogic.decodeFavorite("bad-line"))
    }

    @Test fun watchedTouchAndTrim() {
        var list = listOf("a", "b", "c")
        list = LibraryLogic.touchWatched(list, "b", watched = true, max = 3)
        assertEquals(listOf("b", "a", "c"), list)
        list = LibraryLogic.touchWatched(list, "d", watched = true, max = 3)
        assertEquals(listOf("d", "b", "a"), list)
        list = LibraryLogic.touchWatched(list, "b", watched = false, max = 3)
        assertEquals(listOf("d", "a"), list)
    }

    @Test fun watchedRoundTrip() {
        val uris = listOf("content://media/1", "http://nas/电影.mkv")
        assertEquals(uris, LibraryLogic.decodeWatched(LibraryLogic.encodeWatched(uris)))
    }
}
