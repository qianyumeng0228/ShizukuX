package af.shizuku.manager.service

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import af.shizuku.manager.MainActivity
import af.shizuku.manager.R
import af.shizuku.manager.devicecontrol.refuseWhileLocked
import af.shizuku.manager.utils.ShizukuStateMachine

import androidx.work.WorkManager

class ShizukuTileService : TileService() {

    private val stateListener: (ShizukuStateMachine.State) -> Unit = {
        updateTile()
    }

    override fun onStartListening() {
        super.onStartListening()
        ShizukuStateMachine.addListener(stateListener)
    }

    override fun onStopListening() {
        super.onStopListening()
        ShizukuStateMachine.removeListener(stateListener)
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        val state = ShizukuStateMachine.get()
        val isRunning = state == ShizukuStateMachine.State.RUNNING
        val isStarting = state == ShizukuStateMachine.State.STARTING

        tile.state = when {
            isRunning -> Tile.STATE_ACTIVE
            isStarting -> Tile.STATE_UNAVAILABLE
            else -> Tile.STATE_INACTIVE
        }
        tile.label = when {
            isRunning -> getString(R.string.quick_settings_tile_label_active)
            isStarting -> getString(R.string.quick_settings_tile_label_starting)
            else -> getString(R.string.quick_settings_tile_label_off)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                isRunning -> getString(R.string.quick_settings_tile_subtitle_running)
                isStarting -> getString(R.string.quick_settings_tile_subtitle_wait)
                else -> getString(R.string.quick_settings_tile_subtitle_tap_to_start)
            }
        }
        tile.updateTile()
    }

    override fun onClick() {
        // Starting or stopping the server from the lock screen would hand the phone's holder
        // the service and its grant list. Refuse while the keyguard is up (opt-in setting).
        if (refuseWhileLocked()) return
        val state = ShizukuStateMachine.get()
        val isRunning = state == ShizukuStateMachine.State.RUNNING
        val isStarting = state == ShizukuStateMachine.State.STARTING

        try {
            if (isRunning || isStarting) {
                // Stop Shizuku / cancel WADB worker
                ShizukuStateMachine.markUserStopped()
                updateTile()

                // Cancel worker
                WorkManager.getInstance(this).cancelUniqueWork("adb_start_worker")

                // Stop server if running (kill the server process too, not just this client's
                // binder — otherwise the next binder reconnection restores permission within
                // seconds, which defeats stopping it to debug other apps)
                af.shizuku.manager.receiver.ShizukuReceiverStarter.killServerProcess()
                kotlin.runCatching { rikka.shizuku.Shizuku.exit() }

                ShizukuStateMachine.set(ShizukuStateMachine.State.STOPPED)
                updateTile()
            } else {
                // Optimistically flip to STARTING so the tile doesn't feel dead while we probe
                // root. Shell.isAppGrantedRoot() can spawn a cold su process (1-5s); running it
                // on the QSTile main thread would ANR the shade.
                ShizukuStateMachine.set(ShizukuStateMachine.State.STARTING)
                updateTile()
                kotlin.concurrent.thread(name="shizuku-tile-root-probe") {
                    val hasRoot = runCatching { com.topjohnwu.superuser.Shell.isAppGrantedRoot() == true }.getOrDefault(false)
                    if (hasRoot) {
                        com.topjohnwu.superuser.Shell.cmd(af.shizuku.manager.starter.Starter.internalCommand)
                            .submit {
                                ShizukuStateMachine.update()
                                updateTile()
                            }
                    } else {
                        // Tapping the tile: the user is watching, so do not let the start wait
                        // for JobScheduler's next batch.
                        af.shizuku.manager.worker.AdbStartWorker.enqueue(
                            this@ShizukuTileService,
                            immediate = true
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Toast.makeText(
                this,
                getString(R.string.service_state_update_failed, e.localizedMessage ?: e.javaClass.simpleName),
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}
