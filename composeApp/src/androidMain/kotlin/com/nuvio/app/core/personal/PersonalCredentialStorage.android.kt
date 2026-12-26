package com.nuvio.app.core.personal

import android.content.Context
import android.content.SharedPreferences

actual object PersonalCredentialStorage {
    private const val preferencesName = "nuvio_personal_credentials"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.applicationContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    actual fun load(key: String): String? = preferences?.getString(key, null)

    actual fun save(key: String, value: String) {
        preferences?.edit()?.putString(key, value)?.apply()
    }
}
