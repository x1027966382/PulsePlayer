package com.pulse.player.data

/**
 * 首页条目列表的过滤 + 排序（从 MainActivity.applyEntries 原样移出，可单测）。
 *
 * 排序键与 MainActivity 的 SORT_* 常量对应：0=名称 / 1=时间 / 2=大小。
 * 文件夹永远排在文件前面；[pinnedUri]（「全部视频」虚拟文件夹）永远置顶且不参与排序。
 *
 * 注意：名称排序的升/降方向与时间、大小相反（ascending=true 时名称是 Z->A），
 * 这是拆分前的既有行为，本次原样保留；是否修正需真机确认后再单独改。
 */
object EntryListLogic {

    const val SORT_NAME = 0
    const val SORT_TIME = 1
    const val SORT_SIZE = 2

    fun filterAndSort(
        base: List<MediaEntry>,
        query: String,
        sortMode: Int,
        ascending: Boolean,
        pinnedUri: String
    ): List<MediaEntry> {
        val filtered = if (query.isBlank()) base
        else base.filter {
            it.name.contains(query, ignoreCase = true) ||
                it.folder.contains(query, ignoreCase = true)
        }

        val pinned = filtered.filter { it.uri == pinnedUri }
        val rest = filtered.filterNot { it.uri == pinnedUri }
        val sorted = when (sortMode) {
            SORT_TIME -> rest.sortedWith(
                if (ascending) {
                    compareByDescending<MediaEntry> { it.isDirectory }.thenBy { it.modified }
                } else {
                    compareByDescending<MediaEntry> { it.isDirectory }.thenByDescending { it.modified }
                }
            )
            SORT_SIZE -> rest.sortedWith(
                if (ascending) {
                    compareByDescending<MediaEntry> { it.isDirectory }.thenBy { it.size }
                } else {
                    compareByDescending<MediaEntry> { it.isDirectory }.thenByDescending { it.size }
                }
            )
            else -> rest.sortedWith(
                if (ascending) {
                    compareByDescending<MediaEntry> { it.isDirectory }
                        .thenByDescending { it.name.lowercase() }
                } else {
                    compareByDescending<MediaEntry> { it.isDirectory }
                        .thenBy { it.name.lowercase() }
                }
            )
        }
        return pinned + sorted
    }
}
