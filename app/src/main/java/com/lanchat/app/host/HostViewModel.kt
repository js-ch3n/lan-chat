package com.lanchat.app.host

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.lanchat.app.data.SettingsRepository
import com.lanchat.app.di.AppContainer
import com.lanchat.app.model.OnlineUserDto
import com.lanchat.app.network.IpCandidate
import com.lanchat.app.network.NetworkUtils
import com.lanchat.app.server.ChatServerEngine
import com.lanchat.app.server.ServerController
import com.lanchat.app.server.ServerLogLine
import com.lanchat.app.server.ServerState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class HostUiState(
    val serverState: ServerState = ServerState.Stopped,
    val candidates: List<IpCandidate> = emptyList(),
    val selectedIp: String = "",
    val useManualIp: Boolean = false,
    val manualIp: String = "",
    val port: Int = NetworkUtils.DEFAULT_PORT,
    val portInput: String = NetworkUtils.DEFAULT_PORT.toString(),
    val portError: Boolean = false,
    val manualIpError: Boolean = false,
    val onlineUsers: List<OnlineUserDto> = emptyList(),
    val logs: List<ServerLogLine> = emptyList(),
    /** 最终展示给用户的访问地址（可能为空：尚未检测到可用 IP） */
    val accessUrl: String = "",
    val hotspotDetected: Boolean = false,
    val detectedInterface: String = "",
    val error: String? = null,
)

class HostViewModel(
    private val settings: SettingsRepository,
    private val container: AppContainer,
    private val app: Application,
) : ViewModel() {

    private val _ui = MutableStateFlow(HostUiState())
    val ui: StateFlow<HostUiState> = _ui.asStateFlow()

    init {
        viewModelScope.launch {
            val saved = settings.current()
            _ui.update {
                it.copy(
                    port = saved.hostPort,
                    portInput = saved.hostPort.toString(),
                    manualIp = saved.manualIp,
                    useManualIp = saved.useManualIp,
                    selectedIp = saved.selectedIp,
                )
            }
            recomputeUrl()
        }
        viewModelScope.launch {
            ServerController.state.collect { state -> _ui.update { it.copy(serverState = state) } }
        }
        viewModelScope.launch {
            ServerController.logs.collect { logs -> _ui.update { it.copy(logs = logs) } }
        }
        viewModelScope.launch {
            container.hub.online.collect { users -> _ui.update { it.copy(onlineUsers = users) } }
        }
        // 网络可能随时变化（热点开关）：界面存在期间定期刷新 IP
        viewModelScope.launch {
            while (isActive) {
                refreshNetwork()
                delay(NETWORK_REFRESH_MS)
            }
        }
    }

    fun refreshNetwork() {
        val candidates = NetworkUtils.enumerateIpv4Addresses(app)
        _ui.update { state ->
            val selected = state.selectedIp.takeIf { ip -> candidates.any { it.address == ip } }
                ?: candidates.firstOrNull()?.address.orEmpty()
            val hotspot = candidates.firstOrNull { it.likelyHotspot }
            state.copy(
                candidates = candidates,
                selectedIp = selected,
                hotspotDetected = hotspot != null,
                detectedInterface = (hotspot ?: candidates.firstOrNull())?.let { "${it.interfaceName} (${it.address})" }.orEmpty(),
            )
        }
        recomputeUrl()
    }

    fun selectIp(ip: String) {
        _ui.update { it.copy(selectedIp = ip, error = null) }
        recomputeUrl()
        viewModelScope.launch { settings.saveSelectedIp(ip) }
    }

    fun setUseManualIp(use: Boolean) {
        _ui.update { it.copy(useManualIp = use, error = null) }
        recomputeUrl()
        persistIp()
    }

    fun onManualIpChange(value: String) {
        _ui.update { it.copy(manualIp = value.filter { c -> c.isDigit() || c == '.' }.take(15)) }
        recomputeUrl()
        persistIp()
    }

    fun onPortChange(value: String) {
        val filtered = value.filter { it.isDigit() }.take(5)
        val port = filtered.toIntOrNull()
        _ui.update {
            it.copy(portInput = filtered, port = port ?: 0, portError = port == null || !ChatServerEngine.isValidPort(port))
        }
        recomputeUrl()
    }

    fun clearError() = _ui.update { it.copy(error = null) }

    fun start() {
        val state = _ui.value
        if (!ChatServerEngine.isValidPort(state.port)) {
            _ui.update { it.copy(portError = true, error = "端口需在 1024-65535 之间") }
            return
        }
        viewModelScope.launch { settings.saveHostPort(state.port) }
        ServerController.start(app, state.port)
    }

    fun stop() {
        ServerController.stop(app)
    }

    /** 主机以本机身份进入聊天时使用的地址 */
    fun localJoinUrl(): String = NetworkUtils.buildUrl(NetworkUtils.LOOPBACK_IP, _ui.value.port)

    /** 当前应展示给其他设备的 IP（手动优先） */
    private fun effectiveIp(state: HostUiState): String? {
        val ip = if (state.useManualIp) state.manualIp.trim() else state.selectedIp
        return ip.takeIf { NetworkUtils.isValidIpv4(it) }
    }

    private fun recomputeUrl() {
        _ui.update { state ->
            val ip = effectiveIp(state)
            val portValid = ChatServerEngine.isValidPort(state.port)
            state.copy(
                accessUrl = if (ip != null && portValid) NetworkUtils.buildUrl(ip, state.port) else "",
                manualIpError = state.useManualIp && ip == null && state.manualIp.isNotEmpty(),
            )
        }
    }

    private fun persistIp() {
        val state = _ui.value
        viewModelScope.launch { settings.saveIpSelection(state.manualIp, state.useManualIp) }
    }

    companion object {
        const val NETWORK_REFRESH_MS = 3_000L

        fun factory(container: AppContainer, app: Application): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    HostViewModel(container.settings, container, app) as T
            }
    }
}
