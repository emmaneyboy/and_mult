package org.example.dnstt.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor

class TunnelVpnService : VpnService() {
    private var tun: ParcelFileDescriptor? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopTunnel(); stopSelf(); return START_NOT_STICKY }
        startForeground(41, notification())
        if (tun == null) {
            tun = Builder().setSession("DNSTT Android")
                .addAddress("10.77.0.1", 32)
                .addRoute("0.0.0.0", 0)
                .addDnsServer("1.1.1.1")
                .establish()
        }
        // TODO: connect the TUN fd to the verified hev-socks5-tunnel native
        // library. Until that bridge exists, do not claim traffic is tunneled.
        return START_STICKY
    }

    private fun notification(): Notification {
        val channel = "dnstt-vpn"
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(channel, "DNSTT VPN", NotificationManager.IMPORTANCE_LOW))
        }
        return if (Build.VERSION.SDK_INT >= 26)
            Notification.Builder(this, channel).setContentTitle("DNSTT VPN")
                .setContentText("VPN service is active").setSmallIcon(android.R.drawable.stat_sys_warning).build()
        else @Suppress("DEPRECATION") Notification.Builder(this)
            .setContentTitle("DNSTT VPN").setContentText("VPN service is active")
            .setSmallIcon(android.R.drawable.stat_sys_warning).build()
    }

    private fun stopTunnel() { tun?.close(); tun = null }
    override fun onDestroy() { stopTunnel(); super.onDestroy() }

    companion object {
        const val ACTION_START = "org.example.dnstt.START"
        const val ACTION_STOP = "org.example.dnstt.STOP"
    }
}
