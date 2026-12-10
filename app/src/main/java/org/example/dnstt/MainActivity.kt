package org.example.dnstt

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.example.dnstt.clones.CloneManager
import org.example.dnstt.model.CloneState
import org.example.dnstt.model.TunnelProfile
import org.example.dnstt.vpn.TunnelVpnService

class MainActivity : ComponentActivity() {
    private val manager by lazy { CloneManager(applicationContext) }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                var host by remember { mutableStateOf("") }
                var user by remember { mutableStateOf("") }
                var password by remember { mutableStateOf("") }
                var count by remember { mutableStateOf("2") }
                var refresh by remember { mutableIntStateOf(0) }
                val clones = remember(refresh) { manager.snapshot() }

                Scaffold(topBar = { TopAppBar(title = { Text("DNSTT Android") }) }) { pad ->
                    LazyColumn(Modifier.fillMaxSize().padding(pad).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        item { Text("Connection profile", style = MaterialTheme.typography.titleLarge) }
                        item { OutlinedTextField(host, { host = it }, label = { Text("SSH host") }, modifier = Modifier.fillMaxWidth()) }
                        item { OutlinedTextField(user, { user = it }, label = { Text("SSH username") }, modifier = Modifier.fillMaxWidth()) }
                        item { OutlinedTextField(password, { password = it }, label = { Text("SSH password") }, modifier = Modifier.fillMaxWidth()) }
                        item { OutlinedTextField(count, { count = it.filter(Char::isDigit) }, label = { Text("Number of clones") }, modifier = Modifier.fillMaxWidth()) }
                        item {
                            Button(onClick = {
                                if (host.isNotBlank() && user.isNotBlank() && password.isNotBlank()) {
                                    manager.createClones(TunnelProfile(host = host, sshUser = user, sshPassword = password),
                                        count.toIntOrNull()?.coerceIn(1, 32) ?: 1)
                                    password = ""
                                    refresh++
                                }
                            }, modifier = Modifier.fillMaxWidth()) { Text("Create clones") }
                        }
                        item { Text("Clone instances", style = MaterialTheme.typography.titleLarge) }
                        items(clones, key = { it.id }) { clone ->
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp)) {
                                    Text("Clone ${clone.ordinal} · ${clone.state}")
                                    Text("DNSTT ${clone.dnsttPort} → SSH SOCKS ${clone.socksPort}",
                                        style = MaterialTheme.typography.bodySmall)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = { manager.start(clone.id); refresh++ }) { Text("Start") }
                                        OutlinedButton(onClick = { manager.stop(clone.id); refresh++ }) { Text("Stop") }
                                        OutlinedButton(onClick = { manager.restart(clone.id); refresh++ }) { Text("Restart") }
                                        TextButton(onClick = { manager.delete(clone.id); refresh++ }) { Text("Delete") }
                                    }
                                }
                            }
                        }
                        item {
                            Button(onClick = {
                                val intent = android.content.Intent(this@MainActivity, TunnelVpnService::class.java)
                                    .setAction(TunnelVpnService.ACTION_START)
                                startActivity(android.content.Intent(this@MainActivity, VpnPermissionActivity::class.java))
                            }, modifier = Modifier.fillMaxWidth()) { Text("VPN setup") }
                        }
                    }
                }
            }
        }
    }
}
