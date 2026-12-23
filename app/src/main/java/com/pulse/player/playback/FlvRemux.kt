package com.pulse.player.playback

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.SingleSampleMediaSource
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.flv.FlvExtractor
import com.pulse.player.data.DebugLog
import com.pulse.player.data.ServerConfig
import com.pulse.player.net.HttpClients
import okhttp3.Request
import java.io.InterruptedIOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 转码兼容模式下的一次「起点」：从文件的哪个字节、哪个绝对时间开始输出 */
data class FlvStart(val offset: Long, val timeMs: Long)

/** 时间 ↔ 字节偏移的锚点，用来插值估算任意时间的位置 */
data class FlvAnchor(val timeMs: Long, val offset: Long)

/**
 * 一份 FLV 的索引信息，建好后常驻内存，切视频时丢弃重建。
 *
 * @param header 干净的 FLV 头（13 字节），从头播放时只需要它
 * @param prefix 头 + 音视频解码配置 tag（时间戳归零），从中间关键帧开始时必须带上，
 *               否则 MediaCodec 拿不到 SPS/PPS / AAC ASC，画面会黑屏
 */
class FlvIndex(
    val totalLength: Long,
    val durationMs: Long,
    val header: ByteArray,
    val prefix: ByteArray,
    val anchors: List<FlvAnchor>,
    val valid: Boolean
)

/**
 * FLV「播放转码」引擎 —— 不依赖 Media3 的 SeekMap，自己重建一条可播放的 FLV 流。
 *
 * 与 v3.5 的重要区别（v3.5 在移动流量连远程 NAS 时会一直黑屏）：
 *  - **首帧不再走这里**。播放页启动时用原生 MediaSource 直接播原始 FLV，画面一定能出来；
 *    只有用户第一次拖动 / 断点续播时才切换到 [FlvRemuxDataSource] 输出的新流。
 *  - **索引只用一次 64KB 的 Range 请求**。v3.5 用 `DataSpec(position=0, length=UNSET)`
 *    去拿文件总长，OkHttp 不会加 Range 头，等于对一个 958MB 的文件发起整文件 GET，
 *    和播放器首帧缓冲抢完连接；再加上 8 个采样窗口 + 文件尾，弱网下要 28 秒才建完。
 *    现在从 206 的 `Content-Range: bytes 0-65535/958664779` 直接读总长。
 *  - 索引失败可重试；切后台 / 旋转导致的线程中断不算失败（v3.5 会永久降级）。
 *
 * 全程不写临时文件、不重新编码，SMB 走随机读、WebDAV 走 Range。
 */
@UnstableApi
class FlvRemuxEngine(
    context: Context,
    private val server: ServerConfig?,
    uriString: String,
    lowData: Boolean = true
) {

    private val appContext = context.applicationContext
    private val uri: Uri = Uri.parse(uriString)
    private val scheme: String = uri.scheme?.lowercase().orEmpty()

    /** 网络文件一律省流；本地文件可以用更多采样换精度 */
    private val economical = lowData || scheme in setOf("http", "https", "smb")

    /** 索引探测用短超时的 client，避免远程卡住时 45 秒读超时把页面拖死 */
    private val baseFactory: DataSource.Factory =
        SchemeDispatchDataSource.factory(appContext, server, fast = true)

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pulse-flv-remux").apply { isDaemon = true }
    }

    @Volatile
    var index: FlvIndex? = null

    @Volatile
    private var cancelled = false

    @Volatile
    private var building = false

    private var failCount = 0

    /** 定位代际：新定位取代排队中的旧定位，旧任务不读网络不回调 */
    private val locateGeneration = AtomicLong(0L)

    /** 历次定位/采样观测到的关键帧：重复拖到附近时直接复用，免一次 2MB 窗口读取 */
    @Volatile
    private var knownKeyframes: List<FlvAnchor> = emptyList()

    /** 后台线程回调，调用方自己切主线程 */
    var onIndexReady: ((FlvIndex) -> Unit)? = null
    var onIndexFailed: (() -> Unit)? = null

    fun durationMs(): Long = index?.durationMs ?: 0L

    /** 异步建索引；失败可重试，被取消不算失败 */
    fun ensureIndex() {
        if (cancelled) return
        synchronized(this) {
            if (index != null || building || failCount >= MAX_RETRY) return
            building = true
        }
        val submitted = runCatching {
            executor.execute {
                val started = System.currentTimeMillis()
                try {
                    val built = buildIndex()
                    if (cancelled) return@execute
                    index = built
                    failCount = 0
                    DebugLog.log(
                        "REMUX",
                        "索引完成：长度 " + built.totalLength + " 字节，时长 " +
                            built.durationMs / 1000 + "s，锚点 " + built.anchors.size +
                            " 个，配置 tag " + (built.prefix.size - 13) + " 字节，耗时 " +
                            (System.currentTimeMillis() - started) + "ms，读取 " +
                            readBytes.get() / 1024 + "KB / " + readCount.get() + " 请求"
                    )
                    runCatching { onIndexReady?.invoke(built) }
                } catch (t: Throwable) {
                    if (cancelled || isCancellation(t)) {
                        DebugLog.log("REMUX", "索引被取消（切换视频/退出），不计为失败")
                        return@execute
                    }
                    failCount++
                    DebugLog.log("REMUX", "索引失败（第 " + failCount + " 次），仍可重试", t)
                    runCatching { onIndexFailed?.invoke() }
                } finally {
                    synchronized(this) { building = false }
                }
            }
        }
        if (submitted.isFailure) {
            synchronized(this) { building = false }
        }
    }

    /**
     * 拖动时如果索引还没预热好，就地快速建一次（只有 1~2 个小请求）。
     * 返回 null = 定位失败，调用方保持原位继续播，绝不退回文件开头
     * （旧版失败返回起点并重建流，用户看到的是跳回 0:00）。
     */
    fun locate(targetMs: Long): FlvStart? {
        val idx = index ?: try {
            buildIndex().also { index = it }
        } catch (t: Throwable) {
            DebugLog.log("REMUX", "临时建索引失败，保持原位", t)
            return if (targetMs <= 0L) FlvStart(13L, 0L) else null
        }
        if (targetMs <= 0L) {
            return finishLocate(targetMs, FlvStart(13L, 0L), "目标在起点")
        }
        if (!idx.valid || idx.totalLength <= 13L) {
            DebugLog.log("REMUX", "索引无效，定位失败保持原位")
            return null
        }

        val target = min(targetMs, idx.durationMs)
        FlvLogic.cachedHit(knownKeyframes, target, HIT_TOLERANCE_MS)?.let { hit ->
            return finishLocate(target, FlvStart(hit.offset, hit.timeMs), "命中已缓存关键帧")
        }
        val avgRate = idx.totalLength.toDouble() / idx.durationMs.coerceAtLeast(1L)
        val observations = knownKeyframes.toMutableList()
        var cursor = interpolate(idx.anchors, target, idx.totalLength, idx.durationMs)
        var best: FlvAnchor? = null
        var aligned: FlvAnchor? = null

        // 一个窗口同时完成「拿真实时间戳」和「找关键帧」。2MB 在 3Mbps 上约覆盖 5 秒，
        // 足够装下常见 GOP —— 窗口太小会一个关键帧都扫不到，从 P 帧起播反而花屏。
        val rounds = if (economical) 2 else 3
        repeat(rounds) { round ->
            // 首轮按经验前置量开窗，之后以估算点为中心向前扩大覆盖，尽量装下上一个 GOP
            val before = if (round == 0) WINDOW_BEFORE else WINDOW_BYTES.toLong()
            val winStart = max(13L, cursor - before)
            val win = readWindow(winStart, WINDOW_BYTES)
            val p = alignTag(win.buf, win.filled)
            if (p < 0) {
                DebugLog.log("REMUX", "定位第 " + (round + 1) + " 轮窗口没找到 tag 边界")
                cursor = (cursor + WINDOW_BYTES / 2)
                    .coerceIn(13L, max(13L, idx.totalLength - 1))
                return@repeat
            }
            val first = FlvAnchor(tagTimestamp(win.buf, p), win.start + p)
            observations += first
            val prevAligned = aligned
            if (prevAligned == null || abs(first.timeMs - target) < abs(prevAligned.timeMs - target)) {
                aligned = first
            }

            val hits = scanKeyframes(win, p)
            observations += hits
            knownKeyframes = FlvLogic.mergeKnown(knownKeyframes, hits)
            best = FlvLogic.pickKeyframe(hits + listOfNotNull(best), target)
            val hitNow = best
            if (hitNow != null && abs(hitNow.timeMs - target) <= HIT_TOLERANCE_MS) {
                return finishLocate(
                    target,
                    FlvStart(hitNow.offset, hitNow.timeMs),
                    "命中关键帧 / 第 " + (round + 1) + " 轮"
                )
            }
            cursor = refineCursor(observations, target, avgRate, idx.totalLength)
        }

        val hit = best
        if (hit != null) {
            return finishLocate(target, FlvStart(hit.offset, hit.timeMs), "关键帧偏差较大")
        }
        val safe = aligned
        if (safe != null) {
            // 起点必须落在 tag 边界，timeMs 必须是该 tag 的真实时间戳。
            // v3.6 在这里返回了「估算字节偏移 + 假装的目标时间」，数据源从半个 tag
            // 开始解析会立刻读到非法 size → EOF → 黑屏 → 看门狗回退 → 位置丢成 0:00。
            return finishLocate(target, FlvStart(safe.offset, safe.timeMs), "未命中关键帧，从对齐 tag 起播")
        }
        DebugLog.log("REMUX", "窗口无法对齐 tag，定位失败保持原位")
        return null
    }

    /** 每条定位路径都留一行日志，真机上才能区分「命中」和「兜底」 */
    private fun finishLocate(targetMs: Long, start: FlvStart, reason: String): FlvStart {
        DebugLog.log(
            "REMUX",
            "定位 " + targetMs / 1000 + "s → 落点 " + start.timeMs / 1000 + "s @ " +
                start.offset + " 字节（" + reason + "）"
        )
        return start
    }

    /** 用「离目标最近的真实观测点」按局部码率外推，VBR 上比全局插值收敛快 */
    private fun refineCursor(
        observations: List<FlvAnchor>,
        target: Long,
        avgRate: Double,
        total: Long
    ): Long {
        if (observations.isEmpty()) return 13L
        val sorted = observations.sortedBy { abs(it.timeMs - target) }
        val base = sorted.first()
        var rate = avgRate
        if (sorted.size >= 2) {
            val a = sorted[0]
            val b = sorted[1]
            if (b.timeMs != a.timeMs) {
                val candidate = (b.offset - a.offset).toDouble() /
                    (b.timeMs - a.timeMs).toDouble()
                if (candidate >= avgRate * 0.2 && candidate <= avgRate * 5.0) rate = candidate
            }
        }
        return (base.offset + (target - base.timeMs) * rate).toLong()
            .coerceIn(13L, max(13L, total - 1))
    }

    /**
     * 后台定位。回调在后台线程执行，调用方自己切回主线程。
     * - 串行化：executor 单线程 + 代际号，排队中的旧定位被新定位取代后
     *   直接作废（不读网络不回调），取消只取消旧任务不误伤新任务；
     * - 中断/401 失败重试一次：上一条转封装流关闭、线程中断残留或 NAS
     *   并发拒绝会以 InterruptedIOException 打断本次窗口读取
     *   （真机：定位 220s 成功后再定位 98s 中断），清中断标记后重试；
     * - 仍失败回调 null，调用方保持原位继续播，不退回文件开头。
     */
    fun locateAsync(targetMs: Long, onResult: (FlvStart?) -> Unit) {
        val generation = locateGeneration.incrementAndGet()
        val submitted = runCatching {
            executor.execute {
                if (FlvLogic.isStaleLocate(generation, locateGeneration.get())) {
                    DebugLog.log("REMUX", "旧定位已作废（目标 " + targetMs / 1000 + "s）")
                    return@execute
                }
                var start: FlvStart? = null
                for (attempt in 0..1) {
                    try {
                        start = locate(targetMs)
                        break
                    } catch (t: Throwable) {
                        val retry = FlvLogic.shouldRetryLocate(
                            attempt, isCancellation(t), isAuthRejected(t), cancelled
                        )
                        if (!retry) {
                            DebugLog.log("REMUX", "定位异常，保持原位", t)
                            start = null
                            break
                        }
                        DebugLog.log("REMUX", "定位被中断/拒绝，清中断标记后重试一次", t)
                        // 清掉残留中断标记，否则重试的读取会立刻再抛 InterruptedIOException
                        Thread.interrupted()
                        runCatching { Thread.sleep(300L) }
                        Thread.interrupted()
                    }
                }
                if (FlvLogic.isStaleLocate(generation, locateGeneration.get())) {
                    DebugLog.log("REMUX", "定位结果已过期，丢弃（目标 " + targetMs / 1000 + "s）")
                    return@execute
                }
                onResult(start)
            }
        }
        if (submitted.isFailure) onResult(null)
    }

    /** NAS 并发连接上限/瞬时拒绝的 401，串行重试可恢复 */
    private fun isAuthRejected(t: Throwable): Boolean {
        var c: Throwable? = t
        var depth = 0
        while (c != null && depth++ < 8) {
            val m = c.message.orEmpty()
            if (m.contains("401") || m.contains("InvalidResponseCode")) return true
            c = c.cause
        }
        return false
    }

    /** 交给 ExoPlayer 的 MediaSource；外挂字幕用 MergingMediaSource 合并 */
    fun createMediaSource(start: FlvStart, subtitle: MediaItem.SubtitleConfiguration?): MediaSource {
        val idx = index
        val prefix = when {
            start.offset <= 13L -> idx?.header ?: fallbackHeader()
            idx != null && idx.prefix.size > 13 -> idx.prefix
            else -> idx?.header ?: fallbackHeader()
        }
        val dataSourceFactory = DataSource.Factory {
            FlvRemuxDataSource(baseFactory, uri, start, prefix)
        }
        val extractorsFactory = ExtractorsFactory {
            arrayOf<Extractor>(FlvExtractor())
        }
        val video = ProgressiveMediaSource.Factory(dataSourceFactory, extractorsFactory)
            .createMediaSource(MediaItem.fromUri(uri))
        if (subtitle == null) return video
        // 字幕源与主媒体同走 SchemeDispatch：WebDAV 认证 / SMB 字幕才能打开，
        // 裸 DefaultDataSource 只开得了本地 content 字幕，网络字幕会静默失败
        val subSource = SingleSampleMediaSource.Factory(
            SchemeDispatchDataSource.factory(appContext, server)
        )
            .setTreatLoadErrorsAsEndOfStream(true)
            .createMediaSource(subtitle, C.TIME_UNSET)
        return MergingMediaSource(video, subSource)
    }

    fun shutdown() {
        cancelled = true
        onIndexReady = null
        onIndexFailed = null
        executor.shutdownNow()
    }

    // ------------------------------------------------------------ 建索引

    /** 统计单次索引的网络开销，写进调试日志方便弱网排障（多线程采样时也要安全累加） */
    private val readBytes = AtomicLong(0L)
    private val readCount = AtomicLong(0L)

    private fun buildIndex(): FlvIndex {
        readBytes.set(0L)
        readCount.set(0L)
        val started = System.currentTimeMillis()

        // 一次 64KB Range 请求同时拿到「头部数据 + 文件总长」。
        // 绝不能用 DataSpec(position=0, length=UNSET)：OkHttp 不加 Range 头会 GET 整个大文件。
        val headResult = readHead(HEAD_BYTES)
        val buf = headResult.buf
        val filled = headResult.filled
        val isFlv = filled >= 13 && buf[0] == 'F'.code.toByte() &&
            buf[1] == 'L'.code.toByte() && buf[2] == 'V'.code.toByte()
        var total = headResult.total

        // content:// 拿不到长度时补一次 OpenableColumns
        if (total <= 13L && scheme == "content") {
            total = runCatching {
                appContext.contentResolver.query(
                    uri, arrayOf(OpenableColumns.SIZE), null, null, null
                )?.use { c -> if (c.moveToFirst()) c.getLong(0) else -1L } ?: -1L
            }.getOrDefault(-1L)
        }

        val sourceFlags = if (isFlv) buf[4].toInt() and 0xFF else 5
        val header = synthesizeHeader(sourceFlags)

        var videoConfig: ByteArray? = null
        var audioConfig: ByteArray? = null
        val configTags = mutableListOf<ByteArray>()
        val anchors = mutableListOf<FlvAnchor>()
        var maxTs = 0L
        var maxTsOffset = 13L
        var tailMaxTs = -1L
        var amfDurationMs = -1L

        if (isFlv) {
            var p = 13
            while (p + 15 <= filled) {
                val type = buf[p].toInt() and 0x1F
                val size = u24(buf, p + 1)
                if (size <= 0 || size > MAX_TAG_SIZE) break
                val next = p + 11 + size + 4
                if (next > filled) break
                if (u32(buf, p + 11 + size) != 11L + size) break

                val ts = tagTimestamp(buf, p)
                if (ts > maxTs) {
                    maxTs = ts
                    maxTsOffset = p.toLong()
                }
                if (type == 18 && amfDurationMs < 0) {
                    amfDurationMs = findAmfDuration(buf, p + 11, size)
                }
                if (type == 9 && size >= 2 && videoConfig == null &&
                    (buf[p + 11].toInt() and 0x0F) == 7 &&
                    (buf[p + 12].toInt() and 0xFF) == 0
                ) {
                    videoConfig = zeroTimestamp(buf.copyOfRange(p, next))
                    configTags += videoConfig
                }
                if (type == 8 && size >= 2 && audioConfig == null &&
                    ((buf[p + 11].toInt() shr 4) and 0x0F) == 10 &&
                    (buf[p + 12].toInt() and 0xFF) == 0
                ) {
                    audioConfig = zeroTimestamp(buf.copyOfRange(p, next))
                    configTags += audioConfig
                }
                if (type == 9 && size >= 1 && ((buf[p + 11].toInt() shr 4) and 0x0F) == 1) {
                    anchors += FlvAnchor(ts, p.toLong())
                }
                p = next
            }
        }

        // 采样锚点是定位精度的关键：完全没有采样时 VBR 视频的线性估算会偏 100 秒以上，
        // 而且小窗口覆盖不到一个 GOP（找不到关键帧）。但采样请求必须少：
        // 省流 2 个 128KB 窗口（共 256KB / 2 请求），本地才读文件尾 + 4 个窗口。
        if (total > 13L) {
            if (!economical) {
                val tail = readWindow(max(13L, total - TAIL_BYTES), TAIL_BYTES)
                val tp = alignTag(tail.buf, tail.filled)
                if (tp >= 0) {
                    var q = tp
                    while (q + 15 <= tail.filled) {
                        val size = u24(tail.buf, q + 1)
                        if (size <= 0 || size > MAX_TAG_SIZE) break
                        val next = q + 11 + size + 4
                        if (next > tail.filled) break
                        if (u32(tail.buf, q + 11 + size) != 11L + size) break
                        val ts = tagTimestamp(tail.buf, q)
                        if (ts > maxTs) {
                            maxTs = ts
                            maxTsOffset = tail.start + q
                        }
                        if (ts > tailMaxTs) tailMaxTs = ts
                        q = next
                    }
                }
            }
            val samples = if (economical) 2 else 4
            val sampleBytes = if (economical) SAMPLE_BYTES else SAMPLE_BYTES_LOCAL
            if (economical && samples == 2) {
                // 采样串行化：并行两个窗口 + 播放流并发时 NAS 偶发 401
                // （并发连接上限/瞬时拒绝，真机复现），串行重试虽有兜底
                // 但重试时播放流仍在，仍可能 401。改为一开始就串行，
                // 失败再串行重试一次（间隔 300ms 等连接释放）。
                for (i in 1..samples) {
                    val center = 13L + (total - 13L) * i / (samples + 1)
                    var win: Window? = null
                    for (attempt in 0..1) {
                        win = runCatching {
                            readWindow(max(13L, center - sampleBytes / 2), sampleBytes)
                        }.onFailure {
                            DebugLog.log(
                                "REMUX",
                                "采样窗口 " + i + if (attempt == 0) " 读取失败，串行重试" else " 重试仍失败",
                                it
                            )
                        }.getOrNull()
                        if (win != null) break
                        if (attempt == 0) {
                            Thread.interrupted()
                            runCatching { Thread.sleep(300L) }
                            Thread.interrupted()
                        }
                    }
                    win?.let { processSample(it, anchors) }
                }
            } else {
                for (i in 1..samples) {
                    val center = 13L + (total - 13L) * i / (samples + 1)
                    val win = readWindow(max(13L, center - sampleBytes / 2), sampleBytes)
                    processSample(win, anchors)
                }
            }
        }

        // 只有真正读到文件尾才能用实测时间；否则优先信 onMetaData.duration。
        // 头部 tag 的时间戳接近 0，绝不能参与 duration 判定。
        val durationMs = when {
            tailMaxTs > 0L -> tailMaxTs
            amfDurationMs > 0L -> amfDurationMs
            maxTs > 0L -> maxTs
            total > 13L -> (total / 300_000.0 * 1000.0).toLong()
            else -> 0L
        }.coerceAtLeast(1_000L)

        val endOffset = if (tailMaxTs > 0L && maxTsOffset > 13L) maxTsOffset else max(13L, total)
        anchors += FlvAnchor(0L, 13L)
        anchors += FlvAnchor(max(durationMs, maxTs), max(13L, endOffset))
        val normalized = normalizeAnchors(anchors)

        val prefix = ByteArray(header.size + configTags.sumOf { it.size })
        System.arraycopy(header, 0, prefix, 0, header.size)
        var at = header.size
        for (tag in configTags) {
            System.arraycopy(tag, 0, prefix, at, tag.size)
            at += tag.size
        }

        DebugLog.log(
            "REMUX",
            "索引阶段：头部 " + HEAD_BYTES / 1024 + "KB，省流=" + economical +
                "，耗时 " + (System.currentTimeMillis() - started) + "ms"
        )
        return FlvIndex(
            totalLength = total,
            durationMs = durationMs,
            header = header,
            prefix = prefix,
            anchors = normalized,
            valid = isFlv && total > 13L
        )
    }

    /** 按字节偏移排序，只保留时间也递增的点，保证插值曲线单调 */
    private fun normalizeAnchors(src: List<FlvAnchor>): List<FlvAnchor> {
        val sorted = src.filter { it.timeMs >= 0L && it.offset >= 13L }.sortedBy { it.offset }
        val out = mutableListOf<FlvAnchor>()
        for (a in sorted) {
            val last = out.lastOrNull()
            if (last == null || (a.timeMs > last.timeMs && a.offset > last.offset)) out += a
        }
        if (out.isEmpty()) out += FlvAnchor(0L, 13L)
        return out
    }

    /** 用锚点做分段线性插值；目标落在区间外时用最近的斜率外推 */
    private fun interpolate(
        anchors: List<FlvAnchor>,
        targetMs: Long,
        total: Long,
        durationMs: Long
    ): Long {
        val pts = if (anchors.size < 2) {
            listOf(FlvAnchor(0L, 13L), FlvAnchor(durationMs, max(13L, total)))
        } else anchors.sortedBy { it.timeMs }

        var low: FlvAnchor? = null
        var high: FlvAnchor? = null
        for (i in 0 until pts.lastIndex) {
            val a = pts[i]
            val b = pts[i + 1]
            if (a.timeMs <= targetMs && b.timeMs >= targetMs && b.offset >= a.offset) {
                low = a
                high = b
                break
            }
        }
        val lo = low ?: pts.first()
        val hi = high ?: pts.last()
        val span = hi.timeMs - lo.timeMs
        val value = if (span > 0) {
            val ratio = ((targetMs - lo.timeMs).toDouble() / span.toDouble()).coerceIn(0.0, 1.0)
            lo.offset + ((hi.offset - lo.offset) * ratio).toLong()
        } else {
            13L + ((targetMs.toDouble() / durationMs.coerceAtLeast(1L)) * (total - 13L)).toLong()
        }
        return value.coerceIn(13L, max(13L, total - 1))
    }

    /** 采样点只用于「时间 ↔ 字节」曲线，绝不拿来当结束时间。
     *  窗口已经读回来了，把里面全部关键帧都收为锚点（零额外请求），
     *  插值曲线更贴 VBR 实际码率，拖动首轮命中率更高。 */
    private fun processSample(win: Window, anchors: MutableList<FlvAnchor>) {
        val sp = alignTag(win.buf, win.filled)
        if (sp < 0) return
        anchors += FlvAnchor(tagTimestamp(win.buf, sp), win.start + sp)
        val hits = scanKeyframes(win, sp)
        anchors += hits
        knownKeyframes = FlvLogic.mergeKnown(knownKeyframes, hits)
    }

    /** 列出窗口 tag 链里的全部 video 关键帧，由 locate 挑最合适的那个 */
    private fun scanKeyframes(win: Window, from: Int): List<FlvAnchor> {
        val out = mutableListOf<FlvAnchor>()
        var q = from
        while (q + 15 <= win.filled) {
            val type = win.buf[q].toInt() and 0x1F
            val size = u24(win.buf, q + 1)
            if (size <= 0 || size > MAX_TAG_SIZE) break
            val next = q + 11 + size + 4
            if (next > win.filled) break
            if (u32(win.buf, q + 11 + size) != 11L + size) break
            if (type == 9 && size >= 1 && ((win.buf[q + 11].toInt() shr 4) and 0x0F) == 1) {
                out += FlvAnchor(tagTimestamp(win.buf, q), win.start + q)
            }
            q = next
        }
        return out
    }

    // ------------------------------------------------------------ 底层读取

    private class Head(val buf: ByteArray, val filled: Int, val total: Long)

    private class Window(val start: Long, val buf: ByteArray, val filled: Int)

    /**
     * 读文件头并同时拿到总长。
     *
     * HTTP(S)：直接发 `Range: bytes=0-65535`，从 206 的 `Content-Range` 解析总长。
     * 这一个请求就替代了 v3.5 的「整文件 GET 拿长度 + 256KB 头」。
     * SMB / content：DataSource 的 open() 本身就能报总长，且随机读不会拉整个文件。
     */
    private fun readHead(want: Int): Head {
        if (scheme == "http" || scheme == "https") {
            val result = runCatching { readHeadHttp(want) }
            if (result.isSuccess) return result.getOrThrow()
            DebugLog.log("REMUX", "Range 探测失败，改用 DataSource 读头", result.exceptionOrNull())
        }
        return readHeadGeneric(want)
    }

    private fun readHeadHttp(want: Int): Head {
        val client = HttpClients.createFast(server)
        val request = Request.Builder()
            .url(uri.toString())
            .header("Range", "bytes=0-" + (want - 1))
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful && response.code != 206) {
                throw IllegalStateException("HTTP " + response.code)
            }
            val contentRange = response.header("Content-Range")
            // bytes 0-65535/958664779 → 958664779
            val total = contentRange?.substringAfterLast('/')?.trim()?.toLongOrNull()
                ?: response.header("Content-Length")?.toLongOrNull()
                ?: -1L
            if (response.code == 200) {
                DebugLog.log("REMUX", "服务器忽略了 Range，按 Content-Length 取总长")
            }
            val body = response.body ?: throw IllegalStateException("HTTP 响应没有 body")
            val buf = ByteArray(want)
            var filled = 0
            body.byteStream().use { stream ->
                while (filled < want) {
                    val n = stream.read(buf, filled, want - filled)
                    if (n <= 0) break
                    filled += n
                }
            }
            readBytes.addAndGet(filled.toLong())
            readCount.incrementAndGet()
            return Head(buf, filled, total)
        }
    }

    private fun readHeadGeneric(want: Int): Head {
        val isSmb = scheme == "smb"
        val builder = DataSpec.Builder().setUri(uri).setPosition(0L)
        // SMB 随机读：不指定 length 才能从 open() 拿到文件总长，且不会传输整个文件
        if (!isSmb) builder.setLength(want.toLong())
        val ds = baseFactory.createDataSource()
        val buf = ByteArray(want)
        var filled = 0
        var reported = -1L
        try {
            reported = ds.open(builder.build())
            while (filled < want) {
                val n = ds.read(buf, filled, want - filled)
                if (n <= 0) break
                filled += n
            }
        } finally {
            runCatching { ds.close() }
        }
        readBytes.addAndGet(filled.toLong())
        readCount.incrementAndGet()
        return Head(buf, filled, if (isSmb && reported > 13L) reported else -1L)
    }

    /** 所有探测窗口都带 length（HTTP 上是 Range），绝不发起整文件 GET */
    private fun readWindow(start: Long, want: Int): Window {
        val spec = DataSpec.Builder()
            .setUri(uri)
            .setPosition(start)
            .setLength(want.toLong())
            .build()
        val ds = baseFactory.createDataSource()
        val buf = ByteArray(want)
        var filled = 0
        try {
            ds.open(spec)
            while (filled < want) {
                val n = ds.read(buf, filled, want - filled)
                if (n <= 0) break
                filled += n
            }
        } finally {
            runCatching { ds.close() }
        }
        readBytes.addAndGet(filled.toLong())
        readCount.incrementAndGet()
        return Window(start, buf, filled)
    }

    /** 在任意字节位置找到自洽的 FLV tag 头：PreviousTagSize == 11 + DataSize */
    private fun alignTag(buf: ByteArray, filled: Int): Int {
        var i = 0
        val limit = filled - 16
        while (i < limit) {
            val type = buf[i].toInt() and 0x1F
            if (type == 8 || type == 9 || type == 18) {
                if (buf[i + 8] == 0.toByte() && buf[i + 9] == 0.toByte() &&
                    buf[i + 10] == 0.toByte()
                ) {
                    val size = u24(buf, i + 1)
                    if (size > 0 && size <= MAX_TAG_SIZE) {
                        val next = i + 11 + size
                        if (next + 4 <= filled && u32(buf, next) == 11L + size) {
                            val nextType = if (next + 4 < filled) {
                                buf[next + 4].toInt() and 0x1F
                            } else 0
                            if (next + 4 >= filled || nextType == 8 || nextType == 9 ||
                                nextType == 18
                            ) {
                                return i
                            }
                        }
                    }
                }
            }
            i++
        }
        return -1
    }

    /** 从 onMetaData 的 AMF0 里粗暴地找 duration 数字，找不到返回 -1 */
    private fun findAmfDuration(buf: ByteArray, from: Int, size: Int): Long {
        val end = min(buf.size, from + size)
        var i = from
        while (i + 10 < end) {
            if (buf[i] == 'd'.code.toByte() && buf[i + 1] == 'u'.code.toByte() &&
                buf[i + 2] == 'r'.code.toByte() && buf[i + 3] == 'a'.code.toByte() &&
                buf[i + 4] == 't'.code.toByte() && buf[i + 5] == 'i'.code.toByte() &&
                buf[i + 6] == 'o'.code.toByte() && buf[i + 7] == 'n'.code.toByte() &&
                (buf[i + 8].toInt() and 0xFF) == 0x00
            ) {
                // AMF0 number：类型标记 0x00 后面紧跟 8 字节 big-endian double
                if (i + 17 > end) return -1L
                var bits = 0L
                for (b in 9..16) {
                    bits = (bits shl 8) or (buf[i + b].toLong() and 0xFFL)
                }
                val seconds = java.lang.Double.longBitsToDouble(bits)
                if (seconds in 0.1..1.0e8) return (seconds * 1000.0).toLong()
            }
            i++
        }
        return -1L
    }

    private fun zeroTimestamp(raw: ByteArray): ByteArray {
        val out = raw.copyOf()
        for (i in 4..7) out[i] = 0
        return out
    }

    private fun synthesizeHeader(flags: Int): ByteArray {
        // sniff() 会拒绝 0xFA 里任一置位的 flags，只保留 audio(4) / video(1) 两位
        val safe = (flags and 0x05).takeIf { it != 0 } ?: 5
        return byteArrayOf(
            'F'.code.toByte(), 'L'.code.toByte(), 'V'.code.toByte(),
            1, safe.toByte(),
            0, 0, 0, 9,
            0, 0, 0, 0
        )
    }

    private fun fallbackHeader(): ByteArray = synthesizeHeader(5)

    private fun tagTimestamp(buf: ByteArray, p: Int): Long =
        ((buf[p + 4].toLong() and 0xFFL) shl 16) or
            ((buf[p + 5].toLong() and 0xFFL) shl 8) or
            (buf[p + 6].toLong() and 0xFFL) or
            ((buf[p + 7].toLong() and 0xFFL) shl 24)

    private fun u24(buf: ByteArray, i: Int): Int =
        ((buf[i].toInt() and 0xFF) shl 16) or
            ((buf[i + 1].toInt() and 0xFF) shl 8) or
            (buf[i + 2].toInt() and 0xFF)

    private fun u32(buf: ByteArray, i: Int): Long =
        ((buf[i].toLong() and 0xFFL) shl 24) or
            ((buf[i + 1].toLong() and 0xFFL) shl 16) or
            ((buf[i + 2].toLong() and 0xFFL) shl 8) or
            (buf[i + 3].toLong() and 0xFFL)

    /** 切后台/旋转时 executor.shutdownNow() 会打断 OkHttp，属于正常取消而非失败 */
    private fun isCancellation(t: Throwable): Boolean {
        var c: Throwable? = t
        var depth = 0
        while (c != null && depth++ < 8) {
            if (c is InterruptedIOException || c is InterruptedException) return true
            if (c.message?.contains("interrupted", ignoreCase = true) == true) return true
            c = c.cause
        }
        return false
    }

    companion object {
        const val FLV_HEADER_SIZE = 13L
        private const val MAX_TAG_SIZE = 8 * 1024 * 1024
        private const val MAX_RETRY = 3
        private const val HEAD_BYTES = 64 * 1024
        private const val TAIL_BYTES = 48 * 1024
        private const val SAMPLE_BYTES = 128 * 1024
        private const val SAMPLE_BYTES_LOCAL = 64 * 1024
        private const val WINDOW_BYTES = 2 * 1024 * 1024
        private const val WINDOW_BEFORE = 1_330_000L
        private const val HIT_TOLERANCE_MS = 15_000L
    }
}

/**
 * 输出一条「从关键帧开始、时间戳归零」的合法 FLV 流。
 *
 * 关键点：
 *  - 开头补 FLV 头 + 解码配置 tag，解码器才有 SPS/PPS、AAC ASC；
 *  - 每个 tag 的时间戳减去起点时间，播放器时间轴从 0 开始；
 *  - 丢掉时间戳早于起点的残留 tag，以及脚本 tag（里面旧 keyframes 表的字节偏移已失效）；
 *  - 音视频 payload 一个字节都不改，不解码、不重编码，纯转封装。
 */
@UnstableApi
class FlvRemuxDataSource(
    private val baseFactory: DataSource.Factory,
    private val uri: Uri,
    private val start: FlvStart,
    private val prefix: ByteArray
) : DataSource {

    private val listeners = mutableListOf<TransferListener>()
    private var upstream: DataSource? = null
    private var pending: ByteArray = prefix
    /**
     * pending 里的**有效**字节数。tagOut 是复用缓冲（只扩容、不缩容），
     * 绝大多数 tag 远小于 64KB；若用 pending.size 判断剩余，就会在每个 tag 之后
     * 把 tagOut 尾部的旧数据 / 全 0 当成流内容输出，FlvExtractor 随即读到
     * type=0、size=0 的假 tag 头，解码器拿不到连续样本，播放器一直 BUFFERING。
     */
    private var pendingSize = prefix.size
    private var pendingAt = 0
    private var servedBytes = 0L
    private var servedTags = 0
    private val tagHeader = ByteArray(11)
    private var tagOut = ByteArray(64 * 1024)
    // 上游按大块读，避免 SMB 上每个 tag 拆成两次远程 read；512KB 比 128KB 少 4 倍读往返
    private val chunk = ByteArray(512 * 1024)
    private var chunkLen = 0
    private var chunkAt = 0
    private var skipFirst = 0
    private var finished = false
    private var readIllegalHeader = false

    override fun addTransferListener(transferListener: TransferListener) {
        listeners += transferListener
    }

    override fun open(dataSpec: DataSpec): Long {
        // ProgressiveMediaSource 第一次总是从 0 打开；真正的偏移由 start 决定。
        // 从头播放时改用 position=0 + 跳过 13 字节：部分 NAS 会忽略 Range: bytes=13-
        // 并返回整个文件，那时按 position=13 解析就会把原始 FLV 头当成 tag 头。
        val upstreamStart = if (start.offset <= 13L) 0L else start.offset
        skipFirst = if (start.offset <= 13L) 13 else 0
        val spec = DataSpec.Builder()
            .setUri(uri)
            .setPosition(upstreamStart)
            .build()
        val ds = baseFactory.createDataSource()
        listeners.forEach { runCatching { ds.addTransferListener(it) } }
        val reported = try {
            ds.open(spec)
        } catch (e: Exception) {
            runCatching { ds.close() }
            throw e
        }
        upstream = ds
        pending = prefix
        pendingSize = prefix.size
        pendingAt = 0
        servedBytes = 0L
        servedTags = 0
        readIllegalHeader = false
        chunkLen = 0
        chunkAt = 0
        finished = false
        DebugLog.log(
            "REMUX",
            "转封装流打开：起点 " + start.offset + " 字节 / " + start.timeMs / 1000 +
                "s，上游长度 " + reported + "，注入头 " + prefix.size + " 字节"
        )
        // 报一个「剩余长度 + 注入的头长度」的上界：DefaultExtractorInput 会按这个长度
        // 截断读取，若只报原始剩余长度，注入的 prefix 会把文件尾几个 tag 挤掉
        return if (reported >= 0L) reported + prefix.size else C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, readLength: Int): Int {
        if (readLength == 0) return 0
        if (pendingAt < pendingSize) {
            val n = min(readLength, pendingSize - pendingAt)
            System.arraycopy(pending, pendingAt, buffer, offset, n)
            pendingAt += n
            servedBytes += n
            return n
        }
        if (finished) return C.RESULT_END_OF_INPUT

        val ds = upstream ?: return C.RESULT_END_OF_INPUT
        if (skipFirst > 0) {
            val discard = ByteArray(skipFirst)
            if (!readFully(ds, discard, 0, skipFirst)) {
                finished = true
                return C.RESULT_END_OF_INPUT
            }
            skipFirst = 0
        }
        while (true) {
            if (!readFully(ds, tagHeader, 0, 11)) {
                finished = true
                return C.RESULT_END_OF_INPUT
            }
            val type = tagHeader[0].toInt() and 0x1F
            val size = ((tagHeader[1].toInt() and 0xFF) shl 16) or
                ((tagHeader[2].toInt() and 0xFF) shl 8) or
                (tagHeader[3].toInt() and 0xFF)
            if ((type != 8 && type != 9 && type != 18) || size <= 0 || size > MAX_TAG_SIZE) {
                DebugLog.log(
                    "REMUX",
                    "转封装流读到非法 tag 头（type=" + type + " size=" + size +
                        "），起点 " + start.offset + " 字节可能不在 tag 边界"
                )
                readIllegalHeader = true
                finished = true
                return C.RESULT_END_OF_INPUT
            }
            val total = 11 + size + 4
            if (tagOut.size < total) tagOut = ByteArray(total)
            System.arraycopy(tagHeader, 0, tagOut, 0, 11)
            if (!readFully(ds, tagOut, 11, size + 4)) {
                finished = true
                return C.RESULT_END_OF_INPUT
            }

            // 旧 onMetaData 里的 keyframes 偏移对应的是原文件，留着会让播放器再次误判
            if (type == 18) continue

            val ts = ((tagOut[4].toLong() and 0xFFL) shl 16) or
                ((tagOut[5].toLong() and 0xFFL) shl 8) or
                (tagOut[6].toLong() and 0xFFL) or
                ((tagOut[7].toLong() and 0xFFL) shl 24)
            if (ts < start.timeMs) continue

            val rebased = ts - start.timeMs
            tagOut[4] = ((rebased shr 16) and 0xFFL).toByte()
            tagOut[5] = ((rebased shr 8) and 0xFFL).toByte()
            tagOut[6] = (rebased and 0xFFL).toByte()
            tagOut[7] = ((rebased shr 24) and 0xFFL).toByte()
            // PreviousTagSize 仍是 11 + size，保持不变

            pending = tagOut
            // 只把本 tag 的 total 字节算作有效数据，tagOut 尾部绝不能泄漏到输出流里
            pendingSize = total
            val n = min(readLength, total)
            System.arraycopy(tagOut, 0, buffer, offset, n)
            pendingAt = n
            servedBytes += n
            servedTags++
            return n
        }
    }

    private fun readFully(ds: DataSource, out: ByteArray, offset: Int, length: Int): Boolean {
        var filled = 0
        while (filled < length) {
            if (chunkAt < chunkLen) {
                val n = min(length - filled, chunkLen - chunkAt)
                System.arraycopy(chunk, chunkAt, out, offset + filled, n)
                chunkAt += n
                filled += n
            } else {
                val n = ds.read(chunk, 0, chunk.size)
                if (n <= 0) return false
                chunkLen = n
                chunkAt = 0
            }
        }
        return true
    }

    override fun getUri(): Uri? = upstream?.uri ?: uri

    override fun close() {
        DebugLog.log(
            "REMUX",
            "转封装流关闭：输出 " + servedBytes / 1024 + "KB / " + servedTags +
                " 个 tag，finished=" + finished + "，非法头=" + readIllegalHeader
        )
        val ds = upstream
        upstream = null
        pendingAt = 0
        pendingSize = 0
        runCatching { ds?.close() }
    }

    private companion object {
        const val MAX_TAG_SIZE = 8 * 1024 * 1024
    }
}
