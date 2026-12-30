package com.avenarius.app.model

import io.ktor.utils.io.ByteReadChannel

/** What kind of attachment a [PickedMedia] is (drives upload + preview). */
enum class PickedKind { PHOTO, VIDEO, FILE }

/**
 * The content behind a [PickedMedia], as a *handle* rather than bytes: the file
 * stays where the platform put it and is streamed straight to the server when the
 * message is sent.
 *
 * Holding the bytes instead meant every staged item sat in the heap at the same
 * time, which ran out of memory on a handful of videos or a burst of large photos
 * (`readBytes` → `OutOfMemoryError`).
 *
 * [ByteReadChannel] is Ktor's type simply because that is what both the platform
 * readers and the uploader already speak.
 */
interface MediaContent {
    /** Size in bytes, or -1 when the platform cannot tell. */
    val size: Long

    /**
     * A value Coil can render directly (on Android, the content URI), so previews
     * are decoded at display size instead of at full resolution.
     */
    val previewModel: Any?

    /**
     * Opens a fresh channel over the content. Called once per upload attempt, so
     * a retry re-reads from the source rather than reusing a spent channel.
     */
    fun openChannel(): ByteReadChannel

    /** Releases a temporary file or other resource owned by this content handle. */
    fun dispose() = Unit
}

/**
 * A photo/video/file the user picked (or shared from another app), staged for
 * upload. Not a data class — [content] is a live handle, not a value.
 */
class PickedMedia(
    val content: MediaContent,
    val mime: String,
    val fileName: String,
    val kind: PickedKind,
) {
    /** Size in bytes, or -1 when unknown. */
    val size: Long get() = content.size
}

/**
 * A finished recording, ready to upload.
 *
 * [content] is a handle to the file on disk (never its bytes — see [MediaContent]),
 * so a long recording costs nothing in memory while it waits to be sent.
 */
class RecordedVoice(
    val content: MediaContent,
    val durationSeconds: Int,
)

/** An uploaded attachment, ready to be referenced in a sent message's `attaches`. */
sealed interface OutAttach {
    data class Photo(
        val token: String,
    ) : OutAttach

    data class Video(
        val videoId: Long,
        val token: String,
    ) : OutAttach

    data class File(
        val fileId: Long,
        /** Present only in a secure chat; this value is a Signal ciphertext envelope. */
        val wrappedContentKey: String? = null,
    ) : OutAttach

    /** A voice message: the upload token plus how long it runs. */
    data class Voice(
        val token: String,
        val durationSeconds: Int,
    ) : OutAttach

    /** A round video message (a "video note"), as opposed to a plain video. */
    data class VideoNote(
        val token: String,
        val durationSeconds: Int,
    ) : OutAttach

    /** A new poll: [settings] is the server's bit set (1 anonymous, 2 multiple answers, 4 revote). */
    data class Poll(
        val title: String,
        val answers: List<String>,
        val settings: Int,
    ) : OutAttach

    /** A sticker, by its id: nothing to upload. */
    data class Sticker(
        val stickerId: Long,
    ) : OutAttach
}


/** Original media type kept inside the authenticated encrypted payload. */
enum class E2EEMediaKind { PHOTO, VIDEO, FILE, VOICE, VIDEO_NOTE }

/**
 * A file encrypted locally before it enters the MAX upload path.
 * The random content key itself never crosses this model boundary; only its
 * Signal-encrypted envelope and a handle to a Keystore-protected local copy do.
 */
class PreparedE2EEMedia(
    val content: MediaContent,
    val wrappedContentKey: String,
    val localKeyHandle: String,
)

/** Authenticated media restored locally after downloading and decrypting a secure attachment. */
class DecryptedE2EEMedia(
    val content: MediaContent,
    val fileName: String,
    val mime: String,
)
