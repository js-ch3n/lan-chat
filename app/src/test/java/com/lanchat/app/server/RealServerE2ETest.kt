package com.lanchat.app.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanchat.app.database.AppDatabase
import com.lanchat.app.model.MessageListResponse
import com.lanchat.app.model.MessageSendPayload
import com.lanchat.app.model.Protocol
import com.lanchat.app.model.SessionRequest
import com.lanchat.app.model.SessionResponse
import com.lanchat.app.model.WsEnvelope
import com.lanchat.app.model.WsType
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * 真实网络栈端到端测试：在 JVM 上启动实际的 Ktor CIO 服务器（监听 0.0.0.0:随机端口），
 * 用真实 HTTP / WebSocket 客户端访问，验证与手机上完全相同的服务器、网页资源与协议实现。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class RealServerE2ETest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: ChatRepository
    private lateinit var server: io.ktor.server.engine.EmbeddedServer<*, *>
    private lateinit var engineThread: Thread
    private var port: Int = 0

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = AppDatabase.createInMemory(context)
        repo = ChatRepository(db, SessionHub()) { System.currentTimeMillis() / 1000 }
        repo.ensureDefaultRoom()
        port = ServerSocket(0).use { it.localPort }
        server = ChatServerEngine.create(port, repo, AndroidWebAssets(context.assets))
        engineThread = thread(isDaemon = true, name = "lanchat-e2e-server") { server.start(wait = true) }
        withTimeout(15_000) {
            while (ChatServerEngine.isPortAvailable(port)) delay(50)
        }
    }

    @After
    fun tearDown() {
        server.stop(200, 1_000)
        engineThread.join(3_000)
        db.close()
    }

    private suspend fun DefaultWebSocketSession.nextText(): WsEnvelope =
        withTimeout(5_000) {
            val frame = incoming.receive()
            assertTrue("expected text frame", frame is Frame.Text)
            Protocol.decode((frame as Frame.Text).readText()) ?: error("undecodable")
        }

    @Test
    fun `real cio server serves the web client and supports websocket chat`() = runBlocking {
        val client = HttpClient(CIO) {
            install(ContentNegotiation) { json(Protocol.json) }
            install(WebSockets) { pingIntervalMillis = 15_000 }
        }
        try {
            val base = "http://127.0.0.1:$port"

            // 静态网页资源（浏览器客户端）
            assertEquals("ok", client.get("$base/health").body<com.lanchat.app.model.HealthResponse>().status)
            val index = client.get("$base/")
            assertEquals(200, index.status.value)
            assertTrue(index.headers["Content-Type"]!!.startsWith("text/html"))
            assertTrue(index.bodyAsText().contains("<title>LAN Chat"))
            assertEquals(200, client.get("$base/app.js").status.value)
            assertEquals(200, client.get("$base/style.css").status.value)
            assertEquals(404, client.get("$base/nope.js").status.value)

            // 浏览器流程：创建会话 -> 聊天室列表 -> 加入
            val session = client.post("$base/api/v1/session") {
                contentType(ContentType.Application.Json)
                setBody(SessionRequest("Real"))
            }.body<SessionResponse>()
            val rooms = client.get("$base/api/v1/rooms") { bearerAuth(session.token) }
                .body<com.lanchat.app.model.RoomListResponse>().rooms
            assertEquals(1, rooms.size)
            val joined = client.post("$base/api/v1/rooms/${rooms[0].id}/join") { bearerAuth(session.token) }
            assertEquals(200, joined.status.value)

            // WebSocket 实时聊天
            val ws = client.webSocketSession("ws://127.0.0.1:$port/ws?token=${session.token}&roomId=${rooms[0].id}")
            assertEquals(WsType.ROOM_JOINED, ws.nextText().type)
            assertEquals(WsType.PRESENCE_UPDATE, ws.nextText().type)

            ws.send(Protocol.encodePayload(WsType.MESSAGE_SEND, MessageSendPayload("real-cid-1", rooms[0].id, "hello over LAN")))
            val ack = ws.nextText()
            assertEquals(WsType.MESSAGE_ACK, ack.type)

            // 历史消息（REST）与消息持久化
            val history = client.get("$base/api/v1/rooms/${rooms[0].id}/messages") { bearerAuth(session.token) }
                .body<MessageListResponse>()
            assertEquals(1, history.messages.size)
            assertEquals("hello over LAN", history.messages[0].content)
            assertEquals("Real", history.messages[0].senderName)

            ws.close()
        } finally {
            client.close()
        }
    }
}
