package com.nuvio.app.features.local115

import com.nuvio.app.core.time.EpisodeReleaseDatePlatform
import kotlin.concurrent.Volatile
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class Nuvio115Sub(
    val path: String,
    val lang: String = "und",
    val name: String = "",
)

@Serializable
internal data class Nuvio115Entry(
    val path: String,
    val title: String = "",
    val subs: List<Nuvio115Sub> = emptyList(),
    /** 自有条目编号：迁移时按路径稳定生成，重复迁移不变化。 */
    val entryId: String = "",
    /** 动漫/剧集按季拆条目用的季号（标题/文件名解析，取不到为 null）。 */
    val season: Int? = null,
    /** 多源元数据绑定：TMDB（播放时从 tmdb: id 解析回填）、Bangumi（动漫搜索绑定）。 */
    val tmdbId: Int? = null,
    val bgmId: Int? = null,
    /** 豆瓣评分无公开接口，字段预留，恒为 null（不编造）。 */
    val doubanRating: String? = null,
    val aliases: List<String> = emptyList(),
)

@Serializable
internal data class Nuvio115Pending(
    val path: String,
    val name: String,
    val title: String = "",
    val year: Int? = null,
    val reason: String = "",
    val candidates: List<String> = emptyList(),
)

/** Counts from the last scan, shown next to the index size so an empty index is explained. */
data class Nuvio115ScanSummary(
    val videoFiles: Int,
    val subtitleFiles: Int,
    val indexedKeys: Int,
    val pendingFiles: Int,
    val unparseable: Int,
    val lookupFailed: Int,
    val ambiguous: Int,
    val folderWarnings: List<String> = emptyList(),
) {
    /** One line for the settings card: what the scan saw and where the files went. */
    fun describe(): String = buildString {
        append("扫描到 $videoFiles 个视频、$subtitleFiles 个字幕文件")
        if (videoFiles == 0) {
            append("。/115/movies 下没有视频：请确认 OpenList 里 115 挂载的目录名就是 115/movies")
        } else {
            append("；索引 $indexedKeys 个条目")
            if (pendingFiles > 0) {
                append("，待确认 $pendingFiles 个")
                val parts = listOfNotNull(
                    "无法识别文件名 $unparseable".takeIf { unparseable > 0 },
                    "IMDb 查询失败 $lookupFailed（检查网络）".takeIf { lookupFailed > 0 },
                    "匹配到多个候选 $ambiguous".takeIf { ambiguous > 0 },
                )
                if (parts.isNotEmpty()) append("（${parts.joinToString("、")}）")
            }
            append("。")
        }
        if (folderWarnings.isNotEmpty()) append(" 有 ${folderWarnings.size} 个子目录无法读取（${folderWarnings.take(3).joinToString("；")}）")
    }
}

/** The on-device index, keyed by IMDb id (`tt1234567`) or IMDb id + season + episode (`tt1234567:1:2`). */
internal object Nuvio115Index {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun load(): Map<String, List<Nuvio115Entry>> {
        val raw = Nuvio115Storage.loadIndexJson().orEmpty().trim()
        if (raw.isEmpty()) return emptyMap()
        return runCatching { json.decodeFromString<Map<String, List<Nuvio115Entry>>>(raw) }.getOrDefault(emptyMap())
    }

    fun save(index: Map<String, List<Nuvio115Entry>>) {
        Nuvio115Storage.saveIndexJson(json.encodeToString(index))
    }

    fun entriesFor(mediaKey: String): List<Nuvio115Entry> = load()[mediaKey].orEmpty()

    /**
     * 索引迁移：给旧条目补 entryId（按路径稳定生成）与 season（标题解析），重复执行幂等；
     * 迁移失败不破坏原索引（返回 false，由调用方明示）。现有 100 条的 tt 绑定与路径不变。
     */
    fun migrate(): Boolean {
        val index = load()
        if (index.isEmpty()) return true
        var changed = false
        val migrated = index.mapValues { (_, entries) ->
            entries.map { entry ->
                var next = entry
                if (next.entryId.isBlank()) {
                    next = next.copy(entryId = "p" + kotlin.math.abs(next.path.hashCode()).toString(16))
                    changed = true
                }
                val parsedSeason = parseSeasonFromTitle(next.title) ?: parseSeasonFromTitle(next.path)
                if (parsedSeason != null && next.season != parsedSeason) {
                    next = next.copy(season = parsedSeason)
                    changed = true
                }
                next
            }
        }
        if (!changed) return true
        return runCatching {
            save(migrated)
            true
        }.getOrElse { false }
    }

    /** 按季拆条目：返回 季号 -> 条目列表（无季号条目归到 null 季）。 */
    fun seasonsFor(mediaKey: String): Map<Int?, List<Nuvio115Entry>> =
        entriesFor(mediaKey).groupBy { it.season }

    /** 播放命中 tmdb 条目时回填绑定（幂等，只在新值非空时写入）。 */
    fun bindTmdb(mediaKey: String, tmdbId: Int): Boolean {
        val index = load()
        val entries = index[mediaKey].orEmpty()
        if (entries.isEmpty()) return false
        if (entries.all { it.tmdbId == tmdbId }) return true
        val updated = entries.map { if (it.tmdbId == null) it.copy(tmdbId = tmdbId) else it }
        return runCatching { save(index + (mediaKey to updated)); true }.getOrElse { false }
    }

    /** 动漫绑 Bangumi（api.bgm.tv 公开搜索接口，无需 Key；失败返回 false 不中断）。 */
    fun bindBangumi(mediaKey: String, title: String, bgmId: Int, bgmName: String): Boolean {
        val index = load()
        val entries = index[mediaKey].orEmpty()
        if (entries.isEmpty()) return false
        val updated = entries.map { entry ->
            if (entry.bgmId == null) {
                entry.copy(bgmId = bgmId, aliases = (entry.aliases + bgmName).distinct())
            } else {
                entry
            }
        }
        return runCatching { save(index + (mediaKey to updated)); true }.getOrElse { false }
    }

    private fun parseSeasonFromTitle(text: String): Int? {
        Regex("第\\s*([0-9一二三四五六七八九十]+)\\s*[季部]").find(text)?.let { match ->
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

    fun keyCount(): Int = load().size

    fun pendingCount(): Int {
        val raw = Nuvio115Storage.loadPendingJson().orEmpty().trim()
        if (raw.isEmpty()) return 0
        return runCatching { json.decodeFromString<List<Nuvio115Pending>>(raw).size }.getOrDefault(0)
    }

    internal fun savePending(entries: List<Nuvio115Pending>) {
        Nuvio115Storage.savePendingJson(json.encodeToString(entries))
    }

    /**
     * Fallback match by title when the detail id could not be resolved to an IMDb id. Index
     * display titles look like `Real Title (2000)` or `Real Title S01E14`; the file name is
     * matched too, since release names often carry the original title. Season/episode, when the
     * request names them, must agree with what the entry parsed to.
     */
    fun entriesMatchingTitle(title: String, season: Int?, episode: Int?): List<Nuvio115Entry> {
        val wanted = normalizeTitle(title)
        if (wanted.isBlank()) return emptyList()
        return load().values.flatten().filter { entry ->
            val parsed = parseEntry(entry)
            val matchesName = parsed.titleNorm == wanted ||
                (parsed.titleNorm.length >= 3 && (wanted in parsed.titleNorm || parsed.titleNorm in wanted)) ||
                (parsed.fileNorm.length >= 3 && (wanted in parsed.fileNorm || parsed.fileNorm in wanted))
            val matchesEpisode = if (parsed.season != null && season != null) {
                parsed.season == season && (episode == null || parsed.episode == episode)
            } else {
                true
            }
            matchesName && matchesEpisode
        }
    }

    private val entryEpisode = Regex("[Ss](\\d{1,2})[Ee](\\d{1,3})")

    private fun parseEntry(entry: Nuvio115Entry): ParsedEntry {
        var name = entry.title
        var season: Int? = null
        var episode: Int? = null
        entryEpisode.find(name)?.let { match ->
            season = match.groupValues[1].toIntOrNull()
            episode = match.groupValues[2].toIntOrNull()
            name = name.substring(0, match.range.first)
        }
        val paren = name.lastIndexOf('(')
        if (paren > 0 && name.substring(paren).contains(Regex("\\d{4}"))) {
            name = name.substring(0, paren)
        }
        val file = entry.path.substringAfterLast('/')
        return ParsedEntry(
            titleNorm = normalizeTitle(name),
            season = season,
            episode = episode,
            fileNorm = normalizeTitle(file.substringBeforeLast('.', file)),
        )
    }

    private fun normalizeTitle(value: String): String =
        value.filter { it.isLetterOrDigit() }.lowercase()

    private data class ParsedEntry(
        val titleNorm: String,
        val season: Int?,
        val episode: Int?,
        val fileNorm: String,
    )
}

/**
 * Port of the Termux `nuvio115` indexer (scan.py) into the app: walks `/115/movies` through the
 * OpenList app, parses release names, resolves IMDb ids with IMDb's public suggestion endpoint,
 * keeps ambiguous matches in `pending` instead of writing them, and attaches same-title subtitles.
 */
internal object Nuvio115Scanner {
    private const val ROOT = "/115/movies"
    private const val MAX_DEPTH = 3
    private const val SCAN_THROTTLE_MS = 30_000L

    private val VIDEO_EXT = setOf(
        ".mkv", ".mp4", ".avi", ".mov", ".wmv", ".ts", ".m2ts", ".webm", ".flv", ".rmvb", ".iso",
    )
    private val SUB_EXT = setOf(".srt", ".ass", ".ssa", ".vtt", ".sub")

    private val episodeSxE = Regex("[Ss](\\d{1,2})[Ee](\\d{1,3})")
    private val episodeNxN = Regex("(?<![0-9])(\\d{1,2})x(\\d{1,3})(?![0-9])")
    private val episodeCn = Regex("第\\s*(\\d{1,3})\\s*[集话話]")
    private val episodeCut = Regex("[._ -][Ss]\\d{1,2}[Ee]\\d{1,3}.*$")
    private val yearRegex = Regex("(?<![0-9])((?:19|20)\\d{2})(?![0-9])")
    private val separators = Regex("[._]+")
    private val spaces = Regex("\\s+")
    private val nonAlnum = Regex("[^a-z0-9]+")

    /** Release names that carry a country suffix the IMDb title lacks. */
    private val knownAliases = mapOf(
        "queer as folk us" to ImdbCandidate("tt0262985", "Queer as Folk", 2000, "tvSeries"),
    )

    private val mutex = Mutex()

    /** Last scan failure, classified, so the settings card can say what is wrong. */
    @Volatile
    var lastError: Nuvio115Error? = null
        private set

    /** Last scan outcome: file counts, so "0 indexed" comes with an explanation. */
    @Volatile
    var lastSummary: Nuvio115ScanSummary? = null
        private set

    /** True while a scan is running, so the UI can show progress instead of a frozen count. */
    val isScanning: Boolean get() = mutex.isLocked

    fun clearLastError() {
        lastError = null
    }

    /**
     * Scans at most once per 30 seconds unless [force]. Returns the index size.
     *
     * Failures are not swallowed: [lastError] is set to the classified cause (unreachable address,
     * wrong token, missing path, ...) and the existing index is left untouched.
     */
    suspend fun scanIfDue(settings: Nuvio115Settings, force: Boolean = false): Int {
        val now = EpisodeReleaseDatePlatform.nowEpochMs()
        if (!force && now - Nuvio115Storage.loadLastScanMs() < SCAN_THROTTLE_MS) return Nuvio115Index.keyCount()
        return mutex.withLock {
            val current = EpisodeReleaseDatePlatform.nowEpochMs()
            if (!force && current - Nuvio115Storage.loadLastScanMs() < SCAN_THROTTLE_MS) {
                return@withLock Nuvio115Index.keyCount()
            }
            Nuvio115Storage.saveLastScanMs(current)
            lastError = null
            runCatching { scan(settings) }.fold(
                onSuccess = { it },
                onFailure = { error ->
                    lastError = error.asNuvio115Error()
                    Nuvio115Index.keyCount()
                },
            )
        }
    }

    private fun Throwable.asNuvio115Error(): Nuvio115Error =
        this as? Nuvio115Error ?: Nuvio115Error.Upstream("索引扫描中断：${message ?: javaClass.simpleName}")

    private suspend fun scan(settings: Nuvio115Settings): Int {
        val files = mutableListOf<OpenListFile>()
        val warnings = mutableListOf<String>()
        // The root listing is the reachability + token + path check: if it fails, stop right there
        // so the user sees one precise reason instead of an empty walk that "found nothing".
        walk(settings, ROOT, 0, files, warnings)
        val videos = files.filter { it.name.extension() in VIDEO_EXT }
        val subs = files.filter { it.name.extension() in SUB_EXT }

        val index = Nuvio115Index.load()
            .mapValues { it.value.toMutableList() }
            .toMutableMap()
        val indexedPaths = index.values.flatMap { entries -> entries.map { it.path } }.toSet()
        val pending = mutableListOf<Nuvio115Pending>()

        for (video in videos) {
            if (video.path in indexedPaths) continue
            val parsed = parseRelease(video.name)
            if (parsed.title.isBlank()) {
                pending += Nuvio115Pending(video.path, video.name, reason = "unparseable filename")
                continue
            }
            val episode = parseEpisode(video.name)
            val lookup = runCatching { Nuvio115Client.imdbSuggest(parsed.title) }
            val candidates = lookup.getOrNull()
            if (candidates == null) {
                pending += Nuvio115Pending(
                    path = video.path,
                    name = video.name,
                    title = parsed.title,
                    year = parsed.year,
                    reason = "lookup failed: ${lookup.exceptionOrNull()?.message}",
                )
                continue
            }
            val matched = match(parsed.title, parsed.year, candidates, series = episode != null)
            val hit = matched.first
            if (hit == null) {
                pending += Nuvio115Pending(
                    path = video.path,
                    name = video.name,
                    title = parsed.title,
                    year = parsed.year,
                    reason = "ambiguous",
                    candidates = matched.second.map { candidate -> "${candidate.id} ${candidate.title} (${candidate.year ?: "-"})" },
                )
                continue
            }
            val key = if (episode != null) {
                "${hit.id}:${episode.first}:${episode.second}"
            } else {
                hit.id
            }
            val label = if (episode != null) {
                "${hit.title} S${pad2(episode.first)}E${pad2(episode.second)}" + qualitySuffix(parsed.quality)
            } else {
                "${hit.title} (${hit.year ?: parsed.year ?: ""})".trim() + qualitySuffix(parsed.quality)
            }
            val entry = Nuvio115Entry(
                path = video.path,
                title = label,
                subs = subsFor(video.path, subs),
            )
            val existing = index[key] ?: mutableListOf()
            if (existing.none { it.path == video.path }) existing += entry
            index[key] = existing
        }

        // Drop entries whose file disappeared from the mount.
        val presentPaths = videos.map { it.path }.toSet()
        val cleaned = index.mapValues { (_, entries) -> entries.filter { it.path in presentPaths } }
            .filterValues { it.isNotEmpty() }
        Nuvio115Index.save(cleaned)
        Nuvio115Index.savePending(pending)
        lastSummary = Nuvio115ScanSummary(
            videoFiles = videos.size,
            subtitleFiles = subs.size,
            indexedKeys = cleaned.size,
            pendingFiles = pending.size,
            unparseable = pending.count { it.reason == "unparseable filename" },
            lookupFailed = pending.count { it.reason.startsWith("lookup failed") },
            ambiguous = pending.count { it.reason == "ambiguous" },
            folderWarnings = warnings.toList(),
        )
        return cleaned.size
    }

    private suspend fun walk(
        settings: Nuvio115Settings,
        path: String,
        depth: Int,
        out: MutableList<OpenListFile>,
        warnings: MutableList<String> = mutableListOf(),
    ) {
        val items = try {
            Nuvio115Client.list(settings, path)
        } catch (error: Nuvio115Error) {
            // The root is the real target: its failure is the scan's failure. A sub-folder that
            // cannot be listed only costs itself, so the rest of the library still indexes.
            if (depth == 0) throw error
            warnings += "${path.substringAfterLast('/')}: ${error.message}"
            emptyList()
        }
        for (item in items) {
            if (item.isDir) {
                if (depth < MAX_DEPTH) walk(settings, item.path, depth + 1, out, warnings)
            } else {
                val ext = item.name.extension()
                if (ext in VIDEO_EXT || ext in SUB_EXT) out += item
            }
        }
    }

    private fun subsFor(videoPath: String, subs: List<OpenListFile>): List<Nuvio115Sub> {
        val videoName = videoPath.substringAfterLast('/')
        val stem = videoName.substringBeforeLast('.', videoName).lowercase()
        val dir = videoPath.substringBeforeLast('/', "")
        return subs.mapNotNull { sub ->
            val subStem = sub.name.substringBeforeLast('.', sub.name).lowercase()
            val sameStem = subStem == stem || subStem.startsWith(stem + ".") || subStem.startsWith(stem + "_")
            val sameFolder = dir.isNotEmpty() && dir != ROOT && sub.path.startsWith("$dir/")
            if (!sameStem && !sameFolder) return@mapNotNull null
            Nuvio115Sub(path = sub.path, lang = subLanguage(sub.name), name = sub.name)
        }
    }

    internal fun subLanguage(name: String): String {
        val low = name.lowercase()
        if (listOf(".zh", ".chi", "chs", "cht", "中文", "简体", "繁体", ".cn").any { it in low }) return "chi"
        if (".en" in low || "eng" in low || "english" in low) return "eng"
        if (".fre" in low || "français" in low || "french" in low) return "fre"
        if (".ja" in low || "jpn" in low) return "jpn"
        if (".ko" in low || "kor" in low) return "kor"
        return "und"
    }

    internal fun parseEpisode(name: String): Pair<Int, Int>? {
        val stem = name.substringBeforeLast('.', name)
        episodeSxE.find(stem)?.let { return it.groupValues[1].toInt() to it.groupValues[2].toInt() }
        episodeNxN.find(stem)?.let { return it.groupValues[1].toInt() to it.groupValues[2].toInt() }
        episodeCn.find(stem)?.let { return 1 to it.groupValues[1].toInt() }
        return null
    }

    internal data class ParsedRelease(val title: String, val year: Int?, val quality: String)

    internal fun parseRelease(name: String): ParsedRelease {
        val full = name.substringBeforeLast('.', name)
        var stem = full
        episodeCut.find(stem)?.let { match -> stem = stem.substring(0, match.range.first) }
        val yearMatch = yearRegex.find(stem)
        val titleRaw: String
        val year: Int?
        if (yearMatch != null) {
            titleRaw = stem.substring(0, yearMatch.range.first)
            year = yearMatch.groupValues[1].toIntOrNull()
        } else {
            titleRaw = stem
            year = null
        }
        val title = spaces.replace(separators.replace(titleRaw, " "), " ").trim(' ', '-')
        val quality = qualityLabels.filter { (pattern, _) -> Regex(pattern, RegexOption.IGNORE_CASE).containsMatchIn(full) }
            .map { it.second }
        return ParsedRelease(title, year, quality.joinToString(" "))
    }

    private fun qualitySuffix(quality: String): String = if (quality.isBlank()) "" else " $quality"

    private val qualityLabels = listOf(
        "2160p" to "2160p",
        "1080p" to "1080p",
        "720p" to "720p",
        "\\bDV\\b" to "DV",
        "HDR10\\+?|\\bHDR\\b" to "HDR",
        "DDP5\\.1" to "DDP5.1",
        "TrueHD" to "TrueHD",
        "Atmos" to "Atmos",
        "H\\.?265|HEVC" to "H.265",
        "H\\.?264|AVC" to "H.264",
        "WEB-DL" to "WEB-DL",
        "BluRay" to "BluRay",
        "REMUX" to "REMUX",
    )

    private fun norm(value: String): String = nonAlnum.replace(value.lowercase(), "")

    /** Returns (match, ambiguous candidates). Ambiguity is never written into the index. */
    internal fun match(
        title: String,
        year: Int?,
        candidates: List<ImdbCandidate>,
        series: Boolean,
    ): Pair<ImdbCandidate?, List<ImdbCandidate>> {
        knownAliases[title.trim().lowercase()]?.let { return it to emptyList() }
        var pool = candidates
        if (series) {
            val tv = candidates.filter { it.kind == "tvSeries" || it.kind == "tvMiniSeries" }
            val exactTv = tv.filter { norm(it.title) == norm(title) }
            if (exactTv.size == 1) return exactTv[0] to emptyList()
            if (exactTv.size > 1) {
                val byYear = if (year != null) exactTv.filter { it.year != null && kotlin.math.abs(it.year - year) <= 1 } else emptyList()
                if (byYear.size == 1) return byYear[0] to emptyList()
                return null to exactTv
            }
            pool = tv.ifEmpty { candidates }
        }
        val exact = pool.filter { norm(it.title) == norm(title) && (year == null || it.year == year) }
        if (exact.size == 1) return exact[0] to emptyList()
        if (exact.size > 1) return null to exact
        val loose = if (year != null) {
            pool.filter {
                it.year == year && (norm(title) in norm(it.title) || norm(it.title) in norm(title))
            }
        } else {
            emptyList()
        }
        if (loose.size == 1) return loose[0] to emptyList()
        return null to pool.take(5)
    }

    private fun pad2(value: Int): String = if (value < 10) "0$value" else value.toString()

    private fun String.extension(): String {
        val index = lastIndexOf('.')
        return if (index >= 0) substring(index).lowercase() else ""
    }
}
