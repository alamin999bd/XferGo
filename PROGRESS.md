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
- [x] Group send to up to 10 saved receivers sequentially (not simultaneously).
- [x] Local transfer history (up to 200 metadata records).
- [x] Nearby-device discovery using Android NSD/mDNS, with manual IP fallback.
- [x] Android Keystore-backed RSA-2048 TLS identity and SHA-256 certificate fingerprint pinning.
- [x] QR pairing and camera scanning; payload includes IP, port, PIN, TLS fingerprint, single-use nonce and five-minute expiry.
- [x] Receiver PIN rate limiting: five failed attempts cause a 60-second lockout.
- [x] Received Files manager: browse, open, share, export through Android document picker and delete; shows total received-file size and device available space.
- [x] CI packages Debug APK and Source ZIP artifacts.
- [x] Stable Release signing configuration and manual signed-release workflow prepared; requires four repository Actions secrets.
- [x] Receive-side filename sanitization preserves Unicode letters/marks (including Bangla), normalizes names to NFC, and blocks path separators/control characters and leading-dot traversal names.
- [x] Receiver checks available storage before accepting transfer payloads and returns a clear insufficient-space reason to the sender; aggregate file-size overflow is rejected safely.
- [x] Receiver writes each incoming file to a unique hidden temporary file, flushes it to disk, verifies SHA-256, then renames it to the final filename. Abandoned .part files older than 24 hours are cleaned when the receiver starts.
- [x] Protocol v2 negotiation and compatibility path: versioned header + explicit ACK; same-pinned-certificate reconnect for legacy fallback only if the peer closes before ACK. No fallback on TLS/fingerprint failure. Older installed APK interoperability still needs two-device testing.
- [x] Private binary resume manifest store with strict validation, atomic replacement, 20-record cap and seven-day expiry; unit tested.
- [x] Immutable sender source staging: ContentResolver streams are copied to app-private no-backup storage, size/hash checked and fsynced; 2 GiB quota, 16 MiB reserve and seven-day stale cleanup.
- [x] Receiver 1 MiB chunk checkpoint writer is connected to negotiated chunk receive: each accepted frame is validated, appended, fsynced and then committed to the private manifest. Interrupted I/O preserves the hidden partial file and manifest; successful full-file SHA-256 verification atomically finalizes the file and removes its manifest.
- [x] Authenticated resume negotiation is integrated into the v2 chunk protocol. After TLS pinning, PIN validation and fresh receiver approval, sender and receiver exchange the persisted transfer ID, pinned receiver fingerprint, ordered file identities and SHA-256 digests. Receiver validates the matching checkpoint, source digest, partial-file path and committed offset, truncates uncommitted tail bytes, and returns a bounded resume offset. Sender re-verifies every staged source and continues from that offset. Legacy fallback remains separate and does not send the resume handshake.
- [x] Added sender Resume/Cancel controls for saved interrupted transfers. Pending sessions retain their immutable staged sources for up to seven days; successful resume or explicit cancellation removes the saved session and staged copies.
- [x] Resume manifest format v2 binds each receiver checkpoint to the full source SHA-256 digest. Storage preflight after resume negotiation checks only the bytes still required.
- [x] Added receiver checkpoint coordinator tests for offset recovery, tail truncation, receiver identity mismatch, file metadata mismatch, changed source digest and invalid partial files. Added protocol capability dependency tests.
- [x] Added and integrated negotiated chunk-frame transfer into LocalTransferEngine: new sender advertises the chunk capability; receiver validates transfer UUID, file index, exact sequential byte offset and bounded payload (max 1 MiB) before writing. Sender uses 1 MiB chunks. Old legacy raw transfer remains available through the existing same-pinned-certificate fallback. The isolated codec has six focused tests and protocol tests cover capability acceptance/unknown-bit rejection. Durable fsync checkpoints are not yet connected to this network path.

## Automated CI verification
- Builds #168, #169 and #170 completed successfully. All unit tests, Debug APK builds, APK uploads and Source ZIP packaging/uploads passed.
- Build #167 passed the isolated durable chunk writer tests, Debug APK build and artifact packaging.
- Build #163 passed source staging tests, Debug APK build and artifact packaging.
- Build #143 passed all resume-manifest tests and artifact packaging.
- Protocol negotiation builds #155 and #159 succeeded; intermediate #156–#158 failed from a syntax concatenation and were fixed before #159.
- Earlier successful CI includes Builds #34, #35, #36, #37, #40, #52, #57, #58, #64, #67, #72, #81–#88, #96, #97, #102, #109 and #112–#127.
- CI success verifies automated unit tests, compilation and packaging only. It does not prove that two physical devices can connect or transfer files correctly.

## Remaining work
- [x] Integrate chunk capability negotiation and chunk framing into LocalTransferEngine while preserving legacy transfer path; Builds #181–#194 completed successfully.
- [x] Persist sender transfer ID, pinned receiver fingerprint, host/port, staged filenames, source sizes and SHA-256 digests in an atomic private sender session store. Staged source copies now live in no-backup app storage and are retained for up to seven days after transport I/O failures. Nine sender-store tests added, including full staged-file size/SHA-256 verification before reconnect. TLS authentication failures do not retain a pending session. [ ] Load these sessions into a Resume UI and use them in reconnect negotiation.
- [x] Add reconnect negotiation that loads the sender session, validates staged file size/hash and same pinned receiver certificate, then repeats PIN validation and receiver approval. Integrated into LocalTransferEngine; physical reconnect tests remain pending.
- [x] Connect DurableChunkWriter to incoming chunk handling with per-chunk fsync and manifest checkpointing; validate offsets and finalize only after full-file SHA-256. [ ] Reconnect must load and verify the saved checkpoint before continuing.
- [x] Add Send-screen Interrupted Transfers list with Resume and Cancel; ordinary Retry remains restart-from-zero.
- [ ] Add end-to-end socket tests for interruption/reconnect, completed-file boundary, replay and legacy/new negotiation; current unit tests cover the resume codec, checkpoint store, source digest binding, offset and partial-file validation. Low-storage and duplicate-name physical tests remain pending.
- [ ] Simultaneous multi-device receiving/sending remains unimplemented; current group sending is sequential.
- [ ] Online/remote transfer; architecture and provider requirements are documented in REMOTE_TRANSFER_PLAN.md. No provider or credentials are configured.
- [ ] Public Downloads/MediaStore save; currently app-specific Received storage with SAF export.
- [ ] Physical-device verification: install/launch, QR camera scan, NSD discovery, hotspot compatibility, TLS fingerprint mismatch, correct/incorrect PIN, cancel, pause/resume, retry, large files and Received Files operations.
- [ ] Configure the four XferGo signing secrets in SIGNING_SETUP.md, then run the Signed Android Release workflow.
- [ ] Complete two-device acceptance tests in TEST_PLAN.md and fix failures before calling the app production-ready.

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
- Some content providers do not report file sizes; those files are rejected.
- QR code contains connection credentials and must be shared only with a trusted nearby device.
- Durable byte-offset resume is now integrated in code, including saved-session UI and authenticated offset negotiation, but has not yet been verified between two physical phones. Pause/resume still works on a live socket; Retry starts from byte zero, while the new Resume action uses the saved session.
- The chunk codec and checkpoint writer are tested groundwork, not a working resume feature.

## Delivery phases
1. Foundation and UI — prototype completed.
2. LAN transfer, security and supporting features — implemented with remaining gaps listed above.
3. Final bug fixing, real-device testing, signed Release APK and Source ZIP.
