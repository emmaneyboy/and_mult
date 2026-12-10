package org.example.dnstt.proxy

import java.io.Closeable
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Minimal SOCKS5 CONNECT front door. It selects a healthy upstream endpoint.
 * Authentication methods other than NO AUTH are rejected. UDP ASSOCIATE is
 * intentionally unsupported in this TCP-only release.
 */
class Socks5LoadBalancer(
    private val listenPort: Int = 10808,
    private val upstreams: () -> List<Upstream>,
    private val scheduler: AdaptiveScheduler = AdaptiveScheduler()
) : Closeable {
    data class Upstream(val port: Int, val healthy: Boolean, val weight: Int = 1,
                        val latencyMs: Long = 100, val active: Int = 0, val errors: Double = 0.0)

    private val running = AtomicBoolean(false)
    private val pool = Executors.newCachedThreadPool()
    private var server: ServerSocket? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        pool.execute {
            try {
                server = ServerSocket(listenPort, 64, java.net.InetAddress.getByName("127.0.0.1"))
                while (running.get()) {
                    val client = server!!.accept()
                    pool.execute { handle(client) }
                }
            } catch (_: Exception) {
                running.set(false)
            }
        }
    }

    private fun handle(client: Socket) {
        client.use { c ->
            c.soTimeout = 15000
            val input = c.getInputStream()
            val output = c.getOutputStream()
            val version = input.read()
            val methods = input.read()
            if (version != 5 || methods < 1) return
            val offered = ByteArray(methods)
            if (input.read(offered) != methods || offered.none { it.toInt() == 0 }) {
                output.write(byteArrayOf(5, 0xFF.toByte())); return
            }
            output.write(byteArrayOf(5, 0))
            val head = ByteArray(4)
            if (input.read(head) != 4 || head[0].toInt() != 5 || head[1].toInt() != 1) {
                output.write(failure()); return
            }
            val addrType = head[3].toInt() and 0xff
            when (addrType) {
                1 -> input.readNBytes(4)
                3 -> { val n = input.read(); if (n < 0) return; input.readNBytes(n) }
                4 -> input.readNBytes(16)
                else -> { output.write(failure()); return }
            }
            input.readNBytes(2) // destination port
            val target = upstreams().filter { it.healthy }
                .map { it to (it.weight.toDouble() / (it.latencyMs.coerceAtLeast(1) * (1 + it.active))) }
                .maxByOrNull { it.second }?.first
            if (target == null) { output.write(failure()); return }
            try {
                Socket("127.0.0.1", target.port).use { upstream ->
                    output.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
                    val relayPool = Executors.newFixedThreadPool(2)
                    val a = relayPool.submit { c.getInputStream().copyTo(upstream.getOutputStream()) }
                    val b = relayPool.submit { upstream.getInputStream().copyTo(c.getOutputStream()) }
                    try { a.get(); b.get() } finally { relayPool.shutdownNow() }
                }
            } catch (_: Exception) { runCatching { output.write(failure()) } }
        }
    }

    private fun failure() = byteArrayOf(5, 1, 0, 1, 0, 0, 0, 0, 0, 0)
    override fun close() {
        running.set(false)
        runCatching { server?.close() }
        pool.shutdownNow()
    }
}
