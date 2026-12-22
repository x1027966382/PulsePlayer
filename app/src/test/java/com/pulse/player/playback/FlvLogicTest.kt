package com.pulse.player.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlvLogicTest {
    private fun a(timeMs: Long, offset: Long) = FlvAnchor(timeMs, offset)

    @Test fun pickPrefersBeforeTarget() {
        // 目标 60s：59s 与 61s 等距时选 59s，不跳过内容
        val hits = listOf(a(59_000, 100), a(61_000, 200))
        assertEquals(59_000L, FlvLogic.pickKeyframe(hits, 60_000)?.timeMs)
        // 之后明显更近（61s vs 50s）仍选之后的
        val hits2 = listOf(a(50_000, 100), a(61_000, 200))
        assertEquals(61_000L, FlvLogic.pickKeyframe(hits2, 60_000)?.timeMs)
        assertNull(FlvLogic.pickKeyframe(emptyList(), 60_000))
    }

    @Test fun cachedHitTolerance() {
        val known = listOf(a(10_000, 100), a(90_000, 900))
        assertEquals(90_000L, FlvLogic.cachedHit(known, 92_000, 15_000)?.timeMs)
        assertNull(FlvLogic.cachedHit(known, 50_000, 15_000))
    }

    @Test fun mergeDedupesAndCaps() {
        val merged = FlvLogic.mergeKnown(
            listOf(a(10_000, 100)),
            listOf(a(10_000, 100), a(20_000, 200), a(5_000, 50))
        )
        assertEquals(listOf(5_000L, 10_000L, 20_000L), merged.map { it.timeMs })
        val capped = FlvLogic.mergeKnown(emptyList(), (1..600).map { a(it * 1000L, it * 10L) }, cap = 512)
        assertEquals(512, capped.size)
        assertEquals(600_000L, capped.last().timeMs)
    }

    @Test fun staleLocateDiscarded() {
        // 220s 定位后又定位 98s：旧代际作废，最新代际有效
        assertTrue(FlvLogic.isStaleLocate(1L, 2L))
        assertFalse(FlvLogic.isStaleLocate(2L, 2L))
    }

    @Test fun retryOnlyOnceOnInterruptOr401() {
        // 中断/401 首次失败重试一次
        assertTrue(FlvLogic.shouldRetryLocate(0, interrupted = true, authRejected = false, cancelled = false))
        assertTrue(FlvLogic.shouldRetryLocate(0, interrupted = false, authRejected = true, cancelled = false))
        // 第二次仍失败不重试（保持原位）
        assertFalse(FlvLogic.shouldRetryLocate(1, interrupted = true, authRejected = false, cancelled = false))
        // 引擎已 shutdown 不重试；普通失败不重试
        assertFalse(FlvLogic.shouldRetryLocate(0, interrupted = true, authRejected = false, cancelled = true))
        assertFalse(FlvLogic.shouldRetryLocate(0, interrupted = false, authRejected = false, cancelled = false))
    }
}
