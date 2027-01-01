package io.github.norobb.longcut.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.Json

private const val CIPHER = "AES/GCM/NoPadding"
private const val ALIAS = "ai"

/** The key for it does not leave the Keystore; it can only be used. */
private fun keystoreKey(): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(ALIAS, null) as SecretKey?)?.let { return it }
    val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .build()
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
}

/**
 * One secret per file, encrypted: the account with the AI provider or the TomTom key.
 * For the account, key and address are in one piece, so a key never goes to an
 * address it was not entered for.
 */
class KeyVault(private val file: File, private val key: () -> SecretKey = ::keystoreKey) {
    fun save(account: AiAccount) = saveText(Json.encodeToString(AiAccount.serializer(), account))

    /** null if nothing is stored or it can no longer be opened. */
    fun load(): AiAccount? = runCatching { Json.decodeFromString(AiAccount.serializer(), loadText()!!) }.getOrNull()

    fun saveText(text: String) {
        val cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val sealed = cipher.doFinal(text.encodeToByteArray())
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + sealed)
        check(tmp.renameTo(file)) { "rename" }
    }

    fun loadText(): String? = runCatching {
        val bytes = file.readBytes()
        val n = bytes[0].toInt()
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 1, n))
        cipher.doFinal(bytes, 1 + n, bytes.size - 1 - n).decodeToString()
    }.getOrNull()

    fun delete() {
        file.delete()
    }
}
