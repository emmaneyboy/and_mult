package com.emmaneyboy.nzdnstt.model

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class ProfileStore(private val context: Context) {
    // CloneManager loads this store before permitting any writes and serializes its saves.
    private val file by lazy {
        val directory = checkNotNull(context.noBackupFilesDir)
        AtomicFile(File(directory, "dnstt-profiles.enc"))
    }

    private fun legacyPreferences() = context.getSharedPreferences(LEGACY_PREFERENCES, Context.MODE_PRIVATE)

    fun load(): TunnelConfiguration {
        val stored = try {
            file.readFully()
        } catch (missing: FileNotFoundException) {
            if (file.baseFile.exists()) throw missing
            null
        }
        val legacy = stored == null
        val data = stored ?: legacyPreferences().getString(LEGACY_RECORD, null)
            ?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return TunnelConfiguration()
        val key = key(create = false)
        val plaintext = ProfileRecord.decrypt(data, key, legacy)
        return try {
            val config = decodeConfiguration(JSONObject(plaintext.decodeToString()))
            if (legacy) {
                try {
                    writeRecord(ProfileRecord.encrypt(plaintext, key))
                } catch (_: Exception) {
                    // Keep the old record usable and retry the migration on the next save or load.
                    return config
                }
            }
            forgetLegacyRecord()
            config
        } finally {
            plaintext.fill(0)
        }
    }

    fun save(config: TunnelConfiguration) {
        val data = encodeConfiguration(config).toString().encodeToByteArray()
        val encrypted = try {
            val createKey = !file.baseFile.exists() && !legacyPreferences().contains(LEGACY_RECORD)
            ProfileRecord.encrypt(data, key(create = createKey))
        } finally {
            data.fill(0)
        }
        writeRecord(encrypted)
        forgetLegacyRecord()
    }

    private fun writeRecord(encrypted: ByteArray) {
        val output = file.startWrite()
        try {
            output.write(encrypted)
            output.fd.sync()
        } catch (failure: IOException) {
            file.failWrite(output)
            throw failure
        }
        file.finishWrite(output)
        // AtomicFile can report a rename failure only through Android logging.
        if (!file.readFully().contentEquals(encrypted)) {
            throw IOException("Could not save profiles")
        }
    }

    private fun forgetLegacyRecord() {
        try {
            // This preferences file held only the encrypted record. Also remove its .bak copy.
            context.deleteSharedPreferences(LEGACY_PREFERENCES)
        } catch (_: SecurityException) {
            // The current record is already authoritative. Android backup rules exclude any old copy.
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
        const val LEGACY_PREFERENCES = "dnstt_profiles"
        const val LEGACY_RECORD = "profiles_and_clones"
    }
}

internal object ProfileRecord {
    private const val CIPHER = "AES/GCM/NoPadding"
    private const val IV_SIZE = 12
    private const val TAG_BYTES = 16
    private const val HEADER_SIZE = 1 + IV_SIZE
    private const val LEGACY_VERSION: Byte = 1
    private const val LEGACY_AAD_VERSION: Byte = 2
    private const val FILE_VERSION: Byte = 3
    private val legacyContext = "nzdnstt/profile-store/v2".encodeToByteArray()
    private val fileContext = "nzdnstt/profile-store/no-backup/v3".encodeToByteArray()

    fun encrypt(plaintext: ByteArray, key: SecretKey): ByteArray {
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        check(iv.size == IV_SIZE)
        cipher.updateAAD(fileContext)
        return byteArrayOf(FILE_VERSION) + iv + cipher.doFinal(plaintext)
    }

    fun decrypt(data: ByteArray, key: SecretKey, legacy: Boolean): ByteArray {
        check(data.size >= HEADER_SIZE + TAG_BYTES)
        val version = data[0]
        check(if (legacy) version == LEGACY_VERSION || version == LEGACY_AAD_VERSION else version == FILE_VERSION)
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BYTES * Byte.SIZE_BITS, data, 1, IV_SIZE))
        if (legacy && version == LEGACY_AAD_VERSION) cipher.updateAAD(legacyContext)
        if (!legacy) cipher.updateAAD(fileContext)
        return cipher.doFinal(data, HEADER_SIZE, data.size - HEADER_SIZE)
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
    .put("splitTunnel", JSONObject().put("mode", settings.splitTunnel.mode.name)
        .put("includePackages", JSONArray(settings.splitTunnel.includePackages.sorted()))
        .put("excludePackages", JSONArray(settings.splitTunnel.excludePackages.sorted())))

private fun decodeSettings(record: JSONObject?): VpnSettings {
    val defaults = VpnSettings()
    if (record == null) return defaults
    val split = record.optJSONObject("splitTunnel")
    val legacyPackages = split?.optJSONArray("packages")
    val splitMode = SplitTunnelMode.entries.firstOrNull { it.name == split?.optString("mode") } ?: SplitTunnelMode.OFF
    val legacySelection = if (legacyPackages == null) emptySet()
        else List(legacyPackages.length(), legacyPackages::getString).toSet()
    val preserveLegacySelection = splitMode == SplitTunnelMode.OFF
    val includePackages = split?.optJSONArray("includePackages")?.let { packages ->
        List(packages.length(), packages::getString).toSet()
    } ?: if (splitMode == SplitTunnelMode.INCLUDE || preserveLegacySelection) legacySelection else emptySet()
    val excludePackages = split?.optJSONArray("excludePackages")?.let { packages ->
        List(packages.length(), packages::getString).toSet()
    } ?: if (splitMode == SplitTunnelMode.EXCLUDE || preserveLegacySelection) legacySelection else emptySet()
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
        maxFlowsPerClone = record.optInt("maxFlowsPerClone", defaults.maxFlowsPerClone),
        splitTunnel = SplitTunnelSettings(
            mode = splitMode,
            includePackages = includePackages,
            excludePackages = excludePackages
        )
    )
}
