package com.lanchat.app.server

import com.lanchat.app.model.OnlineUserDto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 内存中的在线会话中心：记录每个已连接 WebSocket 会话及其所在聊天室，负责广播与在线列表。
 *
 * 同一个 token 只允许一个活跃连接；新连接到来时旧连接会被关闭（[Sink.close]），
 * 旧的处理器随后调用 [disconnect] 时会因身份不匹配而不会误删新会话。
 */
class SessionHub {

    /** 由 WebSocket 处理器提供，用于向某个客户端非阻塞地发送文本帧 */
    interface Sink {
        fun trySend(text: String): Boolean
        fun close()
    }

    class Session internal constructor(
        val token: String,
        val userId: Long,
        val nickname: String,
        @Volatile var roomId: Long,
        val sink: Sink,
        val connectedAt: Long,
    )

    private val mutex = Mutex()
    private val sessions = HashMap<String, Session>()
    private val _online = MutableStateFlow<List<OnlineUserDto>>(emptyList())
    private val _connectionCount = MutableStateFlow(0)

    /** 当前在线用户（按昵称排序），供主机界面与通知观察 */
    val online: StateFlow<List<OnlineUserDto>> = _online.asStateFlow()

    /** 服务启动以来的累计连接数（统计用） */
    val totalConnections: StateFlow<Int> = _connectionCount.asStateFlow()

    suspend fun connect(
        token: String,
        userId: Long,
        nickname: String,
        roomId: Long,
        sink: Sink,
        now: Long,
    ): Session = mutex.withLock {
        sessions.remove(token)?.let { old ->
            old.sink.close()
            _online.value = snapshotLocked()
        }
        val session = Session(token, userId, nickname, roomId, sink, now)
        sessions[token] = session
        _connectionCount.value += 1
        _online.value = snapshotLocked()
        session
    }

    /** @return true 表示该会话确实被移除（未被新连接替换） */
    suspend fun disconnect(session: Session): Boolean = mutex.withLock {
        if (sessions[session.token] === session) {
            sessions.remove(session.token)
            _online.value = snapshotLocked()
            true
        } else {
            false
        }
    }

    suspend fun switchRoom(session: Session, newRoomId: Long) = mutex.withLock {
        if (sessions[session.token] === session) {
            session.roomId = newRoomId
            _online.value = snapshotLocked()
        }
    }

    /** 当前会话（若 token 对应的会话仍是同一个对象） */
    suspend fun current(token: String): Session? = mutex.withLock { sessions[token] }

    suspend fun sessionOf(userId: Long): Session? = mutex.withLock { sessions.values.firstOrNull { it.userId == userId } }

    suspend fun isOnline(userId: Long): Boolean = mutex.withLock { sessions.values.any { it.userId == userId } }

    suspend fun isOnlineIn(roomId: Long, userId: Long): Boolean =
        mutex.withLock { sessions.values.any { it.userId == userId && it.roomId == roomId } }

    suspend fun onlineCount(roomId: Long? = null): Int = mutex.withLock {
        if (roomId == null) sessions.size else sessions.values.count { it.roomId == roomId }
    }

    suspend fun onlineIn(roomId: Long): List<OnlineUserDto> =
        mutex.withLock { sessions.values.filter { it.roomId == roomId }.map { it.toDto() }.sortedBy { it.nickname } }

    suspend fun snapshot(): List<OnlineUserDto> = mutex.withLock { snapshotLocked() }

    /** 向同一聊天室内的所有会话广播（可选排除某个 token，例如发送者本人） */
    suspend fun broadcastRoom(roomId: Long, text: String, excludeToken: String? = null): Int = mutex.withLock {
        var delivered = 0
        for (session in sessions.values) {
            if (session.roomId != roomId || session.token == excludeToken) continue
            if (session.sink.trySend(text)) delivered++
        }
        delivered
    }

    /** 向所有已连接会话广播 */
    suspend fun broadcastAll(text: String): Int = mutex.withLock {
        var delivered = 0
        for (session in sessions.values) {
            if (session.sink.trySend(text)) delivered++
        }
        delivered
    }

    /** 服务器停止时调用：关闭所有连接并清空 */
    suspend fun closeAll(): Int = mutex.withLock {
        val all = sessions.values.toList()
        sessions.clear()
        _online.value = emptyList()
        for (session in all) {
            runCatching { session.sink.close() }
        }
        all.size
    }

    private fun snapshotLocked(): List<OnlineUserDto> =
        sessions.values.map { it.toDto() }.sortedBy { it.nickname }

    private fun Session.toDto() = OnlineUserDto(userId = userId, nickname = nickname, roomId = roomId)
}
