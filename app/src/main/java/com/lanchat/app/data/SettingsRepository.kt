package com.lanchat.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.lanchat.app.network.NetworkUtils
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "lanchat_settings")

/** 客户端/主机设置 */
data class AppSettings(
    val serverAddress: String = "",
    val nickname: String = "",
    val hostPort: Int = NetworkUtils.DEFAULT_PORT,
    val manualIp: String = "",
    val selectedIp: String = "",
    val useManualIp: Boolean = false,
)

class SettingsRepository(private val context: Context) {
    private object Keys {
        val SERVER_ADDRESS = stringPreferencesKey("server_address")
        val NICKNAME = stringPreferencesKey("nickname")
        val HOST_PORT = intPreferencesKey("host_port")
        val MANUAL_IP = stringPreferencesKey("manual_ip")
        val SELECTED_IP = stringPreferencesKey("selected_ip")
        val USE_MANUAL_IP = booleanPreferencesKey("use_manual_ip")
    }

    val settings: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        AppSettings(
            serverAddress = prefs[Keys.SERVER_ADDRESS] ?: "",
            nickname = prefs[Keys.NICKNAME] ?: "",
            hostPort = prefs[Keys.HOST_PORT] ?: NetworkUtils.DEFAULT_PORT,
            manualIp = prefs[Keys.MANUAL_IP] ?: "",
            selectedIp = prefs[Keys.SELECTED_IP] ?: "",
            useManualIp = prefs[Keys.USE_MANUAL_IP] ?: false,
        )
    }

    suspend fun current(): AppSettings = settings.first()

    suspend fun saveClient(serverAddress: String, nickname: String) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.SERVER_ADDRESS] = serverAddress
            prefs[Keys.NICKNAME] = nickname
        }
    }

    suspend fun saveHostPort(port: Int) {
        context.settingsDataStore.edit { prefs -> prefs[Keys.HOST_PORT] = port }
    }

    suspend fun saveIpSelection(manualIp: String, useManualIp: Boolean) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.MANUAL_IP] = manualIp
            prefs[Keys.USE_MANUAL_IP] = useManualIp
        }
    }

    suspend fun saveSelectedIp(ip: String) {
        context.settingsDataStore.edit { prefs -> prefs[Keys.SELECTED_IP] = ip }
    }
}
