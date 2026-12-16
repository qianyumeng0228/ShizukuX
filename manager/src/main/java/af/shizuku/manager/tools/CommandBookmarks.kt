package af.shizuku.manager.tools

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray

/**
 * Saved QuickShell snippets and the recent command history.
 *
 * Kept in the manager's own preferences: these are UI conveniences, not module state, and must
 * not leak into the module database.
 */
object CommandBookmarks {

    private const val PREFS = "rsx_tools"
    private const val KEY_BOOKMARKS = "quickshell_bookmarks"
    private const val KEY_HISTORY = "quickshell_history"
    private const val MAX_HISTORY = 30

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): List<String> = runCatching {
        val array = JSONArray(prefs(context).getString(KEY_BOOKMARKS, "[]"))
        (0 until array.length()).map { array.getString(it) }.filter { it.isNotBlank() }
    }.getOrDefault(emptyList())

    fun add(context: Context, command: String) {
        val clean = command.trim()
        if (clean.isEmpty()) return
        val current = load(context).filterNot { it == clean }
        save(context, listOf(clean) + current)
    }

    fun update(context: Context, old: String, new: String) {
        val clean = new.trim()
        if (clean.isEmpty() || clean == old) return
        save(context, load(context).filterNot { it == clean }.map { if (it == old) clean else it })
    }

    fun remove(context: Context, command: String) {
        save(context, load(context).filterNot { it == command })
    }

    private fun save(context: Context, items: List<String>) {
        prefs(context).edit { putString(KEY_BOOKMARKS, JSONArray(items).toString()) }
    }

    fun history(context: Context): List<String> = runCatching {
        val array = JSONArray(prefs(context).getString(KEY_HISTORY, "[]"))
        (0 until array.length()).map { array.getString(it) }.filter { it.isNotBlank() }
    }.getOrDefault(emptyList())

    fun record(context: Context, command: String) {
        val clean = command.trim()
        if (clean.isEmpty()) return
        val current = history(context).filterNot { it == clean }
        val next = (listOf(clean) + current).take(MAX_HISTORY)
        prefs(context).edit { putString(KEY_HISTORY, JSONArray(next).toString()) }
    }

    fun clearHistory(context: Context) {
        prefs(context).edit { remove(KEY_HISTORY) }
    }
}
