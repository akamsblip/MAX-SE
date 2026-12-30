# MAX SE security status

## Experimental text E2EE only — not production-ready

The Android client now has an experimental Signal Protocol route for manually paired one-to-one text messages. The code has not yet been built and verified on two independent installations, nor independently audited. Do not use this version for confidential or high-risk conversations.

In a paired E2EE dialog, text, formatting, and reply references are packed into a Signal-encrypted envelope before entering the MAX transport. Incoming payloads are decrypted before being exposed as normal message text. A paired chat hides plaintext messages and has no plaintext fallback.

## What is protected in the experimental path

- Text messages, text formatting, and reply references.
- Text edits (encrypted in the same envelope scheme).
- Serialized Signal identity/session/pre-key/record state at rest, encrypted with Android Keystore AES-256-GCM.
- Background notification previews and chat-list previews are replaced with a generic lock label.
- Search requests and typing indicators that would send plaintext/search activity metadata to MAX are blocked for protected chats; global message search is disabled when any known protected chat is present.
- Ordinary MAX call signaling is not protected by the text Signal session. Outgoing calls are blocked and incoming calls are rejected in protected chats.
- Signal state and message cache are namespaced per MAX account. Pairing is disabled if the local account ID cannot be inferred unambiguously.

## What is deliberately blocked or still unsupported

- All media uploads: photos, videos, files, voice recordings, and video notes.
- Stickers, polls, bot callbacks, reactions, and forwarding.
- Groups, multi-device fan-out, pre-key replenishment, device migration, and recovery.
- Media download/decryption integration. MediaCipher and Signal media-key wrapping are not connected to live uploads/downloads.
- Reliable secure history rehydration beyond the bounded local decrypted-message cache.

Do not infer that the media helper makes attachments secure. These operations must remain unavailable in a protected conversation until their complete payloads and metadata are encrypted before upload and decrypted locally.

## Peer verification

First-contact identities are never accepted automatically. Both participants must exchange public pre-key bundles over an independently authenticated channel and compare the complete raw libsignal identity-key fingerprint through a separate trusted channel. The fingerprint displayed by this app is not Signal's numeric safety number. A changed identity is rejected and requires explicit re-verification.

## Visible metadata

MAX can still observe account IDs, chat IDs, sender/recipient relationships, timestamps, message sizes, delivery/read metadata, and other transport-level activity. Old call-history metadata may remain visible. This implementation does not provide traffic-analysis resistance.

## Required before a security claim

- A successful Android build and automated test run.
- Two-device pairing, message, edit, reply, process-restart, replay, tampering, and identity-change tests.
- Captured network payload verification showing no plaintext leakage for protected conversations.
- Full path review for all sends, receives, notifications, search, logging, caches, backups, and exports.
- Reviewed key rotation, recovery, re-pairing, and media encryption design.
- Independent security review.

Until then, describe MAX SE as an experimental MAX client with a partial text-only E2EE implementation, not as a finished secure messenger.
