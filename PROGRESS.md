# XferGo Project Progress

Last updated: 2026-12-13 (remote resume implementation)

## Product decisions
- Android app: XferGo.
- Target device for later real-device testing: Samsung Galaxy M12, Android 13, 6 GB RAM.
- LAN transfer must work without internet, API keys, accounts or cloud services.
- Optional online/remote transfer uses Firebase signaling and STUN-only WebRTC direct connectivity. TURN relay is not configured; some carrier NAT/firewall combinations may require a relay and could incur costs.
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
- [x] Receiver accepts up to two concurrent sender sessions while the Receive screen remains open (supersedes the original sequential-only implementation).
- [x] Group send to up to 10 saved receivers sequentially (not simultaneously).
- [x] Local transfer history (up to 200 metadata records).
- [x] Nearby-device discovery using Android NSD/mDNS, with manual IP fallback.
- [x] Android Keystore-backed RSA-2048 TLS identity and SHA-256 certificate fingerprint pinning. Expired, not-yet-valid or incomplete stored identities are rotated before the receiver socket opens; peers must scan the newly displayed fingerprint after rotation.
- [x] QR pairing and camera scanning; payload includes IP, port, PIN, TLS fingerprint, single-use nonce and five-minute expiry.
- [x] Receiver PIN rate limiting: five failed attempts cause a 60-second lockout. Added deterministic clock-injected tests for the fifth-attempt threshold, exact 60-second expiry, countdown rounding and correct-PIN counter reset; Build #303 passed.
- [x] Received Files manager: browse, open, share, export through Android document picker and delete; shows total received-file size and device available space.
- [x] Received Files manager can save directly to Downloads/XferGo through MediaStore on Android 10+; Android 8/9 uses the existing document picker export flow. Copying runs off the main thread and failed saves remove the incomplete Downloads item.
- [x] CI packages Debug APK and Source ZIP artifacts.
- [x] Stable Release signing configuration and manual signed-release workflow prepared; all four repository Actions secrets are configured. A signed Release workflow succeeded on an earlier commit; the final current commit still needs its own signed Release build after physical acceptance tests.
- [x] Receive-side filename sanitization preserves Unicode letters/marks (including Bangla), normalizes names to NFC, and blocks path separators/control characters and leading-dot traversal names.
- [x] Receiver checks available storage before accepting transfer payloads and returns a clear insufficient-space reason to the sender; aggregate file-size overflow is rejected safely.
- [x] Receiver writes each incoming file to a unique hidden temporary file, flushes it to disk, verifies SHA-256, then renames it to the final filename. Abandoned `.part` files are retained for the seven-day resume window and cleaned only after expiry when the receiver starts.
- [x] Protocol v2 negotiation and compatibility path: versioned header + explicit ACK; same-pinned-certificate reconnect for legacy fallback only if the peer closes before ACK. No fallback on TLS/fingerprint failure. Older installed APK interoperability still needs two-device testing.
- [x] Private binary resume manifest store with strict validation, atomic replacement, 20-record cap and seven-day expiry; unit tested.
- [x] Immutable sender source staging: ContentResolver streams are copied to app-private no-backup storage, size/hash checked and fsynced; 2 GiB quota, 16 MiB reserve and seven-day stale cleanup.
- [x] Live WebRTC receiver writes each accepted chunk through RemoteDurableCheckpointStore; file bytes are fsynced before committed offsets are persisted. Incomplete checkpoints survive bridge/process teardown and are bound to local and verified remote stable identities.
- [x] WebRTC remote protocol has its own bounded RESUME_REQUEST/RESUME_RESPONSE frames. Fresh receiver approval is required before the sender requests offsets; sender payload is blocked until the receiver returns validated committed offsets.
- [x] Remote sender saved-session discovery, Resume and Cancel actions are connected to RemoteSenderResumeStore. Resume requires a fresh QR pairing, stable identity verification and fresh receiver approval; the LAN Resume UI remains separate.
- [x] Remote WebRTC uses its own identity-bound checkpoint format, reconstructs SHA-256 state by re-hashing committed partial bytes, resumes from verified offsets and verifies final size/hash before finalization. The LAN manifest format v3 remains separate.
- [x] Added LAN/TCP receiver checkpoint coordinator tests. These do not exercise the remote WebRTC transfer path.
- [x] Added LAN/TCP multi-file recovery tests and separate remote WebRTC multi-file resume support, with stable peer identity binding, durable offsets and SHA-256 reconstruction.
- [x] LAN/TCP and remote WebRTC checkpoint retention are both bounded to seven days, with separate stores and cleanup paths.
- [x] Integrated negotiated chunk-frame transfer and durable resume into LocalTransferEngine for LAN/TCP. This does not apply to the separate WebRTC remote transfer implementation.

## Automated CI verification
- Build #240 completed successfully after the multi-file completed-checkpoint changes: all unit tests, Debug APK build, APK upload, Source ZIP packaging and upload passed.
- Build #324 passed the reconciled test plan and the complete current unit-test suite, Debug APK build, APK artifact upload and Source ZIP packaging/upload.
- Build #320 passed invalid-ACK no-downgrade tests plus all unit tests, Debug APK build, APK artifact upload and Source ZIP packaging/upload.
- Build #316 passed TLS certificate validity-window tests, all unit tests, Debug APK build, APK artifact upload and Source ZIP packaging/upload.
- Build #312 passed sender-side automatic v2-to-legacy reconnect tests over pinned TLS, all unit tests, Debug APK build, APK artifact upload and Source ZIP packaging/upload.
- Build #306 passed receiver process-restart recovery tests, all unit tests, Debug APK build, APK artifact upload and Source ZIP packaging/upload.
- Build #303 passed deterministic PIN lockout/reset tests, all unit tests, Debug APK build, APK artifact upload and Source ZIP packaging/upload.
- Build #299 passed QR replay-before-ACK and legacy-header admission tests, all unit tests, Debug APK build, APK artifact upload and Source ZIP packaging/upload.
- Build #295 passed secure TLS + PIN + approval + durable-resume reconnect integration tests, all unit tests, Debug APK build, APK artifact upload and Source ZIP packaging/upload.
- Build #291 passed combined TLS + PIN + receiver approval gate + payload socket integration tests, all unit tests, Debug APK build, APK artifact upload and Source ZIP packaging/upload.
- Build #285 passed receiver approval gate tests, all unit tests, Debug APK build, APK artifact upload and Source ZIP packaging/upload.
- Build #278 passed real TLS fingerprint pinning loopback socket tests, all unit tests, Debug APK build, APK artifact upload and Source ZIP packaging/upload.
- Build #273 passed transfer-admission loopback socket tests and all unit tests, Debug APK build, APK artifact upload and Source ZIP packaging/upload.
- Build #268 passed atomic manifest replacement fault-injection tests, all unit tests, Debug APK build, APK artifact upload and Source ZIP packaging/upload.
- Build #248 passed the loopback socket interruption/reconnect test plus all unit tests, Debug APK build and APK/Source ZIP artifact upload steps.
- Builds #168, #169 and #170 completed successfully. All unit tests, Debug APK builds, APK uploads and Source ZIP packaging/uploads passed.
- Build #167 passed the isolated durable chunk writer tests, Debug APK build and artifact packaging.
- Build #163 passed source staging tests, Debug APK build and artifact packaging.
- Build #143 passed all resume-manifest tests and artifact packaging.
- Protocol negotiation builds #155 and #159 succeeded; intermediate #156–#158 failed from a syntax concatenation and were fixed before #159.
- Earlier successful CI includes Builds #34, #35, #36, #37, #40, #52, #57, #58, #64, #67, #72, #81–#88, #96, #97, #102, #109 and #112–#127.
- CI success verifies automated unit tests, compilation and packaging only. It does not prove that two physical devices can connect or transfer files correctly.

## Remaining work
- [x] Integrate chunk capability negotiation and chunk framing into LocalTransferEngine while preserving legacy transfer path; Builds #181–#194 completed successfully.
- [x] Persist sender transfer ID, pinned receiver fingerprint, host/port, staged filenames, source sizes and SHA-256 digests in an atomic private sender session store. Staged source copies now live in no-backup app storage and are retained for up to seven days after transport I/O failures. Nine sender-store tests added, including full staged-file size/SHA-256 verification before reconnect. TLS authentication failures do not retain a pending session. These sessions are loaded into the Resume UI and consumed by reconnect negotiation.
- [x] Add reconnect negotiation that loads the sender session, validates staged file size/hash and same pinned receiver certificate, then repeats PIN validation and receiver approval. Integrated into LocalTransferEngine; physical reconnect tests remain pending.
- [x] Connect DurableChunkWriter to incoming chunk handling with per-chunk fsync and manifest checkpointing; validate offsets and finalize only after full-file SHA-256. Reconnect loads and verifies the saved checkpoint before continuing.
- [x] Add Send-screen Interrupted Transfers list with Resume and Cancel; ordinary Retry remains restart-from-zero.
- [x] Add a loopback socket integration test that disconnects after a durable chunk, reconnects with the same transfer ID, resumes at the committed offset, verifies the full SHA-256 and finalizes the file; Build #248 passed.
- [x] Extracted the production transfer-admission stage used by LocalTransferEngine immediately after pinned TLS handshake. Added loopback socket tests for valid PIN and versioned-header ACK, invalid PIN rejection, expired QR rejection, foreign/stale QR rejection, and malformed-header rejection without consuming the QR nonce. Build #273 passed all unit tests, Debug APK build, APK artifact upload and Source ZIP packaging/upload. These tests exercise the production admission code over loopback TCP; they do not themselves perform a TLS handshake or receiver UI approval.
- [x] Added actual loopback TLS socket integration tests with ephemeral RSA/X.509 certificates. Matching pinned SHA-256 fingerprint completes the TLS handshake and exchanges application bytes; mismatched fingerprint is rejected during TLS handshake before app protocol data. Test-only Bouncy Castle dependency is isolated to unit tests. Build #278 passed all unit tests, Debug APK build, APK artifact upload and Source ZIP packaging/upload.
- [x] Extracted `ReceiverApprovalGate` and wired LocalTransferEngine's production receive path to its one-shot decision. Added six tests for explicit approval, explicit decline, timeout, cancellation, first-decision-wins and concurrent approval/cancel races. Build #285 passed all unit tests, Debug APK build, APK artifact upload and Source ZIP packaging/upload. Three intermediate builds (#282–#284) failed on the temporary refactor (`accepted` local reference); corrected before #285.
- [ ] Physical Android Keystore identity creation/persistence and actual receiver approval UI test on device. Two-device LAN/remote interoperability, low-storage behavior, end-to-end duplicate-name behavior and actual older-APK compatibility remain pending.
- [x] Concurrent receiving for up to two senders is implemented and JVM loopback-tested; physical multi-device confirmation remains pending. Group sending to up to 10 receivers remains sequential.
- [x] Optional Internet/remote transfer implemented with Firebase signaling and WebRTC direct DataChannel (STUN-only). TURN relay is not configured; carrier NAT/firewall may prevent some connections. Physical cross-network acceptance remains pending.
- [x] Public Downloads/MediaStore save added for Android 10+; older Android versions use SAF export. Device verification remains pending.
- [ ] Physical-device verification: install/launch, QR camera scan, NSD discovery, hotspot compatibility, TLS fingerprint mismatch, correct/incorrect PIN, cancel, pause/resume, retry, large files and Received Files operations.
- [x] Configured all four XferGo signing secrets and completed Signed Android Release workflow #1, attempt 2 (run ID 49046347988) on 2026-12-13. Build, keystore decode, v2 APK signature verification and artifact upload all succeeded.
- [ ] Complete two-device acceptance tests in TEST_PLAN.md and fix failures before calling the app production-ready.

## Release signing secrets
- XFERGO_KEYSTORE_BASE64
- XFERGO_KEYSTORE_PASSWORD
- XFERGO_KEY_ALIAS
- XFERGO_KEY_PASSWORD

No keystore, private key or password is committed to the repository. Do not replace or lose the XferGo keystore after publishing the first signed APK.

## Completed implementation: bounded concurrent receiving
- [x] Inspected the production accept loop, `ReceiverTask`, approval gate and Receive UI. Confirmed the receiver currently handles each accepted socket inline and the UI exposes only one pending approval/progress state.
- [x] Added `MULTI_RECEIVER_PLAN.md` with a conservative two-active-session limit, bounded admission queue, per-session socket/approval/cancellation/progress ownership, shared PIN lockout, preserved single-use QR replay protection, and staged implementation/test criteria.
- [x] Added `ReceiverSessionCapacity` (two active permits) and `ReceiverSessionRegistry` with unique session IDs, independent approval gates, per-session socket ownership, isolated cancellation, duplicate-ID protection and shutdown cleanup. JVM tests cover capacity, parallel admission, independent decisions, cancellation isolation, late socket attachment and shutdown.
- [x] Wired the registry into `LocalTransferEngine` accept loop and exposed per-session callbacks to Receive UI; production socket-dispatch boundary is covered by loopback tests.

## Known limitations
- LAN transfer requires both devices on the same Wi-Fi/hotspot network. Optional Internet/remote transfer uses WebRTC STUN-only direct connectivity; it may fail through restrictive carrier NAT/firewalls because no TURN relay is configured.
- Receiver must keep the Receive screen open and approve each incoming transfer.
- Up to two incoming sender sessions can be active concurrently; a third accepted connection is rejected while capacity is full.
- Received files are stored in app-specific external storage; use Export to copy to a public folder.
- Some content providers do not report file sizes; those files are rejected.
- QR code contains connection credentials and must be shared only with a trusted nearby device.
- Durable byte-offset resume now includes completed-file checkpoints for multi-file batches. A reconnect verifies completed-file content and advances to the next file, or completes without retransmitting when all files were already finalized. This has passed unit tests and CI but has not yet been verified between two physical phones. Pause/resume still works on a live socket; Retry starts from byte zero, while the new Resume action uses the saved session.

## Delivery phases
1. Foundation and UI — prototype completed.
2. LAN transfer, security and supporting features — implemented with remaining gaps listed above.
3. Final bug fixing, real-device testing, signed Release APK and Source ZIP.


## Multi-receiver implementation update (2026-12-12)
- [x] Replaced sequential accept-loop handling with a fixed two-worker receiver executor and a hard limit of two active sessions; excess connections are closed while the listener remains available.
- [x] Added per-session IDs, sockets, approval gates, cancellation and cleanup. Receiver shutdown closes active sessions and stops workers.
- [x] Receive UI now queues separate incoming approval requests and displays independent progress cards with per-session Cancel controls.
- [x] Error/completion/progress callbacks carry session IDs so one session's UI state can be cleared without removing another session.
- [x] Added JVM tests for capacity bounds, parallel admission, independent approval/cancellation, socket isolation, shutdown, late socket attachment and duplicate IDs.
- [x] Build #339 (commit `22ab935c1875214559886e44649e2565fba78522`) passed every CI step: unit tests, Debug APK build/upload, Source ZIP packaging/upload.
- [ ] Two-sender end-to-end socket transfer and physical-device performance remain unverified. Current QR nonce remains single-use; refresh QR between senders.


## Latest automated verification (2026-12-12)
- [x] Build #345: concurrent PIN-attempt lockout test passed; unit tests, Debug APK build and Source ZIP upload succeeded.
- [x] Build #346: two simultaneous valid admission attempts using the same single-use QR nonce were raced; exactly one authentication succeeds and receives the versioned-header ACK, while the other is rejected. Unit tests, Debug APK build and Source ZIP upload succeeded.
- These are JVM automated tests. They do not establish that AndroidKeyStore, the production receiver service, or two physical phones have passed concurrent transfer testing.
- Next: add/verify a concurrent TLS-pinned multi-peer transfer integration test, including independent file integrity and failure/cancellation isolation; then perform physical-device checks when a second phone is available.


## Production receiver dispatcher lifecycle review (2026-12-12)
- [x] Extracted and inspected the production accepted-socket dispatcher used by `LocalTransferEngine`.
- [x] Added loopback tests proving cancellation of one production-dispatched session does not interrupt another session.
- [x] Added production-boundary tests for capacity-full socket rejection, executor rejection cleanup, handler-exception permit release, and registry shutdown closing an active dispatched socket.
- [x] Made the concurrent cancellation test wait for registry cleanup after worker completion to avoid asserting during the small worker-finally race.
- [x] Build #362 verified the dispatcher lifecycle tests, including executor rejection cleanup, handler-exception permit release and active-socket shutdown; all unit tests, Debug APK build/upload and Source ZIP packaging/upload passed.
- [x] Build #363 verified the progress documentation update; all CI steps passed.
- [x] Added `shutdownBetweenAdmissionAndWorkerSchedulingClosesSocketAndReleasesCapacity()` to cover shutdown in the admission-to-scheduling race. Build #364 (commit `dc87310e844d598f4e20361ff74688e6c14befb9`) passed all unit tests, Debug APK build/upload and Source ZIP packaging/upload.
- [ ] Review remaining production lifecycle edge cases and run the full CI suite after any fixes.

## Concurrent TLS transfer integration update (2026-12-12)
- [x] Extended the concurrent two-peer loopback test to use the production accepted-socket dispatcher; both pinned TLS peers pass transfer admission, receiver approval, independent payload receipt and SHA-256 checks.
- [x] Extended the cancellation-isolation test to use the production dispatcher; cancelling one admitted session leaves the second TLS sender able to complete and verify its payload.
- [x] Build #367 (commit `de7514e3cff05696c71f99316b34fa60e91e4267`) passed all unit tests, Debug APK build/upload and Source ZIP packaging/upload.
- [ ] Add a concurrent wrong-fingerprint peer rejection/isolation test and continue reviewing production receiver lifecycle edge cases.
- [ ] These remain JVM loopback tests with ephemeral test certificates. They do not verify AndroidKeyStore identity creation, the full production LocalTransferEngine receiver loop, or two physical Android devices.


## Latest automated verification (2026-12-12, Build #372)
- [x] Fixed the concurrent wrong-fingerprint TLS integration test to recognize server-side TLS rejection across SSLException variants instead of waiting only for SSLHandshakeException.
- [x] Build #372 (commit `bd7fb57487236408231237fa9e48687c4cb9c331`) completed successfully: Unit Tests, Debug APK build, APK artifact upload, Source ZIP packaging and Source ZIP upload all passed.
- [x] The concurrent TLS test suite now passes in CI, covering two independently pinned peers, cancellation isolation, and a simultaneous wrong-fingerprint peer rejection without interrupting the trusted sender.
- [x] The receiver lifecycle suite, including concurrent stop calls and shutdown between admission and worker scheduling, is included in the successful Build #372 test run.
- [ ] Continue reviewing production receiver lifecycle and UI cleanup edge cases. Physical AndroidKeyStore and two-device tests remain pending.


## Receiver pending-connection bound (2026-12-12, Build #374)
- [x] TLS listener now creates its server socket with an explicit backlog of two pending connections, matching the two active receiver workers; excess queued peers are subject to OS backlog handling instead of an unbounded default.
- [x] Build #374 (commit `ea7cff6deca41aa7f6548c1be60d9d64e9b48f0e`) passed all unit tests, Debug APK build, APK artifact upload, Source ZIP packaging and upload.
- [x] Build #373 was an older overlapping documentation-only commit run that still contained the earlier flaky TLS test and failed that test; the later code commit Build #374 passed the corrected suite. Do not treat #373 as the current main-branch result.
- [ ] The server backlog value is an OS-level hint, not a portable guarantee of an exact pending-connection count. Validate overload behavior on Android devices and different network stacks.


## Concurrent TLS rejection test stabilization (2026-12-12, Build #377)
- [x] Removed the timing-sensitive assertion that required the server thread to observe a specific TLS rejection signal within two seconds. The authoritative client-side pinning assertion verifies that the wrong-fingerprint peer cannot complete TLS; the trusted peer must still complete its transfer and pass SHA-256 verification.
- [x] Build #377 (commit `849b6fd606764b53eaa81489fdffae4d34ebe5e7`) passed all CI steps: unit tests, Debug APK build, APK artifact upload, Source ZIP packaging and upload.
- [x] The concurrent TLS loopback tests now cover two pinned peers transferring distinct verified payloads, cancellation isolation, and a simultaneous wrong-fingerprint peer that is rejected without interrupting the trusted sender.
- [ ] Physical Android 13 / AndroidKeyStore and two-device LAN acceptance remain pending; these cannot be established by JVM loopback CI.


## Signed release verification (2026-12-13)
- [x] Signed Android Release workflow #1, attempt 2 succeeded (run ID 49046347988; commit ed4551eade3f794dfd73a349bce0eb2f5ad71640).
- [x] All workflow steps passed, including signing-secret validation, private keystore decode, Release APK build, apksigner verification and artifact upload.
- [x] APK signature verified with APK Signature Scheme v2. Certificate SHA-256: 5d1287e622e6d020d9ac3bf7166e45722a43c8372dc1ab8c88d67a532524693c.
- [x] Release artifact XferGo-release uploaded (artifact ID 16647514893; 22,440,877 bytes; expires 2027-03-13).
- [x] Release artifact downloaded for local inspection; ZIP archive integrity verified and APK extracted for delivery.
- [x] Source artifact from successful CI Build #393 downloaded and archive integrity verified; device testing remains pending.
- [ ] Physical Android 13 / AndroidKeyStore, UI, QR, LAN and two-device acceptance tests remain pending; automated JVM tests do not replace these.
- [ ] Online/remote transfer remains unimplemented. REMOTE_TRANSFER_PLAN.md requires a selected signaling provider/endpoint and an explicit TURN relay/cost decision; do not embed an unapproved public service or private credentials.

## Internet/remote transfer implementation update (2026-12-13)

- [x] Added Firebase Realtime Database signaling for short-lived offer/answer and role-separated ICE candidate exchange. Firebase is signaling-only; file bytes are not uploaded to Firebase.
- [x] Added WebRTC PeerConnection and ordered binary DataChannel transport using STUN for direct connectivity attempts.
- [x] Added temporary QR pairing with random 256-bit session ID and secret, three-minute expiry, and strict SDP/ICE bounds.
- [x] Added receiver approval, bounded manifest/control frames, sequential file chunks, size validation and SHA-256 verification before completion.
- [x] Added Android file bridge: selected files are staged in app-private cache, sent after approval, received into the same app-specific Received folder used by the existing Received Files screen, and finalized only after integrity verification.
- [x] Added Internet Transfer sender/receiver UI with QR scan/display, incoming-file review, explicit approval/decline and transfer progress.
- [x] Tightened Firebase rules: each record is nested under both the random session ID and one-time secret; host/guest writes are role-scoped; expiry comparisons use epoch seconds converted from Firebase's millisecond server clock.
- [x] Corrected ICE observer role authorization and added JVM tests for host/guest permissions and missing owner identity.
- [x] Added optional GitHub Actions secret `XFERGO_FIREBASE_CONFIG_JSON`; Android CI and signed Release workflows can inject the owner's Firebase `google-services.json` at build time without committing it. If absent, Internet Transfer shows a setup-required message and offline LAN continues to work.
- [x] Added `.gitignore` rules for local Firebase config, Android build output and signing files.
- [x] Build #448 (commit `b125dbdb`) passed unit tests and Debug APK build with the Internet Transfer UI.
- [x] Build #449 (commit `fe2f7550`) passed; remote received files were aligned with the existing Received Files directory.
- [x] Builds #452–#460 passed the role authorization, secret-path, progress, and documentation changes. The latest Firebase rules/Actions-config changes are still going through CI runs #461–#466.
- [ ] Owner must create Firebase project, enable Anonymous Authentication and Realtime Database, deploy `firebase/database.rules.json`, and add the complete Android config as Actions secret `XFERGO_FIREBASE_CONFIG_JSON`. Do not send passwords or service-account private keys.
- [ ] STUN-only connectivity is not guaranteed through every carrier NAT/firewall. TURN fallback is not configured; do not promise universal internet connectivity or introduce a paid relay without approval.
- [ ] Remote transfer currently restarts from the beginning after a connection loss; remote resume is not implemented.
- [ ] Cross-network two-device testing, Firebase live-project verification, Android 13 device testing, and final current-code signed Release APK/source artifact remain pending. The older signed Release workflow result above is not the final build for this remote-transfer update.

## Latest implementation and CI update (2026-12-13)
- [x] Added Bengali Firebase setup instructions in `FIREBASE_SETUP_BN.md`.
- [x] Optional `XFERGO_FIREBASE_CONFIG_JSON` injection is configured in Android CI and signed Release workflow; when the secret is absent, Firebase configuration is intentionally skipped and remote mode remains unavailable.
- [x] Verified Android CI Builds #466, #467, #468 and #469: all unit tests, Debug APK builds, Debug APK artifact uploads, Source ZIP packaging and Source ZIP uploads succeeded.
- [x] Updated signed Release workflow to package and upload `XferGo-source.zip` alongside the signed Release APK.
- [ ] Push-triggered CI for the latest Release workflow/source-ZIP change must complete successfully.
- [ ] Owner must create/configure Firebase project, enable Anonymous Authentication, create Realtime Database, publish the committed restrictive rules and add `XFERGO_FIREBASE_CONFIG_JSON` as a repository Actions secret.
- [ ] Remote TURN fallback and remote transfer resume are not implemented; direct STUN-only connectivity is not guaranteed across all networks.
- [ ] Signed Release workflow is manual (`workflow_dispatch`) and must be run from GitHub Actions after Firebase setup if remote transfer is required. The available GitHub connection supports reading workflow runs but does not provide a workflow-dispatch action.
- [ ] Signed Release APK signature and SHA-256 must be verified for the latest commit; the earlier signed APK is not the final build.
- [ ] Real two-device, cross-network tests remain pending. Automated CI does not replace physical-device testing.


## Firebase owner setup and latest CI status (2026-12-13)
- [x] Owner reports that Firebase project `XferGo` was created, Android app `com.xfergo.app` registered, `google-services.json` downloaded, Anonymous Authentication enabled, Realtime Database created in Singapore (asia-southeast1), repository rules published, and Actions secret `XFERGO_FIREBASE_CONFIG_JSON` added. Secret values are not readable through the available GitHub connection, so presence/value has not been independently verified.
- [x] Android CI Build #470 (run ID 49053632035) completed successfully: debug-build job passed; `XferGo-debug` and `XferGo-source` artifacts uploaded.
- [x] Android CI Build #471 (run ID 49053647499) completed successfully: debug-build job passed; `XferGo-debug` and `XferGo-source` artifacts uploaded.
- [ ] These CI runs started before the owner reported adding the Firebase config secret. A fresh push-triggered CI run is required to verify config injection and build the Firebase-configured Debug APK.
- [ ] Latest signed Release workflow still needs a manual workflow_dispatch run after Firebase setup; verify the resulting APK signature and both Release APK and Source ZIP artifacts.
- [ ] TURN relay fallback and remote-transfer resume are not implemented. STUN-only direct connectivity may fail on some carrier NAT/firewall networks.
- [ ] Real two-device LAN and cross-network acceptance tests remain pending. Owner currently has one phone available, so these tests must wait for a second device.


## Firebase-configured CI verification (2026-12-13)
- [x] CI #473 (run ID 49061461555, commit 599e6b1042a1f825d410fe2839694b1c1788af8a) succeeded.
- [x] Firebase Android config step succeeded; unit tests passed; Debug APK built; Debug APK and Source ZIP artifacts uploaded.
- [x] CI validation was corrected to validate Firebase project_id and Android package identity rather than requiring firebase_url.
- [ ] Signed Release workflow still needs manual workflow_dispatch and verification of signed APK + Source ZIP.
- [ ] Physical two-device LAN and cross-network testing remains pending; TURN fallback and remote resume are not implemented.


## Remote WebRTC durable checkpoint foundation (2026-12-13)
- [x] Added `RemoteDurableCheckpointStore` on the remote-resume feature branch. It stores receiver-side partial files and a bounded metadata record in app-private storage.
- [x] Checkpoint offsets are persisted only after the partial file is flushed with `fsync`; restore truncates uncommitted tails to the last saved offset.
- [x] Records are bound to the transfer ID, receiver fingerprint and encoded manifest SHA-256. A mismatched receiver or changed manifest is rejected without deleting the valid saved checkpoint.
- [x] Added a 10 GiB total retained-partial-data quota, a 20-transfer count limit, and seven-day expiry cleanup.
- [x] Added unit tests for durable offsets, tail truncation, sequential file order, identity/manifest mismatch, invalid transfer IDs, storage quota, expiry and malformed receiver fingerprints.
- [x] Receiver fingerprints are now validated as either 64 hexadecimal SHA-256 characters or the colon-separated 32-byte SHA-256 form.
- [x] CI #486 (run ID 49064523436) passed for the initial checkpoint-store foundation.
- [x] CI #491 (run ID 49064965372, commit b610f1c) passed: Firebase config step, all unit tests, Debug APK build, Debug APK artifact upload and Source ZIP artifact upload succeeded.
- [ ] Latest strict-fingerprint validation and progress-document commits are still undergoing their own CI checks; confirm the newest run before declaring this checkpoint foundation green.
- [ ] This store is not yet connected to the WebRTC DataChannel controller, remote sender staging, reconnect negotiation, fresh QR pairing or per-reconnect receiver approval. Do not claim Internet/remote resume is operational until those integrations and interruption/reconnect tests pass.

## Remote DTLS peer-identity groundwork (2026-12-13)
- [x] Added a bounded SDP parser for the remote WebRTC SHA-256 DTLS certificate fingerprint. It rejects missing, malformed, oversized or conflicting fingerprints and normalizes the identity.
- [x] Added unit tests for extraction, repeated media-level fingerprints, conflicting identities, malformed values and SDP size bounds.
- [ ] Next integration step: expose the verified remote SDP fingerprint from the WebRTC signaling layer and bind remote sender/receiver resume records to that identity. Parsing alone does not authenticate a peer and remote resume is not yet operational.


## Remote peer identity propagation (2026-12-13)
- [x] RemoteWebRtcPeer now extracts and validates the remote SHA-256 DTLS fingerprint from the accepted SDP offer/answer.
- [x] The fingerprint is surfaced only when the ordered WebRTC DataChannel reaches OPEN, so it is not treated as an authenticated live peer identity before the encrypted channel is established.
- [x] RemoteSessionCoordinator forwards the established peer fingerprint; RemoteTransferFileBridge normalizes and retains it in memory for the next resume-identity integration step.
- [ ] This fingerprint is not yet persisted with a sender session or receiver checkpoint, and the remote resume request/accept exchange is not connected to the live transfer controller. Remote resume is still not operational.
- [ ] Add tests for the production fingerprint callback timing and bind the established identity to durable sender/receiver records before enabling resume.


## Remote sender staging persistence groundwork (2026-12-13)
- [x] Moved remote sender staging from Android cache storage to app-private files storage so OS cache eviction does not routinely remove prepared source snapshots.
- [x] Remote sender now persists transfer metadata (transfer ID, manifest digest, staged file names/sizes/content hashes, and established remote DTLS fingerprint) before sending the manifest.
- [x] Sender staged files and metadata are retained when the remote bridge is closed after a saved session exists; normal completion and explicit cancellation/receiver decline delete the saved record and owned staged files.
- [x] Sending is blocked if the established remote peer fingerprint is not available; no unbound sender resume record is created.
- [ ] Process-restart restoration, saved-session discovery/reconnect UI, resume negotiation, receiver checkpoint integration and offset-based chunk continuation are not yet implemented. Remote resume is not operational until those pieces and interruption/reconnect tests pass.


## Remote sender process-restart restore primitives (2026-12-13)
- [x] Added bounded, expiry-aware enumeration of saved sender records for a future interrupted-transfer discovery UI.
- [x] Added process-restart restoration of the canonical manifest and immutable staged-source handles, but only after re-validating the newly established DTLS peer fingerprint, manifest digest, canonical staging paths, file sizes and SHA-256 hashes.
- [x] Added tests for store recreation, saved-record discovery, valid restoration, changed peer rejection and staged-byte tampering rejection.
- [ ] The bridge/UI does not yet invoke these restore primitives; restored sessions are not yet exposed to users and no remote resume handshake or receiver checkpoint integration exists. Remote resume remains unavailable.
- [ ] CI must pass before treating these changes as verified.


## Remote WebRTC resume audit (2026-12-13, branch feature/remote-resume-protocol)

- [x] Audited the live `RemoteTransferFileBridge`, `RemoteTransferProtocolController`, `RemoteSenderResumeStore` and `RemoteDurableCheckpointStore` against the implementation checklist.
- [x] Confirmed sender metadata and staged-file restoration primitives exist and have unit coverage; they are not yet invoked by the live bridge/UI.
- [x] Confirmed the receiver checkpoint store exists and has unit coverage; the live WebRTC receive callback still writes directly to ordinary partial files and does not commit durable offsets through this store.
- [x] Confirmed the live remote protocol currently supports MANIFEST, APPROVED, DECLINED, CANCELLED, COMPLETED and ERROR only. There is no resume request/offset response handshake; sender streaming starts at byte offset zero.
- [x] Corrected earlier progress entries that incorrectly described LAN/TCP resume capabilities as already integrated into the separate WebRTC remote transport.
- [ ] Remote WebRTC resume implementation remains outstanding: live receiver checkpoint integration, explicit resume handshake after fresh receiver approval, offset-based sender continuation, process-restart restoration, remote Resume/Cancel UI and interruption/reconnect integration tests.
- [ ] Remote transfer uses STUN-only connectivity. Cross-network reliability is not guaranteed; no TURN relay is configured.
- [ ] Physical Android 13 and two-device LAN/cross-network acceptance tests remain pending. Do not mark the project production-ready until those are performed.


## Remote resume identity correction (2026-12-13)

- [x] Audited the reconnect identity assumption against the WebRTC peer lifecycle.
- [x] Confirmed the currently captured SDP DTLS fingerprint belongs to the WebRTC PeerConnection certificate. A new PeerConnection may generate a new DTLS certificate, so comparing that ephemeral fingerprint across a later reconnect can reject a legitimate returning device. It must not be treated as a durable device identity.
- [x] Added a stable per-install Android Keystore signing identity, mutually authenticated during fresh QR-secret-protected WebRTC pairing. Sender and receiver checkpoint records now bind stable peer identity; DTLS remains transport-only.
- [x] Added JVM tests for mutual proof-of-possession, tampered proof rejection, same-role rejection and checkpoint rejection when either local or remote stable identity changes. Physical Android Keystore persistence across process restarts/new PeerConnections still needs device verification. Keep fresh QR pairing and explicit receiver approval mandatory on every resume.
- [ ] Do not wire the current ephemeral DTLS fingerprint into durable checkpoint matching; that would make legitimate reconnect behavior unreliable.


## Stable remote device identity foundation (2026-12-13)
- [x] Added a per-install ECDSA P-256 signing identity generated and retained by Android Keystore. The private key is non-exportable; only the encoded public key and SHA-256 public-key fingerprint are exposed.
- [x] Added bounded challenge-signing and public-key signature-verification primitives. Challenge length, encoded public-key size and signature size are checked before cryptographic verification.
- [x] Added JVM tests for valid challenge signatures, changed-challenge rejection, malformed/oversized input rejection and stable public-key fingerprint formatting.
- [x] Identity is mutually exchanged/authenticated in the QR-secret-protected WebRTC pairing. Sender records bind the verified remote public-key fingerprint; receiver checkpoint records bind both local installation and verified remote peer identity.
- [x] CI #515/#516 and later identity/resume CI runs passed the Android Keystore identity class and JVM verification tests; Android Keystore key generation/persistence still needs physical Android-device verification.


## 2026-12-13 — Stable remote identity handshake implementation

- Added bounded WebRTC control-frame types for stable identity hello/proof messages.
- Added mutual challenge-response using per-install Android Keystore P-256 ECDSA keys. Both sides contribute fresh 256-bit nonces; signatures cover a role-ordered transcript containing both nonces and public keys.
- Remote peer identity is now the SHA-256 fingerprint of the verified stable public key. The WebRTC DTLS fingerprint is retained separately as a per-connection transport identity and is not used for sender resume records.
- Remote file sending is blocked until mutual stable identity verification completes. Identity frames are rejected if they reach the file-transfer protocol or arrive after authentication.
- Added unit tests for mutual authentication, tampered proof rejection, and same-role hello rejection.
- Public-key verification is restricted to P-256 EC keys.
- [x] CI #526 passed Unit Tests, Debug APK build, Debug APK artifact upload and Source ZIP artifact upload. Android Keystore behavior and real two-device pairing remain unverified on physical devices.
- Subsequent stages completed the live receiver checkpoint path, approved resume negotiation, sender staging restore, saved-transfer Resume/Cancel UI and end-to-end interruption/process-restart tests. See the later sections below for current status.


## 2026-12-13 — Live WebRTC receiver checkpoint integration

- Receiver approval now creates or loads a bounded durable checkpoint bound to the local Android Keystore identity and the mutually authenticated remote peer identity.
- Each accepted remote chunk is appended through RemoteDurableCheckpointStore; the partial file is fsynced before the committed offset is persisted.
- Incomplete receiver checkpoints are retained when the bridge/activity closes; explicit cancellation deletes the checkpoint. Expired checkpoints are cleaned during bridge initialization.
- Completed files are checked against manifest size and SHA-256 before being moved into Received; checkpoint metadata and partial storage are deleted only after finalization.
- At this initial checkpoint-integration stage, the protocol did not yet restore its in-memory digest/offset state. That limitation was resolved in the later approval-gated resume implementation documented below; this paragraph is historical, not the current behavior.
- This live-path integration passed subsequent CI builds; the end-to-end restart/resume flow is verified in CI #598.


## 2026-12-13 — Approval-gated remote resume protocol and sender restore

- Added bounded RESUME_REQUEST and RESUME_RESPONSE control frames with strict offset-list length and range validation.
- A sender that restores a saved session re-sends its manifest through a fresh QR pairing. It waits for explicit receiver approval before sending RESUME_REQUEST; it cannot send file chunks until the receiver returns verified committed offsets.
- The receiver loads its identity-bound durable checkpoint only after the user approves, reconstructs SHA-256 digest state by re-hashing committed partial-file bytes, then returns the committed offsets.
- The sender seeks each immutable staged file to the accepted offset and continues sequentially. Completed earlier files are skipped; the current partial file resumes at its committed byte offset.
- Added saved sender transfer discovery and Resume UI. Resume actions require an open connection and completed stable identity verification; the receiving phone must approve again.
- Transport interruption no longer triggers an automatic CANCEL that deletes sender staging. Explicit cancellation and receiver decline still clean the saved sender session.
- Added tests for resume frame bounds, no resume before approval, no sender chunks before the offset response, resumed hash verification and receiver checkpoint store recreation.
- CI #598 passed the latest resume protocol/UI changes. Physical two-device reconnect/process-restart acceptance tests remain pending.


## Latest remote resume status (2026-12-13)

- Stable per-install Android Keystore P-256 identity handshake is integrated into fresh QR-secret-protected WebRTC pairing. DTLS fingerprints remain transport-only.
- Live receiver checkpointing and approved resume negotiation are integrated. Receiver re-hashes saved partial bytes before returning offsets; sender verifies its staged source snapshots and continues from the accepted offset.
- Saved sender transfers are discoverable after process restart and offer Resume/Cancel controls. A new QR pairing and receiver approval are required for each resume.
- Latest verified CI: #598 passed all unit tests, Debug APK build, APK artifact upload and Source ZIP packaging/upload. It includes remote process-restart resume, zero-byte files, two-phase completion acknowledgement, saved-transfer Resume/Cancel UI, session-close checkpoint preservation, non-blocking TLS session cancellation and prompt DataChannel-close recovery.
- Physical Android Keystore persistence, actual process-kill/restart behavior on device, two-device interruption/reconnect, LAN and cross-network acceptance, storage pressure, and STUN-only carrier compatibility remain unverified. Do not mark the app final/production-ready until these are tested.


## Remote resume integration verification

- Added an end-to-end JVM integration test that simulates a remote transfer interrupted after a committed chunk, recreates the receiver checkpoint store and sender resume store, performs a fresh manifest/approval/resume-offset exchange, continues from the committed offset, verifies the final SHA-256 and confirms the sender's staged source is retained until receiver completion acknowledgement.
- Receiver finalization now writes verified copies to temporary output files, verifies size and SHA-256 again, and only then sends COMPLETED to the sender. The durable receiver checkpoint remains the recovery source until that acknowledgement succeeds.
- Abandoned temporary finalization copies are removed on next bridge startup; durable checkpoint partial files remain available for recovery.
- CI #598 passed the complete unit-test suite, Debug APK build, APK artifact upload and Source ZIP packaging/upload.
- Zero-byte files are supported through manifest validation, sender staging restore and approval-gated offset negotiation; controller and sender-store tests cover zero-byte completion and restore.
- Physical two-device and Android Keystore process-restart acceptance remain pending; STUN-only Internet connectivity is not guaranteed through every carrier NAT/firewall.
