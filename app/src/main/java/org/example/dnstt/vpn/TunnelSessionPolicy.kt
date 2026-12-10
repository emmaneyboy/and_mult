package org.example.dnstt.vpn

import org.example.dnstt.model.CloneRuntime
import org.example.dnstt.model.CloneState
import org.example.dnstt.model.TunnelMode
import org.example.dnstt.model.VpnState

internal fun selectedTunnelIds(mode: TunnelMode, candidates: List<String>, runtime: Map<String, CloneRuntime>): List<String> {
    if (mode == TunnelMode.MULTIPLE) return candidates.distinct()
    return listOfNotNull(candidates.firstOrNull { runtime[it]?.state == CloneState.RUNNING }
        ?: candidates.firstOrNull { runtime[it]?.state == CloneState.STARTING || runtime[it]?.state == CloneState.RECONNECTING }
        ?: candidates.firstOrNull { runtime[it]?.state == CloneState.NEEDS_TRUST }
        ?: candidates.firstOrNull())
}

internal fun sessionState(
    runningClones: Int,
    hasWorkers: Boolean,
    waitingForTrust: Boolean,
    routing: Boolean,
    retrying: Boolean
): VpnState = when {
    !hasWorkers -> if (waitingForTrust) VpnState.VERIFYING else VpnState.OFF
    routing && runningClones > 0 -> VpnState.CONNECTED
    runningClones == 0 && (routing || retrying) -> VpnState.RETRYING
    else -> VpnState.WAITING
}

private val retryableFailures = setOf("resolver", "dnstt", "ssh", "down", "keepalive")

internal fun retryDelayMillis(failure: String, retriesUsed: Int, retryLimit: Int): Long? {
    if (failure !in retryableFailures || retriesUsed >= retryLimit) return null
    return minOf(30_000L, 1_500L shl retriesUsed.coerceIn(0, 5))
}
