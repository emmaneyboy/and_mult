package com.emmaneyboy.nzdnstt.vpn

import android.app.PendingIntent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.ParcelFileDescriptor
import hev.htproxy.TProxyService
import com.emmaneyboy.nzdnstt.R
import com.emmaneyboy.nzdnstt.model.SplitTunnelMode
import com.emmaneyboy.nzdnstt.model.SplitTunnelSettings
import com.emmaneyboy.nzdnstt.model.TrafficBytes
import java.io.Closeable
import java.io.File

internal class NoIncludedAppsException : IllegalStateException()

internal class TunnelBridge private constructor(
    private val tun: ParcelFileDescriptor,
    private val config: File
) : Closeable {
    private var closed = false

    val running: Boolean get() = TProxyService.TProxyIsRunning()

    fun traffic(): TrafficBytes {
        // hev counts packets read from the TUN as TX and packets written back as RX.
        val stats = TProxyService.TProxyGetStats()
        return TrafficBytes(uploaded = stats[1], downloaded = stats[3])
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try {
            // hev borrows the descriptor. Join its worker before closing the TUN.
            TProxyService.TProxyStopService()
        } finally {
            try { tun.close() } finally { config.delete() }
        }
    }

    companion object {
        private const val MTU = 1500
        // These addresses are mapped to the configured upstreams by the local SOCKS5 DNS relay.
        private const val DNS1 = "10.77.0.2"
        private const val DNS2 = "10.77.0.3"

        fun start(
            vpn: VpnService, password: String, app: PendingIntent, secondaryDns: Boolean, splitTunnel: SplitTunnelSettings
        ): TunnelBridge {
            check(!TProxyService.TProxyIsRunning()) { "TUN worker is already running" }
            val builder = vpn.Builder()
                .setSession(vpn.getString(R.string.app_name))
                .setConfigureIntent(app)
                .setMtu(MTU)
                .addAddress("10.77.0.1", 32)
                .addAddress("fd77:77::1", 128)
                .addRoute("0.0.0.0", 0)
                .addRoute("::", 0)
                .addDnsServer(DNS1)
                .apply { if (secondaryDns) addDnsServer(DNS2) }
            builder.addAppRules(splitTunnel)
            val config = File.createTempFile("hev-", ".yml", vpn.cacheDir)
            var tun: ParcelFileDescriptor? = null
            try {
                config.writeText("""
                    tunnel:
                      mtu: $MTU
                      offload:
                        tso: false
                        uso: false
                        jumbo: false
                    socks5:
                      address: 127.0.0.1
                      port: 10808
                      username: dnstt
                      password: '$password'
                      udp: tcp
                    misc:
                      max-session-count: 128
                      udp-new-timeout: 23000
                      log-level: error
                """.trimIndent() + "\n")
                val descriptor = requireNotNull(builder.establish()) { "VPN permission was revoked" }
                tun = descriptor
                check(TProxyService.TProxyStartService(config.absolutePath, descriptor.fd)) { "Could not start TUN worker" }
                return TunnelBridge(descriptor, config)
            } catch (error: Throwable) {
                runCatching { tun?.close() }
                config.delete()
                throw error
            }
        }
    }
}

private fun VpnService.Builder.addAppRules(settings: SplitTunnelSettings) {
    if (settings.mode == SplitTunnelMode.OFF) return
    val include = settings.mode == SplitTunnelMode.INCLUDE
    val selectedPackages = if (include) settings.includePackages else settings.excludePackages
    var added = 0
    for (app in selectedPackages) {
        try {
            if (include) addAllowedApplication(app) else addDisallowedApplication(app)
            added++
        } catch (_: PackageManager.NameNotFoundException) {
            // An app can be uninstalled since it was selected. Keep its saved selection for later.
        }
    }
    // With no calls to addAllowedApplication, Android would silently route all apps.
    if (include && added == 0) throw NoIncludedAppsException()
}
