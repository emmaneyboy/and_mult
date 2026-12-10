package org.example.dnstt.model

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
        check(data.size > 1 + IV_SIZE && data[0] == 1.toByte())
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(128, data, 1, IV_SIZE))
        val root = JSONObject(cipher.doFinal(data, 1 + IV_SIZE, data.size - 1 - IV_SIZE).decodeToString())
        val profiles = root.getJSONArray("profiles")
        val clones = root.getJSONArray("clones")
        return TunnelConfiguration(
            profiles = List(profiles.length()) { index ->
                val item = profiles.getJSONObject(index)
                TunnelProfile(
                    id = item.getString("id"), name = item.getString("name"), host = item.getString("host"),
                    sshUser = item.getString("user"), sshPassword = item.getString("password"),
                    dnsttResolver = item.getString("resolver"), dnsttServerPublicKey = item.getString("dnsttKey"),
                    weight = item.getInt("weight"), sshFingerprint = item.optString("fingerprint")
                )
            },
            clones = List(clones.length()) { index ->
                val item = clones.getJSONObject(index)
                CloneInstance(id = item.getString("id"), profileId = item.getString("profile"),
                    ordinal = item.getInt("ordinal"), weight = item.getInt("weight"))
            }
        )
    }

    fun save(config: TunnelConfiguration) {
        val profiles = JSONArray()
        config.profiles.forEach { profile ->
            profiles.put(JSONObject().put("id", profile.id).put("name", profile.name)
                .put("host", profile.host).put("user", profile.sshUser).put("password", profile.sshPassword)
                .put("resolver", profile.dnsttResolver).put("dnsttKey", profile.dnsttServerPublicKey)
                .put("weight", profile.weight).put("fingerprint", profile.sshFingerprint))
        }
        val clones = JSONArray()
        config.clones.forEach { clone ->
            clones.put(JSONObject().put("id", clone.id).put("profile", clone.profileId)
                .put("ordinal", clone.ordinal).put("weight", clone.weight))
        }
        val data = JSONObject().put("profiles", profiles).put("clones", clones).toString().encodeToByteArray()
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        check(cipher.iv.size == IV_SIZE)
        val record = byteArrayOf(1) + cipher.iv + cipher.doFinal(data)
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
            .build())
        return generator.generateKey()
    }

    private companion object {
        const val KEY_ALIAS = "dnstt.profile-storage.v1"
        const val RECORD = "profiles_and_clones"
        const val CIPHER = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
    }
}
