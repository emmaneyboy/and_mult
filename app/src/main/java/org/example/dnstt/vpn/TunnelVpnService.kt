package org.example.dnstt.vpn

import android.content.Intent
import android.net.VpnService
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.example.dnstt.TunnelApplication
import org.example.dnstt.model.CloneRuntime
import org.example.dnstt.model.CloneState
import org.example.dnstt.model.PendingHostKey
import org.example.dnstt.model.TunnelConfiguration
import org.example.dnstt.model.TunnelMode
import org.example.dnstt.model.VpnSettings
import org.example.dnstt.model.VpnState
import org.example.dnstt.model.VpnStatus

class TunnelVpnService : VpnService() {
    private class CloneWorker {
        lateinit var job: Job
        var handle: Long? = null
    }

    private val manager get() = (application as TunnelApplication).clones
    private val notifications by lazy { VpnNotifications(this) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val workers = mutableMapOf<String, CloneWorker>()
    // Includes failed and verification-pending clones until explicitly stopped or deleted.
    private val sessionClones = linkedSetOf<String>()
    private var proxyPassword: String? = null
    private var secondaryDns = false
    private var bridge: TunnelBridge? = null
    private var closingBridge: Job? = null
    private var bridgeReady = false
    private var foreground = false
    private var stopping = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            if (!foreground) stopSelf()
            return START_NOT_STICKY
        }
        when (intent.action) {
            ACTION_STOP -> stopVpn()
            ACTION_STOP_CLONE -> if (foreground && !stopping) {
                val previous = sessionClones.toList()
                for (id in intent.getStringArrayListExtra(EXTRA_CLONES).orEmpty()) {
                    if (sessionClones.remove(id)) stopClone(id)
                }
                if (previous.isNotEmpty()) updateVpn(sessionClones.toList().ifEmpty { previous })
            }
            ACTION_START, ACTION_RESTART -> if (!stopping) {
                val ids = intent.getStringArrayListExtra(EXTRA_CLONES).orEmpty()
                if (prepareVpn(ids)) requestClones(ids, restart = intent.action == ACTION_RESTART)
            }
            ACTION_RESTART_SESSION -> if (foreground && !stopping && sessionClones.isNotEmpty()) {
                requestClones(sessionClones.toList(), restart = true)
            }
            ACTION_REFRESH_NOTIFICATION -> if (foreground && !stopping) notifications.show(manager.vpn.value)
        }
        if (!foreground) stopSelf()
        return START_NOT_STICKY
    }

    private fun prepareVpn(reconnectIds: List<String>): Boolean {
        if (foreground) return true
        val status = VpnStatus(VpnState.WAITING)
        notifications.createChannel()
        startForeground(VpnNotifications.ID, notifications.build(status))
        foreground = true
        manager.setVpn(status)

        if (VpnService.prepare(this) != null) {
            stopVpn("Android VPN permission is required.", reconnectIds)
            return false
        }
        return true
    }

    private fun startProxy(settings: VpnSettings, reconnectIds: List<String>): Boolean {
        if (proxyPassword != null) return true
        val password = try { NativeCore.startProxy(settings.dns1, settings.dns2) } catch (_: LinkageError) {
            stopVpn("The native DNSTT library could not be loaded.", reconnectIds)
            return false
        }
        if (password == null) {
            stopVpn("Could not listen on 127.0.0.1:10808. Check whether another app is using that port.", reconnectIds)
            return false
        }
        proxyPassword = password
        secondaryDns = settings.dns2.isNotEmpty()
        scope.launch { manager.configuration.collect { if (it != null) applyConfiguration(it) } }
        scope.launch {
            while (!stopping) {
                delay(1000)
                if (stopping) break
                manager.traffic.sample()
                if (!NativeCore.proxyRunning() || (bridgeReady && bridge?.running != true)) {
                    stopVpn("The VPN data path stopped unexpectedly. Restart to try again.")
                }
            }
        }
        return true
    }

    private fun requestClones(ids: List<String>, restart: Boolean) {
        scope.launch {
            if (manager.awaitConfiguration() == null) {
                stopVpn("Saved profiles could not be opened.")
                return@launch
            }
            if (stopping) return@launch
            val config = manager.configuration.value ?: return@launch
            val existing = config.clones.map { it.id }.toSet()
            val chosen = selectedTunnelIds(config.settings.tunnelMode, ids.filter { it in existing }, manager.runtime.value)
            if (chosen.isEmpty()) {
                if (sessionClones.isEmpty()) stopVpn("Create a clone before connecting.")
                return@launch
            }
            if (!startProxy(config.settings, chosen)) return@launch
            if (config.settings.tunnelMode == TunnelMode.SINGLE) retainClones(chosen)
            sessionClones.addAll(chosen)
            startClones(chosen, restart)
        }
    }

    private fun retainClones(ids: List<String>) {
        val removed = sessionClones.filterNot { it in ids }
        sessionClones.removeAll(removed.toSet())
        removed.forEach(::stopClone)
    }

    private fun applyConfiguration(config: TunnelConfiguration) {
        if (stopping) return
        NativeCore.setLoadBalancing(config.loadBalancing.nativeValue)
        val hadSelection = sessionClones.isNotEmpty()
        val byId = config.clones.associateBy { it.id }
        val remaining = sessionClones.filter { it in byId }
        retainClones(selectedTunnelIds(config.settings.tunnelMode, remaining, manager.runtime.value))
        val profiles = config.profiles.associateBy { it.id }
        val verified = sessionClones.filter { id ->
            val clone = byId.getValue(id)
            workers[id]?.handle?.let { NativeCore.setWeight(it, clone.weight) }
            val pending = manager.runtime.value[id]?.pendingHostKey ?: return@filter false
            val profile = profiles[clone.profileId] ?: return@filter false
            if (profile.identity != pending.identity) {
                manager.setRuntime(id, CloneRuntime(CloneState.FAILED, detail = "Profile changed. Start the clone to verify the new SSH server."))
                return@filter false
            }
            profile.sshFingerprint == pending.fingerprint
        }
        if (verified.isNotEmpty()) startClones(verified, restart = true)
        else if (hadSelection) updateVpn()
    }

    private fun startClones(ids: List<String>, restart: Boolean) {
        val starters = ids.mapNotNull { id ->
            if (!restart && (id in workers || manager.runtime.value[id]?.state == CloneState.NEEDS_TRUST)) return@mapNotNull null
            stopClone(id)
            val worker = CloneWorker()
            workers[id] = worker
            worker.job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    supervise(id, worker)
                } finally {
                    release(worker)
                    if (workers[id] === worker) {
                        workers.remove(id)
                        updateVpn()
                    }
                }
            }
            worker.job
        }
        // Register the whole batch before starting any worker: one early failure
        // must not disconnect the VPN while its peers are still about to start.
        starters.forEach { it.start() }
        updateVpn()
    }

    private suspend fun supervise(id: String, worker: CloneWorker) {
        var retriesUsed = 0
        var lastFailure = "down"
        while (!stopping) {
            val config = manager.configuration.value ?: return
            val clone = config.clones.firstOrNull { it.id == id } ?: return
            val profile = config.profiles.firstOrNull { it.id == clone.profileId } ?: return
            val settings = config.settings
            if (profile.sshPassword.isEmpty()) {
                manager.setRuntime(id, CloneRuntime(CloneState.FAILED, detail = "Add the SSH password in Profiles to connect."))
                return
            }
            if (retriesUsed > settings.retryCount) {
                manager.setRuntime(id, CloneRuntime(CloneState.FAILED,
                    detail = "${failureDetail(lastFailure)} Retry limit reached.", resolver = clone.resolver))
                return
            }
            val handle = NativeCore.addClone(clone.weight)
            worker.handle = handle
            val connecting = if (retriesUsed == 0) CloneRuntime(CloneState.STARTING) else manager.runtime.value[id]
                ?: CloneRuntime(CloneState.RECONNECTING)
            publish(id, connecting.copy(resolver = clone.resolver))
            var status = try {
                withContext(Dispatchers.IO) { NativeCore.connect(handle, profile, clone.resolver, settings, this@TunnelVpnService) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "resolver"
            }

            if (status == "ok") {
                val connectedAt = SystemClock.elapsedRealtime()
                status = "down"
                while (!stopping) {
                    val stats = NativeCore.status(handle) ?: break
                    if (stats.endReason != null) {
                        status = stats.endReason
                        break
                    }
                    publish(id, CloneRuntime(CloneState.RUNNING, latencyMs = stats.latencyMs,
                        activeConnections = stats.activeConnections, failurePermille = stats.failurePermille,
                        resolver = clone.resolver, keepAliveEnabled = settings.keepAliveEnabled,
                        lastKeepAliveMillis = stats.lastKeepAliveMillis))
                    if (SystemClock.elapsedRealtime() - connectedAt >= 60_000 &&
                        (!settings.keepAliveEnabled || stats.lastKeepAliveMillis != null)) retriesUsed = 0
                    delay(1000)
                }
            }
            release(worker)
            if (status.startsWith("trust:SHA256:")) {
                val key = PendingHostKey(status.removePrefix("trust:"), profile.identity)
                val latest = manager.configuration.value?.profiles?.firstOrNull { it.id == profile.id }
                if (latest != null && latest.identity == key.identity && latest.sshFingerprint == key.fingerprint) continue
                manager.setRuntime(id, CloneRuntime(CloneState.NEEDS_TRUST, pendingHostKey = key, resolver = clone.resolver))
                return
            }
            val message = failureDetail(status)
            val limit = manager.configuration.value?.settings?.retryCount ?: settings.retryCount
            val wait = retryDelayMillis(status, retriesUsed, limit)
            if (wait == null) {
                val detail = if (retriesUsed > 0 && retriesUsed >= limit) "$message Retry limit reached." else message
                manager.setRuntime(id, CloneRuntime(CloneState.FAILED, detail = detail, resolver = clone.resolver))
                return
            }
            lastFailure = status
            retriesUsed++
            publish(id, CloneRuntime(CloneState.RECONNECTING, detail = "$message Retrying ($retriesUsed/$limit).", resolver = clone.resolver))
            withTimeoutOrNull(wait) {
                manager.configuration.first { (it?.settings?.retryCount ?: 0) < retriesUsed }
            }
        }
    }

    private fun failureDetail(status: String) = when (status) {
        "resolver" -> "Could not open the UDP resolver on the current network."
        "config" -> "The DNSTT domain or public key is invalid."
        "settings" -> "The VPN connection settings are invalid."
        "buffers" -> "Could not configure the UDP socket buffers."
        "dnstt" -> "DNSTT handshake failed. Check the UDP resolver, domain and DNSTT public key."
        "algorithms" -> "No compatible SSH algorithm. If you selected a cipher, try Automatic in Settings."
        "ssh" -> "SSH handshake failed. Check that the DNSTT server forwards to SSH."
        "auth" -> "SSH rejected password login. Check the username, password and server settings."
        "forward" -> "SSH could not reach a configured VPN DNS server. Check the DNS settings and TCP forwarding on the SSH server."
        "changed" -> "SSH host key changed. Verify it with your provider before resetting trust in the profile."
        "keepalive" -> "The keep-alive check failed. Check the tunnel and any configured forwarding target."
        else -> "The SSH tunnel disconnected."
    }

    private fun release(worker: CloneWorker) {
        worker.handle?.let(NativeCore::removeClone)
        worker.handle = null
    }

    private fun stopClone(id: String) {
        workers.remove(id)?.let { worker ->
            release(worker)
            worker.job.cancel()
        }
        manager.setRuntime(id, CloneRuntime())
    }

    private fun clearSessionClones() {
        val ids = sessionClones.toList()
        sessionClones.clear()
        for (id in ids) {
            if (id in workers || manager.runtime.value[id]?.state != CloneState.FAILED) stopClone(id)
        }
    }

    private fun publish(id: String, clone: CloneRuntime) {
        manager.setRuntime(id, clone)
        updateVpn()
    }

    private fun updateVpn(reconnectIds: List<String> = sessionClones.toList()) {
        if (!foreground || stopping) return
        val states = sessionClones.mapNotNull { manager.runtime.value[it]?.state }
        val running = states.count { it == CloneState.RUNNING }
        val state = sessionState(running, workers.isNotEmpty(), CloneState.NEEDS_TRUST in states,
            bridgeReady, CloneState.RECONNECTING in states)
        if (state == VpnState.OFF) {
            val message = if (CloneState.FAILED in states) "No active tunnels remain. See Clones or Logs for details." else null
            stopVpn(message, reconnectIds)
            return
        }
        if (state == VpnState.VERIFYING) closeBridge()
        if (running > 0 && bridge == null && workers.isNotEmpty()) openBridge()
        if (!stopping) show(VpnStatus(state, runningClones = running))
    }

    private fun openBridge() {
        val password = proxyPassword ?: return
        val opened = try {
            TunnelBridge.start(this, password, notifications.openApp(), secondaryDns)
        } catch (_: LinkageError) {
            stopVpn("The native TUN bridge could not be loaded.")
            return
        } catch (_: Exception) {
            stopVpn("Could not start Android VPN routing. Check VPN permission and try again.")
            return
        }
        bridge = opened
        scope.launch {
            delay(300)
            if (stopping || bridge !== opened || closingBridge != null) return@launch
            if (!opened.running) {
                stopVpn("The native TUN worker did not start.")
                return@launch
            }
            manager.traffic.beginSession { opened.takeIf { it.running }?.traffic() }
            bridgeReady = true
            manager.traffic.sample()
            updateVpn()
        }
    }

    private fun closeBridge(): Job? {
        closingBridge?.let { return it }
        val closing = bridge ?: return null
        manager.traffic.endSession()
        bridgeReady = false
        val job = scope.launch(start = CoroutineStart.LAZY) {
            withContext(Dispatchers.IO) { runCatching { closing.close() } }
            bridge = null
            closingBridge = null
            if (!stopping) updateVpn()
        }
        closingBridge = job
        job.start()
        return job
    }

    private fun stopVpn(message: String? = null, reconnectIds: List<String> = sessionClones.toList()) {
        if (!foreground || stopping) return
        stopping = true
        show(VpnStatus(VpnState.STOPPING))
        clearSessionClones()
        val closing = closeBridge()
        scope.launch {
            closing?.join()
            releaseProxy()
            val disconnected = VpnStatus(detail = message)
            manager.setVpn(disconnected)
            stopForeground(STOP_FOREGROUND_REMOVE)
            foreground = false
            stopSelf()
            showDisconnected(disconnected, reconnectIds)
        }
    }

    private fun showDisconnected(status: VpnStatus, reconnectIds: List<String>) {
        val config = manager.configuration.value ?: return
        if (!config.settings.showDisconnectedNotification) return
        val saved = config.clones.map { it.id }.toSet()
        notifications.show(status, reconnectIds.filter { it in saved })
    }

    private fun releaseProxy() {
        if (proxyPassword != null) NativeCore.stopProxy()
        proxyPassword = null
    }

    override fun onRevoke() {
        scope.launch { stopVpn("Android VPN permission was revoked.") }
    }

    override fun onDestroy() {
        scope.cancel()
        val reconnectIds = sessionClones.toList()
        manager.traffic.endSession()
        clearSessionClones()
        runCatching { bridge?.close() }
        releaseProxy()
        if (foreground) {
            val disconnected = VpnStatus()
            manager.setVpn(disconnected)
            stopForeground(STOP_FOREGROUND_REMOVE)
            showDisconnected(disconnected, reconnectIds)
        }
        super.onDestroy()
    }

    private fun show(status: VpnStatus) {
        if (manager.vpn.value == status) return
        manager.setVpn(status)
        notifications.show(status)
    }

    companion object {
        const val ACTION_START = "org.example.dnstt.START"
        const val ACTION_STOP = "org.example.dnstt.STOP"
        const val ACTION_RESTART = "org.example.dnstt.RESTART"
        const val ACTION_STOP_CLONE = "org.example.dnstt.STOP_CLONE"
        internal const val ACTION_RESTART_SESSION = "org.example.dnstt.RESTART_SESSION"
        internal const val ACTION_REFRESH_NOTIFICATION = "org.example.dnstt.REFRESH_NOTIFICATION"
        const val EXTRA_CLONES = "org.example.dnstt.CLONES"
    }
}
