package com.emmaneyboy.nzdnstt.model

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream

// The same connection settings are used by the private store and portable files.
// Credentials and local trust decisions are added only by the private store.
internal object ProfileJson {
    fun encode(profile: TunnelProfile): JSONObject = JSONObject()
        .put("name", profile.name)
        .put("host", profile.host)
        .put("resolvers", JSONArray(profile.dnsttResolvers))
        .put("resolverAssignment", profile.resolverAssignment.name)
        .put("dnsttKey", profile.dnsttServerPublicKey)
        .put("user", profile.sshUser)
        .put("sshAuth", profile.sshAuth.name)
        .put("weight", profile.weight)

    fun decode(record: JSONObject): TunnelProfile {
        val resolvers = if (record.has("resolvers")) {
            val endpoints = record.getJSONArray("resolvers")
            List(endpoints.length()) { endpoints.getString(it) }
        } else {
            // Profiles from 0.1.x have a single resolver.
            listOf(record.getString("resolver"))
        }
        return TunnelProfile(
            name = record.getString("name"),
            host = record.getString("host"),
            dnsttResolvers = resolvers,
            resolverAssignment = ResolverAssignment.entries.firstOrNull { it.name == record.optString("resolverAssignment") }
                ?: ResolverAssignment.EVEN,
            dnsttServerPublicKey = record.getString("dnsttKey"),
            sshUser = record.getString("user"),
            sshAuth = SshAuthentication.entries.firstOrNull { it.name == record.optString("sshAuth") }
                ?: SshAuthentication.PASSWORD,
            sshPassword = "",
            weight = record.getInt("weight")
        )
    }
}

internal object ProfileArchive {
    private const val FORMAT = "nzdnstt-profiles"
    private const val VERSION = 1
    private const val MAX_BYTES = 1024 * 1024
    private const val SIZE_ERROR = "Profile files must be 1 MB or smaller."

    fun encode(profiles: List<TunnelProfile>): ByteArray {
        require(profiles.isNotEmpty()) { "There are no profiles to export." }
        val records = JSONArray()
        profiles.forEach { records.put(ProfileJson.encode(it)) }
        val bytes = JSONObject().put("format", FORMAT).put("version", VERSION)
            .put("profiles", records).toString(2).encodeToByteArray()
        require(bytes.size <= MAX_BYTES) { SIZE_ERROR }
        return bytes
    }

    fun read(input: InputStream): List<TunnelProfile> {
        val data = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val size = input.read(buffer)
            if (size == -1) break
            require(data.size() + size <= MAX_BYTES) { SIZE_ERROR }
            data.write(buffer, 0, size)
        }
        try {
            val root = JSONObject(data.toString(Charsets.UTF_8.name()).removePrefix("\uFEFF"))
            require(root.optString("format") == FORMAT && root.optInt("version") == VERSION) {
                "Choose a profile file exported by nzdnstt."
            }
            val profiles = root.getJSONArray("profiles")
            require(profiles.length() > 0) { "The file contains no profiles." }
            return List(profiles.length()) { index ->
                ProfileJson.decode(profiles.getJSONObject(index)).validated(requireCredentials = false)
            }
        } catch (_: JSONException) {
            throw IllegalArgumentException("The nzdnstt profile file is incomplete or invalid.")
        }
    }
}
