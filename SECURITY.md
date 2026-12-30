# MAX SE security status

## Important: end-to-end encryption is not implemented yet

Signal dependencies are declared, but MAX SE does not yet create Signal sessions or encrypt/decrypt messages and media. Do not treat conversations as end-to-end encrypted.

MAX SE is currently an unofficial client of the MAX service. Its existing message
transport sends ordinary message text to the MAX servers. TLS protects the
connection in transit, but it does not prevent the service from accessing message
contents.

Do not use this build for confidential conversations and do not describe it as an
E2EE messenger.

## Requirements before E2EE can be enabled

A secure implementation must include all of the following:

- authenticated identity and device keys, with private keys protected by Android
  Keystore;
- a reviewed asynchronous key agreement and ratchet protocol (for example, a
  maintained Signal-protocol implementation), not custom cryptographic primitives;
- a verified identity-key exchange, including QR/fingerprint comparison, so the
  service cannot silently substitute keys;
- encryption and authentication of message bodies and actual attachment bytes before upload; filenames, MIME metadata, captions, thumbnails, and previews must also be protected;
- strict handling of edits, replies, forwards, group membership changes, backups,
  notifications, and multi-device sessions;
- replay protection, key rotation, recovery behaviour, and clear warnings for
  unverified contacts;
- interoperability tests between two independently installed MAX SE devices,
  plus tests proving that the server only receives ciphertext.

Until those requirements are met and independently reviewed, E2EE must remain
disabled. A ciphertext-looking prefix or a local-only encryption demo is not
evidence of end-to-end security.
