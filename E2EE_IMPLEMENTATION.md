# MAX SE — E2EE implementation audit

Status: dependency groundwork only. Signal artifacts are declared, but Signal sessions, encryption, decryption, and E2EE UI are not implemented. This repository is **not an E2EE messenger**.

## What the current client transport allows

The current MAX client sends outgoing text in the `message.text` field of `OP_SEND_MESSAGE`. Formatting (`elements`), attachments (`attaches`), and reply metadata (`link`) are separate fields. This gives MAX SE a possible transport slot for a versioned ciphertext envelope in text messages, but it does not by itself provide encryption or key exchange.

The current ViewModel has several send paths: ordinary text, media captions, voice/video recordings, stickers, polls and other attachments. Encrypting only the ordinary text callback would leave other paths outside the E2EE boundary.

Incoming history is parsed into the normal `Message` model. A complete implementation must decrypt before messages reach UI, search, previews, notifications, cache and persistence. It must also avoid accidentally displaying ciphertext as ordinary text.

## Required interoperable scope

The target is **one-to-one conversations between two MAX SE installations**, with text and every supported media type protected. A text-only milestone must never imply that media is protected.

1. Each installation creates and stores its own Signal identity and protocol state locally.
2. The two users authenticate each other's identity out of band (QR/fingerprint verification). Do not trust an unverified key received from the chat server.
3. Because this repository currently has no implemented MAX pre-key publication/fetch API, the first version must not pretend the MAX server is a Signal pre-key directory. A QR-based bootstrap or a separately designed authenticated key exchange is required.
4. Use a maintained, reviewed Signal Protocol implementation. Do not write a home-grown ratchet, key derivation, or AEAD scheme.
5. Encrypt the complete text payload before placing it in `message.text`; use a versioned envelope and reject malformed/unknown versions.
6. Encrypt actual media bytes on-device **before upload**. Upload only ciphertext; protect filenames, MIME metadata, captions, thumbnails, and preview metadata too.
7. Decrypt and authenticate media only on recipient devices. Decrypt incoming message envelopes before rendering; never fall back to plaintext if authentication fails.
8. Cover replies, edits, forwards, polls, stickers, photos, videos, files, voice/video notes, and every other send path. Unsupported paths must be blocked in E2EE conversations.
9. Test two independent installations, replay/out-of-order delivery, reinstall/recovery, identity changes, tampering, large files, and server-observed message/upload payloads.

## Features that remain disabled until implemented and tested

- Groups and multi-device fan-out.
- Any media upload that cannot be encrypted before leaving the device.
- Edits, forwards, polls, stickers, bot interactions, and link previews unless their complete payloads are protected.
- Search indexing, notification previews, local caches, backups, and export unless they avoid plaintext leakage.
- Recovery and migration between devices.

These features must be blocked or clearly marked as non-E2EE while the first text-only scope is enabled. Never silently mix encrypted and plaintext content in a conversation advertised as secure.

## Dependency and licensing decision

The official `org.signal:libsignal-android` and `org.signal:libsignal-client` artifacts are declared at version `0.86.5`. The project license is AGPL-3.0. Declaring artifacts does not implement or enable E2EE; API integration, platform packaging, key storage, authenticated bootstrap, and protocol tests remain required.

## Security release gate

Do not label a build “E2EE”, display a secure badge, or claim that MAX cannot read its messages until all of the following are true:

- both clients establish and verify the same peer identity;
- plaintext is never sent to the MAX transport for an E2EE conversation;
- all supported message paths are either encrypted or explicitly unavailable;
- encrypted payloads are authenticated and replay handling is tested;
- local protocol state and identity secrets are protected;
- two-device interoperability tests pass;
- a review confirms no plaintext leaks through notifications, logs, caches, previews or attachments.

Until then, MAX SE is an unofficial MAX client with an E2EE implementation plan, not an E2EE messenger.
