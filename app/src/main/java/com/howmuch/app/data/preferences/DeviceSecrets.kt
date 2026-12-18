package com.howmuch.app.data.preferences

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Local credentials never enter portable backups. Missing keys require re-entry. */
internal object DeviceSecrets : ProtectedValue("howmuch.classifier.v2")
internal object PendingSecret : ProtectedValue("howmuch.pending.events")
internal object MigrationSecret : ProtectedValue("howmuch.migration.6")
internal object BackupSecret : ProtectedValue("howmuch.autobackup.v1")

internal open class ProtectedValue(private val alias: String) {
    private val provider = "AndroidKeyStore"
    private val prefix = "keystore-v1:"
    @Synchronized
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(provider).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, provider).apply { init(spec) }.generateKey()
    }

    @Synchronized
    fun forget() {
        KeyStore.getInstance(provider).apply { load(null) }.deleteEntry(alias)
    }

    fun seal(value: String): String {
        if (value.isBlank()) return ""
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return prefix + Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray()), Base64.NO_WRAP)
    }

    fun open(value: String): String {
        if (!value.startsWith(prefix)) return ""
        return runCatching {
            val bytes = Base64.decode(value.removePrefix(prefix), Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
            cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
        }.getOrDefault("")
    }
}
