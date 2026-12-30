package com.avenarius.app.net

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
}
