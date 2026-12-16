package af.shizuku.manager.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import timber.log.Timber
import af.shizuku.manager.module.AxeronPluginManager
import java.util.concurrent.TimeUnit

/**
 * Runs the Axeron boot lifecycle once the ShizukuX server is up after a reboot: settle markers,
 * `post-fs-data.sh`, `system.prop`, enabled services and xbin links.
 *
 * A manifest receiver cannot block on `su`, and the service can take half a minute to appear, so
 * the work is queued with an initial delay and retried while the binder is still missing. This is
 * the app-based equivalent of AxManager's Igniter; it runs after BOOT_COMPLETED, not during the
 * real post-fs-data window (that would require a root daemon).
 */
class AxeronBootWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!Shizuku.pingBinder()) {
            if (runAttemptCount >= MAX_BINDER_ATTEMPTS) {
                Timber.tag(TAG).i("Shizuku binder still down after %d attempts; giving up", runAttemptCount)
                return Result.success()
            }
            Timber.tag(TAG).i("Shizuku binder not ready (attempt %d); retry", runAttemptCount)
            return Result.retry()
        }
        return withContext(Dispatchers.IO) {
            runCatching { AxeronPluginManager.bootLifecycle(applicationContext) }
                .fold(
                    onSuccess = { report ->
                        Timber.tag(TAG).i(
                            "boot lifecycle: fs=%s props=%s services=%s removed=%s updates=%s links=%d failures=%s",
                            report.postFsData,
                            report.systemProps,
                            report.startedServices,
                            report.removedPlugins,
                            report.settledUpdates,
                            report.xbinLinks,
                            report.failures
                        )
                        Result.success()
                    },
                    onFailure = {
                        Timber.tag(TAG).w(it, "Axeron boot lifecycle failed")
                        if (runAttemptCount >= MAX_RUN_ATTEMPTS) Result.success() else Result.retry()
                    }
                )
        }
    }

    companion object {
        private const val TAG = "AxeronBootWorker"
        private const val WORK_NAME = "axeron-boot-lifecycle"
        private const val MAX_BINDER_ATTEMPTS = 10
        private const val MAX_RUN_ATTEMPTS = 5

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<AxeronBootWorker>()
                .setInitialDelay(20, TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
