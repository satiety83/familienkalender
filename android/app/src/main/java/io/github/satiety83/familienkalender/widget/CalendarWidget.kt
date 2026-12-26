package io.github.satiety83.familienkalender.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.createBitmap
import androidx.core.widget.RemoteViewsCompat
import io.github.satiety83.familienkalender.MainActivity
import io.github.satiety83.familienkalender.R
import io.github.satiety83.familienkalender.data.DeviceCalendars
import io.github.satiety83.familienkalender.data.FamilyCache
import io.github.satiety83.familienkalender.data.NotificationReceiver
import io.github.satiety83.familienkalender.data.Notifications
import io.github.satiety83.familienkalender.data.SettingsStore
import io.github.satiety83.familienkalender.data.onDevice
import io.github.satiety83.familienkalender.mergeGroups
import io.github.satiety83.familienkalender.ui.DarkMode
import io.github.satiety83.familienkalender.ui.DayCard
import io.github.satiety83.familienkalender.ui.GERMAN
import io.github.satiety83.familienkalender.ui.eventsOnDay
import io.github.satiety83.familienkalender.ui.fixedDark
import io.github.satiety83.familienkalender.ui.mergeSameTitle
import io.github.satiety83.familienkalender.ui.nextDarkSwitch
import io.github.satiety83.familienkalender.ui.timeLabel
import io.github.satiety83.familienkalender.ui.toColor
import io.github.satiety83.familienkalender.ui.wholeEvent
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Terminliste auf dem Startbildschirm. Die Daten kommen aus demselben Speicher wie die Erinnerungen. */
class CalendarWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        Notifications.update(context, load = false) { pending.finish() }
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        val store = SettingsStore(context)
        ids.forEach { store.forgetWidget(it) }
        // Beendet auch das regelmäßige Laden, wenn es niemand mehr braucht.
        val pending = goAsync()
        Notifications.update(context, load = false) { pending.finish() }
    }
}

object Widgets {
    private const val DAYS = 14L
    private const val MAX_ROWS = 80
    private val BLUE = 0xFF3557A6.toInt()
    /** Ab diesem Alter steht dabei, von wann die Termine sind. */
    private val STALE: Duration = Duration.ofHours(3)

    private val titleFmt = DateTimeFormatter.ofPattern("EE d. MMM", GERMAN)
    private val dayFmt = DateTimeFormatter.ofPattern("EEEE, d. MMMM", GERMAN)
    private val staleFmt = DateTimeFormatter.ofPattern("EE HH:mm", GERMAN)

    private fun ids(context: Context): IntArray =
        AppWidgetManager.getInstance(context)?.getAppWidgetIds(ComponentName(context, CalendarWidget::class.java)) ?: IntArray(0)

    fun exist(context: Context): Boolean = ids(context).isNotEmpty()

    /** Farben als Ressourcen, damit der Startbildschirm sie bei neuem Hintergrundbild oder nachts selbst anpasst. */
    private class Look(val background: Int, val text: Int, val muted: Int, val accent: Int)

    private val autoLook = Look(R.drawable.widget_bg, R.color.widget_text, R.color.widget_muted, R.color.widget_accent)
    private val lightLook = Look(R.drawable.widget_bg_light, R.color.widget_text_light, R.color.widget_muted_light, R.color.widget_accent_light)
    private val darkLook = Look(R.drawable.widget_bg_dark, R.color.widget_text_dark, R.color.widget_muted_dark, R.color.widget_accent_dark)

    private val dynAutoLook = Look(R.drawable.widget_dyn_bg, R.color.widget_dyn_text, R.color.widget_dyn_muted, R.color.widget_dyn_accent)
    private val dynLightLook =
        Look(R.drawable.widget_dyn_bg_light, R.color.widget_dyn_text_light, R.color.widget_dyn_muted_light, R.color.widget_dyn_accent_light)
    private val dynDarkLook =
        Look(R.drawable.widget_dyn_bg_dark, R.color.widget_dyn_text_dark, R.color.widget_dyn_muted_dark, R.color.widget_dyn_accent_dark)

    /** Farben des Handys gibt es ab Android 12. */
    val canUseSystemColors = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    /** [dark]: null = wie das Gerät. */
    private fun look(dynamic: Boolean, dark: Boolean?): Look = if (dynamic && canUseSystemColors) when (dark) {
        null -> dynAutoLook
        true -> dynDarkLook
        false -> dynLightLook
    } else when (dark) {
        null -> autoLook
        true -> darkLook
        false -> lightLook
    }

    private fun RemoteViews.color(context: Context, view: Int, method: String, color: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setColor(view, method, color)
        // Ältere Geräte: Steht dieselbe Farbe schon im Layout, dort lassen, damit sie nachts von selbst wechselt.
        else if (color != R.color.widget_text && color != R.color.widget_muted && color != R.color.widget_accent) {
            setInt(view, method, context.getColor(color))
        }
    }

    /** Zeichnet alle Widgets neu und stellt den Wecker für die nächste Änderung (Termin vorbei, neuer Tag, abends dunkel). */
    internal fun render(context: Context, store: SettingsStore, family: FamilyCache?) {
        val ids = ids(context)
        if (ids.isEmpty()) {
            context.getSystemService(AlarmManager::class.java).cancel(alarmIntent(context))
            DeviceCalendars.watch(context, on = false)
            return
        }
        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        val today = LocalDate.now(zone)
        val mode = store.darkMode?.let { runCatching { DarkMode.valueOf(it) }.getOrNull() } ?: DarkMode.SYSTEM

        // Kalender vom Handy kommen erst hier dazu, sie stehen nicht im Zwischenspeicher.
        val calendars = if (ids.any { store.widgetDeviceCalendars(it) }) DeviceCalendars.chosen(context, store) else emptyList()
        DeviceCalendars.watch(context, on = calendars.isNotEmpty())
        val cache = family?.copy(persons = family.persons + calendars.map { it.asPerson() })

        val days = if (cache == null) emptyList() else {
            val events = mergeGroups(cache.events, cache.persons) +
                DeviceCalendars.events(context, calendars, today.atStartOfDay(zone).toInstant(), today.plusDays(DAYS).atStartOfDay(zone).toInstant())
            (0 until DAYS).map { today.plusDays(it) }.map { day ->
                day to mergeSameTitle(eventsOnDay(events, day, zone), cache.persons).filter { c ->
                    // Was heute schon vorbei ist, macht Platz für das Nächste.
                    day != today || c.events.any { it.allDay || it.endAt(zone).toInstant() > now }
                }
            }
        }
        val manager = AppWidgetManager.getInstance(context)
        for (id in ids) {
            manager.updateAppWidget(id, widget(context, id, store, cache, days, today, now, zone, look(store.widgetSystemColors(id), mode.fixedDark())))
        }

        val next = buildList {
            add(today.plusDays(1).atStartOfDay(zone).toInstant())
            mode.nextDarkSwitch(LocalDateTime.now(zone))?.let { add(it.atZone(zone).toInstant()) }
            days.firstOrNull()?.second?.forEach { c -> c.events.forEach { if (!it.allDay) add(it.endAt(zone).toInstant()) } }
        }.filter { it > now }.min()
        setAlarm(context, next.plusSeconds(1))
    }

    private fun widget(
        context: Context, id: Int, store: SettingsStore, cache: FamilyCache?, days: List<Pair<LocalDate, List<DayCard>>>,
        today: LocalDate, now: Instant, zone: ZoneId, look: Look,
    ): RemoteViews {
        val v = RemoteViews(context.packageName, R.layout.widget)
        val stale = cache != null && cache.loadedAt > 0 && Duration.between(Instant.ofEpochMilli(cache.loadedAt), now) > STALE
        v.setTextViewText(
            R.id.widget_title,
            today.format(titleFmt) + if (stale) " (Stand ${Instant.ofEpochMilli(cache!!.loadedAt).atZone(zone).format(staleFmt)})" else "",
        )
        v.setInt(android.R.id.background, "setBackgroundResource", look.background)
        v.color(context, R.id.widget_title, "setTextColor", look.text)
        v.color(context, R.id.widget_add, "setTextColor", look.accent)
        v.color(context, R.id.widget_message, "setTextColor", look.muted)
        v.setOnClickPendingIntent(R.id.widget_title, openIntent(context, OPEN_DAY, today))
        v.setOnClickPendingIntent(R.id.widget_message, openIntent(context, OPEN_DAY, today))
        v.setOnClickPendingIntent(R.id.widget_add, openIntent(context, OPEN_NEW, null))
        v.setPendingIntentTemplate(R.id.widget_list, template(context))

        val rows = if (cache == null) emptyList() else rows(context, cache, days, store.widgetPersons(id), store.widgetDeviceCalendars(id), today, look)
        val message = when {
            !store.configured -> "Bitte zuerst die App öffnen und einrichten."
            cache == null -> "Noch keine Termine geladen. Zum Öffnen antippen."
            rows.isEmpty() -> "Keine Termine in den nächsten zwei Wochen"
            else -> null
        }
        v.setTextViewText(R.id.widget_message, message.orEmpty())
        v.setViewVisibility(R.id.widget_message, if (message == null) View.GONE else View.VISIBLE)
        v.setViewVisibility(R.id.widget_list, if (message == null) View.VISIBLE else View.GONE)
        val items = RemoteViewsCompat.RemoteCollectionItems.Builder().setViewTypeCount(2)
        rows.forEachIndexed { i, r -> items.addItem(i.toLong(), r) }
        RemoteViewsCompat.setRemoteAdapter(context, v, id, R.id.widget_list, items.build())
        return v
    }

    private fun rows(
        context: Context, cache: FamilyCache, days: List<Pair<LocalDate, List<DayCard>>>, only: Set<String>?, device: Boolean, today: LocalDate, look: Look,
    ): List<RemoteViews> {
        val persons = cache.persons.associateBy { it.id ?: "" }
        val out = mutableListOf<RemoteViews>()
        for ((day, all) in days) {
            val cards = all.filter { c -> if (c.events.first().onDevice) device else only == null || c.personIds.any { it in only } }
            val birthdays = cache.birthdays.filter { it.isOn(day) }
            if (cards.isEmpty() && birthdays.isEmpty()) continue
            if (out.size >= MAX_ROWS) break
            val head = when (day) {
                today -> "Heute"
                today.plusDays(1) -> "Morgen"
                else -> day.format(dayFmt)
            }
            out += RemoteViews(context.packageName, R.layout.widget_day).apply {
                setTextViewText(R.id.widget_day, head)
                color(context, R.id.widget_day, "setTextColor", look.accent)
                setOnClickFillInIntent(R.id.widget_day, dayExtra(day))
            }
            birthdays.forEach { out += card(context, "🎂 " + it.label(day.year), null, null, day, look) }
            cards.forEach { c ->
                val people = c.personIds.mapNotNull { persons[it] }
                val place = c.events.firstNotNullOfOrNull { e -> e.location?.trim()?.ifEmpty { null } }
                val info = listOfNotNull(timeLabel(wholeEvent(c.events), day), people.joinToString(", ") { if (c.events.first().onDevice) "📱 " + it.name else it.name }.ifEmpty { null }, place)
                out += card(
                    context, c.events.first().title.trim(), info.joinToString(" · "),
                    people.map { it.color.toColor().toArgb() }.ifEmpty { listOf(BLUE) }, day, look,
                )
            }
        }
        return out
    }

    /** [colors]: Farben der Personen; null = Geburtstag, in der Farbe des Widgets. */
    private fun card(context: Context, title: String, info: String?, colors: List<Int>?, day: LocalDate, look: Look) =
        RemoteViews(context.packageName, R.layout.widget_event).apply {
            setTextViewText(R.id.widget_event_title, title)
            setTextViewText(R.id.widget_event_info, info.orEmpty())
            setViewVisibility(R.id.widget_event_info, if (info == null) View.GONE else View.VISIBLE)
            color(context, R.id.widget_event_title, "setTextColor", look.text)
            color(context, R.id.widget_event_info, "setTextColor", look.muted)
            setImageViewBitmap(R.id.widget_tint, gradient(colors ?: listOf(BLUE), horizontal = true))
            setInt(R.id.widget_tint, "setImageAlpha", 60)
            setImageViewBitmap(R.id.widget_stripe, gradient(colors ?: listOf(BLUE), horizontal = false))
            for (v in listOf(R.id.widget_tint, R.id.widget_stripe)) {
                // Immer setzen: Der Startbildschirm verwendet Zeilen wieder, ein alter Filter bliebe sonst stehen.
                if (colors == null) color(context, v, "setColorFilter", look.accent) else setInt(v, "setColorFilter", 0)
            }
            setOnClickFillInIntent(R.id.widget_row, dayExtra(day))
        }

    /** Winziges Bild mit dem Farbverlauf der Personen; das Widget zieht es auf die Größe der Karte. */
    private fun gradient(colors: List<Int>, horizontal: Boolean): Bitmap {
        val n = if (colors.size == 1) 1 else 128
        val b = if (horizontal) createBitmap(n, 1) else createBitmap(1, n)
        if (colors.size == 1) b.eraseColor(colors.first())
        else Canvas(b).drawPaint(Paint().apply {
            shader = LinearGradient(0f, 0f, b.width.toFloat() * (if (horizontal) 1 else 0), b.height.toFloat() * (if (horizontal) 0 else 1), colors.toIntArray(), null, Shader.TileMode.CLAMP)
        })
        return b
    }

    // ---------- Antippen ----------

    private const val OPEN_DAY = "io.github.satiety83.familienkalender.TAG"
    private const val OPEN_NEW = "io.github.satiety83.familienkalender.NEU"
    private const val EXTRA_DAY = "tag"

    /** Was ein Tipp auf das Widget in der App öffnen soll. */
    data class Request(val day: LocalDate, val newEvent: Boolean)

    fun requestFrom(intent: Intent): Request? = when (intent.action) {
        OPEN_NEW -> Request(LocalDate.now(), true)
        OPEN_DAY -> Request(
            intent.getStringExtra(EXTRA_DAY)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: LocalDate.now(), false,
        )
        else -> null
    }

    private fun appIntent(context: Context, action: String) =
        Intent(context, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun dayExtra(day: LocalDate) = Intent().putExtras(Bundle().apply { putString(EXTRA_DAY, day.toString()) })

    private fun openIntent(context: Context, action: String, day: LocalDate?): PendingIntent = PendingIntent.getActivity(
        context, 1, appIntent(context, action).apply { if (day != null) putExtras(dayExtra(day)) },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Vorlage für die Zeilen: Jede ergänzt ihren Tag, darum muss sie veränderbar sein. */
    private fun template(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 2, appIntent(context, OPEN_DAY),
        PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0,
    )

    // ---------- Wecker ----------

    private fun alarmIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 1, Intent(context, NotificationReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Weckt das Gerät nicht: Schläft es, wird das Widget beim nächsten Aufwachen aktualisiert. */
    private fun setAlarm(context: Context, at: Instant) {
        val m = context.getSystemService(AlarmManager::class.java)
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || m.canScheduleExactAlarms()
        if (exact) m.setExact(AlarmManager.RTC, at.toEpochMilli(), alarmIntent(context))
        else m.set(AlarmManager.RTC, at.toEpochMilli(), alarmIntent(context))
    }
}
