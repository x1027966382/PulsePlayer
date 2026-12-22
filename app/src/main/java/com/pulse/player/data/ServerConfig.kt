package com.pulse.player.data

import org.json.JSONObject

enum class ServerType { SMB, WEBDAV }

/**
 * 一台网络存储服务器的配置。
 *
 * SMB：  host + port(固定445) + share(共享名，可空=先列共享)
 * WebDAV: host + port + basePath(挂载路径，如 /dav/) + https + allowInsecure
 */
data class ServerConfig(
    val id: String,
    val type: ServerType,
    val name: String,
    val host: String,
    val port: Int,
    val share: String = "",
    val basePath: String = "",
    val https: Boolean = false,
    val username: String = "",
    val password: String = "",
    /** HTTPS 自签名证书：跳过证书与主机名校验 */
    val allowInsecure: Boolean = false,
    /** 老设备只支持 SMB1 时打开 */
    val forceSmb1: Boolean = false
) {

    fun toJSON(): JSONObject = JSONObject().apply {
        put("id", id)
        put("type", type.name)
        put("name", name)
        put("host", host)
        put("port", port)
        put("share", share)
        put("basePath", basePath)
        put("https", https)
        put("username", username)
        put("password", password)
        put("allowInsecure", allowInsecure)
        put("forceSmb1", forceSmb1)
    }

    companion object {
        fun fromJSON(o: JSONObject): ServerConfig = ServerConfig(
            id = o.optString("id"),
            type = if (o.optString("type") == "WEBDAV") ServerType.WEBDAV else ServerType.SMB,
            name = o.optString("name"),
            host = o.optString("host"),
            port = o.optInt("port", 0),
            share = o.optString("share"),
            basePath = o.optString("basePath"),
            https = o.optBoolean("https", false),
            username = o.optString("username"),
            password = o.optString("password"),
            allowInsecure = o.optBoolean("allowInsecure", false),
            forceSmb1 = o.optBoolean("forceSmb1", false)
        )
    }
}
