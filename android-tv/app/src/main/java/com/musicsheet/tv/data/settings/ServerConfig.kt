package com.musicsheet.tv.data.settings

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

// 服务器地址配置(DataStore 持久化,替代 localStorage)
// 连接 Web 版 Node 服务器的地址,如 http://192.168.1.100:4173

private val Context.serverConfigDataStore by preferencesDataStore(name = "server_config")

object ServerConfig {
    private val KEY_BASE_URL = stringPreferencesKey("base_url")
    // 默认地址:真机用局域网 IP(模拟器调试时可用 adb reverse tcp:4173 tcp:4173 + 127.0.0.1)。
    const val DEFAULT_BASE_URL = "http://192.168.31.171:4173"

    fun baseUrlFlow(context: Context): Flow<String> =
        context.serverConfigDataStore.data.map { it[KEY_BASE_URL] ?: DEFAULT_BASE_URL }

    suspend fun setBaseUrl(context: Context, url: String) {
        context.serverConfigDataStore.edit { it[KEY_BASE_URL] = url }
    }
}

// 练琴设置(替代 Web 的 localStorage practiceSettings + 每曲 BPM/AB)
private val Context.practiceSettingsDataStore by preferencesDataStore(name = "practice_settings")

object PracticeSettings {
    private val KEY_JSON = stringPreferencesKey("settings_json")

    fun settingsFlow(context: Context): Flow<String> =
        context.practiceSettingsDataStore.data.map { it[KEY_JSON] ?: "" }

    suspend fun save(context: Context, json: String) {
        context.practiceSettingsDataStore.edit { it[KEY_JSON] = json }
    }
}
