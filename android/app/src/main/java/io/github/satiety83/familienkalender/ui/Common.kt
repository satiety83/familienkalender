package io.github.satiety83.familienkalender.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.satiety83.familienkalender.data.Event
import io.github.satiety83.familienkalender.data.Person
import io.github.satiety83.familienkalender.data.onDevice
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.IsoFields
import java.util.Locale

val GERMAN: Locale = Locale.GERMANY
val timeFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", GERMAN)
val dayLongFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE, d. MMMM", GERMAN)
val dayShortFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("EE d.", GERMAN)
val dateFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("EE, d. MMM yyyy", GERMAN)
val monthFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("MMMM yyyy", GERMAN)

val PERSON_COLORS = listOf(
    "#E53935", "#FB8C00", "#FDD835", "#43A047", "#00ACC1",
    "#1E88E5", "#3949AB", "#8E24AA", "#D81B60", "#6D4C41", "#546E7A",
)

fun String?.toColor(): Color = runCatching { Color(android.graphics.Color.parseColor(this)) }.getOrDefault(Color(0xFF90A4AE))

fun weekNumber(d: LocalDate): Int = d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)

/** Aktuelle Uhrzeit, aktualisiert zum Minutenwechsel. */
@Composable
fun rememberNow(): State<LocalDateTime> = produceState(LocalDateTime.now()) {
    while (true) {
        value = LocalDateTime.now()
        delay((60 - LocalDateTime.now().second).coerceAtLeast(1) * 1000L)
    }
}

/** Termine, die den Tag berühren, ganztägige zuerst. */
fun eventsOnDay(events: List<Event>, day: LocalDate, zone: ZoneId = ZoneId.systemDefault()): List<Event> {
    val dayStart = day.atStartOfDay(zone).toInstant()
    val dayEnd = day.plusDays(1).atStartOfDay(zone).toInstant()
    return events.filter {
        val s = it.startAt(zone).toInstant()
        val e = it.endAt(zone).toInstant()
        s < dayEnd && (e > dayStart || (e == s && s >= dayStart))
    }.sortedWith(compareByDescending<Event> { it.allDay || spansWholeDay(it, day, zone) }.thenBy { it.start })
}

private fun spansWholeDay(e: Event, day: LocalDate, zone: ZoneId): Boolean =
    e.startAt(zone).toLocalDate().isBefore(day) && e.endAt(zone).toLocalDate().isAfter(day)

/** Titel, den der Server für Outlook-Termine ohne Betreff liefert. */
private const val NO_TITLE = "(ohne titel)"

/** Eine Karte in der Ansicht: ein Termin oder mehrere gleichnamige von verschiedenen Personen. */
data class DayCard(val events: List<Event>, val personIds: List<String>) {
    val key: String get() = events.first().let { it.id ?: it.hashCode().toString() }
}

/**
 * Fasst gleichnamige Termine verschiedener Personen zu einer Karte zusammen, wenn sie sich zeitlich
 * überschneiden. Nur für die Anzeige: Die Termine selbst bleiben getrennt. Termine aus Handy-Kalendern
 * bleiben immer für sich, weil sie sich nicht bearbeiten lassen.
 */
fun mergeSameTitle(events: List<Event>, persons: List<Person>): List<DayCard> {
    val clusters = mutableListOf<MutableList<Event>>()
    for (e in events) {
        val title = e.title.trim().lowercase(GERMAN)
        val match = if (title.isEmpty() || title == NO_TITLE || e.onDevice) null else clusters.firstOrNull { c ->
            !c.first().onDevice && c.first().title.trim().lowercase(GERMAN) == title &&
                c.all { overlaps(it, e) && it.displayPersons.none { p -> p in e.displayPersons } }
        }
        if (match != null) match += e else clusters += mutableListOf(e)
    }
    val order = persons.mapIndexed { i, p -> p.id to i }.toMap()
    return clusters.map { c ->
        DayCard(c.sortedBy { order[it.displayPersons.first()] ?: Int.MAX_VALUE }, c.flatMap { it.displayPersons }.distinct().sortedBy { order[it] ?: Int.MAX_VALUE })
    }
}

private fun overlaps(a: Event, b: Event): Boolean {
    val (aStart, aEnd) = a.startAt().toInstant() to a.endAt().toInstant()
    val (bStart, bEnd) = b.startAt().toInstant() to b.endAt().toInstant()
    return aStart == bStart || (aStart < bEnd && bStart < aEnd)
}

private fun sameTime(events: List<Event>) =
    events.distinctBy { Triple(it.startAt().toInstant(), it.endAt().toInstant(), it.allDay) }.size == 1

/** Der ganze Zeitraum einer Karte, wenn die Personen unterschiedliche Zeiten haben. */
fun wholeEvent(events: List<Event>): Event = if (sameTime(events)) events.first() else events.first().copy(
    start = events.minOf { it.startAt().toInstant() }.toString(),
    end = events.maxOf { it.endAt().toInstant() }.toString(),
    allDay = events.any { it.allDay },
)

/** Zeitangabe für die Karte, abhängig vom angezeigten Tag. */
fun timeLabel(e: Event, day: LocalDate?, zone: ZoneId = ZoneId.systemDefault()): String {
    val s = e.startAt(zone)
    val en = e.endAt(zone)
    if (e.allDay) {
        val lastDay = en.toLocalDate().minusDays(1)
        return if (lastDay.isAfter(s.toLocalDate())) "Ganztägig bis ${lastDay.format(DateTimeFormatter.ofPattern("d.M.", GERMAN))}" else "Ganztägig"
    }
    val multiDay = en.toLocalDate().isAfter(s.toLocalDate())
    if (!multiDay || day == null) return "${s.format(timeFmt)}–${en.format(timeFmt)}"
    return when {
        day == s.toLocalDate() -> "ab ${s.format(timeFmt)}"
        day == en.toLocalDate() -> "bis ${en.format(timeFmt)}"
        else -> "Ganztägig"
    }
}

@Composable
fun PersonDot(color: Color, size: Dp = 12.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(color))
}

@Composable
fun PersonAvatar(person: Person, size: Dp = 36.dp) {
    Box(
        Modifier.size(size).clip(CircleShape).background(person.color.toColor()),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            person.name.take(1).uppercase(),
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = (size.value * 0.45f).sp,
        )
    }
}

/**
 * Eine Karte der Tagesansicht. Bei mehreren Personen mit einem Verlauf aus deren Farben und allen Namen;
 * haben sie unterschiedliche Zeiten, steht die Zeit bei jedem Namen.
 *
 * [events]: die Termine hinter der Karte, [people]: alle Personen, die ihn haben.
 */
@Composable
fun EventCard(
    events: List<Event>,
    people: List<Person>,
    day: LocalDate?,
    showPerson: Boolean,
    large: Boolean,
    onClick: () -> Unit,
) {
    val event = events.first()
    val shared = people.size > 1
    val color = people.firstOrNull()?.color.toColor()
    val colors = people.map { it.color.toColor() }
    val sameTime = sameTime(events)
    val whole = wholeEvent(events)
    val background = if (shared) Brush.horizontalGradient(colors.map { it.copy(alpha = 0.28f) }) else SolidColor(color.copy(alpha = 0.16f))
    val stripe = if (shared) Brush.verticalGradient(colors) else SolidColor(color)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(background)
            // Farbstreifen links, so hoch wie der Inhalt (auch wenn die Namen umbrechen).
            .drawBehind { drawRect(stripe, size = Size(5.dp.toPx(), size.height)) }
            .clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(start = 13.dp, end = 8.dp, top = 6.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (event.onDevice) Text("📱 ", style = MaterialTheme.typography.labelMedium)
                Text(
                    timeLabel(whole, day),
                    style = if (large) MaterialTheme.typography.labelLarge else MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (events.any { it.recurring }) Text("  ↻", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (events.any { it.pending }) Text("  ⇅", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            Text(
                event.title.trim(),
                style = if (large) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (shared) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 2.dp)) {
                    people.forEach { p ->
                        val own = events.firstOrNull { p.id in it.displayPersons }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            PersonDot(p.color.toColor(), 9.dp)
                            Text(
                                " " + p.name + if (sameTime || own == null) "" else " " + timeLabel(own, day),
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            } else if (showPerson && people.isNotEmpty()) {
                Text(people.first().name, style = MaterialTheme.typography.labelMedium, color = color.asText())
            }
            val places = events.mapNotNull { it.location?.trim()?.ifEmpty { null } }.distinct()
            if (places.isNotEmpty()) {
                Text(
                    "📍 " + places.joinToString(" / "),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
