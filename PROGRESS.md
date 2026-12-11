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
- [x] Initial TCP LAN transfer protocol added (port 43821, six-digit shared PIN, receiver approval callback, streamed file bytes).
- [x] Send UI connected to the LAN sender: receiver IP + six-digit PIN fields, send action, byte progress, completion/error status.
- [x] Receive UI connected to the LAN receiver: generated six-digit PIN, local IPv4 display, port display, incoming-file approval dialog, received-file result.
- [ ] Verify UI-connected transfer with a real second Android device.
- [x] Keep receiver listening for additional sender sessions after each connection ends.
- [x] Add sender-side cancellation with active socket closure and chunk-boundary checks. Retry/resume and transfer history remain pending.
- [x] Add per-file SHA-256 integrity verification; receiver deletes a file whose checksum does not match.
- [ ] Add encrypted transport before production use.
- [ ] Add QR pairing (not implemented yet).
- [x] Add same-network nearby device discovery using Android NSD/mDNS; manual IP entry remains available as fallback.
- [x] Improve NSD resolution so multiple nearby devices can be resolved concurrently rather than silently ignoring all but one while a lookup is pending.
- [ ] Online transfer.
- [ ] Device-to-device testing on Samsung Galaxy M12 / Android 13.
- [ ] Release APK and source ZIP.

## Transfer engine notes
- Send/Receive UI now calls the TCP transfer engine. This is implementation progress, not proof of successful real-device transfer.
- Both phones must be on the same Wi-Fi or hotspot network for this LAN stage.
- Sender enters the receiver's displayed IP address and six-digit PIN.
- Receiver must keep the Receive screen open and explicitly approve the incoming file list.
- The initial TCP transport is not encrypted. The PIN authenticates the session but does not encrypt file contents. Do not use it for sensitive files on untrusted networks; encryption is required before production use.
- Files are streamed in 64 KiB blocks and stored in the app's private external-files Received folder.
- The receiver now loops and accepts subsequent sender sessions sequentially while the Receive screen remains open. The sender now exposes a Cancel transfer action; it closes the active socket and checks cancellation between streamed chunks. Nearby discovery is implemented with Android NSD/mDNS: a receiving device advertises its TCP service, and a sender can discover and select its host address. This does not bypass the six-digit PIN or receiver approval. QR pairing and retry/resume are not implemented. Transfer history now stores file metadata and outcomes locally (up to 200 entries), without storing file contents.
- IP discovery may not work on every hotspot/router configuration; manual IP entry is supported on the sender.
- File sizes unavailable from a content provider are currently rejected by the sender.
- Each transferred file now carries a SHA-256 digest; the receiver verifies it before marking the file as received and deletes a mismatched partial/corrupt file.
- Do not promise fixed transfer speeds; performance depends on devices and network conditions.
- Never put private API keys or signing credentials in source code.

## Latest verified status
- Build #20 (`48761953922`) failed in Kotlin compilation because `HistoryScreen` had a duplicate `@Composable` annotation and `ScreenFrame` lacked its required `@Composable` annotation. Both source issues were corrected in commit `490d9e3100ea294b045649ed087a1265a644575d`; a fresh build is being triggered to verify the corrected main branch.
- Sender cancellation changes: Build #16 (`48761601520`) and Build #17 (`48761609213`) both completed successfully, including Debug APK artifact uploads.
- Transfer history implementation is committed in the current changes; build verification is pending.
- Receiver persistent-session + progress documentation commit `a821013b4945433338687db347b78c209d157254`: Build #14 (`48761326858`) completed successfully, including Debug APK artifact upload.
- Sender cancellation is implemented in the current working change; build verification is pending.
- Persistent receiver-session commit: 2df7622b59517378964908056f08182f6e8529d0 (build verification pending).
- SHA-256 integrity implementation commit: a0ab162b048d446d3cc6757a1e1fd20c9832b38a (build verification pending).
- Transfer engine commit: ee9de8d1e671b66ba3a66f484848a637b0a5de1b (Debug build and artifact upload succeeded).
- UI wiring commit: d6bf74c35c27134726a9be22bda50ff9ae18ca14 (GitHub Actions verification pending).


## Latest implementation update
- Reviewed the Send/Receive integration and NSD discovery implementation. Confirmed the main-thread handler exists and the receiver advertises the same port used by the TCP listener. Improved discovery to resolve multiple services concurrently and clear pending lookups when services disappear or discovery stops. Build verification for this correction is pending.
- Added `NsdPeerDiscovery.kt` and wired receiver advertising plus sender-side nearby-device search/selection. This is code-level implementation only; discovery across real phones/hotspots still needs device testing. The transfer protocol remains unencrypted, so this is not yet a production-ready release.
