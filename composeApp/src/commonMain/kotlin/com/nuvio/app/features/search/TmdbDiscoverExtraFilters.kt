package com.nuvio.app.features.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.app.core.ui.NuvioDropdownChip
import com.nuvio.app.core.ui.NuvioDropdownOption

/**
 * Second filter row of the TMDB Discover block: the dimensions that do not fit on the first row.
 *
 * Keyword labels are TMDB keywords (`with_keywords`); the repository resolves the label to a real
 * keyword id through `/search/keyword` with bebe's own key, so a label TMDB does not know reports
 * it instead of filtering to nothing. Cast/crew uses `/search/person` + `with_people`.
 *
 * Not offered here, on purpose: episode count and quality/subtitle availability. TMDB Discover has
 * no parameter for either, so the block says so rather than showing a switch that does nothing.
 */
@Composable
internal fun TmdbDiscoverExtraFilters(state: TmdbDiscoverState) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NuvioDropdownChip(
                title = "关键词（TMDB keywords）",
                label = "关键词：" + (state.keywordLabel ?: "全部"),
                selectedKey = state.keywordLabel ?: "",
                options = TmdbDiscoverOptions.keywordOptions.map { NuvioDropdownOption(it.key, it.label) },
                onSelected = { option ->
                    TmdbDiscoverRepository.setKeyword(option.key.takeIf { it.isNotBlank() })
                },
            )
            NuvioDropdownChip(
                title = "年份从",
                label = "年份从：" + (state.yearFrom?.toString() ?: "不限"),
                selectedKey = state.yearFrom?.toString() ?: "",
                options = TmdbDiscoverOptions.years.map { NuvioDropdownOption(it.key, it.label) },
                onSelected = { option -> TmdbDiscoverRepository.setYearFrom(option.key.toIntOrNull()) },
            )
            NuvioDropdownChip(
                title = "年份到",
                label = "年份到：" + (state.yearTo?.toString() ?: "不限"),
                selectedKey = state.yearTo?.toString() ?: "",
                options = TmdbDiscoverOptions.years.map { NuvioDropdownOption(it.key, it.label) },
                onSelected = { option -> TmdbDiscoverRepository.setYearTo(option.key.toIntOrNull()) },
            )
            NuvioDropdownChip(
                title = "评分从",
                label = "评分从：" + (state.ratingFrom?.let { "$it 分以上" } ?: "不限"),
                selectedKey = state.ratingFrom?.toString() ?: "",
                options = TmdbDiscoverOptions.ratingsFrom.map { NuvioDropdownOption(it.key, it.label) },
                onSelected = { option -> TmdbDiscoverRepository.setRatingFrom(option.key.toIntOrNull()) },
            )
            NuvioDropdownChip(
                title = "评分到",
                label = "评分到：" + (state.ratingTo?.let { "$it 分以下" } ?: "不限"),
                selectedKey = state.ratingTo?.toString() ?: "",
                options = TmdbDiscoverOptions.ratingsTo.map { NuvioDropdownOption(it.key, it.label) },
                onSelected = { option -> TmdbDiscoverRepository.setRatingTo(option.key.toIntOrNull()) },
            )
            if (state.mediaType == TmdbDiscoverMediaType.Tv) {
                NuvioDropdownChip(
                    title = "完结/连载",
                    label = "状态：" + (TmdbDiscoverOptions.tvStatuses
                        .firstOrNull { it.key == (state.tvStatus?.toString() ?: "") }
                        ?.label ?: "全部"),
                    selectedKey = state.tvStatus?.toString() ?: "",
                    options = TmdbDiscoverOptions.tvStatuses.map { NuvioDropdownOption(it.key, it.label) },
                    onSelected = { option -> TmdbDiscoverRepository.setTvStatus(option.key.toIntOrNull()) },
                )
            } else {
                NuvioDropdownChip(
                    title = "片长",
                    label = "片长：" + (TmdbDiscoverOptions.runtimes
                        .firstOrNull { it.key == (state.runtimeMax?.toString() ?: "") }
                        ?.label ?: "全部"),
                    selectedKey = state.runtimeMax?.toString() ?: "",
                    options = TmdbDiscoverOptions.runtimes.map { NuvioDropdownOption(it.key, it.label) },
                    onSelected = { option -> TmdbDiscoverRepository.setRuntimeMax(option.key.toIntOrNull()) },
                )
            }
        }

        state.keywordError?.let { message ->
            Text(
                text = message,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = MaterialTheme.colorScheme.error,
            )
        }

        if (state.isResolvingKeyword) {
            Text(
                text = "正在向 TMDB 解析关键词…",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = state.personQuery,
                onValueChange = TmdbDiscoverRepository::setPersonQuery,
                label = { Text("演员/导演（TMDB person）") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = { TmdbDiscoverRepository.searchPerson() },
                enabled = !state.resolving && state.personQuery.isNotBlank(),
            ) {
                Text("查人")
            }
        }

        if (state.personId != null) {
            Text(
                text = "演员/导演已选：${state.personName.orEmpty()}（点此清除）",
                modifier = Modifier
                    .clickable { TmdbDiscoverRepository.clearPerson() }
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = MaterialTheme.colorScheme.primary,
            )
        }

        if (state.personOptions.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                state.personOptions.forEach { person ->
                    OutlinedButton(
                        onClick = { TmdbDiscoverRepository.setPerson(person) },
                    ) {
                        Text(person.name, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        Text(
            text = "未提供：集数、画质/字幕可用性 —— TMDB Discover 没有这两个筛选参数（数据源不支持，故不显示开关）。",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
