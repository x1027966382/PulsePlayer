package com.pulse.player.playback

import android.content.Context
import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.pulse.player.data.ServerConfig
import com.pulse.player.net.HttpClients
import com.pulse.player.net.SmbClient

/**
 * 按 scheme 分发：
 *  - smb://       → SmbDataSource（jcifs-ng 随机读）
 *  - content://   → DefaultDataSource（本地 MediaStore 视频）
 *  - http(s)://   → DefaultDataSource 内部走 OkHttp（WebDAV 播放 + Range seek）
 *
 * 认证由 [HttpClients] 按 [ServerConfig] 注入，URI 里不带密码。
 */
class SchemeDispatchDataSource private constructor(
    private val defaultSource: DataSource,
    private val smbSource: DataSource,
    private val flvSession: FlvSession? = null
) : DataSource {

    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        defaultSource.addTransferListener(transferListener)
        smbSource.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val source = if (dataSpec.uri.scheme.equals("smb", ignoreCase = true)) {
            smbSource
        } else {
            defaultSource
        }
        active = source
        val length = source.open(dataSpec)
        // 只在首次打开时记总长；seek 时重新 open 的 position > 0，交给 noteOpen 忽略
        flvSession?.noteOpen(dataSpec, length)
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val source = active ?: throw IllegalStateException("open() 还没被调用")
        return source.read(buffer, offset, length)
    }

    override fun getUri(): Uri? = active?.uri

    override fun close() {
        active?.close()
        active = null
    }

    companion object {

        fun factory(
            context: Context,
            server: ServerConfig?,
            flvSession: FlvSession? = null,
            fast: Boolean = false
        ): DataSource.Factory =
            DataSource.Factory {
                // fast=true 用于 FLV 索引探测：短超时，避免远程卡住时拖累首帧
                val okHttpClient =
                    if (fast) HttpClients.createFast(server) else HttpClients.create(server)
                SchemeDispatchDataSource(
                    defaultSource = DefaultDataSource.Factory(
                        context.applicationContext,
                        OkHttpDataSource.Factory(okHttpClient)
                    ).createDataSource(),
                    smbSource = SmbDataSource(server),
                    flvSession = flvSession
                )
            }
    }
}
