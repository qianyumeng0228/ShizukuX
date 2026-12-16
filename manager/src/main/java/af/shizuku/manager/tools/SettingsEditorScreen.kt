package af.shizuku.manager.tools

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import af.shizuku.manager.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsEditorScreen(running: Boolean) {
    val scope = rememberCoroutineScope()
    var namespaceName by remember { mutableStateOf(SettingNamespace.GLOBAL.name) }
    val namespace = SettingNamespace.entries.firstOrNull { it.name == namespaceName }
        ?: SettingNamespace.GLOBAL
    var query by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<SettingEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var editTarget by remember { mutableStateOf<SettingEntry?>(null) }
    var deleteTarget by remember { mutableStateOf<SettingEntry?>(null) }
    val savedText = stringResource(R.string.rsx_tools_settings_saved)
    val deletedText = stringResource(R.string.rsx_tools_settings_deleted)

    LaunchedEffect(namespace, running, reloadKey) {
        if (!running) {
            entries = emptyList()
            loading = false
            return@LaunchedEffect
        }
        loading = true
        val loaded = withContext(Dispatchers.IO) { SystemSettingsRepository.list(namespace) }
        loaded.onSuccess { entries = it }
        loaded.onFailure {
            entries = emptyList()
            message = it.message
            isError = true
        }
        loading = false
    }

    fun report(result: ShellResult, success: String) {
        if (result.ok) {
            message = success
            isError = false
            reloadKey++
        } else {
            message = result.errorText
            isError = true
        }
    }

    val filtered = remember(entries, query) {
        val needle = query.trim()
        if (needle.isEmpty()) entries
        else entries.filter {
            it.key.contains(needle, ignoreCase = true) ||
                it.value.contains(needle, ignoreCase = true)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SettingNamespace.entries.forEach { ns ->
                FilterChip(
                    selected = namespace == ns,
                    onClick = { namespaceName = ns.name },
                    label = { Text(stringResource(ns.labelRes)) }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text(stringResource(R.string.rsx_tools_search)) }
            )
            TextButton(
                onClick = {
                    editTarget = SettingEntry(namespace, "", "")
                },
                enabled = running
            ) {
                Icon(painterResource(R.drawable.ic_add_24), contentDescription = null)
                Text(stringResource(R.string.rsx_tools_add))
            }
        }

        ToolMessage(message = message, isError = isError, onDismiss = { message = null })

        when {
            !running -> ToolEmpty(text = stringResource(R.string.rsx_tools_need_service))
            loading -> Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) { CircularProgressIndicator() }
            filtered.isEmpty() -> ToolEmpty()
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(filtered, key = { "${it.namespace.name}/${it.key}" }) { entry ->
                    SettingRow(
                        entry = entry,
                        onEdit = { editTarget = entry },
                        onDelete = { deleteTarget = entry }
                    )
                }
            }
        }
    }

    editTarget?.let { target ->
        SettingEditDialog(
            target = target,
            onDismiss = { editTarget = null },
            onSave = { key, value ->
                editTarget = null
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        SystemSettingsRepository.put(target.namespace, key, value)
                    }
                    report(result, savedText)
                }
            }
        )
    }

    deleteTarget?.let { target ->
        ConfirmToolDialog(
            title = stringResource(R.string.rsx_tools_settings_delete_title),
            body = stringResource(R.string.rsx_tools_settings_delete_body, target.key),
            confirmLabel = stringResource(R.string.rsx_tools_delete),
            destructive = true,
            onConfirm = {
                deleteTarget = null
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        SystemSettingsRepository.delete(target.namespace, target.key)
                    }
                    report(result, deletedText)
                }
            },
            onDismiss = { deleteTarget = null }
        )
    }
}

@Composable
private fun SettingRow(
    entry: SettingEntry,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.key,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1
            )
            Text(
                text = entry.value.ifBlank { stringResource(R.string.rsx_tools_settings_empty_value) },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = FontFamily.Monospace,
                maxLines = 2
            )
        }
        IconButton(onClick = onEdit) {
            Icon(
                painter = painterResource(R.drawable.ic_settings_outline_24),
                contentDescription = stringResource(R.string.rsx_tools_settings_edit)
            )
        }
        IconButton(onClick = onDelete) {
            Icon(
                painter = painterResource(R.drawable.ic_delete_24),
                contentDescription = stringResource(R.string.rsx_tools_delete)
            )
        }
    }
}

@Composable
private fun SettingEditDialog(
    target: SettingEntry,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit
) {
    var key by remember(target) { mutableStateOf(target.key) }
    var value by remember(target) { mutableStateOf(target.value) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (target.key.isBlank()) R.string.rsx_tools_settings_new_title
                    else R.string.rsx_tools_settings_edit_title
                )
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text(stringResource(R.string.rsx_tools_settings_key)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text(stringResource(R.string.rsx_tools_settings_value)) },
                    singleLine = false,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(key.trim(), value) },
                enabled = key.isNotBlank()
            ) { Text(stringResource(R.string.rsx_tools_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.rsx_tools_cancel)) }
        }
    )
}
