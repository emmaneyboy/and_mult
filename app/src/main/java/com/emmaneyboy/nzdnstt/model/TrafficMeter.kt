package com.emmaneyboy.nzdnstt.model

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class TrafficBytes(val uploaded: Long = 0, val downloaded: Long = 0)

internal data class TrafficStatistics(
    val session: TrafficBytes = TrafficBytes(),
    val total: TrafficBytes = TrafficBytes(),
    val active: Boolean = false
)

internal class TrafficMeter(context: Context) {
    private val preferences = context.getSharedPreferences("dnstt_traffic", Context.MODE_PRIVATE)
    private val current = MutableStateFlow(TrafficStatistics())
    val statistics = current.asStateFlow()
    private var previousTotal = TrafficBytes()
    private var counterSource: (() -> TrafficBytes?)? = null
    private var lastCounters = TrafficBytes()
    private var resetBaseline = TrafficBytes()
    private var lastSaved = 0L

    fun readSaved() = TrafficStatistics(
        session = TrafficBytes(preferences.getLong(SESSION_UPLOAD, 0), preferences.getLong(SESSION_DOWNLOAD, 0)),
        total = TrafficBytes(preferences.getLong(UPLOAD, 0), preferences.getLong(DOWNLOAD, 0))
    )

    fun restore(saved: TrafficStatistics) {
        current.value = saved
    }

    fun beginSession(readCounters: () -> TrafficBytes?) {
        counterSource = readCounters
        lastCounters = TrafficBytes()
        resetBaseline = TrafficBytes()
        previousTotal = current.value.total
        current.value = TrafficStatistics(total = previousTotal, active = true)
        lastSaved = SystemClock.elapsedRealtime()
    }

    fun sample() {
        if (!refreshCounters()) return
        val session = TrafficBytes(lastCounters.uploaded - resetBaseline.uploaded,
            lastCounters.downloaded - resetBaseline.downloaded)
        val total = TrafficBytes(previousTotal.uploaded + session.uploaded, previousTotal.downloaded + session.downloaded)
        val sampled = TrafficStatistics(session, total, active = true)
        current.value = sampled
        if (SystemClock.elapsedRealtime() - lastSaved >= SAVE_INTERVAL_MS) save(sampled)
    }

    fun reset() {
        refreshCounters()
        resetBaseline = lastCounters
        previousTotal = TrafficBytes()
        val cleared = TrafficStatistics(active = current.value.active)
        save(cleared)
        current.value = cleared
    }

    fun endSession() {
        if (counterSource == null) return
        sample()
        counterSource = null
        val stats = current.value
        save(stats)
        current.value = stats.copy(active = false)
    }

    private fun refreshCounters(): Boolean {
        val counters = counterSource?.invoke() ?: return false
        // The native counters reset when the TUN worker exits. Retain the last raw sample.
        lastCounters = TrafficBytes(maxOf(lastCounters.uploaded, counters.uploaded),
            maxOf(lastCounters.downloaded, counters.downloaded))
        return true
    }

    private fun save(stats: TrafficStatistics) {
        preferences.edit().putLong(UPLOAD, stats.total.uploaded).putLong(DOWNLOAD, stats.total.downloaded)
            .putLong(SESSION_UPLOAD, stats.session.uploaded).putLong(SESSION_DOWNLOAD, stats.session.downloaded).apply()
        lastSaved = SystemClock.elapsedRealtime()
    }

    private companion object {
        const val UPLOAD = "uploaded"
        const val DOWNLOAD = "downloaded"
        const val SESSION_UPLOAD = "session_uploaded"
        const val SESSION_DOWNLOAD = "session_downloaded"
        const val SAVE_INTERVAL_MS = 15_000L
    }
}
