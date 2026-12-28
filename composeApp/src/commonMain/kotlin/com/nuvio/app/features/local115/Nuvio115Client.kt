package com.nuvio.app.features.local115

import com.nuvio.app.features.addons.httpGetTextWithHeaders
import com.nuvio.app.features.addons.httpRequestRaw
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

internal data class OpenListFile(
    val path: String,
    val name: String,
    val isDir: Boolean,
    val size: Long,
)

internal data class OpenListSign(
    val sign: String,
    val size: Long,
    val name: String,
)

internal data class ImdbCandidate(
    val id: String,
    val title: String,
    val year: Int?,
    val kind: String?,
)

/**
 * OpenList REST calls (fs/list, fs/get) and the public IMDb suggestion lookup used by the indexer.
 *
 * The OpenList calls go through [httpRequestRaw] so the HTTP status and the JSON body are both
 * kept: a 401 means the token is wrong, a refused connection means the app is not reachable, and
 * `code=500 "object not found"` means the path is missing. Each case raises its own
 * [Nuvio115Error] subclass; nothing here returns an empty list on failure.
 */
internal object Nuvio115Client {
    private val json = Json { ignoreUnknownKeys = true }
    private const val HEX = "0123456789ABCDEF"

    private fun authHeaders(settings: Nuvio115Settings): Map<String, String> {
        val token = settings.token.trim()
        return if (token.isEmpty()) emptyMap() else mapOf("Authorization" to token)
    }

    internal fun tokenHeaders(settings: Nuvio115Settings): Map<String, String> = authHeaders(settings)

    private fun postHeaders(settings: Nuvio115Settings): Map<String, String> =
        mapOf(
            "Accept" to "application/json",
            "Content-Type" to "application/json",
        ) + authHeaders(settings)

    /** One POST to OpenList, classified on failure. Never returns a non-200 reply as data. */
    private suspend fun post(settings: Nuvio115Settings, endpoint: String, body: String, path: String): JsonObject {
        val response = try {
            httpRequestRaw(
                method = "POST",
                url = settings.normalizedBaseUrl + endpoint,
                headers = postHeaders(settings),
                body = body,
                followRedirects = false,
            )
        } catch (error: IOException) {
            throw Nuvio115Error.fromTransport(error)
        }
        val root = runCatching { json.parseToJsonElement(response.body).jsonObject }.getOrNull()
        val code = root?.get("code")?.jsonPrimitive?.intOrNull
        val message = root?.get("message")?.jsonPrimitive?.contentOrNullSafe()
        if (response.status !in 200..299) {
            // OpenList puts its own code/message in the body even on 401/403; keep it for the message.
            throw Nuvio115Error.fromResponse(
                httpStatus = response.status,
                code = code,
                apiMessage = message,
                path = path,
            )
        }
        val parsed = root ?: throw Nuvio115Error.Upstream("OpenList $path 返回的不是 JSON")
        if (code == null || code != 200) {
            throw Nuvio115Error.fromResponse(
                httpStatus = response.status,
                code = code,
                apiMessage = message,
                path = path,
            )
        }
        return parsed
    }

    /** Lists one directory. A missing directory raises [Nuvio115Error.PathMissing]. */
    suspend fun list(settings: Nuvio115Settings, path: String): List<OpenListFile> {
        val body = "{\"path\":${JsonPrimitive(path)},\"password\":\"\",\"page\":1,\"per_page\":500,\"refresh\":true}"
        val root = post(settings, endpoint = "/api/fs/list", body = body, path = path)
        val content = (root["data"] as? JsonObject)?.get("content") as? JsonArray ?: return emptyList()
        return content.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNullSafe() ?: return@mapNotNull null
            OpenListFile(
                path = path.trimEnd('/') + "/" + name,
                name = name,
                isDir = obj["is_dir"]?.jsonPrimitive?.booleanOrNull ?: false,
                size = obj["size"]?.jsonPrimitive?.longOrNull ?: 0L,
            )
        }
    }

    suspend fun fileInfo(settings: Nuvio115Settings, path: String): OpenListSign? {
        val body = "{\"path\":${JsonPrimitive(path)},\"password\":\"\"}"
        val root = post(settings, endpoint = "/api/fs/get", body = body, path = path)
        val data = root["data"] as? JsonObject ?: return null
        return OpenListSign(
            sign = data["sign"]?.jsonPrimitive?.contentOrNullSafe().orEmpty(),
            size = data["size"]?.jsonPrimitive?.longOrNull ?: 0L,
            name = data["name"]?.jsonPrimitive?.contentOrNullSafe().orEmpty(),
        )
    }

    /**
     * Playback URL for a file inside the OpenList mount, served through OpenList's Web Proxy
     * route (`/p/<path>?sign=...`) and NOT through the `/d/` direct link: 115's CDN direct links
     * are hotlink-protected and answer 403 to every user agent (verified on NuvioTV through the
     * nuvio115 relay, which switched to the proxy and then played), while the proxy answers 206.
     * The path keeps its slashes (`/115/movies/a b.mkv` -> `/p/115/movies/a%20b.mkv`), exactly
     * like the working relay does (`urllib.parse.quote` leaves `/` alone); encoding them to %2F
     * makes the route miss.
     * (Written without a slash-star on purpose: Kotlin block comments nest, so a slash-star in
     * this KDoc would open a nested comment and swallow the rest of the file.)
     */
    fun playbackUrl(settings: Nuvio115Settings, path: String, sign: String): String {
        val base = settings.normalizedBaseUrl + "/p" + encodePath(path)
        return if (sign.isBlank()) base else "$base?sign=" + encodeUrlComponent(sign)
    }

    /** Percent-encodes each path segment but keeps `/` separators intact. */
    internal fun encodePath(path: String): String =
        path.split('/').joinToString("/") { segment -> encodeUrlComponent(segment) }

    /** IMDb's public suggestion endpoint. Returns [] for an empty or non-ASCII query. */
    suspend fun imdbSuggest(title: String): List<ImdbCandidate> {
        val query = title.trim().lowercase()
        if (query.isEmpty()) return emptyList()
        val url = "https://v3.sg.media-imdb.com/suggestion/x/" + encodeUrlComponent(query) + ".json"
        val text = httpGetTextWithHeaders(
            url = url,
            headers = mapOf("User-Agent" to "Mozilla/5.0", "Accept" to "application/json"),
        )
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return emptyList()
        val items = root["d"] as? JsonArray ?: return emptyList()
        return items.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.contentOrNullSafe() ?: return@mapNotNull null
            if (!id.startsWith("tt")) return@mapNotNull null
            val kind = obj["qid"]?.jsonPrimitive?.contentOrNullSafe()
            if (kind != null && kind !in allowedKinds) return@mapNotNull null
            ImdbCandidate(
                id = id,
                title = obj["l"]?.jsonPrimitive?.contentOrNullSafe().orEmpty(),
                year = obj["y"]?.jsonPrimitive?.intOrNull,
                kind = kind,
            )
        }
    }

    private val allowedKinds = setOf("movie", "tvSeries", "tvMiniSeries", "short", "video")

    internal fun encodeUrlComponent(value: String): String {
        val out = StringBuilder()
        for (byte in value.encodeToByteArray()) {
            val code = byte.toInt() and 0xFF
            val ch = code.toChar()
            if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.' || ch == '~') {
                out.append(ch)
            } else {
                out.append('%').append(HEX[code shr 4]).append(HEX[code and 0xF])
            }
        }
        return out.toString()
    }
}

private fun JsonPrimitive.contentOrNullSafe(): String? = if (this is JsonPrimitive) content.takeIf { it != "null" } else null
