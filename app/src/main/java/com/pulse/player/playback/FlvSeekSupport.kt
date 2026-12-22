package com.pulse.player.playback

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.flv.FlvExtractor
import com.pulse.player.data.DebugLog
import com.pulse.player.data.ServerConfig
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * 让「没有关键帧索引的 FLV」也能拖动进度条。
 *
 * 背景：FLV 的快进依赖 onMetaData 里的 keyframes 表。直播录制 / 转封装出来的 FLV 经常没有这张表，
 * media3 的 FlvExtractor 会把它标成 Unseekable，于是 seekTo() 一律跳回文件开头——这正是用户看到的现象，
 * 和解码器无关，加 FFmpeg 也修不好（缺的是索引不是解码能力）。
 *
 * 做法：不改动文件，在播放器外部按需为 FLV 建一份关键帧表。
 *  1. [IndexedFlvExtractor] 包住 FlvExtractor，在它输出 Unseekable 时换成 [FlvSeekMap]；
 *  2. 用户拖到某个时间点时，[FlvSession] 按「时间 / 时长 × 文件大小」估算字节偏移，
 *     再用独立 DataSource 读那一小段（默认 3 MB），从里面找出真正的 FLV tag 边界和 video 关键帧；
 *  3. 关键帧的 (时间戳, 绝对字节偏移) 存进表里，SeekMap 把它交回播放器，播放器按字节偏移重新打开数据源，
 *     FlvExtractor 从 tag 头开始读，画面就能正常接上；
 *  4. 估算有偏差时会用扫到的帧做一次线性外推再扫一遍；扫描结果缓存，同一位置第二次拖动是瞬时的。
 */
@UnstableApi
class FlvSession(
    private val context: Context,
    private val server: ServerConfig?,
    uriString: String,
    var enabled: Boolean = true
) {

    data class Keyframe(val timeUs: Long, val offset: Long)

    @Volatile
    var uri: Uri? = Uri.parse(uriString)

    /** 整个文件的字节长度，由第一次 DataSource.open 报告 */
    @Volatile
    var length: Long = -1L

    @Volatile
    var durationUs: Long = C.TIME_UNSET

    /** 后台扫描补上索引后回调，参数是当初请求的目标时间（微秒） */
    var onIndexReady: ((Long) -> Unit)? = null

    private val frames = mutableListOf<Keyframe>()
    private val frameLock = Any()
    private val inFlight = ConcurrentHashMap<Long, CountDownLatch>()
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pulse-flv-index").apply { isDaemon = true }
    }

    /** 记录文件总长：seek 时 open 报的是剩余长度，加上 position 才是总长 */
    fun noteOpen(dataSpec: DataSpec, openedLength: Long) {
        uri = dataSpec.uri
        if (openedLength >= 0) {
            val total = dataSpec.position + openedLength
            if (total > length) length = total
        }
    }

    /** 切到播放列表里的下一个视频：索引、长度、时长都要跟着换 */
    fun reset(uriString: String) {
        uri = Uri.parse(uriString)
        length = -1L
        durationUs = C.TIME_UNSET
        synchronized(frameLock) { frames.clear() }
        inFlight.clear()
    }

    fun shutdown() {
        executor.shutdownNow()
        inFlight.clear()
        onIndexReady = null
    }

    /** 找离目标时间最近的关键帧；超过 20 秒视为没命中，还要继续扫 */
    fun nearest(timeUs: Long): Keyframe? {
        val snap = snapshot()
        var best: Keyframe? = null
        var bestDelta = Long.MAX_VALUE
        for (f in snap) {
            val delta = abs(f.timeUs - timeUs)
            if (delta < bestDelta) {
                bestDelta = delta
                best = f
            }
        }
        return best?.takeIf { bestDelta <= HIT_WINDOW_US }
    }

    private fun closestAny(timeUs: Long): Keyframe? {
        val snap = snapshot()
        var best: Keyframe? = null
        var bestDelta = Long.MAX_VALUE
        for (f in snap) {
            val delta = abs(f.timeUs - timeUs)
            if (delta < bestDelta) {
                bestDelta = delta
                best = f
            }
        }
        return best
    }

    private fun snapshot(): List<Keyframe> = synchronized(frameLock) { frames.toList() }

    /** 按恒定码率粗估目标时间所在的字节位置 */
    fun estimateOffset(timeUs: Long, durationUs: Long): Long {
        val len = length
        if (len <= FIRST_TAG_OFFSET || durationUs <= 0) return FIRST_TAG_OFFSET
        val ratio = (timeUs.toDouble() / durationUs.toDouble()).coerceIn(0.0, 1.0)
        return (FIRST_TAG_OFFSET + (len - FIRST_TAG_OFFSET) * ratio).toLong()
            .coerceIn(FIRST_TAG_OFFSET, (len - 1).coerceAtLeast(FIRST_TAG_OFFSET))
    }

    /** 时长元数据缺失时，按 300 KB/s 粗估，至少让估算能落在文件中间而不是开头 */
    fun guessDurationUs(): Long {
        if (durationUs != C.TIME_UNSET && durationUs > 0) return durationUs
        val len = length
        if (len <= 0) return C.TIME_UNSET
        return (len / 300_000.0 * 1_000_000.0).toLong()
    }

    /**
     * 提交一次按需扫描，最多等 [waitMs] 毫秒。
     * 等待发生在播放线程（不是 UI 线程），本地文件通常几十毫秒，局域网 1 秒内。
     * 超时也不丢结果：扫描线程结束后会通过 [onIndexReady] 通知页面自动补一次 seek。
     */
    fun scanNear(timeUs: Long, offset: Long, waitMs: Long = 1_500L): Keyframe? {
        val key = timeUs / 500_000L // 0.5 秒粒度去重
        if (executor.isShutdown) return nearest(timeUs)
        val newLatch = CountDownLatch(1)
        val existing = inFlight.putIfAbsent(key, newLatch)
        if (existing == null) {
            val submitted = runCatching {
                executor.execute {
                    try {
                        scanWindow(timeUs, offset)
                    } catch (_: Exception) {
                        // 网络断了 / Range 不支持，就保持原行为，不影响播放
                    } finally {
                        inFlight.remove(key)
                        newLatch.countDown()
                        if (nearest(timeUs) != null) onIndexReady?.invoke(timeUs)
                    }
                }
            }
            if (submitted.isFailure) {
                inFlight.remove(key)
                newLatch.countDown()
                return nearest(timeUs)
            }
        }
        val latch = existing ?: newLatch
        runCatching { latch.await(waitMs, TimeUnit.MILLISECONDS) }
        return nearest(timeUs)
    }

    /** 最多两轮：估算 → 扫描 → 用扫到的帧重新插值 → 再扫 */
    private fun scanWindow(targetTimeUs: Long, firstOffset: Long) {
        var cursor = firstOffset
        repeat(2) {
            if (!readAndCollect(cursor)) return
            val anchor = closestAny(targetTimeUs) ?: return
            if (abs(anchor.timeUs - targetTimeUs) < 8_000_000L) return
            val len = length
            if (len <= FIRST_TAG_OFFSET || anchor.timeUs <= 0) return
            val ratio = targetTimeUs.toDouble() / anchor.timeUs.toDouble()
            val next = (FIRST_TAG_OFFSET + (anchor.offset - FIRST_TAG_OFFSET) * ratio)
                .toLong().coerceIn(FIRST_TAG_OFFSET, len - 1)
            if (abs(next - cursor) < 128 * 1024) return
            cursor = next
        }
    }

    /** 读一个窗口，校验 FLV tag 边界，把所有 video 关键帧收进表里 */
    private fun readAndCollect(offset: Long): Boolean {
        val u = uri ?: return false
        val start = (offset - 96 * 1024).coerceAtLeast(FIRST_TAG_OFFSET)
        val want = WINDOW_BYTES
        val spec = DataSpec.Builder()
            .setUri(u)
            .setPosition(start)
            .setLength(want.toLong())
            .build()
        // 扫描专用数据源：不带 session，避免把 3 MB 的窗口长度误记成文件总长
        val ds: DataSource =
            SchemeDispatchDataSource.factory(context.applicationContext, server).createDataSource()
        val buf = ByteArray(want)
        var filled = 0
        try {
            ds.open(spec)
            while (filled < buf.size) {
                val n = ds.read(buf, filled, buf.size - filled)
                if (n <= 0) break
                filled += n
            }
        } finally {
            runCatching { ds.close() }
        }
        if (filled < 32) return false

        var p = alignTag(buf, filled)
        if (p < 0) return false
        val found = mutableListOf<Keyframe>()
        while (p + 15 <= filled) {
            val type = buf[p].toInt() and 0x1F
            val size = u24(buf, p + 1)
            if (size <= 0 || size > 8_000_000) break
            val next = p + 11 + size + 4
            if (next > filled) break
            if (type == 9) { // VIDEO tag
                val frameType = (buf[p + 11].toInt() shr 4) and 0x0F
                if (frameType == 1) { // keyframe
                    val tsMs = ((buf[p + 4].toLong() and 0xFFL) shl 16) or
                        ((buf[p + 5].toLong() and 0xFFL) shl 8) or
                        (buf[p + 6].toLong() and 0xFFL) or
                        ((buf[p + 7].toLong() and 0xFFL) shl 24)
                    found += Keyframe(tsMs * 1000L, start + p)
                }
            }
            p = next
        }
        if (found.isEmpty()) return false

        synchronized(frameLock) {
            for (f in found) {
                if (frames.none { abs(it.offset - f.offset) < 64L }) frames += f
            }
            frames.sortBy { it.timeUs }
        }
        val last = found.last().timeUs
        if (durationUs == C.TIME_UNSET || last > durationUs) durationUs = last
        DebugLog.log(
            "FLV",
            "索引扫描：窗口起点 " + start + "，读到 " + filled + " 字节，新增 " +
                found.size + " 个关键帧，时间 " +
                found.first().timeUs / 1_000_000 + "s ~ " + last / 1_000_000 + "s"
        )
        return true
    }

    /** 估算偏移不一定落在 tag 头上，先在窗口里找一个自洽的 tag 边界 */
    private fun alignTag(buf: ByteArray, filled: Int): Int {
        var i = 0
        val limit = filled - 16
        while (i < limit) {
            val type = buf[i].toInt() and 0x1F
            if (type == 8 || type == 9 || type == 18) {
                if (buf[i + 8] == 0.toByte() && buf[i + 9] == 0.toByte() && buf[i + 10] == 0.toByte()) {
                    val size = u24(buf, i + 1)
                    if (size > 0 && size <= 8_000_000) {
                        val next = i + 11 + size
                        if (next + 4 <= filled && u32(buf, next) == 11L + size) {
                            val nextType = if (next + 4 < filled) buf[next + 4].toInt() and 0x1F else 0
                            if (next + 4 >= filled ||
                                nextType == 8 || nextType == 9 || nextType == 18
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

    private fun u24(buf: ByteArray, i: Int): Int =
        ((buf[i].toInt() and 0xFF) shl 16) or
            ((buf[i + 1].toInt() and 0xFF) shl 8) or
            (buf[i + 2].toInt() and 0xFF)

    private fun u32(buf: ByteArray, i: Int): Long =
        ((buf[i].toLong() and 0xFFL) shl 24) or
            ((buf[i + 1].toLong() and 0xFFL) shl 16) or
            ((buf[i + 2].toLong() and 0xFFL) shl 8) or
            (buf[i + 3].toLong() and 0xFFL)

    companion object {
        /** FLV header(9) + PreviousTagSize0(4) */
        const val FIRST_TAG_OFFSET = 13L
        private const val WINDOW_BYTES = 3 * 1024 * 1024
        private const val HIT_WINDOW_US = 20_000_000L // 20 秒
    }
}

/** 交给播放器的 SeekMap：有精确帧就用精确帧，没有就现场扫，扫不到则先回起点等补跳 */
@UnstableApi
class FlvSeekMap(
    private val originalDurationUs: Long,
    private val session: FlvSession
) : SeekMap {

    override fun isSeekable(): Boolean = true

    override fun getDurationUs(): Long =
        if (originalDurationUs != C.TIME_UNSET) originalDurationUs else session.guessDurationUs()

    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
        session.nearest(timeUs)?.let {
            return SeekMap.SeekPoints(SeekPoint(it.timeUs, it.offset))
        }
        val duration = getDurationUs()
        val estimated = session.estimateOffset(timeUs, duration)
        val scanned = session.scanNear(timeUs, estimated)
        if (scanned != null) {
            return SeekMap.SeekPoints(SeekPoint(scanned.timeUs, scanned.offset))
        }
        // 扫描还没回来：先回起点，后台完成后 onIndexReady 会自动补跳到目标位置
        return SeekMap.SeekPoints(SeekPoint(0L, FlvSession.FIRST_TAG_OFFSET))
    }
}

/** 包住 FlvExtractor，只把「不可寻址」的那一次 seekMap 输出换成我们的 */
@UnstableApi
class IndexedFlvExtractor(
    private val delegate: FlvExtractor,
    private val session: FlvSession
) : Extractor {

    override fun sniff(input: ExtractorInput): Boolean = delegate.sniff(input)

    override fun init(output: ExtractorOutput) {
        delegate.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = output.track(id, type)

            override fun endTracks() = output.endTracks()

            override fun seekMap(seekMap: SeekMap) {
                val replacement = if (session.enabled && !seekMap.isSeekable) {
                    if (session.durationUs == C.TIME_UNSET &&
                        seekMap.durationUs != C.TIME_UNSET
                    ) {
                        session.durationUs = seekMap.durationUs
                    }
                    DebugLog.log(
                        "FLV",
                        "FLV 缺少 keyframes 索引（时长 " +
                            seekMap.durationUs / 1_000_000 + "s），启用按需关键帧寻址"
                    )
                    FlvSeekMap(seekMap.durationUs, session)
                } else {
                    seekMap
                }
                output.seekMap(replacement)
            }
        })
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int =
        delegate.read(input, seekPosition)

    override fun seek(position: Long, timeUs: Long) = delegate.seek(position, timeUs)

    override fun release() = delegate.release()
}

/** 其它格式照旧用 DefaultExtractorsFactory，只替换数组里的 FLV */
@UnstableApi
class PulseExtractorsFactory(private val session: FlvSession) : ExtractorsFactory {

    private val delegate = DefaultExtractorsFactory()
        .setConstantBitrateSeekingEnabled(true)

    override fun createExtractors(): Array<Extractor> = wrap(delegate.createExtractors())

    override fun createExtractors(
        uri: Uri,
        responseHeaders: Map<String, List<String>>
    ): Array<Extractor> = wrap(delegate.createExtractors(uri, responseHeaders))

    private fun wrap(src: Array<Extractor>): Array<Extractor> = Array(src.size) { i ->
        val e = src[i]
        if (e is FlvExtractor) IndexedFlvExtractor(e, session) else e
    }
}
