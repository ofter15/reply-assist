package com.replyassist.generation

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.replyassist.reply.ReplyService
import java.security.KeyStore
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class ProviderKeyStore(context: Context) {
    private val preferences = context.getSharedPreferences("reply_credentials", Context.MODE_PRIVATE)

    fun hasKey(service: ReplyService): Boolean = preferences.contains(entry(service))

    fun read(service: ReplyService): String? {
        val encoded = preferences.getString(entry(service), null) ?: return null
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        require(bytes.size > NONCE_BYTES)
        val key = store().getKey(alias(service), null) as? SecretKey ?: return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, NONCE_BYTES))
        return cipher.doFinal(bytes, NONCE_BYTES, bytes.size - NONCE_BYTES).decodeToString()
    }

    fun save(service: ReplyService, value: String) {
        val key = store().getKey(alias(service), null) as? SecretKey ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            .apply {
                init(
                    KeyGenParameterSpec.Builder(
                        alias(service),
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build(),
                )
            }
            .generateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == NONCE_BYTES)
        val bytes = cipher.iv + cipher.doFinal(value.encodeToByteArray())
        check(preferences.edit().putString(entry(service), Base64.encodeToString(bytes, Base64.NO_WRAP)).commit())
    }

    fun clear(service: ReplyService) {
        check(preferences.edit().remove(entry(service)).commit())
    }

    private fun store(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun entry(service: ReplyService) = service.name.lowercase(Locale.ROOT) + "_key"
    private fun alias(service: ReplyService) = "reply_assist_" + service.name.lowercase(Locale.ROOT)

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val NONCE_BYTES = 12
    }
}
