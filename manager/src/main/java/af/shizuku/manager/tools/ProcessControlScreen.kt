package af.shizuku.manager.tools

import android.os.Process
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import af.shizuku.manager.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ProcessFilter { ALL, USER, SYSTEM }

private data class ProcDetail(
    val status: Map<String, String>,
    val cmdline: String,
    val cgroup: List<Pair<String, String>>,
    val oomScore: String?
)

@Composable
fun ProcessControlScreen(running: Boolean) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(ProcessFilter.ALL) }
    var procs by remember { mutableStateOf<List<ProcessControl.Proc>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<ProcessControl.Proc?>(null) }
    var detail by remember { mutableStateOf<ProcDetail?>(null) }
    var detailLoading by remember { mutableStateOf(false) }
    var signalConfirm by remember { mutableStateOf<Pair<ProcessControl.Proc, ProcessControl.Signal>?>(null) }
    val okText = stringResource(R.string.rsx_tools_ok)

    LaunchedEffect(reloadKey, running) {
        if (!running) {
            procs = emptyList()
            loading = false
            return@LaunchedEffect
        }
        loading = true
        val result = withContext(Dispatchers.IO) { ProcessControl.list() }
        result.onSuccess { procs = it }
        result.onFailure {
            procs = emptyList()
            message = it.message
            isError = true
        }
        loading = false
    }

    LaunchedEffect(selected?.pid) {
        val proc = selected ?: return@LaunchedEffect
        detail = null
        detailLoading = true
        detail = withContext(Dispatchers.IO) {
            val status = ProcessControl.readProc(proc.pid, "status")
            val cmdline = ProcessControl.readProc(proc.pid, "cmdline")
            val cgroup = ProcessControl.readProc(proc.pid, "cgroup")
            val oom = ProcessControl.readProc(proc.pid, "oom_score_adj")
            ProcDetail(
                status = if (status.ok) ProcessControl.parseStatus(status.text) else emptyMap(),
                cmdline = if (cmdline.ok) cmdline.text else "",
                cgroup = if (cgroup.ok) ProcessControl.parseCgroup(cgroup.text) else emptyList(),
                oomScore = oom.text.takeIf { oom.ok }?.trim()
            )
        }
        detailLoading = false
    }

    val filtered = remember(procs, query, filter) {
        val needle = query.trim()
        procs.filter { proc ->
            val matchesFilter = when (filter) {
                ProcessFilter.ALL -> true
                ProcessFilter.USER -> proc.isUserApp
                ProcessFilter.SYSTEM -> !proc.isUserApp
            }
            matchesFilter && (
                needle.isBlank() ||
                    proc.name.contains(needle, ignoreCase = true) ||
                    proc.args.contains(needle, ignoreCase = true) ||
                    proc.pid.toString() == needle
                )
        }
    }

    fun signal(proc: ProcessControl.Proc, sig: ProcessControl.Signal) {
        scope.launch {
            val outcome = withContext(Dispatchers.IO) { ProcessControl.signal(proc.pid, sig) }
            message = if (outcome.ok) "${sig.name} ${proc.pid}: $okText"
            else "${sig.name} ${proc.pid}: ${outcome.text}"
            isError = !outcome.ok
            if (outcome.ok) {
                signalConfirm = null
                selected = null
                reloadKey++
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(stringResource(R.string.rsx_tools_search)) }
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ProcessFilter.entries.forEach { f ->
                FilterChip(
                    selected = filter == f,
                    onClick = { filter = f },
                    label = {
                        Text(
                            stringResource(
                                when (f) {
                                    ProcessFilter.ALL -> R.string.rsx_tools_processes_all
                                    ProcessFilter.USER -> R.string.rsx_tools_processes_user
                                    ProcessFilter.SYSTEM -> R.string.rsx_tools_processes_system
                                }
                            )
                        )
                    }
                )
            }
            TextButton(onClick = { reloadKey++ }, enabled = running) {
                Text(stringResource(R.string.rsx_tools_refresh))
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
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                items(filtered, key = { it.pid }) { proc ->
                    ProcessRow(proc = proc, onClick = { selected = proc })
                }
            }
        }
    }

    selected?.let { proc ->
        ProcessDetailDialog(
            proc = proc,
            detail = detail,
            loading = detailLoading,
            onDismiss = {
                selected = null
                detail = null
            },
            onSignal = { signalConfirm = proc to it }
        )
    }

    signalConfirm?.let { (proc, sig) ->
        ConfirmToolDialog(
            title = stringResource(R.string.rsx_tools_processes_signal_title),
            body = stringResource(R.string.rsx_tools_processes_signal_body, sig.name, proc.pid, proc.name),
            confirmLabel = sig.name,
            destructive = true,
            onConfirm = { signal(proc, sig) },
            onDismiss = { signalConfirm = null }
        )
    }
}

@Composable
private fun ProcessRow(proc: ProcessControl.Proc, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = proc.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1
            )
            Text(
                text = "PID ${proc.pid} · ${proc.user} · ${proc.state}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
        Text(
            text = formatKb(proc.rss),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (proc.pid == Process.myPid()) {
            Text(
                text = stringResource(R.string.rsx_tools_processes_self),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
    }
}

@Composable
private fun ProcessDetailDialog(
    proc: ProcessControl.Proc,
    detail: ProcDetail?,
    loading: Boolean,
    onDismiss: () -> Unit,
    onSignal: (ProcessControl.Signal) -> Unit
) {
    val canSignal = proc.pid != Process.myPid() && proc.pid != 1
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(proc.name) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "PID ${proc.pid} · PPID ${proc.ppid} · ${proc.user} (${proc.uid})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "state=${proc.state} · RSS=${formatKb(proc.rss)} · VSZ=${formatKb(proc.vsz)}",
                    style = MaterialTheme.typography.bodySmall
                )
                proc.label?.let {
                    Text(
                        text = "SELinux: $it",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace
                    )
                }
                proc.args.takeIf { it.isNotBlank() }?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace
                    )
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                if (loading) {
                    CircularProgressIndicator(modifier = Modifier.padding(8.dp))
                } else if (detail != null) {
                    detail.status["Threads"]?.let { Text("Threads: $it", style = MaterialTheme.typography.bodySmall) }
                    detail.status["VmRSS"]?.let { Text("VmRSS: $it", style = MaterialTheme.typography.bodySmall) }
                    detail.status["State"]?.let { Text("Kernel state: $it", style = MaterialTheme.typography.bodySmall) }
                    detail.oomScore?.let { Text("oom_score_adj: $it", style = MaterialTheme.typography.bodySmall) }
                    detail.cmdline.takeIf { it.isNotBlank() }?.let {
                        Text(
                            text = it.trim(),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    if (detail.cgroup.isNotEmpty()) {
                        Text(
                            text = "cgroup:\n" + detail.cgroup.joinToString("\n") { "${it.first}: ${it.second}" },
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ProcessControl.Signal.entries.forEach { sig ->
                        TextButton(
                            onClick = { onSignal(sig) },
                            enabled = canSignal
                        ) { Text(sig.name) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.rsx_tools_close)) }
        }
    )
}
