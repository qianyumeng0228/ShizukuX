package af.shizuku.manager.tools

import androidx.annotation.StringRes
import af.shizuku.manager.R

/**
 * The three Android settings namespaces that `settings` can read and write as shell.
 *
 * `android_properties` and Axeron's process environment are deliberately not exposed here:
 * writing them needs `resetprop` / the Axeron server, which is the compatibility-backend work
 * (Phase 3), not the Phase 1 tool layer.
 */
enum class SettingNamespace(
    val cliName: String,
    @param:StringRes val labelRes: Int
) {
    GLOBAL("global", R.string.rsx_tools_ns_global),
    SECURE("secure", R.string.rsx_tools_ns_secure),
    SYSTEM("system", R.string.rsx_tools_ns_system)
}

data class SettingEntry(
    val namespace: SettingNamespace,
    val key: String,
    val value: String
)

object SystemSettingsRepository {

    suspend fun list(namespace: SettingNamespace): Result<List<SettingEntry>> {
        val result = shell("settings", "list", namespace.cliName)
        if (!result.ok) {
            return Result.failure(IllegalStateException(result.errorText))
        }
        return Result.success(parse(namespace, result.stdout))
    }

    suspend fun put(namespace: SettingNamespace, key: String, value: String): ShellResult =
        shell("settings", "put", namespace.cliName, key, value)

    suspend fun delete(namespace: SettingNamespace, key: String): ShellResult =
        shell("settings", "delete", namespace.cliName, key)

    internal fun parse(namespace: SettingNamespace, output: String): List<SettingEntry> =
        output.lineSequence()
            .mapNotNull { line ->
                val separator = line.indexOf('=')
                if (separator <= 0) return@mapNotNull null
                val key = line.substring(0, separator).trim()
                if (key.isEmpty()) return@mapNotNull null
                SettingEntry(namespace, key, line.substring(separator + 1).trim())
            }
            .sortedBy { it.key }
            .toList()
}
