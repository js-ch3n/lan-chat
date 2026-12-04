package com.lanchat.app.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** 用户（同一个昵称复用同一行；token 在每次创建会话时刷新） */
@Entity(
    tableName = "users",
    indices = [
        Index(value = ["nickname"], unique = true),
        Index(value = ["token"], unique = true),
    ],
)
data class UserEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val nickname: String,
    val token: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/** 聊天室 */
@Entity(
    tableName = "chat_rooms",
    indices = [Index(value = ["name"], unique = true)],
)
data class ChatRoomEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
)

/** 聊天室成员 */
@Entity(
    tableName = "room_members",
    primaryKeys = ["room_id", "user_id"],
    indices = [Index(value = ["user_id"])],
    foreignKeys = [
        ForeignKey(
            entity = ChatRoomEntity::class,
            parentColumns = ["id"],
            childColumns = ["room_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = UserEntity::class,
            parentColumns = ["id"],
            childColumns = ["user_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class RoomMemberEntity(
    @ColumnInfo(name = "room_id") val roomId: Long,
    @ColumnInfo(name = "user_id") val userId: Long,
    @ColumnInfo(name = "joined_at") val joinedAt: Long,
)

/** 消息；(room_id, client_message_id) 唯一，用于断线重连后的幂等去重 */
@Entity(
    tableName = "messages",
    indices = [
        Index(value = ["room_id", "id"]),
        Index(value = ["room_id", "client_message_id"], unique = true),
    ],
    foreignKeys = [
        ForeignKey(
            entity = ChatRoomEntity::class,
            parentColumns = ["id"],
            childColumns = ["room_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "client_message_id") val clientMessageId: String,
    @ColumnInfo(name = "room_id") val roomId: Long,
    @ColumnInfo(name = "sender_id") val senderId: Long,
    val content: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    /** 图片消息的图片地址（/media/<id>.<ext>），文本消息为 null */
    @ColumnInfo(name = "image_url") val imageUrl: String? = null,
)
