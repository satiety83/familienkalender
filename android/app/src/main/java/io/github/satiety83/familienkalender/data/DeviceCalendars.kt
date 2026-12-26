package io.github.satiety83.familienkalender.data

import android.Manifest
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Instances
import android.text.Html
import android.util.Log
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** Ein Kalender, der auf dem Handy eingerichtet ist (z. B. der Dienstkalender). */
data class DeviceCalendar(val id: Long, val name: String, val account: String, val color: String, val synced: Boolean) {
    /** Für die Anzeige verhält sich ein Handy-Kalender wie eine Person: Name, Farbe, ein- und ausblenden. */
    fun asPerson() = Person(id = "$DEVICE_PREFIX$id", name = name, color = color)
}

private const val DEVICE_PREFIX = "kalender:"

/** Termin aus einem Kalender des Handys: nur ansehen, nie an den Server schicken. */
val Event.onDevice: Boolean get() = personId.startsWith(DEVICE_PREFIX)

/**
 * Liest die auf dem Handy eingerichteten Kalender. Die Termine bleiben auf diesem Gerät: Sie gehen weder an den
 * Server noch in den Zwischenspeicher, sondern werden zum Anzeigen jedes Mal frisch gelesen.
 */
object DeviceCalendars {
    private const val TAG = "Handykalender"
    private const val JOB_ID = 2

    fun allowed(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** Alle Kalender auf dem Handy, auch nicht ausgewählte, mit der Farbe vom Handy. */
    fun all(context: Context): List<DeviceCalendar> = query(
        context, Calendars.CONTENT_URI,
        arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME, Calendars.CALENDAR_COLOR, Calendars.SYNC_EVENTS),
        null, "${Calendars.ACCOUNT_NAME}, ${Calendars.CALENDAR_DISPLAY_NAME}",
    ) { c ->
        val account = c.getString(2).orEmpty()
        DeviceCalendar(
            id = c.getLong(0),
            name = c.getString(1)?.trim()?.ifEmpty { null } ?: account.ifEmpty { "Kalender" },
            account = account,
            color = "#%06X".format(c.getInt(3) and 0xFFFFFF),
            synced = c.getInt(4) != 0,
        )
    }

    /** Die in den Einstellungen ausgewählten Kalender, die es noch gibt. */
    fun chosen(context: Context, store: SettingsStore): List<DeviceCalendar> {
        val ids = store.deviceCalendars
        if (ids.isEmpty()) return emptyList()
        val colors = store.deviceCalendarColors
        return all(context).filter { it.id.toString() in ids }.map { it.copy(color = colors[it.id.toString()] ?: it.color) }
    }

    fun events(context: Context, calendars: List<DeviceCalendar>, from: Instant, to: Instant): List<Event> {
        if (calendars.isEmpty()) return emptyList()
        val zone = ZoneId.systemDefault()
        // Einen Tag weiter fassen: Ganztägige Termine stehen in Weltzeit im Kalender.
        val uri = Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, from.minusSeconds(86_400).toEpochMilli())
            ContentUris.appendId(it, to.plusSeconds(86_400).toEpochMilli())
        }.build()
        // Abgesagte und abgelehnte Termine weglassen.
        val where = "${Instances.CALENDAR_ID} IN (${calendars.joinToString(",") { it.id.toString() }})" +
            " AND (${Instances.STATUS} IS NULL OR ${Instances.STATUS} != ${Instances.STATUS_CANCELED})" +
            " AND (${Instances.SELF_ATTENDEE_STATUS} IS NULL OR ${Instances.SELF_ATTENDEE_STATUS} != ${CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED})"
        return query(
            context, uri,
            arrayOf(
                Instances.EVENT_ID, Instances.CALENDAR_ID, Instances.TITLE, Instances.BEGIN, Instances.END,
                Instances.ALL_DAY, Instances.EVENT_LOCATION, Instances.DESCRIPTION, Instances.RRULE,
            ),
            where, Instances.BEGIN,
        ) { c ->
            val allDay = c.getInt(5) != 0
            fun time(ms: Long): String {
                val t = Instant.ofEpochMilli(ms)
                return (if (allDay) t.atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(zone).toInstant() else t).toString()
            }
            Event(
                id = "$DEVICE_PREFIX${c.getLong(0)}:${c.getLong(3)}",
                personId = "$DEVICE_PREFIX${c.getLong(1)}",
                title = c.getString(2)?.trim()?.ifEmpty { null } ?: "(Ohne Titel)",
                start = time(c.getLong(3)),
                end = time(c.getLong(4)),
                allDay = allDay,
                location = c.getString(6),
                notes = c.getString(7),
                recurring = !c.getString(8).isNullOrEmpty(),
            )
        }
    }

    /** Sucht wie der Server: alle Wörter in Titel, Ort oder Notizen; von einer Serie nur den nächsten Termin. */
    fun search(context: Context, calendars: List<DeviceCalendar>, q: String): List<SearchHit> {
        val now = Instant.now()
        val words = q.trim().split(Regex("\\s+"))
        return events(context, calendars, now.minusSeconds(60 * 86_400L), now.plusSeconds(400 * 86_400L))
            .filter { e -> words.all { w -> listOf(e.title, e.location, e.notes).any { it?.contains(w, ignoreCase = true) == true } } }
            .groupBy { it.id!!.substringBeforeLast(':') }
            .values.map { list ->
                val coming = list.filter { it.endAt().toInstant() > now }
                if (coming.isEmpty()) SearchHit(list.last()) else SearchHit(coming.first(), coming.size - 1)
            }
            .sortedBy { it.event.startAt().toInstant() }
    }

    /** Öffnet den Termin in der Kalender-App des Handys. */
    fun open(context: Context, e: Event) {
        val id = e.id!!.split(':')[1].toLong()
        context.startActivity(
            Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id))
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, e.id.substringAfterLast(':').toLong())
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, e.endAt().toInstant().toEpochMilli())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** Notizen kommen je nach Kalender als HTML. */
    fun plainNotes(e: Event): String? {
        val n = e.notes ?: return null
        val text = if (Regex("<[a-zA-Z/][^>]*>").containsMatchIn(n)) Html.fromHtml(n, Html.FROM_HTML_MODE_COMPACT).toString() else n
        return text.trim().ifEmpty { null }
    }

    private fun <T> query(context: Context, uri: Uri, columns: Array<String>, where: String?, order: String, read: (Cursor) -> T): List<T> {
        if (!allowed(context)) return emptyList()
        return try {
            context.contentResolver.query(uri, columns, where, null, order)?.use { c ->
                buildList { while (c.moveToNext()) add(read(c)) }
            }.orEmpty()
        } catch (e: Exception) {
            // Manche Hersteller-Kalender antworten nicht sauber; die Familientermine sollen trotzdem erscheinen.
            Log.w(TAG, "Kalender nicht lesbar", e)
            emptyList()
        }
    }

    /** Meldet sich einmal, sobald sich in einem Handy-Kalender etwas ändert (für das Widget). */
    internal fun watch(context: Context, on: Boolean, renew: Boolean = false) {
        val js = context.getSystemService(JobScheduler::class.java)
        if (!on) return js.cancel(JOB_ID)
        if (!renew && js.getPendingJob(JOB_ID) != null) return
        js.schedule(
            JobInfo.Builder(JOB_ID, ComponentName(context, DeviceCalendarJob::class.java))
                .addTriggerContentUri(JobInfo.TriggerContentUri(CalendarContract.CONTENT_URI, JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS))
                .setTriggerContentUpdateDelay(2_000)
                .setTriggerContentMaxDelay(30_000)
                .build()
        )
    }
}

/** Ein Handy-Kalender hat sich geändert: Widget neu zeichnen und weiter beobachten. */
class DeviceCalendarJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        // Erst nach dem Zeichnen neu anmelden, sonst bricht Android diesen Durchgang ab.
        Notifications.update(this, load = false) {
            if (SettingsStore(this).deviceCalendars.isNotEmpty()) DeviceCalendars.watch(this, on = true, renew = true)
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false
}
