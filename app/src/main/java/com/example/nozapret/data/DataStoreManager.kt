package com.example.nozapret.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.concurrent.ConcurrentHashMap

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

class DataStoreManager(context: Context) {
    private val dataStore = context.dataStore

    companion object {
        private val inMemoryCache = ConcurrentHashMap<Preferences.Key<*>, Any>()

        val SELECTED_STRATEGY = stringPreferencesKey("selected_strategy")
        val CUSTOM_ARGS = stringPreferencesKey("custom_args")
        val DNS_SERVER = stringPreferencesKey("dns_server")
        val ALLOWED_APPS = stringSetPreferencesKey("allowed_apps")
        val PROXY_HOST = stringPreferencesKey("proxy_host")
        val PROXY_PORT = stringPreferencesKey("proxy_port")
        val EXCLUDE_SELF = booleanPreferencesKey("exclude_self")
        val CUSTOM_HOST_LIST = stringPreferencesKey("custom_host_list")
        val SELECTED_PRESETS = stringSetPreferencesKey("selected_presets")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val SELECTED_LANGUAGE = stringPreferencesKey("selected_language")
        val CUSTOM_PRIMARY_COLOR = intPreferencesKey("custom_primary_color")
        val CUSTOM_THEME_BASE = stringPreferencesKey("custom_theme_base")
        val PINNED_STRATEGIES = stringSetPreferencesKey("pinned_strategies")
        val AUTO_CONNECT = booleanPreferencesKey("auto_connect")
        val ENABLE_IPV6 = booleanPreferencesKey("enable_ipv6")
        val ENABLE_QUIC = booleanPreferencesKey("enable_quic")
        val ENABLE_YOUTUBE_WS = booleanPreferencesKey("enable_youtube_ws")
        val LAST_UPDATE_CHECK_TIME = longPreferencesKey("last_update_check_time")
        val RUN_MODE = stringPreferencesKey("run_mode") // VPN or Proxy
        val PRESET_OVERRIDES = stringPreferencesKey("preset_overrides") // JSON object map
        val FAKE_SNI_POOL = stringSetPreferencesKey("fake_sni_pool")
        val STRATEGY_FAKE_SNI_MAP = stringPreferencesKey("strategy_fake_sni_map")
        val GLOBAL_FAKE_SNI = stringPreferencesKey("global_fake_sni")
        val USE_PER_STRATEGY_FAKE_SNI = booleanPreferencesKey("use_per_strategy_fake_sni")
        val STRATEGY_TEST_RESULTS = stringPreferencesKey("strategy_test_results")
        val CUSTOM_STRATEGIES_JSON = stringPreferencesKey("custom_strategies_json")
    }

    suspend fun <T> saveSetting(key: Preferences.Key<T>, value: T) {
        if (value == null) {
            inMemoryCache.remove(key)
        } else {
            inMemoryCache[key] = value
        }
        dataStore.edit { it[key] = value }
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> getCachedValue(key: Preferences.Key<T>): T? {
        return inMemoryCache[key] as? T
    }

    suspend fun getAllSettingsSnapshot(): Map<Preferences.Key<*>, Any> {
        val diskPrefs = dataStore.data.first().asMap().toMutableMap()
        for ((key, value) in inMemoryCache) {
            diskPrefs[key] = value
        }
        return diskPrefs
    }

    fun <T> getSetting(key: Preferences.Key<T>, defaultValue: T): Flow<T> {
        return dataStore.data.map { prefs ->
            @Suppress("UNCHECKED_CAST")
            (inMemoryCache[key] as? T) ?: prefs[key] ?: defaultValue
        }
    }

    fun getAllSettings(): Flow<Preferences> {
        return dataStore.data
    }
}
