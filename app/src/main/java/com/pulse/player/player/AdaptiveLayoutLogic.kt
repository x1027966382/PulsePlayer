package com.pulse.player.player

/**
 * 播放自适应竖屏（纯逻辑，可单测）。
 *
 * - 竖屏 + 适应模式：视频区按宽度适配（16:9 占满宽），控制区移到视频下方不遮挡；
 *   竖版视频高度封顶到「屏高 - 控制区预留」，不裁切（两侧留边）。
 * - 横屏或填充/拉伸模式：视频区全屏，控制区回到叠加底部（原行为）。
 * - 旋转由 configChanges 接管，不重建播放器、不丢进度，只重算布局。
 */
object AdaptiveLayoutLogic {

    /** 返回视频区高度 px；-1 表示全屏。 */
    fun videoAreaHeight(
        screenWidth: Int,
        screenHeight: Int,
        videoWidth: Int,
        videoHeight: Int,
        portrait: Boolean,
        fitMode: Boolean,
        controlsReservePx: Int
    ): Int {
        if (!portrait || !fitMode) return -1
        if (screenWidth <= 0 || screenHeight <= 0) return -1
        val vw = if (videoWidth > 0) videoWidth else 16
        val vh = if (videoHeight > 0) videoHeight else 9
        val byWidth = (screenWidth.toLong() * vh / vw).toInt()
        val cap = (screenHeight - controlsReservePx).coerceAtLeast(screenHeight / 3)
        return byWidth.coerceIn(1, cap)
    }

    /**
     * 在 boxW×boxH 内按视频宽高比完整适配（不拉伸不裁切），返回显示宽高。
     * 16:9/4:3/超宽占满宽，竖版占满高两侧留边。未知尺寸按 16:9。
     */
    fun fitSize(boxWidth: Int, boxHeight: Int, videoWidth: Int, videoHeight: Int): Pair<Int, Int> {
        if (boxWidth <= 0 || boxHeight <= 0) return boxWidth.coerceAtLeast(0) to boxHeight.coerceAtLeast(0)
        val vw = if (videoWidth > 0) videoWidth else 16
        val vh = if (videoHeight > 0) videoHeight else 9
        val byWidthH = (boxWidth.toLong() * vh / vw).toInt()
        return if (byWidthH <= boxHeight) {
            boxWidth to byWidthH.coerceAtLeast(1)
        } else {
            (boxHeight.toLong() * vw / vh).toInt().coerceAtLeast(1) to boxHeight
        }
    }

    /** 控制区是否应放在视频下方（而非叠加在视频上）。 */
    fun controlsBelowVideo(portrait: Boolean, fitMode: Boolean): Boolean = portrait && fitMode
}
