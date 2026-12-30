package com.avenarius.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.avenarius.app.data.AppStorage
import com.avenarius.app.data.blobFilesSize
import com.avenarius.app.data.deleteAllBlobFiles
import com.avenarius.app.data.deleteBlobFile
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AppStorage backed by Android SharedPreferences, with message-cache blobs encrypted
 * using a separate non-exportable Android Keystore key.
 *
 * Blob files include their filename as AES-GCM additional authenticated data so a
 * file cannot be silently renamed to another chat's cache slot. Legacy plaintext
 * cache blobs are discarded rather than migrated into the secure cache.
 */
class AndroidStorage(
    context: Context,
) : AppStorage {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("avenarius", Context.MODE_PRIVATE)

    // Cache dir, not files dir: all blobs are re-fetchable and may be reclaimed by Android.
    private val blobRootDir = File(appContext.cacheDir, "blobs")
    @Volatile private var activeUserId: Long? = null
    private val blobKeyAlias = "maxse.message.cache.v1"

    companion object {
        private val BLOB_MAGIC = byteArrayOf(0x4d, 0x58, 0x42, 0x43, 0x31) // MXBC1
        private const val NONCE_BYTES = 12
        private const val TAG_BITS = 128
    }

    private fun blobKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = keyStore.getKey(blobKeyAlias, null)
        if (existing is SecretKey) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                blobKeyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    /** Separates chat-history caches when the signed-in MAX account changes. */
    fun setLocalUserId(userId: Long) {
        require(userId > 0L) { "Local MAX user ID must be positive" }
        activeUserId = userId
    }

    fun clearLocalUserId() {
        activeUserId = null
    }

    private fun currentBlobDir(): File =
        File(blobRootDir, activeUserId?.toString() ?: "unassigned")

    private fun blobAad(name: String): ByteArray {
        val account = activeUserId?.toString() ?: "unassigned"
        return (account + ":" + name).toByteArray(Charsets.UTF_8)
    }

    private fun blobFile(name: String): File {
        require(name.isNotBlank() && '/' !in name && name.none { it.code == 92 } && name != "." && name != "..") {
            "Invalid blob name"
        }
        return File(currentBlobDir(), name)
    }

    private fun encryptBlob(name: String, plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, blobKey())
        cipher.updateAAD(blobAad(name))
        val ciphertext = cipher.doFinal(plaintext)
        return ByteBuffer.allocate(BLOB_MAGIC.size + cipher.iv.size + ciphertext.size)
            .put(BLOB_MAGIC)
            .put(cipher.iv)
            .put(ciphertext)
            .array()
    }

    private fun decryptBlob(name: String, envelope: ByteArray): ByteArray {
        require(envelope.size >= BLOB_MAGIC.size + NONCE_BYTES + 16) {
            "Encrypted cache blob is truncated"
        }
        require(BLOB_MAGIC.indices.all { envelope[it] == BLOB_MAGIC[it] }) {
            "Legacy or unsupported cache blob"
        }
        val nonceStart = BLOB_MAGIC.size
        val nonce = envelope.copyOfRange(nonceStart, nonceStart + NONCE_BYTES)
        val ciphertext = envelope.copyOfRange(nonceStart + NONCE_BYTES, envelope.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, blobKey(), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(blobAad(name))
        return cipher.doFinal(ciphertext)
    }

    private fun isCurrentAccountKey(key: String): Boolean {
        val accountScoped = key.startsWith("chat_drafts_") || key.startsWith("downloaded_files_")
        if (!accountScoped) return true
        val activeId = activeUserId ?: return false
        val keyAccountId = key.substringAfterLast('_').toLongOrNull()
        return keyAccountId == activeId
    }

    override fun getString(key: String): String? {
        if (!isCurrentAccountKey(key)) return null
        return prefs.getString(key, null)
    }

    override fun putString(
        key: String,
        value: String?,
    ) {
        // Deletion is always allowed for the exact key supplied by the caller.
        // This lets logout erase the previous account's drafts even after the
        // active account binding was cleared because MAX identity was ambiguous.
        if (value != null && !isCurrentAccountKey(key)) return
        prefs.edit().apply {
            if (value == null) remove(key) else putString(key, value)
        }.apply()
    }

    override fun readBlob(name: String): String? {
        val file = blobFile(name)
        if (!file.isFile) return null
        return try {
            decryptBlob(name, file.readBytes()).decodeToString()
        } catch (_: Exception) {
            // Never return plaintext or partially authenticated cache contents.
            runCatching { file.delete() }
            null
        }
    }

    override fun writeBlob(
        name: String,
        value: String,
    ) {
        val file = blobFile(name)
        val directory = file.parentFile ?: error("Invalid message cache directory")
        check(directory.exists() || directory.mkdirs()) { "Could not create message cache directory" }
        val envelope = encryptBlob(name, value.encodeToByteArray())
        val temporary = File(directory, name + ".tmp")
        temporary.writeBytes(envelope)
        if (!temporary.renameTo(file)) {
            temporary.delete()
            error("Could not commit encrypted message cache")
        }
    }

    override fun deleteBlob(name: String) = deleteBlobFile(currentBlobDir(), name)

    override fun deleteAllBlobs() = deleteAllBlobFiles(currentBlobDir())

    override fun blobsSizeBytes(): Long = blobFilesSize(currentBlobDir())
}
