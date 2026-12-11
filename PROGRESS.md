# XferGo Project Progress

Last updated: 2026-12-11

## Product decisions
- Android app: XferGo.
- Target device for later real-device testing: Samsung Galaxy M12, Android 13, 6 GB RAM.
- LAN transfer must work without internet, API keys, accounts or cloud services.
- Optional online/remote transfer is separate and may require signaling/relay infrastructure and could incur costs.
- No mandatory subscription or advertising planned.
- Final delivery target: signed Release APK plus source ZIP after available tests pass.

## Implemented
- [x] Kotlin + Jetpack Compose foundation and dark-blue/cyan UI.
- [x] Premium XferGo adaptive launcher icon (dark navy background, cyan transfer arrows and file mark).
- [x] Persistent dark/light theme toggle on the Home screen; Send, Receive, History and Received Files use the selected theme.
- [x] Home, Send, Receive, Transfer History and Received Files screens.
- [x] Multi-file selection through Android document picker.
- [x] LAN TCP transfer over Wi-Fi/hotspot, port 43821.
- [x] Six-digit pairing PIN and explicit receiver approval.
- [x] 64 KiB streaming, sender/receiver progress, speed and ETA displays.
- [x] Sender cancellation and receiver-side cancellation of the active incoming connection.
- [x] Sender pause/resume while the current socket remains connected.
- [x] Retry after failure/cancellation; retry starts the selected files from the beginning, not from the last byte.
- [x] SHA-256 per-file integrity verification; incomplete or invalid files are deleted.
- [x] Receiver can accept sequential senders while the Receive screen remains open.
- [x] Group send to up to 10 saved receivers sequentially (not simultaneously); receiver details can be added from scanned QR or manual IP/PIN/fingerprint. Builds #96 and #97 succeeded.
- [x] Local transfer history (up to 200 metadata records).
- [x] Nearby-device discovery using Android NSD/mDNS, with manual IP fallback.
- [x] Android Keystore-backed RSA-2048 TLS identity and SHA-256 certificate fingerprint pinning.
- [x] QR pairing and camera scanning; payload includes IP, port, PIN, TLS fingerprint, single-use nonce and five-minute expiry.
- [x] Receiver PIN rate limiting: five failed attempts cause a 60-second lockout.
- [x] Received Files manager: browse, open, share, export through Android document picker and delete; shows total received-file size and device available space. Build #102 succeeded.
- [x] CI packages Debug APK and Source ZIP artifacts.
- [x] Stable Release signing configuration and manual signed-release workflow prepared; requires four repository Actions secrets.
- [x] Receive-side filename sanitization now preserves Unicode letters/marks (including Bangla), normalizes names to NFC, and still blocks path separators/control characters and leading-dot traversal names; Build #120 verified the implementation.
- [x] Receiver checks available storage before accepting transfer payloads and returns a clear insufficient-space reason to the sender; aggregate file-size overflow is rejected safely. Builds #122–#124 succeeded; low-storage behavior still needs device validation.
- [x] Receiver writes each incoming file to a unique hidden temporary file, flushes it to disk, verifies SHA-256, then renames it to the final filename. Interrupted or invalid files are deleted during normal error handling; abandoned `.part` files older than 24 hours are cleaned when the receiver starts.
- [x] Added protocol v2 negotiation and a compatibility path: the sender sends a reserved versioned header and waits for an explicit receiver ACK before sending metadata. The receiver validates the marker, exact version, capability mask and bounded file count, then ACKs versioned headers. If a peer closes before that ACK, the sender retries on a fresh TLS connection and requires the exact same pinned certificate fingerprint; the retry uses the legacy header and PIN. The retry omits the one-time QR nonce because an older receiver may already have consumed it on the first attempt. TLS handshake/fingerprint failures are not eligible for fallback. This is CI-compiled groundwork; interoperability with older installed APKs still requires two-device testing.
- [x] Added the first durable-resume implementation foundation: a private binary manifest store with strict transfer/file/offset/fingerprint validation, atomic file replacement, a 20-record cap, seven-day expiry, and stale temporary-metadata cleanup. Added unit tests for save/load, invalid offsets, unsafe filenames, expiry, deletion, canonical UUID enforcement, malformed partial-file IDs, truncated-manifest cleanup and the record cap. Manifest identifiers and partial-file UUID validation were tightened. This store is not yet connected to the transfer protocol; byte-offset resume is still not enabled.

## Automated CI verification
- Builds #81 and #82 succeeded after receiver-side cancellation fixes.
- Builds #83 and #84 succeeded after adding retry support.
- Builds #85 and #86 succeeded after adding sender pause/resume.
- Builds #96 and #97 succeeded after adding sequential group sending (up to 10 receivers).
- Build #102 succeeded with storage information; Build #109 built and uploaded Debug APK (~28.9 MB) and Source ZIP (~34 KB) after adding the adaptive launcher icon.
- Build #117 succeeded after the dark/light theme updates and latest documentation. It uploaded XferGo-debug (~28.9 MB) and XferGo-source (~34.9 KB) artifacts.
- Build #88 succeeded and uploaded XferGo-debug (~28.9 MB) and XferGo-source (~28 KB) artifacts.
- Earlier CI successes include Builds #34, #35, #36, #37, #40 retry, #52, #57, #58, #64, #67 and #72.
- Build #138 (commit `8a123a2`) completed successfully: `testDebugUnitTest`, `assembleDebug`, Debug APK upload and Source ZIP packaging/upload all passed. This is the first CI run that executes the resume-manifest unit tests.
- Build #143 (commit `c074ce6`) completed successfully: all resume-manifest unit tests, Debug APK build, Debug APK upload and Source ZIP packaging/upload passed. This includes canonical UUID, malformed partial-file UUID, truncated-manifest cleanup and incomplete-record-limit tests.
- Protocol negotiation groundwork added in commits `ab06cef`, `0c81a75` and `c42bb46`; sender/receiver ACK and pinned legacy fallback added in commits `b9fb527` and `7f1dccf`. Seven protocol unit tests cover legacy boundaries, versioned headers, invalid markers/counts, unsupported versions and capability flags. CI for the latest sender/receiver integration is running; older-device interoperability remains unverified.
- CI success verifies the automated unit tests, compilation and packaging only. It does not prove that two physical devices can connect or transfer files correctly.

- [x] Prepared a backward-compatible, security-focused durable-resume protocol design in DURABLE_RESUME_PLAN.md. The design now explicitly accounts for non-seekable Android picker URIs (immutable source staging required), safe legacy/new protocol negotiation, QR nonce consumption timing and preserving sequential receiver behavior during initial resume implementation.
- [x] Implemented the isolated resume-manifest persistence layer and unit tests; it is not yet wired into send/receive.
- [x] Implemented immutable sender source staging and integrated the sender to stream from the staged snapshot; Build #163 passed.
- [x] Implemented an isolated 1 MiB receiver chunk checkpoint writer and five unit tests covering ordered checkpoints, invalid offsets, oversized chunks and recovery; Build #167 passed. It is not yet connected to the network transfer protocol.

## Remaining work
- [x] Sequential group sending to up to 10 receivers.
- [ ] Simultaneous multi-device receiving/sending remains unimplemented.
- [x] Preserve Unicode filenames safely on receive (Build #120 CI verification passed; real-device validation remains pending).
- [x] Light theme and persistent dark/light theme switch.
- [ ] Online/remote transfer; architecture and provider requirements are documented in REMOTE_TRANSFER_PLAN.md. No provider or credentials are configured.
- [ ] Byte-offset resume after a broken connection. Manifest persistence, protocol negotiation and pinned legacy fallback are committed. Immutable sender source staging is now integrated (2 GB cache quota, size/hash validation, 16 MB free-space reserve, cancellation cleanup and 24-hour stale cleanup); CI Build #163 passed. A receiver-side 1 MiB chunk checkpoint writer is implemented with fsync-before-manifest ordering, strict offsets, tail truncation and committed-prefix SHA-256 recovery; five unit tests pass in CI Build #167. This is tested groundwork only: network chunk framing, transfer-ID exchange, reconnect negotiation, per-reconnect approval and UI resume controls are not integrated yet. Current pause/resume works only while the same connection remains alive; Retry starts from the beginning.
- [ ] Physical-device verification: install/launch, QR camera scan, NSD discovery, hotspot compatibility, TLS fingerprint mismatch, correct/incorrect PIN, cancel, pause/resume, retry, large files and Received Files operations.
- [ ] Configure the four XferGo signing secrets described in SIGNING_SETUP.md, then run the Signed Android Release workflow to produce a signed Release APK.
- [ ] Complete real-device acceptance tests in TEST_PLAN.md and fix any failures before calling the app production-ready.

## Release signing secrets
- XFERGO_KEYSTORE_BASE64
- XFERGO_KEYSTORE_PASSWORD
- XFERGO_KEY_ALIAS
- XFERGO_KEY_PASSWORD

No keystore, private key or password is committed to the repository. Do not replace or lose the XferGo keystore after publishing the first signed APK.

## Known limitations
- Both devices must currently be connected to the same Wi-Fi/hotspot network.
- Receiver must keep the Receive screen open and approve each incoming transfer.
- Only one sender is handled at a time.
- Received files are stored in app-specific external storage; use Export to copy to a public folder.
- Receive-side filename sanitization now preserves Unicode letters and combining marks, including Bangla; unusual punctuation is replaced with underscores.
- Some content providers do not report file sizes; those files are rejected.
- The QR code contains connection credentials and must be shared only with a trusted nearby device.

## Delivery phases
1. Foundation and UI — current prototype completed.
2. LAN transfer, security and supporting features — implemented; remaining gaps are listed above.
3. Final bug fixing, real-device testing, signed Release APK and Source ZIP.