package com.emmaneyboy.nzdnstt

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.emmaneyboy.nzdnstt.model.CloneRuntime
import com.emmaneyboy.nzdnstt.model.CloneState
import com.emmaneyboy.nzdnstt.model.SplitTunnelMode
import com.emmaneyboy.nzdnstt.model.SshCipher
import com.emmaneyboy.nzdnstt.model.TunnelMode
import com.emmaneyboy.nzdnstt.model.VpnSettings
import java.util.Date

@Composable
internal fun SettingsPage(
    settings: VpnSettings,
    notificationAccess: Boolean,
    runtime: Map<String, CloneRuntime>,
    busy: Boolean,
    manageNotifications: () -> Unit,
    themeMode: AppThemeMode,
    changeTheme: (AppThemeMode) -> Unit,
    backButtonBehavior: BackButtonBehavior,
    changeBackButtonBehavior: (BackButtonBehavior) -> Unit,
    ignoringBatteryOptimizations: Boolean,
    manageBatteryOptimizations: (Boolean) -> Unit,
    save: (VpnSettings) -> Unit
) {
    var tunnelMode by rememberSaveable(settings) { mutableStateOf(settings.tunnelMode) }
    var retryCount by rememberSaveable(settings) { mutableStateOf(settings.retryCount.toString()) }
    var keepAlive by rememberSaveable(settings) { mutableStateOf(settings.keepAliveEnabled) }
    var interval by rememberSaveable(settings) { mutableStateOf(settings.keepAliveIntervalSeconds.toString()) }
    var timeout by rememberSaveable(settings) { mutableStateOf(settings.keepAliveTimeoutSeconds.toString()) }
    var target by rememberSaveable(settings) { mutableStateOf(settings.keepAliveTarget) }
    var sendBytes by rememberSaveable(settings) { mutableStateOf(settings.sendBufferBytes.toString()) }
    var receiveBytes by rememberSaveable(settings) { mutableStateOf(settings.receiveBufferBytes.toString()) }
    var disconnectedNotice by rememberSaveable(settings) { mutableStateOf(settings.showDisconnectedNotification) }
    var dns1 by rememberSaveable(settings) { mutableStateOf(settings.dns1) }
    var dns2 by rememberSaveable(settings) { mutableStateOf(settings.dns2) }
    var compression by rememberSaveable(settings) { mutableStateOf(settings.sshCompression) }
    var cipher by rememberSaveable(settings) { mutableStateOf(settings.sshCipher) }
    var flowLimit by rememberSaveable(settings) { mutableStateOf(settings.maxFlowsPerClone.toString()) }
    var splitTunnel by remember(settings.splitTunnel) { mutableStateOf(settings.splitTunnel) }
    var showAppPicker by remember { mutableStateOf(false) }
    val draft = VpnSettings(
        tunnelMode = tunnelMode,
        retryCount = retryCount.toIntOrNull() ?: -1,
        keepAliveEnabled = keepAlive,
        keepAliveIntervalSeconds = interval.toIntOrNull() ?: 0,
        keepAliveTimeoutSeconds = timeout.toIntOrNull() ?: 0,
        keepAliveTarget = target.trim(),
        sendBufferBytes = sendBytes.toIntOrNull() ?: 0,
        receiveBufferBytes = receiveBytes.toIntOrNull() ?: 0,
        showDisconnectedNotification = disconnectedNotice,
        dns1 = dns1.trim(),
        dns2 = dns2.trim(),
        sshCompression = compression,
        sshCipher = cipher,
        maxFlowsPerClone = flowLimit.toIntOrNull() ?: 0,
        splitTunnel = splitTunnel
    )
    val monitored = runtime.values.filter { it.state == CloneState.RUNNING && it.keepAliveEnabled }
    val latest = monitored.mapNotNull { it.lastKeepAliveMillis }.maxOrNull()
    val context = LocalContext.current

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Settings", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            Button(enabled = !busy && draft != settings, onClick = { save(draft) }) { Text("Save") }
        }
        PageList {
            item {
                SettingsCard("Appearance") {
                    Column(Modifier.selectableGroup()) {
                        for (mode in AppThemeMode.entries) {
                            val selected = mode == themeMode
                            Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton,
                                onClick = { changeTheme(mode) }).padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                RadioButton(selected = selected, onClick = null)
                                Text(mode.label)
                            }
                        }
                    }
                    Text("Changes apply immediately.", style = MaterialTheme.typography.bodySmall)
                }
            }
            item {
                SettingsCard("Back button") {
                    Column(Modifier.selectableGroup()) {
                        BackButtonBehavior.entries.forEach { behavior ->
                            Row(Modifier.fillMaxWidth().selectable(backButtonBehavior == behavior, role = Role.RadioButton,
                                onClick = { changeBackButtonBehavior(behavior) }).padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                RadioButton(selected = backButtonBehavior == behavior, onClick = null)
                                Column(Modifier.weight(1f)) {
                                    Text(behavior.label, style = MaterialTheme.typography.titleSmall)
                                    Text(behavior.description, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    Text("On other screens, Back returns to Overview. This preference applies when Back is pressed on Overview.",
                        style = MaterialTheme.typography.bodySmall)
                    Text("Changes apply immediately.", style = MaterialTheme.typography.bodySmall)
                }
            }
            item {
                SettingsCard("Battery and background activity") {
                    SettingSwitch("Ignore battery optimizations", ignoringBatteryOptimizations, true,
                        manageBatteryOptimizations)
                    Text(if (ignoringBatteryOptimizations) {
                        "Android battery optimization is disabled for this app. You can turn it off in Android's battery optimization settings."
                    } else {
                        "Android may defer tunnel probes and reconnect attempts in Doze when the screen is off. " +
                            "The recommended 120-second keep-alive interval uses fewer probes. You can optionally request an exemption."
                    }, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { manageBatteryOptimizations(!ignoringBatteryOptimizations) }) {
                        Text(if (ignoringBatteryOptimizations) "Manage battery optimization" else "Request unrestricted background use")
                    }
                    Text("This is optional and only opens Android's system prompt or settings after you choose it. " +
                        "It does not guarantee every manufacturer's unrestricted mode or override Battery Saver and data policies.",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            item {
                SettingsCard("VPN notifications") {
                    Text(if (notificationAccess) "The notification shows VPN status and offers Stop and Restart."
                        else "Allow Android notifications to see VPN status and controls in the notification area.")
                    OutlinedButton(onClick = manageNotifications) {
                        Text(if (notificationAccess) "Android notification settings" else "Enable notifications")
                    }
                    SettingSwitch("Keep disconnected status", disconnectedNotice, !busy) { disconnectedNotice = it }
                    Text("The disconnected notification is dismissible and can restart the last selection.",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            item {
                SettingsCard("DNSTT tunnels") {
                    Column(Modifier.selectableGroup()) {
                        TunnelMode.entries.forEach { option ->
                            Row(Modifier.fillMaxWidth().selectable(tunnelMode == option, enabled = !busy, role = Role.RadioButton,
                                onClick = { tunnelMode = option }).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                RadioButton(selected = tunnelMode == option, onClick = null, enabled = !busy)
                                Column(Modifier.weight(1f)) {
                                    Text(option.label, style = MaterialTheme.typography.titleSmall)
                                    Text(if (option == TunnelMode.SINGLE) "Keep one clone active. Starting another switches to it."
                                        else "Run several independent clones with load balancing.", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    NumberSetting("Automatic retries", retryCount, { retryCount = it }, "0–${VpnSettings.MAX_RETRIES}. Use 0 to disable.", !busy)
                    NumberSetting("Maximum flows per clone", flowLimit, { flowLimit = it },
                        "1–${VpnSettings.MAX_FLOWS_PER_CLONE}. Applies on the next clone connection.", !busy)
                    Text("The VPN disconnects when every requested tunnel is stopped or has no retries left.",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            item {
                SettingsCard("VPN DNS") {
                    OutlinedTextField(dns1, { dns1 = it }, enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        label = { Text("DNS 1") }, placeholder = { Text(VpnSettings.DEFAULT_DNS) })
                    OutlinedTextField(dns2, { dns2 = it }, enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        label = { Text("DNS 2 (optional)") })
                    Text("Enter IPv4 or IPv6 addresses. The default TCP port is 53; use [IPv6]:port for a custom IPv6 port.",
                        style = MaterialTheme.typography.bodySmall)
                    Text("These servers resolve Android DNS through SSH. Disconnect and reconnect the VPN to apply changes.",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            item {
                SettingsCard("Split tunneling") {
                    val selectedPackages = when (splitTunnel.mode) {
                        SplitTunnelMode.INCLUDE -> splitTunnel.includePackages
                        SplitTunnelMode.EXCLUDE -> splitTunnel.excludePackages
                        SplitTunnelMode.OFF -> emptySet()
                    }
                    Column(Modifier.selectableGroup()) {
                        for (mode in SplitTunnelMode.entries) {
                            Row(Modifier.fillMaxWidth().selectable(splitTunnel.mode == mode, enabled = !busy,
                                role = Role.RadioButton, onClick = { splitTunnel = splitTunnel.copy(mode = mode) }).padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                RadioButton(selected = splitTunnel.mode == mode, onClick = null, enabled = !busy)
                                Text(mode.label)
                            }
                        }
                    }
                    Text(when (splitTunnel.mode) {
                        SplitTunnelMode.OFF -> "All apps use the VPN."
                        SplitTunnelMode.INCLUDE -> if (splitTunnel.includePackages.isEmpty())
                            "Only included apps use the VPN. Select at least one app."
                            else "Only the selected included apps use the VPN."
                        SplitTunnelMode.EXCLUDE -> if (splitTunnel.excludePackages.isEmpty()) "No apps are excluded. All apps use the VPN."
                            else "The selected apps bypass the VPN. All other apps use it."
                    }, style = MaterialTheme.typography.bodySmall)
                    if (splitTunnel.mode != SplitTunnelMode.OFF) {
                        OutlinedButton(enabled = !busy, onClick = { showAppPicker = true }) {
                            Text("Select apps (${selectedPackages.size})")
                        }
                    }
                    Text("Include and Exclude keep separate app selections. Save changes, then disconnect and reconnect the VPN to apply them.",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            item {
                SettingsCard("SSH transport") {
                    SshCipherSetting(cipher, !busy) { cipher = it }
                    SettingSwitch("Enable SSH compression", compression, !busy) { compression = it }
                    Text("A selected cipher must be supported by your SSH server. Compression is used after login if the server supports it. " +
                        "Changes apply when clones next connect or restart.", style = MaterialTheme.typography.bodySmall)
                }
            }
            item {
                SettingsCard("Keep alive") {
                    SettingSwitch("Check tunnel health", keepAlive, !busy) { keepAlive = it }
                    Text(if (ignoringBatteryOptimizations) {
                        "Default: ${VpnSettings.DEFAULT_KEEP_ALIVE_INTERVAL} seconds. Shorter intervals detect failures sooner but send more probes."
                    } else {
                        "Recommended without unrestricted battery use: ${VpnSettings.BATTERY_FRIENDLY_KEEP_ALIVE_INTERVAL} seconds. " +
                            "Shorter intervals detect failures sooner but send more probes."
                    }, style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(enabled = !busy && keepAlive &&
                        interval != VpnSettings.BATTERY_FRIENDLY_KEEP_ALIVE_INTERVAL.toString(),
                        onClick = { interval = VpnSettings.BATTERY_FRIENDLY_KEEP_ALIVE_INTERVAL.toString() }) {
                        Text("Use recommended 120-second interval")
                    }
                    NumberSetting("Check interval (seconds)", interval, { interval = it },
                        "${VpnSettings.MIN_KEEP_ALIVE_INTERVAL}–${VpnSettings.MAX_KEEP_ALIVE_INTERVAL} seconds. Default: ${VpnSettings.DEFAULT_KEEP_ALIVE_INTERVAL}.", !busy)
                    NumberSetting("Response timeout (seconds)", timeout, { timeout = it },
                        "${VpnSettings.MIN_KEEP_ALIVE_TIMEOUT}–${VpnSettings.MAX_KEEP_ALIVE_TIMEOUT} seconds. Default: ${VpnSettings.DEFAULT_KEEP_ALIVE_TIMEOUT}.", !busy)
                    Text("When Android restricts network access in Doze, new probes and retries wait. " +
                        "A running tunnel remains a foreground service; Android or manufacturer policies may still affect it.",
                        style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(target, { target = it }, enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Forwarding target (optional IP[:port])") },
                        placeholder = { Text("1.1.1.1:443") },
                        supportingText = { Text("Blank checks SSH itself. An IP tests TCP forwarding through SSH; the default port is 443.") })
                    if (monitored.isNotEmpty()) {
                        Text("Tunnels with keep alive enabled: ${monitored.size} · ${keepAliveSummary(context, latest)}",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item {
                SettingsCard("DNSTT socket buffers") {
                    NumberSetting("Send buffer (bytes)", sendBytes, { sendBytes = it }, "Default: 32,768 bytes.", !busy)
                    NumberSetting("Receive buffer (bytes)", receiveBytes, { receiveBytes = it }, "Default: 32,768 bytes.", !busy)
                    Text("Requested UDP buffer sizes per tunnel. Restart a running tunnel to apply buffer and keep-alive changes.",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    if (showAppPicker) {
        val include = splitTunnel.mode == SplitTunnelMode.INCLUDE
        val selected = if (include) splitTunnel.includePackages else splitTunnel.excludePackages
        SplitTunnelAppsDialog(selected, if (include) "Select apps to include" else "Select apps to exclude",
            close = { showAppPicker = false }) { packages ->
            splitTunnel = if (include) splitTunnel.copy(includePackages = packages)
            else splitTunnel.copy(excludePackages = packages)
            showAppPicker = false
        }
    }
}

@Composable
private fun SshCipherSetting(selected: SshCipher, enabled: Boolean, change: (SshCipher) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(enabled = enabled, onClick = { expanded = true }) { Text("SSH cipher: ${selected.label}") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            SshCipher.entries.forEach { cipher ->
                DropdownMenuItem(text = { Text(cipher.label) }, enabled = enabled, onClick = {
                    expanded = false
                    change(cipher)
                })
            }
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun SettingSwitch(label: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun NumberSetting(label: String, value: String, change: (String) -> Unit, hint: String, enabled: Boolean) {
    OutlinedTextField(value, { change(it.filter { char -> char in '0'..'9' }.take(7)) }, modifier = Modifier.fillMaxWidth(),
        enabled = enabled, singleLine = true, label = { Text(label) }, supportingText = { Text(hint) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}

internal fun keepAliveSummary(context: Context, last: Long?): String = if (last == null) {
    "Waiting for the first keep-alive check."
} else {
    "Keep alive passed at ${DateFormat.getTimeFormat(context).format(Date(last))}."
}
