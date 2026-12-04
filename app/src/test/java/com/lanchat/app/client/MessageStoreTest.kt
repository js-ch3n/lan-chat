package com.lanchat.app.client

import com.lanchat.app.model.MessagePayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageStoreTest {

    private fun msg(id: Long, cid: String? = null, sender: Long = 2, at: Long = id) = MessagePayload(
        messageId = id, roomId = 1, senderId = sender, senderName = "other", content = "m$id", createdAt = at, clientMessageId = cid,
    )

    private fun local(cid: String, seq: Long, status: MessageStatus = MessageStatus.Pending) = ChatMessage(
        clientMessageId = cid, roomId = 1, senderId = 1, senderName = "me", content = "c-$cid", createdAt = 0,
        mine = true, status = status, localSeq = seq,
    )

    @Test
    fun `merge dedups by id and marks own messages`() {
        var list = MessageStore.merge(emptyList(), listOf(msg(1), msg(2)), myUserId = 1)
        assertEquals(2, list.size)
        list = MessageStore.merge(list, listOf(msg(2), msg(3)), myUserId = 1)
        assertEquals(3, list.size)
        assertEquals(listOf(1L, 2L, 3L), list.map { (it as ChatItem.Message).message.messageId })
        assertTrue(list.all { !(it as ChatItem.Message).message.mine })
    }

    @Test
    fun `pending message is replaced by server copy with same clientMessageId`() {
        var list = MessageStore.addLocal(emptyList(), local("abc", 1))
        assertEquals(MessageStatus.Pending, (list[0] as ChatItem.Message).message.status)
        list = MessageStore.merge(list, listOf(msg(10, cid = "abc", sender = 1)), myUserId = 1)
        assertEquals(1, list.size)
        val m = (list[0] as ChatItem.Message).message
        assertEquals(10L, m.messageId)
        assertEquals(MessageStatus.Sent, m.status)
        assertTrue(m.mine)
    }

    @Test
    fun `ack promotes pending and failed can be retried`() {
        var list = MessageStore.addLocal(emptyList(), local("abc", 1))
        list = MessageStore.markFailed(list, "abc", "连接已断开")
        assertEquals(MessageStatus.Failed, (list[0] as ChatItem.Message).message.status)
        list = MessageStore.markPending(list, "abc")
        list = MessageStore.markAck(list, "abc", messageId = 5, createdAt = 100)
        val m = (list[0] as ChatItem.Message).message
        assertEquals(5L, m.messageId)
        assertEquals(MessageStatus.Sent, m.status)
        assertNull(m.error)
    }

    @Test
    fun `unsent messages stay at the end regardless of server history`() {
        var list = MessageStore.addLocal(emptyList(), local("abc", 1))
        list = MessageStore.merge(list, listOf(msg(1), msg(2)), myUserId = 1)
        assertEquals("abc", (list.last() as ChatItem.Message).message.clientMessageId)
        list = MessageStore.markAllPendingFailed(list, "offline")
        assertEquals(MessageStatus.Failed, (list.last() as ChatItem.Message).message.status)
    }

    @Test
    fun `system messages are deduped and sorted by time`() {
        var list = MessageStore.addSystem(emptyList(), "join-2", "B joined", createdAt = 5)
        list = MessageStore.addSystem(list, "join-2", "B joined", createdAt = 5)
        list = MessageStore.merge(list, listOf(msg(1, at = 5)), myUserId = 1)
        assertEquals(2, list.size)
        // 同一秒内：消息在前，系统消息在后
        assertTrue(list[0] is ChatItem.Message)
        assertTrue(list[1] is ChatItem.System)
        list = MessageStore.addSystem(list, "join-3", "C joined", createdAt = 9)
        assertEquals("join-3", (list.last() as ChatItem.System).id)
    }

    @Test
    fun `last and first server ids`() {
        var list = MessageStore.merge(emptyList(), listOf(msg(3), msg(7)), myUserId = 1)
        list = MessageStore.addLocal(list, local("abc", 1))
        assertEquals(7L, MessageStore.lastServerId(list))
        assertEquals(3L, MessageStore.firstServerId(list))
        assertEquals(0L, MessageStore.lastServerId(emptyList()))
        assertNull(MessageStore.firstServerId(emptyList<ChatItem>()))
        assertEquals("abc", MessageStore.find(list, "abc")?.clientMessageId)
        assertNull(MessageStore.find(list, "nope"))
    }

    @Test
    fun `keys are unique`() {
        var list = MessageStore.merge(emptyList(), listOf(msg(1), msg(2)), myUserId = 1)
        list = MessageStore.addLocal(list, local("abc", 1))
        list = MessageStore.addSystem(list, "join-2", "x", 1)
        val keys = list.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
    }
}
