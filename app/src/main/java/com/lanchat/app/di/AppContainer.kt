package com.lanchat.app.di

import android.app.Application
import com.lanchat.app.data.SettingsRepository
import com.lanchat.app.database.AppDatabase
import com.lanchat.app.server.AndroidWebAssets
import com.lanchat.app.server.ChatRepository
import com.lanchat.app.server.SessionHub
import com.lanchat.app.server.WebAssets

/** 手动依赖容器（单 Activity 小型应用无需引入 DI 框架） */
class AppContainer(private val app: Application) {
    val database: AppDatabase by lazy { AppDatabase.create(app) }
    val hub: SessionHub = SessionHub()
    val repository: ChatRepository by lazy { ChatRepository(database, hub) }
    val webAssets: WebAssets by lazy { AndroidWebAssets(app.assets) }
    val settings: SettingsRepository by lazy { SettingsRepository(app) }
}
