package com.battlesbudz.jarvis.v2.actions

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/** Uses Android Keystore AES-GCM. This protects the file at rest, but cannot protect a credential from a compromised app or device. */
class AndroidKeystoreUnlockCipher : UnlockCipher {
    override fun encrypt(plain: ByteArray): EncryptedBlob {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        return EncryptedBlob(cipher.iv.copyOf(), cipher.doFinal(plain))
    }

    override fun decrypt(blob: EncryptedBlob): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, blob.iv))
        return cipher.doFinal(blob.ciphertext)
    }

    override fun deleteKey() {
        try {
            val keyStore = KeyStore.getInstance(KEYSTORE)
            keyStore.load(null)
            if (keyStore.containsAlias(ALIAS)) keyStore.deleteEntry(ALIAS)
        } catch (_: Exception) { }
    }

    private fun getOrCreateKey(): java.security.Key {
        val keyStore = KeyStore.getInstance(KEYSTORE)
        keyStore.load(null)
        (keyStore.getKey(ALIAS, null) as? java.security.Key)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val ALIAS = "faraday-unlock-credential"
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

/** Creates the file-backed store in private app storage. Keystore encryption protects saved bytes at rest, not use after decryption. */
object AndroidUnlockCredentialStore {
    fun create(context: Context): UnlockCredentialStore = UnlockCredentialStore(
        java.io.File(context.applicationContext.filesDir, UnlockCredentialStore.FILE_NAME),
        AndroidKeystoreUnlockCipher(),
    )
}
