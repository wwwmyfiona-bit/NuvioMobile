package com.nuvio.app.features.local115

import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.search.encodeTmdbValue
import com.nuvio.app.features.search.tmdbEncodedUrl
import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamSubtitle
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Source id and name of the built-in 115 group, shown among the addon groups. */
const val BUILT_IN_LOCAL115_GROUP_ID = "builtin:local115"

/** Not translated, like an addon's name. */
const val BUILT_IN_LOCAL115_GROUP_NAME = "115 本地源"

/**
 * The built-in 115 index as a first-class stream source: it appears on the detail page by itself,
 * with no addon/plugin repository needed, and the stream screen, auto-play and the sources panel
 * treat it like any other group.
 *
 * Title matching runs through three steps (see [Nuvio115Streams.build]): a direct IMDb key, the
 * TMDB id resolved to IMDb via `external_ids` (bebe's own TMDB key), then a title match over the
 * index. Upstream is the OpenList app at the configured address (not assumed to be a loopback
 * address, so a TV build can point it at a host on the LAN); playback goes through OpenList's
 * `/p` proxy, never the hotlink-protected `/d` direct link.
 */
internal class Nuvio115StreamSource(
    private val settings: Nuvio115Settings,
    private val type: String,
    private val videoId: String,
    private val title: String? = null,
    private val season: Int? = null,
    private val episode: Int? = null,
) {
    val addonId: String get() = BUILT_IN_LOCAL115_GROUP_ID
    val addonName: String get() = BUILT_IN_LOCAL115_GROUP_NAME

    /** Changes with the upstream address, so a held search for an older setup is not reused. */
    val configurationKey: String get() = settings.normalizedBaseUrl + "|" + videoId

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
            Nuvio115Streams.build(
                settings = settings,
                type = type,
                videoId = videoId,
                title = title,
                season = season,
                episode = episode,
            )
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
                error = if (streams.isEmpty()) failure ?: Nuvio115Streams.explainMiss(title, videoId) else null,
            ),
        )
    }

    companion object {
        /**
         * The search for this title, or null when the source is off or there is no id at all.
         * Unlike before, a `tmdb:` id does NOT return null here: the source is created and the
         * imdb id is resolved while the search runs, so the built-in index works on detail pages
         * that were opened from TMDB results with zero addons installed.
         */
        fun create(
            type: String,
            videoId: String,
            season: Int?,
            episode: Int?,
            title: String? = null,
        ): Nuvio115StreamSource? {
            val settings = Nuvio115SettingsRepository.snapshot()
            if (!settings.isReady || videoId.isBlank()) return null
            return Nuvio115StreamSource(
                settings = settings,
                type = type,
                videoId = videoId,
                title = title,
                season = season,
                episode = episode,
            )
        }

        /**
         * Index key for the title when the id already is an IMDb id: `tt1234567` for a movie,
         * `tt1234567:season:episode` for an episode. Returns null for anything else.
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

@Serializable
private data class TmdbExternalIds(
    @SerialName("imdb_id") val imdbId: String? = null,
)

internal object Nuvio115Streams {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Streams for one title from the on-device index.
     *
     * Resolution order: a direct IMDb key (when the detail id already is `tt...`), then the TMDB
     * id resolved to IMDb through TMDB `external_ids`, then a title match over the index. A miss
     * triggers a scan right away when the index is empty (the user just opened this title after
     * saving the token, so the 30 s throttle must not turn the click into a miss) and the chain
     * runs once more against the fresh index. Scan failures propagate as [Nuvio115Error].
     */
    suspend fun build(
        settings: Nuvio115Settings,
        type: String,
        videoId: String,
        title: String?,
        season: Int?,
        episode: Int?,
    ): List<StreamItem> {
        val entries = collectEntries(settings, type, videoId, title, season, episode, allowScan = true)
        if (entries.isEmpty()) return emptyList()
        val streams = entries.mapNotNull { entry -> entry.toStreamItem(settings) }
        return streams.sortedByDescending { it.behaviorHints.videoSize ?: 0L }
    }

    private suspend fun collectEntries(
        settings: Nuvio115Settings,
        type: String,
        videoId: String,
        title: String?,
        season: Int?,
        episode: Int?,
        allowScan: Boolean,
    ): List<Nuvio115Entry> {
        val directKey = Nuvio115StreamSource.mediaKeyFor(type, videoId, season, episode)
        var entries = directKey?.let { Nuvio115Index.entriesFor(it) }.orEmpty()
        if (entries.isEmpty() && directKey == null) {
            val imdbId = resolveImdbId(videoId, type)
            if (imdbId != null) {
                val key = seriesKey(imdbId, type, season, episode)
                if (key != null) {
                    entries = Nuvio115Index.entriesFor(key)
                    // 多源绑定：tmdb 条目命中本地索引时回填 tmdbId（幂等）。
                    if (entries.isNotEmpty()) {
                        videoId.substringAfter(':').trim().toIntOrNull()?.let { tmdbId ->
                            Nuvio115Index.bindTmdb(key, tmdbId)
                        }
                        bindBangumi(key, title)
                    }
                }
            }
        }
        if (entries.isEmpty() && !title.isNullOrBlank()) {
            entries = Nuvio115Index.entriesMatchingTitle(
                title = title,
                season = season,
                episode = episode,
                series = type.lowercase() != "movie",
            )
        }
        if (entries.isEmpty() && allowScan) {
            // An empty index means the first click after the token was saved: scan right away.
            // A populated index keeps the 30 s throttle, since a scan that just ran already walked
            // the whole library and this title genuinely is not in it.
            val wasEmpty = Nuvio115Index.keyCount() == 0
            Nuvio115Scanner.clearLastError()
            Nuvio115Scanner.scanIfDue(settings, force = wasEmpty)
            Nuvio115Scanner.lastError?.let { throw it }
            return collectEntries(settings, type, videoId, title, season, episode, allowScan = false)
        }
        return entries
    }

    private fun seriesKey(imdbId: String, type: String, season: Int?, episode: Int?): String? =
        when {
            type.lowercase() == "movie" -> imdbId
            season != null && episode != null -> "$imdbId:$season:$episode"
            else -> null
        }

    /**
     * 动漫绑 Bangumi：api.bgm.tv 公开搜索接口（无需 Key，需 UA 标识）。按标题搜索取第一条，
     * 回填 bgmId 与日文名进 aliases。失败静默，不打断播放。
     */
    private suspend fun bindBangumi(key: String, title: String?) {
        val cleanTitle = title?.trim().takeUnless { it.isNullOrBlank() } ?: return
        runCatching {
            val url = "https://api.bgm.tv/search/subject/" + encodeTmdbValue(cleanTitle) + "?max_results=3"
            val response = httpRequestRaw(
                method = "GET",
                url = url,
                headers = mapOf(
                    "User-Agent" to "nuvio-personal/1.0 (bebe personal build)",
                    "Accept" to "application/json",
                ),
                body = "",
            )
            if (response.status != 200) return
            val root = json.parseToJsonElement(response.body).jsonObject
            val list = root["list"]?.jsonArray ?: return
            val first = list.firstOrNull()?.jsonObject ?: return
            val bgmId = first["id"]?.jsonPrimitive?.intOrNull ?: return
            val name = first["name"]?.jsonPrimitive?.content ?: return
            Nuvio115Index.bindBangumi(key, cleanTitle, bgmId, name)
        }
    }

    /**
     * `tmdb:123` -> the IMDb id TMDB keeps for that title (`/movie|tv/{id}/external_ids`), using
     * bebe's own TMDB key. No key, no resolution: the title-match fallback takes over instead.
     */
    private suspend fun resolveImdbId(videoId: String, type: String): String? {
        if (!videoId.startsWith("tmdb:", ignoreCase = true)) return null
        val tmdbId = videoId.substringAfter(':').trim().toIntOrNull() ?: return null
        val apiKey = TmdbSettingsRepository.effectiveApiKey().trim()
        if (apiKey.isEmpty()) return null
        val kind = if (type.lowercase() == "movie") "movie" else "tv"
        val url = tmdbEncodedUrl("$kind/$tmdbId/external_ids", apiKey, emptyMap())
        val payload = runCatching { json.decodeFromString<TmdbExternalIds>(httpGetText(url)) }.getOrNull()
        return payload?.imdbId?.takeIf { it.startsWith("tt") }
    }

    /**
     * Why this title has no 115 source, in the user's terms. A fresh scan that failed or saw no
     * video is reported from its outcome; otherwise the title simply is not in the index.
     */
    fun explainMiss(title: String?, videoId: String): String {
        Nuvio115Scanner.lastError?.let { error ->
            return "115 本地源：${error.message}"
        }
        val summary = Nuvio115Scanner.lastSummary
            ?: return "115 本地源：该标题不在索引里（到 设置 → 集成 → 扫描 115 索引 可刷新）"
        if (summary.videoFiles == 0) {
            return "115 本地源：扫描到 /115/movies 下没有视频文件（确认 OpenList 已启动、115 挂载目录名正确）"
        }
        val known = title?.takeIf { it.isNotBlank() } ?: videoId
        return "115 本地源：已扫描 ${summary.videoFiles} 个视频，未找到 $known 对应的文件（未索引或片名/编号不匹配）" +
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
        val url = Nuvio115Client.playbackUrl(settings, path, info.sign)
        val size = if (info.size > 0) info.size else 0L
        val sizeText = humanSize(size)
        val label = title.ifBlank { path.substringAfterLast('/') }
        val subtitles = subs.mapNotNull { sub ->
            val subInfo = runCatching { Nuvio115Client.fileInfo(settings, sub.path) }.getOrNull() ?: return@mapNotNull null
            StreamSubtitle(
                url = Nuvio115Client.playbackUrl(settings, sub.path, subInfo.sign),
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
