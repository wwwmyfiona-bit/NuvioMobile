package com.nuvio.app.features.search

import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.tmdb.TmdbImage
import com.nuvio.app.features.tmdb.TmdbService
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.tmdb.selectBestLocalizedImagePath
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * 海报目录 = TMDB 时：搜索结果优先用 TMDB zh-CN 标题与中文海报。
 *
 * 对每个结果按 TMDB id 取 `/movie|tv/{id}?language=zh-CN&append_to_response=images&include_image_language=zh,zh-CN,null`，
 * 在 posters 里按语言优先级选中文海报（zh-CN > zh > en > 无语言）；没有中文名/中文海报时保留原值。
 * 结果按 (type, tmdbId, zh-CN) 缓存；请求并发上限 4。没有 TMDB key 时原样返回（不阻塞搜索）。
 */
internal object TmdbPosterCatalog {
    private val json = Json { ignoreUnknownKeys = true }
    private val cache = mutableMapOf<String, LocalizedEntry>()
    private val cacheMutex = Mutex()
    private val requests = Semaphore(4)
    private const val ZH = "zh-CN"

    private data class LocalizedEntry(val title: String?, val poster: String?)

    suspend fun localize(items: List<MetaPreview>): List<MetaPreview> {
        if (items.isEmpty()) return items
        val apiKey = TmdbSettingsRepository.effectiveApiKey().trim()
        if (apiKey.isEmpty()) return items
        return coroutineScope {
            items.map { item -> async { localizeItem(item, apiKey) } }.awaitAll()
        }
    }

    private suspend fun localizeItem(item: MetaPreview, apiKey: String): MetaPreview {
        val mediaType = if (item.type.equals("movie", ignoreCase = true)) "movie" else "tv"
        val tmdbId = runCatching { TmdbService.ensureTmdbId(item.id, mediaType) }.getOrNull()
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: return item
        val cacheKey = "$mediaType:$tmdbId:$ZH"
        val entry = cacheMutex.withLock { cache[cacheKey] } ?: requests.withPermit {
            val fetched = fetch(tmdbId, mediaType, apiKey)
            cacheMutex.withLock { cache[cacheKey] = fetched }
            fetched
        }
        val zhTitle = entry.title?.takeIf { it.isNotBlank() && it.any { ch -> isHan(ch) } } ?: item.name
        val poster = entry.poster?.takeIf { it.isNotBlank() } ?: item.poster
        if (zhTitle == item.name && poster == item.poster) return item
        return item.copy(name = zhTitle, poster = poster)
    }

    private suspend fun fetch(tmdbId: String, mediaType: String, apiKey: String): LocalizedEntry {
        val url = tmdbEncodedUrl(
            endpoint = "$mediaType/$tmdbId",
            apiKey = apiKey,
            query = mapOf(
                "language" to ZH,
                "append_to_response" to "images",
                "include_image_language" to "zh,zh-CN,null",
            ),
        )
        val body = runCatching { httpGetText(url) }.getOrNull() ?: return LocalizedEntry(null, null)
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return LocalizedEntry(null, null)
        val title = ((if (mediaType == "movie") root["title"] else root["name"]) as? JsonPrimitive)
            ?.contentOrNull?.trim()
        val images = root["images"] as? JsonObject
        val posters = (images?.get("posters") as? JsonArray)?.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            TmdbImage(
                filePath = (obj["file_path"] as? JsonPrimitive)?.contentOrNull,
                iso6391 = (obj["iso_639_1"] as? JsonPrimitive)?.contentOrNull,
                iso31661 = (obj["iso_3166_1"] as? JsonPrimitive)?.contentOrNull,
            )
        }.orEmpty()
        val best = posters.selectBestLocalizedImagePath(ZH)
        val poster = best?.let { "https://image.tmdb.org/t/p/w342$it" }
        return LocalizedEntry(title, poster)
    }

    private fun isHan(ch: Char): Boolean = ch in '\u4e00'..'\u9fff'
}
