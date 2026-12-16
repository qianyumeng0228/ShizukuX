package af.shizuku.manager.module

import java.io.File
import java.util.Locale

/**
 * An Axeron plugin discovered in one of AxManager's plugin roots.
 *
 * The model mirrors the fields AxManager's server publishes in `PluginInfo` (see
 * `api/server-shared/.../Service.kt:getPluginByDir`), but is read here through a privileged
 * shell because the plugin roots belong to the shell/root server uid, not to the manager app.
 *
 * [dirName] is the on-disk directory name and is the only value ever used in shell commands.
 * [id] is the `id` declared by `module.prop`; AxManager keeps them equal, but a hand-edited
 * plugin may not, so both are retained and the directory name is authoritative for file actions.
 */
data class AxeronPlugin(
    val id: String,
    val dirName: String,
    val name: String,
    val version: String?,
    val versionCode: Long?,
    val author: String?,
    val description: String?,
    val storage: AxeronStorage,
    val rootPath: String,
    val enabled: Boolean,
    val pendingRemove: Boolean,
    val hasAction: Boolean,
    val hasService: Boolean,
    val hasWebUi: Boolean,
    val sizeBytes: Long,
    val updatePending: Boolean,
    val updateInstall: Boolean,
    val updateRemove: Boolean,
    val updateEnable: Boolean,
    val updateDisable: Boolean,
    val hasPostFsData: Boolean,
    val hasSystemProp: Boolean,
    val hasUninstall: Boolean,
    val axeronPluginSdk: Long
) {
    val directoryPath: String get() = "$rootPath/$dirName"

    val formattedSize: String
        get() {
            val kb = sizeBytes / 1024.0
            if (kb < 1024.0) return "${"%.1f".format(Locale.ROOT, kb)} KB"
            return "${"%.1f".format(Locale.ROOT, kb / 1024.0)} MB"
        }

    val directory: File get() = File(directoryPath)
}

/** Which Axeron world a plugin belongs to: the root server or the ADB/shell server. */
enum class AxeronStorage {
    ROOT,
    SHELL
}

/** Result of one scan; [skipped] counts directories that had no usable `module.prop`. */
data class AxeronScanResult(
    val plugins: List<AxeronPlugin>,
    val skipped: Int = 0
)
