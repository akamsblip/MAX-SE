package com.avenarius.app.e2ee

import android.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.SessionBuilder
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.kem.KEMPublicKey
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.PreKeySignalMessage
import org.signal.libsignal.protocol.message.SignalMessage
import org.signal.libsignal.protocol.state.PreKeyBundle

/**
 * Public-only PQXDH bundle. It can be encoded as JSON/QR and transferred to the
 * peer over an independently authenticated channel. It contains no private key.
 */
@Serializable
data class SignalPreKeyBundlePayload(
    val registrationId: Int,
    val deviceId: Int,
    val preKeyId: Int,
    val preKeyPublic: String,
    val signedPreKeyId: Int,
    val signedPreKeyPublic: String,
    val signedPreKeySignature: String,
    val identityKey: String,
    val kyberPreKeyId: Int,
    val kyberPreKeyPublic: String,
    val kyberPreKeySignature: String
) {
    fun toLibSignalBundle(): PreKeyBundle {
        val flags = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        fun bytes(value: String) = Base64.decode(value, flags)
        return PreKeyBundle(
            registrationId,
            deviceId,
            preKeyId,
            ECPublicKey(bytes(preKeyPublic)),
            signedPreKeyId,
            ECPublicKey(bytes(signedPreKeyPublic)),
            bytes(signedPreKeySignature),
            IdentityKey(bytes(identityKey)),
            kyberPreKeyId,
            KEMPublicKey(bytes(kyberPreKeyPublic)),
            bytes(kyberPreKeySignature)
        )
    }

    fun peerIdentity(): IdentityKey {
        val flags = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        return IdentityKey(Base64.decode(identityKey, flags))
    }

    /** Raw libsignal identity-key hex fingerprint; compare the entire value. */
    fun identityFingerprint(): String = peerIdentity().fingerprint

    fun toJson(): String = Json.encodeToString(this)

    companion object {
        fun fromJson(json: String): SignalPreKeyBundlePayload {
            require(json.length <= 32 * 1024) { "Signal pre-key bundle is too large" }
            return Json.decodeFromString(json)
        }
    }
}

/** Signal ciphertext to be transported as opaque content, never as plaintext. */
@Serializable
data class SignalCiphertextPayload(
    val type: Int,
    val ciphertext: String
) {
    companion object {
        fun from(message: CiphertextMessage): SignalCiphertextPayload {
            val flags = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            return SignalCiphertextPayload(
                message.type,
                Base64.encodeToString(message.serialize(), flags)
            )
        }

        fun fromJson(json: String): SignalCiphertextPayload {
            require(json.length <= 512 * 1024) { "Signal ciphertext envelope is too large" }
            return Json.decodeFromString(json)
        }
    }

    fun bytes(): ByteArray {
        val flags = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        return Base64.decode(ciphertext, flags)
    }

    fun toJson(): String = Json.encodeToString(this)
}

/**
 * Small, synchronous facade over libsignal. All calls create a fresh Signal
 * cipher/builder because those libsignal objects are not thread-safe.
 *
 * This facade is not yet wired into MaxClient/ViewModel. The caller must not
 * send plaintext when this API fails, and must not treat the session as secure
 * until the peer fingerprint was verified through a trusted external channel.
 */
class SignalProtocolEngine(
    private val store: AndroidSignalProtocolStore
) {
    fun establishSession(
        remoteAddress: SignalProtocolAddress,
        remoteBundle: SignalPreKeyBundlePayload,
        fingerprintConfirmedOutOfBand: String
    ) {
        require(remoteAddress.deviceId == remoteBundle.deviceId) {
            "Remote Signal device ID does not match the pre-key bundle"
        }
        val bundle = remoteBundle.toLibSignalBundle()
        store.pinPeerIdentity(remoteAddress, bundle.identityKey, fingerprintConfirmedOutOfBand)
        SessionBuilder(store, remoteAddress).process(bundle)
    }

    fun encrypt(
        remoteAddress: SignalProtocolAddress,
        plaintext: ByteArray
    ): SignalCiphertextPayload {
        val message = SessionCipher(store, remoteAddress).encrypt(plaintext)
        return SignalCiphertextPayload.from(message)
    }

    /** Wrap a per-file AES content key for this peer using the established Signal session. */
    fun encryptMediaContentKey(
        remoteAddress: SignalProtocolAddress,
        contentKey: ByteArray
    ): SignalCiphertextPayload {
        require(contentKey.size == 32) { "Media content key must be 256 bits" }
        return encrypt(remoteAddress, contentKey)
    }

    /** Unwrap a media content key. Invalid lengths are rejected and the bytes are cleared. */
    fun decryptMediaContentKey(
        remoteAddress: SignalProtocolAddress,
        encryptedKey: SignalCiphertextPayload
    ): ByteArray {
        val contentKey = decrypt(remoteAddress, encryptedKey)
        if (contentKey.size != 32) {
            contentKey.fill(0)
            throw SecurityException("Invalid media content key")
        }
        return contentKey
    }

    fun decrypt(
        remoteAddress: SignalProtocolAddress,
        encrypted: SignalCiphertextPayload
    ): ByteArray {
        val cipher = SessionCipher(store, remoteAddress)
        return when (encrypted.type) {
            CiphertextMessage.PREKEY_TYPE -> {
                val message = PreKeySignalMessage(encrypted.bytes())
                cipher.decrypt(message)
            }
            CiphertextMessage.WHISPER_TYPE -> {
                val message = SignalMessage(encrypted.bytes())
                cipher.decrypt(message)
            }
            else -> throw SecurityException("Unsupported Signal ciphertext type: " + encrypted.type)
        }
    }
}
