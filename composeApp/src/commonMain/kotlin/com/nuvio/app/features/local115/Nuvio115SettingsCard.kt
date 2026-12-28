package com.nuvio.app.features.local115

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.settings.SettingsSecretTextField

/**
 * Settings block for the built-in 115 source. The token is typed here by bebe and only stored on
 * this device; it is never logged and never leaves the phone except to the local OpenList app.
 *
 * The stored settings are loaded on first composition (`ensureLoaded`), so the token typed in an
 * earlier session is shown again after a restart, and the index can be built from this card.
 */
@Composable
internal fun Nuvio115SettingsCard(
    modifier: Modifier = Modifier,
) {
    val state by Nuvio115SettingsRepository.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { Nuvio115SettingsRepository.ensureLoaded() }

    // The index JSON can be large; read the counts once and refresh them after a scan.
    var indexedCount by remember { mutableStateOf(Nuvio115Index.keyCount()) }
    var pendingCount by remember { mutableStateOf(Nuvio115Index.pendingCount()) }
    var scanning by remember { mutableStateOf(false) }
    var scanMessage by remember { mutableStateOf<String?>(null) }
    var scanTrigger by remember { mutableStateOf(0) }

    LaunchedEffect(scanTrigger) {
        if (scanTrigger == 0) return@LaunchedEffect
        scanning = true
        scanMessage = null
        Nuvio115Scanner.clearLastError()
        val result = runCatching { Nuvio115Scanner.scanIfDue(Nuvio115SettingsRepository.snapshot(), force = true) }
        indexedCount = Nuvio115Index.keyCount()
        pendingCount = Nuvio115Index.pendingCount()
        scanMessage = when {
            // The scanner classifies the cause (address unreachable / token rejected / path missing)
            // and the message already names the fix, so it is shown as-is instead of one vague line.
            result.isFailure -> result.exceptionOrNull()?.let { it as? Nuvio115Error }?.message
                ?: "扫描失败：${result.exceptionOrNull()?.message ?: "未知错误"}"
            Nuvio115Scanner.lastError != null -> "扫描失败：${Nuvio115Scanner.lastError?.message}"
            else -> Nuvio115Scanner.lastSummary?.describe()
                ?: "扫描完成：索引 $indexedCount 个条目，待确认 $pendingCount 个。"
        }
        scanning = false
    }

    // With a token saved and nothing indexed yet, run one scan so the count is not stuck at zero.
    LaunchedEffect(state.token, indexedCount) {
        if (state.token.isNotBlank() && indexedCount == 0 && scanTrigger == 0) {
            scanTrigger = 1
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            text = "115 本地源（内置索引）",
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.nuvio.colors.textPrimary,
        )
        Text(
            text = "上游走 OpenList App（默认 http://127.0.0.1:5244）。令牌只存本机，播放时随请求发给本机 OpenList。",
            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = state.baseUrl,
            onValueChange = Nuvio115SettingsRepository::setBaseUrl,
            label = { Text("OpenList 地址") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        SettingsSecretTextField(
            value = state.token,
            onValueChange = Nuvio115SettingsRepository::setToken,
            label = "OpenList 令牌",
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
        )
        if (state.token.isBlank()) {
            Text(
                text = "未填写 OpenList 令牌：填入后（立即保存到本机）会自动扫描一次索引。",
                modifier = Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Text(
            text = "已索引 $indexedCount 个条目，待确认 $pendingCount 个。",
            modifier = Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = {
                if (state.token.isBlank()) {
                    scanMessage = "请先填写 OpenList 令牌，再扫描索引。"
                } else if (!scanning) {
                    scanTrigger += 1
                }
            },
            enabled = !scanning,
            modifier = Modifier.padding(top = 8.dp),
        ) {
            Text(if (scanning) "正在扫描…" else "扫描 115 索引")
        }
        scanMessage?.let { message ->
            Text(
                text = message,
                modifier = Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = if (scanMessageLooksLikeFailure(message)) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}

/** The scanner's failure texts all name their cause; a success text never starts with 扫描失败. */
private fun scanMessageLooksLikeFailure(message: String): Boolean =
    message.startsWith("扫描失败") ||
        message.startsWith("连不上 OpenList") ||
        message.startsWith("OpenList 拒绝访问") ||
        message.startsWith("OpenList 里没有这个路径") ||
        message.startsWith("索引扫描中断") ||
        message.startsWith("请先填写")
