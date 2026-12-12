package com.emmaneyboy.nzdnstt.model

enum class TunnelMode(val label: String) {
    SINGLE("Single tunnel"), MULTIPLE("Multiple tunnels")
}

enum class SplitTunnelMode(val label: String) {
    OFF("Off"), INCLUDE("Include selected apps"), EXCLUDE("Exclude selected apps")
}

data class SplitTunnelSettings(
    val mode: SplitTunnelMode = SplitTunnelMode.OFF,
    val includePackages: Set<String> = emptySet(),
    val excludePackages: Set<String> = emptySet()
)

enum class SshCipher(val label: String, internal val algorithm: String) {
    AUTOMATIC("Automatic", ""),
    CHACHA20_POLY1305("ChaCha20-Poly1305", "chacha20-poly1305@openssh.com"),
    AES_256_GCM("AES-256-GCM", "aes256-gcm@openssh.com"),
    AES_128_GCM("AES-128-GCM", "aes128-gcm@openssh.com"),
    AES_256_CTR("AES-256-CTR", "aes256-ctr"),
    AES_192_CTR("AES-192-CTR", "aes192-ctr"),
    AES_128_CTR("AES-128-CTR", "aes128-ctr")
}

data class VpnSettings(
    val tunnelMode: TunnelMode = TunnelMode.MULTIPLE,
    val retryCount: Int = 3,
    val keepAliveEnabled: Boolean = true,
    val keepAliveIntervalSeconds: Int = BATTERY_FRIENDLY_KEEP_ALIVE_INTERVAL,
    val keepAliveTimeoutSeconds: Int = DEFAULT_KEEP_ALIVE_TIMEOUT,
    val keepAliveTarget: String = "",
    val sendBufferBytes: Int = DEFAULT_BUFFER_BYTES,
    val receiveBufferBytes: Int = DEFAULT_BUFFER_BYTES,
    val showDisconnectedNotification: Boolean = true,
    val dns1: String = DEFAULT_DNS,
    val dns2: String = "",
    val sshCompression: Boolean = false,
    val sshCipher: SshCipher = SshCipher.AUTOMATIC,
    val maxFlowsPerClone: Int = MAX_FLOWS_PER_CLONE,
    val splitTunnel: SplitTunnelSettings = SplitTunnelSettings()
) {
    fun validated(): VpnSettings {
        require(splitTunnel.mode != SplitTunnelMode.INCLUDE || splitTunnel.includePackages.isNotEmpty()) {
            "Select at least one app to include in the VPN, or turn split tunneling off."
        }
        require(retryCount in 0..MAX_RETRIES) { "Retry count must be between 0 and $MAX_RETRIES." }
        require(maxFlowsPerClone in 1..MAX_FLOWS_PER_CLONE) {
            "Flows per clone must be between 1 and $MAX_FLOWS_PER_CLONE."
        }
        require(keepAliveIntervalSeconds in MIN_KEEP_ALIVE_INTERVAL..MAX_KEEP_ALIVE_INTERVAL) {
            "Keep-alive interval must be between $MIN_KEEP_ALIVE_INTERVAL and $MAX_KEEP_ALIVE_INTERVAL seconds."
        }
        require(keepAliveTimeoutSeconds in MIN_KEEP_ALIVE_TIMEOUT..MAX_KEEP_ALIVE_TIMEOUT) {
            "Keep-alive timeout must be between $MIN_KEEP_ALIVE_TIMEOUT and $MAX_KEEP_ALIVE_TIMEOUT seconds."
        }
        require(sendBufferBytes in MIN_BUFFER_BYTES..MAX_BUFFER_BYTES) {
            "Send buffer must be between $MIN_BUFFER_BYTES and $MAX_BUFFER_BYTES bytes."
        }
        require(receiveBufferBytes in MIN_BUFFER_BYTES..MAX_BUFFER_BYTES) {
            "Receive buffer must be between $MIN_BUFFER_BYTES and $MAX_BUFFER_BYTES bytes."
        }
        val target = keepAliveTarget.trim().takeIf { it.isNotEmpty() }
            ?.let { IpEndpoint.parse(it, defaultPort = 443, label = "keep-alive target").toString() }.orEmpty()
        val primaryDns = IpEndpoint.parse(dns1, defaultPort = 53, label = "DNS 1 server").toString()
        val secondaryDns = dns2.trim().takeIf { it.isNotEmpty() }
            ?.let { IpEndpoint.parse(it, defaultPort = 53, label = "DNS 2 server").toString() }.orEmpty()
        return copy(keepAliveTarget = target, dns1 = primaryDns, dns2 = secondaryDns)
    }

    companion object {
        const val DEFAULT_DNS = "1.1.1.1:53"
        const val BATTERY_FRIENDLY_KEEP_ALIVE_INTERVAL = 120
        const val DEFAULT_KEEP_ALIVE_INTERVAL = BATTERY_FRIENDLY_KEEP_ALIVE_INTERVAL
        const val DEFAULT_KEEP_ALIVE_TIMEOUT = 20
        const val MIN_KEEP_ALIVE_INTERVAL = 5
        const val MAX_KEEP_ALIVE_INTERVAL = 900
        const val MIN_KEEP_ALIVE_TIMEOUT = 1
        const val MAX_KEEP_ALIVE_TIMEOUT = 60
        const val DEFAULT_BUFFER_BYTES = 32 * 1024
        const val MIN_BUFFER_BYTES = 4 * 1024
        const val MAX_BUFFER_BYTES = 1024 * 1024
        const val MAX_RETRIES = 20
        const val MAX_FLOWS_PER_CLONE = 192
    }
}
