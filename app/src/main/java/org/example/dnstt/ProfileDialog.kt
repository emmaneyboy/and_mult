package org.example.dnstt

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.example.dnstt.model.ResolverAssignment
import org.example.dnstt.model.TunnelProfile

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProfileDialog(
    original: TunnelProfile, editing: Boolean, saving: Boolean, error: String?, dismiss: () -> Unit,
    save: (TunnelProfile) -> Unit
) {
    var name by remember(original.id) { mutableStateOf(original.name) }
    var resolvers by remember(original.id) { mutableStateOf(original.dnsttResolvers.joinToString("\n")) }
    var assignment by remember(original.id) { mutableStateOf(original.resolverAssignment) }
    var host by remember(original.id) { mutableStateOf(original.host) }
    var key by remember(original.id) { mutableStateOf(original.dnsttServerPublicKey) }
    var username by remember(original.id) { mutableStateOf(original.sshUser) }
    var password by remember(original.id) { mutableStateOf("") }
    var weight by remember(original.id) { mutableStateOf(original.weight.toString()) }

    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(16.dp).imePadding(),
            shape = MaterialTheme.shapes.extraLarge) {
            Column {
                Text(if (editing) "Edit profile" else "New profile", modifier = Modifier.padding(20.dp),
                    style = MaterialTheme.typography.headlineSmall)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProfileField(name, { name = it }, "Profile name")
                    ProfileField(host, { host = it }, "DNSTT tunnel domain")
                    ProfileField(key, { key = it }, "DNSTT public key (64 hex characters)")

                    Text("UDP resolver pool", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(resolvers, { resolvers = it }, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Resolver IPs and optional ports") }, minLines = 3, maxLines = 5,
                        placeholder = { Text("8.8.8.8:53\n[2001:4860:4860::8888]:53") },
                        supportingText = { Text("Separate entries with a newline or comma. The default port is 53.") })
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ResolverAssignment.entries.forEach { option ->
                            FilterChip(selected = assignment == option, onClick = { assignment = option }, enabled = !saving,
                                label = { Text(option.label) })
                        }
                    }
                    Text(if (assignment == ResolverAssignment.EVEN) "Spread clone assignments evenly across the pool."
                        else "Pick a resolver independently for each clone.", style = MaterialTheme.typography.bodySmall)

                    Text("SSH login", style = MaterialTheme.typography.titleMedium)
                    ProfileField(username, { username = it }, "SSH username")
                    OutlinedTextField(password, { password = it }, modifier = Modifier.fillMaxWidth(),
                        label = { Text("SSH password") }, singleLine = true,
                        supportingText = { Text(if (original.sshPassword.isNotEmpty()) "Leave blank to keep the saved password."
                            else "Required before connecting.") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                    ProfileField(weight, { weight = it.filter { char -> char in '0'..'9' }.take(3) }, "Default clone weight",
                        KeyboardType.Number)
                }
                HorizontalDivider()
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                    FormError(error)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(enabled = !saving, onClick = dismiss) { Text("Cancel") }
                        Button(enabled = !saving, onClick = {
                            save(original.copy(name = name, host = host, dnsttServerPublicKey = key,
                                dnsttResolvers = resolvers.split(Regex("[\\s,]+")).filter { it.isNotBlank() },
                                resolverAssignment = assignment, sshUser = username,
                                sshPassword = password.ifEmpty { original.sshPassword }, weight = weight.toIntOrNull() ?: 0))
                        }) { Text("Save") }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileField(value: String, onChange: (String) -> Unit, label: String, type: KeyboardType = KeyboardType.Text) {
    OutlinedTextField(value, onChange, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = type))
}
