package af.shizuku.manager.utils

import android.content.res.Resources.Theme
import af.shizuku.manager.R
import af.shizuku.manager.ShizukuSettings
import af.shizuku.manager.app.ThemeHelper

/**
 * Single place that applies the liquid-glass skin to a theme.
 *
 * The skin is three overlays instead of one so the accent can follow the user's colour source:
 * geometry/window first, then the accent (system dynamic colour, custom accent, or the glass
 * violet fallback), then the translucent surface tones. Applying the old all-in-one
 * ThemeOverlay.Glass last was what pinned every glass screen to violet, because it carried
 * colorPrimary/colorSecondary and overrode the dynamic-colour overlay applied just before it.
 *
 * Used by [ThemeDelegateImpl] for AppActivity/AppBarActivity and by [GlassSkin] for the plain
 * AppCompat pages that never reach the delegate.
 */
object GlassTheme {

    fun apply(theme: Theme, night: Boolean) {
        theme.applyStyle(
            if (night) R.style.ThemeOverlay_Glass_Structure
            else R.style.ThemeOverlay_Glass_Light_Structure,
            true
        )

        applyAccent(theme, night)

        // Restore the translucent card/list tones after a dynamic or custom palette. Only surfaces
        // are rewritten, so the accent still follows the chosen colour source.
        theme.applyStyle(
            if (night) R.style.ThemeOverlay_Glass_Surfaces
            else R.style.ThemeOverlay_Glass_Light_Surfaces,
            true
        )
    }

    /**
     * Applies only the colour source (system dynamic colour, custom accent, or the glass violet
     * fallback). Used by the plain Compose pages that keep their own window background but still
     * need the same accent as the glass shell.
     */
    fun applyAccent(theme: Theme, night: Boolean) {
        val usingSystemColor = ThemeHelper.isUsingSystemColor()
        val customAccent = ShizukuSettings.getPreferences().getString("custom_accent", "DEFAULT")

        if (usingSystemColor) {
            if (night)
                theme.applyStyle(R.style.ThemeOverlay_DynamicColors_Dark, true)
            else
                theme.applyStyle(R.style.ThemeOverlay_DynamicColors_Light, true)
        } else if (customAccent != "DEFAULT") {
            val styleRes = when (customAccent) {
                "VIOLET" -> if (night) R.style.ThemeOverlay_Accent_Violet_Dark else R.style.ThemeOverlay_Accent_Violet
                "GREEN" -> if (night) R.style.ThemeOverlay_Accent_Green_Dark else R.style.ThemeOverlay_Accent_Green
                "CRIMSON" -> if (night) R.style.ThemeOverlay_Accent_Crimson_Dark else R.style.ThemeOverlay_Accent_Crimson
                "OCEAN" -> if (night) R.style.ThemeOverlay_Accent_Ocean_Dark else R.style.ThemeOverlay_Accent_Ocean
                else -> 0
            }
            if (styleRes != 0) {
                theme.applyStyle(styleRes, true)
            }
        } else {
            // No system colour and no custom accent: the glass skin keeps its own violet.
            theme.applyStyle(
                if (night) R.style.ThemeOverlay_Glass_Accent
                else R.style.ThemeOverlay_Glass_Light_Accent,
                true
            )
        }
    }
}
