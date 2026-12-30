# MAX SE — E2EE implementation status

**Status: protocol and cryptographic building blocks are present, but the MAX application transport is not yet connected to them. MAX SE must not be described or used as an end-to-end encrypted messenger yet.**

## Added building blocks

- `org.signal:libsignal-android` and `org.signal:libsignal-client` are pinned to `0.86.5`.
- `AndroidSignalProtocolStore` implements Signal's identity, session, pre-key, signed-pre-key, Kyber pre-key, and sender-key storage interfaces. Serialized protocol state is encrypted with AES-256-GCM under a non-exportable Android Keystore key.
- The store creates a local Signal identity and PQXDH pre-key bundle (including a signed EC pre-key and a Kyber pre-key). The bundle payload contains public keys only; private records remain local.
- Peer identity is **not trusted on first use**. The caller must compare the complete raw libsignal identity-key fingerprint through a separate trusted channel and explicitly pin it. A mismatched or changed identity is rejected; replacement requires explicit confirmation of both old and new fingerprints and invalidates the existing session.
- `SignalProtocolEngine` exposes the libsignal session-establishment, encryption, and decryption operations. It accepts only Signal whisper/pre-key ciphertext types and rejects other types.
- `MediaCipher` provides an AES-256-GCM envelope for a complete packaged media payload. It requires a content key supplied by the caller; it does not generate or distribute that key.

The fingerprint exposed here is libsignal's serialized identity-key hex fingerprint. It is **not** presented as Signal's numeric safety number. The entire fingerprint must be compared exactly through a trusted out-of-band channel.

## Not yet connected

The added classes are not called from `MaxClient` or `AppViewModel`. Therefore the existing MAX transport still sends ordinary messages and attachments using its existing paths. The new code does not intercept or protect any live chat traffic yet.

The remaining release blockers are:

1. Add a user-facing peer verification flow and a safe way to exchange public pre-key bundles. No MAX server key-directory or authenticated bundle publication/fetch protocol is implemented.
2. Route every supported outgoing and incoming message through `SignalProtocolEngine` before/after MAX transport. No plaintext fallback is allowed when a session is missing, a key changes, or authentication fails.
3. Encrypt media bytes and all sensitive metadata before upload; wrap the media content key to each intended recipient using the Signal session. Connect download/decryption and ensure the server receives ciphertext only.
4. Block unsupported message paths in E2EE chats: edits, replies, forwards, polls, stickers, bots, link previews, voice/video notes, and any unhandled attachment type.
5. Decrypt before UI, notifications, search, previews, caches, backups, and exports. Review logs for plaintext leakage.
6. Test two independent Android installations, first-contact verification, tampering, replay/duplicate delivery, out-of-order messages, identity replacement, large media, and server-observed network payloads.

## Backup handling

The Signal SharedPreferences file is excluded from both cloud backup and device-to-device transfer. Its contents are encrypted with a non-exportable Android Keystore key; copying the encrypted preferences without that key would produce unusable protocol state. This exclusion does not disable backups for the rest of the application.

## Licensing

The project uses AGPL-3.0 and declares the official Signal artifacts at version `0.86.5`. The presence of these dependencies and helper classes does not mean E2EE is enabled.

## Security release gate

Do not display an E2EE badge or claim that MAX cannot read messages until all message and media paths are connected, peer identities are verified, the MAX server receives only ciphertext, local and auxiliary plaintext leaks are addressed, and two-device interoperability/security tests pass. The current implementation is an **integration foundation only**.
