package com.lanchat.app.client

import com.lanchat.app.model.MessagePayload

enum class MessageStatus { Pending, Sent, Failed }

/** 聊天界面使用的一条消息 */
data class ChatMessage(
    val clientMessageId: String,
    val roomId: Long,
    val senderId: Long,
    val senderName: String,
    val content: String,
    /** Unix 秒；本地未发送消息为本地时间 */
    val createdAt: Long,
    val mine: Boolean,
    val status: MessageStatus,
    val messageId: Long? = null,
    val error: String? = null,
    /** 本地序号，用于排列未发送消息 */
    val localSeq: Long = 0L,
    /** 图片消息的图片地址（/media/...）；文本消息为 null */
    val imageUrl: String? = null,
)

sealed interface ChatItem {
    val key: String

    data class Message(val message: ChatMessage) : ChatItem {
        override val key: String
            get() = message.messageId?.let { "m-$it" } ?: "c-${message.clientMessageId}"
    }

    data class System(val id: String, val text: String, val createdAt: Long) : ChatItem {
        override val key: String get() = "s-$id"
    }
}

/**
 * 客户端消息列表的纯函数操作：合并、去重、状态更新、排序。
 * 所有函数都返回新列表，便于在 StateFlow 中使用。
 */
object MessageStore {

    private data class SortKey(val a: Long, val b: Int, val c: Long) : Comparable<SortKey> {
        override fun compareTo(other: SortKey): Int {
            a.compareTo(other.a).let { if (it != 0) return it }
            b.compareTo(other.b).let { if (it != 0) return it }
            return c.compareTo(other.c)
        }
    }

    private fun keyOf(item: ChatItem): SortKey = when (item) {
        is ChatItem.Message -> {
            val m = item.message
            if (m.messageId != null) SortKey(m.createdAt, 0, m.messageId) else SortKey(Long.MAX_VALUE, 2, m.localSeq)
        }
        is ChatItem.System -> SortKey(item.createdAt, 1, 0)
    }

    private fun sort(items: List<ChatItem>): List<ChatItem> = items.sortedWith(compareBy(::keyOf))

    fun MessagePayload.toItem(myUserId: Long): ChatItem.Message = ChatItem.Message(
        message = ChatMessage(
            clientMessageId = clientMessageId ?: "",
            roomId = roomId,
            senderId = senderId,
            senderName = senderName,
            content = content,
            createdAt = createdAt,
            mine = senderId == myUserId,
            status = MessageStatus.Sent,
            messageId = messageId,
            imageUrl = imageUrl,
        )
    )

    /**
     * 合并服务器消息：按 messageId 去重；若本地存在相同 clientMessageId 的待发送/失败消息，则用服务器版本替换。
     */
    fun merge(list: List<ChatItem>, incoming: List<MessagePayload>, myUserId: Long): List<ChatItem> {
        if (incoming.isEmpty()) return list
        val byId = HashMap<Long, MessagePayload>()
        val byClientId = HashMap<String, MessagePayload>()
        for (p in incoming) {
            byId[p.messageId] = p
            p.clientMessageId?.let { byClientId[it] = p }
        }
        val consumed = HashSet<Long>()
        val merged = ArrayList<ChatItem>(list.size + incoming.size)
        for (item in list) {
            if (item is ChatItem.Message) {
                val m = item.message
                val replacement = (if (m.messageId != null) byId[m.messageId] else null) ?: byClientId[m.clientMessageId]
                if (replacement != null) {
                    merged += replacement.toItem(myUserId)
                    consumed += replacement.messageId
                } else {
                    merged += item
                }
            } else {
                merged += item
            }
        }
        for (p in incoming) {
            if (p.messageId !in consumed) merged += p.toItem(myUserId)
        }
        return sort(merged)
    }

    fun addLocal(list: List<ChatItem>, message: ChatMessage): List<ChatItem> =
        sort(list + ChatItem.Message(message))

    fun markAck(list: List<ChatItem>, clientMessageId: String, messageId: Long, createdAt: Long): List<ChatItem> =
        sort(
            list.map { item ->
                if (item is ChatItem.Message && item.message.clientMessageId == clientMessageId) {
                    item.copy(
                        message = item.message.copy(
                            status = MessageStatus.Sent,
                            messageId = messageId,
                            createdAt = createdAt,
                            error = null,
                        )
                    )
                } else {
                    item
                }
            }
        )

    fun markFailed(list: List<ChatItem>, clientMessageId: String, error: String): List<ChatItem> =
        list.map { item ->
            if (item is ChatItem.Message && item.message.clientMessageId == clientMessageId) {
                item.copy(message = item.message.copy(status = MessageStatus.Failed, error = error))
            } else {
                item
            }
        }

    fun markPending(list: List<ChatItem>, clientMessageId: String): List<ChatItem> =
        list.map { item ->
            if (item is ChatItem.Message && item.message.clientMessageId == clientMessageId) {
                item.copy(message = item.message.copy(status = MessageStatus.Pending, error = null))
            } else {
                item
            }
        }

    /** 连接断开时：所有待发送消息标记为失败 */
    fun markAllPendingFailed(list: List<ChatItem>, error: String): List<ChatItem> =
        list.map { item ->
            if (item is ChatItem.Message && item.message.status == MessageStatus.Pending) {
                item.copy(message = item.message.copy(status = MessageStatus.Failed, error = error))
            } else {
                item
            }
        }

    fun addSystem(list: List<ChatItem>, id: String, text: String, createdAt: Long): List<ChatItem> {
        if (list.any { it is ChatItem.System && it.id == id }) return list
        return sort(list + ChatItem.System(id, text, createdAt))
    }

    /** 列表中最大的服务器消息 ID（用于断线重连后增量拉取） */
    fun lastServerId(list: List<ChatItem>): Long =
        list.asSequence().filterIsInstance<ChatItem.Message>().mapNotNull { it.message.messageId }.maxOrNull() ?: 0L

    /** 列表中最小的服务器消息 ID（用于向上翻页） */
    fun firstServerId(list: List<ChatItem>): Long? =
        list.asSequence().filterIsInstance<ChatItem.Message>().mapNotNull { it.message.messageId }.minOrNull()

    fun find(list: List<ChatItem>, clientMessageId: String): ChatMessage? =
        list.asSequence().filterIsInstance<ChatItem.Message>().firstOrNull { it.message.clientMessageId == clientMessageId }?.message
}
