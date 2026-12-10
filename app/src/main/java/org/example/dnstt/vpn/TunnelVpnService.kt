package org.example.dnstt.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.example.dnstt.MainActivity
import org.example.dnstt.R
import org.example.dnstt.TunnelApplication
import org.example.dnstt.model.CloneRuntime
import org.example.dnstt.model.CloneState
import org.example.dnstt.model.PendingHostKey
import org.example.dnstt.model.TunnelConfiguration
import org.example.dnstt.model.VpnState
import org.example.dnstt.model.VpnStatus

class TunnelVpnService : VpnService() {
    private class CloneWorker {
        lateinit var job: Job
        var handle: Long? = null
    }

    private val manager get() = (application as TunnelApplication).clones
    private val notifications by lazy { requireNotNull(getSystemService(NotificationManager::class.java)) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val workers = mutableMapOf<String, CloneWorker>()
    private var proxyPassword: String? = null
    private var bridge: TunnelBridge? = null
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
            ACTION_STOP_CLONE -> {
                if (foreground && !stopping) {
                    intent.getStringArrayListExtra(EXTRA_CLONES)?.forEach(::stopClone)
                    updateVpn()
                } else if (!foreground) {
                    stopSelf()
                }
            }
            ACTION_START, ACTION_RESTART -> if (!stopping && startProxy()) {
                val targets = intent.getStringArrayListExtra(EXTRA_CLONES).orEmpty().toSet()
                val restart = intent.action == ACTION_RESTART
                scope.launch {
                    val config = manager.awaitConfiguration()
                    if (stopping) return@launch
                    val clones = config?.clones.orEmpty().filter { it.id in targets }
                    if (clones.isEmpty() && workers.isEmpty() && bridge == null) {
                        stopVpn("Create a clone before connecting.")
                    } else {
                        clones.forEach { startClone(it.id, restart) }
                    }
                }
            }
            else -> if (!foreground) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startProxy(): Boolean {
        if (foreground) return proxyPassword != null
        val status = VpnStatus(VpnState.WAITING)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.vpn_channel),
            NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTIFICATION, notification(status))
        foreground = true
        manager.setVpn(status)

        if (VpnService.prepare(this) != null) {
            stopVpn("Android VPN permission is required.")
            return false
        }
        val password = try { NativeCore.startProxy() } catch (_: LinkageError) {
            stopVpn("The native DNSTT library could not be loaded.")
            return false
        }
        if (password == null) {
            stopVpn("Could not listen on 127.0.0.1:10808. Check whether another app is using that port.")
            return false
        }
        proxyPassword = password
        scope.launch { manager.configuration.collect { if (it != null) applyConfiguration(it) } }
        scope.launch {
            while (isActive && !stopping) {
                delay(1000)
                if (stopping) break
                sampleTraffic()
                if (!NativeCore.proxyRunning() || (bridgeReady && bridge?.running != true)) {
                    stopVpn("The VPN data path stopped unexpectedly. Connect to try again.")
                }
            }
        }
        return true
    }

    private fun applyConfiguration(config: TunnelConfiguration) {
        if (stopping) return
        NativeCore.setLoadBalancing(config.loadBalancing.nativeValue)
        val ids = config.clones.map { it.id }.toSet()
        workers.keys.filterNot { it in ids }.forEach(::stopClone)
        for (clone in config.clones) {
            workers[clone.id]?.handle?.let { NativeCore.setWeight(it, clone.weight) }
            val pending = manager.runtime.value[clone.id]?.pendingHostKey ?: continue
            val profile = config.profiles.firstOrNull { it.id == clone.profileId } ?: continue
            if (profile.identity == pending.identity && profile.sshFingerprint == pending.fingerprint) {
                startClone(clone.id, restart = true)
            }
        }
        updateVpn()
    }

    private fun startClone(id: String, restart: Boolean) {
        if (stopping || (workers.containsKey(id) && !restart)) return
        stopClone(id)
        val worker = CloneWorker()
        workers[id] = worker
        worker.job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                supervise(id, worker)
            } finally {
                release(worker)
                if (workers[id] === worker) workers.remove(id)
            }
        }
        worker.job.start()
    }

    private suspend fun supervise(id: String, worker: CloneWorker) {
        var retries = 0
        var wasConnected = false
        while (!stopping) {
            val config = manager.configuration.value ?: return
            val clone = config.clones.firstOrNull { it.id == id } ?: return
            val profile = config.profiles.firstOrNull { it.id == clone.profileId } ?: return
            if (profile.sshPassword.isEmpty()) {
                publish(id, CloneRuntime(CloneState.FAILED, detail = "Add the SSH password in Profiles to connect."))
                return
            }
            val handle = NativeCore.addClone(clone.weight)
            worker.handle = handle
            val connecting = if (retries == 0) CloneRuntime(CloneState.STARTING) else manager.runtime.value[id]
                ?: CloneRuntime(CloneState.RECONNECTING)
            publish(id, connecting.copy(resolver = clone.resolver))
            var status = try {
                withContext(Dispatchers.IO) { NativeCore.connect(handle, profile, clone.resolver, this@TunnelVpnService) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "resolver"
            }

            if (status == "ok") {
                wasConnected = true
                val connectedAt = SystemClock.elapsedRealtime()
                while (!stopping) {
                    val stats = NativeCore.cloneStats(handle) ?: break
                    publish(id, CloneRuntime(CloneState.RUNNING, latencyMs = stats[0],
                        activeConnections = stats[1], failurePermille = stats[2], resolver = clone.resolver))
                    if (SystemClock.elapsedRealtime() - connectedAt >= 60_000) retries = 0
                    delay(1000)
                }
                status = "down"
            }
            release(worker)
            if (status.startsWith("trust:SHA256:")) {
                val key = PendingHostKey(status.removePrefix("trust:"), profile.identity)
                val latest = manager.configuration.value?.profiles?.firstOrNull { it.id == profile.id }
                if (latest != null && latest.identity == key.identity && latest.sshFingerprint == key.fingerprint) continue
                publish(id, CloneRuntime(CloneState.NEEDS_TRUST, pendingHostKey = key, resolver = clone.resolver))
                return
            }
            val message = failureDetail(status)
            if (!wasConnected || retries == 3 || status !in setOf("resolver", "dnstt", "ssh", "down")) {
                publish(id, CloneRuntime(CloneState.FAILED, detail = message, resolver = clone.resolver))
                return
            }
            retries++
            publish(id, CloneRuntime(CloneState.RECONNECTING, detail = "$message Retrying ($retries/3).", resolver = clone.resolver))
            delay(1500L shl (retries - 1))
        }
    }

    private fun failureDetail(status: String) = when (status) {
        "resolver" -> "Could not open the UDP resolver on the current network."
        "config" -> "The DNSTT domain or public key is invalid."
        "dnstt" -> "DNSTT handshake failed. Check the UDP resolver, domain and DNSTT public key."
        "algorithms" -> "The SSH server does not offer a compatible secure algorithm."
        "ssh" -> "SSH handshake failed. Check that the DNSTT server forwards to SSH."
        "auth" -> "SSH rejected password login. Check the username, password and server settings."
        "forward" -> "SSH could not forward TCP to 1.1.1.1:53. Check TCP forwarding and DNS access on the SSH server."
        "changed" -> "SSH host key changed. Verify it with your provider before resetting trust in the profile."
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

    private fun publish(id: String, clone: CloneRuntime) {
        manager.setRuntime(id, clone)
        updateVpn()
    }

    private fun updateVpn() {
        if (!foreground || stopping) return
        val connected = manager.runtime.value.values.any { it.state == CloneState.RUNNING }
        if (connected && bridge == null) {
            val password = proxyPassword ?: return
            val opened = try {
                TunnelBridge.start(this, password, openApp())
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
                if (!stopping) {
                    if (opened.running) {
                        manager.traffic.beginSession()
                        bridgeReady = true
                        sampleTraffic()
                        updateVpn()
                    } else {
                        stopVpn("The native TUN worker did not start.")
                    }
                }
            }
        }
        val state = when {
            !bridgeReady -> VpnState.WAITING
            connected -> VpnState.CONNECTED
            else -> VpnState.NO_CLONES
        }
        show(VpnStatus(state))
    }

    private fun stopVpn(message: String? = null) {
        if (stopping) return
        if (!foreground) {
            stopSelf()
            return
        }
        stopping = true
        show(VpnStatus(VpnState.STOPPING))
        finishTraffic()
        workers.keys.toList().forEach(::stopClone)
        val closing = bridge
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { closing?.close() } }
            bridge = null
            releaseProxy()
            manager.clearRuntime()
            manager.setVpn(VpnStatus(detail = message))
            stopForeground(STOP_FOREGROUND_REMOVE)
            foreground = false
            stopSelf()
        }
    }

    private fun releaseProxy() {
        if (proxyPassword != null) NativeCore.stopProxy()
        proxyPassword = null
    }

    private fun sampleTraffic() {
        bridge?.takeIf { bridgeReady && it.running }?.let { manager.traffic.sample(it.traffic()) }
    }

    private fun finishTraffic() {
        sampleTraffic()
        manager.traffic.endSession()
    }

    override fun onRevoke() {
        scope.launch { stopVpn("Android VPN permission was revoked.") }
    }

    override fun onDestroy() {
        scope.cancel()
        finishTraffic()
        workers.keys.toList().forEach(::stopClone)
        runCatching { bridge?.close() }
        releaseProxy()
        if (foreground) {
            manager.clearRuntime()
            manager.setVpn(VpnStatus())
        }
        super.onDestroy()
    }

    private fun show(status: VpnStatus) {
        if (manager.vpn.value == status) return
        manager.setVpn(status)
        notifications.notify(NOTIFICATION, notification(status))
    }

    private fun openApp() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    private fun notification(status: VpnStatus): Notification {
        val stop = PendingIntent.getService(this, 0, Intent(this, TunnelVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val text = when (status.state) {
            VpnState.CONNECTED -> "Routing through DNSTT + SSH"
            VpnState.NO_CLONES -> "Traffic paused — no running clones"
            VpnState.STOPPING -> "Disconnecting"
            else -> "Waiting for an authenticated clone"
        }
        return Notification.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(openApp())
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Disconnect", stop).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "dnstt-vpn"
        private const val NOTIFICATION = 41
        const val ACTION_START = "org.example.dnstt.START"
        const val ACTION_STOP = "org.example.dnstt.STOP"
        const val ACTION_RESTART = "org.example.dnstt.RESTART"
        const val ACTION_STOP_CLONE = "org.example.dnstt.STOP_CLONE"
        const val EXTRA_CLONES = "org.example.dnstt.CLONES"
    }
}
