package af.shizuku.manager.module

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import af.shizuku.manager.R
import af.shizuku.manager.ShizukuSettings
import af.shizuku.manager.app.ThemeHelper
import af.shizuku.manager.ui.compose.ShizukuIcon
import af.shizuku.manager.utils.GlassComposeActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File

/**
 * WebUI host for an Axeron plugin.
 *
 * The plugin's `webroot` is copied into app-private cache by
 * [AxeronPluginManager.prepareWebUi]; this activity serves that copy through a virtual
 * `https://axeron.local/` origin intercepted by the WebView. An http(s) origin (rather than
 * `file://`) keeps relative scripts, images and `fetch()` working with one origin, and no
 * socket is opened on the device.
 *
 * Two bridges are injected, matching AxManager: `window.Axeron` (exec/toast/moduleInfo) and
 * `window.ksu` (the subset of KernelSU's bridge plugins call). Commands and file access are
 * confined to the plugin directory, and `ax://axeron.js` serves the helper module.
 */
class AxeronWebUiActivity : GlassComposeActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val storage = runCatching {
            AxeronStorage.valueOf(intent.getStringExtra(EXTRA_STORAGE).orEmpty())
        }.getOrNull()
        val dirName = intent.getStringExtra(EXTRA_DIR).orEmpty()
        val name = intent.getStringExtra(EXTRA_NAME).orEmpty().ifBlank { dirName }

        if (storage == null || dirName.isBlank()) {
            finish()
            return
        }

        setContent {
            af.shizuku.core.ui.compose.AppTheme(
                darkTheme = isSystemInDarkTheme(),
                isBlackNightTheme = ThemeHelper.isBlackNightTheme(this),
                isOneUi = ShizukuSettings.isOneUiThemeEnabled(),
                forceGlass = ShizukuSettings.isGlassUi()
            ) {
                AxeronWebUiScreen(
                    storage = storage,
                    dirName = dirName,
                    name = name,
                    version = intent.getStringExtra(EXTRA_VERSION),
                    versionCode = intent.getLongExtra(EXTRA_VERSION_CODE, 0L),
                    author = intent.getStringExtra(EXTRA_AUTHOR),
                    description = intent.getStringExtra(EXTRA_DESCRIPTION),
                    onBack = { onBackPressedDispatcher.onBackPressed() },
                    onExit = { finish() }
                )
            }
        }
    }

    companion object {
        private const val EXTRA_STORAGE = "storage"
        private const val EXTRA_DIR = "dir"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_VERSION = "version"
        private const val EXTRA_VERSION_CODE = "versionCode"
        private const val EXTRA_AUTHOR = "author"
        private const val EXTRA_DESCRIPTION = "description"

        fun intent(context: Context, plugin: AxeronPlugin): Intent =
            Intent(context, AxeronWebUiActivity::class.java)
                .putExtra(EXTRA_STORAGE, plugin.storage.name)
                .putExtra(EXTRA_DIR, plugin.dirName)
                .putExtra(EXTRA_NAME, plugin.name)
                .putExtra(EXTRA_VERSION, plugin.version)
                .putExtra(EXTRA_VERSION_CODE, plugin.versionCode ?: 0L)
                .putExtra(EXTRA_AUTHOR, plugin.author)
                .putExtra(EXTRA_DESCRIPTION, plugin.description)
    }
}

private sealed interface WebUiState {
    data object Loading : WebUiState
    data class Ready(val root: File, val entry: String) : WebUiState
    data class Failed(val message: String) : WebUiState
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun AxeronWebUiScreen(
    storage: AxeronStorage,
    dirName: String,
    name: String,
    version: String?,
    versionCode: Long,
    author: String?,
    description: String?,
    onBack: () -> Unit,
    onExit: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var attempt by remember { mutableStateOf(0) }
    var fullScreen by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf<WebUiState>(WebUiState.Loading) }
    val colorsCss = materialColorsCss()
    // top, bottom, left, right in px; refreshed from the WebView's window insets.
    val insetsRef = remember { java.util.concurrent.atomic.AtomicReference(intArrayOf(0, 0, 0, 0)) }

    LaunchedEffect(storage, dirName, attempt) {
        state = WebUiState.Loading
        state = runCatching {
            val rootPath = AxeronPluginManager.roots.first { it.storage == storage }.plugins
            val index = withContext(Dispatchers.IO) {
                AxeronPluginManager.prepareWebUi(
                    context = context,
                    storage = storage,
                    dirName = dirName,
                    rootPath = rootPath
                )
            }
            WebUiState.Ready(
                root = index.parentFile ?: error("WebUI root is missing"),
                entry = index.name
            )
        }.fold(
            onSuccess = { it },
            onFailure = { WebUiState.Failed(it.message ?: it.toString()) }
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            if (!fullScreen) TopAppBar(
                title = {
                    Column {
                        Text(
                            text = name,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Axeron WebUI",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                            maxLines = 1
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        ShizukuIcon(
                            icon = R.drawable.ic_arrow_back_24,
                            contentDescription = androidx.compose.ui.res.stringResource(R.string.action_back)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer
                )
            )
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when (val current = state) {
                WebUiState.Loading -> Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
                    Text(
                        text = androidx.compose.ui.res.stringResource(R.string.modules_axeron_webui_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 14.dp)
                    )
                }

                is WebUiState.Failed -> Column(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = androidx.compose.ui.res.stringResource(
                            R.string.modules_axeron_webui_failed,
                            current.message
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    OutlinedButton(
                        onClick = { attempt++ },
                        modifier = Modifier.padding(top = 16.dp)
                    ) {
                        Text(androidx.compose.ui.res.stringResource(R.string.modules_axeron_webui_retry))
                    }
                }

                is WebUiState.Ready -> AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { viewContext ->
                        WebView(viewContext).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.blockNetworkLoads = false
                            settings.cacheMode = WebSettings.LOAD_NO_CACHE
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            settings.setSupportZoom(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                            val shell = WebUiShell(
                                storage = storage,
                                dirName = dirName,
                                pluginName = name,
                                version = version,
                                versionCode = versionCode,
                                author = author,
                                description = description,
                                webView = this,
                                context = viewContext,
                                onExit = onExit,
                                onFullScreen = { fullScreen = it }
                            )
                            addJavascriptInterface(AxeronBridge(shell), "Axeron")
                            addJavascriptInterface(KsuBridge(shell), "ksu")
                            webViewClient = AxeronWebUiClient(
                                root = current.root,
                                colorsCss = colorsCss,
                                insetsCss = { insetsCss(insetsRef.get()) },
                                iconPng = { pkg -> packageIconPng(viewContext, pkg) }
                            ) { uri ->
                                runCatching {
                                    viewContext.startActivity(
                                        Intent(Intent.ACTION_VIEW, uri)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                            }
                            androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(this) { v, windowInsets ->
                                val bars = windowInsets.getInsets(
                                    androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                                        androidx.core.view.WindowInsetsCompat.Type.displayCutout()
                                )
                                insetsRef.set(intArrayOf(bars.top, bars.bottom, bars.left, bars.right))
                                v.onApplyWindowInsets(windowInsets.toWindowInsets())
                                windowInsets
                            }
                            clearCache(true)
                            loadUrl("$AXERON_WEBUI_ORIGIN${current.entry}")
                        }
                    }
                )
            }
        }
    }
}

private const val AXERON_WEBUI_HOST = "axeron.local"

/** KSU-style pages request `https://mui.kernelsu.org/...`; both hosts serve the same tree. */
private const val KSU_WEBUI_HOST = "mui.kernelsu.org"

private const val AXERON_WEBUI_ORIGIN = "https://axeron.local/"

/**
 * Serves the copied webroot under one virtual https origin, the `ax://axeron.js` helper, the
 * insets/colors CSS AxManager exposes, and hands real network links to the system browser.
 */
private class AxeronWebUiClient(
    private val root: File,
    private val colorsCss: String,
    private val insetsCss: () -> String,
    private val iconPng: (String) -> ByteArray?,
    private val onExternal: (Uri) -> Unit
) : WebViewClient() {

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val uri = request.url
        if (uri.scheme == "https" && (uri.host == AXERON_WEBUI_HOST || uri.host == KSU_WEBUI_HOST)) {
            return false
        }
        if (uri.scheme == "http" || uri.scheme == "https") {
            onExternal(uri)
            return true
        }
        return true
    }

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest
    ): WebResourceResponse? {
        val uri = request.url ?: return null

        if (uri.scheme == "ax") {
            when (uri.host) {
                "axeron.js", "kernelsu.js" -> return serveAsset(view, "axeron/webui/${uri.host}")
                "package.icon" -> {
                    val png = iconPng(uri.path.orEmpty().trim('/')) ?: return notFound()
                    return imageResponse(png)
                }
            }
        }
        if (uri.scheme == "ksu" && uri.host == "icon") {
            val png = iconPng(uri.path.orEmpty().trim('/')) ?: return notFound()
            return imageResponse(png)
        }
        if (uri.scheme == "https" && uri.host == KSU_WEBUI_HOST) {
            return serve(uri.path.orEmpty())
        }
        if (uri.scheme != "https" || uri.host != AXERON_WEBUI_HOST) return null

        val path = uri.path.orEmpty()
        if (path == "/internal/colors.css") {
            return WebResourceResponse(
                "text/css",
                "utf-8",
                ByteArrayInputStream(colorsCss.toByteArray())
            )
        }
        if (path == "/internal/insets.css") {
            return WebResourceResponse(
                "text/css",
                "utf-8",
                ByteArrayInputStream(insetsCss().toByteArray())
            )
        }
        return serve(path)
    }

    /** `ax://axeron.js` / `ax://kernelsu.js` helpers, imported as cross-origin modules. */
    private fun serveAsset(view: WebView, asset: String): WebResourceResponse {
        val js = runCatching {
            view.context.assets.open(asset).use { it.readBytes() }
        }.getOrNull() ?: return notFound()
        return WebResourceResponse(
            "application/javascript",
            "utf-8",
            200,
            "OK",
            // The page lives on https://axeron.local, so a module imported from ax:// is a
            // cross-origin fetch; without this header WebView rejects the import.
            mapOf("Access-Control-Allow-Origin" to "*"),
            ByteArrayInputStream(js)
        )
    }

    private fun imageResponse(png: ByteArray): WebResourceResponse = WebResourceResponse(
        "image/png",
        null,
        200,
        "OK",
        mapOf("Cache-Control" to "max-age=86400"),
        ByteArrayInputStream(png)
    )

    private fun serve(rawPath: String): WebResourceResponse {
        val path = rawPath.removePrefix("/").ifBlank { "index.html" }
        if (path.contains("..") || path.contains('\\')) return notFound()
        val rootPath = runCatching { root.canonicalPath }.getOrNull() ?: return notFound()
        val file = File(root, path)
        val canonical = runCatching { file.canonicalPath }.getOrNull() ?: return notFound()
        if (!canonical.startsWith("$rootPath${File.separator}")) return notFound()
        if (!file.isFile) return notFound()

        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return notFound()
        val mime = mimeType(path)
        val encoding = if (isTextMime(mime)) "utf-8" else null
        val headers = if (mime == "text/html") {
            mapOf("Content-Security-Policy" to CSP)
        } else {
            emptyMap()
        }
        return WebResourceResponse(mime, encoding, 200, "OK", headers, ByteArrayInputStream(bytes))
    }

    private fun notFound(): WebResourceResponse = WebResourceResponse(
        "text/plain",
        "utf-8",
        404,
        "Not Found",
        emptyMap(),
        ByteArrayInputStream("Not found".toByteArray())
    )

    companion object {
        /**
         * The bridges reach every frame and cannot tell which one called, so framing and form
         * posts stay inside the plugin's own pages; scripts, styles and data may load anywhere.
         */
        private const val CSP =
            "frame-src ax: https://mui.kernelsu.org https://axeron.local blob: data:; " +
                "form-action ax: https://mui.kernelsu.org https://axeron.local"

        }
}

/** Inset CSS variables in AxManager's names: `--safe-area-inset-*`, `--window-inset-*`, `--f7-*`. */
private fun insetsCss(insets: IntArray): String {
    val top = insets.getOrElse(0) { 0 }
    val bottom = insets.getOrElse(1) { 0 }
    val left = insets.getOrElse(2) { 0 }
    val right = insets.getOrElse(3) { 0 }
    return buildString {
        appendLine(":root {")
        appendLine("\t--safe-area-inset-top: ${top}px;")
        appendLine("\t--safe-area-inset-right: ${right}px;")
        appendLine("\t--safe-area-inset-bottom: ${bottom}px;")
        appendLine("\t--safe-area-inset-left: ${left}px;")
        appendLine("\t--window-inset-top: var(--safe-area-inset-top, 0px);")
        appendLine("\t--window-inset-bottom: var(--safe-area-inset-bottom, 0px);")
        appendLine("\t--window-inset-left: var(--safe-area-inset-left, 0px);")
        appendLine("\t--window-inset-right: var(--safe-area-inset-right, 0px);")
        appendLine("\t--f7-safe-area-top: var(--window-inset-top, 0px) !important;")
        appendLine("\t--f7-safe-area-bottom: var(--window-inset-bottom, 0px) !important;")
        appendLine("\t--f7-safe-area-left: var(--window-inset-left, 0px) !important;")
        appendLine("\t--f7-safe-area-right: var(--window-inset-right, 0px) !important;")
        append("}")
    }
}

/** Material 3 palette in AxManager's CSS variable names (`--primary`, `--onSurface`, ...). */
@Composable
private fun materialColorsCss(): String {
    val scheme = MaterialTheme.colorScheme
    fun hex(color: androidx.compose.ui.graphics.Color): String =
        String.format("#%06X", 0xFFFFFF and color.toArgb())
    val vars = listOf(
        "primary" to scheme.primary,
        "onPrimary" to scheme.onPrimary,
        "primaryContainer" to scheme.primaryContainer,
        "onPrimaryContainer" to scheme.onPrimaryContainer,
        "inversePrimary" to scheme.inversePrimary,
        "secondary" to scheme.secondary,
        "onSecondary" to scheme.onSecondary,
        "secondaryContainer" to scheme.secondaryContainer,
        "onSecondaryContainer" to scheme.onSecondaryContainer,
        "tertiary" to scheme.tertiary,
        "onTertiary" to scheme.onTertiary,
        "tertiaryContainer" to scheme.tertiaryContainer,
        "onTertiaryContainer" to scheme.onTertiaryContainer,
        "background" to scheme.background,
        "onBackground" to scheme.onBackground,
        "surface" to scheme.surface,
        "tonalSurface" to scheme.surfaceContainer,
        "onSurface" to scheme.onSurface,
        "surfaceVariant" to scheme.surfaceVariant,
        "onSurfaceVariant" to scheme.onSurfaceVariant,
        "surfaceTint" to scheme.surfaceTint,
        "inverseSurface" to scheme.inverseSurface,
        "inverseOnSurface" to scheme.inverseOnSurface,
        "error" to scheme.error,
        "onError" to scheme.onError,
        "errorContainer" to scheme.errorContainer,
        "onErrorContainer" to scheme.onErrorContainer,
        "outline" to scheme.outline,
        "outlineVariant" to scheme.outlineVariant,
        "scrim" to scheme.scrim,
        "surfaceBright" to scheme.surfaceBright,
        "surfaceDim" to scheme.surfaceDim,
        "surfaceContainer" to scheme.surfaceContainer,
        "surfaceContainerHigh" to scheme.surfaceContainerHigh,
        "surfaceContainerHighest" to scheme.surfaceContainerHighest,
        "surfaceContainerLow" to scheme.surfaceContainerLow,
        "surfaceContainerLowest" to scheme.surfaceContainerLowest,
        "filledTonalButtonContentColor" to scheme.onPrimaryContainer,
        "filledTonalButtonContainerColor" to scheme.secondaryContainer,
        "filledTonalButtonDisabledContentColor" to scheme.onSurfaceVariant,
        "filledTonalButtonDisabledContainerColor" to scheme.surfaceVariant,
        "filledCardContentColor" to scheme.onPrimaryContainer,
        "filledCardContainerColor" to scheme.primaryContainer,
        "filledCardDisabledContentColor" to scheme.onSurfaceVariant,
        "filledCardDisabledContainerColor" to scheme.surfaceVariant
    )
    return buildString {
        appendLine(":root {")
        for ((name, color) in vars) appendLine("  --$name: ${hex(color)};")
        append("}")
    }
}

private val iconCache = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()

/** App icon as PNG bytes for `ax://package.icon/<pkg>` and `ksu://icon/<pkg>`; cached. */
private fun packageIconPng(context: Context, pkg: String): ByteArray? {
    val name = pkg.trim('/')
    if (name.isEmpty() || name.contains('/')) return null
    iconCache[name]?.let { return it.takeIf { bytes -> bytes.isNotEmpty() } }
    val png = runCatching {
        val drawable = context.packageManager.getApplicationIcon(name)
        val size = 128
        val bitmap = android.graphics.Bitmap.createBitmap(
            size, size, android.graphics.Bitmap.Config.ARGB_8888
        )
        val canvas = android.graphics.Canvas(bitmap)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(canvas)
        val out = java.io.ByteArrayOutputStream()
        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        out.toByteArray()
    }.getOrDefault(ByteArray(0))
    iconCache[name] = png
    return png.takeIf { it.isNotEmpty() }
}

private fun isTextMime(mime: String): Boolean =
    mime.startsWith("text/") ||
        mime == "application/javascript" ||
        mime == "application/json" ||
        mime == "application/xml" ||
        mime == "image/svg+xml"

private fun mimeType(path: String): String {
    val ext = path.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "html", "htm" -> "text/html"
        "js", "mjs" -> "application/javascript"
        "css" -> "text/css"
        "json", "map" -> "application/json"
        "txt" -> "text/plain"
        "xml" -> "application/xml"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "ico" -> "image/x-icon"
        "bmp" -> "image/bmp"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        "ttf" -> "font/ttf"
        "otf" -> "font/otf"
        "wasm" -> "application/wasm"
        "mp3" -> "audio/mpeg"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "pdf" -> "application/pdf"
        else -> "application/octet-stream"
    }
}
