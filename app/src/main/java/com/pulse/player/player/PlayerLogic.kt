package com.pulse.player.player

import kotlin.math.abs

/**
 * 播放页里不依赖 View / 播放器的纯决策逻辑（从 PlayerActivity 原样移出，可单测）。
 * 面板、对话框、投屏等强耦合部分仍留在 Activity，拆分路线见提交说明。
 */
object PlayerLogic {

    /** 倍速只接受面板里有的档位，其它（旧版本存的值等）回退默认档。 */
    fun normalizeSpeed(value: Float, options: FloatArray, default: Float): Float {
        if (options.any { abs(it - value) < 0.001f }) return value
        return default
    }

    /**
     * 睡眠定时对话框下标 -> 分钟数。
     * 0=关闭、6=播完当前集由调用方单独处理，这里返回 null 表示「不是定时档」。
     */
    fun sleepMinutes(which: Int): Int? = when (which) {
        1 -> 15
        2 -> 30
        3 -> 45
        4 -> 60
        5 -> 90
        else -> null
    }

    /** 归一化后的播放列表：三组列表等长（标题/服务器补齐），下标已钳制。 */
    data class Playlist(
        val uris: List<String>,
        val titles: List<String>,
        val servers: List<String>,
        val index: Int
    )

    /**
     * 把 Intent 带进来的三组列表对齐：没有列表时退化成单集；
     * 标题缺的补「未命名」，服务器缺的补空串（= 本地）。
     */
    fun normalizePlaylist(
        uris: List<String>?,
        titles: List<String>?,
        servers: List<String>?,
        index: Int,
        fallbackUri: String,
        fallbackTitle: String,
        fallbackServer: String?
    ): Playlist {
        if (uris.isNullOrEmpty()) {
            return Playlist(
                uris = listOf(fallbackUri),
                titles = listOf(fallbackTitle),
                servers = listOf(fallbackServer.orEmpty()),
                index = 0
            )
        }
        val paddedTitles = titles.orEmpty().toMutableList()
        while (paddedTitles.size < uris.size) paddedTitles.add("未命名")
        val paddedServers = servers.orEmpty().toMutableList()
        while (paddedServers.size < uris.size) paddedServers.add("")
        return Playlist(
            uris = uris.toList(),
            titles = paddedTitles,
            servers = paddedServers,
            index = index.coerceIn(0, uris.lastIndex)
        )
    }
}
