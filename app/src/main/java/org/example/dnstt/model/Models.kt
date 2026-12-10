package org.example.dnstt.model

import android.system.Os
import android.system.OsConstants
import java.net.IDN
import java.util.Locale
import java.util.UUID

data class TunnelProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "Profile",
    val host: String,
    val sshUser: String,
    val sshPassword: String,
    val dnsttServerPublicKey: String,
    val dnsttResolver: String,
    val weight: Int = 1,
    val sshFingerprint: String = ""
) {
    val identity: Pair<String, String> get() = host to dnsttServerPublicKey

    override fun toString(): String = "TunnelProfile(id=$id)"

    fun validated(): TunnelProfile {
        val name = name.trim()
        require(name.length in 1..64) { "Enter a profile name (1–64 characters)." }
        val domain = try {
            IDN.toASCII(host.trim().removeSuffix("."), IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT)
        } catch (_: IllegalArgumentException) {
            ""
        }
        require(domain.length in 1..101 && domain.split('.').all { it.isNotEmpty() }) {
            "Enter a DNSTT tunnel domain of up to 101 characters."
        }
        val username = sshUser.trim()
        require(username.length in 1..128) { "Enter the SSH username (1–128 characters)." }
        require(sshPassword.length in 1..1024) { "Enter the SSH password (1–1024 characters)." }
        val key = dnsttServerPublicKey.trim().lowercase(Locale.ROOT)
        require(key.matches(Regex("[0-9a-f]{64}"))) { "Paste the DNSTT public key (64 hex characters)." }
        require(weight in 1..100) { "Weight must be between 1 and 100." }
        return copy(name = name, host = domain, sshUser = username, dnsttServerPublicKey = key,
            dnsttResolver = UdpResolver.parse(dnsttResolver).toString())
    }
}

data class UdpResolver(val ip: String, val port: Int) {
    override fun toString(): String = if (':' in ip) "[$ip]:$port" else "$ip:$port"

    companion object {
        fun parse(text: String): UdpResolver {
            val input = text.trim()
            val bracketed = Regex("""\[([0-9a-fA-F:.]+)](?::([0-9]+))?""").matchEntire(input)
            val (host, portText) = when {
                bracketed != null -> bracketed.groupValues[1] to bracketed.groups[2]?.value
                input.count { it == ':' } == 1 -> input.substringBefore(':') to input.substringAfter(':')
                else -> input to null
            }
            val port = if (portText == null) 53 else portText.toIntOrNull() ?: 0
            require(port in 1..65535) { "Enter a UDP resolver port between 1 and 65535." }
            val family = if (':' in host) OsConstants.AF_INET6 else OsConstants.AF_INET
            val numeric = Os.inet_pton(family, host)
            require(numeric != null && !numeric.isAnyLocalAddress && !numeric.isMulticastAddress) {
                "Enter a UDP resolver IP, e.g. 8.8.8.8:53 or [2001:4860:4860::8888]:53."
            }
            return UdpResolver(requireNotNull(numeric.hostAddress), port)
        }
    }
}

enum class CloneState { STARTING, NEEDS_TRUST, RUNNING, RECONNECTING, STOPPED, FAILED }

data class CloneInstance(
    val id: String = UUID.randomUUID().toString(),
    val profileId: String,
    val ordinal: Int,
    val weight: Int
)

data class PendingHostKey(val fingerprint: String, val identity: Pair<String, String>)

data class CloneRuntime(
    val state: CloneState = CloneState.STOPPED,
    val latencyMs: Long? = null,
    val failurePermille: Long = 0,
    val activeConnections: Long = 0,
    val detail: String? = null,
    val pendingHostKey: PendingHostKey? = null
)

data class TunnelConfiguration(
    val profiles: List<TunnelProfile> = emptyList(),
    val clones: List<CloneInstance> = emptyList()
)

enum class VpnState { OFF, WAITING, CONNECTED, NO_CLONES, STOPPING }

data class VpnStatus(val state: VpnState = VpnState.OFF, val detail: String? = null)
