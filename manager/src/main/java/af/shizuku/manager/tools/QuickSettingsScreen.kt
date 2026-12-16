package af.shizuku.manager.tools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import af.shizuku.manager.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun QuickSettingsScreen(running: Boolean) {
    val scope = rememberCoroutineScope()
    var values by remember { mutableStateOf<Map<String, Boolean?>>(emptyMap()) }
    var loading by remember { mutableStateOf(true) }
    var busyId by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var reloadKey by remember { mutableIntStateOf(0) }
    val okText = stringResource(R.string.rsx_tools_ok)

    LaunchedEffect(reloadKey, running) {
        if (!running) {
            values = emptyMap()
            loading = false
            return@LaunchedEffect
        }
        loading = true
        values = withContext(Dispatchers.IO) {
            coroutineScope {
                QuickSettingsRepository.items.map { item ->
                    async { item.id to QuickSettingsRepository.read(item) }
                }.awaitAll().toMap()
            }
        }
        loading = false
    }

    fun toggle(item: QuickToggle, want: Boolean, label: String) {
        if (busyId != null || !running) return
        busyId = item.id
        scope.launch {
            val result = withContext(Dispatchers.IO) { QuickSettingsRepository.set(item, want) }
            busyId = null
            if (result.ok) {
                values = values + (item.id to want)
                message = "$label: $okText"
                isError = false
            } else {
                message = "$label: ${result.errorText}"
                isError = true
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (loading) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(modifier = Modifier.padding(8.dp), strokeWidth = 2.dp)
            }
        }

        ToolMessage(message = message, isError = isError, onDismiss = { message = null })

        if (!running) {
            ToolEmpty(text = stringResource(R.string.rsx_tools_need_service))
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(QuickSettingsRepository.items, key = { it.id }) { item ->
                    val value = values[item.id]
                    val label = stringResource(item.labelRes)
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.bodyLarge
                                )
                                Text(
                                    text = stringResource(item.descriptionRes),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = when (value) {
                                        true -> stringResource(R.string.rsx_tools_qs_on)
                                        false -> stringResource(R.string.rsx_tools_qs_off)
                                        null -> stringResource(R.string.rsx_tools_qs_unknown)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = value == true,
                                enabled = value != null && busyId == null,
                                onCheckedChange = {
                                    toggle(item, it, label)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
