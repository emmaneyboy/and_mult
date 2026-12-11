package com.emmaneyboy.nzdnstt.model

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class ProfileStore(context: Context) {
    private val preferences = context.getSharedPreferences("dnstt_profiles", Context.MODE_PRIVATE)

    fun load(): TunnelConfiguration {
        val encoded = preferences.getString(RECORD, null) ?: return TunnelConfiguration()
        val data = Base64.decode(encoded, Base64.NO_WRAP)
        check(data.size >= 1 + IV_SIZE + TAG_BYTES)
        val version = data[0]
        check(version == LEGACY_VERSION || version == RECORD_VERSION)
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(TAG_BYTES * 8, data, 1, IV_SIZE))
        if (version == RECORD_VERSION) cipher.updateAAD(RECORD_CONTEXT)
        val plaintext = cipher.doFinal(data, 1 + IV_SIZE, data.size - 1 - IV_SIZE)
        return try {
            decodeConfiguration(JSONObject(plaintext.decodeToString()))
        } finally {
            plaintext.fill(0)
        }
    }

    fun save(config: TunnelConfiguration) {
        val data = encodeConfiguration(config).toString().encodeToByteArray()
        val record = try {
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
            check(cipher.iv.size == IV_SIZE)
            cipher.updateAAD(RECORD_CONTEXT)
            byteArrayOf(RECORD_VERSION) + cipher.iv + cipher.doFinal(data)
        } finally {
            data.fill(0)
        }
        if (!preferences.edit().putString(RECORD, Base64.encodeToString(record, Base64.NO_WRAP)).commit()) {
            throw IOException("Could not save profiles")
        }
    }

    private fun key(create: Boolean): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        check(create)
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build())
        return generator.generateKey()
    }

    private companion object {
        const val KEY_ALIAS = "dnstt.profile-storage.v1"
        const val RECORD = "profiles_and_clones"
        const val CIPHER = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
        const val TAG_BYTES = 16
        const val LEGACY_VERSION: Byte = 1
        const val RECORD_VERSION: Byte = 2
        val RECORD_CONTEXT = "nzdnstt/profile-store/v2".encodeToByteArray()
    }
}

internal fun encodeConfiguration(config: TunnelConfiguration): JSONObject {
    val profiles = JSONArray()
    config.profiles.forEach { profile ->
        profiles.put(ProfileJson.encode(profile).put("id", profile.id)
            .put("password", profile.sshPassword).put("privateKey", profile.sshPrivateKey)
            .put("keyPassphrase", profile.sshKeyPassphrase).put("fingerprint", profile.sshFingerprint))
    }
    val clones = JSONArray()
    config.clones.forEach { clone ->
        clones.put(JSONObject().put("id", clone.id).put("profile", clone.profileId)
            .put("ordinal", clone.ordinal).put("weight", clone.weight).put("resolver", clone.resolver))
    }
    return JSONObject().put("profiles", profiles).put("clones", clones)
        .put("loadBalancing", config.loadBalancing.name).put("loggingEnabled", config.loggingEnabled)
        .put("vpnSettings", encodeSettings(config.settings))
}

internal fun decodeConfiguration(root: JSONObject): TunnelConfiguration {
    val profileRecords = root.getJSONArray("profiles")
    val profiles = List(profileRecords.length()) { index ->
        val item = profileRecords.getJSONObject(index)
        ProfileJson.decode(item).copy(id = item.getString("id"), sshPassword = item.optString("password"),
            sshPrivateKey = item.optString("privateKey"), sshKeyPassphrase = item.optString("keyPassphrase"),
            sshFingerprint = item.optString("fingerprint"))
    }
    val profileById = profiles.associateBy { it.id }
    val clones = root.getJSONArray("clones")
    return TunnelConfiguration(
        profiles = profiles,
        clones = List(clones.length()) { index ->
            val item = clones.getJSONObject(index)
            val profileId = item.getString("profile")
            val resolver = item.optString("resolver").ifEmpty { profileById.getValue(profileId).dnsttResolvers.first() }
            CloneInstance(id = item.getString("id"), profileId = profileId,
                ordinal = item.getInt("ordinal"), weight = item.getInt("weight"), resolver = resolver)
        },
        loadBalancing = LoadBalancing.entries.firstOrNull { it.name == root.optString("loadBalancing") }
            ?: LoadBalancing.ADAPTIVE,
        loggingEnabled = root.optBoolean("loggingEnabled", true),
        settings = decodeSettings(root.optJSONObject("vpnSettings"))
    )
}

private fun encodeSettings(settings: VpnSettings): JSONObject = JSONObject()
    .put("tunnelMode", settings.tunnelMode.name)
    .put("retryCount", settings.retryCount)
    .put("keepAliveEnabled", settings.keepAliveEnabled)
    .put("keepAliveIntervalSeconds", settings.keepAliveIntervalSeconds)
    .put("keepAliveTimeoutSeconds", settings.keepAliveTimeoutSeconds)
    .put("keepAliveTarget", settings.keepAliveTarget)
    .put("sendBufferBytes", settings.sendBufferBytes)
    .put("receiveBufferBytes", settings.receiveBufferBytes)
    .put("showDisconnectedNotification", settings.showDisconnectedNotification)
    .put("dns1", settings.dns1)
    .put("dns2", settings.dns2)
    .put("sshCompression", settings.sshCompression)
    .put("sshCipher", settings.sshCipher.name)
    .put("maxFlowsPerClone", settings.maxFlowsPerClone)

private fun decodeSettings(record: JSONObject?): VpnSettings {
    val defaults = VpnSettings()
    if (record == null) return defaults
    return VpnSettings(
        tunnelMode = TunnelMode.entries.firstOrNull { it.name == record.optString("tunnelMode") } ?: defaults.tunnelMode,
        retryCount = record.optInt("retryCount", defaults.retryCount),
        keepAliveEnabled = record.optBoolean("keepAliveEnabled", defaults.keepAliveEnabled),
        keepAliveIntervalSeconds = record.optInt("keepAliveIntervalSeconds", defaults.keepAliveIntervalSeconds),
        keepAliveTimeoutSeconds = record.optInt("keepAliveTimeoutSeconds", defaults.keepAliveTimeoutSeconds),
        keepAliveTarget = record.optString("keepAliveTarget", defaults.keepAliveTarget),
        sendBufferBytes = record.optInt("sendBufferBytes", defaults.sendBufferBytes),
        receiveBufferBytes = record.optInt("receiveBufferBytes", defaults.receiveBufferBytes),
        showDisconnectedNotification = record.optBoolean("showDisconnectedNotification", defaults.showDisconnectedNotification),
        dns1 = record.optString("dns1", defaults.dns1),
        dns2 = record.optString("dns2", defaults.dns2),
        sshCompression = record.optBoolean("sshCompression", defaults.sshCompression),
        sshCipher = SshCipher.entries.firstOrNull { it.name == record.optString("sshCipher") } ?: defaults.sshCipher,
        maxFlowsPerClone = record.optInt("maxFlowsPerClone", defaults.maxFlowsPerClone)
    )
}
