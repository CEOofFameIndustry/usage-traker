package com.fameindustry.usagetracker.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Seals the state file (sign-in tokens, PC pairing keys) with an AES-256-GCM key that lives in the
 * Android Keystore: the key can't be read out of the phone, so a copied file is useless elsewhere.
 * Format: "UTV1" | 12-byte IV | ciphertext+tag. Anything without the prefix is the old plain JSON.
 */
internal object Vault {
    private const val ALIAS = "usagetraker_state"
    private val MAGIC = "UTV1".toByteArray()

    private val key: SecretKey by lazy {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    fun seal(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        return MAGIC + c.iv + c.doFinal(plain)
    }

    fun isSealed(data: ByteArray) = data.size > MAGIC.size + 12 && data.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)

    fun open(data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, MAGIC.size, 12))
        return c.doFinal(data, MAGIC.size + 12, data.size - MAGIC.size - 12)
    }
}
