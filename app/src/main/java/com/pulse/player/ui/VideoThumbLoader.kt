package com.pulse.player.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.view.View
import android.widget.ImageView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.pulse.player.data.ServerStore
import com.pulse.player.data.SettingsStore
import com.pulse.player.playback.SchemeDispatchDataSource
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 视频缩略图：本地走系统媒体库，网络（SMB / WebDAV）用离屏解码抽一帧。
 *
 * - 内存 LruCache + 磁盘 JPEG 两级缓存，同一视频只解码一次，滚动列表不会反复拉流
 * - 网络抽帧复用 SchemeDispatchDataSource，所以 SMB / WebDAV 的认证、Range、自签名证书都和播放一致
 * - 抽帧用 ImageReader 接收画面，ExoPlayer 静音并禁用音频轨道，单线程串行避免占满硬解码器
 * - 8 秒超时保护，失败就退回原来的渐变占位图标，不影响列表
 */
@UnstableApi
object VideoThumbLoader {

    private const val W = 320
    private const val H = 180
    private const val DISK_MAX = 600

    private lateinit var app: Context
    private lateinit var main: Handler
    private lateinit var disk: File
    private lateinit var memory: LruCache<String, Bitmap>

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pulse-thumb").apply { isDaemon = true }
    }
    private val playerThread = HandlerThread("pulse-thumb-player").apply { start() }
    private val playerHandler = Handler(playerThread.looper)
    private val failed = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    /** 在途去重：快速滚动时同一 uri 只排一个任务，避免单线程队列被重复请求堵死 */
    private val inFlight = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    @Synchronized
    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        main = Handler(Looper.getMainLooper())
        disk = File(app.cacheDir, "video_thumbs").apply { mkdirs() }
        val kb = (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt().coerceAtMost(16 * 1024)
        memory = object : LruCache<String, Bitmap>(kb) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
        }
        trimDisk()
    }

    /** 给列表 / 网格 / 最近播放卡片绑定缩略图；目录项传 isDirectory = true 直接显示图标 */
    fun bind(
        thumb: ImageView,
        icon: View,
        uri: String,
        serverId: String?,
        isDirectory: Boolean
    ) {
        init(thumb.context)
        thumb.tag = uri
        if (isDirectory || uri.startsWith("pulse-folder://")) {
            thumb.setImageBitmap(null)
            thumb.visibility = View.GONE
            icon.visibility = View.VISIBLE
            return
        }
        memory.get(uri)?.let {
            show(thumb, icon, uri, it)
            return
        }
        thumb.setImageBitmap(null)
        thumb.visibility = View.GONE
        icon.visibility = View.VISIBLE
        if (failed.contains(uri)) return
        if (!inFlight.add(uri)) return

        worker.execute {
            try {
                val bitmap = memory.get(uri) ?: readDisk(uri) ?: generate(uri, serverId)
                if (bitmap != null) {
                    memory.put(uri, bitmap)
                    writeDisk(uri, bitmap)
                    main.post { show(thumb, icon, uri, bitmap) }
                } else {
                    // 失败集合设上限，防止长会话无限增长；满了清掉重来（可重试）
                    synchronized(failed) { if (failed.size >= 512) failed.clear(); failed.add(uri) }
                }
            } finally {
                inFlight.remove(uri)
            }
        }
    }

    private fun show(thumb: ImageView, icon: View, uri: String, bitmap: Bitmap) {
        if (thumb.tag != uri || bitmap.isRecycled) return
        thumb.setImageBitmap(bitmap)
        thumb.visibility = View.VISIBLE
        icon.visibility = View.GONE
    }

    private fun generate(uri: String, serverId: String?): Bitmap? = runCatching {
        val isLocal = uri.startsWith("content://") || uri.startsWith("file://")
        if (isLocal) localFrame(uri) else {
            val allowNetwork = SettingsStore(app).networkThumbnails
            if (allowNetwork) remoteFrame(uri, serverId) else null
        }
    }.getOrNull()

    /** 本机视频优先用系统已生成的缩略图，取不到再用 MediaMetadataRetriever 抽帧 */
    private fun localFrame(uri: String): Bitmap? {
        val parsed = Uri.parse(uri)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val cached = runCatching {
                app.contentResolver.loadThumbnail(parsed, Size(W, H), null)
            }.getOrNull()
            if (cached != null) return cached
        } else {
            @Suppress("DEPRECATION")
            val cached = runCatching {
                val id = parsed.lastPathSegment?.toLongOrNull() ?: return@runCatching null
                MediaStore.Video.Thumbnails.getThumbnail(
                    app.contentResolver, id, MediaStore.Video.Thumbnails.MINI_KIND, null
                )
            }.getOrNull()
            if (cached != null) return cached
        }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(app, parsed)
            val duration = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            val at = if (duration > 3_000) duration * 1000L / 10 else 1_000L
            val frame = retriever.getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            // 原始帧可能是 4K 全尺寸，只需 320 宽缩略图，缩放后回收原图省内存
            if (frame == null || frame.width <= W) frame else {
                val scaled = Bitmap.createScaledBitmap(
                    frame, W, (frame.height * W / frame.width).coerceAtLeast(1), true
                )
                if (scaled !== frame) frame.recycle()
                scaled
            }
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * 网络视频抽帧。所有 ExoPlayer 操作都在 playerHandler 这一个 Looper 上执行，
     * worker 线程只负责等结果，避免跨线程调用播放器。
     */
    private fun remoteFrame(uri: String, serverId: String?): Bitmap? {
        val result = AtomicReference<Bitmap?>(null)
        val latch = CountDownLatch(1)
        playerHandler.post {
            val reader = ImageReader.newInstance(W, H, PixelFormat.RGBA_8888, 2)
            val released = AtomicBoolean(false)
            var exo: ExoPlayer? = null
            val cleanup = {
                if (released.compareAndSet(false, true)) {
                    runCatching { exo?.release() }
                    runCatching { reader.close() }
                }
            }
            try {
                val server = serverId?.let { ServerStore(app).find(it) }
                val dataSourceFactory = SchemeDispatchDataSource.factory(app, server)
                val p = ExoPlayer.Builder(app)
                    .setLooper(playerThread.looper)
                    .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
                    .build()
                exo = p
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .build()
                p.volume = 0f
                p.setVideoSurface(reader.surface)

                reader.setOnImageAvailableListener({ r ->
                    if (latch.count > 0) {
                        val image = runCatching { r.acquireLatestImage() }.getOrNull()
                        if (image != null) {
                            result.set(runCatching { toBitmap(image) }.getOrNull())
                            image.close()
                            latch.countDown()
                            playerHandler.post { cleanup() }
                        }
                    }
                }, playerHandler)

                var seekDone = false
                p.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY && !seekDone) {
                            seekDone = true
                            val d = p.duration
                            if (d != C.TIME_UNSET && d > 2_000) p.seekTo(d / 8)
                            p.play()
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        latch.countDown()
                    }
                })
                p.setMediaItem(MediaItem.fromUri(uri))
                p.prepare()
                playerHandler.postDelayed({
                    if (latch.count > 0) latch.countDown()
                    cleanup()
                }, 8_000L)
            } catch (_: Exception) {
                latch.countDown()
                playerHandler.post { cleanup() }
            }
        }
        runCatching { latch.await(9, TimeUnit.SECONDS) }
        return result.get()
    }

    /** ImageReader 输出 RGBA_8888，plane[0] 就是像素，只需处理 rowStride 的行尾 padding */
    private fun toBitmap(image: Image): Bitmap {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride.coerceAtLeast(1)
        val rowStride = plane.rowStride
        val padding = (rowStride - pixelStride * W) / pixelStride
        val padded = Bitmap.createBitmap(W + padding.coerceAtLeast(0), H, Bitmap.Config.ARGB_8888)
        buffer.rewind()
        padded.copyPixelsFromBuffer(buffer)
        return if (padding <= 0) padded else Bitmap.createBitmap(padded, 0, 0, W, H)
            .also { if (it !== padded) padded.recycle() }
    }

    private fun fileOf(uri: String): File = File(disk, key(uri) + ".jpg")

    private fun readDisk(uri: String): Bitmap? = runCatching {
        val f = fileOf(uri)
        if (!f.isFile) null else BitmapFactory.decodeFile(
            f.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = 1 }
        )
    }.getOrNull()

    private fun writeDisk(uri: String, bitmap: Bitmap) = runCatching {
        FileOutputStream(fileOf(uri)).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
        }
        Unit
    }

    private fun key(uri: String): String {
        val md = MessageDigest.getInstance("SHA-256").digest(uri.toByteArray())
        return md.joinToString("") { "%02x".format(it) }.take(32)
    }

    private fun trimDisk() {
        val files = disk.listFiles()?.toList() ?: return
        if (files.size <= DISK_MAX) return
        files.sortedBy { it.lastModified() }
            .take(files.size - DISK_MAX)
            .forEach { runCatching { it.delete() } }
    }
}
