package com.nuvio.app.features.local115

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Settings for the built-in 115 source. The upstream is the OpenList app on the phone
 * (`http://127.0.0.1:5244` by default); the token is typed by bebe in Settings and kept on device.
 */
data class Nuvio115Settings(
    val baseUrl: String = "http://127.0.0.1:5244",
    val token: String = "",
    val enabled: Boolean = true,
) {
    val normalizedBaseUrl: String get() = baseUrl.trim().trimEnd('/')

    /** True when the source is on and an upstream address is set. A blank token still tries the call. */
    val isReady: Boolean get() = enabled && normalizedBaseUrl.isNotBlank()

    companion object {
        const val DEFAULT_BASE_URL = "http://127.0.0.1:5244"
    }
}

object Nuvio115SettingsRepository {
    private val _state = MutableStateFlow(Nuvio115Settings())
    val state: StateFlow<Nuvio115Settings> = _state.asStateFlow()

    private var loaded = false

    fun snapshot(): Nuvio115Settings {
        ensureLoaded()
        return _state.value
    }

    fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val baseUrl = Nuvio115Storage.loadBaseUrl()?.trim()?.takeIf { it.isNotBlank() }
            ?: Nuvio115Settings.DEFAULT_BASE_URL
        _state.value = Nuvio115Settings(
            baseUrl = baseUrl,
            token = Nuvio115Storage.loadToken().orEmpty(),
            enabled = Nuvio115Storage.loadEnabled(),
        )
        // 索引迁移：旧条目补 entryId/season，幂等；失败不阻塞设置页（索引照常可读）。
        Nuvio115Index.migrate()
    }

    fun setBaseUrl(value: String) {
        ensureLoaded()
        if (_state.value.baseUrl == value) return
        _state.value = _state.value.copy(baseUrl = value)
        Nuvio115Storage.saveBaseUrl(value.trim())
    }

    fun setToken(value: String) {
        ensureLoaded()
        if (_state.value.token == value) return
        _state.value = _state.value.copy(token = value)
        Nuvio115Storage.saveToken(value.trim())
    }

    fun setEnabled(value: Boolean) {
        ensureLoaded()
        if (_state.value.enabled == value) return
        _state.value = _state.value.copy(enabled = value)
        Nuvio115Storage.saveEnabled(value)
    }
}
