package com.nuvio.app.core.poster

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 海报目录单选：任一时刻只启用一家来源。 */
enum class PosterCatalogSource(val key: String) {
    /** TMDB 官方海报（中文标题/中文海报优先，zh-CN）。 */
    Tmdb("tmdb"),

    /** 其它来源：设置里的自定义海报 URL 模板（RPDB 等）。 */
    Other("other");

    companion object {
        fun fromKey(value: String?): PosterCatalogSource =
            entries.firstOrNull { it.key == value?.trim()?.lowercase() } ?: Tmdb
    }
}

/**
 * 海报目录设置：单选并持久化；切到 TMDB 时自定义海报 URL 模板整体停用（不会两路同时出图），
 * 切到其它来源时才启用自定义模板。重启 App 后从本地存储恢复选项。
 */
object PosterCatalogRepository {
    private val _source = MutableStateFlow(PosterCatalogSource.Tmdb)
    val source: StateFlow<PosterCatalogSource> = _source.asStateFlow()

    private var hasLoaded = false

    fun ensureLoaded() {
        if (hasLoaded) return
        loadFromDisk()
    }

    fun onProfileChanged() {
        loadFromDisk()
    }

    fun clearLocalState() {
        hasLoaded = false
        _source.value = PosterCatalogSource.Tmdb
    }

    fun current(): PosterCatalogSource {
        ensureLoaded()
        return _source.value
    }

    fun setSource(value: PosterCatalogSource) {
        ensureLoaded()
        if (_source.value == value) return
        _source.value = value
        CustomPosterUrlStorage.saveCatalogSource(value.key)
        com.nuvio.app.features.home.HomeRepository.applyCurrentSettings()
    }

    /** 其它来源的搜索海报模板；选 TMDB 时为空（由 TMDB 中文海报接管）。 */
    fun searchPosterPattern(): String = CustomPosterUrlRepository.patternForScreen(CustomPosterScreen.SEARCH)

    private fun loadFromDisk() {
        hasLoaded = true
        _source.value = PosterCatalogSource.fromKey(CustomPosterUrlStorage.loadCatalogSource())
    }
}
