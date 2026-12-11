# XferGo Project Progress

Last updated: 2026-12-11

## Decisions
- App name: XferGo.
- Platform: Android; target test device: Samsung Galaxy M12, Android 13, 6 GB RAM.
- Offline-first: local transfer must not require internet, API keys, accounts, or cloud services.
- Online remote transfer is optional and may require signaling/relay infrastructure.
- Planned UX: Send/Receive, all common file types, QR/device pairing, progress, history, and clear receiver approval.
- Security: authenticated pairing, explicit approval, integrity checks, and encrypted transport before production release.
- No mandatory subscription or advertising planned.

## Delivery phases
1. Foundation and UI.
2. Transfer features.
3. Bug fixing, device testing, release APK, and source archive.

## Current state
- [x] Android project and GitHub Actions Debug build workflow.
- [x] JVM target mismatch fixed; initial Debug build succeeded.
- [x] Send screen multi-file picker.
- [x] Receive screen starter interface.
- [x] Initial TCP LAN transfer protocol added (port 43821, six-digit shared PIN, receiver approval callback, streamed file bytes).
- [ ] Wire the transfer engine into Send/Receive screens.
- [ ] Add local IP display and pairing instructions.
- [ ] Add transfer progress, cancellation, history, and integrity verification.
- [ ] Add encrypted transport and QR/device discovery.
- [ ] Online transfer.
- [ ] Device-to-device testing on Samsung Galaxy M12 / Android 13.
- [ ] Release APK and source ZIP.

## Transfer engine notes
- Current engine is a first protocol layer only; UI is not connected to it yet.
- Both phones must be on the same Wi-Fi or hotspot network for this first LAN stage.
- The initial TCP transport is not encrypted. Do not use it for sensitive files on untrusted networks; encryption is required before production use.
- Files are streamed in 64 KiB blocks and stored in the app's private external-files Received folder.
- This first stage accepts one connection per receiver session. Discovery, QR pairing, retry/resume, and multi-device support are not implemented.
- Do not promise fixed transfer speeds; performance depends on devices and network conditions.
- Never put private API keys or signing credentials in source code.

## Latest verified status
- Latest verified UI build: commit 55f0428418eb9ce992f23723518e77ad59344cc6 (GitHub Actions Debug build succeeded).
- New transfer engine commit: ee9de8d1e671b66ba3a66f484848a637b0a5de1b (build verification pending).
