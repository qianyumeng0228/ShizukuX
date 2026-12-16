package af.shizuku.manager.utils

import android.os.Bundle
import androidx.activity.ComponentActivity
import af.shizuku.manager.ShizukuSettings
import rikka.core.res.isNight

/**
 * Base for the plain [ComponentActivity] Compose pages that draw the glass backdrop themselves
 * (they pass `forceGlass = true` to AppTheme and never go through ThemeDelegateImpl).
 *
 * Only the accent layer is applied here, not the whole glass structure: these pages already draw
 * their own wallpaper and window background, and replacing those would double-paint the backdrop.
 * With the accent resolved on the Activity theme, [af.shizuku.core.ui.compose.AppTheme] can read
 * the same system dynamic colour / custom accent as the glass shell instead of falling back to
 * the hard-coded glass violet.
 */
open class GlassComposeActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        if (ShizukuSettings.isGlassUi()) {
            GlassTheme.applyAccent(theme, resources.configuration.isNight())
        }
        super.onCreate(savedInstanceState)
    }
}
