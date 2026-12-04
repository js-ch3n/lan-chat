package com.lanchat.app.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RateLimiterTest {

    @Test
    fun `allows up to the limit inside the window`() {
        val limiter = RateLimiter(maxMessages = 3, windowMillis = 10_000)
        assertTrue(limiter.tryAcquire(now = 0))
        assertTrue(limiter.tryAcquire(now = 1))
        assertTrue(limiter.tryAcquire(now = 2))
        assertFalse(limiter.tryAcquire(now = 3))
        assertEquals(3, limiter.size())
    }

    @Test
    fun `old entries expire`() {
        val limiter = RateLimiter(maxMessages = 2, windowMillis = 1_000)
        assertTrue(limiter.tryAcquire(now = 0))
        assertTrue(limiter.tryAcquire(now = 10))
        assertFalse(limiter.tryAcquire(now = 500))
        assertTrue(limiter.tryAcquire(now = 1_001))
        assertTrue(limiter.tryAcquire(now = 1_020))
        assertFalse(limiter.tryAcquire(now = 1_030))
    }
}

class SanitizeAssetPathTest {

    @Test
    fun `allows simple relative paths`() {
        assertEquals("index.html", ChatServer.sanitizeAssetPath("index.html"))
        assertEquals("style.css", ChatServer.sanitizeAssetPath("style.css"))
        assertEquals("app.js", ChatServer.sanitizeAssetPath("app.js"))
        assertEquals("img/logo.svg", ChatServer.sanitizeAssetPath("img/logo.svg"))
    }

    @Test
    fun `rejects traversal and weird paths`() {
        assertEquals(null, ChatServer.sanitizeAssetPath(""))
        assertEquals(null, ChatServer.sanitizeAssetPath("../index.html"))
        assertEquals(null, ChatServer.sanitizeAssetPath("assets/web/../../etc/passwd"))
        assertEquals(null, ChatServer.sanitizeAssetPath("/index.html"))
        assertEquals(null, ChatServer.sanitizeAssetPath("a\\b"))
        assertEquals(null, ChatServer.sanitizeAssetPath("index.html?x=1"))
        assertEquals(null, ChatServer.sanitizeAssetPath("index.html#frag"))
        assertEquals(null, ChatServer.sanitizeAssetPath("a//b"))
        assertEquals(null, ChatServer.sanitizeAssetPath("dir/"))
        assertEquals(null, ChatServer.sanitizeAssetPath("a".repeat(300)))
        assertEquals(null, ChatServer.sanitizeAssetPath("bad name.html"))
    }

    @Test
    fun `content types`() {
        assertEquals("text/html", ChatServer.contentTypeFor("index.html").toString().substringBefore(';'))
        assertEquals("text/css", ChatServer.contentTypeFor("style.css").toString().substringBefore(';'))
        assertEquals("text/javascript", ChatServer.contentTypeFor("app.js").toString().substringBefore(';'))
        assertEquals("image/svg+xml", ChatServer.contentTypeFor("logo.svg").toString())
        assertEquals("application/octet-stream", ChatServer.contentTypeFor("data.bin").toString())
    }
}
