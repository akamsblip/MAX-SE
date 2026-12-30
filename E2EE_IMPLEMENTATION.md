# MAX SE — E2EE implementation audit

Status: design/audit only. End-to-end encryption is **not implemented** by this document or by the current application.

## What the current client transport allows

The current MAX client sends outgoing text in the `message.text` field of `OP_SEND_MESSAGE`. Formatting (`elements`), attachments (`attaches`), and reply metadata (`link`) are separate fields. This gives MAX SE a possible transport slot for a versioned ciphertext envelope in text messages, but it does not by itself provide encryption or key exchange.

The current ViewModel has several send paths: ordinary text, media captions, voice/video recordings, stickers, polls and other attachments. Encrypting only the ordinary text callback would leave other paths outside the E2EE boundary.

Incoming history is parsed into the normal `Message` model. A complete implementation must decrypt before messages reach UI, search, previews, notifications, cache and persistence. It must also avoid accidentally displaying ciphertext as ordinary text.

## Required first interoperable scope

The safest initial scope is explicitly limited to **one-to-one text messages between two MAX SE installations**:

1. Each installation creates and stores its own Signal identity and protocol state locally.
2. The two users authenticate each other's identity out of band (QR/fingerprint verification). Do not trust an unverified key received from the chat server.
3. Because this repository currently has no implemented MAX pre-key publication/fetch API, the first version must not pretend the MAX server is a Signal pre-key directory. A QR-based bootstrap or a separately designed authenticated key exchange is required.
4. Use a maintained, reviewed Signal Protocol implementation. Do not write a home-grown ratchet, key derivation, or AEAD scheme.
5. Encrypt the complete message payload before placing it in `message.text`; include a versioned envelope and reject malformed/unknown versions safely.
6. Decrypt incoming envelopes before rendering. If a key is missing or authentication fails, show a clear locked/error state and never fall back to displaying plaintext as though it were verified.
7. Test two independent installations, replay/out-of-order delivery, reinstall/recovery behavior, identity changes, and server-side observation of the exact payload.

## Explicitly out of scope until separately implemented

- Groups and multi-device fan-out.
- Media, files, voice notes and video notes. Their upload currently occurs separately, so encrypting only the text/caption would leak attachment contents.
- Edits, forwards, polls, stickers, bot interactions and link previews.
- Search indexing, notification previews, local caches, backups and export.
- Recovery and migration between devices.

These features must be blocked or clearly marked as non-E2EE while the first text-only scope is enabled. Never silently mix encrypted and plaintext content in a conversation advertised as secure.

## Dependency and licensing decision

The official Signal Java/Android library is a plausible implementation candidate, but the published `org.signal` artifacts are AGPL-3.0. This repository currently carries GPL-3.0. Adding that dependency has licensing and distribution consequences; do not add it or change the project's license without an explicit project-owner decision. The official upstream documentation also describes the Android/native artifact split and platform packaging requirements.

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
