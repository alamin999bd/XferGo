# Multi-Receiver Implementation Plan

## Goal
Receive from more than one sender at the same time without allowing one sender's approval, cancellation, progress or socket lifecycle to affect another sender.

## Implemented
1. [x] Bounded receiver capacity: maximum two active sessions.
2. [x] Fixed two-worker executor; no unbounded thread-per-connection behavior. Excess connections are closed immediately while listener continues.
3. [x] Independent session IDs, approval gates, cancellation flags and owned sockets.
4. [x] Receiver shutdown closes all registered sessions and shuts down workers.
5. [x] Session-ID-based request, progress, completion and error callbacks.
6. [x] Receive UI queues pending approvals and shows independent progress/cancel cards.
7. [x] JVM tests cover capacity, parallel opens, independent approvals, cancel isolation, shutdown, duplicate IDs and late socket attachment.
8. [x] Build #339 passed all unit tests, Debug APK build/upload and Source ZIP packaging/upload.

## Limits and pairing behavior
- Maximum two active receive sessions; do not increase until Galaxy M12 performance is measured.
- Excess connections are rejected, not queued.
- Approval prompts are shown one at a time in a UI queue; approved transfers may progress independently.
- Existing QR nonce remains single-use. Refresh the QR before pairing another sender using QR, or use manual IP/PIN/fingerprint.
- Group send remains sequential and is not simultaneous.
- Internet/remote transfer remains a separate unimplemented feature.

## Still required
- [ ] Two loopback senders complete distinct transfers concurrently and both files pass SHA-256 verification.
- [ ] Force one concurrent session to fail/cancel and prove the other completes.
- [ ] Validate shared PIN lockout and QR replay behavior under simultaneous real socket attempts.
- [ ] Physical two-phone tests, including Galaxy M12 performance, memory, heat and Wi-Fi/hotspot behavior.
- [ ] Confirm AndroidKeyStore-backed TLS identity and QR camera flow on device.

## Acceptance
CI success verifies compilation and automated JVM tests only. Do not claim real multi-device operation or production readiness until the end-to-end and physical-device checks above pass.


## Latest security test progress (2026-12-12)
- [x] Concurrent PIN lockout test passed in Build #345.
- [x] Concurrent single-use QR nonce consumption test passed in Build #346: exactly one of two simultaneous valid admission attempts succeeds and receives ACK.
- [ ] TLS-pinned concurrent peers must each complete a distinct file transfer with verified SHA-256.
- [ ] Failure/cancellation isolation must be exercised with concurrent TLS peers.
