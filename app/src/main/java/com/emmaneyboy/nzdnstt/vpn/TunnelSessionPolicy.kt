package com.emmaneyboy.nzdnstt.vpn

import com.emmaneyboy.nzdnstt.model.CloneRuntime
import com.emmaneyboy.nzdnstt.model.CloneState
import com.emmaneyboy.nzdnstt.model.TunnelMode
import com.emmaneyboy.nzdnstt.model.VpnState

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

internal fun retryDelayMillis(failure: String, retriesUsed: Int, retryLimit: Int): Long? {
    if (!NativeFailure.fromCode(failure).retryable || retriesUsed >= retryLimit) return null
    return minOf(30_000L, 1_500L shl retriesUsed.coerceIn(0, 5))
}
