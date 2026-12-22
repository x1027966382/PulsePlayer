package com.pulse.player.net

import android.annotation.SuppressLint
import com.pulse.player.data.ServerConfig
import okhttp3.ConnectionSpec
import okhttp3.Credentials
import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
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
            val credential = Credentials.basic(server.username, server.password, Charsets.UTF_8)
            builder = builder.addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .header("Authorization", credential)
                    .build()
                chain.proceed(request)
            }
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
