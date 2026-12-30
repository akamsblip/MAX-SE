# MAX SE — E2EE implementation status

**Status: experimental Android one-to-one E2EE for text and file-backed media is integrated in source, but the current branch has not been built or tested between two independent devices and has not received an independent security review. Do not treat it as production-ready secure messaging.**

## Integrated path

- Official Signal libsignal Android artifacts are pinned to 0.86.5.
- AndroidSignalProtocolStore implements Signal identity, session, EC pre-key, signed-pre-key, Kyber pre-key, and sender-key storage. Serialized protocol state and per-media content keys are encrypted with AES-GCM under a non-exportable Android Keystore key.
- The Android client creates public PQXDH pre-key bundles. Private pre-key records remain on the originating device. Bundle exchange is manual; no MAX-server key directory is used.
- Peer identity is not trusted on first use. Each participant must exchange a public bundle and compare the entire libsignal identity-key hex fingerprint through a separate trusted channel. The shown fingerprint is not Signal's numeric safety number.
- SignalProtocolEngine establishes Signal sessions and encrypts/decrypts Signal ciphertext envelopes.
- MaxClient sends text, formatting, reply reference, and media content-key references inside one versioned Signal envelope. The MAX transport receives MAXSE1 plus ciphertext; it does not receive text, formatting, original filename, original MIME type, original media type, duration, or the media key.
- Incoming envelopes are decrypted and validated before normal message models are created. Chat ID, sender, recipient, and the correspondence between encrypted media references and outer opaque FILE IDs are checked. Decryption/validation failures and plaintext messages in a paired chat are hidden; there is no plaintext fallback.
- Text edits use the same encrypted envelope route.
- Media (photo, video, document/file, voice recording, and video note) is encrypted locally before upload. A fresh random 256-bit content key is generated per object. The original content and metadata are packaged inside an AES-256-GCM envelope (MXM1 + nonce + authenticated ciphertext). Only after the ciphertext upload succeeds and MAX returns a file ID is the key placed inside the parent message body, which is then encrypted as one Signal message.
- Uploads in protected chats use only the MAX generic FILE path with filename attachment.bin and MIME application/octet-stream. The outer message contains only the opaque server file ID. The original filename, MIME, media kind, duration, and bytes are inside the encrypted object.
- Downloaded E2EE attachments are fetched as ciphertext over HTTPS, authenticated/decrypted locally, checked against the authenticated metadata and original size, and only then saved to Downloads. The temporary plaintext file stays in the app-private cache until authentication succeeds and is cleaned on success/failure or at next startup after a crash.
- Sender-side per-file content keys are stored under the Android Keystore encrypted Signal store, so the sender can also decrypt their own uploaded file. Receiver-side keys are read from the authenticated parent Signal body and cached locally in that store as soon as the message is parsed.
- Session ratchet operations are serialized per conversation. Decrypted text history is cached locally inside the Keystore-protected store so own echoes and already-processed history can be rendered without decrypting an old ratchet message again.
- Chat previews and background notifications use a generic encrypted-message label. Search requests and typing indicators are not sent to MAX for protected conversations; global message search is disabled when any known protected dialog exists.
- Ordinary MAX call signaling is not part of this Signal session. Outgoing calls are blocked and incoming calls are automatically rejected in protected chats; ordinary MAX call history/transport metadata may remain visible.
- Signal records and message-cache files are account-scoped. E2EE pairing fails closed when the client cannot unambiguously infer the current MAX account ID from its conversation list.
- The UI includes a manual public-bundle export/import flow and full-fingerprint confirmation.

## Media presentation and trade-offs

The server sees an opaque FILE attachment, not a native PHOTO, VIDEO, or AUDIO descriptor. This prevents it from receiving the original media type and filename, but means E2EE media is currently displayed as a generic file row rather than an inline image/video preview or voice player. Tapping the row downloads, verifies, decrypts, and saves the original file locally.

The media format uses one AES-GCM authentication tag for the complete file, streamed through bounded buffers rather than a single in-memory ByteArray. This is not a resumable/chunked upload protocol. An interrupted download/upload must be retried from the beginning. Very large files remain subject to the MAX upload limits and the AEAD implementation/runtime limits.

## Unsupported operations — deliberately blocked

- Groups and multi-device fan-out.
- Stickers, polls, bot callbacks, reactions, and forwarding.
- Ordinary MAX voice/video calls in protected chats.
- Re-pairing, key rotation/replenishment, identity recovery, account migration, and secure reset workflows.
- Native inline photo/video previews and in-chat voice/video playback for E2EE attachments.

These operations must not be sent as plaintext in a protected conversation. They remain unavailable until a complete authenticated protocol path is implemented.

## Pairing procedure and limitations

Both users must generate a public bundle for the other user's MAX ID, exchange those bundles manually, independently compare complete identity fingerprints, and import the other user's bundle. A bundle or fingerprint received only through the same MAX conversation being verified is not sufficient authentication.

A change of pinned identity is rejected. Re-pairing, pre-key rotation/replenishment, identity recovery, multi-device, account migration, and secure reset need further design and testing.

The current implementation relies on a custom MAXSE1 content prefix inside the MAX text field and generic FILE uploads. This is a client-side transport experiment, not a server-supported MAX E2EE protocol. The server still controls delivery, availability, ordering, deletion, file IDs and ciphertext sizes.

## Local data and visible metadata

Signal protocol records, media content keys, sender-side media keys, and the local decrypted-text cache are stored in private SharedPreferences encrypted with Android Keystore AES-256-GCM. The Signal preferences file is excluded from cloud backup and device-to-device transfer because the non-exportable Keystore key cannot be transferred with it. Local media temp files are kept in app-private cache and old maxse_* files are removed at startup.

MAX can still observe account IDs, chat IDs, sender/recipient relationships, timestamps, message sizes, ciphertext file sizes, generic FILE attachment counts/IDs, delivery/read information, and that a protected chat is active. This implementation does not provide traffic-analysis resistance or hide timing and size.

## Outstanding release gates

1. Verify Gradle/API compatibility and produce a successful Android build.
2. Test two independently installed Android devices through manual pairing in both directions.
3. Verify captured server/CDN traffic for text, media upload, and media download contains no plaintext or original media metadata.
4. Test tampering, invalid tags, duplicate delivery, replay, out-of-order messages and media content-key handling.
5. Test process termination during encryption, upload, key promotion, download, decryption, and save; confirm no plaintext temp file survives the next startup.
6. Review every MAX protocol path and local surface for plaintext exposure, including notifications, diagnostics, logs, caches, search, exports, crash reports, and backups.
7. Implement a reliable key rotation/recovery model and pre-key replenishment.
8. Obtain an independent security review.

Until these gates pass, this is an experimental implementation, not a security guarantee.
