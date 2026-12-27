package io.github.satiety83.familienkalender.data

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.satiety83.familienkalender.MainActivity
import io.github.satiety83.familienkalender.R
import io.github.satiety83.familienkalender.mergeGroups
import io.github.satiety83.familienkalender.ui.DayCard
import io.github.satiety83.familienkalender.ui.GERMAN
import io.github.satiety83.familienkalender.ui.eventsOnDay
import io.github.satiety83.familienkalender.ui.mergeSameTitle
import io.github.satiety83.familienkalender.ui.timeFmt
import io.github.satiety83.familienkalender.ui.timeLabel
import io.github.satiety83.familienkalender.widget.Widgets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Vorlaufzeit „am Abend vorher“ (statt Minuten). */
const val LEAD_EVENING_BEFORE = -1
private val EVENING: LocalTime = LocalTime.of(19, 0)

/** Einstellungen der Benachrichtigungen auf diesem Gerät. */
data class NotifySettings(
    val enabled: Boolean = false,
    val leadMinutes: Int = 30,
    /** Personen, deren Termine nicht gemeldet werden. So sind neue Personen automatisch dabei. */
    val mutedPersons: Set<String> = emptySet(),
    /** Auch Termine melden, bei denen die angemeldete Person selbst dabei ist (das macht sonst Outlook). */
    val includeOwn: Boolean = false,
    val digest: Boolean = true,
    val digestTime: LocalTime = LocalTime.of(7, 0),
)

/** Zuletzt geladene Termine, damit Erinnerungen und Widget auch ohne Internet gehen. */
@Serializable
internal data class FamilyCache(
    val persons: List<Person>,
    val events: List<Event>,
    val birthdays: List<Birthday> = emptyList(),
    /** Wann geladen (Millisekunden seit 1970), 0 = unbekannt. */
    val loadedAt: Long = 0,
)

/**
 * Erinnerungen vor Terminen und Tagesüberblick. Gestellt wird immer nur ein Wecker, der auf den nächsten
 * Zeitpunkt; wenn er klingelt, wird gemeldet, was fällig ist, und der nächste gestellt.
 * Versorgt auch das Widget ([Widgets]), das dieselben Termine zeigt.
 */
object Notifications {
    private const val TAG = "Benachrichtigung"
    private const val CHANNEL_EVENTS = "termine"
    private const val CHANNEL_DIGEST = "tagesueberblick"
    private const val JOB_ID = 1
    private const val DAYS = 15L

    /** Verpasste Meldungen (Handy aus) werden noch so lange nachgeholt. */
    private val GRACE_EVENT: Duration = Duration.ofHours(2)
    private val GRACE_DIGEST: Duration = Duration.ofHours(4)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    // ---------- Von außen ----------

    fun allowed(context: Context): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    /** Termine neu laden (wenn möglich), Fälliges melden und den nächsten Wecker stellen. */
    fun update(context: Context, load: Boolean, onDone: () -> Unit = {}): Job {
        val app = context.applicationContext
        return scope.launch {
            try {
                mutex.withLock { run(app, load) }
            } catch (e: Exception) {
                Log.w(TAG, "Aktualisierung fehlgeschlagen", e)
            } finally {
                onDone()
            }
        }
    }

    fun showTest(context: Context) {
        createChannels(context)
        post(context, "probe", CHANNEL_EVENTS, "Probe", "So sehen Erinnerungen vom Familienkalender aus.", null)
    }

    private fun cacheFile(context: Context) = File(context.filesDir, "termine.json")

    internal fun readCache(context: Context): FamilyCache? =
        runCatching { ApiClient.json.decodeFromString<FamilyCache>(cacheFile(context).readText()) }.getOrNull()

    // ---------- Ablauf ----------

    private suspend fun run(app: Context, load: Boolean) {
        val store = SettingsStore(app)
        val s = store.notify
        val widgets = Widgets.exist(app)
        if (!store.configured || (!s.enabled && !widgets)) {
            cancelAlarm(app)
            app.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
            cacheFile(app).delete()
            Widgets.render(app, store, null)
            return
        }
        scheduleJob(app, if (widgets) 15 else 30)

        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        var cache = readCache(app)
        // Schon Bekanntes sofort zeigen, das Laden kann dauern.
        if (load && cache != null) Widgets.render(app, store, cache)
        if (load || cache == null) {
            try {
                val api = ApiClient(store.serverUrl, store.token)
                val today = LocalDate.now(zone).atStartOfDay(zone)
                cache = FamilyCache(
                    api.persons(), api.events(today.toInstant(), today.plusDays(DAYS).toInstant()), api.birthdays(), System.currentTimeMillis(),
                )
                cacheFile(app).writeText(ApiClient.json.encodeToString(cache))
            } catch (e: Exception) {
                // Ohne Verbindung weiter mit dem letzten Stand.
                Log.i(TAG, "Termine nicht geladen: ${e.message}")
            }
        }
        Widgets.render(app, store, cache)
        if (!s.enabled) {
            cancelAlarm(app)
            return
        }

        createChannels(app)
        val data = cache ?: FamilyCache(emptyList(), emptyList())
        val names = data.persons.associate { (it.id ?: "") to it.name }
        val wanted = { c: DayCard -> isWanted(c, s, store.mePersonId) }

        val seen = store.notified.toMutableMap()
        seen.values.removeIf { it < now.minus(Duration.ofDays(3)).toEpochMilli() }
        val upcoming = mutableListOf<Instant>()

        // Erinnerungen vor Terminen
        val cards = mergeSameTitle(mergeGroups(data.events, data.persons), data.persons).filter(wanted)
        for (c in cards) {
            val e = c.events.minBy { it.startAt(zone).toInstant() }
            val start = e.startAt(zone)
            val trigger = triggerFor(e, start, s.leadMinutes) ?: continue
            val key = "t|${e.title.trim().lowercase(GERMAN)}|${start.toInstant()}|${c.personIds.sorted().joinToString(",")}"
            when {
                trigger > now -> upcoming += trigger
                key in seen || start.toInstant() <= now || trigger < now.minus(GRACE_EVENT) -> Unit
                else -> {
                    seen[key] = now.toEpochMilli()
                    val people = c.personIds.mapNotNull { names[it] }.joinToString(", ")
                    post(app, key, CHANNEL_EVENTS, title(e, people), whenText(e, start, now.atZone(zone)), start.toInstant())
                }
            }
        }

        // Tagesüberblick
        if (s.digest) {
            val today = LocalDate.now(zone)
            val at = today.atTime(s.digestTime).atZone(zone).toInstant()
            val key = "u|$today"
            if (at > now) upcoming += at else upcoming += today.plusDays(1).atTime(s.digestTime).atZone(zone).toInstant()
            if (at <= now && key !in seen && at > now.minus(GRACE_DIGEST)) {
                seen[key] = now.toEpochMilli()
                val day = mergeSameTitle(eventsOnDay(mergeGroups(data.events, data.persons), today, zone), data.persons).filter(wanted)
                val birthdays = data.birthdays.filter { it.isOn(today) }
                if (day.isNotEmpty() || birthdays.isNotEmpty()) {
                    val lines = birthdays.map { "🎂 " + it.label(today.year) } + day.map { c ->
                        val e = c.events.first()
                        "${timeLabel(e, today, zone)}  ${e.title.trim()} (${c.personIds.mapNotNull { names[it] }.joinToString(", ")})"
                    }
                    val head = "Heute " + listOfNotNull(
                        birthdays.size.takeIf { it > 0 }?.let { if (it == 1) "1 Geburtstag" else "$it Geburtstage" },
                        day.size.takeIf { it > 0 }?.let { if (it == 1) "1 Termin" else "$it Termine" },
                    ).joinToString(" und ")
                    post(app, "ueberblick", CHANNEL_DIGEST, head, lines.joinToString("\n"), null)
                }
            }
        }

        store.notified = seen
        val next = upcoming.minOrNull()
        if (next == null) cancelAlarm(app) else setAlarm(app, next)
    }

    /**
     * Gemeldet wird, was mindestens eine ausgewählte Person hat. Hat die angemeldete Person den Termin selbst im
     * Kalender (auch nur zur Info), erinnert schon ihr Outlook; dann nur auf Wunsch.
     */
    private fun isWanted(c: DayCard, s: NotifySettings, me: String?): Boolean =
        if (me != null && (me in c.personIds || c.events.any { me in it.infoIds.orEmpty() })) s.includeOwn else c.personIds.any { it !in s.mutedPersons }

    /** null = keine Erinnerung (ganztägige Termine stehen im Tagesüberblick, außer bei „am Abend vorher“). */
    private fun triggerFor(e: Event, start: ZonedDateTime, lead: Int): Instant? = when {
        lead == LEAD_EVENING_BEFORE -> start.toLocalDate().minusDays(1).atTime(EVENING).atZone(start.zone).toInstant()
        e.allDay -> null
        else -> start.toInstant().minus(Duration.ofMinutes(lead.toLong()))
    }

    private fun title(e: Event, people: String) = if (people.isEmpty()) e.title.trim() else "$people: ${e.title.trim()}"

    private fun whenText(e: Event, start: ZonedDateTime, now: ZonedDateTime): String {
        val day = when (start.toLocalDate()) {
            now.toLocalDate() -> "Heute"
            now.toLocalDate().plusDays(1) -> "Morgen"
            else -> start.format(DateTimeFormatter.ofPattern("EEEE", GERMAN))
        }
        val time = if (e.allDay) "$day, ganztägig" else {
            val minutes = (Duration.between(now, start).seconds + 59) / 60
            "$day um ${start.format(timeFmt)} Uhr" + if (minutes in 1..59) " (in $minutes Minuten)" else ""
        }
        return time + (e.location?.trim()?.ifEmpty { null }?.let { "\n📍 $it" } ?: "")
    }

    // ---------- Android ----------

    private fun createChannels(context: Context) {
        val m = context.getSystemService(NotificationManager::class.java)
        m.createNotificationChannel(NotificationChannel(CHANNEL_EVENTS, "Erinnerung vor Terminen", NotificationManager.IMPORTANCE_HIGH))
        m.createNotificationChannel(NotificationChannel(CHANNEL_DIGEST, "Tagesüberblick", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun post(context: Context, key: String, channel: String, title: String, text: String, until: Instant?) {
        if (!allowed(context)) return
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .setPriority(if (channel == CHANNEL_EVENTS) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(open)
            .setAutoCancel(true)
        until?.let {
            // Verschwindet eine Stunde nach Beginn von selbst.
            n.setTimeoutAfter(Duration.between(Instant.now(), it).toMillis() + 3_600_000)
        }
        try {
            NotificationManagerCompat.from(context).notify(key, 1, n.build())
        } catch (e: SecurityException) {
            Log.w(TAG, "Benachrichtigungen sind nicht erlaubt", e)
        }
    }

    private fun alarmIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, NotificationReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun setAlarm(context: Context, at: Instant) {
        val m = context.getSystemService(AlarmManager::class.java)
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || m.canScheduleExactAlarms()
        if (exact) m.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), alarmIntent(context))
        else m.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), alarmIntent(context))
    }

    private fun cancelAlarm(context: Context) =
        context.getSystemService(AlarmManager::class.java).cancel(alarmIntent(context))

    /** Holt regelmäßig neue Termine, auch wenn die App zu ist (für das Widget so oft, wie Android es erlaubt). */
    private fun scheduleJob(context: Context, minutes: Long) {
        val js = context.getSystemService(JobScheduler::class.java)
        if (js.getPendingJob(JOB_ID)?.intervalMillis == minutes * 60_000L) return
        js.schedule(
            JobInfo.Builder(JOB_ID, ComponentName(context, NotificationJob::class.java))
                .setPeriodic(minutes * 60_000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build()
        )
    }
}

/** Wecker klingelt, Handy startet neu, App wurde aktualisiert oder die Uhr verstellt. */
class NotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        // Aus dem Speicher, damit die Meldung pünktlich kommt; neue Termine holt der Job.
        Notifications.update(context, load = false) { pending.finish() }
    }
}

class NotificationJob : JobService() {
    private var job: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        job = Notifications.update(this, load = true) { jobFinished(params, false) }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        job?.cancel()
        return true
    }
}
