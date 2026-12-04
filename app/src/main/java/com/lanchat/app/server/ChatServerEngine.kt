package com.lanchat.app.server

import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * 内嵌服务器的创建与端口检查。监听 0.0.0.0（所有 IPv4 接口），热点客户端才能访问。
 */
object ChatServerEngine {
    const val BIND_HOST = "0.0.0.0"
    const val DEFAULT_PORT = 8080
    const val MIN_PORT = 1024
    const val MAX_PORT = 65535

    /** 端口是否可以在 0.0.0.0 上绑定（用于提前发现端口占用） */
    fun isPortAvailable(port: Int): Boolean = if (!isValidPort(port)) false else try {
        ServerSocket().use { socket ->
            socket.reuseAddress = false
            socket.bind(InetSocketAddress(BIND_HOST, port), 1)
            true
        }
    } catch (_: java.io.IOException) {
        false
    }

    fun isValidPort(port: Int): Boolean = port in MIN_PORT..MAX_PORT

    fun create(
        port: Int,
        repository: ChatRepository,
        assets: WebAssets,
        media: MediaStore? = null,
        log: (String) -> Unit = {},
    ): EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration> =
        embeddedServer(CIO, host = BIND_HOST, port = port) {
            ChatServer(repository = repository, assets = assets, media = media, log = log).install(this)
        }
}
