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
    /** 剧集集号（电影/剧场版为 null）；与 season 一起把条目精确对应到文件。 */
    val episode: Int? = null,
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
        val migrated = linkedMapOf<String, MutableList<Nuvio115Entry>>()
        for ((key, entries) in index) {
            val base = key.substringBefore(':')
            for (entry in entries) {
                var next = entry
                if (next.entryId.isBlank()) {
                    next = next.copy(entryId = stableEntryId(next.path))
                    changed = true
                }
                // 以路径（真实文件名/目录名）为准修复季集，其次看标题；旧错键在这里归位。
                val parsed = parseEpisodeFromText(next.path) ?: parseEpisodeFromText(next.title)
                val season = parsed?.first ?: next.season ?: parseSeasonNumber(next.path) ?: parseSeasonNumber(next.title)
                val episode = parsed?.second ?: next.episode
                if (season != null && next.season != season) {
                    next = next.copy(season = season)
                    changed = true
                }
                if (episode != null && next.episode != episode) {
                    next = next.copy(episode = episode)
                    changed = true
                }
                val newKey = if (season != null && episode != null) "$base:$season:$episode" else base
                if (newKey != key) changed = true
                val list = migrated.getOrPut(newKey) { mutableListOf() }
                if (list.none { it.path == next.path }) list += next
            }
        }
        if (!changed) return true
        return runCatching {
            save(migrated.mapValues { it.value.toList() })
            true
        }.getOrElse { false }
    }

    /** 按季拆条目：返回 季号 -> 条目列表（无季号条目归到 null 季）。兼容传基础 tt 键或完整键。 */
    fun seasonsFor(mediaKey: String): Map<Int?, List<Nuvio115Entry>> {
        val index = load()
        val base = mediaKey.substringBefore(':')
        val entries = index.filterKeys { it == mediaKey || it.startsWith("$base:") }.values.flatten()
        return entries.groupBy { it.season }
    }

    internal fun stableEntryId(path: String): String = "p" + kotlin.math.abs(path.hashCode()).toString(16)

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
    fun entriesMatchingTitle(
        title: String,
        season: Int?,
        episode: Int?,
        series: Boolean = season != null || episode != null,
    ): List<Nuvio115Entry> {
        val wanted = normalizeTitle(title)
        if (wanted.isBlank()) return emptyList()
        return load().values.flatten().filter { entry ->
            val parsed = parseEntry(entry)
            val matchesName = parsed.titleNorm == wanted ||
                (parsed.titleNorm.length >= 3 && (wanted in parsed.titleNorm || parsed.titleNorm in wanted)) ||
                (parsed.fileNorm.length >= 3 && (wanted in parsed.fileNorm || parsed.fileNorm in wanted))
            if (!matchesName) return@filter false
            if (series) {
                // 剧集必须按季精确匹配：季号未知的条目（电影/剧场版）不参与，多季绝不整包混在一起
                val wantSeason = season ?: return@filter false
                parsed.season == wantSeason && (episode == null || parsed.episode == episode)
            } else {
                // 电影请求只匹配电影条目（无季无集），不把剧集集数当电影
                parsed.season == null && parsed.episode == null
            }
        }
    }

    private val episodeMarker = Regex(
        "(?i)(?:[Ss]\\d{1,2}[Ee]\\d{1,3}|第\\s*[0-9一二三四五六七八九十百零两]+\\s*[集话話]|" +
            "第\\s*[0-9一二三四五六七八九十百零两]+\\s*[季部]|season[ ._-]*\\d{1,2}|[Ss]\\d{1,2}(?![0-9]))",
    )

    private fun parseEntry(entry: Nuvio115Entry): ParsedEntry {
        val fromPath = parseEpisodeFromText(entry.path)
        val fromTitle = parseEpisodeFromText(entry.title)
        val season = entry.season ?: fromPath?.first ?: fromTitle?.first
        val episode = entry.episode ?: fromPath?.second ?: fromTitle?.second
        var name = entry.title
        episodeMarker.find(name)?.let { match -> name = name.substring(0, match.range.first) }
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
private val releaseSxE = Regex("[Ss](\\d{1,2})[Ee](\\d{1,3})")
private val releaseNxN = Regex("(?<![0-9])(\\d{1,2})x(\\d{1,3})(?![0-9])")
private val releaseCnEpisode = Regex("第\\s*(\\d{1,3})\\s*[集话話]")
private val releaseCnSeason = Regex("第\\s*([0-9一二三四五六七八九十百零两]+)\\s*[季部]")
private val releaseBareSeason = Regex("(?<![0-9a-zA-Z])[Ss](\\d{1,2})(?![0-9])")
private val releaseSeasonWord = Regex("(?i)\\bseason[ ._-]*(\\d{1,2})\\b")

/** 季号解析：第X季/第X部（中文数字或阿拉伯数字）、S01、Season 2；取不到返回 null。 */
internal fun parseSeasonNumber(text: String): Int? {
    releaseCnSeason.find(text)?.let { return parseChineseNumber(it.groupValues[1]) }
    releaseBareSeason.find(text)?.let { return it.groupValues[1].toIntOrNull() }
    releaseSeasonWord.find(text)?.let { return it.groupValues[1].toIntOrNull() }
    return null
}

/**
 * 集号解析（季, 集）：
 * - S01E02 / 1x02：文件名自带季号，直接采用；
 * - 第02集：季号优先取文件名里的 第X季/Sxx，其次取目录路径里的季号，都没有才按单季剧记第 1 季。
 * 这样多季剧的“第X集”文件会按所在季目录归位，不再全部揉到第一季。
 */
internal fun parseEpisodeFromText(text: String, pathHint: String? = null): Pair<Int, Int>? {
    releaseSxE.find(text)?.let { return it.groupValues[1].toInt() to it.groupValues[2].toInt() }
    releaseNxN.find(text)?.let { return it.groupValues[1].toInt() to it.groupValues[2].toInt() }
    val episode = releaseCnEpisode.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: return null
    val season = parseSeasonNumber(text) ?: pathHint?.let(::parseSeasonNumber) ?: 1
    return season to episode
}

private fun parseChineseNumber(token: String): Int? {
    if (token.isEmpty()) return null
    if (token.all { it.isDigit() }) return token.toIntOrNull()
    val digits = mapOf(
        '零' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
        '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9,
    )
    if (token == "十") return 10
    if ('十' in token) {
        val parts = token.split('十')
        val tens = if (parts[0].isEmpty()) 1 else digits[parts[0][0]] ?: return null
        val ones = if (parts.size > 1 && parts[1].isNotEmpty()) digits[parts[1][0]] ?: return null else 0
        return tens * 10 + ones
    }
    return if (token.length == 1) digits[token[0]] else null
}

internal object Nuvio115Scanner {
    private const val ROOT = "/115/movies"
    private const val MAX_DEPTH = 3
    private const val SCAN_THROTTLE_MS = 30_000L

    private val VIDEO_EXT = setOf(
        ".mkv", ".mp4", ".avi", ".mov", ".wmv", ".ts", ".m2ts", ".webm", ".flv", ".rmvb", ".iso",
    )
    private val SUB_EXT = setOf(".srt", ".ass", ".ssa", ".vtt", ".sub")

    private val episodeCut = Regex(
        "(?i)(?:(?<=[._ -])|^)(?:[Ss]\\d{1,2}[Ee]\\d{1,3}|" +
            "第\\s*[0-9一二三四五六七八九十百零两]+\\s*[季部集话話]|" +
            "season[ ._-]*\\d{1,2}|[Ss]\\d{1,2}(?![0-9])).*$",
    )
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

        val previousByPath = Nuvio115Index.load().values.flatten().associateBy { it.path }
        val pending = mutableListOf<Nuvio115Pending>()
        // 每次扫描按当前文件重建索引：旧错键（如多季揉到第一季）会被归位，不留重复。
        val rebuilt = linkedMapOf<String, MutableList<Nuvio115Entry>>()
        val lookupCache = mutableMapOf<String, Result<List<ImdbCandidate>>>()

        for (video in videos) {
            val parsed = parseRelease(video.name)
            if (parsed.title.isBlank()) {
                pending += Nuvio115Pending(video.path, video.name, reason = "unparseable filename")
                continue
            }
            val episode = parseEpisode(video.name, video.path)
            val lookupKey = parsed.title.lowercase() + "|" + (parsed.year ?: "") + "|" + (episode != null)
            val lookup = lookupCache.getOrPut(lookupKey) { runCatching { Nuvio115Client.imdbSuggest(parsed.title) } }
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
            val previous = previousByPath[video.path]
            val entry = Nuvio115Entry(
                path = video.path,
                title = label,
                subs = subsFor(video.path, subs),
                entryId = previous?.entryId?.takeIf { it.isNotBlank() } ?: Nuvio115Index.stableEntryId(video.path),
                season = episode?.first,
                episode = episode?.second,
                tmdbId = previous?.tmdbId,
                bgmId = previous?.bgmId,
                aliases = previous?.aliases.orEmpty(),
            )
            val existing = rebuilt.getOrPut(key) { mutableListOf() }
            if (existing.none { it.path == video.path }) existing += entry
        }

        val cleaned = rebuilt.mapValues { it.value.toList() }.filterValues { it.isNotEmpty() }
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

    internal fun parseEpisode(name: String, path: String? = null): Pair<Int, Int>? =
        parseEpisodeFromText(name, path)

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
        } else {
            // 电影对电影：同名电影/剧集（甚至同年）并存时，电影请求只从电影类候选里选
            val movies = candidates.filter { it.kind == "movie" || it.kind == "short" || it.kind == "video" }
            if (movies.isNotEmpty()) pool = movies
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
