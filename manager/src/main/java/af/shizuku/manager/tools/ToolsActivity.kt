package af.shizuku.manager.tools

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import af.shizuku.core.ui.AppActivity
import af.shizuku.core.ui.compose.AppTheme
import af.shizuku.manager.ShizukuSettings
import af.shizuku.manager.app.ThemeHelper

/**
 * Full-screen host for the Phase 1 toolbox.
 *
 * The toolbox deliberately lives in its own Activity instead of a settings sub-page: its five
 * screens are full-height working surfaces (lists, editors, terminal output) and would be cramped
 * inside the preference fragment container with the settings app bar above them.
 */
class ToolsActivity : AppActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        setContent {
            AppTheme(
                isBlackNightTheme = ThemeHelper.isBlackNightTheme(this),
                isOneUi = ShizukuSettings.isOneUiThemeEnabled()
            ) {
                ToolsHubScreen(onBack = { finish() })
            }
        }
    }
}
