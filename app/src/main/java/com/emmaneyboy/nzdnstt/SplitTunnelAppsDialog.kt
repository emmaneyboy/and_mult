package com.emmaneyboy.nzdnstt

import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
internal fun SplitTunnelAppsDialog(
    initial: Set<String>,
    title: String,
    close: () -> Unit,
    apply: (Set<String>) -> Unit
) {
    val packageManager = LocalContext.current.packageManager
    var apps by remember { mutableStateOf<List<AppChoice>?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var selected by remember(initial) { mutableStateOf(initial) }

    LaunchedEffect(packageManager) {
        apps = try {
            withContext(Dispatchers.IO) { launcherApps(packageManager) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            loadFailed = true
            emptyList()
        }
    }

    val choices = remember(apps, initial) {
        val installed = apps.orEmpty()
        val unavailable = initial - installed.map { it.packageName }.toSet()
        installed + unavailable.sorted().map { AppChoice(it, it, available = false) }
    }
    val shown = remember(choices, query) {
        val term = query.trim()
        choices.filter { it.label.contains(term, ignoreCase = true) || it.packageName.contains(term, ignoreCase = true) }
    }
    val shownPackages = remember(shown) { shown.filter { it.available }.map { it.packageName } }

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(16.dp).imePadding(),
            shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = MaterialTheme.typography.headlineSmall)
                OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Search app name or package") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = shownPackages.any { it !in selected },
                        onClick = { selected = selected + shownPackages }) { Text("Select all shown") }
                    TextButton(enabled = selected.isNotEmpty(), onClick = { selected = emptySet() }) { Text("Select none") }
                }
                Text("${selected.size} selected", style = MaterialTheme.typography.bodySmall)
                if (loadFailed) FormError("Android's app list could not be loaded.")
                when {
                    apps == null -> Text("Loading installed apps…")
                    shown.isEmpty() -> Text(if (query.isBlank()) "No launchable apps found." else "No apps match your search.")
                    else -> LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 340.dp)) {
                        items(shown, key = { it.packageName }) { app ->
                            val checked = app.packageName in selected
                            Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox,
                                onValueChange = { include ->
                                    selected = if (include) selected + app.packageName else selected - app.packageName
                                }).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Checkbox(checked = checked, onCheckedChange = null)
                                Column {
                                    Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.titleSmall)
                                    Text(if (app.available) app.packageName else "Unavailable in the app picker",
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = close) { Text("Cancel") }
                    Button(onClick = { apply(selected) }) { Text("Done") }
                }
            }
        }
    }
}

private data class AppChoice(val label: String, val packageName: String, val available: Boolean = true)

@Suppress("DEPRECATION") // The integer-flags overload also supports Android 8–12.
private fun launcherApps(packageManager: PackageManager): List<AppChoice> = packageManager
    .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
    .map { it.activityInfo.applicationInfo }
    .distinctBy { it.packageName }
    .map { app -> AppChoice(app.loadLabel(packageManager).toString().ifBlank { app.packageName }, app.packageName) }
    .sortedWith(compareBy<AppChoice> { it.label.lowercase(Locale.ROOT) }.thenBy { it.packageName })
