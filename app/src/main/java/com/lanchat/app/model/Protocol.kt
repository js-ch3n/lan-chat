package com.lanchat.app.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString

/**
 * WebSocket 与 REST 共用的协议定义。
 *
 * WebSocket 帧格式统一为：{"type": "...", "payload": {...}}
 * 未知 type 必须被忽略，以便将来扩展协议。
 */
object WsType {
    // 客户端 -> 服务端
    const val MESSAGE_SEND = "message.send"
    const val ROOM_JOIN = "room.join"
    const val PING = "ping"

    // 服务端 -> 客户端
    const val MESSAGE_NEW = "message.new"
    const val MESSAGE_ACK = "message.ack"
    const val MESSAGE_ERROR = "message.error"
    const val PRESENCE_ONLINE = "presence.online"
    const val PRESENCE_OFFLINE = "presence.offline"
    const val PRESENCE_UPDATE = "presence.update"
    const val ROOM_JOINED = "room.joined"
    const val PONG = "pong"
    const val ERROR = "error"
}

/** 错误码（REST 与 WebSocket 通用） */
object ErrorCode {
    const val INVALID_REQUEST = "INVALID_REQUEST"
    const val INVALID_NICKNAME = "INVALID_NICKNAME"
    const val NICKNAME_TAKEN = "NICKNAME_TAKEN"
    const val INVALID_ROOM_NAME = "INVALID_ROOM_NAME"
    const val ROOM_NAME_TAKEN = "ROOM_NAME_TAKEN"
    const val ROOM_NOT_FOUND = "ROOM_NOT_FOUND"
    const val NOT_A_MEMBER = "NOT_A_MEMBER"
    const val NOT_IN_ROOM = "NOT_IN_ROOM"
    const val INVALID_CONTENT = "INVALID_CONTENT"
    const val CONTENT_TOO_LONG = "CONTENT_TOO_LONG"
    const val MEDIA_TOO_LARGE = "MEDIA_TOO_LARGE"
    const val UNSUPPORTED_MEDIA = "UNSUPPORTED_MEDIA"
    const val INVALID_ATTACHMENT = "INVALID_ATTACHMENT"
    const val RATE_LIMITED = "RATE_LIMITED"
    const val UNAUTHORIZED = "UNAUTHORIZED"
    const val INTERNAL = "INTERNAL"
}

/** 统一的 JSON 配置：忽略未知字段，不输出 null */
object Protocol {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = false
    }

    inline fun <reified T : Any> encodePayload(type: String, payload: T): String =
        encodeEnvelope(WsEnvelope(type, json.encodeToJsonElement(payload).jsonObject))

    fun envelope(type: String, payload: JsonObject? = null): WsEnvelope = WsEnvelope(type, payload)

    fun encodeEnvelope(envelope: WsEnvelope): String = json.encodeToString(WsEnvelope.serializer(), envelope)

    fun error(code: String, message: String): WsEnvelope =
        WsEnvelope(WsType.ERROR, json.encodeToJsonElement(ErrorPayload(code, message)).jsonObject)

    fun decode(text: String): WsEnvelope? = runCatching { json.decodeFromString<WsEnvelope>(text) }.getOrNull()

    inline fun <reified T> payload(envelope: WsEnvelope): T? {
        val payload = envelope.payload ?: return null
        return runCatching { json.decodeFromJsonElement<T>(payload) }.getOrNull()
    }
}

@Serializable
data class WsEnvelope(
    val type: String,
    val payload: JsonObject? = null,
)

@Serializable
data class ErrorPayload(
    val code: String,
    val error: String,
)

// ---------- 客户端 -> 服务端 payload ----------

@Serializable
data class MessageSendPayload(
    val clientMessageId: String,
    val roomId: Long,
    val content: String,
    /** 图片消息：先上传到 /api/v1/uploads，再带上返回的 /media/... 地址 */
    val imageUrl: String? = null,
)

@Serializable
data class RoomJoinPayload(
    val roomId: Long,
)

@Serializable
data class PingPayload(
    val t: Long? = null,
)

// ---------- 服务端 -> 客户端 payload ----------

/** 一条聊天消息（WebSocket 广播与 REST 历史接口共用） */
@Serializable
data class MessagePayload(
    val messageId: Long,
    val roomId: Long,
    val senderId: Long,
    val senderName: String,
    val content: String,
    /** Unix 时间戳（秒） */
    val createdAt: Long,
    val clientMessageId: String? = null,
    /** 图片消息的图片地址（/media/<id>.<ext>）；文本消息为 null */
    val imageUrl: String? = null,
)

@Serializable
data class MessageAckPayload(
    val clientMessageId: String,
    val messageId: Long,
    val roomId: Long,
    val createdAt: Long,
    /** 为 true 表示服务器已存在相同 clientMessageId 的消息（重复发送被去重） */
    val duplicate: Boolean = false,
)

@Serializable
data class MessageErrorPayload(
    val clientMessageId: String,
    val code: String,
    val error: String,
)

@Serializable
data class WsUser(
    val userId: Long,
    val nickname: String,
)

@Serializable
data class PresenceUpdatePayload(
    val roomId: Long,
    val users: List<WsUser>,
)

@Serializable
data class RoomJoinedPayload(
    val room: RoomDto,
)

// ---------- REST DTO ----------

@Serializable
data class SessionRequest(
    val nickname: String,
)

@Serializable
data class SessionResponse(
    val token: String,
    @SerialName("user_id") val userId: Long,
    val nickname: String,
)

@Serializable
data class RoomDto(
    val id: Long,
    val name: String,
    @SerialName("created_at") val createdAt: Long,
    @SerialName("member_count") val memberCount: Int,
    @SerialName("online_count") val onlineCount: Int,
)

@Serializable
data class RoomListResponse(
    val rooms: List<RoomDto>,
)

@Serializable
data class CreateRoomRequest(
    val name: String,
)

@Serializable
data class MessageListResponse(
    val roomId: Long,
    val messages: List<MessagePayload>,
    val lastId: Long,
    val hasMore: Boolean,
)

@Serializable
data class MemberDto(
    @SerialName("user_id") val userId: Long,
    val nickname: String,
    @SerialName("joined_at") val joinedAt: Long,
)

@Serializable
data class JoinResponse(
    val room: RoomDto,
    val messages: List<MessagePayload>,
    val lastId: Long,
    val members: List<MemberDto>,
)

@Serializable
data class OnlineUserDto(
    @SerialName("user_id") val userId: Long,
    val nickname: String,
    @SerialName("room_id") val roomId: Long,
)

@Serializable
data class OnlineUsersResponse(
    val users: List<OnlineUserDto>,
)

/** 图片上传结果（`POST /api/v1/uploads`） */
@Serializable
data class UploadResponse(
    /** 可直接放进消息或 `<img src>` 的相对地址：/media/<id>.<ext> */
    val url: String,
    val size: Long,
)

@Serializable
data class HealthResponse(
    val status: String = "ok",
    val version: String,
    @SerialName("server_time") val serverTime: Long,
)

@Serializable
data class ErrorResponse(
    val code: String,
    val error: String,
)
