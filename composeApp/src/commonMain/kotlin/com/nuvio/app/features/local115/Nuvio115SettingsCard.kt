package com.nuvio.app.features.local115

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.settings.SettingsSecretTextField

/**
 * Settings block for the built-in 115 source. The token is typed here by bebe and only stored on
 * this device; it is never logged and never leaves the phone except to the local OpenList app.
 */
@Composable
internal fun Nuvio115SettingsCard(
    modifier: Modifier = Modifier,
) {
    val state by Nuvio115SettingsRepository.state.collectAsStateWithLifecycle()
    // The index JSON can be large; read the counts once per card composition instead of parsing
    // it on every keystroke in the token field.
    val indexedCount = remember { Nuvio115Index.keyCount() }
    val pendingCount = remember { Nuvio115Index.pendingCount() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            text = "115 本地源（内置索引）",
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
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
        Text(
            text = "已索引 $indexedCount 个条目，待确认 $pendingCount 个。",
            modifier = Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
