# MAX SE media E2EE status

MediaCipher is an Android AES-256-GCM primitive for complete packaged media payloads. It is not connected to the live MAX upload or download pipeline. Media and file transfers remain blocked in E2EE chats.

## Cryptographic building blocks

- Generate a fresh random 32-byte content key for every media object with MediaCipher.newContentKey(). Never reuse a content key for another attachment.
- Encrypt the entire packaged payload with AES-256-GCM (MXM1 magic/version, 96-bit nonce, 128-bit tag).
- Wrap the content key for the intended peer with SignalProtocolEngine.encryptMediaContentKey(). The recipient unwraps it with decryptMediaContentKey() using the established Signal session.
- Package media bytes and every sensitive field together before encryption: original filename, MIME type, caption, dimensions, duration, thumbnails, previews, waveform, and any attachment-specific metadata.
- Upload only the authenticated ciphertext envelope. The media key must never be sent to MAX or stored in plaintext.
- Any missing key, unsupported format, parse error, tag failure, or identity change must fail closed. No plaintext fallback.

## Important size limit

The current primitive buffers the entire object in a ByteArray. Do not use it for large videos/files. A streaming/chunked design needs reviewed unique per-chunk nonces or derived subkeys, sequence binding, authenticated chunk ordering, and authenticated final metadata.

## Remaining integration

Before enabling media in E2EE chats, intercept every upload and download route, ensure the actual raw file bytes are encrypted before leaving the device, keep all metadata inside the encrypted package, deliver the per-file key to each recipient through Signal, decrypt and verify before writing to the media cache or preview pipeline, and test large files and interrupted/reordered chunks. Until then, attachments stay disabled in protected conversations.
