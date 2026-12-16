package af.shizuku.manager.settings

import android.content.Intent
import android.os.Bundle
import androidx.preference.Preference
import af.shizuku.manager.R
import af.shizuku.manager.tools.ToolsActivity

class SettingsFragment : BaseSettingsFragment() {

    override fun getTitle(): CharSequence? = getString(R.string.settings_title)

    override fun onCreateSettingsPreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.settings_main, rootKey)

        findPreference<Preference>("nav_tools")?.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(), ToolsActivity::class.java))
            true
        }
    }
}
