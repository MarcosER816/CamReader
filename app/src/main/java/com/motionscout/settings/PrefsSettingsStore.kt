package com.motionscout.settings

import android.content.Context
import androidx.core.content.edit

// Moved out of AppSettings.kt unchanged, so AppSettings is plain Kotlin (the JVM-only bench in tools/bench compiles it).

/** The app's settings in SharedPreferences "settings" (written at once: the next screen reads them). [file]: another file (self-test). */
class PrefsSettingsStore(context: Context, file: String = FILE) : SettingsStore {
    private val prefs = context.getSharedPreferences(file, Context.MODE_PRIVATE)
    override fun load() = AppSettings.decode(prefs.getString(KEY, null))
    override fun save(s: AppSettings) { prefs.edit(commit = true) { putString(KEY, AppSettings.encode(s)) } }
    fun hasSaved(): Boolean = prefs.contains(KEY)

    companion object {
        const val FILE = "settings"
        const val KEY = "app_settings_json"
    }
}
