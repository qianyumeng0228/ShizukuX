package af.shizuku.manager.tools

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import af.shizuku.manager.R
import af.shizuku.manager.utils.ShizukuStateMachine

private enum class ToolRoute(
    @param:StringRes val titleRes: Int,
    @param:StringRes val descriptionRes: Int,
    val iconRes: Int
) {
    HOME(R.string.rsx_tools_title, R.string.rsx_tools_subtitle, R.drawable.ic_settings_suggest_24),
    SETTINGS(
        R.string.rsx_tools_settings_title,
        R.string.rsx_tools_settings_desc,
        R.drawable.ic_settings_outline_24
    ),
    PACKAGES(R.string.rsx_tools_packages_title, R.string.rsx_tools_packages_desc, R.drawable.ic_group_24),
    PROCESSES(R.string.rsx_tools_processes_title, R.string.rsx_tools_processes_desc, R.drawable.ic_smartphone_24),
    QUICKSHELL(R.string.rsx_tools_shell_title, R.string.rsx_tools_shell_desc, R.drawable.ic_code_24),
    QUICK_SETTINGS(R.string.rsx_tools_qs_title, R.string.rsx_tools_qs_desc, R.drawable.ic_power_settings_new_24)
}

/**
 * Phase 1 toolbox entry. Each card opens a standalone privileged screen, but all of them share
 * the same [PrivilegedShell] and the same service-state check. No module ZIP, no Axeron runtime.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsHubScreen(onBack: () -> Unit) {
    val state by ShizukuStateMachine.asFlow()
        .collectAsState(initial = ShizukuStateMachine.get())
    val running = state == ShizukuStateMachine.State.RUNNING
    var routeName by rememberSaveable { mutableStateOf(ToolRoute.HOME.name) }
    val route = ToolRoute.entries.firstOrNull { it.name == routeName } ?: ToolRoute.HOME

    BackHandler {
        if (route == ToolRoute.HOME) onBack() else routeName = ToolRoute.HOME.name
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(route.titleRes)) },
                navigationIcon = {
                    IconButton(onClick = {
                        if (route == ToolRoute.HOME) onBack() else routeName = ToolRoute.HOME.name
                    }) {
                        Icon(
                            painter = painterResource(R.drawable.ic_back_24),
                            contentDescription = stringResource(R.string.rsx_tools_back)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (!running) {
                ToolServiceBanner(
                    running = false,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
            Box(modifier = Modifier.weight(1f)) {
                when (route) {
                    ToolRoute.HOME -> ToolLanding { routeName = it.name }
                    ToolRoute.SETTINGS -> SettingsEditorScreen(running)
                    ToolRoute.PACKAGES -> PackageControlScreen(running)
                    ToolRoute.PROCESSES -> ProcessControlScreen(running)
                    ToolRoute.QUICKSHELL -> QuickShellScreen(running)
                    ToolRoute.QUICK_SETTINGS -> QuickSettingsScreen(running)
                }
            }
        }
    }
}

@Composable
private fun ToolLanding(onOpen: (ToolRoute) -> Unit) {
    val cards = ToolRoute.entries.filter { it != ToolRoute.HOME }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = stringResource(R.string.rsx_tools_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 4.dp)
            )
        }
        items(cards, key = { it.name }) { card ->
            ToolCard(
                title = stringResource(card.titleRes),
                description = stringResource(card.descriptionRes),
                iconRes = card.iconRes,
                onClick = { onOpen(card) }
            )
        }
        item {
            Text(
                text = stringResource(R.string.rsx_tools_footer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 24.dp)
            )
        }
    }
}
