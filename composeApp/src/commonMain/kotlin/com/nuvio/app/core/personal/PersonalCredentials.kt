package com.nuvio.app.core.personal

/** Device-local storage for the personal build's third-party credentials (typed by bebe in Settings). */
internal expect object PersonalCredentialStorage {
    fun load(key: String): String?
    fun save(key: String, value: String)
}

/**
 * Credentials for the third-party services the official build ships its own keys for
 * (Trakt / Simkl / MDBList). A personal build has none, so the generated `*Config` objects read
 * these values instead: bebe fills them in Settings → Integrations, and they stay on the device.
 * Nothing here is logged, and an empty value falls back to the build-time default (blank).
 */
object PersonalCredentials {
    const val KEY_TRAKT_CLIENT_ID = "trakt_client_id"
    const val KEY_TRAKT_CLIENT_SECRET = "trakt_client_secret"
    const val KEY_SIMKL_CLIENT_ID = "simkl_client_id"
    const val KEY_MDBLIST_CLIENT_ID = "mdblist_client_id"

    fun traktClientId(fallback: String = ""): String = value(KEY_TRAKT_CLIENT_ID, fallback)

    fun traktClientSecret(fallback: String = ""): String = value(KEY_TRAKT_CLIENT_SECRET, fallback)

    fun simklClientId(fallback: String = ""): String = value(KEY_SIMKL_CLIENT_ID, fallback)

    fun mdbListClientId(fallback: String = ""): String = value(KEY_MDBLIST_CLIENT_ID, fallback)

    fun set(key: String, value: String) {
        PersonalCredentialStorage.save(key, value.trim())
    }

    fun value(key: String, fallback: String = ""): String =
        PersonalCredentialStorage.load(key)?.trim()?.takeIf { it.isNotBlank() } ?: fallback

    fun hasTrakt(): Boolean = traktClientId().isNotBlank() && traktClientSecret().isNotBlank()

    fun hasSimkl(): Boolean = simklClientId().isNotBlank()

    fun hasMdbList(): Boolean = mdbListClientId().isNotBlank()
}
