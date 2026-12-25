package io.github.satiety83.familienkalender.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.satiety83.familienkalender.FamilyViewModel
import io.github.satiety83.familienkalender.data.Birthday
import io.github.satiety83.familienkalender.data.Event
import io.github.satiety83.familienkalender.data.SearchHit
import io.github.satiety83.familienkalender.data.userMessage
import io.github.satiety83.familienkalender.mergeGroups
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate

/** Terminsuche über den ganzen Kalender: kommende Treffer zuerst, darunter die vergangenen. */
@Composable
fun SearchView(
    vm: FamilyViewModel,
    onClose: () -> Unit,
    onShowDay: (LocalDate) -> Unit,
    onEventClick: (List<Event>) -> Unit,
    onBirthdayClick: (Birthday) -> Unit,
) {
    val s = vm.ui
    var query by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<SearchHit>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val q = query.trim()

    BackHandler(onBack = onClose)
    LaunchedEffect(Unit) { focus.requestFocus() }
    // Auch nach einer Änderung (neue Terminliste) noch einmal suchen.
    LaunchedEffect(q, s.events) {
        error = null
        if (q.length < 2) { hits = null; return@LaunchedEffect }
        delay(300)
        try {
            hits = vm.search(q)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            hits = null
            error = e.userMessage()
        }
    }

    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = 840.dp).fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onClose) { Text("‹ Zurück") }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it.take(100) },
                placeholder = { Text("Termin suchen") },
                singleLine = true,
                trailingIcon = { if (query.isNotEmpty()) TextButton(onClick = { query = "" }) { Text("✕") } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                modifier = Modifier.weight(1f).focusRequester(focus),
            )
        }
        val found = hits
        when {
            error != null -> Hint("⚠ $error", isError = true)
            q.length < 2 -> Hint("Durchsucht Titel, Ort und Notizen aller Termine und die Geburtstage.")
            found == null -> LinearProgressIndicator(Modifier.widthIn(max = 840.dp).fillMaxWidth())
            else -> Results(vm, q, found, onShowDay, onEventClick, onBirthdayClick)
        }
    }
}

@Composable
private fun Hint(text: String, isError: Boolean = false) {
    Text(
        text,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(24.dp),
    )
}

@Composable
private fun Results(
    vm: FamilyViewModel,
    query: String,
    hits: List<SearchHit>,
    onShowDay: (LocalDate) -> Unit,
    onEventClick: (List<Event>) -> Unit,
    onBirthdayClick: (Birthday) -> Unit,
) {
    val s = vm.ui
    val today = LocalDate.now()
    val birthdays = remember(query, s.birthdays) {
        s.birthdays.filter { b -> query.split(Regex("\\s+")).all { b.name.contains(it, ignoreCase = true) || "geburtstag".contains(it, ignoreCase = true) } }
            .sortedBy { it.next(today) }
    }
    val cards = remember(hits, s.persons) { mergeSameTitle(mergeGroups(hits.map { it.event }, s.persons), s.persons) }
    val more = remember(hits) { hits.associate { it.event.id to it.more } }
    val now = Instant.now()
    val (coming, past) = cards.partition { c -> c.events.any { it.endAt().toInstant() > now } }

    if (birthdays.isEmpty() && cards.isEmpty()) {
        Hint("Nichts gefunden zu „$query“. Weit zurückliegende Outlook-Termine sind nicht in der App.")
        return
    }
    LazyColumn(
        Modifier.widthIn(max = 840.dp).fillMaxSize().padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (birthdays.isNotEmpty()) {
            item { Heading("Geburtstage") }
            birthdays.forEach { b -> item(key = "g${b.id}") { BirthdayRow(b, today) { onBirthdayClick(b) } } }
        }
        for ((title, list) in listOf("Kommende Termine" to coming, "Vergangene Termine" to past)) {
            if (list.isEmpty()) continue
            item { Heading(title) }
            list.forEach { card ->
                item(key = card.key) {
                    val first = card.events.minBy { it.startAt().toInstant() }
                    val day = first.startAt().toLocalDate()
                    val further = card.events.maxOf { more[it.id] ?: 0 }
                    Column {
                        Text(
                            day.format(dateFmt) + (if (further > 0) " · Serie, noch $further weitere" else "") + "  ›",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxWidth().clickable { onShowDay(day) }.padding(top = 8.dp, bottom = 4.dp),
                        )
                        EventCard(card.events, card.personIds.mapNotNull { s.personById[it] }, null, showPerson = true, large = true) { onEventClick(card.events) }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(32.dp)) }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 14.dp))
}
