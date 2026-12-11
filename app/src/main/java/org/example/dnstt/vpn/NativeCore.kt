package org.example.dnstt.vpn

import android.net.VpnService
import org.example.dnstt.model.IpEndpoint
import org.example.dnstt.model.TunnelProfile
import org.example.dnstt.model.VpnSettings
import org.json.JSONObject

internal object NativeCore {
    init { System.loadLibrary("dnstt_core") }

    external fun startProxy(dns1: String, dns2: String): String?
    external fun proxyRunning(): Boolean
    external fun stopProxy()
    external fun addClone(weight: Int): Long
    external fun removeClone(handle: Long)
    external fun setWeight(handle: Long, weight: Int)
    external fun setLoadBalancing(mode: Int)
    private external fun cloneStats(handle: Long): LongArray?

    private external fun connectClone(handle: Long, ip: String, port: Int, config: ByteArray, vpn: VpnService): String

    fun status(handle: Long): NativeCloneStatus? = cloneStats(handle)?.let { stats ->
        NativeCloneStatus(stats[0], stats[1], stats[2], stats[3].takeIf { it > 0 }, when (stats[4]) {
            0L -> null
            2L -> "keepalive"
            else -> "down"
        })
    }

    fun connect(handle: Long, profile: TunnelProfile, endpoint: String, settings: VpnSettings, vpn: VpnService): String {
        val resolver = IpEndpoint.parse(endpoint, defaultPort = 53, label = "UDP resolver")
        val payload = JSONObject()
            .put("host", profile.host)
            .put("dnsttKey", profile.dnsttServerPublicKey)
            .put("username", profile.sshUser)
            .put("password", profile.sshPassword)
            .put("fingerprint", profile.sshFingerprint)
            .put("sendBufferBytes", settings.sendBufferBytes)
            .put("receiveBufferBytes", settings.receiveBufferBytes)
            .put("cipher", settings.sshCipher.algorithm)
            .put("compression", settings.sshCompression)
            .put("keepAlive", JSONObject().put("enabled", settings.keepAliveEnabled)
                .put("intervalSeconds", settings.keepAliveIntervalSeconds)
                .put("timeoutSeconds", settings.keepAliveTimeoutSeconds)
                .put("target", settings.keepAliveTarget))
            .toString().encodeToByteArray()
        try {
            return connectClone(handle, resolver.ip, resolver.port, payload, vpn)
        } finally {
            payload.fill(0)
        }
    }
}

internal data class NativeCloneStatus(
    val latencyMs: Long,
    val activeConnections: Long,
    val failurePermille: Long,
    val lastKeepAliveMillis: Long?,
    val endReason: String?
)
