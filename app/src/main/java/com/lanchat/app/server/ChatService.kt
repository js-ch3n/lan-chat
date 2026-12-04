package com.lanchat.app.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.lanchat.app.LanChatApp
import com.lanchat.app.MainActivity
import com.lanchat.app.R
import com.lanchat.app.network.NetworkUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import io.ktor.server.engine.EmbeddedServer
import java.net.BindException
import java.util.concurrent.atomic.AtomicReference

/**
 * 主机前台服务：维持内嵌 Ktor 服务器在后台运行（specialUse 类型），
 * 持有 PARTIAL_WAKE_LOCK 以便熄屏后尽量保持运行。
 */
class ChatService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var server: EmbeddedServer<*, *>? = null
    private var serverJob: Job? = null
    private var notificationJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val startedAt = System.currentTimeMillis()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val port = intent.getIntExtra(EXTRA_PORT, ChatServerEngine.DEFAULT_PORT)
                goForeground(port, 0)
                if (server != null || ServerController.state.value is ServerState.Starting) {
                    return START_NOT_STICKY
                }
                acquireWakeLock()
                startServer(port)
            }

            ACTION_STOP -> {
                stopServerAsync()
            }
        }
        return START_NOT_STICKY
    }

    private fun startServer(port: Int) {
        val app = application as LanChatApp
        val container = app.container
        ServerController.update(ServerState.Starting)
        ServerController.log("正在启动服务器 0.0.0.0:$port")
        serverJob = scope.launch {
            val repository = container.repository
            val bound = AtomicReference<Throwable?>(null)
            var engine: EmbeddedServer<*, *>? = null
            try {
                if (!ChatServerEngine.isValidPort(port)) {
                    throw IllegalStateException("端口无效：$port（需在 ${ChatServerEngine.MIN_PORT}-${ChatServerEngine.MAX_PORT} 之间）")
                }
                if (!ChatServerEngine.isPortAvailable(port)) {
                    throw PortInUseException(port)
                }
                repository.ensureDefaultRoom()
                engine = ChatServerEngine.create(port, repository, container.webAssets, container.media) { line ->
                    ServerController.log(line)
                }
                server = engine
                val engineRef = engine
                // start(wait = true) 在独立线程阻塞运行；若绑定失败会抛出异常
                val thread = Thread({
                    try {
                        engineRef.start(wait = true)
                    } catch (t: Throwable) {
                        bound.set(t)
                    }
                }, "lanchat-server")
                thread.isDaemon = true
                thread.start()

                // 等待端口真正被占用（绑定成功）
                val ready = withTimeoutOrNull(START_TIMEOUT_MS) {
                    while (isActive && ChatServerEngine.isPortAvailable(port)) delay(50)
                } != null
                val failure = bound.get()
                if (!ready || failure != null) {
                    throw failure ?: IllegalStateException("服务器启动超时")
                }
                ServerController.update(ServerState.Running(port, System.currentTimeMillis()))
                ServerController.log("服务器已启动：http://${NetworkUtils.BIND_ALL}:$port")
                observeOnlineForNotification(port)
            } catch (t: Throwable) {
                val message = when (t) {
                    is PortInUseException -> getString(R.string.host_error_port_in_use, port)
                    is BindException -> getString(R.string.host_error_port_in_use, port)
                    else -> getString(R.string.host_error_generic, t.message ?: t::class.java.simpleName)
                }
                ServerController.log("启动失败：$message")
                ServerController.update(ServerState.Error(message, port))
                ServerController.emitEvent(message)
                engine?.let { stopEngine(it) }
                server = null
                stopForegroundCompat()
                stopSelf()
            }
        }
    }

    private fun observeOnlineForNotification(port: Int) {
        notificationJob?.cancel()
        notificationJob = scope.launch {
            (application as LanChatApp).container.hub.online.collectLatest { users ->
                goForeground(port, users.size)
            }
        }
    }

    private fun stopServerAsync() {
        if (ServerController.state.value is ServerState.Stopping) return
        ServerController.update(ServerState.Stopping)
        scope.launch {
            stopServer()
            stopSelf()
        }
    }

    private suspend fun stopServer() {
        notificationJob?.cancel()
        notificationJob = null
        val app = application as? LanChatApp
        val hub = app?.container?.hub
        hub?.let { it.closeAll() }
        server?.let { stopEngine(it) }
        server = null
        serverJob?.cancel()
        serverJob = null
        releaseWakeLock()
        stopForegroundCompat()
        ServerController.update(ServerState.Stopped)
        ServerController.log("服务器已停止")
    }

    private fun stopEngine(engine: EmbeddedServer<*, *>) {
        try {
            engine.stop(STOP_GRACE_MS, STOP_TIMEOUT_MS)
        } catch (t: Throwable) {
            ServerController.log("停止服务器时出错：${t.message}")
        }
    }

    override fun onDestroy() {
        if (server != null) {
            runBlocking { stopServer() }
        }
        scope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 用户从最近任务划掉 App 时保持服务运行（由通知栏的“停止服务”来停止）
        super.onTaskRemoved(rootIntent)
    }

    // ---------- 前台通知 ----------

    private fun goForeground(port: Int, onlineCount: Int) {
        val notification = buildNotification(port, onlineCount)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun buildNotification(port: Int, onlineCount: Int): Notification {
        val ip = NetworkUtils.enumerateIpv4Addresses(this).firstOrNull()?.address ?: NetworkUtils.LOOPBACK_IP
        val accessUrl = NetworkUtils.buildUrl(ip, port)
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_HOST, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ChatService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_lanchat)
            .setContentTitle(getString(R.string.host_notification_title))
            .setContentText(getString(R.string.host_notification_text, accessUrl, onlineCount))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, getString(R.string.host_notification_stop), stopIntent)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.host_notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.host_notification_channel)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    // ---------- WakeLock ----------

    private fun acquireWakeLock() {
        if (wakeLock != null) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LanChat::server")
        lock.setReferenceCounted(false)
        lock.acquire(WAKE_LOCK_MAX_MS)
        wakeLock = lock
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    class PortInUseException(port: Int) : Exception("port $port in use")

    companion object {
        const val ACTION_START = "com.lanchat.app.action.START_SERVER"
        const val ACTION_STOP = "com.lanchat.app.action.STOP_SERVER"
        const val EXTRA_PORT = "port"
        const val CHANNEL_ID = "chat_server"
        const val NOTIFICATION_ID = 1001
        private const val START_TIMEOUT_MS = 8_000L
        private const val STOP_GRACE_MS = 300L
        private const val STOP_TIMEOUT_MS = 1_500L
        private const val WAKE_LOCK_MAX_MS = 6 * 60 * 60 * 1000L
    }
}
