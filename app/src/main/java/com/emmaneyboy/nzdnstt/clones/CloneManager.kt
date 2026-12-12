package com.emmaneyboy.nzdnstt.clones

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
import com.emmaneyboy.nzdnstt.model.CloneInstance
import com.emmaneyboy.nzdnstt.model.CloneRuntime
import com.emmaneyboy.nzdnstt.model.CloneState
import com.emmaneyboy.nzdnstt.model.LoadBalancing
import com.emmaneyboy.nzdnstt.model.LogEntry
import com.emmaneyboy.nzdnstt.model.LogLevel
import com.emmaneyboy.nzdnstt.model.PendingHostKey
import com.emmaneyboy.nzdnstt.model.ProfileStore
import com.emmaneyboy.nzdnstt.model.ResolverAssignment
import com.emmaneyboy.nzdnstt.model.TrafficMeter
import com.emmaneyboy.nzdnstt.model.TunnelConfiguration
import com.emmaneyboy.nzdnstt.model.TunnelProfile
import com.emmaneyboy.nzdnstt.model.VpnSettings
import com.emmaneyboy.nzdnstt.model.VpnState
import com.emmaneyboy.nzdnstt.model.VpnStatus

// Shared by the activity and service in the application process. Runtime state
// is owned by the service, while configuration changes are persisted atomically.
class CloneManager(context: Context) {
    private val store = ProfileStore(context)
    private val edits = Mutex()
    private val current = MutableStateFlow<TunnelConfiguration?>(null)
    private val running = MutableStateFlow<Map<String, CloneRuntime>>(emptyMap())
    private val currentVpn = MutableStateFlow(VpnStatus())
    private val loadError = MutableStateFlow<String?>(null)
    private val recentLogs = MutableStateFlow<List<LogEntry>>(emptyList())
    private var lastLogId = 0L
    private var lastSelection = emptyList<String>()
    internal val traffic = TrafficMeter(context)

    val configuration = current.asStateFlow()
    val runtime = running.asStateFlow()
    val vpn = currentVpn.asStateFlow()
    val storageError = loadError.asStateFlow()
    val logs = recentLogs.asStateFlow()

    private val loading = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
        try {
            val (config, savedTraffic) = withContext(Dispatchers.IO) { store.load() to traffic.readSaved() }
            traffic.restore(savedTraffic)
            current.value = config
        } catch (_: Exception) {
            loadError.value = "Saved profiles could not be opened on this device."
        }
    }

    suspend fun awaitConfiguration(): TunnelConfiguration? {
        loading.join()
        return current.value
    }

    internal fun rememberSelection(ids: List<String>) { lastSelection = ids }

    internal fun reconnectSelection(): List<String> {
        val candidates = current.value?.connectableCloneIds().orEmpty()
        return lastSelection.filter { it in candidates }.ifEmpty { candidates }
    }

    suspend fun saveProfile(draft: TunnelProfile, editing: Boolean) = update("Saved profile.") { config ->
        val previous = config.profiles.firstOrNull { it.id == draft.id }
        require(!editing || previous != null) { "This profile was deleted." }
        val profile = draft.validated(requireCredentials = previous?.hasSshCredential != false)
        val saved = profile.copy(sshFingerprint = previous?.takeIf { it.identity == profile.identity }
            ?.sshFingerprint.orEmpty())
        val profiles = if (previous == null) config.profiles + saved else
            config.profiles.map { if (it.id == saved.id) saved else it }
        val resolversChanged = previous != null && (previous.dnsttResolvers != saved.dnsttResolvers ||
            previous.resolverAssignment != saved.resolverAssignment)
        val clones = if (resolversChanged) assignExistingClones(config.clones, saved) else config.clones
        config.copy(profiles = profiles, clones = clones)
    }

    internal suspend fun importProfiles(profiles: List<TunnelProfile>) = update("Imported profiles (${profiles.size}).") { config ->
        config.copy(profiles = config.profiles + profiles)
    }

    suspend fun deleteProfile(id: String) = update("Deleted profile and its clones.") { config ->
        config.deleteProfiles(setOf(id))
    }

    suspend fun duplicateProfile(id: String) = update("Duplicated profile.") { config ->
        config.duplicateProfile(id)
    }

    suspend fun moveProfile(id: String, direction: Int) = update("Reordered profiles.") { config ->
        config.moveProfile(id, direction)
    }

    suspend fun deleteProfiles(ids: Set<String>) = update("Deleted profiles (${ids.size}) and their clones.") { config ->
        config.deleteProfiles(ids)
    }

    suspend fun createClones(profileId: String, count: Int, sourceId: String? = null) = update("Added clones ($count).") { config ->
        require(count in 1..(MAX_CLONES - config.clones.size)) { "You can keep up to $MAX_CLONES clones." }
        val profile = requireNotNull(config.profiles.firstOrNull { it.id == profileId }) { "Profile was deleted." }
        val weight = if (sourceId == null) profile.weight else requireNotNull(
            config.clones.firstOrNull { it.id == sourceId && it.profileId == profileId }
        ) { "The source clone was deleted." }.weight
        val next = (config.clones.maxOfOrNull { it.ordinal } ?: 0) + 1
        val resolvers = assignResolvers(profile, count, config.clones.filter { it.profileId == profileId })
        val copies = resolvers.mapIndexed { index, resolver ->
            CloneInstance(profileId = profileId, ordinal = next + index, weight = weight, resolver = resolver)
        }
        config.copy(clones = config.clones + copies)
    }

    suspend fun assignProfileResolvers(profileId: String) = update("Reassigned UDP resolvers.") { config ->
        val profile = requireNotNull(config.profiles.firstOrNull { it.id == profileId }) { "Profile was deleted." }
        config.copy(clones = assignExistingClones(config.clones, profile))
    }

    suspend fun deleteClones(ids: Set<String>) = update("Deleted clones (${ids.size}).") { config ->
        config.copy(clones = config.clones.filterNot { it.id in ids })
    }

    suspend fun clearProfileClones(profileId: String) = update("Cleared a profile's clones.") { config ->
        config.copy(clones = config.clones.filterNot { it.profileId == profileId })
    }

    suspend fun setWeight(id: String, weight: Int) = update("Updated clone weight.") { config ->
        require(weight in 1..100) { "Weight must be between 1 and 100." }
        config.copy(clones = config.clones.map { if (it.id == id) it.copy(weight = weight) else it })
    }

    suspend fun trustHostKey(cloneId: String, key: PendingHostKey) = update("Trusted the SSH host key for a profile.") { config ->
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

    suspend fun forgetHostKey(id: String) = update("Cleared the saved SSH host key for a profile.") { config ->
        config.copy(profiles = config.profiles.map { if (it.id == id) it.copy(sshFingerprint = "") else it })
    }

    suspend fun setLoadBalancing(mode: LoadBalancing) = update("Load balancing: ${mode.label}.") {
        it.copy(loadBalancing = mode)
    }

    suspend fun setLogging(enabled: Boolean) = update { it.copy(loggingEnabled = enabled) }

    suspend fun saveSettings(settings: VpnSettings) = update("Updated VPN settings.") {
        it.copy(settings = settings.validated())
    }

    fun clearLogs() { recentLogs.value = emptyList() }

    internal fun setRuntime(id: String, status: CloneRuntime) {
        val clone = current.value?.clones?.firstOrNull { it.id == id } ?: return
        val previous = running.value[id] ?: CloneRuntime()
        if (status == previous) return
        running.value += id to status
        if (status.state == previous.state && status.detail == previous.detail) {
            if (status.draining != previous.draining) {
                val action = if (status.draining) "Finishing existing connections." else "Accepting new connections again."
                log("Clone ${clone.ordinal} · $action")
            }
            if (status.state == CloneState.RUNNING && previous.lastKeepAliveMillis == null && status.lastKeepAliveMillis != null) {
                log("Clone ${clone.ordinal} · Keep alive check passed.")
            }
            return
        }
        val message = status.detail ?: when (status.state) {
            CloneState.STARTING -> "Connecting to DNSTT and SSH."
            CloneState.NEEDS_TRUST -> "Waiting for SSH host key verification."
            CloneState.RUNNING -> "Connected and ready for traffic."
            CloneState.RECONNECTING -> "Reconnecting."
            CloneState.STOPPED -> "Stopped."
            CloneState.FAILED -> "Connection failed."
        }
        val level = when (status.state) {
            CloneState.FAILED -> LogLevel.ERROR
            CloneState.NEEDS_TRUST, CloneState.RECONNECTING -> LogLevel.WARNING
            else -> LogLevel.INFO
        }
        log("Clone ${clone.ordinal} · $message", level)
    }

    internal fun setVpn(status: VpnStatus) {
        val previous = currentVpn.value
        if (previous == status) return
        currentVpn.value = status
        if (previous.state == status.state && previous.detail == status.detail && previous.retriesPaused == status.retriesPaused) return
        val message = status.detail ?: when (status.state) {
            VpnState.OFF -> "VPN disconnected."
            VpnState.WAITING -> "Preparing VPN and waiting for an authenticated clone."
            VpnState.VERIFYING -> "Waiting for SSH host key verification."
            VpnState.CONNECTED -> "VPN routing is active."
            VpnState.RETRYING -> if (status.retriesPaused) "Waiting for Android to allow network access." else "No tunnel is connected. Reconnecting."
            VpnState.STOPPING -> "Disconnecting VPN."
        }
        val level = when {
            status.detail != null -> LogLevel.ERROR
            status.state == VpnState.RETRYING || status.state == VpnState.VERIFYING -> LogLevel.WARNING
            else -> LogLevel.INFO
        }
        log(message, level)
    }

    private fun log(message: String, level: LogLevel = LogLevel.INFO) {
        if (current.value?.loggingEnabled != true) return
        recentLogs.value = recentLogs.value.takeLast(MAX_LOGS - 1) +
            LogEntry(++lastLogId, System.currentTimeMillis(), level, message)
    }

    private suspend fun update(message: String? = null, transform: (TunnelConfiguration) -> TunnelConfiguration) {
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
                if (message != null) log(message)
            }
        }
    }

    private fun assignExistingClones(clones: List<CloneInstance>, profile: TunnelProfile): List<CloneInstance> {
        val assigned = assignResolvers(profile, clones.count { it.profileId == profile.id }).iterator()
        return clones.map { if (it.profileId == profile.id) it.copy(resolver = assigned.next()) else it }
    }

    private fun assignResolvers(profile: TunnelProfile, count: Int, existing: List<CloneInstance> = emptyList()): List<String> {
        val pool = profile.dnsttResolvers
        if (profile.resolverAssignment == ResolverAssignment.RANDOM) return List(count) { pool.random() }
        val usage = existing.groupingBy { it.resolver }.eachCount().toMutableMap()
        return List(count) {
            val resolver = pool.minBy { usage[it] ?: 0 }
            usage[resolver] = (usage[resolver] ?: 0) + 1
            resolver
        }
    }

    companion object {
        const val MAX_CLONES = 32
        private const val MAX_LOGS = 250
    }
}
