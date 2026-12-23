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

/** 收藏的一条：带标题/服务器/大小，收藏页不用再回原目录就能列出来播 */
data class FavoriteItem(
    val uri: String,
    val title: String,
    val serverId: String?,
    val size: Long = 0L,
    val duration: Long = 0L,
    val addedAt: Long = 0L
)

/** 每文件记忆的键：倍速 / 音轨 / 字幕（主播放页描述符）/ 软解页轨 id */
object FilePrefKeys {
    const val SPEED = "speed"
    const val AUDIO = "audio"
    const val SUBTITLE = "subtitle"
    const val MPV_AUDIO = "mpv_audio"
    const val MPV_SUBTITLE = "mpv_subtitle"
    val ALL = listOf(SPEED, AUDIO, SUBTITLE, MPV_AUDIO, MPV_SUBTITLE)
}

/**
 * 播放记录：断点位置 + 最近播放列表 + 每文件记忆（倍速/音轨/字幕）+
 * 收藏 / 已看标记。
 *
 * 位置按 URI 单独存（任意文件都能续播），最近列表只留 [MAX_RECENTS] 条，
 * 断点位置与每文件记忆各只留最近 [MAX_POSITIONS] 个文件（LRU 淘汰，
 * 索引串维护新旧顺序），收藏/已看各有上限，
 * 避免键随播放过的视频无限累积把 SharedPreferences 撑大。
 * 整体序列化成字符串，避免定义一个数据库。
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
        // 断点 LRU：当前 uri 提到队首，超上限的旧条目连同 pos:/dur: 一起删。
        // 播放中每 5 秒存一次，同一视频已在队首时不重写索引串
        val index = positionIndex()
        // 索引还没落盘（旧数据首次建索引）时即使 uri 已在队首也要写一次，
        // 否则超上限的旧条目永远等不到淘汰
        if (sp.getString(KEY_POS_INDEX, null) == null || index.firstOrNull() != uri) {
            val (kept, evicted) = PlaybackIndexLogic.touch(index, uri, MAX_POSITIONS)
            editor.putString(KEY_POS_INDEX, kept.joinToString("\n") { enc(it) })
            evicted.forEach { editor.remove(keyPosition(it)).remove(keyDuration(it)) }
        }
        if (!finished) {
            val item = RecentItem(uri, title, serverId, position, duration, System.currentTimeMillis())
            val list = (listOf(item) + recents().filterNot { it.uri == uri }).take(MAX_RECENTS)
            val raw = list.joinToString("\n") { encode(it) }
            editor.putString(KEY_RECENTS, raw)
            cacheRecents(raw, list)
        } else {
            // 播到结尾附近 = 已看（与断点清除同一判定）；手动标记可再改回未看
            editor.putString(KEY_WATCHED, LibraryLogic.encodeWatched(
                LibraryLogic.touchWatched(watchedUrisOrdered(), uri, true, MAX_WATCHED)
            ))
        }
        editor.apply()
    }

    // ------------------------------------------------------------ 每文件记忆

    fun filePref(uri: String, key: String): String? =
        sp.getString(keyPref(uri, key), null)?.takeIf { it.isNotBlank() }

    /** 写一条每文件记忆；value 为 null 表示清除该项（退回全局默认/自动） */
    fun setFilePref(uri: String, key: String, value: String?) {
        if (uri.isBlank()) return
        val editor = sp.edit()
        if (value.isNullOrBlank()) editor.remove(keyPref(uri, key))
        else editor.putString(keyPref(uri, key), value)
        // 与断点同样的 LRU：记忆只留最近 MAX_POSITIONS 个文件
        val index = prefIndex()
        if (sp.getString(KEY_PREF_INDEX, null) == null || index.firstOrNull() != uri) {
            val (kept, evicted) = PlaybackIndexLogic.touch(index, uri, MAX_POSITIONS)
            editor.putString(KEY_PREF_INDEX, kept.joinToString("\n") { enc(it) })
            evicted.forEach { old ->
                FilePrefKeys.ALL.forEach { editor.remove(keyPref(old, it)) }
            }
        }
        editor.apply()
    }

    fun prefSpeed(uri: String): Float? =
        filePref(uri, FilePrefKeys.SPEED)?.toFloatOrNull()?.takeIf { it > 0f }

    fun setPrefSpeed(uri: String, speed: Float) =
        setFilePref(uri, FilePrefKeys.SPEED, speed.toString())

    private fun prefIndex(): List<String> {
        sp.getString(KEY_PREF_INDEX, null)?.let { raw ->
            return raw.lineSequence().filter { it.isNotBlank() }.map { dec(it) }.toList()
        }
        return sp.all.keys
            .filter { it.startsWith("pref:") }
            .map { it.removePrefix("pref:").substringAfter(':', "") }
            .filter { it.isNotBlank() }
            .distinct()
    }

    // ------------------------------------------------------------ 收藏 / 已看

    fun favorites(): List<FavoriteItem> {
        val raw = sp.getString(KEY_FAVORITES, null) ?: return emptyList()
        return raw.lineSequence().mapNotNull { LibraryLogic.decodeFavorite(it) }.toList()
    }

    fun favoriteUris(): Set<String> = favorites().map { it.uri }.toSet()

    fun isFavorite(uri: String): Boolean = favorites().any { it.uri == uri }

    /** 收藏/取消收藏，返回操作后是否收藏 */
    fun toggleFavorite(item: FavoriteItem): Boolean {
        val current = favorites()
        val nowFavorite = current.none { it.uri == item.uri }
        val next = if (nowFavorite) {
            (listOf(item.copy(addedAt = System.currentTimeMillis())) +
                current.filterNot { it.uri == item.uri }).take(MAX_FAVORITES)
        } else {
            current.filterNot { it.uri == item.uri }
        }
        sp.edit().putString(
            KEY_FAVORITES,
            next.joinToString("\n") { LibraryLogic.encodeFavorite(it) }
        ).apply()
        return nowFavorite
    }

    private fun watchedUrisOrdered(): List<String> {
        val raw = sp.getString(KEY_WATCHED, null) ?: return emptyList()
        return LibraryLogic.decodeWatched(raw)
    }

    fun watchedUris(): Set<String> = watchedUrisOrdered().toSet()

    fun isWatched(uri: String): Boolean = uri in watchedUris()

    fun setWatched(uri: String, watched: Boolean) {
        if (uri.isBlank()) return
        val next = LibraryLogic.touchWatched(watchedUrisOrdered(), uri, watched, MAX_WATCHED)
        sp.edit().putString(KEY_WATCHED, LibraryLogic.encodeWatched(next)).apply()
    }

    fun positionOf(uri: String): Long = sp.getLong(keyPosition(uri), 0L)

    /**
     * 断点索引（新→旧）。旧版本没有索引：首次用时扫描已有 pos: 键建索引，
     * 最近播放的排前面（更可能还要续播），其余顺序任意；超上限的在
     * 下一次 saveProgress 时按 LRU 淘汰。
     */
    private fun positionIndex(): List<String> {
        sp.getString(KEY_POS_INDEX, null)?.let { raw ->
            return raw.lineSequence().filter { it.isNotBlank() }.map { dec(it) }.toList()
        }
        val existing = sp.all.keys
            .filter { it.startsWith("pos:") }
            .map { it.removePrefix("pos:") }
        val recentUris = recents().map { it.uri }
        return PlaybackIndexLogic.seed(existing, recentUris)
    }

    /**
     * 清播放记录：断点 + 最近 + 已看。收藏与每文件记忆（倍速/轨道）
     * 是用户主动留下的，不随「清历史」一起删。
     */
    fun clearAll() {
        synchronized(cacheLock) {
            cachedRaw = null
            cachedList = emptyList()
        }
        val editor = sp.edit()
        sp.all.keys
            .filter {
                it == KEY_RECENTS || it == KEY_POS_INDEX || it == KEY_WATCHED ||
                    it.startsWith("pos:") || it.startsWith("dur:")
            }
            .forEach { editor.remove(it) }
        editor.apply()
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
    private fun keyPref(uri: String, key: String) = "pref:$key:$uri"

    companion object {
        private val cacheLock = Any()
        private var cachedRaw: String? = null
        private var cachedList: List<RecentItem> = emptyList()
        private const val KEY_RECENTS = "recents"
        private const val KEY_POS_INDEX = "pos_index"
        private const val KEY_PREF_INDEX = "pref_index"
        private const val KEY_FAVORITES = "favorites"
        private const val KEY_WATCHED = "watched"
        private const val MAX_RECENTS = 20
        private const val MAX_POSITIONS = 300
        private const val MAX_FAVORITES = 500
        private const val MAX_WATCHED = 1000

        /** 距结尾不到 30 秒算看完，不再续播 */
        private const val FINISH_GUARD_MS = 30_000L
    }
}

/** 断点位置 LRU 索引的纯逻辑（可单测）：索引为新→旧的 uri 列表 */
object PlaybackIndexLogic {

    /** 把 [uri] 提到队首，返回 (保留的索引, 被淘汰的 uri) */
    fun touch(index: List<String>, uri: String, max: Int): Pair<List<String>, List<String>> {
        val merged = listOf(uri) + index.filterNot { it == uri }
        return merged.take(max) to merged.drop(max)
    }

    /** 旧数据建索引：最近播放优先（保持其顺序），其余已有断点跟在后面，去重 */
    fun seed(existing: List<String>, recentFirst: List<String>): List<String> {
        val existingSet = existing.toSet()
        val head = recentFirst.filter { it in existingSet }.distinct()
        val headSet = head.toSet()
        return head + existing.filterNot { it in headSet }
    }
}

/** 收藏 / 已看的序列化纯逻辑（可单测）：一行一条，字段 URL 编码后以 | 分隔 */
object LibraryLogic {

    fun encodeFavorite(item: FavoriteItem): String = listOf(
        item.addedAt.toString(),
        enc(item.uri),
        enc(item.title),
        enc(item.serverId.orEmpty()),
        item.size.toString(),
        item.duration.toString()
    ).joinToString("|")

    fun decodeFavorite(line: String): FavoriteItem? {
        val parts = line.split("|")
        if (parts.size < 6) return null
        return runCatching {
            FavoriteItem(
                uri = dec(parts[1]),
                title = dec(parts[2]),
                serverId = dec(parts[3]).ifBlank { null },
                size = parts[4].toLong(),
                duration = parts[5].toLong(),
                addedAt = parts[0].toLong()
            )
        }.getOrNull()?.takeIf { it.uri.isNotBlank() }
    }

    /** 已看列表新→旧；标记时提到队首并截断，取消标记时移除 */
    fun touchWatched(current: List<String>, uri: String, watched: Boolean, max: Int): List<String> =
        if (watched) (listOf(uri) + current.filterNot { it == uri }).take(max)
        else current.filterNot { it == uri }

    fun encodeWatched(uris: List<String>): String = uris.joinToString("\n") { enc(it) }

    fun decodeWatched(raw: String): List<String> =
        raw.lineSequence().filter { it.isNotBlank() }.map { dec(it) }.distinct().toList()

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
    private fun dec(value: String): String = TextFormat.urlDecodeOrSelf(value)
}
