package af.shizuku.manager.module

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.zip.ZipFile

/**
 * A module ZIP copied to app cache, validated once, and ready for either installer.
 *
 * Previously [AdbModuleManager.install] did all of this internally, which left no way to decide
 * whether a ZIP was an ADB module or an Axeron plugin before writing it somewhere. The inspector
 * performs the same entry checks (path traversal, entry count, decompressed-size cap) and keeps
 * the prepared file alive so the caller can hand it to the right backend without reading the
 * content URI twice.
 */
class PreparedModuleZip(
    val file: File,
    val rootPrefix: String,
    val props: Map<String, String>,
    val id: String
) : Closeable {

    val isAxeronPlugin: Boolean
        get() = props.containsKey(ModuleZipInspector.AXERON_PLUGIN_KEY)

    override fun close() {
        file.delete()
    }
}

object ModuleZipInspector {

    /**
     * `module.prop` marker AxManager writes into every plugin it installs. KernelSU/ADB modules
     * never carry it, so its presence is the routing signal used by the unified import entry.
     */
    const val AXERON_PLUGIN_KEY = "axeronPlugin"

    suspend fun prepare(context: Context, uri: Uri): PreparedModuleZip = withContext(Dispatchers.IO) {
        val temp = File.createTempFile("module-", ".zip", context.cacheDir)
        try {
            context.contentResolver.openInputStream(uri).use { input ->
                requireNotNull(input) { "Unable to open module ZIP." }
                temp.outputStream().use { output ->
                    ModuleValidator.copyStreamBounded(
                        input,
                        output,
                        ModuleValidator.MAX_EXTRACTED_BYTES
                    )
                }
            }

            ZipFile(temp).use { zip ->
                val allEntries = zip.entries().asSequence().toList()
                ModuleValidator.checkEntryCount(allEntries.size)

                val propEntry = allEntries.firstOrNull {
                    !it.isDirectory && it.name.replace('\\', '/').trim('/') == "module.prop"
                } ?: allEntries
                    .filter { !it.isDirectory && it.name.replace('\\', '/').trim('/').endsWith("/module.prop") }
                    .minByOrNull { it.name.count { ch -> ch == '/' || ch == '\\' } }
                    ?: error("module.prop is missing.")

                val propPath = propEntry.name.replace('\\', '/').trim('/')
                val rootPrefix = if (propPath == "module.prop") {
                    ""
                } else {
                    propPath.removeSuffix("module.prop")
                }

                val propBytes = java.io.ByteArrayOutputStream()
                zip.getInputStream(propEntry).use { propStream ->
                    ModuleValidator.copyStreamBounded(
                        propStream,
                        propBytes,
                        ModuleValidator.MAX_PROP_BYTES
                    )
                }
                val props = ModuleProp.parse(propBytes.toString(Charsets.UTF_8.name()))
                val id = props["id"]?.trim().orEmpty()
                require(ModuleProp.isValidModuleId(id)) { "Invalid module id: $id" }

                // Validate every entry that would actually be installed. Entries outside the
                // module's root prefix are ignored by both installers and are not counted.
                var entryCount = 0
                var extractedBytes = 0L
                allEntries.forEach { entry ->
                    val normalizedName = entry.name.replace('\\', '/').trim('/')
                    if (normalizedName.isBlank()) return@forEach
                    val relativeName = if (rootPrefix.isNotEmpty()) {
                        if (!normalizedName.startsWith(rootPrefix)) return@forEach
                        normalizedName.removePrefix(rootPrefix).trimStart('/')
                    } else {
                        normalizedName
                    }
                    if (relativeName.isBlank()) return@forEach
                    entryCount++
                    ModuleValidator.checkEntryCount(entryCount)
                    ModuleValidator.cleanRelativePath(relativeName)
                    if (!entry.isDirectory) {
                        extractedBytes += entry.size.coerceAtLeast(0L)
                        require(extractedBytes <= ModuleValidator.MAX_EXTRACTED_BYTES) {
                            "Module ZIP expands beyond ${ModuleValidator.MAX_EXTRACTED_BYTES} bytes."
                        }
                    }
                }

                PreparedModuleZip(
                    file = temp,
                    rootPrefix = rootPrefix,
                    props = props,
                    id = id
                )
            }
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }
}
