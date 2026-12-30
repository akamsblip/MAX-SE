# MAX SE media encryption primitive

`MediaCipher` is an Android-side AES-256-GCM envelope primitive for a complete packaged media payload. It is a building block only: it is not wired into MAX uploads/downloads, and it does not make MAX SE end-to-end encrypted.

## Contract

- Generate a **fresh random 32-byte content key per media object** with `MediaCipher.newContentKey()`. Never reuse a content key for another attachment.
- Wrap that key for the intended peer with `SignalProtocolEngine.encryptMediaContentKey()`. The recipient unwraps it with `decryptMediaContentKey()`. These functions require an established, fingerprint-verified Signal session.
- Package media bytes and all sensitive metadata (filename, MIME type, caption, dimensions, thumbnails/previews) together before calling `MediaCipher.encrypt()`. Upload only the resulting envelope; do not send those fields separately in cleartext.
- Envelope format: `MXM1` magic/version || 96-bit random nonce || AES-GCM ciphertext and 128-bit authentication tag.
- The fixed magic is authenticated as additional data. A wrong key, modified ciphertext, or modified tag fails decryption.
- Never fall back to plaintext when key unwrap, envelope parsing, or authentication fails.

## Size limitation

The current primitive accepts a complete `ByteArray` and processes it in memory. It is not a streaming implementation and should not be used for very large video/file uploads until an independently reviewed chunked AEAD format, per-chunk nonce/sequence handling, and authenticated final metadata are implemented.

## Still required before enabling E2EE

This primitive and the Signal key-wrapping API are not connected to the MAX attachment pipeline. Signal identity/session stores, fingerprint UI, authenticated pre-key exchange, upload/download integration, encrypted metadata packaging, and coverage of every send path remain unimplemented. The client must not display an E2EE badge or claim server-blind media until those pieces and two-device tests exist.

The existing MAX upload path currently accepts ordinary attachment data. Do not encrypt an attachment in a helper and then send a plaintext fallback.
