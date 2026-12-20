package io.github.satiety83.familienkalender.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.satiety83.familienkalender.data.Event
import io.github.satiety83.familienkalender.data.Person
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

@Composable
fun EventCard(
    event: Event,
    people: List<Person>,
    day: LocalDate?,
    showPerson: Boolean,
    large: Boolean,
    onClick: () -> Unit,
) {
    val color = people.firstOrNull()?.color.toColor()
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(10.dp))
            .background(color.copy(alpha = 0.16f))
            .clickable(onClick = onClick),
    ) {
        // Farbstreifen: bei mehreren Personen je Person ein Abschnitt.
        Column(Modifier.width(5.dp).fillMaxHeight()) {
            if (people.size <= 1) Box(Modifier.fillMaxSize().background(color))
            else people.forEach { Box(Modifier.fillMaxWidth().weight(1f).background(it.color.toColor())) }
        }
        Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    timeLabel(event, day),
                    style = if (large) MaterialTheme.typography.labelLarge else MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (event.recurring) Text("  ↻", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (event.pending) Text("  ⇅", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            Text(
                event.title,
                style = if (large) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (showPerson && people.isNotEmpty()) {
                Text(
                    people.joinToString(", ") { it.name },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (people.size == 1) color else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (people.size > 1) {
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.padding(top = 2.dp)) {
                    people.forEach { PersonDot(it.color.toColor(), 9.dp) }
                }
            }
            event.location?.let {
                Text(
                    "📍 $it",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
