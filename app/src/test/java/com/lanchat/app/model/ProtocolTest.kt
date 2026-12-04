package com.lanchat.app.model

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {

    @Test
    fun `message send envelope matches spec`() {
        val text = Protocol.encodePayload(
            WsType.MESSAGE_SEND,
            MessageSendPayload(clientMessageId = "uuid", roomId = 1, content = "Hello everyone!"),
        )
        val tree = Json.parseToJsonElement(text).jsonObject
        assertEquals("message.send", tree["type"]!!.jsonPrimitive.content)
        val payload = tree["payload"]!!.jsonObject
        assertEquals("uuid", payload["clientMessageId"]!!.jsonPrimitive.content)
        assertEquals("1", payload["roomId"]!!.jsonPrimitive.content)
        assertEquals("Hello everyone!", payload["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun `message new sample from spec decodes`() {
        val sample = """
            {"type":"message.new","payload":{"messageId":1001,"roomId":1,"senderId":1,"senderName":"Jason","content":"Hello everyone!","createdAt":1796300000}}
        """.trimIndent()
        val envelope = Protocol.decode(sample)
        assertNotNull(envelope)
        assertEquals(WsType.MESSAGE_NEW, envelope!!.type)
        val payload = Protocol.payload<MessagePayload>(envelope)!!
        assertEquals(1001L, payload.messageId)
        assertEquals(1L, payload.roomId)
        assertEquals(1L, payload.senderId)
        assertEquals("Jason", payload.senderName)
        assertEquals("Hello everyone!", payload.content)
        assertEquals(1796300000L, payload.createdAt)
        assertNull(payload.clientMessageId)
    }

    @Test
    fun `session response uses snake_case user_id`() {
        val res = Protocol.json.decodeFromString<SessionResponse>("""{"token":"random-session-token","user_id":1,"nickname":"Jason"}""")
        assertEquals("random-session-token", res.token)
        assertEquals(1L, res.userId)
        assertEquals("Jason", res.nickname)
        val encoded = Protocol.json.encodeToString(SessionRequest("Amy"))
        assertEquals("""{"nickname":"Amy"}""", encoded)
    }

    @Test
    fun `unknown types and fields are tolerated`() {
        val envelope = Protocol.decode("""{"type":"future.type","payload":{"x":1},"extra":true}""")
        assertNotNull(envelope)
        assertEquals("future.type", envelope!!.type)
        val pong = Protocol.decode("""{"type":"pong"}""")
        assertNotNull(pong)
        assertNull(pong!!.payload)
        val ping = Protocol.decode("""{"type":"ping","payload":{"unknown":5}}""")
        assertEquals(PingPayload(), Protocol.payload<PingPayload>(ping!!))
    }

    @Test
    fun `invalid json returns null`() {
        assertNull(Protocol.decode("not json"))
        assertNull(Protocol.decode(""))
        assertNull(Protocol.decode("[]"))
    }

    @Test
    fun `payload with wrong shape decodes to null`() {
        val text = Protocol.encodePayload(WsType.MESSAGE_SEND, PingPayload(1))
        val envelope = Protocol.decode(text)!!
        assertNull(Protocol.payload<MessageSendPayload>(envelope))
    }

    @Test
    fun `error envelope shape`() {
        val env = Protocol.error(ErrorCode.UNAUTHORIZED, "bad token")
        assertEquals(WsType.ERROR, env.type)
        val payload = Protocol.payload<ErrorPayload>(env)!!
        assertEquals("UNAUTHORIZED", payload.code)
        assertEquals("bad token", payload.error)
        val text = Protocol.encodeEnvelope(env)
        assertTrue(text.startsWith("""{"type":"error","payload":{"code":"UNAUTHORIZED","error":"bad token"}}"""))
    }

    @Test
    fun `ws user payload round trip`() {
        val text = Protocol.encodePayload(WsType.PRESENCE_ONLINE, WsUser(7, "Bob"))
        println("PRESENCE RAW: " + text)
        val envelope = Protocol.decode(text)!!
        val decoded = Protocol.payload<WsUser>(envelope)
        println("PRESENCE DECODED: " + decoded)
        assertEquals(WsUser(7, "Bob"), decoded)
    }

    @Test
    fun `presence update payload round trip`() {
        val text = Protocol.encodePayload(WsType.PRESENCE_UPDATE, PresenceUpdatePayload(1, listOf(WsUser(7, "Bob"), WsUser(8, "Alice"))))
        println("UPDATE RAW: " + text)
        val envelope = Protocol.decode(text)!!
        assertEquals(PresenceUpdatePayload(1, listOf(WsUser(7, "Bob"), WsUser(8, "Alice"))), Protocol.payload<PresenceUpdatePayload>(envelope))
    }

    @Test
    fun `all ws type constants`() {
        val types = listOf(
            WsType.MESSAGE_SEND, WsType.ROOM_JOIN, WsType.PING, WsType.MESSAGE_NEW, WsType.MESSAGE_ACK,
            WsType.MESSAGE_ERROR, WsType.PRESENCE_ONLINE, WsType.PRESENCE_OFFLINE, WsType.PRESENCE_UPDATE,
            WsType.ROOM_JOINED, WsType.PONG, WsType.ERROR,
        )
        assertEquals(types.size, types.toSet().size)
        assertEquals("presence.online", WsType.PRESENCE_ONLINE)
        assertEquals("presence.offline", WsType.PRESENCE_OFFLINE)
        assertEquals("presence.update", WsType.PRESENCE_UPDATE)
        assertEquals("message.ack", WsType.MESSAGE_ACK)
        assertEquals("message.error", WsType.MESSAGE_ERROR)
    }
}
