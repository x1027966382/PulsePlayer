package com.pulse.player.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerInputTest {
    @Test fun plainHost() {
        assertEquals(ServerInput.ParsedHost("192.168.1.10", null),
            ServerInput.parseHost(" 192.168.1.10 "))
        assertEquals(ServerInput.ParsedHost("nas.local", null),
            ServerInput.parseHost("nas.local/"))
    }

    @Test fun schemeAndInlinePort() {
        assertEquals(ServerInput.ParsedHost("nas.local", 5006),
            ServerInput.parseHost("https://nas.local:5006/"))
        assertEquals(ServerInput.ParsedHost("nas.local", 445),
            ServerInput.parseHost("smb://nas.local:445"))
        // scheme 大小写不敏感（拆分前只认小写，本次顺带修掉）
        assertEquals(ServerInput.ParsedHost("nas.local", null),
            ServerInput.parseHost("SMB://nas.local"))
    }

    @Test fun blankAndIpv6() {
        assertNull(ServerInput.parseHost(""))
        assertNull(ServerInput.parseHost("https://"))
        // IPv6 不拆端口，与拆分前一致
        assertEquals(ServerInput.ParsedHost("[::1]:445", null),
            ServerInput.parseHost("[::1]:445"))
        // 冒号后不是数字时不拆
        assertEquals(ServerInput.ParsedHost("nas.local:abc", null),
            ServerInput.parseHost("nas.local:abc"))
    }

    @Test fun resolvePortPriority() {
        assertEquals(5006, ServerInput.resolvePort(5006, "80", 443))
        assertEquals(8080, ServerInput.resolvePort(null, "8080", 80))
        assertEquals(445, ServerInput.resolvePort(null, "", 445))
        assertEquals(445, ServerInput.resolvePort(null, "abc", 445))
    }
}
