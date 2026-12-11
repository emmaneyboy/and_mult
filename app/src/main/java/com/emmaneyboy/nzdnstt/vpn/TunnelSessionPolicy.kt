package com.emmaneyboy.nzdnstt.vpn

import com.emmaneyboy.nzdnstt.model.CloneRuntime
import com.emmaneyboy.nzdnstt.model.CloneState
import com.emmaneyboy.nzdnstt.model.TunnelMode
import com.emmaneyboy.nzdnstt.model.VpnState

internal fun selectedTunnelIds(mode: TunnelMode, candidates: List<String>, runtime: Map<String, CloneRuntime>): List<String> {
    if (mode == TunnelMode.MULTIPLE) return candidates.distinct()
    return listOfNotNull(candidates.firstOrNull { runtime[it]?.let { clone -> clone.state == CloneState.RUNNING && !clone.draining } == true }
        ?: candidates.firstOrNull { runtime[it]?.state == CloneState.RUNNING }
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

internal const val DRAIN_GRACE_MS = 120_000L

internal enum class DrainEnd(val detail: String) {
    COMPLETE("Drain complete. The clone stopped."),
    DISCONNECTED("The tunnel disconnected while draining."),
    TIMED_OUT("The drain timed out. Remaining connections were closed.")
}

internal fun drainEnd(elapsedMillis: Long, stats: NativeCloneStatus?): DrainEnd? = when {
    stats == null || stats.endReason != null -> DrainEnd.DISCONNECTED
    stats.drained -> DrainEnd.COMPLETE
    elapsedMillis >= DRAIN_GRACE_MS -> DrainEnd.TIMED_OUT
    else -> null
}

private const val INITIAL_RETRY_DELAY_MS = 1_500L
private const val MAX_RETRY_DELAY_MS = 30_000L
private const val MAX_RETRY_BACKOFF_SHIFT = 5

internal fun retryDelayMillis(failure: String, retriesUsed: Int, retryLimit: Int): Long? {
    if (!NativeFailure.fromCode(failure).retryable || retriesUsed >= retryLimit) return null
    return minOf(MAX_RETRY_DELAY_MS, INITIAL_RETRY_DELAY_MS shl retriesUsed.coerceIn(0, MAX_RETRY_BACKOFF_SHIFT))
}
