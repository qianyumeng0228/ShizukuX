package af.shizuku.manager.starter

import af.shizuku.core.ui.AppBarActivity
import af.shizuku.manager.AppConstants.EXTRA
import af.shizuku.manager.R
import af.shizuku.manager.ShizukuSettings
import af.shizuku.manager.adb.AdbArm
import af.shizuku.manager.adb.AdbClient
import af.shizuku.manager.adb.AdbKey
import af.shizuku.manager.adb.AdbKeyException
import af.shizuku.manager.adb.AdbMdns
import af.shizuku.manager.adb.AdbPairingAccessibilityService
import af.shizuku.manager.adb.AdbPairingService
import af.shizuku.manager.adb.AdbStarter
import af.shizuku.manager.adb.PreferenceAdbKeyStore
import af.shizuku.manager.database.ActivityLogManager
import af.shizuku.manager.databinding.StarterActivityBinding
import af.shizuku.manager.home.isPairingAssistantEnabled
import af.shizuku.manager.settings.DeviceOwnerHelper
import af.shizuku.manager.utils.EnvironmentUtils
import af.shizuku.manager.utils.HapticUtils
import af.shizuku.manager.utils.IconStyleHelper
import af.shizuku.manager.utils.ProcessCompat
import af.shizuku.manager.utils.SettingsPage
import af.shizuku.manager.utils.ShizukuStateMachine
import android.Manifest.permission.WRITE_SECURE_SETTINGS
import android.annotation.SuppressLint
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.topjohnwu.superuser.CallbackList
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLProtocolException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private class NotRootedException : Exception()

enum class StepStatus { PENDING, RUNNING, COMPLETED, ERROR, WARNING }

data class StarterStep(
    val id: String,
    val titleRes: Int,
    val status: StepStatus = StepStatus.PENDING,
    val description: String = "",
    val needsUserAction: Boolean = false
)

class StarterActivity : AppBarActivity() {

    companion object {
        const val EXTRA_IS_SYSTEM = "$EXTRA.IS_SYSTEM"
        const val EXTRA_IS_ROOT = "$EXTRA.IS_ROOT"
        const val EXTRA_PORT = "$EXTRA.PORT"
        const val EXTRA_AUTO_PAIRING = "$EXTRA.AUTO_PAIRING"

        /** True while a StarterActivity exists; AdbPairingService uses it to avoid double-launch. */
        @Volatile
        var isActive: Boolean = false
            private set
    }

    private val viewModel: ViewModel by viewModels()
    private lateinit var binding: StarterActivityBinding
    private var logVisible = false
    private var startPending = false

    private val pairingReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AdbPairingService.ACTION_PAIRING_SUCCEEDED) {
                val port = intent.getIntExtra(AdbPairingService.EXTRA_PORT, 0)
                Timber.tag("StarterActivity").i("Pairing succeeded broadcast, port=%d", port)
                viewModel.onPairingSucceeded(port)
            } else if (intent.action == AdbPairingAccessibilityService.ACTION_AUTO_PAIRING_FAILED) {
                Timber.tag("StarterActivity").w("Auto pairing failed; falling back to manual pairing")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    viewModel.fallbackToManualPairing()
                }
            } else if (intent.action == AdbPairingAccessibilityService.ACTION_AUTO_WIRELESS_ENABLED) {
                Timber.tag("StarterActivity").i("Wireless debugging enabled by assistant; retrying")
                viewModel.continueAfterSetup()
            } else if (intent.action == AdbPairingAccessibilityService.ACTION_AUTO_WIRELESS_FAILED) {
                Timber.tag("StarterActivity").w("Auto wireless-enable failed; falling back to manual")
                viewModel.fallbackToManualWireless()
            }
        }
    }

    // Android 16+ gates mDNS discovery and the ADB sockets behind a local-network permission.
    // A result contract (instead of requestPermissions + onRequestPermissionsResult) is used
    // because a permanently denied (USER_FIXED) permission can be rejected synchronously,
    // before onWindowFocusChanged has set startPending — the old path then silently dropped the
    // callback and left the flow stuck. The contract always delivers its callback.
    private val localNetworkPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            startPending = false
            if (granted) {
                doStart()
            } else {
                showLocalNetworkDeniedDialog()
            }
        }

    private fun showLocalNetworkDeniedDialog() {
        val permission = af.shizuku.manager.adb.LocalNetworkPermission.required()
        val rationale = permission != null && shouldShowRequestPermissionRationale(permission)
        MaterialAlertDialogBuilder(this)
            .setMessage(
                if (rationale) {
                    R.string.starter_local_network_permission_rationale
                } else {
                    R.string.starter_local_network_permission_denied
                }
            )
            .setPositiveButton(R.string.starter_go_settings) { _, _ ->
                // A permanently denied permission can only be resolved in system settings.
                startPending = true
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", packageName, null)
                    )
                )
            }
            .setNegativeButton(if (rationale) R.string.starter_retry else android.R.string.cancel) { _, _ ->
                if (rationale) {
                    // First denial: let the user try again with the explanation visible.
                    startPending = true
                    val permissionAgain = af.shizuku.manager.adb.LocalNetworkPermission.required()
                    if (permissionAgain != null) {
                        localNetworkPermissionLauncher.launch(permissionAgain)
                    }
                } else {
                    finish()
                }
            }
            .show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isActive = true

        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setHomeAsUpIndicator(R.drawable.ic_close_24)

        binding = StarterActivityBinding.inflate(layoutInflater, rootView, true)

        val isRoot = intent.getBooleanExtra(EXTRA_IS_ROOT, false)
        if (!isRoot) {
            val permission = af.shizuku.manager.adb.LocalNetworkPermission.required()
            if (permission != null &&
                checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED
            ) {
                localNetworkPermissionLauncher.launch(permission)
            }
        }

        binding.header.apply {
            headerIcon.setImageResource(if (isRoot) R.drawable.ic_root_24 else R.drawable.ic_adb_24)
            IconStyleHelper.applyToCardIcon(
                headerIcon,
                headerIcon.drawable,
                if (isRoot) "home_start_root" else "home_start_adb"
            )
            headerIcon.transitionName = "icon_wireless_adb"
            headerTitle.setText(
                when {
                    isRoot -> R.string.home_root_title
                    intent.getBooleanExtra(EXTRA_AUTO_PAIRING, false) -> R.string.home_wireless_adb_one_tap_button
                    else -> R.string.home_adb_title
                }
            )
        }

        binding.cancelButton.setOnClickListener {
            when {
                viewModel.completed.value == true -> finish()
                viewModel.hasError() -> viewModel.retry()
                else -> {
                    viewModel.cancel()
                    finish()
                }
            }
        }

        binding.logButton.setOnClickListener {
            logVisible = !logVisible
            binding.text1.isVisible = logVisible
            binding.logButton.setText(if (logVisible) R.string.starter_btn_hide_log else R.string.starter_btn_open_log)
            if (logVisible) {
                binding.scrollView.post {
                    binding.scrollView.scrollTo(0, binding.scrollView.bottom)
                }
            }
        }

        // Pairing success is delivered via broadcast (the service may outlive this activity).
        // Auto-pairing failure (one-tap flow) is also delivered via broadcast.
        val filter = IntentFilter(AdbPairingService.ACTION_PAIRING_SUCCEEDED).apply {
            addAction(AdbPairingAccessibilityService.ACTION_AUTO_PAIRING_FAILED)
            addAction(AdbPairingAccessibilityService.ACTION_AUTO_WIRELESS_ENABLED)
            addAction(AdbPairingAccessibilityService.ACTION_AUTO_WIRELESS_FAILED)
        }
        ContextCompat.registerReceiver(
            this,
            pairingReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        viewModel.steps.observe(this) { renderSteps(it) }
        viewModel.output.observe(this) { sb ->
            binding.text1.text = sb.toString()
            if (logVisible) {
                binding.scrollView.post {
                    binding.scrollView.scrollTo(0, binding.scrollView.bottom)
                }
            }
            if (sb.toString().contains(getString(R.string.starter_service_started))) {
                HapticUtils.success(binding.root)
            }
        }
        viewModel.completed.observe(this) { done ->
            if (done == true) {
                binding.progressIndicator.isGone = true
                binding.cancelButton.setText(R.string.starter_done)
                binding.cancelButton.setOnClickListener { finish() }
                // Auto close after a short pause so the user can see the green checkmark.
                binding.root.postDelayed({ if (!isFinishing) finish() }, 2500)
            }
        }
        viewModel.errorEvent.observe(this) { error ->
            if (error == null || isFinishing) return@observe
            binding.progressIndicator.isGone = true
            binding.logButton.isVisible = viewModel.hasLog()
            var message = 0
            when (error) {
                is AdbKeyException -> message = R.string.adb_error_key_store
                is NotRootedException -> message = R.string.start_with_root_failed
                is SocketTimeoutException -> message = R.string.cannot_connect_port
                is ConnectException -> message = R.string.cannot_connect_port
                is SSLProtocolException -> message = R.string.adb_pair_required
                is TimeoutException -> message = R.string.adb_error_timeout
            }
            val dialogMessage = if (message != 0) message else R.string.adb_error_generic
            MaterialAlertDialogBuilder(this)
                .setMessage(dialogMessage)
                .setPositiveButton(android.R.string.ok) { _, _ -> finish() }
                .setNegativeButton(R.string.starter_retry) { _, _ ->
                    binding.progressIndicator.isVisible = true
                    viewModel.retry()
                }
                .show()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || viewModel.started) return
        // Android 16+ gates mDNS discovery and the ADB sockets behind a local-network
        // permission. The request (fired in onCreate for non-root flows) shows a separate
        // window, so a start here would run before the user answers. Wait for
        // onRequestPermissionsResult instead of starting without the permission. Root and
        // Samsung-system flows don't need it.
        val isRoot = intent.getBooleanExtra(EXTRA_IS_ROOT, false)
        val isSystem = intent.getBooleanExtra(EXTRA_IS_SYSTEM, false)
        if (!isRoot && !isSystem && !af.shizuku.manager.adb.LocalNetworkPermission.granted(this)) {
            startPending = true
            return
        }
        doStart()
    }

    override fun onResume() {
        super.onResume()
        // The user may have granted local-network access in system settings after a
        // denial; resume the pending wireless-debugging start automatically.
        if (startPending && af.shizuku.manager.adb.LocalNetworkPermission.granted(this)) {
            startPending = false
            doStart()
        }
    }

    private fun doStart() {
        val port = intent.getIntExtra(EXTRA_PORT, 0)
        viewModel.start(
            intent.getBooleanExtra(EXTRA_IS_ROOT, false),
            intent.getBooleanExtra(EXTRA_IS_SYSTEM, false),
            port,
            intent.getBooleanExtra(EXTRA_AUTO_PAIRING, false)
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        isActive = false
        try {
            unregisterReceiver(pairingReceiver)
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun renderSteps(steps: List<StarterStep>) {
        val container = binding.stepsContainer
        container.removeAllViews()
        steps.forEachIndexed { index, step ->
            val item = layoutInflater.inflate(R.layout.item_starter_step, container, false)
            val title: TextView = item.findViewById(R.id.stepTitle)
            title.text = getString(step.titleRes)
            val desc: TextView = item.findViewById(R.id.stepDescription)
            desc.isGone = step.description.isEmpty()
            desc.text = step.description

            val circle: View = item.findViewById(R.id.statusCircle)
            val icon: android.widget.ImageView = item.findViewById(R.id.statusIcon)
            val progress: android.widget.ProgressBar = item.findViewById(R.id.statusProgress)
            val connector: View = item.findViewById(R.id.connectorLine)

            when (step.status) {
                StepStatus.PENDING -> {
                    circle.setBackgroundResource(R.drawable.starter_step_circle_pending)
                    icon.isGone = true
                    progress.isGone = true
                }
                StepStatus.RUNNING -> {
                    circle.setBackgroundResource(R.drawable.starter_step_circle_running)
                    icon.isGone = true
                    progress.isVisible = true
                }
                StepStatus.COMPLETED -> {
                    circle.setBackgroundResource(R.drawable.starter_step_circle_completed)
                    icon.isVisible = true
                    icon.setImageResource(R.drawable.ic_check_24)
                    icon.setColorFilter(Color.WHITE)
                    progress.isGone = true
                }
                StepStatus.ERROR -> {
                    circle.setBackgroundResource(R.drawable.starter_step_circle_error)
                    icon.isVisible = true
                    icon.setImageResource(R.drawable.ic_close_24)
                    icon.setColorFilter(Color.WHITE)
                    progress.isGone = true
                }
                StepStatus.WARNING -> {
                    circle.setBackgroundResource(R.drawable.starter_step_circle_pending)
                    icon.isVisible = true
                    icon.setImageResource(R.drawable.ic_warning_24)
                    icon.setColorFilter(Color.WHITE)
                    progress.isGone = true
                }
            }
            connector.visibility = if (index == steps.lastIndex) View.GONE else View.VISIBLE

            if (step.needsUserAction && step.status == StepStatus.RUNNING) {
                renderActionButtons(item, step)
            }
            container.addView(item)
        }
        binding.scrollView.post {
            binding.scrollView.scrollTo(0, binding.scrollView.bottom)
        }
    }

    private fun renderActionButtons(item: View, step: StarterStep) {
        val container = item.findViewById<LinearLayout>(R.id.stepActionContainer)
        container.isVisible = true

        fun addButton(textRes: Int, onClick: () -> Unit) {
            val button = MaterialButton(this)
            button.setText(textRes)
            button.isAllCaps = false
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = (8 * resources.displayMetrics.density).toInt()
            button.layoutParams = lp
            button.setOnClickListener { onClick() }
            container.addView(button)
        }

        when (step.id) {
            "enable_wireless", "one_tap_wireless" -> {
                addButton(R.string.starter_step_enable_wireless_btn) {
                    openWirelessDebuggingSettings()
                }
                addButton(R.string.starter_step_enable_wireless_done) {
                    viewModel.continueAfterSetup()
                }
            }
            "pairing", "one_tap_pairing" -> {
                addButton(R.string.starter_step_enable_wireless_btn) {
                    openWirelessDebuggingSettings()
                }
            }
        }
    }

    private fun openWirelessDebuggingSettings() {
        try {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                }
            )
        } catch (_: Exception) {
            SettingsPage.Developer.Options.launch(this)
        }
    }
}

class ViewModel(application: Application) : AndroidViewModel(application) {

    /** One-tap assistant-acknowledgement budget: fall back to manual if nothing comes back. */
    private companion object {
        const val AUTO_ACK_TIMEOUT_MS = 30_000L

        // How many times the flow re-sends the auto-pairing / auto-enable broadcast before
        // falling back to manual. The pairing assistant may have just been enabled (its receiver
        // not bound yet) so the first broadcast can be silently dropped (k2013 one-tap flow-fix).
        const val MAX_AUTO_ACK_RETRIES = 2
    }

    private val appContext = getApplication<Application>().applicationContext

    /** Consecutive re-sends of the auto-pairing / auto-enable-wireless request in one flow. */
    private var pairingAutoRetries = 0
    private var wirelessAutoRetries = 0

    private val _steps = MutableLiveData<List<StarterStep>>()
    val steps: LiveData<List<StarterStep>> = _steps

    private val _output = MutableLiveData<StringBuilder>()
    val output: LiveData<StringBuilder> = _output

    private val _completed = MutableLiveData<Boolean>(false)
    val completed: LiveData<Boolean> = _completed

    private val _errorEvent = MutableLiveData<Throwable?>()
    val errorEvent: LiveData<Throwable?> = _errorEvent

    var started = false
        private set

    private var flowJob: Job? = null
    private var waitingForPairing = false
    private var waitingForWireless = false
    private var autoPairingMode = false

    /** Consecutive device-owner enable attempts in one flow; caps the write-and-retry loop. */
    private var ownerEnableAttempts = 0

    /** Safety nets for the one-tap flow: if the assistant never acknowledges the request
     *  (its receiver may not be bound yet right after enabling), fall back to manual so the
     *  step can never be stuck in RUNNING forever. */
    private var pairingAckJob: Job? = null
    private var wirelessAckJob: Job? = null

    private fun setSteps(steps: List<StarterStep>) {
        _steps.value = steps
    }

    private fun updateStep(id: String, status: StepStatus, description: String) {
        val list = _steps.value?.toMutableList() ?: return
        val index = list.indexOfFirst { it.id == id }
        if (index >= 0) {
            list[index] = list[index].copy(status = status, description = description)
            _steps.value = list
        }
    }

    private fun insertStep(index: Int, step: StarterStep) {
        val list = _steps.value?.toMutableList() ?: return
        val safe = index.coerceIn(0, list.size)
        list.add(safe, step)
        _steps.value = list
    }

    /** Accumulated log; the live value is the same StringBuilder instance so a postValue
     *  from any thread never loses content (each observer read is a full snapshot). */
    private val sb = StringBuilder()

    /** Thread-safe log sink: startAdb/waitForBinder/root callbacks run on IO threads. */
    private fun log(line: String) {
        sb.appendLine(line)
        _output.postValue(sb)
    }

    private fun setError(error: Throwable) {
        _errorEvent.value = error
        // Mark any RUNNING step as ERROR so the timeline shows where it failed.
        val list = _steps.value?.toMutableList() ?: return
        var changed = false
        for (i in list.indices) {
            if (list[i].status == StepStatus.RUNNING) {
                list[i] = list[i].copy(
                    status = StepStatus.ERROR,
                    description = error.message ?: ""
                )
                changed = true
            }
        }
        if (changed) _steps.value = list
    }

    fun hasError(): Boolean = _errorEvent.value != null

    fun hasLog(): Boolean = sb.isNotEmpty()

    fun start(root: Boolean, isSystem: Boolean, port: Int, autoPairing: Boolean = false) {
        if (started) return
        started = true
        autoPairingMode = autoPairing
        // New user-initiated flow: reset the device-owner write budget. It must NOT be reset
        // inside runAdbFlow/runOneTapFlow, because the owner path re-enters them via
        // continueAfterSetup() — a per-entry reset would defeat the 3-attempt cap and could
        // loop forever if adbd never starts listening.
        ownerEnableAttempts = 0
        pairingAutoRetries = 0
        wirelessAutoRetries = 0
        flowJob?.cancel()
        flowJob = viewModelScope.launch {
            if (root) {
                runRootFlow()
            } else if (isSystem) {
                runSystemFlow()
            } else {
                runAdbFlow(port)
            }
        }
    }

    fun retry() {
        _errorEvent.value = null
        _completed.value = false
        started = true
        ownerEnableAttempts = 0
        flowJob?.cancel()
        flowJob = viewModelScope.launch {
            val last = lastStart ?: return@launch
            if (last.first) {
                runRootFlow()
            } else if (last.second) {
                runSystemFlow()
            } else {
                runAdbFlow(last.third)
            }
        }
    }

    private var lastStart: Triple<Boolean, Boolean, Int>? = null

    fun cancel() {
        flowJob?.cancel()
    }

    /** Called when the pairing service reports success (broadcast). */
    fun onPairingSucceeded(port: Int) {
        if (!waitingForPairing) return
        waitingForPairing = false
        if (autoPairingMode) {
            updateStep(
                "one_tap_pairing",
                StepStatus.COMPLETED,
                appContext.getString(R.string.one_tap_step_pairing_done)
            )
            if (port in 1..65535) {
                viewModelScope.launch { startOneTapService(port) }
            }
            return
        }
        updateStep("pairing", StepStatus.COMPLETED, appContext.getString(R.string.starter_step_pairing_done))
        if (port in 1..65535) {
            viewModelScope.launch { startServiceWithPort(port) }
        }
    }

    /** One-tap auto-pairing could not complete; switch the pairing step back to manual. */
    @RequiresApi(Build.VERSION_CODES.R)
    fun fallbackToManualPairing() {
        if (!waitingForPairing) return
        if (autoPairingMode) {
            updateStep(
                "one_tap_pairing",
                StepStatus.RUNNING,
                appContext.getString(R.string.one_tap_step_pairing_manual)
            )
            val list = _steps.value?.toMutableList() ?: return
            val index = list.indexOfFirst { it.id == "one_tap_pairing" }
            if (index >= 0) {
                list[index] = list[index].copy(needsUserAction = true)
                _steps.value = list
            }
            startPairingService()
            return
        }
        updateStep("pairing", StepStatus.RUNNING, appContext.getString(R.string.starter_step_pairing_hint))
        val list = _steps.value?.toMutableList() ?: return
        val index = list.indexOfFirst { it.id == "pairing" }
        if (index >= 0) {
            list[index] = list[index].copy(needsUserAction = true)
            _steps.value = list
        }
        startPairingService()
    }

    /** Asks the pairing assistant (accessibility service) to run the pairing by itself. */
    private fun sendAutoPairingRequest() {
        runCatching {
            appContext.sendBroadcast(
                Intent(AdbPairingAccessibilityService.ACTION_AUTO_PAIRING).setPackage(appContext.packageName)
            )
            Timber.tag("StarterActivity").i("Auto-pairing request sent")
        }.onFailure {
            Timber.tag("StarterActivity").w(it, "Failed to send auto-pairing request")
        }
        // Safety net: if the assistant was just enabled and its receiver is not bound yet,
        // the broadcast above is silently dropped. Without a timeout the pairing step would
        // stay RUNNING forever. If neither pairing success nor failure arrives in time, retry
        // while the assistant is still on (its receiver may have bound late), then fall back to
        // manual — a late success broadcast still resumes the flow normally.
        pairingAckJob?.cancel()
        pairingAckJob = viewModelScope.launch {
            delay(AUTO_ACK_TIMEOUT_MS)
            if (waitingForPairing) {
                if (appContext.isPairingAssistantEnabled() && pairingAutoRetries < MAX_AUTO_ACK_RETRIES) {
                    pairingAutoRetries++
                    Timber.tag("StarterActivity").w("Auto pairing not acknowledged; assistant on, retrying (%d)", pairingAutoRetries)
                    sendAutoPairingRequest()
                } else {
                    Timber.tag("StarterActivity").w("Auto pairing not acknowledged in time; falling back to manual")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        fallbackToManualPairing()
                    }
                }
            }
        }
    }

    /** Asks the pairing assistant to flip the wireless-debugging switch by itself. */
    private fun sendAutoEnableWirelessRequest() {
        runCatching {
            appContext.sendBroadcast(
                Intent(AdbPairingAccessibilityService.ACTION_AUTO_ENABLE_WIRELESS).setPackage(appContext.packageName)
            )
            Timber.tag("StarterActivity").i("Auto-enable-wireless request sent")
        }.onFailure {
            Timber.tag("StarterActivity").w(it, "Failed to send auto-enable-wireless request")
        }
        // Same safety net as sendAutoPairingRequest: never let the step hang in RUNNING.
        // Retry while the assistant is on and we are under budget, then fall back to manual.
        wirelessAckJob?.cancel()
        wirelessAckJob = viewModelScope.launch {
            delay(AUTO_ACK_TIMEOUT_MS)
            if (waitingForWireless) {
                if (appContext.isPairingAssistantEnabled() && wirelessAutoRetries < MAX_AUTO_ACK_RETRIES) {
                    wirelessAutoRetries++
                    Timber.tag("StarterActivity").w("Auto wireless-enable not acknowledged; assistant on, retrying (%d)", wirelessAutoRetries)
                    sendAutoEnableWirelessRequest()
                } else {
                    Timber.tag("StarterActivity").w("Auto wireless-enable not acknowledged in time; falling back to manual")
                    fallbackToManualWireless()
                }
            }
        }
    }

    /** Auto wireless-enabling could not complete; switch the step back to manual. */
    fun fallbackToManualWireless() {
        if (!waitingForWireless) return
        if (autoPairingMode) {
            val hint = if (isWifiConnected()) {
                R.string.one_tap_step_wireless_manual
            } else {
                R.string.one_tap_step_wireless_need_wifi
            }
            updateStep("one_tap_wireless", StepStatus.RUNNING, appContext.getString(hint))
            val list = _steps.value?.toMutableList() ?: return
            val index = list.indexOfFirst { it.id == "one_tap_wireless" }
            if (index >= 0) {
                list[index] = list[index].copy(needsUserAction = true)
                _steps.value = list
            }
            return
        }
        val hint = if (isWifiConnected()) {
            R.string.starter_step_enable_wireless_hint
        } else {
            R.string.starter_step_enable_wireless_need_wifi
        }
        updateStep("enable_wireless", StepStatus.RUNNING, appContext.getString(hint))
        val list = _steps.value?.toMutableList() ?: return
        val index = list.indexOfFirst { it.id == "enable_wireless" }
        if (index >= 0) {
            list[index] = list[index].copy(needsUserAction = true)
            _steps.value = list
        }
    }

    /**
     * HyperOS-class ROMs disable the wireless-debugging switch unless a Wi-Fi network is
     * *connected*; the accessibility assistant cannot click a disabled switch, so asking the
     * user to connect any Wi-Fi (e.g. a phone hotspot) once is the only way forward. The step
     * becomes user-actionable; tapping continue re-runs the flow (continueAfterSetup).
     */
    private fun promptWirelessNeedsWifi(stepId: String) {
        if (!waitingForWireless) return
        val res = if (autoPairingMode) {
            R.string.one_tap_step_wireless_need_wifi
        } else {
            R.string.starter_step_enable_wireless_need_wifi
        }
        updateStep(stepId, StepStatus.RUNNING, appContext.getString(res))
        val list = _steps.value?.toMutableList() ?: return
        val index = list.indexOfFirst { it.id == stepId }
        if (index >= 0) {
            list[index] = list[index].copy(needsUserAction = true)
            _steps.value = list
        }
    }

    /** Called when the user finishes enabling wireless debugging manually. */
    fun continueAfterSetup() {
        if (!waitingForWireless) return
        waitingForWireless = false
        if (autoPairingMode) {
            updateStep(
                "one_tap_wireless",
                StepStatus.COMPLETED,
                appContext.getString(R.string.one_tap_step_wireless_done)
            )
            viewModelScope.launch { continueOneTapFlow(null) }
            return
        }
        // Reset to port detection and retry the whole ADB flow.
        started = true
        flowJob?.cancel()
        flowJob = viewModelScope.launch { runAdbFlow(null) }
    }

    // ---------------------------------------------------------------- ADB flow

    @SuppressLint("MissingPermission")
    private suspend fun runAdbFlow(intentPort: Int?) {
        if (autoPairingMode) {
            runOneTapFlow(intentPort)
            return
        }
        clearStaleStartingState()
        waitingForPairing = false
        waitingForWireless = false
        lastStart = Triple(false, false, intentPort ?: 0)
        setSteps(
            listOf(
                StarterStep("detect_port", R.string.starter_step_detect_port),
                StarterStep("detect_pairing", R.string.starter_step_detect_pairing),
                StarterStep("start_service", R.string.starter_step_start_service),
                StarterStep("wait_binder", R.string.starter_step_wait_binder),
                StarterStep("complete", R.string.starter_step_complete)
            )
        )

        // Step 1: detect a usable ADB port.
        updateStep("detect_port", StepStatus.RUNNING, appContext.getString(R.string.starter_step_detect_port_running))
        val detection = detectPort(intentPort)
        if (detection == null) {
            // No wireless-debugging port at all: enable it. In one-tap mode without
            // WRITE_SECURE_SETTINGS the pairing assistant flips the switch by itself;
            // otherwise auto-enable when privileged or ask the user to do it manually.
            updateStep("detect_port", StepStatus.WARNING, appContext.getString(R.string.starter_step_no_port))
            waitingForWireless = true
            // Device Owner: write Settings.Global directly — no switch click, no Wi-Fi needed.
            if (DeviceOwnerHelper.isDeviceOwner(appContext) && ownerEnableAttempts < 3) {
                val ownerErr = DeviceOwnerHelper.enableWirelessDebugging(appContext)
                if (ownerErr.isEmpty()) {
                    ownerEnableAttempts++
                    insertStep(
                        0,
                        StarterStep(
                            "enable_wireless",
                            R.string.starter_step_enable_wireless,
                            StepStatus.COMPLETED,
                            appContext.getString(R.string.starter_step_enable_wireless_owner_auto),
                            needsUserAction = false
                        )
                    )
                    delay(1500)
                    continueAfterSetup()
                    return
                }
                Timber.tag("StarterActivity").w("Device-owner enable failed: $ownerErr; falling through")
            }
            // The pairing assistant is the last resort: when AdbArm has any route (direct,
            // Device Owner, or a running server that writes settings as shell) we arm the
            // switch ourselves and only fall back to clicking it by hand when none exists.
            val autoWireless = autoPairingMode && appContext.isPairingAssistantEnabled() &&
                !AdbArm.canArm(appContext)
            insertStep(
                0,
                StarterStep(
                    "enable_wireless",
                    R.string.starter_step_enable_wireless,
                    StepStatus.RUNNING,
                    appContext.getString(
                        if (autoWireless) {
                            R.string.starter_step_enable_wireless_auto_hint
                        } else {
                            R.string.starter_step_enable_wireless_hint
                        }
                    ),
                    needsUserAction = !autoWireless
                )
            )
            if (autoWireless) {
                if (isWifiConnected()) {
                    sendAutoEnableWirelessRequest()
                } else {
                    promptWirelessNeedsWifi("enable_wireless")
                }
            } else {
                tryAutoEnableWirelessDebugging()
            }
            return
        }
        val (port, paired) = detection
        updateStep("detect_port", StepStatus.COMPLETED, appContext.getString(R.string.starter_step_port_found, port))

        // Step 2: check pairing.
        updateStep(
            "detect_pairing",
            StepStatus.RUNNING,
            appContext.getString(R.string.starter_step_detect_pairing_running)
        )
        if (!paired) {
            updateStep("detect_pairing", StepStatus.COMPLETED, appContext.getString(R.string.starter_step_need_pairing))
            waitingForPairing = true
            val autoPairing = autoPairingMode && appContext.isPairingAssistantEnabled()
            if (autoPairing) {
                // One-tap: the pairing assistant navigates to wireless debugging, clicks the
                // pairing button and pairs by itself; the step just shows progress.
                insertStep(
                    2,
                    StarterStep(
                        "pairing",
                        R.string.starter_step_pairing,
                        StepStatus.RUNNING,
                        appContext.getString(R.string.starter_step_auto_pairing_hint),
                        needsUserAction = false
                    )
                )
                sendAutoPairingRequest()
            } else {
                insertStep(
                    2,
                    StarterStep(
                        "pairing",
                        R.string.starter_step_pairing,
                        StepStatus.RUNNING,
                        appContext.getString(R.string.starter_step_pairing_hint),
                        needsUserAction = true
                    )
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    startPairingService()
                }
            }
            return
        }
        updateStep("detect_pairing", StepStatus.COMPLETED, appContext.getString(R.string.starter_step_paired))
        startServiceWithPort(port)
    }

    /**
     * A failed start can leave the state machine stuck in STARTING forever (update() keeps
     * STARTING sticky and failure paths never reset it). That deadlocks every later "start"
     * attempt that checks the state. If the binder isn't actually alive, settle back to
     * STOPPED so a fresh attempt can proceed.
     */
    private suspend fun clearStaleStartingState() {
        if (ShizukuStateMachine.get() != ShizukuStateMachine.State.STARTING) return
        val alive = withContext(Dispatchers.IO) {
            try {
                rikka.shizuku.Shizuku.pingBinder()
            } catch (e: Exception) {
                false
            }
        }
        if (!alive) {
            ShizukuStateMachine.set(ShizukuStateMachine.State.STOPPED)
        }
    }

    /** Auto-enables wireless debugging via the AdbArm choke point (WRITE_SECURE_SETTINGS,
     *  or Device Owner fallback for the allowlisted keys).
     *  No Wi-Fi connection is required: adbd listens on all interfaces and pairing runs over
     *  127.0.0.1 — the old isWifiConnected() guard wrongly blocked this path on WiFi-less
     *  devices (HyperOS force-disables the settings switch without a connected network, but
     *  the settings write itself works regardless). */
    private suspend fun tryAutoEnableWirelessDebugging() {
        val context = appContext
        if (AdbArm.canArm(context)) {
            // AdbArm can arm through the running server (Method.SHIZUKU_SERVER), which starts
            // a shell process — hop off the main dispatcher before writing.
            withContext(Dispatchers.IO) { AdbArm.armSuspend(context) }
            updateStep(
                if (autoPairingMode) "one_tap_wireless" else "enable_wireless",
                StepStatus.COMPLETED,
                appContext.getString(R.string.starter_step_enable_wireless_auto)
            )
            delay(1200)
            continueAfterSetup()
            return
        }
        // No WRITE_SECURE_SETTINGS and not Device Owner: canArm=false leaves the flow stuck on
        // "正在自动开启无线调试…" forever with nobody flipping the switch — the "无法激活" case.
        // Mirror the pairing-assistant timeout fallback: switch the step to a manual instruction.
        Timber.tag(
            "StarterActivity"
        ).w("Cannot auto-enable wireless debugging (no WRITE_SECURE_SETTINGS / not DO); falling back to manual")
        fallbackToManualWireless()
    }

    private fun isWifiConnected(): Boolean {
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return false
        return cm.allNetworks.any { network ->
            cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    /**
     * Returns (port, alreadyPaired) or null when no wireless-debugging port is reachable.
     * Order: explicit intent port → system property port → last used port → mDNS discovery.
     */
    private suspend fun detectPort(intentPort: Int?): Pair<Int, Boolean>? {
        // intentPort 连不上时不能直接失败：它很可能来自 on_device_adb_tcp 残留的 5555
        // （adbd 停在明文模式而 key 未授权，或已被切到无线调试 TLS 模式），必须继续向下
        // 探测而不是把 (port, false) 直接抛给启动流程。
        if (intentPort != null && intentPort in 1..65535 && canConnect(intentPort)) {
            return Pair(intentPort, true)
        }
        val sysPropPort = EnvironmentUtils.getAdbTcpPort()
        // Wireless debugging (TLS) exposes the random port via service.adb.tls.port when adbd
        // is listening; the plaintext tcp.port read above returns -1 for TLS mode, so without
        // this the flow waits out the full mDNS timeout even though adbd is already up.
        val tlsPort = runCatching {
            android.os.SystemProperties.getInt("service.adb.tls.port", -1)
        }.getOrDefault(-1)
        val lastPort = ShizukuSettings.getLastPort()
        for (p in listOf(sysPropPort, tlsPort, lastPort).distinct()) {
            if (p in 1..65535) {
                if (canConnect(p)) return Pair(p, true)
            }
        }
        // 「设备内 ADB over TCP」（on_device_adb_tcp，传统明文 TCP 模式）与无线调试
        // （adb_wifi_enabled，TLS）互斥。其残留的 service.adb.tcp.port 属性会让 adbd
        // 停在明文 5555 模式（或误导上面的端口检测），而明文 AUTH 需要 adb_keys 白名单
        // 授权（无线调试配对 key 不通用）→ canConnect 失败；随后 mDNS 本机自发现又常
        // 不可靠 → 一键激活失败。这里清理该残留并让 adbd 回到无线调试状态，再走 mDNS。
        if (EnvironmentUtils.getAdbTcpPort() in 1..65535) {
            Timber.tag(
                "StarterActivity"
            ).i("on_device_adb_tcp active but unreachable; clearing it to restore wireless debugging")
            withContext(Dispatchers.IO) {
                runCatching { af.shizuku.manager.service.AdbProxyService.disableAdbTcp() }
            }
            delay(1500) // let adbd re-register its TLS service before mDNS
        }
        // Wireless debugging may still be on with a random TLS port — discover it via mDNS.
        val discovered: Int = discoverAdbPort() ?: 0
        if (discovered in 1..65535) {
            return Pair(discovered, canConnect(discovered))
        }
        return null
    }

    private suspend fun canConnect(port: Int): Boolean = withContext(Dispatchers.IO) {
        try {
            val key = AdbKey(PreferenceAdbKeyStore(ShizukuSettings.getPreferences()), "shizukux")
            AdbClient("127.0.0.1", port, key).use { it.connect() }
            true
        } catch (e: Exception) {
            false
        }
    }

    private suspend fun discoverAdbPort(): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        // AdbMdns.start() can throw (e.g. SecurityException when local-network permission
        // was revoked after the flow started) — degrade to "no port" instead of crashing.
        return try {
            withTimeoutOrNull(5000) {
                suspendCancellableCoroutine { cont ->
                    val done = AtomicBoolean(false)
                    var mdns: AdbMdns? = null
                    mdns = AdbMdns(appContext, AdbMdns.TLS_CONNECT) { port ->
                        if (port in 1..65535 && done.compareAndSet(false, true)) {
                            mdns?.stop()
                            // The coroutine may have been cancelled (user closed the screen);
                            // resume on a cancelled continuation throws — swallow it.
                            runCatching { cont.resume(port) }
                        }
                    }
                    mdns?.start()
                    cont.invokeOnCancellation {
                        if (done.compareAndSet(false, true)) mdns?.stop()
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Timber.tag("StarterActivity").w(e, "mDNS discovery failed")
            null
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun startPairingService() {
        val intent = AdbPairingService.startIntent(appContext)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appContext.startForegroundService(intent)
            } else {
                appContext.startService(intent)
            }
            updateStep(
                if (autoPairingMode) "one_tap_pairing" else "pairing",
                StepStatus.RUNNING,
                appContext.getString(R.string.starter_waiting_pairing)
            )
        } catch (e: Throwable) {
            Timber.e("startPairingService", e)
            setError(e)
        }
    }

    /**
     * One-tap (wheelchair-mode) flow. Unlike the regular wireless-debugging flow this shows
     * the real automation chain on its own card: enable wireless debugging → pair the device
     * → authorize ADB → start the service → done. Steps already satisfied (wireless debugging
     * on, device paired) are skipped by marking them COMPLETED immediately.
     */
    private suspend fun runOneTapFlow(intentPort: Int?) {
        clearStaleStartingState()
        waitingForPairing = false
        waitingForWireless = false
        lastStart = Triple(false, false, intentPort ?: 0)
        setSteps(
            listOf(
                StarterStep("one_tap_wireless", R.string.one_tap_step_wireless),
                StarterStep("one_tap_pairing", R.string.one_tap_step_pairing),
                StarterStep("one_tap_auth", R.string.one_tap_step_auth),
                StarterStep("one_tap_start", R.string.one_tap_step_start),
                StarterStep("one_tap_complete", R.string.one_tap_step_complete)
            )
        )
        continueOneTapFlow(intentPort)
    }

    /** Advances the one-tap flow from its current state; safe to call after wireless
     *  debugging has been (automatically or manually) enabled. */
    private suspend fun continueOneTapFlow(intentPort: Int?) {
        // Step 1: wireless debugging enabled?
        updateStep("one_tap_wireless", StepStatus.RUNNING, appContext.getString(R.string.one_tap_step_wireless_running))
        val detection = detectPort(intentPort)
        if (detection == null) {
            updateStep(
                "one_tap_wireless",
                StepStatus.RUNNING,
                appContext.getString(R.string.one_tap_step_wireless_auto)
            )
            waitingForWireless = true
            // Device Owner: write Settings.Global directly — no switch click, no Wi-Fi needed
            // (HyperOS disables the switch without a connected network; the write does not care).
            // Guarded: if adbd still hasn't listened after 3 writes, degrade to the normal paths.
            if (DeviceOwnerHelper.isDeviceOwner(appContext) && ownerEnableAttempts < 3) {
                val ownerErr = DeviceOwnerHelper.enableWirelessDebugging(appContext)
                if (ownerErr.isEmpty()) {
                    ownerEnableAttempts++
                    updateStep(
                        "one_tap_wireless",
                        StepStatus.COMPLETED,
                        appContext.getString(R.string.one_tap_step_wireless_owner_auto)
                    )
                    delay(1500)
                    continueAfterSetup()
                    return
                }
                Timber.tag("StarterActivity").w("Device-owner enable failed: $ownerErr; falling through")
            }
            // Same rule as the method above: the assistant is only for a phone where AdbArm
            // has no route at all.
            val autoWireless = appContext.isPairingAssistantEnabled() &&
                !AdbArm.canArm(appContext)
            if (autoWireless) {
                // The assistant can only click the settings switch, and HyperOS-class ROMs
                // disable that switch unless a Wi-Fi network is *connected*. Detect it up
                // front instead of spinning on the 90s timeout.
                if (isWifiConnected()) {
                    sendAutoEnableWirelessRequest()
                } else {
                    promptWirelessNeedsWifi("one_tap_wireless")
                }
            } else {
                tryAutoEnableWirelessDebugging()
            }
            return
        }
        updateStep("one_tap_wireless", StepStatus.COMPLETED, appContext.getString(R.string.one_tap_step_wireless_done))
        val (port, paired) = detection

        // Step 2: device paired?
        if (!paired) {
            updateStep(
                "one_tap_pairing",
                StepStatus.RUNNING,
                appContext.getString(R.string.one_tap_step_pairing_running)
            )
            waitingForPairing = true
            if (appContext.isPairingAssistantEnabled()) {
                sendAutoPairingRequest()
            } else {
                // Assistant off (e.g. user turned it off mid-flight): fall back to manual.
                updateStep(
                    "one_tap_pairing",
                    StepStatus.RUNNING,
                    appContext.getString(R.string.one_tap_step_pairing_manual)
                )
                val list = _steps.value?.toMutableList() ?: return
                val index = list.indexOfFirst { it.id == "one_tap_pairing" }
                if (index >= 0) {
                    list[index] = list[index].copy(needsUserAction = true)
                    _steps.value = list
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    startPairingService()
                }
            }
            return
        }
        updateStep("one_tap_pairing", StepStatus.COMPLETED, appContext.getString(R.string.one_tap_step_pairing_done))
        startOneTapService(port)
    }

    /** Step 3+4 of the one-tap flow: authorize the ADB connection, then start the service. */
    private suspend fun startOneTapService(port: Int) {
        if (port !in 1..65535) {
            setError(IllegalArgumentException("Invalid port: $port"))
            return
        }
        updateStep("one_tap_auth", StepStatus.RUNNING, appContext.getString(R.string.one_tap_step_auth_running))
        try {
            AdbStarter.startAdb(appContext, port) { log(it) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            updateStep("one_tap_auth", StepStatus.ERROR, e.message ?: "")
            setError(e)
            return
        }
        updateStep("one_tap_auth", StepStatus.COMPLETED, appContext.getString(R.string.one_tap_step_auth_done))

        updateStep("one_tap_start", StepStatus.RUNNING, appContext.getString(R.string.one_tap_step_start_running))
        try {
            Starter.waitForBinder { log(it) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            updateStep("one_tap_start", StepStatus.ERROR, e.message ?: "")
            setError(e)
            return
        }
        updateStep("one_tap_start", StepStatus.COMPLETED, "")
        markCompleted()
    }

    private suspend fun startServiceWithPort(port: Int) {
        if (port !in 1..65535) {
            setError(IllegalArgumentException("Invalid port: $port"))
            return
        }
        updateStep("start_service", StepStatus.RUNNING, appContext.getString(R.string.starter_step_connecting))
        try {
            AdbStarter.startAdb(appContext, port) { log(it) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // The wireless-debugging port can rotate between detection and connect
            // (e.g. a tcpip: redirect ignored by the ROM, or adbd re-binding its TLS
            // port). Re-detect the port once and retry before giving up. The mDNS
            // cache may still report the stale port for a few seconds after adbd
            // re-binds, so wait briefly before re-detecting.
            delay(3000)
            val redetected = detectPort(null)
            if (redetected != null) {
                Timber.tag(
                    "StarterActivity"
                ).w(e, "Port $port failed; retrying with redetected port ${redetected.first}")
                updateStep("start_service", StepStatus.RUNNING, appContext.getString(R.string.starter_step_connecting))
                try {
                    AdbStarter.startAdb(appContext, redetected.first) { log(it) }
                } catch (e2: Exception) {
                    if (e2 is CancellationException) throw e2
                    updateStep("start_service", StepStatus.ERROR, e2.message ?: "")
                    setError(e2)
                    return
                }
            } else {
                updateStep("start_service", StepStatus.ERROR, e.message ?: "")
                setError(e)
                return
            }
        }
        updateStep(
            "start_service",
            StepStatus.COMPLETED,
            appContext.getString(R.string.starter_step_start_service_done)
        )

        updateStep("wait_binder", StepStatus.RUNNING, appContext.getString(R.string.starter_step_wait_binder_running))
        try {
            Starter.waitForBinder { log(it) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            updateStep("wait_binder", StepStatus.ERROR, e.message ?: "")
            setError(e)
            return
        }
        updateStep("wait_binder", StepStatus.COMPLETED, "")
        markCompleted()
    }

    private fun markCompleted() {
        val list = _steps.value?.toMutableList() ?: return
        for (i in list.indices) {
            if (list[i].status != StepStatus.COMPLETED && list[i].status != StepStatus.WARNING) {
                list[i] = list[i].copy(
                    status = StepStatus.COMPLETED,
                    description = when (list[i].id) {
                        "complete" -> appContext.getString(R.string.starter_step_complete_desc)
                        "one_tap_complete" -> appContext.getString(R.string.one_tap_step_complete_desc)
                        else -> ""
                    }
                )
            }
        }
        _steps.value = list
        _completed.value = true
    }

    // ---------------------------------------------------------------- Root flow

    private suspend fun runRootFlow() {
        clearStaleStartingState()
        waitingForPairing = false
        waitingForWireless = false
        lastStart = Triple(true, false, 0)
        setSteps(
            listOf(
                StarterStep("check_root", R.string.starter_step_check_root),
                StarterStep("start_root", R.string.starter_step_start_root),
                StarterStep("wait_binder", R.string.starter_step_wait_binder),
                StarterStep("complete", R.string.starter_step_complete)
            )
        )

        updateStep("check_root", StepStatus.RUNNING, appContext.getString(R.string.starter_step_check_root_running))
        val rooted = withContext(Dispatchers.IO) {
            if (Shell.getShell().isRoot) {
                true
            } else {
                Shell.getCachedShell()?.close()
                Shell.getShell().isRoot
            }
        }
        if (!rooted) {
            updateStep("check_root", StepStatus.ERROR, "")
            setError(NotRootedException())
            return
        }
        updateStep("check_root", StepStatus.COMPLETED, appContext.getString(R.string.starter_step_check_root_done))

        updateStep("start_root", StepStatus.RUNNING, appContext.getString(R.string.starter_step_start_root_running))
        try {
            startRoot()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            updateStep("start_root", StepStatus.ERROR, e.message ?: "")
            setError(e)
            return
        }
        updateStep("start_root", StepStatus.COMPLETED, appContext.getString(R.string.starter_step_start_root_done))

        updateStep("wait_binder", StepStatus.RUNNING, appContext.getString(R.string.starter_step_wait_binder_running))
        try {
            Starter.waitForBinder { log(it) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            updateStep("wait_binder", StepStatus.ERROR, e.message ?: "")
            setError(e)
            return
        }
        updateStep("wait_binder", StepStatus.COMPLETED, "")
        markCompleted()
    }

    private suspend fun startRoot() {
        withContext(Dispatchers.IO) {
            val customSu = ShizukuSettings.getCustomRootSuPath()
            if (customSu.isNotBlank()) {
                startRootWithCustomSu(customSu)
            } else {
                startRootWithLibsu()
            }
        }
    }

    private suspend fun startRootWithLibsu() {
        if (!Shell.getShell().isRoot) {
            Shell.getCachedShell()?.close()
            if (!Shell.getShell().isRoot) {
                Shell.getCachedShell()?.close()
                throw NotRootedException()
            }
        }
        ShizukuStateMachine.set(ShizukuStateMachine.State.STARTING)
        suspendCancellableCoroutine { cont ->
            Shell.cmd(Starter.internalCommand)
                .to(object : CallbackList<String?>() {
                    override fun onAddElement(s: String?) { s?.let { log(it) } }
                })
                .submit {
                    if (cont.isActive) {
                        if (it.isSuccess) {
                            ShizukuStateMachine.update()
                            ActivityLogManager.log("Shizuku", appContext.packageName, "Service started via root")
                            cont.resume(Unit)
                        } else {
                            cont.resumeWithException(Exception("Failed to start with root"))
                        }
                    }
                }
        }
    }

    private suspend fun startRootWithCustomSu(suPath: String) {
        val suFile = java.io.File(suPath)
        if (!suFile.exists()) {
            log("Custom SU path does not exist: $suPath\n")
            throw NotRootedException()
        }
        if (!suFile.canExecute()) {
            log("Custom SU path is not executable, attempting chmod +x...\n")
            suFile.setExecutable(true, false)
        }
        ShizukuStateMachine.set(ShizukuStateMachine.State.STARTING)

        val strategies = listOf(
            Triple("su -c [command]", { cmd: String -> arrayOf(suPath, "-c", cmd) }, true),
            Triple("su [command] (no -c)", { cmd: String -> arrayOf(suPath, cmd) }, false),
            Triple("sh -c [su -c command]", { cmd: String ->
                arrayOf("/system/bin/sh", "-c", "$suPath -c '$cmd'")
            }, true),
            Triple("su -c command (raw)", { cmd: String -> arrayOf(suPath, "-c", Starter.internalCommand) }, true)
        )

        var lastError: Exception? = null
        for ((strategyName, cmdBuilder, _) in strategies) {
            log("\n--- Trying SU strategy: $strategyName ---\n")
            try {
                val cmdArray = cmdBuilder(Starter.internalCommand)
                val process = ProcessBuilder(*cmdArray)
                    .redirectErrorStream(true)
                    .start()

                val output = StringBuilder()
                val reader = java.io.BufferedReader(java.io.InputStreamReader(process.inputStream))
                val drain = Thread({
                    reader.forEachLine { line ->
                        output.appendLine(line)
                        log("  $line")
                    }
                }, "root-su-output")
                drain.isDaemon = true
                drain.start()

                val finished = ProcessCompat.waitFor(process, 30, java.util.concurrent.TimeUnit.SECONDS)
                if (!finished) {
                    ProcessCompat.destroy(process)
                    lastError = Exception("Timed out starting with root (strategy: $strategyName, su: $suPath)")
                    continue
                }

                val exitCode = process.exitValue()
                log("Strategy exit code: $exitCode\n")
                if (exitCode == 0) {
                    log("\n=== SU strategy succeeded: $strategyName ===\n")
                    ShizukuStateMachine.update()
                    ActivityLogManager.log(
                        "Shizuku",
                        appContext.packageName,
                        "Service started via root (custom su: $suPath, strategy: $strategyName)"
                    )
                    return
                }
                lastError = Exception("Failed to start with root (exit $exitCode, strategy: $strategyName, su: $suPath)")
            } catch (e: Exception) {
                log("Strategy exception: ${e.javaClass.simpleName}: ${e.message}\n")
                lastError = e
            }
        }
        throw lastError ?: Exception("All SU invocation strategies failed for: $suPath")
    }

    // ---------------------------------------------------------------- System flow

    private suspend fun runSystemFlow() {
        lastStart = Triple(false, true, 0)
        setSteps(
            listOf(
                StarterStep("start_system", R.string.starter_step_start_root),
                StarterStep("wait_binder", R.string.starter_step_wait_binder),
                StarterStep("complete", R.string.starter_step_complete)
            )
        )

        if (!ShizukuSettings.isSamsungSystemUidEscalationEnabled()) {
            log("Samsung System UID Escalation is disabled for security reasons.\n")
            log("Enable it in Developer Settings to use this experimental feature.\n\n")
            updateStep("start_system", StepStatus.ERROR, "")
            setError(Exception("Samsung System UID Escalation disabled"))
            return
        }

        updateStep("start_system", StepStatus.RUNNING, appContext.getString(R.string.starter_step_system_running))
        withContext(Dispatchers.IO) {
            try {
                val intent = Intent().apply {
                    setClassName("com.sdet.fotaagent", "com.sdet.fotaagent.Main")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(intent)

                val mIntent = Intent("com.sdet.fotaagent.intent.CP_FILE")
                mIntent.putExtra("CP_FILE", "/data")
                mIntent.putExtra(
                    "CP_LOC",
                    "; " + appContext.applicationInfo.nativeLibraryDir +
                        "/libshizuku.so" + "; am force-stop com.sdet.fotaagent"
                )
                kotlinx.coroutines.delay(1000)
                appContext.sendBroadcast(mIntent)
                log("FOTA command broadcast sent!\n\n")
            } catch (e: Exception) {
                log(e.message ?: "FOTA escalation failed")
                throw e
            }
        }
        updateStep("start_system", StepStatus.COMPLETED, "")

        updateStep("wait_binder", StepStatus.RUNNING, appContext.getString(R.string.starter_step_wait_binder_running))
        try {
            Starter.waitForBinder { log(it) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            updateStep("wait_binder", StepStatus.ERROR, e.message ?: "")
            setError(e)
            return
        }
        updateStep("wait_binder", StepStatus.COMPLETED, "")
        markCompleted()
    }
}
