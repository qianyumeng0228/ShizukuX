package af.shizuku.manager.adb
import af.shizuku.manager.MainActivity
import af.shizuku.manager.R
import af.shizuku.manager.ShizukuSettings
import af.shizuku.manager.home.HomeActivity
import af.shizuku.manager.utils.EnvironmentUtils
import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import io.sentry.Breadcrumb
import io.sentry.Sentry
import io.sentry.SentryLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

class AdbPairingAccessibilityService : AccessibilityService() {

    companion object {
        /** Broadcast from StarterActivity: start the fully-automatic pairing flow. */
        const val ACTION_AUTO_PAIRING = "af.shizuku.manager.action.AUTO_PAIRING"

        /** Broadcast back when the automatic flow could not complete; caller falls back to manual. */
        const val ACTION_AUTO_PAIRING_FAILED = "af.shizuku.manager.action.AUTO_PAIRING_FAILED"

        /** Broadcast from StarterActivity: automatically enable the wireless-debugging switch. */
        const val ACTION_AUTO_ENABLE_WIRELESS = "af.shizuku.manager.action.AUTO_ENABLE_WIRELESS"

        /** Broadcast back when wireless debugging was enabled by the assistant. */
        const val ACTION_AUTO_WIRELESS_ENABLED = "af.shizuku.manager.action.AUTO_WIRELESS_ENABLED"

        /** Broadcast back when enabling failed; caller falls back to manual. */
        const val ACTION_AUTO_WIRELESS_FAILED = "af.shizuku.manager.action.AUTO_WIRELESS_FAILED"
        private const val AUTO_PAIRING_TIMEOUT_MS = 90_000L

        /** How many times a settings event re-reads the active window after the event stream
         *  stops. Android 17's pairing dialog sends no event of its own: the code arrives in
         *  the window just after the tap that opened it. */
        private const val READ_ATTEMPTS = 15
        private const val READ_INTERVAL_MS = 400L

        /** Long enough for mDNS pairing-port discovery to answer, short enough to report a failure. */
        private const val PAIRING_DISCOVERY_TIMEOUT_MS = 8_000L

        /** The name a settings app carries — the whole of what this service reads. Matched by
         *  the word rather than an exact list: phones put the dialog in com.android.settings,
         *  TVs in com.android.tv.settings, and an OEM variant still says "settings". */
        private const val SETTINGS = "settings"

        private fun hostsPairingDialog(packageName: String?): Boolean =
            packageName?.contains(SETTINGS, ignoreCase = true) == true
    }

    @Volatile
    var port: Int? = null

    @Volatile
    var password: String? = null

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val handler = Handler(Looper.getMainLooper())

    /** Reads left in the burst that follows a settings event (see [readAgain]). */
    private var readsLeft = 0

    /** Re-reads the active window after the event stream stopped, until both code and port are
     *  known or the burst runs out — Android 17's pairing dialog sends no event of its own, so
     *  the code arrives in the window just after the tap that opened it. */
    private val readAgain = object : Runnable {
        override fun run() {
            if (port != null && password != null) return
            scanActiveWindow()
            if ((port == null || password == null) && readsLeft-- > 0) {
                handler.postDelayed(this, READ_INTERVAL_MS)
            }
        }
    }

    /** True while mDNS pairing-port discovery is in flight (Android 17 dialog has no address). */
    private val mdnsDiscoveryActive = AtomicBoolean(false)

    /** Host used by the current pairing attempt; the mDNS fallback may surface a real interface. */
    @Volatile
    private var pairHost = "127.0.0.1"

    /** Accessibility window id the current candidates were found in. */
    @Volatile
    private var candidateWindowId = -1

    /** True once a pairing pop-up (port AND code) has been seen; starts the 60s budget. */
    private val timeoutScheduled = AtomicBoolean(false)

    /** Bumped on every window switch; invalidates any in-flight timeout coroutine. */
    @Volatile
    private var timeoutGeneration = 0

    /** Active (one-tap) mode: navigate to wireless debugging, click the pairing button for us. */
    @Volatile
    private var autoPairRequested = false

    /** True once the "pair with pairing code" button has been clicked in active mode. */
    @Volatile
    private var autoPairClicked = false

    /** Bumped on every auto-pairing request; invalidates any in-flight timeout coroutine. */
    @Volatile
    private var autoPairTimeoutGeneration = 0

    /** Active mode: automatically flip the wireless-debugging switch on the dev-options page. */
    @Volatile
    private var autoWirelessRequested = false

    /** True only once the wireless-debugging switch has been verified ON. */
    @Volatile
    private var autoWirelessClicked = false

    /** True once the detail-page switch has been clicked (guard against repeat clicks). */
    @Volatile
    private var wirelessSwitchClicked = false

    /** Bumped on every auto-wireless request; invalidates any in-flight timeout coroutine. */
    @Volatile
    private var autoWirelessTimeoutGeneration = 0

    private val autoPairReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_AUTO_PAIRING -> {
                    Log.i("AdbAccessibility", "AUTO_PAIRING request received")
                    startAutoPairing()
                }
                ACTION_AUTO_ENABLE_WIRELESS -> {
                    Log.i("AdbAccessibility", "AUTO_ENABLE_WIRELESS request received")
                    startAutoEnableWireless()
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.i("AdbAccessibility", "onServiceConnected")
        Sentry.addBreadcrumb(
            Breadcrumb("ADB Pairing Accessibility Service connected").apply {
                category = "adb.pairing"
            }
        )

        val isTv = EnvironmentUtils.isTelevision()

        if (!EnvironmentUtils.isTlsSupported()) {
            Toast.makeText(this, getString(R.string.toast_accessibility_tv_only), Toast.LENGTH_SHORT).show()
            disableSelf()
            return
        }

        // On Samsung/TV we don't necessarily want to jump to MainActivity immediately
        // as the user might be manually navigating Developer Options.
        if (isTv) {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
                putExtra(HomeActivity.EXTRA_SHOW_PAIRING_DIALOG, true)
            }
            startActivity(intent)
        } else {
            Toast.makeText(this, R.string.accessibility_service_monitoring, Toast.LENGTH_SHORT).show()
        }

        // Listen for one-tap auto-pairing / auto-enable-wireless requests (from the starter screen).
        runCatching {
            val filter = IntentFilter(ACTION_AUTO_PAIRING).apply {
                addAction(ACTION_AUTO_ENABLE_WIRELESS)
            }
            // ContextCompat: the flag-bearing registerReceiver() overload only exists on
            // API 33+; calling it directly would throw NoSuchMethodError on API 24-32 and
            // silently kill auto-pairing there. ContextCompat maps the flag to the plain
            // two-arg form below 33 (our broadcasts are explicit-package, so they arrive
            // regardless) and to the exported flag on 33+.
            ContextCompat.registerReceiver(
                this,
                autoPairReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }.onFailure {
            Timber.tag("AdbAccessibility").w(it, "Failed to register auto-pairing receiver")
        }

        // No countdown starts here: the user may need a while to walk to the wireless
        // debugging page after enabling the service. The 60s budget only starts once an
        // actual pairing pop-up (an IP:port on screen) is detected below, so an idle
        // service stays enabled instead of timing out before the user gets there.
    }

    override fun onDestroy() {
        handler.removeCallbacks(readAgain)
        runCatching { unregisterReceiver(autoPairReceiver) }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (port != null && password != null) return
        // The pairing dialog always lives in the settings app; ignore every other window rather
        // than reading content we have no reason to look at (mirrors the packageNames declaration
        // in accessibility_service_config.xml).
        if (!hostsPairingDialog(event.packageName?.toString())) return
        Log.i(
            "AdbAccessibility",
            "EVENT type=" + event.eventType + " win=" + event.windowId + " cls=" + event.className + " pkg=" + event.packageName
        )
        Timber.tag("AdbAccessibility").d(
            "Event type=%d windowId=%d source=%s",
            event.eventType,
            event.windowId,
            event.className
        )

        val source = event.source ?: run {
            Log.i("AdbAccessibility", "EVENT source null, skipped")
            return
        }

        // Window isolation: the wireless-debugging settings page shows the *connect* port
        // (e.g. 10.0.52.183:5555), which is NOT the pairing port. The pairing pop-up has its
        // own accessibility window containing both the real pairing port and the 6-digit code.
        // Whenever the focused window changes, drop any candidates found in the previous
        // window so the page's connect port can never be paired with the pop-up's code.
        val windowId = event.windowId
        if (windowId != candidateWindowId && port == null && password == null) {
            candidateWindowId = windowId
            Log.i("AdbAccessibility", "WINDOW switch -> " + windowId + " (fresh)")
            Timber.tag("AdbAccessibility").d("Window switch to %d, scanning this window only", windowId)
        } else if (windowId != candidateWindowId) {
            candidateWindowId = windowId
            port = null
            password = null
            timeoutGeneration++
            Log.i("AdbAccessibility", "WINDOW switch -> " + windowId + " (candidates cleared, port was " + port + ")")
            Timber.tag("AdbAccessibility").w("Window switched to %d, stale candidates cleared", windowId)
        }

        // Debug Samsung-specific dialog titles
        if (EnvironmentUtils.isSamsung() && event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val className = event.className?.toString() ?: ""
            if (className.contains("AlertDialog") || className.contains("Dialog")) {
                val text = source.text ?: ""
                Timber.tag("AdbAccessibility").d("Samsung Dialog detected: $text")
                Sentry.addBreadcrumb(
                    Breadcrumb("Samsung Dialog detected").apply {
                        category = "adb.pairing"
                        setData("text", text.toString())
                    }
                )
            }
        }

        Timber.tag("AdbAccessibility").d(
            "Event type=%d windowId=%d source=%s port=%s password=%s",
            event.eventType,
            windowId,
            event.className,
            port,
            password?.let { "******" }
        )

        // Pass 1: find the pairing pop-up — an IP:port somewhere in the window tree.
        // Pass 2: only after a port is known, accept a 6-digit code from the same window.
        // A single pass can miss the code when the code node precedes the IP:port node
        // and the pop-up only ever fires one event.
        //
        // The event source may be only the *changed* node (CONTENT_CHANGED fires per-node),
        // so the scan must cover the whole window: walk the parent chain up to the window
        // root first (source.root needs a newer API level than this project compiles
        // against, the parent chain does not). Every parent hop allocates a fresh node
        // object; they are collected and recycled once the scan is done. event.source
        // itself is framework-managed and must never be recycled.
        val windowChain = ArrayList<AccessibilityNodeInfo>()
        val windowRoot = run {
            var r: android.view.accessibility.AccessibilityNodeInfo = source
            while (true) {
                val parent = try { r.parent } catch (e: Throwable) { null } ?: break
                windowChain.add(parent)
                r = parent
            }
            r
        }
        try {
            scanWindowRoot(windowRoot)
        } finally {
            for (node in windowChain) {
                try { node.recycle() } catch (ignored: Throwable) {}
            }
        }

        // Android 17's pairing dialog sends no event after the tap that opens it; the code
        // arrives a moment later. Keep re-reading the active window for a few seconds — the
        // burst stops as soon as both code and port are known (or the mDNS fallback engages).
        if (port == null || password == null) {
            handler.removeCallbacks(readAgain)
            readsLeft = READ_ATTEMPTS
            readAgain.run()
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startPairingIfReady()
        }
    }

    /** Scans one window root: drives the active-mode buttons, then finds port and code. */
    private fun scanWindowRoot(root: AccessibilityNodeInfo?) {
        if (root == null) return
        // Active (one-tap) mode: once we're on the wireless-debugging page, click the
        // "pair with pairing code" button for the user.
        if (autoPairRequested && !autoPairClicked && port == null && password == null) {
            findAndClickPairButton(root)
        }
        // Active mode: flip the wireless-debugging switch on the developer-options page.
        if (autoWirelessRequested && !autoWirelessClicked) {
            clickWirelessDebuggingSwitch(root)
        }
        if (port == null) {
            // A HyperOS/MIUI pairing dialog shares the settings window with the page that
            // opened it, so the tree holds two IP:port pairs: the page's own debugging
            // address (on screen before the dialog) and the dialog's pairing endpoint.
            // Taking the first match picks the page address and the attempt then connects
            // to the wrong port, so collect every candidate and prefer the one that
            // follows the six-digit code (that is what the dialog prints above its
            // address); ties fall back to the last candidate, i.e. the dialog rendered
            // after the page.
            val candidates = ArrayList<PortCandidate>()
            findPortInNode(root, 0, arrayOfNulls(1), candidates)
            if (candidates.isNotEmpty()) {
                var best = candidates[0]
                for (candidate in candidates) {
                    if (candidate.priority >= best.priority) best = candidate
                }
                port = best.port
                Log.i(
                    "AdbAccessibility",
                    "PORT found=" + best.port + " candidates=[" +
                        candidates.joinToString(",") { it.port.toString() + "/p" + it.priority } +
                        "] win=" + candidateWindowId
                )
                Timber.tag("AdbAccessibility").i("Pairing port found: %d (window %d)", best.port, candidateWindowId)
                Sentry.addBreadcrumb(
                    Breadcrumb("Pairing port found via standard regex").apply {
                        category = "adb.pairing"
                    }
                )
            }
        }
        if (port != null && password == null) {
            findPasswordInNode(root)
        }
    }

    /** Scans the currently focused window; used by the [readAgain] burst after the event stream
     *  stopped (Android 17 pairing dialog sends no event of its own). */
    private fun scanActiveWindow() {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return
        try {
            scanWindowRoot(root)
        } finally {
            try { root.recycle() } catch (ignored: Throwable) {}
        }
    }

    /**
     * The pairing port the device advertises, for a dialog that prints no address (Android 17
     * folds it away behind "Additional device addresses"). The code still comes from the dialog.
     *
     * Returns null if nothing answers within the timeout, which is the same situation as a
     * dialog whose address cannot be read: the attempt is reported as a failed connection rather
     * than left hanging.
     */
    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun discoverPairingEndpoint(
        timeoutMs: Long = PAIRING_DISCOVERY_TIMEOUT_MS
    ): Pair<String, Int>? = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine { continuation ->
            lateinit var mdns: AdbMdns
            mdns = AdbMdns(this@AdbPairingAccessibilityService, AdbMdns.TLS_PAIRING) { port ->
                if (port > 0 && continuation.isActive) {
                    mdns.stop()
                    continuation.resume(mdns.resolvedHost to port)
                }
            }
            continuation.invokeOnCancellation { mdns.stop() }
            mdns.start()
        }
    }

    /** Starts the pairing client once both code and port are known; when only the code is known
     *  (Android 17 dialog hides the address behind "Additional device addresses"), the port is
     *  discovered over mDNS first, the way the notification flow has always found it. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun startPairingIfReady() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val currentPort = port
        val currentPassword = password
        if (currentPort == null || currentPassword == null) {
            // Android 11+ only: below R there is no wireless debugging, hence no pairing port
            // to discover. (AdbMdns itself is @RequiresApi(R).)
            if (currentPassword != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                mdnsDiscoveryActive.compareAndSet(false, true)
            ) {
                Log.i("AdbAccessibility", "PORT missing, discovering pairing endpoint over mDNS")
                serviceScope.launch {
                    val endpoint = discoverPairingEndpoint()
                    if (endpoint == null) {
                        Log.w("AdbAccessibility", "No pairing endpoint found (mDNS timed out)")
                        mdnsDiscoveryActive.set(false)
                        return@launch
                    }
                    val (host, portValue) = endpoint
                    // The code may have been cleared by a window switch while discovery ran.
                    if (password == null) {
                        mdnsDiscoveryActive.set(false)
                        return@launch
                    }
                    pairHost = host
                    port = portValue
                    mdnsDiscoveryActive.set(false)
                    startPairingIfReady()
                }
            }
            return
        }

        val portValue = currentPort
        val passwordValue = currentPassword
        val host = pairHost
        Log.i("AdbAccessibility", "PAIRING start host=" + host + " port=" + portValue + " code=" + passwordValue)

        serviceScope.launch {
            val key = try {
                AdbKey(PreferenceAdbKeyStore(ShizukuSettings.getPreferences()), "shizukux")
            } catch (e: Throwable) {
                Timber.tag("AdbAccessibility").e(e, "Failed to load AdbKey")
                Sentry.captureException(e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@AdbPairingAccessibilityService,
                        getString(R.string.adb_error_key_store),
                        Toast.LENGTH_LONG
                    ).show()
                }
                disableSelf()
                return@launch
            }

            // A build whose libadb.so cannot load (ABI missing, JNI_OnLoad rejected) must fail
            // once with a clear message instead of retrying on every window event forever.
            if (!AdbPairingClient.ensureLibraryLoaded()) {
                Log.i("AdbAccessibility", "PAIRING unavailable: libadb.so not loaded")
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@AdbPairingAccessibilityService,
                        getString(R.string.adb_error_lib_unavailable),
                        Toast.LENGTH_LONG
                    ).show()
                }
                if (autoPairRequested) sendAutoPairingFailed()
                resetAutoPairing()
                disableSelf()
                return@launch
            }

            // The constructor now validates the native library, so it must stay inside
            // runCatching — a throw here would otherwise escape into the service scope.
            runCatching {
                AdbPairingClient(host, portValue, passwordValue, key).start()
            }.onFailure {
                Log.i("AdbAccessibility", "PAIRING failed: " + it.javaClass.simpleName + ": " + it.message)
                Timber.tag("AdbAccessibility").w(it, "Pairing attempt failed; will retry on next event")
                when (it) {
                    // Deterministic failures — retrying cannot help.
                    is AdbInvalidPairingCodeException, is AdbKeyException -> {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(
                                this@AdbPairingAccessibilityService,
                                if (it is AdbInvalidPairingCodeException) {
                                    getString(R.string.paring_code_is_wrong)
                                } else {
                                    getString(R.string.adb_error_key_store)
                                },
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        if (autoPairRequested) sendAutoPairingFailed()
                        resetAutoPairing()
                        disableSelf()
                    }
                    // Transient failures (pairing server still binding, connect refused,
                    // TLS handshake race): clear the candidates so the next event rescans
                    // the same window and retries. The 60s budget (started when the code
                    // was found) still bounds this, and window switches reset it.
                    else -> {
                        port = null
                        password = null
                    }
                }
            }.onSuccess {
                if (it) {
                    Log.i("AdbAccessibility", "PAIRING succeeded")
                    Sentry.addBreadcrumb(
                        Breadcrumb("Pairing client succeeded").apply {
                            category = "adb.pairing"
                        }
                    )
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            this@AdbPairingAccessibilityService,
                            "${getString(
                                R.string.notification_adb_pairing_succeed_title
                            )}. ${getString(R.string.notification_adb_pairing_succeed_text)}",
                            Toast.LENGTH_LONG
                        ).show()
                        // The auto-pair path is independent of AdbPairingService: if that
                        // service was started (home card "pairing" flow / tutorial) it may
                        // still be foreground-searching. Stop it so the "searching for
                        // pairing service" notification does not linger after success, and
                        // broadcast success so a waiting StarterActivity continues its flow.
                        runCatching {
                            stopService(Intent(this@AdbPairingAccessibilityService, AdbPairingService::class.java))
                        }
                        runCatching {
                            sendBroadcast(
                                Intent(AdbPairingService.ACTION_PAIRING_SUCCEEDED)
                                    .setPackage(packageName)
                                    .putExtra(AdbPairingService.EXTRA_PORT, portValue)
                                    .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                            )
                        }
                        val intent = Intent(this@AdbPairingAccessibilityService, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        }
                        startActivity(intent)
                    }
                } else {
                    Sentry.addBreadcrumb(
                        Breadcrumb("Pairing client returned false").apply {
                            category = "adb.pairing"
                            level = SentryLevel.WARNING
                        }
                    )
                }
                resetAutoPairing()
                disableSelf()
            }
        }
    }

    /**
     * Starts the 60-second completion budget the first time a *code* shows up on screen
     * (i.e. a real pairing pop-up is present). The wireless-debugging settings page alone
     * shows a connect port but no code, so it never starts the clock. The service disables
     * itself if pairing didn't finish in time, so it never lingers after the user gave up.
     * A window switch bumps timeoutGeneration, which voids any in-flight timeout coroutine.
     */
    private fun scheduleTimeoutIfNeeded() {
        if (timeoutScheduled.compareAndSet(false, true)) {
            val gen = timeoutGeneration
            serviceScope.launch(Dispatchers.Main) {
                delay(60_000)
                if (timeoutGeneration == gen && (port == null || password == null)) {
                    Timber.tag("AdbAccessibility").w("Pairing discovery timed out")
                    Sentry.addBreadcrumb(
                        Breadcrumb("Pairing discovery timed out").apply {
                            level = SentryLevel.WARNING
                        }
                    )
                    Toast.makeText(
                        this@AdbPairingAccessibilityService,
                        getString(R.string.toast_pairing_timeout),
                        Toast.LENGTH_LONG
                    ).show()
                    disableSelf()
                }
            }
        }
    }

    private val ipPortRegex = Regex("""(?:\d{1,3}\.){3}\d{1,3}:(\d{2,5})""")
    private val passwordRegex = Regex("""\d{6}""")
    private val fiveDigitRegex = Regex("""\d{5}""")

    /**
     * One-tap flow entry: navigate to the wireless-debugging page and start watching for the
     * "pair with pairing code" button. The button click itself happens in [findAndClickPairButton]
     * once the page's accessibility events arrive. A global budget guards the whole flow and
     * reports [ACTION_AUTO_PAIRING_FAILED] so the starter screen can fall back to manual pairing.
     */
    private fun startAutoPairing() {
        if (port != null || password != null) return // already mid-pairing
        autoPairRequested = true
        autoPairClicked = false
        candidateWindowId = -1
        Log.i("AdbAccessibility", "AUTO_PAIRING start: navigating to wireless debugging")
        runCatching {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                }
            )
        }.onFailure {
            Log.i("AdbAccessibility", "AUTO_PAIRING navigation failed: " + it.javaClass.simpleName)
            autoPairRequested = false
            sendAutoPairingFailed()
        }
        autoPairTimeoutGeneration++
        val gen = autoPairTimeoutGeneration
        serviceScope.launch(Dispatchers.Main) {
            delay(AUTO_PAIRING_TIMEOUT_MS)
            if (autoPairTimeoutGeneration == gen && autoPairRequested && (port == null || password == null)) {
                Log.i("AdbAccessibility", "AUTO_PAIRING timed out")
                autoPairRequested = false
                autoPairClicked = false
                sendAutoPairingFailed()
            }
        }
    }

    private fun sendAutoPairingFailed() {
        runCatching {
            sendBroadcast(
                Intent(ACTION_AUTO_PAIRING_FAILED).setPackage(packageName).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            )
        }
    }

    /**
     * One-tap flow entry: navigate to the developer-options wireless-debugging page and flip
     * the switch for the user. The click happens in [clickWirelessDebuggingSwitch] once the
     * page's accessibility events arrive; success is only reported after the switch has been
     * verified ON (see [scheduleWirelessVerification] / [scheduleAutoWirelessEnabled]).
     */
    private fun startAutoEnableWireless() {
        if (autoWirelessRequested) return
        autoWirelessRequested = true
        autoWirelessClicked = false
        wirelessSwitchClicked = false
        Log.i("AdbAccessibility", "AUTO_ENABLE_WIRELESS start: navigating to wireless debugging")
        runCatching {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                }
            )
        }.onFailure {
            Log.i("AdbAccessibility", "AUTO_ENABLE_WIRELESS navigation failed: " + it.javaClass.simpleName)
            autoWirelessRequested = false
            runCatching {
                sendBroadcast(
                    Intent(
                        ACTION_AUTO_WIRELESS_FAILED
                    ).setPackage(packageName).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                )
            }
        }
        autoWirelessTimeoutGeneration++
        val gen = autoWirelessTimeoutGeneration
        serviceScope.launch(Dispatchers.Main) {
            delay(AUTO_PAIRING_TIMEOUT_MS)
            if (autoWirelessTimeoutGeneration == gen && autoWirelessRequested && !autoWirelessClicked) {
                Log.i("AdbAccessibility", "AUTO_ENABLE_WIRELESS timed out (switch never verified ON)")
                autoWirelessRequested = false
                runCatching {
                    sendBroadcast(
                        Intent(
                            ACTION_AUTO_WIRELESS_FAILED
                        ).setPackage(packageName).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                    )
                }
            }
        }
    }

    /**
     * Flips the wireless-debugging switch. Two ROM layouts exist:
     *  - dev-options row is an *entry* to the detail page, where the real Switch lives;
     *  - the row is an inline Switch (click = toggle in place).
     * Stage A (detail page) finds the Switch and verifies isChecked. Stage B (dev-options)
     * clicks the row and never claims success — [scheduleWirelessVerification] checks the
     * actual state a moment later, so a failed/inline click can never fake a success that
     * makes the starter loop on port detection.
     */
    private fun clickWirelessDebuggingSwitch(root: AccessibilityNodeInfo?) {
        if (root == null || autoWirelessClicked) return
        val detailTexts = setOf(
            "使用配对码配对设备",
            "Pair device with pairing code",
            "已配对设备",
            "Paired devices",
            "使用配对码",
            "Pair with code"
        )
        if (containsAnyText(root, detailTexts)) {
            // Stage A: on the detail page — the real master switch.
            val sw = findWirelessSwitch(root)
            if (sw != null) {
                try {
                    val checked = runCatching { sw.isChecked }.getOrDefault(false)
                    if (checked) {
                        Log.i("AdbAccessibility", "AUTO_ENABLE_WIRELESS detail switch already ON")
                        autoWirelessClicked = true
                        scheduleAutoWirelessEnabled()
                    } else if (!wirelessSwitchClicked) {
                        wirelessSwitchClicked = true
                        Log.i("AdbAccessibility", "AUTO_ENABLE_WIRELESS clicked detail switch; verifying next event")
                        runCatching { sw.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                    }
                } finally {
                    // findWirelessSwitch() returns a caller-owned node; release it after use.
                    try { sw.recycle() } catch (ignored: Throwable) {}
                }
            } else {
                Log.i("AdbAccessibility", "AUTO_ENABLE_WIRELESS on detail page; switch not found yet")
            }
            return
        }
        // Stage B: developer-options page. Click the entry row; verification follows later.
        val texts = setOf("无线调试", "Wireless debugging", "無線デバッグ", "디버깅")
        val nodes = ArrayList<AccessibilityNodeInfo>()
        collectNodesByText(root, nodes, texts, 0)
        for (node in nodes) {
            var target: AccessibilityNodeInfo? = node
            val climbed = ArrayList<AccessibilityNodeInfo>()
            var hops = 0
            while (target != null && !runCatching { target.isClickable }.getOrDefault(false) && hops < 4) {
                val parent = try { target.parent } catch (e: Throwable) { null } ?: break
                climbed.add(parent)
                target = parent
                hops++
            }
            if (target != null && runCatching { target.isClickable }.getOrDefault(false)) {
                Log.i("AdbAccessibility", "AUTO_ENABLE_WIRELESS clicked dev-options row; verifying after settle")
                runCatching { target.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                for (n in climbed) {
                    try { n.recycle() } catch (ignored: Throwable) {}
                }
                for (n in nodes) {
                    try { n.recycle() } catch (ignored: Throwable) {}
                }
                scheduleWirelessVerification()
                return
            }
            for (n in climbed) {
                try { n.recycle() } catch (ignored: Throwable) {}
            }
        }
        for (n in nodes) {
            try { n.recycle() } catch (ignored: Throwable) {}
        }
    }

    /**
     * After the dev-options row was clicked, wait briefly then verify the switch is really
     * ON (inline toggle switched in place, or we landed on the detail page whose switch the
     * next accessibility event will flip). Only a verified ON broadcasts success.
     */
    private fun scheduleWirelessVerification() {
        val gen = autoWirelessTimeoutGeneration
        serviceScope.launch(Dispatchers.Main) {
            delay(1500)
            if (autoWirelessRequested && autoWirelessTimeoutGeneration == gen && !autoWirelessClicked) {
                val root = runCatching { rootInActiveWindow }.getOrNull() ?: return@launch
                var sw: android.view.accessibility.AccessibilityNodeInfo? = null
                try {
                    sw = findWirelessSwitch(root)
                    val checked = if (sw != null) runCatching { sw.isChecked }.getOrDefault(false) else false
                    if (checked) {
                        Log.i("AdbAccessibility", "AUTO_ENABLE_WIRELESS verified ON after row click")
                        autoWirelessClicked = true
                        scheduleAutoWirelessEnabled()
                    } else {
                        Log.i("AdbAccessibility", "AUTO_ENABLE_WIRELESS switch still OFF after row click")
                    }
                } finally {
                    // Caller-owned nodes from rootInActiveWindow()/findWirelessSwitch().
                    try { sw?.recycle() } catch (ignored: Throwable) {}
                    try { root.recycle() } catch (ignored: Throwable) {}
                }
            }
        }
    }

    /** Reports [ACTION_AUTO_WIRELESS_ENABLED] only from a verified-ON path. */
    private fun scheduleAutoWirelessEnabled() {
        val gen = autoWirelessTimeoutGeneration
        serviceScope.launch(Dispatchers.Main) {
            delay(2000)
            if (autoWirelessRequested && autoWirelessTimeoutGeneration == gen) {
                autoWirelessRequested = false
                runCatching {
                    sendBroadcast(
                        Intent(
                            ACTION_AUTO_WIRELESS_ENABLED
                        ).setPackage(packageName).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                    )
                }
            }
        }
    }

    /** Finds the master switch on the wireless-debugging detail page (row title mentions
     *  wireless); falls back to the page's single Switch if the title match fails. */
    private fun findWirelessSwitch(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        val switches = ArrayList<AccessibilityNodeInfo>()
        collectNodesByClassName(root, switches, "android.widget.Switch")
        for (sw in switches) {
            val parent = try { sw.parent } catch (e: Throwable) { null }
            val rowText = try {
                parent?.text?.toString() ?: ""
            } catch (e: Throwable) { "" }
            try { parent?.recycle() } catch (ignored: Throwable) {}
            val cd = try {
                sw.contentDescription?.toString() ?: ""
            } catch (e: Throwable) { "" }
            if (rowText.contains("无线") || rowText.contains("Wireless") ||
                cd.contains("无线") || cd.contains("Wireless")
            ) {
                // Recycle the switches we did not return.
                for (other in switches) {
                    if (other !== sw) {
                        try { other.recycle() } catch (ignored: Throwable) {}
                    }
                }
                return sw
            }
        }
        val result = if (switches.size == 1) switches[0] else null
        if (result == null) {
            for (sw in switches) {
                try { sw.recycle() } catch (ignored: Throwable) {}
            }
        }
        return result
    }

    private fun collectNodesByClassName(
        node: AccessibilityNodeInfo?,
        out: MutableList<AccessibilityNodeInfo>,
        className: String,
        depth: Int = 0
    ) {
        if (node == null || depth > MAX_DEPTH) return
        val cls = try {
            node.className?.toString() ?: ""
        } catch (e: Throwable) { "" }
        if (cls.equals(className, ignoreCase = true)) out.add(node)
        try {
            for (i in 0 until node.childCount) {
                val child = try { node.getChild(i) } catch (e: Throwable) { null } ?: continue
                val before = out.size
                collectNodesByClassName(child, out, className, depth + 1)
                // Recycle the subtree only when nothing in it landed in the result set;
                // result nodes stay alive for the caller.
                if (out.size == before) {
                    try { child.recycle() } catch (ignored: Throwable) {}
                }
            }
        } catch (e: Throwable) {
            // node recycled mid-traversal; the next event will rescan
        }
    }

    private fun containsAnyText(root: AccessibilityNodeInfo?, texts: Set<String>): Boolean {
        if (root == null) return false
        val found = ArrayList<AccessibilityNodeInfo>()
        collectNodesByText(root, found, texts, 0)
        val result = found.isNotEmpty()
        // Only the boolean matters here; the matches themselves are never used again.
        for (node in found) {
            try { node.recycle() } catch (ignored: Throwable) {}
        }
        return result
    }

    /** Clears the active mode; call when pairing succeeded, failed deterministically or timed out. */
    private fun resetAutoPairing() {
        autoPairRequested = false
        autoPairClicked = false
    }

    /**
     * Clicks the "pair with pairing code" button on the wireless-debugging page. Matches the
     * button by localized text first, then falls back to any clickable node containing "pair"
     * / "配对" so ROM-localized strings are covered.
     */
    private fun findAndClickPairButton(root: AccessibilityNodeInfo?) {
        if (root == null || autoPairClicked) return
        val exactTexts = setOf(
            "使用配对码配对设备",
            "使用配对码",
            "配对码配对",
            "通过配对码配对设备",
            "Pair device with pairing code",
            "Pair device",
            "pairing code",
            "Pair with code"
        )
        val found = ArrayList<AccessibilityNodeInfo>()
        collectNodesByText(root, found, exactTexts, 0)
        for (node in found) {
            if (runCatching { node.isClickable }.getOrDefault(false)) {
                runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                autoPairClicked = true
                Log.i("AdbAccessibility", "AUTO_PAIRING clicked pairing button")
                for (n in found) {
                    try { n.recycle() } catch (ignored: Throwable) {}
                }
                return
            }
        }
        for (n in found) {
            try { n.recycle() } catch (ignored: Throwable) {}
        }
        // Fallback: walk again and click any clickable node whose text mentions pairing.
        // Deliberately narrow: "pair" alone would also match "Paired devices" (已配对设备)
        // on the same page and open the wrong sub-page.
        val fallback = ArrayList<AccessibilityNodeInfo>()
        collectNodesByText(root, fallback, setOf("Pair device", "pairing code", "配对码", "Pairing"), 0)
        for (node in fallback) {
            if (runCatching { node.isClickable }.getOrDefault(false)) {
                runCatching { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                autoPairClicked = true
                Log.i("AdbAccessibility", "AUTO_PAIRING clicked pairing button (fallback)")
                for (n in fallback) {
                    try { n.recycle() } catch (ignored: Throwable) {}
                }
                return
            }
        }
        for (n in fallback) {
            try { n.recycle() } catch (ignored: Throwable) {}
        }
    }

    private fun collectNodesByText(
        node: AccessibilityNodeInfo?,
        out: MutableList<AccessibilityNodeInfo>,
        texts: Set<String>,
        depth: Int
    ) {
        if (node == null || depth > MAX_DEPTH) return
        val text = try {
            node.text?.toString() ?: ""
        } catch (e: Throwable) {
            ""
        }
        if (text.isNotEmpty() && texts.any { text.contains(it, ignoreCase = true) }) {
            out.add(node)
        }
        try {
            for (i in 0 until node.childCount) {
                val child = try { node.getChild(i) } catch (e: Throwable) { null } ?: continue
                val before = out.size
                collectNodesByText(child, out, texts, depth + 1)
                // Recycle the subtree only when nothing in it landed in the result set;
                // result nodes stay alive for the caller.
                if (out.size == before) {
                    try { child.recycle() } catch (ignored: Throwable) {}
                }
            }
        } catch (e: Throwable) {
            // node recycled mid-traversal; the next event will rescan
        }
    }

    /** Deep-enough cap for the recursive scan; guards against pathological UI trees. */
    private val MAX_DEPTH = 20

    /**
     * One IP:port candidate found in the window tree.
     *
     * [priority] 2 = the pairing dialog's own endpoint (either labelled "Port" by Samsung,
     * or printed right below the six-digit code); 0 = a plain address, typically the
     * wireless-debugging page's own `IP address and port` row.
     */
    private data class PortCandidate(val port: Int, val priority: Int)

    /**
     * Collects every IP:port in the tree instead of stopping at the first one: the pairing
     * dialog may share its window with the page that opened it, and the page's own address
     * comes first in tree order.
     *
     * [lastText] carries the most recent non-empty text seen in document order, used to tell
     * "address printed under the pairing code" apart from "address on the settings page".
     */
    private fun findPortInNode(
        node: android.view.accessibility.AccessibilityNodeInfo?,
        depth: Int = 0,
        lastText: Array<String?> = arrayOfNulls(1),
        out: MutableList<PortCandidate> = ArrayList()
    ) {
        if (node == null || depth > MAX_DEPTH) return
        val text = try {
            node.text?.toString() ?: ""
        } catch (e: Throwable) {
            "" // node may be recycled by the framework mid-scan; skip it
        }
        if (text.isNotEmpty()) {
            val preceding = lastText[0]
            val followsCode = preceding != null && passwordRegex.matches(preceding)
            ipPortRegex.find(text)?.groupValues?.get(1)?.toIntOrNull()?.let {
                out.add(PortCandidate(it, if (followsCode) 2 else 0))
            }
            // Samsung specific: sometimes the port is in a different view or has specific labels
            if (text.contains("Port", ignoreCase = true)) {
                fiveDigitRegex.find(text)?.value?.toIntOrNull()?.let {
                    out.add(PortCandidate(it, 2))
                }
            }
            lastText[0] = text
        }
        try {
            for (i in 0 until node.childCount) {
                val child = try { node.getChild(i) } catch (e: Throwable) { null } ?: continue
                try {
                    findPortInNode(child, depth + 1, lastText, out)
                } finally {
                    // Recycle no matter how the recursion exits; this function never hands
                    // nodes to callers.
                    try { child.recycle() } catch (ignored: Throwable) {}
                }
            }
        } catch (e: Throwable) {
            // node recycled mid-traversal; the next event will rescan
        }
    }

    private fun findPasswordInNode(node: android.view.accessibility.AccessibilityNodeInfo?, depth: Int = 0) {
        if (node == null || depth > MAX_DEPTH) return
        if (password != null) return
        val text = try {
            node.text?.toString() ?: ""
        } catch (e: Throwable) {
            ""
        }
        if (text.isNotEmpty()) {
            passwordRegex.find(text)?.value?.let {
                password = it
                Log.i("AdbAccessibility", "PASSWORD found=" + it + " text=[" + text + "] win=" + candidateWindowId)
                Timber.tag("AdbAccessibility").i("Pairing password found: %s (window %d)", it, candidateWindowId)
                Sentry.addBreadcrumb(
                    Breadcrumb("Pairing password found").apply {
                        category = "adb.pairing"
                    }
                )
                scheduleTimeoutIfNeeded()
                return
            }
        }
        try {
            for (i in 0 until node.childCount) {
                val child = try { node.getChild(i) } catch (e: Throwable) { null } ?: continue
                try {
                    findPasswordInNode(child, depth + 1)
                } finally {
                    // Recycle no matter how the recursion exits (including the early
                    // "password found" return); this function never hands nodes to callers.
                    try { child.recycle() } catch (ignored: Throwable) {}
                }
            }
        } catch (e: Throwable) {
            // node recycled mid-traversal; the next event will rescan
        }
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        serviceScope.cancel()
        return super.onUnbind(intent)
    }
}
