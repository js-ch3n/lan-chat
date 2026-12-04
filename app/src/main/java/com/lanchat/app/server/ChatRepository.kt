package com.lanchat.app.server

import com.lanchat.app.database.AppDatabase
import com.lanchat.app.database.ChatRoomEntity
import com.lanchat.app.database.DEFAULT_ROOM_NAME
import com.lanchat.app.database.MemberRow
import com.lanchat.app.database.MessageEntity
import com.lanchat.app.database.MessageRow
import com.lanchat.app.database.RoomMemberEntity
import com.lanchat.app.database.SERVER_VERSION
import com.lanchat.app.database.UserEntity
import com.lanchat.app.model.ErrorCode
import com.lanchat.app.model.HealthResponse
import com.lanchat.app.model.JoinResponse
import com.lanchat.app.model.MemberDto
import com.lanchat.app.model.MessageListResponse
import com.lanchat.app.model.MessagePayload
import com.lanchat.app.model.OnlineUserDto
import com.lanchat.app.model.PresenceUpdatePayload
import com.lanchat.app.model.Protocol
import com.lanchat.app.model.RoomDto
import com.lanchat.app.model.SessionResponse
import com.lanchat.app.model.Validation
import com.lanchat.app.model.WsType
import com.lanchat.app.model.WsUser
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.flow.StateFlow
import java.security.SecureRandom

/** 业务错误：code 会返回给客户端，message 为人类可读说明 */
class ChatException(
    val code: String,
    override val message: String,
    val status: HttpStatusCode = HttpStatusCode.BadRequest,
) : RuntimeException(message)

/** 消息写入结果 */
sealed interface PostResult {
    /** 新消息已持久化，需要广播 */
    data class Created(val message: MessagePayload) : PostResult

    /** 相同 clientMessageId 的消息已存在（重复发送被去重），无需再次广播 */
    data class Duplicate(val message: MessagePayload) : PostResult
}

/**
 * 主机端业务逻辑：会话、聊天室、成员、消息持久化与广播。
 * 所有消息都先写入 SQLite，再由调用方广播给聊天室其他成员。
 */
class ChatRepository(
    private val db: AppDatabase,
    val hub: SessionHub,
    /** 图片附件存储；为 null 时服务端不接受图片消息 */
    private val media: MediaStore? = null,
    private val clock: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    private val userDao = db.userDao()
    private val roomDao = db.roomDao()
    private val messageDao = db.messageDao()
    private val random = SecureRandom()

    val online: StateFlow<List<OnlineUserDto>> get() = hub.online

    // ---------- 会话 ----------

    /**
     * 创建访客会话。昵称唯一：若该昵称已存在且当前离线，则复用同一用户（保留历史身份）并刷新 token；
     * 若正在在线则拒绝。
     */
    suspend fun createSession(nicknameRaw: String): SessionResponse {
        val nickname = Validation.validateNickname(nicknameRaw)
            ?: throw ChatException(ErrorCode.INVALID_NICKNAME, "昵称需为 1-${Validation.NICKNAME_MAX} 个字符")
        val existing = userDao.findByNickname(nickname)
        if (existing != null) {
            if (hub.isOnline(existing.id)) {
                throw ChatException(ErrorCode.NICKNAME_TAKEN, "昵称「$nickname」正在使用中，请换一个", HttpStatusCode.Conflict)
            }
            val token = newToken()
            userDao.updateToken(existing.id, token)
            return SessionResponse(token = token, userId = existing.id, nickname = existing.nickname)
        }
        val token = newToken()
        val id = userDao.insert(UserEntity(nickname = nickname, token = token, createdAt = clock()))
        if (id == -1L) {
            // 并发情况下昵称已被占用
            throw ChatException(ErrorCode.NICKNAME_TAKEN, "昵称「$nickname」正在使用中，请换一个", HttpStatusCode.Conflict)
        }
        return SessionResponse(token = token, userId = id, nickname = nickname)
    }

    /** 校验 token 并返回用户；无效返回 null */
    suspend fun authenticate(token: String?): UserEntity? {
        val validToken = token?.takeIf { Validation.isValidTokenShape(it) } ?: return null
        return userDao.findByToken(validToken)
    }

    fun nowSeconds(): Long = clock()

    fun newToken(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    // ---------- 聊天室 ----------

    /** 确保默认公共聊天室存在（id = 1） */
    suspend fun ensureDefaultRoom() {
        if (roomDao.findByName(DEFAULT_ROOM_NAME) == null && roomDao.findById(DEFAULT_ROOM_ID) == null) {
            roomDao.insert(ChatRoomEntity(id = DEFAULT_ROOM_ID, name = DEFAULT_ROOM_NAME, createdAt = clock()))
        }
    }

    suspend fun listRooms(): List<RoomDto> = roomDao.findAll().map { it.toDto() }

    suspend fun getRoom(roomId: Long): RoomDto = roomDao.findById(roomId)?.toDto()
        ?: throw ChatException(ErrorCode.ROOM_NOT_FOUND, "聊天室不存在", HttpStatusCode.NotFound)

    suspend fun roomExists(roomId: Long): Boolean = roomDao.findById(roomId) != null

    suspend fun createRoom(nameRaw: String): RoomDto {
        val name = Validation.validateRoomName(nameRaw)
            ?: throw ChatException(ErrorCode.INVALID_ROOM_NAME, "聊天室名称需为 1-${Validation.ROOM_NAME_MAX} 个字符")
        if (roomDao.findByName(name) != null) {
            throw ChatException(ErrorCode.ROOM_NAME_TAKEN, "聊天室「$name」已存在", HttpStatusCode.Conflict)
        }
        val id = roomDao.insert(ChatRoomEntity(name = name, createdAt = clock()))
        if (id == -1L) throw ChatException(ErrorCode.ROOM_NAME_TAKEN, "聊天室「$name」已存在", HttpStatusCode.Conflict)
        return roomDao.findById(id)!!.toDto()
    }

    /** 建立成员关系（幂等）；WebSocket 连接房间时也视为加入聊天室 */
    suspend fun ensureMembership(roomId: Long, userId: Long) {
        roomDao.insertMembership(RoomMemberEntity(roomId = roomId, userId = userId, joinedAt = clock()))
    }

    /** 加入聊天室（幂等），并返回最近的历史消息与成员列表 */
    suspend fun joinRoom(roomId: Long, userId: Long): JoinResponse {
        val room = roomDao.findById(roomId) ?: throw ChatException(ErrorCode.ROOM_NOT_FOUND, "聊天室不存在", HttpStatusCode.NotFound)
        roomDao.insertMembership(RoomMemberEntity(roomId = roomId, userId = userId, joinedAt = clock()))
        val messages = messageDao.latest(roomId, INITIAL_HISTORY_LIMIT)
        return JoinResponse(
            room = room.toDto(),
            messages = messages.map { it.toPayload() },
            lastId = messages.lastOrNull()?.messageId ?: 0L,
            members = roomDao.membersOf(roomId).map { it.toDto() },
        )
    }

    /**
     * 历史消息查询（必须是聊天室成员）：
     * - afterId > 0：返回 id 大于 afterId 的消息（升序，最多 limit 条）——断线重连后补齐缺失消息
     * - beforeId > 0：返回 id 小于 beforeId 的最新 limit 条（升序）——向上翻页
     * - 两者皆为 0：返回最新的 limit 条
     */
    suspend fun history(roomId: Long, userId: Long, afterId: Long, beforeId: Long, limit: Int): MessageListResponse {
        roomDao.findById(roomId) ?: throw ChatException(ErrorCode.ROOM_NOT_FOUND, "聊天室不存在", HttpStatusCode.NotFound)
        if (roomDao.findMembership(roomId, userId) == null) {
            throw ChatException(ErrorCode.NOT_A_MEMBER, "请先加入聊天室", HttpStatusCode.Forbidden)
        }
        val safeLimit = limit.coerceIn(1, MAX_HISTORY_LIMIT)
        val rows = when {
            afterId > 0 -> messageDao.after(roomId, afterId, safeLimit + 1)
            beforeId > 0 -> messageDao.before(roomId, beforeId, safeLimit + 1).asReversed()
            else -> messageDao.latest(roomId, safeLimit + 1)
        }
        val hasMore = rows.size > safeLimit
        val page = if (hasMore) rows.dropLast(1) else rows
        return MessageListResponse(
            roomId = roomId,
            messages = page.map { it.toPayload() },
            lastId = page.lastOrNull()?.messageId ?: 0L,
            hasMore = hasMore,
        )
    }

    suspend fun onlineUsers(roomId: Long?): List<OnlineUserDto> =
        if (roomId == null) hub.snapshot() else hub.onlineIn(roomId)

    suspend fun health(): HealthResponse = HealthResponse(
        status = "ok",
        version = SERVER_VERSION,
        serverTime = clock(),
    )

    // ---------- 消息 ----------

    /**
     * 处理一条待发送消息：校验 -> 写入数据库（幂等） -> 返回结果。
     * 调用方在 [PostResult.Created] 时负责广播。
     *
     * 图片消息：imageUrl 必须指向服务器上真实存在的上传文件（防止客户端塞入任意外链）。
     * 图片消息允许没有文字，但图片与文字不能同时为空。
     */
    suspend fun postMessage(
        user: UserEntity,
        currentRoomId: Long,
        clientMessageId: String,
        content: String,
        imageUrl: String? = null,
    ): PostResult {
        if (!Validation.isValidClientMessageId(clientMessageId)) {
            throw ChatException(ErrorCode.INVALID_REQUEST, "clientMessageId 非法")
        }
        val normalizedImage = if (imageUrl.isNullOrBlank()) null else {
            media?.normalizeUrl(imageUrl)
                ?: throw ChatException(ErrorCode.INVALID_ATTACHMENT, "图片不存在或已过期，请重新上传")
        }
        if (normalizedImage == null) {
            Validation.contentError(content)?.let { (code, msg) -> throw ChatException(code, msg) }
        } else {
            // 图片消息可以有说明文字，也可以只有图片
            if (content.length > Validation.CONTENT_MAX) {
                throw ChatException(ErrorCode.CONTENT_TOO_LONG, "消息内容不能超过 ${Validation.CONTENT_MAX} 个字符")
            }
            if (content.indexOf('\u0000') >= 0) {
                throw ChatException(ErrorCode.INVALID_CONTENT, "消息内容包含非法字符")
            }
        }
        val entity = MessageEntity(
            clientMessageId = clientMessageId,
            roomId = currentRoomId,
            senderId = user.id,
            content = content,
            createdAt = clock(),
            imageUrl = normalizedImage,
        )
        val (persisted, created) = messageDao.insertAndLoad(entity)
        val message = persisted ?: throw ChatException(ErrorCode.INTERNAL, "消息写入失败", HttpStatusCode.InternalServerError)
        return if (created) PostResult.Created(message.toPayload()) else PostResult.Duplicate(message.toPayload())
    }

    // ---------- 帧构造 ----------

    fun encodeMessageNew(message: MessagePayload): String =
        Protocol.encodePayload(WsType.MESSAGE_NEW, message)

    fun encodeMessageAck(ack: com.lanchat.app.model.MessageAckPayload): String =
        Protocol.encodePayload(WsType.MESSAGE_ACK, ack)

    fun encodeMessageError(error: com.lanchat.app.model.MessageErrorPayload): String =
        Protocol.encodePayload(WsType.MESSAGE_ERROR, error)

    fun encodePresence(type: String, userId: Long, nickname: String): String =
        Protocol.encodePayload(type, WsUser(userId = userId, nickname = nickname))

    suspend fun encodePresenceUpdate(roomId: Long): String =
        Protocol.encodePayload(
            WsType.PRESENCE_UPDATE,
            PresenceUpdatePayload(roomId = roomId, users = hub.onlineIn(roomId).map { WsUser(it.userId, it.nickname) }),
        )

    fun encodeRoomJoined(room: RoomDto): String =
        Protocol.encodePayload(WsType.ROOM_JOINED, com.lanchat.app.model.RoomJoinedPayload(room))

    fun encodePong(serverTime: Long): String =
        Protocol.encodePayload(WsType.PONG, com.lanchat.app.model.PingPayload(t = serverTime))

    // ---------- 映射 ----------

    private suspend fun ChatRoomEntity.toDto(): RoomDto {
        val members = roomDao.countMembers(id)
        val onlineCount = hub.onlineCount(id)
        return RoomDto(id = id, name = name, createdAt = createdAt, memberCount = members, onlineCount = onlineCount)
    }

    private fun MemberRow.toDto() = MemberDto(userId = userId, nickname = nickname, joinedAt = joinedAt)

    companion object {
        const val DEFAULT_ROOM_ID = 1L
        const val INITIAL_HISTORY_LIMIT = 50
        const val MAX_HISTORY_LIMIT = 200
    }
}

internal fun MessageRow.toPayload() = MessagePayload(
    messageId = messageId,
    roomId = roomId,
    senderId = senderId,
    senderName = senderName,
    content = content,
    createdAt = createdAt,
    clientMessageId = clientMessageId,
    imageUrl = imageUrl,
)
