# Multi-Receiver Implementation Plan

## Goal
Allow XferGo to receive from more than one sender at the same time without allowing one sender's approval, cancellation, progress or socket lifecycle to affect another sender.

## Current verified limitation
- `LocalTransferEngine.startReceiver` accepts a socket and handles it inline in the accept loop.
- `ReceiverTask` stores one active socket, one approval callback and one cancellation flag.
- `ReceiveScreen` stores one incoming-file list, one approval callback and one progress state.
- Therefore the current implementation is intentionally sequential. Do not describe it as simultaneous multi-device receiving.

## Safety and resource limits
- Start with a hard maximum of **2 active transfer sessions**. This is a conservative initial limit for the project's Android 13 / Galaxy M12 target; increase only after device performance testing.
- Use a fixed two-worker executor and acquire a session permit before dispatch. For the first implementation, reject excess connections immediately rather than queueing sockets; this avoids stale handshakes and unbounded pending work. Never create an unbounded thread per incoming socket.
- Apply socket/handshake/approval timeouts to active connections. Close excess connections cleanly and keep the listener alive.
- Keep one shared, synchronized PIN-attempt limiter per receiver server so parallel attempts cannot bypass the lockout.
- Preserve TLS fingerprint pinning, receiver approval before payload acceptance, storage preflight, SHA-256 validation and durable-resume identity checks for every session.
- Each session must own its socket, cancellation token, approval gate, progress state and completion/error result. Cancelling one session must not close another session.
- Receiver shutdown must stop accepting new sockets, reject pending work, cancel all active sessions and close every owned socket.
- Keep disk writes and hashing off the Android main thread. Avoid sharing mutable transfer buffers or per-session output streams.

## Pairing behavior
- The existing QR nonce is single-use and must remain single-use; do not weaken replay protection to make concurrent pairing easier.
- A sender that uses the displayed QR consumes that QR session. Additional senders must use a refreshed QR one at a time or enter the displayed IP/PIN/fingerprint manually (manual pairing carries no QR nonce).
- Every sender still requires a separate explicit approval.

## Implementation sequence
1. [x] Extract a testable bounded receiver-session coordinator with deterministic admission, capacity and shutdown behavior (`ReceiverSessionCapacity` + `ReceiverSessionRegistry`).
2. Refactor `LocalTransferEngine` so the accept loop dispatches each accepted socket to a bounded worker and each transfer gets an independent session object.
3. Replace the single approval callback with session-ID-based approval/cancel operations.
4. Change Receive UI to show a queue/list of pending requests and independent progress/cancel controls for active sessions.
5. Add JVM tests for capacity limits, simultaneous independent approvals, cancelling one session without affecting another, listener shutdown, PIN lockout under parallel attempts, and QR single-use behavior.
6. Add loopback socket integration tests for two concurrent senders, distinct files, integrity checks and failure isolation.
7. Run the full CI suite and fix any failures before proceeding.

## Not included in this phase
- More than two simultaneous active sessions.
- Simultaneous group-send orchestration.
- Internet/remote transfer (separate WebRTC/signaling/TURN project).
- Physical-device performance claims. Galaxy M12 and two-phone acceptance tests remain pending.

## Acceptance criteria
- No more than two active payload transfers at once.
- A third connection is rejected cleanly without stopping the listener.
- Each accepted sender gets its own approval decision and progress state.
- Declining/cancelling/failing one sender does not interrupt another.
- Every completed file passes SHA-256 verification and only then appears under its final filename.
- All existing protocol, TLS, PIN, QR, resume and legacy-fallback tests continue to pass.
- CI passes; real-device throughput and thermal behavior remain explicitly unverified until tested.
