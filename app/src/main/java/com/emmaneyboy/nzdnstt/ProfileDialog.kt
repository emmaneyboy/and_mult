package com.emmaneyboy.nzdnstt

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.emmaneyboy.nzdnstt.model.ResolverAssignment
import com.emmaneyboy.nzdnstt.model.SshAuthentication
import com.emmaneyboy.nzdnstt.model.TunnelProfile
import com.emmaneyboy.nzdnstt.model.hasPrivateKeyHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream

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
    var authentication by remember(original.id) { mutableStateOf(original.sshAuth) }
    // Credential drafts must stay out of Android's saved instance state.
    var password by remember(original.id) { mutableStateOf("") }
    var privateKey by remember(original.id) { mutableStateOf<String?>(null) }
    var passphrase by remember(original.id) { mutableStateOf("") }
    var keyError by remember(original.id) { mutableStateOf<String?>(null) }
    var loadingKey by remember(original.id) { mutableStateOf(false) }
    var weight by remember(original.id) { mutableStateOf(original.weight.toString()) }
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val keyPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            loadingKey = true
            keyError = null
            scope.launch {
                try {
                    val imported = withContext(Dispatchers.IO) { resolver.openInputStream(uri)?.use(::readSshKey) }
                    if (imported == null) keyError = "Could not open the selected key."
                    else {
                        privateKey = imported
                        passphrase = ""
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    keyError = "Choose a readable OpenSSH or PEM private key file (32 KB or smaller)."
                } finally {
                    loadingKey = false
                }
            }
        }
    }

    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false,
        securePolicy = SecureFlagPolicy.SecureOn)) {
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
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SshAuthentication.entries.forEach { option ->
                            FilterChip(selected = authentication == option, onClick = { authentication = option },
                                enabled = !saving && !loadingKey, label = { Text(option.label) })
                        }
                    }
                    if (authentication == SshAuthentication.PASSWORD) {
                        OutlinedTextField(password, { password = it }, modifier = Modifier.fillMaxWidth(),
                            label = { Text("SSH password") }, singleLine = true,
                            supportingText = { Text(if (original.sshPassword.isNotEmpty()) "Leave blank to keep the saved password."
                                else "Required before connecting.") },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                    } else {
                        TextButton(enabled = !saving && !loadingKey, onClick = { keyPicker.launch(arrayOf("*/*")) }) {
                            Text(if (privateKey != null || original.sshPrivateKey.isNotEmpty()) "Replace SSH private key" else "Import SSH private key")
                        }
                        Text(when {
                            loadingKey -> "Reading private key…"
                            privateKey != null -> "Private key selected."
                            original.sshPrivateKey.isNotEmpty() -> "A private key is saved on this device."
                            else -> "Choose an OpenSSH or PEM private key file."
                        }, style = MaterialTheme.typography.bodySmall)
                        FormError(keyError)
                        OutlinedTextField(passphrase, { passphrase = it }, modifier = Modifier.fillMaxWidth(),
                            label = { Text("Key passphrase (optional)") }, singleLine = true,
                            supportingText = {
                                if (privateKey == null && original.sshKeyPassphrase.isNotEmpty()) {
                                    Text("Leave blank to keep the saved passphrase.")
                                }
                            },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                    }
                    ProfileField(weight, { weight = it.filter { char -> char in '0'..'9' }.take(3) }, "Default clone weight",
                        KeyboardType.Number)
                }
                HorizontalDivider()
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                    FormError(error)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(enabled = !saving, onClick = dismiss) { Text("Cancel") }
                        Button(enabled = !saving && !loadingKey, onClick = {
                            save(original.copy(name = name, host = host, dnsttServerPublicKey = key,
                                dnsttResolvers = resolvers.split(Regex("[\\s,]+")).filter { it.isNotBlank() },
                                resolverAssignment = assignment, sshUser = username,
                                sshAuth = authentication, sshPassword = password.ifEmpty { original.sshPassword },
                                sshPrivateKey = privateKey ?: original.sshPrivateKey,
                                sshKeyPassphrase = if (privateKey == null) passphrase.ifEmpty { original.sshKeyPassphrase } else passphrase,
                                weight = weight.toIntOrNull() ?: 0))
                        }) { Text("Save") }
                    }
                }
            }
        }
    }
}

private fun readSshKey(input: InputStream): String {
    val data = ByteArray(TunnelProfile.MAX_PRIVATE_KEY_BYTES + 1)
    return try {
        var size = 0
        while (size < data.size) {
            val count = input.read(data, size, data.size - size)
            if (count == -1) break
            check(count > 0)
            size += count
        }
        require(size in 1..TunnelProfile.MAX_PRIVATE_KEY_BYTES)
        val key = data.decodeToString(endIndex = size, throwOnInvalidSequence = true).trim()
        require(hasPrivateKeyHeader(key))
        key
    } finally {
        data.fill(0)
    }
}

@Composable
private fun ProfileField(value: String, onChange: (String) -> Unit, label: String, type: KeyboardType = KeyboardType.Text) {
    OutlinedTextField(value, onChange, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = type))
}
