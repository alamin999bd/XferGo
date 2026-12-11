# XferGo Durable Resume Protocol Plan

Status: network resume and sender Resume/Cancel UI are integrated; two-device acceptance testing remains pending.

## Goal
Allow a sender to reconnect after Wi-Fi/hotspot interruption and continue an approved transfer from the last safely persisted byte offset, without exposing incomplete files as completed files.

## Compatibility and negotiation
- Keep legacy file-count framing for old clients.
- Versioned v2 header uses a reserved marker, exact version, capability flags and bounded file count.
- A receiver accepts legacy and supported versioned headers. A sender may use legacy fallback only after a clean pre-ACK close and only after reconnecting to the exact same pinned TLS certificate. Never downgrade after TLS or fingerprint failure.
- QR nonce is consumed only after PIN and protocol header validation.
- Chunked-transfer capability must not be advertised until both sender and receiver network paths actually implement it.
- Resume is initially limited to one active sender and one receiver session; group sending remains sequential.

## Transfer identity and metadata
- Generate a cryptographically random transfer ID on sender.
- Use immutable app-private staged sources, not assumptions about seekable ContentResolver URIs.
- Include transfer ID, file index, normalized filename, declared size and content identity in authenticated TLS metadata.
- Receiver stores private manifest beside a hidden partial file.
- Bind resume records to receiver TLS identity and authenticated PIN; never trust caller-supplied filenames or offsets alone.

## Chunk wire framing
- Implemented isolated codec in TransferChunkFrame.kt.
- Frame fields: fixed XFC1 marker, canonical lowercase UUID transfer ID, file index 0..99, nonnegative offset, payload length and payload.
- Maximum payload is 1 MiB. The reader validates length before allocating and uses readFully to reject truncated frames.
- Six codec tests cover round-trip, maximum chunk, invalid UUID, invalid index/offset, oversized declared length and wrong marker.
- The codec is used by LocalTransferEngine after negotiated capability acknowledgement. Sender sends 1 MiB frames; receiver validates transfer ID, file index, exact sequential offset and declared-size bounds. Legacy clients still use the raw-byte path. Receiver writes negotiated chunks through DurableChunkWriter, which fsyncs each chunk before atomically checkpointing the manifest. Interrupted I/O preserves the partial file/manifest; successful full-file hash verification finalizes the file and persists a completed-file marker. Reconnect and Resume/Cancel UI are integrated.

## Durable checkpoints
- DurableChunkWriter is integrated into the receiver's negotiated network path.
- It accepts sequential chunks up to 1 MiB, writes and fsyncs bytes before atomically saving the manifest offset, rejects wrong offsets and overrun, truncates uncommitted tails on recovery and hashes the committed prefix.
- ResumeManifestStore persists validated metadata with atomic replacement, bounded record count and expiry. Manifest format v3 stores the full source SHA-256 digest and completed-file state/final filename. This prevents changed same-name/same-size sources from reusing a checkpoint and lets reconnect verify finalized earlier files before advancing.
- Reconnect integration verifies partial-file identity, file size, source SHA-256, receiver fingerprint, transfer ID and file index before continuing.
- At EOF, verify full SHA-256, fsync, then atomically rename the hidden partial file to its final collision-safe name and persist a completed-file marker. On reconnect, the receiver hashes the completed file; if valid it advances the manifest to the next file at offset zero, or returns COMPLETE when the final file was already finalized. The sender and receiver then skip all completed files.

## Security and abuse resistance
- Resume negotiation only after TLS certificate pinning and PIN verification.
- Re-check receiver approval on every reconnect.
- Reject unknown/replayed transfer IDs, invalid file indexes, metadata/digest mismatches, invalid completed-file names/content, offsets outside [0,fileSize], arithmetic overflow and insufficient remaining storage.
- Keep partial files in app-private Received storage; never accept sender paths.
- Preserve existing PIN rate limiting and bounded incomplete-record retention.

## Recovery and UX
- Show saved Interrupted Transfers in the Send screen.
- Offer Resume and Cancel; ordinary Retry remains available to restart from zero. The exact checkpoint byte offset is validated internally and not yet displayed in the UI.
- Do not mark history complete until all files pass integrity verification. Completed-file checkpoints are retained until the sender's saved session expires or is cancelled, then receiver manifest expiry cleanup removes them.
- Handle process death, screen lock, hotspot changes, storage removal and low storage.

## Implementation sequence
1. [x] Resume manifest model, strict validation, atomic persistence and expiry cleanup.
2. [x] Protocol v2 negotiation and pinned legacy fallback.
3. [x] Immutable sender source staging.
4. [x] Isolated 1 MiB receiver chunk checkpoint writer.
5. [x] Isolated bounded chunk-frame codec and six focused tests.
6. [x] Advertise chunk and resume capabilities after both network endpoints support them; implement per-file chunk framing and checkpoint writes in sender and receiver. CI builds #208–#222 passed the relevant unit tests/build steps.
7. [x] Add transfer ID to negotiated chunk session and per-frame metadata; persist sender source identity/hash and pinned peer details in SenderResumeStore. Reconnect validates and consumes this record.
8. [x] Add reconnect exchange, per-reconnect TLS/PIN/approval and resume-offset validation; reuse the persisted sender session only after validating every staged file against its recorded size and SHA-256.
9. [x] Connect receiver checkpoint writer with per-chunk fsync, manifest offsets and full-file hash/atomic finalization; load and verify saved checkpoints during reconnect.
10. [x] Add Send-screen Interrupted Transfers with Resume and Cancel controls. [x] Add completed-file markers and multi-file reconnect advancement; unit tests verify completed-file digest and COMPLETE/next-file decisions. [ ] Add end-to-end socket and two-device interruption recovery tests.
11. [ ] Perform two-device LAN acceptance tests, including actual interruption/reconnect, app process restart, low storage, hotspot changes, legacy interoperability and completed-file boundaries.

## Current status
The app now has an integrated durable-resume path: interrupted sender sessions and immutable staged sources are persisted, the receiver checkpoint is validated against the same transfer ID, receiver fingerprint, file identity and SHA-256 digest, and the sender continues at the committed byte offset after a fresh PIN check and receiver approval. The Send screen exposes Resume and Cancel for saved sessions. Retry still starts from byte zero. Manifest v3 completed-file recovery and multi-file advancement passed Build #240. A loopback socket integration test now disconnects after a durable chunk, reconnects with the same transfer ID, resumes from the committed offset and verifies the final SHA-256; Build #248 passed unit tests, Debug APK build and artifact packaging. Real two-device Wi-Fi/hotspot interruption tests and full LocalTransferEngine TLS/approval socket tests have not yet been performed.
