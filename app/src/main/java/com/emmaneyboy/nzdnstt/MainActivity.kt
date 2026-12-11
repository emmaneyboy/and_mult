package com.emmaneyboy.nzdnstt

import android.Manifest
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.emmaneyboy.nzdnstt.model.VpnState
import com.emmaneyboy.nzdnstt.vpn.TunnelVpnService
import com.emmaneyboy.nzdnstt.vpn.TunnelVpnService.Companion.ACTION_REFRESH_NOTIFICATION
import com.emmaneyboy.nzdnstt.vpn.TunnelVpnService.Companion.ACTION_RESTART
import com.emmaneyboy.nzdnstt.vpn.TunnelVpnService.Companion.ACTION_START
import com.emmaneyboy.nzdnstt.vpn.TunnelVpnService.Companion.EXTRA_CLONES
import com.emmaneyboy.nzdnstt.vpn.VpnNotifications

class MainActivity : ComponentActivity() {
    private val manager get() = (application as TunnelApplication).clones
    private val notifications by lazy { VpnNotifications(this) }
    private val notificationPrefs by lazy { getSharedPreferences("notification_permissions", MODE_PRIVATE) }
    private var notificationAccess by mutableStateOf(false)
    private var pendingVpnCommand: Intent? = null
    private val notificationRequest = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        refreshNotificationAccess()
        val command = pendingVpnCommand
        pendingVpnCommand = null
        if (command != null) dispatch(command)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        @Suppress("DEPRECATION")
        val restoredCommand = savedInstanceState?.getParcelable<Intent>(PENDING_VPN_COMMAND)
        pendingVpnCommand = restoredCommand
        val factory = viewModelFactory { initializer { TunnelViewModel(manager) } }
        val model = ViewModelProvider(this, factory)[TunnelViewModel::class.java]
        setContent { NzdnsttTheme { TunnelScreen(model, ::command, notificationAccess, ::manageNotifications) } }
    }

    override fun onResume() {
        super.onResume()
        refreshNotificationAccess()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putParcelable(PENDING_VPN_COMMAND, pendingVpnCommand)
    }

    private fun refreshNotificationAccess() {
        val visible = notifications.visible
        val state = manager.vpn.value.state
        if (visible && !notificationAccess && state != VpnState.OFF && state != VpnState.STOPPING) {
            startService(Intent(this, TunnelVpnService::class.java).setAction(ACTION_REFRESH_NOTIFICATION))
        }
        notificationAccess = visible
    }

    private fun manageNotifications() {
        if (notifications.needsPermission && (!notificationPrefs.getBoolean(ASKED_NOTIFICATIONS, false) ||
                shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
            requestNotifications()
        } else {
            startActivity(notifications.systemSettings())
        }
    }

    private fun requestNotifications() {
        notificationPrefs.edit().putBoolean(ASKED_NOTIFICATIONS, true).apply()
        notificationRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun command(action: String, ids: List<String>) {
        val command = Intent(this, TunnelVpnService::class.java).setAction(action)
            .putStringArrayListExtra(EXTRA_CLONES, ArrayList(ids))
        if (action == ACTION_START || action == ACTION_RESTART) {
            if (pendingVpnCommand != null) return
            if (notifications.needsPermission && !notificationPrefs.getBoolean(ASKED_NOTIFICATIONS, false)) {
                pendingVpnCommand = command
                requestNotifications()
                return
            }
        }
        dispatch(command)
    }

    private fun dispatch(command: Intent) {
        if (command.action == ACTION_START || command.action == ACTION_RESTART) {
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

    private companion object {
        const val ASKED_NOTIFICATIONS = "asked_notifications"
        const val PENDING_VPN_COMMAND = "pending_vpn_command"
    }
}
