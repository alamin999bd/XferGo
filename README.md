# XferGo

XferGo is an Android-first file-sharing app built around offline, phone-to-phone transfers over the same Wi-Fi network or a phone hotspot.

## Current capabilities

- Send multiple files through Android's document picker.
- Share photos, videos, audio, documents, APKs, archives and other file types.
- Discover nearby XferGo receivers using Android NSD/mDNS, with manual IP entry as a fallback.
- Pair by scanning a short-lived QR code or by entering the receiver IP, six-digit PIN and TLS certificate fingerprint.
- Require receiver approval before sending file data.
- Encrypt the LAN connection with TLS and pin the receiver's SHA-256 certificate fingerprint.
- Stream file data in bounded chunks and verify each completed file with SHA-256.
- Show transfer progress, speed and estimated time remaining.
- Cancel, pause and resume an active send; retry a failed/cancelled send from the beginning.
- Build a send group of up to 10 receivers by scanning or entering each receiver's pairing details; the app sends to them sequentially, not simultaneously.
- Receive up to two concurrent sender sessions with independent approval, progress and cancellation; reject additional sessions when capacity is full.
- Persist transfer history and durable resume checkpoints, verify resumed/completed content with SHA-256, and clean up stale partial files.
- Browse, open, share, export and delete received files; view received-file storage usage and device space available.
- Keep a local transfer history.
- Switch between dark and light themes; the choice is saved on the device.

## Offline operation

The LAN transfer path does not require internet, a cloud account, an API key or a hosted server. Both phones must be connected to the same Wi-Fi/hotspot network. The Receive screen must remain open, and the receiver must approve each incoming transfer.

## Current limitations

- Online/remote transfer over different networks is not implemented yet. It needs a signaling approach and possibly relay infrastructure; those services may have usage limits or costs.
- The receiver supports up to two active sender sessions concurrently; additional connections are rejected when capacity is full.
- Durable byte-offset resume is implemented for saved sender sessions and receiver checkpoints; physical-device interruption/restart interoperability still needs validation.
- Group sending to multiple receivers simultaneously is not implemented.
- Received files are stored in XferGo's app-specific external storage. Use the Received Files screen's Export action to copy them to a public folder.
- Received filenames are normalized and sanitized; unsupported path/control characters are removed or replaced to keep files inside the receive directory.
- AndroidKeyStore identity creation, QR camera scanning, NSD discovery, hotspot compatibility, Android 13 file operations, real transfer throughput, background behavior and all two-device interoperability (including durable resume and concurrent senders) still need physical-device testing. JVM loopback tests use ephemeral test certificates and do not replace these checks.

## Build

Requirements: JDK 17 and Gradle 8.9.

```bash
gradle assembleDebug
```

The GitHub Actions workflow builds the Debug APK and packages a source ZIP as separate artifacts. A successful CI build confirms compilation and packaging; it does not prove real-device interoperability.

## Signing and release

A distributable signed Release APK needs a stable XferGo-specific keystore. Never commit the keystore, passwords or private signing material to this repository. The **Signed Android Release** workflow is already prepared under GitHub Actions, but it will build only after the four repository secrets are configured. Follow [SIGNING_SETUP.md](SIGNING_SETUP.md).

## Project status

See [PROGRESS.md](PROGRESS.md) for the feature checklist and CI history, [TEST_PLAN.md](TEST_PLAN.md) for real-device acceptance checks, and [REMOTE_TRANSFER_PLAN.md](REMOTE_TRANSFER_PLAN.md) for the optional internet-transfer architecture.
