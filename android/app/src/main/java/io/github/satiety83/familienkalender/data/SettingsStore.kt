package io.github.satiety83.familienkalender.data

import android.content.Context
import androidx.core.content.edit
import java.time.LocalTime

/** Geräte-Einstellungen (Server, Zugangsschlüssel, Anzeige). */
class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("familienkalender", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = prefs.getString("serverUrl", "") ?: ""
        set(v) = prefs.edit { putString("serverUrl", v) }

    /** Familien-Code (leer, wenn dieses Gerät nur über Microsoft angemeldet ist). */
    var familyCode: String
        get() = prefs.getString("token", "") ?: ""
        set(v) = prefs.edit { putString("token", v) }

    /** Geräteschlüssel aus der Microsoft-Anmeldung (leer = nicht angemeldet). */
    val deviceToken: String get() = prefs.getString("deviceToken", "") ?: ""

    /** Person, die auf diesem Gerät angemeldet ist. */
    val mePersonId: String? get() = prefs.getString("mePersonId", null)
    val deviceId: String? get() = prefs.getString("deviceId", null)

    fun signIn(token: String, device: Device) = prefs.edit {
        putString("deviceToken", token)
        putString("mePersonId", device.personId)
        putString("deviceId", device.id)
    }

    fun signOut() = prefs.edit {
        remove("deviceToken")
        remove("mePersonId")
        remove("deviceId")
    }

    /** Womit sich die App beim Server ausweist. */
    val token: String get() = deviceToken.ifEmpty { familyCode }

    /** Laufende Anmeldung (überlebt, wenn Android die App währenddessen beendet). */
    var loginVerifier: String?
        get() = prefs.getString("loginVerifier", null)
        set(v) = prefs.edit { putString("loginVerifier", v) }
    var loginServer: String?
        get() = prefs.getString("loginServer", null)
        set(v) = prefs.edit { putString("loginServer", v) }

    val configured: Boolean get() = serverUrl.isNotBlank() && token.isNotBlank()

    /** Bildschirm anlassen (Wandmodus). null = noch nicht festgelegt. */
    var keepScreenOn: Boolean?
        get() = if (prefs.contains("keepScreenOn")) prefs.getBoolean("keepScreenOn", false) else null
        set(v) = prefs.edit { if (v == null) remove("keepScreenOn") else putBoolean("keepScreenOn", v) }

    var immersive: Boolean
        get() = prefs.getBoolean("immersive", false)
        set(v) = prefs.edit { putBoolean("immersive", v) }

    var darkMode: String?
        get() = prefs.getString("darkMode", null)
        set(v) = prefs.edit { putString("darkMode", v) }

    var hiddenPersons: Set<String>
        get() = prefs.getStringSet("hiddenPersons", emptySet()) ?: emptySet()
        set(v) = prefs.edit { putStringSet("hiddenPersons", v) }

    var notify: NotifySettings
        get() = NotifySettings().let { d ->
            NotifySettings(
                enabled = prefs.getBoolean("notifyEnabled", d.enabled),
                leadMinutes = prefs.getInt("notifyLead", d.leadMinutes),
                mutedPersons = prefs.getStringSet("notifyMuted", null)?.toSet() ?: d.mutedPersons,
                includeOwn = prefs.getBoolean("notifyOwn", d.includeOwn),
                digest = prefs.getBoolean("notifyDigest", d.digest),
                digestTime = LocalTime.ofSecondOfDay(prefs.getInt("notifyDigestTime", d.digestTime.toSecondOfDay()).toLong()),
            )
        }
        set(v) = prefs.edit {
            putBoolean("notifyEnabled", v.enabled)
            putInt("notifyLead", v.leadMinutes)
            putStringSet("notifyMuted", v.mutedPersons)
            putBoolean("notifyOwn", v.includeOwn)
            putBoolean("notifyDigest", v.digest)
            putInt("notifyDigestTime", v.digestTime.toSecondOfDay())
        }

    /** Schon gemeldet (Schlüssel → Zeitpunkt), damit nichts doppelt kommt. */
    var notified: Map<String, Long>
        get() = runCatching { ApiClient.json.decodeFromString<Map<String, Long>>(prefs.getString("notified", "{}")!!) }.getOrDefault(emptyMap())
        set(v) = prefs.edit { putString("notified", ApiClient.json.encodeToString(v)) }

    /** Nummern der Kalender dieses Handys, die mit angezeigt werden. */
    var deviceCalendars: Set<String>
        get() = prefs.getStringSet("deviceCalendars", null)?.toSet() ?: emptySet()
        set(v) = prefs.edit { putStringSet("deviceCalendars", v) }

    /** Selbst gewählte Farben der Handy-Kalender (Nummer → Farbe); ohne Eintrag gilt die Farbe vom Handy. */
    var deviceCalendarColors: Map<String, String>
        get() = runCatching { ApiClient.json.decodeFromString<Map<String, String>>(prefs.getString("deviceCalendarColors", "{}")!!) }.getOrDefault(emptyMap())
        set(v) = prefs.edit { putString("deviceCalendarColors", ApiClient.json.encodeToString(v)) }

    /** Personen, deren Termine ein Widget zeigt; null = alle. */
    fun widgetPersons(widgetId: Int): Set<String>? = prefs.getStringSet("widget_$widgetId", null)?.toSet()
    fun setWidgetPersons(widgetId: Int, ids: Set<String>?) = prefs.edit {
        if (ids == null) remove("widget_$widgetId") else putStringSet("widget_$widgetId", ids)
    }

    /** Übernimmt das Widget die Farben des Handys (ab Android 12)? */
    fun widgetSystemColors(widgetId: Int): Boolean = prefs.getBoolean("widgetColors_$widgetId", true)
    fun setWidgetSystemColors(widgetId: Int, on: Boolean) = prefs.edit { putBoolean("widgetColors_$widgetId", on) }

    /**
     * Zeigt das Widget auch die ausgewählten Kalender vom Handy? Ja, solange es niemand ausschaltet.
     * (In 0.9.0 war das unter „widgetDevice_“ anfangs aus und wird deshalb nicht übernommen.)
     */
    fun widgetDeviceCalendars(widgetId: Int): Boolean = prefs.getBoolean("widgetPhone_$widgetId", true)
    fun setWidgetDeviceCalendars(widgetId: Int, on: Boolean) = prefs.edit { putBoolean("widgetPhone_$widgetId", on) }

    fun forgetWidget(widgetId: Int) = prefs.edit {
        remove("widget_$widgetId")
        remove("widgetColors_$widgetId")
        remove("widgetDevice_$widgetId")
        remove("widgetPhone_$widgetId")
    }

    var viewMode: String?
        get() = prefs.getString("viewMode", null)
        set(v) = prefs.edit { putString("viewMode", v) }
}
