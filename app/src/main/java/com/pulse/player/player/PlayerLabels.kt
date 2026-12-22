package com.pulse.player.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import java.util.Locale

/**
 * 播放页的参数面板 / 轨道选择用到的标签文案（从 PlayerActivity 原样移出）。
 * 只依赖入参的 Format，不碰播放器状态与 View，行为与拆分前一致。
 */
object PlayerLabels {

    fun codecLabel(format: Format): String {
        val name = when (format.sampleMimeType) {
            MimeTypes.VIDEO_H264 -> "H.264 / AVC"
            MimeTypes.VIDEO_H265 -> "H.265 / HEVC"
            MimeTypes.VIDEO_VP9 -> "VP9"
            MimeTypes.VIDEO_AV1 -> "AV1"
            MimeTypes.VIDEO_MP4V -> "MPEG-4"
            MimeTypes.VIDEO_MPEG2 -> "MPEG-2"
            else -> format.sampleMimeType?.substringAfter('/')?.uppercase() ?: "未知"
        }
        return format.codecs?.let { "$name · $it" } ?: name
    }

    fun audioCodecLabel(format: Format): String = when (format.sampleMimeType) {
        MimeTypes.AUDIO_AAC -> "AAC"
        MimeTypes.AUDIO_AC3 -> "Dolby AC-3"
        MimeTypes.AUDIO_E_AC3 -> "Dolby E-AC-3"
        MimeTypes.AUDIO_DTS -> "DTS"
        MimeTypes.AUDIO_OPUS -> "Opus"
        MimeTypes.AUDIO_VORBIS -> "Vorbis"
        MimeTypes.AUDIO_FLAC -> "FLAC"
        MimeTypes.AUDIO_MPEG -> "MP3"
        else -> format.sampleMimeType?.substringAfter('/')?.uppercase() ?: "未知"
    }

    fun colorLabel(format: Format): String {
        val info = format.colorInfo ?: return "SDR · BT.709"
        val hdr = when (info.colorTransfer) {
            C.COLOR_TRANSFER_ST2084 -> "HDR10"
            C.COLOR_TRANSFER_HLG -> "HLG"
            else -> if (info.colorSpace == C.COLOR_SPACE_BT2020) "广色域" else "SDR"
        }
        val space = when (info.colorSpace) {
            C.COLOR_SPACE_BT709 -> "BT.709"
            C.COLOR_SPACE_BT2020 -> "BT.2020"
            else -> ""
        }
        return if (space.isBlank()) hdr else "$hdr · $space"
    }

    /** 轨道一行文案：标签 · 语言 · 编码 · 声道，去重后拼接；全空时退回「轨道 N」。 */
    fun trackLabel(f: Format, index: Int): String {
        val lang = f.language?.let {
            runCatching { Locale.forLanguageTag(it).displayLanguage }.getOrDefault(it)
        }.orEmpty()
        val codec = (f.codecs ?: f.sampleMimeType?.substringAfterLast('/')).orEmpty()
        val ch = if (f.channelCount > 0) "${f.channelCount}ch" else ""
        val parts = listOfNotNull(
            f.label?.takeIf { it.isNotBlank() },
            lang.takeIf { it.isNotBlank() },
            codec.takeIf { it.isNotBlank() },
            ch.takeIf { it.isNotBlank() }
        ).distinct()
        return if (parts.isEmpty()) "轨道 $index" else parts.joinToString(" · ")
    }
}
