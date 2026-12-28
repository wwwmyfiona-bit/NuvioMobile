package com.nuvio.app.features.aggregate

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 详情页 🔍 请求总线：MetaDetailsScreen 任意层级发起，WebView 页在根部统一接收展示。 */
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
