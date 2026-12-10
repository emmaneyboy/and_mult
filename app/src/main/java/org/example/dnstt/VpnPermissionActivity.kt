package org.example.dnstt

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import org.example.dnstt.vpn.TunnelVpnService

class VpnPermissionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prepare = VpnService.prepare(this)
        if (prepare != null) startActivityForResult(prepare, 7) else onActivityResult(7, RESULT_OK, null)
    }
    @Deprecated("Legacy activity result used for broad API compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 7 && resultCode == RESULT_OK) {
            startForegroundService(Intent(this, TunnelVpnService::class.java).setAction(TunnelVpnService.ACTION_START))
        }
        finish()
    }
}
