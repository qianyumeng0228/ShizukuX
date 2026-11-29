package af.shizuku.manager.worker

import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationCompat
import androidx.annotation.RequiresApi
import androidx.lifecycle.asFlow
import androidx.work.*
import java.io.EOFException
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import af.shizuku.manager.MainActivity
import af.shizuku.manager.R
import af.shizuku.manager.ShizukuSettings
import af.shizuku.manager.adb.AdbArm
import af.shizuku.manager.adb.AdbClient
import af.shizuku.manager.adb.AdbKey
import af.shizuku.manager.adb.AdbMdns
import af.shizuku.manager.adb.AdbPortProber
import af.shizuku.manager.adb.PreferenceAdbKeyStore
import af.shizuku.manager.database.ActivityLogManager
import af.shizuku.manager.adb.AdbStarter
import af.shizuku.manager.receiver.ShizukuReceiverStarter
import af.shizuku.manager.receiver.ShizukuReceiverStarter.WorkerState
import af.shizuku.manager.receiver.ShizukuReceiverStarter.updateNotification
import af.shizuku.manager.settings.BugReportDialogActivity
import af.shizuku.manager.starter.Starter
import af.shizuku.manager.utils.DebugSwitchState
import af.shizuku.manager.utils.EnvironmentUtils
import af.shizuku.manager.utils.ShizukuStateMachine
import rikka.shizuku.Shizuku
import timber.log.Timber

class AdbStartWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    /**
     * Only reached on Android 11 and below, where WorkManager runs expedited work in a foreground
     * service: without this, `setExpedited` throws before `doWork` ever gets a chance. The
     * notification is the same one the worker shows itself, so an expedited start looks exactly
     * like an ordinary one.
     */
    override suspend fun getForegroundInfo(): ForegroundInfo = buildForegroundInfo()

    private fun buildForegroundInfo(): ForegroundInfo {
        val notification = ShizukuReceiverStarter.buildNotification(applicationContext, null)
        // Android 14+ rejects a foreground service whose type the manifest does not declare.
        // WorkManager's SystemForegroundService is declared as shortService in ours, and the
        // worker's own setForegroundAsync calls use the same type -- both must agree.
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ForegroundInfo(
                ShizukuReceiverStarter.NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
            )
        } else {
            ForegroundInfo(ShizukuReceiverStarter.NOTIFICATION_ID, notification)
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override suspend fun doWork(): Result {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return Result.failure()
        }
        // Says which queue this attempt came from. A release build has no Timber, so this is the
        // only place a "did my tap actually expedite the start" question can be answered from.
        android.util.Log.i(
            "ShizukuX/AdbStartWorker",
            "doWork begin: attempt=$runAttemptCount immediate=${inputData.getBoolean(KEY_IMMEDIATE, false)}"
        )
        try {
            // Last line of defence: this worker is enqueued by the tile, the starter and the boot
            // path, and a request queued before the user stopped the server must not survive that
            // stop. WorkManager may replay it on the next cold start, which is exactly how a
            // deliberately stopped server used to come back as an ADB instance with an empty
            // grant list. A deliberate start writes STARTING first and clears the tombstone.
            if (ShizukuSettings.isUserStoppedIntent()) {
                Timber.tag("AdbStartWorker")
                    .i("Auto start skipped: the user stopped the service deliberately")
                val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(ShizukuReceiverStarter.NOTIFICATION_ID)
                return Result.success()
            }

            updateNotification(
                applicationContext,
                WorkerState.RUNNING
            )

            val cr = applicationContext.contentResolver

            // Arming routes through the AdbArm choke point: WRITE_SECURE_SETTINGS when
            // held, otherwise Device Owner (dhizuku) fallback for the allowlisted keys.
            AdbArm.armUsbDebuggingSuspend(applicationContext)

            val tcpPort = EnvironmentUtils.getAdbTcpPort()
            if (tcpPort > 0 && !ShizukuSettings.getTcpMode()) {
                AdbStarter.stopTcp(applicationContext, tcpPort)
            }

            val savedPort = ShizukuSettings.getLastPort()
            val isWifiOk = !EnvironmentUtils.isWifiRequired() || ShizukuSettings.isForceStartWadbEnabled()

            // force_start_wadb fast-path (upstream 97a33728): when force_start_wadb is enabled
            // and no port is known from the system or prefs, probe the default ADB TCP port
            // directly before falling through to mDNS. Handles Vivo/FunTouchOS / corporate Wi-Fi
            // that block mDNS multicast but where adbd already listens via persist.adb.tcp.port.
            if (ShizukuSettings.isForceStartWadbEnabled() && tcpPort <= 0 && savedPort <= 0) {
                val probePort = ShizukuSettings.getTcpPort().takeIf { it in 1..65535 } ?: 5555
                if (AdbPortProber.isPortOpen(probePort, 400)) {
                    AdbStarter.startAdb(applicationContext, probePort)
                    Starter.waitForBinder()
                    ActivityLogManager.log("Shizuku", applicationContext.packageName,
                        "Service started via force_start_wadb TCP probe on port $probePort")
                    val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.cancel(ShizukuReceiverStarter.NOTIFICATION_ID)
                    return Result.success()
                }
            }

            // Fast path (upstream getLiveAdbTcpPort equivalent): probe 5555 → last
            // port → configured TCP port on loopback and reuse a live one without
            // mDNS. A configured TCP port alone does NOT imply it is live — after a
            // reboot 5555 exists only once the service has rebound adbd to it — so a
            // stale port falls through to mDNS discovery below.
            val livePort = if (isWifiOk) AdbPortProber.findActiveLoopbackPort() else -1
            // Fast-path 的 Socket 连通性探测（150ms）不验证 AUTH：「设备内 ADB over TCP」
            // （on_device_adb_tcp）残留的明文 TCP 5555 端口可被抢先命中——明文 AUTH 需要
            // adb_keys 白名单授权（无线调试配对 key 不通用），startAdb 必然失败。这里先做
            // 一次真实 AUTH 连接验证；失败即清理残留（恢复无线调试），让下方分支落空自然
            // 走到 mDNS 发现 TLS 配对端口。
            val usableLivePort = if (livePort > 0 && !isAuthUsable(livePort)) {
                Timber.tag("AdbStartWorker").w("loopback port $livePort open but AUTH failed (on_device_adb_tcp residue?); clearing and rediscovering")
                if (EnvironmentUtils.getAdbTcpPort() in 1..65535) {
                    withContext(Dispatchers.IO) {
                        runCatching { af.shizuku.manager.service.AdbProxyService.disableAdbTcp() }
                    }
                    delay(1500) // let adbd re-register its TLS service before mDNS
                }
                -1
            } else livePort
            val port = when {
                usableLivePort > 0 -> usableLivePort
                EnvironmentUtils.getAdbTcpPort() > 0 && isWifiOk -> EnvironmentUtils.getAdbTcpPort()
                savedPort > 0 && isWifiOk && runAttemptCount == 0 -> savedPort
                else -> callbackFlow {
                val adbMdns = AdbMdns(applicationContext, AdbMdns.TLS_CONNECT) { p ->
                    if (p > 0) trySend(p)
                }

                var timeoutJob: Job? = null
                var unlockReceiver: BroadcastReceiver? = null

                fun startDiscoveryWithTimeout() {
                    adbMdns.start()
                    timeoutJob?.cancel()
                    timeoutJob = launch {
                        delay(15_000)
                        close(TimeoutException("Timed out during mDNS port discovery"))
                    }
                }

                // 只在调用方确认「当前锁屏」后进入：锁屏期间的 OFF 通常是系统省电策略所为，
                // 并非用户拒绝授权，所以等解锁后重新 arm 继续发现，而不是把这次启动判死。
                fun awaitUnlockAndRearm() {
                    setForegroundAsync(buildForegroundInfo())

                    val filter = IntentFilter(Intent.ACTION_USER_PRESENT)
                    unlockReceiver = object : BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: Intent) {
                            if (intent.action == Intent.ACTION_USER_PRESENT) {
                                context.unregisterReceiver(this)
                                unlockReceiver = null
                                // Receiver callbacks are main-thread: the server route shells out.
                                CoroutineScope(Dispatchers.IO).launch {
                                    AdbArm.armWifiEnabledSuspend(context)
                                }
                            }
                        }
                    }
                    ContextCompat.registerReceiver(
                        applicationContext,
                        unlockReceiver,
                        filter,
                        ContextCompat.RECEIVER_NOT_EXPORTED
                    )
                    timeoutJob?.cancel()
                    adbMdns.stop()
                }

                val observer = object : ContentObserver(null) {
                    override fun onChange(selfChange: Boolean) {
                        when (EnvironmentUtils.wirelessDebuggingState(applicationContext)) {
                            // 用户（或系统省电策略）关掉了无线调试。锁屏时这多半是省电行为，
                            // 不是用户拒绝授权：等解锁后重新 arm 再继续发现；其余情况直接判死。
                            // 旧逻辑这里转去 handleAuth()，会把 15s 超时和 mDNS 一起取消，
                            // 让 Worker 一直挂着直到被系统回收——表现为「点了启动什么都没发生」。
                            DebugSwitchState.OFF ->
                                if ((applicationContext.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked) {
                                    awaitUnlockAndRearm()
                                } else {
                                    close(SecurityException("Network is not authorized for wireless debugging"))
                                }
                            DebugSwitchState.ON -> startDiscoveryWithTimeout()
                            // Android 17 QPR3 hides the setting, so a zero read is no longer
                            // the framework refusing it. Keep looking for a port instead of
                            // failing a start the user may well have enabled; the discovery
                            // timeout still reports the missing switch if nothing shows up.
                            DebugSwitchState.UNKNOWN -> startDiscoveryWithTimeout()
                        }
                    }
                }

                AdbArm.armWifiEnabledSuspend(applicationContext)
                cr.registerContentObserver(Settings.Global.getUriFor("adb_wifi_enabled"), false, observer)
                startDiscoveryWithTimeout()

                awaitClose {
                    adbMdns.stop()
                    timeoutJob?.cancel()
                    cr.unregisterContentObserver(observer)
                    unlockReceiver?.let { applicationContext.unregisterReceiver(it) }
                }
            }.first()
            }

            AdbStarter.startAdb(applicationContext, port)
            Starter.waitForBinder()
            // Some ROMs (HyperOS) clear adb_wifi_enabled when legacy TCP mode
            // activates; re-arm it through the server shell after the binder is up.
            reassertWifiFlagIfEnabled()
            ActivityLogManager.log("Shizuku", applicationContext.packageName, "Service started via background ADB worker on port $port")

            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(ShizukuReceiverStarter.NOTIFICATION_ID)

            return Result.success()
        } catch (e: CancellationException) {
            val state = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                WorkerState.AWAITING_RETRY
            } else {
                when (stopReason) {
                    WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY -> WorkerState.AWAITING_WIFI
                    WorkInfo.STOP_REASON_CANCELLED_BY_APP -> WorkerState.STOPPED
                    else -> WorkerState.AWAITING_RETRY
                }
            }
            updateNotification(applicationContext, state)

            throw e
        } catch (e: Exception) {
            // The worker's failure reason used to live only in a Timber line, which release
            // builds never print (DebugTree is planted under BuildConfig.DEBUG only), so the
            // activity log showed a service that simply never came up with no explanation.
            // Record it where the user can actually see it.
            ActivityLogManager.log(
                "Shizuku",
                applicationContext.packageName,
                "ADB worker failed: ${e.javaClass.simpleName}: ${e.message}"
            )
            // The activity log page is how a user reads this back, but it is a screen inside the
            // app: nobody can ask the phone for it over adb. Upstream's Diag writes to logcat for
            // exactly that reason, so write there too -- this is the only copy a release build
            // leaves anywhere reachable from outside the app.
            android.util.Log.w(
                "ShizukuX/AdbStartWorker",
                "start failed: ${e.javaClass.simpleName}: ${e.message}",
                e
            )
            val ignored = listOf(
                EOFException::class,
                SecurityException::class,
                TimeoutException::class,
                java.net.ConnectException::class,
                java.net.SocketException::class,
                java.net.SocketTimeoutException::class
            )
            // Only show error notification if it's not a common transient error,
            // or if we've already tried several times and it's still failing.
            if (ignored.none { it.isInstance(e) } || runAttemptCount >= 5) {
                if (e !is SecurityException && e !is TimeoutException) {
                    showErrorNotification(applicationContext, e)
                }
            }

            if (ShizukuStateMachine.update() == ShizukuStateMachine.State.RUNNING) {
                return Result.success()
            } else {
                // The attempt produced no live binder. STARTING is sticky in update(), and this
                // catch used to leave the state there - but WatchdogService only acts on CRASHED,
                // so a failed automatic start meant no self-healing until something else moved the
                // state. Settle it as a crash (markStartFailed, never STOPPED: that is the user-stop
                // tombstone and a state the watchdog ignores) so the watchdog's own backoff keeps
                // retrying alongside WorkManager's retry; whichever brings the server up conflicts
                // with nothing, since a live binder flips the state to RUNNING.
                ShizukuStateMachine.markStartFailed()
                // After repeated mDNS timeouts, suggest TCP Mode — the device may be
                // blocking multicast (common on Vivo/FunTouchOS and some corporate Wi-Fi).
                if (e is TimeoutException && runAttemptCount >= 2) {
                    showMdnsBlockedSuggestion(applicationContext)
                }
                val retryState = if (e is TimeoutException) WorkerState.AWAITING_DISCOVERY else WorkerState.AWAITING_RETRY
                updateNotification(applicationContext, retryState)
                return Result.retry()
            }
        }
    }

    /**
     * Real AUTH-capable connection check on a candidate port. TCP connectivity alone
     * (AdbPortProber) does not imply the ADB key is accepted: a legacy plaintext TCP
     * port (on_device_adb_tcp residue) requires the key to be in adb_keys, while a
     * wireless-debugging TLS port requires a valid pairing. Either success counts.
     * Bounded by withTimeoutOrNull: since a8dda0f7 the key-offer path holds the
     * socket open for up to 5 minutes waiting for an "Allow USB debugging?" dialog, which
     * is not what this fast AUTH probe wants — a loopback probe that hits a key-offer
     * must fail fast and fall through to mDNS discovery, not park the worker for 5 min.
     */
    private suspend fun isAuthUsable(port: Int): Boolean = withContext(Dispatchers.IO) {
        try {
            withTimeoutOrNull(10_000) {
                val key = AdbKey(PreferenceAdbKeyStore(ShizukuSettings.getPreferences()), "shizukux")
                AdbClient("127.0.0.1", port, key).use { it.connect() }
            } != null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Opt-in hammer for hostile ROMs (HyperOS): some ROMs clear adb_wifi_enabled
     * when legacy TCP mode activates — a write before the bind lands in the wiped
     * window. Runs AFTER the binder is up. Shells out through the Shizuku service
     * (shell UID), NOT the app ContentResolver — the app UID typically lacks
     * WRITE_SECURE_SETTINGS. Reads first and NEVER writes 0: a manufactured
     * disable event mid-connection makes hostile ROMs tear down the live socket.
     */
    private suspend fun reassertWifiFlagIfEnabled() {
        withContext(Dispatchers.IO) {
            try {
                if (!Shizuku.pingBinder()) return@withContext
                // Let the ROM's post-bind wipe land before touching the flag.
                delay(3_000)
                if (!Shizuku.pingBinder()) return@withContext

                // Read first: if the flag is already armed there is nothing to do —
                // and, vitally, nothing to disturb. A live wireless-debugging session
                // must never see a synthetic 0. A redacted read (Android 17) cannot
                // prove the flag is armed, so it re-arms rather than skipping.
                if (EnvironmentUtils.wirelessDebuggingState(applicationContext) == DebugSwitchState.ON) {
                    Timber.tag("AdbStartWorker").d("adb_wifi_enabled already 1, no-op")
                    return@withContext
                }

                val process = Shizuku.newProcess(
                    arrayOf("sh", "-c", "settings put global adb_wifi_enabled 1 >/dev/null 2>&1"),
                    null,
                    null
                ) ?: return@withContext
                val exitCode = withTimeout(5_000) {
                    runInterruptible { process.waitFor() }
                }
                Timber.tag("AdbStartWorker").i("wifi flag re-arm exit=$exitCode")
            } catch (e: Exception) {
                Timber.tag("AdbStartWorker").w(e, "wifi re-assert failed")
            }
        }
    }

    private fun showMdnsBlockedSuggestion(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, context.getString(R.string.wadb_notification_title),
                    NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(context, 20, openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_icon)
            .setContentTitle(context.getString(R.string.wadb_mdns_blocked_title))
            .setContentText(context.getString(R.string.wadb_mdns_blocked_text))
            .setStyle(NotificationCompat.BigTextStyle()
                .bigText(context.getString(R.string.wadb_mdns_blocked_text)))
            .setContentIntent(pi)
            .addAction(0, context.getString(R.string.wadb_mdns_switch_tcp_action), pi)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIFICATION_ID_MDNS_BLOCKED, notification)
    }

    private fun showErrorNotification(context: Context, e: Exception) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.wadb_notification_title),
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }

        val nb = NotificationCompat.Builder(context, CHANNEL_ID)

        val msgNotif = "$e. ${context.getString(R.string.wadb_error_notify_dev)}"

        val intent = Intent(context, BugReportDialogActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        val pendingIntent = PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = nb
            .setSmallIcon(R.drawable.ic_notification_icon)
            .setContentTitle(context.getString(R.string.wadb_error_title))
            .setContentText(msgNotif)
            .setContentIntent(pendingIntent)
            .setSilent(true)
            .setStyle(NotificationCompat.BigTextStyle().bigText(msgNotif))
            .build()

        nm.notify(NOTIFICATION_ID, notification)
    }

    companion object {
        /**
         * Queue a start.
         *
         * [immediate] marks a start somebody is waiting on right now: the tile, the notification's
         * retry action, the authenticated START broadcast, the settings page. Those are expedited,
         * because ordinary one-time work waits for JobScheduler's next batch and on a dozing device
         * that can be minutes — the difference between "tap and it starts" and "tap and nothing
         * happens". Boot sync and the watchdog stay ordinary: they run unattended and must not burn
         * the expedited quota.
         *
         * Out of quota the request still runs, just as ordinary work.
         */
        fun enqueue(context: Context, immediate: Boolean = false) {
            // WorkManager uses credential-encrypted storage which is unavailable during direct boot.
            // Skip enqueueing until the user has unlocked their device.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val um = context.getSystemService(android.os.UserManager::class.java)
                if (um != null && !um.isUserUnlocked) return
            }

            val cb = Constraints.Builder()
            if (EnvironmentUtils.isWifiRequired() && !ShizukuSettings.isForceStartWadbEnabled())
                cb.setRequiredNetworkType(NetworkType.UNMETERED)
            val constraints = cb.build()

            val requestBuilder = OneTimeWorkRequestBuilder<AdbStartWorker>()
                .setConstraints(constraints)
                .setInputData(workDataOf(KEY_IMMEDIATE to immediate))
            if (immediate) {
                requestBuilder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                android.util.Log.i(
                    "ShizukuX/AdbStartWorker",
                    "start queued as expedited work"
                )
            } else {
                android.util.Log.i(
                    "ShizukuX/AdbStartWorker",
                    "start queued as ordinary work"
                )
            }
            val request = requestBuilder.build()

            // Use KEEP while a key offer is waiting for a dialog response — REPLACE would cancel
            // the current connection and create another "Allow USB debugging?" dialog.
            val policy = if (af.shizuku.manager.adb.AdbStarter.keyOfferInFlight) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE
            WorkManager.getInstance(context).enqueueUniqueWork(
                "adb_start_worker",
                policy,
                request
            )
        }
        const val CHANNEL_ID = "AdbStartWorker"
        const val NOTIFICATION_ID = 1448

        /** Carried into the worker so a log line can say which queue the attempt came from. */
        const val KEY_IMMEDIATE = "immediate"
        private const val NOTIFICATION_ID_MDNS_BLOCKED = 1449
    }
}
