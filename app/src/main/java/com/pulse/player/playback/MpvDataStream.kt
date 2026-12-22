package com.pulse.player.playback

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import com.pulse.player.data.DebugLog
import com.pulse.player.data.ServerConfig
import dev.jdtech.mpv.MpvStream
import dev.jdtech.mpv.MpvStreamProvider

/**
 * 把现有 SchemeDispatchDataSource（SMB/WebDAV/本地，含认证注入）适配成
 * libmpv 的自定义流协议，软解兜底时 mpv 也能读 NAS 上的文件，不用直连 URL。
 *
 * mpv 在自己的线程里回调 read/seek/size；seek 通过按新位置重开 DataSource 实现
 * （WebDAV 走 Range、SMB 走随机读，和 Media3 路径同一套）。
 */
class MpvDataStreamProvider(
    private val context: Context,
    server: ServerConfig?,
    uri: Uri
) : MpvStreamProvider {
    // 列表切歌时原地换目标，不用重建 mpv 实例/重新注册协议
    @Volatile var server: ServerConfig? = server
    @Volatile var uri: Uri = uri
    override fun open(url: String): MpvStream = MpvDataStream(context, server, uri)
}

private class MpvDataStream(
    context: Context,
    private val server: ServerConfig?,
    private val uri: Uri
) : MpvStream {

    private val factory = SchemeDispatchDataSource.factory(context, server)
    private var source = factory.createDataSource()
    private var position = 0L
    private var totalLength = -1L
    private var opened = false

    @Synchronized
    private fun ensureOpen() {
        if (opened) return
        val length = source.open(DataSpec.Builder().setUri(uri).setPosition(position).build())
        if (length != C.LENGTH_UNSET.toLong() && totalLength < 0) {
            totalLength = position + length
        }
        opened = true
    }

    @Synchronized
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        return try {
            ensureOpen()
            val read = source.read(buffer, offset, length)
            if (read > 0) position += read
            read // Media3 返回 -1 表示 EOF，与 mpv 约定一致
        } catch (e: Exception) {
            DebugLog.log("MPV", "软解流读取失败 pos=$position：${e.message}")
            -1
        }
    }

    @Synchronized
    override fun seek(offset: Long): Long {
        if (offset == position && opened) return position
        return try {
            runCatching { source.close() }
            source = factory.createDataSource()
            position = offset
            opened = false
            ensureOpen()
            position
        } catch (e: Exception) {
            DebugLog.log("MPV", "软解流 seek 失败 offset=$offset：${e.message}")
            -1
        }
    }

    @Synchronized
    override fun size(): Long {
        if (totalLength < 0) runCatching { ensureOpen() }
        return totalLength
    }

    @Synchronized
    override fun close() {
        runCatching { source.close() }
        opened = false
    }
}
