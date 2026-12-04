package com.lanchat.app.client

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lanchat.app.data.SettingsRepository
import com.lanchat.app.model.ErrorCode
import com.lanchat.app.model.ErrorPayload
import com.lanchat.app.model.MessageErrorPayload
import com.lanchat.app.model.MessagePayload
import com.lanchat.app.model.MessageSendPayload
import com.lanchat.app.model.PresenceUpdatePayload
import com.lanchat.app.model.Protocol
import com.lanchat.app.model.RoomDto
import com.lanchat.app.model.RoomJoinPayload
import com.lanchat.app.model.RoomJoinedPayload
import com.lanchat.app.model.Validation
import com.lanchat.app.model.WsType
import com.lanchat.app.model.WsUser
import com.lanchat.app.network.ApiException
import com.lanchat.app.network.Backoff
import com.lanchat.app.network.ChatApiClient
import com.lanchat.app.network.NetworkUtils
import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** 连接状态 */
sealed interface ConnectionState {
    data object Idle : ConnectionState
    data object Connecting : ConnectionState
    data object Connected : ConnectionState
    data class Reconnecting(val attempt: Int, val delayMs: Long) : ConnectionState
    data class Failed(val reason: String) : ConnectionState
}

data class ClientUiState(
    val serverAddress: String = "",
    val nickname: String = "",
    val connection: ConnectionState = ConnectionState.Idle,
    val userId: Long? = null,
    val token: String? = null,
    val serverVersion: String? = null,
    val rooms: List<RoomDto> = emptyList(),
    val currentRoom: RoomDto? = null,
    val messages: List<ChatItem> = emptyList(),
    val onlineUsers: List<WsUser> = emptyList(),
    val hasEarlier: Boolean = false,
    val isLoadingEarlier: Boolean = false,
    val isBusy: Boolean = false,
    /** 正在上传图片（输入栏显示进度） */
    val isUploadingImage: Boolean = false,
    /** 图片地址前缀（服务器根地址），用于把 /media/... 拼成可加载的绝对地址 */
    val mediaBaseUrl: String = "",
    /** 一次性错误提示 */
    val error: String? = null,
)

/** 导航事件 */
sealed interface ClientNav {
    data object ToSetup : ClientNav
    data object ToRooms : ClientNav
    data class ToChat(val roomId: Long) : ClientNav
}

/**
 * 原生客户端 ViewModel：负责会话、聊天室、WebSocket 连接、指数退避重连、消息收发与去重。
 */
class ClientViewModel(
    private val settings: SettingsRepository,
) : ViewModel() {

    private val api = ChatApiClient()
    private val _ui = MutableStateFlow(ClientUiState())
    val ui: StateFlow<ClientUiState> = _ui.asStateFlow()

    private val _navigation = Channel<ClientNav>(Channel.UNLIMITED)
    val navigation = _navigation.receiveAsFlow()

    private var socket: DefaultWebSocketSession? = null
    private var readerJob: kotlinx.coroutines.Job? = null
    private var heartbeatJob: kotlinx.coroutines.Job? = null
    private var reconnectJob: kotlinx.coroutines.Job? = null
    private val ackTimeouts = ConcurrentHashMap<String, kotlinx.coroutines.Job>()
    private val messagesByRoom = HashMap<Long, List<ChatItem>>()
    private var reconnectAttempt = 0
    private var manualClose = false
    private var localSeq = 0L
    @Volatile private var lastPongAt = 0L
    @Volatile private var lastPingAt = 0L

    init {
        viewModelScope.launch {
            val saved = settings.current()
            _ui.update { it.copy(serverAddress = saved.serverAddress, nickname = saved.nickname) }
        }
    }

    // ---------------- 输入 ----------------

    fun onAddressChange(value: String) = _ui.update { it.copy(serverAddress = value, error = null) }

    fun onNicknameChange(value: String) = _ui.update { it.copy(nickname = value, error = null) }

    fun useLocalhost(port: Int) = _ui.update { it.copy(serverAddress = "http://${NetworkUtils.LOOPBACK_IP}:$port") }

    /** 主机页“以本机身份进入聊天”时预填地址 */
    fun prefillAddress(address: String) = _ui.update { it.copy(serverAddress = address, error = null) }

    fun clearError() = _ui.update { it.copy(error = null) }

    // ---------------- 连接 ----------------

    /** 从设置页连接：创建会话并拉取聊天室列表 */
    fun connect() {
        val base = NetworkUtils.normalizeBaseUrl(_ui.value.serverAddress)
        if (base == null) return showError(INVALID_ADDRESS)
        val nickname = Validation.validateNickname(_ui.value.nickname) ?: return showError(INVALID_NICKNAME)
        if (_ui.value.isBusy) return
        _ui.update { it.copy(serverAddress = base, nickname = nickname, error = null, connection = ConnectionState.Connecting, isBusy = true) }
        viewModelScope.launch {
            try {
                settings.saveClient(base, nickname)
                api.configure(base)
                val session = api.createSession(nickname)
                val rooms = api.listRooms(session.token)
                val version = runCatching { api.health().version }.getOrNull()
                manualClose = false
                messagesByRoom.clear()
                _ui.update {
                    it.copy(
                        token = session.token,
                        userId = session.userId,
                        nickname = session.nickname,
                        rooms = rooms,
                        serverVersion = version,
                        currentRoom = null,
                        messages = emptyList(),
                        onlineUsers = emptyList(),
                        connection = ConnectionState.Idle,
                        isBusy = false,
                        mediaBaseUrl = base,
                    )
                }
                _navigation.trySend(ClientNav.ToRooms)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _ui.update { it.copy(connection = ConnectionState.Idle, isBusy = false) }
                showError(friendly(e))
            }
        }
    }

    /** 断开并返回设置页 */
    fun disconnect() {
        manualClose = true
        reconnectJob?.cancel()
        heartbeatJob?.cancel()
        readerJob?.cancel()
        closeSocket()
        cancelAllAckTimeouts()
        messagesByRoom.clear()
        _ui.update {
            it.copy(
                connection = ConnectionState.Idle,
                token = null,
                userId = null,
                currentRoom = null,
                messages = emptyList(),
                rooms = emptyList(),
                onlineUsers = emptyList(),
                isBusy = false,
            )
        }
        _navigation.trySend(ClientNav.ToSetup)
    }

    private fun closeSocket() {
        val ws = socket ?: return
        socket = null
        viewModelScope.launch { runCatching { ws.close() } }
    }

    private suspend fun ensureSession(): Pair<String, Long> {
        val state = _ui.value
        val token = state.token
        val userId = state.userId
        if (token != null && userId != null) {
            val valid = try {
                api.listRooms(token)
                true
            } catch (e: ApiException) {
                if (e.httpStatus == 401) false else throw e
            }
            if (valid) return token to userId
        }
        val session = api.createSession(state.nickname)
        _ui.update { it.copy(token = session.token, userId = session.userId, nickname = session.nickname) }
        return session.token to session.userId
    }

    // ---------------- 聊天室 ----------------

    fun refreshRooms() {
        val token = _ui.value.token ?: return
        viewModelScope.launch {
            try {
                val rooms = api.listRooms(token)
                _ui.update { it.copy(rooms = rooms) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // 静默失败：列表页轮询，不弹错误
            }
        }
    }

    fun createRoom(nameRaw: String) {
        val name = Validation.validateRoomName(nameRaw) ?: return showError("聊天室名称需为 1-${Validation.ROOM_NAME_MAX} 个字符")
        viewModelScope.launch {
            try {
                val (token, _) = ensureSession()
                val room = api.createRoom(token, name)
                _ui.update { it.copy(rooms = (it.rooms + room).sortedBy { r -> r.id }) }
                openRoom(room.id)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                showError(friendly(e))
            }
        }
    }

    /** 加入（或切换到）聊天室并进入聊天页面 */
    fun openRoom(roomId: Long) {
        if (_ui.value.isBusy) return
        _ui.update { it.copy(isBusy = true, error = null) }
        viewModelScope.launch {
            try {
                val (token, userId) = ensureSession()
                val join = api.joinRoom(token, roomId)
                val merged = MessageStore.merge(messagesByRoom[roomId] ?: emptyList(), join.messages, userId)
                messagesByRoom[roomId] = merged
                _ui.update {
                    it.copy(
                        currentRoom = join.room,
                        messages = merged,
                        hasEarlier = join.messages.size >= DEFAULT_HISTORY_LIMIT,
                        onlineUsers = emptyList(),
                        isBusy = false,
                    )
                }
                val ws = socket
                if (ws == null || reconnectJob?.isActive == true) {
                    reconnectJob?.cancel()
                    reconnectJob = null
                    _ui.update { it.copy(connection = ConnectionState.Connecting) }
                    try {
                        connectSocket()
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        scheduleReconnect()
                    }
                } else {
                    sendFrame(Protocol.encodePayload(WsType.ROOM_JOIN, RoomJoinPayload(roomId)))
                    runCatching { api.onlineUsers(token, roomId) }.getOrNull()?.let { online ->
                        if (_ui.value.currentRoom?.id == roomId) {
                            _ui.update { it.copy(onlineUsers = online.users.map { u -> WsUser(u.userId, u.nickname) }) }
                        }
                    }
                }
                _navigation.trySend(ClientNav.ToChat(roomId))
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _ui.update { it.copy(isBusy = false) }
                showError(friendly(e))
            }
        }
    }

    /** 从聊天页返回列表（保持 WebSocket 在线） */
    fun leaveRoom() {
        _ui.update { it.copy(currentRoom = null, messages = emptyList(), onlineUsers = emptyList()) }
        refreshRooms()
    }

    /** 用户手动重试：取消退避等待，立即重连 */
    fun retryConnect() {
        if (_ui.value.connection is ConnectionState.Reconnecting) {
            reconnectJob?.cancel()
            reconnectJob = null
            _ui.update { it.copy(connection = ConnectionState.Connecting) }
            viewModelScope.launch {
                try {
                    ensureSession()
                    connectSocket()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    scheduleReconnect()
                }
            }
        }
    }

    fun loadEarlier() {
        val state = _ui.value
        val roomId = state.currentRoom?.id ?: return
        val token = state.token ?: return
        if (state.isLoadingEarlier || !state.hasEarlier) return
        val beforeId = MessageStore.firstServerId(state.messages) ?: return
        _ui.update { it.copy(isLoadingEarlier = true) }
        viewModelScope.launch {
            try {
                val page = api.history(token, roomId, beforeId = beforeId, limit = DEFAULT_HISTORY_LIMIT)
                val userId = _ui.value.userId ?: return@launch
                val merged = MessageStore.merge(messagesByRoom[roomId] ?: emptyList(), page.messages, userId)
                messagesByRoom[roomId] = merged
                _ui.update { it.copy(messages = merged, hasEarlier = page.hasMore) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                showError(friendly(e))
            } finally {
                _ui.update { it.copy(isLoadingEarlier = false) }
            }
        }
    }

    // ---------------- 消息 ----------------

    fun sendMessage(raw: String) {
        val content = raw
        Validation.contentError(content)?.let { (_, message) -> return showError(message) }
        enqueue(content, imageUrl = null)
    }

    /** 上传并发送一张图片（图片已在本地压缩） */
    fun sendImage(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val state = _ui.value
        if (state.currentRoom == null) return
        if (state.isUploadingImage) return
        _ui.update { it.copy(isUploadingImage = true) }
        viewModelScope.launch {
            try {
                val (token, _) = ensureSession()
                val upload = api.uploadImage(token, bytes)
                enqueue(content = "", imageUrl = upload.url)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                showError(friendly(e))
            } finally {
                _ui.update { it.copy(isUploadingImage = false) }
            }
        }
    }

    /** 把一条消息加入本地列表并尝试发送（文本与图片共用） */
    private fun enqueue(content: String, imageUrl: String?) {
        val state = _ui.value
        val roomId = state.currentRoom?.id ?: return
        val clientMessageId = UUID.randomUUID().toString()
        val message = ChatMessage(
            clientMessageId = clientMessageId,
            roomId = roomId,
            senderId = state.userId ?: -1L,
            senderName = state.nickname,
            content = content,
            createdAt = System.currentTimeMillis() / 1000,
            mine = true,
            status = MessageStatus.Pending,
            localSeq = ++localSeq,
            imageUrl = imageUrl,
        )
        updateMessages(MessageStore.addLocal(state.messages, message))
        trySend(message)
    }

    fun retryMessage(clientMessageId: String) {
        val message = MessageStore.find(_ui.value.messages, clientMessageId) ?: return
        updateMessages(MessageStore.markPending(_ui.value.messages, clientMessageId))
        trySend(message)
    }

    private fun trySend(message: ChatMessage) {
        val ws = socket
        if (ws == null || _ui.value.connection !is ConnectionState.Connected) {
            updateMessages(MessageStore.markFailed(_ui.value.messages, message.clientMessageId, "尚未连接服务器"))
            return
        }
        val frame = Protocol.encodePayload(
            WsType.MESSAGE_SEND,
            MessageSendPayload(message.clientMessageId, message.roomId, message.content, message.imageUrl),
        )
        val result = ws.outgoing.trySend(Frame.Text(frame))
        if (result.isFailure) {
            updateMessages(MessageStore.markFailed(_ui.value.messages, message.clientMessageId, "连接已断开"))
            return
        }
        ackTimeouts[message.clientMessageId]?.cancel()
        ackTimeouts[message.clientMessageId] = viewModelScope.launch {
            delay(ACK_TIMEOUT_MS)
            updateMessages(MessageStore.markFailed(_ui.value.messages, message.clientMessageId, "服务器未确认（超时）"))
            ackTimeouts.remove(message.clientMessageId)
        }
    }

    private fun sendFrame(text: String) {
        val ws = socket ?: return
        ws.outgoing.trySend(Frame.Text(text))
    }

    private fun cancelAllAckTimeouts() {
        ackTimeouts.values.forEach { it.cancel() }
        ackTimeouts.clear()
    }

    private fun updateMessages(list: List<ChatItem>) {
        val roomId = _ui.value.currentRoom?.id ?: return
        messagesByRoom[roomId] = list
        _ui.update { if (it.currentRoom?.id == roomId) it.copy(messages = list) else it }
    }

    // ---------------- WebSocket ----------------

    private suspend fun connectSocket() {
        val roomId = _ui.value.currentRoom?.id ?: return
        val token = _ui.value.token ?: return
        val ws = withTimeout(SOCKET_CONNECT_TIMEOUT_MS) { api.openSocket(token, roomId) }
        socket = ws
        reconnectAttempt = 0
        val now = System.currentTimeMillis()
        lastPongAt = now
        lastPingAt = now
        _ui.update { it.copy(connection = ConnectionState.Connected) }
        startHeartbeat(ws)
        readerJob = viewModelScope.launch {
            try {
                for (frame in ws.incoming) {
                    if (frame !is Frame.Text) continue
                    val text = try { frame.readText() } catch (_: Exception) { continue }
                    handleFrame(text)
                }
            } finally {
                withContext(NonCancellable) { onSocketClosed(ws) }
            }
        }
        // 断线期间缺失的消息：通过 REST 增量拉取
        catchUp(roomId)
    }

    private fun startHeartbeat(ws: DefaultWebSocketSession) {
        heartbeatJob?.cancel()
        heartbeatJob = viewModelScope.launch {
            while (isActive && socket === ws) {
                delay(HEARTBEAT_INTERVAL_MS)
                val now = System.currentTimeMillis()
                if (now - lastPongAt > PONG_DEAD_MS) {
                    runCatching { ws.close() }
                    break
                }
                if (now - lastPingAt >= PING_INTERVAL_MS) {
                    ws.outgoing.trySend(Frame.Text(Protocol.encodePayload(WsType.PING, com.lanchat.app.model.PingPayload(now / 1000))))
                    lastPingAt = now
                }
            }
        }
    }

    private suspend fun onSocketClosed(ws: DefaultWebSocketSession) {
        if (socket !== ws) return
        socket = null
        heartbeatJob?.cancel()
        cancelAllAckTimeouts()
        updateMessages(MessageStore.markAllPendingFailed(_ui.value.messages, "连接已断开，消息未发送"))
        if (manualClose || _ui.value.currentRoom == null) {
            _ui.update { it.copy(connection = ConnectionState.Idle, onlineUsers = emptyList()) }
            return
        }
        scheduleReconnect()
    }

    private fun scheduleReconnect() {
        if (reconnectJob?.isActive == true) return
        reconnectJob = viewModelScope.launch {
            while (isActive && !manualClose && _ui.value.currentRoom != null) {
                reconnectAttempt++
                val delayMs = Backoff.delayMillis(reconnectAttempt)
                _ui.update { it.copy(connection = ConnectionState.Reconnecting(reconnectAttempt, delayMs)) }
                delay(delayMs)
                try {
                    ensureSession()
                    connectSocket()
                    return@launch
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    // 继续退避重试
                }
            }
        }
    }

    private suspend fun catchUp(roomId: Long) {
        val token = _ui.value.token ?: return
        val userId = _ui.value.userId ?: return
        val afterId = MessageStore.lastServerId(messagesByRoom[roomId] ?: emptyList())
        val page = try {
            api.history(token, roomId, afterId = afterId, limit = MAX_CATCH_UP_LIMIT)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            return
        }
        if (page.messages.isNotEmpty()) {
            val merged = MessageStore.merge(messagesByRoom[roomId] ?: emptyList(), page.messages, userId)
            messagesByRoom[roomId] = merged
            _ui.update { if (it.currentRoom?.id == roomId) it.copy(messages = merged) else it }
        }
    }

    private suspend fun handleFrame(text: String) {
        val envelope = Protocol.decode(text) ?: return
        val currentRoomId = _ui.value.currentRoom?.id
        when (envelope.type) {
            WsType.MESSAGE_NEW -> {
                val payload = Protocol.payload<MessagePayload>(envelope) ?: return
                if (payload.roomId != currentRoomId) return
                val userId = _ui.value.userId ?: return
                updateMessages(MessageStore.merge(_ui.value.messages, listOf(payload), userId))
            }

            WsType.MESSAGE_ACK -> {
                val payload = Protocol.payload<com.lanchat.app.model.MessageAckPayload>(envelope) ?: return
                ackTimeouts.remove(payload.clientMessageId)?.cancel()
                updateMessages(MessageStore.markAck(_ui.value.messages, payload.clientMessageId, payload.messageId, payload.createdAt))
            }

            WsType.MESSAGE_ERROR -> {
                val payload = Protocol.payload<MessageErrorPayload>(envelope) ?: return
                ackTimeouts.remove(payload.clientMessageId)?.cancel()
                updateMessages(MessageStore.markFailed(_ui.value.messages, payload.clientMessageId, payload.error))
            }

            WsType.PRESENCE_UPDATE -> {
                val payload = Protocol.payload<PresenceUpdatePayload>(envelope) ?: return
                if (payload.roomId != currentRoomId) return
                _ui.update { it.copy(onlineUsers = payload.users) }
            }

            WsType.PRESENCE_ONLINE -> {
                val payload = Protocol.payload<WsUser>(envelope) ?: return
                addSystem("join-${payload.userId}", "${payload.nickname} 加入了聊天室")
            }

            WsType.PRESENCE_OFFLINE -> {
                val payload = Protocol.payload<WsUser>(envelope) ?: return
                addSystem("leave-${payload.userId}", "${payload.nickname} 离开了聊天室")
            }

            WsType.ROOM_JOINED -> {
                val payload = Protocol.payload<RoomJoinedPayload>(envelope) ?: return
                _ui.update { it.copy(currentRoom = payload.room) }
            }

            WsType.PONG -> lastPongAt = System.currentTimeMillis()

            WsType.ERROR -> {
                val payload = Protocol.payload<ErrorPayload>(envelope) ?: return
                if (payload.code == ErrorCode.UNAUTHORIZED) {
                    _ui.update { it.copy(token = null) }
                    socket?.let { runCatching { it.close() } }
                }
            }
        }
    }

    private fun addSystem(id: String, text: String) {
        updateMessages(MessageStore.addSystem(_ui.value.messages, id, text, System.currentTimeMillis() / 1000))
    }

    // ---------------- 错误 ----------------

    private fun showError(message: String) = _ui.update { it.copy(error = message) }

    private fun friendly(e: Throwable): String = when (e) {
        is ApiException -> e.message
        is IOException -> UNREACHABLE
        else -> e.message ?: UNREACHABLE
    }

    override fun onCleared() {
        manualClose = true
        viewModelScope.launch { socket?.let { runCatching { it.close() } } }
        api.close()
        super.onCleared()
    }

    companion object {
        fun factory(settings: SettingsRepository): androidx.lifecycle.ViewModelProvider.Factory =
            object : androidx.lifecycle.ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = ClientViewModel(settings) as T
            }

        const val INVALID_ADDRESS = "服务器地址格式不正确，例如 http://192.168.43.1:8080"
        const val INVALID_NICKNAME = "昵称需为 1-20 个字符"
        const val UNREACHABLE = "无法连接服务器，请确认已连接主机热点并检查地址与端口"
        const val DEFAULT_HISTORY_LIMIT = ChatApiClient.DEFAULT_HISTORY_LIMIT
        const val MAX_CATCH_UP_LIMIT = 200
        const val ACK_TIMEOUT_MS = 10_000L
        const val SOCKET_CONNECT_TIMEOUT_MS = 8_000L
        const val PING_INTERVAL_MS = 20_000L
        const val HEARTBEAT_INTERVAL_MS = 5_000L
        const val PONG_DEAD_MS = 35_000L
    }
}
