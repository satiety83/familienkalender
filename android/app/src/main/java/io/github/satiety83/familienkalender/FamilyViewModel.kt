package io.github.satiety83.familienkalender

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.satiety83.familienkalender.data.ApiClient
import io.github.satiety83.familienkalender.data.ApiException
import io.github.satiety83.familienkalender.data.Birthday
import io.github.satiety83.familienkalender.data.Device
import io.github.satiety83.familienkalender.data.DeviceCalendar
import io.github.satiety83.familienkalender.data.DeviceCalendars
import io.github.satiety83.familienkalender.data.MicrosoftLogin
import io.github.satiety83.familienkalender.data.Notifications
import io.github.satiety83.familienkalender.data.NotifySettings
import io.github.satiety83.familienkalender.data.Pairing
import io.github.satiety83.familienkalender.data.Event
import io.github.satiety83.familienkalender.data.Person
import io.github.satiety83.familienkalender.data.SearchHit
import io.github.satiety83.familienkalender.data.SettingsStore
import io.github.satiety83.familienkalender.data.Status
import io.github.satiety83.familienkalender.data.AppVersion
import io.github.satiety83.familienkalender.data.Updater
import io.github.satiety83.familienkalender.data.userMessage
import io.github.satiety83.familienkalender.ui.DarkMode
import io.github.satiety83.familienkalender.widget.Widgets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId

enum class ViewMode { WEEK, DAY, AGENDA }

/** Wie oft die App im Hintergrund nach Updates fragt. */
private const val UPDATE_CHECK_MS = 6 * 60 * 60 * 1000L

data class UiState(
    val configured: Boolean = false,
    val serverUrl: String = "",
    val persons: List<Person> = emptyList(),
    val events: List<Event> = emptyList(),
    val birthdays: List<Birthday> = emptyList(),
    val selectedDate: LocalDate = LocalDate.now(),
    /** Zählt jeden Sprung zu einem Datum, auch zum selben („Heute“ nach dem Scrollen). */
    val dateJumps: Int = 0,
    val mode: ViewMode? = null,
    val hiddenPersons: Set<String> = emptySet(),
    val loading: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    val status: Status? = null,
    val keepScreenOn: Boolean? = null,
    val immersive: Boolean = false,
    val darkMode: DarkMode = DarkMode.SYSTEM,
    /** Neuere App-Version auf dem Server (null = keine). */
    val update: AppVersion? = null,
    /** Download-Fortschritt 0..1, solange ein Update läuft; sonst null. */
    val updateProgress: Float? = null,
    /** Hinweis zum Update (Fehler, "aktuell", ...). */
    val updateMessage: String? = null,
    /** Person, die auf diesem Gerät mit Microsoft angemeldet ist. */
    val mePersonId: String? = null,
    val hasFamilyCode: Boolean = false,
    /** Alle Geräte, auf denen jemand angemeldet ist. */
    val devices: List<Device> = emptyList(),
    val loginMessage: String? = null,
    val notify: NotifySettings = NotifySettings(),
    /** Auf dem Widget angetippt, noch nicht geöffnet. */
    val widgetRequest: Widgets.Request? = null,
    /** Angehakte Kalender dieses Handys. */
    val deviceCalendarIds: Set<String> = emptySet(),
    /** Selbst gewählte Farben dieser Kalender. */
    val deviceCalendarColors: Map<String, String> = emptyMap(),
    /** Dieselben Kalender mit Name und Farbe, wie Personen angezeigt. */
    val calendars: List<Person> = emptyList(),
    /** Ihre Termine: nur zum Ansehen, nur auf diesem Gerät. */
    val deviceEvents: List<Event> = emptyList(),
) {

    val visibleEvents: List<Event> get() = (events + deviceEvents).filter { e -> e.displayPersons.any { it !in hiddenPersons } }
    val visiblePersons: List<Person> get() = persons.filter { it.id !in hiddenPersons }
    val visibleCalendars: List<Person> get() = calendars.filter { it.id !in hiddenPersons }
    val personById: Map<String, Person> get() = (persons + calendars).associateBy { it.id ?: "" }
}

class FamilyViewModel(app: Application) : AndroidViewModel(app) {
    private val store = SettingsStore(app)
    private val zone: ZoneId get() = ZoneId.systemDefault()

    var ui by mutableStateOf(
        UiState(
            configured = store.configured,
            serverUrl = store.serverUrl,
            hiddenPersons = store.hiddenPersons,
            mode = store.viewMode?.let { runCatching { ViewMode.valueOf(it) }.getOrNull() },
            keepScreenOn = store.keepScreenOn,
            immersive = store.immersive,
            darkMode = store.darkMode?.let { runCatching { DarkMode.valueOf(it) }.getOrNull() } ?: DarkMode.SYSTEM,
            mePersonId = store.mePersonId,
            hasFamilyCode = store.familyCode.isNotEmpty(),
            notify = store.notify,
            deviceCalendarIds = store.deviceCalendars,
            deviceCalendarColors = store.deviceCalendarColors,
        )
    )
        private set

    private var api: ApiClient? = if (store.configured) ApiClient(store.serverUrl, store.token) else null
    private var revision = -1L
    private var notifiedRevision = -1L
    private var loadedRange: Pair<LocalDate, LocalDate>? = null
    private val loadMutex = Mutex()
    private var lastToday = LocalDate.now()

    private val updater = Updater(app)
    val appVersionName: String = updater.installedVersionName
    private var lastUpdateCheck = 0L
    private var dismissedUpdate = 0L

    init {
        Notifications.update(app, load = false)
        viewModelScope.launch {
            Updater.installResult.collect { msg ->
                if (msg != null) {
                    ui = ui.copy(updateProgress = null, updateMessage = msg)
                    Updater.clearInstallResult()
                }
            }
        }
    }

    /** Läuft, solange die App sichtbar ist: prüft alle 15 s, ob sich etwas geändert hat. */
    suspend fun pollLoop() {
        refreshDeviceCalendars()
        load()
        while (true) {
            if (System.currentTimeMillis() - lastUpdateCheck > UPDATE_CHECK_MS) checkForUpdate()
            delay(15_000)
            rollOverDay()
            refreshDeviceCalendars()
            val a = api ?: continue
            try {
                if (a.revision() != revision) load()
                else if (ui.error != null) ui = ui.copy(error = null)
            } catch (e: Exception) {
                if (!signedOutByServer(e)) ui = ui.copy(error = e.userMessage())
            }
        }
    }

    /** Nach Mitternacht springt die Wandanzeige auf den neuen Tag. */
    private fun rollOverDay() {
        val today = LocalDate.now()
        if (today != lastToday) {
            if (ui.selectedDate == lastToday) setDate(today)
            lastToday = today
        }
    }

    private fun rangeFor(date: LocalDate): Pair<LocalDate, LocalDate> {
        val weekStart = date.with(DayOfWeek.MONDAY)
        return weekStart.minusDays(7) to weekStart.plusDays(42)
    }

    fun refresh() {
        viewModelScope.launch { load() }
    }

    private suspend fun load() = loadMutex.withLock {
        val a = api ?: return@withLock
        ui = ui.copy(loading = true)
        try {
            val rev = a.revision()
            val (from, to) = rangeFor(ui.selectedDate)
            val persons = a.persons()
            val events = a.events(from.atStartOfDay(zone).toInstant(), to.atStartOfDay(zone).toInstant())
            val birthdays = a.birthdays()
            revision = rev
            loadedRange = from to to
            ui = ui.copy(persons = persons, birthdays = birthdays, events = mergeGroups(events, persons), loading = false, error = null)
            if (rev != notifiedRevision && (ui.notify.enabled || Widgets.exist(getApplication()))) {
                notifiedRevision = rev
                Notifications.update(getApplication(), load = true)
            }
        } catch (e: Exception) {
            ui = ui.copy(loading = false)
            if (!signedOutByServer(e)) ui = ui.copy(error = e.userMessage())
        }
    }

    // ---------- Kalender vom Handy ----------

    private var deviceJob: Job? = null

    /** Liest die Termine der angehakten Handy-Kalender neu. Geht ohne Internet und bleibt auf dem Gerät. */
    fun refreshDeviceCalendars() {
        deviceJob?.cancel()
        if (store.deviceCalendars.isEmpty()) {
            ui = ui.copy(calendars = emptyList(), deviceEvents = emptyList())
            return
        }
        val (from, to) = rangeFor(ui.selectedDate)
        deviceJob = viewModelScope.launch {
            val (calendars, events) = withContext(Dispatchers.IO) {
                val c = DeviceCalendars.chosen(getApplication(), store)
                c to DeviceCalendars.events(getApplication(), c, from.atStartOfDay(zone).toInstant(), to.atStartOfDay(zone).toInstant())
            }
            ui = ui.copy(calendars = calendars.map { it.asPerson() }, deviceEvents = events)
        }
    }

    fun setDeviceCalendar(c: DeviceCalendar, on: Boolean) {
        val id = c.id.toString()
        store.deviceCalendars = if (on) store.deviceCalendars + id else store.deviceCalendars - id
        ui = ui.copy(deviceCalendarIds = store.deviceCalendars)
        // Neu angehakt heißt: anzeigen, auch wenn er früher ausgeblendet war.
        c.asPerson().id?.let { if (on && it in ui.hiddenPersons) togglePerson(it) }
        refreshDeviceCalendars()
        Notifications.update(getApplication(), load = false)
    }

    /** [color]: null = wieder die Farbe vom Handy. */
    fun setDeviceCalendarColor(c: DeviceCalendar, color: String?) {
        val id = c.id.toString()
        store.deviceCalendarColors = if (color == null) store.deviceCalendarColors - id else store.deviceCalendarColors + (id to color)
        ui = ui.copy(deviceCalendarColors = store.deviceCalendarColors)
        refreshDeviceCalendars()
        Notifications.update(getApplication(), load = false)
    }

    // ---------- Navigation ----------

    fun setDate(date: LocalDate) {
        ui = ui.copy(selectedDate = date, dateJumps = ui.dateJumps + 1)
        refreshDeviceCalendars()
        val r = loadedRange
        val (needFrom, needTo) = date.with(DayOfWeek.MONDAY) to date.with(DayOfWeek.MONDAY).plusDays(35)
        if (r == null || needFrom.isBefore(r.first) || needTo.isAfter(r.second)) refresh()
    }

    /** [mode]: die angezeigte Ansicht; [UiState.mode] ist leer, solange niemand eine gewählt hat. */
    fun shift(forward: Boolean, mode: ViewMode) {
        val d = ui.selectedDate
        val step = if (mode == ViewMode.DAY) 1L else 7L
        setDate(if (forward) d.plusDays(step) else d.minusDays(step))
    }

    fun setMode(mode: ViewMode) {
        store.viewMode = mode.name
        ui = ui.copy(mode = mode)
    }

    fun togglePerson(id: String) {
        val hidden = ui.hiddenPersons.toMutableSet()
        if (!hidden.add(id)) hidden.remove(id)
        store.hiddenPersons = hidden
        ui = ui.copy(hiddenPersons = hidden)
    }

    fun openFromWidget(r: Widgets.Request) {
        setDate(r.day)
        ui = ui.copy(widgetRequest = r)
    }

    fun widgetRequestDone() {
        ui = ui.copy(widgetRequest = null)
    }

    fun clearError() {
        ui = ui.copy(error = null)
    }

    // ---------- Termine & Personen ----------

    private fun action(block: suspend (ApiClient) -> Unit, onSuccess: () -> Unit = {}) {
        val a = api ?: return
        viewModelScope.launch {
            ui = ui.copy(busy = true)
            try {
                block(a)
                ui = ui.copy(busy = false)
                onSuccess()
                load()
            } catch (e: Exception) {
                ui = ui.copy(busy = false, error = e.userMessage())
            }
        }
    }

    fun saveEvent(e: Event, onDone: () -> Unit) =
        action({
            when {
                e.id == null -> it.createEvent(e)
                e.wholeSeries -> it.updateSeries(e)
                else -> it.updateEvent(e)
            }
        }, onDone)

    fun deleteEvent(e: Event, onDone: () -> Unit) =
        action({ e.id?.let { id -> if (e.wholeSeries) it.deleteSeries(id) else it.deleteEvent(id) } }, onDone)

    /** Sucht auf dem Server, damit auch Termine außerhalb der geladenen Wochen gefunden werden, und in den Handy-Kalendern. */
    suspend fun search(q: String): List<SearchHit> {
        val own = withContext(Dispatchers.IO) { DeviceCalendars.search(getApplication(), DeviceCalendars.chosen(getApplication(), store), q) }
        val family = api?.searchEvents(q).orEmpty()
        return if (own.isEmpty()) family else (family + own).sortedBy { it.event.startAt().toInstant() }
    }

    fun saveBirthday(b: Birthday, onDone: () -> Unit) =
        action({ if (b.id == null) it.createBirthday(b) else it.updateBirthday(b) }, onDone)

    fun deleteBirthday(b: Birthday, onDone: () -> Unit) = action({ b.id?.let { id -> it.deleteBirthday(id) } }, onDone)

    /** Lädt die ganze Serie zum Bearbeiten. */
    fun loadSeries(e: Event, onLoaded: (Event) -> Unit) {
        val a = api ?: return
        val id = e.id ?: return
        viewModelScope.launch {
            ui = ui.copy(busy = true, error = null)
            try {
                val s = a.series(id)
                ui = ui.copy(busy = false)
                onLoaded(s)
            } catch (ex: Exception) {
                ui = ui.copy(busy = false, error = ex.userMessage())
            }
        }
    }

    fun savePerson(p: Person, onDone: () -> Unit) =
        action({ if (p.id == null) it.createPerson(p) else it.updatePerson(p) }, { onDone(); if (p.email.isNullOrBlank()) loadStatus() else watchSync() })

    fun deletePerson(id: String, onDone: () -> Unit) = action({ it.deletePerson(id) }, { onDone(); loadStatus() })

    fun syncNow() = action({ it.sync() }, { watchSync() })

    private var syncWatch: Job? = null

    /**
     * Fragt den Server alle 2 Sekunden nach dem Abgleich-Stand, bis er fertig ist (höchstens 10 Minuten),
     * damit „Abgleich läuft …“ sichtbar ist und die Termine danach sofort erscheinen.
     */
    private fun watchSync() {
        val a = api ?: return
        syncWatch?.cancel()
        syncWatch = viewModelScope.launch {
            // Kurz warten: der Server beginnt den Durchgang 1,5 s nach der Anforderung.
            ui = ui.copy(status = ui.status?.copy(syncBusy = true))
            val until = System.currentTimeMillis() + 10 * 60_000
            while (System.currentTimeMillis() < until) {
                delay(2000)
                val st = runCatching { a.status() }.getOrNull() ?: continue
                ui = ui.copy(status = st)
                if (!st.syncBusy) break
            }
            load()
        }
    }

    fun loadStatus() {
        val a = api ?: return
        viewModelScope.launch {
            try {
                ui = ui.copy(status = a.status())
                // Ältere Server kennen das noch nicht.
                runCatching { a.devices() }.onSuccess { ui = ui.copy(devices = it) }
            } catch (e: Exception) {
                ui = ui.copy(error = e.userMessage())
            }
        }
    }

    // ---------- Einstellungen ----------

    /** Fest eingebaute Server-Adresse (leer, wenn die App ohne gebaut wurde). */
    val defaultServerUrl: String = BuildConfig.DEFAULT_SERVER_URL

    /** Inhalt des QR-Codes, mit dem sich weitere Geräte verbinden. */
    fun pairingText(): String = Pairing.encode(ui.serverUrl, store.familyCode)

    /** Verbindet mit dem Inhalt eines gescannten QR-Codes. */
    fun connectWithPairing(text: String, onResult: (String?) -> Unit) {
        val p = Pairing.parse(text) ?: return onResult("Das ist kein Einrichtungs-Code des Familienkalenders")
        connect(p.server, p.code, onResult)
    }

    /** Ergänzt https:// und nimmt ohne Eingabe die eingebaute Adresse. */
    fun normalizeServer(url: String): String {
        val u = url.trim().trimEnd('/').ifEmpty { BuildConfig.DEFAULT_SERVER_URL }
        return if (u.isNotEmpty() && !u.startsWith("http://") && !u.startsWith("https://")) "https://$u" else u
    }

    /** Prüft die Verbindung und speichert sie bei Erfolg. Liefert null oder eine Fehlermeldung. */
    fun connect(url: String, token: String, onResult: (String?) -> Unit) {
        val u = normalizeServer(url)
        val t = token.trim()
        if (u.isEmpty()) {
            onResult("Bitte die Server-Adresse eingeben")
            return
        }
        if (t.isEmpty()) {
            onResult("Bitte den Familien-Code eingeben")
            return
        }
        viewModelScope.launch {
            ui = ui.copy(busy = true)
            try {
                val client = ApiClient(u, t)
                val status = client.status()
                store.serverUrl = u
                store.familyCode = t
                store.signOut()
                api = client
                revision = -1
                ui = ui.copy(configured = true, serverUrl = u, status = status, busy = false, error = null, mePersonId = null, hasFamilyCode = true)
                onResult(null)
                load()
            } catch (e: Exception) {
                ui = ui.copy(busy = false)
                onResult(e.userMessage())
            }
        }
    }

    // ---------- Anmeldung mit Microsoft ----------

    /** Öffnet die Microsoft-Anmeldung im Browser. Zurück geht es über [finishLogin]. */
    fun startLogin(server: String = ui.serverUrl.ifEmpty { defaultServerUrl }) {
        ui = ui.copy(loginMessage = null)
        try {
            MicrosoftLogin.open(getApplication(), store, server)
        } catch (e: Exception) {
            ui = ui.copy(loginMessage = e.userMessage())
        }
    }

    fun finishLogin(code: String) {
        val verifier = store.loginVerifier
        val server = store.loginServer
        if (verifier == null || server == null) {
            ui = ui.copy(loginMessage = "Die Anmeldung ist abgelaufen. Bitte nochmal anmelden.")
            return
        }
        store.loginVerifier = null
        viewModelScope.launch {
            ui = ui.copy(busy = true, loginMessage = null)
            try {
                val t = ApiClient(server, "").deviceToken(code, verifier)
                // War hier schon jemand angemeldet, dessen Zugang beenden.
                store.deviceId?.let { old -> runCatching { api?.deleteDevice(old) } }
                store.serverUrl = server
                store.signIn(t.token, t.device)
                api = ApiClient(server, t.token)
                revision = -1
                notifiedRevision = -1
                ui = ui.copy(configured = true, serverUrl = server, busy = false, error = null, mePersonId = t.device.personId)
                load()
                loadStatus()
            } catch (e: Exception) {
                ui = ui.copy(busy = false, loginMessage = "Anmeldung fehlgeschlagen: ${e.userMessage()}")
            }
        }
    }

    /** Meldet dieses Gerät ab. Mit gespeichertem Familien-Code zeigt es den Kalender weiter an. */
    fun signOut() {
        viewModelScope.launch {
            ui = ui.copy(busy = true)
            try {
                store.deviceId?.let { api?.deleteDevice(it) }
            } catch (e: ApiException) {
                // 401/404: war schon abgemeldet.
                if (e.code != 401 && e.code != 404) {
                    ui = ui.copy(busy = false, error = e.userMessage())
                    return@launch
                }
            } catch (e: Exception) {
                ui = ui.copy(busy = false, error = e.userMessage())
                return@launch
            }
            ui = ui.copy(busy = false)
            forgetLogin(null)
        }
    }

    /** Meldet ein anderes Gerät ab. */
    fun removeDevice(id: String) = action({ it.deleteDevice(id) }, { loadStatus() })

    private fun signedOutByServer(e: Exception): Boolean {
        if (e !is ApiException || e.code != 401 || store.deviceToken.isEmpty()) return false
        forgetLogin("Dieses Gerät wurde abgemeldet.")
        return true
    }

    private fun forgetLogin(message: String?) {
        store.signOut()
        val on = store.configured
        api = if (on) ApiClient(store.serverUrl, store.token) else null
        revision = -1
        notifiedRevision = -1
        ui = ui.copy(mePersonId = null, loginMessage = message, configured = on)
        if (on) refresh() else ui = ui.copy(persons = emptyList(), events = emptyList(), birthdays = emptyList(), status = null, devices = emptyList())
        Notifications.update(getApplication(), load = true)
        if (on) loadStatus()
    }

    // ---------- Benachrichtigungen ----------

    fun setNotify(n: NotifySettings) {
        store.notify = n
        ui = ui.copy(notify = n)
        Notifications.update(getApplication(), load = true)
    }

    fun testNotification() = Notifications.showTest(getApplication())

    // ---------- App-Updates ----------

    /** Fragt den Server nach einer neueren App-Version. [manual]: Ergebnis auch melden, wenn alles aktuell ist. */
    fun checkForUpdate(manual: Boolean = false) {
        val base = ui.serverUrl.takeIf { ui.configured } ?: return
        lastUpdateCheck = System.currentTimeMillis()
        viewModelScope.launch {
            try {
                val v = updater.check(base)
                if (manual && v != null) dismissedUpdate = 0
                val show = v?.takeIf { it.versionCode != dismissedUpdate }
                ui = ui.copy(
                    update = show,
                    updateMessage = if (manual && v == null) "Die App ist aktuell (Version $appVersionName)" else ui.updateMessage,
                )
            } catch (e: Exception) {
                if (manual) ui = ui.copy(updateMessage = "Update-Prüfung fehlgeschlagen: ${e.userMessage()}")
            }
        }
    }

    fun dismissUpdate() {
        dismissedUpdate = ui.update?.versionCode ?: 0
        ui = ui.copy(update = null)
    }

    fun clearUpdateMessage() {
        ui = ui.copy(updateMessage = null)
    }

    /** Lädt das Update und startet die Installation. */
    fun installUpdate() {
        val v = ui.update ?: return
        if (ui.updateProgress != null) return
        if (!updater.canInstall()) {
            ui = ui.copy(
                updateMessage = "Bitte bei „Familienkalender“ die Option „Aus dieser Quelle zulassen“ einschalten, " +
                    "zurückkehren und erneut auf „Installieren“ tippen."
            )
            updater.openInstallPermissionSettings()
            return
        }
        viewModelScope.launch {
            ui = ui.copy(updateProgress = 0f, updateMessage = null)
            try {
                var shown = 0f
                val file = updater.download(ui.serverUrl, v) { p ->
                    // Fortschritt kommt aus dem Download-Thread: gedrosselt auf dem Hauptthread anzeigen.
                    if (p - shown >= 0.02f || p >= 1f) {
                        shown = p
                        viewModelScope.launch { ui = ui.copy(updateProgress = p) }
                    }
                }
                updater.install(file)
                // Der Paketinstaller meldet sich über den UpdateReceiver; bei Erfolg startet Android die App neu.
            } catch (e: Exception) {
                ui = ui.copy(updateProgress = null, updateMessage = "Update fehlgeschlagen: ${e.userMessage()}")
            }
        }
    }

    fun setKeepScreenOn(v: Boolean) {
        store.keepScreenOn = v
        ui = ui.copy(keepScreenOn = v)
    }

    fun setDarkMode(v: DarkMode) {
        store.darkMode = v.name
        ui = ui.copy(darkMode = v)
        Notifications.update(getApplication(), load = false)
    }

    fun setImmersive(v: Boolean) {
        store.immersive = v
        ui = ui.copy(immersive = v)
    }
}

/**
 * Fasst die Kopien eines Termins für mehrere Personen zu einer Karte zusammen. Wurde eine Kopie in Outlook
 * geändert (anderer Titel oder andere Zeit), bleibt sie eine eigene Karte. Jede Karte kennt aber alle
 * Personen der Gruppe, damit Bearbeiten in der App für alle gilt. Wer den Termin nur zur Info hat, erscheint
 * nicht auf der Karte.
 */
internal fun mergeGroups(events: List<Event>, persons: List<Person>): List<Event> {
    val order = persons.mapIndexed { i, p -> p.id to i }.toMap()
    val byGroup = events.filter { it.groupId != null }.groupBy { it.groupId }
    val done = mutableSetOf<String>()
    val out = mutableListOf<Event>()
    for (e in events) {
        val g = e.groupId
        if (g == null) { out += e; continue }
        if (!done.add(g)) continue
        val rows = byGroup.getValue(g)
        // Suchtreffer kennen alle Personen der Gruppe, auch wenn deren Kopie kein Treffer ist.
        val all = rows.flatMap { it.personIds + it.personId }.distinct().sortedBy { order[it] ?: Int.MAX_VALUE }
        val info = rows.flatMap { it.infoIds.orEmpty() }.distinct()
        rows.groupBy { listOf(it.title, it.start, it.end, it.allDay, it.location) }.values.forEach { same ->
            val going = same.filter { it.personId !in info }.ifEmpty { same }
            val shown = going.map { it.personId }.distinct().sortedBy { order[it] ?: Int.MAX_VALUE }
            val first = going.minByOrNull { order[it.personId] ?: Int.MAX_VALUE }!!
            out += first.copy(
                personIds = all,
                infoIds = info,
                shownFor = shown,
                syncState = same.firstOrNull { it.pending }?.syncState ?: first.syncState,
            )
        }
    }
    return out
}
