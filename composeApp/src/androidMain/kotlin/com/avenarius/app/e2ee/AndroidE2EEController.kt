package com.avenarius.app.e2ee

import android.content.Context
import android.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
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

    init {
        // Outgoing upload state is not persisted across process death; its pending
        // content keys must not outlive the temporary encrypted source files.
        store.clearAllPendingMediaKeys()
    }
    private val envelopeJson = Json { ignoreUnknownKeys = true }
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
            // Save the body before consuming the earlier wrapped media-key messages.
            // If the process dies between these operations, history replay reads this
            // local body and can finish unwrapping the media keys without replaying the
            // already-consumed body ciphertext through the Signal ratchet.
            val plaintext =
                store.cachedDecryptedText(chatId, ciphertextJson)
                    ?: run {
                        val address = store.securePeerAddress(chatId)
                            ?: error("Нет проверенной Signal-сессии для этого диалога")
                        engine.decrypt(address, SignalCiphertextPayload.fromJson(ciphertextJson)).also {
                            store.cacheDecryptedText(chatId, ciphertextJson, it)
                        }
                    }
            cacheMediaKeysFromEnvelope(chatId, plaintext)
            plaintext
        }

    /**
     * Unwrap media keys under the same per-chat ratchet lock as the parent body.
     * These Signal messages were encrypted immediately before the parent body,
     * so process them now, in envelope order, before another message can advance
     * the session and evict its bounded skipped-message keys.
     */
    private fun cacheMediaKeysFromEnvelope(chatId: Long, plaintext: ByteArray) {
        val root = envelopeJson.parseToJsonElement(plaintext.decodeToString()).jsonObject
        val media = root["media"]?.jsonArray ?: return
        if (media.isEmpty()) return
        val seenFileIds = mutableSetOf<Long>()
        media.forEach { element ->
            val entry = element.jsonObject
            val fileId = entry["fileId"]?.jsonPrimitive?.longOrNull
                ?: error("Encrypted media reference has no file ID")
            val encodedKey = entry["contentKey"]?.jsonPrimitive?.content
                ?.takeIf { it.isNotBlank() }
                ?: error("Encrypted media reference has no content key")
            require(fileId > 0L && seenFileIds.add(fileId)) {
                "Invalid or duplicate encrypted media file ID"
            }
            val cached = store.loadMediaContentKey(chatId, fileId)
            if (cached != null) {
                cached.fill(0)
            } else {
                val contentKey = Base64.decode(
                    encodedKey,
                    Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
                )
                require(contentKey.size == 32) { "Invalid E2EE media content key" }
                try {
                    store.storeMediaContentKey(chatId, fileId, contentKey)
                } finally {
                    contentKey.fill(0)
                }
            }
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
        store.securePeerAddress(chatId)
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
            store.storePendingMediaKey(handle, encrypted.contentKey)
            return PreparedE2EEMedia(
                content = encrypted.content,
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

    override fun rememberUploadedMediaKey(
        chatId: Long,
        fileId: Long,
        localKeyHandle: String,
    ): String =
        synchronized(chatLock(chatId)) {
            val address = store.securePeerAddress(chatId)
                ?: error("Нет проверенной Signal-сессии для этого диалога")
            val key = store.promotePendingMediaKey(chatId, fileId, localKeyHandle)
            try {
                // The parent body is Signal-encrypted as a whole; the file key is
                // included inside that body, not sent as a separate ratchet message.
                Base64.encodeToString(
                    key,
                    Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
                )
            } finally {
                key.fill(0)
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
            references.forEach { reference ->
                val cached = store.loadMediaContentKey(chatId, reference.fileId)
                if (cached != null) {
                    cached.fill(0)
                } else {
                    val key = Base64.decode(
                        reference.contentKey,
                        Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
                    )
                    require(key.size == 32) { "Invalid E2EE media content key" }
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
        contentKey: String,
        onProgress: ((Float) -> Unit)?,
    ): DecryptedE2EEMedia {
        val key =
            store.loadMediaContentKey(chatId, fileId)
                ?: synchronized(chatLock(chatId)) {
                    val decodedKey = Base64.decode(
                        contentKey,
                        Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
                    )
                    require(decodedKey.size == 32) { "Invalid E2EE media content key" }
                    store.storeMediaContentKey(chatId, fileId, decodedKey)
                    decodedKey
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
