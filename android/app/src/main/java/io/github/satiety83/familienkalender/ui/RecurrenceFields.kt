package io.github.satiety83.familienkalender.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.satiety83.familienkalender.data.Recurrence
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle

private val FREQS = listOf("DAILY" to "Täglich", "WEEKLY" to "Wöchentlich", "MONTHLY" to "Monatlich", "YEARLY" to "Jährlich")

private fun unit(freq: String, one: Boolean): String = when (freq) {
    "DAILY" -> if (one) "Jeden Tag" else "Tage"
    "WEEKLY" -> if (one) "Jede Woche" else "Wochen"
    "MONTHLY" -> if (one) "Jeden Monat" else "Monate"
    else -> if (one) "Jedes Jahr" else "Jahre"
}

/** Auswahl der Wiederholung. [allowNone]: auch „Nie“ anbieten (bei bestehenden Serien nicht). */
@Composable
internal fun RecurrenceFields(value: Recurrence?, start: LocalDate, allowNone: Boolean, onChange: (Recurrence?) -> Unit) {
    var pickUntil by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Wiederholen", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (allowNone) FilterChip(selected = value == null, onClick = { onChange(null) }, label = { Text("Nie") })
            for ((freq, label) in FREQS) {
                FilterChip(
                    selected = value?.freq == freq,
                    onClick = {
                        if (value?.freq != freq) {
                            onChange(Recurrence(freq, weekdays = if (freq == "WEEKLY") listOf(start.dayOfWeek.value) else emptyList(), until = value?.until))
                        }
                    },
                    label = { Text(label) },
                )
            }
        }
        if (value == null) return@Column

        if (value.freq == "WEEKLY") {
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (d in DayOfWeek.entries) {
                    val on = d.value in value.weekdays
                    Surface(
                        selected = on,
                        // Mindestens ein Tag bleibt ausgewählt.
                        onClick = {
                            if (!on) onChange(value.copy(weekdays = (value.weekdays + d.value).sorted()))
                            else if (value.weekdays.size > 1) onChange(value.copy(weekdays = value.weekdays - d.value))
                        },
                        shape = RoundedCornerShape(8.dp),
                        color = if (on) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
                        border = if (on) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            d.getDisplayName(TextStyle.SHORT, GERMAN).trimEnd('.'),
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(vertical = 10.dp),
                        )
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onChange(value.copy(interval = value.interval - 1)) }, enabled = value.interval > 1) { Text("–") }
            Text(
                if (value.interval == 1) unit(value.freq, true) else "Alle ${value.interval} ${unit(value.freq, false)}",
                modifier = Modifier.weight(1f, fill = false),
            )
            OutlinedButton(onClick = { onChange(value.copy(interval = value.interval + 1)) }, enabled = value.interval < 99) { Text("+") }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = value.until == null, onClick = { onChange(value.copy(until = null)) }, label = { Text("Ohne Ende") })
            FilterChip(
                selected = value.until != null,
                onClick = { pickUntil = true },
                label = { Text(value.until?.let { "Bis " + LocalDate.parse(it).format(dateFmt) } ?: "Bis …") },
            )
        }
    }
    if (pickUntil && value != null) {
        DatePickDialog(value.until?.let(LocalDate::parse) ?: start.plusMonths(6), { pickUntil = false }) { onChange(value.copy(until = it.toString())) }
    }
}
