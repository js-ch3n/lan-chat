package com.lanchat.app.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

@Dao
interface UserDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(user: UserEntity): Long

    @Query("SELECT * FROM users WHERE nickname = :nickname LIMIT 1")
    suspend fun findByNickname(nickname: String): UserEntity?

    @Query("SELECT * FROM users WHERE token = :token LIMIT 1")
    suspend fun findByToken(token: String): UserEntity?

    @Query("UPDATE users SET token = :token WHERE id = :id")
    suspend fun updateToken(id: Long, token: String)

    @Query("SELECT * FROM users WHERE id IN (:ids)")
    suspend fun findByIds(ids: List<Long>): List<UserEntity>

    @Query("SELECT COUNT(*) FROM users")
    suspend fun count(): Int
}

@Dao
interface RoomDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(room: ChatRoomEntity): Long

    @Query("SELECT * FROM chat_rooms WHERE id = :id LIMIT 1")
    suspend fun findById(id: Long): ChatRoomEntity?

    @Query("SELECT * FROM chat_rooms ORDER BY id ASC")
    suspend fun findAll(): List<ChatRoomEntity>

    @Query("SELECT * FROM chat_rooms WHERE name = :name LIMIT 1")
    suspend fun findByName(name: String): ChatRoomEntity?

    @Query("SELECT COUNT(*) FROM room_members WHERE room_id = :roomId")
    suspend fun countMembers(roomId: Long): Int

    @Query("SELECT COUNT(*) FROM messages WHERE room_id = :roomId")
    suspend fun countMessages(roomId: Long): Int

    @Query("SELECT MAX(id) FROM messages WHERE room_id = :roomId")
    suspend fun lastMessageId(roomId: Long): Long?

    @Query("SELECT created_at FROM messages WHERE room_id = :roomId ORDER BY id DESC LIMIT 1")
    suspend fun lastMessageAt(roomId: Long): Long?

    @Query("SELECT * FROM room_members WHERE room_id = :roomId AND user_id = :userId LIMIT 1")
    suspend fun findMembership(roomId: Long, userId: Long): RoomMemberEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMembership(member: RoomMemberEntity)

    @Query("SELECT user_id FROM room_members WHERE room_id = :roomId")
    suspend fun memberIds(roomId: Long): List<Long>

    @Query(
        """
        SELECT u.id AS userId, u.nickname AS nickname, m.joined_at AS joinedAt
        FROM room_members m INNER JOIN users u ON u.id = m.user_id
        WHERE m.room_id = :roomId
        ORDER BY m.joined_at ASC
        """
    )
    suspend fun membersOf(roomId: Long): List<MemberRow>
}

data class MemberRow(
    val userId: Long,
    val nickname: String,
    val joinedAt: Long,
)

/** 消息查询结果（带发送者昵称） */
data class MessageRow(
    val messageId: Long,
    val clientMessageId: String,
    val roomId: Long,
    val senderId: Long,
    val senderName: String,
    val content: String,
    val createdAt: Long,
    val imageUrl: String? = null,
)

private const val MESSAGE_SELECT = """
    SELECT m.id AS messageId, m.client_message_id AS clientMessageId, m.room_id AS roomId,
           m.sender_id AS senderId, u.nickname AS senderName, m.content AS content, m.created_at AS createdAt,
           m.image_url AS imageUrl
    FROM messages m INNER JOIN users u ON u.id = m.sender_id
"""

@Dao
interface MessageDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(message: MessageEntity): Long

    @Query("SELECT * FROM messages WHERE room_id = :roomId AND client_message_id = :clientMessageId LIMIT 1")
    suspend fun findByClientMessageId(roomId: Long, clientMessageId: String): MessageEntity?

    @Query("$MESSAGE_SELECT WHERE m.id = :id LIMIT 1")
    suspend fun findRowById(id: Long): MessageRow?

    @Query("$MESSAGE_SELECT WHERE m.room_id = :roomId AND m.client_message_id = :clientMessageId LIMIT 1")
    suspend fun findRowByClientMessageId(roomId: Long, clientMessageId: String): MessageRow?

    @Query("$MESSAGE_SELECT WHERE m.room_id = :roomId AND m.id > :afterId ORDER BY m.id ASC LIMIT :limit")
    suspend fun after(roomId: Long, afterId: Long, limit: Int): List<MessageRow>

    @Query("$MESSAGE_SELECT WHERE m.room_id = :roomId AND m.id < :beforeId ORDER BY m.id DESC LIMIT :limit")
    suspend fun before(roomId: Long, beforeId: Long, limit: Int): List<MessageRow>

    @Query("$MESSAGE_SELECT WHERE m.room_id = :roomId ORDER BY m.id DESC LIMIT :limit")
    suspend fun latest(roomId: Long, limit: Int): List<MessageRow>

    @Query("SELECT COUNT(*) FROM messages WHERE room_id = :roomId")
    suspend fun count(roomId: Long): Int

    /**
     * 幂等插入：若 (room_id, client_message_id) 已存在则返回 (已存在行, false)，否则返回 (新行, true)。
     */
    @Transaction
    suspend fun insertAndLoad(message: MessageEntity): Pair<MessageRow?, Boolean> {
        val id = insert(message)
        return if (id == -1L) {
            findRowByClientMessageId(message.roomId, message.clientMessageId) to false
        } else {
            findRowById(id) to true
        }
    }
}
