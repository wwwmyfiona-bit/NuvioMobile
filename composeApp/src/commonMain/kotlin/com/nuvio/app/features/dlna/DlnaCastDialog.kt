package com.nuvio.app.features.dlna

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nuvio.app.core.ui.nuvio
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope

/**
 * 投屏到 DLNA 渲染器（任务三）：SSDP 发现 → SetAVTransportURI 推流（OpenList /p 代理地址 +
 * 字幕 res）→ 播放/暂停/停止。发现失败、推流失败的原因都明示在对话框里。
 */
@Composable
internal fun DlnaCastDialog(
    mediaUrl: String?,
    mediaTitle: String?,
    subtitleUrl: String?,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "投屏到电视（DLNA）",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.nuvio.colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "关闭",
                        modifier = Modifier
                            .padding(4.dp)
                            .clickable { onDismiss() },
                        tint = MaterialTheme.nuvio.colors.textPrimary,
                    )
                }

                var discovering by remember { mutableStateOf(true) }
                var renderers by remember { mutableStateOf<List<DlnaRenderer>>(emptyList()) }
                var status by remember { mutableStateOf<String?>(null) }
                var busy by remember { mutableStateOf(false) }
                var selected by remember { mutableStateOf<DlnaRenderer?>(null) }
                var positionSeconds by remember { mutableStateOf<Long?>(null) }
                var durationSeconds by remember { mutableStateOf<Long?>(null) }
                var preferredName by remember { mutableStateOf<String?>(null) }
                val scope = rememberCoroutineScope()

                LaunchedEffect(Unit) {
                    if (mediaUrl.isNullOrBlank()) {
                        discovering = false
                        status = "当前没有可投屏的流（先选择一个源并播放）"
                        return@LaunchedEffect
                    }
                    status = "正在发现局域网渲染器（SSDP，最多 5 秒）…"
                    val found = DlnaPlatform.discover(timeoutMs = 5000)
                    discovering = false
                    // 记住上次成功推流的渲染器；没有记录时默认创维（bebe 的电视）
                    val lastUsed = DlnaCastPrefs.loadLastRendererName()
                    preferredName = lastUsed
                        ?: found.firstOrNull {
                            it.friendlyName.contains("创维") || it.friendlyName.contains("Skyworth") ||
                                it.friendlyName.contains("Q53")
                        }?.friendlyName
                    // 上次使用/默认的排最前
                    renderers = if (preferredName == null) found else
                        found.sortedByDescending { it.friendlyName == preferredName }
                    status = when {
                        found.isEmpty() ->
                            "未发现 DLNA 渲染器：确认电视与手机在同一局域网、电视的 DLNA/多屏互动已开启"
                        else -> {
                            val tag = preferredName?.let { name ->
                                if (name == lastUsed) "，上次使用「$name」" else "，默认「$name」"
                            } ?: ""
                            "发现 ${found.size} 台渲染器，选一台推流$tag"
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 12.dp)) {
                    when {
                        discovering -> {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("发现中…", style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                        else -> {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(renderers) { renderer ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = renderer.friendlyName +
                                                if (renderer.friendlyName == preferredName) "（上次使用/默认）" else "",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.nuvio.colors.textPrimary,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (selected == renderer && castingActive(mediaUrl)) {
                                            OutlinedButton(
                                                onClick = {
                                                    scope.launch {
                                                        busy = true
                                                        status = DlnaPlatform.transportCommand(renderer.controlUrl, "Pause")
                                                            ?: "已暂停"
                                                        busy = false
                                                    }
                                                },
                                                enabled = !busy,
                                            ) { Text("暂停") }
                                            OutlinedButton(
                                                onClick = {
                                                    scope.launch {
                                                        busy = true
                                                        status = DlnaPlatform.transportCommand(renderer.controlUrl, "Play")
                                                            ?: "已播放"
                                                        busy = false
                                                    }
                                                },
                                                enabled = !busy,
                                            ) { Text("播放") }
                                            OutlinedButton(
                                                onClick = {
                                                    scope.launch {
                                                        busy = true
                                                        status = DlnaPlatform.transportCommand(renderer.controlUrl, "Stop")
                                                            ?: "已停止"
                                                        selected = null
                                                        busy = false
                                                    }
                                                },
                                                enabled = !busy,
                                            ) { Text("停止") }
                                        } else {
                                            OutlinedButton(
                                                onClick = {
                                                    scope.launch {
                                                        val url = mediaUrl ?: run {
                                                            status = "当前没有可投屏的流（先选择一个源并播放）"
                                                            return@launch
                                                        }
                                                        busy = true
                                                        status = "推流中…"
                                                        val error = DlnaPlatform.setAvTransport(
                                                            controlUrl = renderer.controlUrl,
                                                            mediaUrl = url,
                                                            title = mediaTitle ?: url.substringAfterLast('/'),
                                                            subtitleUrl = subtitleUrl,
                                                        )
                                                        // error 为 null=纯成功；非「推流失败」前缀=推流成功但带探测提示，仍要 Play
                                                        val castFailed = error != null && error.startsWith("推流失败")
                                                        if (!castFailed) {
                                                            val playError = DlnaPlatform.transportCommand(renderer.controlUrl, "Play")
                                                            val parts = listOfNotNull(
                                                                error, // 推流已发送；探测提示（如中继改写说明）
                                                                playError?.let { "播放：$it" },
                                                            )
                                                            status = "已推流到「${renderer.friendlyName}」" +
                                                                (if (parts.isEmpty()) "，开始播放" else "；" + parts.joinToString("；"))
                                                            selected = renderer
                                                            DlnaCastPrefs.saveLastRendererName(renderer.friendlyName)
                                                        } else {
                                                            status = error
                                                        }
                                                        busy = false
                                                    }
                                                },
                                                enabled = !busy,
                                            ) { Text("推流") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                selected?.let { renderer ->
                    LaunchedEffect(renderer, castingActive(mediaUrl)) {
                        while (castingActive(mediaUrl)) {
                            val info = DlnaPlatform.positionInfo(renderer.controlUrl)
                            positionSeconds = info?.first
                            durationSeconds = info?.second
                            kotlinx.coroutines.delay(2000)
                        }
                    }
                    Text(
                        text = "进度：" +
                            formatTime(positionSeconds) + " / " + formatTime(durationSeconds),
                        modifier = Modifier.padding(top = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                busy = true
                                positionSeconds?.let { position ->
                                    status = DlnaPlatform.seek(renderer.controlUrl, position + 30)
                                        ?: "已跳过 30 秒"
                                }
                                busy = false
                            }
                        },
                        enabled = !busy && positionSeconds != null,
                    ) { Text("快进 30 秒") }
                }

                status?.let { message ->
                    Text(
                        text = message,
                        modifier = Modifier.padding(top = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (message.contains("失败") || message.contains("未发现") || message.contains("不支持")) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "推流地址回环(127.0.0.1)自动改写为手机局域网 IP：OpenList(5244) 局域网可达直连 /p，" +
                        "否则走 nuvio115 7001 中继 /relay/p（不放开 5244）；失败时明示 HTTP 状态与 SOAP fault。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun castingActive(mediaUrl: String?): Boolean = !mediaUrl.isNullOrBlank()

private fun formatTime(seconds: Long?): String {
    if (seconds == null) return "--:--"
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val secs = seconds % 60
    return "%02d:%02d:%02d".format(hours, minutes, secs)
}
