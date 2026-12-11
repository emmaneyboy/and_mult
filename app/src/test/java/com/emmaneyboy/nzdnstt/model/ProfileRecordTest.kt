package com.emmaneyboy.nzdnstt.model

import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class ProfileRecordTest {
    private val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
    private val plaintext = "test profile and clone record".encodeToByteArray()

    @Test
    fun readsBothLegacyFormatsAndReencryptsIntoTheNewFormat() {
        for (version in listOf<Byte>(1, 2)) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            if (version == 2.toByte()) cipher.updateAAD("nzdnstt/profile-store/v2".encodeToByteArray())
            val old = byteArrayOf(version) + cipher.iv + cipher.doFinal(plaintext)

            val recovered = ProfileRecord.decrypt(old, key, legacy = true)
            val migrated = ProfileRecord.encrypt(recovered, key)
            assertArrayEquals(plaintext, ProfileRecord.decrypt(migrated, key, legacy = false))
            assertThrows(IllegalStateException::class.java) { ProfileRecord.decrypt(old, key, legacy = false) }
            assertThrows(IllegalStateException::class.java) { ProfileRecord.decrypt(migrated, key, legacy = true) }
        }
    }

    @Test
    fun eachWriteUsesAFreshIvAndRejectsTamperingOrTheWrongKey() {
        val first = ProfileRecord.encrypt(plaintext, key)
        val second = ProfileRecord.encrypt(plaintext, key)
        assertFalse(first.copyOfRange(1, 13).contentEquals(second.copyOfRange(1, 13)))
        val otherKey = SecretKeySpec(ByteArray(32), "AES")
        assertThrows(AEADBadTagException::class.java) { ProfileRecord.decrypt(first, otherKey, legacy = false) }
        second[second.lastIndex] = (second.last().toInt() xor 1).toByte()
        assertThrows(AEADBadTagException::class.java) { ProfileRecord.decrypt(second, key, legacy = false) }
    }
}
