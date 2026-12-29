package com.nuvio.app.features.aggregate

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 详情页 🔍 请求：带上媒体 id/type/原名，由根部解析中文片名后导航到整页找资源。 */
data class AggregateSearchIntent(
    val id: String,
    val type: String,
    val name: String,
)

object AggregateSearchRequest {
    private val _pending = MutableStateFlow<AggregateSearchIntent?>(null)
    val pending: StateFlow<AggregateSearchIntent?> = _pending.asStateFlow()

    fun request(id: String, type: String, name: String) {
        if (name.isNotBlank()) {
            _pending.value = AggregateSearchIntent(id = id, type = type, name = name)
        }
    }

    fun consume() {
        _pending.value = null
    }
}
