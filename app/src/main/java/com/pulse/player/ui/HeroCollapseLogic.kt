package com.pulse.player.ui

/**
 * 首页 hero（billboard + 最近播放）显隐纯逻辑。
 *
 * 折叠动画本身交给 Material AppBarLayout 嵌套滚动
 * （layout_scrollFlags="scroll|snap"，官方成熟做法）：滚动量由 AppBar
 * 消费，hero 随手指 1:1 收起/展开，列表高度恒定。
 * 旧实现在 onScrolled 里逐帧改 hero 高度+透明度并用
 * computeVerticalScrollOffset 估算位置：每帧 requestLayout 使列表
 * 视口缩放、holder 重绑，真机滑动闪屏；切标签后偏移残留又让
 * hero 比例错位留空位。已整体废弃，不再手算比例/高度。
 */
object HeroCollapseLogic {

    /**
     * 最近播放/继续播放是否显示：本地根与网络根（服务器列表）都显示，
     * 进本地文件夹或服务器目录才隐藏。切标签立即按此刷新，
     * 不等 onResume、不留空位。
     */
    fun shouldShowRecent(
        hasItems: Boolean,
        inLocalFolder: Boolean,
        inRemoteDirectory: Boolean
    ): Boolean = hasItems && !inLocalFolder && !inRemoteDirectory
}
