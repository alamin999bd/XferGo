# XferGo Test Plan

This checklist separates automated build checks from tests that require real Android devices.

## A. Automated CI checks

- [x] Build #138: Debug APK compiles and packages.
- [x] Build #138: Source ZIP artifact is created and uploaded.
- [ ] Signed Release workflow builds after the four XferGo signing secrets are configured.

A successful CI run is not evidence that two devices can transfer files successfully.

- [x] Build #138: initial resume manifest unit tests pass (save/load, invalid offset, unsafe filename, expiry and deletion).
- [x] Build #143: adversarial manifest tests pass (canonical UUID, malformed partial filename UUID, truncated metadata cleanup and record cap).
- [x] Build #163: immutable source staging tests pass (exact byte/hash, short/long source rejection, cache quota and cancellation cleanup); Debug APK and Source ZIP uploaded.
- [x] Build #167: durable chunk writer tests pass (sequential 1 MiB-bounded checkpoints, strict offsets, fsync-before-manifest, uncommitted-tail truncation and committed-prefix hash); Debug APK and Source ZIP uploaded.
- [ ] Resume manifest writes remain atomic under interrupted-write testing; malformed/truncated manifests are rejected and discarded.
- [ ] Network protocol must be integrated with the chunk checkpoint writer; current chunk writer is isolated and does not yet enable resumable transfers.
- [ ] Protocol header tests pass for legacy count boundaries, version-2 header parsing, invalid header marker, unsupported version, unknown capability flags and invalid file-count bounds.
- [ ] Versioned sender receives the explicit receiver ACK before metadata is sent.
- [ ] Older receiver compatibility fallback occurs only after pre-ACK EOF and a fresh TLS handshake with the same pinned certificate.
- [ ] TLS/fingerprint failures never trigger legacy fallback.
- [ ] QR-based first attempt followed by legacy retry succeeds with PIN and pinned identity; replayed/expired QR remains rejected on the first attempt.
- [ ] Verify sender/receiver protocol v2 interoperability on two physical Android devices and with an older installed receiver APK.

## B. Single-device checks (Samsung Galaxy M12, Android 13)

- [ ] Install APK and launch without a crash.
- [ ] Home screen navigation opens Send, Receive, Received Files and History.
- [ ] Android document picker can select multiple file types.
- [ ] Camera permission can be granted and QR scanner opens.
- [ ] Received Files screen can refresh, open, share, export and delete a test file.
- [ ] Received Files storage panel shows total received-file size and device available space accurately.
- [ ] App can be closed and reopened without losing the device TLS identity.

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
- [ ] Sender cancel stops the transfer; receiver-side cancel removes the incomplete file and keeps listening.
- [ ] Retry restarts the selected files from the beginning.
- [ ] Corrupted or interrupted partial files are not retained; verify hidden temporary `.part` files are deleted after a broken connection.
- [ ] A received file becomes visible under its final name only after the complete SHA-256 check succeeds.
- [ ] On receiver startup, abandoned hidden `.part` files older than 24 hours are removed while recent temporary files are left untouched.
- [ ] Five incorrect PIN attempts trigger the 60-second lockout.
- [ ] A second sender can connect after the first session finishes.
- [ ] Nearby discovery works across the chosen router/hotspot.

## D. Important limits to validate

- [ ] Very large files and low-storage conditions.
- [ ] Confirm receiver rejects a batch before payload transfer when free storage is below the total selected size, and sender displays the returned storage requirement.
- [ ] Screen lock/background behavior during an active transfer.
- [ ] Hotspot owner/client combinations on the Android versions available.
- [ ] Unicode and long filenames.
- [ ] App process termination during a transfer.

## E. Release acceptance

Do not call the app production-ready until the real-device tests above have been completed and all failures have been fixed. Record device models, Android versions, file types/sizes and results in PROGRESS.md.