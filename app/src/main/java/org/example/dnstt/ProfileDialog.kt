package org.example.dnstt

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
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
import org.example.dnstt.model.TunnelProfile

@Composable
internal fun ProfileDialog(
    original: TunnelProfile, editing: Boolean, saving: Boolean, error: String?, dismiss: () -> Unit,
    save: (TunnelProfile) -> Unit
) {
    var name by remember(original.id) { mutableStateOf(original.name) }
    var resolver by remember(original.id) { mutableStateOf(original.dnsttResolver) }
    var host by remember(original.id) { mutableStateOf(original.host) }
    var key by remember(original.id) { mutableStateOf(original.dnsttServerPublicKey) }
    var username by remember(original.id) { mutableStateOf(original.sshUser) }
    var password by remember(original.id) { mutableStateOf("") }
    var weight by remember(original.id) { mutableStateOf(original.weight.toString()) }

    Dialog(onDismissRequest = dismiss) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (editing) "Edit profile" else "New profile", style = MaterialTheme.typography.titleLarge)
                ProfileField(name, { name = it }, "Profile name")
                ProfileField(resolver, { resolver = it }, "UDP resolver IP[:port]")
                ProfileField(host, { host = it }, "Host (DNSTT tunnel domain)")
                ProfileField(key, { key = it }, "DNSTT server public key")
                ProfileField(username, { username = it }, "SSH username")
                OutlinedTextField(password, { password = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("SSH password") }, singleLine = true,
                    placeholder = { if (editing) Text("Leave blank to keep password") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                ProfileField(weight, { weight = it.filter { char -> char in '0'..'9' }.take(3) }, "Default clone weight",
                    KeyboardType.Number)
                FormError(error)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(enabled = !saving, onClick = dismiss) { Text("Cancel") }
                    Button(enabled = !saving, onClick = {
                        save(original.copy(name = name, host = host, dnsttResolver = resolver, dnsttServerPublicKey = key,
                            sshUser = username, sshPassword = password.ifEmpty { original.sshPassword }, weight = weight.toIntOrNull() ?: 0))
                    }) { Text("Save") }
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
