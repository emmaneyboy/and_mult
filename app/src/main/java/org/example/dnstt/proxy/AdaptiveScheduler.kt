package org.example.dnstt.proxy

import org.example.dnstt.model.CloneInstance
import org.example.dnstt.model.CloneState
import kotlin.math.max

/**
 * Connection-level adaptive selection. Existing TCP streams are never migrated:
 * selection occurs only when a new SOCKS CONNECT request arrives.
 */
class AdaptiveScheduler {
    fun choose(candidates: List<CloneInstance>): CloneInstance? =
        candidates.asSequence()
            .filter { it.state == CloneState.RUNNING && it.failureRate < 0.5 }
            .maxByOrNull { score(it) }

    private fun score(c: CloneInstance): Double {
        val latency = (c.latencyMs ?: 500L).coerceAtLeast(1L).toDouble()
        val load = 1.0 + max(0, c.activeConnections)
        val reliability = (1.0 - c.failureRate).coerceIn(0.01, 1.0)
        return c.weight.coerceAtLeast(1) * reliability / (latency * load)
    }
}
