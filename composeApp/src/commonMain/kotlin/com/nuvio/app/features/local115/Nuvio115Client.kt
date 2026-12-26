package com.nuvio.app.features.local115

import com.nuvio.app.features.addons.httpGetTextWithHeaders
import com.nuvio.app.features.addons.httpPostJsonWithHeaders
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

/** OpenList REST calls (fs/list, fs/get) and the public IMDb suggestion lookup used by the indexer. */
internal object Nuvio115Client {
    private val json = Json { ignoreUnknownKeys = true }
    private const val HEX = "0123456789ABCDEF"

    private fun authHeaders(settings: Nuvio115Settings): Map<String, String> {
        val token = settings.token.trim()
        return if (token.isEmpty()) emptyMap() else mapOf("Authorization" to token)
    }

    suspend fun list(settings: Nuvio115Settings, path: String): List<OpenListFile> {
        val body = "{\"path\":${JsonPrimitive(path)},\"password\":\"\",\"page\":1,\"per_page\":500,\"refresh\":true}"
        val text = httpPostJsonWithHeaders(
            url = settings.normalizedBaseUrl + "/api/fs/list",
            body = body,
            headers = authHeaders(settings),
        )
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return emptyList()
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: -1
        if (code != 200) error("OpenList fs/list $path code=$code")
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
        val text = httpPostJsonWithHeaders(
            url = settings.normalizedBaseUrl + "/api/fs/get",
            body = body,
            headers = authHeaders(settings),
        )
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: -1
        if (code != 200) return null
        val data = root["data"] as? JsonObject ?: return null
        return OpenListSign(
            sign = data["sign"]?.jsonPrimitive?.contentOrNullSafe().orEmpty(),
            size = data["size"]?.jsonPrimitive?.longOrNull ?: 0L,
            name = data["name"]?.jsonPrimitive?.contentOrNullSafe().orEmpty(),
        )
    }

    /** Direct-download URL for a file inside the OpenList mount. */
    fun downloadUrl(settings: Nuvio115Settings, path: String, sign: String): String {
        val base = settings.normalizedBaseUrl + "/d" + encodeUrlComponent(path)
        return if (sign.isBlank()) base else "$base?sign=" + encodeUrlComponent(sign)
    }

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
