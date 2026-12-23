package com.pulse.player.net

import android.util.Xml
import com.pulse.player.data.DebugLog
import com.pulse.player.data.MediaEntry
import com.pulse.player.data.ServerConfig
import com.pulse.player.util.TextFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.io.StringReader
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * 极简 WebDAV 客户端：PROPFIND 列目录。
 * 播放本身走 OkHttp Range 请求（见 playback 包），不需要这里参与。
 *
 * 注意：baseUrl() 里已经包含挂载路径（basePath），所以调用方传进来的必须是
 * 「相对 baseUrl 之后的绝对 URL」，不要再把 basePath 拼一遍 —— 之前的版本
 * 就是两边都拼，请求变成 /dav/dav/ 直接 404。
 */
class WebDavClient(private val server: ServerConfig) {

    private val client = HttpClients.create(server)

    /** 服务器挂载根，如 https://nas.local:5006/dav/ */
    fun baseUrl(): String = baseUrl(server.basePath)

    /** 用指定挂载路径拼根地址（供路径探测用） */
    fun baseUrl(rawPath: String): String {
        val scheme = if (server.https) "https" else "http"
        val port = server.port.takeIf { it in 1..65535 } ?: if (server.https) 443 else 80
        val raw = rawPath.trim()
        val path = when {
            raw.isEmpty() || raw == "/" -> "/"
            raw.startsWith("/") -> if (raw.endsWith("/")) raw else "$raw/"
            else -> "/${raw.trimEnd('/')}/"
        }
        return "$scheme://${server.host}:$port$path"
    }

    /**
     * 在同一个 host:port 上挨个试常见的 WebDAV 挂载路径。
     *
     * 404 基本都是"路径不对"而不是"连不上"：群晖的 WebDAV 在根路径 `/`，
     * Nextcloud 在 /remote.php/dav/files/用户名/，Alist 才是 /dav。
     * 与其让用户反复猜，不如直接试一遍。
     *
     * 每个候选路径都试两种形态：带尾斜杠（WebDAV 集合的标准形态）和
     * 不带尾斜杠（个别服务端配置只认裸路径）。
     *
     * @param skipPath 调用方已经确认 404 的路径（如当前 basePath），不再重复试。
     * 之前 /dav 会被试 3 次：首次打开 1 次 + 探测里带斜杠/裸路径各 1 次，
     * 而 baseUrl() 恒带尾斜杠，两种形态实际是同一个 URL。
     */
    suspend fun findWorkingBase(skipPath: String? = null): PathProbe = withContext(Dispatchers.IO) {
        val user = server.username
        val skip = skipPath?.trim()?.let { if (it.isBlank() || it == "/") "/" else "/" + it.trim('/') }
        val candidates = buildList {
            add(server.basePath.trim())
            add("/")
            add("/dav")
            add("/webdav")
            if (user.isNotBlank()) {
                add("/remote.php/dav/files/$user")
                add("/dav/files/$user")
                add("/owncloud/remote.php/dav/files/$user")
                add("/remote.php/webdav")
            }
        }.map { it.ifBlank { "/" } }
            .map { if (it == "/") "/" else "/" + it.trim('/') }
            .distinct()
            .filter { it != skip }

        val attempts = mutableListOf<String>()
        val triedUrls = mutableSetOf<String>()
        for (path in candidates) {
            // 先试标准形态（带尾斜杠），再试裸路径；同一 URL 只发一次
            for (withSlash in listOf(true, false)) {
                val label = if (path == "/") "/" else path
                val shown = if (withSlash) label else label.trimEnd('/').ifBlank { "/" }
                val url = if (withSlash) baseUrl(path) else baseUrl(path).trimEnd('/').ifBlank { baseUrl(path) }
                if (path == "/" && !withSlash) continue // 根路径裸形态与带斜杠是同一请求
                if (!triedUrls.add(url)) continue
                try {
                    val entries = list(url, normalize = withSlash)
                    DebugLog.log("WebDAV", "探测成功：$shown 可用（${entries.size} 项）")
                    return@withContext PathProbe(
                        foundPath = path,
                        itemCount = entries.size,
                        attempts = attempts
                    )
                } catch (e: Exception) {
                    val reason = e.message?.lineSequence()?.firstOrNull()?.take(52)
                        ?: e.javaClass.simpleName
                    attempts += "「$shown」→ $reason"
                    DebugLog.log("WebDAV", "探测失败「$shown」：$reason")
                }
            }
        }
        PathProbe(foundPath = null, itemCount = 0, attempts = attempts)
    }

    /**
     * 列目录。[url] 可以是 baseUrl() 本身，也可以是条目 href 解析出来的绝对地址。
     * [includeSubtitles] 为真时连同名字幕文件一起返回（播放页找同目录字幕用），
     * 首页浏览默认不带。
     */
    suspend fun list(
        url: String,
        normalize: Boolean = true,
        includeSubtitles: Boolean = false
    ): List<MediaEntry> = withContext(Dispatchers.IO) {
        val target = if (normalize) normalizeDir(url) else url.trim().substringBefore('?')
        val startedAt = System.currentTimeMillis()
        DebugLog.log("WebDAV", "PROPFIND → $target")

        val request = try {
            Request.Builder()
                .url(target)
                .header("Depth", "1")
                .header("Accept", "*/*")
                .header("User-Agent", "PulseVideo/2.0")
                .method("PROPFIND", PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType()))
                .build()
        } catch (e: IllegalArgumentException) {
            throw IOException("地址不合法：$target\n请检查地址里有没有空格或特殊字符。", e)
        }

        val response = try {
            client.newCall(request).execute()
        } catch (e: Exception) {
            DebugLog.log(
                "WebDAV",
                "PROPFIND $target 失败（${System.currentTimeMillis() - startedAt}ms，请求没收到应答）",
                e
            )
            throw IOException(friendly(e), e)
        }

        response.use { r ->
            val elapsed = System.currentTimeMillis() - startedAt
            DebugLog.log("WebDAV", "PROPFIND $target ← HTTP ${r.code}（$elapsed ms）")
            if (r.code == 207 || r.isSuccessful) {
                val xml = r.body?.string().orEmpty()
                if (!xml.contains("multistatus", ignoreCase = true)) {
                    DebugLog.log(
                        "WebDAV",
                        "$target 返回 2xx 但不是 multistatus（前 120 字符：${xml.take(120)}）"
                    )
                    throw IOException(
                        "这个地址返回的不是 WebDAV 目录列表。\n" +
                            "常见原因：挂载路径填错了。群晖/威联通一般填 /dav，Nextcloud 是 " +
                            "/remote.php/dav/files/你的用户名/，Alist 是 /dav。"
                    )
                }
                val entries = try {
                    parseMultistatus(xml, target, includeSubtitles)
                } catch (e: Exception) {
                    DebugLog.log(
                        "WebDAV",
                        "$target 的 207 报文解析失败（长度 ${xml.length}，前 200 字符：${xml.take(200)}）",
                        e
                    )
                    throw IOException(
                        "服务器返回了目录数据，但解析失败：${e.javaClass.simpleName}: ${e.message}\n" +
                            "详情已记入调试日志。",
                        e
                    )
                }
                DebugLog.log("WebDAV", "$target 列出 ${entries.size} 项")
                entries
            } else {
                val msg = codeMessage(r.code, r.header("WWW-Authenticate"), target)
                DebugLog.log("WebDAV", "$target ← HTTP ${r.code}：${msg.lineSequence().firstOrNull()}")
                throw IOException(msg)
            }
        }
    }

    // ------------------------------------------------------------ 解析

    private fun parseMultistatus(
        xml: String,
        requestUrl: String,
        includeSubtitles: Boolean = false
    ): List<MediaEntry> {
        val parser = Xml.newPullParser()
        parser.setInput(StringReader(xml))

        val result = mutableListOf<MediaEntry>()
        var href: String? = null
        var displayName: String? = null
        var size = 0L
        var isDirectory = false
        var contentType: String? = null

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            // START_DOCUMENT / TEXT 等状态下 name 是 null，不能直接解引用
            val tag = parser.name?.substringAfterLast(':').orEmpty()
            when (event) {
                XmlPullParser.START_TAG -> when (tag) {
                    "response" -> {
                        href = null; displayName = null; size = 0L
                        isDirectory = false; contentType = null
                    }
                    "href" -> href = safeText(parser)
                    "displayname" -> displayName = safeText(parser)
                    "getcontentlength" -> size = safeText(parser)?.toLongOrNull() ?: 0L
                    "getcontenttype" -> contentType = safeText(parser)
                    "collection" -> isDirectory = true
                }
                XmlPullParser.END_TAG -> if (tag == "response" && href != null) {
                    val entry = buildEntry(href, displayName, size, isDirectory, contentType, includeSubtitles)
                    if (entry != null && !isSelf(entry.uri, requestUrl)) {
                        result += entry
                    }
                }
            }
            event = parser.next()
        }
        return result.sortedWith(compareByDescending<MediaEntry> { it.isDirectory }.thenBy { it.name })
    }

    private fun safeText(parser: XmlPullParser): String? = runCatching {
        if (parser.isEmptyElementTag) null else parser.nextText()
    }.getOrNull()

    private fun buildEntry(
        rawHref: String,
        displayName: String?,
        size: Long,
        isDirectory: Boolean,
        contentType: String?,
        includeSubtitles: Boolean = false
    ): MediaEntry? {
        val resolved = resolveHref(rawHref) ?: return null
        // 目录 URL 必须以 / 结尾：否则下一次 PROPFIND 会吃 301，OkHttp 会把方法降级成 GET
        var fullUrl = resolved.toString()
        if (isDirectory && !fullUrl.endsWith("/")) fullUrl += "/"

        val decodedHref = TextFormat.urlDecodeOrSelf(rawHref)
        val name = (displayName?.takeIf { it.isNotBlank() }
            ?: decodedHref.trimEnd('/').substringAfterLast('/')).ifBlank { "未命名" }

        return when {
            isDirectory -> MediaEntry(name, fullUrl, isDirectory = true)
            isVideoFile(name, contentType) -> MediaEntry(name, fullUrl, isDirectory = false, size = size)
            includeSubtitles &&
                com.pulse.player.data.SubtitleMatch.isSubtitleFile(name) ->
                MediaEntry(name, fullUrl, isDirectory = false, size = size)
            else -> null   // 忽略 nfo / 图片等无关文件（字幕仅在找同名字幕时带上）
        }
    }

    /** 服务端返回的 href 可能是绝对地址、绝对路径或以 / 结尾的相对路径，用 HttpUrl 统一解析 */
    private fun resolveHref(rawHref: String): HttpUrl? {
        val href = rawHref.trim().substringBefore('#')
        if (href.isBlank()) return null
        val base = baseUrl().toHttpUrlOrNull() ?: return null
        return runCatching { base.resolve(href) }.getOrNull()
    }

    /**
     * 判断这条是不是"当前目录自己"。
     * 服务器返回的 href 可能带 %E4%B8%AD 这种编码、末尾可能差一个 /，所以要解码后比。
     */
    private fun isSelf(entryUrl: String, requestUrl: String): Boolean {
        fun normalize(u: String): String {
            val noQuery = u.substringBefore('?').substringBefore('#')
            val decoded = TextFormat.urlDecodeOrSelf(noQuery)
            return decoded.trimEnd('/').lowercase()
        }
        return normalize(entryUrl) == normalize(requestUrl)
    }

    // ------------------------------------------------------------ 错误信息

    private fun codeMessage(code: Int, wwwAuthenticate: String?, url: String): String {
        val lookPath = runCatching { url.toHttpUrlOrNull()?.encodedPath }.getOrNull() ?: ""
        return when (code) {
            401 -> buildString {
                append("认证失败（401）。\n账号或密码不对")
                if (wwwAuthenticate?.contains("Digest", ignoreCase = true) == true) {
                    append("（服务器要求 Digest 认证，已自动尝试仍被拒）。\n")
                    append("检查账号密码，或给该账号设置一个应用专用密码。")
                } else {
                    append("。群晖、Nextcloud 开了两步验证时，要用「应用密码」。")
                }
            }
            403 -> "没有访问权限（403）。\n账号能登录，但这个目录不允许读。检查共享权限。"
            404 -> buildString {
                append("路径不存在（404）：$lookPath\n")
                append("请求发到了 ${server.host}:${server.port}，那台服务器在线，但没有 $lookPath 这个 WebDAV 路径。\n\n")
                append("常见对应关系：\n")
                append("· 群晖 DSM：路径留空（WebDAV 在端口 5005/5006 的根目录，没有 /dav）\n")
                append("· Nextcloud：/remote.php/dav/files/用户名/\n")
                append("· Alist：/dav\n")
                append("· 威联通 / 自建 Nginx：看 WebDAV 服务的 alias 配置")
            }
            405 -> "这个地址不接受 PROPFIND（405），说明它不是 WebDAV 服务，可能只是个网页。\n检查端口和路径。"
            301, 302, 307, 308 -> "服务器要求跳转到别处（$code）。\n多半是路径少了结尾的 /，或者 http 应该换成 https。"
            500 -> "服务器内部错误（500）。\nNAS 上的 WebDAV 服务可能没启动，或磁盘离线。"
            502, 503, 504 -> "服务器暂时不可用（$code）。稍后再试。"
            else -> "WebDAV 返回 HTTP $code。"
        }
    }

    private fun friendly(error: Throwable): String {
        val chain = generateSequence(error) { it.cause }.toList()
        val all = chain.joinToString(" ") { it.message ?: it.javaClass.simpleName }
        return when {
            chain.any { it is UnknownHostException } ->
                "找不到主机「${server.host}」。\n请把地址改成 IP，例如 192.168.1.10。"

            chain.any { it is SSLException } ->
                "HTTPS 证书校验失败。\nNAS 基本都是自签名证书 —— 回设置里打开「忽略证书校验」再试。"

            chain.any { it is ConnectException } ->
                "连不上 ${server.host}:${server.port}。\n检查端口是否正确（WebDAV 常见 5005/5006、80/443），以及 NAS 的 WebDAV 服务是否开启。"

            chain.any { it is SocketTimeoutException } ->
                "连接 ${server.host}:${server.port} 超时。\n检查手机和 NAS 是否同一网络、端口是否被防火墙拦了。"

            else -> "WebDAV 访问失败：${all.take(220)}"
        }
    }

    /** 目录 URL 统一补尾斜杠，去掉查询串 */
    private fun normalizeDir(url: String): String {
        val trimmed = url.trim().substringBefore('?')
        return if (trimmed.endsWith("/")) trimmed else "$trimmed/"
    }

    companion object {
        private val VIDEO_EXTS = setOf(
            "mp4", "mkv", "webm", "mov", "m4v", "3gp", "3g2", "ts", "m2ts", "mts",
            "mpg", "mpeg", "mpe", "wmv", "flv", "f4v", "ogv", "avi", "rmvb", "rm"
        )

        fun isVideoFile(name: String, contentType: String? = null): Boolean {
            if (contentType?.startsWith("video/") == true) return true
            val ext = name.substringAfterLast('.', "").lowercase()
            return ext in VIDEO_EXTS
        }

        private const val PROPFIND_BODY =
            "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<d:propfind xmlns:d=\"DAV:\"><d:prop>" +
            "<d:displayname/><d:resourcetype/><d:getcontentlength/>" +
            "<d:getcontenttype/><d:getlastmodified/>" +
            "</d:prop></d:propfind>"
    }
}

/** 路径探测结果：foundPath 为 null 表示所有候选路径都失败了，attempts 里记录每个路径各自的原因 */
data class PathProbe(
    val foundPath: String?,
    val itemCount: Int,
    val attempts: List<String>
)
