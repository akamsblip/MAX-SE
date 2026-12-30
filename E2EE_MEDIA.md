# Media encryption primitive

`MediaCipher` is an Android-side AES-256-GCM envelope primitive for a complete media payload. It is a building block only: it is not wired into MAX uploads/downloads, and it does not make MAX SE end-to-end encrypted.

## Contract

- The caller supplies a 32-byte content key. Production code must obtain and deliver that key through an authenticated Signal Protocol session; do not send it to MAX or store it in plaintext.
- Package media bytes and all sensitive metadata (filename, MIME type, caption, dimensions, thumbnails/previews) together before encryption. Upload only the resulting envelope.
- Envelope format: `MXM1` magic/version || 96-bit random nonce || AES-GCM ciphertext and 128-bit authentication tag.
- The fixed magic is authenticated as additional data. A wrong key, modified ciphertext, or modified tag fails decryption.
- Never fall back to plaintext when decryption fails.

## Still required before enabling E2EE

This primitive is not connected to the MAX attachment pipeline. Signal identity/session stores, authenticated peer verification and key delivery, persistent protected protocol state, upload/download integration, metadata packaging, and coverage of every send path remain unimplemented. The client must not display an E2EE badge or claim server-blind media until those pieces and two-device tests exist.

The existing MAX upload path currently accepts ordinary attachment data. Do not call `MediaCipher` and then send a plaintext attachment as a second fallback.
