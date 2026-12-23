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
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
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
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * 视频缩略图：本地走系统媒体库，网络（SMB / WebDAV）用离屏解码抽一帧。
 *
 * - 内存 LruCache + 磁盘 JPEG 两级缓存，同一视频只解码一次，滚动列表不会反复拉流
 * - 网络抽帧复用 SchemeDispatchDataSource，所以 SMB / WebDAV 的认证、Range、自签名证书都和播放一致
 * - 抽帧用 ImageReader 接收画面，ExoPlayer 静音并禁用音频轨道，单线程串行避免占满硬解码器
 * - 8 秒超时保护，失败退回纯色+片名排版占位，不影响列表
 * - 尺寸分级：列表行 320×180（[loadBitmap] large=false），网格/最近/billboard
 *   480×270（large=true）；内存与磁盘缓存 key 都含分级，小图优先由已有大图
 *   缩放派生，不重复抽帧；只有小图时请求大图则重新抽大图（不放大糊图）
 * - 队列优先级：单 worker + 优先队列，大图（billboard/最近，用户第一眼看到的）
 *   先于列表行，同级后到先出（最新滚到的可见项优先）；等待者全部取消
 *   （条目滚出屏幕、produceState 协程取消）且任务还没开始时直接出队，
 *   快速滑动的过期任务不再堵队列。已开始的任务照常完成并进缓存
 * - 同 uri+分级多个等待者全部回调；失败 60 秒后可重试（网络瞬时失败不永久黑名单）
 * - 网络抽帧遇近黑帧（片头黑场）自动换到 1/3 处重抽一次
 */
@UnstableApi
object VideoThumbLoader {

    private const val SMALL_W = 320
    private const val SMALL_H = 180
    private const val LARGE_W = 480
    private const val LARGE_H = 270
    private const val DISK_MAX = 800
    private const val FAIL_RETRY_MS = 60_000L

    private lateinit var app: Context
    // 同 PlayerActivity：ServerStore 构造要开加密存储+Keystore，网络抽帧是串行队列，
    // 每张图新建一次会把队列拖慢；init() 之后才会被访问
    private val serverStore by lazy { ServerStore(app) }
    private val settingsStore by lazy { SettingsStore(app) }
    private lateinit var disk: File
    private lateinit var memory: LruCache<String, Bitmap>

    /** 队列任务：priority 大者先（大图 1 / 列表行 0 / 后台清理 -1），同级 seq 大者先（后到先出） */
    private class ThumbTask(
        val key: String?,
        val priority: Int,
        @Volatile var seq: Long,
        val action: () -> Unit
    ) : Comparable<ThumbTask> {
        @Volatile var started: Boolean = false
        override fun compareTo(other: ThumbTask): Int =
            if (priority != other.priority) other.priority.compareTo(priority)
            else other.seq.compareTo(seq)
    }

    private val queue = PriorityBlockingQueue<ThumbTask>()
    private val seqCounter = AtomicLong(0)
    // worker 只起一个：抽帧串行，避免占满硬解码器（与旧单线程 executor 等价）
    private val worker = Thread({
        while (true) {
            val task = try {
                queue.take()
            } catch (e: InterruptedException) {
                continue
            }
            synchronized(lock) { task.started = true }
            runCatching { task.action() }
                .onFailure { DebugLog.log("THUMB", "缩略图任务异常", it) }
        }
    }, "pulse-thumb").apply { isDaemon = true; start() }
    private val playerThread = HandlerThread("pulse-thumb-player").apply { start() }
    private val playerHandler = Handler(playerThread.looper)
    /** 失败时刻表（按 uri 不分级：失败是源的问题）：60 秒内不重试，过期后允许再试 */
    private val failedAt = java.util.Collections.synchronizedMap(mutableMapOf<String, Long>())
    /** lock 保护 waiters/tasks 的增删与 task.started 判定，取消出队与 worker 开跑互斥 */
    private val lock = Any()
    private val waiters = mutableMapOf<String, MutableList<(Bitmap?) -> Unit>>()
    private val tasks = mutableMapOf<String, ThumbTask>()

    private fun cacheKey(uri: String, large: Boolean): String =
        uri + if (large) "#L" else "#S"

    @Synchronized
    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        // v3: 旧缓存含 stride 错位的花屏图，换目录失效
        disk = File(app.cacheDir, "video_thumbs_v3").apply { mkdirs() }
        val kb = (Runtime.getRuntime().maxMemory() / 1024 / 6).toInt().coerceAtMost(24 * 1024)
        memory = object : LruCache<String, Bitmap>(kb) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
        }
        // init 多在主线程触发，listFiles+排序别占主线程；清理最低优先级排队
        queue.offer(ThumbTask(null, -1, seqCounter.incrementAndGet()) {
            runCatching { trimDisk() }
        })
    }

    /** 内存缓存直查（指定分级）：Compose 首帧同步拿到图，避免滚动回来先闪占位 */
    fun cached(uri: String, large: Boolean = false): Bitmap? =
        if (::memory.isInitialized) memory.get(cacheKey(uri, large)) else null

    /**
     * Compose 版取图（produceState 消费）：缓存/去重/失败重试/串行抽帧队列，
     * 结果以 Bitmap 回调。目录/虚拟文件夹直接返回 null 显示占位。
     * 调用协程取消（条目离开组合）时自动摘掉等待者；该任务再无等待者且
     * 尚未开始则出队取消，已开始则跑完进缓存（下次滚回来直接命中）。
     */
    suspend fun loadBitmap(
        context: Context,
        uri: String,
        serverId: String?,
        isDirectory: Boolean,
        large: Boolean = false
    ): Bitmap? {
        init(context)
        if (isDirectory || uri.startsWith("pulse-folder://")) return null
        val key = cacheKey(uri, large)
        memory.get(key)?.let { return it }
        // 小图可由内存里的大图缩放派生，省一次抽帧/读盘
        if (!large) memory.get(cacheKey(uri, true))?.let { big ->
            val small = downscale(big, SMALL_W, SMALL_H)
            memory.put(key, small)
            return small
        }
        val failedTime = failedAt[uri]
        if (failedTime != null && System.currentTimeMillis() - failedTime < FAIL_RETRY_MS) {
            return null
        }
        return kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            val resume: (Bitmap?) -> Unit = { bmp ->
                if (cont.isActive) cont.resumeWith(Result.success(bmp))
            }
            synchronized(lock) {
                val list = waiters[key]
                if (list != null) {
                    list.add(resume)
                    // 又有可见条目在等它：提到同级队首，别让它排在过期任务后面
                    tasks[key]?.let { task ->
                        if (!task.started && queue.remove(task)) {
                            task.seq = seqCounter.incrementAndGet()
                            queue.offer(task)
                        }
                    }
                } else {
                    waiters[key] = mutableListOf(resume)
                    val task = ThumbTask(
                        key, if (large) 1 else 0, seqCounter.incrementAndGet()
                    ) { process(uri, serverId, large, key) }
                    tasks[key] = task
                    queue.offer(task)
                }
            }
            cont.invokeOnCancellation {
                synchronized(lock) {
                    val list = waiters[key] ?: return@synchronized
                    list.remove(resume)
                    if (list.isEmpty()) {
                        val task = tasks[key]
                        // 还没开始且没人等了：出队取消，快速滑动不堵队列；
                        // 已开始的不动，跑完进缓存
                        if (task != null && !task.started && queue.remove(task)) {
                            waiters.remove(key)
                            tasks.remove(key)
                        }
                    }
                }
            }
        }
    }

    /** worker 线程执行：查缓存→抽帧→写缓存→通知全部等待者 */
    private fun process(uri: String, serverId: String?, large: Boolean, key: String) {
        try {
            var generated = false
            val w = if (large) LARGE_W else SMALL_W
            val h = if (large) LARGE_H else SMALL_H
            val bitmap = memory.get(key)
                ?: readDisk(uri, large)
                // 小图先看大图磁盘缓存缩放派生，避免重复抽帧
                ?: if (!large) readDisk(uri, true)?.let { downscale(it, w, h) } else null
                ?: generate(uri, serverId, w, h)?.also { generated = true }
            val targets = synchronized(lock) {
                tasks.remove(key)
                waiters.remove(key)
            }.orEmpty()
            if (bitmap != null) {
                memory.put(key, bitmap)
                failedAt.remove(uri)
                // 磁盘命中/派生不回写：缓存的意义就是只生成一次
                if (generated) writeDisk(uri, large, bitmap)
            } else {
                synchronized(failedAt) {
                    if (failedAt.size >= 512) failedAt.clear()
                    failedAt[uri] = System.currentTimeMillis()
                }
            }
            targets.forEach { it(bitmap) }
        } catch (t: Throwable) {
            // OOM 是 Error 不是 Exception：不接住会直接杀进程且无日志
            DebugLog.log("THUMB", "缩略图生成失败，退回占位", t)
            val targets = synchronized(lock) {
                tasks.remove(key)
                waiters.remove(key)
            }.orEmpty()
            synchronized(failedAt) { failedAt[uri] = System.currentTimeMillis() }
            targets.forEach { it(null) }
        }
    }

    private fun downscale(src: Bitmap, w: Int, h: Int): Bitmap =
        if (src.width <= w && src.height <= h) src
        else Bitmap.createScaledBitmap(src, w, h, true)

    private fun generate(uri: String, serverId: String?, w: Int, h: Int): Bitmap? {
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
                if (isLocal) localFrame(uri, w, h) else {
                    val allowNetwork = settingsStore.networkThumbnails
                    if (allowNetwork) remoteFrame(uri, serverId, w, h) else null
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
    private fun localFrame(uri: String, w: Int, h: Int): Bitmap? {
        val parsed = Uri.parse(uri)
        // content:// 看不到扩展名，按 MIME 判高危容器（FLV/RMVB/WMV 等不抽）
        val mime = runCatching { app.contentResolver.getType(parsed) }.getOrNull()
        if (ThumbLogic.isRiskyThumbFormat(mime)) return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return runCatching {
                app.contentResolver.loadThumbnail(parsed, Size(w, h), null)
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
    private fun remoteFrame(uri: String, serverId: String?, w: Int, h: Int): Bitmap? {
        val result = AtomicReference<Bitmap?>(null)
        val latch = CountDownLatch(1)
        playerHandler.post {
            val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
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
                            val bmp = runCatching { toBitmap(image, w, h) }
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
     * 解码器出帧尺寸未必等于请求尺寸，按固定请求宽顺序读会逐行错位花屏。
     * 解包后居中裁剪到 16:9 再缩到目标分级尺寸。
     */
    private fun toBitmap(image: Image, w: Int, h: Int): Bitmap? {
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
        if (sampled.width == w && sampled.height == h) return frame
        val c = ThumbLogic.centerCrop(sampled.width, sampled.height, w, h)
        val cropped = Bitmap.createBitmap(frame, c[0], c[1], c[2], c[3])
        val scaled = Bitmap.createScaledBitmap(cropped, w, h, true)
        if (cropped !== frame) frame.recycle()
        if (scaled !== cropped) cropped.recycle()
        return scaled
    }

    /** 磁盘文件按 uri+分级命名；旧版无分级文件视为大图，继续复用不失效 */
    private fun fileOf(uri: String, large: Boolean): File =
        File(disk, key(cacheKey(uri, large)) + ".jpg")

    private fun legacyFileOf(uri: String): File = File(disk, key(uri) + ".jpg")

    private fun readDisk(uri: String, large: Boolean): Bitmap? {
        val tier = decodeDisk(fileOf(uri, large), large)
        if (tier != null || !large) return tier
        return decodeDisk(legacyFileOf(uri), large)
    }

    private fun decodeDisk(f: File, large: Boolean): Bitmap? = runCatching {
        if (!f.isFile) null else {
            val w = if (large) LARGE_W else SMALL_W
            val h = if (large) LARGE_H else SMALL_H
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth / sample > w * 2 || bounds.outHeight / sample > h * 2) {
                sample *= 2
            }
            BitmapFactory.decodeFile(
                f.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
        }
    }.getOrNull()

    private fun writeDisk(uri: String, large: Boolean, bitmap: Bitmap) = runCatching {
        FileOutputStream(fileOf(uri, large)).use { out ->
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
