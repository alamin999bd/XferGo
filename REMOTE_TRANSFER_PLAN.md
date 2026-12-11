# XferGo Remote Transfer Plan

## Current state
Remote transfer across different Wi-Fi networks or mobile networks is not implemented. The current transfer engine is LAN-only.

## Why an internet mode needs more than an IP address
Most phones are behind carrier-grade NAT or home-router NAT. A sender generally cannot open a direct inbound TCP connection to a receiver using only the receiver's local IP. A remote mode needs a way for both devices to find and authenticate each other, exchange connection details, and handle networks that block direct peer-to-peer traffic.

## Recommended architecture
1. Use WebRTC DataChannels for encrypted peer-to-peer file data where a direct path is available.
2. Use a small signaling service only to exchange session offers, answers and ICE candidates. Signaling should not store the user's file contents.
3. Use STUN for NAT traversal.
4. Offer a TURN relay fallback for networks where a direct path cannot be established. TURN relays may incur bandwidth charges.
5. Keep the existing TLS/PIN/receiver-approval and SHA-256 integrity concepts in the remote session flow.
6. Make remote mode optional; LAN transfer must continue working without any account, API key or internet connection.

## Configuration still required
- Select a signaling provider or operate a small signaling server.
- Configure its endpoint and credentials securely; do not put private service credentials in source code.
- Decide whether TURN relay is required and set usage limits to avoid unexpected costs.
- Add connection expiry, one-time pairing tokens, rate limits and abuse protection.

## Current decision
No provider, endpoint or credentials have been selected/configured. Do not silently connect to a random public signaling service or embed a private API key. Remote mode remains deferred until a safe provider configuration is available. This does not affect offline LAN transfers.