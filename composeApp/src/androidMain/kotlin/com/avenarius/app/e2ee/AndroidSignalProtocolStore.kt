package com.avenarius.app.e2ee

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.groups.state.SenderKeyRecord
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidKeyIdException
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.NoSessionException
import org.signal.libsignal.protocol.ReusedBaseKeyException
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.state.IdentityKeyStore
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SessionRecord
import org.signal.libsignal.protocol.state.SignalProtocolStore
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.libsignal.protocol.util.KeyHelper

/**
 * Durable Signal Protocol store.
 *
 * Every serialized identity, session, pre-key and sender-key record is encrypted
 * with an Android Keystore AES-256-GCM key before it is written to private
 * SharedPreferences. The Keystore key itself is non-exportable.
 *
 * Peer identities are NOT trusted on first use. A caller must compare the
 * complete identity-key fingerprint with the peer through an authenticated
 * out-of-band channel and explicitly call [pinPeerIdentity].
 */
class AndroidSignalProtocolStore(context: Context) : SignalProtocolStore {
    private val preferences = context.applicationContext.getSharedPreferences(
        "maxse_signal_protocol_v1",
        Context.MODE_PRIVATE
    )
    private val monitor = Any()
    private val random = SecureRandom()
    private val keyAlias = "maxse.signal.protocol.storage.v1"
    @Volatile private var activeLocalUserId: Long? = null
    @Volatile private var cachedIdentityUserId: Long? = null
    @Volatile private var cachedIdentityKeyPair: IdentityKeyPair? = null
    @Volatile private var cachedRegistrationUserId: Long? = null
    @Volatile private var cachedRegistrationId: Int? = null

    companion object {
        private const val IDENTITY_KEY_PREFIX = "local.identity."
        private const val REGISTRATION_KEY_PREFIX = "local.registration."
        private const val TRUST_PREFIX = "peer.trusted."
        private const val SESSION_PREFIX = "session."
        private const val PREKEY_PREFIX = "prekey."
        private const val SIGNED_PREKEY_PREFIX = "signed-prekey."
        private const val KYBER_PREKEY_PREFIX = "kyber-prekey."
        private const val SENDER_KEY_PREFIX = "sender-key."
    }

    private fun storageKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null)
        if (existing is SecretKey) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun seal(name: String, plaintext: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, storageKey())
        cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
        val encrypted = cipher.doFinal(plaintext)
        val packed = ByteBuffer.allocate(cipher.iv.size + encrypted.size)
            .put(cipher.iv)
            .put(encrypted)
            .array()
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    private fun open(name: String, encoded: String): ByteArray {
        val packed = Base64.decode(encoded, Base64.NO_WRAP)
        require(packed.size >= 12 + 16) { "Stored Signal record is truncated" }
        val nonce = packed.copyOfRange(0, 12)
        val encrypted = packed.copyOfRange(12, packed.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, storageKey(), GCMParameterSpec(128, nonce))
        cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(encrypted)
    }

    /** Every protocol record is isolated by the currently active MAX account. */
    private fun accountPrefix(): String = "account." + requireLocalUserId() + "."

    private fun scopedName(name: String): String = accountPrefix() + name

    private fun readBytes(name: String): ByteArray? {
        val storageName = scopedName(name)
        val value = preferences.getString(storageName, null) ?: return null
        return open(storageName, value)
    }

    private fun writeBytes(name: String, value: ByteArray) {
        val storageName = scopedName(name)
        val stored = seal(storageName, value)
        check(preferences.edit().putString(storageName, stored).commit()) {
            "Could not persist Signal protocol state"
        }
    }

    private fun removeValue(name: String) {
        check(preferences.edit().remove(scopedName(name)).commit()) {
            "Could not remove Signal protocol state"
        }
    }

    private fun encode(value: ByteArray): String =
        Base64.encodeToString(value, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    private fun addressSuffix(address: SignalProtocolAddress): String =
        encode(address.name.toByteArray(Charsets.UTF_8)) + "." + address.deviceId

    private fun sessionKey(address: SignalProtocolAddress): String =
        SESSION_PREFIX + addressSuffix(address)

    private fun trustedKey(address: SignalProtocolAddress): String =
        TRUST_PREFIX + addressSuffix(address)

    private fun nextRecordId(prefix: String, contains: (Int) -> Boolean): Int {
        repeat(128) {
            val candidate = random.nextInt(0x00FFFFFF)
            if (!contains(candidate) && !preferences.contains(scopedName(prefix + candidate))) return candidate
        }
        error("Could not allocate a unique Signal pre-key ID")
    }

    /** Set after the MAX account is resolved during sync; never use a chat ID alone as identity. */
    fun setLocalUserId(userId: Long) {
        require(userId > 0L) { "Local MAX user ID must be positive" }
        activeLocalUserId = userId
    }

    fun clearLocalUserId() {
        activeLocalUserId = null
    }

    fun requireCurrentLocalUserId(userId: Long) {
        require(activeLocalUserId == userId) {
            "Не удалось однозначно определить ID текущего аккаунта MAX; сопряжение отключено"
        }
    }

    private fun requireLocalUserId(): Long =
        activeLocalUserId ?: error("MAX account ID has not been initialized")

    private fun identityKeyName(userId: Long): String = IDENTITY_KEY_PREFIX + userId

    private fun registrationKeyName(userId: Long): String = REGISTRATION_KEY_PREFIX + userId

    override fun getIdentityKeyPair(): IdentityKeyPair = synchronized(monitor) {
        val userId = requireLocalUserId()
        if (cachedIdentityUserId == userId) {
            cachedIdentityKeyPair?.let { return@synchronized it }
        }
        val keyName = identityKeyName(userId)
        val stored = readBytes(keyName)
        val identity = if (stored == null) {
            IdentityKeyPair.generate().also { writeBytes(keyName, it.serialize()) }
        } else {
            IdentityKeyPair(stored)
        }
        cachedIdentityUserId = userId
        cachedIdentityKeyPair = identity
        identity
    }

    override fun getLocalRegistrationId(): Int = synchronized(monitor) {
        val userId = requireLocalUserId()
        if (cachedRegistrationUserId == userId) {
            cachedRegistrationId?.let { return@synchronized it }
        }
        val keyName = registrationKeyName(userId)
        val stored = readBytes(keyName)
        val registrationId = if (stored == null) {
            KeyHelper.generateRegistrationId(false).also {
                writeBytes(keyName, ByteBuffer.allocate(4).putInt(it).array())
            }
        } else {
            require(stored.size == 4) { "Invalid stored Signal registration ID" }
            ByteBuffer.wrap(stored).int
        }
        cachedRegistrationUserId = userId
        cachedRegistrationId = registrationId
        registrationId
    }

    fun localIdentityFingerprint(): String = getIdentityKeyPair().publicKey.fingerprint

    /**
     * Pins a peer key only after the caller has independently checked its complete
     * hexadecimal fingerprint against the peer. The comparison is exact after
     * removing visual separators and whitespace.
     */
    fun pinPeerIdentity(
        address: SignalProtocolAddress,
        candidate: IdentityKey,
        fingerprintConfirmedOutOfBand: String
    ) = synchronized(monitor) {
        val expected = fingerprintConfirmedOutOfBand
            .filterNot { it.isWhitespace() || it == ':' || it == '-' }
            .lowercase()
        val actual = candidate.fingerprint
            .filterNot { it.isWhitespace() || it == ':' || it == '-' }
            .lowercase()
        require(expected.isNotEmpty() && expected == actual) {
            "Peer fingerprint does not match the key being pinned"
        }

        val name = trustedKey(address)
        val existing = readBytes(name)
        require(existing == null || existing.contentEquals(candidate.serialize())) {
            "Peer identity changed. Verify the new fingerprint explicitly before replacing it."
        }
        writeBytes(name, candidate.serialize())
    }

    /**
     * Explicitly accepts a verified replacement identity and invalidates the old
     * session. Both the old and new fingerprints must be confirmed by the caller.
     */
    fun replacePinnedPeerIdentity(
        address: SignalProtocolAddress,
        candidate: IdentityKey,
        previousFingerprintConfirmedOutOfBand: String,
        newFingerprintConfirmedOutOfBand: String
    ) = synchronized(monitor) {
        val name = trustedKey(address)
        val previous = readBytes(name) ?: error("No previously pinned peer identity")
        val previousIdentity = IdentityKey(previous)
        val previousConfirmed = previousFingerprintConfirmedOutOfBand
            .filterNot { it.isWhitespace() || it == ':' || it == '-' }
            .lowercase()
        require(previousConfirmed == previousIdentity.fingerprint.lowercase()) {
            "Previous peer fingerprint confirmation failed"
        }
        val newConfirmed = newFingerprintConfirmedOutOfBand
            .filterNot { it.isWhitespace() || it == ':' || it == '-' }
            .lowercase()
        require(newConfirmed == candidate.fingerprint.lowercase()) {
            "New peer fingerprint confirmation failed"
        }
        writeBytes(name, candidate.serialize())
        deleteSession(address)
    }

    override fun saveIdentity(
        address: SignalProtocolAddress,
        identityKey: IdentityKey
    ): IdentityKeyStore.IdentityChange = synchronized(monitor) {
        val pinned = readBytes(trustedKey(address))
        if (pinned != null && pinned.contentEquals(identityKey.serialize())) {
            IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED
        } else {
            // Never silently replace a pinned key or trust a first-seen identity.
            IdentityKeyStore.IdentityChange.REPLACED_EXISTING
        }
    }

    override fun isTrustedIdentity(
        address: SignalProtocolAddress,
        identityKey: IdentityKey,
        direction: IdentityKeyStore.Direction
    ): Boolean = synchronized(monitor) {
        val pinned = readBytes(trustedKey(address)) ?: return@synchronized false
        pinned.contentEquals(identityKey.serialize())
    }

    override fun getIdentity(address: SignalProtocolAddress): IdentityKey? = synchronized(monitor) {
        readBytes(trustedKey(address))?.let { IdentityKey(it) }
    }

    override fun loadPreKey(preKeyId: Int): PreKeyRecord = synchronized(monitor) {
        val raw = readBytes(PREKEY_PREFIX + preKeyId)
            ?: throw InvalidKeyIdException("Unknown local pre-key ID: " + preKeyId)
        PreKeyRecord(raw)
    }

    override fun storePreKey(preKeyId: Int, record: PreKeyRecord) = synchronized(monitor) {
        writeBytes(PREKEY_PREFIX + preKeyId, record.serialize())
    }

    override fun containsPreKey(preKeyId: Int): Boolean = synchronized(monitor) {
        preferences.contains(scopedName(PREKEY_PREFIX + preKeyId))
    }

    override fun removePreKey(preKeyId: Int) = synchronized(monitor) {
        removeValue(PREKEY_PREFIX + preKeyId)
    }

    override fun loadSession(address: SignalProtocolAddress): SessionRecord = synchronized(monitor) {
        val raw = readBytes(sessionKey(address))
        if (raw == null) SessionRecord() else SessionRecord(raw)
    }

    override fun loadExistingSessions(addresses: MutableList<SignalProtocolAddress>): MutableList<SessionRecord> =
        synchronized(monitor) {
            addresses.map { address ->
                val raw = readBytes(sessionKey(address))
                    ?: throw NoSessionException(address, "No Signal session for " + address)
                SessionRecord(raw)
            }.toMutableList()
        }

    override fun getSubDeviceSessions(name: String): MutableList<Int> = synchronized(monitor) {
        val encodedName = encode(name.toByteArray(Charsets.UTF_8))
        preferences.all.keys
            .filter { it.startsWith(scopedName(SESSION_PREFIX + encodedName + ".")) }
            .mapNotNull { it.substringAfterLast('.').toIntOrNull() }
            .filter { it != 1 }
            .distinct()
            .sorted()
            .toMutableList()
    }

    override fun storeSession(address: SignalProtocolAddress, record: SessionRecord) = synchronized(monitor) {
        writeBytes(sessionKey(address), record.serialize())
    }

    override fun containsSession(address: SignalProtocolAddress): Boolean = synchronized(monitor) {
        preferences.contains(scopedName(sessionKey(address)))
    }

    override fun deleteSession(address: SignalProtocolAddress) = synchronized(monitor) {
        removeValue(sessionKey(address))
    }

    override fun deleteAllSessions(name: String) = synchronized(monitor) {
        val encodedName = encode(name.toByteArray(Charsets.UTF_8))
        val keys = preferences.all.keys.filter { it.startsWith(scopedName(SESSION_PREFIX + encodedName + ".")) }
        val editor = preferences.edit()
        keys.forEach(editor::remove)
        check(editor.commit()) { "Could not remove Signal sessions" }
    }

    override fun loadSignedPreKey(signedPreKeyId: Int): SignedPreKeyRecord = synchronized(monitor) {
        val raw = readBytes(SIGNED_PREKEY_PREFIX + signedPreKeyId)
            ?: throw InvalidKeyIdException("Unknown local signed pre-key ID: " + signedPreKeyId)
        SignedPreKeyRecord(raw)
    }

    override fun loadSignedPreKeys(): MutableList<SignedPreKeyRecord> = synchronized(monitor) {
        preferences.all.keys
            .filter { it.startsWith(scopedName(SIGNED_PREKEY_PREFIX)) }
            .mapNotNull { key ->
                readBytes(key.removePrefix(accountPrefix()))?.let(::SignedPreKeyRecord)
            }
            .toMutableList()
    }

    override fun storeSignedPreKey(signedPreKeyId: Int, record: SignedPreKeyRecord) = synchronized(monitor) {
        writeBytes(SIGNED_PREKEY_PREFIX + signedPreKeyId, record.serialize())
    }

    override fun containsSignedPreKey(signedPreKeyId: Int): Boolean = synchronized(monitor) {
        preferences.contains(scopedName(SIGNED_PREKEY_PREFIX + signedPreKeyId))
    }

    override fun removeSignedPreKey(signedPreKeyId: Int) = synchronized(monitor) {
        removeValue(SIGNED_PREKEY_PREFIX + signedPreKeyId)
        val usedKeys =
            preferences.all.keys.filter { key ->
                if (!key.startsWith(scopedName("kyber-used."))) return@filter false
                val parts = key.removePrefix(accountPrefix()).split('.', limit = 4)
                parts.size == 4 && parts[0] == "kyber-used" && parts[2] == signedPreKeyId.toString()
            }
        val editor = preferences.edit()
        usedKeys.forEach(editor::remove)
        check(editor.commit()) { "Could not clear consumed Kyber-key markers" }
    }

    override fun loadKyberPreKey(kyberPreKeyId: Int): KyberPreKeyRecord = synchronized(monitor) {
        val raw = readBytes(KYBER_PREKEY_PREFIX + kyberPreKeyId)
            ?: throw InvalidKeyIdException("Unknown local Kyber pre-key ID: " + kyberPreKeyId)
        KyberPreKeyRecord(raw)
    }

    override fun loadKyberPreKeys(): MutableList<KyberPreKeyRecord> = synchronized(monitor) {
        preferences.all.keys
            .filter { it.startsWith(scopedName(KYBER_PREKEY_PREFIX)) }
            .mapNotNull { key ->
                readBytes(key.removePrefix(accountPrefix()))?.let(::KyberPreKeyRecord)
            }
            .toMutableList()
    }

    override fun storeKyberPreKey(kyberPreKeyId: Int, record: KyberPreKeyRecord) = synchronized(monitor) {
        writeBytes(KYBER_PREKEY_PREFIX + kyberPreKeyId, record.serialize())
    }

    override fun containsKyberPreKey(kyberPreKeyId: Int): Boolean = synchronized(monitor) {
        preferences.contains(scopedName(KYBER_PREKEY_PREFIX + kyberPreKeyId))
    }

    override fun markKyberPreKeyUsed(
        kyberPreKeyId: Int,
        signedPreKeyId: Int,
        baseKey: org.signal.libsignal.protocol.ecc.ECPublicKey
    ) = synchronized(monitor) {
        val marker = "kyber-used." + kyberPreKeyId + "." + signedPreKeyId + "." +
            encode(baseKey.serialize())
        if (preferences.contains(scopedName(marker))) throw ReusedBaseKeyException()
        writeBytes(marker, byteArrayOf(1))
    }

    override fun storeSenderKey(
        sender: SignalProtocolAddress,
        distributionId: UUID,
        record: SenderKeyRecord
    ) = synchronized(monitor) {
        val key = SENDER_KEY_PREFIX + addressSuffix(sender) + "." + distributionId
        writeBytes(key, record.serialize())
    }

    override fun loadSenderKey(
        sender: SignalProtocolAddress,
        distributionId: UUID
    ): SenderKeyRecord? = synchronized(monitor) {
        val key = SENDER_KEY_PREFIX + addressSuffix(sender) + "." + distributionId
        readBytes(key)?.let(::SenderKeyRecord)
    }

    /**
     * Creates a fresh PQXDH public bundle. Private pre-key material is retained
     * in this encrypted local store; only this bundle's public fields should be
     * exported to the peer.
     */
    fun createPublicPreKeyBundle(deviceId: Int = 1): SignalPreKeyBundlePayload = synchronized(monitor) {
        require(deviceId in 1..127) { "Signal device ID must be between 1 and 127" }
        val identity = getIdentityKeyPair()
        val preKeyId = nextRecordId(PREKEY_PREFIX, ::containsPreKey)
        val preKeyPair = ECKeyPair.generate()
        storePreKey(preKeyId, PreKeyRecord(preKeyId, preKeyPair))

        val signedPreKeyId = nextRecordId(SIGNED_PREKEY_PREFIX, ::containsSignedPreKey)
        val signedPreKeyPair = ECKeyPair.generate()
        val signedPreKeySignature = identity.privateKey.calculateSignature(signedPreKeyPair.publicKey.serialize())
        storeSignedPreKey(
            signedPreKeyId,
            SignedPreKeyRecord(signedPreKeyId, System.currentTimeMillis(), signedPreKeyPair, signedPreKeySignature)
        )

        val kyberPreKeyId = nextRecordId(KYBER_PREKEY_PREFIX, ::containsKyberPreKey)
        val kyberKeyPair = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
        val kyberSignature = identity.privateKey.calculateSignature(kyberKeyPair.publicKey.serialize())
        storeKyberPreKey(
            kyberPreKeyId,
            KyberPreKeyRecord(kyberPreKeyId, System.currentTimeMillis(), kyberKeyPair, kyberSignature)
        )

        SignalPreKeyBundlePayload(
            registrationId = getLocalRegistrationId(),
            deviceId = deviceId,
            preKeyId = preKeyId,
            preKeyPublic = encode(preKeyPair.publicKey.serialize()),
            signedPreKeyId = signedPreKeyId,
            signedPreKeyPublic = encode(signedPreKeyPair.publicKey.serialize()),
            signedPreKeySignature = encode(signedPreKeySignature),
            identityKey = encode(identity.publicKey.serialize()),
            kyberPreKeyId = kyberPreKeyId,
            kyberPreKeyPublic = encode(kyberKeyPair.publicKey.serialize()),
            kyberPreKeySignature = encode(kyberSignature)
        )
    }
    /**
     * Returns a stable public PQXDH bundle for one peer. Each peer gets distinct
     * one-time EC and Kyber pre-keys; the private records remain encrypted locally.
     */
    fun localPublicBundleForPeer(peerUserId: Long): SignalPreKeyBundlePayload = synchronized(monitor) {
        require(peerUserId > 0) { "Peer MAX user ID must be positive" }
        val key = "outgoing.public-bundle." + requireLocalUserId() + "." + peerUserId
        val cached = readBytes(key)
        if (cached != null) {
            SignalPreKeyBundlePayload.fromJson(String(cached, Charsets.UTF_8))
        } else {
            val bundle = createPublicPreKeyBundle()
            writeBytes(key, bundle.toJson().toByteArray(Charsets.UTF_8))
            bundle
        }
    }

    /** Mark a 1:1 MAX dialog as secure only after its Signal session was established. */
    fun bindSecureChat(
        chatId: Long,
        localUserId: Long,
        peerUserId: Long,
        deviceId: Int
    ) = synchronized(monitor) {
        require(localUserId == requireLocalUserId()) { "Secure chat belongs to another local account" }
        require(chatId != 0L) { "Saved messages cannot be an E2EE conversation" }
        require(peerUserId > 0) { "Peer MAX user ID must be positive" }
        require(deviceId in 1..127) { "Signal device ID must be between 1 and 127" }
        val encoded =
            ByteBuffer.allocate(20)
                .putLong(localUserId)
                .putLong(peerUserId)
                .putInt(deviceId)
                .array()
        writeBytes("secure-chat." + chatId, encoded)
    }

    /**
     * A legacy mapping that lacks the local account ID remains fail-closed.
     * New mappings are active only for the account that explicitly paired them.
     */
    fun isSecureChat(chatId: Long): Boolean = synchronized(monitor) {
        val logicalName = "secure-chat." + chatId
        val activeId = activeLocalUserId
        if (activeId == null) {
            return@synchronized preferences.all.keys.any {
                it == logicalName || it.endsWith("." + logicalName)
            }
        }
        val currentName = "account." + activeId + "." + logicalName
        if (!preferences.contains(currentName)) {
            // Legacy unscoped records are deliberately kept fail-closed.
            return@synchronized preferences.contains(logicalName)
        }
        val raw = runCatching { readBytes(logicalName) }.getOrNull() ?: return@synchronized true
        if (raw.size != 20) return@synchronized true
        ByteBuffer.wrap(raw).long == activeId
    }

    /** Returns the pinned remote identity address for a secure chat, or null if not paired. */
    fun securePeerAddress(chatId: Long): SignalProtocolAddress? = synchronized(monitor) {
        val raw = readBytes("secure-chat." + chatId) ?: return@synchronized null
        require(raw.size == 20) { "Secure chat requires re-pairing with an account-bound mapping" }
        val buffer = ByteBuffer.wrap(raw)
        val storedLocalId = buffer.long
        val peerId = buffer.long
        val deviceId = buffer.int
        require(storedLocalId == requireLocalUserId()) { "Secure chat belongs to another local account" }
        require(peerId > 0 && deviceId in 1..127) { "Invalid secure-chat peer mapping" }
        SignalProtocolAddress(peerId.toString(), deviceId)
    }

    fun peerIdentityFingerprint(chatId: Long): String? = synchronized(monitor) {
        val address = securePeerAddress(chatId) ?: return@synchronized null
        readBytes(trustedKey(address))?.let { IdentityKey(it).fingerprint }
    }

    /**
     * Keep a Keystore-encrypted local copy of successfully decrypted text. This
     * handles own outgoing echoes and already-processed incoming messages in history.
     */
    fun cacheDecryptedText(
        chatId: Long,
        ciphertextJson: String,
        plaintext: ByteArray
    ) = synchronized(monitor) {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(ciphertextJson.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val prefix = "cached-decrypted-text." + requireLocalUserId() + "." + chatId + "."
        writeBytes(prefix + digest, plaintext)
        // Bound storage growth; every cached value remains authenticated/encrypted.
        val keys = preferences.all.keys.filter { it.startsWith(scopedName(prefix)) }.sorted()
        if (keys.size > 5000) {
            val editor = preferences.edit()
            keys.take(keys.size - 5000).forEach(editor::remove)
            check(editor.commit()) { "Could not trim local encrypted message cache" }
        }
    }

    fun cachedDecryptedText(chatId: Long, ciphertextJson: String): ByteArray? = synchronized(monitor) {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(ciphertextJson.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        readBytes("cached-decrypted-text." + requireLocalUserId() + "." + chatId + "." + digest)
    }

    /** Store a pending per-file content key before uploading the encrypted blob. */
    fun storePendingMediaKey(handle: String, contentKey: ByteArray) = synchronized(monitor) {
        require(handle.matches(Regex("[0-9a-fA-F-]{36}"))) { "Invalid pending media-key handle" }
        require(contentKey.size == 32) { "Media content key must be 256 bits" }
        writeBytes("pending-media-key." + handle, contentKey)
    }

    /** Commit the local copy of an uploaded content key under its MAX file identifier. */
    fun promotePendingMediaKey(
        chatId: Long,
        fileId: Long,
        handle: String,
    ): ByteArray = synchronized(monitor) {
        require(chatId != 0L && fileId > 0L) { "Invalid secure media reference" }
        val key = readBytes("pending-media-key." + handle)
            ?: error("Pending media key is missing")
        require(key.size == 32) { "Stored media content key is invalid" }
        writeBytes("media-content-key." + chatId + "." + fileId, key)
        removeValue("pending-media-key." + handle)
        key
    }

    fun discardPendingMediaKey(handle: String) = synchronized(monitor) {
        if (handle.matches(Regex("[0-9a-fA-F-]{36}"))) {
            removeValue("pending-media-key." + handle)
        }
    }

    /** Pending uploads are process-local; after a process restart their temp files are gone. */
    fun clearAllPendingMediaKeys() = synchronized(monitor) {
        val staleKeys =
            preferences.all.keys.filter { key ->
                key.startsWith("account.") && ".pending-media-key." in key
            }
        if (staleKeys.isNotEmpty()) {
            val editor = preferences.edit()
            staleKeys.forEach(editor::remove)
            check(editor.commit()) { "Could not clear abandoned media keys" }
        }
    }

    fun storeMediaContentKey(chatId: Long, fileId: Long, contentKey: ByteArray) = synchronized(monitor) {
        require(chatId != 0L && fileId > 0L) { "Invalid secure media reference" }
        require(contentKey.size == 32) { "Media content key must be 256 bits" }
        writeBytes("media-content-key." + chatId + "." + fileId, contentKey)
    }

    fun loadMediaContentKey(chatId: Long, fileId: Long): ByteArray? = synchronized(monitor) {
        readBytes("media-content-key." + chatId + "." + fileId)
    }

}
