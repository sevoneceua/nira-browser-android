package com.prirai.android.nira.browser.profile

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts small secrets (proxy passwords) with an AES-GCM key that lives in the Android Keystore
 * and never leaves the device. Secrets are NEVER stored in plain text: if encryption fails the
 * secret is dropped (the user re-enters it) rather than written unprotected.
 *
 * Token format: "v1:" + base64(iv[12] + ciphertext+tag).
 * Keystore keys do not survive a backup/restore or a move to another phone, so tokens are
 * device-bound by design; portable backups use their own password-based encryption.
 */
object SecretBox {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "nira_secret_box_v1"
    private const val PREFIX = "v1:"
    private const val TAG = "SecretBox"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String? = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        PREFIX + Base64.encodeToString(cipher.iv + ct, Base64.NO_WRAP)
    } catch (e: Exception) {
        Log.w(TAG, "encrypt failed: ${e.javaClass.simpleName}")
        null
    }

    fun decrypt(token: String): String? {
        if (!token.startsWith(PREFIX)) return null
        return try {
            val raw = Base64.decode(token.removePrefix(PREFIX), Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
            String(cipher.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "decrypt failed: ${e.javaClass.simpleName}")
            null
        }
    }
}
