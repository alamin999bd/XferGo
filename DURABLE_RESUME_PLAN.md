# XferGo Durable Resume Protocol Plan

Status: design prepared; implementation not yet enabled.

## Goal
Allow a sender to reconnect after Wi-Fi/hotspot interruption and continue an approved transfer from the last safely persisted byte offset, without exposing incomplete files as completed files.

## Compatibility and negotiation
- Keep the existing protocol magic and transfer flow unchanged until both sender and receiver implement the new version.
- Introduce an explicit version/capability negotiation marker after the authenticated TLS + PIN preamble. The receiver must distinguish a bounded legacy file-count value from the reserved negotiation marker without allocating from untrusted values.
- A new receiver must continue to accept the exact legacy sequence from an older sender. A new sender must detect an older receiver's clean protocol rejection and may reconnect using legacy mode only when the pinned TLS identity is unchanged; it must never reinterpret arbitrary bytes or downgrade after a TLS/fingerprint failure.
- QR single-use nonce consumption must happen only after the protocol preamble and pairing validation have reached a well-defined commit point. A failed negotiation must not burn a valid QR code before a safe retry; replay protection must still prevent two accepted transfers.
- Older and newer app versions must fail clearly on unsupported resume negotiation; never guess the wire format.
- Resume is initially limited to one active sender and one receiver session. Group sending remains sequential.
- Add wire-format tests for legacy count boundaries, reserved marker, unsupported version, malformed capability flags and clean downgrade rejection.

## Transfer identity and metadata
- Generate a cryptographically random transfer ID on the sender.
- Do not assume every Android `ContentResolver` URI is seekable or stable across process death. Before offering durable resume, stage each selected source into app-private cache (or prove a seekable descriptor and persistable permission), compute its size and SHA-256 identity, fsync it, and resume only from that immutable staged snapshot. Bound cache use and clean expired staged sources safely. If staging is not possible or storage is insufficient, use the existing non-resumable path with a clear message.
- Include the transfer ID, file index, normalized file name, declared size, and sender-provided content identity in the authenticated TLS session.
- Receiver stores a private manifest beside a hidden partial file. Manifest writes must be atomic (write temporary manifest, fsync, rename).
- Bind a resume record to the receiver TLS identity/session and authenticated PIN; never accept resume based only on a caller-supplied filename or offset.
- Validate file count, file size, path-safe display name, transfer ID format, and arithmetic overflow before allocating storage.

## Durable checkpoints
- Transfer in bounded chunks (initial target 1 MiB).
- Receiver writes each chunk to the partial file, flushes and fsyncs it, then atomically persists the committed offset.
- A persisted offset must never be ahead of bytes confirmed durable on disk.
- On reconnect, receiver verifies the partial file length is at least the committed offset, truncates any uncommitted tail, and re-hashes the committed prefix before accepting more bytes.
- Sender seeks/reopens the original URI and skips exactly the acknowledged offset. If the URI cannot be reopened or its content identity changed, abort resume and require a fresh transfer.
- At EOF, receiver verifies the full SHA-256 digest, fsyncs, and atomically renames the partial file to its final collision-safe name.

## Security and abuse resistance
- Resume negotiation occurs only after TLS certificate pinning and successful PIN verification.
- Re-check receiver approval on every reconnect; do not silently resume an incoming transfer.
- Apply rate limiting to failed PIN attempts and bound concurrent/incomplete resume records.
- Expire stale records after a documented retention period; clean expired records at receiver startup.
- Reject offsets outside [0, fileSize], invalid file indexes, mismatched metadata, replayed/unknown transfer IDs, and insufficient storage.
- Never trust sender-provided paths. Keep partial files in the app-private Received directory.

## Recovery and UX
- Show a clear interrupted/resumable state and the verified byte offset.
- Offer Resume and Cancel; retry from zero remains available if metadata is no longer valid.
- Preserve history without claiming completion until all files pass integrity verification.
- Handle app process death, screen lock, hotspot changes, storage removal, and low-storage conditions.

## Implementation sequence
1. Add unit-testable manifest model, strict validation, atomic manifest persistence, and expiry cleanup.
2. Add protocol version/capability negotiation while retaining the legacy path.
3. Add chunked receive with fsync-before-offset checkpoint ordering.
4. Add sender-side transfer ID persistence and immutable source staging; resume only from a verified stable source snapshot (do not assume picker URIs support seeking).
5. Add reconnect negotiation, per-reconnect approval, and full-file integrity verification.
6. Add UI/history states and recovery controls.
7. Add automated tests for interrupted writes, stale manifests, offset tampering, changed source snapshots, non-seekable picker sources, low storage, duplicate names, replay, legacy/new negotiation and safe downgrade.
8. Run CI and review artifacts; then perform two-device LAN acceptance tests.

## Current status
The app currently supports pause/resume only while the same socket remains connected. Retry starts from byte zero. Atomic temporary-file staging and SHA-256 finalization are implemented, and old abandoned temporary files are cleaned at receiver startup. None of these existing features is durable byte-offset resume.


## Additional implementation safeguards (2026-12-11)
- The current sender reads directly from `ContentResolver.openInputStream(uri)` in a forward-only loop. Many document-provider URIs do not guarantee random access or remain reopenable after process death. Therefore, byte-offset resume must not be implemented by simply reopening the original URI and skipping bytes. The safe baseline is an app-private, immutable staged copy with a verified digest and bounded cache quota.
- Current receiver consumes a QR nonce immediately after PIN verification and before reading the file count. If negotiation retries are introduced, nonce consumption must be moved to a carefully defined point so a failed version probe does not invalidate the user's QR, while a successfully accepted transfer still consumes it exactly once.
- Current receiver handles accepted sockets sequentially. Durable resume work should preserve that concurrency model until resume correctness is proven; concurrent multi-device support is a separate later change.


## Implementation progress (2026-12-11)
- Sender source staging is implemented and used by the sender: selected ContentResolver streams are copied into app-private cache, exact declared size is enforced, SHA-256 is calculated, staged bytes are fsynced, cache is bounded to 2 GiB with a 16 MiB free-space reserve, and cancellation/error cleanup is performed. CI Build #163 passed.
- An isolated receiver-side chunk checkpoint writer is implemented. It accepts sequential chunks up to 1 MiB, writes bytes and calls fsync before saving the updated manifest, rejects wrong offsets and overrun, truncates uncommitted tails during recovery, and hashes the committed prefix. Five unit tests pass in CI Build #167.
- Important: the chunk writer is not yet integrated into LocalTransferEngine's network protocol. Current network transfers still send raw file bytes and do not support durable resume. Transfer IDs, source identities in the wire metadata, reconnect exchange, per-reconnect approval, complete-file hash finalization from resumed chunks, and resume UI remain future work.
