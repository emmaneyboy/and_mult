package org.example.dnstt.clones

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.example.dnstt.model.CloneInstance
import org.example.dnstt.model.CloneRuntime
import org.example.dnstt.model.PendingHostKey
import org.example.dnstt.model.ProfileStore
import org.example.dnstt.model.TunnelConfiguration
import org.example.dnstt.model.TunnelProfile
import org.example.dnstt.model.VpnStatus

// Shared by the activity and service in the application process. Runtime state
// is owned by the service, while configuration changes are persisted atomically.
class CloneManager(context: Context) {
    private val store = ProfileStore(context)
    private val edits = Mutex()
    private val current = MutableStateFlow<TunnelConfiguration?>(null)
    private val running = MutableStateFlow<Map<String, CloneRuntime>>(emptyMap())
    private val currentVpn = MutableStateFlow(VpnStatus())
    private val loadError = MutableStateFlow<String?>(null)

    val configuration = current.asStateFlow()
    val runtime = running.asStateFlow()
    val vpn = currentVpn.asStateFlow()
    val storageError = loadError.asStateFlow()

    private val loading = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
        try {
            current.value = withContext(Dispatchers.IO) { store.load() }
        } catch (_: Exception) {
            loadError.value = "Saved profiles could not be opened on this device."
        }
    }

    suspend fun awaitConfiguration(): TunnelConfiguration? {
        loading.join()
        return current.value
    }

    suspend fun saveProfile(draft: TunnelProfile, editing: Boolean) = update { config ->
        val profile = draft.validated()
        val previous = config.profiles.firstOrNull { it.id == profile.id }
        require(!editing || previous != null) { "This profile was deleted." }
        val saved = profile.copy(sshFingerprint = previous?.takeIf { it.identity == profile.identity }
            ?.sshFingerprint.orEmpty())
        config.copy(profiles = if (previous == null) config.profiles + saved else
            config.profiles.map { if (it.id == saved.id) saved else it })
    }

    suspend fun deleteProfile(id: String) = update { config ->
        config.copy(profiles = config.profiles.filterNot { it.id == id },
            clones = config.clones.filterNot { it.profileId == id })
    }

    suspend fun createClones(profileId: String, count: Int, sourceId: String? = null) = update { config ->
        require(count in 1..(MAX_CLONES - config.clones.size)) { "You can keep up to $MAX_CLONES clones." }
        val profile = requireNotNull(config.profiles.firstOrNull { it.id == profileId }) { "Profile was deleted." }
        val weight = if (sourceId == null) profile.weight else requireNotNull(
            config.clones.firstOrNull { it.id == sourceId && it.profileId == profileId }
        ) { "The source clone was deleted." }.weight
        val next = (config.clones.maxOfOrNull { it.ordinal } ?: 0) + 1
        val copies = List(count) { CloneInstance(profileId = profileId, ordinal = next + it, weight = weight) }
        config.copy(clones = config.clones + copies)
    }

    suspend fun deleteClone(id: String) = update { config ->
        config.copy(clones = config.clones.filterNot { it.id == id })
    }

    suspend fun setWeight(id: String, weight: Int) = update { config ->
        require(weight in 1..100) { "Weight must be between 1 and 100." }
        config.copy(clones = config.clones.map { if (it.id == id) it.copy(weight = weight) else it })
    }

    suspend fun trustHostKey(cloneId: String, key: PendingHostKey) = update { config ->
        val clone = requireNotNull(config.clones.firstOrNull { it.id == cloneId }) { "Clone was deleted." }
        require(runtime.value[cloneId]?.pendingHostKey == key) { "Start the clone to check its host key again." }
        val profiles = config.profiles.map { profile ->
            if (profile.id != clone.profileId) return@map profile
            require(profile.identity == key.identity) { "Profile changed. Start the clone to verify it again." }
            require(profile.sshFingerprint.isEmpty() || profile.sshFingerprint == key.fingerprint) {
                "The profile already trusts a different SSH host key."
            }
            profile.copy(sshFingerprint = key.fingerprint)
        }
        config.copy(profiles = profiles)
    }

    suspend fun forgetHostKey(id: String) = update { config ->
        config.copy(profiles = config.profiles.map { if (it.id == id) it.copy(sshFingerprint = "") else it })
    }

    internal fun setRuntime(id: String, status: CloneRuntime) {
        if (current.value?.clones?.any { it.id == id } == true) {
            running.value += id to status
        }
    }

    internal fun clearRuntime() { running.value = emptyMap() }

    internal fun setVpn(status: VpnStatus) { currentVpn.value = status }

    private suspend fun update(transform: (TunnelConfiguration) -> TunnelConfiguration) {
        edits.withLock {
            val previous = requireNotNull(awaitConfiguration()) { "Saved profiles could not be opened." }
            val next = transform(previous)
            if (next == previous) return
            // Finish committing and publishing together if the activity is recreated during a save.
            withContext(NonCancellable) {
                try {
                    withContext(Dispatchers.IO) { store.save(next) }
                } catch (_: Exception) {
                    throw IllegalStateException("Could not save changes on this device.")
                }
                current.value = next
                val liveIds = next.clones.map { it.id }.toSet()
                running.value = running.value.filterKeys { it in liveIds }
            }
        }
    }

    companion object { const val MAX_CLONES = 32 }
}
