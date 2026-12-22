package com.pulse.player.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.FileOutputStream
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

    private fun breadcrumbFile(ctx: Context) = File(ctx.filesDir, "native_stage.txt")

    /**
     * 原生阶段面包屑：进 MediaCodec/Retriever 等原生抽帧前同步落盘，
     * 正常完成即清除。原生崩溃 Java 接不住，但下次启动能看到崩在哪个文件哪一步，
     * 并把该 uri 拉黑，避免每次打开都在同一文件上崩（崩溃环）。
     */
    fun markNativeStage(stage: String, uri: String) {
        val ctx = appContext ?: return
        runCatching {
            FileOutputStream(breadcrumbFile(ctx)).use { out ->
                out.write("${fullFmt.format(Date())}\n$stage\n$uri".toByteArray())
                out.fd.sync()
            }
        }
    }

    fun clearNativeStage() {
        val ctx = appContext ?: return
        runCatching { breadcrumbFile(ctx).delete() }
    }

    /** 曾在抽帧时崩过进程的 uri，永久跳过抽帧（占位显示） */
    fun isThumbBlacklisted(uri: String): Boolean {
        val ctx = appContext ?: return false
        return runCatching {
            ctx.getSharedPreferences("pulse_crash", Context.MODE_PRIVATE)
                .getStringSet("thumb_blacklist", emptySet())?.contains(uri) == true
        }.getOrDefault(false)
    }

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
        // 先读面包屑：上次若死在原生抽帧中途，这里还留着文件与阶段
        val breadcrumb = runCatching {
            breadcrumbFile(ctx).takeIf { it.isFile }?.readText()?.trim()
        }.getOrNull()?.takeIf { it.isNotBlank() }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            if (breadcrumb != null) {
                log("CRASH", "上次疑似死在原生阶段：${breadcrumb.replace("\n", " | ")}")
                blacklistFromBreadcrumb(ctx, breadcrumb)
                runCatching { breadcrumbFile(ctx).delete() }
            }
            return
        }
        runCatching {
            val am = ctx.getSystemService(ActivityManager::class.java) ?: return
            val info = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 1)
                .firstOrNull() ?: return
            val reasonText = when (info.reason) {
                ApplicationExitInfo.REASON_CRASH -> "崩溃"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "原生崩溃"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "低内存被系统杀掉"
                ApplicationExitInfo.REASON_ANR -> "无响应（ANR）"
                else -> {
                    // 正常退出却留着面包屑（被划掉等）：清掉，不误报不拉黑
                    runCatching { breadcrumbFile(ctx).delete() }
                    return
                }
            }
            val prefs = ctx.getSharedPreferences("pulse_crash", Context.MODE_PRIVATE)
            if (info.timestamp <= prefs.getLong("last_exit_shown", 0L)) return
            val whenText = fullFmt.format(Date(info.timestamp))
            val desc = info.description?.takeIf { it.isNotBlank() } ?: ""
            log("CRASH", "上次退出：$reasonText（$whenText）$desc")
            var extra = ""
            if (breadcrumb != null) {
                log("CRASH", "崩溃前最后原生阶段：${breadcrumb.replace("\n", " | ")}")
                blacklistFromBreadcrumb(ctx, breadcrumb)
                extra = "\n已跳过肇事文件的缩略图抽帧，不会再因此崩溃。"
                runCatching { breadcrumbFile(ctx).delete() }
            }
            pendingCrashNotice =
                "上次打开时$reasonText（$whenText）。$extra\n" +
                    "详情已记入调试日志，可在设置里复制发给开发者。"
            prefs.edit().putLong("last_exit_shown", info.timestamp).apply()
        }
    }

    /** 面包屑第三行是 uri：拉黑它，下次启动不再抽这个文件的帧 */
    private fun blacklistFromBreadcrumb(ctx: Context, breadcrumb: String) {
        val uri = breadcrumb.lines().getOrNull(2)?.trim()?.takeIf { it.isNotBlank() } ?: return
        runCatching {
            val prefs = ctx.getSharedPreferences("pulse_crash", Context.MODE_PRIVATE)
            val set = (prefs.getStringSet("thumb_blacklist", emptySet()) ?: emptySet())
                .toMutableSet()
            set.add(uri)
            prefs.edit().putStringSet("thumb_blacklist", set).apply()
            log("CRASH", "已拉黑肇事缩略图：$uri")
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
        val stage = appContext?.let { ctx ->
            runCatching {
                breadcrumbFile(ctx).takeIf { it.isFile }?.readText()?.trim()
            }.getOrNull()
        }
        val body = if (lines.isEmpty()) "（日志是空的，先重试一次连接再来看）"
        else lines.joinToString("\n\n")
        val head = buildString {
            if (!crash.isNullOrBlank()) append("=== 上次崩溃记录 ===\n$crash\n\n")
            if (!stage.isNullOrBlank()) {
                append("=== 未完成的原生阶段（疑似崩溃点） ===\n$stage\n\n")
            }
        }
        return if (head.isEmpty()) body else "$head=== 运行日志 ===\n$body"
    }

    @Synchronized
    fun clear() {
        lines.clear()
        appContext?.let { ctx -> runCatching { crashFile(ctx).delete() } }
    }
}
