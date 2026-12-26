package io.github.satiety83.familienkalender.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import io.github.satiety83.familienkalender.MainActivity
import io.github.satiety83.familienkalender.data.ApiClient
import io.github.satiety83.familienkalender.data.Notifications
import io.github.satiety83.familienkalender.data.Person
import io.github.satiety83.familienkalender.data.SettingsStore
import io.github.satiety83.familienkalender.data.userMessage
import io.github.satiety83.familienkalender.ui.DarkMode
import io.github.satiety83.familienkalender.ui.FamilyTheme
import io.github.satiety83.familienkalender.ui.PersonDot
import io.github.satiety83.familienkalender.ui.isDark
import io.github.satiety83.familienkalender.ui.toColor

/** Erscheint beim Hinzufügen des Widgets (und später über „Bearbeiten“): Wessen Termine soll es zeigen? */
class WidgetConfigActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        // Zurück ohne Speichern: Android legt das Widget nicht an.
        setResult(RESULT_CANCELED, result)
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return finish()
        val store = SettingsStore(this)
        val mode = store.darkMode?.let { runCatching { DarkMode.valueOf(it) }.getOrNull() } ?: DarkMode.SYSTEM
        enableEdgeToEdge()
        setContent {
            val dark = isDark(mode)
            LaunchedEffect(dark) {
                WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = !dark
            }
            FamilyTheme(dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(
                        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Widget", style = MaterialTheme.typography.headlineMedium)
                        if (!store.configured) {
                            Text("Bitte zuerst die App einrichten, danach das Widget hinzufügen.")
                            Button(onClick = {
                                startActivity(Intent(this@WidgetConfigActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                finish()
                            }) { Text("App öffnen") }
                        } else {
                            Choice(store, id) {
                                setResult(RESULT_OK, result)
                                finish()
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun Choice(store: SettingsStore, id: Int, onDone: () -> Unit) {
        var persons by remember { mutableStateOf(Notifications.readCache(this)?.persons.orEmpty()) }
        var error by remember { mutableStateOf<String?>(null) }
        var chosen by rememberSaveable { mutableStateOf(store.widgetPersons(id)?.toList()) }
        var systemColors by rememberSaveable { mutableStateOf(store.widgetSystemColors(id)) }
        var device by rememberSaveable { mutableStateOf(store.widgetDeviceCalendars(id)) }
        val hasDevice = remember { store.deviceCalendars.isNotEmpty() }
        LaunchedEffect(Unit) {
            try {
                persons = ApiClient(store.serverUrl, store.token).persons()
            } catch (e: Exception) {
                error = e.userMessage()
            }
        }
        val all = persons.mapNotNull { it.id }
        val selected = chosen?.filter { it in all } ?: all

        Text("Wessen Termine soll das Widget zeigen?", style = MaterialTheme.typography.titleMedium)
        if (persons.isEmpty()) {
            Text(error ?: "Personen werden geladen …", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        fun toggle(p: Person) {
            val pid = p.id ?: return
            chosen = if (pid in selected) selected - pid else selected + pid
        }
        persons.forEach { p ->
            Row(
                Modifier.fillMaxWidth().clickable { toggle(p) }.padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = p.id in selected, onCheckedChange = { toggle(p) })
                PersonDot(p.color.toColor())
                Text(p.name, style = MaterialTheme.typography.titleMedium)
            }
        }
        if (hasDevice) {
            Option("Kalender vom Handy zeigen", "Die Kalender, die du in den Einstellungen der App angehakt hast.", device) { device = it }
        }
        if (Widgets.canUseSystemColors) {
            Option(
                "Farben vom Handy übernehmen", "Passend zum Hintergrundbild. Termine behalten die Farben der Personen.", systemColors,
            ) { systemColors = it }
        }
        Text(
            "Geburtstage zeigt das Widget immer. Größer oder kleiner ziehen geht nach langem Drücken auf das Widget.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(
            enabled = selected.isNotEmpty() || persons.isEmpty() || (hasDevice && device),
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                // Alle ausgewählt: später angelegte Personen sind dann automatisch dabei.
                if (persons.isNotEmpty()) store.setWidgetPersons(id, selected.toSet().takeIf { it.size < all.size })
                store.setWidgetSystemColors(id, systemColors)
                store.setWidgetDeviceCalendars(id, device)
                Notifications.update(this, load = true)
                onDone()
            },
        ) { Text("Fertig") }
    }

    @Composable
    private fun Option(title: String, info: String, checked: Boolean, onChange: (Boolean) -> Unit) {
        Row(
            Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(info, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = checked, onCheckedChange = onChange)
        }
    }
}
