package com.pulse.player.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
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
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.pulse.player.data.DebugLog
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
 * - 8 秒超时保护，失败退回纯色+片名排版占位，不影响列表
 * - 480×270 适配新布局（列表 112dp / 网格 / 最近 264dp / billboard 通栏）
 * - 同 uri 多个等待者全部回调（旧版去重后只有第一个 holder 收到图）
 * - 重绑同 uri 不清图防闪烁；失败 60 秒后可重试（网络瞬时失败不永久黑名单）
 * - 网络抽帧遇近黑帧（片头黑场）自动换到 1/3 处重抽一次
 */
@UnstableApi
object VideoThumbLoader {

    private const val W = 480
    private const val H = 270
    private const val DISK_MAX = 800
    private const val FAIL_RETRY_MS = 60_000L

    private lateinit var app: Context
    // 同 PlayerActivity：ServerStore 构造要开加密存储+Keystore，网络抽帧是串行队列，
    // 每张图新建一次会把队列拖慢；init() 之后才会被访问
    private val serverStore by lazy { ServerStore(app) }
    private val settingsStore by lazy { SettingsStore(app) }
    private lateinit var main: Handler
    private lateinit var disk: File
    private lateinit var memory: LruCache<String, Bitmap>

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pulse-thumb").apply { isDaemon = true }
    }
    private val playerThread = HandlerThread("pulse-thumb-player").apply { start() }
    private val playerHandler = Handler(playerThread.looper)
    /** 失败时刻表：60 秒内不重试，过期后允许再试（NAS 瞬时拒绝/弱网） */
    private val failedAt = java.util.Collections.synchronizedMap(mutableMapOf<String, Long>())
    /** 在途去重 + 等待者：同一 uri 只排一个任务，完成后通知所有等待的 holder */
    private val waiters = java.util.Collections.synchronizedMap(
        mutableMapOf<String, MutableList<Pair<java.lang.ref.WeakReference<ImageView>, java.lang.ref.WeakReference<View>>>>()
    )
    /** Compose 版等待者（loadBitmap）：与 View 版共用内存/磁盘缓存、失败表与串行队列 */
    private val bitmapWaiters = java.util.Collections.synchronizedMap(
        mutableMapOf<String, MutableList<(Bitmap?) -> Unit>>()
    )

    @Synchronized
    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        main = Handler(Looper.getMainLooper())
        // v3: 旧缓存含 stride 错位的花屏图，换目录失效
        disk = File(app.cacheDir, "video_thumbs_v3").apply { mkdirs() }
        val kb = (Runtime.getRuntime().maxMemory() / 1024 / 6).toInt().coerceAtMost(24 * 1024)
        memory = object : LruCache<String, Bitmap>(kb) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
        }
        // init 多在主线程 bind 时触发，listFiles+排序别占主线程
        worker.execute { runCatching { trimDisk() } }
    }

    /** 内存缓存直查：Compose 首帧同步拿到图，避免滚动回来先闪占位 */
    fun cached(uri: String): Bitmap? =
        if (::memory.isInitialized) memory.get(uri) else null

    /**
     * Compose 版取图（produceState 消费）：与 bind() 同一套缓存/去重/失败重试/
     * 串行抽帧队列，只是结果以 Bitmap 回调而不是塞进 ImageView。
     * 目录/虚拟文件夹直接返回 null 显示占位。
     */
    suspend fun loadBitmap(
        context: Context,
        uri: String,
        serverId: String?,
        isDirectory: Boolean
    ): Bitmap? {
        init(context)
        if (isDirectory || uri.startsWith("pulse-folder://")) return null
        memory.get(uri)?.let { return it }
        val failedTime = failedAt[uri]
        if (failedTime != null && System.currentTimeMillis() - failedTime < FAIL_RETRY_MS) {
            return null
        }
        return kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            val resume: (Bitmap?) -> Unit = { bmp ->
                if (cont.isActive) cont.resumeWith(Result.success(bmp))
            }
            synchronized(bitmapWaiters) {
                val list = bitmapWaiters[uri]
                if (list != null) {
                    list.add(resume)
                    return@suspendCancellableCoroutine
                }
                bitmapWaiters[uri] = mutableListOf(resume)
            }
            worker.execute {
                try {
                    var generated = false
                    val bitmap = memory.get(uri) ?: readDisk(uri)
                        ?: generate(uri, serverId)?.also { generated = true }
                    val targets = synchronized(bitmapWaiters) {
                        bitmapWaiters.remove(uri)
                    }.orEmpty()
                    if (bitmap != null) {
                        memory.put(uri, bitmap)
                        failedAt.remove(uri)
                        if (generated) writeDisk(uri, bitmap)
                    } else {
                        synchronized(failedAt) {
                            if (failedAt.size >= 512) failedAt.clear()
                            failedAt[uri] = System.currentTimeMillis()
                        }
                    }
                    targets.forEach { it(bitmap) }
                } catch (t: Throwable) {
                    DebugLog.log("THUMB", "缩略图生成失败，退回占位", t)
                    val targets = synchronized(bitmapWaiters) {
                        bitmapWaiters.remove(uri)
                    }.orEmpty()
                    synchronized(failedAt) { failedAt[uri] = System.currentTimeMillis() }
                    targets.forEach { it(null) }
                }
            }
        }
    }

    /** 给列表 / 网格 / 最近播放 / billboard 绑定缩略图；目录项传 isDirectory = true 直接显示占位 */
    fun bind(
        thumb: ImageView,
        icon: View,
        uri: String,
        serverId: String?,
        isDirectory: Boolean
    ) {
        init(thumb.context)
        val sameUri = thumb.tag == uri
        thumb.tag = uri
        if (isDirectory || uri.startsWith("pulse-folder://")) {
            thumb.setImageBitmap(null)
            thumb.visibility = View.GONE
            icon.visibility = View.VISIBLE
            return
        }
        // 同 uri 且图已在显示：直接返回，不清图不重排队，滚动重绑不闪
        if (sameUri && thumb.drawable != null && thumb.visibility == View.VISIBLE) return
        memory.get(uri)?.let {
            show(thumb, icon, uri, it)
            return
        }
        // 防闪烁：同 uri 重绑且已有图时不清图，等新结果直接替换
        if (!(sameUri && thumb.drawable != null && thumb.visibility == View.VISIBLE)) {
            thumb.setImageBitmap(null)
            thumb.visibility = View.GONE
            icon.visibility = View.VISIBLE
        }
        val failedTime = failedAt[uri]
        if (failedTime != null && System.currentTimeMillis() - failedTime < FAIL_RETRY_MS) return

        synchronized(waiters) {
            val list = waiters[uri]
            if (list != null) {
                list.add(java.lang.ref.WeakReference(thumb) to java.lang.ref.WeakReference(icon))
                return
            }
            waiters[uri] = mutableListOf(
                java.lang.ref.WeakReference(thumb) to java.lang.ref.WeakReference(icon)
            )
        }

        worker.execute {
            try {
                // 磁盘命中不回写：旧版每次内存未命中都重新 JPEG 压缩写盘，
                // 缓存的意义就是只生成一次（Coil/Glide 磁盘缓存同理）
                var generated = false
                val bitmap = memory.get(uri) ?: readDisk(uri)
                    ?: generate(uri, serverId)?.also { generated = true }
                val targets = synchronized(waiters) { waiters.remove(uri) }.orEmpty()
                if (bitmap != null) {
                    memory.put(uri, bitmap)
                    failedAt.remove(uri)
                    if (generated) writeDisk(uri, bitmap)
                    main.post {
                        targets.forEach { (tRef, iRef) ->
                            val tv = tRef.get(); val iv = iRef.get()
                            if (tv != null && iv != null) show(tv, iv, uri, bitmap)
                        }
                    }
                } else {
                    synchronized(failedAt) {
                        if (failedAt.size >= 512) failedAt.clear()
                        failedAt[uri] = System.currentTimeMillis()
                    }
                }
            } catch (t: Throwable) {
                // OOM 是 Error 不是 Exception：不接住会直接杀进程且无日志
                DebugLog.log("THUMB", "缩略图生成失败，退回占位", t)
                synchronized(waiters) { waiters.remove(uri) }
                synchronized(failedAt) { failedAt[uri] = System.currentTimeMillis() }
            }
        }
    }

    private fun show(thumb: ImageView, icon: View, uri: String, bitmap: Bitmap) {
        if (thumb.tag != uri || bitmap.isRecycled) return
        thumb.setImageBitmap(bitmap)
        thumb.visibility = View.VISIBLE
        icon.visibility = View.GONE
    }

    private fun generate(uri: String, serverId: String?): Bitmap? {
        // 曾在抽帧时崩过进程的文件永久跳过，断崩溃环（打开就崩多半是它）
        if (DebugLog.isThumbBlacklisted(uri)) return null
        val isLocal = uri.startsWith("content://") || uri.startsWith("file://")
        // 本地高危容器直接占位：系统抽帧原生层崩了 Java 接不住。
        if (isLocal && ThumbLogic.isRiskyThumbFormat(uri)) return null
        // 远程抽帧白名单：FLV/F4V 等老容器一律占位，不再走 Media3/MediaCodec
        // 抽帧。真机实证抖音直播 FLV 软解优先仍原生崩（无软解落硬解），
        // 靠崩一次拉黑一个不可接受；白名单外直接占位，播放不受影响。
        if (!isLocal && !ThumbLogic.isRemoteThumbAllowed(uri)) return null
        // 面包屑：原生崩溃后下次启动能看到崩在哪个文件，并拉黑它
        DebugLog.markNativeStage(if (isLocal) "local-thumb" else "remote-thumb", uri)
        return try {
            runCatching {
                if (isLocal) localFrame(uri) else {
                    val allowNetwork = settingsStore.networkThumbnails
                    if (allowNetwork) remoteFrame(uri, serverId) else null
                }
            }.onFailure { DebugLog.log("THUMB", "抽帧异常，退回占位", it) }.getOrNull()
        } finally {
            DebugLog.clearNativeStage()
        }
    }

    /**
     * 本机视频只用系统缩略图（loadThumbnail 在媒体提供方进程生成，
     * 崩了也不拖死本进程）。不再用 MediaMetadataRetriever 进程内抽帧：
     * 它走 libstagefright 原生层，异常码流可直接原生崩溃且 Java 接不住，
     * 启动时 billboard+最近播放连抽正是「打开就崩」的头号嫌疑。
     * 系统取不到就占位，宁缺毋崩。
     */
    private fun localFrame(uri: String): Bitmap? {
        val parsed = Uri.parse(uri)
        // content:// 看不到扩展名，按 MIME 判高危容器（FLV/RMVB/WMV 等不抽）
        val mime = runCatching { app.contentResolver.getType(parsed) }.getOrNull()
        if (ThumbLogic.isRiskyThumbFormat(mime)) return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return runCatching {
                app.contentResolver.loadThumbnail(parsed, Size(W, H), null)
            }.getOrNull()
        }
        @Suppress("DEPRECATION")
        return runCatching {
            val id = parsed.lastPathSegment?.toLongOrNull() ?: return@runCatching null
            MediaStore.Video.Thumbnails.getThumbnail(
                app.contentResolver, id, MediaStore.Video.Thumbnails.MINI_KIND, null
            )
        }.getOrNull()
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
                    // 先摘监听与 surface 再释放播放器，最后关 reader：
                    // 解码器还在往已关闭的 ImageReader 渲染是原生崩溃常见来源
                    runCatching { reader.setOnImageAvailableListener(null, null) }
                    runCatching { exo?.clearVideoSurface() }
                    runCatching { exo?.release() }
                    runCatching { reader.close() }
                }
            }
            try {
                val server = serverId?.let { serverStore.find(it) }
                val dataSourceFactory = SchemeDispatchDataSource.factory(app, server)
                // 抽帧只用软件解码器：硬件解码器抽异常码流可能原生崩进程，
                // 「软解优先」排序在无软解时仍落回硬解（FLV HEVC 真机崩过），
                // 改为过滤掉硬解——HEVC 等无软解编码直接报错退占位，宁缺毋崩。
                // 缩略图只是一帧，软解速度足够。
                val renderersFactory = DefaultRenderersFactory(app)
                    .setMediaCodecSelector { mimeType, requiresSecure, requiresTunneling ->
                        MediaCodecUtil.getDecoderInfos(
                            mimeType, requiresSecure, requiresTunneling
                        ).filter { it.softwareOnly }
                    }
                val p = ExoPlayer.Builder(app, renderersFactory)
                    .setLooper(playerThread.looper)
                    .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
                    .build()
                exo = p
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .build()
                p.volume = 0f
                p.setVideoSurface(reader.surface)

                var darkRetried = false
                reader.setOnImageAvailableListener({ r ->
                    if (latch.count > 0) {
                        val image = runCatching { r.acquireLatestImage() }.getOrNull()
                        if (image != null) {
                            val bmp = runCatching { toBitmap(image) }
                                .onFailure { DebugLog.log("THUMB", "网络帧解包失败", it) }
                                .getOrNull()
                            image.close()
                            // 片头黑场：近黑帧换到 1/3 处重抽一次，提高成功率/观感
                            if (bmp != null && !darkRetried && isNearBlack(bmp)) {
                                darkRetried = true
                                val d = exo?.duration ?: C.TIME_UNSET
                                if (d != C.TIME_UNSET && d > 6_000) {
                                    bmp.recycle()
                                    exo?.seekTo(d / 3)
                                    return@setOnImageAvailableListener
                                }
                            }
                            result.set(bmp)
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
            } catch (t: Throwable) {
                DebugLog.log("THUMB", "网络抽帧启动失败", t)
                latch.countDown()
                playerHandler.post { cleanup() }
            }
        }
        runCatching { latch.await(9, TimeUnit.SECONDS) }
        return result.get()
    }

    /** 采样平均亮度判近黑帧（片头黑场/淡入） */
    internal fun isNearBlack(bitmap: Bitmap): Boolean {
        if (bitmap.isRecycled || bitmap.width == 0 || bitmap.height == 0) return false
        val stepX = (bitmap.width / 16).coerceAtLeast(1)
        val stepY = (bitmap.height / 9).coerceAtLeast(1)
        val pixels = IntArray(16 * 9)
        var n = 0
        var y = stepY / 2
        while (y < bitmap.height && n < pixels.size) {
            var x = stepX / 2
            while (x < bitmap.width && n < pixels.size) {
                pixels[n++] = bitmap.getPixel(x, y)
                x += stepX
            }
            y += stepY
        }
        return ThumbLogic.isNearBlack(if (n == pixels.size) pixels else pixels.copyOf(n))
    }

    /**
     * ImageReader 输出 RGBA_8888。用 image 实际宽高/cropRect/rowStride 解包：
     * 解码器出帧尺寸未必等于请求尺寸，按固定 480 宽顺序读会逐行错位花屏。
     * 解包后居中裁剪到 16:9 再缩到 480×270。
     */
    private fun toBitmap(image: Image): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer.duplicate()
        buffer.rewind()
        // 解码器可能按原始分辨率出帧：采样解包到 <=960x540，
        // 不做 bytes+IntArray+Bitmap 三份全尺寸拷贝（4K 约 100MB，启动重抽即 OOM）
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        val crop = image.cropRect
        val sampled = ThumbLogic.unpackRgbaSampled(
            bytes, image.width, image.height, plane.rowStride, plane.pixelStride,
            crop.left, crop.top, crop.width(), crop.height()
        )
        if (sampled.width <= 0 || sampled.height <= 0) return null
        val frame = Bitmap.createBitmap(
            sampled.pixels, sampled.width, sampled.height, Bitmap.Config.ARGB_8888
        )
        if (sampled.width == W && sampled.height == H) return frame
        val c = ThumbLogic.centerCrop(sampled.width, sampled.height, W, H)
        val cropped = Bitmap.createBitmap(frame, c[0], c[1], c[2], c[3])
        val scaled = Bitmap.createScaledBitmap(cropped, W, H, true)
        if (cropped !== frame) frame.recycle()
        if (scaled !== cropped) cropped.recycle()
        return scaled
    }

    private fun fileOf(uri: String): File = File(disk, key(uri) + ".jpg")

    private fun readDisk(uri: String): Bitmap? = runCatching {
        val f = fileOf(uri)
        if (!f.isFile) null else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth / sample > W * 2 || bounds.outHeight / sample > H * 2) {
                sample *= 2
            }
            BitmapFactory.decodeFile(
                f.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        }
    }.getOrNull()

    private fun writeDisk(uri: String, bitmap: Bitmap) = runCatching {
        FileOutputStream(fileOf(uri)).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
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
