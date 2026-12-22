package com.pulse.player.data

/**
 * 添加/编辑服务器对话框里「地址」输入的纯解析逻辑（从 MainActivity 原样移出，可单测）。
 */
object ServerInput {

    data class ParsedHost(val host: String, val inlinePort: Int?)

    /**
     * 解析用户填的地址：去掉 smb://、http(s):// 前缀（不区分大小写）与尾部斜杠，
     * 地址里带了 `host:port` 时把端口拆出来。地址为空返回 null。
     *
     * IPv6 字面量（含 `[`）不拆端口，与拆分前一致：端口走单独的端口输入框。
     */
    fun parseHost(rawInput: String): ParsedHost? {
        var rawHost = rawInput.trim()
        for (prefix in listOf("smb://", "http://", "https://")) {
            if (rawHost.startsWith(prefix, ignoreCase = true)) {
                rawHost = rawHost.substring(prefix.length)
                break
            }
        }
        rawHost = rawHost.trimEnd('/')
        if (rawHost.isBlank()) return null

        // 只在不是 IPv6 的情况下按冒号拆端口
        if (!rawHost.contains('[') && rawHost.count { it == ':' } == 1) {
            val port = rawHost.substringAfter(':').toIntOrNull()
            if (port != null) {
                return ParsedHost(rawHost.substringBefore(':'), port)
            }
        }
        return ParsedHost(rawHost, null)
    }

    /** 端口优先级：地址里带的 > 端口输入框 > 协议默认值。 */
    fun resolvePort(inlinePort: Int?, portText: String, defaultPort: Int): Int =
        inlinePort ?: portText.toIntOrNull() ?: defaultPort
}
