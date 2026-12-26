package com.nuvio.app.features.profiles

/**
 * Built-in avatar set for local-only builds.
 *
 * The official catalog comes from a Supabase RPC (`get_avatar_catalog`). A personal build has no
 * backend, so the picker falls back to this static list. Each item carries its own colour and a
 * glyph drawn by the picker (see [glyphFor]) — no network, no remote image, no blank circle.
 */
internal object LocalAvatarCatalog {
    private val palette = listOf(
        "#1E88E5", "#E53935", "#43A047", "#FB8C00", "#8E24AA", "#00ACC1",
    )

    private val glyphs = listOf("★", "◆", "●", "▲", "■", "♥")

    val items: List<AvatarCatalogItem> = List(6) { index ->
        AvatarCatalogItem(
            id = "local-avatar-${index + 1}",
            displayName = "本地头像 ${index + 1}",
            storagePath = "",
            category = "local",
            sortOrder = index,
            bgColor = palette[index],
            isActive = true,
        )
    }

    /** The glyph drawn inside a local avatar circle, or null for a remote avatar. */
    fun glyphFor(avatarId: String): String? {
        if (!avatarId.startsWith("local-avatar-")) return null
        val index = avatarId.removePrefix("local-avatar-").toIntOrNull()?.minus(1) ?: return null
        return glyphs.getOrNull(index)
    }
}
