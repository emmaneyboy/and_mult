package com.emmaneyboy.nzdnstt.model

import android.system.Os
import android.system.OsConstants
import java.net.IDN
import java.util.Locale
import java.util.UUID

enum class SshAuthentication(val label: String, val missingCredential: String) {
    PASSWORD("Password", "Add the SSH password in Profiles."),
    PRIVATE_KEY("Private key", "Import the SSH private key in Profiles.")
}

data class TunnelProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "Profile",
    val host: String,
    val sshUser: String,
    val sshPassword: String,
    val dnsttServerPublicKey: String,
    val dnsttResolvers: List<String>,
    val weight: Int = 1,
    val sshFingerprint: String = "",
    val resolverAssignment: ResolverAssignment = ResolverAssignment.EVEN,
    val sshAuth: SshAuthentication = SshAuthentication.PASSWORD,
    val sshPrivateKey: String = "",
    val sshKeyPassphrase: String = ""
) {
    val identity: Pair<String, String> get() = host to dnsttServerPublicKey
    val hasSshCredential: Boolean get() = when (sshAuth) {
        SshAuthentication.PASSWORD -> sshPassword.isNotEmpty()
        SshAuthentication.PRIVATE_KEY -> sshPrivateKey.isNotBlank()
    }

    override fun toString(): String = "TunnelProfile(id=$id)"

    fun validated(requireCredentials: Boolean = true): TunnelProfile {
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
        require(!requireCredentials || hasSshCredential) { sshAuth.missingCredential }
        val privateKey = if (sshAuth == SshAuthentication.PRIVATE_KEY) sshPrivateKey.trim() else ""
        val passphrase = if (privateKey.isNotEmpty()) sshKeyPassphrase else ""
        val password = if (sshAuth == SshAuthentication.PASSWORD) sshPassword else ""
        require(password.length <= 1024 && passphrase.length <= 1024) { "Use at most 1,024 characters for the password or passphrase." }
        require(privateKey.length <= MAX_PRIVATE_KEY_BYTES && (privateKey.isEmpty() || hasPrivateKeyHeader(privateKey))) {
            "Import an OpenSSH or PEM private key file (32 KB or smaller)."
        }
        val key = dnsttServerPublicKey.trim().lowercase(Locale.ROOT)
        require(key.matches(Regex("[0-9a-f]{64}"))) { "Paste the DNSTT public key (64 hex characters)." }
        require(weight in 1..100) { "Weight must be between 1 and 100." }
        require(dnsttResolvers.isNotEmpty()) { "Enter at least one UDP resolver IP." }
        return copy(name = name, host = domain, sshUser = username, dnsttServerPublicKey = key,
            sshPassword = password, sshPrivateKey = privateKey, sshKeyPassphrase = passphrase,
            dnsttResolvers = dnsttResolvers.map { IpEndpoint.parse(it, defaultPort = 53, label = "UDP resolver").toString() }.distinct())
    }

    companion object {
        internal const val MAX_PRIVATE_KEY_BYTES = 32 * 1024
    }
}

internal fun hasPrivateKeyHeader(key: String): Boolean = key.lineSequence().first().let { header ->
    header.startsWith("-----BEGIN ") && header.endsWith("PRIVATE KEY-----")
}

enum class ResolverAssignment(val label: String) {
    EVEN("Even distribution"), RANDOM("Random")
}

enum class LoadBalancing(val nativeValue: Int, val label: String, val description: String) {
    ADAPTIVE(0, "Adaptive", "Uses weights, active connections, latency and recent transport failures."),
    WEIGHTED_LEAST_CONNECTIONS(1, "Weighted least connections", "Favors the clone with the lightest load relative to its weight."),
    WEIGHTED_ROUND_ROBIN(2, "Weighted round robin", "Distributes new connections in a cycle proportional to each clone's weight."),
    LOWEST_LATENCY(3, "Lowest latency", "Favors fast channel opens and penalizes recent transport failures."),
    POWER_OF_TWO_CHOICES(4, "Power of two choices (P2C)", "Picks two clones at random and chooses the one with the better Adaptive score."),
    WEIGHTED_RANDOM(5, "Weighted random", "Chooses at random, with odds proportional to each clone's weight."),
    PRIORITY_FAILOVER(6, "Priority / failover", "Higher weight means higher priority. Falls back when the higher tiers are unavailable or full."),
    RANDOM(7, "Random", "Gives each available clone an equal chance."),
    LEAST_RESPONSE_TIME(8, "Least response time", "Favors quick recent channel opens and keep-alive replies, and penalizes transport failures."),
    DESKTOP_ADAPTIVE(9, "Adaptive (Desktop)", "Uses the desktop app's weighted load, latency, and recent failure score."),
    DESKTOP_ROUND_ROBIN(10, "Round robin (Desktop)", "Cycles through available clones in stable order."),
    DESKTOP_LEAST_CONNECTIONS(11, "Least connections (Desktop)", "Selects the available clone with the fewest active connections."),
    DESKTOP_LEAST_LATENCY(12, "Least latency (Desktop)", "Selects the lowest measured latency, breaking ties by active connections."),
    DESKTOP_WEIGHTED_ROUND_ROBIN(13, "Weighted round robin (Desktop)", "Uses smooth weighted round robin based on each clone's configured weight."),
    DESKTOP_POWER_OF_TWO_CHOICES(14, "Power of two choices (Desktop)", "Samples two clones and selects the one with fewer active connections.")
}

internal data class IpEndpoint(val ip: String, val port: Int) {
    override fun toString(): String = if (':' in ip) "[$ip]:$port" else "$ip:$port"

    companion object {
        fun parse(text: String, defaultPort: Int, label: String): IpEndpoint {
            val input = text.trim()
            val bracketed = Regex("""\[([0-9a-fA-F:.]+)](?::([0-9]+))?""").matchEntire(input)
            val (host, portText) = when {
                bracketed != null -> bracketed.groupValues[1] to bracketed.groups[2]?.value
                input.count { it == ':' } == 1 -> input.substringBefore(':') to input.substringAfter(':')
                else -> input to null
            }
            val port = if (portText == null) defaultPort else portText.toIntOrNull() ?: 0
            require(port in 1..65535) { "Enter a $label port between 1 and 65535." }
            val family = if (':' in host) OsConstants.AF_INET6 else OsConstants.AF_INET
            val numeric = Os.inet_pton(family, host)
            require(numeric != null && !numeric.isAnyLocalAddress && !numeric.isMulticastAddress) {
                "Enter a numeric IP for the $label. Use brackets around IPv6 when specifying a port."
            }
            return IpEndpoint(requireNotNull(numeric.hostAddress), port)
        }
    }
}

enum class CloneState { STARTING, NEEDS_TRUST, RUNNING, RECONNECTING, STOPPED, FAILED }

data class CloneInstance(
    val id: String = UUID.randomUUID().toString(),
    val profileId: String,
    val ordinal: Int,
    val weight: Int,
    val resolver: String
)

data class PendingHostKey(val fingerprint: String, val identity: Pair<String, String>) {
    override fun toString(): String = "PendingHostKey(redacted)"
}

data class CloneRuntime(
    val state: CloneState = CloneState.STOPPED,
    val latencyMs: Long? = null,
    val failurePermille: Long = 0,
    val activeConnections: Long = 0,
    val detail: String? = null,
    val pendingHostKey: PendingHostKey? = null,
    val resolver: String? = null,
    val keepAliveEnabled: Boolean = false,
    val lastKeepAliveMillis: Long? = null,
    val draining: Boolean = false
)

data class TunnelConfiguration(
    val profiles: List<TunnelProfile> = emptyList(),
    val clones: List<CloneInstance> = emptyList(),
    val loadBalancing: LoadBalancing = LoadBalancing.ADAPTIVE,
    val loggingEnabled: Boolean = true,
    val settings: VpnSettings = VpnSettings()
) {
    fun duplicateProfile(id: String, duplicateId: String = UUID.randomUUID().toString()): TunnelConfiguration {
        val source = requireNotNull(profiles.firstOrNull { it.id == id }) { "Profile was deleted." }
        require(duplicateId.isNotBlank() && profiles.none { it.id == duplicateId }) { "Profile ID already exists." }
        val names = profiles.map { it.name }.toSet()
        val copyName = uniqueDuplicateProfileName(source.name, names)
        return copy(profiles = profiles + source.copy(id = duplicateId, name = copyName))
    }

    fun reorderProfiles(ids: List<String>): TunnelConfiguration {
        val currentIds = profiles.map { it.id }
        require(ids.size == currentIds.size && ids.toSet().size == ids.size && ids.toSet() == currentIds.toSet()) {
            "The profile list changed while it was being reordered."
        }
        if (ids == currentIds) return this
        val profilesById = profiles.associateBy { it.id }
        return copy(profiles = ids.map { profilesById.getValue(it) })
    }

    fun deleteProfiles(ids: Set<String>): TunnelConfiguration {
        require(ids.isNotEmpty()) { "Select at least one profile." }
        require(profiles.count { it.id in ids } == ids.size) { "One or more selected profiles were deleted." }
        return copy(profiles = profiles.filterNot { it.id in ids },
            clones = clones.filterNot { it.profileId in ids })
    }

    fun connectableCloneIds(): List<String> {
        val readyProfiles = profiles.filter { it.hasSshCredential }.map { it.id }.toSet()
        return clones.filter { it.profileId in readyProfiles }.map { it.id }
    }
}

private fun uniqueDuplicateProfileName(name: String, existing: Set<String>): String {
    var copyNumber = 1
    while (true) {
        val suffix = if (copyNumber == 1) " (copy)" else " (copy $copyNumber)"
        val candidate = name.take(64 - suffix.length).trimEnd() + suffix
        if (candidate !in existing) return candidate
        copyNumber++
    }
}

enum class VpnState { OFF, WAITING, VERIFYING, CONNECTED, RETRYING, STOPPING }

data class VpnStatus(
    val state: VpnState = VpnState.OFF,
    val detail: String? = null,
    val runningClones: Int = 0,
    val drainingClones: Int = 0,
    val retriesPaused: Boolean = false
) {
    val onlyDraining: Boolean get() = state == VpnState.CONNECTED && runningClones > 0 && runningClones == drainingClones
}

enum class LogLevel(val label: String) { INFO("Info"), WARNING("Warning"), ERROR("Error") }

data class LogEntry(val id: Long, val timeMillis: Long, val level: LogLevel, val message: String)
