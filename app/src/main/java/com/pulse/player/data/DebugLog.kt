package com.pulse.player.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 轻量调试日志：内存环形缓冲，留最近 [CAPACITY] 条。
 *
 * 用途：用户在手机上点「调试日志」就能把整个连接过程复制成文字发出来，
 * 不用截图。异常会带完整异常链（cause 链前三层），底层原因一目了然。
 *
 * 崩溃留痕（3.15 闪退无日志后补）：
 * - 未捕获异常同步写 filesDir/crash_last.txt，再交给系统默认处理
 * - 启动时读 ApplicationExitInfo，上次是崩溃/原生崩溃/低内存被杀/ANR 时
 *   记入日志并给首页一个一次性提示（原生崩溃和 OOM 被杀走不了异常处理器）
 * - dump() 头部带上次崩溃记录，复制日志即包含
 */
object DebugLog {
    private const val CAPACITY = 400
    private val lines = ArrayDeque<String>(CAPACITY)
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())
    private val fullFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())

    private var appContext: Context? = null
    private var pendingCrashNotice: String? = null

    /** Application.onCreate 调用：装崩溃处理器 + 检查上次退出原因 */
    @Synchronized
    fun init(context: Context) {
        if (appContext != null) return
        val ctx = context.applicationContext
        appContext = ctx
        installCrashHandler(ctx)
        checkPreviousExit(ctx)
    }

    private fun crashFile(ctx: Context) = File(ctx.filesDir, "crash_last.txt")

    private fun installCrashHandler(ctx: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val sw = StringWriter()
                error.printStackTrace(PrintWriter(sw))
                crashFile(ctx).writeText(
                    "崩溃时间：${fullFmt.format(Date())}\n" +
                        "线程：${thread.name}\n" +
                        "版本：${runCatching {
                            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
                        }.getOrNull() ?: "?"}\n\n$sw"
                )
            }
            if (previous != null) previous.uncaughtException(thread, error)
            else {
                android.os.Process.killProcess(android.os.Process.myPid())
                kotlin.system.exitProcess(10)
            }
        }
    }

    private fun checkPreviousExit(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val am = ctx.getSystemService(ActivityManager::class.java) ?: return
            val info = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 1)
                .firstOrNull() ?: return
            val reasonText = when (info.reason) {
                ApplicationExitInfo.REASON_CRASH -> "崩溃"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "原生崩溃"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "低内存被系统杀掉"
                ApplicationExitInfo.REASON_ANR -> "无响应（ANR）"
                else -> return
            }
            val prefs = ctx.getSharedPreferences("pulse_crash", Context.MODE_PRIVATE)
            if (info.timestamp <= prefs.getLong("last_exit_shown", 0L)) return
            val whenText = fullFmt.format(Date(info.timestamp))
            val desc = info.description?.takeIf { it.isNotBlank() } ?: ""
            log("CRASH", "上次退出：$reasonText（$whenText）$desc")
            pendingCrashNotice =
                "上次打开时$reasonText（$whenText）。\n" +
                    "详情已记入调试日志，可在设置里复制发给开发者。"
            prefs.edit().putLong("last_exit_shown", info.timestamp).apply()
        }
    }

    /** 首页启动时取一次性崩溃提示，没有返回 null */
    @Synchronized
    fun consumeCrashNotice(): String? {
        val notice = pendingCrashNotice
        pendingCrashNotice = null
        return notice
    }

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
    fun dump(): String {
        val crash = appContext?.let { ctx ->
            runCatching {
                crashFile(ctx).takeIf { it.isFile }?.readText()?.take(8000)
            }.getOrNull()
        }
        val body = if (lines.isEmpty()) "（日志是空的，先重试一次连接再来看）"
        else lines.joinToString("\n\n")
        return if (crash.isNullOrBlank()) body
        else "=== 上次崩溃记录 ===\n$crash\n\n=== 运行日志 ===\n$body"
    }

    @Synchronized
    fun clear() {
        lines.clear()
        appContext?.let { ctx -> runCatching { crashFile(ctx).delete() } }
    }
}
