package com.nuvio.app.features.search

import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.PosterShape
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/**
 * Personal-build filter surface backed by the TMDB Discover endpoint.
 *
 * Every dropdown maps to one Discover query parameter, so the filters combine freely:
 * media type (movie/tv), genre, origin country, original language, year, minimum rating, sort.
 * The API key comes from the existing TMDB settings screen (bebe fills it in the app); when it is
 * blank the UI shows a prompt and no request is made.
 */
enum class TmdbDiscoverMediaType(val key: String, val label: String) {
    Movie("movie", "电影"),
    Tv("tv", "剧集"),
}

enum class TmdbDiscoverSort(val key: String, val label: String) {
    Popularity("popularity.desc", "热度倒序"),
    RatingDesc("vote_average.desc", "评分倒序"),
    RatingAsc("vote_average.asc", "评分正序"),
    Newest("date.desc", "最新"),
}

data class TmdbDiscoverOption(val key: String, val label: String)

data class TmdbPersonOption(val id: Int, val name: String)

data class TmdbDiscoverState(
    val mediaType: TmdbDiscoverMediaType = TmdbDiscoverMediaType.Movie,
    val genreId: Int? = null,
    val keywordLabel: String? = null,
    val keywordId: Int? = null,
    val keywordError: String? = null,
    val countryCode: String? = null,
    val languageCode: String? = null,
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
    val ratingFrom: Int? = null,
    val ratingTo: Int? = null,
    val tvStatus: Int? = null,
    val runtimeMax: Int? = null,
    val personId: Int? = null,
    val personName: String? = null,
    val personQuery: String = "",
    val personOptions: List<TmdbPersonOption> = emptyList(),
    val resolving: Boolean = false,
    val sort: TmdbDiscoverSort = TmdbDiscoverSort.Popularity,
    val items: List<MetaPreview> = emptyList(),
    val page: Int = 0,
    val totalPages: Int = 0,
    val isLoading: Boolean = false,
    val apiKeyMissing: Boolean = false,
    val error: String? = null,
) {
    val canLoadMore: Boolean
        get() = !isLoading && page in 1 until totalPages

    /** A keyword label is chosen but its TMDB id is still being resolved. */
    val isResolvingKeyword: Boolean
        get() = resolving && keywordLabel != null && keywordId == null
}

internal object TmdbDiscoverOptions {
    private val all = TmdbDiscoverOption("", "全部")

    val genresByType: Map<TmdbDiscoverMediaType, List<TmdbDiscoverOption>> = mapOf(
        TmdbDiscoverMediaType.Movie to listOf(
            TmdbDiscoverOption("28", "动作"),
            TmdbDiscoverOption("12", "冒险"),
            TmdbDiscoverOption("16", "动画"),
            TmdbDiscoverOption("35", "喜剧"),
            TmdbDiscoverOption("80", "犯罪"),
            TmdbDiscoverOption("99", "纪录"),
            TmdbDiscoverOption("18", "剧情"),
            TmdbDiscoverOption("10751", "家庭"),
            TmdbDiscoverOption("14", "奇幻"),
            TmdbDiscoverOption("36", "历史"),
            TmdbDiscoverOption("27", "恐怖"),
            TmdbDiscoverOption("10402", "音乐"),
            TmdbDiscoverOption("9648", "悬疑"),
            TmdbDiscoverOption("10749", "爱情"),
            TmdbDiscoverOption("878", "科幻"),
            TmdbDiscoverOption("10770", "电视电影"),
            TmdbDiscoverOption("53", "惊悚"),
            TmdbDiscoverOption("10752", "战争"),
            TmdbDiscoverOption("37", "西部"),
        ),
        TmdbDiscoverMediaType.Tv to listOf(
            TmdbDiscoverOption("10759", "动作冒险"),
            TmdbDiscoverOption("16", "动画"),
            TmdbDiscoverOption("35", "喜剧"),
            TmdbDiscoverOption("80", "犯罪"),
            TmdbDiscoverOption("99", "纪录"),
            TmdbDiscoverOption("18", "剧情"),
            TmdbDiscoverOption("10751", "家庭"),
            TmdbDiscoverOption("10762", "儿童"),
            TmdbDiscoverOption("9648", "悬疑"),
            TmdbDiscoverOption("10763", "新闻"),
            TmdbDiscoverOption("10764", "真人秀"),
            TmdbDiscoverOption("10765", "科幻奇幻"),
            TmdbDiscoverOption("10766", "肥皂剧"),
            TmdbDiscoverOption("10767", "脱口秀"),
            TmdbDiscoverOption("10768", "战争政治"),
            TmdbDiscoverOption("37", "西部"),
        ),
    )

    /** Domestic first, then the usual foreign markets. Values are ISO 3166-1 alpha-2. */
    val countries: List<TmdbDiscoverOption> = listOf(
        all,
        TmdbDiscoverOption("CN", "中国大陆"),
        TmdbDiscoverOption("HK", "中国香港"),
        TmdbDiscoverOption("TW", "中国台湾"),
        TmdbDiscoverOption("MO", "中国澳门"),
        TmdbDiscoverOption("JP", "日本"),
        TmdbDiscoverOption("KR", "韩国"),
        TmdbDiscoverOption("US", "美国"),
        TmdbDiscoverOption("GB", "英国"),
        TmdbDiscoverOption("FR", "法国"),
        TmdbDiscoverOption("DE", "德国"),
        TmdbDiscoverOption("IT", "意大利"),
        TmdbDiscoverOption("ES", "西班牙"),
        TmdbDiscoverOption("RU", "俄罗斯"),
        TmdbDiscoverOption("IN", "印度"),
        TmdbDiscoverOption("TH", "泰国"),
        TmdbDiscoverOption("CA", "加拿大"),
        TmdbDiscoverOption("AU", "澳大利亚"),
        TmdbDiscoverOption("BR", "巴西"),
        TmdbDiscoverOption("MX", "墨西哥"),
        TmdbDiscoverOption("AR", "阿根廷"),
        TmdbDiscoverOption("TR", "土耳其"),
        TmdbDiscoverOption("PL", "波兰"),
        TmdbDiscoverOption("NL", "荷兰"),
        TmdbDiscoverOption("SE", "瑞典"),
        TmdbDiscoverOption("NO", "挪威"),
        TmdbDiscoverOption("DK", "丹麦"),
        TmdbDiscoverOption("FI", "芬兰"),
        TmdbDiscoverOption("BE", "比利时"),
        TmdbDiscoverOption("CH", "瑞士"),
        TmdbDiscoverOption("AT", "奥地利"),
        TmdbDiscoverOption("IE", "爱尔兰"),
        TmdbDiscoverOption("IL", "以色列"),
        TmdbDiscoverOption("IR", "伊朗"),
        TmdbDiscoverOption("EG", "埃及"),
        TmdbDiscoverOption("ZA", "南非"),
        TmdbDiscoverOption("VN", "越南"),
        TmdbDiscoverOption("SG", "新加坡"),
        TmdbDiscoverOption("MY", "马来西亚"),
        TmdbDiscoverOption("ID", "印度尼西亚"),
        TmdbDiscoverOption("PH", "菲律宾"),
        TmdbDiscoverOption("NZ", "新西兰"),
    )

    /** ISO 639-1 codes accepted by `with_original_language`. */
    val languages: List<TmdbDiscoverOption> = listOf(
        all,
        TmdbDiscoverOption("zh", "中文"),
        TmdbDiscoverOption("ja", "日语"),
        TmdbDiscoverOption("ko", "韩语"),
        TmdbDiscoverOption("en", "英语"),
        TmdbDiscoverOption("fr", "法语"),
        TmdbDiscoverOption("de", "德语"),
        TmdbDiscoverOption("es", "西班牙语"),
        TmdbDiscoverOption("it", "意大利语"),
        TmdbDiscoverOption("ru", "俄语"),
        TmdbDiscoverOption("pt", "葡萄牙语"),
        TmdbDiscoverOption("hi", "印地语"),
        TmdbDiscoverOption("th", "泰语"),
        TmdbDiscoverOption("vi", "越南语"),
        TmdbDiscoverOption("id", "印尼语"),
        TmdbDiscoverOption("tr", "土耳其语"),
        TmdbDiscoverOption("ar", "阿拉伯语"),
    )

    /**
     * 细分标签维度（TMDB keywords / `with_keywords`），直接用 TMDB 英文关键词原文（bebe 定版）：
     * 选中后 App 用 bebe 自己的 Key 调 `/search/keyword?query=<原文>` 解析出真实 id 再筛选，
     * 解析不到就在界面上如实标注，不编造 id，不会假装筛出结果。
     */
    val keywordLabels: List<String> = listOf(
        "wuxia", "xianxia", "costume drama", "court intrigue", "martial arts", "espionage",
        "police procedural", "urban", "youth", "school", "workplace", "medical", "legal",
        "military", "period piece", "republic of china", "apocalypse", "zombie", "kaiju",
        "superhero", "road movie", "slice of life", "dark comedy", "gay", "bisexual",
        "transgender", "queer", "boys' love", "girls' love",
    )

    val keywordOptions: List<TmdbDiscoverOption> =
        listOf(all) + keywordLabels.map { TmdbDiscoverOption(it, it) }

    val ratingsFrom: List<TmdbDiscoverOption> =
        listOf(all) + (1..9).map { TmdbDiscoverOption(it.toString(), "$it 分以上") }

    val ratingsTo: List<TmdbDiscoverOption> =
        listOf(all) + (9 downTo 1).map { TmdbDiscoverOption(it.toString(), "$it 分以下") }

    /** TMDB `with_status` for series: 0 Returning, 1 Planned, 2 In Production, 3 Ended, 4 Canceled. */
    val tvStatuses: List<TmdbDiscoverOption> = listOf(
        all,
        TmdbDiscoverOption("0", "连载中"),
        TmdbDiscoverOption("1", "计划中"),
        TmdbDiscoverOption("2", "制作中"),
        TmdbDiscoverOption("3", "已完结"),
        TmdbDiscoverOption("4", "已取消"),
    )

    /** Movie runtime ceiling in minutes (`with_runtime.lte`). */
    val runtimes: List<TmdbDiscoverOption> = listOf(
        all,
        TmdbDiscoverOption("60", "60 分钟以内"),
        TmdbDiscoverOption("90", "90 分钟以内"),
        TmdbDiscoverOption("120", "120 分钟以内"),
        TmdbDiscoverOption("150", "150 分钟以内"),
        TmdbDiscoverOption("180", "180 分钟以内"),
    )

    val sorts: List<TmdbDiscoverOption> = TmdbDiscoverSort.entries.map {
        TmdbDiscoverOption(it.key, it.label)
    }

    val years: List<TmdbDiscoverOption> = buildList {
        add(all)
        for (year in 2026 downTo 1950) {
            add(TmdbDiscoverOption(year.toString(), year.toString()))
        }
    }

    fun genreOptions(mediaType: TmdbDiscoverMediaType): List<TmdbDiscoverOption> =
        listOf(all) + genresByType[mediaType].orEmpty()
}

internal fun buildTmdbDiscoverUrl(
    state: TmdbDiscoverState,
    page: Int,
    apiKey: String,
): String {
    val endpoint = when (state.mediaType) {
        TmdbDiscoverMediaType.Movie -> "discover/movie"
        TmdbDiscoverMediaType.Tv -> "discover/tv"
    }
    val query = linkedMapOf<String, String>()
    query["language"] = "zh-CN"
    query["include_adult"] = "false"
    query["page"] = page.toString()
    query["sort_by"] = when {
        state.sort == TmdbDiscoverSort.Newest && state.mediaType == TmdbDiscoverMediaType.Movie ->
            "primary_release_date.desc"
        state.sort == TmdbDiscoverSort.Newest && state.mediaType == TmdbDiscoverMediaType.Tv ->
            "first_air_date.desc"
        else -> state.sort.key
    }
    state.genreId?.let { query["with_genres"] = it.toString() }
    state.keywordId?.let { query["with_keywords"] = it.toString() }
    state.countryCode?.let { query["with_origin_country"] = it }
    state.languageCode?.let { query["with_original_language"] = it }
    state.personId?.let { query["with_people"] = it.toString() }
    val dateField = if (state.mediaType == TmdbDiscoverMediaType.Movie) "primary_release_date" else "first_air_date"
    state.yearFrom?.let { query["$dateField.gte"] = "$it-01-01" }
    state.yearTo?.let { query["$dateField.lte"] = "$it-12-31" }
    state.ratingFrom?.let { query["vote_average.gte"] = it.toString() }
    state.ratingTo?.let { query["vote_average.lte"] = it.toString() }
    if (state.ratingFrom != null || state.ratingTo != null) {
        query["vote_count.gte"] = "50"
    }
    if (state.mediaType == TmdbDiscoverMediaType.Tv) {
        state.tvStatus?.let { query["with_status"] = it.toString() }
    } else {
        state.runtimeMax?.let { query["with_runtime.lte"] = it.toString() }
    }
    if (state.sort == TmdbDiscoverSort.RatingDesc || state.sort == TmdbDiscoverSort.RatingAsc) {
        query["vote_count.gte"] = "200"
    }
    return tmdbEncodedUrl(endpoint = endpoint, apiKey = apiKey, query = query)
}

/**
 * TMDB v3 URL with percent-encoded values. `buildTmdbUrl` in TmdbService concatenates values
 * verbatim, which is fine for ASCII but breaks a Chinese keyword or person name, so the search
 * calls (`/search/keyword`, `/search/person`) go through this one.
 */
internal fun tmdbEncodedUrl(endpoint: String, apiKey: String, query: Map<String, String>): String {
    val params = linkedMapOf("api_key" to apiKey)
    query.forEach { (key, value) ->
        if (value.isNotBlank()) params[key] = value
    }
    return buildString {
        append("https://api.themoviedb.org/3/")
        append(endpoint.removePrefix("/"))
        if (params.isNotEmpty()) {
            append("?")
            append(
                params.entries.joinToString("&") { (key, value) ->
                    "$key=" + encodeTmdbValue(value)
                },
            )
        }
    }
}

internal fun encodeTmdbValue(value: String): String {
    val hex = "0123456789ABCDEF"
    val out = StringBuilder()
    for (byte in value.encodeToByteArray()) {
        val code = byte.toInt() and 0xFF
        val ch = code.toChar()
        if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.' || ch == '~') {
            out.append(ch)
        } else {
            out.append('%').append(hex[code shr 4]).append(hex[code and 0xF])
        }
    }
    return out.toString()
}

object TmdbDiscoverRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { ignoreUnknownKeys = true }

    private val _state = MutableStateFlow(TmdbDiscoverState())
    val state: StateFlow<TmdbDiscoverState> = _state.asStateFlow()

    private var started = false
    private var loadJob: Job? = null

    fun ensureLoaded() {
        if (started) return
        started = true
        reload()
    }

    fun setMediaType(value: TmdbDiscoverMediaType) =
        update { it.copy(mediaType = value, genreId = null, tvStatus = null, runtimeMax = null) }

    fun setGenre(id: Int?) = update { it.copy(genreId = id) }

    fun setCountry(code: String?) = update { it.copy(countryCode = code) }

    fun setLanguage(code: String?) = update { it.copy(languageCode = code) }

    fun setYearFrom(year: Int?) = update { it.copy(yearFrom = year) }

    fun setYearTo(year: Int?) = update { it.copy(yearTo = year) }

    fun setRatingFrom(rating: Int?) = update { it.copy(ratingFrom = rating) }

    fun setRatingTo(rating: Int?) = update { it.copy(ratingTo = rating) }

    fun setTvStatus(status: Int?) = update { it.copy(tvStatus = status) }

    fun setRuntimeMax(minutes: Int?) = update { it.copy(runtimeMax = minutes) }

    fun setSort(sort: TmdbDiscoverSort) = update { it.copy(sort = sort) }

    fun setPersonQuery(value: String) {
        _state.value = _state.value.copy(personQuery = value)
    }

    fun clearPerson() =
        update { it.copy(personId = null, personName = null, personOptions = emptyList(), personQuery = "") }

    fun setPerson(option: TmdbPersonOption?) =
        update { it.copy(personId = option?.id, personName = option?.name, personOptions = emptyList(), personQuery = "") }

    /**
     * Resolves a keyword label to a TMDB keyword id (`/search/keyword`) and reloads. A blank label
     * clears the keyword. When TMDB has no match the label is dropped and
     * [TmdbDiscoverState.keywordError] says so — the filter is never left pointing at an id that
     * does not exist.
     */
    fun setKeyword(label: String?) {
        val trimmed = label?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            update { it.copy(keywordLabel = null, keywordId = null, keywordError = null) }
            return
        }
        val apiKey = TmdbSettingsRepository.effectiveApiKey().trim()
        _state.value = _state.value.copy(
            keywordLabel = trimmed,
            keywordId = null,
            keywordError = null,
            resolving = true,
            items = emptyList(),
            page = 0,
            totalPages = 0,
            error = null,
        )
        if (apiKey.isEmpty()) {
            _state.value = _state.value.copy(resolving = false, apiKeyMissing = true)
            return
        }
        loadJob?.cancel()
        loadJob = scope.launch {
            val resolved = runCatching { resolveKeyword(trimmed, apiKey) }.getOrNull()
            if (resolved == null) {
                _state.value = _state.value.copy(
                    resolving = false,
                    keywordId = null,
                    keywordLabel = null,
                    keywordError = "TMDB 没有“$trimmed”这个关键词，换成别的词或标签试试。",
                )
                return@launch
            }
            _state.value = _state.value.copy(
                resolving = false,
                keywordId = resolved.first,
                keywordLabel = resolved.second,
                keywordError = null,
            )
            reload()
        }
    }

    /** Looks up cast/crew by name so the picker can offer real people for `with_people`. */
    fun searchPerson() {
        val query = _state.value.personQuery.trim()
        if (query.isEmpty()) return
        val apiKey = TmdbSettingsRepository.effectiveApiKey().trim()
        if (apiKey.isEmpty()) {
            _state.value = _state.value.copy(apiKeyMissing = true)
            return
        }
        loadJob?.cancel()
        _state.value = _state.value.copy(resolving = true)
        loadJob = scope.launch {
            val options = runCatching { searchPeople(query, apiKey) }.getOrDefault(emptyList())
            _state.value = _state.value.copy(resolving = false, personOptions = options)
        }
    }

    private suspend fun resolveKeyword(label: String, apiKey: String): Pair<Int, String>? {
        val url = tmdbEncodedUrl("search/keyword", apiKey, mapOf("query" to label))
        val payload = json.decodeFromString<TmdbKeywordSearchResponse>(httpGetText(url))
        val hit = payload.results.firstOrNull() ?: return null
        return hit.id to hit.name
    }

    private suspend fun searchPeople(query: String, apiKey: String): List<TmdbPersonOption> {
        val url = tmdbEncodedUrl("search/person", apiKey, mapOf("query" to query, "include_adult" to "false"))
        val payload = json.decodeFromString<TmdbPersonSearchResponse>(httpGetText(url))
        return payload.results.take(8).map { TmdbPersonOption(it.id, it.name) }
    }

    private fun update(transform: (TmdbDiscoverState) -> TmdbDiscoverState) {
        val next = transform(_state.value)
        if (next == _state.value) return
        _state.value = next.copy(items = emptyList(), page = 0, totalPages = 0, error = null)
        reload()
    }

    fun reload() {
        loadJob?.cancel()
        val apiKey = TmdbSettingsRepository.effectiveApiKey().trim()
        if (apiKey.isEmpty()) {
            _state.value = _state.value.copy(
                items = emptyList(),
                page = 0,
                totalPages = 0,
                isLoading = false,
                apiKeyMissing = true,
                error = null,
            )
            return
        }
        val snapshot = _state.value.copy(isLoading = true, apiKeyMissing = false, error = null)
        _state.value = snapshot
        loadJob = scope.launch {
            runCatching { fetchPage(snapshot, page = 1, apiKey = apiKey) }
                .onSuccess { result ->
                    _state.value = _state.value.copy(
                        items = result.items,
                        page = 1,
                        totalPages = result.totalPages,
                        isLoading = false,
                        error = null,
                    )
                }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    _state.value = _state.value.copy(isLoading = false, error = error.message ?: "TMDB 请求失败")
                }
        }
    }

    fun loadMore() {
        val current = _state.value
        if (current.isLoading || current.page < 1 || current.page >= current.totalPages) return
        val apiKey = TmdbSettingsRepository.effectiveApiKey().trim()
        if (apiKey.isEmpty()) return
        val nextPage = current.page + 1
        _state.value = current.copy(isLoading = true, error = null)
        loadJob = scope.launch {
            runCatching { fetchPage(current, page = nextPage, apiKey = apiKey) }
                .onSuccess { result ->
                    _state.value = _state.value.copy(
                        items = _state.value.items + result.items,
                        page = nextPage,
                        isLoading = false,
                        error = null,
                    )
                }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    _state.value = _state.value.copy(isLoading = false, error = error.message ?: "TMDB 请求失败")
                }
        }
    }

    private suspend fun fetchPage(
        state: TmdbDiscoverState,
        page: Int,
        apiKey: String,
    ): TmdbDiscoverPage {
        val url = buildTmdbDiscoverUrl(state = state, page = page, apiKey = apiKey)
        val body = httpGetText(url)
        val payload = json.decodeFromString<TmdbDiscoverResponse>(body)
        return TmdbDiscoverPage(
            items = payload.results.map { item -> item.toMetaPreview(state.mediaType) },
            totalPages = payload.totalPages,
        )
    }
}

private data class TmdbDiscoverPage(
    val items: List<MetaPreview>,
    val totalPages: Int,
)

@Serializable
private data class TmdbDiscoverResponse(
    val page: Int = 1,
    val results: List<TmdbDiscoverItem> = emptyList(),
    @SerialName("total_pages") val totalPages: Int = 0,
)

@Serializable
private data class TmdbDiscoverItem(
    val id: Int = 0,
    val title: String? = null,
    val name: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("first_air_date") val firstAirDate: String? = null,
    val overview: String? = null,
    @SerialName("vote_average") val voteAverage: Double? = null,
    @SerialName("vote_count") val voteCount: Int? = null,
    @SerialName("original_language") val originalLanguage: String? = null,
)

@Serializable
private data class TmdbKeywordSearchResponse(
    val results: List<TmdbKeywordHit> = emptyList(),
)

@Serializable
private data class TmdbKeywordHit(
    val id: Int = 0,
    val name: String = "",
)

@Serializable
private data class TmdbPersonSearchResponse(
    val results: List<TmdbPersonHit> = emptyList(),
)

@Serializable
private data class TmdbPersonHit(
    val id: Int = 0,
    val name: String = "",
)

private fun TmdbDiscoverItem.toMetaPreview(mediaType: TmdbDiscoverMediaType): MetaPreview {
    val date = (releaseDate ?: firstAirDate)?.takeIf { it.isNotBlank() }
    val year = date?.take(4)?.takeIf { it.length == 4 }
    val rating = voteAverage
        ?.takeIf { it > 0.0 }
        ?.let { value -> ((value * 10).roundToInt() / 10.0).toString() }
    return MetaPreview(
        id = "tmdb:$id",
        type = if (mediaType == TmdbDiscoverMediaType.Movie) "movie" else "series",
        name = title ?: name ?: "",
        poster = posterPath?.let { path -> "https://image.tmdb.org/t/p/w342$path" },
        posterShape = PosterShape.Poster,
        description = overview?.takeIf { it.isNotBlank() },
        releaseInfo = year,
        rawReleaseDate = date,
        voteCount = voteCount,
        imdbRating = rating,
        language = originalLanguage,
    )
}
