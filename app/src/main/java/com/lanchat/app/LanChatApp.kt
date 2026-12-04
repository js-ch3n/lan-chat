package com.lanchat.app

import android.app.Application
import com.lanchat.app.di.AppContainer

class LanChatApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
