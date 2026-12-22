package com.pulse.player.ui

/** 缩略图纯逻辑：黑帧判定与编号格式，可单测 */
object ThumbLogic {

    /** ARGB 像素采样平均亮度（0-255），空数组返回 255（不判黑） */
    fun averageLuminance(pixels: IntArray): Int {
        if (pixels.isEmpty()) return 255
        var sum = 0L
        for (c in pixels) {
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            sum += (r * 299 + g * 587 + b * 114) / 1000
        }
        return (sum / pixels.size).toInt()
    }

    fun isNearBlack(pixels: IntArray): Boolean = averageLuminance(pixels) < 12

    /** 编号索引：01..99，超过 99 原样显示 */
    fun indexLabel(position: Int): String = "%02d".format(position + 1)

    /**
     * 把 ImageReader RGBA_8888 plane 解包成 ARGB 像素数组。
     *
     * 必须用 image 的实际宽高与 rowStride/pixelStride，不能假设等于 ImageReader
     * 请求尺寸：解码器可能按视频原始分辨率出帧（或行尾对齐 padding），
     * 按固定宽度顺序读 buffer 会逐行错位，画面变成噪点条纹（花屏）。
     * crop 为 image.cropRect（left/top/width/height），只取有效区域。
     */
    fun unpackRgba(
        bytes: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        cropLeft: Int = 0,
        cropTop: Int = 0,
        cropWidth: Int = width,
        cropHeight: Int = height
    ): IntArray {
        val ps = pixelStride.coerceAtLeast(4)
        val left = cropLeft.coerceAtLeast(0)
        val top = cropTop.coerceAtLeast(0)
        val w = cropWidth.coerceIn(0, (width - left).coerceAtLeast(0))
        val h = cropHeight.coerceIn(0, (height - top).coerceAtLeast(0))
        if (w == 0 || h == 0) return IntArray(0)
        val out = IntArray(w * h)
        for (y in 0 until h) {
            var src = (top + y) * rowStride + left * ps
            var dst = y * w
            for (x in 0 until w) {
                if (src + 3 >= bytes.size) return out
                val r = bytes[src].toInt() and 0xFF
                val g = bytes[src + 1].toInt() and 0xFF
                val b = bytes[src + 2].toInt() and 0xFF
                val a = bytes[src + 3].toInt() and 0xFF
                out[dst++] = (a shl 24) or (r shl 16) or (g shl 8) or b
                src += ps
            }
        }
        return out
    }

    class SampledPixels(val pixels: IntArray, val width: Int, val height: Int)

    /**
     * 采样解包：解码器可能按原始分辨率出帧（4K 帧全量解包要同时占
     * bytes+IntArray+Bitmap 三份 ~100MB，启动时多张缩略图重抽直接 OOM 闪退）。
     * 这里按步长抽样到不超过 maxW×maxH，内存与源分辨率无关。
     */
    fun unpackRgbaSampled(
        bytes: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int,
        cropLeft: Int = 0,
        cropTop: Int = 0,
        cropWidth: Int = width,
        cropHeight: Int = height,
        maxW: Int = 960,
        maxH: Int = 540
    ): SampledPixels {
        val ps = pixelStride.coerceAtLeast(4)
        val left = cropLeft.coerceAtLeast(0)
        val top = cropTop.coerceAtLeast(0)
        val w = cropWidth.coerceIn(0, (width - left).coerceAtLeast(0))
        val h = cropHeight.coerceIn(0, (height - top).coerceAtLeast(0))
        if (w == 0 || h == 0 || rowStride <= 0) return SampledPixels(IntArray(0), 0, 0)
        val step = maxOf(
            (w + maxW - 1) / maxW,
            (h + maxH - 1) / maxH,
            1
        )
        val outW = (w + step - 1) / step
        val outH = (h + step - 1) / step
        val out = IntArray(outW * outH)
        for (oy in 0 until outH) {
            val y = oy * step
            var dst = oy * outW
            for (ox in 0 until outW) {
                val src = (top + y).toLong() * rowStride + (left + ox * step).toLong() * ps
                if (src + 3 >= bytes.size) return SampledPixels(out, outW, outH)
                val i = src.toInt()
                val r = bytes[i].toInt() and 0xFF
                val g = bytes[i + 1].toInt() and 0xFF
                val b = bytes[i + 2].toInt() and 0xFF
                val a = bytes[i + 3].toInt() and 0xFF
                out[dst++] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return SampledPixels(out, outW, outH)
    }

    /**
     * 抽帧高危格式：老容器/软解编码（FLV 里的 VP6/HEVC、RMVB、WMV、AVI 等）
     * 硬件解码器/系统抽帧原生层容易直接崩进程（Java 接不住）。
     * 缩略图宁可占位也不抽这类；播放仍走软解兜底，不受影响。
     * 入参可以是文件名、uri 或 MIME。
     */
    fun isRiskyThumbFormat(nameOrMime: String?): Boolean {
        if (nameOrMime.isNullOrBlank()) return false
        val v = nameOrMime.lowercase()
        if (v.startsWith("video/")) {
            return v in setOf(
                "video/x-flv", "video/x-ms-wmv", "video/x-ms-asf",
                "video/x-msvideo", "video/vnd.rn-realvideo", "video/x-matroska-flv"
            )
        }
        val path = v.substringBefore('?').substringBefore('#')
        val ext = path.substringAfterLast('.', "")
        return ext in setOf("flv", "rmvb", "rm", "wmv", "asf", "avi", "vob", "f4v")
    }

    /**
     * 远程抽帧白名单：只抽主流安全容器。
     *
     * 2026-12-22 真机实证：WebDAV 抖音直播 FLV（HEVC/VP6）走 Media3
     * 软解优先抽帧仍原生崩进程——软解优先只是排序，无软解时落回硬件
     * 解码器，老容器+异常码流在硬解原生层直接崩，Java 接不住，
     * 每个文件要崩一次才进拉黑名单，不可接受。
     * 因此远程抽帧改白名单：FLV/F4V/RMVB/WMV/AVI 等一律占位，
     * 无扩展名/未知容器也占位（宁缺毋崩，播放仍走软解兜底不受影响）。
     * 白名单内再配合 VideoThumbLoader 只选 softwareOnly 解码器，
     * HEVC 等无软解的编码直接报错退占位，不进硬件解码器。
     * libmpv 抽帧评估后不采用：mpv-android 官方用 screenshot+swscale
     * 做通知缩略图（github.com/mpv-android/mpv-android releases），
     * 但本项目 libmpv 是单例播放页专用，抽帧要另起实例+vo 配置+
     * 自定义 stream 协议复用，复杂度与原生风险都高于占位；
     * spool 等项目用 libmpv 软件渲染抽帧的前提是整播放器 mpv 化。
     */
    fun isRemoteThumbAllowed(nameOrUri: String?): Boolean {
        if (nameOrUri.isNullOrBlank()) return false
        val path = nameOrUri.lowercase().substringBefore('?').substringBefore('#')
        val ext = path.substringAfterLast('.', "")
        return ext in setOf(
            "mp4", "m4v", "mov", "mkv", "webm",
            "ts", "m2ts", "mts", "mpg", "mpeg", "3gp", "3gpp"
        )
    }

    /** 居中裁剪到目标宽高比，返回 [left, top, width, height] */
    fun centerCrop(srcW: Int, srcH: Int, targetW: Int, targetH: Int): IntArray {
        if (srcW <= 0 || srcH <= 0) return intArrayOf(0, 0, srcW, srcH)
        // src 更宽：裁左右；src 更高：裁上下（交叉相乘避免浮点）
        return if (srcW.toLong() * targetH > srcH.toLong() * targetW) {
            val w = (srcH.toLong() * targetW / targetH).toInt().coerceIn(1, srcW)
            intArrayOf((srcW - w) / 2, 0, w, srcH)
        } else {
            val h = (srcW.toLong() * targetH / targetW).toInt().coerceIn(1, srcH)
            intArrayOf(0, (srcH - h) / 2, srcW, h)
        }
    }
}
