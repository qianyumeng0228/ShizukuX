package af.shizuku.manager.module

import android.net.Uri
import android.os.ParcelFileDescriptor
import android.webkit.JavascriptInterface
import android.webkit.WebView
import moe.shizuku.server.IShizukuService
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.io.BufferedInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

/**
 * Shell bridge exposed to a module's local WebUI as `window.Shizuku`.
 *
 * The protocol is byte-compatible with the one Shevery / Nightzuku modules were written
 * against, because that is the de-facto standard for third-party ADB module WebUIs:
 *
 *   getModuleInfo(): JSON { ok, id, name, version, versionCode, author, enabled, webRoot,
 *                          moduleDir, accessMode, trusted, background, permissions{...} }
 *   exec(command): JSON { ok, exitCode, stdout, stderr, timedOut }
 *   execWithOptions(command, optionsJson): same shape, plus timeoutSeconds / stdin / cwd / env
 *   download(url, relativeWebPath): JSON { ok, url, path, bytes } | { ok:false, error }
 *
 * Failure shape mirrors the reference implementation: `exitCode = -1` for a rejected or
 * failed call, `124` for a timeout, so a page that checks `result.ok` keeps working.
 *
 * Every entry point re-validates the calling page: the WebView must currently sit on a
 * `file:` URL inside this module's web root, otherwise the call is denied. That closes the
 * "another page navigated into the module frame and inherited the bridge" hole.
 */
class ModuleJsBridge(
    private val module: AdbModule,
    private val webView: WebView,
    /**
     * Opens this manager's own module settings, offered to pages that ask via [openSettings].
     * Null when the host has no settings surface, in which case the call reports `ok:false`
     * and the page keeps its manual instructions.
     */
    private val onOpenSettings: (() -> Boolean)? = null
) {

    @JavascriptInterface
    fun getModuleInfo(): String {
        if (!isOriginValid()) return "{}"
        return JSONObject().apply {
            put("ok", true)
            put("id", module.id)
            put("name", module.name)
            put("version", module.version ?: "")
            put("versionCode", module.versionCode ?: 0)
            put("author", module.author ?: "")
            put("enabled", module.enabled)
            put("webRoot", module.webRoot?.absolutePath ?: "")
            put("moduleDir", module.directory.absolutePath)
            put("accessMode", ModuleSettings.getAccessMode().value)
            put("trusted", ModuleSettings.isModuleTrusted(module.id))
            put("background", ModuleSettings.canRunBackground(module))
            put("permissions", JSONObject().apply {
                put("action", ModuleSettings.canRunAction(module))
                put("service", ModuleSettings.canRunService(module))
                put("webBridge", isBridgePermitted())
                put("webNetwork", ModuleSettings.canUseWebNetwork(module))
                put("webDownload", ModuleSettings.canDownloadWebFiles(module))
                put("declaresShellBridge", module.declaresShellBridge)
            })
        }.toString()
    }

    /**
     * Opens the manager's module settings from the page.
     *
     * A page that finds itself without the permission it needs has nowhere to send the user: it
     * can only print "go back to the module list, then top-right ⚙". This gives it a real door,
     * so the settings that grant the permission are one tap away from the page that lacks it.
     */
    @JavascriptInterface
    fun openSettings(): String {
        if (!isOriginValid()) {
            return JSONObject().apply {
                put("ok", false)
                put("error", "Permission denied: Origin mismatch.")
            }.toString()
        }
        val opened = onOpenSettings?.invoke() ?: false
        return JSONObject().apply {
            put("ok", opened)
            put("accessMode", ModuleSettings.getAccessMode().value)
        }.toString()
    }

    @JavascriptInterface
    fun exec(command: String): String {
        if (!isOriginValid()) return shellError("Permission denied: Origin mismatch.")
        return execInternal(command, ExecOptions())
    }

    @JavascriptInterface
    fun execWithOptions(command: String, optionsJson: String): String {
        if (!isOriginValid()) return shellError("Permission denied: Origin mismatch.")
        return try {
            execInternal(command, parseExecOptions(optionsJson))
        } catch (e: Exception) {
            shellError(e.message ?: "Invalid exec options.")
        }
    }

    @JavascriptInterface
    fun download(url: String, relativeWebPath: String): String {
        if (!isOriginValid()) {
            return JSONObject().apply {
                put("ok", false)
                put("url", url)
                put("path", relativeWebPath)
                put("error", "Permission denied: Origin mismatch.")
            }.toString()
        }
        val result = JSONObject()
        return try {
            ensureDownloadAllowed()
            val outFile = resolveWebFile(relativeWebPath)
            val bytes = downloadHttpsToFile(url, outFile)
            result.apply {
                put("ok", true)
                put("url", url)
                put("path", relativeWebPath)
                put("bytes", bytes)
            }.toString()
        } catch (e: Exception) {
            result.apply {
                put("ok", false)
                put("url", url)
                put("path", relativeWebPath)
                put("error", e.message ?: "Download failed.")
            }.toString()
        }
    }

    private fun isBridgePermitted(): Boolean {
        return module.enabled &&
            ModuleSettings.canExposeWebBridge(module) &&
            (module.declaresShellBridge || ModuleSettings.isModuleTrusted(module.id))
    }

    private fun execInternal(command: String, options: ExecOptions): String {
        if (command.isBlank()) return shellError("Command is blank.")
        if (!module.enabled) return shellError("Module is disabled.")

        if (!module.declaresShellBridge && !ModuleSettings.isModuleTrusted(module.id)) {
            return shellError("Permission denied: module.prop must declare usesShellBridge=true.")
        }
        if (!ModuleSettings.canExposeWebBridge(module)) {
            return shellError("Permission denied: WebUI shell bridge is blocked by module access policy.")
        }

        val binder = try {
            Shizuku.getBinder()
        } catch (_: Exception) {
            null
        } ?: return shellError("Shizuku service is not running.")

        val result = JSONObject()
        return try {
            val service = IShizukuService.Stub.asInterface(binder)
            // SELinux forbids the shell process from reading the manager's private filesDir,
            // so a WebUI command such as `sh "$moduleDir/lib/check.sh"` fails with exit 127
            // on stock devices even though the page can read its own files. Stage the module
            // under /data/local/tmp and rewrite the private path, exactly like action/service.
            val mirror = ModuleRuntimeUtils.buildModuleMirrorPrelude(
                module,
                preserveMutableState = true
            )
            val moduleRootPath = module.directory.absolutePath
            val execRoot = mirror?.let { File(it.first) } ?: module.directory
            val rewrittenCommand = mirror?.let {
                command.replace(moduleRootPath, it.first)
            } ?: command
            val forwardedCwd = mirror?.let {
                options.cwd.replace(moduleRootPath, it.first)
            } ?: options.cwd
            val cwd = resolveModuleDirectory(forwardedCwd, execRoot)
            val env = buildEnvironment(service, cwd, options.extraEnv, mirror?.first)
            val wrappedCommand = buildString {
                if (mirror != null) append(mirror.second)
                append("cd ").append(shellQuote(cwd.absolutePath)).append(" 2>/dev/null || true\n")
                append(rewrittenCommand)
            }
            val remote = service.newProcess(
                arrayOf("sh", "-c", wrappedCommand),
                env,
                "/data/local/tmp"
            )

            val stdoutPfd = remote.getInputStream()
            val stderrPfd = remote.getErrorStream()
            var stdout = ""
            var stderr = ""
            val stdoutThread = Thread {
                try {
                    stdout = ModuleRuntimeUtils.readStreamTail(stdoutPfd, MAX_OUTPUT_CHARS)
                } catch (_: Exception) {
                }
            }
            val stderrThread = Thread {
                try {
                    stderr = ModuleRuntimeUtils.readStreamTail(stderrPfd, MAX_OUTPUT_CHARS)
                } catch (_: Exception) {
                }
            }
            stdoutThread.start()
            stderrThread.start()

            try {
                ParcelFileDescriptor.AutoCloseOutputStream(remote.getOutputStream()).use { output ->
                    if (options.stdin.isNotEmpty()) {
                        output.write(options.stdin.toByteArray(Charsets.UTF_8))
                        output.flush()
                    }
                }
            } catch (_: Exception) {
            }

            val finished = remote.waitForTimeout(options.timeoutSeconds, TimeUnit.SECONDS.name)
            val exitCode = if (finished) {
                remote.exitValue()
            } else {
                remote.destroy()
                runCatching { stdoutPfd.close() }
                runCatching { stderrPfd.close() }
                EXIT_TIMEOUT
            }
            stdoutThread.join(1000)
            stderrThread.join(1000)

            result.apply {
                put("ok", finished && exitCode == 0)
                put("exitCode", exitCode)
                put("stdout", stdout)
                put("stderr", stderr)
                put("timedOut", !finished)
            }.toString()
        } catch (e: Exception) {
            shellError(e.message ?: "Unknown error")
        }
    }

    /**
     * Module scripts written for Shevery rely on the wider environment it guarantees
     * (`PATH`, `MODPATH`, `ARCH`, `AXERON`), so the bridge reproduces those next to the
     * variables ShizukuX already injects for action/service runs.
     */
    private fun buildEnvironment(
        service: IShizukuService,
        cwd: File,
        extraEnv: Map<String, String>,
        modDirPath: String? = null
    ): Array<String> {
        // One environment builder for both the bridge and the module's own action/service
        // scripts, so a WebUI and a script see the same PATH (including the su shim).
        return ModuleRuntimeUtils.buildModuleEnvironment(
            module = module,
            cwd = cwd,
            extraEnv = extraEnv,
            binDir = ModuleRuntimeUtils.ensureSuShim(service),
            modDirPath = modDirPath
        )
    }

    private fun parseExecOptions(raw: String): ExecOptions {
        if (raw.isBlank()) return ExecOptions()

        val json = JSONObject(raw)
        val timeout = json.optLong("timeoutSeconds", DEFAULT_SCRIPT_SECONDS)
            .coerceIn(MIN_SCRIPT_SECONDS, MAX_SCRIPT_SECONDS)
        val stdin = json.optString("stdin", "")
        require(stdin.length <= MAX_STDIN_CHARS) { "stdin is too large." }

        val cwd = if (json.has("cwd")) json.optString("cwd", "") else ""
        val envJson = json.optJSONObject("env")
        val extraEnv = linkedMapOf<String, String>()
        if (envJson != null) {
            val keys = envJson.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                require(ENV_KEY_REGEX.matches(key)) { "Invalid env key: $key" }
                require(extraEnv.size < MAX_EXTRA_ENV_COUNT) { "Too many env variables." }
                val value = envJson.optString(key, "")
                require(value.length <= MAX_ENV_VALUE_CHARS) { "Env value is too large: $key" }
                extraEnv[key] = value
            }
        }

        return ExecOptions(
            timeoutSeconds = timeout,
            stdin = stdin,
            cwd = cwd,
            extraEnv = extraEnv
        )
    }

    /**
     * The reference implementation reads the WebView URL with a UI-thread hop and a short
     * latch; WebView.url is a UI-thread property and JS interface calls arrive on a binder
     * thread of their own.
     */
    private fun isOriginValid(): Boolean {
        val latch = CountDownLatch(1)
        var currentUrl: String? = null
        webView.post {
            currentUrl = webView.url
            latch.countDown()
        }
        try {
            latch.await(500, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            return false
        }
        val url = currentUrl ?: return false
        val uri = Uri.parse(url)
        if (uri.scheme?.lowercase() != "file") return false
        val path = uri.path ?: return false
        val root = module.webRoot ?: return false
        return runCatching {
            val rootPath = root.canonicalPath
            val filePath = File(path).canonicalPath
            filePath == rootPath || filePath.startsWith(rootPath + File.separator)
        }.getOrDefault(false)
    }

    private fun resolveModuleDirectory(
        relativePath: String,
        root: File = module.directory
    ): File {
        if (relativePath.isBlank() || relativePath == ".") return root
        val raw = relativePath.trim()
        val candidate = if (raw.startsWith("/")) {
            File(raw)
        } else {
            File(root, cleanRelativePath(raw))
        }
        ensureInside(root, candidate)
        require(candidate.isDirectory) { "cwd is not a directory: $relativePath" }
        return candidate
    }

    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    private fun ensureDownloadAllowed() {
        require(module.enabled) { "Module is disabled." }
        require(module.webRoot?.isDirectory == true) { "Module has no WebUI root." }
        require(module.declaresShellBridge || ModuleSettings.isModuleTrusted(module.id)) {
            "module.prop must declare usesShellBridge=true."
        }
        require(ModuleSettings.canUseWebNetwork(module) || ModuleSettings.isModuleTrusted(module.id)) {
            "WebUI network access is blocked by module access policy."
        }
        require(ModuleSettings.canDownloadWebFiles(module)) {
            "WebUI download is blocked by module access policy."
        }
    }

    private fun resolveWebFile(relativeWebPath: String): File {
        val root = module.webRoot ?: error("Module has no WebUI root.")
        val clean = cleanRelativePath(relativeWebPath)
        if (!ModuleSettings.isModuleTrusted(module.id)) {
            require(
                !clean.equals("index.html", ignoreCase = true) &&
                    !clean.endsWith("/index.html", ignoreCase = true)
            ) { "download() cannot overwrite WebUI entry files." }
        }
        val file = File(root, clean)
        ensureInside(root, file)
        require(!file.isDirectory) { "Destination is a directory." }
        return file
    }

    private fun cleanRelativePath(path: String): String {
        val clean = path.replace('\\', '/').trim('/')
        require(clean.isNotBlank()) { "Path is blank." }
        val parts = clean.split('/')
        require(parts.none { it.isBlank() || it == "." || it == ".." }) { "Unsafe path: $path" }
        return clean
    }

    private fun ensureInside(root: File, file: File) {
        val rootPath = root.canonicalFile
        val filePath = file.canonicalFile
        val rootPrefix = rootPath.path + File.separator
        require(filePath.path == rootPath.path || filePath.path.startsWith(rootPrefix)) {
            "Path escapes module directory."
        }
    }

    private fun downloadHttpsToFile(rawUrl: String, outFile: File): Long {
        var current = parseHttpsUrl(rawUrl)
        var redirects = 0

        while (true) {
            val connection = (current.openConnection() as HttpsURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = NETWORK_TIMEOUT_MS
                readTimeout = NETWORK_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", "ShizukuX-Module-WebUI/1.0")
            }

            try {
                val code = connection.responseCode
                if (code in REDIRECT_CODES) {
                    redirects++
                    require(redirects <= MAX_REDIRECTS) { "Too many redirects." }
                    val location = connection.getHeaderField("Location")
                        ?: throw IllegalStateException("Redirect without Location header.")
                    current = parseHttpsUrl(URL(current, location).toString())
                    continue
                }

                require(code in 200..299) { "HTTP $code while downloading $current" }
                val parent = outFile.parentFile ?: error("Destination has no parent directory.")
                parent.mkdirs()
                val tmp = File.createTempFile("download-", ".tmp", parent)
                var total = 0L
                try {
                    BufferedInputStream(connection.inputStream).use { input ->
                        tmp.outputStream().use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                total += read.toLong()
                                require(total <= MAX_DOWNLOAD_BYTES) { "Downloaded file is too large." }
                                output.write(buffer, 0, read)
                            }
                        }
                    }
                    if (outFile.exists()) outFile.delete()
                    check(tmp.renameTo(outFile)) { "Unable to save downloaded file." }
                    return total
                } finally {
                    if (tmp.exists()) tmp.delete()
                }
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun parseHttpsUrl(raw: String): URL {
        val url = URL(raw.trim())
        require(url.protocol.equals("https", ignoreCase = true)) { "Only HTTPS URLs are allowed." }
        require(!url.host.isNullOrBlank()) { "URL host is blank." }
        return url
    }

    private fun shellError(message: String): String {
        return JSONObject().apply {
            put("ok", false)
            put("exitCode", EXIT_ERROR)
            put("stdout", "")
            put("stderr", message)
            put("timedOut", false)
        }.toString()
    }

    private data class ExecOptions(
        val timeoutSeconds: Long = DEFAULT_SCRIPT_SECONDS,
        val stdin: String = "",
        val cwd: String = "",
        val extraEnv: Map<String, String> = emptyMap()
    )

    companion object {
        private const val EXIT_ERROR = -1
        private const val EXIT_TIMEOUT = 124
        private const val DEFAULT_SCRIPT_SECONDS = 120L
        private const val MIN_SCRIPT_SECONDS = 1L
        private const val MAX_SCRIPT_SECONDS = 600L
        private const val MAX_OUTPUT_CHARS = 64 * 1024
        private const val MAX_STDIN_CHARS = 64 * 1024
        private const val MAX_EXTRA_ENV_COUNT = 32
        private const val MAX_ENV_VALUE_CHARS = 4096
        private const val MAX_DOWNLOAD_BYTES = 20L * 1024L * 1024L
        private const val NETWORK_TIMEOUT_MS = 15_000
        private const val MAX_REDIRECTS = 5
        private val ENV_KEY_REGEX = Regex("[A-Za-z_][A-Za-z0-9_]*")
        private val REDIRECT_CODES = setOf(
            HttpURLConnection.HTTP_MOVED_PERM,
            HttpURLConnection.HTTP_MOVED_TEMP,
            HttpURLConnection.HTTP_SEE_OTHER,
            307,
            308
        )
    }
}
