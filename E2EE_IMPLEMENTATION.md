# MAX SE media E2EE status

**The Android source now connects media encryption to the MAX file upload/download path for manually paired one-to-one E2EE chats. It is still experimental: no successful APK build, two-device interoperability test, captured network audit, or independent security review has been completed.**

## Send path

1. The client creates a fresh cryptographically random 32-byte AES content key for each media object and stores it temporarily under the Android Keystore-encrypted Signal store.
2. The original media bytes and sensitive metadata are streamed into an app-private temporary file and encrypted using AES-256-GCM.
3. The authenticated plaintext inside the encrypted envelope contains the original filename, MIME type, media kind (photo/video/file/voice/video-note), duration, chat ID and original size, followed by the original media bytes.
4. The encrypted object is uploaded through MAX's generic FILE upload path using a generic filename and MIME type. If this upload fails, no Signal media-key message is emitted.
5. After MAX returns the opaque file ID, the client promotes the local content key under that file ID and encrypts the key to the peer through the established Signal session.
6. The parent Signal-encrypted message body carries the opaque file ID and the Signal ciphertext containing its wrapped content key.

## Receive path

1. The E2EE message is decrypted and its file IDs are matched against the outer MAX FILE attachment list.
2. On demand, the client obtains the file URL and downloads ciphertext over HTTPS to app-private cache.
3. The receiver unwraps and stores the file key while parsing the Signal-encrypted parent message, so the ratchet's bounded skipped-message-key cache cannot evict an unopened attachment key. The sender loads its own local Keystore-protected copy.
4. AES-GCM authenticates the complete encrypted object. The chat ID, media metadata and original size are checked.
5. Only after authentication succeeds is the original file reconstructed and copied to the user's Downloads. Decrypted temporary files are deleted after saving or on the next startup if the process was killed.

## What MAX can see

MAX sees a generic FILE attachment, file ID, attachment count, ciphertext size, timestamps, sender/recipient IDs, chat ID and ordinary delivery/read metadata. It does not receive the original filename, MIME type, media kind, duration, content key, caption, or original media bytes in the clear.

The server can still infer approximate original size from ciphertext size and can correlate timing and participants. No traffic-analysis resistance is claimed.

## UI and format limitations

E2EE media currently appears as a generic file row. It is not rendered as an inline photo/video tile and voice/video notes are not played inline. Opening the row downloads, authenticates, decrypts and saves the original file. Uploads and downloads use a whole-file AES-GCM envelope streamed through bounded buffers; they are not resumable or chunked. Interrupted transfers restart from the beginning.

## Failure behaviour

A missing Signal session, missing wrapped key, mismatched file ID, invalid metadata, wrong chat ID, truncated envelope, invalid GCM tag, or non-HTTPS download URL must fail closed. There is no plaintext fallback. Unsupported attachment paths (stickers, polls, bots, reactions, forwarding, groups, multi-device and ordinary calls) remain blocked in E2EE chats.

## Still required

- A successful Android build and tests.
- Two-device pairing and bidirectional text/media interoperability.
- Captured traffic review proving that MAX and its CDN receive ciphertext only.
- Tests for wrong keys, tampered metadata, altered file IDs, duplicate/reordered messages, retries, cancellation, low storage, process death and large media.
- Independent cryptographic/security review before making a production security claim.
