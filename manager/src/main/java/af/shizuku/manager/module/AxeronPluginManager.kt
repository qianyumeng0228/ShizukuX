package af.shizuku.manager.module

import android.content.Context
import android.os.Build
import android.util.Base64
import af.shizuku.manager.tools.PrivilegedShell
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import rikka.shizuku.Shizuku
import timber.log.Timber
import java.io.File
import java.util.Locale

/**
 * Reads, manages and executes Axeron plugins without depending on AxManager's server.
 *
 * Axeron keeps its plugins in a directory owned by whichever uid runs its server:
 * `/data/adb/axeron/plugins` in root mode, or
 * `/data/user_de/0/com.android.shell/axeron/plugins` in ADB mode. ShizukuX can read neither
 * directly (its app uid is not the server uid), so every operation goes through the privileged
 * shell that ShizukuX already owns. The scan emits one `AXP|...` line per plugin and carries the
 * `module.prop` payload base64-encoded, so a description containing spaces or newlines cannot
 * break parsing.
 */
object AxeronPluginManager {

    private const val TAG = "AxeronPluginManager"

    private const val ROOT_BASE = "/data/adb/axeron"
    private const val SHELL_BASE = "/data/user_de/0/com.android.shell/axeron"

    /** AxManager 3.0.0's Axeron API version code; scripts gate features on it. */
    private const val AXERON_API_VERSION = 30000L

    /** Directory names are used in shell commands; accept only the characters AxManager allows. */
    private val SAFE_DIR_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")

    /** ABIs with a BusyBox/resetprop asset; AxManager ships the same three. */
    private val TOOL_ABIS = setOf("arm64-v8a", "armeabi-v7a", "x86_64")

    /** `/proc/<pid>/environ:AXERON_PLUGIN=<dir>` as printed by the service scan. */
    private val MARK_LINE = Regex("/proc/(\\d+)/environ:AXERON_PLUGIN=([A-Za-z0-9._-]+)")
    private val DIR_LINE = Regex("/proc/(\\d+)/environ:AXERONDIR=(\\S+)")

    /** How long a service gets to exit on SIGTERM before what is left is SIGKILLed. */
    private const val STOP_GRACE_MS = 3_000L

    /** Lines of `service.sh` output returned when starting, stopping or opening the log. */
    private const val SERVICE_LOG_LINES = 200

    /** WebUI copy limits: a plugin page is a small local UI, not a media bundle. */
    private const val WEBUI_MAX_FILES = 200
    private const val WEBUI_MAX_BYTES = 50L * 1024L * 1024L
    private const val WEBUI_MAX_FILE_CHARS = 12 * 1024 * 1024

    /**
     * Two WebUI activities for the same plugin share one cache directory; serialising preparation
     * keeps one instance from deleting the tree while the other is writing it.
     */
    private val webUiMutex = Mutex()

    data class Root(val base: String, val storage: AxeronStorage) {
        val plugins: String get() = "$base/plugins"
        val updates: String get() = "$base/plugins_update"
    }

    val roots: List<Root> = listOf(
        Root(ROOT_BASE, AxeronStorage.ROOT),
        Root(SHELL_BASE, AxeronStorage.SHELL)
    )

    /**
     * The two Axeron worlds can hold plugins with the same directory name, so a running process
     * is keyed by both its `AXERONDIR` and the marker, never by the marker alone.
     */
    data class ServiceKey(val base: String, val dirName: String)

    data class ServiceStatus(
        val pids: List<Int>,
        val logPath: String,
        val alreadyRunning: Boolean = false,
        val exitedImmediately: Boolean = false,
        val logTail: String = ""
    ) {
        val running: Boolean get() = pids.isNotEmpty()
    }

    data class ServiceStop(
        val stoppedPids: List<Int>,
        val remainingPids: List<Int>,
        val forced: Boolean
    )

    /** Output of one plugin lifecycle script (post-fs-data.sh, uninstall.sh). */
    data class PluginScriptResult(
        val script: String,
        val exitCode: Int,
        val output: String,
        val logPath: String,
        val timedOut: Boolean = false
    ) {
        val ok: Boolean get() = !timedOut && exitCode == 0
    }

    data class UninstallResult(
        val name: String,
        val uninstall: PluginScriptResult?,
        val deleted: Boolean
    )

    data class BootReport(
        val postFsData: List<String> = emptyList(),
        val systemProps: List<String> = emptyList(),
        val startedServices: List<String> = emptyList(),
        val failures: List<String> = emptyList(),
        val xbinLinks: Int = 0,
        val removedPlugins: List<String> = emptyList(),
        val settledUpdates: List<String> = emptyList()
    )

    data class ToolingReport(
        val abi: String,
        val busybox: Boolean,
        val resetprop: Boolean,
        val appletLinks: Int
    )

    private data class ProcStat(val pid: Int, val ppid: Int, val pgrp: Int, val session: Int)

    /** Root mode writes under /data/adb, ADB mode under the shell's device-protected data. */
    fun preferredRoot(): Root {
        val uid = runCatching { Shizuku.getUid() }.getOrDefault(2000)
        return if (uid == 0) roots.first() else roots.last()
    }

    suspend fun listPlugins(): AxeronScanResult {
        check(Shizuku.pingBinder()) { "Shizuku service is not running" }
        val result = PrivilegedShell.run(
            listOf("sh", "-c", LIST_SCRIPT),
            timeoutMs = 30_000
        )
        Timber.tag(TAG).d(
            "scan exit=%d ok=%s lines=%d stderr=%s",
            result.exitCode,
            result.ok,
            result.stdout.lineSequence().count(),
            result.stderr.take(200)
        )
        if (!result.ok) error(result.errorText)

        var skipped = 0
        val plugins = ArrayList<AxeronPlugin>()
        result.stdout.lineSequence().forEach { line ->
            if (!line.startsWith("AXP|")) return@forEach
            val fields = line.split('|', limit = 13)
            if (fields.size != 13) {
                skipped++
                return@forEach
            }
            val rootPath = fields[1]
            val dirName = fields[2]
            if (!SAFE_DIR_NAME.matches(dirName)) {
                skipped++
                return@forEach
            }
            val storage = when {
                rootPath.startsWith(ROOT_BASE) -> AxeronStorage.ROOT
                rootPath.startsWith(SHELL_BASE) -> AxeronStorage.SHELL
                else -> {
                    skipped++
                    return@forEach
                }
            }
            val rawProp = runCatching {
                String(Base64.decode(fields[11], Base64.NO_WRAP), Charsets.UTF_8)
            }.getOrNull()
            if (rawProp.isNullOrBlank()) {
                skipped++
                return@forEach
            }
            val props = ModuleProp.parse(rawProp)
            val id = props["id"]?.takeIf { ModuleProp.isValidModuleId(it) } ?: dirName
            val flags = fields[10].toIntOrNull() ?: 0
            val scripts = fields[12].toIntOrNull() ?: 0
            plugins += AxeronPlugin(
                id = id,
                dirName = dirName,
                name = props["name"]?.takeIf { it.isNotBlank() } ?: id,
                version = props["version"]?.takeIf { it.isNotBlank() },
                versionCode = props["versionCode"]?.toLongOrNull(),
                author = props["author"]?.takeIf { it.isNotBlank() },
                description = props["description"]?.takeIf { it.isNotBlank() },
                storage = storage,
                rootPath = rootPath,
                enabled = fields[3] == "1",
                pendingRemove = fields[4] == "1",
                hasAction = fields[5] == "1",
                hasService = fields[6] == "1",
                hasWebUi = fields[7] == "1",
                sizeBytes = (fields[8].toLongOrNull() ?: 0L) * 1024L,
                updatePending = fields[9] == "1",
                updateInstall = flags and 1 != 0,
                updateRemove = flags and 2 != 0,
                updateEnable = flags and 4 != 0,
                updateDisable = flags and 8 != 0,
                hasPostFsData = scripts and 1 != 0,
                hasSystemProp = scripts and 2 != 0,
                hasUninstall = scripts and 4 != 0,
                axeronPluginSdk = props["axeronPlugin"]?.toLongOrNull() ?: 0L
            )
        }

        val sorted = plugins.sortedWith(
            compareBy<AxeronPlugin> { !it.enabled }
                .thenBy { it.name.lowercase(Locale.ROOT) }
                .thenBy { it.dirName }
        )
        return AxeronScanResult(sorted, skipped)
    }

    suspend fun setEnabled(plugin: AxeronPlugin, enabled: Boolean) {
        // AxManager's igniter stops a plugin's service before honouring `disable`; doing the same
        // here keeps a disabled plugin from leaving a daemon behind.
        if (!enabled && plugin.hasService) {
            runCatching { stopService(plugin) }
        }
        val marker = "${checkedDirectory(plugin)}/disable"
        if (enabled) {
            runOrThrow(listOf("rm", "-f", marker))
        } else {
            runOrThrow(listOf("touch", marker))
        }
    }

    /**
     * AxManager does not delete a plugin immediately: it writes a `remove` marker and lets the
     * server process it on its next pass. Doing the same keeps both managers consistent even when
     * AxManager is still installed.
     */
    suspend fun setPendingRemove(plugin: AxeronPlugin, remove: Boolean) {
        // A plugin waiting for AxManager's next pass must not keep its daemon alive meanwhile.
        if (remove && plugin.hasService) {
            runCatching { stopService(plugin) }
        }
        val marker = "${checkedDirectory(plugin)}/remove"
        if (remove) {
            runOrThrow(listOf("touch", marker))
        } else {
            runOrThrow(listOf("rm", "-f", marker))
        }
    }

    /**
     * Makes `<axeron>/bin` usable the way AxManager does: copies BusyBox and resetprop from
     * the APK assets for the device ABI, then installs the BusyBox applets as symlinks. Neither
     * tool exists in the app's own native libs, and the plugin world belongs to the server uid,
     * so the bytes are streamed through the privileged shell instead of written by the app.
     */
    suspend fun ensureTools(context: Context, base: String): ToolingReport {
        require(base == ROOT_BASE || base == SHELL_BASE) { "Unsafe Axeron base: $base" }
        val abi = Build.SUPPORTED_ABIS.firstOrNull { it in TOOL_ABIS }
            ?: return ToolingReport(Build.SUPPORTED_ABIS.firstOrNull().orEmpty(), false, false, 0)
        val bin = "$base/bin"
        val present = PrivilegedShell.run(
            listOf(
                "sh", "-c",
                "mkdir -p '$bin' 2>/dev/null || true\n" +
                    "for n in busybox resetprop; do [ -x '$bin/'\"\$n\" ] && echo \"\$n\"; done"
            ),
            timeoutMs = 15_000
        ).stdout.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toSet()

        var busybox = "busybox" in present
        var resetprop = "resetprop" in present
        for (name in listOf("busybox", "resetprop")) {
            if (name in present) continue
            val ok = runCatching {
                PrivilegedShell.runWithInput(
                    listOf(
                        "sh", "-c",
                        "mkdir -p '$bin' && cat > '$bin/$name' && chmod 755 '$bin/$name' && echo OK"
                    ),
                    openInput = { context.assets.open("axeron/$abi/$name") },
                    timeoutMs = 45_000
                )
            }.getOrNull()
            if (ok?.ok == true && ok.stdout.contains("OK")) {
                if (name == "busybox") busybox = true else resetprop = true
                Timber.tag(TAG).i("installed %s for %s", name, abi)
            } else {
                Timber.tag(TAG).w("failed to install %s for %s: %s", name, abi, ok?.errorText)
            }
        }

        var links = 0
        if (busybox) {
            val installed = PrivilegedShell.run(
                listOf(
                    "sh", "-c",
                    "'$bin/busybox' --install -s '$bin' >/dev/null 2>&1 || true\n" +
                        "find '$bin' -maxdepth 1 -type l 2>/dev/null | wc -l"
                ),
                timeoutMs = 20_000
            )
            links = installed.stdout.trim().lineSequence().lastOrNull()?.trim()?.toIntOrNull() ?: 0
        }
        return ToolingReport(abi, busybox, resetprop, links)
    }

    /**
     * Executes one of a plugin's blocking scripts (`post-fs-data.sh`, `uninstall.sh`) the way
     * AxManager's igniter does: cwd is the plugin root, the Axeron environment is exported, stdin
     * is discarded, output goes to `<axeron>/logs/<dir>.<kind>.log`, and the caller waits at most
     * 40 seconds. The log tail is returned so a failure is visible without pulling the file.
     */
    suspend fun runPluginScript(
        plugin: AxeronPlugin,
        scriptName: String,
        kind: String,
        timeoutSeconds: Long = 40L
    ): PluginScriptResult {
        check(Shizuku.pingBinder()) { "Shizuku service is not running" }
        val dir = checkedDirectory(plugin)
        val base = baseOf(plugin)
        val log = "$base/logs/${plugin.dirName}.$kind.log"
        val script = """
            cd '$dir' || { echo 'plugin directory is missing' >&2; exit 7; }
            mkdir -p '$base/cache' '$base/logs' 2>/dev/null || true
            export AXERON=true
            export HOSTNAME=axeron
            export AXERONDIR='$base'
            export AXERONBIN='$base/bin'
            export AXERONXBIN='$base/xbin'
            export AXERONVER=$AXERON_API_VERSION
            export AXERON_PLUGIN='${plugin.dirName}'
            export TMPDIR='$base/cache'
            export PATH="$base/xbin:$base/bin:@PATH"
            if [ ! -f '$dir/$scriptName' ]; then echo 'script missing' >&2; exit 8; fi
            bb='$base/bin/busybox'
            if [ -x "@bb" ]; then
              if grep -q '^ASH_STANDALONE=1@' '$dir/$scriptName'; then
                "@bb" sh -o standalone '$dir/$scriptName' > '$log' 2>&1 < /dev/null
              else
                "@bb" sh '$dir/$scriptName' > '$log' 2>&1 < /dev/null
              fi
            else
              sh '$dir/$scriptName' > '$log' 2>&1 < /dev/null
            fi
            code=@?
            tail -n 400 '$log' 2>/dev/null || true
            exit @code
        """.trimIndent().replace('@', '$')
        val result = PrivilegedShell.run(
            listOf("sh", "-c", script),
            timeoutMs = (timeoutSeconds + 5) * 1_000L,
            maxOutputChars = 64 * 1024
        )
        return PluginScriptResult(
            script = scriptName,
            exitCode = result.exitCode,
            output = result.combinedOutput,
            logPath = log,
            timedOut = result.timedOut
        )
    }

    /**
     * Removes a plugin the way AxManager's igniter does: stop its service, run `uninstall.sh`
     * (40 s budget), then delete the plugin directory and its update staging directory. The
     * WebUI cache copy is dropped too; the xbin links are rebuilt afterwards.
     */
    suspend fun uninstall(plugin: AxeronPlugin, context: Context): UninstallResult {
        check(Shizuku.pingBinder()) { "Shizuku service is not running" }
        val dir = checkedDirectory(plugin)
        val base = baseOf(plugin)
        if (plugin.hasService) runCatching { stopService(plugin) }
        val uninstall = if (plugin.hasUninstall) {
            runPluginScript(plugin, "uninstall.sh", "uninstall")
        } else {
            null
        }
        val removed = PrivilegedShell.run(
            listOf(
                "sh", "-c",
                "rm -rf '$dir' '$base/plugins_update/${plugin.dirName}'\n" +
                    "if [ -e '$dir' ]; then echo 'plugin directory is still present' >&2; exit 9; fi"
            ),
            timeoutMs = 30_000
        )
        if (!removed.ok) error("Failed to delete ${plugin.dirName}: ${removed.errorText}")
        webUiCacheDir(context, plugin).deleteRecursively()
        syncXbin(base)
        if (plugin.storage == AxeronStorage.SHELL) normalizeShellWorldOwnership()
        return UninstallResult(plugin.name, uninstall, deleted = true)
    }

    /**
     * Human-readable snapshot of everything the manager knows about a plugin: paths, markers,
     * available scripts, tool versions, xbin links and the running service. Used by the card's
     * diagnostics dialog instead of asking the user to read logcat.
     */
    suspend fun diagnostics(plugin: AxeronPlugin): String {
        check(Shizuku.pingBinder()) { "Shizuku service is not running" }
        val base = baseOf(plugin)
        val dir = "$base/plugins/${plugin.dirName}"
        val script = """
            b='$base'
            d='$dir'
            echo "base=@b"
            echo "plugin=@d"
            echo "storage=${plugin.storage.name.lowercase(Locale.ROOT)}"
            [ -e "@d/disable" ] && echo "enabled=no" || echo "enabled=yes"
            [ -e "@d/remove" ] && echo "remove=yes" || echo "remove=no"
            [ -e "@d/update" ] && echo "update=yes" || echo "update=no"
            for s in action.sh service.sh post-fs-data.sh uninstall.sh system.prop webroot/index.html webroot/index.htm; do
              [ -f "@d/@s" ] && echo "file.@s=yes" || echo "file.@s=no"
            done
            [ -d "@d/system/bin" ] && echo "system.bin=@(ls -1 "@d/system/bin" 2>/dev/null | wc -l)" || echo "system.bin=0"
            [ -x "@b/bin/busybox" ] && echo "busybox=@("@b/bin/busybox" 2>/dev/null | head -1)" || echo "busybox=missing"
            [ -x "@b/bin/resetprop" ] && echo "resetprop=present" || echo "resetprop=missing"
            echo "xbin=@(ls -1 "@b/xbin" 2>/dev/null | wc -l)"
            echo "xbin.sample=@(ls -1 "@b/xbin" 2>/dev/null | head -5 | tr '\n' ' ')"
            for l in service.log post-fs-data.log uninstall.log system.prop.log; do
              f="@b/logs/${plugin.dirName}.@l"
              [ -f "@f" ] && echo "log.@l=@(wc -l < "@f" 2>/dev/null | tr -d ' ') lines" || echo "log.@l=absent"
            done
            du -sk "@d" 2>/dev/null | cut -f1 | sed 's/^/size_kb=/'
        """.trimIndent().replace('@', '$')
        val shell = PrivilegedShell.run(listOf("sh", "-c", script), timeoutMs = 30_000)
        val pids = runCatching { serviceStatus(plugin).pids }.getOrDefault(emptyList())
        return buildString {
            append(shell.stdout.trim())
            append('\n')
            append("service.pids=")
            append(if (pids.isEmpty()) "none" else pids.joinToString(", "))
            if (!shell.ok) {
                append('\n')
                append("shell.error=").append(shell.errorText)
            }
        }
    }

    /** AxManager's plugin `update` marker: stop the old service, then clear the marker. */
    suspend fun settleUpdate(plugin: AxeronPlugin) {
        if (plugin.hasService) runCatching { stopService(plugin) }
        runOrThrow(listOf("rm", "-f", "${checkedDirectory(plugin)}/update"))
    }

    /**
     * Handles markers written by AxManager or another manager while ShizukuX was not looking:
     * `remove` is a real uninstall, `update` restarts by dropping the old service, and a disabled
     * plugin must not keep a daemon alive.
     */
    suspend fun settlePending(context: Context): BootReport {
        check(Shizuku.pingBinder()) { "Shizuku service is not running" }
        val report = BootReport()
        val removed = ArrayList<String>()
        val settled = ArrayList<String>()
        val failures = ArrayList<String>()
        val plugins = listPlugins().plugins
        for (plugin in plugins) {
            when {
                plugin.pendingRemove -> runCatching { uninstall(plugin, context) }
                    .onSuccess { removed += plugin.name }
                    .onFailure { failures += "${plugin.name}: ${it.message}" }
                plugin.updatePending -> runCatching { settleUpdate(plugin) }
                    .onSuccess { settled += plugin.name }
                    .onFailure { failures += "${plugin.name}: ${it.message}" }
                !plugin.enabled && plugin.hasService ->
                    runCatching { stopService(plugin) }
                        .onFailure { failures += "${plugin.name}: ${it.message}" }
            }
        }
        return report.copy(
            removedPlugins = removed,
            settledUpdates = settled,
            failures = failures
        )
    }

    /**
     * Applies `system.prop` with the resetprop binary AxManager keeps in `<axeron>/bin` when it
     * is present (the only way to change read-only props), else with `setprop` per line.
     */
    suspend fun applySystemProp(plugin: AxeronPlugin): PluginScriptResult {
        check(Shizuku.pingBinder()) { "Shizuku service is not running" }
        require(plugin.hasSystemProp) { "Plugin has no system.prop." }
        val dir = checkedDirectory(plugin)
        val base = baseOf(plugin)
        val log = "$base/logs/${plugin.dirName}.system.prop.log"
        val script = """
            cd '$dir' || { echo 'plugin directory is missing' >&2; exit 7; }
            mkdir -p '$base/logs' 2>/dev/null || true
            export AXERON=true
            export HOSTNAME=axeron
            export AXERONDIR='$base'
            export AXERONBIN='$base/bin'
            export AXERONXBIN='$base/xbin'
            export AXERONVER=$AXERON_API_VERSION
            export AXERON_PLUGIN='${plugin.dirName}'
            export TMPDIR='$base/cache'
            export PATH="$base/xbin:$base/bin:@PATH"
            if [ -x '$base/bin/resetprop' ] && [ "@(id -u)" = "0" ]; then
              '$base/bin/resetprop' -f '$dir/system.prop' > '$log' 2>&1
              code=@?
            else
              code=0
              while IFS= read -r line || [ -n "@line" ]; do
                line=@{line%%#*}
                line=@(printf '%s' "@line" | tr -d '\r')
                [ -z "@line" ] && continue
                case "@line" in *=*) ;; *) continue ;; esac
                k=@{line%%=*}
                v=@{line#*=}
                [ -n "@k" ] || continue
                setprop "@k" "@v" || code=1
              done < '$dir/system.prop' > '$log' 2>&1
            fi
            tail -n 400 '$log' 2>/dev/null || true
            exit @code
        """.trimIndent().replace('@', '$')
        val result = PrivilegedShell.run(
            listOf("sh", "-c", script),
            timeoutMs = 45_000,
            maxOutputChars = 64 * 1024
        )
        return PluginScriptResult(
            script = "system.prop",
            exitCode = result.exitCode,
            output = result.combinedOutput,
            logPath = log,
            timedOut = result.timedOut
        )
    }

    /**
     * Rebuilds `<axeron>/xbin` from every enabled plugin's `system/bin`, like AxManager's
     * `linkBin`/`unlinkBin` pair. Rebuilding (instead of only adding) also drops links whose
     * plugin was disabled or removed while ShizukuX was not running.
     */
    suspend fun syncXbin(base: String): Int {
        require(base == ROOT_BASE || base == SHELL_BASE) { "Unsafe Axeron base: $base" }
        val script = """
            b='$base'
            [ -d "@b/plugins" ] || { mkdir -p "@b/xbin"; echo 'AXL|0'; exit 0; }
            rm -rf "@b/xbin"
            mkdir -p "@b/xbin"
            n=0
            for d in "@b/plugins"/*; do
              [ -d "@d" ] || continue
              [ -e "@d/remove" ] && continue
              [ -e "@d/disable" ] && continue
              [ -d "@d/system/bin" ] || continue
              for f in "@d/system/bin"/*; do
                [ -e "@f" ] || continue
                ln -sf "@f" "@b/xbin/@{f##*/}" 2>/dev/null && n=@((n+1))
              done
            done
            echo "AXL|@n"
        """.trimIndent().replace('@', '$')
        val result = PrivilegedShell.run(listOf("sh", "-c", script), timeoutMs = 30_000)
        if (!result.ok) error(result.errorText)
        return result.stdout.lineSequence()
            .firstOrNull { it.startsWith("AXL|") }
            ?.substringAfter('|')
            ?.trim()
            ?.toIntOrNull()
            ?: 0
    }

    suspend fun syncAllXbin(): Int =
        syncXbin(ROOT_BASE) + syncXbin(SHELL_BASE).also {
            // Rebuilding the shell-world xbin as root leaves it root-owned; the next start
            // through wireless ADB (plain shell) could then neither rebuild it nor link into it.
            normalizeShellWorldOwnership()
        }

    /**
     * Boot-time lifecycle, the closest an app-based manager can get to AxManager's igniter:
     * settle markers, run `post-fs-data.sh` and `system.prop` once per boot, start enabled
     * services that are not running, and rebuild xbin. Called from a WorkManager job after
     * BOOT_COMPLETED; true pre-system-ready timing needs a root daemon and is not available here.
     */
    suspend fun bootLifecycle(context: Context): BootReport {
        check(Shizuku.pingBinder()) { "Shizuku service is not running" }
        val preferred = preferredRoot()
        runCatching { ensureTools(context, preferred.base) }
            .onFailure { Timber.tag(TAG).w(it, "Axeron tooling bootstrap failed") }
        val settled = settlePending(context)
        val plugins = listPlugins().plugins
        val bootId = runCatching {
            File("/proc/sys/kernel/random/boot_id").readText().trim()
        }.getOrDefault("")
        val prefs = context.getSharedPreferences("axeron_boot", Context.MODE_PRIVATE)
        if (bootId.isNotEmpty() && prefs.getString("boot_id", null) != bootId) {
            prefs.edit().putString("boot_id", bootId).putStringSet("done", emptySet()).apply()
        }
        val done = prefs.getStringSet("done", emptySet()).orEmpty().toMutableSet()

        // The igniter links each plugin's system/bin into xbin before running its scripts, and
        // the scripts find their own binaries through xbin (xbin precedes the system PATH).
        // Rebuild before the loop so post-fs-data.sh and service.sh see the same links.
        val earlyLinks = runCatching { syncAllXbin() }.getOrElse {
            Timber.tag(TAG).w(it, "Axeron xbin rebuild before boot scripts failed")
            -1
        }

        val postFsData = ArrayList<String>()
        val props = ArrayList<String>()
        val started = ArrayList<String>()
        val failures = ArrayList<String>()
        for (plugin in plugins) {
            if (!plugin.enabled) continue
            val fsKey = "fs:${plugin.storage.name}:${plugin.dirName}"
            if (plugin.hasPostFsData && fsKey !in done) {
                runCatching { runPluginScript(plugin, "post-fs-data.sh", "post-fs-data") }
                    .onSuccess {
                        if (it.ok) {
                            postFsData += plugin.name
                            done += fsKey
                        } else {
                            failures += "${plugin.name} post-fs-data: exit ${it.exitCode}"
                        }
                    }
                    .onFailure { failures += "${plugin.name} post-fs-data: ${it.message}" }
            }
            val propKey = "prop:${plugin.storage.name}:${plugin.dirName}"
            if (plugin.hasSystemProp && propKey !in done) {
                runCatching { applySystemProp(plugin) }
                    .onSuccess {
                        if (it.ok) {
                            props += plugin.name
                            done += propKey
                        } else {
                            failures += "${plugin.name} system.prop: exit ${it.exitCode}"
                        }
                    }
                    .onFailure { failures += "${plugin.name} system.prop: ${it.message}" }
            }
            if (plugin.hasService) {
                runCatching {
                    if (serviceStatus(plugin).running) {
                        false
                    } else {
                        startService(plugin)
                        true
                    }
                }.onSuccess { if (it) started += plugin.name }
                    .onFailure { failures += "${plugin.name} service: ${it.message}" }
            }
        }
        prefs.edit().putStringSet("done", done).apply()
        val links = runCatching { syncAllXbin() }.getOrElse {
            failures += "xbin: ${it.message}"
            if (earlyLinks >= 0) earlyLinks else 0
        }
        runCatching { normalizeShellWorldOwnership() }
            .onFailure { failures += "shell ownership: ${it.message}" }
        return settled.copy(
            postFsData = postFsData,
            systemProps = props,
            startedServices = started,
            failures = settled.failures + failures,
            xbinLinks = links
        )
    }

    /**
     * Runs a plugin's action.sh the way AxManager does: cwd is the plugin root, the plugin's
     * `system/bin` is first on PATH, and the Axeron environment variables point at the same
     * root/shell world the plugin was installed in. The script is executed with the system
     * shell, not through an Axeron server, so a plugin that depends on AxManager-only binaries
     * fails with a normal nonzero exit instead of being silently skipped.
     */
    suspend fun runAction(plugin: AxeronPlugin): ModuleActionResult {
        check(Shizuku.pingBinder()) { "Shizuku service is not running" }
        require(plugin.enabled) { "Plugin is disabled." }
        require(!plugin.pendingRemove) { "Plugin is marked for removal." }
        require(!plugin.updatePending) { "Plugin has a pending update." }

        val dir = checkedDirectory(plugin)
        val base = plugin.rootPath.removeSuffix("/plugins")
        val script = buildString {
            append("cd '").append(dir).append("' || exit 1\n")
            append("mkdir -p '").append(base).append("/cache' 2>/dev/null || true\n")
            append("export AXERON=true\n")
            append("export HOSTNAME=axeron\n")
            append("export AXERONDIR='").append(base).append("'\n")
            append("export AXERONBIN='").append(base).append("/bin'\n")
            append("export AXERONXBIN='").append(base).append("/xbin'\n")
            append("export AXERONVER=").append(AXERON_API_VERSION).append('\n')
            append("export AXERON_PLUGIN='").append(plugin.dirName).append("'\n")
            append("export TMPDIR='").append(base).append("/cache'\n")
            append("export PATH=\"$dir/system/bin:$base/xbin:$base/bin:\$PATH\"\n")
            append("bb='").append(base).append("/bin/busybox'\n")
            append("if [ -x \"\$bb\" ] && grep -q '^ASH_STANDALONE=1$' './action.sh'; then\n")
            append("  \"\$bb\" sh -o standalone './action.sh' </dev/null\n")
            append("elif [ -x \"\$bb\" ]; then\n")
            append("  \"\$bb\" sh './action.sh' </dev/null\n")
            append("else\n")
            append("  sh './action.sh' </dev/null\n")
            append("fi")
        }
        val result = PrivilegedShell.run(
            listOf("sh", "-c", script),
            timeoutMs = ModuleValidator.MAX_SCRIPT_SECONDS * 1_000L,
            maxOutputChars = ModuleValidator.MAX_OUTPUT_CHARS
        )
        return ModuleActionResult(
            exitCode = result.exitCode,
            stdout = result.stdout,
            stderr = result.stderr
        )
    }

    // ===============================
    // service.sh lifecycle
    // ===============================

    /**
     * AxManager's Igniter starts `service.sh` detached under `AXERON_PLUGIN=<dir>` and later finds
     * the service's processes by that environment entry plus its session/process group. ShizukuX
     * has no igniter, so the same rule is rebuilt here on top of the privileged shell: one `/proc`
     * pass yields the process table and every marker owner, and the session/pgrp closure happens
     * in Kotlin.
     */
    suspend fun scanServices(): Map<ServiceKey, List<Int>> {
        check(Shizuku.pingBinder()) { "Shizuku service is not running" }
        val result = PrivilegedShell.run(
            listOf("sh", "-c", SERVICE_SCAN_SCRIPT),
            timeoutMs = 30_000
        )
        if (!result.ok) error(result.errorText)

        val table = ArrayList<ProcStat>(512)
        val markedByPid = HashMap<Int, String>()
        val dirByPid = HashMap<Int, String>()
        result.stdout.lineSequence().forEach { line ->
            if (line.startsWith("AXT|")) {
                val fields = line.split('|')
                if (fields.size != 5) return@forEach
                val pid = fields[1].toIntOrNull() ?: return@forEach
                table += ProcStat(
                    pid = pid,
                    ppid = fields[2].toIntOrNull() ?: 0,
                    pgrp = fields[3].toIntOrNull() ?: 0,
                    session = fields[4].toIntOrNull() ?: 0
                )
                return@forEach
            }
            MARK_LINE.matchEntire(line)?.let {
                val pid = it.groupValues[1].toIntOrNull() ?: return@let
                markedByPid[pid] = it.groupValues[2]
                return@let
            }
            DIR_LINE.matchEntire(line)?.let {
                val pid = it.groupValues[1].toIntOrNull() ?: return@let
                dirByPid[pid] = it.groupValues[2]
            }
        }

        val byKey = LinkedHashMap<ServiceKey, MutableSet<Int>>()
        markedByPid.forEach { (pid, dirName) ->
            // A missing AXERONDIR is kept under an empty base instead of dropping the process:
            // hand-edited plugins may clear the environment, and losing them would hide a service.
            val key = ServiceKey(dirByPid[pid].orEmpty(), dirName)
            byKey.getOrPut(key) { HashSet() }.add(pid)
        }
        return byKey.mapValues { (_, marked) -> expand(marked, table) }
    }

    /**
     * Running pids of [plugin], using a scan the caller already made.
     *
     * The exact `(AXERONDIR, dir)` key keeps the root and shell worlds apart when both hold a
     * plugin with the same name. A process whose environment lost AXERONDIR is still returned for
     * this plugin, so a hand-edited service stays visible and can be stopped instead of leaking.
     */
    fun pidsFor(scan: Map<ServiceKey, List<Int>>, plugin: AxeronPlugin): List<Int> {
        val base = baseOf(plugin)
        val exact = scan[ServiceKey(base, plugin.dirName)].orEmpty()
        val unknown = scan[ServiceKey("", plugin.dirName)].orEmpty()
        return (exact + unknown).distinct().sorted()
    }

    suspend fun serviceStatus(plugin: AxeronPlugin): ServiceStatus {
        check(Shizuku.pingBinder()) { "Shizuku service is not running" }
        val scan = scanServices()
        return ServiceStatus(pidsFor(scan, plugin), logPath(plugin))
    }

    /**
     * Starts `service.sh` in its own session with stdin on /dev/null and output appended to a log
     * file. A process that dies within half a second is reported as [ServiceStatus.exitedImmediately]
     * together with the log tail, because a broken service otherwise looks like a successful start.
     */
    suspend fun startService(plugin: AxeronPlugin): ServiceStatus {
        check(Shizuku.pingBinder()) { "Shizuku service is not running" }
        requireServiceRunnable(plugin)

        val current = serviceStatus(plugin)
        if (current.running) return current.copy(alreadyRunning = true)

        val dir = checkedDirectory(plugin)
        val base = baseOf(plugin)
        val log = logPath(plugin)
        val result = PrivilegedShell.run(
            listOf("sh", "-c", startScript(dir, base, plugin.dirName, log)),
            timeoutMs = 30_000,
            maxOutputChars = ModuleValidator.MAX_OUTPUT_CHARS
        )
        val statusLine = result.stdout.lineSequence().firstOrNull { it.startsWith("AXS|") }
        val fields = statusLine?.split('|')
        if (fields == null || fields.size != 4) {
            error(result.errorText.ifBlank { "service.sh did not report a pid" })
        }
        val pid = fields[1].toIntOrNull() ?: 0
        val alive = fields[2] == "1"
        if (!alive) {
            return ServiceStatus(
                pids = emptyList(),
                logPath = log,
                exitedImmediately = true,
                logTail = runCatching { readServiceLog(plugin, 40) }
                    .getOrElse { result.stderr.take(2_000) }
            )
        }
        return ServiceStatus(pids = listOf(pid), logPath = log)
    }

    /**
     * SIGTERM to every process of the service, a grace period to exit, then SIGKILL to whatever
     * is left. The final scan catches children forked while the grace period ran.
     */
    suspend fun stopService(plugin: AxeronPlugin): ServiceStop {
        check(Shizuku.pingBinder()) { "Shizuku service is not running" }
        var remaining = pidsFor(scanServices(), plugin)
        if (remaining.isEmpty()) return ServiceStop(emptyList(), emptyList(), false)

        val before = remaining
        signal(remaining, "TERM")
        val deadline = System.currentTimeMillis() + STOP_GRACE_MS
        while (System.currentTimeMillis() < deadline) {
            delay(300)
            remaining = alivePids(remaining)
            if (remaining.isEmpty()) return ServiceStop(before, emptyList(), false)
        }

        // Rescan once: a child forked after the SIGTERM keeps the marker even if its parent died.
        val rescanned = pidsFor(scanServices(), plugin)
        remaining = (if (rescanned.isEmpty()) remaining else rescanned).distinct()
        if (remaining.isNotEmpty()) {
            signal(remaining, "KILL")
            delay(250)
            remaining = alivePids(remaining)
        }
        return ServiceStop(before, remaining, true)
    }

    /** Tail of the service log; empty when the service never wrote one. */
    suspend fun readServiceLog(plugin: AxeronPlugin, lines: Int = SERVICE_LOG_LINES): String {
        check(Shizuku.pingBinder()) { "Shizuku service is not running" }
        val log = logPath(plugin)
        val count = lines.coerceIn(1, 1_000)
        val result = PrivilegedShell.run(
            listOf("sh", "-c", "if [ ! -f '$log' ]; then exit 3; fi\ntail -n $count '$log'"),
            timeoutMs = 15_000,
            maxOutputChars = ModuleValidator.MAX_OUTPUT_CHARS
        )
        if (result.exitCode == 3) return ""
        if (!result.ok) error(result.errorText)
        return result.stdout
    }

    // ===============================
    // WebUI
    // ===============================

    /**
     * Copies a plugin's `webroot` into app-private cache and returns its `index.html`.
     *
     * The plugin tree belongs to the shell/root server uid, so the app cannot open it directly.
     * Each file is read with `base64` through the privileged shell and written here; this keeps
     * the handoff working in both worlds (unlike `/data/local/tmp`, which app uids cannot enter)
     * and survives a root-only or shell-only service. Text and binary assets both go through the
     * same path.
     */
    suspend fun prepareWebUi(context: Context, plugin: AxeronPlugin): File =
        prepareWebUi(context, plugin.storage, plugin.dirName, plugin.rootPath, plugin.hasWebUi)

    suspend fun prepareWebUi(
        context: Context,
        storage: AxeronStorage,
        dirName: String,
        rootPath: String,
        hasWebUi: Boolean = true
    ): File = webUiMutex.withLock {
        check(Shizuku.pingBinder()) { "Shizuku service is not running" }
        require(hasWebUi) { "Plugin has no WebUI." }

        val root = "${checkedPluginDirectory(dirName, rootPath)}/webroot"
        val listing = PrivilegedShell.run(
            listOf("sh", "-c", "cd '$root' || exit 4\nfind . -type f -print"),
            timeoutMs = 30_000
        )
        if (listing.exitCode == 4) error("WebUI directory is missing.")
        if (!listing.ok) error(listing.errorText)

        val paths = listing.stdout.lineSequence()
            .map { it.trim().removePrefix("./") }
            .filter { it.isNotEmpty() }
            .toList()
        if (paths.isEmpty()) error("WebUI directory is empty.")
        if (paths.size > WEBUI_MAX_FILES) {
            error("WebUI has too many files (${paths.size}).")
        }

        val dest = webUiCacheDir(context, storage, dirName)
        check(dest.mkdirs() || dest.isDirectory) { "Cannot create WebUI cache." }
        val destRoot = dest.canonicalPath + File.separator

        // Written in place (temp file + rename) instead of wiping the shared cache dir first:
        // two WebUI instances of the same plugin can be open at once, and the one already
        // rendering must keep its files while the other refreshes. Stale files are pruned only
        // after every file copied, and a failure leaves the previous cache intact.
        val keep = HashSet<String>()
        val temps = ArrayList<File>()
        try {
            var total = 0L
            for (rel in paths) {
                require(!rel.startsWith("/") && !rel.contains("..") && !rel.contains('\'') && !rel.contains('\n')) {
                    "Unsafe WebUI path: $rel"
                }
                val target = File(dest, rel)
                require(target.canonicalPath.startsWith(destRoot)) { "Unsafe WebUI path: $rel" }

                val data = PrivilegedShell.run(
                    listOf("sh", "-c", "base64 '$root/$rel'"),
                    timeoutMs = 30_000,
                    maxOutputChars = WEBUI_MAX_FILE_CHARS
                )
                if (!data.ok) error("Failed to read $rel: ${data.errorText}")
                if (data.stdout.contains("[output truncated]")) error("$rel is too large for WebUI.")
                val bytes = runCatching {
                    Base64.decode(data.stdout.filterNot { it.isWhitespace() }, Base64.DEFAULT)
                }.getOrElse { error("Failed to decode $rel.") }
                total += bytes.size
                if (total > WEBUI_MAX_BYTES) error("WebUI exceeds 50 MB.")
                target.parentFile?.mkdirs()
                val tmp = File(target.parentFile, ".${target.name}.axeron-tmp")
                temps += tmp
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(target)) {
                    tmp.delete()
                    target.writeBytes(bytes)
                }
                keep += target.canonicalPath
            }
        } finally {
            temps.forEach { it.delete() }
        }

        val index = dest.resolve("index.html").takeIf { it.isFile }
            ?: dest.resolve("index.htm").takeIf { it.isFile }
            ?: error("WebUI has no index.html.")

        // Drop files that the new webroot no longer has (kept out of `keep`).
        dest.walkTopDown().filter { it.isFile && it.canonicalPath !in keep }.forEach { it.delete() }
        dest.walkBottomUp().filter { it.isDirectory && it != dest && it.list()?.isEmpty() == true }
            .forEach { it.delete() }

        return index
    }

    fun webUiCacheDir(context: Context, plugin: AxeronPlugin): File =
        webUiCacheDir(context, plugin.storage, plugin.dirName)

    fun webUiCacheDir(context: Context, storage: AxeronStorage, dirName: String): File =
        File(
            context.cacheDir,
            "axeron-webui/${storage.name.lowercase(Locale.ROOT)}/$dirName"
        )

    /** Drops cached copies of plugins that are no longer installed. */
    fun pruneWebUiCache(context: Context, plugins: List<AxeronPlugin>) {
        val root = File(context.cacheDir, "axeron-webui")
        if (!root.isDirectory) return
        val keep = plugins.mapTo(HashSet()) {
            "${it.storage.name.lowercase(Locale.ROOT)}/${it.dirName}"
        }
        root.listFiles()?.forEach { storage ->
            if (!storage.isDirectory) {
                storage.delete()
                return@forEach
            }
            storage.listFiles()?.forEach { dir ->
                if ("${storage.name}/${dir.name}" !in keep) dir.deleteRecursively()
            }
            if (storage.listFiles()?.isEmpty() == true) storage.delete()
        }
    }


    private fun requireServiceRunnable(plugin: AxeronPlugin) {
        require(plugin.hasService) { "Plugin has no service.sh." }
        require(plugin.enabled) { "Plugin is disabled." }
        require(!plugin.pendingRemove) { "Plugin is marked for removal." }
        require(!plugin.updatePending) { "Plugin has a pending update." }
    }

    private fun baseOf(plugin: AxeronPlugin): String = plugin.rootPath.removeSuffix("/plugins")

    private fun logPath(plugin: AxeronPlugin): String = "${baseOf(plugin)}/logs/${plugin.dirName}.service.log"

    /**
     * Processes that belong to [marked]: the marker owners themselves, then every process whose
     * pid, parent, process group or session is one of them, repeated until nothing new joins.
     *
     * AxManager compares session/pgrp against the marked *pid* set, which assumes the service is
     * its own session leader. That is not guaranteed here - `setsid` forks when the caller already
     * leads a group, so the marked shell can end up in a session led by an already-exited pid.
     * Carrying the pgrp/sid *values* as anchors covers both layouts.
     */
    private fun expand(marked: Set<Int>, table: List<ProcStat>): List<Int> {
        if (marked.isEmpty()) return emptyList()
        val anchors = HashSet<Int>()
        table.forEach { stat ->
            if (stat.pid in marked) {
                anchors.add(stat.pid)
                if (stat.pgrp > 0) anchors.add(stat.pgrp)
                if (stat.session > 0) anchors.add(stat.session)
            }
        }
        val keep = HashSet<Int>()
        var grew = true
        while (grew) {
            grew = false
            table.forEach { stat ->
                if (stat.pid in keep) return@forEach
                if (stat.pid in anchors || stat.ppid in anchors || stat.pgrp in anchors ||
                    stat.session in anchors || stat.ppid in keep
                ) {
                    keep.add(stat.pid)
                    grew = true
                }
            }
        }
        return keep.sorted()
    }

    private suspend fun signal(pids: List<Int>, sig: String) {
        if (pids.isEmpty()) return
        PrivilegedShell.run(
            listOf("sh", "-c", "kill -$sig ${pids.joinToString(" ")} 2>/dev/null || true"),
            timeoutMs = 10_000
        )
    }

    /** Drops pids that are gone or already zombies waiting to be reaped. */
    private suspend fun alivePids(pids: List<Int>): List<Int> {
        if (pids.isEmpty()) return emptyList()
        val script = """
            for p in ${pids.joinToString(" ")}; do
              read -r stat < "/proc/@p/stat" 2>/dev/null || continue
              rest=@{stat##*) }
              set -- @rest
              [ "@1" = "Z" ] && continue
              echo "@p"
            done
        """.trimIndent().replace('@', '$')
        val result = PrivilegedShell.run(listOf("sh", "-c", script), timeoutMs = 10_000)
        if (!result.ok) return pids
        return result.stdout.lineSequence().mapNotNull { it.trim().toIntOrNull() }.toList()
    }

    private fun startScript(dir: String, base: String, name: String, log: String): String = """
        cd '$dir' || { echo "plugin directory is missing" >&2; exit 1; }
        mkdir -p '$base/cache' '$base/logs' 2>/dev/null || true
        if [ -f '$log' ]; then mv '$log' '$log.1'; fi
        export AXERON=true
        export HOSTNAME=axeron
        export AXERONDIR='$base'
        export AXERONBIN='$base/bin'
        export AXERONXBIN='$base/xbin'
        export AXERONVER=$AXERON_API_VERSION
        export AXERON_PLUGIN='$name'
        export TMPDIR='$base/cache'
        export PATH="$base/xbin:$base/bin:${'$'}PATH"
        bb='$base/bin/busybox'
        if [ -x "${'$'}bb" ] && grep -q '^ASH_STANDALONE=1$' ./service.sh; then
          cmd="${'$'}bb sh -o standalone ./service.sh"
        elif [ -x "${'$'}bb" ]; then
          cmd="${'$'}bb sh ./service.sh"
        else
          cmd="sh ./service.sh"
        fi
        if command -v setsid >/dev/null 2>&1; then
          setsid ${'$'}cmd >>'$log' 2>&1 </dev/null &
        else
          ${'$'}cmd >>'$log' 2>&1 </dev/null &
        fi
        pid=${'$'}!
        sleep 0.5
        alive=0
        if read -r stat < "/proc/${'$'}pid/stat" 2>/dev/null; then
          rest=${'$'}{stat##*) }
          set -- ${'$'}rest
          [ "${'$'}1" != "Z" ] && alive=1
        fi
        echo "AXS|${'$'}pid|${'$'}alive|$log"
    """.trimIndent()


    /**
     * Installs an already validated plugin ZIP into the world that matches the running service.
     * The ZIP is streamed to `/data/local/tmp`, extracted into a hidden staging directory inside
     * the plugin root, size-checked, and only then swapped into place.
     */
    suspend fun install(
        context: Context,
        prepared: PreparedModuleZip,
        target: Root? = null
    ): AxeronPlugin {
        check(Shizuku.pingBinder()) { "Shizuku service is not running" }
        check(SAFE_DIR_NAME.matches(prepared.id)) { "Unsafe plugin id: ${prepared.id}" }

        val root = target ?: preferredRoot()
        ensureTools(context, root.base)
        runOrThrow(listOf("mkdir", "-p", root.plugins))

        // Replacing a live plugin while its old service keeps running would leave the new files
        // shadowed by an old process; AxManager's `update` marker does the same on the next pass.
        runCatching {
            listPlugins().plugins
                .firstOrNull { it.dirName == prepared.id && it.storage == root.storage }
                ?.takeIf { it.hasService }
                ?.let { stopService(it) }
        }

        val remoteZip = "/data/local/tmp/shizukux-axeron-${System.currentTimeMillis()}.zip"
        try {
            val upload = PrivilegedShell.runWithInput(
                argv = listOf("sh", "-c", "cat > '$remoteZip'"),
                openInput = { prepared.file.inputStream() },
                timeoutMs = 60_000
            )
            if (!upload.ok) error("Upload failed: ${upload.errorText}")

            val extraction = PrivilegedShell.run(
                listOf(
                    "sh", "-c", INSTALL_SCRIPT, "shizukux",
                    root.plugins, prepared.id, remoteZip, prepared.rootPrefix
                ),
                timeoutMs = 120_000
            )
            if (!extraction.ok) error("Install failed: ${extraction.errorText}")
            if (!extraction.stdout.contains("OK")) {
                error("Install failed: ${extraction.combinedOutput.ifBlank { "no output" }}")
            }
        } finally {
            runCatching { PrivilegedShell.run(listOf("rm", "-f", remoteZip), 10_000) }
        }

        if (root.storage == AxeronStorage.SHELL) normalizeShellWorldOwnership()

        val scan = listPlugins()
        return scan.plugins.firstOrNull {
            it.dirName == prepared.id && it.storage == root.storage
        } ?: error("Plugin was installed but is not visible in ${root.plugins}.")
    }

    private fun checkedDirectory(plugin: AxeronPlugin): String =
        checkedPluginDirectory(plugin.dirName, plugin.rootPath)

    private fun checkedPluginDirectory(dirName: String, rootPath: String): String {
        require(SAFE_DIR_NAME.matches(dirName)) { "Unsafe plugin directory: $dirName" }
        require(rootPath == "$ROOT_BASE/plugins" || rootPath == "$SHELL_BASE/plugins") {
            "Unsafe plugin root: $rootPath"
        }
        return "$rootPath/$dirName"
    }

    private suspend fun runOrThrow(argv: List<String>) {
        val result = PrivilegedShell.run(argv, timeoutMs = 20_000)
        if (!result.ok) error(result.errorText)
    }

    /**
     * The shell world lives in `/data/user_de/0/com.android.shell`, so it must belong to uid 2000.
     * When ShizukuX runs as root it can create `plugins_update/`, `logs/` and `bin/` there as root;
     * the next start through wireless ADB (the server is then plain shell) would fail with
     * `mkdir: Permission denied`. Root re-owns the tree before switching worlds; a shell server
     * has no permission to chown and simply skips this.
     */
    private suspend fun normalizeShellWorldOwnership() {
        val uid = runCatching {
            PrivilegedShell.run(listOf("id", "-u"), timeoutMs = 10_000).stdout.trim()
        }.getOrDefault("")
        if (uid != "0") return
        PrivilegedShell.run(
            listOf(
                "sh", "-c",
                "chown -R 2000:2000 '$SHELL_BASE' 2>/dev/null\n" +
                    "chmod -R a+rwX '$SHELL_BASE' 2>/dev/null\ntrue"
            ),
            timeoutMs = 60_000
        )
    }

    /**
     * Shell-side scan. `@` stands in for `$` so Kotlin's raw string can keep the script readable;
     * it is replaced once when the object is initialised. Every path is quoted because plugin
     * directories live under a world the app does not own.
     */
    private val LIST_SCRIPT: String = """
        for root in "$ROOT_BASE/plugins" "$SHELL_BASE/plugins"; do
          [ -d "@root" ] || continue
          for d in "@root"/*; do
            [ -d "@d" ] || continue
            [ -f "@d/module.prop" ] || continue
            name="@{d##*/}"
            enabled=1
            [ -e "@d/disable" ] && enabled=0
            remove=0
            [ -e "@d/remove" ] && remove=1
            action=0
            [ -f "@d/action.sh" ] && action=1
            service=0
            [ -f "@d/service.sh" ] && service=1
            web=0
            [ -f "@d/webroot/index.html" ] || [ -f "@d/webroot/index.htm" ] && web=1
            size=@(du -sk "@d" 2>/dev/null | cut -f1)
            [ -n "@size" ] || size=0
            update=0
            [ -e "@d/update" ] && update=1
            scripts=0
            [ -f "@d/post-fs-data.sh" ] && scripts=@((scripts+1))
            [ -f "@d/system.prop" ] && scripts=@((scripts+2))
            [ -f "@d/uninstall.sh" ] && scripts=@((scripts+4))
            upd="@{root%/*}/plugins_update/@name"
            uflags=0
            [ -f "@upd/update_install" ] && uflags=@((uflags+1))
            [ -f "@upd/update_remove" ] && uflags=@((uflags+2))
            [ -f "@upd/update_enable" ] && uflags=@((uflags+4))
            [ -f "@upd/update_disable" ] && uflags=@((uflags+8))
            prop=@(base64 "@d/module.prop" 2>/dev/null | tr -d '\n')
            printf 'AXP|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s\n' "@root" "@name" "@enabled" "@remove" "@action" "@service" "@web" "@size" "@update" "@uflags" "@prop" "@scripts"
          done
        done
    """.trimIndent().replace('@', '$')

    /**
     * One pass for the service lifecycle: every `/proc` environment carrying an Axeron marker,
     * then the live process table. Both reads are cheap (one `grep`, only shell builtins after it),
     * unlike a per-pid grep loop, which forks once per process on the device.
     */
    private val SERVICE_SCAN_SCRIPT: String = """
        grep -sao 'AXERON_PLUGIN=[A-Za-z0-9._-]*' /proc/[0-9]*/environ 2>/dev/null
        grep -sao 'AXERONDIR=[A-Za-z0-9._/-]*' /proc/[0-9]*/environ 2>/dev/null
        for p in /proc/[0-9]*; do
          read -r stat < "@p/stat" 2>/dev/null || continue
          rest=@{stat##*) }
          set -- @rest
          [ "@1" = "Z" ] && continue
          printf 'AXT|%s|%s|%s|%s\n' "@{p##*/}" "@2" "@3" "@4"
        done
    """.trimIndent().replace('@', '$')

    private val INSTALL_SCRIPT: String = """
        set -e
        root="§1"
        id="§2"
        zip="§3"
        prefix="§4"
        base=§(dirname "§root")
        staging="§root/.§id.installing"
        tmp="§root/.§id.unzip"
        target="§root/§id"
        backup="§root/.§id.backup"
        work="§base/cache/install"
        cleanup() { rm -rf "§staging" "§tmp" "§work"; }
        trap cleanup EXIT
        rm -rf "§staging" "§tmp" "§work" "§backup"
        mkdir -p "§staging" "§tmp" "§work"
        unzip -o "§zip" -d "§tmp" >/dev/null 2>&1
        if [ -n "§prefix" ]; then
          src="§tmp/§prefix"
        else
          src="§tmp"
        fi
        if [ ! -f "§src/module.prop" ]; then
          echo "module.prop missing after extraction" >&2
          exit 2
        fi
        if find "§src" -type l 2>/dev/null | grep -q .; then
          echo "plugin contains symbolic links" >&2
          exit 5
        fi

        # Magisk-style helpers a customize.sh may call. Only the common subset is provided; a
        # script that needs the rest fails loudly instead of silently skipping its work.
        ui_print() { echo "§@"; }
        print_title() {
          ui_print " $1 "
          [ -n "§2" ] && ui_print " §2 "
        }
        abort() { echo "! §@" >&2; exit 1; }
        grep_prop() { grep -m1 "^§1=" "§2" 2>/dev/null | cut -d= -f2- | tr -d '\r'; }
        grep_get_prop() {
          result=§(grep_prop "§@")
          if [ -z "§result" ]; then getprop "§1"; else echo "§result"; fi
        }
        api_level_arch_detect() {
          API=§(grep_get_prop ro.build.version.sdk)
          ABI=§(grep_get_prop ro.product.cpu.abi)
          case "§ABI" in
            arm64-v8a) ARCH=arm64; ABI32=armeabi-v7a; IS64BIT=true ;;
            x86_64) ARCH=x64; ABI32=x86; IS64BIT=true ;;
            armeabi-v7a) ARCH=arm; ABI32=armeabi-v7a; IS64BIT=false ;;
            x86) ARCH=x86; ABI32=x86; IS64BIT=false ;;
            riscv64) ARCH=riscv64; ABI32=riscv32; IS64BIT=true ;;
            *) ARCH="§ABI"; ABI32="§ABI"; IS64BIT=false ;;
          esac
        }
        set_perm() {
          chown "§2":"§3" "§1" 2>/dev/null || true
          chmod "§4" "§1" || return 1
          [ -n "§5" ] && chcon "§5" "§1" 2>/dev/null || true
          return 0
        }
        set_perm_recursive() {
          find "§1" -type d 2>/dev/null | while read -r dir; do set_perm "§dir" "§2" "§3" "§4" "§6"; done
          find "§1" -type f 2>/dev/null | while read -r file; do set_perm "§file" "§2" "§3" "§5" "§6"; done
        }
        export AXERON=true
        export HOSTNAME=axeron
        export AXERONDIR="§base"
        export AXERONBIN="§base/bin"
        export AXERONXBIN="§base/xbin"
        export AXERONVER=30000
        export AXERON_PLUGIN="§id"
        export MODPATH="§staging"
        export TMPDIR="§work"
        export ZIPFILE="§zip"
        export BOOTMODE=true
        export PATH="§staging/system/bin:§base/xbin:§base/bin:§PATH"
        api_level_arch_detect

        cp "§src/module.prop" "§staging/module.prop"
        MODID=§(grep_prop id "§staging/module.prop" || true)
        MODNAME=§(grep_prop name "§staging/module.prop" || true)
        MODAUTH=§(grep_prop author "§staging/module.prop" || true)
        export MODID MODNAME MODAUTH
        if [ -f "§src/customize.sh" ]; then cp "§src/customize.sh" "§staging/customize.sh"; fi
        if [ -f "§staging/customize.sh" ] && grep -q '^SKIPUNZIP=1§' "§staging/customize.sh"; then
          ui_print "- SKIPUNZIP=1, customize.sh owns extraction"
        else
          ui_print "- Extracting plugin files"
          cp -R "§src/." "§staging/"
          rm -rf "§staging/META-INF"
        fi
        chmod -R 755 "§staging" 2>/dev/null || true

        if [ -f "§staging/customize.sh" ]; then
          ui_print "- Running customize.sh"
          cd "§work" || exit 1
          . "§staging/customize.sh"
        fi
        rm -rf "§staging/system/placeholder" "§staging/customize.sh" \
          "§staging/README.md" "§staging"/.git*
        if [ ! -f "§staging/module.prop" ]; then
          echo "customize.sh removed module.prop" >&2
          exit 6
        fi
        size_kb=§(du -sk "§staging" 2>/dev/null | cut -f1)
        if [ -n "§size_kb" ] && [ "§size_kb" -gt 204800 ]; then
          echo "extracted plugin exceeds 200 MB" >&2
          exit 4
        fi

        : > "§staging/update"
        rm -rf "§base/plugins_update/§id"
        mkdir -p "§base/plugins_update/§id"
        : > "§base/plugins_update/§id/update_install"

        if [ -d "§target" ]; then mv "§target" "§backup"; fi
        if ! mv "§staging" "§target"; then
          if [ -d "§backup" ]; then mv "§backup" "§target"; fi
          exit 3
        fi
        rm -rf "§backup"
        chmod -R 755 "§target" 2>/dev/null || true
        trap - EXIT
        cleanup
        echo "OK"
    """.trimIndent().replace('§', '$')
}
