package com.nuvio.app.features.dlna

import android.content.Context
import android.content.SharedPreferences

internal actual object DlnaCastPrefs {
    private const val preferencesName = "nuvio_dlna"
    private const val lastRendererKey = "last_renderer_name"

    private var preferences: SharedPreferences? = null

    /** 由 Android Application 启动时注入（与 Nuvio115Storage 同模式）。 */
    fun initialize(context: Context) {
        preferences = context.applicationContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    internal actual fun loadLastRendererName(): String? =
        preferences?.getString(lastRendererKey, null)

    internal actual fun saveLastRendererName(value: String) {
        preferences?.edit()?.putString(lastRendererKey, value)?.apply()
    }
}
