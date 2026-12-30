package com.avenarius.app.e2ee

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Authenticated encryption for a complete media payload.
 *
 * The caller MUST supply a 32-byte content key obtained from an authenticated
 * E2EE session (for example, by encrypting it to each recipient with Signal).
 * This class deliberately does not create, distribute, persist, or wrap keys.
 *
 * Envelope: ASCII "MXM1" || 12-byte random nonce || AES-GCM ciphertext+tag.
 * Callers must put the filename, MIME type, caption, dimensions and any preview
 * metadata inside [plaintext] before calling [encrypt]; none of those fields
 * should be sent separately in cleartext.
 */
object MediaCipher {
    private const val KEY_BYTES = 32
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private val MAGIC = byteArrayOf(0x4d, 0x58, 0x4d, 0x31) // MXM1
    private val random = SecureRandom()

    /** Generates a fresh 256-bit content key. Generate a new key for every media object. */
    fun newContentKey(): ByteArray = ByteArray(KEY_BYTES).also(random::nextBytes)

    /** Encrypts an already packaged media payload. Returns a versioned envelope. */
    fun encrypt(contentKey: ByteArray, plaintext: ByteArray): ByteArray {
        require(contentKey.size == KEY_BYTES) { "Content key must be 256 bits" }
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(contentKey, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(MAGIC)
        val ciphertext = cipher.doFinal(plaintext)
        return ByteBuffer.allocate(MAGIC.size + nonce.size + ciphertext.size)
            .put(MAGIC)
            .put(nonce)
            .put(ciphertext)
            .array()
    }

    /**
     * Authenticates and decrypts an envelope. Throws IllegalArgumentException
     * for an unsupported/truncated envelope and AEADBadTagException on tampering
     * or a wrong key. Callers must never fall back to plaintext on failure.
     */
    @Throws(AEADBadTagException::class)
    fun decrypt(contentKey: ByteArray, envelope: ByteArray): ByteArray {
        require(contentKey.size == KEY_BYTES) { "Content key must be 256 bits" }
        require(envelope.size >= MAGIC.size + NONCE_BYTES + 16) { "Truncated media envelope" }
        require(MAGIC.indices.all { envelope[it] == MAGIC[it] }) { "Unsupported media envelope" }

        val nonce = envelope.copyOfRange(MAGIC.size, MAGIC.size + NONCE_BYTES)
        val ciphertext = envelope.copyOfRange(MAGIC.size + NONCE_BYTES, envelope.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(contentKey, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(MAGIC)
        return cipher.doFinal(ciphertext)
    }
}
