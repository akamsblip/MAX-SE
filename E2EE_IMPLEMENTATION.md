# MAX SE — E2EE implementation status

**Status: experimental one-to-one text-only E2EE integration is wired into the Android client, but it has not been built, exercised between two independent devices, or independently reviewed. Do not treat this as production-ready secure messaging.**

## What is integrated

- Official Signal libsignal Android artifacts are pinned to 0.86.5.
- AndroidSignalProtocolStore implements Signal identity, session, EC pre-key, signed-pre-key, Kyber pre-key, and sender-key storage. Serialized protocol state is encrypted with AES-256-GCM under a non-exportable Android Keystore key.
- The Android client creates public PQXDH pre-key bundles. Private pre-key records remain on the originating device. Bundle exchange is manual; no MAX-server key directory is used.
- Peer identity is not trusted on first use. Each participant must exchange a public bundle and compare the entire libsignal identity-key hex fingerprint through a separate trusted channel. The shown fingerprint is not Signal's numeric safety number.
- SignalProtocolEngine establishes Signal sessions and encrypts/decrypts Signal ciphertext envelopes.
- MaxClient.sendMessage encrypts the text, formatting spans, and reply reference into one versioned Signal envelope before placing it in the MAX text field. The MAX transport receives MAXSE1 plus Signal ciphertext, with empty outer formatting, attachment list, and reply link.
- Incoming messages are decrypted before conversion to the normal message model. Decryption failures and plaintext messages in a paired chat are hidden; there is no plaintext fallback.
- Text edits use the same encrypted envelope route.
- Session ratchet operations are serialized per conversation. Decrypted message material is cached locally inside the same Keystore-protected store so own echoes and already-processed history can be rendered without trying to decrypt an old ratchet message again.
- Chat previews and background notifications use a generic encrypted-message label. Search requests and typing indicators are not sent to MAX for protected conversations; global message search is disabled when any known protected dialog exists.
- MAX's ordinary call signaling is not part of this Signal text session. Outgoing calls are blocked and incoming calls are automatically rejected in protected chats; call history/transport metadata may still exist outside the protected text route.
- Signal records and message-cache files are account-scoped. E2EE pairing fails closed when the client cannot unambiguously infer the current MAX account ID from its conversation list.
- The UI includes a manual public-bundle export/import flow and full-fingerprint confirmation.

## Strictly blocked / not implemented

The E2EE mode is intentionally text-only. The client blocks these operations in protected chats rather than sending their original data to MAX:
- Photo, video, arbitrary file, voice, and video-note uploads.
- Stickers, polls, bot callbacks, reactions, and forwards.
- Any attachment-based or unsupported message payload.
- Groups and multi-device fan-out.

MediaCipher and Signal media-content-key wrapping are cryptographic building blocks only. They are not connected to MAX media upload/download and must not be mistaken for media E2EE. See E2EE_MEDIA.md.

## Pairing procedure and limitations

Both users must generate a public bundle for the other user's MAX ID, exchange those bundles manually, independently compare the complete identity fingerprints, and import the other user's bundle. A bundle or fingerprint received only through the same MAX conversation being verified is not sufficient authentication.

A change of pinned identity is rejected. Re-pairing, pre-key rotation/replenishment, identity recovery, multi-device, account migration, and secure reset workflows need further design and testing.

The current implementation relies on a custom MAXSE1 content prefix inside the MAX text field. This is a transport experiment, not a server-supported MAX E2EE protocol. The server still controls delivery, availability, ordering, and message deletion.

## Local data and metadata

Signal protocol records and the local decrypted-text cache are stored in private SharedPreferences encrypted with Android Keystore AES-256-GCM. The Signal preferences file is excluded from cloud backup and device-to-device transfer because the non-exportable Keystore key cannot be transferred with it. The encrypted local message cache is bounded to 5,000 ciphertext-keyed entries per conversation; old messages outside that cache may not be re-decryptable from history after their ratchet state has advanced.

Some metadata remains visible to MAX: sender/recipient account IDs, chat IDs, timestamps, message sizes, delivery/read information, and that a protected chat is active. Ordinary transport metadata and previous call-history entries may also remain visible. Typing notifications are suppressed by this client in protected chats. Do not assume traffic-analysis resistance.

## Outstanding release gates

1. Verify Gradle/API compatibility and produce a successful Android build.
2. Test two independently installed Android devices through manual pairing in both directions.
3. Verify the server-observed message contains only the encrypted envelope and no text, spans, or reply data.
4. Test tampering, invalid tags, duplicate delivery, replay, out-of-order messages, session persistence across process restarts, peer identity changes, and re-pairing.
5. Review every MAX protocol path and local surface for plaintext exposure, including notifications, diagnostics, logs, cache, search, exports, crash reports, and backups.
6. Implement a reliable key rotation/recovery model and pre-key replenishment.
7. Integrate media only after designing and reviewing a chunked authenticated format and complete upload/download interception.
8. Obtain an independent security review.

Until these gates pass, this is an experimental implementation, not a security guarantee.
