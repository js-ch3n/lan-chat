package com.lanchat.app.server

import com.lanchat.app.database.UserEntity
import com.lanchat.app.model.CreateRoomRequest
import com.lanchat.app.model.ErrorCode
import com.lanchat.app.model.ErrorResponse
import com.lanchat.app.model.MessageAckPayload
import com.lanchat.app.model.MessageErrorPayload
import com.lanchat.app.model.MessageSendPayload
import com.lanchat.app.model.OnlineUsersResponse
import com.lanchat.app.model.Protocol
import com.lanchat.app.model.RoomJoinPayload
import com.lanchat.app.model.RoomListResponse
import com.lanchat.app.model.SessionRequest
import com.lanchat.app.model.UploadResponse
import com.lanchat.app.model.WsType
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * 内嵌聊天服务器（Ktor 模块）：静态网页 + REST API + WebSocket。
 *
 * 安全说明：不安装 CallLogging，避免把带 token 的查询串写入访问日志；
 * 所有用户内容只经过 JSON 序列化输出，网页端以纯文本渲染，避免 XSS。
 */
class ChatServer(
    private val repository: ChatRepository,
    private val assets: WebAssets,
    private val media: MediaStore? = null,
    private val log: (String) -> Unit = {},
) {
    private val assetCache = ConcurrentHashMap<String, CachedAsset>()

    fun install(application: Application) {
        application.apply {
            install(WebSockets) {
                pingPeriodMillis = PING_INTERVAL_MS
                timeoutMillis = PONG_TIMEOUT_MS
                maxFrameSize = MAX_FRAME_SIZE.toLong()
                masking = false
            }
            install(ContentNegotiation) { json(Protocol.json) }
            install(StatusPages) {
                exception<ChatException> { call, cause ->
                    call.respond(cause.status, ErrorResponse(cause.code, cause.message))
                }
                exception<Throwable> { call, cause ->
                    log(
                        "Unhandled error on ${call.request.httpMethod.value} ${call.request.path()}: " +
                            "${cause::class.simpleName}: ${cause.message}"
                    )
                    if (!call.response.isCommitted) {
                        call.respond(
                            HttpStatusCode.InternalServerError,
                            ErrorResponse(ErrorCode.INTERNAL, "服务器内部错误")
                        )
                    }
                }
            }

            routing {
                get("/health") { call.respond(repository.health()) }
                route("/api/v1") { apiRoutes() }
                webSocket("/ws") { handleWebSocket() }
                get("/media/{name}") { call.respondMedia(media) }
                staticWeb()
            }
        }
    }

    // ---------------- REST API ----------------

    private fun Route.apiRoutes() {
        post("/session") {
            val body = call.receiveBody<SessionRequest>() ?: return@post call.badRequest("请求体格式错误")
            call.respond(repository.createSession(body.nickname))
        }

        get("/rooms") {
            val user = call.requireUser() ?: return@get call.unauthorized()
            call.respond(RoomListResponse(repository.listRooms()))
        }

        post("/rooms") {
            val user = call.requireUser() ?: return@post call.unauthorized()
            val body = call.receiveBody<CreateRoomRequest>() ?: return@post call.badRequest("请求体格式错误")
            call.respond(HttpStatusCode.Created, repository.createRoom(body.name))
        }

        post("/rooms/{id}/join") {
            val user = call.requireUser() ?: return@post call.unauthorized()
            val roomId = call.pathRoomId() ?: return@post
            call.respond(repository.joinRoom(roomId, user.id))
        }

        get("/rooms/{id}/messages") {
            val user = call.requireUser() ?: return@get call.unauthorized()
            val roomId = call.pathRoomId() ?: return@get
            val afterId = call.request.queryParameters["afterId"]?.toLongOrNull()?.coerceAtLeast(0) ?: 0L
            val beforeId = call.request.queryParameters["beforeId"]?.toLongOrNull()?.coerceAtLeast(0) ?: 0L
            val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: ChatRepository.INITIAL_HISTORY_LIMIT
            call.respond(repository.history(roomId, user.id, afterId, beforeId, limit))
        }

        get("/users/online") {
            call.requireUser() ?: return@get call.unauthorized()
            val roomId = call.request.queryParameters["roomId"]?.toLongOrNull()
            call.respond(OnlineUsersResponse(repository.onlineUsers(roomId)))
        }

        /**
         * 上传一张图片（原始字节，Content-Type 不作为可信依据）：
         * 成功返回 {url, size}，之后用该 url 发送图片消息。
         */
        post("/uploads") {
            call.requireUser() ?: return@post call.unauthorized()
            val store = media ?: return@post call.respond(
                HttpStatusCode.NotImplemented,
                ErrorResponse(ErrorCode.UNSUPPORTED_MEDIA, "当前服务器未启用图片"),
            )
            val declared = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
            if (declared != null && declared > MediaStore.MAX_BYTES) {
                return@post call.respond(
                    HttpStatusCode.PayloadTooLarge,
                    ErrorResponse(ErrorCode.MEDIA_TOO_LARGE, "图片不能超过 ${MediaStore.MAX_BYTES / 1024 / 1024} MB"),
                )
            }
            val bytes = try {
                call.receive<ByteArray>()
            } catch (_: Exception) {
                return@post call.respond(
                    HttpStatusCode.BadRequest,
                    ErrorResponse(ErrorCode.INVALID_REQUEST, "无法读取图片数据"),
                )
            }
            if (bytes.size > MediaStore.MAX_BYTES) {
                return@post call.respond(
                    HttpStatusCode.PayloadTooLarge,
                    ErrorResponse(ErrorCode.MEDIA_TOO_LARGE, "图片不能超过 ${MediaStore.MAX_BYTES / 1024 / 1024} MB"),
                )
            }
            val stored = store.save(bytes) ?: return@post call.respond(
                HttpStatusCode.UnsupportedMediaType,
                ErrorResponse(ErrorCode.UNSUPPORTED_MEDIA, "只支持 PNG / JPEG / GIF / WebP 图片"),
            )
            log("media uploaded: ${stored.url} (${stored.size} bytes)")
            call.respond(HttpStatusCode.Created, UploadResponse(url = stored.url, size = stored.size))
        }
    }

    /** 图片文件：文件名不可预测，因此不需要 token；内容类型由扩展名决定并禁止嗅探 */
    private suspend fun ApplicationCall.respondMedia(store: MediaStore?) {
        val name = parameters["name"] ?: return respond(HttpStatusCode.NotFound, "Not Found")
        val file = store?.fileFor(name) ?: return respond(HttpStatusCode.NotFound, "Not Found")
        val bytes = withContext(Dispatchers.IO) { runCatching { file.readBytes() }.getOrNull() }
            ?: return respond(HttpStatusCode.NotFound, "Not Found")
        response.header(HttpHeaders.CacheControl, "public, max-age=31536000, immutable")
        response.header("X-Content-Type-Options", "nosniff")
        response.header("Content-Security-Policy", "default-src 'none'; sandbox")
        respondBytes(bytes, ContentType.parse(MediaStore.contentTypeOf(name)))
    }

    private suspend fun ApplicationCall.pathRoomId(): Long? {
        val id = parameters["id"]?.toLongOrNull()
        if (id == null || id <= 0) {
            badRequest("聊天室 ID 无效")
            return null
        }
        return id
    }

    /** 读取 Authorization: Bearer <token>（或 ?token=）并验证 */
    private suspend fun ApplicationCall.requireUser(): UserEntity? = repository.authenticate(bearerToken())

    private fun ApplicationCall.bearerToken(): String? {
        val header = request.headers[HttpHeaders.Authorization]
        if (!header.isNullOrBlank()) {
            return if (header.startsWith("Bearer ", ignoreCase = true)) header.substringAfter(' ').trim() else null
        }
        return request.queryParameters["token"]
    }

    /** 宽容地解析 JSON 请求体（不要求特定的 Content-Type），失败返回 null */
    private suspend inline fun <reified T : Any> ApplicationCall.receiveBody(): T? {
        val length = request.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: 0L
        if (length > MAX_BODY_BYTES) {
            respond(HttpStatusCode.PayloadTooLarge, ErrorResponse(ErrorCode.INVALID_REQUEST, "请求体过大"))
            return null
        }
        val text = try {
            receiveText()
        } catch (_: Exception) {
            return null
        }
        return try {
            Protocol.json.decodeFromString<T>(text)
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun ApplicationCall.badRequest(message: String) {
        respond(HttpStatusCode.BadRequest, ErrorResponse(ErrorCode.INVALID_REQUEST, message))
    }

    private suspend fun ApplicationCall.unauthorized() {
        respond(HttpStatusCode.Unauthorized, ErrorResponse(ErrorCode.UNAUTHORIZED, "无效或过期的会话令牌，请重新加入"))
    }

    // ---------------- 静态网页 ----------------

    private fun Route.staticWeb() {
        get("/") { call.respondAsset(assets, "index.html") }
        get("/{path...}") {
            val raw = call.parameters.getAll("path")?.joinToString("/") ?: ""
            call.respondAsset(assets, raw)
        }
    }

    private suspend fun ApplicationCall.respondAsset(assets: WebAssets, rawPath: String) {
        val path = sanitizeAssetPath(rawPath) ?: return respond(HttpStatusCode.NotFound, "Not Found")
        val asset = assetCache[path] ?: run {
            val bytes = withContext(Dispatchers.IO) { assets.open(path)?.use { it.readBytes() } }
                ?: return respond(HttpStatusCode.NotFound, "Not Found")
            CachedAsset(bytes, contentTypeFor(path)).also { assetCache[path] = it }
        }
        response.header(HttpHeaders.CacheControl, "no-cache")
        response.header("X-Content-Type-Options", "nosniff")
        response.header("Referrer-Policy", "no-referrer")
        respondBytes(asset.bytes, asset.contentType)
    }

    // ---------------- WebSocket ----------------

    private suspend fun DefaultWebSocketServerSession.handleWebSocket() {
        val token = call.request.queryParameters["token"] ?: return reject(ErrorCode.UNAUTHORIZED, "缺少会话令牌", 4001)
        val roomId = call.request.queryParameters["roomId"]?.toLongOrNull()
        val user = repository.authenticate(token) ?: return reject(ErrorCode.UNAUTHORIZED, "无效或过期的会话令牌，请重新加入", 4001)
        if (roomId == null || !repository.roomExists(roomId)) {
            return reject(ErrorCode.INVALID_REQUEST, "roomId 无效", 4002)
        }

        val hub = repository.hub
        val sink = object : SessionHub.Sink {
            override fun trySend(text: String): Boolean = outgoing.trySend(Frame.Text(text)).isSuccess
            override fun close() {
                outgoing.close()
            }
        }
        repository.ensureMembership(roomId, user.id)
        val session = hub.connect(token, user.id, user.nickname, roomId, sink, repository.nowSeconds())
        log("ws connected: user=${user.nickname}(${user.id}) room=$roomId")
        val rateLimiter = RateLimiter(maxMessages = RATE_LIMIT_MESSAGES, windowMillis = RATE_LIMIT_WINDOW_MS)

        try {
            send(repository.encodeRoomJoined(repository.getRoom(roomId)))
            send(repository.encodePresenceUpdate(roomId))
            hub.broadcastRoom(roomId, repository.encodePresence(WsType.PRESENCE_ONLINE, user.id, user.nickname), excludeToken = token)

            for (frame in incoming) {
                if (frame !is Frame.Text) continue
                val text = try {
                    frame.readText()
                } catch (_: Exception) {
                    continue
                }
                handleTextFrame(text, session, user, rateLimiter)
            }
        } finally {
            val leftRoom = session.roomId
            // 仅当会话确实被移除时才广播离线；被同 token 的新连接替换时不广播
            if (hub.disconnect(session)) {
                hub.broadcastRoom(leftRoom, repository.encodePresence(WsType.PRESENCE_OFFLINE, user.id, user.nickname))
            }
            log("ws disconnected: user=${user.nickname}(${user.id}) room=$leftRoom")
        }
    }

    private suspend fun DefaultWebSocketServerSession.reject(code: String, message: String, closeCode: Short) {
        send(Protocol.encodeEnvelope(Protocol.error(code, message)))
        close(CloseReason(closeCode, code.lowercase()))
    }

    private suspend fun DefaultWebSocketServerSession.handleTextFrame(
        text: String,
        session: SessionHub.Session,
        user: UserEntity,
        rateLimiter: RateLimiter,
    ) {
        if (text.length > MAX_FRAME_SIZE) return
        val envelope = Protocol.decode(text)
        if (envelope == null) {
            send(Protocol.encodeEnvelope(Protocol.error(ErrorCode.INVALID_REQUEST, "无法解析的消息帧")))
            return
        }
        when (envelope.type) {
            WsType.PING -> send(repository.encodePong(repository.nowSeconds()))

            WsType.ROOM_JOIN -> {
                val payload = Protocol.payload<RoomJoinPayload>(envelope)
                if (payload == null) {
                    send(Protocol.encodeEnvelope(Protocol.error(ErrorCode.INVALID_REQUEST, "room.join payload 无效")))
                    return
                }
                val newRoomId = payload.roomId
                if (!repository.roomExists(newRoomId)) {
                    send(Protocol.encodeEnvelope(Protocol.error(ErrorCode.ROOM_NOT_FOUND, "聊天室不存在")))
                    return
                }
                val oldRoomId = session.roomId
                if (newRoomId == oldRoomId) {
                    send(repository.encodeRoomJoined(repository.getRoom(newRoomId)))
                    send(repository.encodePresenceUpdate(newRoomId))
                    return
                }
                repository.ensureMembership(newRoomId, user.id)
                // 通知旧房间其他成员（排除自己，否则切换者会收到自己离开的消息）
                repository.hub.broadcastRoom(
                    oldRoomId,
                    repository.encodePresence(WsType.PRESENCE_OFFLINE, user.id, user.nickname),
                    excludeToken = session.token,
                )
                repository.hub.switchRoom(session, newRoomId)
                send(repository.encodeRoomJoined(repository.getRoom(newRoomId)))
                send(repository.encodePresenceUpdate(newRoomId))
                repository.hub.broadcastRoom(newRoomId, repository.encodePresence(WsType.PRESENCE_ONLINE, user.id, user.nickname), excludeToken = session.token)
            }

            WsType.MESSAGE_SEND -> {
                val payload = Protocol.payload<MessageSendPayload>(envelope)
                if (payload == null) {
                    send(Protocol.encodeEnvelope(Protocol.error(ErrorCode.INVALID_REQUEST, "message.send payload 无效")))
                    return
                }
                if (payload.roomId != session.roomId) {
                    send(repository.encodeMessageError(MessageErrorPayload(payload.clientMessageId, ErrorCode.NOT_IN_ROOM, "你当前不在该聊天室中，请先加入")))
                    return
                }
                if (!rateLimiter.tryAcquire()) {
                    send(repository.encodeMessageError(MessageErrorPayload(payload.clientMessageId, ErrorCode.RATE_LIMITED, "发送太频繁，请稍后再试")))
                    return
                }
                try {
                    when (val result = repository.postMessage(user, session.roomId, payload.clientMessageId, payload.content, payload.imageUrl)) {
                        is PostResult.Created -> {
                            send(repository.encodeMessageAck(MessageAckPayload(payload.clientMessageId, result.message.messageId, result.message.roomId, result.message.createdAt)))
                            // 先写库，后广播给聊天室其他成员
                            repository.hub.broadcastRoom(session.roomId, repository.encodeMessageNew(result.message), excludeToken = session.token)
                        }
                        is PostResult.Duplicate -> {
                            send(repository.encodeMessageAck(MessageAckPayload(payload.clientMessageId, result.message.messageId, result.message.roomId, result.message.createdAt, duplicate = true)))
                        }
                    }
                } catch (e: ChatException) {
                    send(repository.encodeMessageError(MessageErrorPayload(payload.clientMessageId, e.code, e.message)))
                }
            }

            else -> {
                // 服务端帧类型被客户端误发回来、或未知类型：忽略以保持前向兼容
            }
        }
    }

    // ---------------- 辅助 ----------------

    private class CachedAsset(val bytes: ByteArray, val contentType: ContentType)

    companion object {
        const val MAX_FRAME_SIZE = 64 * 1024
        const val MAX_BODY_BYTES = 64L * 1024
        const val RATE_LIMIT_MESSAGES = 20
        const val RATE_LIMIT_WINDOW_MS = 10_000L
        const val PING_INTERVAL_MS = 15_000L
        const val PONG_TIMEOUT_MS = 30_000L

        private val CONTENT_TYPES = mapOf(
            "html" to ContentType.Text.Html.withCharset(Charsets.UTF_8),
            "htm" to ContentType.Text.Html.withCharset(Charsets.UTF_8),
            "css" to ContentType.Text.CSS.withCharset(Charsets.UTF_8),
            "js" to ContentType.Text.JavaScript.withCharset(Charsets.UTF_8),
            "mjs" to ContentType.Text.JavaScript.withCharset(Charsets.UTF_8),
            "json" to ContentType.Application.Json.withCharset(Charsets.UTF_8),
            "svg" to ContentType.Image.SVG,
            "png" to ContentType.Image.PNG,
            "jpg" to ContentType.Image.JPEG,
            "ico" to ContentType.Image.XIcon,
            "woff2" to ContentType("font", "woff2"),
            "txt" to ContentType.Text.Plain.withCharset(Charsets.UTF_8),
            "map" to ContentType.Application.Json.withCharset(Charsets.UTF_8),
            "webmanifest" to ContentType("application", "manifest+json"),
        )

        /** 只允许简单相对路径，拒绝目录穿越与特殊字符 */
        fun sanitizeAssetPath(raw: String): String? {
            if (raw.isEmpty() || raw.length > 256) return null
            if (raw.startsWith("/") || raw.endsWith("/") || raw.contains("//")) return null
            if (raw.contains("..") || raw.contains('\\') || raw.contains('\u0000') || raw.contains('?') || raw.contains('#')) return null
            if (!raw.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' || it == '/' }) return null
            return raw
        }

        fun contentTypeFor(path: String): ContentType {
            val ext = path.substringAfterLast('.', "").lowercase()
            return CONTENT_TYPES[ext] ?: ContentType.Application.OctetStream
        }
    }
}

/** 滑动窗口限流（纯 Kotlin，便于测试） */
class RateLimiter(private val maxMessages: Int, private val windowMillis: Long) {
    private val stamps = ArrayDeque<Long>()

    fun tryAcquire(now: Long = System.currentTimeMillis()): Boolean {
        while (stamps.isNotEmpty() && now - stamps.first() > windowMillis) stamps.removeFirst()
        if (stamps.size >= maxMessages) return false
        stamps.addLast(now)
        return true
    }

    fun size(): Int = stamps.size
}
