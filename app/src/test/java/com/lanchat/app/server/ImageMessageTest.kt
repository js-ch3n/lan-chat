package com.lanchat.app.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanchat.app.database.AppDatabase
import com.lanchat.app.model.ErrorCode
import com.lanchat.app.model.MessageErrorPayload
import com.lanchat.app.model.MessageListResponse
import com.lanchat.app.model.MessageSendPayload
import com.lanchat.app.model.Protocol
import com.lanchat.app.model.SessionRequest
import com.lanchat.app.model.SessionResponse
import com.lanchat.app.model.UploadResponse
import com.lanchat.app.model.WsEnvelope
import com.lanchat.app.model.WsType
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.TestApplicationBuilder
import io.ktor.server.testing.testApplication
import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.decodeFromJsonElement
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.io.File
import java.util.Base64

/**
 * 图片消息链路：上传接口 -> /media 访问 -> 带图片的消息广播 -> 非法图片被拒绝。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ImageMessageTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var mediaDir: File
    private lateinit var media: MediaStore
    private lateinit var repo: ChatRepository

    /** 1x1 PNG */
    private val pngOnePixel: ByteArray = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = AppDatabase.createInMemory(context)
        mediaDir = File(context.cacheDir, "media-test-${System.nanoTime()}")
        media = MediaStore(mediaDir)
        repo = ChatRepository(db, SessionHub(), media)
        runBlocking { repo.ensureDefaultRoom() }
    }

    @After
    fun tearDown() {
        db.close()
        mediaDir.deleteRecursively()
    }

    private fun TestApplicationBuilder.installServer() {
        application {
            ChatServer(repo, AndroidWebAssets(context.assets), media).install(this)
        }
    }

    private fun ApplicationTestBuilder.jsonClient(): HttpClient = createClient {
        install(ContentNegotiation) { json(Protocol.json) }
        install(WebSockets)
    }

    private suspend fun HttpClient.session(name: String): SessionResponse =
        post("/api/v1/session") {
            contentType(ContentType.Application.Json)
            setBody(SessionRequest(name))
        }.body()

    private suspend fun DefaultWebSocketSession.nextEnvelope(): WsEnvelope {
        val frame = withTimeout(5_000) { incoming.receive() }
        assertTrue("expected text frame", frame is Frame.Text)
        return Protocol.decode((frame as Frame.Text).readText()) ?: error("undecodable frame")
    }

    private inline fun <reified T> WsEnvelope.payload(): T = Protocol.json.decodeFromJsonElement<T>(payload!!)

    @Test
    fun `upload serves the image and a message can carry it`() = testApplication {
        installServer()
        val client = jsonClient()
        val session = client.session("Alice")
        client.post("/api/v1/rooms/1/join") { bearerAuth(session.token) }

        val uploaded = client.post("/api/v1/uploads") {
            bearerAuth(session.token)
            contentType(ContentType.Application.OctetStream)
            setBody(pngOnePixel)
        }
        assertEquals(HttpStatusCode.Created, uploaded.status)
        val upload = uploaded.body<UploadResponse>()
        assertTrue(upload.url.startsWith("/media/"))
        assertTrue(upload.url.endsWith(".png"))
        assertEquals(pngOnePixel.size.toLong(), upload.size)

        // 图片可以直接按 URL 访问，类型由服务端嗅探结果决定
        val image = client.get(upload.url)
        assertEquals(HttpStatusCode.OK, image.status)
        assertEquals("image/png", image.headers["Content-Type"])
        assertEquals("nosniff", image.headers["X-Content-Type-Options"])
        assertEquals(pngOnePixel.toList(), image.body<ByteArray>().toList())

        // 通过 WebSocket 发送图片消息
        val ws = client.webSocketSession("/ws?token=${session.token}&roomId=1")
        ws.nextEnvelope() // room.joined
        ws.nextEnvelope() // presence.update
        ws.send(Protocol.encodePayload(WsType.MESSAGE_SEND, MessageSendPayload("img-cid-1", 1, "", upload.url)))
        assertEquals(WsType.MESSAGE_ACK, ws.nextEnvelope().type)

        val history = client.get("/api/v1/rooms/1/messages") { bearerAuth(session.token) }
            .body<MessageListResponse>()
        assertEquals(1, history.messages.size)
        assertEquals(upload.url, history.messages[0].imageUrl)
        assertEquals("", history.messages[0].content)
    }

    @Test
    fun `message with unknown image url is rejected`() = testApplication {
        installServer()
        val client = jsonClient()
        val session = client.session("Bob")
        client.post("/api/v1/rooms/1/join") { bearerAuth(session.token) }

        val ws = client.webSocketSession("/ws?token=${session.token}&roomId=1")
        ws.nextEnvelope()
        ws.nextEnvelope()
        ws.send(
            Protocol.encodePayload(
                WsType.MESSAGE_SEND,
                MessageSendPayload("img-cid-2", 1, "caption", "/media/00000000000000000000000000000000.png"),
            ),
        )
        val error = ws.nextEnvelope()
        assertEquals(WsType.MESSAGE_ERROR, error.type)
        assertEquals(ErrorCode.INVALID_ATTACHMENT, error.payload<MessageErrorPayload>().code)
    }

    @Test
    fun `non image payload is not stored`() = testApplication {
        installServer()
        val client = jsonClient()
        val session = client.session("Carol")

        val response = client.post("/api/v1/uploads") {
            bearerAuth(session.token)
            contentType(ContentType.Application.OctetStream)
            setBody("<svg xmlns='http://www.w3.org/2000/svg'><script>alert(1)</script></svg>".toByteArray())
        }
        assertEquals(HttpStatusCode.UnsupportedMediaType, response.status)
        assertTrue(response.bodyAsText().contains(ErrorCode.UNSUPPORTED_MEDIA))
        assertNull(mediaDir.listFiles()?.firstOrNull())
    }

    @Test
    fun `upload requires a session`() = testApplication {
        installServer()
        val client = jsonClient()
        val response = client.post("/api/v1/uploads") {
            contentType(ContentType.Application.OctetStream)
            setBody(pngOnePixel)
        }
        assertEquals(HttpStatusCode.Unauthorized, response.status)
    }
}
