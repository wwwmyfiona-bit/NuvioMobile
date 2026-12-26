package com.nuvio.app.features.search

import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.PosterShape
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.tmdb.buildTmdbUrl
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
    Popularity("popularity.desc", "热度"),
    Rating("vote_average.desc", "评分"),
    Newest("date.desc", "最新"),
}

data class TmdbDiscoverOption(val key: String, val label: String)

data class TmdbDiscoverState(
    val mediaType: TmdbDiscoverMediaType = TmdbDiscoverMediaType.Movie,
    val genreId: Int? = null,
    val countryCode: String? = null,
    val languageCode: String? = null,
    val year: Int? = null,
    val minRating: Int? = null,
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
    )

    val ratings: List<TmdbDiscoverOption> = listOf(
        all,
        TmdbDiscoverOption("6", "6 分以上"),
        TmdbDiscoverOption("7", "7 分以上"),
        TmdbDiscoverOption("8", "8 分以上"),
        TmdbDiscoverOption("9", "9 分以上"),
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
    state.countryCode?.let { query["with_origin_country"] = it }
    state.languageCode?.let { query["with_original_language"] = it }
    state.year?.let { year ->
        if (state.mediaType == TmdbDiscoverMediaType.Movie) {
            query["primary_release_year"] = year.toString()
        } else {
            query["first_air_date_year"] = year.toString()
        }
    }
    state.minRating?.let { rating ->
        query["vote_average.gte"] = rating.toString()
        query["vote_count.gte"] = "50"
    }
    if (state.sort == TmdbDiscoverSort.Rating) {
        query["vote_count.gte"] = "200"
    }
    return buildTmdbUrl(endpoint = endpoint, apiKey = apiKey, query = query)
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

    fun setMediaType(value: TmdbDiscoverMediaType) = update { it.copy(mediaType = value, genreId = null) }

    fun setGenre(id: Int?) = update { it.copy(genreId = id) }

    fun setCountry(code: String?) = update { it.copy(countryCode = code) }

    fun setLanguage(code: String?) = update { it.copy(languageCode = code) }

    fun setYear(year: Int?) = update { it.copy(year = year) }

    fun setMinRating(rating: Int?) = update { it.copy(minRating = rating) }

    fun setSort(sort: TmdbDiscoverSort) = update { it.copy(sort = sort) }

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
