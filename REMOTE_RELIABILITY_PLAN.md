# XferGo Remote Reliability Work Plan

Last reviewed: 2026-12-13
Branch: main

## Verified baseline

- Remote transfer currently uses Firebase Realtime Database for signaling only.
- WebRTC DataChannel carries file bytes; the peer currently configures Google's public STUN endpoint only.
- Remote manifest/control/chunk frames are bounded and sequential. Receiver approval and SHA-256 verification are required.
- The remote protocol currently expects the first chunk of every file at offset zero. Remote transfer does not persist a reconnect checkpoint.
- LAN durable resume is a separate implementation and must not be represented as remote resume.
- Signed Release workflow run 2 (run ID 49062771121, commit c9a06261bd1d3befb4cd0b52c62a89550e8c0f99) completed successfully. That verifies build/signing/package steps, not physical-device remote connectivity.

## Workstream A — remote resume

1. Define a versioned resume handshake over the encrypted DataChannel. It must bind the transfer UUID, sender identity/session, ordered file metadata, full SHA-256 digests, and the receiver's durable committed offsets.
2. Persist receiver partial files and an atomic, bounded checkpoint manifest in app-private storage. Never trust a client-supplied path or offset; derive paths from an internal transfer ID and revalidate file size/content.
3. Persist sender-side immutable staged sources and their digests for a bounded retention window. Re-hash before reconnect.
4. On reconnect, require a fresh QR/session, TLS-equivalent WebRTC peer authentication policy, fresh receiver file review and approval. Do not resume payload before approval.
5. Negotiate only offsets confirmed durable by the receiver. Truncate any uncommitted tail, continue with bounded chunks, and verify final SHA-256 before publishing files.
6. Support multi-file batches, already-completed files, cancellation, expiry, process restart and storage preflight.
7. Add deterministic codec/controller/store tests, interrupted-transfer integration tests, and CI before exposing Resume UI.

## Workstream B — TURN fallback

- Keep the existing STUN-only direct path as the default.
- Add TURN only through explicitly configured ICE server URLs and short-lived credentials. Do not hardcode credentials in source, APK, Firebase database rules, QR codes, or logs.
- No free, public TURN endpoint is assumed trustworthy or reliably available. Do not silently route private file traffic through an unknown third-party relay.
- A self-hosted TURN server requires a host, maintenance and bandwidth; a managed TURN provider may charge for relay traffic. Ask the owner before selecting or enabling either.
- Add tests for ICE server configuration validation and verify the WebRTC library/API version before wiring TURN into PeerConnection.
- Until a relay is configured and cross-network tested, clearly disclose that some carrier NAT/firewall combinations may prevent remote transfer.

## Acceptance gates

- Unit tests and Debug CI pass after each protocol/store change.
- Signed Release must be rebuilt from the final commit and its signature verified.
- No claim of complete remote resume or reliable cross-network connectivity until two physical Android devices pass interruption/reconnect and cross-network transfer tests.
- Existing offline LAN transfer must remain independent and regression-tested.
