package org.example.dnstt

import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.example.dnstt.clones.CloneManager
import org.example.dnstt.model.CloneInstance
import org.example.dnstt.model.CloneRuntime
import org.example.dnstt.model.CloneState
import org.example.dnstt.model.TunnelProfile
import org.example.dnstt.model.VpnState
import org.example.dnstt.model.VpnStatus
import org.example.dnstt.vpn.TunnelVpnService
import org.example.dnstt.vpn.TunnelVpnService.Companion.ACTION_RESTART
import org.example.dnstt.vpn.TunnelVpnService.Companion.ACTION_START
import org.example.dnstt.vpn.TunnelVpnService.Companion.ACTION_STOP
import org.example.dnstt.vpn.TunnelVpnService.Companion.ACTION_STOP_CLONE
import org.example.dnstt.vpn.TunnelVpnService.Companion.EXTRA_CLONES

class MainActivity : ComponentActivity() {
    private val manager get() = (application as TunnelApplication).clones

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { TunnelScreen(manager, ::command) } }
    }

    private fun command(action: String, ids: List<String>) {
        val command = Intent(this, TunnelVpnService::class.java).setAction(action)
            .putStringArrayListExtra(EXTRA_CLONES, ArrayList(ids))
        if (action == ACTION_START || action == ACTION_RESTART) {
            if (VpnService.prepare(this) != null) {
                startActivity(Intent(command).setClass(this, VpnPermissionActivity::class.java))
            } else if (manager.vpn.value.state == VpnState.OFF) {
                startForegroundService(command)
            } else {
                startService(command)
            }
        } else {
            startService(command)
        }
    }
}

private data class ProfileEdit(val profile: TunnelProfile, val editing: Boolean)
private data class NumberEdit(val title: String, val label: String, val initial: String, val save: suspend (Int) -> Unit)
private data class Confirmation(val title: String, val detail: String, val label: String, val confirm: suspend () -> Unit)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun TunnelScreen(manager: CloneManager, command: (String, List<String>) -> Unit) {
    val configuration by manager.configuration.collectAsStateWithLifecycle()
    val runtime by manager.runtime.collectAsStateWithLifecycle()
    val vpn by manager.vpn.collectAsStateWithLifecycle()
    val storageError by manager.storageError.collectAsStateWithLifecycle()
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var profileEdit by remember { mutableStateOf<ProfileEdit?>(null) }
    var numberEdit by remember { mutableStateOf<NumberEdit?>(null) }
    var confirm by remember { mutableStateOf<Confirmation?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun dismiss() {
        profileEdit = null
        numberEdit = null
        confirm = null
        error = null
    }

    fun save(action: suspend () -> Unit) {
        if (saving) return
        saving = true
        error = null
        scope.launch {
            try {
                action()
                dismiss()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: IllegalArgumentException) {
                error = failure.message ?: "Check the settings and try again."
            } catch (_: Exception) {
                error = "Could not save changes on this device."
            } finally {
                saving = false
            }
        }
    }

    fun addClones(profileId: String, sourceId: String? = null) {
        numberEdit = NumberEdit(if (sourceId == null) "Add clones" else "Duplicate clone", "Number of copies", "1") { count ->
            manager.createClones(profileId, count, sourceId)
        }
    }

    val config = configuration
    val selected = config?.profiles?.firstOrNull { it.id == selectedId } ?: config?.profiles?.firstOrNull()
    Scaffold(topBar = { TopAppBar(title = { Text("DNSTT Android") }) }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { VpnControls(vpn, config?.clones.orEmpty(), command) }
            if (config == null) {
                item { Text(storageError ?: "Loading profiles…") }
                return@LazyColumn
            }
            item {
                Text("Profiles", style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = {
                    profileEdit = ProfileEdit(TunnelProfile(name = "", host = "", dnsttResolver = "", sshUser = "",
                        sshPassword = "", dnsttServerPublicKey = ""), editing = false)
                }) { Text("New profile") }
            }
            items(config.profiles, key = { "profile-${it.id}" }) { profile ->
                if (profile.id == selected?.id) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(profile.name, style = MaterialTheme.typography.titleMedium)
                            Text("${profile.host} · UDP ${profile.dnsttResolver}", style = MaterialTheme.typography.bodySmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { profileEdit = ProfileEdit(profile, editing = true) }) { Text("Edit") }
                                TextButton(enabled = config.clones.size < CloneManager.MAX_CLONES, onClick = { addClones(profile.id) }) {
                                    Text("Add clones")
                                }
                                val group = config.clones.filter { it.profileId == profile.id }
                                if (group.isNotEmpty() && vpn.state != VpnState.OFF) {
                                    TextButton(enabled = vpn.state != VpnState.STOPPING,
                                        onClick = { command(ACTION_START, group.map { it.id }) }) { Text("Start clones") }
                                }
                                if (profile.sshFingerprint.isNotEmpty()) {
                                    TextButton(onClick = {
                                        confirm = Confirmation("Forget SSH host key?",
                                            "Saved fingerprint:\n${profile.sshFingerprint}\n\nThe next connection will ask for trust again.",
                                            "Forget") { manager.forgetHostKey(profile.id) }
                                    }) { Text("Forget SSH key") }
                                }
                                TextButton(onClick = {
                                    confirm = Confirmation("Delete ${profile.name}?", "Its clones will be stopped and removed.", "Delete") {
                                        manager.deleteProfile(profile.id)
                                    }
                                }) { Text("Delete") }
                            }
                        }
                    }
                } else {
                    OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { selectedId = profile.id }) {
                        Text(profile.name)
                    }
                }
            }
            item {
                Text("Clones (${config.clones.size}/${CloneManager.MAX_CLONES})", style = MaterialTheme.typography.titleLarge)
                if (config.clones.isEmpty()) Text("Save a profile and add clones to connect.")
            }
            items(config.clones, key = { it.id }) { clone ->
                val state = runtime[clone.id] ?: CloneRuntime()
                val profile = config.profiles.first { it.id == clone.profileId }
                CloneCard(clone, profile.name, state, vpn.state != VpnState.STOPPING, config.clones.size < CloneManager.MAX_CLONES,
                    command = { action -> command(action, listOf(clone.id)) },
                    duplicate = { addClones(clone.profileId, clone.id) },
                    weight = {
                        numberEdit = NumberEdit("Clone ${clone.ordinal} weight", "Weight (1–100)", clone.weight.toString()) {
                            manager.setWeight(clone.id, it)
                        }
                    },
                    delete = {
                        confirm = Confirmation("Delete clone ${clone.ordinal}?", "This clone will be stopped and removed.", "Delete") {
                            manager.deleteClone(clone.id)
                        }
                    },
                    verify = {
                        state.pendingHostKey?.let { key ->
                            confirm = Confirmation("Verify the SSH host key", "${key.fingerprint}\n\nCompare this fingerprint with your SSH provider before trusting it.",
                                "Trust key") { manager.trustHostKey(clone.id, key) }
                        }
                    }
                )
            }
        }
    }

    profileEdit?.let { edit ->
        ProfileDialog(edit.profile, edit.editing, saving, error, { if (!saving) dismiss() }) { profile ->
            save {
                manager.saveProfile(profile, edit.editing)
                selectedId = profile.id
            }
        }
    }
    numberEdit?.let { edit ->
        var value by remember(edit) { mutableStateOf(edit.initial) }
        AlertDialog(
            onDismissRequest = { if (!saving) dismiss() },
            title = { Text(edit.title) },
            text = {
                Column {
                    OutlinedTextField(value, { value = it.filter { char -> char in '0'..'9' }.take(3) },
                        label = { Text(edit.label) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    FormError(error)
                }
            },
            confirmButton = { TextButton(enabled = !saving && value.isNotEmpty(), onClick = {
                save { edit.save(value.toInt()) }
            }) { Text("Save") } },
            dismissButton = { TextButton(enabled = !saving, onClick = ::dismiss) { Text("Cancel") } }
        )
    }
    confirm?.let { action ->
        AlertDialog(
            onDismissRequest = { if (!saving) dismiss() },
            title = { Text(action.title) },
            text = { Column { Text(action.detail); FormError(error) } },
            confirmButton = { TextButton(enabled = !saving, onClick = { save(action.confirm) }) { Text(action.label) } },
            dismissButton = { TextButton(enabled = !saving, onClick = ::dismiss) { Text("Cancel") } }
        )
    }
}

@Composable
private fun VpnControls(vpn: VpnStatus, clones: List<CloneInstance>, command: (String, List<String>) -> Unit) {
    val label = when (vpn.state) {
        VpnState.OFF -> "VPN disconnected"
        VpnState.WAITING -> "Waiting for an authenticated clone"
        VpnState.CONNECTED -> "VPN connected"
        VpnState.NO_CLONES -> "VPN traffic paused — no running clones"
        VpnState.STOPPING -> "Disconnecting VPN"
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            FormError(vpn.detail)
            if (vpn.state == VpnState.OFF) {
                Button(enabled = clones.isNotEmpty(), onClick = { command(ACTION_START, clones.map { it.id }) }) {
                    Text("Connect VPN (all clones)")
                }
            } else {
                OutlinedButton(enabled = vpn.state != VpnState.STOPPING, onClick = { command(ACTION_STOP, emptyList()) }) {
                    Text("Disconnect VPN")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CloneCard(
    clone: CloneInstance, profile: String, runtime: CloneRuntime, commandsEnabled: Boolean, canDuplicate: Boolean,
    command: (String) -> Unit, duplicate: () -> Unit, weight: () -> Unit, delete: () -> Unit, verify: () -> Unit
) {
    val label = when (runtime.state) {
        CloneState.STARTING -> "Connecting"
        CloneState.NEEDS_TRUST -> "Verify SSH key"
        CloneState.RUNNING -> "Running"
        CloneState.RECONNECTING -> "Reconnecting"
        CloneState.STOPPED -> "Stopped"
        CloneState.FAILED -> "Failed"
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("Clone ${clone.ordinal} · $label", style = MaterialTheme.typography.titleMedium)
            Text("$profile · Weight ${clone.weight}", style = MaterialTheme.typography.bodySmall)
            if (runtime.state == CloneState.RUNNING) {
                Text("${runtime.activeConnections} active · ${runtime.latencyMs} ms · ${runtime.failurePermille / 10}% transport failures",
                    style = MaterialTheme.typography.bodySmall)
            }
            FormError(runtime.detail)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (runtime.state) {
                    CloneState.STOPPED, CloneState.FAILED -> TextButton(enabled = commandsEnabled, onClick = { command(ACTION_START) }) { Text("Start") }
                    CloneState.NEEDS_TRUST -> TextButton(enabled = commandsEnabled, onClick = verify) { Text("Verify key") }
                    else -> TextButton(enabled = commandsEnabled, onClick = { command(ACTION_STOP_CLONE) }) { Text("Stop") }
                }
                if (runtime.state != CloneState.STOPPED) {
                    TextButton(enabled = commandsEnabled, onClick = { command(ACTION_RESTART) }) { Text("Restart") }
                }
                TextButton(enabled = canDuplicate, onClick = duplicate) { Text("Duplicate") }
                TextButton(onClick = weight) { Text("Weight") }
                TextButton(onClick = delete) { Text("Delete") }
            }
        }
    }
}

@Composable
internal fun FormError(error: String?) {
    if (!error.isNullOrEmpty()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}
