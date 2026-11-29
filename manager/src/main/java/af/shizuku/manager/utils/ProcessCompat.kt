package af.shizuku.manager.utils

import android.os.Build
import android.os.SystemClock
import java.util.concurrent.TimeUnit

/**
 * [Process.waitFor] with a timeout, [Process.isAlive] and [Process.destroyForcibly] were all
 * added in API 26. The manager supports API 24/25, where calling them directly throws
 * [NoSuchMethodError] instead of returning a value. Every process wait in the app goes through
 * this helper so older devices keep working.
 */
object ProcessCompat {

    fun waitFor(process: Process, timeout: Long, unit: TimeUnit): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return process.waitFor(timeout, unit)
        }
        val deadline = SystemClock.uptimeMillis() + unit.toMillis(timeout)
        while (SystemClock.uptimeMillis() < deadline) {
            try {
                process.exitValue()
                return true
            } catch (_: IllegalThreadStateException) {
                // Still running.
            }
            try {
                Thread.sleep(25)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return false
    }

    fun isAlive(process: Process): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            process.isAlive
        } else {
            try {
                process.exitValue()
                false
            } catch (_: IllegalThreadStateException) {
                true
            }
        }

    fun destroy(process: Process) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            process.destroyForcibly()
        } else {
            process.destroy()
        }
    }
}
