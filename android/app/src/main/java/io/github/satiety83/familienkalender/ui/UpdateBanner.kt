package io.github.satiety83.familienkalender.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.satiety83.familienkalender.FamilyViewModel
import io.github.satiety83.familienkalender.UiState

/** Hinweis oben in der Hauptansicht: neue App-Version, Download-Fortschritt oder Update-Meldung. */
@Composable
fun UpdateBanner(s: UiState, vm: FamilyViewModel) {
    val update = s.update
    val progress = s.updateProgress
    val message = s.updateMessage
    if (update == null && message == null) return

    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.primaryContainer)
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        if (update != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "⬆ Neue App-Version ${update.versionName} verfügbar",
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.weight(1f),
                )
                if (progress == null) {
                    TextButton(onClick = vm::dismissUpdate) { Text("Später") }
                    Button(onClick = vm::installUpdate) { Text("Installieren") }
                } else {
                    Text("${(progress * 100).toInt()} %", color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
            if (progress != null) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
            }
            update.notes?.takeIf { it.isNotBlank() && progress == null }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer, maxLines = 3)
            }
        }
        if (message != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(message, color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.weight(1f))
                TextButton(onClick = vm::clearUpdateMessage) { Text("✕") }
            }
        }
    }
}
