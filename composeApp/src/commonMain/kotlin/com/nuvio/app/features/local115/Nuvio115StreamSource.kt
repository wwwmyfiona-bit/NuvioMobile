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
                // Shown in the player's stream list when this group has nothing, so it says why:
                // a scan that could not reach OpenList or was refused is not "not indexed".
                error = if (streams.isEmpty()) failure ?: Nuvio115Streams.explainMiss(mediaKey) else null,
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
    /**
     * Streams for one title from the on-device index. A miss triggers a scan right away (forced:
     * the user just opened this title, so the 30 s throttle must not turn the click into a miss)
     * and the index is read again. Scan failures propagate as [Nuvio115Error].
     */
    suspend fun build(settings: Nuvio115Settings, mediaKey: String): List<StreamItem> {
        var entries = Nuvio115Index.entriesFor(mediaKey)
        if (entries.isEmpty()) {
            // An empty index means the first click after the token was saved: scan right away.
            // A populated index keeps the 30 s throttle, since a scan that just ran already walked
            // the whole library and this title genuinely is not in it.
            val wasEmpty = Nuvio115Index.keyCount() == 0
            Nuvio115Scanner.clearLastError()
            Nuvio115Scanner.scanIfDue(settings, force = wasEmpty)
            Nuvio115Scanner.lastError?.let { throw it }
            entries = Nuvio115Index.entriesFor(mediaKey)
        }
        if (entries.isEmpty()) return emptyList()
        val streams = entries.mapNotNull { entry -> entry.toStreamItem(settings) }
        return streams.sortedByDescending { it.behaviorHints.videoSize ?: 0L }
    }

    /**
     * Why this title has no 115 source, in the user's terms. A fresh scan that failed or saw no
     * video is reported from its outcome; otherwise the title simply is not in the index.
     */
    fun explainMiss(mediaKey: String): String {
        val summary = Nuvio115Scanner.lastSummary
            ?: return "115 本地源：该标题不在索引里（点“扫描 115 索引”可刷新）"
        if (summary.videoFiles == 0) {
            return "115 本地源：扫描到 /115/movies 下没有视频文件（确认 OpenList 已启动、115 挂载目录名正确）"
        }
        val title = mediaKey.substringBefore(':')
        return "115 本地源：已扫描 ${summary.videoFiles} 个视频，未找到 $title 对应的文件" +
            (if (summary.pendingFiles > 0) "（另有 ${summary.pendingFiles} 个文件待确认）" else "")
    }

    private suspend fun Nuvio115Entry.toStreamItem(settings: Nuvio115Settings): StreamItem? {
        // One file whose fs/get fails (vanished since the scan, upstream hiccup) is skipped; the
        // other versions of this title still play. Reachability/token errors were already raised
        // by the scan or will be by the first entry, so the user still sees the real cause.
        val info = try {
            Nuvio115Client.fileInfo(settings, path)
        } catch (error: Nuvio115Error.PathMissing) {
            null
        } ?: return null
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
