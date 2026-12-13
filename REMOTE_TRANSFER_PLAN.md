# XferGo Remote Transfer Plan

## Provider decision (2026-12-13)

Selected for the first implementation: **Firebase Realtime Database on the no-cost Spark plan, used only for WebRTC signaling**.

Firebase must never carry file bytes. File contents should travel through WebRTC DataChannels directly between the two devices whenever possible. The existing LAN transfer remains available and independent.

Official Firebase Spark-plan Realtime Database allowance currently documented by Firebase:
- 1 GB stored data
- 10 GB/month data downloads (Firebase also describes this as approximately 360 MB/day)
- 100 simultaneous connections
- No payment method required for the Spark plan
- If a Spark quota is exceeded, Firebase may stop serving the database until the quota window resets; it does not automatically bill the project.

Sources:
- https://firebase.google.com/pricing
- https://firebase.google.com/docs/database/usage/billing
- https://firebase.google.com/docs/database/usage/limits

## Architecture

1. **Signaling:** Firebase Realtime Database exchanges only SDP offers/answers and ICE candidates. It must not store file contents, filenames, phone numbers, or unnecessary personal information.
2. **Authentication:** Firebase Anonymous Authentication provides a temporary authenticated identity for database rules. Anonymous authentication alone is not sufficient protection; access must also be restricted by high-entropy, short-lived, one-time pairing session identifiers.
3. **Peer connection:** WebRTC DataChannels carry file bytes directly between peers using WebRTC's encrypted transport.
4. **NAT traversal:** STUN is used to discover direct connectivity. A TURN relay is a separate optional fallback and may incur bandwidth charges; it is not included as a guaranteed free Firebase feature.
5. **Approval:** Receiver must explicitly approve the incoming device/session and file list before any file payload is accepted.
6. **Integrity and resume:** Keep SHA-256 verification and transfer identity checks. Durable resume across a WebRTC reconnect needs its own protocol integration and tests; it must not be assumed to work merely because LAN resume works.
7. **Fallback:** Existing LAN transfer continues to work offline, without Firebase configuration or internet.

## Security requirements before enabling remote sessions

- Use cryptographically random, high-entropy pairing IDs and one-time secrets; Firebase records are nested under both the session ID and secret so the secret is required by the database path, not merely checked in client code. Database rules compare the app's epoch-second expiry against Firebase's server clock converted from milliseconds.
- Expire pending sessions quickly and delete signaling data after completion/expiry.
- Validate message type, size, session membership and state transitions.
- Never accept file data through the signaling database.
- Do not ship database rules that permit unrestricted public reads/writes.
- Do not put service-account credentials or private server keys in the APK or repository.
- Add abuse/rate limits and database usage monitoring.
- Do not silently use an unknown public signaling or TURN server.

## Current implementation status

- [x] Firebase Realtime Database selected as the initial signaling provider.
- [ ] Firebase project/database created and app registered.
- [ ] Firebase Anonymous Authentication enabled.
- [ ] Restrictive Realtime Database rules configured in the user's Firebase project and reviewed. A restrictive starter template is committed at `firebase/database.rules.json`.
- [ ] Firebase Android configuration file added privately to the Android project/CI; do not commit private credentials.
- [x] Added cryptographically secure 256-bit URL-safe session IDs/secrets with a three-minute expiry validator and bounded SDP/ICE input validation; the secret is also required in the Firebase record path. Covered by JVM tests.
- [x] Added a bounded binary WebRTC file-chunk frame codec (48 KiB maximum payload) with transfer UUID, file index and offset validation; covered by JVM tests.
- [x] Added WebRTC PeerConnection/DataChannel lifecycle and Firebase signaling exchange. Live configured-project and cross-network connectivity testing remains pending.
- [x] Added Firebase Realtime Database signaling repository for anonymous authentication, offer/answer exchange, role-separated ICE candidate exchange, expiry checks and explicit session deletion. The rules template scopes each record under session ID plus pairing secret. Integration with a live configured Firebase project remains pending.
- [x] Added receiver approval gate, bounded manifest/control frames, sequential chunk validation and SHA-256 verification; JVM tests cover approval, chunk ordering, completion and digest mismatch.
- [x] Added Android file bridge: selected content streams are staged in app-private cache, sent in bounded DataChannel chunks after approval, written to the XferGo Received folder, and finalized only after size and SHA-256 checks.
- [x] Added Internet Transfer sender/receiver UI with temporary QR pairing, explicit incoming-file approval and progress display. Remote UI remains unavailable until the owner's Firebase configuration is installed.
- [ ] Reconnect/resume behavior designed and tested for remote sessions; current remote transfer must restart after connection loss.
- [ ] STUN connectivity tested on different networks.
- [ ] TURN fallback decision made separately; any cost must be disclosed before enabling.
- [ ] Latest bridge/UI commits pass CI and release packaging.
- [ ] Two-device tests across different networks completed; user currently has only one test phone.

## External setup dependency

The repository does not have access to the user's Firebase account and cannot create a Firebase project or obtain its app configuration on the user's behalf. The Firebase project must be created by its owner. The Android app registration configuration is public project configuration, but it is specific to that Firebase project. Never share Google account passwords or private service-account keys in chat.

Until the project configuration and safe database rules are available, remote mode must remain disabled. The existing offline LAN mode is unaffected.

## GitHub Actions Firebase configuration

Once the Firebase project is ready, add a repository Actions secret named `XFERGO_FIREBASE_CONFIG_JSON` containing the complete contents of the Android `google-services.json` downloaded for package `com.xfergo.app`. Both Android CI and the signed-release workflow inject this file at build time under `app/src/main/assets/`; the file is not committed into the source repository or Source ZIP. If the secret is absent, the app builds normally and shows the Firebase setup-required message while LAN sharing remains available.

In Firebase Console, enable **Authentication → Anonymous** and create a **Realtime Database**. Replace its Rules with the committed `firebase/database.rules.json` template. The template stores each short-lived session under both the random session ID and its one-time secret path, and restricts answer/candidate writes to the correct authenticated peer role. Review the resulting rules in the Firebase Rules simulator before enabling remote transfers.
