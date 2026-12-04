package com.lanchat.app.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [UserEntity::class, ChatRoomEntity::class, RoomMemberEntity::class, MessageEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun userDao(): UserDao
    abstract fun roomDao(): RoomDao
    abstract fun messageDao(): MessageDao

    companion object {
        const val DB_NAME = "lanchat.db"

        /** 主机使用的持久化数据库（保存在应用私有目录，服务器重启后历史消息仍在） */
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, DB_NAME)
                .build()

        /** 仅用于测试 */
        fun createInMemory(context: Context): AppDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }
}

/** 版本号（健康检查/通知中使用） */
const val SERVER_VERSION = "1.0.0"

/** 默认公共聊天室名称 */
const val DEFAULT_ROOM_NAME = "公共聊天室"
