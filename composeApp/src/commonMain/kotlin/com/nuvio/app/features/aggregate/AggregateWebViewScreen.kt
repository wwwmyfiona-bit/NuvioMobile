package com.nuvio.app.features.aggregate

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

/**
 * 找资源重做为原网页版（bebe 定版，不爬取）：详情页 🔍 打开内嵌 WebView，顶部标签切
 * 全部 / 教父网页 / BT影视网页，自动带片名打开对应站搜索结果；原站内容原样，资源 bebe 自己存。
 * androidMain 是真实现（WebView + 注入 JS 收拾渲染）；其它平台如实提示不支持。
 */
@Composable
expect fun AggregateWebViewScreen(query: String, onDismiss: () -> Unit)

@Composable
internal fun WebViewUnsupportedPlaceholder(onDismiss: () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = "当前平台不支持内嵌网页找资源",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
