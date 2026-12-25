package io.github.satiety83.familienkalender.ui

import android.Manifest
import android.app.TimePickerDialog
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.satiety83.familienkalender.FamilyViewModel
import io.github.satiety83.familienkalender.data.LEAD_EVENING_BEFORE
import io.github.satiety83.familienkalender.data.Notifications
import java.time.LocalTime

@Composable
private fun Hint(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** Wer ist auf diesem Gerät angemeldet, und wo noch? */
@Composable
internal fun AccountSection(vm: FamilyViewModel) {
    val s = vm.ui
    Section("Angemeldet als") {
        val me = s.mePersonId?.let { s.personById[it] }
        if (s.mePersonId != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                me?.let { PersonAvatar(it, 40.dp) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(me?.name ?: "…", style = MaterialTheme.typography.titleMedium)
                    me?.email?.let { Hint(it) }
                }
                TextButton(onClick = vm::signOut, enabled = !s.busy) { Text("Abmelden") }
            }
        } else {
            Text("Niemand. Dieses Gerät gehört der ganzen Familie.", style = MaterialTheme.typography.bodyMedium)
            Hint("Auf deinem eigenen Handy: Melde dich an, dann weiß die App, welche Termine deine sind.")
            Button(onClick = { vm.startLogin() }, enabled = !s.busy) { Text("Mit Microsoft anmelden") }
        }
        s.loginMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        val others = s.devices.filter { !it.current }
        if (others.isNotEmpty()) {
            Text("Weitere angemeldete Geräte", style = MaterialTheme.typography.labelLarge)
            for (d in others) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${s.personById[d.personId]?.name ?: "?"} · ${d.name}")
                        Hint("Zuletzt aktiv ${formatInstant(d.lastSeen)}")
                    }
                    TextButton(onClick = { vm.removeDevice(d.id) }, enabled = !s.busy) { Text("Abmelden") }
                }
            }
        }
    }
}

private val LEADS = listOf(10 to "10 Min.", 30 to "30 Min.", 60 to "1 Std.", 120 to "2 Std.", LEAD_EVENING_BEFORE to "Abend vorher (19 Uhr)")

@Composable
internal fun NotificationSection(vm: FamilyViewModel) {
    val context = LocalContext.current
    val s = vm.ui
    val n = s.notify
    var allowed by remember { mutableStateOf(Notifications.allowed(context)) }
    // Nach Rückkehr aus den Android-Einstellungen neu prüfen.
    LifecycleResumeEffect(Unit) {
        allowed = Notifications.allowed(context)
        onPauseOrDispose { }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = Notifications.allowed(context) }

    Section("Benachrichtigungen") {
        SwitchRow("Auf diesem Gerät erinnern", checked = n.enabled) { on ->
            vm.setNotify(n.copy(enabled = on))
            if (on && !allowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (!n.enabled) return@Section
        if (!allowed) {
            Text("Android blockiert die Benachrichtigungen dieser App.", color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                )
            }) { Text("In Android erlauben") }
        }

        Text("Termine von", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in s.persons.filter { it.id != s.mePersonId }) {
                val id = p.id ?: continue
                FilterChip(
                    selected = id !in n.mutedPersons,
                    onClick = { vm.setNotify(n.copy(mutedPersons = if (id in n.mutedPersons) n.mutedPersons - id else n.mutedPersons + id)) },
                    label = { Text(p.name) },
                    leadingIcon = { PersonDot(p.color.toColor()) },
                )
            }
        }
        if (s.mePersonId != null) {
            SwitchRow("Auch Termine, bei denen ich dabei bin", checked = n.includeOwn) { vm.setNotify(n.copy(includeOwn = it)) }
            Hint("An deine eigenen Termine erinnert dich normalerweise schon Outlook.")
        } else {
            Hint("Nach dem Anmelden lässt die App deine eigenen Termine weg, weil dich daran schon Outlook erinnert.")
        }

        Text("Wie lange vorher?", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((min, label) in LEADS) {
                FilterChip(selected = n.leadMinutes == min, onClick = { vm.setNotify(n.copy(leadMinutes = min)) }, label = { Text(label) })
            }
        }

        SwitchRow("Tagesüberblick am Morgen", checked = n.digest) { vm.setNotify(n.copy(digest = it)) }
        if (n.digest) {
            OutlinedButton(onClick = {
                TimePickerDialog(
                    context,
                    { _, h, m -> vm.setNotify(n.copy(digestTime = LocalTime.of(h, m))) },
                    n.digestTime.hour, n.digestTime.minute, true,
                ).show()
            }) { Text("Uhrzeit: ${n.digestTime.format(timeFmt)}") }
            Hint("Kommt nur an Tagen, an denen es etwas zu melden gibt. Ganztägige Termine stehen auch darin.")
        }
        TextButton(onClick = vm::testNotification) { Text("Probe-Benachrichtigung senden") }
    }
}
