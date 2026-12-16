package af.shizuku.manager.tools

import androidx.annotation.StringRes
import af.shizuku.manager.R

/**
 * The fixed Quick Settings set for Phase 1.
 *
 * These are intentionally defined in code rather than as user-editable settings: each row has a
 * known read command, a known on command and a known off command, so the switch can reflect the
 * real system state instead of just firing a blind toggle.
 */
data class QuickToggle(
    val id: String,
    @param:StringRes val labelRes: Int,
    @param:StringRes val descriptionRes: Int,
    val readArgv: List<String>,
    val enableArgv: List<String>,
    val disableArgv: List<String>,
    val parse: (String) -> Boolean?
)

object QuickSettingsRepository {

    private fun bool(value: String): Boolean? = when (value.trim().lowercase()) {
        "1", "true", "yes", "on" -> true
        "0", "false", "no", "off" -> false
        else -> null
    }

    private fun nonzero(value: String): Boolean? =
        value.trim().toIntOrNull()?.let { it != 0 }

    val items: List<QuickToggle> = listOf(
        QuickToggle(
            id = "wifi",
            labelRes = R.string.rsx_tools_qs_wifi,
            descriptionRes = R.string.rsx_tools_qs_wifi_desc,
            readArgv = listOf("settings", "get", "global", "wifi_on"),
            enableArgv = listOf("svc", "wifi", "enable"),
            disableArgv = listOf("svc", "wifi", "disable"),
            parse = ::bool
        ),
        QuickToggle(
            id = "mobile_data",
            labelRes = R.string.rsx_tools_qs_data,
            descriptionRes = R.string.rsx_tools_qs_data_desc,
            readArgv = listOf("settings", "get", "global", "mobile_data"),
            enableArgv = listOf("svc", "data", "enable"),
            disableArgv = listOf("svc", "data", "disable"),
            parse = ::bool
        ),
        QuickToggle(
            id = "bluetooth",
            labelRes = R.string.rsx_tools_qs_bluetooth,
            descriptionRes = R.string.rsx_tools_qs_bluetooth_desc,
            readArgv = listOf("settings", "get", "global", "bluetooth_on"),
            enableArgv = listOf("svc", "bluetooth", "enable"),
            disableArgv = listOf("svc", "bluetooth", "disable"),
            parse = ::bool
        ),
        QuickToggle(
            id = "airplane",
            labelRes = R.string.rsx_tools_qs_airplane,
            descriptionRes = R.string.rsx_tools_qs_airplane_desc,
            readArgv = listOf("settings", "get", "global", "airplane_mode_on"),
            enableArgv = listOf("cmd", "connectivity", "airplane-mode", "enable"),
            disableArgv = listOf("cmd", "connectivity", "airplane-mode", "disable"),
            parse = ::bool
        ),
        QuickToggle(
            id = "location",
            labelRes = R.string.rsx_tools_qs_location,
            descriptionRes = R.string.rsx_tools_qs_location_desc,
            readArgv = listOf("settings", "get", "secure", "location_mode"),
            enableArgv = listOf("cmd", "location", "set-location-enabled", "true"),
            disableArgv = listOf("cmd", "location", "set-location-enabled", "false"),
            parse = ::nonzero
        ),
        QuickToggle(
            id = "nfc",
            labelRes = R.string.rsx_tools_qs_nfc,
            descriptionRes = R.string.rsx_tools_qs_nfc_desc,
            readArgv = listOf("settings", "get", "global", "nfc_on"),
            enableArgv = listOf("svc", "nfc", "enable"),
            disableArgv = listOf("svc", "nfc", "disable"),
            parse = ::bool
        ),
        QuickToggle(
            id = "auto_rotate",
            labelRes = R.string.rsx_tools_qs_auto_rotate,
            descriptionRes = R.string.rsx_tools_qs_auto_rotate_desc,
            readArgv = listOf("settings", "get", "system", "accelerometer_rotation"),
            enableArgv = listOf("settings", "put", "system", "accelerometer_rotation", "1"),
            disableArgv = listOf("settings", "put", "system", "accelerometer_rotation", "0"),
            parse = ::bool
        ),
        QuickToggle(
            id = "show_touches",
            labelRes = R.string.rsx_tools_qs_show_touches,
            descriptionRes = R.string.rsx_tools_qs_show_touches_desc,
            readArgv = listOf("settings", "get", "system", "show_touches"),
            enableArgv = listOf("settings", "put", "system", "show_touches", "1"),
            disableArgv = listOf("settings", "put", "system", "show_touches", "0"),
            parse = ::bool
        ),
        QuickToggle(
            id = "pointer_location",
            labelRes = R.string.rsx_tools_qs_pointer,
            descriptionRes = R.string.rsx_tools_qs_pointer_desc,
            readArgv = listOf("settings", "get", "system", "pointer_location"),
            enableArgv = listOf("settings", "put", "system", "pointer_location", "1"),
            disableArgv = listOf("settings", "put", "system", "pointer_location", "0"),
            parse = ::bool
        ),
        QuickToggle(
            id = "stay_awake",
            labelRes = R.string.rsx_tools_qs_stay_awake,
            descriptionRes = R.string.rsx_tools_qs_stay_awake_desc,
            readArgv = listOf("settings", "get", "global", "stay_on_while_plugged_in"),
            enableArgv = listOf("svc", "power", "stayon", "true"),
            disableArgv = listOf("svc", "power", "stayon", "false"),
            parse = ::nonzero
        )
    )

    suspend fun read(item: QuickToggle): Boolean? {
        val result = PrivilegedShell.run(item.readArgv)
        if (!result.ok) return null
        return item.parse(result.stdout)
    }

    suspend fun set(item: QuickToggle, enabled: Boolean): ShellResult =
        PrivilegedShell.run(if (enabled) item.enableArgv else item.disableArgv)
}
