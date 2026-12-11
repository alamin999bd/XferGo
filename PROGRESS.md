# XferGo Project Progress

Last updated: 2026-12-11

## Decisions
- App name: XferGo.
- Platform: Android; target testing device: Samsung Galaxy M12, Android 13, 6 GB RAM.
- Core model: offline-first. Local transfer must work without internet, API keys, or cloud services.
- Online transfer: optional; remote transfers may require internet and a signaling/relay service.
- User experience: premium, simple interface; send/receive; file categories; QR/device connection; transfer progress/history.
- Security: explicit receiver approval, authenticated connection setup, encrypted transport where supported, and integrity verification.
- No mandatory account, subscription, or advertising planned.

## Delivery phases
1. Foundation and UI.
2. Transfer features.
3. Bug fixing, device testing, and release APK + source archive.

## Current state
- [x] GitHub repository created and inspected.
- [x] Initial Android project structure committed.
- [x] Build workflow verified on GitHub Actions (Debug build succeeded after JVM target fix).
- [ ] Premium dashboard refinement.
- [ ] Offline discovery and transfer implementation.\n- [x] Send screen file picker foundation (multi-select, display name and size).\n- [x] Receive screen starter interface.
- [ ] Online transfer implementation.
- [ ] Device-to-device testing.
- [ ] Release APK.

## Important implementation notes
- Do not promise a fixed transfer speed; it depends on hardware, Wi-Fi conditions, and Android restrictions.
- Wi-Fi Direct / local hotspot support varies by device and Android version. Provide clear connection guidance and fallbacks.
- Large-file transfer must stream data rather than load whole files into memory.
- Resume requires persisted transfer metadata and verified chunk boundaries.
- Online peer-to-peer transfer may fall back to a relay; relay bandwidth/storage can create operating costs.
- Never put private API keys or signing credentials in source code. Use GitHub Actions secrets for signing.

## Latest change
- Added initial Kotlin + Jetpack Compose Android foundation and a CI debug-build workflow.\n- Fixed Java/Kotlin JVM target mismatch; GitHub Actions Debug build passed.\n- Added Android Storage Access Framework multi-file selection in Send screen and a Receive screen starter. Actual device pairing and transfer are not implemented yet.
