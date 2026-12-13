# Firebase setup for XferGo remote signaling

XferGo uses Firebase Realtime Database only to exchange WebRTC connection metadata. File contents must travel through the WebRTC DataChannel, never through Firebase.

## Required owner setup

1. Create a Firebase project and register an Android app with package name `com.xfergo.app`.
2. Create a Realtime Database in the project.
3. Enable **Authentication → Sign-in method → Anonymous**.
4. In Realtime Database → Rules, import the contents of `firebase/database.rules.json`.
5. Download the Android `google-services.json` file for the registered `com.xfergo.app` app.
6. Place that file at `app/src/main/assets/google-services.json` in the Android project. The app reads this file directly; the Google Services Gradle plugin is not required.
7. Build and install the same app version on both phones.

The app's `FirebaseRemoteSignaling.createIfConfigured(context)` returns `null` when the file is missing, the package entry is wrong, or the Realtime Database URL is absent. This keeps the existing offline LAN transfer independent of Firebase.

## Security notes

- Never commit Google account passwords, service-account JSON files, private keys, or keystore files.
- The Android `google-services.json` contains project/app configuration and an API key; it is not a service-account credential. Still, only use the file belonging to the XferGo Firebase project.
- The database rules require authenticated users, bind new sessions to the authenticated owner, restrict answers and ICE candidates by role, validate field sizes, and deny access after the short session expiry.
- A random session ID and a separate random secret are used. Only the SHA-256 hash of the secret is stored in the database.
- Delete the signaling session after connection setup/transfer completion. Expired sessions are unreadable by the supplied rules but should still be periodically cleaned up.
- Firebase is signaling only. TURN relay service is not configured. STUN-only connectivity can fail on some networks; do not describe remote transfer as universally available until tested.
- The Firebase Spark plan has usage limits. Monitor usage in the Firebase console. No TURN relay bandwidth is included in Firebase's free plan.

## Current implementation boundary

The repository now contains the Firebase signaling repository, the optional config loader, the rules template, secure session primitives, WebRTC peer/DataChannel code, and a bounded binary chunk codec. The app UI does not yet start a complete remote file transfer: file metadata approval, file streaming orchestration, remote integrity verification, reconnect/resume, Firebase emulator tests, and two-device testing remain required.
