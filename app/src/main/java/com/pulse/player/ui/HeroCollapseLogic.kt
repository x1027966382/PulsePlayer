package com.pulse.player.ui

/**
 * 首页 hero（billboard + 最近播放）折叠纯逻辑。
 *
 * 只看列表滚动位置，不看速度：回顶（offset=0）完全展开，
 * 下滑到 collapseDistance 完全折叠，中间按位置线性插值跟手。
 * 旧实现用单次 dy>12 的速度阈值，慢滑永远不触发、快滑才触发，
 * 且展开要求在顶部快速上滑——慢慢滑回顶部最近播放不出现。
 */
object HeroCollapseLogic {

    /** offset 处 hero 展开比例 1=全展开 0=全折叠。 */
    fun fraction(scrollOffsetPx: Int, collapseDistancePx: Int): Float {
        if (collapseDistancePx <= 0) return 1f
        if (scrollOffsetPx <= 0) return 1f
        if (scrollOffsetPx >= collapseDistancePx) return 0f
        return 1f - scrollOffsetPx.toFloat() / collapseDistancePx
    }

    /** 折叠距离：hero 全高的一半多一点，滑半屏内收完，又不至于一碰就没。 */
    fun collapseDistance(heroFullHeightPx: Int): Int =
        (heroFullHeightPx * 3 / 5).coerceAtLeast(1)

    /** 当前比例下 hero 高度 px（高度与透明度同比例同步）。 */
    fun heightFor(fullHeightPx: Int, fraction: Float): Int =
        (fullHeightPx * fraction.coerceIn(0f, 1f)).toInt()
}
