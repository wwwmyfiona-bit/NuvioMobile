package com.nuvio.app.features.local115

import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Source id and name of the built-in 115 group, shown among the addon groups. */
const val BUILT_IN_LOCAL115_GROUP_ID = "builtin:local115"

/** Not translated, like an addon's name. */
const val BUILT_IN_LOCAL115_GROUP_NAME = "115 本地源"

/**
 * The built-in 115 source as one source of a stream search: the same shape as the built-in Usenet
 * source, so the stream screen, auto-play and the sources panel treat it the same way.
 *
 * Upstream is the OpenList app on the phone; the index lives on the device and is filled by
 * [Nuvio115Scanner] (a click that misses triggers a scan, throttled to once per 30 seconds).
 */
internal class Nuvio115StreamSource(
    private val settings: Nuvio115Settings,
    private val mediaKey: String,
) {
    val addonId: String get() = BUILT_IN_LOCAL115_GROUP_ID
    val addonName: String get() = BUILT_IN_LOCAL115_GROUP_NAME

    /** Changes with the upstream address, so a held search for an older setup is not reused. */
    val configurationKey: String get() = settings.normalizedBaseUrl + "|" + mediaKey

    fun loadingGroup(): AddonStreamGroup = AddonStreamGroup(
        addonName = addonName,
        addonId = addonId,
        streams = emptyList(),
        isLoading = true,
    )

    fun search(): Flow<AddonStreamGroup> = flow {
        emit(loadingGroup())
        var failure: String? = null
        val streams = try {
            Nuvio115Streams.build(settings, mediaKey)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            failure = error.message
            emptyList()
        }
        emit(
            AddonStreamGroup(
                addonName = addonName,
                addonId = addonId,
                streams = streams,
                isLoading = false,
                error = if (streams.isEmpty()) failure ?: "115 未索引到该标题" else null,
            ),
        )
    }

    companion object {
        /** The search for this title, or null when the source is off or the title has no IMDb id. */
        fun create(type: String, videoId: String, season: Int?, episode: Int?): Nuvio115StreamSource? {
            val settings = Nuvio115SettingsRepository.snapshot()
            if (!settings.isReady) return null
            val key = mediaKeyFor(type, videoId, season, episode) ?: return null
            return Nuvio115StreamSource(settings, key)
        }

        /**
         * Index key for the title: `tt1234567` for a movie, `tt1234567:season:episode` for an
         * episode. Only IMDb ids are indexed, so a `tmdb:` id returns null.
         */
        fun mediaKeyFor(type: String, videoId: String, season: Int?, episode: Int?): String? {
            val kind = type.lowercase()
            if (kind !in setOf("movie", "series", "tv", "show")) return null
            val parts = videoId.split(':')
            val base = parts.firstOrNull()?.trim().orEmpty()
            if (!base.startsWith("tt", ignoreCase = true)) return null
            if (kind == "movie") return base
            val parsedSeason = season ?: parts.getOrNull(1)?.toIntOrNull()
            val parsedEpisode = episode ?: parts.getOrNull(2)?.toIntOrNull()
            if (parsedSeason == null || parsedEpisode == null) return null
            return "$base:$parsedSeason:$parsedEpisode"
        }
    }
}

internal object Nuvio115Streams {
    suspend fun build(settings: Nuvio115Settings, mediaKey: String): List<StreamItem> {
        var entries = Nuvio115Index.entriesFor(mediaKey)
        if (entries.isEmpty()) {
            // A miss scans synchronously so the same click can return the new source; 30s throttle.
            Nuvio115Scanner.scanIfDue(settings)
            entries = Nuvio115Index.entriesFor(mediaKey)
        }
        if (entries.isEmpty()) return emptyList()
        val streams = entries.mapNotNull { entry -> entry.toStreamItem(settings) }
        return streams.sortedByDescending { it.behaviorHints.videoSize ?: 0L }
    }

    private suspend fun Nuvio115Entry.toStreamItem(settings: Nuvio115Settings): StreamItem? {
        val info = runCatching { Nuvio115Client.fileInfo(settings, path) }.getOrNull() ?: return null
        val url = Nuvio115Client.downloadUrl(settings, path, info.sign)
        val size = if (info.size > 0) info.size else 0L
        val sizeText = humanSize(size)
        val label = title.ifBlank { path.substringAfterLast('/') }
        val subtitles = subs.mapNotNull { sub ->
            val subInfo = runCatching { Nuvio115Client.fileInfo(settings, sub.path) }.getOrNull() ?: return@mapNotNull null
            StreamSubtitle(
                url = Nuvio115Client.downloadUrl(settings, sub.path, subInfo.sign),
                language = sub.lang,
                name = sub.name.takeIf { it.isNotBlank() },
            )
        }
        return StreamItem(
            name = "115 · " + if (sizeText.isNotBlank()) sizeText else "播放",
            title = "115 · $label" + if (sizeText.isNotBlank()) " · $sizeText" else "",
            description = path,
            url = url,
            addonName = BUILT_IN_LOCAL115_GROUP_NAME,
            addonId = BUILT_IN_LOCAL115_GROUP_ID,
            externalSubtitles = subtitles,
            behaviorHints = StreamBehaviorHints(
                filename = path.substringAfterLast('/'),
                videoSize = size.takeIf { it > 0 },
            ),
        )
    }

    internal fun humanSize(bytes: Long): String {
        if (bytes <= 0L) return ""
        val units = listOf("B", "KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024.0 && unit < units.lastIndex) {
            value /= 1024.0
            unit++
        }
        val tenths = (value * 10).toLong()
        val whole = tenths / 10
        val frac = tenths % 10
        return "$whole.$frac ${units[unit]}"
    }
}
