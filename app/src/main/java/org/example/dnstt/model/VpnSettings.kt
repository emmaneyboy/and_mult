package org.example.dnstt.model

enum class TunnelMode(val label: String) {
    SINGLE("Single tunnel"), MULTIPLE("Multiple tunnels")
}

data class VpnSettings(
    val tunnelMode: TunnelMode = TunnelMode.MULTIPLE,
    val retryCount: Int = 3,
    val keepAliveEnabled: Boolean = true,
    val keepAliveIntervalSeconds: Int = 25,
    val keepAliveTimeoutSeconds: Int = 20,
    val keepAliveTarget: String = "",
    val sendBufferBytes: Int = DEFAULT_BUFFER_BYTES,
    val receiveBufferBytes: Int = DEFAULT_BUFFER_BYTES,
    val showDisconnectedNotification: Boolean = true
) {
    fun validated(): VpnSettings {
        require(retryCount in 0..MAX_RETRIES) { "Retry count must be between 0 and $MAX_RETRIES." }
        require(keepAliveIntervalSeconds in 5..900) { "Keep-alive interval must be between 5 and 900 seconds." }
        require(keepAliveTimeoutSeconds in 1..60) { "Keep-alive timeout must be between 1 and 60 seconds." }
        require(sendBufferBytes in MIN_BUFFER_BYTES..MAX_BUFFER_BYTES) {
            "Send buffer must be between $MIN_BUFFER_BYTES and $MAX_BUFFER_BYTES bytes."
        }
        require(receiveBufferBytes in MIN_BUFFER_BYTES..MAX_BUFFER_BYTES) {
            "Receive buffer must be between $MIN_BUFFER_BYTES and $MAX_BUFFER_BYTES bytes."
        }
        val target = keepAliveTarget.trim().takeIf { it.isNotEmpty() }
            ?.let { IpEndpoint.parse(it, defaultPort = 443, label = "keep-alive target").toString() }.orEmpty()
        return copy(keepAliveTarget = target)
    }

    companion object {
        const val DEFAULT_BUFFER_BYTES = 32 * 1024
        const val MIN_BUFFER_BYTES = 4 * 1024
        const val MAX_BUFFER_BYTES = 1024 * 1024
        const val MAX_RETRIES = 20
    }
}
