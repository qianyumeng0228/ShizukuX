package af.shizuku.manager.module

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import af.shizuku.manager.R
import af.shizuku.manager.module.store.ModuleStoreClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku
import java.util.Locale

/**
 * State and operations of the unified module centre.
 *
 * The page used to expose only [AdbModule] rows. It now merges the local ADB backend with
 * Axeron plugins discovered through the privileged shell, and every action is dispatched to the
 * backend that owns the row. Keeping both families behind [ModuleEntry] lets the two hosts - the
 * standalone activity and the shell - render one list without branching on storage details.
 */
class ModulesController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onToast: (CharSequence) -> Unit = {}
) {

    /** Every installed module from both backends, before the source filter is applied. */
    var modules by mutableStateOf<List<ModuleEntry>>(emptyList())
        private set

    /** Which source chip is selected. */
    var filter by mutableStateOf(ModuleFilter.ALL)
        private set

    /** Non-fatal Axeron scan problem, shown as a strip instead of a failure dialog. */
    var axeronWarning by mutableStateOf<String?>(null)
        private set

    /** Running service pids per Axeron module key; empty for modules without a service. */
    var axeronServices by mutableStateOf<Map<String, List<Int>>>(emptyMap())
        private set

    var health by mutableStateOf<Map<String, ModuleHealthStatus>>(emptyMap())
        private set
    var healthChecked by mutableStateOf(false)
        private set
    var loaded by mutableStateOf(false)
        private set
    var installing by mutableStateOf(false)
        private set
    var checking by mutableStateOf(false)
        private set
    var busyModule by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var output by mutableStateOf<ModuleOutput?>(null)
        private set
    var pendingDelete by mutableStateOf<ModuleEntry?>(null)
        private set

    /** Import flow waiting for the "current world / both worlds" choice. */
    var pendingInstall by mutableStateOf<Uri?>(null)
        private set
    // Trust lives in ModuleSettings (not in AdbModule), so it needs its own observable state -
    // otherwise granting trust would write the preference without ever recomposing the card.
    var trustedIds by mutableStateOf<Set<String>>(emptySet())
        private set
    // Chinese name/description published by the store catalog, cached on the last successful
    // store refresh. Axeron plugins are not in the catalog, so only ADB rows consult this.
    var catalogLocalization by mutableStateOf<Map<String, Pair<String?, String?>>>(emptyMap())
        private set

    /** Rows after the source filter; composition reads [filter], so changing it recomposes. */
    val visibleModules: List<ModuleEntry>
        get() = modules.filter { filter.matches(it.backend) }

    val adbCount: Int get() = modules.count { it.backend == ModuleBackend.ADB }
    val axeronCount: Int get() = modules.count { it.backend == ModuleBackend.AXERON }

    fun serviceRunning(): Boolean = Shizuku.pingBinder()

    fun selectFilter(value: ModuleFilter) {
        filter = value
    }

    fun refresh() {
        scope.launch { refreshInternal() }
    }

    /** Rescan both backends, then refresh ADB health chips against the new list. */
    fun refreshAndCheck() {
        scope.launch {
            refreshInternal()
            checkHealthInternal()
        }
    }

    private suspend fun refreshInternal() {
        catalogLocalization = ModuleStoreClient.cachedLocalization(context)

        var adbFailure: String? = null
        val adbEntries = runCatching { AdbModuleManager.listModules(context) }
            .onFailure { adbFailure = it.message ?: it.toString() }
            .getOrDefault(emptyList())
            .map(::AdbModuleEntry)

        var axeronEntries: List<ModuleEntry> = emptyList()
        var axeronPlugins: List<AxeronPlugin> = emptyList()
        var axeronScanOk = false
        axeronWarning = null
        if (Shizuku.pingBinder()) {
            runCatching {
                var scan = AxeronPluginManager.listPlugins()
                // Markers written by AxManager (or a previous ShizukuX run) are settled before
                // the list is shown, so a plugin cannot stay stuck at "pending" forever.
                if (scan.plugins.any { it.pendingRemove || it.updatePending }) {
                    AxeronPluginManager.settlePending(context)
                    scan = AxeronPluginManager.listPlugins()
                }
                scan
            }
                .onSuccess { scan ->
                    axeronScanOk = true
                    axeronPlugins = scan.plugins
                    axeronEntries = scan.plugins.map(::AxeronModuleEntry)
                    // AxManager rebuilds xbin at every start; doing it after a successful scan
                    // keeps links correct for plugins installed outside this app too.
                    runCatching { AxeronPluginManager.syncAllXbin() }
                    if (scan.skipped > 0) {
                        axeronWarning = context.getString(
                            R.string.modules_axeron_skipped,
                            scan.skipped
                        )
                    }
                }
                .onFailure {
                    axeronWarning = context.getString(
                        R.string.modules_axeron_scan_failed,
                        it.message ?: it.toString()
                    )
                }
        }

        // Services are only scanned when at least one plugin can run one, so a module page with
        // action-only plugins does not pay for a /proc pass on every refresh.
        var servicePids: Map<String, List<Int>> = emptyMap()
        if (axeronPlugins.any { it.hasService }) {
            runCatching { AxeronPluginManager.scanServices() }
                .onSuccess { scan ->
                    servicePids = axeronPlugins
                        .filter { it.hasService }
                        .associate { plugin ->
                            AxeronModuleEntry(plugin).key to AxeronPluginManager.pidsFor(scan, plugin)
                        }
                }
                .onFailure {
                    axeronWarning = context.getString(
                        R.string.modules_axeron_service_scan_failed,
                        it.message ?: it.toString()
                    )
                }
        }
        axeronServices = servicePids

        // A plugin removed by AxManager leaves its WebUI copy behind; drop what the fresh scan
        // no longer knows about. Only after a successful scan, so a transient failure cannot wipe
        // a page that is still installed.
        if (axeronScanOk) {
            runCatching { AxeronPluginManager.pruneWebUiCache(context, axeronPlugins) }
        }

        modules = (adbEntries + axeronEntries).sortedWith(
            compareBy<ModuleEntry> { !it.enabled }
                .thenBy { it.name.lowercase(Locale.ROOT) }
                .thenBy { it.key }
        )
        trustedIds = adbEntries
            .filter { ModuleSettings.isModuleTrusted(it.id) }
            .map { it.id }
            .toSet()
        adbFailure?.let { message = it }
        loaded = true
    }

    /** Called when the host comes back to the foreground; only refreshes once the first load ran. */
    fun onHostResumed() {
        if (loaded) refresh()
    }

    /**
     * True when the running server is root: only then can the other (shell) world be written as
     * well. An ADB-shell server cannot create files under /data/adb.
     */
    fun canInstallToBothWorlds(): Boolean =
        runCatching { AxeronPluginManager.preferredRoot().storage == AxeronStorage.ROOT }
            .getOrDefault(false)

    fun askInstall(uri: Uri) {
        pendingInstall = uri
    }

    fun cancelInstall() {
        pendingInstall = null
    }

    fun confirmInstall(bothWorlds: Boolean) {
        val uri = pendingInstall ?: return
        pendingInstall = null
        install(uri, bothWorlds)
    }

    fun install(uri: Uri, bothWorlds: Boolean = false) {
        if (installing) return
        scope.launch {
            installing = true
            runCatching {
                ModuleZipInspector.prepare(context, uri).use { prepared ->
                    if (prepared.isAxeronPlugin) {
                        val preferred = AxeronPluginManager.preferredRoot()
                        val targets = if (bothWorlds) {
                            AxeronPluginManager.roots.sortedBy { it.storage != preferred.storage }
                        } else {
                            listOf(preferred)
                        }
                        val installed = ArrayList<String>()
                        for (target in targets) {
                            runCatching { AxeronPluginManager.install(context, prepared, target) }
                                .onSuccess { installed += it.name }
                                .onFailure {
                                    if (target == preferred) throw it
                                    // The primary world succeeded: report the second one as a
                                    // partial failure instead of pretending the whole import failed.
                                    message = context.getString(
                                        R.string.modules_axeron_install_second_failed,
                                        target.base,
                                        it.message ?: it.toString()
                                    )
                                }
                        }
                        onToast(
                            context.getString(
                                R.string.modules_axeron_installed_ok,
                                installed.firstOrNull().orEmpty()
                            )
                        )
                    } else {
                        val module = AdbModuleManager.install(context, uri)
                        onToast(context.getString(R.string.modules_installed_ok, module.name))
                    }
                }
            }.onFailure {
                message = context.getString(
                    R.string.modules_install_failed,
                    it.message ?: it.toString()
                )
            }
            installing = false
            healthChecked = false
            refresh()
        }
    }

    fun checkHealth() {
        if (checking) return
        scope.launch { checkHealthInternal() }
    }

    private suspend fun checkHealthInternal() {
        if (checking) return
        checking = true
        runCatching {
            val adbEntries = modules.filterIsInstance<AdbModuleEntry>()
            adbEntries.associate {
                it.key to AdbModuleManager.inspectModuleHealth(it.module)
            }
        }.onSuccess { map ->
            // Keep the full unified list; only the ADB rows carry health results.
            health = map
            healthChecked = true
        }.onFailure { message = it.message ?: it.toString() }
        checking = false
    }

    fun toggle(entry: ModuleEntry) {
        if (busyModule != null) return
        scope.launch {
            busyModule = entry.key
            runCatching {
                when (entry) {
                    is AdbModuleEntry -> AdbModuleManager.setEnabled(entry.module, !entry.enabled)
                    is AxeronModuleEntry -> AxeronPluginManager.setEnabled(entry.plugin, !entry.enabled)
                }
            }.onFailure { message = it.message ?: it.toString() }
            busyModule = null
            healthChecked = false
            refresh()
        }
    }

    fun runScript(entry: ModuleEntry, isService: Boolean) {
        if (busyModule != null) return
        if (!Shizuku.pingBinder()) {
            message = context.getString(R.string.modules_need_service)
            return
        }
        scope.launch {
            busyModule = entry.key
            runCatching {
                when (entry) {
                    is AdbModuleEntry -> if (isService) {
                        AdbModuleManager.runService(entry.module)
                    } else {
                        AdbModuleManager.runAction(entry.module)
                    }

                    is AxeronModuleEntry -> if (isService) {
                        startSummary(AxeronPluginManager.startService(entry.plugin))
                    } else {
                        AxeronPluginManager.runAction(entry.plugin)
                    }
                }
            }.onSuccess { result ->
                output = ModuleOutput(
                    title = entry.name + " · " + if (isService) "service.sh" else "action.sh",
                    result = result
                )
                healthChecked = false
            }.onFailure { message = it.message ?: it.toString() }
            busyModule = null
            refresh()
        }
    }

    /**
     * Starts or stops the plugin's `service.sh`, whichever the running state calls for. The card
     * reads the same [axeronServices] map this function updates through [refresh].
     */
    fun toggleService(entry: AxeronModuleEntry) {
        if (busyModule != null) return
        if (!Shizuku.pingBinder()) {
            message = context.getString(R.string.modules_need_service)
            return
        }
        val running = axeronServices[entry.key].orEmpty().isNotEmpty()
        scope.launch {
            busyModule = entry.key
            runCatching {
                if (running) {
                    stopSummary(AxeronPluginManager.stopService(entry.plugin))
                } else {
                    startSummary(AxeronPluginManager.startService(entry.plugin))
                }
            }.onSuccess { result ->
                output = ModuleOutput(entry.name + " · service.sh", result)
                healthChecked = false
            }.onFailure { message = it.message ?: it.toString() }
            busyModule = null
            refresh()
        }
    }

    fun showServiceLog(entry: AxeronModuleEntry) {
        if (busyModule != null) return
        if (!Shizuku.pingBinder()) {
            message = context.getString(R.string.modules_need_service)
            return
        }
        scope.launch {
            busyModule = entry.key
            runCatching { AxeronPluginManager.readServiceLog(entry.plugin) }
                .onSuccess { log ->
                    output = ModuleOutput(
                        title = entry.name + " · service.log",
                        result = ModuleActionResult(
                            exitCode = 0,
                            stdout = log.ifBlank {
                                context.getString(R.string.modules_axeron_service_log_empty)
                            },
                            stderr = ""
                        )
                    )
                }
                .onFailure { message = it.message ?: it.toString() }
            busyModule = null
        }
    }

    fun runPostFsData(entry: AxeronModuleEntry) {
        if (busyModule != null) return
        if (!Shizuku.pingBinder()) {
            message = context.getString(R.string.modules_need_service)
            return
        }
        scope.launch {
            busyModule = entry.key
            runCatching { AxeronPluginManager.runPluginScript(entry.plugin, "post-fs-data.sh", "post-fs-data") }
                .onSuccess { result ->
                    output = ModuleOutput(
                        entry.name + " · post-fs-data.sh",
                        ModuleActionResult(
                            result.exitCode,
                            result.output.ifBlank { context.getString(R.string.modules_axeron_service_log_empty) },
                            "log: ${result.logPath}"
                        )
                    )
                }
                .onFailure { message = it.message ?: it.toString() }
            busyModule = null
        }
    }

    fun applySystemProp(entry: AxeronModuleEntry) {
        if (busyModule != null) return
        if (!Shizuku.pingBinder()) {
            message = context.getString(R.string.modules_need_service)
            return
        }
        scope.launch {
            busyModule = entry.key
            runCatching { AxeronPluginManager.applySystemProp(entry.plugin) }
                .onSuccess { result ->
                    output = ModuleOutput(
                        entry.name + " · system.prop",
                        ModuleActionResult(
                            result.exitCode,
                            result.output.ifBlank { context.getString(R.string.modules_axeron_service_log_empty) },
                            "log: ${result.logPath}"
                        )
                    )
                }
                .onFailure { message = it.message ?: it.toString() }
            busyModule = null
        }
    }

    fun showDiagnostics(entry: AxeronModuleEntry) {
        if (busyModule != null) return
        if (!Shizuku.pingBinder()) {
            message = context.getString(R.string.modules_need_service)
            return
        }
        scope.launch {
            busyModule = entry.key
            runCatching { AxeronPluginManager.diagnostics(entry.plugin) }
                .onSuccess { report ->
                    output = ModuleOutput(
                        entry.name + " · diagnostics",
                        ModuleActionResult(0, report, "")
                    )
                }
                .onFailure { message = it.message ?: it.toString() }
            busyModule = null
        }
    }

    private fun startSummary(status: AxeronPluginManager.ServiceStatus): ModuleActionResult =
        when {
            status.alreadyRunning -> ModuleActionResult(
                exitCode = 0,
                stdout = context.getString(
                    R.string.modules_axeron_service_already,
                    status.pids.joinToString(", ")
                ),
                stderr = ""
            )

            status.exitedImmediately -> ModuleActionResult(
                exitCode = -1,
                stdout = context.getString(
                    R.string.modules_axeron_service_exited,
                    status.logTail.trim()
                ),
                stderr = ""
            )

            else -> ModuleActionResult(
                exitCode = 0,
                stdout = buildString {
                    append(
                        context.getString(
                            R.string.modules_axeron_service_started,
                            status.pids.firstOrNull() ?: 0,
                            status.logPath
                        )
                    )
                    if (status.logTail.isNotBlank()) {
                        append("\n\n")
                        append(status.logTail.trim())
                    }
                },
                stderr = ""
            )
        }

    private fun stopSummary(result: AxeronPluginManager.ServiceStop): ModuleActionResult =
        when {
            result.stoppedPids.isEmpty() && result.remainingPids.isEmpty() -> ModuleActionResult(
                exitCode = 0,
                stdout = context.getString(R.string.modules_axeron_service_none),
                stderr = ""
            )

            result.remainingPids.isEmpty() -> ModuleActionResult(
                exitCode = 0,
                stdout = context.getString(
                    if (result.forced) R.string.modules_axeron_service_stopped_forced
                    else R.string.modules_axeron_service_stopped,
                    result.stoppedPids.size
                ),
                stderr = ""
            )

            else -> ModuleActionResult(
                exitCode = -1,
                stdout = context.getString(
                    R.string.modules_axeron_service_left,
                    result.remainingPids.joinToString(", ")
                ),
                stderr = ""
            )
        }

    fun delete(entry: ModuleEntry, alsoOtherWorld: Boolean = false) {
        scope.launch {
            runCatching {
                when (entry) {
                    is AdbModuleEntry -> AdbModuleManager.delete(entry.module)
                    // Axeron runs uninstall.sh and removes the tree itself; AxManager's
                    // deferred `remove` marker is still honoured when another manager wrote it.
                    is AxeronModuleEntry -> {
                        val result = AxeronPluginManager.uninstall(entry.plugin, context)
                        val script = result.uninstall
                        if (script != null && (script.output.isNotBlank() || !script.ok)) {
                            output = ModuleOutput(
                                entry.name + " · uninstall.sh",
                                ModuleActionResult(script.exitCode, script.output, "")
                            )
                        } else {
                            onToast(context.getString(R.string.modules_axeron_uninstalled, result.name))
                        }
                        if (alsoOtherWorld) {
                            val other = modules.filterIsInstance<AxeronModuleEntry>().firstOrNull {
                                it.plugin.dirName == entry.plugin.dirName &&
                                    it.plugin.storage != entry.plugin.storage
                            }
                            if (other != null) {
                                runCatching { AxeronPluginManager.uninstall(other.plugin, context) }
                                    .onFailure {
                                        message = context.getString(
                                            R.string.modules_axeron_install_second_failed,
                                            other.plugin.storage.name,
                                            it.message ?: it.toString()
                                        )
                                    }
                            }
                        }
                    }
                }
            }.onFailure { message = it.message ?: it.toString() }
            pendingDelete = null
            healthChecked = false
            refresh()
        }
    }

    fun setTrusted(entry: ModuleEntry, trusted: Boolean) {
        val adb = entry as? AdbModuleEntry ?: return
        ModuleSettings.setModuleTrusted(adb.id, trusted)
        trustedIds = if (trusted) trustedIds + adb.id else trustedIds - adb.id
        healthChecked = false
    }

    fun askDelete(entry: ModuleEntry) {
        pendingDelete = entry
    }

    fun dismissMessage() {
        message = null
    }

    fun dismissOutput() {
        output = null
    }

    fun cancelDelete() {
        pendingDelete = null
    }
}
