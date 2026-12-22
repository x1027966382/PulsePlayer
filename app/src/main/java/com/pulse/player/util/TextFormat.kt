package com.pulse.player.util

import java.net.URLDecoder

/**
 * 全仓共用的纯文本格式化 / 解析工具（无 Android 依赖，可单测）。
 *
 * 此前同一套逻辑散在 PlayerFormat、MainActivity、EntryAdapter、Dlna、
 * WebDavClient、PlaybackStore 里各写一份，改一处漏一处；统一收在这里，
 * 各调用点保留原有输出格式（见每个函数的注释）。
 */
object TextFormat {

    /** 时长：`1:05` / `1:02:03`，非正数显示 `0:00`（播放页与列表共用）。 */
    fun formatDuration(ms: Long): String {
        if (ms <= 0) return "0:00"
        val total = (ms / 1000).toInt()
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /** 时长（分钟补零）：`01:05` / `1:02:03`（首页「继续观看」原格式）。 */
    fun formatClockPadded(ms: Long): String {
        val totalSec = ms / 1000
        val h = totalSec / 3600
        val m = totalSec % 3600 / 60
        val s = totalSec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    /** 固定三段补零：`01:02:03`（DLNA ABS_TIME 定位要求的格式）。 */
    fun formatHmsPadded(ms: Long): String {
        val h = ms / 3_600_000
        val m = (ms % 3_600_000) / 60_000
        val s = (ms % 60_000) / 1000
        return "%02d:%02d:%02d".format(h, m, s)
    }

    /** 文件大小：`未知大小` / `12.3 MB` / `1.20 GB`（列表副标题原格式）。 */
    fun formatSize(bytes: Long): String = when {
        bytes <= 0 -> "未知大小"
        bytes >= 1L shl 30 -> "%.2f GB".format(bytes / 1073741824.0)
        bytes >= 1L shl 20 -> "%.1f MB".format(bytes / 1048576.0)
        else -> "%.0f KB".format(bytes / 1024.0)
    }

    /** URL 解码，失败（非法 % 序列等）时原样返回，不抛异常。 */
    fun urlDecodeOrSelf(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    /**
     * 取 URI 的小写扩展名（无扩展名返回空串）。
     * 先去掉 query / fragment，避免带签名参数的直链把 `mp4?token=…` 当扩展名；
     * 只看最后一段路径，避免域名里的点被误认。
     */
    fun extensionOf(uri: String): String = uri
        .substringBefore('?')
        .substringBefore('#')
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .substringAfterLast('.', "")
        .lowercase()

    fun isFlvUri(uri: String): Boolean = extensionOf(uri) == "flv"

    /**
     * 按扩展名推断 MIME（投屏元数据 / 代理响应头用）。
     * 认不出来时返回 [fallback]：播放页传 `video/mp4`，代理传 octet-stream。
     */
    fun mimeOfUri(uri: String, fallback: String): String = when (extensionOf(uri)) {
        "mp4" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "flv" -> "video/x-flv"
        "mov" -> "video/quicktime"
        "ts" -> "video/mp2t"
        "m3u8" -> "application/vnd.apple.mpegurl"
        "webm" -> "video/webm"
        "avi" -> "video/avi"
        "wmv" -> "video/x-ms-wmv"
        "mp3" -> "audio/mpeg"
        else -> fallback
    }
}
