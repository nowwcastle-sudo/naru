# ADR 0002: Serverless Google Drive Auth via OAuth 2.0 PKCE (`drive.file`)

- **Status**: Accepted
- **Date**: 2026-12-30

## Context

Naru v1 required a desktop Python helper (`drive_connect.py`) using `InstalledAppFlow` with a distributed `client_secret`, broad `https://www.googleapis.com/auth/drive` access, `adb shell input text` injection, and a hardcoded personal parent folder ID. This setup is unsuitable for general open-source Android users, leaks workspace topology, and violates least-privilege principles.

## Decision

Replace desktop-assisted OAuth with an in-app, serverless **OAuth 2.0 Authorization Code Flow with PKCE (`S256`)** implemented in `OAuthPkce.java` and `MainActivity.java`:

1. **Minimal Scope**: Request only `https://www.googleapis.com/auth/drive.file`, limiting Naru's visibility strictly to folders and files created by Naru itself (`Naru_Archive/` under `"root"`).
2. **Secret-less PKCE (`S256`)**: Generate a 64-byte `SecureRandom` `code_verifier` and `SHA-256` `code_challenge` per sign-in attempt, paired with a 16-byte CSRF `state` parameter. Exchange authorization codes at `https://oauth2.googleapis.com/token` without any `client_secret`.
3. **Custom Redirect URI**: Use `io.github.nowwcastle.naru:/oauth2redirect` (`launchMode="singleTop"` in manifests) with strict scheme, path, and `state` validation in `OAuthPkce.extractAuthCode`, clearing pending PKCE state unconditionally on both success and error.
4. **Public-Repo Credential Isolation**: Keep the repository's default OAuth Client ID empty (`""`), injecting `NARU_OAUTH_CLIENT_ID` at build time into gitignored `build/<variant>/gen/.../BuildConfig.java`, and provide a runtime **Custom Client ID** input in Tab 1 for self-builders.
5. **Dynamic Root & Idempotent Kit Deployment**: Auto-create/resolve `Naru_Archive/` under `"root"`, cache its folder ID, reset child caches and `day_files` cleanly on `404`, and deploy `drive_kit/` (`AGENTS.md`, `tools/naru_read.py`) idempotently (`startUpdate` if found, `startCreate` if absent).

## Consequences

- **Positive**: Zero backend server required; zero `client_secret` in APK or Git; full compliance with Google OAuth security best practices and least-privilege `drive.file` access; no desktop/ADB dependency.
- **Negative / Tradeoff**: Self-builders compiling from source without an official distributed APK must supply their own Google Cloud OAuth Client ID in `NARU_OAUTH_CLIENT_ID` or Tab 1's Custom Client ID field.
