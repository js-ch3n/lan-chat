package com.lanchat.app.model

/**
 * 服务端输入校验（纯函数，便于单元测试）。返回规范化后的值，非法时返回 null。
 */
object Validation {
    const val NICKNAME_MAX = 20
    const val CONTENT_MAX = 2000
    const val ROOM_NAME_MAX = 30
    const val CLIENT_ID_MAX = 64
    const val TOKEN_LENGTH = 64

    /** 昵称：去除首尾空白后 1..20 个字符，不允许控制字符 */
    fun validateNickname(raw: String?): String? {
        val v = raw?.trim() ?: return null
        if (v.isEmpty() || v.length > NICKNAME_MAX) return null
        if (v.any { it.isISOControl() }) return null
        return v
    }

    /** 消息内容：非空白，长度不超过 2000，不允许 NUL 字符（保留内部换行） */
    fun validateContent(raw: String?): String? {
        if (raw == null) return null
        if (raw.isBlank()) return null
        if (raw.length > CONTENT_MAX) return null
        if (raw.indexOf('\u0000') >= 0) return null
        return raw
    }

    fun contentError(raw: String?): Pair<String, String>? {
        if (raw == null || raw.isBlank()) return ErrorCode.INVALID_CONTENT to "消息内容不能为空"
        if (raw.length > CONTENT_MAX) return ErrorCode.CONTENT_TOO_LONG to "消息内容不能超过 $CONTENT_MAX 个字符"
        if (raw.indexOf('\u0000') >= 0) return ErrorCode.INVALID_CONTENT to "消息内容包含非法字符"
        return null
    }

    /** 聊天室名称：去除首尾空白后 1..30 个字符 */
    fun validateRoomName(raw: String?): String? {
        val v = raw?.trim() ?: return null
        if (v.isEmpty() || v.length > ROOM_NAME_MAX) return null
        if (v.any { it.isISOControl() }) return null
        return v
    }

    /** 客户端消息 ID：1..64 个可打印 ASCII 字符（字母、数字、-、_、.） */
    fun isValidClientMessageId(id: String?): Boolean {
        if (id == null || id.isEmpty() || id.length > CLIENT_ID_MAX) return false
        return id.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' || it == '.' }
    }

    /** 会话 Token：64 位十六进制 */
    fun isValidTokenShape(token: String?): Boolean {
        if (token == null || token.length != TOKEN_LENGTH) return false
        return token.all { it in '0'..'9' || it in 'a'..'f' }
    }
}
