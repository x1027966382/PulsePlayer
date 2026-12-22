package com.pulse.player.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.pulse.player.data.ServerConfig
import com.pulse.player.net.SmbClient
import jcifs.CIFSContext
import jcifs.smb.SmbRandomAccessFile
import java.io.EOFException
import java.io.IOException

/**
 * 让 ExoPlayer 直接读 SMB 文件的 DataSource。
 *
 * 关键在 seek：用 SmbRandomAccessFile.seek() 定位到 DataSpec.position，
 * 之后线性读。ExoPlayer 拖进度条 = 关闭旧连接、按新位置重新 open，
 * 所以不需要真的支持"文件内随机读"。
 *
 * 上下文（连接池）由本对象持有，close() 时一起释放 —— 每次 open 都新建，
 * 避免不同服务器/不同账号之间互相污染会话。
 */
class SmbDataSource(
    private val server: ServerConfig?
) : BaseDataSource(/* isNetwork = */ true) {

    private var randomAccessFile: SmbRandomAccessFile? = null
    private var cifsContext: CIFSContext? = null
    private var currentUri: Uri? = null
    private var bytesRemaining = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        currentUri = dataSpec.uri

        val srv = server ?: throw IOException("缺少 SMB 服务器配置")
        val ctx = SmbClient.createContext(srv)

        val file = try {
            SmbRandomAccessFile(dataSpec.uri.toString(), "r", 0, ctx)
        } catch (e: Exception) {
            runCatching { ctx.close() }
            throw IOException(SmbClient.friendly(e, srv), e)
        }

        try {
            val fileLength = file.length()
            val requestedPosition = dataSpec.position
            if (requestedPosition > fileLength) {
                file.close()
                throw IOException("SMB 读取位置越界: $requestedPosition > $fileLength")
            }
            file.seek(requestedPosition)

            bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                dataSpec.length
            } else {
                fileLength - requestedPosition
            }

            randomAccessFile = file
            cifsContext = ctx
            opened = true
            transferStarted(dataSpec)
            return bytesRemaining
        } catch (e: Exception) {
            runCatching { file.close() }
            runCatching { ctx.close() }
            throw e
        }
    }

    override fun read(buffer: ByteArray, offset: Int, readLength: Int): Int {
        if (readLength == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val file = randomAccessFile ?: throw IOException("SmbDataSource 已关闭")

        val toRead = minOf(readLength.toLong(), bytesRemaining).toInt()
        val read = try {
            file.read(buffer, offset, toRead)
        } catch (e: EOFException) {
            return C.RESULT_END_OF_INPUT
        }
        if (read <= 0) return C.RESULT_END_OF_INPUT

        bytesRemaining -= read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        currentUri = null
        if (opened) {
            opened = false
            transferEnded()
        }
        val file = randomAccessFile
        randomAccessFile = null
        runCatching { file?.close() }

        val ctx = cifsContext
        cifsContext = null
        runCatching { ctx?.close() }
    }
}
