package com.pulse.player.data

import org.junit.Assert.assertEquals
import org.junit.Test

class EntryListLogicTest {
    private fun entry(
        name: String, dir: Boolean = false, size: Long = 0,
        modified: Long = 0, folder: String = ""
    ) = MediaEntry(name, "uri://$name", dir, size = size, modified = modified, folder = folder)

    private val pinnedUri = MediaEntry.LOCAL_FOLDER_PREFIX + "__all__"

    @Test fun filterByNameAndFolder() {
        val base = listOf(entry("Alpha.mkv"), entry("beta.mp4", folder = "Movies"))
        assertEquals(listOf("Alpha.mkv"),
            EntryListLogic.filterAndSort(base, "alp", 0, false, pinnedUri).map { it.name })
        assertEquals(listOf("beta.mp4"),
            EntryListLogic.filterAndSort(base, "movies", 0, false, pinnedUri).map { it.name })
        assertEquals(2, EntryListLogic.filterAndSort(base, "  ", 0, false, pinnedUri).size)
    }

    @Test fun pinnedFirstAndFoldersBeforeFiles() {
        val pinned = MediaEntry.localFolder("全部视频", "__all__", 3, 0, 0)
        val base = listOf(entry("a.mkv", modified = 100), entry("Dir", dir = true), pinned)
        val sorted = EntryListLogic.filterAndSort(base, "", EntryListLogic.SORT_TIME, false, pinnedUri)
        assertEquals(listOf("全部视频", "Dir", "a.mkv"), sorted.map { it.name })
    }

    @Test fun sortTimeAndSize() {
        val base = listOf(
            entry("old-big", size = 900, modified = 10),
            entry("new-small", size = 100, modified = 99)
        )
        // descending（ascending=false）：最新 / 最大在前
        assertEquals(listOf("new-small", "old-big"),
            EntryListLogic.filterAndSort(base, "", EntryListLogic.SORT_TIME, false, pinnedUri).map { it.name })
        assertEquals(listOf("old-big", "new-small"),
            EntryListLogic.filterAndSort(base, "", EntryListLogic.SORT_TIME, true, pinnedUri).map { it.name })
        assertEquals(listOf("old-big", "new-small"),
            EntryListLogic.filterAndSort(base, "", EntryListLogic.SORT_SIZE, false, pinnedUri).map { it.name })
    }

    @Test fun sortNameDirectionConsistentWithTimeAndSize() {
        // 修正后：名称升序 A->Z、降序 Z->A，与时间/大小的升降语义一致
        val base = listOf(entry("b.mkv"), entry("A.mkv"))
        assertEquals(listOf("A.mkv", "b.mkv"),
            EntryListLogic.filterAndSort(base, "", EntryListLogic.SORT_NAME, true, pinnedUri).map { it.name })
        assertEquals(listOf("b.mkv", "A.mkv"),
            EntryListLogic.filterAndSort(base, "", EntryListLogic.SORT_NAME, false, pinnedUri).map { it.name })
    }

    @Test fun migratedAscendingFlipsOnlyForNameSort() {
        // 旧版名称方向反了：当前按名称排序时翻转偏好，看到的顺序不变；
        // 按时间/大小排序时方向本来就对，不翻
        assertEquals(true, EntryListLogic.migratedAscending(EntryListLogic.SORT_NAME, false))
        assertEquals(false, EntryListLogic.migratedAscending(EntryListLogic.SORT_NAME, true))
        assertEquals(false, EntryListLogic.migratedAscending(EntryListLogic.SORT_TIME, false))
        assertEquals(true, EntryListLogic.migratedAscending(EntryListLogic.SORT_SIZE, true))
    }
}
