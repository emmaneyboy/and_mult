package com.emmaneyboy.nzdnstt

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.emmaneyboy.nzdnstt.model.CloneInstance
import com.emmaneyboy.nzdnstt.model.LoadBalancing
import com.emmaneyboy.nzdnstt.model.ProfileArchive
import com.emmaneyboy.nzdnstt.model.TunnelProfile
import com.emmaneyboy.nzdnstt.model.VpnState
import com.emmaneyboy.nzdnstt.vpn.VpnNotifications
import com.emmaneyboy.nzdnstt.vpn.TunnelVpnService.Companion.ACTION_START
import com.emmaneyboy.nzdnstt.vpn.TunnelVpnService.Companion.ACTION_STOP
import java.io.IOException

private enum class Page(val label: String, val icon: ImageVector) {
    OVERVIEW("Overview", Icons.Filled.Home),
    CLONES("Clones", Icons.AutoMirrored.Filled.List),
    PROFILES("Profiles", Icons.Filled.Person),
    LOGS("Logs", Icons.Filled.Info),
    SETTINGS("Settings", Icons.Filled.Settings)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TunnelScreen(
    model: TunnelViewModel,
    command: (String, List<String>) -> Unit,
    notificationAccess: Boolean,
    manageNotifications: () -> Unit,
    themeMode: AppThemeMode,
    changeTheme: (AppThemeMode) -> Unit,
    backButtonBehavior: BackButtonBehavior,
    changeBackButtonBehavior: (BackButtonBehavior) -> Unit,
    ignoringBatteryOptimizations: Boolean,
    manageBatteryOptimizations: (Boolean) -> Unit,
    minimize: () -> Unit,
    exit: () -> Unit
) {
    val manager = model.manager
    val configuration by manager.configuration.collectAsStateWithLifecycle()
    val vpn by manager.vpn.collectAsStateWithLifecycle()
    val storageError by manager.storageError.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf(Page.OVERVIEW) }
    val tabState = rememberSaveableStateHolder()
    val error = model.error
    val busy = model.busy
    var exportId by rememberSaveable { mutableStateOf<String?>(null) }
    var showBackChoices by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current.applicationContext
    val contentResolver = context.contentResolver

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.submit("Could not read the selected profile file.") {
            val profiles = withContext(Dispatchers.IO) {
                contentResolver.openInputStream(uri)?.use { ProfileArchive.read(it) } ?: throw IOException("Cannot open profile file")
            }
            manager.importProfiles(profiles)
            model.message("Imported ${profiles.size} ${if (profiles.size == 1) "profile" else "profiles"}. Add SSH credentials to connect.")
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val id = exportId
        exportId = null
        if (uri != null) model.submit("Could not export profiles to the selected file.") {
            val saved = requireNotNull(manager.awaitConfiguration()) { "Saved profiles could not be opened." }
            val profiles = if (id == null) saved.profiles else saved.profiles.filter { it.id == id }
            withContext(Dispatchers.IO) {
                val bytes = ProfileArchive.encode(profiles)
                contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: throw IOException("Cannot open export file")
            }
            model.message(if (id == null) "Profiles exported." else "Profile exported.")
        }
    }

    fun newProfile() {
        model.dialog = TunnelDialog.Profile(TunnelProfile(name = "", host = "", sshUser = "", sshPassword = "",
            dnsttServerPublicKey = "", dnsttResolvers = emptyList()), editing = false)
    }

    fun addClones(profileId: String, source: CloneInstance? = null) {
        model.dialog = TunnelDialog.Number(if (source == null) "Add clones" else "Duplicate clone ${source.ordinal}", "Number of clones", "1") {
            manager.createClones(profileId, it, source?.id)
        }
    }

    fun deleteClones(clones: List<CloneInstance>, onDeleted: () -> Unit) {
        val title = if (clones.size == 1) "Delete clone ${clones.single().ordinal}?" else "Delete ${clones.size} clones?"
        model.dialog = TunnelDialog.Confirm(title, "The selected clones will be stopped and removed.", "Delete") {
            manager.deleteClones(clones.map { it.id }.toSet())
            onDeleted()
        }
    }

    fun deleteProfiles(profiles: List<TunnelProfile>, onDeleted: () -> Unit) {
        val selected = profiles.distinctBy { it.id }
        if (selected.isEmpty()) return
        val title = if (selected.size == 1) "Delete ${selected.single().name}?" else "Delete ${selected.size} profiles?"
        val detail = if (selected.size == 1) "Its clones will be stopped and removed."
            else "Their clones will be stopped and removed."
        model.dialog = TunnelDialog.Confirm(title, detail, "Delete") {
            manager.deleteProfiles(selected.map { it.id }.toSet())
            onDeleted()
        }
    }

    BackHandler(enabled = page != Page.OVERVIEW) { page = Page.OVERVIEW }
    BackHandler(enabled = page == Page.OVERVIEW && model.dialog == null && !showBackChoices) {
        when (backButtonBehavior) {
            BackButtonBehavior.MINIMIZE -> minimize()
            BackButtonBehavior.STAY -> Unit
            BackButtonBehavior.EXIT -> exit()
            BackButtonBehavior.ASK -> showBackChoices = true
        }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(painterResource(R.drawable.ic_launcher), contentDescription = null, tint = Color.Unspecified,
                        modifier = Modifier.size(36.dp))
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                }
            })
        },
        bottomBar = {
            NavigationBar {
                Page.entries.forEach { target ->
                    NavigationBarItem(selected = target == page, onClick = { page = target },
                        icon = { Icon(target.icon, contentDescription = null) }, label = { Text(target.label) })
                }
            }
        },
        snackbarHost = { SnackbarHost(model.snackbar) }
    ) { insets ->
        val config = configuration
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
                if (config == null) {
                    Text(storageError ?: "Loading profiles…", Modifier.padding(20.dp))
                } else {
                    val commandsEnabled = vpn.state != VpnState.STOPPING
                    tabState.SaveableStateProvider(page.name) {
                        when (page) {
                            Page.OVERVIEW -> {
                                val runtime by manager.runtime.collectAsStateWithLifecycle()
                                val traffic by manager.traffic.statistics.collectAsStateWithLifecycle()
                                Dashboard(config, vpn, runtime, traffic, connect = { command(ACTION_START, it) },
                                    disconnect = { command(ACTION_STOP, emptyList()) },
                                    resetTraffic = {
                                        model.dialog = TunnelDialog.Confirm("Reset traffic statistics?",
                                            "Clear the session and all-time upload and download totals.", "Reset") {
                                            manager.traffic.reset()
                                        }
                                    },
                                    openSetup = { page = if (config.profiles.any { it.hasSshCredential }) Page.CLONES else Page.PROFILES },
                                    changeBalancing = { model.dialog = TunnelDialog.ChooseBalancing })
                            }
                            Page.CLONES -> {
                                val runtime by manager.runtime.collectAsStateWithLifecycle()
                                ClonesPage(config, runtime, commandsEnabled, add = { selected ->
                                    when {
                                        selected != null -> addClones(selected.id)
                                        config.profiles.isEmpty() -> { page = Page.PROFILES; newProfile() }
                                        config.profiles.size == 1 -> addClones(config.profiles.single().id)
                                        else -> model.dialog = TunnelDialog.ChooseProfile
                                    }
                                }, command = command, delete = ::deleteClones, duplicate = { addClones(it.profileId, it) },
                                    changeWeight = { clone ->
                                        model.dialog = TunnelDialog.Number("Clone ${clone.ordinal}", "Weight (1–100)", clone.weight.toString()) {
                                            manager.setWeight(clone.id, it)
                                        }
                                    }, verify = { clone, key ->
                                        model.dialog = TunnelDialog.Confirm("Verify SSH host key",
                                            "${key.fingerprint}\n\nCompare this fingerprint with your SSH provider before trusting it.",
                                            "Trust key") { manager.trustHostKey(clone.id, key) }
                                    })
                            }
                            Page.PROFILES -> ProfilesPage(config, commandsEnabled, fileActionsEnabled = !busy,
                                create = ::newProfile, edit = { model.dialog = TunnelDialog.Profile(it, editing = true) },
                                addClones = { addClones(it.id) }, startClones = { command(ACTION_START, it) },
                                duplicate = { profile -> model.submit { manager.duplicateProfile(profile.id) } },
                                move = { id, direction -> model.submit { manager.moveProfile(id, direction) } },
                                clearClones = { profile ->
                                    model.dialog = TunnelDialog.Confirm("Clear all clones for ${profile.name}?",
                                        "All its clones will be stopped and removed. The profile will be kept.", "Clear clones") {
                                        manager.clearProfileClones(profile.id)
                                    }
                                }, reassign = { profile ->
                                    model.dialog = TunnelDialog.Confirm("Reassign resolvers?",
                                        "This applies the profile's ${profile.resolverAssignment.label.lowercase()} policy to its saved clones. " +
                                            "Running clones use their new resolver when they next connect.", "Reassign") {
                                        manager.assignProfileResolvers(profile.id)
                                    }
                                }, forgetKey = { profile ->
                                    model.dialog = TunnelDialog.Confirm("Forget SSH host key?",
                                        "Saved fingerprint:\n${profile.sshFingerprint}\n\nThe next connection will ask for trust again.",
                                        "Forget") { manager.forgetHostKey(profile.id) }
                                }, delete = ::deleteProfiles,
                                importFile = { importer.launch(arrayOf("application/json", "application/octet-stream", "text/plain")) },
                                exportFile = { id ->
                                    exportId = id
                                    exporter.launch(if (id == null) "nzdnstt-profiles.json" else "nzdnstt-profile.json")
                                })
                            Page.LOGS -> {
                                val logs by manager.logs.collectAsStateWithLifecycle()
                                LogsPage(config.loggingEnabled, !busy, logs, { enabled -> model.submit { manager.setLogging(enabled) } },
                                    manager::clearLogs)
                            }
                            Page.SETTINGS -> {
                                val runtime by manager.runtime.collectAsStateWithLifecycle()
                                SettingsPage(config.settings, notificationAccess, runtime, busy, manageNotifications,
                                    themeMode, changeTheme, backButtonBehavior, changeBackButtonBehavior,
                                    ignoringBatteryOptimizations, manageBatteryOptimizations) { draft ->
                                    model.submit {
                                        manager.saveSettings(draft)
                                        if (!draft.showDisconnectedNotification && manager.vpn.value.state == VpnState.OFF) {
                                            VpnNotifications(context).dismiss()
                                        }
                                        model.message("VPN settings saved.")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val closeDialog = model::dismiss
    if (showBackChoices) {
        AlertDialog(
            onDismissRequest = { showBackChoices = false },
            title = { Text("Back button") },
            text = {
                Column {
                    TextButton(onClick = {
                        showBackChoices = false
                        minimize()
                    }, modifier = Modifier.fillMaxWidth()) { Text("Minimize app") }
                    TextButton(onClick = { showBackChoices = false }, modifier = Modifier.fillMaxWidth()) {
                        Text("Stay in app")
                    }
                    TextButton(onClick = {
                        showBackChoices = false
                        exit()
                    }, modifier = Modifier.fillMaxWidth()) { Text("Exit app") }
                }
            },
            confirmButton = {},
            dismissButton = {}
        )
    }
    when (val current = model.dialog) {
        is TunnelDialog.Profile -> ProfileDialog(current.profile, current.editing, busy, error, closeDialog) { profile ->
            model.submit { manager.saveProfile(profile, current.editing) }
        }
        is TunnelDialog.Number -> NumberDialog(current, busy, error, closeDialog) { value -> model.submit { current.save(value) } }
        is TunnelDialog.Confirm -> AlertDialog(
            onDismissRequest = closeDialog,
            title = { Text(current.title) },
            text = { Column { Text(current.detail); FormError(error) } },
            confirmButton = { TextButton(enabled = !busy, onClick = { model.submit(action = current.confirm) }) { Text(current.label) } },
            dismissButton = { TextButton(enabled = !busy, onClick = closeDialog) { Text("Cancel") } }
        )
        TunnelDialog.ChooseProfile -> AlertDialog(
            onDismissRequest = closeDialog,
            title = { Text("Add clones to profile") },
            text = {
                Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                    configuration?.profiles.orEmpty().forEach { profile ->
                        TextButton(onClick = { addClones(profile.id) }, modifier = Modifier.fillMaxWidth()) { Text(profile.name) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = closeDialog) { Text("Cancel") } }
        )
        TunnelDialog.ChooseBalancing -> configuration?.loadBalancing?.let { mode ->
            BalanceDialog(mode, busy, error, closeDialog) { newMode -> model.submit { manager.setLoadBalancing(newMode) } }
        }
        null -> Unit
    }
}

@Composable
private fun NumberDialog(dialog: TunnelDialog.Number, busy: Boolean, error: String?, close: () -> Unit, save: (Int) -> Unit) {
    var value by remember(dialog) { mutableStateOf(dialog.value) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(dialog.title) },
        text = {
            Column {
                OutlinedTextField(value, { value = it.filter { char -> char in '0'..'9' }.take(3) },
                    label = { Text(dialog.label) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                FormError(error)
            }
        },
        confirmButton = { TextButton(enabled = !busy && value.isNotEmpty(), onClick = { save(value.toInt()) }) { Text("Save") } },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("Cancel") } }
    )
}

@Composable
private fun BalanceDialog(mode: LoadBalancing, busy: Boolean, error: String?, close: () -> Unit, select: (LoadBalancing) -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Load balancing") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()).selectableGroup()) {
                LoadBalancing.entries.forEach { choice ->
                    Row(Modifier.fillMaxWidth().selectable(choice == mode, enabled = !busy, role = Role.RadioButton,
                        onClick = { select(choice) }).padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        RadioButton(selected = choice == mode, onClick = null, enabled = !busy)
                        Column(Modifier.weight(1f)) {
                            Text(choice.label, style = MaterialTheme.typography.titleSmall)
                            Text(choice.description, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                FormError(error)
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = close) { Text("Close") } }
    )
}

@Composable
internal fun PageList(content: LazyListScope.() -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

@Composable
internal fun FormError(error: String?) {
    if (!error.isNullOrEmpty()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}
