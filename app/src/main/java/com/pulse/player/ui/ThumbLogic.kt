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
        val w = cropWidth.coerceIn(0, (width - cropLeft).coerceAtLeast(0))
        val h = cropHeight.coerceIn(0, (height - cropTop).coerceAtLeast(0))
        if (w == 0 || h == 0) return IntArray(0)
        val out = IntArray(w * h)
        for (y in 0 until h) {
            var src = (cropTop + y) * rowStride + cropLeft * ps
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
