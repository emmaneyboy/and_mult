package com.emmaneyboy.nzdnstt.model

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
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
        assertEquals(SshAuthentication.PASSWORD, profile.sshAuth)
        assertTrue(profile.hasSshCredential)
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
        assertEquals(192, configuration.settings.maxFlowsPerClone)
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
    fun duplicateProfileCopiesSettingsWithUniqueIdentityAndNameWithoutCloningTunnels() {
        val source = profile("profile-a", "Home")
        val clone = CloneInstance("clone-a", source.id, 1, 1, "192.0.2.53:53")
        val configuration = TunnelConfiguration(profiles = listOf(source), clones = listOf(clone))

        val duplicate = configuration.duplicateProfile(source.id, "profile-b")
        assertEquals(listOf(source.id, "profile-b"), duplicate.profiles.map { it.id })
        assertEquals(source.copy(id = "profile-b", name = "Home (copy)"), duplicate.profiles.last())
        assertEquals(listOf(clone), duplicate.clones)

        val secondDuplicate = duplicate.duplicateProfile(source.id, "profile-c")
        assertEquals("Home (copy 2)", secondDuplicate.profiles.last().name)
        assertEquals(64, configuration.copy(profiles = listOf(profile("long", "x".repeat(64))))
            .duplicateProfile("long", "long-copy").profiles.last().name.length)
    }

    @Test
    fun profileReorderingAndBulkDeletionPreserveLinkedCloneRelationships() {
        val profiles = listOf(profile("profile-a", "A"), profile("profile-b", "B"), profile("profile-c", "C"))
        val cloneA = CloneInstance("clone-a", "profile-a", 1, 1, "192.0.2.53:53")
        val cloneB = CloneInstance("clone-b", "profile-b", 2, 1, "192.0.2.53:53")
        val configuration = TunnelConfiguration(profiles = profiles, clones = listOf(cloneA, cloneB))

        val reordered = configuration.reorderProfiles(listOf("profile-b", "profile-a", "profile-c"))
        assertEquals(listOf("profile-b", "profile-a", "profile-c"), reordered.profiles.map { it.id })
        assertEquals(reordered, reordered.reorderProfiles(reordered.profiles.map { it.id }))
        assertThrows(IllegalArgumentException::class.java) {
            configuration.reorderProfiles(listOf("profile-a", "profile-a", "profile-c"))
        }
        val reopened = decodeConfiguration(JSONObject(encodeConfiguration(reordered).toString()))
        assertEquals(reordered.profiles, reopened.profiles)

        val deleted = configuration.deleteProfiles(setOf("profile-a", "profile-c"))
        assertEquals(listOf("profile-b"), deleted.profiles.map { it.id })
        assertEquals(listOf(cloneB), deleted.clones)
        assertThrows(IllegalArgumentException::class.java) {
            configuration.reorderProfiles(listOf("profile-a", "profile-b", "missing"))
        }
    }

    @Test
    fun missingKeepAliveIntervalUsesBatteryFriendlyDefault() {
        val configuration = decodeConfiguration(JSONObject("""
            {"profiles":[],"clones":[],"vpnSettings":{"keepAliveEnabled":true}}
        """.trimIndent()))

        assertEquals(VpnSettings.BATTERY_FRIENDLY_KEEP_ALIVE_INTERVAL,
            configuration.settings.keepAliveIntervalSeconds)
    }

    @Test
    fun savesIndependentIncludeAndExcludeSelectionsForEveryMode() {
        val includePackages = setOf("com.example.browser", "com.example.mail")
        val excludePackages = setOf("com.example.video")
        for (mode in SplitTunnelMode.entries) {
            val saved = TunnelConfiguration(settings = VpnSettings(splitTunnel =
                SplitTunnelSettings(mode, includePackages, excludePackages)))
            val reopened = decodeConfiguration(JSONObject(encodeConfiguration(saved).toString()))
            assertEquals(saved.settings.splitTunnel, reopened.settings.splitTunnel)
        }
    }

    @Test
    fun migratesLegacySelectionOnlyToItsPreviouslySelectedMode() {
        val packages = """["com.example.browser","com.example.mail"]"""
        val include = decodeConfiguration(JSONObject("""{"profiles":[],"clones":[],"vpnSettings":{"splitTunnel":{
            "mode":"INCLUDE","packages":$packages}}}""".trimIndent())).settings.splitTunnel
        assertEquals(setOf("com.example.browser", "com.example.mail"), include.includePackages)
        assertEquals(emptySet<String>(), include.excludePackages)

        val exclude = decodeConfiguration(JSONObject("""{"profiles":[],"clones":[],"vpnSettings":{"splitTunnel":{
            "mode":"EXCLUDE","packages":$packages}}}""".trimIndent())).settings.splitTunnel
        assertEquals(emptySet<String>(), exclude.includePackages)
        assertEquals(setOf("com.example.browser", "com.example.mail"), exclude.excludePackages)

        val off = decodeConfiguration(JSONObject("""{"profiles":[],"clones":[],"vpnSettings":{"splitTunnel":{
            "mode":"OFF","packages":$packages}}}""".trimIndent())).settings.splitTunnel
        assertEquals(setOf("com.example.browser", "com.example.mail"), off.includePackages)
        assertEquals(setOf("com.example.browser", "com.example.mail"), off.excludePackages)
    }

    @Test
    fun includeModeRequiresASelection() {
        val settings = VpnSettings(splitTunnel = SplitTunnelSettings(
            mode = SplitTunnelMode.INCLUDE, excludePackages = setOf("com.example.mail")))
        val error = assertThrows(IllegalArgumentException::class.java) { settings.validated() }
        assertTrue(error.message.orEmpty().contains("Select at least one app"))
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

    @Test
    fun privateRecordKeepsKeyCredentialsAndPortableExportLeavesThemOut() {
        val profile = TunnelProfile(host = "t.example", sshUser = "user", sshPassword = "",
            dnsttServerPublicKey = "01".repeat(32), dnsttResolvers = listOf("192.0.2.53:53"),
            sshAuth = SshAuthentication.PRIVATE_KEY, sshPrivateKey = "example private key",
            sshKeyPassphrase = "example passphrase", sshFingerprint = "SHA256:example-fingerprint")
        val clone = CloneInstance(profileId = profile.id, ordinal = 1, weight = 4, resolver = profile.dnsttResolvers.single())
        val saved = TunnelConfiguration(listOf(profile), listOf(clone), settings = VpnSettings(maxFlowsPerClone = 64))
        val reopened = decodeConfiguration(JSONObject(encodeConfiguration(saved).toString()))
        assertEquals(saved, reopened)
        assertEquals(listOf(clone.id), reopened.connectableCloneIds())

        val exported = JSONObject(ProfileArchive.encode(listOf(profile)).decodeToString())
        val record = exported.getJSONArray("profiles").getJSONObject(0)
        for (field in listOf("password", "privateKey", "keyPassphrase", "fingerprint")) assertFalse(record.has(field))
        val imported = ProfileJson.decode(record)
        assertEquals(SshAuthentication.PRIVATE_KEY, imported.sshAuth)
        assertFalse(imported.hasSshCredential)
    }

    @Test
    fun allBalancingModesKeepTheirNativeValuesAndPersistedNames() {
        val expected = listOf("ADAPTIVE", "WEIGHTED_LEAST_CONNECTIONS", "WEIGHTED_ROUND_ROBIN", "LOWEST_LATENCY",
            "POWER_OF_TWO_CHOICES", "WEIGHTED_RANDOM", "PRIORITY_FAILOVER", "RANDOM", "LEAST_RESPONSE_TIME",
            "DESKTOP_ADAPTIVE", "DESKTOP_ROUND_ROBIN", "DESKTOP_LEAST_CONNECTIONS", "DESKTOP_LEAST_LATENCY",
            "DESKTOP_WEIGHTED_ROUND_ROBIN", "DESKTOP_POWER_OF_TWO_CHOICES")
        assertEquals(expected, LoadBalancing.entries.map { it.name })
        for ((nativeValue, name) in expected.withIndex()) {
            val root = JSONObject("""{"profiles":[],"clones":[]}""").put("loadBalancing", name)
            val configuration = decodeConfiguration(root)
            assertEquals(nativeValue, configuration.loadBalancing.nativeValue)
            assertEquals(name, encodeConfiguration(configuration).getString("loadBalancing"))
        }
    }

    private fun profile(id: String, name: String) = TunnelProfile(
        id = id,
        name = name,
        host = "t.example",
        sshUser = "ssh-user",
        sshPassword = "$id-secret",
        dnsttServerPublicKey = "01".repeat(32),
        dnsttResolvers = listOf("192.0.2.53:53"),
        sshFingerprint = "SHA256:saved-key"
    )
}
