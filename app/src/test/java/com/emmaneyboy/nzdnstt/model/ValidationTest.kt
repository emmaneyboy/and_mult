package com.emmaneyboy.nzdnstt.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class ValidationTest {
    private val profile = TunnelProfile(host = "t.example", sshUser = "user", sshPassword = "test-password",
        dnsttServerPublicKey = "01".repeat(32), dnsttResolvers = listOf("192.0.2.53:53"))

    @Test
    fun profileRejectsInvalidDomainKeyAndResolverPort() {
        assertThrows(IllegalArgumentException::class.java) { profile.copy(host = "bad domain").validated() }
        assertThrows(IllegalArgumentException::class.java) { profile.copy(dnsttServerPublicKey = "short-key").validated() }
        assertThrows(IllegalArgumentException::class.java) { profile.copy(dnsttResolvers = listOf("192.0.2.53:0")).validated() }
    }

    @Test
    fun selectingPrivateKeyRequiresAKeyEvenWhenAPasswordExists() {
        val keyProfile = profile.copy(sshAuth = SshAuthentication.PRIVATE_KEY)
        assertFalse(keyProfile.hasSshCredential)
        val missing = assertThrows(IllegalArgumentException::class.java) { keyProfile.validated() }
        assertEquals(SshAuthentication.PRIVATE_KEY.missingCredential, missing.message)
        assertThrows(IllegalArgumentException::class.java) { keyProfile.copy(sshPrivateKey = "ssh-ed25519 public-key").validated() }
    }

    @Test
    fun settingsRejectValuesOutsideCapacityAndTransportBounds() {
        assertThrows(IllegalArgumentException::class.java) { VpnSettings(maxFlowsPerClone = 0).validated() }
        assertThrows(IllegalArgumentException::class.java) { VpnSettings(maxFlowsPerClone = 193).validated() }
        assertThrows(IllegalArgumentException::class.java) { VpnSettings(retryCount = 21).validated() }
        assertThrows(IllegalArgumentException::class.java) { VpnSettings(receiveBufferBytes = 1).validated() }
        assertThrows(IllegalArgumentException::class.java) { VpnSettings(dns1 = "192.0.2.53:65536").validated() }
    }
}
