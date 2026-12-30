package com.avenarius.app.e2ee

import android.content.Context
import com.avenarius.app.AndroidStorage
import com.avenarius.app.net.E2EEController
import com.avenarius.app.model.DecryptedE2EEMedia
import com.avenarius.app.model.E2EEMediaKind
import com.avenarius.app.model.E2EEMediaReference
import com.avenarius.app.model.MediaContent
import com.avenarius.app.model.PreparedE2EEMedia
import org.signal.libsignal.protocol.SignalProtocolAddress
import java.util.UUID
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
    private val appContext = context.applicationContext
    private val store = AndroidSignalProtocolStore(appContext)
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

    override suspend fun prepareMediaForUpload(
        chatId: Long,
        content: MediaContent,
        fileName: String,
        mime: String,
        kind: E2EEMediaKind,
        durationSeconds: Int,
    ): PreparedE2EEMedia {
        val address = store.securePeerAddress(chatId)
            ?: error("Для этого диалога не установлена проверенная Signal-сессия")
        val encrypted = AndroidMediaPipeline.encryptForUpload(
            context = appContext,
            chatId = chatId,
            source = content,
            fileName = fileName,
            mime = mime,
            kind = kind,
            durationSeconds = durationSeconds,
        )
        val handle = UUID.randomUUID().toString()
        try {
            val wrapped =
                synchronized(chatLock(chatId)) {
                    store.storePendingMediaKey(handle, encrypted.contentKey)
                    engine.encryptMediaContentKey(address, encrypted.contentKey).toJson()
                }
            return PreparedE2EEMedia(
                content = encrypted.content,
                wrappedContentKey = wrapped,
                localKeyHandle = handle,
            )
        } catch (failure: Throwable) {
            encrypted.contentKey.fill(0)
            encrypted.content.dispose()
            store.discardPendingMediaKey(handle)
            throw failure
        } finally {
            encrypted.contentKey.fill(0)
        }
    }

    override fun rememberUploadedMediaKey(chatId: Long, fileId: Long, localKeyHandle: String) {
        synchronized(chatLock(chatId)) {
            store.promotePendingMediaKey(chatId, fileId, localKeyHandle)
        }
    }

    override fun discardPreparedMedia(prepared: PreparedE2EEMedia) {
        prepared.content.dispose()
        store.discardPendingMediaKey(prepared.localKeyHandle)
    }

    override fun cacheMediaContentKeys(
        chatId: Long,
        references: List<E2EEMediaReference>,
    ) {
        synchronized(chatLock(chatId)) {
            val address = store.securePeerAddress(chatId)
                ?: error("Нет проверенной Signal-сессии для этого диалога")
            references.forEach { reference ->
                val cached = store.loadMediaContentKey(chatId, reference.fileId)
                if (cached != null) {
                    cached.fill(0)
                } else {
                    val key =
                        engine.decryptMediaContentKey(
                            address,
                            SignalCiphertextPayload.fromJson(reference.wrappedContentKey),
                        )
                    try {
                        store.storeMediaContentKey(chatId, reference.fileId, key)
                    } finally {
                        key.fill(0)
                    }
                }
            }
        }
    }

    override suspend fun downloadAndDecryptMedia(
        chatId: Long,
        fileId: Long,
        url: String,
        wrappedContentKey: String,
        onProgress: ((Float) -> Unit)?,
    ): DecryptedE2EEMedia {
        val key =
            store.loadMediaContentKey(chatId, fileId)
                ?: synchronized(chatLock(chatId)) {
                    val address = store.securePeerAddress(chatId)
                        ?: error("Нет проверенной Signal-сессии для этого диалога")
                    engine.decryptMediaContentKey(
                        address,
                        SignalCiphertextPayload.fromJson(wrappedContentKey),
                    ).also { decryptedKey ->
                        store.storeMediaContentKey(chatId, fileId, decryptedKey)
                    }
                }
        try {
            return AndroidMediaPipeline.downloadAndDecrypt(
                context = appContext,
                chatId = chatId,
                url = url,
                contentKey = key,
                onProgress = onProgress,
            )
        } finally {
            key.fill(0)
        }
    }
}
