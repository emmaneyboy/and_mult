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
