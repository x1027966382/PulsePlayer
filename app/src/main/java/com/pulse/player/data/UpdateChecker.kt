package com.pulse.player.data

import com.pulse.player.net.HttpClients
import okhttp3.Request

/**
 * 应用内检查更新：查 GitHub Releases latest，与当前 versionName 比对。
 *
 * 下载走浏览器打开 APK 直链，不申请 REQUEST_INSTALL_PACKAGES：
 * 应用内下载安装要处理未知来源授权、下载进度、校验失败等一串状态，
 * 浏览器下载 + 系统安装器是同类开源应用最稳妥的常规做法，签名一致可覆盖升级。
 *
 * 版本比对只看 versionName（如 3.18）：每个正式版都升 versionName，
 * 同版本重建（build 号不同）不提示，避免装了最新构建还反复弹窗。
 * build 号只用于展示。
 */
object UpdateChecker {

    private const val LATEST_URL =
        "https://api.github.com/repos/x1027966382/PulsePlayer/releases/latest"

    /** 静默检查间隔：每天最多一次 */
    const val SILENT_INTERVAL_MS = 24L * 60 * 60 * 1000

    data class ReleaseInfo(
        val tag: String,
        val version: String,
        val build: Int?,
        val notes: String,
        val pageUrl: String,
        val apkUrl: String?,
    ) {
        val displayVersion: String
            get() = if (build != null) "v$version-build$build" else "v$version"
        /** 下载优先 APK 直链，没有资产时退回 Release 页面 */
        val downloadUrl: String get() = apkUrl ?: pageUrl
    }

    sealed class Outcome {
        data class Latest(val release: ReleaseInfo) : Outcome()
        data class UpdateAvailable(val release: ReleaseInfo) : Outcome()
        data class Failed(val reason: String) : Outcome()
    }

    /** 解析 tag：v3.18-build17 / v3.18 / 3.18 → (version, build)；解析不了返回 null */
    fun parseTag(tag: String): Pair<String, Int?>? {
        val m = Regex("""^v?(\d+(?:\.\d+)*)(?:-build(\d+))?$""")
            .matchEntire(tag.trim()) ?: return null
        return m.groupValues[1] to m.groupValues[2].toIntOrNull()
    }

    /** 版本号逐段数值比较：>0 表示 a 更新，<0 表示 b 更新，0 相同 */
    fun compareVersions(a: String, b: String): Int {
        val pa = a.split('.').map { it.toIntOrNull() ?: 0 }
        val pb = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val d = (pa.getOrElse(i) { 0 }) - (pb.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }

    fun isNewer(remoteVersion: String, currentVersion: String): Boolean =
        compareVersions(remoteVersion, currentVersion) > 0

    /** 静默检查是否到期：关了开关永不查；从未查过或距上次满一天才查 */
    fun shouldSilentCheck(autoEnabled: Boolean, lastCheckAt: Long, now: Long): Boolean {
        if (!autoEnabled) return false
        if (lastCheckAt <= 0L) return true
        return now - lastCheckAt >= SILENT_INTERVAL_MS
    }

    /**
     * 解析 GitHub Releases API 的 latest 响应。
     * 只抽需要的字段，不引 JSON 库进纯逻辑层，方便单测；
     * 字段缺失/tag 解析不了返回 null，调用方按失败处理，绝不崩。
     */
    fun parseReleaseJson(json: String): ReleaseInfo? {
        val tag = extractJsonString(json, "tag_name") ?: return null
        val (version, build) = parseTag(tag) ?: return null
        val pageUrl = extractJsonString(json, "html_url").orEmpty()
        val notes = extractJsonString(json, "body").orEmpty().trim()
        val apkUrl = Regex(""""browser_download_url"\s*:\s*"((?:\\.|[^"\\])*)"""")
            .findAll(json)
            .map { unescapeJsonString(it.groupValues[1]) }
            .firstOrNull { it.endsWith(".apk", ignoreCase = true) }
        return ReleaseInfo(tag, version, build, notes, pageUrl, apkUrl)
    }

    private fun extractJsonString(json: String, field: String): String? =
        Regex(""""$field"\s*:\s*"((?:\\.|[^"\\])*)"""")
            .find(json)?.let { unescapeJsonString(it.groupValues[1]) }

    private fun unescapeJsonString(s: String): String {
        if ('\\' !in s) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val e = s[i + 1]) {
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'b' -> { sb.append('\b'); i += 2 }
                    'f' -> { sb.append('\u000C'); i += 2 }
                    'u' -> {
                        val hex = s.substring(i + 2, minOf(i + 6, s.length))
                        val code = hex.toIntOrNull(16)
                        if (code != null && hex.length == 4) {
                            sb.append(code.toChar()); i += 6
                        } else {
                            sb.append(e); i += 2
                        }
                    }
                    else -> { sb.append(e); i += 2 }
                }
            } else {
                sb.append(c); i++
            }
        }
        return sb.toString()
    }

    /**
     * 同步检查（调用方放后台线程）。任何网络/解析失败都收敛成 Failed 并记日志，不抛。
     */
    fun check(currentVersion: String): Outcome {
        return try {
            val request = Request.Builder()
                .url(LATEST_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "PulsePlayer/$currentVersion")
                .build()
            HttpClients.createFast(null).newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    DebugLog.log("UPDATE", "检查更新失败 HTTP ${resp.code}")
                    return Outcome.Failed("服务器返回 ${resp.code}")
                }
                val body = resp.body?.string().orEmpty()
                val release = parseReleaseJson(body)
                    ?: run {
                        DebugLog.log("UPDATE", "检查更新失败：响应解析不了")
                        return Outcome.Failed("响应解析失败")
                    }
                DebugLog.log(
                    "UPDATE",
                    "检查更新：当前 v$currentVersion，最新 ${release.displayVersion}"
                )
                if (isNewer(release.version, currentVersion)) {
                    Outcome.UpdateAvailable(release)
                } else {
                    Outcome.Latest(release)
                }
            }
        } catch (t: Throwable) {
            DebugLog.log("UPDATE", "检查更新失败：${t.javaClass.simpleName} ${t.message ?: ""}")
            Outcome.Failed("网络不可用")
        }
    }
}
