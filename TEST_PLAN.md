# XferGo Test Plan

This checklist separates automated build checks from tests that require real Android devices.

## A. Automated CI checks

- [x] Build #603: all 199 unit tests, Debug APK build, Debug APK artifact upload and Source ZIP packaging/upload passed after remote Resume/Cancel UI, session-close preservation, non-blocking TLS cancellation and DataChannel-close recovery changes.
- [x] Build #578: zero-byte file support, remote process-restart resume integration, two-phase receiver completion acknowledgement, all unit tests, Debug APK build and APK/Source ZIP artifacts passed.
- [x] Build #138: Debug APK compiles and packages.
- [x] Build #138: Source ZIP artifact is created and uploaded.
- [x] Signed Release workflow #1 attempt 2 (run ID 49046347988) completed successfully on 2026-12-13; signing secrets validated, Release APK built, V2 signature verified and artifact uploaded.

A successful CI run is not evidence that two devices can transfer files successfully.

- [x] Build #138: initial resume manifest unit tests pass (save/load, invalid offset, unsafe filename, expiry and deletion).
- [x] Build #143: adversarial manifest tests pass (canonical UUID, malformed partial filename UUID, truncated metadata cleanup and record cap).
- [x] Build #163: immutable source staging tests pass (exact byte/hash, short/long source rejection, cache quota and cancellation cleanup); Debug APK and Source ZIP uploaded.
- [x] Build #167: durable chunk writer tests pass (sequential 1 MiB-bounded checkpoints, strict offsets, fsync-before-manifest, uncommitted-tail truncation and committed-prefix hash); Debug APK and Source ZIP uploaded.
- [x] Build #222: receiver resume coordinator, manifest v2 source-digest binding, protocol capability tests, all unit tests, Debug APK and Source ZIP passed/uploaded.
- [x] Build #226: integrated durable-resume implementation and documentation passed unit tests, Debug APK build and artifact packaging/upload.
- [x] Build #240: manifest v3 completed-file checkpoint, multi-file resume advancement, final COMPLETE response, all unit tests, Debug APK build and APK/Source ZIP artifact uploads passed.
- [x] Build #248: loopback socket disconnect/reconnect resumes from a durable chunk offset, verifies the complete file SHA-256, finalizes the file, and passes unit tests plus Debug APK/Source ZIP packaging.
- [x] Resume manifest format v3 stores the full source SHA-256 identity and completed-file state; malformed/truncated metadata, invalid digests, unsafe completed names and incomplete completed offsets are rejected by unit tests.
- [x] Network protocol is integrated with the chunk checkpoint writer and reconnect handshake; this is no longer isolated groundwork.
- [x] Protocol header unit tests cover legacy count boundaries, version-2 parsing, unsupported version, unknown capability flags, resume-capability dependency and invalid file-count bounds.
- [x] Versioned sender waits for the explicit receiver ACK before metadata and resume handshake.
- [x] Sender has a same-pinned-certificate legacy fallback only on pre-ACK EOF; the fallback path does not send resume frames.
- [x] Resume sender re-verifies staged file sizes and SHA-256 before reconnect; receiver validates transfer ID, TLS fingerprint, file index/name/size/digest and committed offset.
- [x] Receiver re-hashes already-finalized files on reconnect and advances to the next file, or returns COMPLETE when the entire multi-file batch is already finalized.
- [x] Fault-injection tests simulate atomic manifest replacement failure during both update and first save; verify the previous committed manifest remains readable, no incomplete new manifest is exposed, and temporary files are cleaned.
- [x] Recovery test covers process death after final-file rename but before the completed manifest checkpoint, including collision-safe final names.
- [x] Loopback socket integration test covers disconnect after a committed chunk, reconnect with the same transfer ID, resume from the saved offset and full-file integrity verification.
- [x] Receiver coordinator recovers the narrow crash window after final rename but before completed-checkpoint persistence, and refuses promotion when the committed offset is incomplete.
- [x] Atomic-manifest update/first-save fault injection preserves the old checkpoint and cleans temporary files (Build #268).
- [x] Combined TLS + PIN + receiver approval decision + payload test (Build #291) and secure TLS resume reconnect test (Build #295).
- [x] Receiver partial-file retention tests verify resumable .part payloads are kept throughout the seven-day sender/manifest retention window, expire after that window, and are not deleted for future/unknown timestamps.
- [x] Admission-stage socket tests verify QR expiry/nonce rejection and that malformed protocol headers do not consume the QR nonce.
- [x] Replayed single-use QR is rejected before the v2 header ACK; legacy header admission remains accepted without a v2 ACK (Build #299).
- [x] Sender automatic v2-to-legacy reconnect over the same pinned TLS identity is covered by a two-session integration test, and invalid ACK is confirmed not to downgrade (Build #320).
- [x] Shared PIN rate limiting test: 20 simultaneous incorrect attempts share one five-attempt/60-second lockout (Build #345).
- [x] Single-use QR nonce concurrency test: exactly one of two simultaneous valid attempts is admitted (Build #346).
- [x] Production accepted-socket dispatcher loopback tests cover concurrent TLS-pinned transfers, cancellation isolation, capacity-full rejection, executor rejection cleanup, handler exceptions, socket shutdown and scheduling races (Build #377 and subsequent test runs).
- [x] StoragePreflightTest boundary checks: exact capacity, extra capacity, insufficient capacity, zero capacity, and negative inputs (six tests; Build #386 onward).
- [x] Storage preflight is checked before payload acceptance and rechecked for resumed bytes.
- [x] Build #390: all unit tests pass, including resume, legacy fallback, TLS pinning/admission and Storage Preflight tests; Debug APK builds and uploads; Source ZIP packages and uploads.
- [x] Build #390: wrong-fingerprint concurrent TLS teardown is treated as a rejection only when it occurs before the TLS handshake completes; sender-side exact certificate pin assertion remains authoritative.
- [ ] Actual Android UI and AndroidKeyStore test on a physical device remain pending.
- [ ] Actual older installed APK interoperability still needs two-device testing.
- [ ] Verify sender/receiver protocol v2 and durable-resume interoperability on two physical Android devices.

## B. Single-device checks (Samsung Galaxy M12, Android 13)

Latest verified artifacts: CI #603 (commit a508093a8d042d9eb3d72ade0569d6b5d945f9ee) completed Unit Tests, Debug APK build/upload, and Source ZIP package/upload successfully. Artifact archives are listed by GitHub; their contents have not been downloaded and independently inspected in this session.

- [ ] Install APK and launch without a crash.
- [ ] Home screen navigation opens Send, Receive, Received Files and History.
- [ ] Android document picker can select multiple file types.
- [ ] Camera permission can be granted and QR scanner opens.
- [ ] Received Files screen can refresh, open, share, export and delete a test file.
- [ ] Save to Downloads writes complete files under Downloads/XferGo on Android 10+; on Android 8/9 it opens the document picker fallback.
- [ ] Received Files storage panel shows total received-file size and device available space accurately.
- [ ] App can be closed and reopened without losing a still-valid device TLS identity. Expired or incomplete identities rotate and require peers to scan the new fingerprint.
- [x] Certificate validity-window logic rejects not-yet-valid and expired certificates; Build #316 passed.

## C. Two-device LAN checks

Both devices must be on the same Wi-Fi network or one phone's hotspot.

- [ ] Receiver starts and shows IP, six-digit PIN, TLS fingerprint and QR code.
- [ ] Sender discovers receiver through nearby search, or connects using manual IP.
- [ ] QR scan fills IP, PIN and fingerprint; expired/old QR is rejected.
- [ ] Incorrect fingerprint is rejected before transfer data is sent.
- [ ] Correct PIN allows receiver to review and approve the incoming file list.
- [ ] Receiver decline stops the send cleanly.
- [ ] Send one small image, one large video, a PDF, an APK and an archive.
- [ ] Send several files in one batch.
- [ ] Verify every received file opens and has the expected size/content.
- [ ] Sender pause/resume continues the same active transfer.
- [ ] Force a Wi-Fi/hotspot interruption during a large transfer; confirm the sender shows an Interrupted Transfer with Resume and Cancel.
- [ ] Resume from a saved session on the same receiver and verify the sender continues from the committed offset, not byte zero.
- [ ] Close/reopen the sender app, then resume using the saved staged source and current receiver PIN.
- [ ] Restart the receiver app, then resume while its matching partial file and manifest are still within retention.
- [ ] Change the selected/staged source content or digest and confirm resume is rejected.
- [ ] Attempt resume against a different receiver TLS fingerprint and confirm it is rejected.
- [ ] Cancel a saved interrupted session and confirm its sender manifest and staged copies are removed.
- [ ] Interrupt between files in a multi-file batch and confirm completed files are not retransmitted when the next-file checkpoint exists.
- [ ] Sender cancel stops the transfer; receiver-side cancel removes the incomplete file and keeps listening.
- [ ] Retry restarts the selected files from the beginning.
- [ ] Interrupted .part files remain hidden and resumable only when their manifest/checkpoint is valid; invalid or hash-mismatched files must never appear as completed files.
- [ ] A received file becomes visible under its final name only after the complete SHA-256 check succeeds.
- [ ] On receiver startup, abandoned hidden .part files older than seven days are removed while recent resumable temporary files are retained.
- [ ] Five incorrect PIN attempts trigger the 60-second lockout.
- [ ] A second sender can connect after the first session finishes.
- [ ] Nearby discovery works across the chosen router/hotspot.
- [ ] Repeat concurrent admission and transfer tests on two physical Android devices.

## D. Important limits to validate

- [ ] Very large files and low-storage conditions.
- [ ] Confirm receiver rejects a batch before payload transfer when free storage is below the total selected size, and sender displays the returned storage requirement.
- [ ] Screen lock/background behavior during an active transfer.
- [ ] Hotspot owner/client combinations on the Android versions available.
- [ ] Unicode and long filenames.
- [ ] App process termination during a transfer.

## E. Release acceptance

Do not call the app production-ready until the real-device tests above have been completed and all failures have been fixed. Record device models, Android versions, file types/sizes and results in PROGRESS.md.

## F. Concurrent receiving (implemented; end-to-end checks pending)

- [x] Receiver admission is capped at two active sessions using a fixed two-worker executor; third connection is rejected without stopping listener (code + registry/capacity tests; full network test pending).
- [x] Listener requests a two-connection OS accept backlog to align with the two active workers (Build #374); verify overload behavior on Android/router stacks because the backlog is OS-managed and may be treated as a hint.
- [x] Each sender receives an independent approval decision and progress state (JVM registry tests + Receive UI wiring).
- [x] Cancelling one session closes only its owned socket and approval gate (registry isolation tests).
- [x] JVM production-dispatcher loopback test: a wrong-fingerprint TLS peer is rejected while the trusted peer completes and verifies its payload (Build #377); physical-device confirmation remains pending.
- [x] Shared PIN rate limiting cannot be bypassed by parallel connection attempts (20 parallel wrong-PIN attempts serialize into one shared five-attempt/60-second lockout; Build #345).
- [x] The single-use QR nonce remains single-use under concurrent attempts; exactly one of two simultaneous valid attempts is admitted (Build #346). Refreshing QR creates a new pairing session in receiver setup; physical camera/refresh UX still pending.
- [x] Receiver shutdown closes registered sessions and shuts down workers (registry tests; Android runtime test pending).
- [x] Two concurrent TLS-pinned loopback senders transfer distinct payloads through the production accepted-socket dispatcher; both payloads pass SHA-256 verification (Build #377).
- [x] Existing resume, legacy fallback, TLS pinning and transfer-admission tests pass in latest successful CI run (#390). Storage preflight boundary tests and resumed-transfer checks are included; real-device low-storage behavior remains pending.

## G. Concurrent receiver security checks (2026-12-12)

- [x] Build #345: 20 simultaneous incorrect-PIN attempts are serialized; the fifth attempt triggers the 60-second lockout and remaining attempts are blocked.
- [x] Build #346: two simultaneous valid connections race to consume the same single-use QR nonce; exactly one receives the versioned protocol ACK and the other is rejected.
- [x] Concurrent TLS-pinned loopback senders complete distinct transfers and both payloads pass SHA-256 verification (Build #377).
- [x] Cancel one concurrent TLS session and verify the other completes successfully with SHA-256 verification (Build #377).
- [ ] Repeat concurrent admission and transfer tests on two physical Android devices.


## Signed Release artifact verification (2026-12-13)
- [x] GitHub Actions Signed Android Release workflow #1, attempt 2: success.
- [x] apksigner verified APK Signature Scheme v2 and reported the XferGo Release certificate.
- [x] Release artifact XferGo-release (artifact ID 16647514893) downloaded; ZIP integrity verified.
- [ ] Install and launch the signed Release APK on Samsung Galaxy M12 / Android 13.
- [ ] Complete all remaining physical-device and two-device acceptance checks above before describing the app as production-ready.
- [ ] Remote/Internet transfer is outside the current LAN-only implementation. It requires selecting and configuring a signaling service; TURN relay may incur bandwidth charges. No provider or credentials are configured.


## G. Internet/remote WebRTC transfer and resume

### Automated checks

- [x] Stable per-install Android Keystore P-256 identity creation, mutual challenge-response, tampered proof rejection and same-role rejection are covered by JVM tests. Actual Android Keystore persistence still needs a physical device.
- [x] Stable peer public-key fingerprints are used for sender and receiver checkpoint binding; per-connection DTLS fingerprints are transport-only.
- [x] Receiver checkpoint tests cover fsync-before-offset commit, store recreation, local/remote identity mismatch rejection, expiry and staged-file integrity.
- [x] Sender store tests cover process-restart discovery, staged-source size/SHA-256 verification, peer identity mismatch rejection and zero-byte source restore.
- [x] Remote protocol tests cover fresh receiver approval before RESUME_REQUEST, no sender chunks before offset response, receiver payload blocking during offset negotiation, bounded offset frames, sequential offset validation and finalization acknowledgement.
- [x] End-to-end JVM integration test simulates interruption after a committed chunk, recreates sender/receiver stores and controllers, re-pairs, re-approves, resumes at the committed offset, verifies full SHA-256 and confirms sender staging remains until receiver completion acknowledgement.
- [x] Zero-byte remote files complete through offset negotiation without sending data chunks.
- [x] Receiver finalization copies and re-verifies files before sending COMPLETED; abandoned temporary finalization copies are cleaned on next startup.
- [x] Saved sender transfers have Resume and Cancel controls. Ending a remote session closes the connection but preserves incomplete sender/receiver checkpoints; explicit Cancel discards them.
- [x] CI #603 passed all 199 unit tests, Debug APK build, APK artifact upload and Source ZIP packaging/upload, including non-blocking TLS cancellation and DataChannel-close recovery tests.

### Physical-device checks still pending

- [ ] Pair two physical Android phones using a fresh QR; verify stable identity exchange before any file manifest is accepted.
- [ ] Receiver must see the file list and explicitly approve before resume negotiation or payload data.
- [ ] Send files across same Wi-Fi, hotspot and different Internet networks. Record which carrier/NAT combinations fail with STUN-only direct connectivity.
- [ ] Interrupt after a committed chunk, close/reopen sender app, create a fresh QR session, re-verify the same receiver identity, approve on receiver and confirm transfer continues from committed offset.
- [ ] Repeat with receiver app process killed/reopened; confirm Android Keystore identity persists and saved checkpoint restores.
- [ ] Change/reinstall one device identity and verify old checkpoints are rejected safely.
- [ ] Cancel a saved sender transfer and verify staged source files and metadata are deleted.
- [ ] End a remote session without Cancel and verify incomplete sender staging/receiver checkpoint are retained for the next fresh pairing.
- [ ] Send zero-byte, small, large, multi-file and duplicate-name batches; verify final names, sizes and SHA-256.
- [ ] Test low-storage rejection before payload transfer and storage exhaustion during transfer.
- [ ] Verify receiver decline, sender cancel, receiver cancel, transport disconnect, QR expiry and reconnect behavior.
- [ ] Test restrictive carrier NAT/firewall behavior. Do not assume all Internet networks work without a TURN relay.
