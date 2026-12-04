package com.lanchat.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ValidationTest {

    @Test
    fun `nickname is trimmed and bounded`() {
        assertEquals("Jason", Validation.validateNickname("  Jason "))
        assertNull(Validation.validateNickname(""))
        assertNull(Validation.validateNickname("   "))
        assertNull(Validation.validateNickname(null))
        assertNull(Validation.validateNickname("a".repeat(21)))
        assertNotNull(Validation.validateNickname("a".repeat(20)))
        assertNull(Validation.validateNickname("bad\u0007nick"))
        assertEquals("小明", Validation.validateNickname("小明"))
    }

    @Test
    fun `content validation`() {
        assertEquals("hi", Validation.validateContent("hi"))
        assertEquals("  spaced  ", Validation.validateContent("  spaced  "))
        assertNull(Validation.validateContent(""))
        assertNull(Validation.validateContent("   "))
        assertNull(Validation.validateContent(null))
        assertNull(Validation.validateContent("a".repeat(2001)))
        assertNotNull(Validation.validateContent("a".repeat(2000)))
        assertNull(Validation.validateContent("null\u0000"))
        assertEquals(ErrorCode.CONTENT_TOO_LONG to "消息内容不能超过 2000 个字符", Validation.contentError("a".repeat(2001)))
        assertNull(Validation.contentError("ok"))
        assertNotNull(Validation.contentError(" "))
    }

    @Test
    fun `room name validation`() {
        assertEquals("公共聊天室", Validation.validateRoomName(" 公共聊天室 "))
        assertNull(Validation.validateRoomName(""))
        assertNull(Validation.validateRoomName("a".repeat(31)))
    }

    @Test
    fun `client message id`() {
        assertTrue(Validation.isValidClientMessageId("3f2b1c0e-1111-2222-3333-444455556666"))
        assertTrue(Validation.isValidClientMessageId("c-abc_DEF.1"))
        assertFalse(Validation.isValidClientMessageId(""))
        assertFalse(Validation.isValidClientMessageId(null))
        assertFalse(Validation.isValidClientMessageId("a".repeat(65)))
        assertFalse(Validation.isValidClientMessageId("has space"))
        assertFalse(Validation.isValidClientMessageId("<script>"))
    }

    @Test
    fun `token shape`() {
        assertTrue(Validation.isValidTokenShape("a".repeat(64)))
        assertFalse(Validation.isValidTokenShape("a".repeat(63)))
        assertFalse(Validation.isValidTokenShape("A".repeat(64)))
        assertFalse(Validation.isValidTokenShape(null))
    }
}
