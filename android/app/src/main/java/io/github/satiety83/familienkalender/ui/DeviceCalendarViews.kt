package io.github.satiety83.familienkalender.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.satiety83.familienkalender.FamilyViewModel
import io.github.satiety83.familienkalender.data.DeviceCalendar
import io.github.satiety83.familienkalender.data.DeviceCalendars
import io.github.satiety83.familienkalender.data.Event
import io.github.satiety83.familienkalender.data.Person
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
private fun Hint(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** Welche Kalender des Handys sollen mit angezeigt werden? */
@Composable
internal fun DeviceCalendarSection(vm: FamilyViewModel) {
    val context = LocalContext.current
    val s = vm.ui
    var allowed by remember { mutableStateOf(DeviceCalendars.allowed(context)) }
    var denied by remember { mutableStateOf(false) }
    var resumed by remember { mutableIntStateOf(0) }
    var all by remember { mutableStateOf<List<DeviceCalendar>?>(null) }
    var coloring by remember { mutableStateOf<DeviceCalendar?>(null) }
    // Nach Rückkehr aus den Android-Einstellungen oder Outlook neu lesen.
    LifecycleResumeEffect(Unit) {
        allowed = DeviceCalendars.allowed(context)
        resumed++
        onPauseOrDispose { }
    }
    LaunchedEffect(allowed, resumed) {
        if (allowed) all = withContext(Dispatchers.IO) { DeviceCalendars.all(context) }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        denied = !it
        if (it) vm.refreshDeviceCalendars()
    }

    Section("Kalender vom Handy") {
        Text("Zeigt andere Kalender dieses Geräts mit an, zum Beispiel deinen Dienstkalender.", style = MaterialTheme.typography.bodyMedium)
        Hint("Nur zum Ansehen und nur auf diesem Gerät. Die Termine gehen nicht an euren Server.")
        if (!allowed) {
            Button(onClick = { ask.launch(Manifest.permission.READ_CALENDAR) }) { Text("Kalender auswählen") }
            if (denied) {
                Text("Android erlaubt der App den Zugriff auf den Kalender nicht.", color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                }) { Text("In Android erlauben") }
            }
            return@Section
        }
        val list = all ?: return@Section
        if (list.isEmpty()) Text("Auf diesem Gerät ist kein Kalender eingerichtet.")
        for ((account, calendars) in list.groupBy { it.account }) {
            if (account.isNotEmpty()) Text(account, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
            for (c in calendars) {
                val on = c.id.toString() in s.deviceCalendarIds
                Row(
                    Modifier.fillMaxWidth().clickable { vm.setDeviceCalendar(c, !on) },
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = on, onCheckedChange = { vm.setDeviceCalendar(c, it) })
                    PersonDot((s.deviceCalendarColors[c.id.toString()] ?: c.color).toColor())
                    Column(Modifier.weight(1f)) {
                        Text(c.name)
                        if (!c.synced) Hint("Wird auf dem Handy nicht abgeglichen, bleibt daher vielleicht leer.")
                    }
                    if (on) TextButton(onClick = { coloring = c }) { Text("Farbe") }
                }
            }
        }
        Hint("Kalender, die schon über den Familienkalender laufen, nicht anhaken, sonst stehen die Termine doppelt da.")
        Hint(
            "Dein Kalender fehlt? In der Outlook-App in den Einstellungen des Kontos „Kalender synchronisieren“ einschalten. " +
                "Kalender aus einem Arbeitsprofil (Apps mit Koffer-Symbol) gibt Android nicht heraus."
        )
    }

    coloring?.let { c ->
        val own = s.deviceCalendarColors[c.id.toString()]
        fun choose(color: String?) {
            vm.setDeviceCalendarColor(c, color)
            coloring = null
        }
        AlertDialog(
            onDismissRequest = { coloring = null },
            title = { Text("Farbe für „${c.name}“") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        PERSON_COLORS.forEach { p -> ColorChoice(p, p == own) { choose(p) } }
                    }
                    Row(
                        Modifier.fillMaxWidth().clickable { choose(null) },
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ColorChoice(c.color, own == null) { choose(null) }
                        Text("Farbe vom Handy")
                    }
                    Hint("Gilt nur in dieser App, auch im Widget. In deiner Kalender-App ändert sich nichts.")
                }
            },
            confirmButton = { TextButton(onClick = { coloring = null }) { Text("Abbrechen") } },
        )
    }
}

/** Termin aus einem Handy-Kalender: nur ansehen. */
@Composable
fun DeviceEventDialog(event: Event, calendar: Person?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val notes = remember(event) { DeviceCalendars.plainNotes(event) }
    val start = event.startAt()
    val lastDay = if (event.allDay) event.endAt().toLocalDate().minusDays(1) else event.endAt().toLocalDate()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(event.title) },
        text = {
            SelectionContainer {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        PersonDot(calendar?.color.toColor())
                        Text("📱 " + (calendar?.name ?: "Kalender vom Handy"))
                    }
                    val sameDay = !lastDay.isAfter(start.toLocalDate())
                    Text(
                        when {
                            event.allDay && sameDay -> "${start.format(dateFmt)}, ganztägig"
                            event.allDay -> "${start.format(dateFmt)} bis ${lastDay.format(dateFmt)}"
                            sameDay -> "${start.format(dateFmt)}, ${timeLabel(event, null)}"
                            else -> "${start.format(dateFmt)} ${start.format(timeFmt)} bis ${event.endAt().format(dateFmt)} ${event.endAt().format(timeFmt)}"
                        }
                    )
                    event.location?.trim()?.ifEmpty { null }?.let { Text("📍 $it") }
                    notes?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    Hint("Nur auf diesem Gerät sichtbar. Ändern geht in der Kalender-App.")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Schließen") } },
        dismissButton = {
            TextButton(onClick = {
                runCatching { DeviceCalendars.open(context, event) }
                    .onSuccess { onDismiss() }
                    .onFailure { Toast.makeText(context, "Keine Kalender-App gefunden", Toast.LENGTH_LONG).show() }
            }) { Text("In Kalender-App öffnen") }
        },
    )
}
