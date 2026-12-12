package com.emmaneyboy.nzdnstt.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.VpnService
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.emmaneyboy.nzdnstt.TunnelApplication
import com.emmaneyboy.nzdnstt.model.CloneRuntime
import com.emmaneyboy.nzdnstt.model.CloneState
import com.emmaneyboy.nzdnstt.model.PendingHostKey
import com.emmaneyboy.nzdnstt.model.SplitTunnelSettings
import com.emmaneyboy.nzdnstt.model.TunnelConfiguration
import com.emmaneyboy.nzdnstt.model.TunnelMode
import com.emmaneyboy.nzdnstt.model.VpnSettings
import com.emmaneyboy.nzdnstt.model.VpnState
import com.emmaneyboy.nzdnstt.model.VpnStatus

class TunnelVpnService : VpnService() {
    private class CloneWorker {
        lateinit var job: Job
        var handle: Long? = null
        var drainStartedAt: Long? = null
    }

    private val manager get() = (application as TunnelApplication).clones
    private val notifications by lazy { VpnNotifications(this) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val powerManager by lazy { getSystemService(PowerManager::class.java) }
    private val deviceIdle = MutableStateFlow(false)
    private val screenInteractive = MutableStateFlow(false)
    private val monitorContext = MutableStateFlow(0)
    private val idleChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> refreshDeviceIdle()
                Intent.ACTION_SCREEN_ON, Intent.ACTION_SCREEN_OFF -> {
                    refreshDeviceIdle()
                    refreshScreenInteractive()
                }
            }
            if (sessionClones.isNotEmpty()) updateVpn()
        }
    }
    private val workers = mutableMapOf<String, CloneWorker>()
    // Includes failed and verification-pending clones until explicitly stopped or deleted.
    private val sessionClones = linkedSetOf<String>()
    private var proxyPassword: String? = null
    private var secondaryDns = false
    private var splitTunnel = SplitTunnelSettings()
    private var bridge: TunnelBridge? = null
    private var closingBridge: Job? = null
    private var bridgeReady = false
    private var foreground = false
    private var stopping = false

    override fun onCreate() {
        super.onCreate()
        val filter = IntentFilter(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED).apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(idleChanges, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(idleChanges, filter)
        }
        refreshScreenInteractive()
        refreshDeviceIdle()
    }

    private fun refreshScreenInteractive() {
        val interactive = powerManager?.isInteractive == true
        if (screenInteractive.value != interactive) {
            screenInteractive.value = interactive
            monitorContext.value++
        }
    }

    private fun refreshDeviceIdle() {
        val idle = powerManager?.let { it.isDeviceIdleMode && !it.isIgnoringBatteryOptimizations(packageName) } == true
        if (proxyPassword != null) NativeCore.setKeepAlivePaused(idle)
        if (deviceIdle.value != idle) {
            deviceIdle.value = idle
            monitorContext.value++
        }
    }

    private suspend fun waitForMonitorInterval() {
        val currentContext = monitorContext.value
        val interval = when {
            deviceIdle.value -> DOZE_MONITOR_INTERVAL_MS
            !screenInteractive.value -> SCREEN_OFF_MONITOR_INTERVAL_MS
            else -> ACTIVE_MONITOR_INTERVAL_MS
        }
        withTimeoutOrNull(interval) { monitorContext.first { it != currentContext } }
    }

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
            ACTION_DRAIN_CLONE, ACTION_CANCEL_DRAIN -> if (foreground && !stopping) {
                setDraining(intent.getStringArrayListExtra(EXTRA_CLONES).orEmpty(), intent.action == ACTION_DRAIN_CLONE)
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
        splitTunnel = settings.splitTunnel
        refreshDeviceIdle()
        scope.launch { manager.configuration.collect { if (it != null) applyConfiguration(it) } }
        scope.launch {
            while (!stopping) {
                waitForMonitorInterval()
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
            if (workers[id]?.drainStartedAt != null) return@mapNotNull null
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

    private fun setDraining(ids: List<String>, draining: Boolean) {
        val previous = sessionClones.toList()
        for (id in ids) {
            if (id !in sessionClones) continue
            val worker = workers[id]
            val handle = worker?.handle
            if (worker != null && handle != null && NativeCore.setDraining(handle, draining)) {
                worker.drainStartedAt = if (draining) worker.drainStartedAt ?: SystemClock.elapsedRealtime() else null
                manager.runtime.value[id]?.let { manager.setRuntime(id, it.copy(draining = draining)) }
            } else if (draining && worker?.drainStartedAt == null) {
                // A pending connection or retry has no relayed traffic to preserve.
                sessionClones.remove(id)
                stopClone(id)
            }
        }
        updateVpn(sessionClones.toList().ifEmpty { previous })
    }

    private suspend fun supervise(id: String, worker: CloneWorker) {
        var retriesUsed = 0
        var lastFailure = NativeFailure.DOWN
        while (!stopping) {
            val config = manager.configuration.value ?: return
            val clone = config.clones.firstOrNull { it.id == id } ?: return
            val profile = config.profiles.firstOrNull { it.id == clone.profileId } ?: return
            val settings = config.settings
            if (!profile.hasSshCredential) {
                manager.setRuntime(id, CloneRuntime(CloneState.FAILED, detail = profile.sshAuth.missingCredential))
                return
            }
            if (retriesUsed > settings.retryCount) {
                manager.setRuntime(id, CloneRuntime(CloneState.FAILED,
                    detail = "${lastFailure.detail(profile.sshAuth)} Retry limit reached.", resolver = clone.resolver))
                return
            }
            if (deviceIdle.value) {
                publish(id, CloneRuntime(CloneState.RECONNECTING, detail = IDLE_RETRY_MESSAGE, resolver = clone.resolver))
                deviceIdle.first { !it }
                continue
            }
            val handle = NativeCore.addClone(clone.weight)
            worker.handle = handle
            val connecting = if (retriesUsed == 0) CloneRuntime(CloneState.STARTING) else
                CloneRuntime(CloneState.RECONNECTING, detail = "Retrying ($retriesUsed/${settings.retryCount}).")
            publish(id, connecting.copy(resolver = clone.resolver))
            var status = try {
                withContext(Dispatchers.IO) { NativeCore.connect(handle, profile, clone.resolver, settings, this@TunnelVpnService) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IllegalArgumentException) {
                NativeFailure.RESOLVER_CONFIG.code
            } catch (_: SecurityException) {
                NativeFailure.VPN_PROTECTION.code
            } catch (_: LinkageError) {
                NativeFailure.NATIVE.code
            } catch (_: Exception) {
                NativeFailure.NATIVE.code
            }

            val connected = status == "ok"
            var drainOutcome: DrainEnd? = null
            if (connected) {
                val connectedAt = SystemClock.elapsedRealtime()
                status = NativeFailure.DOWN.code
                while (!stopping) {
                    val stats = NativeCore.status(handle)
                    val drainStartedAt = worker.drainStartedAt
                    if (drainStartedAt != null) {
                        drainOutcome = drainEnd(SystemClock.elapsedRealtime() - drainStartedAt, stats)
                        if (drainOutcome != null) break
                    }
                    if (stats == null) break
                    if (stats.endReason != null) {
                        status = stats.endReason
                        break
                    }
                    publish(id, CloneRuntime(CloneState.RUNNING, latencyMs = stats.latencyMs,
                        activeConnections = stats.activeConnections, failurePermille = stats.failurePermille,
                        resolver = clone.resolver, keepAliveEnabled = settings.keepAliveEnabled,
                        lastKeepAliveMillis = stats.lastKeepAliveMillis, draining = drainStartedAt != null))
                    if (SystemClock.elapsedRealtime() - connectedAt >= STABLE_CONNECTION_MS &&
                        (!settings.keepAliveEnabled || stats.lastKeepAliveMillis != null)) retriesUsed = 0
                    waitForMonitorInterval()
                }
            }
            release(worker)
            if (worker.drainStartedAt != null) {
                sessionClones.remove(id)
                manager.setRuntime(id, CloneRuntime(detail = (drainOutcome ?: DrainEnd.DISCONNECTED).detail))
                return
            }
            val fingerprint = NativeFailure.fingerprint(status)
            if (fingerprint != null) {
                val key = PendingHostKey(fingerprint, profile.identity)
                val latest = manager.configuration.value?.profiles?.firstOrNull { it.id == profile.id }
                if (latest != null && latest.identity == key.identity && latest.sshFingerprint == key.fingerprint) continue
                manager.setRuntime(id, CloneRuntime(CloneState.NEEDS_TRUST, pendingHostKey = key, resolver = clone.resolver))
                return
            }
            val failure = NativeFailure.fromCode(status)
            if (failure.retryable) {
                refreshDeviceIdle()
                // A retry already in flight can fail when Android suspends network access.
                if (deviceIdle.value && !connected && retriesUsed > 0) retriesUsed--
            }
            val message = failure.detail(profile.sshAuth)
            val limit = manager.configuration.value?.settings?.retryCount ?: settings.retryCount
            val wait = retryDelayMillis(status, retriesUsed, limit)
            if (wait == null) {
                val detail = if (retriesUsed > 0 && retriesUsed >= limit) "$message Retry limit reached." else message
                manager.setRuntime(id, CloneRuntime(CloneState.FAILED, detail = detail, resolver = clone.resolver))
                return
            }
            lastFailure = failure
            retriesUsed++
            val detail = if (deviceIdle.value) IDLE_RETRY_MESSAGE else "$message Retrying ($retriesUsed/$limit)."
            publish(id, CloneRuntime(CloneState.RECONNECTING, detail = detail, resolver = clone.resolver))
            withTimeoutOrNull(wait) {
                manager.configuration.first { (it?.settings?.retryCount ?: 0) < retriesUsed }
            }
        }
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
        if (sessionClones.isNotEmpty()) manager.rememberSelection(reconnectIds)
        val runtimes = sessionClones.mapNotNull { manager.runtime.value[it] }
        val states = runtimes.map { it.state }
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
        if (!stopping) show(VpnStatus(state, runningClones = running, drainingClones = runtimes.count { it.draining },
            retriesPaused = state == VpnState.RETRYING && deviceIdle.value))
    }

    private fun openBridge() {
        val password = proxyPassword ?: return
        val opened = try {
            TunnelBridge.start(this, password, notifications.openApp(), secondaryDns, splitTunnel)
        } catch (_: NoIncludedAppsException) {
            stopVpn("None of the included apps are available. Select an installed app in Settings → Split tunneling.")
            return
        } catch (_: LinkageError) {
            stopVpn("The native TUN bridge could not be loaded.")
            return
        } catch (_: Exception) {
            stopVpn("Could not start Android VPN routing. Check VPN permission and try again.")
            return
        }
        bridge = opened
        scope.launch {
            delay(TUN_START_MS)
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
        unregisterReceiver(idleChanges)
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
        private const val ACTIVE_MONITOR_INTERVAL_MS = 2_000L
        private const val SCREEN_OFF_MONITOR_INTERVAL_MS = 15_000L
        private const val DOZE_MONITOR_INTERVAL_MS = 60_000L
        private const val STABLE_CONNECTION_MS = 60_000L
        private const val TUN_START_MS = 300L
        private const val IDLE_RETRY_MESSAGE = "Waiting for Android to allow network access (Doze)."
        const val ACTION_START = "com.emmaneyboy.nzdnstt.START"
        const val ACTION_STOP = "com.emmaneyboy.nzdnstt.STOP"
        const val ACTION_RESTART = "com.emmaneyboy.nzdnstt.RESTART"
        const val ACTION_STOP_CLONE = "com.emmaneyboy.nzdnstt.STOP_CLONE"
        internal const val ACTION_DRAIN_CLONE = "com.emmaneyboy.nzdnstt.DRAIN_CLONE"
        internal const val ACTION_CANCEL_DRAIN = "com.emmaneyboy.nzdnstt.CANCEL_DRAIN"
        internal const val ACTION_RESTART_SESSION = "com.emmaneyboy.nzdnstt.RESTART_SESSION"
        internal const val ACTION_REFRESH_NOTIFICATION = "com.emmaneyboy.nzdnstt.REFRESH_NOTIFICATION"
        const val EXTRA_CLONES = "com.emmaneyboy.nzdnstt.CLONES"
    }
}
