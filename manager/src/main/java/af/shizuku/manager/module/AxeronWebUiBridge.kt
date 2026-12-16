package af.shizuku.manager.module

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import af.shizuku.manager.R
import af.shizuku.manager.tools.PrivilegedShell
import af.shizuku.manager.tools.ShellResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Shell and file primitives shared by the `Axeron` and `ksu` bridges.
 *
 * Commands run through ShizukuX's privileged shell with the plugin directory as cwd and the
 * same environment AxManager exports, so a plugin page behaves like its shell scripts. File
 * API paths are confined to the plugin directory: the bridge exists for the plugin's own UI,
 * not as a general file browser for whatever page happens to be loaded. `exec`'s `cwd` option
 * is not confined (AxManager allows any directory, and the command itself already has exec
 * reach).
 */
internal class WebUiShell(
    private val storage: AxeronStorage,
    val dirName: String,
    private val pluginName: String,
    private val version: String?,
    private val versionCode: Long?,
    private val author: String?,
    private val description: String?,
    private val webView: WebView,
    private val context: Context,
    private val onExit: () -> Unit,
    private val onFullScreen: (Boolean) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val rootPath: String =
        AxeronPluginManager.roots.first { it.storage == storage }.plugins
    private val basePath: String = rootPath.removeSuffix("/plugins")
    val pluginDir: String = "$rootPath/$dirName"

    // ===============================
    // Shell
    // ===============================

    fun execute(command: String, options: String?): ShellResult = runBlocking(Dispatchers.IO) {
        executeAsync(command, options)
    }

    suspend fun executeAsync(command: String, options: String?): ShellResult {
        val opts = options?.takeIf { it.isNotBlank() }
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
        // AxManager runs `cd ${cwd};` for any path; the page already has exec reach, so the
        // working directory is not confined to the plugin directory (file APIs stay confined).
        val cwd = opts?.optString("cwd").orEmpty().trim().takeIf { it.isNotEmpty() && !it.contains('\n') }
            ?.let { if (it.startsWith("/")) it else "$pluginDir/$it" }

        // AxManager's commands reach a shell as `sh -c "<command>"`: the outer shell (the
        // axeron server's session, which has the AXERON* variables) expands `$VARS` once more
        // before the command runs. AxManager plugins rely on it — `$VAR` is expanded by the
        // outer shell, `\$VAR` reaches the command's own shell. Same two layers here: the
        // outer sh gets the Axeron environment, the inner text is what sits in double quotes.
        val outerEnv = buildString {
            append("export AXERON=true\n")
            append("export HOSTNAME=axeron\n")
            append("export AXERONDIR=").append(quote(basePath)).append('\n')
            append("export AXERONBIN=").append(quote("$basePath/bin")).append('\n')
            append("export AXERONXBIN=").append(quote("$basePath/xbin")).append('\n')
            append("export AXERONVER=30000\n")
            append("export AXERON_PLUGIN=").append(quote(dirName)).append('\n')
            append("export TMPDIR=").append(quote("$basePath/cache")).append('\n')
            append("export PATH=")
                .append(quote("$pluginDir/system/bin:$basePath/xbin:$basePath/bin:"))
                .append("\"\$PATH\"\n")
        }
        val inner = buildString {
            append("cd ").append(quote(pluginDir)).append(" || exit 127\n")
            append("mkdir -p ").append(quote("$basePath/cache")).append(" 2>/dev/null || true\n")
            append("export AXERON=true\n")
            append("export HOSTNAME=axeron\n")
            append("export AXERONDIR=").append(quote(dqEscape(basePath))).append('\n')
            append("export AXERONBIN=").append(quote(dqEscape("$basePath/bin"))).append('\n')
            append("export AXERONXBIN=").append(quote(dqEscape("$basePath/xbin"))).append('\n')
            append("export AXERONVER=30000\n")
            append("export AXERON_PLUGIN=").append(quote(dqEscape(dirName))).append('\n')
            append("export TMPDIR=").append(quote(dqEscape("$basePath/cache"))).append('\n')
            append("export PATH=")
                .append(quote(dqEscape("$pluginDir/system/bin:$basePath/xbin:$basePath/bin:")))
                .append(":\$PATH\n")
            if (cwd != null) append("cd ").append(quote(dqEscape(cwd))).append(" || exit 127\n")
            opts?.optJSONObject("env")?.let { env ->
                env.keys().forEach { key ->
                    if (!ENV_KEY.matches(key)) return@forEach
                    // Values stay literal: escaped for the outer double-quoted layer.
                    append("export ").append(key).append('=')
                        .append(quote(dqEscape(env.optString(key)))).append('\n')
                }
            }
            append(cmdEscape(command))
        }
        val script = outerEnv + "sh -c \"" + inner + "\"\n"
        return PrivilegedShell.run(
            listOf("sh", "-c", script),
            timeoutMs = 120_000,
            maxOutputChars = 256 * 1024
        )
    }

    /** Runs [block] off the WebView thread and calls back into the page when it finishes. */
    fun executeWithCallback(command: String, options: String?, callback: String) {
        val fn = callback.takeIf { JS_FUNCTION.matches(it) } ?: return
        scope.launch {
            val result = executeAsync(command, options)
            val js = "(function(){var f=window[${JSONObject.quote(fn)}];" +
                "if(typeof f!=='function')return;" +
                "try{f(${result.exitCode}," +
                "${JSONObject.quote(result.stdout)},${JSONObject.quote(result.stderr)});}" +
                "catch(e){console.error(e);}})();"
            webView.post { runCatching { webView.evaluateJavascript(js, null) } }
        }
    }

    /**
     * KernelSU's `ksu.spawn` contract (same as AxManager): chunks on `child.stdout.emit("data")`
     * and `child.stderr.emit("data")`, then `error` (with `exitCode`) before `exit` for a
     * non-zero status. The whole output is emitted as a single chunk per stream.
     */
    fun executeSpawn(command: String, args: String?, options: String?, callback: String) {
        val fn = callback.takeIf { JS_FUNCTION.matches(it) } ?: return
        val argv = runCatching { JSONArray(args.orEmpty().ifBlank { "[]" }) }
            .getOrElse { JSONArray() }
        val full = buildString {
            append(command)
            for (i in 0 until argv.length()) {
                // Arguments are literals: escaped so the outer shell leaves them alone.
                append(' ').append(quote(dqEscape(argv.optString(i))))
            }
        }
        scope.launch {
            val result = executeAsync(full, options)
            val code = result.exitCode
            val js = buildString {
                append("(function(){var c=window[")
                append(JSONObject.quote(fn))
                append("];if(!c)return;try{")
                append("var o=").append(JSONObject.quote(result.stdout)).append(",e=")
                append(JSONObject.quote(result.stderr)).append(",n=").append(code).append(";")
                append("if(c.stdout&&c.stdout.emit){if(o)c.stdout.emit(\"data\",o);}else if(o){c.emit(\"stdout\",o);}")
                append("if(c.stderr&&c.stderr.emit){if(e)c.stderr.emit(\"data\",e);}else if(e){c.emit(\"stderr\",e);}")
                append("if(n!==0){var err=new Error(e||(\"exit code \"+n));err.exitCode=n;err.message=e;c.emit(\"error\",err);}")
                append("c.emit(\"exit\",n);")
                append("}catch(x){console.error(x);}})();")
            }
            webView.post { runCatching { webView.evaluateJavascript(js, null) } }
        }
    }

    // ===============================
    // Files (plugin directory only)
    // ===============================

    fun readFile(path: String): String {
        val resolved = resolve(path) ?: return ""
        val result = runBlocking(Dispatchers.IO) {
            PrivilegedShell.run(
                listOf("sh", "-c", "base64 ${quote(resolved)}"),
                timeoutMs = 30_000,
                maxOutputChars = 16 * 1024 * 1024
            )
        }
        if (!result.ok || result.stdout.contains("[output truncated]")) return ""
        return runCatching {
            String(android.util.Base64.decode(result.stdout, android.util.Base64.DEFAULT), Charsets.UTF_8)
        }.getOrDefault("")
    }

    fun writeFile(path: String, content: String): Boolean {
        val resolved = resolve(path) ?: return false
        val result = runBlocking(Dispatchers.IO) {
            PrivilegedShell.runWithInput(
                argv = listOf("sh", "-c", "mkdir -p $(dirname ${quote(resolved)}) && cat > ${quote(resolved)}"),
                openInput = { ByteArrayInputStream(content.toByteArray(Charsets.UTF_8)) },
                timeoutMs = 60_000
            )
        }
        return result.ok
    }

    fun listFile(path: String): String {
        val resolved = resolve(path) ?: return "[]"
        val result = runBlocking(Dispatchers.IO) {
            PrivilegedShell.run(
                listOf("sh", "-c", "ls -1 ${quote(resolved)} 2>/dev/null"),
                timeoutMs = 15_000
            )
        }
        if (!result.ok) return "[]"
        val names = JSONArray()
        result.stdout.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.forEach(names::put)
        return names.toString()
    }

    fun removeFile(path: String): Boolean {
        val resolved = resolve(path) ?: return false
        if (resolved == pluginDir) return false
        return runBlocking(Dispatchers.IO) {
            PrivilegedShell.run(
                listOf("sh", "-c", "rm -rf ${quote(resolved)}"),
                timeoutMs = 30_000
            )
        }.ok
    }

    fun moveFile(src: String, dest: String): Boolean = transfer(src, dest, "mv")

    fun copyFile(src: String, dest: String): Boolean = transfer(src, dest, "cp -a")

    private fun transfer(src: String, dest: String, verb: String): Boolean {
        val from = resolve(src) ?: return false
        val to = resolve(dest) ?: return false
        return runBlocking(Dispatchers.IO) {
            PrivilegedShell.run(
                listOf("sh", "-c", "$verb ${quote(from)} ${quote(to)}"),
                timeoutMs = 60_000
            )
        }.ok
    }

    /** Absolute paths must stay inside the plugin; relative paths are joined to it. */
    private fun resolve(path: String): String? {
        if (path.isBlank()) return pluginDir
        val candidate = if (path.startsWith("/")) File(path) else File(pluginDir, path)
        val canonical = runCatching { candidate.canonicalPath }.getOrNull() ?: return null
        if (canonical.contains('\n')) return null
        return if (canonical == pluginDir || canonical.startsWith("$pluginDir/")) canonical else null
    }

    /** Writes raw bytes to a plugin-dir file (`ksu.fileOutputStream().close`). */
    fun writeBytes(path: String, bytes: ByteArray, append: Boolean): Boolean {
        val resolved = resolve(path) ?: return false
        val op = if (append) ">>" else ">"
        val result = runBlocking(Dispatchers.IO) {
            PrivilegedShell.runWithInput(
                argv = listOf(
                    "sh", "-c",
                    "mkdir -p $(dirname ${quote(resolved)}) && cat $op ${quote(resolved)}"
                ),
                openInput = { ByteArrayInputStream(bytes) },
                timeoutMs = 60_000
            )
        }
        return result.ok
    }

    // ===============================
    // Packages (KernelSU / AxManager package APIs, backed by the app's PackageManager)
    // ===============================

    private val installedApps: List<PackageInfo> by lazy {
        runCatching { context.packageManager.getInstalledPackages(0) }.getOrDefault(emptyList())
    }
    private val installedByName: Map<String, PackageInfo> by lazy {
        installedApps.associateBy { it.packageName }
    }
    private val labelCache = ConcurrentHashMap<String, String>()
    private val iconCache = ConcurrentHashMap<String, String>()

    private fun labelOf(pkg: PackageInfo): String = labelCache.getOrPut(pkg.packageName) {
        runCatching { pkg.applicationInfo?.loadLabel(context.packageManager)?.toString() }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: pkg.packageName
    }

    fun listPackages(type: String): String {
        val want = type.lowercase()
        val names = installedApps.asSequence()
            .filter { pkg ->
                val flags = pkg.applicationInfo?.flags ?: 0
                when (want) {
                    "system" -> (flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    "user" -> (flags and ApplicationInfo.FLAG_SYSTEM) == 0
                    else -> true
                }
            }
            .map { it.packageName }
            .sorted()
            .toList()
        return JSONArray(names).toString()
    }

    fun getPackagesInfo(packageNamesJson: String): String {
        val names = runCatching { JSONArray(packageNamesJson) }.getOrNull() ?: return "[]"
        val out = JSONArray()
        for (i in 0 until names.length()) {
            val name = names.optString(i)
            val info = installedByName[name]
            val obj = JSONObject()
            obj.put("packageName", name)
            if (info != null) {
                obj.put("versionName", info.versionName ?: "")
                obj.put("versionCode", PackageInfoCompat.getLongVersionCode(info))
                obj.put("appLabel", labelOf(info))
                obj.put(
                    "isSystem",
                    ((info.applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM) != 0
                )
                obj.put("uid", info.applicationInfo?.uid ?: JSONObject.NULL)
            } else {
                obj.put("error", "Package not found or inaccessible")
            }
            out.put(obj)
        }
        return out.toString()
    }

    fun getPackagesIcons(packageNamesJson: String, size: Int): String {
        val names = runCatching { JSONArray(packageNamesJson) }.getOrNull() ?: return "[]"
        val out = JSONArray()
        for (i in 0 until names.length()) {
            val name = names.optString(i)
            val obj = JSONObject()
            obj.put("packageName", name)
            obj.put("icon", iconDataUri(name, size))
            out.put(obj)
        }
        return out.toString()
    }

    private fun iconDataUri(name: String, size: Int): String {
        val px = size.coerceIn(16, 512)
        val key = "$name@$px"
        return iconCache.getOrPut(key) {
            runCatching {
                val drawable = context.packageManager.getApplicationIcon(name)
                val bitmap = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                drawable.setBounds(0, 0, px, px)
                drawable.draw(canvas)
                val out = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                bitmap.recycle()
                "data:image/png;base64," +
                    android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
            }.getOrDefault("")
        }
    }

    // ===============================
    // Misc
    // ===============================

    fun toast(message: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    fun fullScreen(enable: Boolean) {
        Handler(Looper.getMainLooper()).post { onFullScreen(enable) }
    }

    fun exit() {
        Handler(Looper.getMainLooper()).post { onExit() }
    }

    fun moduleInfo(): String = JSONObject().apply {
        put("id", dirName)
        put("name", pluginName)
        put("version", version.orEmpty())
        put("versionCode", versionCode ?: 0L)
        put("author", author.orEmpty())
        put("description", description.orEmpty())
        put("moduleDir", pluginDir)
        put("storage", storage.name.lowercase())
        put("axeronPlugin", 30000)
    }.toString()

    fun createShortcut(): Boolean {
        val shortcut = ShortcutInfoCompat.Builder(context, "axeron-webui-$dirName")
            .setShortLabel(pluginName)
            .setLongLabel(pluginName)
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(
                Intent(context, AxeronWebUiActivity::class.java)
                    .setAction(Intent.ACTION_VIEW)
                    .putExtra("storage", storage.name)
                    .putExtra("dir", dirName)
                    .putExtra("name", pluginName)
            )
            .build()
        return runCatching {
            ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
        }.getOrDefault(false)
    }

    companion object {
        private val ENV_KEY = Regex("[A-Za-z_][A-Za-z0-9_]*")
        private val JS_FUNCTION = Regex("[A-Za-z_$][A-Za-z0-9_$.]*")

        fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

        /**
         * Escapes a literal for the outer double-quoted layer of `executeAsync`: the outer shell
         * turns `\$` into `$`, so a value that must stay literal gets each of `\ $ ` "` prefixed.
         */
        fun dqEscape(value: String): String = buildString(value.length + 8) {
            for (c in value) {
                if (c == '\\' || c == '$' || c == '`' || c == '"') append('\\')
                append(c)
            }
        }

        /**
         * Escapes a command for the same layer without changing AxManager's semantics: `$VAR`
         * still expands in the outer shell and `\$VAR` still reaches the command's own shell.
         * Quotes and backticks are escaped so they are handled by the command's shell instead.
         */
        fun cmdEscape(command: String): String = buildString(command.length + 8) {
            for (c in command) {
                if (c == '"' || c == '`') append('\\')
                append(c)
            }
        }
    }
}

/** `window.Axeron`: AxManager's own bridge shape. */
internal class AxeronBridge(private val shell: WebUiShell) {

    @JavascriptInterface
    fun exec(command: String, options: String?): String {
        val result = shell.execute(command, options)
        return JSONObject().apply {
            put("errno", result.exitCode)
            put("stdout", result.stdout)
            put("stderr", result.stderr)
        }.toString()
    }

    @JavascriptInterface
    fun exec(command: String, options: String?, callbackFunc: String) {
        shell.executeWithCallback(command, options, callbackFunc)
    }

    @JavascriptInterface
    fun toast(message: String) = shell.toast(message)

    @JavascriptInterface
    fun moduleInfo(): String = shell.moduleInfo()

    @JavascriptInterface
    fun version(): String = "30000"
}

/** `window.ksu`: the subset of KernelSU's WebUI bridge plugins actually call. */
internal class KsuBridge(private val shell: WebUiShell) {

    @JavascriptInterface
    fun exec(command: String): String {
        // AxManager folds stderr into the return value when present (same as exec in a shell).
        val result = shell.execute(command, null)
        return if (result.stderr.isNotBlank()) "${result.stdout}\n${result.stderr}" else result.stdout
    }

    @JavascriptInterface
    fun exec(command: String, callbackFunc: String) {
        shell.executeWithCallback(command, null, callbackFunc)
    }

    @JavascriptInterface
    fun exec(command: String, options: String?, callbackFunc: String) {
        shell.executeWithCallback(command, options, callbackFunc)
    }

    @JavascriptInterface
    fun spawn(command: String, args: String?, options: String?, callbackFunc: String) {
        shell.executeSpawn(command, args, options, callbackFunc)
    }

    @JavascriptInterface
    fun toast(message: String) = shell.toast(message)

    @JavascriptInterface
    fun fullScreen(enable: Boolean) = shell.fullScreen(enable)

    @JavascriptInterface
    fun exit() = shell.exit()

    @JavascriptInterface
    fun moduleInfo(): String = shell.moduleInfo()

    @JavascriptInterface
    fun createShortcut(): Boolean = shell.createShortcut()

    @JavascriptInterface
    fun listFile(path: String): String = shell.listFile(path)

    @JavascriptInterface
    fun readFile(path: String): String = shell.readFile(path)

    @JavascriptInterface
    fun writeFile(path: String, content: String): Boolean = shell.writeFile(path, content)

    @JavascriptInterface
    fun removeFile(path: String): Boolean = shell.removeFile(path)

    @JavascriptInterface
    fun moveFile(src: String, dest: String): Boolean = shell.moveFile(src, dest)

    @JavascriptInterface
    fun copyFile(src: String, dest: String): Boolean = shell.copyFile(src, dest)

    /** No system-bar CSS is generated; the page's own safe-area CSS still applies. */
    @JavascriptInterface
    fun enableInsets(enable: Boolean) = Unit

    @JavascriptInterface
    fun open(path: String): String = if (shell.readFile(path).isNotEmpty()) "0" else "-1"

    @JavascriptInterface
    fun getPackagesIcons(packageNamesJson: String, size: Int): String =
        shell.getPackagesIcons(packageNamesJson, size)

    @JavascriptInterface
    fun getPackagesInfo(packageNamesJson: String): String =
        shell.getPackagesInfo(packageNamesJson)

    @JavascriptInterface
    fun listPackages(type: String): String = shell.listPackages(type)

    private val fileOutputStream = FileOutputStreamInterface(shell)

    @JavascriptInterface
    fun fileOutputStream(): FileOutputStreamInterface = fileOutputStream
}

/**
 * `ksu.fileOutputStream()`: files written in chunks. Bytes are buffered per stream and written
 * through the privileged shell when the stream is closed (the bridge itself runs as the app uid).
 */
internal class FileOutputStreamInterface(private val shell: WebUiShell) {

    private class Entry(val path: String, val append: Boolean) {
        val out = ByteArrayOutputStream()
    }

    private val streams = ConcurrentHashMap<String, Entry>()

    @JavascriptInterface
    fun open(path: String, append: Boolean): String {
        if (path.isBlank() || path.contains('\n')) return ""
        val id = UUID.randomUUID().toString()
        streams[id] = Entry(path, append)
        return id
    }

    @JavascriptInterface
    fun open(path: String): String = open(path, false)

    @JavascriptInterface
    fun write(id: String, base64: String): Boolean = runCatching {
        val entry = streams[id] ?: return false
        val bytes = android.util.Base64.decode(base64, android.util.Base64.DEFAULT)
        synchronized(entry) { entry.out.write(bytes) }
        true
    }.getOrDefault(false)

    @JavascriptInterface
    fun writeByte(id: String, b: Int): Boolean = runCatching {
        val entry = streams[id] ?: return false
        synchronized(entry) { entry.out.write(b) }
        true
    }.getOrDefault(false)

    @JavascriptInterface
    fun flush(id: String): Boolean = streams.containsKey(id)

    /** Writes the buffered bytes; true only once the privileged shell has the whole file. */
    @JavascriptInterface
    fun close(id: String): Boolean {
        val entry = streams.remove(id) ?: return false
        val bytes = synchronized(entry) { entry.out.toByteArray() }
        return shell.writeBytes(entry.path, bytes, entry.append)
    }

    fun closeAll() {
        streams.clear()
    }
}