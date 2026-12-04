package com.lanchat.app.di

import android.app.Application
import com.lanchat.app.data.SettingsRepository
import com.lanchat.app.database.AppDatabase
import com.lanchat.app.server.AndroidWebAssets
import com.lanchat.app.server.ChatRepository
import com.lanchat.app.server.MediaStore
import com.lanchat.app.server.SessionHub
import com.lanchat.app.server.WebAssets
import java.io.File

/** 手动依赖容器（单 Activity 小型应用无需引入 DI 框架） */
class AppContainer(private val app: Application) {
    val database: AppDatabase by lazy { AppDatabase.create(app) }
    val hub: SessionHub = SessionHub()
    /** 聊天图片保存在应用私有目录，卸载应用时一并清除 */
    val media: MediaStore by lazy { MediaStore(File(app.filesDir, "media")) }
    val repository: ChatRepository by lazy { ChatRepository(database, hub, media) }
    val webAssets: WebAssets by lazy { AndroidWebAssets(app.assets) }
    val settings: SettingsRepository by lazy { SettingsRepository(app) }
}
