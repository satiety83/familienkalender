package io.github.satiety83.familienkalender.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.satiety83.familienkalender.data.Event
import io.github.satiety83.familienkalender.data.Person
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

/** Vorlage für einen neuen Termin am gewählten Tag. */
fun newEventDraft(day: LocalDate, personId: String, zone: ZoneId = ZoneId.systemDefault()): Event {
    val now = LocalDateTime.now()
    val startTime = if (day == now.toLocalDate()) LocalTime.of((now.hour + 1).coerceAtMost(23), 0) else LocalTime.of(9, 0)
    val start = ZonedDateTime.of(day, startTime, zone)
    return Event(
        personId = personId,
        title = "",
        start = start.toInstant().toString(),
        end = start.plusHours(1).toInstant().toString(),
    )
}

@Composable
fun EventEditorDialog(
    event: Event,
    persons: List<Person>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: (Event) -> Unit,
    onDelete: () -> Unit,
    error: String? = null,
) {
    val zone = ZoneId.systemDefault()
    val s0 = event.startAt(zone)
    val e0 = event.endAt(zone)

    var title by remember { mutableStateOf(event.title) }
    // Ausgewählte Personen in der Reihenfolge der Personenliste.
    var selected by remember { mutableStateOf(event.members.toSet()) }
    // Wer davon den Termin nur zur Info bekommt. Mindestens eine Person ist immer dabei.
    var informed by remember { mutableStateOf(event.infoIds.orEmpty().toSet()) }
    fun choose(ids: Set<String>) {
        selected = ids
        informed = informed.intersect(ids).takeIf { it.size < ids.size }.orEmpty()
    }
    var allDay by remember { mutableStateOf(event.allDay) }
    var startDate by remember { mutableStateOf(s0.toLocalDate()) }
    var startTime by remember { mutableStateOf(s0.toLocalTime().withSecond(0).withNano(0)) }
    // Bei ganztägigen Terminen ist das gespeicherte Ende exklusiv (Folgetag 00:00); angezeigt wird der letzte Tag.
    var endDate by remember {
        mutableStateOf(if (event.allDay) e0.toLocalDate().minusDays(1).coerceAtLeast(s0.toLocalDate()) else e0.toLocalDate())
    }
    var endTime by remember { mutableStateOf(e0.toLocalTime().withSecond(0).withNano(0)) }
    var location by remember { mutableStateOf(event.location ?: "") }
    var notes by remember { mutableStateOf(event.notes ?: "") }
    var recurrence by remember { mutableStateOf(event.recurrence) }

    var picker by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }

    fun startDateTime() = ZonedDateTime.of(startDate, startTime, zone)
    fun endDateTime() = ZonedDateTime.of(endDate, endTime, zone)
    val invalid = !allDay && endDateTime().isBefore(startDateTime())
    val untilTooEarly = recurrence?.until?.let { LocalDate.parse(it) < startDate } == true

    fun build(): Event {
        val (s, e) = if (allDay) {
            startDate.atStartOfDay(zone) to endDate.coerceAtLeast(startDate).plusDays(1).atStartOfDay(zone)
        } else {
            startDateTime() to endDateTime()
        }
        val ids = persons.mapNotNull { it.id }.filter { it in selected }.ifEmpty { selected.toList() }
        return event.copy(
            personId = ids.firstOrNull { it !in informed } ?: ids.first(),
            personIds = ids,
            infoIds = ids.filter { it in informed },
            title = title.trim(),
            allDay = allDay,
            start = s.toInstant().toString(),
            end = e.toInstant().toString(),
            location = location.trim().ifEmpty { null },
            notes = notes.trim().ifEmpty { null },
            recurrence = recurrence,
        )
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(0.94f).padding(vertical = 24.dp),
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    when {
                        event.id == null -> "Neuer Termin"
                        event.wholeSeries -> "Ganze Serie bearbeiten"
                        else -> "Termin bearbeiten"
                    },
                    style = MaterialTheme.typography.headlineSmall,
                )
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Titel") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Text("Für wen?", style = MaterialTheme.typography.labelLarge)
                val allIds = persons.mapNotNull { it.id }.toSet()
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (allIds.size > 1) {
                        FilterChip(
                            selected = selected.containsAll(allIds),
                            onClick = {
                                choose(if (selected.containsAll(allIds)) setOf(event.members.first()) else allIds)
                            },
                            label = { Text("Alle") },
                        )
                    }
                    for (p in persons) {
                        val id = p.id ?: continue
                        FilterChip(
                            selected = id in selected,
                            // Mindestens eine Person bleibt ausgewählt.
                            onClick = {
                                if (id !in selected) choose(selected + id)
                                else if (selected.size > 1) choose(selected - id)
                            },
                            label = { Text(p.name) },
                            leadingIcon = { PersonDot(p.color.toColor()) },
                        )
                    }
                }
                if (selected.size > 1) {
                    val chosen = persons.filter { it.id in selected }
                    for (p in chosen) {
                        val id = p.id ?: continue
                        val info = id in informed
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PersonDot(p.color.toColor())
                            Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            FilterChip(selected = !info, onClick = { informed = informed - id }, label = { Text("dabei") })
                            FilterChip(
                                selected = info,
                                enabled = info || informed.size < chosen.size - 1,
                                onClick = { informed = informed + id },
                                label = { Text("nur zur Info") },
                            )
                        }
                    }
                    val going = chosen.filter { it.id !in informed }.map { it.name }
                    Text(
                        "Jede Person mit Microsoft-365-Adresse bekommt den Termin in ihren Outlook-Kalender." +
                            if (informed.isEmpty()) "" else " Bei „nur zur Info“ steht dort davor, wessen Termin es ist: " +
                                "„${joinNames(going)}: ${title.trim().ifEmpty { "Titel" }}“.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Ganztägig", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    Switch(checked = allDay, onCheckedChange = { allDay = it })
                }

                DateTimeRow(
                    label = if (event.wholeSeries) "Erster" else "Beginn",
                    date = startDate,
                    time = startTime.takeUnless { allDay },
                    onDate = { picker = "startDate" },
                    onTime = { picker = "startTime" },
                )
                DateTimeRow(
                    label = "Ende",
                    date = endDate,
                    time = endTime.takeUnless { allDay },
                    onDate = { picker = "endDate" },
                    onTime = { picker = "endTime" },
                )
                if (invalid) {
                    Text("Das Ende liegt vor dem Beginn.", color = MaterialTheme.colorScheme.error)
                }

                if (event.wholeSeries && event.recurrenceFixed) {
                    Text(
                        "↻ Diese Wiederholung wurde in Outlook festgelegt. Tag und Rhythmus lassen sich nur dort ändern.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (event.wholeSeries || !event.recurring) {
                    RecurrenceFields(recurrence, startDate, allowNone = !event.wholeSeries) { recurrence = it }
                    if (untilTooEarly) Text("Die Serie endet, bevor sie beginnt.", color = MaterialTheme.colorScheme.error)
                }

                OutlinedTextField(
                    value = location,
                    onValueChange = { location = it },
                    label = { Text("Ort") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("Notizen") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (event.recurring) {
                    Text(
                        if (event.wholeSeries) "↻ Änderungen gelten für alle Termine der Serie, auch für vergangene. Änderst du Zeit oder " +
                            "Rhythmus, gehen einzeln verschobene oder gelöschte Termine der Serie verloren."
                        else "↻ Teil einer Terminserie: Änderungen gelten nur für diesen einen Termin.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (event.id != null) {
                        TextButton(onClick = { confirmDelete = true }, enabled = !busy) {
                            Text("Löschen", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(onClick = onDismiss) { Text("Abbrechen") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onSave(build()) },
                        enabled = !busy && title.isNotBlank() && !invalid && !untilTooEarly,
                    ) { Text("Speichern") }
                }
            }
        }
    }

    when (picker) {
        "startDate" -> DatePickDialog(startDate, { picker = null }) { d ->
            val shift = Duration.between(startDate.atStartOfDay(), d.atStartOfDay()).toDays()
            // Wiederholt sich der Termin nur am Wochentag des Beginns, wandert der mit.
            recurrence?.let { r ->
                if (r.weekdays == listOf(startDate.dayOfWeek.value)) recurrence = r.copy(weekdays = listOf(d.dayOfWeek.value))
            }
            startDate = d
            endDate = endDate.plusDays(shift)
        }
        "endDate" -> DatePickDialog(endDate, { picker = null }) { endDate = it }
        "startTime" -> TimePickDialog(startTime, { picker = null }) { t ->
            val duration = Duration.between(startDateTime(), endDateTime())
            startTime = t
            val newEnd = startDateTime().plus(if (duration.isNegative) Duration.ofHours(1) else duration)
            endDate = newEnd.toLocalDate()
            endTime = newEnd.toLocalTime()
        }
        "endTime" -> TimePickDialog(endTime, { picker = null }) { endTime = it }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(if (event.wholeSeries) "Ganze Serie löschen?" else "Termin löschen?") },
            text = {
                Text(
                    if (event.wholeSeries) "Alle Termine von „${event.title}“ werden gelöscht, auch die vergangenen und auch im Outlook-Kalender."
                    else "„${event.title}“ wird gelöscht, auch im Outlook-Kalender."
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onDelete() }) {
                    Text("Löschen", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } },
        )
    }
}

/** „Papa“, „Papa & Mama“, „Papa, Mama & Emma“ (so schreibt es auch der Server vor den Titel). */
private fun joinNames(names: List<String>): String =
    if (names.size < 2) names.joinToString() else names.dropLast(1).joinToString(", ") + " & " + names.last()

@Composable
private fun DateTimeRow(label: String, date: LocalDate, time: LocalTime?, onDate: () -> Unit, onTime: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(64.dp))
        OutlinedButton(onClick = onDate) { Text(date.format(dateFmt)) }
        if (time != null) OutlinedButton(onClick = onTime) { Text(time.format(timeFmt)) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DatePickDialog(initial: LocalDate, onDismiss: () -> Unit, onPick: (LocalDate) -> Unit) {
    val state = rememberDatePickerState(
        initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                state.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                onDismiss()
            }) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    ) {
        DatePicker(state = state)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimePickDialog(initial: LocalTime, onDismiss: () -> Unit, onPick: (LocalTime) -> Unit) {
    val state = rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute, is24Hour = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                onPick(LocalTime.of(state.hour, state.minute))
                onDismiss()
            }) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
        text = { TimePicker(state = state) },
    )
}
