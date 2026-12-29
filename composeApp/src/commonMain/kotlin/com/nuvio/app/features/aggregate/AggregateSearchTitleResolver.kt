package com.nuvio.app.features.aggregate

import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.search.tmdbEncodedUrl
import com.nuvio.app.features.tmdb.TmdbService
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 找资源搜索词解析：取 TMDB zh-CN 标题，无中文名时回退详情页原名。
 *
 * 回退逻辑：
 * 1. TMDB 未配置 key / 媒体 id 无法解析成 TMDB id → 原名；
 * 2. zh-CN 请求失败 / 返回非 JSON → 原名；
 * 3. zh-CN 的 title/name 为空 → 原名；
 * 4. zh-CN 的 title/name 不含汉字（TMDB 在无中文译名时通常回落到英文原名）→ 原名。
 */
object AggregateSearchTitleResolver {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun resolve(id: String, type: String, fallbackName: String): String {
        val fallback = fallbackName.trim()
        val apiKey = TmdbSettingsRepository.effectiveApiKey().trim()
        if (apiKey.isEmpty()) return fallback
        val mediaType = if (type.trim().lowercase() == "movie") "movie" else "tv"
        val tmdbId = runCatching { TmdbService.ensureTmdbId(id, mediaType) }.getOrNull()
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: return fallback
        val url = tmdbEncodedUrl("$mediaType/$tmdbId", apiKey, mapOf("language" to "zh-CN"))
        val body = runCatching { httpGetText(url) }.getOrNull() ?: return fallback
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return fallback
        val key = if (mediaType == "movie") "title" else "name"
        val zhTitle = root[key]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        return if (zhTitle.isNotEmpty() && zhTitle.any(::isHan)) zhTitle else fallback
    }

    private fun isHan(ch: Char): Boolean = ch in '\u4e00'..'\u9fff'
}
