package com.pulse.player.player

import com.pulse.player.util.TextFormat

/** 播放页纯格式化逻辑（从 PlayerActivity 拆出，可单测）。 */
object PlayerFormat {
    fun formatTime(ms: Long): String = TextFormat.formatDuration(ms)

    fun formatSpeed(value: Float): String {
        val text = if (value % 1f == 0f) value.toInt().toString() else value.toString()
        return "${text}x"
    }

    fun containerLabel(mime: String): String = when {
        mime.contains("mp4", true) -> "MP4"
        mime.contains("matroska", true) -> "MKV / WebM"
        mime.contains("mpegts", true) -> "MPEG-TS"
        mime.contains("webm", true) -> "WebM"
        mime.contains("mp2t", true) -> "MPEG-TS"
        else -> mime.substringAfter('/').uppercase()
    }

    fun channelLabel(count: Int): String = when (count) {
        1 -> "单声道"
        2 -> "立体声"
        6 -> "5.1 声道"
        8 -> "7.1 声道"
        else -> "$count 声道"
    }

    fun bitrateLabel(bps: Int): String = if (bps >= 1_000_000) {
        "%.2f Mbps".format(bps / 1_000_000f)
    } else {
        "%d kbps".format(bps / 1000)
    }
}
