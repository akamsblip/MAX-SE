# MAX SE security status

## Experimental Signal E2EE — not production-ready

The Android client now contains an experimental Signal Protocol route for manually paired one-to-one chats. The source includes encrypted text, formatting, replies, and file-backed media (photos, videos, files, voice recordings and video notes). It has **not yet been built into a verified APK or tested between two independent devices**, and no independent security review has been completed. Do not use this version for confidential or high-risk conversations.

## What the experimental path protects

- Text, formatting spans and reply references inside Signal ciphertext.
- Media bytes and original filename, MIME type, media kind, duration, and original size inside an AES-256-GCM encrypted file envelope.
- A fresh per-file content key wrapped to the recipient using the Signal session and unwrapped when the parent message is parsed, not delayed until the user taps the attachment.
- Local Signal identities, sessions, prekeys, media content keys, and decrypted-text cache using Android Keystore encryption at rest.
- Downloaded media is authenticated before the original bytes are saved to Downloads. Plaintext temp files are app-private and cleaned after completion or at next startup after a process crash.
- Chat previews and background notifications use a generic encrypted-message label. Search and typing indicators that would send plaintext/search activity metadata to MAX are blocked for protected chats.
- Ordinary MAX calls are not part of the Signal session: outgoing calls are blocked and incoming calls are rejected in protected chats.

## What MAX still sees

MAX still sees account IDs, chat IDs, sender/recipient relationships, timestamps, delivery/read metadata, generic FILE attachment counts and IDs, and ciphertext sizes. It can infer approximate media size and correlate traffic timing. No traffic-analysis resistance is provided.

## Deliberately unsupported

- Groups, multi-device fan-out, key rotation/replenishment, identity recovery and re-pairing.
- Stickers, polls, bot callbacks, reactions and forwarding in protected chats.
- Ordinary MAX calls in protected chats.
- Inline photo/video previews and in-chat playback of E2EE voice/video notes; these appear as generic files and are saved after local decryption.
- Resumable/chunked media transfer. The whole encrypted object is transferred and verified as one AES-GCM envelope.

Do not enable a security badge or claim production-grade confidentiality. A helper or a ciphertext-looking prefix is not proof of a secure message path.

## Peer verification

First-contact identities are never accepted automatically. Both participants must exchange public pre-key bundles over an independently authenticated channel and compare the complete raw libsignal identity-key fingerprint through a separate trusted channel. The fingerprint displayed by this app is not Signal's numeric safety number. A changed identity is rejected and requires explicit re-verification.

## Required before a security claim

- A successful Android build and automated tests.
- Two-device pairing, bidirectional text/media send, receive, process-restart, replay, tampering, cancellation and identity-change tests.
- Captured network payload verification showing no plaintext text, file bytes, filenames or original MIME data in MAX/CDN traffic for protected chats.
- Full review of sends, receives, notifications, search, logging, cache, backups and exports.
- Reviewed key rotation, recovery, re-pairing and media-transfer design.
- Independent security review.

Until then, describe MAX SE as an experimental client with partial E2EE integration, not as a finished secure messenger.
