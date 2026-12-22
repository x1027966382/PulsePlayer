package com.pulse.player.player

/**
 * 播放全屏布局（纯逻辑，可单测）。
 *
 * 竖屏与横屏一致：视频区占满整个屏幕，画面按宽高比完整适配
 * （不拉伸不裁切）并居中——竖版视频占满高度（或宽度），横版视频
 * 占满宽度、垂直居中。控制区改为浮层叠加在画面上下并自动隐藏，
 * 不再给控制区预留高度把视频区压小、上下留大片黑。
 * 旋转由 configChanges 接管，不重建播放器、不丢进度，只重算布局。
 */
object AdaptiveLayoutLogic {

    /**
     * 在 boxW×boxH 内按视频宽高比完整适配（不拉伸不裁切），返回显示宽高。
     * box 为全屏时：16:9/4:3/超宽占满宽，竖版占满高或宽。未知尺寸按 16:9。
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

    /** 全屏盒内画面垂直居中的上边距。 */
    fun centerTopMargin(boxHeight: Int, displayHeight: Int): Int =
        ((boxHeight - displayHeight) / 2).coerceAtLeast(0)
}
