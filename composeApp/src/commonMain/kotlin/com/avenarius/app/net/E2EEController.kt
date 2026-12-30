package com.avenarius.app.net

import com.avenarius.app.model.DecryptedE2EEMedia
import com.avenarius.app.model.E2EEMediaKind
import com.avenarius.app.model.E2EEMediaReference
import com.avenarius.app.model.MediaContent
import com.avenarius.app.model.PreparedE2EEMedia

/**
 * Platform-provided E2EE services. Desktop/demo implementations stay disabled;
 * Android supplies the libsignal + Keystore implementation.
 *
 * A chat becomes secure only after an authenticated, out-of-band identity
 * fingerprint check and successful Signal session establishment.
 */
interface E2EEController {
    /** Called when MAX resolves the signed-in account ID during sync. */
    fun setLocalUserId(userId: Long)

    /** Clears account binding when the MAX client cannot identify the local account unambiguously. */
    fun clearLocalUserId()

    fun isSecureChat(chatId: Long): Boolean

    fun localIdentityFingerprint(): String

    fun exportLocalBundleForPeer(peerUserId: Long): String

    fun pairChat(
        chatId: Long,
        localUserId: Long,
        peerUserId: Long,
        peerBundleJson: String,
        confirmedFingerprint: String
    )

    fun peerIdentityFingerprint(chatId: Long): String?

    /** Returns a JSON-encoded Signal ciphertext envelope. Never returns plaintext. */
    fun encryptText(chatId: Long, plaintext: ByteArray): String

    /** Decrypts a Signal ciphertext envelope or throws. There is no plaintext fallback. */
    fun decryptText(chatId: Long, ciphertextJson: String): ByteArray

    /** Encrypt a complete media object to a private temp file and wrap its random key to the peer. */
    suspend fun prepareMediaForUpload(
        chatId: Long,
        content: MediaContent,
        fileName: String,
        mime: String,
        kind: E2EEMediaKind,
        durationSeconds: Int = 0,
    ): PreparedE2EEMedia

    /**
     * After upload succeeds, persist the key under the MAX file ID and create
     * its Signal ciphertext envelope for the parent message body.
     */
    fun rememberUploadedMediaKey(chatId: Long, fileId: Long, localKeyHandle: String): String

    /** Remove the local pending key and encrypted temp file after a failed upload. */
    fun discardPreparedMedia(prepared: PreparedE2EEMedia)

    /**
     * Unwrap every media content key immediately after the parent Signal message is
     * decrypted, before later ratchet messages can evict skipped message keys.
     */
    fun cacheMediaContentKeys(chatId: Long, references: List<E2EEMediaReference>)

    /** Download ciphertext, authenticate/decrypt it, and return a private local file plus its metadata. */
    suspend fun downloadAndDecryptMedia(
        chatId: Long,
        fileId: Long,
        url: String,
        wrappedContentKey: String,
        onProgress: ((Float) -> Unit)? = null,
    ): DecryptedE2EEMedia
}

/** Used by desktop and tests that do not install the Android Signal runtime. */
object DisabledE2EEController : E2EEController {
    override fun setLocalUserId(userId: Long) = Unit

    override fun clearLocalUserId() = Unit

    override fun isSecureChat(chatId: Long): Boolean = false

    override fun localIdentityFingerprint(): String = error("E2EE доступно только в Android-сборке")

    override fun exportLocalBundleForPeer(peerUserId: Long): String =
        error("E2EE доступно только в Android-сборке")

    override fun pairChat(
        chatId: Long,
        localUserId: Long,
        peerUserId: Long,
        peerBundleJson: String,
        confirmedFingerprint: String
    ) = error("E2EE доступно только в Android-сборке")

    override fun peerIdentityFingerprint(chatId: Long): String? = null

    override fun encryptText(chatId: Long, plaintext: ByteArray): String =
        error("E2EE недоступно в этой сборке")

    override fun decryptText(chatId: Long, ciphertextJson: String): ByteArray =
        error("E2EE недоступно в этой сборке")

    override suspend fun prepareMediaForUpload(
        chatId: Long,
        content: MediaContent,
        fileName: String,
        mime: String,
        kind: E2EEMediaKind,
        durationSeconds: Int,
    ): PreparedE2EEMedia = error("Медиа-E2EE доступно только в Android-сборке")

    override fun rememberUploadedMediaKey(chatId: Long, fileId: Long, localKeyHandle: String) =
        error("Медиа-E2EE доступно только в Android-сборке")

    override fun discardPreparedMedia(prepared: PreparedE2EEMedia) {
        prepared.content.dispose()
        error("Медиа-E2EE доступно только в Android-сборке")
    }

    override fun cacheMediaContentKeys(
        chatId: Long,
        references: List<E2EEMediaReference>,
    ) = error("Медиа-E2EE доступно только в Android-сборке")

    override suspend fun downloadAndDecryptMedia(
        chatId: Long,
        fileId: Long,
        url: String,
        wrappedContentKey: String,
        onProgress: ((Float) -> Unit)?,
    ): DecryptedE2EEMedia = error("Медиа-E2EE доступно только в Android-сборке")
}
