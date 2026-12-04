package com.lanchat.app.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [UserEntity::class, ChatRoomEntity::class, RoomMemberEntity::class, MessageEntity::class],
    version = 2,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun userDao(): UserDao
    abstract fun roomDao(): RoomDao
    abstract fun messageDao(): MessageDao

    companion object {
        const val DB_NAME = "lanchat.db"

        /** v1 -> v2：新增图片消息字段；1.0.0 的历史消息不受影响 */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN image_url TEXT")
            }
        }

        /** 主机使用的持久化数据库（保存在应用私有目录，服务器重启后历史消息仍在） */
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, DB_NAME)
                .addMigrations(MIGRATION_1_2)
                .build()

        /** 仅用于测试 */
        fun createInMemory(context: Context): AppDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }
}

/** 版本号（健康检查/通知中使用） */
const val SERVER_VERSION = "1.1.0"

/** 默认公共聊天室名称 */
const val DEFAULT_ROOM_NAME = "公共聊天室"
