package af.shizuku.manager.tools

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import af.shizuku.manager.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ShellListTab { PRESETS, BOOKMARKS, HISTORY }

private enum class PresetCategory(@param:StringRes val labelRes: Int) {
    DEVICE(R.string.rsx_tools_shell_cat_device),
    PACKAGES(R.string.rsx_tools_shell_cat_packages),
    SETTINGS(R.string.rsx_tools_shell_cat_settings),
    NETWORK(R.string.rsx_tools_shell_cat_network),
    STORAGE(R.string.rsx_tools_shell_cat_storage),
    LOGS(R.string.rsx_tools_shell_cat_logs)
}

private data class ShellPreset(val category: PresetCategory, val command: String)

private val presets = listOf(
    ShellPreset(PresetCategory.DEVICE, "getprop ro.product.model"),
    ShellPreset(PresetCategory.DEVICE, "getprop ro.build.version.release"),
    ShellPreset(PresetCategory.DEVICE, "getprop ro.build.version.sdk"),
    ShellPreset(PresetCategory.DEVICE, "uname -a"),
    ShellPreset(PresetCategory.DEVICE, "dumpsys battery | head -20"),
    ShellPreset(PresetCategory.DEVICE, "wm size"),
    ShellPreset(PresetCategory.DEVICE, "wm density"),
    ShellPreset(PresetCategory.PACKAGES, "pm list packages -3"),
    ShellPreset(PresetCategory.PACKAGES, "pm list packages -s"),
    ShellPreset(PresetCategory.PACKAGES, "pm list users"),
    ShellPreset(PresetCategory.PACKAGES, "dumpsys package com.android.settings | head -40"),
    ShellPreset(PresetCategory.SETTINGS, "settings list global"),
    ShellPreset(PresetCategory.SETTINGS, "settings get global adb_wifi_enabled"),
    ShellPreset(PresetCategory.SETTINGS, "settings get secure location_mode"),
    ShellPreset(PresetCategory.SETTINGS, "settings get system screen_brightness"),
    ShellPreset(PresetCategory.NETWORK, "ip addr show"),
    ShellPreset(PresetCategory.NETWORK, "cmd wifi status"),
    ShellPreset(PresetCategory.NETWORK, "dumpsys connectivity | head -40"),
    ShellPreset(PresetCategory.STORAGE, "df -h"),
    ShellPreset(PresetCategory.STORAGE, "du -sh /data/local/tmp"),
    ShellPreset(PresetCategory.STORAGE, "ls -la /data/adb"),
    ShellPreset(PresetCategory.LOGS, "logcat -d -t 100"),
    ShellPreset(PresetCategory.LOGS, "dmesg | tail -30"),
    ShellPreset(PresetCategory.LOGS, "dumpsys activity activities | head -40")
)

@Composable
fun QuickShellScreen(running: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var command by remember { mutableStateOf("") }
    var output by remember { mutableStateOf("") }
    var executing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var tabName by remember { mutableStateOf(ShellListTab.PRESETS.name) }
    val tab = ShellListTab.entries.firstOrNull { it.name == tabName } ?: ShellListTab.PRESETS
    var bookmarks by remember { mutableStateOf(CommandBookmarks.load(context)) }
    var history by remember { mutableStateOf(CommandBookmarks.history(context)) }
    val savedText = stringResource(R.string.rsx_tools_shell_bookmark_saved)
    val removedText = stringResource(R.string.rsx_tools_shell_bookmark_removed)
    val historyClearedText = stringResource(R.string.rsx_tools_shell_history_cleared)
    val noOutputText = stringResource(R.string.rsx_tools_shell_no_output)

    fun refreshLists() {
        bookmarks = CommandBookmarks.load(context)
        history = CommandBookmarks.history(context)
    }

    fun run(commandText: String = command) {
        val cmd = commandText.trim()
        if (cmd.isEmpty() || executing || !running) return
        command = cmd
        executing = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                PrivilegedShell.run(listOf("sh", "-c", cmd), timeoutMs = 30_000L)
            }
            output = buildString {
                if (result.stdout.isNotBlank()) append(result.stdout.trimEnd())
                if (result.stderr.isNotBlank()) {
                    if (isNotEmpty()) append('\n')
                    append(result.stderr.trimEnd())
                }
                if (isEmpty()) append(noOutputText)
                append("\n\nexit=${result.exitCode}")
                if (result.timedOut) append(" (timeout)")
            }
            isError = !result.ok
            CommandBookmarks.record(context, cmd)
            refreshLists()
            executing = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = command,
                    onValueChange = { command = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.rsx_tools_shell_hint)) },
                    maxLines = 3
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { run() },
                        enabled = running && !executing && command.isNotBlank()
                    ) {
                        Text(stringResource(R.string.rsx_tools_shell_run))
                    }
                    TextButton(
                        onClick = {
                            val cmd = command.trim()
                            if (cmd.isNotEmpty()) {
                                CommandBookmarks.add(context, cmd)
                                refreshLists()
                                message = savedText
                                isError = false
                            }
                        },
                        enabled = command.isNotBlank()
                    ) {
                        Text(stringResource(R.string.rsx_tools_shell_bookmark))
                    }
                    if (executing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                    }
                    TextButton(
                        onClick = {
                            output = ""
                            message = null
                        },
                        enabled = output.isNotEmpty()
                    ) {
                        Text(stringResource(R.string.rsx_tools_shell_clear_output))
                    }
                }
            }
        }

        ToolMessage(message = message, isError = isError, onDismiss = { message = null })

        Card(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 80.dp, max = 220.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp)
            ) {
                Text(
                    text = output.ifBlank { stringResource(R.string.rsx_tools_shell_output_empty) },
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = if (output.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.onSurface
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ShellListTab.entries.forEach { t ->
                FilterChip(
                    selected = tab == t,
                    onClick = { tabName = t.name },
                    label = {
                        Text(
                            stringResource(
                                when (t) {
                                    ShellListTab.PRESETS -> R.string.rsx_tools_shell_presets
                                    ShellListTab.BOOKMARKS -> R.string.rsx_tools_shell_bookmarks
                                    ShellListTab.HISTORY -> R.string.rsx_tools_shell_history
                                }
                            )
                        )
                    }
                )
            }
            if (tab == ShellListTab.HISTORY && history.isNotEmpty()) {
                TextButton(onClick = {
                    CommandBookmarks.clearHistory(context)
                    refreshLists()
                    message = historyClearedText
                    isError = false
                }) { Text(stringResource(R.string.rsx_tools_shell_clear_history)) }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            when (tab) {
                ShellListTab.PRESETS -> PresetCategory.entries.forEach { category ->
                    item(key = "header-${category.name}") {
                        ToolSectionTitle(stringResource(category.labelRes))
                    }
                    items(
                        presets.filter { it.category == category },
                        key = { it.command }
                    ) { preset ->
                        CommandRow(
                            command = preset.command,
                            onRun = { run(preset.command) },
                            onPick = { command = preset.command }
                        )
                    }
                }

                ShellListTab.BOOKMARKS -> {
                    if (bookmarks.isEmpty()) {
                        item { ToolEmpty() }
                    } else {
                        items(bookmarks, key = { it }) { saved ->
                            CommandRow(
                                command = saved,
                                onRun = { run(saved) },
                                onPick = { command = saved },
                                onDelete = {
                                    CommandBookmarks.remove(context, saved)
                                    refreshLists()
                                    message = removedText
                                    isError = false
                                }
                            )
                        }
                    }
                }

                ShellListTab.HISTORY -> {
                    if (history.isEmpty()) {
                        item { ToolEmpty() }
                    } else {
                        items(history, key = { it }) { saved ->
                            CommandRow(
                                command = saved,
                                onRun = { run(saved) },
                                onPick = { command = saved }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CommandRow(
    command: String,
    onRun: () -> Unit,
    onPick: () -> Unit,
    onDelete: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = command,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 8.dp)
        )
        TextButton(onClick = onPick) {
            Text(stringResource(R.string.rsx_tools_shell_use))
        }
        TextButton(onClick = onRun) {
            Text(stringResource(R.string.rsx_tools_shell_run))
        }
        if (onDelete != null) {
            IconButton(onClick = onDelete) {
                Icon(
                    painter = painterResource(R.drawable.ic_delete_24),
                    contentDescription = stringResource(R.string.rsx_tools_delete)
                )
            }
        }
    }
}
