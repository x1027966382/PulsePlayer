package com.pulse.player.playback

import android.content.Context
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.text.SubtitleDecoderFactory
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.CuesWithTimingSubtitle
import androidx.media3.extractor.text.SubtitleDecoder
import androidx.media3.extractor.text.SubtitleInputBuffer
import androidx.media3.extractor.text.SubtitleOutputBuffer

/**
 * Media3 字幕延迟。
 *
 * Media3 1.4 没有公开的字幕偏移 API，TextRenderer 又是 final 不能继承
 * 改 render 位置。所以在解码层做：包装 SubtitleDecoderFactory，
 * 解码输出时把每个事件的时间整体平移 delay（正数晚出、负数早出），
 * 用公开的 CuesWithTimingSubtitle 重组后写回输出缓冲。
 * 内嵌轨与外挂字幕走同一条解码链，都能偏移；真 TextRenderer 不动，
 * 不丢它在 ExoPlayer 内部的 instanceof 特殊处理。
 *
 * 已解码的缓冲不会 retro 平移：改延迟后调用方 seek 一下当前位
 * 触发重新解码，新延迟即生效（外挂字幕整文件一个缓冲，尤其需要）。
 */
@UnstableApi
class PulseRenderersFactory(
    context: Context,
    private val subtitleDelayMs: () -> Long
) : DefaultRenderersFactory(context) {

    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>
    ) {
        out += TextRenderer(
            output,
            outputLooper,
            ShiftingSubtitleDecoderFactory(subtitleDelayMs)
        )
    }
}

@UnstableApi
class ShiftingSubtitleDecoderFactory(
    private val subtitleDelayMs: () -> Long
) : SubtitleDecoderFactory {

    private val delegate = SubtitleDecoderFactory.DEFAULT

    override fun supportsFormat(format: Format): Boolean = delegate.supportsFormat(format)

    override fun createDecoder(format: Format): SubtitleDecoder =
        ShiftingSubtitleDecoder(delegate.createDecoder(format), subtitleDelayMs)
}

@UnstableApi
private class ShiftingSubtitleDecoder(
    private val delegate: SubtitleDecoder,
    private val subtitleDelayMs: () -> Long
) : SubtitleDecoder {

    override fun getName(): String = delegate.name

    override fun setOutputStartTimeUs(timeUs: Long) = delegate.setOutputStartTimeUs(timeUs)

    override fun dequeueInputBuffer(): SubtitleInputBuffer? = delegate.dequeueInputBuffer()

    override fun queueInputBuffer(inputBuffer: SubtitleInputBuffer) =
        delegate.queueInputBuffer(inputBuffer)

    override fun flush() = delegate.flush()

    override fun release() = delegate.release()

    override fun setPositionUs(positionUs: Long) = delegate.setPositionUs(positionUs)

    override fun dequeueOutputBuffer(): SubtitleOutputBuffer? {
        val out = delegate.dequeueOutputBuffer() ?: return null
        val delayUs = subtitleDelayMs() * 1000L
        if (delayUs == 0L || out.isEndOfStream || out.eventTimeCount == 0) return out
        // 先把事件快照全部读出来再写回：写回后 out 的内部字幕就换了，
        // 边读边写会读到自己。快照失败就原样返回，字幕照常显示只是不偏移。
        runCatching {
            val times = (0 until out.eventTimeCount).map { out.getEventTime(it) }
            val segments = SubtitleShiftLogic.segments(times, delayUs)
            if (segments.isEmpty()) return out
            val cuesWithTiming = segments.map { (originalUs, startUs, durationUs) ->
                // 段的 cue 取原时间轴上该段起点的 cue 集（含空集，清屏段也要留）
                CuesWithTiming(out.getCues(originalUs), startUs, durationUs)
            }
            out.setContent(
                out.timeUs + delayUs,
                CuesWithTimingSubtitle(cuesWithTiming),
                /* subsampleOffsetUs = */ 0L
            )
        }
        return out
    }
}

/** 事件时间平移的纯逻辑（可单测）：输出 (原起点, 新起点, 时长) 段列表 */
object SubtitleShiftLogic {

    /**
     * [eventTimesUs] 是原字幕的事件时间（cue 变化点），整体平移 [delayUs]。
     * 每段时长 = 下一事件 - 本事件；最后一段时长未知（TIME_UNSET，
     * 通常是空 cue 的清屏段，保持原语义）。负时间与重复时间丢弃/合并。
     */
    fun segments(eventTimesUs: List<Long>, delayUs: Long): List<Triple<Long, Long, Long>> {
        val times = eventTimesUs.filter { it >= 0 }.distinct().sorted()
        return times.mapIndexed { index, time ->
            val duration = if (index < times.lastIndex) {
                times[index + 1] - time
            } else {
                C.TIME_UNSET
            }
            Triple(time, (time + delayUs).coerceAtLeast(0L), duration)
        }
    }
}
