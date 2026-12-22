package com.pulse.player.data

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 轻量调试日志：内存环形缓冲，留最近 [CAPACITY] 条。
 *
 * 用途：用户在手机上点「调试日志」就能把整个连接过程复制成文字发出来，
 * 不用截图。异常会带完整异常链（cause 链前三层），底层原因一目了然。
 */
object DebugLog {
    private const val CAPACITY = 400
    private val lines = ArrayDeque<String>(CAPACITY)
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())

    @Synchronized
    fun log(tag: String, message: String, error: Throwable? = null) {
        val line = buildString {
            append(fmt.format(Date())).append("  [").append(tag).append("]  ").append(message)
            if (error != null) {
                append("\n      ↳ ").append(error.javaClass.name)
                append(": ").append(error.message ?: "(无消息)")
                generateSequence(error) { it.cause }.drop(1).take(3).forEach { c ->
                    append("\n      ↳ caused by ").append(c.javaClass.name)
                    append(": ").append(c.message ?: "(无消息)")
                }
            }
        }
        if (lines.size >= CAPACITY) lines.removeFirst()
        lines.addLast(line)
        Log.d("PulseVideo/$tag", message, error)
    }

    @Synchronized
    fun dump(): String =
        if (lines.isEmpty()) "（日志是空的，先重试一次连接再来看）"
        else lines.joinToString("\n\n")

    @Synchronized
    fun clear() = lines.clear()
}
