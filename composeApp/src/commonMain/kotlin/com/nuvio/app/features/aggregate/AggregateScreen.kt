package com.nuvio.app.features.aggregate

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nuvio.app.core.ui.nuvio
import kotlinx.coroutines.launch

/**
 * 聚合找资源页（任务二）：详情页 🔍 打开，顶部标签切来源（教父预留），下方按季拆条目，
 * 点条目看资源列表；磁力「离线到115」（走 bebe 配置的 OpenList），115 分享给详情入口
 * （转存需 115 账号侧操作，如实说明）。索引层已移植 commonMain，不依赖 Termux 脚本。
 */
@Composable
fun AggregateSearchDialog(
    query: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = modifier
                .fillMaxSize()
                .padding(12.dp),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
        ) {
            AggregateSearchContent(query = query, onDismiss = onDismiss)
        }
    }
}

@Composable
private fun AggregateSearchContent(query: String, onDismiss: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    var activeTab by remember { mutableStateOf(AggregateSourceTab.All) }
    var searchInput by remember { mutableStateOf(query) }
    var submittedQuery by remember { mutableStateOf(query) }
    var loading by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<AggregateResult>>(emptyList()) }
    var offlineMessage by remember { mutableStateOf<String?>(null) }
    var offlineBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current

    LaunchedEffect(activeTab, submittedQuery) {
        if (submittedQuery.isBlank()) return@LaunchedEffect
        loading = true
        results = AggregateRepository.search(activeTab, submittedQuery)
        loading = false
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "找资源：$submittedQuery",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.nuvio.colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "关闭",
                modifier = Modifier
                    .size(26.dp)
                    .clickable { onDismiss() },
                tint = MaterialTheme.nuvio.colors.textPrimary,
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AggregateSourceTab.entries.forEach { tab ->
                FilterChip(
                    selected = activeTab == tab,
                    onClick = { activeTab = tab },
                    label = { Text(tab.label) },
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = searchInput,
                onValueChange = { searchInput = it },
                label = { Text("按片名搜索") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = { submittedQuery = searchInput.trim() },
                enabled = searchInput.isNotBlank(),
            ) {
                Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.height(0.dp))
                Text("搜")
            }
        }

        if (activeTab == AggregateSourceTab.Jiaofu) {
            Text(
                text = "教父：暂未开通（站点 PoW 人机验证绑定客户端指纹，脚本直连实测不可行；标签位预留）。",
                modifier = Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp)) {
            when {
                loading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("搜索中…（BT影视需多次抓取，稍慢）", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                results.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("选一个来源开始搜索", style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                else -> {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        results.forEach { result ->
                            item(key = "src_${result.source}") {
                                Column {
                                    Text(
                                        text = sourceLabel(result.source) + "：" +
                                            if (result.ok) "${result.items.size} 条目" else "失败",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = if (result.ok) {
                                            MaterialTheme.nuvio.colors.textPrimary
                                        } else {
                                            MaterialTheme.colorScheme.error
                                        },
                                    )
                                    if (!result.ok) {
                                        Text(
                                            text = result.error ?: "",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                            val sorted = result.items.sortedWith(
                                compareBy({ it.season ?: Int.MAX_VALUE }, { it.title }),
                            )
                            sorted.forEach { item ->
                                item(key = "${result.source}_${item.title}_${item.season}") {
                                    AggregateItemCard(
                                        item = item,
                                        offlineBusy = offlineBusy,
                                        onOffline = { resource ->
                                            offlineBusy = true
                                            offlineMessage = null
                                            scope.launch {
                                                val (ok, message) = AggregateRepository.offlineTo115(resource.url)
                                                offlineMessage = (if (ok) "✓ " else "✗ ") + message
                                                offlineBusy = false
                                            }
                                        },
                                        onOpenDetail = { url -> runCatching { uriHandler.openUri(url) } },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        offlineMessage?.let { message ->
            Text(
                text = message,
                modifier = Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = if (message.startsWith("✓")) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                },
            )
        }
    }
}

private fun sourceLabel(source: String): String =
    AggregateSourceTab.entries.firstOrNull { it.key == source }?.label ?: source

@Composable
private fun AggregateItemCard(
    item: AggregateItem,
    offlineBusy: Boolean,
    onOffline: (AggregateResource) -> Unit,
    onOpenDetail: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(item.resources.size <= 1) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
            .padding(vertical = 6.dp),
    ) {
        Text(
            text = buildString {
                if (item.season != null) append("第${item.season}季 · ")
                append(item.title)
            },
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.nuvio.colors.textPrimary,
        )
        val metaParts = listOfNotNull(
            item.year?.toString(),
            item.aliases.takeIf { it.isNotEmpty() }?.joinToString(" / ") { alias -> alias },
            "磁力 ${item.magnetCount ?: "-"}",
            "网盘 ${item.panCount ?: "-"}",
        )
        Text(
            text = metaParts.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (expanded) {
            item.resources.forEach { resource ->
                Column(modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 4.dp)) {
                    Text(
                        text = resource.title,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.nuvio.colors.textPrimary,
                    )
                    val parts = listOfNotNull(
                        resource.type,
                        resource.size,
                        resource.quality,
                        resource.seeders?.let { "做种 $it" },
                        resource.downloads?.let { "下载 $it" },
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = parts.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (resource.type == "magnet") {
                            OutlinedButton(
                                onClick = { onOffline(resource) },
                                enabled = !offlineBusy,
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                    horizontal = 10.dp, vertical = 2.dp,
                                ),
                            ) {
                                Text("离线到115", style = MaterialTheme.typography.labelMedium)
                            }
                        } else {
                            AssistChip(
                                onClick = { resource.detailUrl?.let(onOpenDetail) },
                                label = { Text("转存/详情", style = MaterialTheme.typography.labelMedium) },
                            )
                        }
                    }
                }
            }
        }
    }
}
