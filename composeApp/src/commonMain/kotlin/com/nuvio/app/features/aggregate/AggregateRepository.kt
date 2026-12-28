package com.nuvio.app.features.aggregate

import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.local115.Nuvio115Client
import com.nuvio.app.features.local115.Nuvio115Scanner
import com.nuvio.app.features.local115.Nuvio115SettingsRepository
import com.nuvio.app.features.search.encodeTmdbValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 聚合资源搜索索引层（commonMain 移植，不依赖 Termux 脚本）。
 *
 * 三路可用：BT影视 btbtla（HTML 两级）、通用磁力 solidtorrents.eu（公开 JSON）、115分享 pan2.cc.cd
 * （公开 JSON，过滤+不过滤两路合并）；教父 PoW 绑定客户端指纹（见 AGGREGATE-REPORT-20261228.md），
 * 本层预留标签位并如实返回错误。
 *
 * 磁力「离线到115」走 bebe 自己配置的 OpenList（地址/令牌都在 App 设置里填，代码不硬编码）；
 * 115 分享的转存需要 115 账号侧操作，索引层提供详情入口并明示，不假装成功。
 */
object AggregateRepository {
    private val json = Json { ignoreUnknownKeys = true }
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
    private const val BT_BASE = "https://www.btbtla.com"
    private const val SOLID_URL = "https://solidtorrents.eu/api/v1/search"
    private const val PAN2_URL = "https://www.pan2.cc.cd/api"
    private const val JIAOFU_BASE = "https://www.xn--wcv59z.com"

    private val rowRegex = Regex(
        "href=\"/tdown/(\\d+)\\.html\" title=\"[^\"]*\"[^>]*>.*?<h4>(.*?)<span>\\[([0-9.]+[KMG]B)\\]</span>" +
            ".*?btn-down\" href=\"/tdown/(\\d+)\\.html\".*?<span>(\\d+)</span>",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val versionRegex = Regex(">(2160p|1080p|720p|Other)</span><small>(\\d+)</small>")
    private val panRegex = Regex(">(夸克网盘|百度网盘|UC网盘|迅雷网盘|阿里云盘|115网盘)</span><small>(\\d+)</small>")
    private val cardRegex = Regex("href=\"/detail/(\\d+)\\.html\" title=\"([^\"]+)\"")

    private suspend fun get(url: String, cookie: String? = null): Pair<Int, String> {
        val headers = buildMap {
            put("User-Agent", UA)
            put("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            if (cookie != null) put("Cookie", cookie)
        }
        val response = httpRequestRaw(method = "GET", url = url, headers = headers, body = "")
        return response.status to response.body
    }

    private fun stripTags(html: String): String =
        html.replace(Regex("<script.*?</script>", RegexOption.DOT_MATCHES_ALL), " ")
            .replace(Regex("<[^>]+>"), "\n")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")

    private fun seasonOf(text: String): Int? {
        Regex("第\\s*([0-9一二三四五六七八九十]+)\\s*季").find(text)?.let { match ->
            val token = match.groupValues[1]
            val cn = mapOf("一" to 1, "二" to 2, "三" to 3, "四" to 4, "五" to 5, "六" to 6, "七" to 7, "八" to 8, "九" to 9)
            return when {
                token.all { it.isDigit() } -> token.toInt()
                token.length == 1 && token in cn -> cn[token]
                token == "十" -> 10
                else -> null
            }
        }
        Regex("(?<![0-9a-zA-Z])[Ss](\\d{1,2})(?![0-9])").find(text)?.let { return it.groupValues[1].toIntOrNull() }
        return null
    }

    private fun yearOf(text: String): Int? =
        Regex("(?:[^0-9]|^)((?:19|20)\\d{2})(?:[^0-9]|$)").find(text)?.groupValues?.get(1)?.toIntOrNull()

    private fun qualityOf(text: String): String? =
        listOf("2160p", "1080p", "720p").firstOrNull { text.contains(it, ignoreCase = true) }

    private fun item(title: String, resources: List<AggregateResource>, magnetCount: Int?, panCount: Int?): AggregateItem =
        AggregateItem(
            title = title,
            season = seasonOf(title),
            year = yearOf(title),
            kind = null,
            doubanRating = null,
            imdbRating = null,
            aliases = emptyList(),
            magnetCount = magnetCount,
            panCount = panCount,
            resources = resources,
        )

    // ------------------------------------------------------------------ BT影视

    private suspend fun searchBtys(query: String): AggregateResult {
        val searchUrl = "$BT_BASE/search/" + encodeTmdbValue(query)
        val (status, page) = try {
            get(searchUrl)
        } catch (error: Exception) {
            return AggregateResult("btys", false, "不可达：${error.message}")
        }
        if (status != 200) return AggregateResult("btys", false, "接口错误：HTTP $status")
        val cards = LinkedHashMap<String, String>()
        cardRegex.findAll(page).forEach { cards.putIfAbsent(it.groupValues[1], it.groupValues[2]) }
        if (cards.isEmpty()) return AggregateResult("btys", false, "无结果")
        val items = mutableListOf<AggregateItem>()
        for ((rowId, cardTitle) in cards.entries.take(5)) {
            val (detailStatus, detail) = try {
                get("$BT_BASE/detail/$rowId.html")
            } catch (_: Exception) {
                continue
            }
            if (detailStatus != 200) continue
            val magnetCount = versionRegex.findAll(detail).sumOf { it.groupValues[2].toInt() }
            val panCount = panRegex.findAll(detail).sumOf { it.groupValues[2].toInt() }
            val resources = rowRegex.findAll(detail).take(8).mapNotNull { match ->
                if (match.groupValues[1] != match.groupValues[4]) return@mapNotNull null
                val title = match.groupValues[2].replace(Regex("<[^>]+>"), "").replace(Regex("\\s+"), " ").trim()
                AggregateResource(
                    type = "magnet",
                    title = title,
                    size = match.groupValues[3],
                    quality = qualityOf(title),
                    seeders = null,
                    downloads = match.groupValues[5].toIntOrNull(),
                    url = "$BT_BASE/tdown/${match.groupValues[1]}.html",
                )
            }.toList()
            // 条目信息：标题行之后的行是别名，再往后是 类型/年份（与实测解析一致）。
            val lines = stripTags(detail).split("\n").map { it.trim() }.filter { it.isNotEmpty() }
            val titleIndex = lines.indexOf(cardTitle)
            val aliases = if (titleIndex >= 0 && titleIndex + 1 < lines.size) {
                lines[titleIndex + 1].split(",").map { it.trim() }.filter { it.isNotEmpty() }
            } else {
                emptyList()
            }
            items += AggregateItem(
                title = cardTitle,
                season = seasonOf(cardTitle),
                year = yearOf(cardTitle),
                kind = null,
                doubanRating = null,
                imdbRating = null,
                aliases = aliases,
                magnetCount = magnetCount,
                panCount = panCount,
                resources = resources,
            )
        }
        if (items.isEmpty()) return AggregateResult("btys", false, "无结果：条目卡存在但详情页解析失败")
        return AggregateResult("btys", true, items = items)
    }

    // ------------------------------------------------------------------ 通用磁力

    private suspend fun searchSolidMagnet(query: String): AggregateResult {
        val url = "$SOLID_URL?q=" + encodeTmdbValue(query)
        val (status, body) = try {
            get(url)
        } catch (error: Exception) {
            return AggregateResult("solidmagnet", false, "不可达：${error.message}")
        }
        if (status != 200) return AggregateResult("solidmagnet", false, "接口错误：HTTP $status")
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return AggregateResult("solidmagnet", false, "接口错误：返回不是 JSON")
        val results = root["results"]?.jsonArray ?: return AggregateResult("solidmagnet", false, "无结果")
        val items = results.take(20).mapNotNull { element ->
            val obj = element.jsonObject
            val title = obj["title"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val infohash = obj["infohash"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val seeders = obj["seeders"]?.jsonPrimitive?.intOrNull
            val downloads = obj["downloads"]?.jsonPrimitive?.intOrNull
            val sizeBytes = obj["size"]?.jsonPrimitive?.longOrNull
            val magnet = "magnet:?xt=urn:btih:$infohash&dn=" + encodeTmdbValue(title)
            item(
                title = title,
                resources = listOf(
                    AggregateResource(
                        type = "magnet",
                        title = title,
                        size = humanSize(sizeBytes),
                        quality = qualityOf(title),
                        seeders = seeders,
                        downloads = downloads,
                        url = magnet,
                    ),
                ),
                magnetCount = 1,
                panCount = 0,
            )
        }
        if (items.isEmpty()) return AggregateResult("solidmagnet", false, "无结果")
        return AggregateResult("solidmagnet", true, items = items)
    }

    // ------------------------------------------------------------------ 115分享

    private suspend fun searchPan115(query: String): AggregateResult {
        val errors = mutableListOf<String>()
        val byUrl = LinkedHashMap<String, AggregateItem>()
        val fetches = listOf(
            "filtered" to mapOf("keyword" to query, "cloud_name" to "115网盘", "page_size" to "30"),
            "unfiltered" to mapOf("keyword" to query, "page_size" to "50"),
        )
        for ((label, params) in fetches) {
            val url = PAN2_URL + "?" + params.entries.joinToString("&") { (key, value) ->
                "$key=" + encodeTmdbValue(value)
            }
            val (status, body) = try {
                get(url)
            } catch (error: Exception) {
                errors += "$label: 不可达 ${error.message}"
                continue
            }
            if (status != 200) {
                errors += "$label: HTTP $status"
                continue
            }
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: continue
            val results = root["results"]?.jsonArray ?: continue
            for (element in results) {
                val obj = element.jsonObject
                val name = obj["name"]?.jsonPrimitive?.content ?: continue
                val cloud = obj["cloud_name"]?.jsonPrimitive?.content ?: ""
                val detail = obj["detail_url"]?.jsonPrimitive?.content ?: continue
                if (label == "unfiltered" && cloud != "115网盘") continue
                val absolute = if (detail.startsWith("/")) "https://www.pan2.cc.cd$detail" else detail
                if (byUrl.containsKey(absolute)) continue
                byUrl[absolute] = item(
                    title = name,
                    resources = listOf(
                        AggregateResource(type = "115", title = name, url = absolute, detailUrl = absolute),
                    ),
                    magnetCount = 0,
                    panCount = 1,
                )
            }
        }
        if (byUrl.isEmpty()) {
            val reason = if (errors.isNotEmpty()) errors.joinToString("；") else "无结果（115网盘 分享源，过滤与不过滤都没有条目）"
            return AggregateResult("pan115", false, reason)
        }
        return AggregateResult("pan115", true, items = byUrl.values.toList())
    }

    // ------------------------------------------------------------------ 教父（预留）

    private suspend fun searchJiaofu(query: String): AggregateResult =
        AggregateResult(
            "jiaofu",
            false,
            "暂未开通：教父站的 PoW 人机验证绑定客户端指纹（Cookie 直连已实测 5 轮不可行，见聚合报告），标签位预留。",
        )

    // ------------------------------------------------------------------ 对外

    suspend fun search(tab: AggregateSourceTab, query: String): List<AggregateResult> {
        val targets = when (tab) {
            AggregateSourceTab.All -> listOf(
                AggregateSourceTab.Btys, AggregateSourceTab.SolidMagnet, AggregateSourceTab.Pan115,
            )
            else -> listOf(tab)
        }
        return withContext(Dispatchers.Default) {
            targets.map { source ->
                try {
                    when (source) {
                        AggregateSourceTab.Btys -> searchBtys(query)
                        AggregateSourceTab.SolidMagnet -> searchSolidMagnet(query)
                        AggregateSourceTab.Pan115 -> searchPan115(query)
                        AggregateSourceTab.Jiaofu -> searchJiaofu(query)
                        AggregateSourceTab.All -> AggregateResult(source.key, false, "无效来源")
                    }
                } catch (error: Exception) {
                    AggregateResult(source.key, false, "执行异常：${error.message}")
                }
            }
        }
    }

    /** 磁力「离线到115」：走 bebe 配置的 OpenList 离线下载接口（未验证，等真机实测）。 */
    suspend fun offlineTo115(magnetUrl: String): Pair<Boolean, String> {
        val settings = Nuvio115SettingsRepository.snapshot()
        if (!settings.isReady) return false to "未配置 OpenList 地址（设置 → 集成 → 115 本地源）"
        val endpoint = settings.normalizedBaseUrl + "/api/fs/add_offline_download"
        // magnet 链接不含引号；先剥引号再拼 JSON 体（避免模板内嵌引号）。
        val safeUrl = magnetUrl.replace("\"", "")
        val body = buildString {
            append("{\"urls\":[\"")
            append(safeUrl)
            append("\"]}")
        }
        return try {
            val response = httpRequestRaw(
                method = "POST",
                url = endpoint,
                headers = Nuvio115Client.tokenHeaders(settings) + mapOf("Content-Type" to "application/json"),
                body = body,
            )
            val root = runCatching { json.parseToJsonElement(response.body).jsonObject }.getOrNull()
            val code = root?.get("code")?.jsonPrimitive?.intOrNull
            val message = root?.get("message")?.jsonPrimitive?.content
            if (response.status == 200 && code == 200) {
                // 离线任务提交成功后立即刷新索引（不阻塞 UI，扫描失败在卡片上可见）。
                Nuvio115Scanner.scanIfDue(settings, force = false)
                true to "离线任务已提交，索引刷新中；完成后回详情页一键播放"
            } else {
                false to "离线失败：HTTP ${response.status} code=$code ${message ?: ""}"
            }
        } catch (error: Exception) {
            false to "离线失败：连不上 OpenList（${error.message ?: "无回应"}）"
        }
    }

    internal fun humanSize(numBytes: Long?): String? {
        if (numBytes == null || numBytes <= 0) return null
        val units = listOf("B", "KB", "MB", "GB", "TB")
        var value = numBytes.toDouble()
        var unit = 0
        while (value >= 1024.0 && unit < units.lastIndex) {
            value /= 1024.0
            unit++
        }
        return "%.2f %s".format(value, units[unit])
    }
}
