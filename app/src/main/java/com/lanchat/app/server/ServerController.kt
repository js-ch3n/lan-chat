package com.lanchat.app.server

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/** 主机服务运行状态 */
sealed interface ServerState {
    data object Stopped : ServerState
    data object Starting : ServerState
    data class Running(val port: Int, val startedAt: Long) : ServerState
    data object Stopping : ServerState
    data class Error(val message: String, val port: Int) : ServerState

    val isBusy: Boolean get() = this is Starting || this is Stopping
}

/** 服务日志条目（主机界面展示） */
data class ServerLogLine(val time: Long, val message: String)

/**
 * 进程级的服务状态中心：前台服务写入状态，界面观察。
 * 同时提供启动/停止服务的入口。
 */
object ServerController {
    private val _state = MutableStateFlow<ServerState>(ServerState.Stopped)
    val state: StateFlow<ServerState> = _state.asStateFlow()

    private val _logs = MutableStateFlow<List<ServerLogLine>>(emptyList())
    val logs: StateFlow<List<ServerLogLine>> = _logs.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 16)
    /** 一次性提示（例如“端口被占用”） */
    val events: SharedFlow<String> = _events.asSharedFlow()

    val isRunning: Boolean get() = _state.value is ServerState.Running

    internal fun update(state: ServerState) {
        _state.value = state
    }

    internal fun log(message: String) {
        val now = System.currentTimeMillis()
        _logs.value = (_logs.value + ServerLogLine(now, message)).takeLast(100)
    }

    fun emitEvent(message: String) {
        _events.tryEmit(message)
    }

    fun start(context: Context, port: Int) {
        val intent = Intent(context, ChatService::class.java)
            .setAction(ChatService.ACTION_START)
            .putExtra(ChatService.EXTRA_PORT, port)
        ContextCompat.startForegroundService(context, intent)
    }

    fun stop(context: Context) {
        val intent = Intent(context, ChatService::class.java).setAction(ChatService.ACTION_STOP)
        try {
            context.startService(intent)
        } catch (_: IllegalStateException) {
            // 应用处于后台时无法 startService：直接停止服务（onDestroy 会负责清理）
            context.stopService(Intent(context, ChatService::class.java))
        }
    }
}
