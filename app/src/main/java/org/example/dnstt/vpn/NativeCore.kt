package org.example.dnstt.vpn

import android.net.VpnService
import org.example.dnstt.model.TunnelProfile
import org.example.dnstt.model.UdpResolver
import org.json.JSONObject

internal object NativeCore {
    init { System.loadLibrary("dnstt_core") }

    external fun startProxy(): String?
    external fun proxyRunning(): Boolean
    external fun stopProxy()
    external fun addClone(weight: Int): Long
    external fun removeClone(handle: Long)
    external fun setWeight(handle: Long, weight: Int)
    external fun setLoadBalancing(mode: Int)
    external fun cloneStats(handle: Long): LongArray?

    private external fun connectClone(handle: Long, ip: String, port: Int, config: ByteArray, vpn: VpnService): String

    fun connect(handle: Long, profile: TunnelProfile, endpoint: String, vpn: VpnService): String {
        val resolver = UdpResolver.parse(endpoint)
        val payload = JSONObject()
            .put("host", profile.host)
            .put("dnsttKey", profile.dnsttServerPublicKey)
            .put("username", profile.sshUser)
            .put("password", profile.sshPassword)
            .put("fingerprint", profile.sshFingerprint)
            .toString().encodeToByteArray()
        try {
            return connectClone(handle, resolver.ip, resolver.port, payload, vpn)
        } finally {
            payload.fill(0)
        }
    }
}
