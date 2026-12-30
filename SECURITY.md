# MAX SE security status

## Important: end-to-end encryption is not enabled

MAX SE currently has Signal Protocol and media-encryption building blocks, but they are **not connected to the live MAX message or attachment transport**. Existing conversations are not end-to-end encrypted. The current MAX transport can still send ordinary text and attachments to MAX servers.

Do not use this build for confidential conversations and do not describe it as an E2EE messenger.

## Implemented foundation

- Signal Protocol 0.86.5 dependencies.
- Android Keystore-backed AES-256-GCM encryption for serialized Signal identity, session, pre-key, signed-pre-key, Kyber-pre-key, and sender-key state.
- PQXDH public pre-key bundle generation.
- Strict peer identity pinning: first-use keys are not trusted automatically; the complete identity-key fingerprint must be verified out of band. A key change invalidates the current session and requires explicit re-verification.
- A Signal session facade for establishing sessions and encrypting/decrypting Signal message payloads.
- An AES-256-GCM media envelope primitive requiring a content key supplied by a future Signal integration.

These are foundations, not a complete secure messaging feature. In particular, media upload/download is not yet wired to the media cipher, and no public pre-key bundle service or verification UI is connected.

## Requirements before E2EE can be enabled

- User-facing, authenticated exchange and verification of identity/pre-key material.
- Every outgoing and incoming message path must use the Signal session. Missing sessions, unknown ciphertext types, changed identities, and authentication failures must stop delivery/display rather than fall back to plaintext.
- Encrypt actual attachment bytes before upload, and protect filename, MIME type, captions, thumbnails, previews, and content keys.
- Cover edits, replies, forwards, polls, stickers, bot interactions, voice/video notes, notifications, caches, search, backups, and exports.
- Replay/duplicate handling, key rotation, device migration/recovery policy, and safe invalidation on identity changes.
- Tests between two independently installed Android clients and verification that the MAX server sees only ciphertext for E2EE conversations.
- Independent security review before making any user-facing E2EE claim.

Until these requirements are completed and tested, E2EE must remain disabled. A ciphertext-looking prefix or a local encryption helper is not evidence of end-to-end security.
