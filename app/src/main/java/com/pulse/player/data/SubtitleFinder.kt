package com.pulse.player.data

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import com.pulse.player.net.SmbClient
import com.pulse.player.net.WebDavClient
import com.pulse.player.playback.SchemeDispatchDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * 同目录同名字幕查找：本地查 MediaStore/父目录，SMB/WebDAV 列父目录
 * （列目录时带上字幕文件，见 SmbClient/WebDavClient 的 includeSubtitles），
 * 再用 [SubtitleMatch] 按主名+语言后缀挑一份。找不到/出错都返回 null，
 * 播放不受影响，用户仍可手动选字幕。
 *
 * 日志只记字幕文件名，不记完整 URI（避免把服务器路径/凭据形态带进日志）。
 */
object SubtitleFinder {

    suspend fun find(
        context: Context,
        server: ServerConfig?,
        videoUri: String,
        videoTitle: String
    ): SubtitleCandidate? {
        val scheme = Uri.parse(videoUri).scheme?.lowercase().orEmpty()
        val candidates = runCatching {
            when (scheme) {
                "content", "file" ->
                    LocalVideoRepository.findSiblingSubtitles(context, videoUri, videoTitle)
                "smb" -> {
                    if (server == null) emptyList()
                    else {
                        val parent = smbParentPath(videoUri)
                        if (parent == null) emptyList()
                        else SmbClient.list(server, parent, includeSubtitles = true)
                            .filter { !it.isDirectory }
                            .map { SubtitleCandidate(it.name, it.uri) }
                    }
                }
                "http", "https" -> {
                    if (server == null) emptyList()
                    else {
                        val clean = videoUri.substringBefore('?').substringBefore('#')
                        val parent = clean.substringBeforeLast('/', "") + "/"
                        WebDavClient(server).list(parent, includeSubtitles = true)
                            .filter { !it.isDirectory }
                            .map { SubtitleCandidate(it.name, it.uri) }
                    }
                }
                else -> emptyList()
            }
        }.onFailure {
            DebugLog.log("SUB", "同目录字幕查找失败（${it.javaClass.simpleName}），跳过自动加载")
        }.getOrDefault(emptyList())

        val uriName = videoUri.substringBefore('?').substringBefore('#')
            .substringAfterLast('/')
            .let { percentDecode(it) }
        val picked = SubtitleMatch.pick(listOf(videoTitle, uriName), candidates)
        if (picked != null) DebugLog.log("SUB", "同名字幕自动加载：${picked.name}")
        return picked
    }

    /**
     * 把网络字幕下载到缓存文件（软解页 mpv 用：mpv 的 pulse:// 协议只绑了
     * 主媒体一条流，smb/http 带认证的字幕它自己打不开，先落本地文件再 sub-add）。
     * content/file 字幕 mpv 能直接开，调用方不用走这里。
     */
    @UnstableApi
    suspend fun downloadToCache(
        context: Context,
        server: ServerConfig?,
        candidate: SubtitleCandidate
    ): String? = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "subtitles").apply { mkdirs() }
            val safeName = candidate.name.replace('/', '_').replace('\\', '_')
            val out = File(dir, "${candidate.uri.hashCode()}-$safeName")
            if (out.isFile && out.length() > 0) return@runCatching out.absolutePath
            val source = SchemeDispatchDataSource.factory(context, server).createDataSource()
            try {
                source.open(DataSpec(Uri.parse(candidate.uri)))
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                FileOutputStream(out).use { stream ->
                    while (true) {
                        val read = source.read(buffer, 0, buffer.size)
                        if (read < 0) break
                        total += read
                        if (total > MAX_SUBTITLE_BYTES) {
                            throw IllegalStateException("字幕文件过大")
                        }
                        stream.write(buffer, 0, read)
                    }
                }
            } finally {
                runCatching { source.close() }
            }
            if (out.length() > 0) out.absolutePath else null
        }.onFailure {
            DebugLog.log("SUB", "字幕下载到缓存失败：${candidate.name}（${it.javaClass.simpleName}）")
        }.getOrNull()
    }

    /** smb://host/share/dir/movie.mkv → share/dir/（列目录用的相对路径形态） */
    private fun smbParentPath(videoUri: String): String? {
        val withoutScheme = videoUri.substringAfter("://", "")
        val path = withoutScheme.substringAfter('/', "")
        if (path.isBlank() || !path.contains('/')) return null
        val parent = path.substringBeforeLast('/') + "/"
        return percentDecode(parent)
    }

    /** 只解 %XX，不把 + 当空格（文件名里的 + 是真加号） */
    private fun percentDecode(value: String): String {
        if (!value.contains('%')) return value
        val bytes = mutableListOf<Byte>()
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '%' && i + 2 < value.length) {
                val hex = value.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null) {
                    bytes += hex.toByte()
                    i += 3
                    continue
                }
            }
            c.toString().toByteArray(Charsets.UTF_8).forEach { bytes += it }
            i++
        }
        return runCatching {
            String(bytes.toByteArray(), Charsets.UTF_8)
        }.getOrDefault(value)
    }

    private const val MAX_SUBTITLE_BYTES = 8L * 1024 * 1024
}
