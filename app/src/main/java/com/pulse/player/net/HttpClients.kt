package com.pulse.player.net

import android.annotation.SuppressLint
import com.pulse.player.data.ServerConfig
import okhttp3.Authenticator
import okhttp3.ConnectionSpec
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * 统一构造带认证的 OkHttpClient。
 *
 * 除了 Basic 认证，还要处理两件真会让人连不上的事：
 *  - NAS 上的 HTTPS 基本都用自签名证书 → 默认校验必然 SSLHandshakeException，
 *    所以提供「忽略证书校验」开关。
 *  - 老设备只支持 TLS 1.0/1.1 或弱套件 → 加上 COMPATIBLE_TLS。
 */
object HttpClients {

    private val cache = ConcurrentHashMap<String, OkHttpClient>()
    private val fastCache = ConcurrentHashMap<String, OkHttpClient>()

    private val base: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /**
     * 播放用的 client 允许 45s 读超时（弱网缓冲要留余量）；
     * 但索引探测是「发一个小 Range 就走」，卡住 45s 会把整个首帧拖死，
     * 所以索引单独用短超时，失败就尽快降级而不是让画面一直黑着。
     */
    private val fastBase: OkHttpClient = base.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .build()

    fun create(server: ServerConfig?): OkHttpClient =
        clientFor(server, cache, base)

    /** 索引/探测专用：短超时，绝不让远程卡顿拖住播放器 */
    fun createFast(server: ServerConfig?): OkHttpClient =
        clientFor(server, fastCache, fastBase)

    private fun clientFor(
        server: ServerConfig?,
        pool: ConcurrentHashMap<String, OkHttpClient>,
        baseClient: OkHttpClient
    ): OkHttpClient {
        if (server == null) return baseClient
        val key = listOf(
            server.id, server.host, server.port.toString(), server.https.toString(),
            server.username, server.password.hashCode().toString(),
            server.allowInsecure.toString()
        ).joinToString("|")
        return pool.getOrPut(key) { build(server, baseClient) }
    }

    private fun build(server: ServerConfig, baseClient: OkHttpClient = base): OkHttpClient {
        var builder = baseClient.newBuilder()

        if (server.username.isNotBlank()) {
            val auth = ServerAuth(server)
            builder = builder
                .addInterceptor { chain -> chain.proceed(auth.authorize(chain.request())) }
                .authenticator(auth)
        }

        // 老 NAS 的 TLS 版本/套件很旧，默认配置会直接握手失败
        builder = builder.connectionSpecs(
            listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS, ConnectionSpec.CLEARTEXT)
        )

        if (server.https && server.allowInsecure) {
            builder = builder
                .sslSocketFactory(trustAllFactory, trustAllManager)
                .hostnameVerifier { _, _ -> true }
        }

        return builder.build()
    }

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private val trustAllManager: X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    @get:SuppressLint("TrustAllX509TrustManager")
    private val trustAllFactory: javax.net.ssl.SSLSocketFactory by lazy {
        val context = SSLContext.getInstance("TLS")
        context.init(null, arrayOf<TrustManager>(trustAllManager), SecureRandom())
        context.socketFactory
    }
}

/**
 * 一台服务器的 HTTP 认证：预先带 Basic（多数 NAS 直接认，省一次 401 往返），
 * 服务端回 Digest 挑战时由 Authenticator 换 Digest 重试，并缓存挑战，
 * 后续请求（播放 Range、列目录）直接带 Digest，不再每请求吃一次 401。
 *
 * 安全边界：Authorization 只发给服务器自己的 host。条目 href 解析出的
 * 异 host 地址、重定向到第三方时绝不带凭据（旧版拦截器无条件加头，
 * 异 host 初始请求会把账号密码送出去）。
 */
private class ServerAuth(private val server: ServerConfig) : Authenticator {

    private val basic = Credentials.basic(server.username, server.password, Charsets.UTF_8)
    private val challenge = AtomicReference<DigestAuth.Challenge?>(null)
    private val cnonce = AtomicReference("")
    private val nc = AtomicInteger(0)

    private fun sameHost(request: Request): Boolean =
        request.url.host.equals(server.host, ignoreCase = true)

    private fun digestHeader(request: Request, ch: DigestAuth.Challenge, count: Int): String? {
        val uri = request.url.encodedPath +
            (request.url.encodedQuery?.let { "?$it" } ?: "")
        return DigestAuth.authorization(
            ch, server.username, server.password,
            request.method, uri, count, cnonce.get()
        )
    }

    /** 拦截器入口：同 host 且请求还没带认证头时才加（已有头不覆盖） */
    fun authorize(request: Request): Request {
        if (!sameHost(request) || request.header("Authorization") != null) return request
        val ch = challenge.get()
        val header = ch?.let { digestHeader(request, it, nc.incrementAndGet()) } ?: basic
        return request.newBuilder().header("Authorization", header).build()
    }

    override fun authenticate(route: Route?, response: Response): Request? {
        val request = response.request
        if (!sameHost(request)) return null
        val ch = DigestAuth.parse(response.headers("WWW-Authenticate")) ?: return null
        // 已经带 Digest 还 401 且 nonce 没过期：多半账号密码不对，
        // 再试只会死循环，交回上层报错。stale=true 是 nonce 过期，换新重试
        val prior = request.header("Authorization").orEmpty()
        if (prior.startsWith("Digest", ignoreCase = true) && !ch.stale &&
            challenge.get()?.nonce == ch.nonce
        ) return null
        challenge.set(ch)
        cnonce.set(DigestAuth.newCnonce())
        nc.set(1)
        val header = digestHeader(request, ch, 1) ?: return null
        return request.newBuilder().header("Authorization", header).build()
    }
}
