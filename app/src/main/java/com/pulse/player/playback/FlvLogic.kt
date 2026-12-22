package com.pulse.player.playback

import kotlin.math.abs

/** FLV 定位的纯逻辑，抽出来便于单测（不依赖 Android / 网络）。 */
object FlvLogic {

    /**
     * 从候选关键帧里挑落点：优先目标时刻**之前**的关键帧。
     * 落在目标之后会跳过用户想看的那几秒；落在之前最多多播几秒。
     * 因此给「目标之后」的候选加一个惩罚再比距离。
     */
    fun pickKeyframe(hits: List<FlvAnchor>, targetMs: Long): FlvAnchor? =
        hits.minByOrNull { hit ->
            val delta = abs(hit.timeMs - targetMs)
            if (hit.timeMs > targetMs) delta + AFTER_PENALTY_MS else delta
        }

    /** 已知关键帧里是否有足够接近目标的，可直接复用、免一次窗口读取 */
    fun cachedHit(known: List<FlvAnchor>, targetMs: Long, toleranceMs: Long): FlvAnchor? {
        val best = pickKeyframe(known, targetMs) ?: return null
        return best.takeIf { abs(it.timeMs - targetMs) <= toleranceMs }
    }

    /** 合并新观测到的关键帧，按偏移去重并保持时间有序，上限防无限增长 */
    fun mergeKnown(known: List<FlvAnchor>, fresh: List<FlvAnchor>, cap: Int = 512): List<FlvAnchor> {
        if (fresh.isEmpty()) return known
        val byOffset = LinkedHashMap<Long, FlvAnchor>()
        for (a in known) byOffset[a.offset] = a
        for (a in fresh) byOffset.putIfAbsent(a.offset, a)
        val merged = byOffset.values.sortedBy { it.timeMs }
        return if (merged.size <= cap) merged else merged.takeLast(cap)
    }

    /** 定位任务是否已被更新的定位取代（旧任务直接作废，不读网络不回调） */
    fun isStaleLocate(taskGeneration: Long, currentGeneration: Long): Boolean =
        taskGeneration != currentGeneration

    /**
     * 定位失败是否值得重试一次：中断（InterruptedIOException，上一条流
     * 关闭/线程中断残留打断本次读取）与瞬时 401（NAS 并发拒绝）都可重试；
     * 引擎已 shutdown（切视频/退出）不重试；只重试一次防死循环。
     */
    fun shouldRetryLocate(attempt: Int, interrupted: Boolean, authRejected: Boolean, cancelled: Boolean): Boolean =
        attempt == 0 && !cancelled && (interrupted || authRejected)

    private const val AFTER_PENALTY_MS = 2_000L
}
