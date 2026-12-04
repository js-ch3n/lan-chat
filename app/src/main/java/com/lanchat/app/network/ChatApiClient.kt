package com.lanchat.app.network

import com.lanchat.app.model.CreateRoomRequest
import com.lanchat.app.model.ErrorResponse
import com.lanchat.app.model.HealthResponse
import com.lanchat.app.model.JoinResponse
import com.lanchat.app.model.MessageListResponse
import com.lanchat.app.model.OnlineUsersResponse
import com.lanchat.app.model.Protocol
import com.lanchat.app.model.RoomDto
import com.lanchat.app.model.RoomListResponse
import com.lanchat.app.model.SessionRequest
import com.lanchat.app.model.SessionResponse
import com.lanchat.app.model.UploadResponse
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import io.ktor.websocket.DefaultWebSocketSession
import java.io.Closeable
import java.io.IOException

/** 服务端返回的业务错误（携带错误码与 HTTP 状态） */
class ApiException(
    val code: String,
    override val message: String,
    val httpStatus: Int,
) : IOException(message)

/**
 * 原生客户端使用的 REST + WebSocket 客户端（Ktor Client CIO）。
 * 与浏览器客户端使用完全相同的后端 API 和消息协议。
 */
class ChatApiClient(private val json: Json = Protocol.json) : Closeable {

    var baseUrl: String = ""
        private set

    private val http: HttpClient = HttpClient(CIO) {
        install(ContentNegotiation) { json(json) }
        install(WebSockets) {
            pingIntervalMillis = 15_000
            maxFrameSize = MAX_FRAME_SIZE.toLong()
        }
        install(HttpTimeout) {
            connectTimeoutMillis = CONNECT_TIMEOUT_MS
            requestTimeoutMillis = REQUEST_TIMEOUT_MS
            socketTimeoutMillis = REQUEST_TIMEOUT_MS
        }
        expectSuccess = false
        followRedirects = false
    }

    fun configure(serverAddress: String) {
        val normalized = NetworkUtils.normalizeBaseUrl(serverAddress) ?: throw IllegalArgumentException("服务器地址无效")
        baseUrl = normalized
    }

    private fun url(path: String) = "$baseUrl$path"

    private suspend inline fun <reified T : Any> HttpResponse.parse(): T {
        val text = bodyAsText()
        if (!status.isSuccess()) {
            val err = runCatching { json.decodeFromString<ErrorResponse>(text) }.getOrNull()
            throw ApiException(err?.code ?: "HTTP_${status.value}", err?.error ?: "请求失败（HTTP ${status.value}）", status.value)
        }
        return json.decodeFromString<T>(text)
    }

    private suspend inline fun <reified T : Any> getJson(path: String, token: String?): T {
        val response = http.get(url(path)) {
            if (token != null) bearerAuth(token)
        }
        return response.parse()
    }

    private suspend inline fun <reified B : Any, reified T : Any> postJson(path: String, token: String?, body: B): T {
        val response = http.post(url(path)) {
            if (token != null) bearerAuth(token)
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(body))
        }
        return response.parse()
    }

    // ---------- REST ----------

    suspend fun health(): HealthResponse = getJson("/health", null)

    suspend fun createSession(nickname: String): SessionResponse =
        postJson<SessionRequest, SessionResponse>("/api/v1/session", null, SessionRequest(nickname))

    suspend fun listRooms(token: String): List<RoomDto> =
        getJson<RoomListResponse>("/api/v1/rooms", token).rooms

    suspend fun createRoom(token: String, name: String): RoomDto =
        postJson<CreateRoomRequest, RoomDto>("/api/v1/rooms", token, CreateRoomRequest(name))

    suspend fun joinRoom(token: String, roomId: Long): JoinResponse {
        val response = http.post(url("/api/v1/rooms/$roomId/join")) { bearerAuth(token) }
        return response.parse()
    }

    suspend fun history(
        token: String,
        roomId: Long,
        afterId: Long = 0L,
        beforeId: Long = 0L,
        limit: Int = DEFAULT_HISTORY_LIMIT,
    ): MessageListResponse {
        val query = buildString {
            append("?limit=").append(limit)
            if (afterId > 0) append("&afterId=").append(afterId)
            if (beforeId > 0) append("&beforeId=").append(beforeId)
        }
        return getJson("/api/v1/rooms/$roomId/messages$query", token)
    }

    suspend fun onlineUsers(token: String, roomId: Long? = null): OnlineUsersResponse {
        val query = if (roomId != null) "?roomId=$roomId" else ""
        return getJson("/api/v1/users/online$query", token)
    }

    /** 上传一张已压缩的图片（原始字节），返回可放进消息的 /media/... 地址 */
    suspend fun uploadImage(token: String, bytes: ByteArray): UploadResponse {
        val response = http.post(url("/api/v1/uploads")) {
            bearerAuth(token)
            contentType(ContentType.Application.OctetStream)
            setBody(bytes)
        }
        return response.parse()
    }

    // ---------- WebSocket ----------

    /** 建立 WebSocket 连接（连接完成或失败时返回/抛出） */
    suspend fun openSocket(token: String, roomId: Long): DefaultWebSocketSession {
        require(baseUrl.isNotEmpty()) { "请先调用 configure()" }
        val wsUrl = NetworkUtils.buildWebSocketUrl(baseUrl, token, roomId)
        return http.webSocketSession(wsUrl)
    }

    override fun close() {
        http.close()
    }

    companion object {
        const val MAX_FRAME_SIZE = 64 * 1024
        const val CONNECT_TIMEOUT_MS = 5_000L
        const val REQUEST_TIMEOUT_MS = 10_000L
        const val DEFAULT_HISTORY_LIMIT = 50
    }
}
