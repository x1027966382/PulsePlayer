package com.pulse.player.net

import com.pulse.player.data.DebugLog
import com.pulse.player.data.MediaEntry
import com.pulse.player.data.ServerConfig
import jcifs.CIFSContext
import jcifs.config.PropertyConfiguration
import jcifs.context.BaseContext
import jcifs.smb.NtlmPasswordAuthenticator
import jcifs.smb.SmbAuthException
import jcifs.smb.SmbException
import jcifs.smb.SmbFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Properties

/**
 * SMB2/3 客户端（jcifs-ng）。
 *
 * 这里有两个坑必须踩过才知道：
 *  1. 不能用 SingletonContext。它按主机缓存会话，先用匿名或错密码连一次之后，
 *     后面就算改成正确账号也还是复用旧会话 —— 表现就是"密码明明对，却一直连不上"。
 *     所以每次操作都新建一个 BaseContext，用完 close。
 *  2. jcifs-ng 的 SmbFile 根本不解析 URL 里的端口，永远连 445。
 *     填了别的端口不会更"灵活"，只会连到 445 上失败，所以这里直接给出明确提示。
 */
object SmbClient {

    const val DEFAULT_PORT = 445

    /** 建一条独立的 CIFS 上下文（含凭据与超时的完整配置） */
    fun createContext(server: ServerConfig?): CIFSContext {
        val cfg = if (server == null) Properties() else properties(server)
        val base = BaseContext(PropertyConfiguration(cfg))
        val raw = (server?.username ?: "").replace("\\\\", "\\").trim()
        if (raw.isEmpty()) {
            // 没有用户名：走匿名（null session）。失败时下面的错误提示会告诉用户要填账号
            return base.withAnonymousCredentials()
        }
        val (domain, user) = if (raw.contains('\\')) {
            raw.substringBefore('\\') to raw.substringAfter('\\')
        } else {
            "" to raw
        }
        return base.withCredentials(NtlmPasswordAuthenticator(domain, user, server?.password ?: ""))
    }

    private fun properties(server: ServerConfig): Properties = Properties().apply {
        // 版本：默认让 jcifs 自己从 SMB1 谈到 SMB3.1.1；老设备可以强制降到 SMB1
        setProperty("jcifs.smb.client.minVersion", "SMB1")
        setProperty("jcifs.smb.client.maxVersion", if (server.forceSmb1) "SMB1" else "SMB311")
        // 超时：默认 30s+ 太久，手机上都以为卡死了
        setProperty("jcifs.smb.client.connTimeout", "12000")
        setProperty("jcifs.smb.client.responseTimeout", "20000")
        setProperty("jcifs.smb.client.soTimeout", "35000")
        setProperty("jcifs.smb.client.sessionTimeout", "120000")
        // 只走 DNS 和 UDP 广播，别去查 lmhosts；Android 上没有 NetBIOS 名字缓存
        setProperty("jcifs.resolveOrder", "DNS,BCAST")
        setProperty("jcifs.netbios.retryTimeout", "1200")
        setProperty("jcifs.netbios.retryCount", "1")
        // DFS 在企业网络里有意义，家用 NAS 上只会增加一次无谓查询
        setProperty("jcifs.smb.client.dfs.disabled", "true")
        setProperty("jcifs.smb.client.listSize", "65483")
        setProperty("jcifs.smb.client.useUnicode", "true")
    }

    /** jcifs 不支持自定义端口，这里提前拦下来给出人话 */
    private fun checkPort(server: ServerConfig) {
        if (server.port in 1..65535 && server.port != DEFAULT_PORT) {
            throw IOException(
                "SMB 只能走 445 端口（当前填的是 ${server.port}）。\n" +
                    "请确认 NAS 的 SMB 服务端口是 445，或改用 WebDAV 访问。"
            )
        }
    }

    /**
     * [path] 形如 "" (列共享) 或 "share/dir/"。
     * [includeSubtitles] 为真时连同名字幕文件一起返回（播放页找同目录字幕用），
     * 首页浏览默认不带，列表里不出现字幕文件。
     */
    suspend fun list(
        server: ServerConfig,
        path: String,
        includeSubtitles: Boolean = false
    ): List<MediaEntry> =
        withContext(Dispatchers.IO) {
            checkPort(server)
            val ctx = createContext(server)
            val startedAt = System.currentTimeMillis()
            val url = "smb://${server.host}/" + path.trimStart('/')
            DebugLog.log("SMB", "列目录 → $url（用户=${server.username.ifBlank { "匿名/游客" }}）")
            try {
                val dir = try {
                    SmbFile(url, ctx)
                } catch (e: Exception) {
                    DebugLog.log("SMB", "$url 创建会话失败（${System.currentTimeMillis() - startedAt}ms）", e)
                    throw IOException(friendly(e, server, path), e)
                }

                val children = try {
                    dir.listFiles()
                } catch (e: Exception) {
                    DebugLog.log("SMB", "$url 列表失败（${System.currentTimeMillis() - startedAt}ms）", e)
                    throw IOException(friendly(e, server, path), e)
                }
                DebugLog.log("SMB", "$url ← ${children.size} 项（${System.currentTimeMillis() - startedAt}ms）")

                val atRoot = path.isBlank()
                val result = ArrayList<MediaEntry>(children.size)
                for (child in children) {
                    val name = runCatching { child.name }.getOrNull() ?: continue
                    if (atRoot && name.endsWith("\$")) continue      // 过滤 C$ / ADMIN$ 等管理共享
                    val display = name.trimEnd('/')
                    if (display.isBlank()) continue
                    val isDir = runCatching { child.isDirectory }.getOrDefault(false)
                    if (!isDir && !WebDavClient.isVideoFile(display) &&
                        !(includeSubtitles && com.pulse.player.data.SubtitleMatch.isSubtitleFile(display))
                    ) continue
                    result += MediaEntry(
                        name = display,
                        uri = runCatching { child.url.toString() }.getOrDefault(""),
                        isDirectory = isDir,
                        size = runCatching { child.length() }.getOrDefault(0L),
                        modified = runCatching { child.lastModified() }.getOrDefault(0L)
                    )
                }
                result.sortedWith(compareByDescending<MediaEntry> { it.isDirectory }.thenBy { it.name })
            } finally {
                runCatching { ctx.close() }
            }
        }

    /** 把底层异常翻译成用户能照着处理的提示 */
    fun friendly(error: Throwable, server: ServerConfig, path: String = ""): String {
        val chain = generateSequence(error) { it.cause }.toList()
        val all = chain.joinToString(" ") { it.message ?: it.javaClass.simpleName }

        return when {
            chain.any { it is UnknownHostException } ->
                "找不到主机「${server.host}」。\nNAS 的机器名在手机上经常解析不了，请把地址改成 IP，例如 192.168.1.10。"

            chain.any { it is ConnectException } || chain.any { it is NoRouteToHostException } ->
                "连不上 ${server.host}:445。\n可能原因：NAS 没开 SMB 服务、防火墙拦了 445、或手机不在同一个局域网。"

            chain.any { it is SocketTimeoutException } ->
                "连接 ${server.host}:445 超时。\n请检查 NAS 的 SMB 服务是否开启，以及手机和 NAS 是否同一网段。"

            chain.any { it is SmbAuthException } ->
                "登录被拒绝：账号或密码不对。" +
                    if (server.username.isBlank()) {
                        "\n当前是匿名访问，这台服务器应该需要填账号密码。"
                    } else {
                        "\n如果开了两步验证，需要用「应用密码」而不是登录密码。"
                    }

            error is SmbException -> when (error.ntStatus) {
                0xC0000022.toInt() -> "没有访问权限（账号对但没权限看这个共享）。\n换个账号，或在 NAS 上给该用户授权。"
                0xC000006D.toInt(), 0xC000006A.toInt() -> "登录被拒绝：账号或密码不对。"
                0xC00000CC.toInt() -> "共享名「${path.trim('/')}」不存在。\n把共享名留空可以先列出所有共享。"
                0xC0000034.toInt() -> "路径不存在：${path.ifBlank { "/" }}\n可能已被移动或删除。"
                0xC00000C3.toInt(), 0xC00000C4.toInt() -> "该共享不可用（可能是光驱或离线磁盘）。"
                else -> buildString {
                    append("SMB 访问失败。")
                    if (path.isBlank()) {
                        append("\n\n部分 NAS（尤其是群晖、TrueNAS）不允许匿名枚举共享列表。")
                        append("\n请手动填写共享名，比如 homes、video、media。")
                    }
                    append("\n底层信息：").append(all.take(200))
                }
            }

            else -> "SMB 访问失败：${error.message ?: error.javaClass.simpleName}"
        }
    }
}
