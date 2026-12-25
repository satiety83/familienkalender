package io.github.satiety83.familienkalender.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.satiety83.familienkalender.FamilyViewModel
import io.github.satiety83.familienkalender.data.Birthday
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

private val dayMonthFmt = DateTimeFormatter.ofPattern("d. MMMM", GERMAN)

/** Geburtstag an einem Tag des Kalenders. */
@Composable
fun BirthdayCard(b: Birthday, day: LocalDate, onClick: () -> Unit) {
    Text(
        "🎂 " + b.label(day.year),
        style = MaterialTheme.typography.bodyLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.primaryContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

/** Eine Zeile mit dem nächsten Geburtstag: Name, Datum, wie lange noch. */
@Composable
fun BirthdayRow(b: Birthday, today: LocalDate, onClick: () -> Unit) {
    val next = b.next(today)
    val days = ChronoUnit.DAYS.between(today, next)
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("🎂 " + b.label(next.year), style = MaterialTheme.typography.titleMedium)
            Text(
                next.format(dayMonthFmt) + " · " + when (days) {
                    0L -> "heute"
                    1L -> "morgen"
                    else -> "in $days Tagen"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text("›", style = MaterialTheme.typography.titleLarge)
    }
}

/** Liste aller Geburtstage in den Einstellungen, der nächste zuerst. */
@Composable
fun BirthdaySection(vm: FamilyViewModel) {
    val s = vm.ui
    val today = LocalDate.now()
    var editing by remember { mutableStateOf<Birthday?>(null) }
    var showAll by remember { mutableStateOf(false) }
    Section("Geburtstage") {
        if (s.birthdays.isEmpty()) {
            Text(
                "Trage Geburtstage von Familie und Freunden ein. Sie erscheinen jedes Jahr im Kalender, mit Alter.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val sorted = s.birthdays.sortedBy { it.next(today) }
        (if (showAll) sorted else sorted.take(5)).forEach { b -> BirthdayRow(b, today) { vm.clearError(); editing = b } }
        if (!showAll && sorted.size > 5) TextButton(onClick = { showAll = true }) { Text("Alle ${sorted.size} anzeigen") }
        OutlinedButton(onClick = { vm.clearError(); editing = Birthday(name = "", month = 0, day = 0) }) { Text("+ Geburtstag hinzufügen") }
    }
    editing?.let { BirthdayDialog(it, vm) { editing = null } }
}

@Composable
fun BirthdayDialog(birthday: Birthday, vm: FamilyViewModel, onDismiss: () -> Unit) {
    val today = LocalDate.now()
    var name by remember { mutableStateOf(birthday.name) }
    var day by remember { mutableStateOf(birthday.day.takeIf { it > 0 }?.toString() ?: "") }
    var month by remember { mutableStateOf(birthday.month.takeIf { it > 0 }?.toString() ?: "") }
    var year by remember { mutableStateOf(birthday.year?.toString() ?: "") }
    var confirmDelete by remember { mutableStateOf(false) }

    val d = day.toIntOrNull()
    val m = month.toIntOrNull()
    val y = year.toIntOrNull()
    val yearOk = year.isEmpty() || (y != null && y in 1900..today.year)
    val dateOk = d != null && m != null && m in 1..12 && yearOk && d in 1..YearMonth.of(y ?: 2000, m).lengthOfMonth() &&
        (y == null || !LocalDate.of(y, m, d).isAfter(today))

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (birthday.id == null) "Neuer Geburtstag" else "Geburtstag bearbeiten") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(name, { name = it.take(60) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField("Tag", day, 2, Modifier.weight(1f)) { day = it }
                    NumberField("Monat", month, 2, Modifier.weight(1.1f)) { month = it }
                    NumberField("Jahr", year, 4, Modifier.weight(1.3f)) { year = it }
                }
                // Erst meckern, wenn alles Nötige eingetippt ist.
                if (d != null && m != null && !dateOk && (year.isEmpty() || year.length == 4)) {
                    Text("Dieses Geburtsdatum gibt es nicht.", color = MaterialTheme.colorScheme.error)
                }
                Text(
                    "Das Jahr ist freiwillig. Ohne Jahr zeigt der Kalender kein Alter. Geburtstage stehen nur in dieser App, nicht in Outlook.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (birthday.id != null) {
                    TextButton(onClick = { confirmDelete = true }, enabled = !vm.ui.busy) {
                        Text("Geburtstag löschen", color = MaterialTheme.colorScheme.error)
                    }
                }
                vm.ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(
                onClick = { vm.saveBirthday(birthday.copy(name = name.trim(), day = d!!, month = m!!, year = y), onDismiss) },
                enabled = !vm.ui.busy && name.isNotBlank() && dateOk,
            ) { Text("Speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Geburtstag löschen?") },
            text = { Text("Der Geburtstag von ${birthday.name} verschwindet auf allen Geräten.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; vm.deleteBirthday(birthday, onDismiss) }) {
                    Text("Löschen", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun NumberField(label: String, value: String, digits: Int, modifier: Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { v -> onChange(v.filter { it.isDigit() }.take(digits)) },
        label = { Text(label, maxLines = 1) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier,
    )
}
