# XferGo Durable Resume Protocol Plan

Status: design prepared; implementation not yet enabled.

## Goal
Allow a sender to reconnect after Wi-Fi/hotspot interruption and continue an approved transfer from the last safely persisted byte offset, without exposing incomplete files as completed files.

## Compatibility
- Keep the existing protocol magic and transfer flow unchanged until both sender and receiver implement the new version.
- Introduce an explicit protocol version/capability field in a coordinated release.
- Older and newer app versions must fail clearly on unsupported resume negotiation; never guess the wire format.
- Resume is initially limited to one active sender and one receiver session. Group sending remains sequential.

## Transfer identity and metadata
- Generate a cryptographically random transfer ID on the sender.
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
4. Add sender-side transfer ID persistence and safe URI reopen/seek behavior.
5. Add reconnect negotiation, per-reconnect approval, and full-file integrity verification.
6. Add UI/history states and recovery controls.
7. Add automated tests for interrupted writes, stale manifests, offset tampering, changed source files, low storage, duplicate names, and replay.
8. Run CI and review artifacts; then perform two-device LAN acceptance tests.

## Current status
The app currently supports pause/resume only while the same socket remains connected. Retry starts from byte zero. Atomic temporary-file staging and SHA-256 finalization are implemented, and old abandoned temporary files are cleaned at receiver startup. None of these existing features is durable byte-offset resume.
