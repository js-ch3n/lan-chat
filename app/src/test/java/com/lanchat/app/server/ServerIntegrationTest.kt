package com.lanchat.app.server

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lanchat.app.database.AppDatabase
import com.lanchat.app.database.DEFAULT_ROOM_NAME
import com.lanchat.app.database.SERVER_VERSION
import com.lanchat.app.model.ErrorCode
import com.lanchat.app.model.ErrorResponse
import com.lanchat.app.model.HealthResponse
import com.lanchat.app.model.MessageAckPayload
import com.lanchat.app.model.MessageErrorPayload
import com.lanchat.app.model.MessageListResponse
import com.lanchat.app.model.MessagePayload
import com.lanchat.app.model.MessageSendPayload
import com.lanchat.app.model.OnlineUsersResponse
import com.lanchat.app.model.PingPayload
import com.lanchat.app.model.PresenceUpdatePayload
import com.lanchat.app.model.Protocol
import com.lanchat.app.model.RoomJoinPayload
import com.lanchat.app.model.RoomJoinedPayload
import com.lanchat.app.model.RoomListResponse
import com.lanchat.app.model.SessionRequest
import com.lanchat.app.model.SessionResponse
import com.lanchat.app.model.WsEnvelope
import com.lanchat.app.model.WsType
import com.lanchat.app.model.WsUser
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
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.decodeFromJsonElement
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.io.File

/**
 * 服务器集成测试：真实 Room(SQLite) 数据库 + Ktor 路由/WebSocket（进程内测试引擎）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ServerIntegrationTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var hub: SessionHub
    private lateinit var repo: ChatRepository
    private var now = 1_796_300_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = AppDatabase.createInMemory(context)
        hub = SessionHub()
        repo = ChatRepository(db, hub) { now++ }
        runBlocking { repo.ensureDefaultRoom() }
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun TestApplicationBuilder.installServer() {
        application { ChatServer(repo, AndroidWebAssets(context.assets)).install(this) }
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

    private suspend fun HttpClient.rooms(token: String) =
        get("/api/v1/rooms") { bearerAuth(token) }.body<RoomListResponse>().rooms

    private fun wsUrl(token: String, roomId: Long = 1) = "/ws?token=$token&roomId=$roomId"

    private suspend fun DefaultWebSocketSession.next(): WsEnvelope {
        val frame = withTimeout(5_000) { incoming.receive() }
        assertTrue("expected text frame but got $frame", frame is Frame.Text)
        val raw = (frame as Frame.Text).readText()
        return Protocol.decode(raw) ?: error("undecodable frame: $raw")
    }

    private suspend fun waitFor(timeoutMs: Long = 5_000, condition: suspend () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!condition()) delay(25)
        }
    }

    /** 等待指定类型的帧（跳过其他类型的帧），用于避免帧顺序导致的偶发失败 */
    private suspend fun DefaultWebSocketSession.awaitType(type: String, timeoutMs: Long = 5_000): WsEnvelope =
        withTimeout(timeoutMs) {
            while (true) {
                val envelope = next()
                if (envelope.type == type) return@withTimeout envelope
            }
            error("unreachable")
        }

    private suspend inline fun <reified T : Any> DefaultWebSocketSession.sendFrame(type: String, payload: T) {
        send(Protocol.encodePayload(type, payload))
    }

    private inline fun <reified T> WsEnvelope.payload(): T = Protocol.json.decodeFromJsonElement<T>(payload!!)

    // ---------------- REST ----------------

    @Test
    fun `health and static web assets are served`() = testApplication {
        installServer()
        val client = jsonClient()
        val health = client.get("/health").body<HealthResponse>()
        assertEquals("ok", health.status)
        assertEquals(SERVER_VERSION, health.version)

        val index = client.get("/")
        assertEquals(HttpStatusCode.OK, index.status)
        assertTrue(index.contentType().toString().startsWith("text/html"))
        assertTrue(index.bodyAsText().contains("<title>LAN Chat"))
        assertEquals("nosniff", client.get("/").headers["X-Content-Type-Options"])

        assertEquals(HttpStatusCode.OK, client.get("/app.js").status)
        assertEquals(HttpStatusCode.OK, client.get("/style.css").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/nope.js").status)
    }

    @Test
    fun `session validation and authentication`() = testApplication {
        installServer()
        val client = jsonClient()
        val bad = client.post("/api/v1/session") { contentType(ContentType.Application.Json); setBody(SessionRequest("")) }
        assertEquals(HttpStatusCode.BadRequest, bad.status)
        assertEquals(ErrorCode.INVALID_NICKNAME, bad.body<ErrorResponse>().code)

        val malformed = client.post("/api/v1/session") { contentType(ContentType.Application.Json); setBody("{not json") }
        assertEquals(HttpStatusCode.BadRequest, malformed.status)

        val s = client.post("/api/v1/session") { contentType(ContentType.Application.Json); setBody(SessionRequest("Jason")) }
            .body<SessionResponse>()
        assertEquals("Jason", s.nickname)
        assertEquals(64, s.token.length)
        assertTrue(s.userId > 0)

        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/rooms").status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/rooms") { bearerAuth("nope") }.status)

        val rooms = client.rooms(s.token)
        assertEquals(1, rooms.size)
        assertEquals(DEFAULT_ROOM_NAME, rooms[0].name)
        assertEquals(1L, rooms[0].id)
        assertEquals(0, rooms[0].onlineCount)
    }

    @Test
    fun `create room join room and history access control`() = testApplication {
        installServer()
        val client = jsonClient()
        val s = client.session("Alice")
        val created = client.post("/api/v1/rooms") {
            bearerAuth(s.token)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"开发组"}""")
        }
        assertEquals(HttpStatusCode.Created, created.status)
        val dup = client.post("/api/v1/rooms") {
            bearerAuth(s.token)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"开发组"}""")
        }
        assertEquals(HttpStatusCode.Conflict, dup.status)
        assertEquals(ErrorCode.ROOM_NAME_TAKEN, dup.body<ErrorResponse>().code)

        val rooms = client.rooms(s.token)
        assertEquals(listOf(DEFAULT_ROOM_NAME, "开发组"), rooms.map { it.name })
        val devRoom = rooms.first { it.name == "开发组" }

        // 未加入不能读历史
        val forbidden = client.get("/api/v1/rooms/${devRoom.id}/messages") { bearerAuth(s.token) }
        assertEquals(HttpStatusCode.Forbidden, forbidden.status)

        val join = client.post("/api/v1/rooms/${devRoom.id}/join") { bearerAuth(s.token) }
        assertEquals(HttpStatusCode.OK, join.status)
        val history = client.get("/api/v1/rooms/${devRoom.id}/messages") { bearerAuth(s.token) }.body<MessageListResponse>()
        assertEquals(devRoom.id, history.roomId)
        assertEquals(0, history.messages.size)

        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/rooms/999/messages") { bearerAuth(s.token) }.status)
        assertEquals(HttpStatusCode.NotFound, client.post("/api/v1/rooms/999/join") { bearerAuth(s.token) }.status)
        assertEquals(1, client.rooms(s.token).first { it.id == devRoom.id }.memberCount)
    }

    // ---------------- WebSocket ----------------

    @Test
    fun `websocket chat flow - ack broadcast presence and catch up`() = testApplication {
        installServer()
        val client = jsonClient()
        val alice = client.session("Alice")
        val bob = client.session("Bob")

        val aliceWs = client.webSocketSession(wsUrl(alice.token))
        assertEquals(WsType.ROOM_JOINED, aliceWs.next().type)
        val alicePresence = aliceWs.next().also { assertEquals(WsType.PRESENCE_UPDATE, it.type) }.payload<PresenceUpdatePayload>()
        assertEquals(listOf("Alice"), alicePresence.users.map { it.nickname })

        val bobWs = client.webSocketSession(wsUrl(bob.token))
        assertEquals(WsType.ROOM_JOINED, bobWs.next().type)
        val bobPresence = bobWs.next().also { assertEquals(WsType.PRESENCE_UPDATE, it.type) }.payload<PresenceUpdatePayload>()
        assertEquals(listOf("Alice", "Bob"), bobPresence.users.map { it.nickname })

        val bobOnline = aliceWs.next()
        assertEquals(WsType.PRESENCE_ONLINE, bobOnline.type)
        assertEquals(WsUser(bob.userId, "Bob"), bobOnline.payload<WsUser>())

        // Alice 发送消息 -> 先持久化 -> ack 给发送者 -> 广播给 Bob
        aliceWs.sendFrame(WsType.MESSAGE_SEND, MessageSendPayload("cid-1", 1, "Hello everyone!"))
        val ack = aliceWs.next().also { assertEquals(WsType.MESSAGE_ACK, it.type) }.payload<MessageAckPayload>()
        assertEquals("cid-1", ack.clientMessageId)
        assertEquals(1L, ack.messageId)
        assertEquals(false, ack.duplicate)

        val newMsg = bobWs.next().also { assertEquals(WsType.MESSAGE_NEW, it.type) }.payload<MessagePayload>()
        assertEquals(1L, newMsg.messageId)
        assertEquals("Alice", newMsg.senderName)
        assertEquals("Hello everyone!", newMsg.content)
        assertEquals(alice.userId, newMsg.senderId)

        // ping/pong
        aliceWs.sendFrame(WsType.PING, PingPayload())
        assertEquals(WsType.PONG, aliceWs.next().type)

        // REST 历史与在线用户
        val history = client.get("/api/v1/rooms/1/messages") { bearerAuth(alice.token) }.body<MessageListResponse>()
        assertEquals(1, history.messages.size)
        assertEquals(1L, history.lastId)
        assertEquals(false, history.hasMore)
        val after = client.get("/api/v1/rooms/1/messages?afterId=1") { bearerAuth(alice.token) }.body<MessageListResponse>()
        assertEquals(0, after.messages.size)

        val online = client.get("/api/v1/users/online?roomId=1") { bearerAuth(alice.token) }.body<OnlineUsersResponse>()
        assertEquals(listOf("Alice", "Bob"), online.users.map { it.nickname })

        // Bob 断开 -> Alice 收到 presence.offline
        bobWs.close()
        val off = aliceWs.next()
        assertEquals(WsType.PRESENCE_OFFLINE, off.type)
        assertEquals(WsUser(bob.userId, "Bob"), off.payload<WsUser>())

        val onlineAfter = client.get("/api/v1/users/online") { bearerAuth(alice.token) }.body<OnlineUsersResponse>()
        assertEquals(listOf("Alice"), onlineAfter.users.map { it.nickname })
        assertEquals(1, client.rooms(alice.token).first().onlineCount)
        aliceWs.close()
    }

    @Test
    fun `duplicate clientMessageId is idempotent`() = testApplication {
        installServer()
        val client = jsonClient()
        val s = client.session("Alice")
        val ws = client.webSocketSession(wsUrl(s.token))
        ws.next(); ws.next()
        ws.sendFrame(WsType.MESSAGE_SEND, MessageSendPayload("dup-1", 1, "first"))
        val ack1 = ws.next().also { assertEquals(WsType.MESSAGE_ACK, it.type) }.payload<MessageAckPayload>()
        ws.sendFrame(WsType.MESSAGE_SEND, MessageSendPayload("dup-1", 1, "second"))
        val ack2 = ws.next().also { assertEquals(WsType.MESSAGE_ACK, it.type) }.payload<MessageAckPayload>()
        assertEquals(ack1.messageId, ack2.messageId)
        assertTrue(ack2.duplicate)
        val history = client.get("/api/v1/rooms/1/messages") { bearerAuth(s.token) }.body<MessageListResponse>()
        assertEquals(1, history.messages.size)
        assertEquals("first", history.messages[0].content)
        ws.close()
    }

    @Test
    fun `invalid messages produce message error frames`() = testApplication {
        installServer()
        val client = jsonClient()
        val s = client.session("Alice")
        val ws = client.webSocketSession(wsUrl(s.token))
        ws.next(); ws.next()

        ws.sendFrame(WsType.MESSAGE_SEND, MessageSendPayload("e1", 1, "   "))
        val e1 = ws.next().also { assertEquals(WsType.MESSAGE_ERROR, it.type) }.payload<MessageErrorPayload>()
        assertEquals("e1", e1.clientMessageId)
        assertEquals(ErrorCode.INVALID_CONTENT, e1.code)

        ws.sendFrame(WsType.MESSAGE_SEND, MessageSendPayload("e2", 1, "x".repeat(2001)))
        assertEquals(
            ErrorCode.CONTENT_TOO_LONG,
            ws.next().also { assertEquals(WsType.MESSAGE_ERROR, it.type) }.payload<MessageErrorPayload>().code,
        )

        ws.sendFrame(WsType.MESSAGE_SEND, MessageSendPayload("e3", 2, "not my room"))
        assertEquals(
            ErrorCode.NOT_IN_ROOM,
            ws.next().also { assertEquals(WsType.MESSAGE_ERROR, it.type) }.payload<MessageErrorPayload>().code,
        )

        ws.sendFrame(WsType.MESSAGE_SEND, MessageSendPayload("has space", 1, "hi"))
        assertEquals(
            ErrorCode.INVALID_REQUEST,
            ws.next().also { assertEquals(WsType.MESSAGE_ERROR, it.type) }.payload<MessageErrorPayload>().code,
        )

        // 非法 JSON 帧 -> 通用 error；未知类型被忽略（下一条 ping 仍可工作）
        ws.send("this is not json")
        assertEquals(WsType.ERROR, ws.next().type)
        ws.send("""{"type":"future.type","payload":{}}""")
        ws.sendFrame(WsType.PING, PingPayload())
        assertEquals(WsType.PONG, ws.next().type)
        assertEquals(0, client.get("/api/v1/rooms/1/messages") { bearerAuth(s.token) }.body<MessageListResponse>().messages.size)
        ws.close()
    }

    @Test
    fun `websocket rejects invalid token and room`() = testApplication {
        installServer()
        val client = jsonClient()
        val s = client.session("Alice")
        val badToken = client.webSocketSession("/ws?token=${"z".repeat(64)}&roomId=1")
        val err1 = badToken.next()
        assertEquals(WsType.ERROR, err1.type)
        assertEquals(ErrorCode.UNAUTHORIZED, err1.payload<ErrorResponse>().code)
        badToken.close()

        val badRoom = client.webSocketSession("/ws?token=${s.token}&roomId=999")
        val err2 = badRoom.next()
        assertEquals(WsType.ERROR, err2.type)
        assertEquals(ErrorCode.INVALID_REQUEST, err2.payload<ErrorResponse>().code)
        badRoom.close()

        val noRoom = client.webSocketSession("/ws?token=${s.token}")
        assertEquals(WsType.ERROR, noRoom.next().type)
        noRoom.close()
    }

    @Test
    fun `switching rooms via room join updates presence in both rooms`() = testApplication {
        installServer()
        val client = jsonClient()
        val alice = client.session("Alice")
        val bob = client.session("Bob")
        val created = client.post("/api/v1/rooms") {
            bearerAuth(alice.token)
            contentType(ContentType.Application.Json)
            setBody("""{"name":"Gaming"}""")
        }
        assertEquals(HttpStatusCode.Created, created.status)
        val gamingId = client.rooms(alice.token).first { it.name == "Gaming" }.id

        val aliceWs = client.webSocketSession(wsUrl(alice.token))
        val bobWs = client.webSocketSession(wsUrl(bob.token))
        aliceWs.next(); aliceWs.next() // Alice: room.joined, presence.update
        bobWs.next(); bobWs.next() // Bob: room.joined, presence.update
        aliceWs.next() // Alice: presence.online(Bob)

        aliceWs.sendFrame(WsType.ROOM_JOIN, RoomJoinPayload(gamingId))
        val joined = aliceWs.next().also { assertEquals(WsType.ROOM_JOINED, it.type) }.payload<RoomJoinedPayload>()
        assertEquals(gamingId, joined.room.id)
        val presence = aliceWs.next().also { assertEquals(WsType.PRESENCE_UPDATE, it.type) }.payload<PresenceUpdatePayload>()
        assertEquals(gamingId, presence.roomId)
        assertEquals(listOf("Alice"), presence.users.map { it.nickname })

        val offline = bobWs.awaitType(WsType.PRESENCE_OFFLINE)
        assertEquals(WsUser(alice.userId, "Alice"), offline.payload<WsUser>())

        // Alice 现在在 Gaming 房间，不能直接向房间 1 发消息
        aliceWs.sendFrame(WsType.MESSAGE_SEND, MessageSendPayload("x", 1, "hi"))
        assertEquals(ErrorCode.NOT_IN_ROOM, aliceWs.next().also { assertEquals(WsType.MESSAGE_ERROR, it.type) }.payload<MessageErrorPayload>().code)

        assertEquals(1, client.rooms(alice.token).first { it.id == gamingId }.memberCount)
        aliceWs.close(); bobWs.close()
    }

    @Test
    fun `nickname is reused when offline and rejected when online`() = testApplication {
        installServer()
        val client = jsonClient()
        val first = client.session("Alice")
        val second = client.session("Alice")
        assertEquals(first.userId, second.userId)
        assertNotEquals(first.token, second.token)

        val ws = client.webSocketSession(wsUrl(second.token))
        ws.next(); ws.next()
        val conflict = client.post("/api/v1/session") { contentType(ContentType.Application.Json); setBody(SessionRequest("Alice")) }
        assertEquals(HttpStatusCode.Conflict, conflict.status)
        assertEquals(ErrorCode.NICKNAME_TAKEN, conflict.body<ErrorResponse>().code)
        ws.close()
    }

    @Test
    fun `same token reconnecting replaces the old session`() = testApplication {
        installServer()
        val client = jsonClient()
        val s = client.session("Alice")
        val old = client.webSocketSession(wsUrl(s.token))
        old.next(); old.next()
        val fresh = client.webSocketSession(wsUrl(s.token))
        assertEquals(WsType.ROOM_JOINED, fresh.next().type)
        // 旧连接被服务器关闭
        var closed = false
        try {
            withTimeout(5_000) { while (true) old.incoming.receive() }
        } catch (_: Exception) {
            closed = true
        }
        assertTrue(closed)
        waitFor { client.get("/api/v1/users/online") { bearerAuth(s.token) }.body<OnlineUsersResponse>().users.size == 1 }
        fresh.close()
        runCatching { withTimeout(5_000) { while (true) fresh.incoming.receive() } }
        waitFor { client.get("/api/v1/users/online") { bearerAuth(s.token) }.body<OnlineUsersResponse>().users.size == 0 }
    }

    // ---------------- 持久化 / Hub ----------------

    @Test
    fun `messages persist across server restart with file database`() = runBlocking {
        val name = "persist-test.db"
        context.deleteDatabase(name)
        val dbDir = context.getDatabasePath(name).parentFile
        val dirReady = dbDir != null && (dbDir.exists() || dbDir.mkdirs()) && runCatching {
            File(dbDir, ".write-probe").writeText("ok")
            File(dbDir, ".write-probe").delete()
        }.isSuccess
        // 受限沙箱（如本仓库的自动化环境）可能禁止创建数据库文件；此时跳过，真机 / 常规 CI 上会正常执行
        org.junit.Assume.assumeTrue("无法在 $dbDir 创建数据库文件，跳过文件持久化测试", dirReady)

        var localHub = SessionHub()
        var localDb = Room.databaseBuilder(context, AppDatabase::class.java, name).build()
        var localRepo = ChatRepository(localDb, localHub)
        localRepo.ensureDefaultRoom()
        val alice = localRepo.createSession("Alice")
        val aliceUser = localRepo.authenticate(alice.token)!!
        localRepo.joinRoom(1, alice.userId)
        val result = localRepo.postMessage(aliceUser, 1, "cid-persist-1", "saved message")
        assertTrue(result is PostResult.Created)
        localDb.close()

        // 服务器重启：新的数据库连接
        localHub = SessionHub()
        localDb = Room.databaseBuilder(context, AppDatabase::class.java, name).build()
        localRepo = ChatRepository(localDb, localHub)
        localRepo.ensureDefaultRoom()
        assertEquals(1, localRepo.listRooms().size)
        val again = localRepo.createSession("Alice")
        assertEquals(alice.userId, again.userId) // 昵称复用同一用户
        val history = localRepo.history(1, again.userId, afterId = 0, beforeId = 0, limit = 50)
        assertEquals(1, history.messages.size)
        assertEquals("saved message", history.messages[0].content)
        assertEquals("Alice", history.messages[0].senderName)
        localDb.close()
        context.deleteDatabase(name)
        Unit
    }

    @Test
    fun `hub snapshot and broadcast bookkeeping`() = runBlocking {
        val sink = RecordingSink()
        val token = "t".repeat(64)
        val s = hub.connect(token, 1, "Alice", 1, sink, 0)
        assertEquals(listOf("Alice"), hub.snapshot().map { it.nickname })
        assertTrue(hub.isOnline(1))
        assertEquals(1, hub.broadcastRoom(1, "hello"))
        assertEquals(listOf("hello"), sink.sent)
        assertEquals(0, hub.broadcastRoom(2, "other"))
        hub.switchRoom(s, 2)
        assertEquals(2, hub.snapshot().first().roomId)
        assertEquals(0, hub.broadcastRoom(2, "to-2", excludeToken = token))
        assertEquals(1, hub.broadcastRoom(2, "to-2"))
        hub.disconnect(s)
        assertEquals(0, hub.online.value.size)
        assertEquals(0, hub.broadcastRoom(2, "nobody"))

        // 新连接替换旧连接时旧 sink 被关闭；closeAll 关闭全部
        val s1 = hub.connect(token, 2, "Bob", 1, sink, 0)
        hub.connect(token, 2, "Bob", 1, RecordingSink(), 0)
        assertTrue(sink.closed)
        assertEquals(1, hub.closeAll())
        assertEquals(0, hub.online.value.size)
    }

    private class RecordingSink : SessionHub.Sink {
        val sent = mutableListOf<String>()
        var closed = false
        override fun trySend(text: String): Boolean {
            sent += text
            return true
        }
        override fun close() {
            closed = true
        }
    }
}
