package org.example.dnstt.clones

import android.content.Context
import org.example.dnstt.model.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Clone lifecycle coordinator. Each clone is represented independently.
 * NativeProcessBackend is deliberately an adapter boundary: the repository
 * does not ship an unverified DNSTT/SSH binary or silently pretend to connect.
 */
class CloneManager(context: Context) {
    private val clones = ConcurrentHashMap<String, CloneInstance>()
    private val profiles = ConcurrentHashMap<String, TunnelProfile>()
    private val nextOrdinal = AtomicInteger(1)
    private val backend: CloneBackend = NativeProcessBackend(context.applicationContext)

    fun createClones(profile: TunnelProfile, count: Int): List<CloneInstance> {
        require(count in 1..32)
        profiles[profile.id] = profile
        return (1..count).map {
            val ordinal = nextOrdinal.getAndIncrement()
            val item = CloneInstance(profileId = profile.id, ordinal = ordinal,
                dnsttPort = 20000 + ordinal, socksPort = 21000 + ordinal,
                weight = profile.weight)
            clones[item.id] = item
            item
        }
    }

    fun snapshot(): List<CloneInstance> = clones.values.sortedBy { it.ordinal }

    fun start(id: String) {
        val c = requireNotNull(clones[id])
        val p = requireNotNull(profiles[c.profileId])
        clones[id] = c.copy(state = CloneState.STARTING)
        try {
            backend.start(c, p)
            clones[id] = c.copy(state = CloneState.RUNNING)
        } catch (e: Exception) {
            clones[id] = c.copy(state = CloneState.FAILED)
        }
    }

    fun stop(id: String) {
        val c = requireNotNull(clones[id])
        clones[id] = c.copy(state = CloneState.STOPPING)
        backend.stop(c)
        clones[id] = c.copy(state = CloneState.STOPPED)
    }

    fun restart(id: String) { stop(id); start(id) }

    fun delete(id: String) {
        clones[id]?.let { backend.stop(it) }
        clones.remove(id)
    }
}

interface CloneBackend {
    fun start(clone: CloneInstance, profile: TunnelProfile)
    fun stop(clone: CloneInstance)
}

class NativeProcessBackend(private val context: Context) : CloneBackend {
    override fun start(clone: CloneInstance, profile: TunnelProfile) {
        // Integration TODO: launch a verified Android DNSTT client, then SSH
        // dynamic forwarding bound to 127.0.0.1:clone.socksPort.
        // Fail closed rather than mark an unimplemented tunnel as connected.
        throw UnsupportedOperationException(
            "Native DNSTT and SSH adapters are not configured. See native/README.md"
        )
    }
    override fun stop(clone: CloneInstance) {
        // TODO: terminate only this clone's owned process group.
    }
}
