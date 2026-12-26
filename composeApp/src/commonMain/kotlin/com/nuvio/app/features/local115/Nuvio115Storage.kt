package com.nuvio.app.features.local115

/** Device-local storage for the built-in 115 source (OpenList base URL, token, index). */
internal expect object Nuvio115Storage {
    fun loadBaseUrl(): String?
    fun saveBaseUrl(value: String)
    fun loadToken(): String?
    fun saveToken(value: String)
    fun loadEnabled(): Boolean
    fun saveEnabled(value: Boolean)
    fun loadIndexJson(): String?
    fun saveIndexJson(value: String)
    fun loadPendingJson(): String?
    fun savePendingJson(value: String)
    fun loadLastScanMs(): Long
    fun saveLastScanMs(value: Long)
}
