package io.github.satiety83.familienkalender.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.satiety83.familienkalender.FamilyViewModel
import io.github.satiety83.familienkalender.data.Pairing
import io.github.satiety83.familienkalender.data.Person
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Erster Start: per QR-Code von einem anderen Gerät oder mit dem Familien-Code verbinden. */
@Composable
fun SetupScreen(vm: FamilyViewModel) {
    Box(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Card(Modifier.widthIn(max = 520.dp).fillMaxWidth()) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Familienkalender einrichten", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Eigenes Handy: mit deinem Microsoft-Konto anmelden. Gemeinsames Tablet oder kein Konto: auf einem " +
                        "eingerichteten Gerät ⚙ → Verbindung → „Weiteres Gerät verbinden“ tippen und den QR-Code scannen.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                vm.ui.loginMessage?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                ConnectionForm(vm, initialUrl = vm.ui.serverUrl, onDone = {}, offerLogin = true)
            }
        }
    }
}

@Composable
private fun ConnectionForm(vm: FamilyViewModel, initialUrl: String, onDone: () -> Unit, offerLogin: Boolean = false) {
    val context = LocalContext.current
    var url by remember { mutableStateOf(initialUrl.takeIf { it != vm.defaultServerUrl } ?: "") }
    var token by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    // Mit eingebauter Adresse wird das Feld nur auf Wunsch gezeigt.
    var showUrl by remember { mutableStateOf(vm.defaultServerUrl.isEmpty() || url.isNotEmpty()) }
    val done: (String?) -> Unit = { err -> if (err == null) onDone() else error = err }

    if (offerLogin) {
        Button(
            onClick = {
                error = null
                val server = vm.normalizeServer(url)
                if (server.isEmpty()) error = "Bitte die Server-Adresse eingeben" else vm.startLogin(server)
            },
            enabled = !vm.ui.busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Mit Microsoft anmelden") }
    }
    OutlinedButton(
        onClick = {
            error = null
            Pairing.scan(context, onResult = { vm.connectWithPairing(it, done) }, onError = { error = it })
        },
        enabled = !vm.ui.busy,
        modifier = Modifier.fillMaxWidth(),
    ) { Text("QR-Code scannen") }

    Text("oder Familien-Code eingeben:", style = MaterialTheme.typography.bodyMedium)
    if (showUrl) {
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text("Server-Adresse") },
            placeholder = { Text(vm.defaultServerUrl.ifEmpty { "https://familie.deine-domain.de" }) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
    }
    OutlinedTextField(
        value = token,
        onValueChange = { token = it },
        label = { Text("Familien-Code") },
        supportingText = { Text("Steht auf einem eingerichteten Gerät unter ⚙ → Verbindung.") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    OutlinedButton(
        onClick = {
            error = null
            vm.connect(url, token, done)
        },
        enabled = !vm.ui.busy,
        modifier = Modifier.fillMaxWidth(),
    ) { Text(if (vm.ui.busy) "Verbinde …" else "Verbinden") }
    if (!showUrl) {
        TextButton(onClick = { showUrl = true }) { Text("Anderen Server verwenden") }
    }
}

/** Zeigt den QR-Code und den Familien-Code, damit sich weitere Geräte verbinden können. */
@Composable
private fun PairingDialog(vm: FamilyViewModel, onDismiss: () -> Unit) {
    val text = remember { vm.pairingText() }
    val qr = remember(text) { Pairing.qrBitmap(text).asImageBitmap() }
    val code = remember(text) { Pairing.parse(text)?.code.orEmpty() }
    var showCode by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Weiteres Gerät verbinden") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Auf dem neuen Gerät die App öffnen, „QR-Code scannen“ tippen und diesen Code scannen.")
                Image(qr, contentDescription = "QR-Code zum Verbinden", modifier = Modifier.size(260.dp))
                if (showCode) {
                    Text("Familien-Code:", style = MaterialTheme.typography.bodySmall)
                    Text(code, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                } else {
                    TextButton(onClick = { showCode = true }) { Text("Familien-Code zum Abtippen anzeigen") }
                }
                Text(
                    "Wer diesen Code hat, kann euren Kalender sehen und ändern. Nur in der Familie weitergeben.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fertig") } },
    )
}

@Composable
fun SettingsScreen(vm: FamilyViewModel, isTablet: Boolean, onBack: () -> Unit) {
    val s = vm.ui
    var editPerson by remember { mutableStateOf<Person?>(null) }
    var changeConnection by remember { mutableStateOf(false) }
    var showPairing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.loadStatus() }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ Zurück", style = MaterialTheme.typography.titleMedium) }
            Spacer(Modifier.width(8.dp))
            Text("Einstellungen", style = MaterialTheme.typography.headlineSmall)
        }
        s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        AccountSection(vm)
        NotificationSection(vm)

        Section("Personen") {
            if (s.persons.isEmpty()) {
                Text("Noch keine Personen angelegt.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            for (p in s.persons) {
                val st = s.status?.persons?.firstOrNull { it.personId == p.id }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { editPerson = p }
                        .padding(vertical = 8.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PersonAvatar(p, 40.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            p.email ?: "nur in der App (kein Outlook-Abgleich)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (p.email != null && st != null) {
                            val line = when {
                                st.syncing -> "⟳ Abgleich läuft … (beim ersten Mal bis zu 2 Minuten)"
                                st.lastError != null -> "⚠ ${st.lastError}"
                                st.lastSync != null -> "Abgeglichen ${formatInstant(st.lastSync)}" +
                                    if (st.pending > 0) " · ${st.pending} ausstehend" else ""
                                else -> "Noch nicht abgeglichen"
                            }
                            Text(
                                line,
                                style = MaterialTheme.typography.bodySmall,
                                color = when {
                                    st.syncing -> MaterialTheme.colorScheme.primary
                                    st.lastError != null -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                    Text("›", style = MaterialTheme.typography.titleLarge)
                }
            }
            OutlinedButton(onClick = {
                editPerson = Person(name = "", color = PERSON_COLORS[s.persons.size % PERSON_COLORS.size], sortOrder = s.persons.size + 1)
            }) { Text("+ Person hinzufügen") }
        }

        BirthdaySection(vm)
        DeviceCalendarSection(vm)

        Section("Microsoft 365") {
            val graph = s.status?.graphConfigured
            Text(
                when (graph) {
                    true -> "Verbunden. Termine von Personen mit Microsoft-365-Adresse werden mit Outlook abgeglichen."
                    false -> "Nicht eingerichtet. Trage MS_TENANT_ID, MS_CLIENT_ID und MS_CLIENT_SECRET auf dem Server ein."
                    null -> "Status wird geladen …"
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            if (graph == true) {
                val busy = s.status?.syncBusy == true
                OutlinedButton(onClick = { vm.syncNow() }, enabled = !s.busy && !busy) {
                    Text(if (busy) "Abgleich läuft …" else "Jetzt abgleichen")
                }
            }
        }

        Section("Anzeige") {
            SwitchRow(
                "Bildschirm anlassen (Wandkalender)",
                checked = s.keepScreenOn ?: isTablet,
                onChange = vm::setKeepScreenOn,
            )
            SwitchRow("Vollbild (Statusleiste ausblenden)", checked = s.immersive, onChange = vm::setImmersive)
            Text("Hell oder dunkel")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DarkMode.entries.forEach { m ->
                    FilterChip(selected = s.darkMode == m, onClick = { vm.setDarkMode(m) }, label = { Text(m.label) })
                }
            }
            if (s.darkMode == DarkMode.EVENING) {
                Text("Dunkel von 19 bis 7 Uhr.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Section("Verbindung") {
            Text(s.serverUrl, style = MaterialTheme.typography.bodyMedium)
            s.status?.let {
                Text("Server-Version ${it.version}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (changeConnection) {
                ConnectionForm(vm, initialUrl = s.serverUrl, onDone = { changeConnection = false })
                TextButton(onClick = { changeConnection = false }) { Text("Abbrechen") }
            } else {
                if (s.hasFamilyCode) {
                    Button(onClick = { showPairing = true }) { Text("Weiteres Gerät verbinden") }
                }
                OutlinedButton(onClick = { changeConnection = true }) { Text("Verbindung ändern") }
            }
        }
        if (showPairing) PairingDialog(vm, onDismiss = { showPairing = false })

        Section("App") {
            Text("Version ${vm.appVersionName}", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Updates kommen vom eigenen Server, nicht aus dem Play Store. Die App prüft alle 6 Stunden.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            UpdateBanner(s, vm)
            if (s.update == null) {
                OutlinedButton(onClick = { vm.checkForUpdate(manual = true) }) { Text("Nach Updates suchen") }
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    editPerson?.let { p ->
        PersonDialog(
            person = p,
            busy = s.busy,
            onDismiss = { editPerson = null },
            onSave = { vm.savePerson(it) { editPerson = null } },
            onDelete = { id -> vm.deletePerson(id) { editPerson = null } },
        )
    }
}

private val shortFmt = DateTimeFormatter.ofPattern("d.M. HH:mm", GERMAN)
internal fun formatInstant(iso: String): String =
    runCatching { Instant.parse(iso).atZone(ZoneId.systemDefault()).format(shortFmt) }.getOrDefault(iso)

@Composable
internal fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.widthIn(max = 720.dp).fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            HorizontalDivider()
            content()
        }
    }
}

@Composable
internal fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun PersonDialog(
    person: Person,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: (Person) -> Unit,
    onDelete: (String) -> Unit,
) {
    var name by remember { mutableStateOf(person.name) }
    var email by remember { mutableStateOf(person.email ?: "") }
    var color by remember { mutableStateOf(person.color) }
    var confirmDelete by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (person.id == null) "Neue Person" else "Person bearbeiten") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    label = { Text("Microsoft-365-Adresse (optional)") },
                    supportingText = { Text("Leer lassen für Kinder ohne eigenes Konto: Termine bleiben dann nur in der App.") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Farbe", style = MaterialTheme.typography.labelLarge)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(PERSON_COLORS) { c ->
                        Box(
                            Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(c.toColor())
                                .border(
                                    width = if (c.equals(color, ignoreCase = true)) 3.dp else 0.dp,
                                    color = if (c.equals(color, ignoreCase = true)) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                    shape = CircleShape,
                                )
                                .clickable { color = c },
                        )
                    }
                }
                if (person.id != null) {
                    TextButton(onClick = { confirmDelete = true }) {
                        Text("Person löschen", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(person.copy(name = name.trim(), email = email.trim().ifEmpty { null }, color = color)) },
                enabled = !busy && name.isNotBlank(),
            ) { Text("Speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("${person.name} löschen?") },
            text = { Text("Die Person und ihre Termine verschwinden aus der App. Termine im Outlook-Kalender bleiben erhalten.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; person.id?.let(onDelete) }) {
                    Text("Löschen", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } },
        )
    }
}
