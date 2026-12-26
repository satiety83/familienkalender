package io.github.satiety83.familienkalender.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.satiety83.familienkalender.UiState
import io.github.satiety83.familienkalender.data.Birthday
import io.github.satiety83.familienkalender.data.Event
import java.time.DayOfWeek
import java.time.LocalDate

/** Wochenansicht für das Tablet: sieben Spalten, Termine als Karten. */
@Composable
fun WeekView(
    s: UiState,
    onDayHeaderClick: (LocalDate) -> Unit,
    onEmptyClick: (LocalDate) -> Unit,
    onEventClick: (List<Event>) -> Unit,
    onBirthdayClick: (Birthday) -> Unit,
) {
    val weekStart = s.selectedDate.with(DayOfWeek.MONDAY)
    val today = LocalDate.now()
    val events = s.visibleEvents
    val persons = s.personById
    Row(
        Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (i in 0 until 7) {
            val day = weekStart.plusDays(i.toLong())
            val isToday = day == today
            val weekend = day.dayOfWeek == DayOfWeek.SATURDAY || day.dayOfWeek == DayOfWeek.SUNDAY
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        when {
                            isToday -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            weekend -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f)
                            else -> MaterialTheme.colorScheme.surface
                        }
                    )
                    .clickable { onEmptyClick(day) }
                    .padding(6.dp),
            ) {
                DayHeader(day, isToday, Modifier.clickable { onDayHeaderClick(day) })
                Spacer(Modifier.height(6.dp))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxSize()) {
                    items(s.birthdays.filter { it.isOn(day) }, key = { "g${it.id}" }) { b -> BirthdayCard(b, day) { onBirthdayClick(b) } }
                    items(mergeSameTitle(eventsOnDay(events, day), s.persons), key = { it.key }) { card ->
                        EventCard(card.events, card.personIds.mapNotNull { persons[it] }, day, showPerson = false, large = false) { onEventClick(card.events) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayHeader(day: LocalDate, isToday: Boolean, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            day.format(java.time.format.DateTimeFormatter.ofPattern("EE", GERMAN)),
            style = MaterialTheme.typography.titleMedium,
            color = if (isToday) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(6.dp))
        Box(
            Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(if (isToday) MaterialTheme.colorScheme.primary else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                day.dayOfMonth.toString(),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = if (isToday) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/** Tagesansicht: auf dem Tablet eine Spalte pro Person, auf dem Handy eine Liste. */
@Composable
fun DayView(
    s: UiState,
    columnsPerPerson: Boolean,
    onEmptyClick: (LocalDate, String?) -> Unit,
    onEventClick: (List<Event>) -> Unit,
    onBirthdayClick: (Birthday) -> Unit,
) {
    val day = s.selectedDate
    val events = eventsOnDay(s.visibleEvents, day)
    val persons = s.personById
    val cards = mergeSameTitle(events, s.persons)
    if (!columnsPerPerson || s.visiblePersons.isEmpty()) {
        EventList(
            groups = listOf(day to events),
            s = s,
            emptyText = "Keine Termine an diesem Tag",
            onDayClick = { onEmptyClick(it, null) },
            onEventClick = onEventClick,
            onBirthdayClick = onBirthdayClick,
        )
        return
    }
    Column(Modifier.fillMaxSize()) {
        val birthdays = s.birthdays.filter { it.isOn(day) }
        if (birthdays.isNotEmpty()) {
            Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                birthdays.forEach { b -> Box(Modifier.weight(1f)) { BirthdayCard(b, day) { onBirthdayClick(b) } } }
            }
        }
        Row(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (p in s.visiblePersons + s.visibleCalendars) {
                val onDevice = p in s.calendars
                // Jede Person behält ihren eigenen Termin; die Karte zeigt, wer ihn noch hat.
                val mine = cards.flatMap { card -> card.events.filter { p.id in it.displayPersons }.map { it to card.personIds } }
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(14.dp))
                        .background(p.color.toColor().copy(alpha = 0.07f))
                        .clickable { onEmptyClick(day, p.id.takeIf { !onDevice }) }
                        .padding(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PersonAvatar(p, 40.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(if (onDevice) "📱 " + p.name else p.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.height(10.dp))
                    if (mine.isEmpty()) {
                        Text(
                            "frei",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                            textAlign = TextAlign.Center,
                        )
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxSize()) {
                        items(mine, key = { (ev, _) -> ev.id ?: ev.hashCode().toString() }) { (ev, people) ->
                            EventCard(listOf(ev), people.mapNotNull { persons[it] }, day, showPerson = false, large = true) { onEventClick(listOf(ev)) }
                        }
                    }
                }
            }
        }
    }
}

/** Liste der nächsten Tage, nur Tage mit Terminen (heute immer). */
@Composable
fun AgendaView(s: UiState, onDayClick: (LocalDate) -> Unit, onEventClick: (List<Event>) -> Unit, onBirthdayClick: (Birthday) -> Unit) {
    val today = LocalDate.now()
    val groups = (0 until 28).map { s.selectedDate.plusDays(it.toLong()) }
        .map { it to eventsOnDay(s.visibleEvents, it) }
        .filter { (d, ev) -> ev.isNotEmpty() || d == today || d == s.selectedDate || s.birthdays.any { it.isOn(d) } }
    EventList(groups, s, emptyText = "Keine Termine", onDayClick = onDayClick, onEventClick = onEventClick, onBirthdayClick = onBirthdayClick)
}

@Composable
private fun EventList(
    groups: List<Pair<LocalDate, List<Event>>>,
    s: UiState,
    emptyText: String,
    onDayClick: (LocalDate) -> Unit,
    onEventClick: (List<Event>) -> Unit,
    onBirthdayClick: (Birthday) -> Unit,
) {
    val today = LocalDate.now()
    val persons = s.personById
    // Bei neuem Datum oben anfangen. Sonst hält die Liste den bisher obersten Tag fest, und beim Zurückgehen
    // stehen die früheren Tage unsichtbar darüber.
    val listState = remember(s.selectedDate, s.dateJumps) { LazyListState() }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for ((day, events) in groups) {
            item(key = "h$day") {
                val label = when (day) {
                    today -> "Heute · " + day.format(dayLongFmt)
                    today.plusDays(1) -> "Morgen · " + day.format(dayLongFmt)
                    else -> day.format(dayLongFmt)
                }
                Text(
                    label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (day == today) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onDayClick(day) }
                        .padding(top = 14.dp, bottom = 2.dp),
                )
            }
            val birthdays = s.birthdays.filter { it.isOn(day) }
            items(birthdays, key = { "$day/g${it.id}" }) { b -> BirthdayCard(b, day) { onBirthdayClick(b) } }
            if (events.isEmpty() && birthdays.isEmpty()) {
                item(key = "e$day") {
                    Text(emptyText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(mergeSameTitle(events, s.persons), key = { "$day/${it.key}" }) { card ->
                EventCard(card.events, card.personIds.mapNotNull { persons[it] }, day, showPerson = true, large = true) { onEventClick(card.events) }
            }
        }
        item { Spacer(Modifier.height(88.dp)) }
    }
}
