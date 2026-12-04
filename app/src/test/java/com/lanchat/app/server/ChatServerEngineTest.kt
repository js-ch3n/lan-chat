package com.lanchat.app.server

import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.BindException
import java.net.ServerSocket
import java.net.URL
import kotlin.concurrent.thread

/**
 * 真实 CIO 引擎测试：验证端口检测、0.0.0.0 绑定、HTTP 可访问、停止后端口释放、端口占用时的失败方式。
 */
class ChatServerEngineTest {

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun waitUntil(timeoutMs: Long = 10_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(25)
        }
        return condition()
    }

    @Test
    fun `port availability detection`() {
        val port = freePort()
        assertTrue(ChatServerEngine.isPortAvailable(port))
        ServerSocket(port).use { bound ->
            assertFalse(ChatServerEngine.isPortAvailable(port))
            bound.close()
        }
        assertTrue(ChatServerEngine.isPortAvailable(port))
        assertFalse(ChatServerEngine.isPortAvailable(70000))
        assertTrue(ChatServerEngine.isValidPort(8080))
        assertFalse(ChatServerEngine.isValidPort(80))
        assertFalse(ChatServerEngine.isValidPort(70000))
    }

    @Test
    fun `real cio server binds all interfaces and releases the port on stop`() {
        val port = freePort()
        val server = embeddedServer(CIO, host = ChatServerEngine.BIND_HOST, port = port) {
            routing { get("/health") { call.respondText("ok") } }
        }
        val failure = arrayOf<Throwable?>(null)
        val engineThread = thread(name = "test-engine") {
            try {
                server.start(wait = true)
            } catch (t: Throwable) {
                failure[0] = t
            }
        }
        assertTrue("server did not bind in time", waitUntil { !ChatServerEngine.isPortAvailable(port) })
        assertEquals("ok", URL("http://127.0.0.1:$port/health").readText())
        assertEquals(200, (URL("http://127.0.0.1:$port/health").openConnection() as java.net.HttpURLConnection).responseCode)

        server.stop(100, 1_000)
        engineThread.join(5_000)
        assertFalse("engine thread still running", engineThread.isAlive)
        assertTrue("port was not released", waitUntil { ChatServerEngine.isPortAvailable(port) })
    }

    @Test
    fun `binding to an occupied port fails fast`() {
        ServerSocket(0).use { occupied ->
            val port = occupied.localPort
            val server = embeddedServer(CIO, host = ChatServerEngine.BIND_HOST, port = port) {}
            val ex = assertThrows(Exception::class.java) { server.start(wait = true); Unit }
            val root = generateSequence<Throwable>(ex) { it.cause }.take(5).toList()
            assertTrue(
                "expected BindException but got ${ex::class.java}: ${ex.message}",
                root.any { it is BindException || (it.message ?: "").contains("in use", ignoreCase = true) },
            )
        }
    }
}
