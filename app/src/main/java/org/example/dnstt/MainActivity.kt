package org.example.dnstt

import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import org.example.dnstt.model.VpnState
import org.example.dnstt.vpn.TunnelVpnService
import org.example.dnstt.vpn.TunnelVpnService.Companion.ACTION_RESTART
import org.example.dnstt.vpn.TunnelVpnService.Companion.ACTION_START
import org.example.dnstt.vpn.TunnelVpnService.Companion.EXTRA_CLONES

class MainActivity : ComponentActivity() {
    private val manager get() = (application as TunnelApplication).clones

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { NzdnsttTheme { TunnelScreen(manager, ::command) } }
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
