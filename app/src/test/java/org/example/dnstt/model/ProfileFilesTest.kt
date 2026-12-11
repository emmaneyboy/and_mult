package org.example.dnstt.model

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileFilesTest {
    @Test
    fun upgradesLegacyProfilesAndClonesWithoutDroppingCredentialsOrTrust() {
        val legacy = JSONObject("""
            {
              "profiles": [{"id":"profile-a","name":"Home","host":"t.example","user":"ssh-user",
                            "password":"stored-secret","dnsttKey":"${"01".repeat(32)}","weight":4,
                            "fingerprint":"SHA256:saved-key","resolver":"192.0.2.53:53"}],
              "clones": [{"id":"clone-a","profile":"profile-a","ordinal":6,"weight":7}]
            }
        """.trimIndent())

        val configuration = decodeConfiguration(legacy)
        val profile = configuration.profiles.single()
        assertEquals("profile-a", profile.id)
        assertEquals(listOf("192.0.2.53:53"), profile.dnsttResolvers)
        assertEquals(ResolverAssignment.EVEN, profile.resolverAssignment)
        assertEquals("stored-secret", profile.sshPassword)
        assertEquals("SHA256:saved-key", profile.sshFingerprint)
        assertEquals(CloneInstance("clone-a", "profile-a", 6, 7, "192.0.2.53:53"), configuration.clones.single())
        assertEquals(LoadBalancing.ADAPTIVE, configuration.loadBalancing)
        assertTrue(configuration.loggingEnabled)
        assertEquals(VpnSettings(), configuration.settings)
        assertEquals(32_768, configuration.settings.sendBufferBytes)
        assertEquals(32_768, configuration.settings.receiveBufferBytes)
        assertEquals("1.1.1.1:53", configuration.settings.dns1)
        assertEquals("", configuration.settings.dns2)
        assertFalse(configuration.settings.sshCompression)
        assertEquals(SshCipher.AUTOMATIC, configuration.settings.sshCipher)
    }

    @Test
    fun readsSavedVpnSettings() {
        val configuration = decodeConfiguration(JSONObject("""
            {"profiles":[],"clones":[],"vpnSettings":{
              "tunnelMode":"SINGLE","retryCount":0,"keepAliveEnabled":false,"keepAliveIntervalSeconds":60,
              "keepAliveTimeoutSeconds":8,"keepAliveTarget":"192.0.2.53:443","sendBufferBytes":65536,
              "receiveBufferBytes":131072,"showDisconnectedNotification":false,
              "dns1":"192.0.2.53:5353","dns2":"[2001:db8::53]:53","sshCompression":true,"sshCipher":"CHACHA20_POLY1305"
            }}
        """.trimIndent()))

        assertEquals(VpnSettings(tunnelMode = TunnelMode.SINGLE, retryCount = 0, keepAliveEnabled = false,
            keepAliveIntervalSeconds = 60, keepAliveTimeoutSeconds = 8, keepAliveTarget = "192.0.2.53:443",
            sendBufferBytes = 65_536, receiveBufferBytes = 131_072, showDisconnectedNotification = false,
            dns1 = "192.0.2.53:5353", dns2 = "[2001:db8::53]:53", sshCompression = true,
            sshCipher = SshCipher.CHACHA20_POLY1305), configuration.settings)
    }

    @Test
    fun exportKeepsConnectionSettingsWithoutPasswordsOrLocalTrust() {
        val profile = TunnelProfile(name = "Home", host = "t.example", sshUser = "ssh-user",
            sshPassword = "stored-secret", dnsttServerPublicKey = "01".repeat(32),
            dnsttResolvers = listOf("192.0.2.53:53", "[2001:db8::53]:5353"), weight = 4,
            sshFingerprint = "SHA256:saved-key", resolverAssignment = ResolverAssignment.RANDOM)

        val exported = JSONObject(ProfileArchive.encode(listOf(profile)).decodeToString())
        val entry = exported.getJSONArray("profiles").getJSONObject(0)
        assertFalse(entry.has("password"))
        assertFalse(entry.has("fingerprint"))
        assertFalse(entry.has("id"))
        val decoded = ProfileJson.decode(entry)
        assertEquals(profile.copy(id = decoded.id, sshPassword = "", sshFingerprint = ""), decoded)
    }
}
