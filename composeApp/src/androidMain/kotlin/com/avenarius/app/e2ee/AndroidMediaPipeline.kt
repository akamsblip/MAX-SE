package com.avenarius.app.e2ee

import android.content.Context
import android.net.Uri
import com.avenarius.app.model.DecryptedE2EEMedia
import com.avenarius.app.model.E2EEMediaKind
import com.avenarius.app.model.MediaContent
import io.ktor.utils.io.jvm.javaio.toByteReadChannel
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URL
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.CipherOutputStream
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HttpsURLConnection

/**
 * Streaming attachment envelope. Plaintext metadata is prefixed inside the
 * AEAD ciphertext; the server sees only a generic .bin object and its byte size.
 *
 * Envelope: "MXM1" || 96-bit nonce || AES-256-GCM(
 *   uint32 metadataLength || UTF-8 metadata JSON || original bytes
 * )
 *
 * The chat ID is authenticated as AAD, so copying a blob into another chat makes
 * authentication fail. No entire media object is ever materialised in a ByteArray.
 */
internal object AndroidMediaPipeline {
    private val magic = byteArrayOf(0x4d, 0x58, 0x4d, 0x31) // MXM1
    private const val nonceBytes = 12
    private const val tagBits = 128
    private const val keyBytes = 32
    private const val maxMetadataBytes = 64 * 1024
    private const val bufferBytes = 128 * 1024
    private val random = SecureRandom()
    private val json = Json { ignoreUnknownKeys = false }

    @Serializable
    private data class MediaHeader(
        val version: Int = 1,
        val chatId: Long,
        val fileName: String,
        val mime: String,
        val kind: String,
        val durationSeconds: Int,
        val originalSize: Long,
    )

    internal data class EncryptedFile(
        val content: MediaContent,
        val contentKey: ByteArray,
    )

    suspend fun encryptForUpload(
        context: Context,
        chatId: Long,
        source: MediaContent,
        fileName: String,
        mime: String,
        kind: E2EEMediaKind,
        durationSeconds: Int,
    ): EncryptedFile =
        withContext(Dispatchers.IO) {
            require(chatId != 0L) { "E2EE media requires a direct chat" }
            require(durationSeconds >= 0) { "Invalid media duration" }
            val contentKey = MediaCipher.newContentKey()
            val target = File.createTempFile("maxse_encrypted_", ".mxm", context.cacheDir)
            try {
                val header =
                    MediaHeader(
                        chatId = chatId,
                        fileName = fileName,
                        mime = normalizeMime(mime),
                        kind = kind.name,
                        durationSeconds = durationSeconds,
                        originalSize = source.size,
                    )
                val headerBytes = json.encodeToString(MediaHeader.serializer(), header).encodeToByteArray()
                require(headerBytes.size in 1..maxMetadataBytes) { "Media metadata is too large" }

                val nonce = ByteArray(nonceBytes).also(random::nextBytes)
                val cipher = createCipher(Cipher.ENCRYPT_MODE, contentKey, nonce, chatId)
                FileOutputStream(target).use { rawOutput ->
                    rawOutput.write(magic)
                    rawOutput.write(nonce)
                    CipherOutputStream(rawOutput, cipher).use { encryptedOutput ->
                        // Do not close DataOutputStream separately: closing it would
                        // finalise GCM twice when the outer CipherOutputStream closes.
                        val dataOutput = DataOutputStream(encryptedOutput)
                        dataOutput.writeInt(headerBytes.size)
                        dataOutput.write(headerBytes)
                        source.openChannel().toInputStream().use { input ->
                            copyCancellable(input, dataOutput)
                        }
                        dataOutput.flush()
                    }
                }
                EncryptedFile(
                    content = AndroidFileMediaContent(target, deleteOnDispose = true),
                    contentKey = contentKey,
                )
            } catch (failure: Throwable) {
                contentKey.fill(0)
                target.delete()
                throw failure
            }
        }

    suspend fun downloadAndDecrypt(
        context: Context,
        chatId: Long,
        url: String,
        contentKey: ByteArray,
        onProgress: ((Float) -> Unit)?,
    ): DecryptedE2EEMedia =
        withContext(Dispatchers.IO) {
            require(contentKey.size == keyBytes) { "Invalid media content key" }
            val encryptedFile = File.createTempFile("maxse_download_", ".mxm", context.cacheDir)
            val decryptedPayload = File.createTempFile("maxse_payload_", ".tmp", context.cacheDir)
            val restoredFile = File.createTempFile("maxse_restored_", ".media", context.cacheDir)
            try {
                downloadCiphertext(url, encryptedFile, onProgress)
                val header = decryptToPrivateFile(encryptedFile, decryptedPayload, contentKey, chatId)
                require(header.version == 1) { "Unsupported encrypted media version" }
                require(header.chatId == chatId) { "Encrypted media belongs to another chat" }

                DataInputStream(FileInputStream(decryptedPayload)).use { input ->
                    val metadataLength = input.readInt()
                    require(metadataLength in 1..maxMetadataBytes) { "Invalid encrypted media metadata length" }
                    val metadataBytes = ByteArray(metadataLength)
                    input.readFully(metadataBytes)
                    val verifiedHeader = json.decodeFromString<MediaHeader>(metadataBytes.decodeToString())
                    require(verifiedHeader == header) { "Encrypted media header changed during verification" }
                    FileOutputStream(restoredFile).use { output -> copyCancellable(input, output) }
                }

                require(header.kind in E2EEMediaKind.entries.map { it.name }) {
                    "Unsupported encrypted media kind"
                }
                require(header.durationSeconds >= 0 && header.originalSize >= -1L) {
                    "Invalid encrypted media metadata"
                }
                if (header.originalSize >= 0L) {
                    require(restoredFile.length() == header.originalSize) {
                        "Decrypted media size does not match its authenticated metadata"
                    }
                }
                val safeName = safeFileName(header.fileName)
                val safeMime = normalizeMime(header.mime)
                DecryptedE2EEMedia(
                    content = AndroidFileMediaContent(restoredFile, deleteOnDispose = true),
                    fileName = safeName,
                    mime = safeMime,
                )
            } catch (failure: Throwable) {
                restoredFile.delete()
                throw failure
            } finally {
                encryptedFile.delete()
                decryptedPayload.delete()
            }
        }

    private suspend fun downloadCiphertext(
        url: String,
        target: File,
        onProgress: ((Float) -> Unit)?,
    ) {
        val parsed = URL(url)
        require(parsed.protocol.equals("https", ignoreCase = true)) {
            "Refusing non-HTTPS E2EE media URL"
        }
        val connection = parsed.openConnection() as? HttpsURLConnection
            ?: error("E2EE media requires HTTPS")
        connection.connectTimeout = 30_000
        connection.readTimeout = 120_000
        connection.instanceFollowRedirects = true
        try {
            connection.connect()
            require(connection.url.protocol.equals("https", ignoreCase = true)) {
                "E2EE media redirect downgraded from HTTPS"
            }
            val total = connection.contentLengthLong
            connection.inputStream.use { input ->
                FileOutputStream(target).use { output ->
                    copyCancellable(input, output, total, onProgress)
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun decryptToPrivateFile(
        encryptedFile: File,
        plaintextFile: File,
        contentKey: ByteArray,
        chatId: Long,
    ): MediaHeader {
        FileInputStream(encryptedFile).use { input ->
            val receivedMagic = ByteArray(magic.size)
            readFully(input, receivedMagic)
            require(receivedMagic.contentEquals(magic)) { "Unsupported E2EE media envelope" }
            val nonce = ByteArray(nonceBytes)
            readFully(input, nonce)
            val cipher = createCipher(Cipher.DECRYPT_MODE, contentKey, nonce, chatId)
            FileOutputStream(plaintextFile).use { output ->
                val buffer = ByteArray(bufferBytes)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    val plaintext = cipher.update(buffer, 0, count)
                    if (plaintext != null && plaintext.isNotEmpty()) output.write(plaintext)
                }
                // GCM authenticates the complete file here. Unauthenticated plaintext
                // stays in app-private cache and is never exposed or copied to Downloads.
                val finalBytes = cipher.doFinal()
                if (finalBytes.isNotEmpty()) output.write(finalBytes)
            }
        }
        DataInputStream(FileInputStream(plaintextFile)).use { input ->
            val length = input.readInt()
            require(length in 1..maxMetadataBytes) { "Invalid encrypted media metadata length" }
            val bytes = ByteArray(length)
            input.readFully(bytes)
            return json.decodeFromString(bytes.decodeToString())
        }
    }

    private fun createCipher(
        mode: Int,
        contentKey: ByteArray,
        nonce: ByteArray,
        chatId: Long,
    ): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(contentKey, "AES"), GCMParameterSpec(tagBits, nonce))
            updateAAD(ByteBuffer.allocate(magic.size + 8).put(magic).putLong(chatId).array())
        }

    private suspend fun copyCancellable(
        input: InputStream,
        output: java.io.OutputStream,
        totalBytes: Long = -1L,
        onProgress: ((Float) -> Unit)? = null,
    ) {
        val buffer = ByteArray(bufferBytes)
        var copied = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            output.write(buffer, 0, count)
            copied += count
            if (onProgress != null && totalBytes > 0L) {
                onProgress((copied.toFloat() / totalBytes).coerceIn(0f, 1f))
            }
        }
        output.flush()
    }

    private fun readFully(
        input: InputStream,
        target: ByteArray,
    ) {
        var offset = 0
        while (offset < target.size) {
            val count = input.read(target, offset, target.size - offset)
            if (count < 0) error("Truncated E2EE media envelope")
            offset += count
        }
    }

    private fun safeFileName(input: String): String =
        input
            .trim()
            .replace('/', '_')
            .replace('\\\\', '_')
            .filter { it.code >= 0x20 }
            .trim()
            .take(180)
            .ifBlank { "attachment.bin" }

    private fun normalizeMime(input: String): String =
        input.takeIf {
            it.length <= 127 &&
                it.matches(Regex("[A-Za-z0-9][A-Za-z0-9!#$&^_.+-]{0,63}/[A-Za-z0-9][A-Za-z0-9!#$&^_.+-]{0,63}"))
        } ?: "application/octet-stream"
}

/** File-backed, repeatable [MediaContent] used only for app-private encrypted/plain temp files. */
internal class AndroidFileMediaContent(
    private val file: File,
    private val deleteOnDispose: Boolean,
) : MediaContent {
    override val size: Long get() = file.length()
    override val previewModel: Any? get() = Uri.fromFile(file)

    override fun openChannel() =
        FileInputStream(file).toByteReadChannel()

    override fun dispose() {
        if (deleteOnDispose) file.delete()
    }
}
