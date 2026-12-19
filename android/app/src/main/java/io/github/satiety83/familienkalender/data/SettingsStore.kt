package io.github.satiety83.familienkalender.data

import android.content.Context
import androidx.core.content.edit

/** Geräte-Einstellungen (Server, Zugangsschlüssel, Anzeige). */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("familienkalender", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = prefs.getString("serverUrl", "") ?: ""
        set(v) = prefs.edit { putString("serverUrl", v) }

    var token: String
        get() = prefs.getString("token", "") ?: ""
        set(v) = prefs.edit { putString("token", v) }

    val configured: Boolean get() = serverUrl.isNotBlank() && token.isNotBlank()

    /** Bildschirm anlassen (Wandmodus). null = noch nicht festgelegt. */
    var keepScreenOn: Boolean?
        get() = if (prefs.contains("keepScreenOn")) prefs.getBoolean("keepScreenOn", false) else null
        set(v) = prefs.edit { if (v == null) remove("keepScreenOn") else putBoolean("keepScreenOn", v) }

    var immersive: Boolean
        get() = prefs.getBoolean("immersive", false)
        set(v) = prefs.edit { putBoolean("immersive", v) }

    var hiddenPersons: Set<String>
        get() = prefs.getStringSet("hiddenPersons", emptySet()) ?: emptySet()
        set(v) = prefs.edit { putStringSet("hiddenPersons", v) }

    var viewMode: String?
        get() = prefs.getString("viewMode", null)
        set(v) = prefs.edit { putString("viewMode", v) }
}
