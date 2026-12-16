package af.shizuku.manager.module

import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import af.shizuku.manager.R
import af.shizuku.manager.ShizukuSettings
import af.shizuku.manager.app.ThemeHelper
import af.shizuku.manager.home.compose.GlassCard
import af.shizuku.manager.home.compose.GlassPageMetrics
import af.shizuku.manager.home.compose.GlassPageScaffold
import af.shizuku.manager.ui.compose.ShizukuIcon
import af.shizuku.manager.utils.GlassComposeActivity
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

/**
 * Phone-side entry point for the ADB module system.
 *
 * ShizukuX has shipped a complete [AdbModuleManager] (install / enable / trust / action /
 * service / health check / delete) for a while, but the only screen wired to it was the
 * TV variant, so phone users could not reach any of it. This activity is that missing
 * entry point and deliberately reuses the same manager, policy ([ModuleSettings]) and
 * strings instead of growing a second implementation.
 */
class ModulesActivity : GlassComposeActivity() {

    // All page state lives in the controller so the single-container shell can host the same
    // screen later; this activity is now only the standalone host.
    private val ctl by lazy {
        ModulesController(this, lifecycleScope) { msg ->
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private val installLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) ctl.askInstall(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            af.shizuku.core.ui.compose.AppTheme(
                darkTheme = isSystemInDarkTheme(),
                isBlackNightTheme = ThemeHelper.isBlackNightTheme(this),
                isOneUi = ShizukuSettings.isOneUiThemeEnabled(),
                forceGlass = ShizukuSettings.isGlassUi()
            ) {
                ModulesScreen(
                    modules = ctl.visibleModules,
                    totalCount = ctl.modules.size,
                    adbCount = ctl.adbCount,
                    axeronCount = ctl.axeronCount,
                    filter = ctl.filter,
                    axeronWarning = ctl.axeronWarning,
                    health = ctl.health,
                    healthChecked = ctl.healthChecked,
                    trustedIds = ctl.trustedIds,
                    loaded = ctl.loaded,
                    installing = ctl.installing,
                    checking = ctl.checking,
                    busyModule = ctl.busyModule,
                    serviceRunning = ctl.serviceRunning(),
                    axeronServices = ctl.axeronServices,
                    message = ctl.message,
                    output = ctl.output,
                    pendingDelete = ctl.pendingDelete,
                    onBack = { onBackPressedDispatcher.onBackPressed() },
                    // Modules is a peer destination, not a sub page: no up arrow regardless of how
                    // the page was entered.
                    showBack = false,
                    onSelectTab = { af.shizuku.manager.utils.GlassTabs.open(this, it) },
                    onFilterChange = { ctl.selectFilter(it) },
                    onInstall = { installLauncher.launch(arrayOf("application/zip", "application/octet-stream")) },
                    onCheck = { ctl.refreshAndCheck() },
                    onToggle = { ctl.toggle(it) },
                    onTrust = { module, trusted -> ctl.setTrusted(module, trusted) },
                    onRunAction = { ctl.runScript(it, isService = false) },
                    onRunService = { ctl.runScript(it, isService = true) },
                    onToggleAxeronService = { (it as? AxeronModuleEntry)?.let(ctl::toggleService) },
                    onShowAxeronLog = { (it as? AxeronModuleEntry)?.let(ctl::showServiceLog) },
                    onRunAxeronPostFsData = { (it as? AxeronModuleEntry)?.let(ctl::runPostFsData) },
                    onApplyAxeronSystemProp = { (it as? AxeronModuleEntry)?.let(ctl::applySystemProp) },
                    onShowAxeronDiagnostics = { (it as? AxeronModuleEntry)?.let(ctl::showDiagnostics) },
                    onOpenAxeronWebUi = { entry ->
                        (entry as? AxeronModuleEntry)?.let {
                            startActivity(AxeronWebUiActivity.intent(this, it.plugin))
                        }
                    },
                    onOpenWebUi = { module ->
                        val adb = (module as? AdbModuleEntry)?.module
                        if (adb?.webRoot != null) {
                            startActivity(ModuleWebUiActivity.intent(this, adb))
                        }
                    },
                    onDelete = { ctl.askDelete(it) },
                    onToggleRemove = { ctl.delete(it) },
                    onDismissMessage = { ctl.dismissMessage() },
                    onDismissOutput = { ctl.dismissOutput() },
                    onConfirmDelete = { entry, alsoOther -> ctl.delete(entry, alsoOther) },
                    onCancelDelete = { ctl.cancelDelete() },
                    onOpenStore = {
                        startActivity(android.content.Intent(this, ModuleStoreActivity::class.java))
                    },
                    catalogLocalization = ctl.catalogLocalization
                )

                // Axeron imports can go to one world or both; the ADB-shell world is only
                // writable when the running server is root.
                ctl.pendingInstall?.let {
                    val bothAllowed = ctl.canInstallToBothWorlds()
                    AlertDialog(
                        onDismissRequest = { ctl.cancelInstall() },
                        title = { Text(stringResourceCompat(R.string.modules_install_scope_title)) },
                        text = {
                            Text(
                                stringResourceCompat(
                                    if (bothAllowed) R.string.modules_install_scope_message
                                    else R.string.modules_install_scope_single
                                )
                            )
                        },
                        confirmButton = {
                            TextButton(
                                onClick = { ctl.confirmInstall(true) },
                                enabled = bothAllowed
                            ) { Text(stringResourceCompat(R.string.modules_install_both)) }
                        },
                        dismissButton = {
                            TextButton(onClick = { ctl.confirmInstall(false) }) {
                                Text(stringResourceCompat(R.string.modules_install_current))
                            }
                        }
                    )
                }
            }
        }
        ctl.refresh()

        // Tab switches should read as pages sliding sideways, not as a bare activity swap. The
        // app-bar activities already get this from MaterialSharedAxis; these Compose pages had no
        // transition at all.
        @Suppress("DEPRECATION")
        overridePendingTransition(R.anim.glass_tab_in_right, R.anim.glass_tab_out_left)
    }

    override fun onResume() {
        super.onResume()
        ctl.onHostResumed()
    }
}

data class ModuleOutput(
    val title: String,
    val result: ModuleActionResult
)

@Composable
internal fun ModulesScreen(
    modules: List<ModuleEntry>,
    totalCount: Int,
    adbCount: Int,
    axeronCount: Int,
    filter: ModuleFilter,
    axeronWarning: String?,
    health: Map<String, ModuleHealthStatus>,
    healthChecked: Boolean,
    trustedIds: Set<String>,
    loaded: Boolean,
    installing: Boolean,
    checking: Boolean,
    busyModule: String?,
    serviceRunning: Boolean,
    axeronServices: Map<String, List<Int>> = emptyMap(),
    message: String?,
    output: ModuleOutput?,
    pendingDelete: ModuleEntry?,
    onBack: () -> Unit,
    showBack: Boolean = true,
    onSelectTab: (Int) -> Unit = {},
    onFilterChange: (ModuleFilter) -> Unit,
    onInstall: () -> Unit,
    onCheck: () -> Unit,
    onToggle: (ModuleEntry) -> Unit,
    onTrust: (ModuleEntry, Boolean) -> Unit,
    onRunAction: (ModuleEntry) -> Unit,
    onRunService: (ModuleEntry) -> Unit,
    onToggleAxeronService: (ModuleEntry) -> Unit = {},
    onShowAxeronLog: (ModuleEntry) -> Unit = {},
    onOpenAxeronWebUi: (ModuleEntry) -> Unit = {},
    onRunAxeronPostFsData: (ModuleEntry) -> Unit = {},
    onApplyAxeronSystemProp: (ModuleEntry) -> Unit = {},
    onShowAxeronDiagnostics: (ModuleEntry) -> Unit = {},
    onOpenWebUi: (ModuleEntry) -> Unit,
    onDelete: (ModuleEntry) -> Unit,
    onToggleRemove: (ModuleEntry) -> Unit,
    onDismissMessage: () -> Unit,
    onDismissOutput: () -> Unit,
    onConfirmDelete: (ModuleEntry, Boolean) -> Unit,
    onCancelDelete: () -> Unit,
    // The single-container shell draws one floating bar for all five pages, so a hosted page must
    // not render a second one.
    showTabBar: Boolean = true,
    // Opens the online catalog. Kept as a callback (instead of starting the activity here) so
    // both hosts - the standalone activity and the shell - own their own navigation.
    onOpenStore: () -> Unit = {},
    // Chinese name/description from the last store refresh, keyed by module id. Only entries the
    // catalog actually translated are present; everything else keeps its module.prop text.
    catalogLocalization: Map<String, Pair<String?, String?>> = emptyMap()
) {
    GlassPageScaffold(
        title = stringResourceCompat(R.string.modules_center_title),
        subtitle = if (!loaded) {
            stringResourceCompat(R.string.modules_settings_title)
        } else {
            stringResourceCompat(R.string.modules_count, totalCount)
        },
        navigationIcon = {
            // The tab bar opens this page as a sibling of home, so the up arrow would be lying
            // about the nav graph; the system back gesture still returns there.
            if (showBack) {
                IconButton(onClick = onBack) {
                    ShizukuIcon(
                        icon = R.drawable.ic_arrow_back_24,
                        contentDescription = stringResourceCompat(R.string.action_back)
                    )
                }
            }
        },
        actions = {
            IconButton(onClick = onOpenStore) {
                ShizukuIcon(
                    icon = R.drawable.ic_outline_store_24,
                    contentDescription = stringResourceCompat(R.string.modules_store_title)
                )
            }
            IconButton(onClick = onInstall, enabled = !installing) {
                ShizukuIcon(
                    icon = R.drawable.ic_install_24,
                    contentDescription = stringResourceCompat(R.string.modules_install_zip)
                )
            }
            IconButton(onClick = onCheck, enabled = !checking) {
                ShizukuIcon(
                    icon = R.drawable.ic_refresh_24,
                    contentDescription = stringResourceCompat(R.string.modules_background_check_short)
                )
            }
        },
        showTabBar = showTabBar,
        selectedTab = af.shizuku.manager.utils.GlassTabs.INDEX_MODULES,
        onSelectTab = onSelectTab
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when {
                !loaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(32.dp))
                }

                totalCount == 0 -> EmptyModules(
                    onInstall = onInstall,
                    installing = installing,
                    onOpenStore = onOpenStore,
                    serviceRunning = serviceRunning,
                    warning = axeronWarning
                )

                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    // The shell draws one floating tab strip over every page instead of a Scaffold
                    // bottom bar, so a hosted page gets no bottom inset from the Scaffold: the last
                    // card's 删除 button ended up underneath the strip. Reserve the strip's own
                    // height (66.dp bar + 20.dp lift) plus the usual gap when hosted.
                    contentPadding = PaddingValues(
                        GlassPageMetrics.HorizontalPadding,
                        8.dp,
                        GlassPageMetrics.HorizontalPadding,
                        GlassPageMetrics.bottomInset(showTabBar)
                    ),
                    verticalArrangement = Arrangement.spacedBy(GlassPageMetrics.CardSpacing)
                ) {
                    item {
                        SourceFilterRow(
                            filter = filter,
                            adbCount = adbCount,
                            axeronCount = axeronCount,
                            totalCount = totalCount,
                            onFilterChange = onFilterChange
                        )
                    }
                    if (!serviceRunning) {
                        item {
                            NoticeStrip(
                                text = stringResourceCompat(R.string.modules_need_service),
                                tone = NoticeTone.Warn
                            )
                        }
                    }
                    if (installing) {
                        item {
                            NoticeStrip(
                                text = stringResourceCompat(R.string.modules_installing),
                                tone = NoticeTone.Neutral,
                                busy = true
                            )
                        }
                    }
                    if (checking) {
                        item {
                            NoticeStrip(
                                text = stringResourceCompat(R.string.modules_background_check_running),
                                tone = NoticeTone.Neutral,
                                busy = true
                            )
                        }
                    }
                    if (axeronCount > 0 && filter != ModuleFilter.ADB) {
                        item {
                            NoticeStrip(
                                text = stringResourceCompat(R.string.modules_axeron_readonly_notice),
                                tone = NoticeTone.Neutral
                            )
                        }
                    }
                    axeronWarning?.let { warning ->
                        item {
                            NoticeStrip(text = warning, tone = NoticeTone.Warn)
                        }
                    }
                    if (modules.isEmpty()) {
                        item {
                            Text(
                                text = stringResourceCompat(R.string.modules_filter_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp)
                            )
                        }
                    }
                    items(modules, key = { it.key }) { module ->
                        ModuleCard(
                            module = module,
                            health = if (healthChecked) health[module.key] else null,
                            trusted = module.backend == ModuleBackend.ADB && module.id in trustedIds,
                            busy = busyModule == module.key,
                            serviceRunning = serviceRunning,
                            axeronServicePids = axeronServices[module.key].orEmpty(),
                            catalog = if (module.backend == ModuleBackend.ADB) {
                                catalogLocalization[module.id]
                            } else {
                                null
                            },
                            onToggle = { onToggle(module) },
                            onTrust = { onTrust(module, it) },
                            onRunAction = { onRunAction(module) },
                            onRunService = { onRunService(module) },
                            onToggleAxeronService = { onToggleAxeronService(module) },
                            onShowAxeronLog = { onShowAxeronLog(module) },
                            onOpenAxeronWebUi = { onOpenAxeronWebUi(module) },
                            onRunAxeronPostFsData = { onRunAxeronPostFsData(module) },
                            onApplyAxeronSystemProp = { onApplyAxeronSystemProp(module) },
                            onShowAxeronDiagnostics = { onShowAxeronDiagnostics(module) },
                            onOpenWebUi = { onOpenWebUi(module) },
                            onDelete = { onDelete(module) },
                            onToggleRemove = { onToggleRemove(module) }
                        )
                    }
                }
            }
        }
    }

    // Transient failure surface: every manager call reports through here instead of failing silently.
    message?.let { text ->
        AlertDialog(
            onDismissRequest = onDismissMessage,
            title = { Text(stringResourceCompat(R.string.modules_action_failed)) },
            text = { Text(text) },
            confirmButton = {
                TextButton(onClick = onDismissMessage) { Text(stringResourceCompat(R.string.action_ok)) }
            }
        )
    }

    output?.let { state ->
        OutputDialog(state = state, onDismiss = onDismissOutput)
    }

    pendingDelete?.let { module ->
        val axeron = module as? AxeronModuleEntry
        var alsoOther by remember { mutableStateOf(false) }
        val canAlsoOther = axeron != null &&
            axeron.plugin.storage == AxeronStorage.ROOT &&
            modules.any {
                it is AxeronModuleEntry && it.plugin.dirName == axeron.plugin.dirName &&
                    it.plugin.storage != axeron.plugin.storage
            }
        val title = if (axeron != null) {
            stringResourceCompat(R.string.modules_axeron_mark_remove)
        } else {
            stringResourceCompat(R.string.modules_delete)
        }
        AlertDialog(
            onDismissRequest = onCancelDelete,
            title = { Text(title) },
            text = {
                Column {
                    Text(
                        if (axeron != null) {
                            stringResourceCompat(R.string.modules_axeron_remove_confirm, module.name)
                        } else {
                            stringResourceCompat(R.string.modules_delete_confirm, module.name)
                        }
                    )
                    if (canAlsoOther) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(top = 12.dp)
                        ) {
                            androidx.compose.material3.Checkbox(
                                checked = alsoOther,
                                onCheckedChange = { alsoOther = it }
                            )
                            Text(
                                text = stringResourceCompat(R.string.modules_axeron_delete_both),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { onConfirmDelete(module, alsoOther) },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Text(title) }
            },
            dismissButton = {
                TextButton(onClick = onCancelDelete) {
                    Text(stringResourceCompat(android.R.string.cancel))
                }
            }
        )
    }
}

@Composable
private fun EmptyModules(
    onInstall: () -> Unit,
    installing: Boolean,
    onOpenStore: () -> Unit,
    serviceRunning: Boolean,
    warning: String?
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        if (!serviceRunning) {
            NoticeStrip(
                text = stringResourceCompat(R.string.modules_need_service),
                tone = NoticeTone.Warn
            )
            Spacer(Modifier.height(16.dp))
        }
        warning?.let {
            NoticeStrip(text = it, tone = NoticeTone.Warn)
            Spacer(Modifier.height(16.dp))
        }
        ShizukuIcon(
            icon = R.drawable.ic_extension_24,
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = stringResourceCompat(R.string.modules_empty_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResourceCompat(R.string.modules_empty_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onInstall, enabled = !installing) {
                ShizukuIcon(icon = R.drawable.ic_install_24, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResourceCompat(R.string.modules_install_zip))
            }
            OutlinedButton(onClick = onOpenStore) {
                ShizukuIcon(
                    icon = R.drawable.ic_outline_store_24,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(stringResourceCompat(R.string.modules_store_open))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceFilterRow(
    filter: ModuleFilter,
    adbCount: Int,
    axeronCount: Int,
    totalCount: Int,
    onFilterChange: (ModuleFilter) -> Unit
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilterChip(
            selected = filter == ModuleFilter.ALL,
            onClick = { onFilterChange(ModuleFilter.ALL) },
            label = {
                Text("${stringResourceCompat(R.string.modules_source_all)} · $totalCount")
            }
        )
        FilterChip(
            selected = filter == ModuleFilter.ADB,
            onClick = { onFilterChange(ModuleFilter.ADB) },
            label = {
                Text("${stringResourceCompat(R.string.modules_source_adb)} · $adbCount")
            }
        )
        FilterChip(
            selected = filter == ModuleFilter.AXERON,
            onClick = { onFilterChange(ModuleFilter.AXERON) },
            label = {
                Text("${stringResourceCompat(R.string.modules_source_axeron)} · $axeronCount")
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModuleCard(
    module: ModuleEntry,
    health: ModuleHealthStatus?,
    trusted: Boolean,
    busy: Boolean,
    serviceRunning: Boolean,
    axeronServicePids: List<Int>,
    catalog: Pair<String?, String?>?,
    onToggle: () -> Unit,
    onTrust: (Boolean) -> Unit,
    onRunAction: () -> Unit,
    onRunService: () -> Unit,
    onToggleAxeronService: () -> Unit,
    onShowAxeronLog: () -> Unit,
    onOpenAxeronWebUi: () -> Unit,
    onRunAxeronPostFsData: () -> Unit,
    onApplyAxeronSystemProp: () -> Unit,
    onShowAxeronDiagnostics: () -> Unit,
    onOpenWebUi: () -> Unit,
    onDelete: () -> Unit,
    onToggleRemove: () -> Unit
) {
    val adb = module as? AdbModuleEntry
    val axeron = module as? AxeronModuleEntry
    val canRun = adb?.let { ModuleSettings.canRunAction(it.module) } ?: false
    val canService = adb?.let {
        ModuleSettings.canRunService(it.module) && ModuleSettings.canRunBackground(it.module)
    } ?: false
    val blockedByPolicy = adb != null && !canRun && !trusted
    // A Chinese device prefers the catalog's Chinese text; a module the catalog never translated
    // keeps whatever its own module.prop says instead of showing an empty line.
    val preferChinese = LocalConfiguration.current.locales[0]?.language?.startsWith("zh") == true
    val displayName = catalog?.first?.takeIf { preferChinese } ?: module.name
    val displayDescription = catalog?.second?.takeIf { preferChinese } ?: module.description

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = listOfNotNull(module.version, module.author, module.formattedSize)
                            .joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp).padding(start = 4.dp),
                        strokeWidth = 2.dp
                    )
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusChip(
                    text = when {
                        axeron != null -> stringResourceCompat(R.string.modules_backend_axeron) + " · " +
                            stringResourceCompat(
                                if (axeron.plugin.storage == AxeronStorage.ROOT) {
                                    R.string.modules_axeron_storage_root
                                } else {
                                    R.string.modules_axeron_storage_shell
                                }
                            )
                        else -> stringResourceCompat(R.string.modules_backend_adb)
                    },
                    tone = ChipTone.Info
                )
                StatusChip(
                    text = stringResourceCompat(
                        if (module.enabled) R.string.modules_state_enabled else R.string.modules_state_disabled
                    ),
                    tone = if (module.enabled) ChipTone.Ok else ChipTone.Muted
                )
                if (trusted) StatusChip(text = stringResourceCompat(R.string.modules_trust), tone = ChipTone.Ok)
                if (axeron?.plugin?.pendingRemove == true) {
                    StatusChip(
                        text = stringResourceCompat(R.string.modules_axeron_remove_pending),
                        tone = ChipTone.Bad
                    )
                }
                if (axeron?.plugin?.updatePending == true) {
                    StatusChip(
                        text = stringResourceCompat(R.string.modules_update_pending),
                        tone = ChipTone.Muted
                    )
                }
                if (module.hasAction) {
                    StatusChip(
                        text = stringResourceCompat(R.string.modules_store_chip_action),
                        tone = ChipTone.Muted
                    )
                }
                if (module.hasService) {
                    StatusChip(
                        text = stringResourceCompat(R.string.modules_run_service),
                        tone = ChipTone.Muted
                    )
                }
                if (axeronServicePids.isNotEmpty()) {
                    StatusChip(
                        text = stringResourceCompat(
                            R.string.modules_axeron_service_running,
                            axeronServicePids.joinToString(", ")
                        ),
                        tone = ChipTone.Ok
                    )
                }
                if (module.hasWebUi) {
                    StatusChip(
                        text = stringResourceCompat(R.string.modules_store_chip_webui),
                        tone = ChipTone.Muted
                    )
                }
                health?.let {
                    StatusChip(
                        text = if (it.healthy) stringResourceCompat(R.string.modules_healthy)
                        else it.issues.firstOrNull() ?: stringResourceCompat(R.string.modules_health_issue),
                        tone = if (it.healthy) ChipTone.Muted else ChipTone.Bad
                    )
                }
            }

            displayDescription?.takeIf { it.isNotBlank() }?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (blockedByPolicy) {
                Text(
                    text = stringResourceCompat(R.string.modules_trust_required),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallAction(
                    label = stringResourceCompat(if (module.enabled) R.string.modules_disable else R.string.modules_enable),
                    enabled = !busy
                ) { onToggle() }

                if (adb != null) {
                    SmallAction(
                        label = stringResourceCompat(if (trusted) R.string.modules_untrust else R.string.modules_trust),
                        enabled = !busy
                    ) { onTrust(!trusted) }

                    if (module.hasAction) {
                        SmallAction(
                            label = stringResourceCompat(R.string.modules_run_action),
                            enabled = !busy && canRun && serviceRunning
                        ) { onRunAction() }
                    }

                    if (module.hasService) {
                        SmallAction(
                            label = stringResourceCompat(R.string.modules_run_service),
                            enabled = !busy && canService && serviceRunning
                        ) { onRunService() }
                    }

                    if (module.hasWebUi) {
                        SmallAction(
                            label = stringResourceCompat(R.string.modules_open_webui),
                            enabled = !busy
                        ) { onOpenWebUi() }
                    }
                }

                if (axeron != null && module.hasAction) {
                    SmallAction(
                        label = stringResourceCompat(R.string.modules_run_action),
                        enabled = !busy && module.enabled && !axeron.plugin.pendingRemove &&
                            !axeron.plugin.updatePending && serviceRunning
                    ) { onRunAction() }
                }

                if (axeron != null && module.hasService) {
                    SmallAction(
                        label = stringResourceCompat(
                            if (axeronServicePids.isNotEmpty()) {
                                R.string.modules_axeron_service_stop
                            } else {
                                R.string.modules_axeron_service_start
                            }
                        ),
                        enabled = !busy && module.enabled && !axeron.plugin.pendingRemove &&
                            !axeron.plugin.updatePending && serviceRunning
                    ) { onToggleAxeronService() }
                }

                if (axeron != null && module.hasService) {
                    SmallAction(
                        label = stringResourceCompat(R.string.modules_axeron_service_log),
                        enabled = !busy && serviceRunning
                    ) { onShowAxeronLog() }
                }

                if (axeron != null && module.hasWebUi) {
                    SmallAction(
                        label = stringResourceCompat(R.string.modules_open_webui),
                        enabled = !busy && serviceRunning
                    ) { onOpenAxeronWebUi() }
                }

                if (axeron != null && axeron.plugin.hasPostFsData) {
                    SmallAction(
                        label = "post-fs-data",
                        enabled = !busy && serviceRunning
                    ) { onRunAxeronPostFsData() }
                }

                if (axeron != null && axeron.plugin.hasSystemProp) {
                    SmallAction(
                        label = "system.prop",
                        enabled = !busy && serviceRunning
                    ) { onApplyAxeronSystemProp() }
                }

                if (axeron != null) {
                    SmallAction(
                        label = stringResourceCompat(R.string.modules_axeron_diagnostics),
                        enabled = !busy && serviceRunning
                    ) { onShowAxeronDiagnostics() }
                }
            }

            // Destructive action lives on its own right-aligned row: keeps it away from the
            // toggle/run cluster so it cannot be hit by accident when the row wraps.
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                SmallAction(
                    label = stringResourceCompat(
                        if (axeron != null) R.string.modules_axeron_mark_remove
                        else R.string.modules_delete
                    ),
                    enabled = !busy,
                    danger = true
                ) { onDelete() }
            }
        }
    }
}

private enum class ChipTone { Ok, Info, Muted, Bad }

@Composable
private fun StatusChip(text: String, tone: ChipTone) {
    val container = when (tone) {
        ChipTone.Ok -> MaterialTheme.colorScheme.primaryContainer
        ChipTone.Info -> MaterialTheme.colorScheme.secondaryContainer
        ChipTone.Muted -> MaterialTheme.colorScheme.surfaceContainerHighest
        ChipTone.Bad -> MaterialTheme.colorScheme.errorContainer
    }
    val content = when (tone) {
        ChipTone.Ok -> MaterialTheme.colorScheme.onPrimaryContainer
        ChipTone.Info -> MaterialTheme.colorScheme.onSecondaryContainer
        ChipTone.Muted -> MaterialTheme.colorScheme.onSurfaceVariant
        ChipTone.Bad -> MaterialTheme.colorScheme.onErrorContainer
    }
    Surface(shape = CircleShape, color = container, contentColor = content) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SmallAction(label: String, enabled: Boolean, danger: Boolean = false, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        shape = MaterialTheme.shapes.large,
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
        )
    ) {
        Text(text = label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

private enum class NoticeTone { Neutral, Warn }

@Composable
private fun NoticeStrip(text: String, tone: NoticeTone, busy: Boolean = false) {
    val container = when (tone) {
        NoticeTone.Neutral -> MaterialTheme.colorScheme.surfaceContainerHigh
        NoticeTone.Warn -> MaterialTheme.colorScheme.errorContainer
    }
    val content = when (tone) {
        NoticeTone.Neutral -> MaterialTheme.colorScheme.onSurfaceVariant
        NoticeTone.Warn -> MaterialTheme.colorScheme.onErrorContainer
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = container,
        contentColor = content,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Text(text = text, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun OutputDialog(state: ModuleOutput, onDismiss: () -> Unit) {
    val scroll = rememberScrollState()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(state.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 420.dp).verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResourceCompat(R.string.modules_exit_code, state.result.exitCode),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (state.result.exitCode == 0) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.error
                )
                Text(
                    text = state.result.combinedOutput,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResourceCompat(R.string.action_ok)) }
        }
    )
}

@Composable
private fun stringResourceCompat(id: Int, vararg args: Any): String =
    androidx.compose.ui.res.stringResource(id, *args)
