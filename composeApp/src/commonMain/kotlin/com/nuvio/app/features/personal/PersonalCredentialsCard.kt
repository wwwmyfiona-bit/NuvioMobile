package com.nuvio.app.features.personal

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.app.core.personal.PersonalCredentials
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.settings.SettingsSecretTextField

/**
 * Entry fields for the third-party services the official build ships keys for. Bebe fills these
 * in the app; the values stay on the device and are never shown back in logs or sync payloads.
 */
@Composable
internal fun PersonalCredentialsCard(modifier: Modifier = Modifier) {
    var traktClientId by remember { mutableStateOf(PersonalCredentials.traktClientId()) }
    var traktClientSecret by remember { mutableStateOf(PersonalCredentials.traktClientSecret()) }
    var simklClientId by remember { mutableStateOf(PersonalCredentials.simklClientId()) }
    var mdbListClientId by remember { mutableStateOf(PersonalCredentials.mdbListClientId()) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            text = "个人版第三方凭证",
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.nuvio.colors.textPrimary,
        )
        Text(
            text = "官方构建内置 Trakt / Simkl / MDBList 的 client id，本 fork 为空。在此填入你自己的值，只存本机。",
            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SettingsSecretTextField(
            value = traktClientId,
            onValueChange = { value ->
                traktClientId = value
                PersonalCredentials.set(PersonalCredentials.KEY_TRAKT_CLIENT_ID, value)
            },
            label = "Trakt Client ID",
            modifier = Modifier.fillMaxWidth(),
        )
        SettingsSecretTextField(
            value = traktClientSecret,
            onValueChange = { value ->
                traktClientSecret = value
                PersonalCredentials.set(PersonalCredentials.KEY_TRAKT_CLIENT_SECRET, value)
            },
            label = "Trakt Client Secret",
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
        )
        SettingsSecretTextField(
            value = simklClientId,
            onValueChange = { value ->
                simklClientId = value
                PersonalCredentials.set(PersonalCredentials.KEY_SIMKL_CLIENT_ID, value)
            },
            label = "Simkl Client ID",
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
        )
        SettingsSecretTextField(
            value = mdbListClientId,
            onValueChange = { value ->
                mdbListClientId = value
                PersonalCredentials.set(PersonalCredentials.KEY_MDBLIST_CLIENT_ID, value)
            },
            label = "MDBList Client ID",
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
        )
    }
}
