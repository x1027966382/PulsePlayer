package com.pulse.player.data

import android.content.Context
import com.pulse.player.util.TextFormat
import java.net.URLEncoder

/** 最近播放的一条记录 */
data class RecentItem(
    val uri: String,
    val title: String,
    val serverId: String?,
    val position: Long,
    val duration: Long,
    val updatedAt: Long
) {
    val progress: Float
        get() = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
}

/**
 * 播放记录：断点位置 + 最近播放列表。
 *
 * 位置按 URI 单独存（任意文件都能续播），最近列表只留 [MAX_RECENTS] 条，
 * 整体序列化成一个字符串，避免定义一个数据库。
 */
class PlaybackStore(context: Context) {

    private val sp = context.applicationContext
        .getSharedPreferences("pulse_playback", Context.MODE_PRIVATE)

    fun saveProgress(uri: String, title: String, serverId: String?, position: Long, duration: Long) {
        if (uri.isBlank() || position <= 0) return
        // 快播完的不记进度，否则下次进来直接跳结尾
        val finished = duration > 0 && position >= duration - FINISH_GUARD_MS
        // 播放中每 5 秒存一次：位置+最近列表合并成一次 edit/apply，
        // SharedPreferences 每次 apply 都整文件重写，两次写是纯浪费
        val editor = sp.edit()
            .putLong(keyPosition(uri), if (finished) 0L else position)
            .putLong(keyDuration(uri), duration)
        if (!finished) {
            val item = RecentItem(uri, title, serverId, position, duration, System.currentTimeMillis())
            val list = (listOf(item) + recents().filterNot { it.uri == uri }).take(MAX_RECENTS)
            val raw = list.joinToString("\n") { encode(it) }
            editor.putString(KEY_RECENTS, raw)
            cacheRecents(raw, list)
        }
        editor.apply()
    }

    fun positionOf(uri: String): Long = sp.getLong(keyPosition(uri), 0L)

    fun clearAll() {
        synchronized(cacheLock) {
            cachedRaw = null
            cachedList = emptyList()
        }
        sp.edit().clear().apply()
    }

    fun recents(): List<RecentItem> {
        val raw = sp.getString(KEY_RECENTS, null) ?: return emptyList()
        // 解析缓存：raw 没变就不重复 split/URL 解码。多个 PlaybackStore 实例
        // 共用 companion 缓存并以 raw 为键，别的实例写过也能靠 raw 变化失效
        synchronized(cacheLock) {
            if (cachedRaw == raw) return cachedList
        }
        val list = raw.lineSequence()
            .mapNotNull { decode(it) }
            .sortedByDescending { it.updatedAt }
            .toList()
        cacheRecents(raw, list)
        return list
    }

    private fun cacheRecents(raw: String, list: List<RecentItem>) {
        synchronized(cacheLock) {
            cachedRaw = raw
            cachedList = list
        }
    }

    fun removeRecent(uri: String) {
        val kept = recents().filterNot { it.uri == uri }
        val raw = kept.joinToString("\n") { encode(it) }
        cacheRecents(raw, kept)
        sp.edit().putString(KEY_RECENTS, raw).apply()
    }

    private fun encode(item: RecentItem): String = listOf(
        item.updatedAt.toString(),
        enc(item.uri),
        enc(item.title),
        enc(item.serverId.orEmpty()),
        item.position.toString(),
        item.duration.toString()
    ).joinToString("|")

    private fun decode(line: String): RecentItem? {
        val parts = line.split("|")
        if (parts.size < 6) return null
        return runCatching {
            RecentItem(
                uri = dec(parts[1]),
                title = dec(parts[2]),
                serverId = dec(parts[3]).ifBlank { null },
                position = parts[4].toLong(),
                duration = parts[5].toLong(),
                updatedAt = parts[0].toLong()
            )
        }.getOrNull()
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
    private fun dec(value: String): String = TextFormat.urlDecodeOrSelf(value)

    private fun keyPosition(uri: String) = "pos:$uri"
    private fun keyDuration(uri: String) = "dur:$uri"

    companion object {
        private val cacheLock = Any()
        private var cachedRaw: String? = null
        private var cachedList: List<RecentItem> = emptyList()
        private const val KEY_RECENTS = "recents"
        private const val MAX_RECENTS = 20

        /** 距结尾不到 30 秒算看完，不再续播 */
        private const val FINISH_GUARD_MS = 30_000L
    }
}
