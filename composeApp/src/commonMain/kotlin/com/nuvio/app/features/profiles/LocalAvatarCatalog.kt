package com.nuvio.app.features.profiles

/**
 * Built-in avatar set for local-only builds.
 *
 * The official catalog comes from a Supabase RPC (`get_avatar_catalog`). A personal build has no
 * backend, so the picker falls back to this static list. Items carry no storage path, so the UI
 * draws the profile colour/initial instead of a remote image — no network, no placeholder URLs.
 */
internal object LocalAvatarCatalog {
    val items: List<AvatarCatalogItem> = List(6) { index ->
        AvatarCatalogItem(
            id = "local-avatar-${index + 1}",
            displayName = "Local ${index + 1}",
            storagePath = "",
            category = "local",
            sortOrder = index,
            isActive = true,
        )
    }
}
