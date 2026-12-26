package com.nuvio.app.features.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioDropdownChip
import com.nuvio.app.core.ui.NuvioDropdownOption
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.PosterGridRow
import com.nuvio.app.features.tmdb.TmdbSettingsRepository

/**
 * Filter block for the Search tab (shown while the search field is empty), above the addon-based
 * Discover rows. Additive: the existing addon discover/catalog flow is untouched.
 */
internal fun LazyListScope.tmdbDiscoverContent(
    columns: Int,
    watchedKeys: Set<String>,
    fullyWatchedSeriesKeys: Set<String>,
    onPosterClick: ((MetaPreview) -> Unit)?,
    onPosterLongClick: ((MetaPreview) -> Unit)?,
) {
    item(key = "tmdb_discover_block") {
        TmdbDiscoverBlock(
            columns = columns,
            watchedKeys = watchedKeys,
            fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
            onPosterClick = onPosterClick,
            onPosterLongClick = onPosterLongClick,
        )
    }
}

@Composable
private fun TmdbDiscoverBlock(
    columns: Int,
    watchedKeys: Set<String>,
    fullyWatchedSeriesKeys: Set<String>,
    onPosterClick: ((MetaPreview) -> Unit)?,
    onPosterLongClick: ((MetaPreview) -> Unit)?,
) {
    val state by TmdbDiscoverRepository.state.collectAsStateWithLifecycle()
    val tmdbSettings by TmdbSettingsRepository.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { TmdbDiscoverRepository.ensureLoaded() }
    // Re-run when bebe fills or changes the TMDB key in Settings → Integrations → TMDB.
    LaunchedEffect(tmdbSettings.apiKey) { TmdbDiscoverRepository.reload() }

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "TMDB 筛选",
            modifier = Modifier.padding(horizontal = 16.dp),
            style = MaterialTheme.typography.titleMedium.copy(
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            ),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NuvioDropdownChip(
                title = "媒体类型",
                label = state.mediaType.label,
                selectedKey = state.mediaType.key,
                options = TmdbDiscoverMediaType.entries.map { NuvioDropdownOption(it.key, it.label) },
                onSelected = { option ->
                    TmdbDiscoverMediaType.entries
                        .firstOrNull { it.key == option.key }
                        ?.let(TmdbDiscoverRepository::setMediaType)
                },
            )
            NuvioDropdownChip(
                title = "类型",
                label = TmdbDiscoverOptions.genreOptions(state.mediaType)
                    .firstOrNull { it.key == (state.genreId?.toString() ?: "") }
                    ?.label ?: "全部",
                selectedKey = state.genreId?.toString() ?: "",
                options = TmdbDiscoverOptions.genreOptions(state.mediaType).map { NuvioDropdownOption(it.key, it.label) },
                onSelected = { option -> TmdbDiscoverRepository.setGenre(option.key.toIntOrNull()) },
            )
            NuvioDropdownChip(
                title = "国家/地区",
                label = TmdbDiscoverOptions.countries
                    .firstOrNull { it.key == (state.countryCode ?: "") }
                    ?.label ?: "全部",
                selectedKey = state.countryCode ?: "",
                options = TmdbDiscoverOptions.countries.map { NuvioDropdownOption(it.key, it.label) },
                onSelected = { option ->
                    TmdbDiscoverRepository.setCountry(option.key.takeIf { it.isNotBlank() })
                },
            )
            NuvioDropdownChip(
                title = "语言",
                label = TmdbDiscoverOptions.languages
                    .firstOrNull { it.key == (state.languageCode ?: "") }
                    ?.label ?: "全部",
                selectedKey = state.languageCode ?: "",
                options = TmdbDiscoverOptions.languages.map { NuvioDropdownOption(it.key, it.label) },
                onSelected = { option ->
                    TmdbDiscoverRepository.setLanguage(option.key.takeIf { it.isNotBlank() })
                },
            )
            NuvioDropdownChip(
                title = "年份",
                label = state.year?.toString() ?: "全部",
                selectedKey = state.year?.toString() ?: "",
                options = TmdbDiscoverOptions.years.map { NuvioDropdownOption(it.key, it.label) },
                onSelected = { option -> TmdbDiscoverRepository.setYear(option.key.toIntOrNull()) },
            )
            NuvioDropdownChip(
                title = "评分",
                label = TmdbDiscoverOptions.ratings
                    .firstOrNull { it.key == (state.minRating?.toString() ?: "") }
                    ?.label ?: "全部",
                selectedKey = state.minRating?.toString() ?: "",
                options = TmdbDiscoverOptions.ratings.map { NuvioDropdownOption(it.key, it.label) },
                onSelected = { option -> TmdbDiscoverRepository.setMinRating(option.key.toIntOrNull()) },
            )
            NuvioDropdownChip(
                title = "排序",
                label = state.sort.label,
                selectedKey = state.sort.key,
                options = TmdbDiscoverOptions.sorts.map { NuvioDropdownOption(it.key, it.label) },
                onSelected = { option ->
                    TmdbDiscoverSort.entries
                        .firstOrNull { it.key == option.key }
                        ?.let(TmdbDiscoverRepository::setSort)
                },
            )
        }

        when {
            state.apiKeyMissing -> {
                Text(
                    text = "未填写 TMDB API Key：请到 设置 → 集成 → TMDB 填入后返回，本区会自动加载。",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            state.isLoading && state.items.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    NuvioLoadingIndicator(modifier = Modifier.size(22.dp))
                }
            }

            state.items.isEmpty() -> {
                Text(
                    text = state.error ?: "没有符合当前筛选条件的结果。",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            else -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    state.items.chunked(columns.coerceAtLeast(1)).forEach { row ->
                        PosterGridRow(
                            items = row,
                            columns = columns,
                            watchedKeys = watchedKeys,
                            fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
                            onPosterClick = onPosterClick,
                            onPosterLongClick = onPosterLongClick,
                        )
                    }
                    if (state.canLoadMore) {
                        Text(
                            text = if (state.isLoading) "加载中…" else "加载更多",
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !state.isLoading) {
                                    TmdbDiscoverRepository.loadMore()
                                }
                                .padding(vertical = 12.dp),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else if (state.error != null) {
                        Text(
                            text = state.error ?: "",
                            modifier = Modifier.padding(vertical = 8.dp),
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
