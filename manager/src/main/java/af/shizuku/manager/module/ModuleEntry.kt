package af.shizuku.manager.module

/**
 * One row in the unified module centre.
 *
 * ShizukuX still owns two very different module families: local ADB modules under
 * `filesDir/adb_modules`, which it can install and execute, and Axeron plugins installed by
 * AxManager under the shell/root server's `axeron/plugins`, which it can recognise, manage and
 * run `action.sh` for. The UI needs one list, so both are exposed through this view without
 * pretending they have the same runtime capabilities.
 */
enum class ModuleBackend {
    ADB,
    AXERON
}

/** Which subset of the unified list the user asked to see. */
enum class ModuleFilter {
    ALL,
    ADB,
    AXERON;

    fun matches(backend: ModuleBackend): Boolean = when (this) {
        ALL -> true
        ADB -> backend == ModuleBackend.ADB
        AXERON -> backend == ModuleBackend.AXERON
    }
}

sealed interface ModuleEntry {
    val key: String
    val id: String
    val name: String
    val version: String?
    val versionCode: Long?
    val author: String?
    val description: String?
    val sizeBytes: Long
    val formattedSize: String
    val enabled: Boolean
    val backend: ModuleBackend
    val hasAction: Boolean
    val hasWebUi: Boolean
    val hasService: Boolean
}

data class AdbModuleEntry(val module: AdbModule) : ModuleEntry {
    override val key: String get() = "adb:${module.id}"
    override val id: String get() = module.id
    override val name: String get() = module.name
    override val version: String? get() = module.version
    override val versionCode: Long? get() = module.versionCode
    override val author: String? get() = module.author
    override val description: String? get() = module.description
    override val sizeBytes: Long get() = module.sizeBytes
    override val formattedSize: String get() = module.formattedSize
    override val enabled: Boolean get() = module.enabled
    override val backend: ModuleBackend get() = ModuleBackend.ADB
    override val hasAction: Boolean get() = module.hasAction
    override val hasWebUi: Boolean get() = module.hasWebUi
    override val hasService: Boolean get() = module.hasService
}

data class AxeronModuleEntry(val plugin: AxeronPlugin) : ModuleEntry {
    override val key: String get() = "axeron:${plugin.storage.name.lowercase()}:${plugin.dirName}"
    override val id: String get() = plugin.id
    override val name: String get() = plugin.name
    override val version: String? get() = plugin.version
    override val versionCode: Long? get() = plugin.versionCode
    override val author: String? get() = plugin.author
    override val description: String? get() = plugin.description
    override val sizeBytes: Long get() = plugin.sizeBytes
    override val formattedSize: String get() = plugin.formattedSize
    override val enabled: Boolean get() = plugin.enabled
    override val backend: ModuleBackend get() = ModuleBackend.AXERON
    override val hasAction: Boolean get() = plugin.hasAction
    override val hasWebUi: Boolean get() = plugin.hasWebUi
    override val hasService: Boolean get() = plugin.hasService
}
