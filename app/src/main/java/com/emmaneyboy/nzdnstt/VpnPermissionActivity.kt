package com.emmaneyboy.nzdnstt

import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.emmaneyboy.nzdnstt.model.VpnState
import com.emmaneyboy.nzdnstt.model.VpnStatus
import com.emmaneyboy.nzdnstt.vpn.TunnelVpnService

class VpnPermissionActivity : ComponentActivity() {
    private val permission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        complete(result.resultCode == RESULT_OK)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            val consent = VpnService.prepare(this)
            if (consent == null) complete(true) else permission.launch(consent)
        }
    }

    private fun complete(granted: Boolean) {
        val manager = (application as TunnelApplication).clones
        if (granted) {
            val command = Intent(this, TunnelVpnService::class.java)
                .setAction(intent.action)
                .putStringArrayListExtra(TunnelVpnService.EXTRA_CLONES, intent.getStringArrayListExtra(TunnelVpnService.EXTRA_CLONES))
            when (manager.vpn.value.state) {
                VpnState.OFF -> startForegroundService(command)
                VpnState.STOPPING -> Unit
                else -> startService(command)
            }
        } else if (manager.vpn.value.state == VpnState.OFF) {
            manager.setVpn(VpnStatus(detail = "VPN permission was not granted."))
        }
        finish()
    }
}
