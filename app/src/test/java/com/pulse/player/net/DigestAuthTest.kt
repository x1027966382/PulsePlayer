package com.pulse.player.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DigestAuthTest {

    @Test fun parseDigestChallenge() {
        val ch = DigestAuth.parse(listOf(
            """Digest realm="dav", nonce="abc123", qop="auth,auth-int", opaque="op1", algorithm=SHA-256, stale=true"""
        ))
        assertNotNull(ch)
        assertEquals("dav", ch!!.realm)
        assertEquals("abc123", ch.nonce)
        assertEquals("auth,auth-int", ch.qop)
        assertEquals("op1", ch.opaque)
        assertEquals("SHA-256", ch.algorithm)
        assertTrue(ch.stale)
    }

    @Test fun parseIgnoresBasicAndDefaults() {
        assertNull(DigestAuth.parse(listOf("""Basic realm="dav"""")))
        val ch = DigestAuth.parse(listOf(
            """Basic realm="dav"""",
            """Digest realm="dav", nonce="n1""""
        ))
        assertNotNull(ch)
        assertEquals("MD5", ch!!.algorithm)
        assertNull(ch.qop)
    }

    @Test fun rfc2617Md5Example() {
        // RFC 2617 §3.5 示例向量
        val ch = DigestAuth.Challenge(
            realm = "testrealm@host.com",
            nonce = "dcd98b7102dd2f0e8b11d0f600bfb0c093",
            qop = "auth",
            opaque = null,
            algorithm = "MD5",
            stale = false
        )
        val header = DigestAuth.authorization(
            ch, "Mufasa", "Circle Of Life", "GET", "/dir/index.html",
            nc = 1, cnonce = "0a4f113b"
        )
        assertNotNull(header)
        assertTrue(header!!.contains(
            """response="6629fae49393a05397450978507c4ef1""""))
        assertTrue(header.contains("qop=auth"))
        assertTrue(header.contains("nc=00000001"))
    }

    @Test fun unsupportedAlgorithmOrQopReturnsNull() {
        val base = DigestAuth.Challenge("r", "n", "auth", null, "SHA-512", false)
        assertNull(DigestAuth.authorization(base, "u", "p", "GET", "/", 1, "c"))
        val authIntOnly = base.copy(algorithm = "MD5", qop = "auth-int")
        assertNull(DigestAuth.authorization(authIntOnly, "u", "p", "GET", "/", 1, "c"))
    }

    @Test fun legacyNoQopStillComputes() {
        val ch = DigestAuth.Challenge("r", "n", null, "op", "MD5-sess", false)
        val header = DigestAuth.authorization(ch, "u", "p", "PROPFIND", "/dav/", 1, "c")
        assertNotNull(header)
        assertTrue(header!!.contains("""opaque="op""""))
        assertTrue(!header.contains("qop="))
    }
}
