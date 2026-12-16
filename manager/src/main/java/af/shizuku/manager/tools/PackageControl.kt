package af.shizuku.manager.tools

import android.annotation.SuppressLint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

/**
 * Package actions executed through the ShizukuX server.
 *
 * This is the shell-equivalent of AxManager's `PackageControl`: the same `am` / `pm` / `cmd`
 * operations, but without depending on an Axeron server or its `Axsh`. What shell cannot do is
 * returned as an [Outcome] instead of being silently skipped.
 */
object PackageControl {

    data class Outcome(
        val ok: Boolean,
        val partial: Boolean = false,
        val needsRoot: Boolean = false,
        val serverOff: Boolean = false,
        val error: String? = null
    )

    data class AppOpState(val packageMode: String?, val uidMode: String?) {
        val uidOverrides: Boolean get() = uidMode != null && uidMode != "default"
        val effective: String? get() = if (uidOverrides) uidMode else packageMode
    }

    private val PACKAGE_NAME = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")
    private val APP_OP_LINE = Regex("^\\s*(Uid mode: )?([A-Z0-9_]+|MIUIOP\\(\\d+\\)): ([a-z]+)")
    private val MIUI_OP_NAME = Regex("^MIUIOP\\((\\d+)\\)$")

    fun userIdOf(uid: Int): Int = uid / 100_000

    fun isValidPackage(packageName: String): Boolean = PACKAGE_NAME.matches(packageName)

    suspend fun forceStop(pkg: String, userId: Int): Outcome =
        command("am", "force-stop", "--user", "$userId", pkg)

    suspend fun clearData(pkg: String, userId: Int): Outcome =
        command("pm", "clear", "--user", "$userId", pkg)

    suspend fun setPermission(pkg: String, userId: Int, permission: String, grant: Boolean): Outcome =
        command("pm", if (grant) "grant" else "revoke", "--user", "$userId", pkg, permission)

    suspend fun setAppOp(pkg: String, userId: Int, op: String, mode: String): Outcome =
        command("cmd", "appops", "set", "--user", "$userId", pkg, op, mode)

    suspend fun setUidAppOp(pkg: String, userId: Int, op: String, mode: String): Outcome =
        command("cmd", "appops", "set", "--user", "$userId", "--uid", pkg, op, mode)

    suspend fun setAppOpMode(
        pkg: String,
        userId: Int,
        op: String,
        mode: String,
        clearUidOverride: Boolean
    ): Outcome {
        val outcome = setAppOp(pkg, userId, op, mode)
        if (!outcome.ok || !clearUidOverride) return outcome
        return setUidAppOp(pkg, userId, op, "default")
    }

    suspend fun setBatteryExempt(pkg: String, exempt: Boolean): Outcome =
        command("cmd", "deviceidle", "whitelist", (if (exempt) "+" else "-") + pkg)

    suspend fun isBatteryExempt(pkg: String): Boolean? {
        val result = shell("cmd", "deviceidle", "whitelist")
        if (!result.ok) return null
        return result.stdout.lineSequence().any { line ->
            line.trim().removePrefix("+").substringAfterLast(',') == pkg
        }
    }

    suspend fun setEnabled(pkg: String, userId: Int, enabled: Boolean): Outcome =
        command("pm", if (enabled) "enable" else "disable-user", "--user", "$userId", pkg)

    /**
     * Removes the package. A system app is removed for [userId] only; a user app is removed for
     * all users unless [keepData] keeps its data. `cmd package install-existing` can restore a
     * system app.
     */
    suspend fun uninstall(pkg: String, userId: Int, systemApp: Boolean, keepData: Boolean): Outcome {
        val args = buildList {
            addAll(listOf("pm", "uninstall"))
            if (keepData) add("-k")
            if (systemApp) addAll(listOf("--user", "$userId"))
            add(pkg)
        }
        return command(args)
    }

    /**
     * Shell can only clear the external cache (`Android/data/<pkg>/cache`); the app's internal
     * `cache` / `code_cache` are private and need root. The result is marked [Outcome.partial]
     * when only the external part was reachable.
     */
    @SuppressLint("SdCardPath")
    suspend fun clearCache(pkg: String, userId: Int): Outcome {
        if (!isValidPackage(pkg)) return Outcome(false, error = "invalid package name")
        val root = isRoot()
        val dirs = buildList {
            if (root == true) {
                listOf("/data/user/$userId", "/data/user_de/$userId").forEach { base ->
                    add("$base/$pkg/cache")
                    add("$base/$pkg/code_cache")
                }
            }
            add("/storage/emulated/$userId/Android/data/$pkg/cache")
        }
        // Keep the directories: apps expect their cache dir to exist.
        val script = dirs.joinToString("; ") {
            "[ -d '$it' ] && find '$it' -mindepth 1 -delete"
        } + "; exit 0"
        val outcome = command("sh", "-c", script)
        return if (outcome.ok && root != true) outcome.copy(partial = true) else outcome
    }

    suspend fun appOps(pkg: String, userId: Int): Map<String, AppOpState>? {
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) return null
        val result = shell("cmd", "appops", "get", "--user", "$userId", pkg)
        if (!result.ok) return null
        return parseAppOps(result.stdout)
    }

    internal fun parseAppOps(output: String): Map<String, AppOpState> {
        val packageModes = HashMap<String, String>()
        val uidModes = HashMap<String, String>()
        output.lineSequence().forEach { line ->
            val match = APP_OP_LINE.find(line) ?: return@forEach
            val (uidPrefix, rawName, mode) = match.destructured
            val op = MIUI_OP_NAME.find(rawName)?.groupValues?.get(1) ?: rawName
            (if (uidPrefix.isNotEmpty()) uidModes else packageModes)[op] = mode
        }
        return (packageModes.keys + uidModes.keys).associateWith {
            AppOpState(packageModes[it], uidModes[it])
        }
    }

    private suspend fun isRoot(): Boolean? = withContext(Dispatchers.IO) {
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) null
        else runCatching { Shizuku.getUid() == 0 }.getOrNull()
    }

    private suspend fun command(vararg argv: String): Outcome = command(argv.toList())

    private suspend fun command(argv: List<String>): Outcome {
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            return Outcome(false, serverOff = true, error = "Shizuku service is not running")
        }
        val result = PrivilegedShell.run(argv)
        // `am`/`pm` frequently exit 0 even when the framework rejected the call and printed an
        // exception (SecurityException, IllegalArgumentException). Treat those as failures instead
        // of reporting a fake success; check stderr too because some commands only write there.
        val printedFailure = (result.stdout + "\n" + result.stderr).lineSequence().any {
            it.startsWith("Failure") ||
                it.startsWith("Failed") ||
                it.startsWith("Error") ||
                it.startsWith("Exception occurred") ||
                it.startsWith("java.lang.") ||
                it.contains("Permission Denial")
        }
        if (result.ok && !printedFailure) return Outcome(true)

        val message = result.errorText
        val denied = message.contains("SecurityException") ||
            message.contains("Permission Denial") ||
            message.contains("Permission denied") ||
            message.contains("not allowed", ignoreCase = true)
        return Outcome(
            ok = false,
            needsRoot = denied && isRoot() == false,
            error = message.lines().takeLast(3).joinToString("\n").take(300)
        )
    }
}
