package com.emmaneyboy.nzdnstt.vpn

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.emmaneyboy.nzdnstt.MainActivity
import com.emmaneyboy.nzdnstt.TunnelApplication
import com.emmaneyboy.nzdnstt.VpnPermissionActivity
import com.emmaneyboy.nzdnstt.model.VpnState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class VpnTileService : TileService() {
    private val manager get() = (application as TunnelApplication).clones
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listening: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        listening = scope.launch { manager.vpn.collect { render(it.state) } }
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
        super.onStopListening()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        if (isLocked) unlockAndRun { toggle() } else toggle()
    }

    private fun toggle() {
        when (manager.vpn.value.state) {
            VpnState.OFF -> scope.launch {
                manager.awaitConfiguration()
                if (manager.vpn.value.state != VpnState.OFF) return@launch
                val ids = manager.reconnectSelection()
                val intent = if (ids.isEmpty()) {
                    Intent(this@VpnTileService, MainActivity::class.java)
                } else {
                    Intent(this@VpnTileService, VpnPermissionActivity::class.java)
                        .setAction(TunnelVpnService.ACTION_START)
                        .putStringArrayListExtra(TunnelVpnService.EXTRA_CLONES, ArrayList(ids))
                }
                open(intent)
            }
            VpnState.STOPPING -> Unit
            else -> {
                try {
                    startService(Intent(this, TunnelVpnService::class.java).setAction(TunnelVpnService.ACTION_STOP))
                } catch (_: IllegalStateException) {
                    open(Intent(this, MainActivity::class.java))
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun open(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            startActivityAndCollapse(intent)
        }
    }

    private fun render(state: VpnState) {
        val tile = qsTile ?: return
        tile.state = when (state) {
            VpnState.OFF -> Tile.STATE_INACTIVE
            VpnState.STOPPING -> Tile.STATE_UNAVAILABLE
            else -> Tile.STATE_ACTIVE
        }
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = when (state) {
                VpnState.OFF -> "Disconnected"
                VpnState.WAITING -> "Connecting"
                VpnState.VERIFYING -> "Open app to verify SSH"
                VpnState.CONNECTED -> "Connected"
                VpnState.RETRYING -> "Reconnecting"
                VpnState.STOPPING -> "Disconnecting"
            }
        }
        tile.updateTile()
    }
}
