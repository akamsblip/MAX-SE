package com.avenarius.app.e2ee

import android.content.Context
import com.avenarius.app.AndroidStorage
import com.avenarius.app.net.E2EEController
import org.signal.libsignal.protocol.SignalProtocolAddress
import java.util.concurrent.ConcurrentHashMap

/**
 * Android implementation of [E2EEController].
 *
 * The public bundle is exchanged manually with the intended peer. The complete
 * libsignal identity-key fingerprint must be checked through a separate trusted
 * channel before a session is established. No key material is sent to MAX here.
 */
class AndroidE2EEController(
    context: Context,
    private val appStorage: AndroidStorage,
) : E2EEController {
    private val store = AndroidSignalProtocolStore(context.applicationContext)
    private val engine = SignalProtocolEngine(store)
    private val chatLocks = ConcurrentHashMap<Long, Any>()

    private fun chatLock(chatId: Long): Any = chatLocks.computeIfAbsent(chatId) { Any() }

    override fun setLocalUserId(userId: Long) {
        store.setLocalUserId(userId)
        appStorage.setLocalUserId(userId)
    }

    override fun clearLocalUserId() {
        store.clearLocalUserId()
        appStorage.clearLocalUserId()
    }

    override fun isSecureChat(chatId: Long): Boolean = store.isSecureChat(chatId)

    override fun localIdentityFingerprint(): String = store.localIdentityFingerprint()

    override fun exportLocalBundleForPeer(peerUserId: Long): String =
        store.localPublicBundleForPeer(peerUserId).toJson()

    override fun pairChat(
        chatId: Long,
        localUserId: Long,
        peerUserId: Long,
        peerBundleJson: String,
        confirmedFingerprint: String
    ) {
        require(chatId != 0L && peerUserId > 0L && localUserId > 0L) {
            "Нужен личный диалог с корректными ID пользователей"
        }
        require((localUserId xor peerUserId) == chatId) {
            "ID собеседника не соответствует открытому диалогу MAX"
        }
        synchronized(chatLock(chatId)) {
            require(!store.isSecureChat(chatId)) {
                "Этот диалог уже сопряжён. Повторное сопряжение и ротация ключей пока не поддерживаются."
            }
            store.requireCurrentLocalUserId(localUserId)
            val bundle = SignalPreKeyBundlePayload.fromJson(peerBundleJson)
            val address = SignalProtocolAddress(peerUserId.toString(), bundle.deviceId)
            engine.establishSession(address, bundle, confirmedFingerprint)
            store.bindSecureChat(chatId, localUserId, peerUserId, bundle.deviceId)
        }
    }

    override fun peerIdentityFingerprint(chatId: Long): String? =
        store.peerIdentityFingerprint(chatId)

    override fun encryptText(chatId: Long, plaintext: ByteArray): String =
        synchronized(chatLock(chatId)) {
            val address = store.securePeerAddress(chatId)
                ?: error("Для этого диалога не установлена проверенная Signal-сессия")
            val ciphertext = engine.encrypt(address, plaintext).toJson()
            store.cacheDecryptedText(chatId, ciphertext, plaintext)
            ciphertext
        }

    override fun decryptText(chatId: Long, ciphertextJson: String): ByteArray =
        synchronized(chatLock(chatId)) {
            // Own outgoing messages are echoed by MAX. Replayed incoming messages are
            // also served from the Keystore-encrypted local cache after first decrypt.
            store.cachedDecryptedText(chatId, ciphertextJson)?.let { return@synchronized it }
            val address = store.securePeerAddress(chatId)
                ?: error("Нет проверенной Signal-сессии для этого диалога")
            engine.decrypt(address, SignalCiphertextPayload.fromJson(ciphertextJson)).also { plaintext ->
                store.cacheDecryptedText(chatId, ciphertextJson, plaintext)
            }
        }
}
