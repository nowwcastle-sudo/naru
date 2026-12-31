# Naru Release Checklist

Checklist for cutting official signed builds (`naru-core.apk` and `naru-full.apk`) and registering signing certificates with the official GCP OAuth project.

## 1. Pre-Release Gate
- [ ] Clean git working tree on `main`.
- [ ] `python tools/spec_gate.py --unit all` exits `0`.
- [ ] `python -m unittest discover -s tests -v` passes with `0` failed and `0` skipped (with `NARU_JAVA_FIXTURE_DIR` pointing at freshly generated Java interop fixtures).
- [ ] No secrets, `.keystore` files, `client_secret`, or real `*.apps.googleusercontent.com` client IDs committed to Git.

## 2. Official Release Signing & Build
- [ ] Load signing credentials from your private backup location (outside the repo):
  - `NARU_KEYSTORE` (path to `naru-release.keystore`)
  - `NARU_KS_PASS`
  - `NARU_KEY_ALIAS`
  - `NARU_OAUTH_CLIENT_ID` (official Android OAuth Client ID for `drive.file`)
- [ ] Run `build.bat all` in an isolated build directory.
- [ ] Verify both outputs:
  - `apksigner verify --print-certs build\naru-core.apk`
  - `apksigner verify --print-certs build\naru-full.apk`
  - `aapt2 dump permissions build\naru-core.apk` (confirm **no** `RECEIVE_SMS`, **no** `MANAGE_EXTERNAL_STORAGE`)
  - `aapt2 dump permissions build\naru-full.apk` (confirm `RECEIVE_SMS` present, **no** `MANAGE_EXTERNAL_STORAGE`)
  - `aapt2 dump xmltree build\naru-core.apk AndroidManifest.xml` (confirm `com.googleusercontent.apps.<PREFIX>` intent filter is injected)
- [ ] Record SHA-256 checksums for GitHub Releases notes.

## 3. Google Cloud OAuth Consent Screen (`drive.file`)
- [ ] GCP project is dedicated solely to open-source Naru (isolated from any personal automation project).
- [ ] Scope is strictly `https://www.googleapis.com/auth/drive.file` (non-sensitive).
- [ ] Homepage URL: `https://nowwcastle-sudo.github.io/naru/`
- [ ] Privacy Policy URL: `https://nowwcastle-sudo.github.io/naru/privacy.html`
- [ ] Publishing status: **In production** (removes the 100-user Testing cap).
- [ ] Optional: complete free Google Brand Verification once the app is ready for wider public launch.

## 4. Dual Android OAuth Client IDs (GitHub vs Google Play App Signing)
Google Cloud allows multiple Android OAuth 2.0 Client IDs inside the **same** GCP project (same package name `io.github.nowwcastle.naru`, distinct SHA-1 fingerprints).

1. **GitHub Releases (`naru-full.apk` / direct `naru-core.apk`)**:
   - Name: `Naru Android Release (GitHub)`
   - Package name: `io.github.nowwcastle.naru`
   - SHA-1: fingerprint from `naru-release.keystore`
   - Advanced settings: **Enable custom URI scheme** ON
2. **Google Play Store (`naru-core.apk` with Play App Signing enabled)**:
   - After creating the Play Console app and uploading the first build, go to **Play Console → Setup → App integrity → App signing**.
   - Copy the **App signing key certificate** `SHA-1` (Google re-signs Play installs with this key, which differs from the upload keystore `SHA-1`).
   - In the **same** GCP project, create a second Android OAuth 2.0 Client ID:
     - Name: `Naru Android Release (Play App Signing)`
     - Package name: `io.github.nowwcastle.naru`
     - SHA-1: Google Play App Signing `SHA-1`
     - Advanced settings: **Enable custom URI scheme** ON
   - **Important**: Because Google Play App Signing uses a different SHA-1 certificate than your upload keystore, rebuild the Play-distributed `naru-core.apk` with the **Play App Signing** Android OAuth Client ID (matching that SHA-1) before releasing to production.

## 5. GitHub Pages & Release Verification
- [ ] `https://nowwcastle-sudo.github.io/naru/` returns HTTP `200`.
- [ ] `https://nowwcastle-sudo.github.io/naru/privacy.html` returns HTTP `200`.
- [ ] Verify OAuth consent flow opens `accounts.google.com` without `400 redirect_uri_mismatch` or `invalid_client`.
- [ ] Install signed `naru-core.apk` on a test device, confirm Step 2 shows the built-in official client banner, tap **Google Drive 연결**, verify browser OAuth opens cleanly, and confirm `0` crashes / `0` ANRs.
