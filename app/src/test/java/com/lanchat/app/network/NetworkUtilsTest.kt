package com.lanchat.app.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkUtilsTest {

    // ---------- 地址规范化 ----------

    @Test
    fun `normalizes various address inputs`() {
        assertEquals("http://192.168.43.1:8080", NetworkUtils.normalizeBaseUrl("192.168.43.1"))
        assertEquals("http://192.168.43.1:8080", NetworkUtils.normalizeBaseUrl("http://192.168.43.1:8080/"))
        assertEquals("http://192.168.43.1:8080", NetworkUtils.normalizeBaseUrl("http://192.168.43.1:8080/index.html"))
        assertEquals("http://192.168.43.1:9000", NetworkUtils.normalizeBaseUrl("192.168.43.1:9000"))
        assertEquals("http://192.168.43.1:9000", NetworkUtils.normalizeBaseUrl("  HTTP://192.168.43.1:9000  "))
        assertEquals("http://my-pc:8080", NetworkUtils.normalizeBaseUrl("my-pc"))
        assertEquals("https://example.lan:8443", NetworkUtils.normalizeBaseUrl("https://example.lan:8443"))
        assertEquals("http://10.0.0.2:8080", NetworkUtils.normalizeBaseUrl("10.0.0.2", 8080))
    }

    @Test
    fun `rejects invalid addresses`() {
        assertNull(NetworkUtils.normalizeBaseUrl(""))
        assertNull(NetworkUtils.normalizeBaseUrl("   "))
        assertNull(NetworkUtils.normalizeBaseUrl("ws://192.168.43.1:8080"))
        assertNull(NetworkUtils.normalizeBaseUrl("ftp://x"))
        assertNull(NetworkUtils.normalizeBaseUrl("http://"))
        assertNull(NetworkUtils.normalizeBaseUrl("http://999.999.999.999:8080"))
        assertNull(NetworkUtils.normalizeBaseUrl("http://host:99999"))
        assertNull(NetworkUtils.normalizeBaseUrl("http://a b:80"))
    }

    @Test
    fun `builds url and websocket url`() {
        assertEquals("http://192.168.43.1:8080/", NetworkUtils.buildUrl("192.168.43.1", 8080))
        assertEquals("http://[::1]:8080/", NetworkUtils.buildUrl("::1", 8080))
        assertEquals(
            "ws://192.168.43.1:8080/ws?token=abc&roomId=1",
            NetworkUtils.buildWebSocketUrl("http://192.168.43.1:8080", "abc", 1),
        )
        assertEquals(
            "wss://example.lan:443/ws?token=abc&roomId=7",
            NetworkUtils.buildWebSocketUrl("https://example.lan:443", "abc", 7),
        )
        assertEquals(NetworkUtils.HostPort("192.168.43.1", 8080), NetworkUtils.parseBaseUrl("192.168.43.1"))
    }

    @Test
    fun `ipv4 validation`() {
        assertTrue(NetworkUtils.isValidIpv4("192.168.43.1"))
        assertFalse(NetworkUtils.isValidIpv4("256.1.1.1"))
        assertFalse(NetworkUtils.isValidIpv4("1.2.3"))
        assertFalse(NetworkUtils.isValidIpv4(""))
        assertFalse(NetworkUtils.isValidIpv4(null))
        assertFalse(NetworkUtils.isValidIpv4("abc"))
    }

    // ---------- 接口评分 ----------

    @Test
    fun `hotspot interfaces score higher than station and cellular is excluded`() {
        val ap = NetworkUtils.scoreInterface("ap0", "192.168.43.1")
        val swlan = NetworkUtils.scoreInterface("swlan0", "192.168.12.1")
        val wlan = NetworkUtils.scoreInterface("wlan0", "192.168.1.100")
        val br = NetworkUtils.scoreInterface("br0", "192.168.5.1")
        assertTrue(ap > wlan)
        assertTrue(swlan > wlan)
        assertTrue(br > wlan)
        assertEquals(-1, NetworkUtils.scoreInterface("rmnet_data0", "10.123.45.67"))
        assertEquals(-1, NetworkUtils.scoreInterface("ccmni0", "10.1.2.3"))
        assertEquals(-1, NetworkUtils.scoreInterface("lo", "127.0.0.1", isLoopback = true))
        assertEquals(-1, NetworkUtils.scoreInterface("wlan0", "169.254.3.4"))
        assertEquals(-1, NetworkUtils.scoreInterface("dummy0", "192.168.50.1"))
        assertEquals(-1, NetworkUtils.scoreInterface("p2p-wlan0-0", "192.168.49.1"))
        assertEquals(-1, NetworkUtils.scoreInterface("wlan0", "192.168.1.1", isUp = false))
    }

    @Test
    fun `legacy hotspot prefix and private ranges are scored`() {
        assertTrue(NetworkUtils.scoreInterface("wlan1", "192.168.43.1") > NetworkUtils.scoreInterface("wlan1", "192.168.2.1"))
        assertTrue(NetworkUtils.scoreInterface("eth0", "172.16.0.5") > 0)
        assertTrue(NetworkUtils.scoreInterface("eth0", "172.32.0.5") < NetworkUtils.scoreInterface("eth0", "172.16.0.5"))
        assertTrue(NetworkUtils.isLikelyHotspot("ap0", "10.0.0.1"))
        assertTrue(NetworkUtils.isLikelyHotspot("wlan0", "192.168.43.1"))
        assertFalse(NetworkUtils.isLikelyHotspot("wlan0", "192.168.1.1"))
    }

    @Test
    fun `enumerate works on JVM and never returns loopback`() {
        val list = NetworkUtils.enumerateIpv4Addresses()
        assertTrue(list.all { it.address != "127.0.0.1" })
        assertTrue(list.zipWithNext().all { (a, b) -> a.score >= b.score })
    }
}
