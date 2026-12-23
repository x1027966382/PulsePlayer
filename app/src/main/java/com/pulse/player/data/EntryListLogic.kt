package com.pulse.player.data

/**
 * 首页条目列表的过滤 + 排序（从 MainActivity.applyEntries 原样移出，可单测）。
 *
 * 排序键与 MainActivity 的 SORT_* 常量对应：0=名称 / 1=时间 / 2=大小。
 * 文件夹永远排在文件前面；[pinnedUri]（「全部视频」虚拟文件夹）永远置顶且不参与排序。
 *
 * 名称升/降与时间、大小一致：ascending=true 为 A->Z / 旧->新 / 小->大。
 * （旧版名称方向是反的，SettingsStore 迁移时会翻转已存偏好保持观感不变。）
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

        // 一次 partition 代替两次 filter 遍历
        val (pinned, rest) = filtered.partition { it.uri == pinnedUri }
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
            else -> {
                // lowercase 只算一次：写在 comparator 里每次比较都分配新字符串，
                // 大库排序是 O(n log n) 次分配。装饰-排序-去装饰，顺序与原来一致（稳定排序）
                val keyed = rest.map { it to it.name.lowercase() }
                val cmp = if (ascending) {
                    compareByDescending<Pair<MediaEntry, String>> { it.first.isDirectory }
                        .thenBy { it.second }
                } else {
                    compareByDescending<Pair<MediaEntry, String>> { it.first.isDirectory }
                        .thenByDescending { it.second }
                }
                keyed.sortedWith(cmp).map { it.first }
            }
        }
        return pinned + sorted
    }

    /**
     * 名称方向修正的偏好迁移：旧版名称升/降是反的，当前正按名称排序时
     * 翻转已存 ascending，修正后看到的顺序与修正前一致（防观感突变）；
     * 当前按时间/大小排序时方向本来就对，不翻（之后切到名称即新语义）。
     */
    fun migratedAscending(sortMode: Int, ascending: Boolean): Boolean =
        if (sortMode == SORT_NAME) !ascending else ascending
}
