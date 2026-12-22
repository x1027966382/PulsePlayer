package com.pulse.player.net

import android.content.Context
import android.net.Uri
import com.pulse.player.data.DebugLog
import com.pulse.player.data.ServerConfig
import com.pulse.player.playback.SchemeDispatchDataSource
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Enumeration

/**
 * 极简 DLNA / UPnP 数字媒体控制器（不依赖第三方库，离线可编译）。
 *
 *  - [DlnaDiscovery]：发 SSDP M-SEARCH，收集局域网内 MediaRenderer 的
 *    AVTransport 控制地址与友好名。
 *  - [DlnaControl]：通过 SOAP 调 AVTransport 的 SetAVTransportURI / Play / Stop / Seek，
 *    把当前视频推到电视/盒子。
 *  - [CastProxyServer]：手机起一个本地 HTTP 服务，把 SMB / WebDAV / 本机文件
 *    以流的形式喂给电视（电视直接拉 http/https 时则不需要它）。
 *
 * 限制：电视必须与手机在同一 Wi-Fi；远程存储文件走手机中转。
 */
object DlnaDiscovery {

    private const val SSDP_ADDR = "239.255.255.250"
    private const val SSDP_PORT = 1900
    private const val DISCOVER_TIMEOUT = 2500

    fun discover(): List<Renderer> {
        val locations = linkedMapOf<String, String>() // location -> usn
        val unicast = DatagramSocket().apply {
            soTimeout = 800
            broadcast = true
        }
        val multicast = joinMulticast()
        try {
            val msearch = buildMsearch()
            val addr = InetAddress.getByName(SSDP_ADDR)
            unicast.send(
                DatagramPacket(
                    msearch.toByteArray(StandardCharsets.UTF_8),
                    msearch.length, addr, SSDP_PORT
                )
            )
            DebugLog.log("DLNA", "已发送 M-SEARCH，等待设备回应…")

            val buf = ByteArray(2048)
            val deadline = System.currentTimeMillis() + DISCOVER_TIMEOUT
            while (System.currentTimeMillis() < deadline) {
                collect(unicast, buf, locations, "单播")
                multicast?.let { collect(it, buf, locations, "组播") }
            }
        } catch (t: Throwable) {
            DebugLog.log("DLNA", "SSDP 发现失败", t)
        } finally {
            runCatching { unicast.close() }
            runCatching { multicast?.close() }
        }
        DebugLog.log("DLNA", "SSDP 共收集到 ${locations.size} 个设备地址")

        val list = mutableListOf<Renderer>()
        for (location in locations.keys) {
            try {
                fetchRenderer(location)?.let { list.add(it) }
            } catch (t: Throwable) {
                DebugLog.log("DLNA", "解析设备 $location 失败", t)
            }
        }
        return list
    }

    /** 从某个 socket 收一帧 SSDP 报文，提取 MediaRenderer 的 LOCATION */
    private fun collect(
        socket: DatagramSocket,
        buf: ByteArray,
        out: MutableMap<String, String>,
        tag: String
    ) {
        try {
            val recv = DatagramPacket(buf, buf.size)
            socket.receive(recv)
            val msg = String(recv.data, 0, recv.length, StandardCharsets.UTF_8)
            val location = parseHeader(msg, "LOCATION")
            val usn = parseHeader(msg, "USN") ?: ""
            val isRenderer = msg.contains("MediaRenderer", ignoreCase = true) ||
                usn.contains("MediaRenderer", ignoreCase = true)
            if (location != null && isRenderer) {
                out[location] = usn
                DebugLog.log("DLNA", "$tag 收到渲染器：$location")
            }
        } catch (e: java.net.SocketTimeoutException) {
            // 这一轮没收到，继续等
        } catch (t: Throwable) {
            DebugLog.log("DLNA", "$tag 接收异常", t)
        }
    }

    /** 加入 SSDP 组播组，用于接收只发组播回包的设备（部分电视/盒子如此）。失败返回 null，不影响单播发现 */
    private fun joinMulticast(): MulticastSocket? {
        return try {
            val ni = firstNonLoopback() ?: return null
            val s = MulticastSocket(0)
            s.soTimeout = 800
            s.joinGroup(InetSocketAddress(SSDP_ADDR, SSDP_PORT), ni)
            DebugLog.log("DLNA", "已加入 SSDP 组播组（接口 ${ni.displayName}）")
            s
        } catch (t: Throwable) {
            DebugLog.log("DLNA", "加入组播组失败，仅用单播发现", t)
            null
        }
    }

    private fun firstNonLoopback(): NetworkInterface? {
        val en: Enumeration<NetworkInterface> = NetworkInterface.getNetworkInterfaces()
        for (ni in en) {
            if (ni.isLoopback || !ni.isUp) continue
            for (addr in ni.inetAddresses) {
                if (!addr.isLoopbackAddress && addr is Inet4Address) return ni
            }
        }
        return null
    }

    private fun localIp(): String {
        val en: Enumeration<NetworkInterface> = NetworkInterface.getNetworkInterfaces()
        for (ni in en) {
            if (ni.isLoopback || !ni.isUp) continue
            for (addr in ni.inetAddresses) {
                if (!addr.isLoopbackAddress && addr is Inet4Address) {
                    return addr.hostAddress ?: "127.0.0.1"
                }
            }
        }
        return "127.0.0.1"
    }

    /**
     * 真机联调一键自检：返回多行报告（本机 IP / 网络接口 / 组播加入 / 设备发现），
     * 由播放页「投屏自检」按钮触发，结果弹窗展示，方便排查搜不到设备的问题。
     */
    fun diagnose(): String = buildString {
        append("—— 投屏自检 ——\n")
        val ip = localIp()
        append("本机 IPv4：$ip\n")
        val ni = firstNonLoopback()
        append("网络接口：${ni?.displayName ?: "未找到（可能无法发现设备）"}\n")
        val mc = joinMulticast()
        append("组播加入：${if (mc != null) "成功" else "失败（仅单播，个别设备可能搜不到）"}\n")
        runCatching { mc?.close() }
        append("开始搜索设备…\n")
        val found = runCatching { discover() }.getOrDefault(emptyList())
        append("发现设备：${found.size} 台\n")
        found.forEachIndexed { i, r -> append("  ${i + 1}. ${r.name}（${r.ip}）\n") }
        if (found.isEmpty()) {
            append("\n未见设备，请核查：\n")
            append("· 手机与电视/盒子是否同一 Wi-Fi（同一网段）\n")
            append("· 电视的「多屏互动 / DLNA / 投屏」开关是否开启\n")
            append("· 路由器是否开启「AP 隔离 / 客户端隔离」（会阻断发现）\n")
            append("· 可重试搜索；安卓 11+ 若仅蜂窝在线也会搜不到\n")
        }
    }

    private fun buildMsearch(): String = buildString {
        append("M-SEARCH * HTTP/1.1\r\n")
        append("HOST: $SSDP_ADDR:$SSDP_PORT\r\n")
        append("MAN: \"ssdp:discover\"\r\n")
        append("MX: 2\r\n")
        append("ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n")
        append("\r\n")
    }

    private fun parseHeader(msg: String, key: String): String? {
        for (line in msg.lineSequence()) {
            val idx = line.indexOf(':')
            if (idx > 0 && line.substring(0, idx).trim().equals(key, ignoreCase = true)) {
                return line.substring(idx + 1).trim()
            }
        }
        return null
    }

    private fun fetchRenderer(location: String): Renderer? {
        val client = HttpClients.create(null)
        val resp = client.newCall(Request.Builder().url(location).get().build()).execute()
        val xml = resp.body?.string() ?: return null
        val (friendlyName, control, event) = parseDescription(xml, location)
        if (control.isNullOrBlank()) return null
        val ip = runCatching { URL(location).host }.getOrDefault("")
        return Renderer(friendlyName.ifBlank { ip }, control, event, ip)
    }

    private fun parseDescription(xml: String, location: String): Triple<String, String?, String?> {
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = false
        val parser = factory.newPullParser()
        parser.setInput(StringReader(xml))

        var friendlyName = ""
        var curTarget = ""          // 当前 TEXT 该写入的字段
        var inService = false
        var svcType = ""
        var svcControl = ""
        var svcEvent = ""
        val services = mutableListOf<Service>()

        while (true) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name?.lowercase().orEmpty()
                    when (tag) {
                        "friendlyname" -> curTarget = "name"
                        "service" -> {
                            inService = true
                            svcType = ""; svcControl = ""; svcEvent = ""
                        }
                        "servicetype" -> curTarget = "st"
                        "controlurl" -> curTarget = "control"
                        "eventsuburl" -> curTarget = "event"
                    }
                }
                XmlPullParser.TEXT -> {
                    val text = parser.text?.trim().orEmpty()
                    when (curTarget) {
                        "name" -> friendlyName = text
                        "st" -> svcType = text
                        "control" -> svcControl = text
                        "event" -> svcEvent = text
                    }
                }
                XmlPullParser.END_TAG -> {
                    val tag = parser.name?.lowercase().orEmpty()
                    if (tag == "service") {
                        if (svcType.contains("AVTransport", ignoreCase = true) && svcControl.isNotBlank()) {
                            services += Service(svcControl, svcEvent)
                        }
                        inService = false
                    }
                    curTarget = ""
                }
                XmlPullParser.END_DOCUMENT -> break
            }
        }
        val chosen = services.firstOrNull()
        return Triple(
            friendlyName,
            chosen?.control?.let { resolve(it, location) },
            chosen?.event?.let { resolve(it, location) }
        )
    }

    private data class Service(val control: String, val event: String?)

    private fun resolve(pathOrUrl: String, baseLocation: String): String {
        if (pathOrUrl.startsWith("http", ignoreCase = true)) return pathOrUrl
        return runCatching {
            val u = URL(baseLocation)
            val host = "${u.protocol}://${u.host}" + if (u.port != -1) ":${u.port}" else ""
            if (pathOrUrl.startsWith("/")) host + pathOrUrl else "$host/$pathOrUrl"
        }.getOrDefault(pathOrUrl)
    }

}

data class Renderer(
    val name: String,
    val controlUrl: String,
    val eventUrl: String?,
    val ip: String
)

/** 通过 SOAP 控制一个 MediaRenderer 的 AVTransport 服务 */
class DlnaControl(private val renderer: Renderer) {

    private val client: OkHttpClient = HttpClients.create(null)
    private val serviceType = "urn:schemas-upnp-org:service:AVTransport:1"

    fun setUri(uri: String, title: String, mime: String): Boolean {
        val metadata = buildMetadata(uri, title, mime)
        return soap(
            "SetAVTransportURI",
            "<InstanceID>0</InstanceID>" +
                "<CurrentURI>${esc(uri)}</CurrentURI>" +
                "<CurrentURIMetaData>${esc(metadata)}</CurrentURIMetaData>"
        )
    }

    fun play(): Boolean =
        soap("Play", "<InstanceID>0</InstanceID><Speed>1</Speed>")

    fun stop(): Boolean =
        soap("Stop", "<InstanceID>0</InstanceID>")

    fun pause(): Boolean =
        soap("Pause", "<InstanceID>0</InstanceID>")

    /** 用 DLNA 绝对时间定位，而不是依赖电视自己发 HTTP Range */
    fun seek(ms: Long): Boolean {
        val h = ms / 3_600_000
        val m = (ms % 3_600_000) / 60_000
        val s = (ms % 60_000) / 1000
        val t = String.format("%02d:%02d:%02d", h, m, s)
        return soap("Seek", "<InstanceID>0</InstanceID><Unit>ABS_TIME</Unit><Target>$t</Target>")
    }

    private fun soap(action: String, args: String): Boolean {
        val body = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
            append("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" ")
            append("s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">")
            append("<s:Body>")
            append("<u:$action xmlns:u=\"$serviceType\">$args</u:$action>")
            append("</s:Body></s:Envelope>")
        }
        val request = Request.Builder()
            .url(renderer.controlUrl)
            .header("Content-Type", "text/xml; charset=\"utf-8\"")
            .header("SOAPAction", "\"$serviceType#$action\"")
            .post(RequestBody.create("text/xml; charset=utf-8".toMediaType(), body.toByteArray(StandardCharsets.UTF_8)))
            .build()
        return runCatching {
            client.newCall(request).execute().use { it.isSuccessful }
        }.getOrDefault(false).also { ok ->
            if (!ok) DebugLog.log("DLNA", "SOAP $action 失败：控制地址 ${renderer.controlUrl}")
        }
    }

    private fun buildMetadata(uri: String, title: String, mime: String): String = buildString {
        append("<DIDL-Lite xmlns:dc=\"http://purl.org/dc/elements/1.1/\" ")
        append("xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" ")
        append("xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\">")
        append("<item id=\"0\" parentID=\"-1\" restricted=\"0\">")
        append("<dc:title>${esc(title)}</dc:title>")
        append("<upnp:class>object.item.videoItem</upnp:class>")
        append("<res protocolInfo=\"http-get:*:${esc(mime)}:*\">${esc(uri)}</res>")
        append("</item></DIDL-Lite>")
    }

    private fun esc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
}

/**
 * 手机本地 HTTP 代理：把当前视频（SMB/WebDAV/本机）以流的形式交给电视拉取。
 * http(s) 直链不需要它 —— 电视能直接访问，直接把原 URL 推给渲染器即可。
 */
class CastProxyServer(
    private val context: Context,
    private val server: ServerConfig?,
    private val uriString: String
) {

    private var serverSocket: ServerSocket? = null
    private var thread: Thread? = null

    @Volatile
    var baseUrl: String = ""
        private set

    fun start() {
        if (serverSocket != null) return
        serverSocket = ServerSocket(0, 0, InetAddress.getByName("0.0.0.0"))
        val port = serverSocket!!.localPort
        baseUrl = "http://${localIp()}:$port/cast"
        DebugLog.log("DLNA", "投屏代理已启动：$baseUrl")
        thread = Thread({
            while (serverSocket != null && !serverSocket!!.isClosed) {
                try {
                    serverSocket!!.accept().use { handle(it) }
                } catch (t: Throwable) {
                    // 关闭或异常：退出循环
                    if (serverSocket != null && !serverSocket!!.isClosed) {
                        DebugLog.log("DLNA", "代理连接处理异常", t)
                    }
                }
            }
        }, "cast-proxy").also { it.start() }
    }

    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        thread = null
        baseUrl = ""
    }

    private fun localIp(): String {
        val en: Enumeration<NetworkInterface> = NetworkInterface.getNetworkInterfaces()
        for (ni in en) {
            if (ni.isLoopback || !ni.isUp) continue
            for (addr in ni.inetAddresses) {
                if (!addr.isLoopbackAddress && addr is Inet4Address) return addr.hostAddress ?: "127.0.0.1"
            }
        }
        return "127.0.0.1"
    }

    private fun handle(sock: Socket) {
        runCatching {
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8))
            val requestLine = reader.readLine() ?: return@runCatching
            var line: String?
            var rangeStart = 0L
            var hasRange = false
            while (reader.readLine().also { line = it } != null && line!!.isNotEmpty()) {
                val l = line!!
                if (l.startsWith("Range", ignoreCase = true)) {
                    val spec = l.substringAfter(':').trim()
                    val r = spec.removePrefix("bytes=").substringBefore('-').trim()
                    rangeStart = r.toLongOrNull() ?: 0L
                    hasRange = true
                }
            }

            val ds = SchemeDispatchDataSource.factory(context, server).createDataSource()
            runCatching {
                ds.open(
                    androidx.media3.datasource.DataSpec.Builder()
                        .setUri(Uri.parse(uriString))
                        .setPosition(rangeStart)
                        .build()
                )
            }.onFailure { return@runCatching }

            val out = sock.getOutputStream()
            val mime = mimeOf(uriString)
            val header = buildString {
                append(if (hasRange) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                append("Content-Type: $mime\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Connection: close\r\n")
                append("\r\n")
            }
            out.write(header.toByteArray(StandardCharsets.UTF_8))
            out.flush()

            if (requestLine.startsWith("GET", ignoreCase = true) || requestLine.startsWith("HEAD", ignoreCase = true)) {
                val buf = ByteArray(64 * 1024)
                var n: Int
                while (true) {
                    n = ds.read(buf, 0, buf.size)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    out.flush()
                }
            }
            ds.close()
        }
        runCatching { sock.close() }
    }

    private fun mimeOf(uri: String): String {
        val ext = uri.substringAfterLast('.').lowercase()
        return when (ext) {
            "mp4" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "flv" -> "video/x-flv"
            "mov" -> "video/quicktime"
            "ts" -> "video/mp2t"
            "m3u8" -> "application/vnd.apple.mpegurl"
            "webm" -> "video/webm"
            "avi" -> "video/avi"
            "wmv" -> "video/x-ms-wmv"
            "mp3" -> "audio/mpeg"
            else -> "application/octet-stream"
        }
    }
}
