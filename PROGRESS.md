# XferGo Project Progress

Last updated: 2026-12-11

## Product decisions
- App: XferGo for Android.
- Target device for later real-device testing: Samsung Galaxy M12, Android 13, 6 GB RAM.
- Offline-first LAN transfer must work without internet, API keys, accounts, or cloud services.
- Optional remote transfer is a separate future feature and may need signaling/relay hosting (potential cost).
- No mandatory subscription or advertising planned.
- Final delivery: signed Release APK and source ZIP, after implementation and available verification.

## Implemented
- [x] Android Kotlin + Jetpack Compose foundation and premium dark-blue/cyan UI.
- [x] Send and Receive screens.
- [x] Multi-file selection through Android document picker.
- [x] LAN TCP transfer on port 43821.
- [x] Six-digit pairing PIN and explicit receiver approval.
- [x] 64 KiB streaming blocks and transfer progress.
- [x] Sender cancellation by closing the active socket.
- [x] Sender-side pause/resume: transfer loop pauses between streaming reads and resumes on request; receiver keeps the approved socket open during pauses. Receiver can still cancel the active incoming transfer.
- [x] Retry control for interrupted/cancelled sends; retries restart the selected files from the beginning (not byte-offset resume).
- [x] Sender-side pause/resume: transfer loop pauses between streaming reads and resumes on request; receiver keeps the approved socket open during pauses. Receiver can still cancel the active incoming transfer.
- [x] Retry control for interrupted/cancelled sends; retries restart the selected files from the beginning (not byte-offset resume).
- [x] Receiver-side cancellation: closes the active accepted connection, resolves any pending approval as declined, removes an incomplete file, and keeps the listening socket available for the next sender. Receiver task also closes the listener and active connection when the screen is disposed.
- [x] SHA-256 per-file integrity verification; corrupt/partial files are deleted.
- [x] Receiver remains available for sequential sender sessions while Receive screen is open.
- [x] Local transfer history (up to 200 metadata records).
- [x] Nearby-device discovery using Android NSD/mDNS; manual IP remains available.
- [x] Android Keystore-backed RSA-2048 TLS identity and SHA-256 certificate fingerprint.
- [x] TLS integrated into sender and receiver sockets. Sender pins the exact receiver certificate fingerprint before sending PIN or file data.
- [x] Sender cleanup hardened: active raw/TLS socket is closed on setup, handshake, or transfer errors.

## Automated build status
- Build #33 failed during TLS socket integration.
- Builds #34 and #35 succeeded after the integration/UI changes.
- Builds #36 and #37 succeeded after socket-cleanup and progress-file corrections.
- QR generation dependency, payload helper and Receive-screen display are committed; Build #40 retry succeeded (Maven Central HTTP 429 was transient). Build #52 succeeded after QR scanner CameraX compile fixes.
- Sender QR scanner added with CameraX + ML Kit; scanner validates scheme/version, exact field set, IPv4, fixed port, six-digit PIN, SHA-256 fingerprint, UUID nonce and five-minute expiry before filling fields. Receiver now verifies the scanned nonce against the active receiver session, enforces its own expiry, and accepts each QR nonce only once. Editing connection fields switches back to manual PIN + TLS fingerprint mode.
- Build #57 succeeded after QR nonce binding and single-use enforcement.
- Build #58 succeeded for receiver-side PIN rate limiting (commit `7e468536`): five incorrect PIN attempts trigger a 60-second lockout; successful PIN verification resets the failure counter.
- Transfer speed and estimated-time display implemented in commits `ace974db` (engine callback), `ee2b5d92` (UI), and `1dcbb8ea` (overflow-safe speed/ETA calculation). Build #64 succeeded.
- Receiver error handling updated in commits `4bb8d6e` (separate listener accept failures from per-connection failures) and `61e1c38` (UI only shows stopped state for listener failure); Build #67 succeeded.
- Received Files Manager added: lists files in XferGo Received storage, opens/shares via a restricted AndroidX FileProvider, exports through the Android document picker, and deletes with confirmation. Added FileProvider path restricted to `Received/`; Build #72 succeeded and uploaded the `XferGo-debug` artifact (compile/package verification only).
- CI success confirms compilation/package build only; it does not prove two-device runtime interoperability.

## Not implemented / remaining
- [x] QR pairing foundation: Receive screen generates a QR containing local IP, port, six-digit PIN, TLS fingerprint, random nonce and 5-minute expiry; user can refresh it.
- [x] Sender QR scanning and strict format/expiry validation before populating connection fields.
- [x] Bind QR nonce to the active receiver session: the receiver checks the current nonce and server-side expiry before PIN/file metadata, consumes the QR token once, and refresh invalidates the previous session. Manual IP + PIN + TLS fingerprint connections remain available without a QR nonce.
- [x] Pause/resume and retry of interrupted transfers (retry restarts from the beginning; no byte-offset resume). Build verification for the latest pause/resume UI and engine commits is pending.
- [x] Transfer speed display: sender reports average throughput from bytes sent and elapsed transfer time, plus estimated time remaining; shown alongside the progress bar. Build #64 succeeded; actual-device speed/ETA accuracy still requires testing.
- [ ] Simultaneous multi-device/group sending.
- [x] In-app Received file browser, open/share/export to a user-selected public location through Android Create Document, and delete. Added a restricted FileProvider for open/share; Build #72 succeeded. Real-device behavior remains untested.
- [ ] Online/remote transfer (requires a signaling design and potentially relay service; not implemented).
- [x] Receiver-side PIN rate limiting: five incorrect attempts trigger a 60-second lockout; successful PIN verification resets the failure counter. Build #58 succeeded; runtime behavior still requires two-device verification.
- [x] Signed Release APK workflow and XferGo-specific signing configuration prepared. It requires four repository Actions secrets; no keystore/passwords are stored in the repository. A signed APK cannot be generated until those secrets are configured.
- [x] Source ZIP packaging added to CI. Build #88 succeeded and uploaded both `XferGo-debug` (~28.9 MB) and `XferGo-source` (~28 KB) artifacts.
- [x] Added `SIGNING_SETUP.md` and `TEST_PLAN.md`; README refreshed with current capabilities and limits.
- [ ] Real two-device transfer, TLS fingerprint mismatch, hotspot and NSD testing on Android devices.

## Important limitations and test notes
- Both devices must currently be on the same Wi-Fi/hotspot network.
- Receiver must keep the Receive screen open and approve incoming files.
- Nearby discovery can vary by router/hotspot; manual IP entry remains a fallback.
- Current receiver handles one sender at a time, sequentially.
- Received files are saved in the app's external-files Received folder. The new Received Files screen can browse/open/share/delete them and export a copy to a location chosen in the Android document picker.
- Files whose size cannot be read from the content provider are rejected.
- Receiver filename sanitization currently replaces non-ASCII characters with underscores.
- Do not claim production readiness or successful real-device transfer until the two-device tests pass.
- Never commit signing passwords, private keys, or API secrets to source control.

## Delivery phases
1. Foundation and UI — completed for current prototype.
2. Transfer features — LAN core, discovery, TLS and history implemented; listed gaps remain.
3. Bug fixing, CI verification, device testing, signed Release APK and source ZIP.


## Receiver-side progress update (2026-12-11)
- Added receive callbacks for current filename, current-file bytes, aggregate bytes, average receive speed and estimated remaining time.
- Receive screen now displays current-file and overall progress bars, received byte totals, speed and ETA while file data is arriving.
- Completion sets progress to 100%; errors stop the active progress display.
- Automated build verification is pending. This change has not been tested with two physical devices.
