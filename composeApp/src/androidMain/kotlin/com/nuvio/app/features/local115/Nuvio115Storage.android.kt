package com.nuvio.app.features.local115

import android.content.Context
import android.content.SharedPreferences

actual object Nuvio115Storage {
    private const val preferencesName = "nuvio_local115"
    private const val baseUrlKey = "openlist_base_url"
    private const val tokenKey = "openlist_token"
    private const val enabledKey = "enabled"
    private const val indexKey = "index_json"
    private const val pendingKey = "pending_json"
    private const val lastScanKey = "last_scan_ms"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.applicationContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun loadBaseUrl(): String? = preferences?.getString(baseUrlKey, null)

    actual fun saveBaseUrl(value: String) {
        preferences?.edit()?.putString(baseUrlKey, value)?.apply()
    }

    actual fun loadToken(): String? = preferences?.getString(tokenKey, null)

    actual fun saveToken(value: String) {
        preferences?.edit()?.putString(tokenKey, value)?.apply()
    }

    actual fun loadEnabled(): Boolean = preferences?.getBoolean(enabledKey, true) ?: true

    actual fun saveEnabled(value: Boolean) {
        preferences?.edit()?.putBoolean(enabledKey, value)?.apply()
    }

    actual fun loadIndexJson(): String? = preferences?.getString(indexKey, null)

    actual fun saveIndexJson(value: String) {
        preferences?.edit()?.putString(indexKey, value)?.apply()
    }

    actual fun loadPendingJson(): String? = preferences?.getString(pendingKey, null)

    actual fun savePendingJson(value: String) {
        preferences?.edit()?.putString(pendingKey, value)?.apply()
    }

    actual fun loadLastScanMs(): Long = preferences?.getLong(lastScanKey, 0L) ?: 0L

    actual fun saveLastScanMs(value: Long) {
        preferences?.edit()?.putLong(lastScanKey, value)?.apply()
    }
}
