package com.emmaneyboy.nzdnstt.vpn

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import com.emmaneyboy.nzdnstt.MainActivity
import com.emmaneyboy.nzdnstt.R
import com.emmaneyboy.nzdnstt.VpnPermissionActivity
import com.emmaneyboy.nzdnstt.model.VpnState
import com.emmaneyboy.nzdnstt.model.VpnStatus

internal class VpnNotifications(private val context: Context) {
    private val system = requireNotNull(context.getSystemService(NotificationManager::class.java))

    val needsPermission: Boolean
        get() = Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

    val visible: Boolean
        get() = !needsPermission && system.areNotificationsEnabled() &&
            system.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

    fun createChannel() {
        system.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.vpn_channel),
            NotificationManager.IMPORTANCE_LOW))
    }

    fun systemSettings() = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)

    fun openApp(): PendingIntent = PendingIntent.getActivity(context, 0,
        Intent(context, MainActivity::class.java), FLAGS)

    fun show(status: VpnStatus, reconnectIds: List<String> = emptyList()) {
        if (visible) system.notify(ID, build(status, reconnectIds))
    }

    fun dismiss() { system.cancel(ID) }

    fun build(status: VpnStatus, reconnectIds: List<String> = emptyList()): Notification {
        val text = when (status.state) {
            VpnState.OFF -> "Disconnected"
            VpnState.WAITING -> "Connecting to DNSTT and SSH"
            VpnState.VERIFYING -> "SSH verification needed · open app"
            VpnState.CONNECTED -> if (status.onlyDraining) "Draining · no tunnel accepting new connections" else buildString {
                append("Connected · ${status.runningClones} ${if (status.runningClones == 1) "tunnel" else "tunnels"}")
                if (status.drainingClones > 0) append(" · ${status.drainingClones} draining")
            }
            VpnState.RETRYING -> if (status.retriesPaused) "Waiting for network (Doze)" else "Reconnecting · no tunnel is connected"
            VpnState.STOPPING -> "Disconnecting"
        }
        val builder = Notification.Builder(context, CHANNEL)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(openApp())
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setOngoing(status.state != VpnState.OFF)
        if (status.detail != null) {
            builder.setStyle(Notification.BigTextStyle().bigText("$text\n${status.detail}"))
        }
        if (Build.VERSION.SDK_INT >= 31 && status.state != VpnState.OFF) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        when (status.state) {
            VpnState.OFF -> if (reconnectIds.isNotEmpty()) {
                val intent = Intent(context, VpnPermissionActivity::class.java).setAction(TunnelVpnService.ACTION_START)
                    .putStringArrayListExtra(TunnelVpnService.EXTRA_CLONES, ArrayList(reconnectIds))
                val restart = PendingIntent.getActivity(context, 3, intent, FLAGS)
                builder.addAction(Notification.Action.Builder(null, "Restart", restart).build())
            }
            VpnState.STOPPING -> Unit
            else -> {
                builder.addAction(Notification.Action.Builder(null, "Stop", serviceAction(1, TunnelVpnService.ACTION_STOP)).build())
                builder.addAction(Notification.Action.Builder(null, "Restart",
                    serviceAction(2, TunnelVpnService.ACTION_RESTART_SESSION)).build())
            }
        }
        return builder.build()
    }

    private fun serviceAction(requestCode: Int, action: String) = PendingIntent.getService(context, requestCode,
        Intent(context, TunnelVpnService::class.java).setAction(action), FLAGS)

    companion object {
        const val ID = 41
        private const val CHANNEL = "dnstt-vpn"
        private val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    }
}
