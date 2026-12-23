package com.pulse.player.net

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * HTTP Digest 认证（RFC 7616）的纯逻辑：解析 WWW-Authenticate 挑战、
 * 计算 Authorization 头。部分 WebDAV 服务端（Apache mod_dav、部分
 * NAS/自建服务）只认 Digest 不认 Basic，旧版遇到直接 401 连不上。
 *
 * 支持 MD5 / MD5-sess / SHA-256 / SHA-256-sess 与 qop=auth（及无 qop
 * 的老式 RFC 2069）；auth-int（要对请求体做哈希，流式播放做不到）
 * 与未知算法返回 null 交回上层报错，不硬凑。
 */
object DigestAuth {

    data class Challenge(
        val realm: String,
        val nonce: String,
        val qop: String?,
        val opaque: String?,
        val algorithm: String,
        val stale: Boolean
    )

    private val PARAM = Regex("""(\w+)\s*=\s*(?:"([^"]*)"|([^,\s]+))""")

    /** 从全部 WWW-Authenticate 头里找 Digest 挑战（可能与 Basic 并列出现） */
    fun parse(headers: List<String>): Challenge? {
        for (header in headers) {
            val idx = header.indexOf("Digest", ignoreCase = true)
            if (idx < 0) continue
            // "Digest" 必须是方案名（词边界），别把 realm 里含 digest 的 Basic 头误认
            val beforeOk = idx == 0 || header[idx - 1] in ", \t"
            val after = header.getOrNull(idx + 6)
            if (!beforeOk || (after != null && after !in " \t")) continue
            val params = PARAM.findAll(header.substring(idx + 6))
                .associate { it.groupValues[1].lowercase() to
                    it.groupValues[2].ifEmpty { it.groupValues[3] } }
            val realm = params["realm"] ?: continue
            val nonce = params["nonce"] ?: continue
            return Challenge(
                realm = realm,
                nonce = nonce,
                qop = params["qop"],
                opaque = params["opaque"],
                algorithm = params["algorithm"] ?: "MD5",
                stale = params["stale"]?.equals("true", ignoreCase = true) == true
            )
        }
        return null
    }

    fun newCnonce(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /**
     * 计算 Digest Authorization 头；算法/qop 不支持时返回 null。
     * [uri] 为请求路径（含查询串），[nc] 为该 nonce 下的请求计数（从 1 起）。
     */
    fun authorization(
        challenge: Challenge,
        username: String,
        password: String,
        method: String,
        uri: String,
        nc: Int,
        cnonce: String
    ): String? {
        val alg = challenge.algorithm.uppercase()
        val sess = alg.endsWith("-SESS")
        val hashName = when (alg.removeSuffix("-SESS")) {
            "MD5" -> "MD5"
            "SHA-256" -> "SHA-256"
            else -> return null
        }
        fun h(value: String): String =
            MessageDigest.getInstance(hashName)
                .digest(value.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

        // qop 列表里挑 auth；只有 auth-int 时不支持（流式请求体无法预哈希）
        val qop = challenge.qop?.let { offered ->
            val options = offered.split(',').map { it.trim().lowercase() }
            if ("auth" in options) "auth" else return null
        }

        var ha1 = h("$username:${challenge.realm}:$password")
        if (sess) ha1 = h("$ha1:${challenge.nonce}:$cnonce")
        val ha2 = h("$method:$uri")
        val ncHex = "%08x".format(nc)
        val response = if (qop != null) {
            h("$ha1:${challenge.nonce}:$ncHex:$cnonce:$qop:$ha2")
        } else {
            h("$ha1:${challenge.nonce}:$ha2")
        }

        fun quoted(value: String): String =
            "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

        return buildString {
            append("Digest username=").append(quoted(username))
            append(", realm=").append(quoted(challenge.realm))
            append(", nonce=").append(quoted(challenge.nonce))
            append(", uri=").append(quoted(uri))
            append(", response=").append(quoted(response))
            append(", algorithm=").append(challenge.algorithm)
            if (qop != null) {
                append(", qop=").append(qop)
                append(", nc=").append(ncHex)
                append(", cnonce=").append(quoted(cnonce))
            }
            challenge.opaque?.let { append(", opaque=").append(quoted(it)) }
        }
    }
}
