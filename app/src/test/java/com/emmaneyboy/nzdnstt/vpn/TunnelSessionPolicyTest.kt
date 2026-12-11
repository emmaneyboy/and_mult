package com.emmaneyboy.nzdnstt.vpn

import com.emmaneyboy.nzdnstt.model.CloneRuntime
import com.emmaneyboy.nzdnstt.model.CloneState
import com.emmaneyboy.nzdnstt.model.PendingHostKey
import com.emmaneyboy.nzdnstt.model.SshAuthentication
import com.emmaneyboy.nzdnstt.model.TunnelMode
import com.emmaneyboy.nzdnstt.model.VpnState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TunnelSessionPolicyTest {
    @Test
    fun disconnectsOnceLastWorkerStopsEvenIfTheTunIsStillOpen() {
        assertEquals(VpnState.OFF, sessionState(0, false, false, true, false))
        assertEquals(VpnState.OFF, sessionState(0, false, false, false, false))
    }

    @Test
    fun distinguishesAnOutstandingRetryFromWaitingForVerification() {
        assertEquals(VpnState.RETRYING, sessionState(0, true, false, true, true))
        assertEquals(VpnState.VERIFYING, sessionState(0, false, true, true, false))
        assertEquals(VpnState.WAITING, sessionState(1, true, false, false, false))
        assertEquals(VpnState.CONNECTED, sessionState(1, true, true, true, false))
    }

    @Test
    fun singleTunnelPrefersTheLiveSelectionButAllowsSwitchingToAnotherClone() {
        val states = mapOf("first" to CloneRuntime(CloneState.RECONNECTING), "second" to CloneRuntime(CloneState.RUNNING))
        val ids = listOf("first", "second")
        assertEquals(listOf("second"), selectedTunnelIds(TunnelMode.SINGLE, ids, states))
        assertEquals(listOf("first"), selectedTunnelIds(TunnelMode.SINGLE, listOf("first"), states))
        assertEquals(ids, selectedTunnelIds(TunnelMode.MULTIPLE, ids, states))
    }

    @Test
    fun singleTunnelKeepsTheCloneAcceptingTrafficWhenReducingASelection() {
        val running = CloneRuntime(CloneState.RUNNING)
        val states = mapOf("draining" to running.copy(draining = true), "accepting" to running)
        assertEquals(listOf("accepting"), selectedTunnelIds(TunnelMode.SINGLE, listOf("draining", "accepting"), states))
        assertEquals(listOf("draining"), selectedTunnelIds(TunnelMode.SINGLE, listOf("draining"), states))
    }

    @Test
    fun drainCompletesWhenNativeIsDoneOrTheGracePeriodEnds() {
        val busy = NativeCloneStatus(20, 1, 0, null, null, drained = false)
        assertNull(drainEnd(DRAIN_GRACE_MS - 1, busy))
        assertNull(drainEnd(0, busy.copy(activeConnections = 0))) // A channel open may still be pending.
        assertEquals(DrainEnd.TIMED_OUT, drainEnd(DRAIN_GRACE_MS, busy))
        assertEquals(DrainEnd.COMPLETE, drainEnd(DRAIN_GRACE_MS, busy.copy(activeConnections = 0, drained = true)))
        assertEquals(DrainEnd.DISCONNECTED, drainEnd(0, busy.copy(endReason = "down")))
        assertEquals(DrainEnd.DISCONNECTED, drainEnd(0, null))
    }

    @Test
    fun retryBudgetIsBoundedAndDoesNotRetryInvalidCredentials() {
        assertEquals(listOf(1500L, 3000L, 6000L), (0..2).map { retryDelayMillis("keepalive", it, 3) })
        assertNull(retryDelayMillis("keepalive", 3, 3))
        assertNull(retryDelayMillis("dnstt", 0, 0))
        assertNull(retryDelayMillis("auth", 0, 3))
        assertNull(retryDelayMillis("key_passphrase_required", 0, 3))
        assertNull(retryDelayMillis("key_passphrase", 0, 3))
        assertNull(retryDelayMillis("resolver_config", 0, 3))
        assertNull(retryDelayMillis("vpn_protect", 0, 3))
        assertNull(retryDelayMillis("forward", 0, 3))
        assertEquals(1_500L, retryDelayMillis("dns_unreachable", 0, 3))
        assertEquals(30_000L, retryDelayMillis("down", 19, 20))
    }

    @Test
    fun nativeStatusesKeepSecretsOutOfErrorsAndAcceptOnlyFingerprintTokens() {
        val fingerprint = "SHA256:${"A".repeat(43)}"
        val raw = "trust:$fingerprint"
        assertEquals(fingerprint, NativeFailure.fingerprint(raw))
        assertNull(NativeFailure.fingerprint("$raw arbitrary server text"))
        assertEquals(NativeFailure.UNKNOWN, NativeFailure.fromCode("arbitrary server text"))
        assertFalse(PendingHostKey(fingerprint, "domain" to "key").toString().contains(fingerprint))
        assertTrue(NativeFailure.AUTH.detail(SshAuthentication.PRIVATE_KEY).contains("public-key"))
        assertTrue(NativeFailure.AUTH.detail(SshAuthentication.PASSWORD).contains("password login"))
        assertEquals(SshAuthentication.PRIVATE_KEY.missingCredential, NativeFailure.CREDENTIALS.detail(SshAuthentication.PRIVATE_KEY))
    }
}
