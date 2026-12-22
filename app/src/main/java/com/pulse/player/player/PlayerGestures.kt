package com.pulse.player.player

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.pulse.player.data.SettingsStore
import kotlin.math.abs

/**
 * 播放页手势层：接管 PlayerView 的触摸事件。
 *
 *  - 单击（确认非双击）→ 显示/隐藏控制栏
 *  - 双击左/右半屏 → 快退 / 快进（步长读设置）
 *  - 横向拖动 → 拖动快进，松手才真正 seek（避免网络源抖动）
 *  - 左半屏竖拖 → 亮度；右半屏竖拖 → 音量
 *  - 长按 → 临时 2 倍速
 *
 * 锁定时整层失效，所有事件交给上层，防止误触。
 */
class PlayerGestures(
    private val activity: PlayerActivity
) : GestureDetector.SimpleOnGestureListener() {

    private val view: View = activity.binding.playerView
    private val detector = GestureDetector(view.context, this)
    private val touchSlop = ViewConfiguration.get(view.context).scaledTouchSlop
    private val settings = SettingsStore(view.context)
    private val handler = Handler(Looper.getMainLooper())

    /** 锁屏后不再响应任何手势 */
    var isLocked = false

    private var mode = MODE_NONE
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var longPressActive = false

    private val longPressRunnable = Runnable {
        if (mode == MODE_NONE && !isLocked) {
            longPressActive = true
            activity.startLongPressSpeed()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun attach() {
        view.setOnTouchListener { _, event ->
            onTouch(event)
            true
        }
    }

    private fun onTouch(event: MotionEvent) {
        if (isLocked) return
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastY = event.y
                mode = MODE_NONE
                longPressActive = false
                handler.postDelayed(longPressRunnable, LONG_PRESS_MS)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                    handler.removeCallbacks(longPressRunnable)
                    if (longPressActive) {
                        longPressActive = false
                        activity.stopLongPressSpeed()
                    }
                }
                if (mode == MODE_NONE) {
                    mode = when {
                        abs(dx) > touchSlop && abs(dx) > abs(dy) -> {
                            activity.onSeekDragStart()
                            MODE_SEEK
                        }
                        settings.gestureEnabled && abs(dy) > touchSlop && abs(dy) > abs(dx) ->
                            if (downX < view.width / 2f) MODE_BRIGHTNESS else MODE_VOLUME
                        else -> MODE_NONE
                    }
                }
                when (mode) {
                    MODE_SEEK -> activity.onSeekDrag(dx)
                    MODE_BRIGHTNESS, MODE_VOLUME -> {
                        // 用每一步的增量，而不是相对起点的累计量
                        val step = -(event.y - lastY) / view.height * GAIN
                        lastY = event.y
                        if (mode == MODE_BRIGHTNESS) {
                            activity.adjustBrightness(step)
                        } else {
                            activity.adjustVolume(step)
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressRunnable)
                if (longPressActive) {
                    longPressActive = false
                    activity.stopLongPressSpeed()
                }
                if (mode == MODE_SEEK) {
                    activity.onSeekDragCommit()
                } else if (mode != MODE_NONE) {
                    activity.hideIndicatorNow()
                }
                mode = MODE_NONE
            }
        }
        detector.onTouchEvent(event)
    }

    override fun onSingleTapConfirmed(event: MotionEvent): Boolean {
        activity.toggleControls()
        return true
    }

    override fun onDoubleTap(event: MotionEvent): Boolean {
        if (!settings.doubleTapSeekEnabled) return true
        if (activity.player == null) return true
        val forward = event.x >= view.width / 2f
        val stepMs = settings.seekStepSeconds * 1000L
        val target = activity.absolutePosition() + if (forward) stepMs else -stepMs
        activity.performSeek(target)
        activity.showIndicator(
            if (forward) "快进 ${settings.seekStepSeconds} 秒" else "快退 ${settings.seekStepSeconds} 秒"
        )
        return true
    }

    companion object {
        private const val MODE_NONE = 0
        private const val MODE_SEEK = 1
        private const val MODE_BRIGHTNESS = 2
        private const val MODE_VOLUME = 3

        /** 全屏高度拖完 ≈ 1.5 档，手感偏灵敏一点 */
        private const val GAIN = 1.5f
        private const val LONG_PRESS_MS = 480L
    }
}
