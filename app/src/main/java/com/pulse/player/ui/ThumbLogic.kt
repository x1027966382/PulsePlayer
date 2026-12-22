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
}
