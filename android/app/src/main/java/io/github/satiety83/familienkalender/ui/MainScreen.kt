package io.github.satiety83.familienkalender.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.satiety83.familienkalender.FamilyViewModel
import io.github.satiety83.familienkalender.UiState
import io.github.satiety83.familienkalender.ViewMode
import io.github.satiety83.familienkalender.data.Birthday
import io.github.satiety83.familienkalender.data.Event
import io.github.satiety83.familienkalender.data.Person
import io.github.satiety83.familienkalender.data.onDevice
import java.time.DayOfWeek
import java.time.LocalDate

@Composable
fun MainScreen(vm: FamilyViewModel, isTablet: Boolean, onSettings: () -> Unit) {
    val s = vm.ui
    val mode = s.mode ?: if (isTablet) ViewMode.WEEK else ViewMode.AGENDA
    var editing by remember { mutableStateOf<Event?>(null) }

    /** Serientermin angetippt: einzelner Termin oder ganze Serie? */
    var askSeries by remember { mutableStateOf<Event?>(null) }
    var choosing by remember { mutableStateOf<List<Event>?>(null) }

    /** Termin aus einem Handy-Kalender: nur ansehen. */
    var viewing by remember { mutableStateOf<Event?>(null) }

    var searching by remember { mutableStateOf(false) }
    var birthday by remember { mutableStateOf<Birthday?>(null) }
    val openBirthday = { b: Birthday -> vm.clearError(); birthday = b }

    fun edit(e: Event) {
        if (e.onDevice) viewing = e
        else if (e.recurring) { vm.clearError(); askSeries = e } else editing = e
    }

    /** Steht eine Karte für mehrere einzelne Termine, erst fragen, wessen Termin gemeint ist. */
    fun open(events: List<Event>) {
        if (events.size == 1) edit(events.first()) else choosing = events
    }

    fun newEvent(day: LocalDate, personId: String? = null) {
        val pid = personId ?: s.mePersonId?.takeIf { it in s.personById } ?: s.visiblePersons.firstOrNull()?.id ?: s.persons.firstOrNull()?.id ?: return
        editing = newEventDraft(day, pid)
    }

    // Vom Widget geöffnet: Tag zeigen oder, sobald die Personen geladen sind, einen neuen Termin anlegen.
    LaunchedEffect(s.widgetRequest, s.persons.isEmpty()) {
        val r = s.widgetRequest ?: return@LaunchedEffect
        searching = false
        if (r.newEvent) {
            if (s.persons.isEmpty()) return@LaunchedEffect
            if (editing == null) newEvent(r.day)
        }
        vm.widgetRequestDone()
    }

    if (searching) SearchView(
        vm,
        onClose = { searching = false },
        onShowDay = { vm.setDate(it); searching = false },
        onEventClick = ::open,
        onBirthdayClick = openBirthday,
    ) else Column(Modifier.fillMaxSize()) {
        val onSearch = { searching = true }
        if (isTablet) TabletHeader(s, mode, vm, onAdd = { newEvent(s.selectedDate) }, onSearch = onSearch, onSettings = onSettings)
        else PhoneHeader(s, mode, vm, onSearch = onSearch, onSettings = onSettings)

        if (s.persons.size + s.calendars.size > 1) PersonFilter(s, vm)
        if (s.loading && s.events.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
        s.error?.let { ErrorBanner(it, onRetry = vm::refresh, onClose = vm::clearError) }
        UpdateBanner(s, vm)

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (s.persons.isEmpty() && !s.loading && s.error == null) {
                EmptyHint(onSettings)
            } else {
                when (mode) {
                    ViewMode.WEEK -> WeekView(
                        s,
                        onDayHeaderClick = { vm.setDate(it); vm.setMode(ViewMode.DAY) },
                        onEmptyClick = { newEvent(it) },
                        onEventClick = ::open,
                        onBirthdayClick = openBirthday,
                    )
                    ViewMode.DAY -> DayView(
                        s,
                        columnsPerPerson = isTablet,
                        onEmptyClick = { d, pid -> newEvent(d, pid) },
                        onEventClick = ::open,
                        onBirthdayClick = openBirthday,
                    )
                    ViewMode.AGENDA -> AgendaView(
                        s,
                        onDayClick = { newEvent(it) },
                        onEventClick = ::open,
                        onBirthdayClick = openBirthday,
                    )
                }
            }
            if (!isTablet && s.persons.isNotEmpty()) {
                FloatingActionButton(
                    onClick = { newEvent(s.selectedDate) },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp),
                ) { Text("+", fontSize = 30.sp) }
            }
        }
    }

    birthday?.let { BirthdayDialog(it, vm) { birthday = null } }

    viewing?.let { DeviceEventDialog(it, s.personById[it.personId]) { viewing = null } }

    choosing?.let { events ->
        ChooseEventDialog(
            events = events,
            persons = s.personById,
            onDismiss = { choosing = null },
            onChoose = { choosing = null; edit(it) },
        )
    }

    askSeries?.let { ev ->
        SeriesDialog(
            event = ev,
            busy = s.busy,
            error = s.error,
            onDismiss = { askSeries = null },
            onOne = { askSeries = null; editing = ev },
            onAll = { vm.loadSeries(ev) { askSeries = null; editing = it } },
        )
    }

    editing?.let { ev ->
        EventEditorDialog(
            event = ev,
            persons = s.persons,
            busy = s.busy,
            onDismiss = { editing = null },
            onSave = { vm.saveEvent(it) { editing = null } },
            onDelete = { vm.deleteEvent(ev) { editing = null } },
            error = s.error,
        )
    }
}

/** Bei Serienterminen: nur diesen einen oder die ganze Serie bearbeiten? */
@Composable
private fun SeriesDialog(event: Event, busy: Boolean, error: String?, onDismiss: () -> Unit, onOne: () -> Unit, onAll: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("„${event.title.trim()}“ ist ein Serientermin") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Was möchtest du öffnen?")
                Button(onClick = onOne, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Nur diesen Termin (${event.startAt().toLocalDate().format(dateFmt)})")
                }
                OutlinedButton(onClick = onAll, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(if (busy) "Lade Serie …" else "Die ganze Serie")
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

/** Auswahl, wessen Termin hinter einer zusammengefassten Karte geöffnet wird. */
@Composable
private fun ChooseEventDialog(
    events: List<Event>,
    persons: Map<String, Person>,
    onDismiss: () -> Unit,
    onChoose: (Event) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("„${events.first().title.trim()}“: Wessen Termin?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (e in events) {
                    val people = e.displayPersons.mapNotNull { persons[it] }
                    Row(
                        Modifier.fillMaxWidth().clickable { onChoose(e) }.padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        people.forEach { PersonDot(it.color.toColor()) }
                        Text(people.joinToString(", ") { it.name }, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Text(timeLabel(e, null), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

@Composable
private fun TabletHeader(s: UiState, mode: ViewMode, vm: FamilyViewModel, onAdd: () -> Unit, onSearch: () -> Unit, onSettings: () -> Unit) {
    val now by rememberNow()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(now.format(timeFmt), fontSize = 52.sp, fontWeight = FontWeight.Light)
        Spacer(Modifier.width(16.dp))
        Column {
            Text(now.toLocalDate().format(dayLongFmt), style = MaterialTheme.typography.titleLarge)
            Text(
                rangeLabel(s.selectedDate, mode),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.weight(1f))
        NavButtons(mode, vm)
        Spacer(Modifier.width(16.dp))
        ModeChips(mode, vm)
        Spacer(Modifier.width(16.dp))
        val context = LocalContext.current
        OutlinedButton(onClick = { openChoosy(context) }) { Text("🍽 Essen") }
        Spacer(Modifier.width(8.dp))
        Button(onClick = onAdd, enabled = s.persons.isNotEmpty()) { Text("+ Termin") }
        TextButton(onClick = onSearch) { Text("🔍", fontSize = 22.sp) }
        TextButton(onClick = onSettings) { Text("⚙", fontSize = 26.sp) }
    }
}

@Composable
private fun PhoneHeader(s: UiState, mode: ViewMode, vm: FamilyViewModel, onSearch: () -> Unit, onSettings: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    s.selectedDate.format(dayLongFmt),
                    style = MaterialTheme.typography.titleLarge,
                    fontSize = 19.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    rangeLabel(s.selectedDate, mode),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val context = LocalContext.current
            HeaderIcon("🔍", "Termin suchen", onSearch)
            HeaderIcon("🍽", "Essen") { openChoosy(context) }
            HeaderIcon("⚙", "Einstellungen", onSettings)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            NavButtons(mode, vm)
            Spacer(Modifier.weight(1f))
            ModeChips(mode, vm, phone = true)
        }
    }
}

/** Schmaler als ein TextButton, damit das Datum daneben in eine Zeile passt. */
@Composable
private fun HeaderIcon(symbol: String, description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(44.dp).semantics { contentDescription = description }) {
        Text(symbol, fontSize = 22.sp, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun NavButtons(mode: ViewMode, vm: FamilyViewModel) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { vm.shift(false, mode) }) { Text("‹", fontSize = 26.sp) }
        OutlinedButton(onClick = { vm.setDate(LocalDate.now()) }) { Text("Heute") }
        TextButton(onClick = { vm.shift(true, mode) }) { Text("›", fontSize = 26.sp) }
    }
}

@Composable
private fun ModeChips(mode: ViewMode, vm: FamilyViewModel, phone: Boolean = false) {
    val modes = if (phone) listOf(ViewMode.AGENDA to "Liste", ViewMode.DAY to "Tag")
    else listOf(ViewMode.WEEK to "Woche", ViewMode.DAY to "Tag", ViewMode.AGENDA to "Liste")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((m, label) in modes) {
            FilterChip(selected = mode == m, onClick = { vm.setMode(m) }, label = { Text(label) })
        }
    }
}

private fun rangeLabel(date: LocalDate, mode: ViewMode): String = when (mode) {
    ViewMode.WEEK -> {
        val start = date.with(DayOfWeek.MONDAY)
        "KW ${weekNumber(start)} · ${start.format(monthFmt)}"
    }
    ViewMode.DAY -> "KW ${weekNumber(date)} · ${date.format(dateFmt)}"
    ViewMode.AGENDA -> "ab ${date.format(dateFmt)}"
}

@Composable
private fun PersonFilter(s: UiState, vm: FamilyViewModel) {
    LazyRow(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(s.persons + s.calendars, key = { it.id ?: it.name }) { p ->
            FilterChip(
                selected = p.id !in s.hiddenPersons,
                onClick = { p.id?.let(vm::togglePerson) },
                label = { Text(if (p in s.calendars) "📱 " + p.name else p.name) },
                leadingIcon = { PersonDot(p.color.toColor()) },
            )
        }
    }
}

@Composable
private fun ErrorBanner(message: String, onRetry: () -> Unit, onClose: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.error.copy(alpha = 0.12f))
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("⚠ $message", color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
        TextButton(onClick = onRetry) { Text("Erneut versuchen") }
        TextButton(onClick = onClose) { Text("✕") }
    }
}

@Composable
private fun EmptyHint(onSettings: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Willkommen!", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Lege zuerst die Familienmitglieder an.",
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(vertical = 12.dp),
        )
        Button(onClick = onSettings) { Text("Personen anlegen") }
    }
}
