package af.shizuku.manager.tools

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import af.shizuku.manager.R
import af.shizuku.manager.firewall.PackageEnumerator
import af.shizuku.manager.utils.AppIconCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.graphics.Bitmap
import rikka.shizuku.Shizuku

private data class AppEntry(
    val packageName: String,
    val label: String,
    val uid: Int,
    val info: ApplicationInfo,
    val isSystem: Boolean,
    val enabled: Boolean
)

private enum class PendingPackageAction { CLEAR_DATA, UNINSTALL }

@Composable
fun PackageControlScreen(running: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var includeSystem by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<AppEntry?>(null) }
    var showActions by remember { mutableStateOf(false) }
    var showAppOps by remember { mutableStateOf(false) }
    var pendingConfirm by remember { mutableStateOf<PendingPackageAction?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var batteryExempt by remember { mutableStateOf<Boolean?>(null) }
    val okText = stringResource(R.string.rsx_tools_ok)
    val failedText = stringResource(R.string.rsx_tools_failed)
    val batteryLabel = stringResource(R.string.rsx_tools_packages_battery)

    LaunchedEffect(reloadKey) {
        loading = true
        apps = withContext(Dispatchers.IO) {
            runCatching { loadApps(context) }.getOrDefault(emptyList())
        }
        loading = false
    }

    LaunchedEffect(selected?.packageName) {
        batteryExempt = selected?.let { app ->
            withContext(Dispatchers.IO) { PackageControl.isBatteryExempt(app.packageName) }
        }
    }

    fun report(label: String, outcome: PackageControl.Outcome, closeOnSuccess: Boolean = false) {
        message = if (outcome.ok) "$label: $okText" else "$label: ${outcome.error ?: failedText}"
        isError = !outcome.ok
        if (outcome.ok) {
            reloadKey++
            if (closeOnSuccess) {
                showActions = false
                selected = null
            }
        }
    }

    fun perform(
        label: String,
        closeOnSuccess: Boolean = false,
        onSuccess: (() -> Unit)? = null,
        block: suspend () -> PackageControl.Outcome
    ) {
        if (busy != null) return
        busy = label
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { block() }.getOrElse {
                    PackageControl.Outcome(false, error = it.message)
                }
            }
            busy = null
            if (outcome.ok) onSuccess?.invoke()
            report(label, outcome, closeOnSuccess)
        }
    }

    val filtered = remember(apps, query, includeSystem) {
        val needle = query.trim()
        apps.filter { app ->
            (!app.isSystem || includeSystem) &&
                (needle.isBlank() ||
                    app.label.contains(needle, ignoreCase = true) ||
                    app.packageName.contains(needle, ignoreCase = true))
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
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
            TextButton(onClick = { reloadKey++ }) {
                Icon(painterResource(R.drawable.ic_refresh_24), contentDescription = null)
            }
        }
        FilterChip(
            selected = includeSystem,
            onClick = { includeSystem = !includeSystem },
            label = { Text(stringResource(R.string.rsx_tools_packages_include_system)) }
        )

        ToolMessage(message = message, isError = isError, onDismiss = { message = null })

        when {
            loading -> Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) { CircularProgressIndicator() }
            filtered.isEmpty() -> ToolEmpty()
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                items(filtered, key = { it.packageName }) { app ->
                    AppRow(
                        app = app,
                        onClick = {
                            selected = app
                            showActions = true
                        }
                    )
                }
            }
        }
    }

    if (showActions) {
        selected?.let { app ->
            PackageActionDialog(
                app = app,
                running = running,
                busy = busy,
                batteryExempt = batteryExempt,
                onDismiss = { showActions = false },
                onPerform = { label, closeOnSuccess, block ->
                    perform(label, closeOnSuccess, block = block)
                },
                onToggleBattery = { want ->
                    perform(batteryLabel, onSuccess = { batteryExempt = want }) {
                        PackageControl.setBatteryExempt(app.packageName, want)
                    }
                },
                onRequestConfirm = {
                    showActions = false
                    pendingConfirm = it
                },
                onAppOps = {
                    showActions = false
                    showAppOps = true
                }
            )
        }
    }

    if (pendingConfirm != null) {
        selected?.let { app ->
            val action = pendingConfirm!!
            val confirmLabel = stringResource(
                if (action == PendingPackageAction.CLEAR_DATA) R.string.rsx_tools_packages_clear_data
                else R.string.rsx_tools_packages_uninstall
            )
            val confirmBody = stringResource(
                if (action == PendingPackageAction.CLEAR_DATA) R.string.rsx_tools_packages_clear_data_confirm
                else R.string.rsx_tools_packages_uninstall_confirm,
                app.packageName
            )
            ConfirmToolDialog(
                title = confirmLabel,
                body = confirmBody,
                confirmLabel = confirmLabel,
                destructive = true,
                onConfirm = {
                    pendingConfirm = null
                    perform(confirmLabel, closeOnSuccess = true) {
                        val userId = PackageControl.userIdOf(app.uid)
                        if (action == PendingPackageAction.CLEAR_DATA) {
                            PackageControl.clearData(app.packageName, userId)
                        } else {
                            PackageControl.uninstall(
                                app.packageName,
                                userId,
                                systemApp = app.isSystem,
                                keepData = false
                            )
                        }
                    }
                },
                onDismiss = { pendingConfirm = null }
            )
        }
    }

    if (showAppOps) {
        selected?.let { app ->
            AppOpsDialog(
                app = app,
                running = running,
                onDismiss = { showAppOps = false }
            )
        }
    }
}

@Composable
private fun AppRow(app: AppEntry, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AppIcon(app)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp)
        ) {
            Text(app.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
            Text(
                text = app.packageName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
        if (app.isSystem) {
            Text(
                text = stringResource(R.string.rsx_tools_packages_system),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.tertiary
            )
        } else if (!app.enabled) {
            Text(
                text = stringResource(R.string.rsx_tools_packages_disabled),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun AppIcon(app: AppEntry) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val sizePx = with(density) { 40.dp.roundToPx() }
    val bitmap by produceState<Bitmap?>(initialValue = null, app.packageName) {
        value = withContext(Dispatchers.IO) {
            AppIconCache.getOrLoadBitmap(context, app.info, app.uid / 100_000, sizePx)
        }
    }
    val bmp = bitmap
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.size(40.dp)
        )
    } else {
        Box(
            modifier = Modifier
                .size(40.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape)
        ) { }
    }
}

private fun loadApps(context: Context): List<AppEntry> {
    val pm = context.packageManager

    // On MIUI/HyperOS the app's own PackageManager is filtered behind the runtime-granted
    // GET_INSTALLED_APPS permission and returns only this app. The shell-side package manager
    // (the same one the firewall uses) is not subject to that filter, so prefer it whenever the
    // service is alive and fall back to the local list only when the binder is unavailable.
    val remote = if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
        runCatching { PackageEnumerator.installedApplications(0) }.getOrNull()
    } else {
        null
    }
    val infos = remote?.takeIf { it.isNotEmpty() } ?: pm.getInstalledApplications(0)

    return infos.mapNotNull { info ->
        if (info.packageName == context.packageName) return@mapNotNull null
        val localInfo = runCatching { pm.getApplicationInfo(info.packageName, 0) }.getOrNull() ?: info
        val system = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
        AppEntry(
            packageName = info.packageName,
            label = AppIconCache.getLabel(context, localInfo),
            uid = info.uid,
            info = localInfo,
            isSystem = system,
            enabled = info.enabled
        )
    }.sortedBy { it.label.lowercase() }
}

@Composable
private fun PackageActionDialog(
    app: AppEntry,
    running: Boolean,
    busy: String?,
    batteryExempt: Boolean?,
    onDismiss: () -> Unit,
    onPerform: (String, Boolean, suspend () -> PackageControl.Outcome) -> Unit,
    onToggleBattery: (Boolean) -> Unit,
    onRequestConfirm: (PendingPackageAction) -> Unit,
    onAppOps: () -> Unit
) {
    val userId = PackageControl.userIdOf(app.uid)
    val forceStopLabel = stringResource(R.string.rsx_tools_packages_force_stop)
    val clearCacheLabel = stringResource(R.string.rsx_tools_packages_clear_cache)
    val toggleEnabledLabel = stringResource(
        if (app.enabled) R.string.rsx_tools_packages_disable
        else R.string.rsx_tools_packages_enable
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(app.label) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "${app.packageName}\nUID ${app.uid} · user $userId",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (busy != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                        Text(busy, style = MaterialTheme.typography.bodySmall)
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                ActionButton(
                    label = forceStopLabel,
                    // `running` is the ShizukuX service state, not the target app's process state.
                    // Without the service no privileged command can run, so keep every action behind
                    // the same gate; a cached process appearing later is handled by the list refresh.
                    enabled = running && busy == null,
                    onClick = {
                        onPerform(
                            forceStopLabel,
                            false
                        ) { PackageControl.forceStop(app.packageName, userId) }
                    }
                )
                ActionButton(
                    label = clearCacheLabel,
                    enabled = running && busy == null,
                    onClick = {
                        onPerform(
                            clearCacheLabel,
                            false
                        ) { PackageControl.clearCache(app.packageName, userId) }
                    }
                )
                ActionButton(
                    label = stringResource(R.string.rsx_tools_packages_clear_data),
                    enabled = running && busy == null,
                    onClick = { onRequestConfirm(PendingPackageAction.CLEAR_DATA) }
                )
                ActionButton(
                    label = toggleEnabledLabel,
                    enabled = running && busy == null,
                    onClick = {
                        onPerform(toggleEnabledLabel, false) {
                            PackageControl.setEnabled(app.packageName, userId, !app.enabled)
                        }
                    }
                )
                ActionButton(
                    label = stringResource(
                        if (batteryExempt == true) R.string.rsx_tools_packages_battery_remove
                        else R.string.rsx_tools_packages_battery_add
                    ) + when (batteryExempt) {
                        true -> " ✓"
                        false -> ""
                        null -> " …"
                    },
                    enabled = running && busy == null,
                    onClick = { onToggleBattery(batteryExempt != true) }
                )
                ActionButton(
                    label = stringResource(R.string.rsx_tools_packages_appops),
                    enabled = running && busy == null,
                    onClick = onAppOps
                )
                ActionButton(
                    label = stringResource(R.string.rsx_tools_packages_uninstall),
                    enabled = running && busy == null,
                    onClick = { onRequestConfirm(PendingPackageAction.UNINSTALL) }
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.rsx_tools_close)) }
        }
    )
}

@Composable
private fun ActionButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = label,
            modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodyLarge
        )
    }
}

private val commonAppOps = listOf(
    "CAMERA",
    "RECORD_AUDIO",
    "FINE_LOCATION",
    "COARSE_LOCATION",
    "POST_NOTIFICATION",
    "READ_CLIPBOARD",
    "WRITE_CLIPBOARD",
    "READ_CONTACTS",
    "READ_SMS",
    "SYSTEM_ALERT_WINDOW",
    "GET_USAGE_STATS",
    "REQUEST_INSTALL_PACKAGES"
)

private val appOpModes = listOf("allow", "deny", "ignore", "default")

@Composable
private fun AppOpsDialog(
    app: AppEntry,
    running: Boolean,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val userId = PackageControl.userIdOf(app.uid)
    var ops by remember { mutableStateOf<Map<String, PackageControl.AppOpState>>(emptyMap()) }
    var loading by remember { mutableStateOf(true) }
    var customOp by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var messageIsError by remember { mutableStateOf(false) }
    var reloadKey by remember { mutableIntStateOf(0) }
    val failedText = stringResource(R.string.rsx_tools_failed)

    LaunchedEffect(reloadKey, running) {
        loading = true
        ops = if (running) {
            withContext(Dispatchers.IO) { PackageControl.appOps(app.packageName, userId) }.orEmpty()
        } else {
            emptyMap()
        }
        loading = false
    }

    fun setMode(op: String, mode: String) {
        if (!running || op.isBlank()) return
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                PackageControl.setAppOpMode(app.packageName, userId, op, mode, clearUidOverride = true)
            }
            message = if (outcome.ok) "$op: $mode" else (outcome.error ?: failedText)
            messageIsError = !outcome.ok
            if (outcome.ok) reloadKey++
        }
    }

    val opNames = remember(ops) {
        (commonAppOps + ops.keys).distinct().sorted()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rsx_tools_packages_appops_title, app.label)) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 500.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ToolMessage(message = message, isError = messageIsError, onDismiss = { message = null })
                if (loading) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                } else {
                    opNames.forEach { op ->
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = op,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = ops[op]?.effective ?: "default",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                appOpModes.forEach { mode ->
                                    TextButton(
                                        onClick = { setMode(op, mode) },
                                        enabled = running
                                    ) {
                                        Text(mode, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                    }
                }
                HorizontalDivider()
                OutlinedTextField(
                    value = customOp,
                    onValueChange = { customOp = it },
                    label = { Text(stringResource(R.string.rsx_tools_packages_appops_custom)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    appOpModes.forEach { mode ->
                        TextButton(
                            onClick = { setMode(customOp.trim(), mode) },
                            enabled = running && customOp.isNotBlank()
                        ) {
                            Text(mode, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.rsx_tools_close)) }
        }
    )
}
