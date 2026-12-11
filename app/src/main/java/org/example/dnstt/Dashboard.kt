package org.example.dnstt

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.example.dnstt.model.CloneRuntime
import org.example.dnstt.model.CloneState
import org.example.dnstt.model.TrafficStatistics
import org.example.dnstt.model.TunnelConfiguration
import org.example.dnstt.model.TunnelMode
import org.example.dnstt.model.VpnState
import org.example.dnstt.model.VpnStatus

@Composable
internal fun Dashboard(
    config: TunnelConfiguration,
    vpn: VpnStatus,
    runtime: Map<String, CloneRuntime>,
    traffic: TrafficStatistics,
    connect: (List<String>) -> Unit,
    disconnect: () -> Unit,
    resetTraffic: () -> Unit,
    openSetup: () -> Unit,
    changeBalancing: () -> Unit
) {
    val readyProfiles = config.profiles.filter { it.sshPassword.isNotEmpty() }.map { it.id }.toSet()
    val targets = config.clones.filter { it.profileId in readyProfiles }.map { it.id }
    val connectedClones = config.clones.count { runtime[it.id]?.state == CloneState.RUNNING }
    val colors = MaterialTheme.colorScheme
    PageList {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = colors.primaryContainer)) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("VPN connection", style = MaterialTheme.typography.labelLarge)
                    Text(vpnTitle(vpn.state), style = MaterialTheme.typography.headlineSmall)
                    Text("$connectedClones of ${config.clones.size} clones running", style = MaterialTheme.typography.bodyMedium)
                    Text(config.settings.tunnelMode.label, style = MaterialTheme.typography.labelMedium)
                    FormError(vpn.detail)
                    if (vpn.state == VpnState.OFF && targets.isEmpty()) {
                        Text(if (readyProfiles.isEmpty()) "Set up a profile with an SSH password to get started."
                            else "Add a clone to your profile to get started.", style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = openSetup) { Text(if (readyProfiles.isEmpty()) "Open profiles" else "Open clones") }
                    } else if (vpn.state == VpnState.OFF) {
                        Button(onClick = { connect(targets) }) {
                            Text(if (config.settings.tunnelMode == TunnelMode.SINGLE) "Connect one tunnel" else "Connect VPN")
                        }
                        if (targets.size != config.clones.size) {
                            Text("Profiles without a saved SSH password are skipped.", style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        OutlinedButton(enabled = vpn.state != VpnState.STOPPING, onClick = disconnect) { Text("Disconnect VPN") }
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Traffic", style = MaterialTheme.typography.titleLarge)
                    Text("VPN interface totals across all clones", style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = resetTraffic) { Text("Reset traffic") }
            }
        }
        item {
            val sessionLabel = if (traffic.active) "This session" else "Last session"
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TrafficTile("Download", traffic.session.downloaded, traffic.total.downloaded, sessionLabel, Modifier.weight(1f))
                TrafficTile("Upload", traffic.session.uploaded, traffic.total.uploaded, sessionLabel, Modifier.weight(1f))
            }
        }
        item {
            Text("Load balancing", style = MaterialTheme.typography.titleLarge)
            Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(config.loadBalancing.label, style = MaterialTheme.typography.titleMedium)
                    Text(config.loadBalancing.description, style = MaterialTheme.typography.bodyMedium)
                    Text("Changes apply to new connections.", style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant)
                    TextButton(onClick = changeBalancing, modifier = Modifier.align(Alignment.End)) { Text("Change mode") }
                }
            }
        }
    }
}

private fun vpnTitle(state: VpnState) = when (state) {
    VpnState.OFF -> "Disconnected"
    VpnState.WAITING -> "Waiting for a clone"
    VpnState.VERIFYING -> "SSH verification needed"
    VpnState.CONNECTED -> "Connected"
    VpnState.RETRYING -> "Reconnecting"
    VpnState.STOPPING -> "Disconnecting"
}

@Composable
private fun TrafficTile(label: String, session: Long, total: Long, sessionLabel: String, modifier: Modifier) {
    val context = LocalContext.current
    Card(modifier) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            Text(Formatter.formatShortFileSize(context, session), style = MaterialTheme.typography.headlineSmall)
            Text(sessionLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("All time: ${Formatter.formatShortFileSize(context, total)}", style = MaterialTheme.typography.bodyMedium)
        }
    }
}
