package com.emmaneyboy.nzdnstt

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.emmaneyboy.nzdnstt.model.LogEntry
import com.emmaneyboy.nzdnstt.model.LogLevel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun LogsPage(enabled: Boolean, canToggle: Boolean, logs: List<LogEntry>, toggle: (Boolean) -> Unit, clear: () -> Unit) {
    val is24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val timeFormat = remember(is24Hour) { SimpleDateFormat(if (is24Hour) "HH:mm:ss" else "h:mm:ss a", Locale.getDefault()) }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Activity logs", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(enabled = logs.isNotEmpty(), onClick = clear) { Text("Clear logs") }
            }
            Card(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().toggleable(enabled, enabled = canToggle, role = Role.Switch, onValueChange = toggle)
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Capture activity", style = MaterialTheme.typography.titleMedium)
                        Text(if (enabled) "Up to 250 recent events, kept in memory." else "New events are not being recorded.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = enabled, onCheckedChange = null, enabled = canToggle)
                }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (logs.isEmpty()) item { Text(if (enabled) "No activity yet." else "Logging is off.") }
            items(logs.asReversed(), key = { it.id }) { log ->
                val color = when (log.level) {
                    LogLevel.INFO -> MaterialTheme.colorScheme.primary
                    LogLevel.WARNING -> MaterialTheme.colorScheme.tertiary
                    LogLevel.ERROR -> MaterialTheme.colorScheme.error
                }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("${timeFormat.format(Date(log.timeMillis))} · ${log.level.label}", color = color,
                            style = MaterialTheme.typography.labelMedium)
                        Text(log.message, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}
