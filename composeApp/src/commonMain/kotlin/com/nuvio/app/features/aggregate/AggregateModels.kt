package com.nuvio.app.features.aggregate

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 聚合资源搜索的统一数据模型（与实测阶段 aggregate-index-v1 schema 对齐）。
 * 字段缺失一律 null/空列表，不编造；某来源没有的能力在 UI 上如实标注。
 */
data class AggregateResource(
    val type: String,
    val title: String,
    val size: String? = null,
    val quality: String? = null,
    val seeders: Int? = null,
    val downloads: Int? = null,
    val url: String,
    val detailUrl: String? = null,
)

data class AggregateItem(
    val title: String,
    val season: Int? = null,
    val year: Int? = null,
    val kind: String? = null,
    val doubanRating: String? = null,
    val imdbRating: String? = null,
    val aliases: List<String> = emptyList(),
    val magnetCount: Int? = null,
    val panCount: Int? = null,
    val resources: List<AggregateResource> = emptyList(),
)

data class AggregateResult(
    val source: String,
    val ok: Boolean,
    val error: String? = null,
    val items: List<AggregateItem> = emptyList(),
)

/** 详情页 🔍 请求总线：MetaDetailsScreen 任意层级发起，对话框在根部统一接收展示。 */
object AggregateSearchRequest {
    private val _query = MutableStateFlow<String?>(null)
    val query: StateFlow<String?> = _query.asStateFlow()

    fun request(query: String) {
        if (query.isNotBlank()) _query.value = query
    }

    fun consume() {
        _query.value = null
    }
}

/** 来源标签：全部 / 教父（预留） / BT影视 / 通用磁力 / 115分享。 */
enum class AggregateSourceTab(val key: String, val label: String) {
    All("all", "全部"),
    Jiaofu("jiaofu", "教父"),
    Btys("btys", "BT影视"),
    SolidMagnet("solidmagnet", "通用磁力"),
    Pan115("pan115", "115分享"),
    ;

    companion object {
        fun fromKey(key: String): AggregateSourceTab = entries.firstOrNull { it.key == key } ?: All
    }
}
