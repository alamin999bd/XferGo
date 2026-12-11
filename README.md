# XferGo

XferGo is an Android file-sharing app planned around **offline-first transfers**, with optional online transfer features.

## Project principles
- Offline phone-to-phone transfer must not require internet, an API key, or a cloud server.
- Online transfer is optional and may require internet infrastructure (for example, a signaling/relay service).
- Receiving files requires explicit user approval.
- Never claim a transfer succeeded until the receiver verifies the completed file.
- Keep the project buildable and document progress in `PROGRESS.md`.

## Planned phases
1. App foundation and premium UI.
2. Implement offline/online transfer and supporting features.
3. Fix bugs, test on real devices, and produce a release APK.

## Current status
See [PROGRESS.md](PROGRESS.md). This repository contains the initial Android foundation; actual transfer functionality is not implemented yet.
