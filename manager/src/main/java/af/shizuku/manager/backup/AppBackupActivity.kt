package af.shizuku.manager.backup

import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.widget.SearchView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import af.shizuku.core.ui.AppBarActivity
import af.shizuku.manager.R
import af.shizuku.manager.ShizukuSettings
import af.shizuku.manager.databinding.ActivityAppBackupBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppBackupActivity : AppBarActivity() {

    private val viewModel: BackupViewModel by viewModels()
    private lateinit var binding: ActivityAppBackupBinding
    private lateinit var adapter: BackupAdapter
    private var includeSystem = false
    private var backupAllItem: MenuItem? = null
    private var lastRestoredPkg: String? = null
    private var historyDialog: androidx.appcompat.app.AlertDialog? = null

    private val directoryPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            ShizukuSettings.setExportDirUri(uri.toString())
            com.google.android.material.snackbar.Snackbar.make(
                rootView,
                getString(R.string.backup_export_dir_set, uri.lastPathSegment ?: ""),
                com.google.android.material.snackbar.Snackbar.LENGTH_LONG
            ).show()
        }
    }

    private fun getSafUri(): Uri? {
        return ShizukuSettings.getExportDirUri()?.let { uriStr ->
            val uri = Uri.parse(uriStr)
            val hasWritePermission = contentResolver.persistedUriPermissions.any {
                it.uri == uri && it.isWritePermission
            }
            if (hasWritePermission) uri else null
        }
    }

    /**
     * The root-backed backup directory, when one is configured and root is actually usable.
     *
     * Root backups read `/data/data/<pkg>` directly, so the app is neither patched nor
     * uninstalled and the directory may live under `/data` at all — something a SAF tree can
     * never express.
     */
    private fun getRootDir(): String? {
        if (!RootBackup.available()) return null
        return ShizukuSettings.getBackupRootDir()?.takeIf { it.startsWith("/") }
            ?: RootBackup.DEFAULT_DIR
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = ActivityAppBackupBinding.inflate(layoutInflater, rootView, false)
        setContentView(binding.root)

        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            title = getString(R.string.home_backup_title)
        }

        adapter = BackupAdapter()
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.adapter = adapter

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (adapter.isInSelectionMode()) {
                    exitSelectionMode()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        adapter.onBackupClick = { entry ->
            val safUri = getSafUri()
            if (safUri != null) {
                viewModel.backupAppData(entry, safTreeUri = safUri)
            } else {
                val outputDir = getExternalFilesDir(null) ?: filesDir
                viewModel.backupAppData(entry, outputDir = outputDir)
            }
        }
        adapter.onFreezeClick = { entry ->
            viewModel.toggleFreeze(entry)
        }
        adapter.onRestoreClick = { entry ->
            if (getRootDir() != null) {
                showRestoreConfirmation(listOf(entry), safUri = null)
            } else {
                val safUri = getSafUri()
                if (safUri == null) {
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.backup_restore_title)
                        .setMessage(R.string.backup_restore_no_dir)
                        .setPositiveButton(R.string.backup_choose_export_dir) { _, _ ->
                            pickBackupDir()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                } else {
                    showRestoreConfirmation(listOf(entry), safUri)
                }
            }
        }
        adapter.onItemLongClick = { entry ->
            if (!adapter.isInSelectionMode()) {
                adapter.enterSelectionMode(entry.packageName)
                updateSelectionTitle()
                invalidateOptionsMenu()
            }
        }
        adapter.onItemClick = { entry ->
            if (adapter.isInSelectionMode()) {
                adapter.toggleSelection(entry.packageName)
                updateSelectionTitle()
                if (adapter.getSelectedCount() == 0) {
                    exitSelectionMode()
                }
            }
        }
        adapter.onSelectionChanged = { updateSelectionTitle() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { state ->
                    when (state) {
                        is BackupViewModel.UiState.Loading -> showLoading()
                        is BackupViewModel.UiState.Loaded -> {
                            showContent()
                            adapter.submitList(state.apps)
                        }
                        is BackupViewModel.UiState.Error -> showError(state.msg)
                        is BackupViewModel.UiState.ServiceNotRunning -> showError(
                            getString(R.string.home_status_service_not_running, getString(R.string.app_name))
                        )
                    }
                }
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.busyPackages.collect { busy ->
                    adapter.setBusy(busy)
                }
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.batchRunning.collect { running ->
                    backupAllItem?.isEnabled = !running
                    binding.batchProgressPanel.visibility = if (running) View.VISIBLE else View.GONE
                    // The 64dp top padding is only needed while the batch progress panel is shown
                    // on top of the list; when it is hidden, keep the list compact (16dp) instead
                    // of leaving a large fixed blank (user report: 备份页顶部大空白).
                    val padTop = (if (running) 64 else 16) * resources.displayMetrics.density
                    binding.recyclerView.setPadding(
                        binding.recyclerView.paddingLeft,
                        padTop.toInt(),
                        binding.recyclerView.paddingRight,
                        binding.recyclerView.paddingBottom
                    )
                }
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.batchProgress.collect { progress ->
                    if (progress.total > 0) {
                        val pct = if (progress.total > 0) (progress.current * 100 / progress.total) else 0
                        binding.batchProgressBar.progress = pct
                        binding.batchProgressText.text = getString(
                            if (progress.isRestore) R.string.backup_restore_batch_progress
                            else R.string.backup_batch_progress,
                            progress.current, progress.total, progress.currentPkg
                        )
                    }
                }
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.events.collect { event ->
                    when (event) {
                        is BackupViewModel.BackupEvent.BackupComplete ->
                            Snackbar.make(
                                rootView,
                                getString(R.string.backup_app_complete, event.pkg, event.path),
                                Snackbar.LENGTH_LONG
                            ).show()
                        is BackupViewModel.BackupEvent.BatchComplete -> {
                            // A batch restore used to render with the backup wording, so the
                            // user was told "已备份 N 个应用至 restore" after a restore.
                            val msg = if (event.isRestore) {
                                getString(R.string.backup_restore_batch_complete, event.succeeded, event.failed)
                            } else {
                                getString(R.string.backup_batch_complete, event.succeeded, event.failed, event.path)
                            }
                            val skippedNote = if (event.skipped > 0) {
                                "\n" + getString(R.string.backup_batch_skipped, event.skipped)
                            } else ""
                            val snackbar = Snackbar.make(rootView, msg + skippedNote, Snackbar.LENGTH_LONG)
                            snackbar.setAction(R.string.backup_history_action) { showRestoreHistory() }
                            snackbar.show()
                        }
                        is BackupViewModel.BackupEvent.RestoreComplete -> {
                            lastRestoredPkg = event.pkg
                            val msg = if (event.success) R.string.backup_restore_success
                                      else R.string.backup_restore_failed
                            val snackbar = Snackbar.make(rootView, getString(msg, event.pkg), Snackbar.LENGTH_LONG)
                            if (event.success) {
                                snackbar.setAction(R.string.backup_rollback_action) {
                                    showSnapshotSelectionDialog(event.pkg)
                                }
                            }
                            snackbar.show()
                        }
                        is BackupViewModel.BackupEvent.FreezeChanged -> {
                            val msg = if (event.nowFrozen) R.string.backup_freeze_success else R.string.backup_unfreeze_success
                            Snackbar.make(rootView, msg, Snackbar.LENGTH_SHORT).show()
                        }
                        is BackupViewModel.BackupEvent.Failure ->
                            Snackbar.make(rootView, event.msg, Snackbar.LENGTH_LONG).show()
                    }
                }
            }
        }

        // The root probe can block on a root-manager prompt; keep it off the main thread so the
        // list paints immediately and the first tap on 恢复 finds the answer already cached.
        lifecycleScope.launch(Dispatchers.IO) { RootBackup.available() }
        updateBackupDirSubtitle()
        viewModel.loadApps(includeSystem)
    }

    /** Shows the directory the next backup/restore will use, under the screen title. */
    private fun updateBackupDirSubtitle() {
        val dir = getRootDir() ?: getSafUri()?.lastPathSegment
        supportActionBar?.subtitle = dir?.let { getString(R.string.backup_dir_current, it) }
    }

    private fun showLoading() {
        binding.progressBar.visibility = View.VISIBLE
        binding.recyclerView.visibility = View.GONE
        binding.errorText.visibility = View.GONE
    }

    private fun showContent() {
        binding.progressBar.visibility = View.GONE
        binding.recyclerView.visibility = View.VISIBLE
        binding.errorText.visibility = View.GONE
    }

    private fun showError(msg: String) {
        binding.progressBar.visibility = View.GONE
        binding.recyclerView.visibility = View.GONE
        binding.errorText.visibility = View.VISIBLE
        binding.errorText.text = msg
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.clear()
        if (adapter.isInSelectionMode()) {
            menu.add(0, MENU_RESTORE, 0, R.string.backup_restore_selected)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            menu.add(0, MENU_SELECT_ALL, 1, R.string.backup_select_all)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            menu.add(0, MENU_CANCEL, 2, android.R.string.cancel)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
            return true
        }

        menuInflater.inflate(R.menu.app_backup_menu, menu)
        menu.findItem(R.id.action_show_system)?.isChecked = includeSystem
        backupAllItem = menu.findItem(R.id.action_backup_all)
        // Menu rebuilds (e.g. after invalidateOptionsMenu / selection-mode toggle) create a
        // fresh "backup all" item that defaults to enabled; sync with the actual batch state so
        // the button isn't clickable-no-op during a running batch.
        backupAllItem?.isEnabled = !viewModel.batchRunning.value

        // "Choose backup directory" lives in the menu XML next to the search action: the
        // folder icon has to mean the folder picker, not "back up all" (user report).
        // Add restore history
        menu.add(0, MENU_HISTORY, 101, R.string.backup_history_title)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)

        val searchItem = menu.findItem(R.id.action_search)
        val searchView = searchItem?.actionView as? SearchView
        searchView?.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?) = true
            override fun onQueryTextChange(newText: String?): Boolean {
                viewModel.setQuery(newText.orEmpty())
                return true
            }
        })
        searchItem?.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem) = true
            override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                viewModel.setQuery("")
                return true
            }
        })

        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        // invalidateOptionsMenu() triggers onPrepareOptionsMenu (not onCreateOptionsMenu per
        // Android contract); rebuild here so selection-mode menu items appear correctly.
        menu.clear()
        onCreateOptionsMenu(menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                if (adapter.isInSelectionMode()) { exitSelectionMode(); true }
                else { finish(); true }
            }
            MENU_RESTORE -> { startRestoreSelected(); true }
            MENU_SELECT_ALL -> { adapter.selectAll(); updateSelectionTitle(); true }
            MENU_CANCEL -> { exitSelectionMode(); true }
            R.id.action_choose_dir -> { pickBackupDir(); true }
            R.id.action_backup_all -> { confirmBackupAll(); true }
            R.id.action_show_system -> {
                includeSystem = !includeSystem
                item.isChecked = includeSystem
                viewModel.loadApps(includeSystem)
                true
            }
            MENU_CHOOSE_DIR -> { pickBackupDir(); true }
            MENU_HISTORY -> { showRestoreHistory(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }

    /**
     * Chooses where backups live.
     *
     * With root the picker is the app's own directory browser, which can enter `/data` and
     * `/data/adb`. Without root there is no way to write there, so the system picker is offered
     * with an explicit explanation instead of dropping the user into a screen where
     * `Android/data` is greyed out with no reason given.
     */
    private fun pickBackupDir() {
        if (RootBackup.available()) {
            BackupDirPicker.show(this, getRootDir()) { path ->
                ShizukuSettings.setBackupRootDir(path)
                updateBackupDirSubtitle()
                Snackbar.make(
                    rootView,
                    getString(R.string.backup_export_dir_set, path),
                    Snackbar.LENGTH_LONG
                ).show()
            }
        } else {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.backup_pick_dir_title)
                .setMessage(R.string.backup_dir_need_root)
                .setPositiveButton(R.string.backup_use_system_picker) { _, _ ->
                    directoryPicker.launch(null)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    /**
     * Confirms a batch backup before it runs.
     *
     * Tapping the action used to start immediately. Without root every single app in the list
     * is uninstalled, re-signed, installed, uninstalled again and reinstalled — the user
     * described it as "tapping the folder icon made my apps disappear one by one" (this
     * activity's folder icon was actually bound to 全部备份). The confirmation now names the
     * target directory, and the rootless branch spells out the uninstall/reinstall cost.
     */
    private fun confirmBackupAll() {
        val loaded = viewModel.state.value as? BackupViewModel.UiState.Loaded
        val apps = loaded?.apps.orEmpty()
        if (apps.isEmpty()) {
            Snackbar.make(rootView, R.string.backup_restore_no_apps, Snackbar.LENGTH_SHORT).show()
            return
        }
        // RootBackup.available() can block on a su prompt; resolve it off the main thread.
        lifecycleScope.launch {
            val rootDir = withContext(Dispatchers.IO) { getRootDir() }
            if (isFinishing || isDestroyed) return@launch
            if (rootDir != null) {
                MaterialAlertDialogBuilder(this@AppBackupActivity)
                    .setTitle(R.string.backup_all_confirm_title)
                    .setMessage(getString(R.string.backup_all_confirm_msg, apps.size, rootDir))
                    .setPositiveButton(R.string.backup_all_confirm_start) { _, _ -> startBackupAll() }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            } else {
                MaterialAlertDialogBuilder(this@AppBackupActivity)
                    .setTitle(R.string.backup_all_rootless_title)
                    .setMessage(getString(R.string.backup_all_rootless_msg, apps.size))
                    .setPositiveButton(R.string.backup_all_rootless_continue) { _, _ -> startBackupAll() }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    private fun startBackupAll() {
        val safUri = getSafUri()
        if (safUri != null) {
            viewModel.backupAll(safTreeUri = safUri)
        } else {
            viewModel.backupAll(outputDir = getExternalFilesDir(null) ?: filesDir)
        }
    }

    private fun updateSelectionTitle() {
        if (adapter.isInSelectionMode()) {
            supportActionBar?.title = getString(R.string.backup_selected_count, adapter.getSelectedCount())
        } else {
            supportActionBar?.title = getString(R.string.home_backup_title)
        }
    }

    private fun exitSelectionMode() {
        adapter.exitSelectionMode()
        updateSelectionTitle()
        invalidateOptionsMenu()
    }

    private fun startRestoreSelected() {
        val selectedPkgs = adapter.getSelectedPackages()
        if (selectedPkgs.isEmpty()) return

        val safUri = if (getRootDir() != null) null else getSafUri()
        if (safUri == null && getRootDir() == null) {
            // No backup directory configured — prompt user to choose one first
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.backup_restore_title)
                .setMessage(R.string.backup_restore_no_dir)
                .setPositiveButton(R.string.backup_choose_export_dir) { _, _ ->
                    pickBackupDir()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }

        // Get AppEntry objects for selected packages
        val state = viewModel.state.value
        val selectedEntries = if (state is BackupViewModel.UiState.Loaded) {
            state.apps.filter { it.packageName in selectedPkgs }
        } else emptyList()

        if (selectedEntries.isEmpty()) {
            Snackbar.make(rootView, R.string.backup_restore_no_apps, Snackbar.LENGTH_SHORT).show()
            return
        }

        showRestoreConfirmation(selectedEntries, safUri)
    }

    /**
     * Shows the restore confirmation dialog for one or more apps.
     * Includes restore scope selection (internal data checkbox) and auto-backup notice.
     * On confirm, starts the restore via viewModel.restoreAll().
     */
    private fun showRestoreConfirmation(entries: List<BackupViewModel.AppEntry>, safUri: android.net.Uri?) {
        val pkgList = entries.joinToString("\n") { "• ${it.label} (${it.packageName})" }
        val includeInternalCheckbox = android.widget.CheckBox(this).apply {
            text = getString(R.string.backup_restore_include_internal)
            isChecked = true
            setPadding(0, (16 * resources.displayMetrics.density).toInt(), 0, 0)
        }
        val scopeNotice = android.widget.TextView(this).apply {
            text = getString(R.string.backup_restore_scope_notice)
            textSize = 12f
            setPadding(0, (8 * resources.displayMetrics.density).toInt(), 0, 0)
        }
        val dialogView = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((24 * resources.displayMetrics.density).toInt(), 0,
                (24 * resources.displayMetrics.density).toInt(), 0)
            addView(includeInternalCheckbox)
            addView(scopeNotice)
        }
        val dirLine = (getRootDir() ?: safUri?.lastPathSegment)
            ?.let { getString(R.string.backup_restore_from_dir, it) }
        val body = buildString {
            append(getString(R.string.backup_restore_confirm_msg, entries.size, pkgList))
            append("\n\n")
            append(getString(R.string.backup_restore_auto_backup_notice))
            if (dirLine != null) {
                append("\n\n")
                append(dirLine)
            }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.backup_restore_confirm_title)
            .setMessage(body)
            .setView(dialogView)
            .setPositiveButton(R.string.backup_restore_action) { _, _ ->
                viewModel.restoreAll(entries, safUri, includeInternalCheckbox.isChecked)
                if (adapter.isInSelectionMode()) exitSelectionMode()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * Show a dialog listing available pre-restore snapshots for an app.
     * Selecting a snapshot starts a rollback restore from that snapshot.
     */
    private fun showSnapshotSelectionDialog(pkg: String) {
        // Snapshot listing is a binder call for the root path; keep it off the main thread.
        val rootDir = getRootDir()
        Thread {
            val snapshots = if (rootDir != null) {
                RootBackup.snapshots(rootDir, pkg)
            } else {
                PreRestoreManager.getSnapshots(this, pkg)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (snapshots.isEmpty()) {
                    Snackbar.make(rootView, R.string.backup_rollback_no_snapshots, Snackbar.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val displayNames = snapshots.map { PreRestoreManager.formatForDisplay(it) }.toTypedArray()
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.backup_rollback_select_snapshot)
                    .setSingleChoiceItems(displayNames, 0) { dialog, which ->
                        val selectedTimestamp = snapshots[which]
                        dialog.dismiss()
                        showRollbackConfirmation(pkg, selectedTimestamp)
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }.start()
    }

    /**
     * Show secondary confirmation for rollback, then perform rollback restore.
     */
    private fun showRollbackConfirmation(pkg: String, snapshotTimestamp: String) {
        val entry = findEntryByPkg(pkg) ?: return
        val rootDir = getRootDir()
        val safUri = if (rootDir != null) null else getSafUri()
        if (rootDir == null && safUri == null) {
            Snackbar.make(rootView, R.string.backup_restore_no_dir, Snackbar.LENGTH_SHORT).show()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.backup_rollback_confirm_title)
            .setMessage(getString(R.string.backup_rollback_confirm_msg, entry.label, PreRestoreManager.formatForDisplay(snapshotTimestamp)))
            .setPositiveButton(R.string.backup_rollback_action) { _, _ ->
                viewModel.restoreAll(listOf(entry), safUri, includeInternal = true, snapshotTimestamp = snapshotTimestamp, isRollback = true)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun findEntryByPkg(pkg: String): BackupViewModel.AppEntry? {
        val state = viewModel.state.value
        return if (state is BackupViewModel.UiState.Loaded) {
            state.apps.firstOrNull { it.packageName == pkg }
        } else null
    }

    /**
     * Show restore history dialog with list of past restore operations.
     * Each entry can be rolled back or deleted.
     */
    private fun showRestoreHistory() {
        val entries = RestoreHistoryManager.getEntries(this)
        if (entries.isEmpty()) {
            Snackbar.make(rootView, R.string.backup_history_empty, Snackbar.LENGTH_SHORT).show()
            return
        }
        val items = entries.map { entry ->
            val status = if (entry.success) "✓" else "✗"
            val rollbackTag = if (entry.isRollback) " [Rollback]" else ""
            "${entry.formatTime()}  $status  ${entry.appLabel} (${entry.scopeDisplay()})$rollbackTag"
        }.toTypedArray()

        historyDialog?.dismiss()
        historyDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.backup_history_title)
            .setItems(items) { _, which ->
                val entry = entries[which]
                // Show options dialog for the selected entry
                MaterialAlertDialogBuilder(this)
                    .setTitle(entry.appLabel)
                    .setMessage(
                        "${entry.formatTime()}\n" +
                            getString(R.string.backup_history_scope, entry.scopeDisplay()) + "\n" +
                            getString(R.string.backup_history_status, getString(if (entry.success) R.string.backup_status_success else R.string.backup_status_failed)) +
                            (if (entry.isRollback) "\n" + getString(R.string.backup_history_rollback_from, entry.snapshotTimestamp?.let { PreRestoreManager.formatForDisplay(it) } ?: "?") else "")
                    )
                    .setPositiveButton(R.string.backup_rollback_action) { _, _ ->
                        if (entry.success && !entry.isRollback) {
                            showSnapshotSelectionDialog(entry.packageName)
                        } else {
                            Snackbar.make(rootView, R.string.backup_rollback_not_available, Snackbar.LENGTH_SHORT).show()
                        }
                    }
                    .setNeutralButton(R.string.backup_history_delete) { _, _ ->
                        RestoreHistoryManager.deleteEntry(this, entry.id)
                        Snackbar.make(rootView, R.string.backup_history_deleted, Snackbar.LENGTH_SHORT).show()
                        // Re-show history list with updated data
                        showRestoreHistory()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            .setNeutralButton(R.string.backup_history_clear_all) { _, _ ->
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.backup_history_clear_all_confirm)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        RestoreHistoryManager.clearAll(this)
                        historyDialog?.dismiss()
                        historyDialog = null
                        Snackbar.make(rootView, R.string.backup_history_cleared, Snackbar.LENGTH_SHORT).show()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .also { it.show() }
    }

    companion object {
        private const val MENU_CHOOSE_DIR = 1001
        private const val MENU_HISTORY = 1005
        private const val MENU_RESTORE = 1002
        private const val MENU_SELECT_ALL = 1003
        private const val MENU_CANCEL = 1004
    }
}
