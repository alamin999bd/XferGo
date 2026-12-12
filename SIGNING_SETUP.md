# XferGo Release Signing Setup

The Release build is configured to use a dedicated, stable XferGo keystore. The private keystore and passwords must never be committed to Git.

## Required GitHub Actions repository secrets

Create these four secrets in the XferGo repository under **Settings → Secrets and variables → Actions**:

- `XFERGO_KEYSTORE_BASE64` — the complete Base64 text of the XferGo keystore file.
- `XFERGO_KEYSTORE_PASSWORD` — keystore password.
- `XFERGO_KEY_ALIAS` — alias chosen when the key was created.
- `XFERGO_KEY_PASSWORD` — private-key password.

Use a new XferGo-specific keystore and keep a secure backup. Do not reuse or overwrite the keystore after publishing the first signed APK, or future updates may not install over the existing app.

## Create a keystore

On a computer or Android terminal environment with JDK 17 installed, run:

```bash
keytool -genkeypair -v -keystore xfergo-release.keystore -alias xfergo -keyalg RSA -keysize 2048 -validity 10000
```

Convert the file to a single-line Base64 value (Linux/Termux):

```bash
base64 -w 0 xfergo-release.keystore
```

On macOS, use:

```bash
base64 < xfergo-release.keystore | tr -d '\\n'
```

Before saving the secret, make sure the complete Base64 output is copied without spaces or line breaks. The release workflow now decodes the file and validates that the configured key alias can be opened before starting the APK build.

Copy the complete output into the `XFERGO_KEYSTORE_BASE64` secret. Store the keystore file and passwords safely outside the repository.

## Build

After all four secrets exist, open **Actions → Signed Android Release → Run workflow**. The workflow builds `assembleRelease` and uploads the signed APK as the `XferGo-release` artifact.

The signing workflow is prepared but cannot produce a signed APK until the repository secrets have been configured.
