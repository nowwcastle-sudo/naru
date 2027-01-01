# ADR 0005: Future Cloud Storage Sinks (v1.1 OneDrive & v1.2 WebDAV)

- **Status**: Implemented in v2.1 (`OneDriveClient`/`OneDriveSink`, `WebDavClient`/`WebDavSink`, `DB_VERSION=3` `audio_sink_state`)
- **Date**: 2026-12-30

## Context

Naru v2.0 establishes `GoogleDriveSink` as the primary cloud archive and `WebhookSink` as an opt-in notification forwarder behind a common `StorageSink` abstraction (`OutboxStore` + `SinkDispatcher` + `sink_cursors`). Users in Microsoft 365 ecosystems or self-hosted environments (Nextcloud, Synology NAS, OwnCloud, Caddy/Nginx WebDAV) need vendor-neutral cloud archive options without rewriting the capture pipeline, outbox, or cryptography layer.

## Options Evaluated

### 1. v1.1 — `OneDriveSink` (Microsoft Graph REST API)

- **Auth & Scope**: OAuth 2.0 PKCE (`S256`) against Microsoft Identity Platform (`login.microsoftonline.com/common/oauth2/v2.0/...`) using the app-scoped `Files.ReadWrite.AppFolder` permission (equivalent to Drive's `drive.file`, scoping Naru to `Apps/Naru_Archive/`) plus `offline_access`.
- **Upload Protocol**:
  - Daily JSONL (`YYYY-MM/events/YYYY-MM-DD.jsonl`): `PUT /me/drive/special/approot:/.../content` for small updates or Upload Session for larger files.
  - Chunked Audio (`.m4a.naru`): Microsoft Graph `createUploadSession` + sequential `PUT` with `Content-Range: bytes <start>-<end>/<total>` (multiples of 320 KiB recommended by Graph API) and `GET` session status on resume.
- **Pros**: Zero third-party SDK needed (pure `HttpURLConnection` + `MiniJson`); strict app-folder isolation; familiar consumer/enterprise adoption.
- **Cons / Tradeoffs**: Microsoft Graph lacks a direct atomic append API (requires hydrating/uploading updated daily JSONL just like Drive); 320 KiB upload chunk alignment differs from Drive's 256 KiB alignment; requires a separate Entra ID app registration (`client_id`).

### 2. v1.2 — `WebDavSink` (RFC 4918 Self-Hosted Storage)

- **Auth & Transport**: HTTPS-only (`usesCleartextTraffic="false"`), HTTP Basic Auth or Bearer token stored in `MODE_PRIVATE` `Config` (with optional custom server URL validation requiring `https://`).
- **Upload Protocol**:
  - Directory provisioning via `MKCOL` (`YYYY-MM/`, `YYYY-MM/events/`, `YYYY-MM/recordings/`).
  - Daily JSONL & `.m4a.naru` uploads via `PUT` (streaming `FixedLengthStreamingMode(encSize)` from the verified staging file; optional `HEAD` existence/size check to skip redundant audio re-uploads).
- **Pros**: Completely eliminates OAuth app registration, consent screens, and vendor lock-in; works out of the box with Nextcloud, Synology Drive/WebDAV Server, SFTP-to-WebDAV bridges, and home servers; trivial protocol surface (~150–250 lines of pure Java).
- **Cons / Tradeoffs**: Standard RFC 4918 lacks universal resumable chunked `PUT` (`308` / `Tus` / Nextcloud chunking v2 are server-specific extensions), meaning large interrupted audio uploads on flaky cellular networks restart from byte `0` unless server-specific chunking is added; server-side TLS certificate trust relies on public CA or Android user-installed CA certs.

## Decision & Recommendation

1. **Preserve the v2.0 `StorageSink` + `sink_cursors` Contract**: Keep `GoogleDriveSink` as the default primary sink in v2.0 while maintaining strict separation between `OutboxStore` (generic `events` / `audio_uploads` / `sink_cursors`) and sink-specific metadata.
2. **Adopt `OneDriveSink` (`Files.ReadWrite.AppFolder` + PKCE) for v1.1**: Reuses `OAuthPkce.java` by parameterizing `AUTH_ENDPOINT` and `TOKEN_ENDPOINT`, adding a `OneDriveClient` with 320 KiB chunk alignment.
3. **Adopt `WebDavSink` (HTTPS `PUT`/`MKCOL`/`HEAD`) for v1.2**: Targets self-hosters (Nextcloud / NAS) with standard RFC 4918 `PUT` first, optionally layering Nextcloud/OwnCloud chunked upload (`MKCOL` + chunk `PUT` + `MOVE`) later if large-recording retry telemetry warrants it.
4. **Defer Multi-Cloud Audio State Generalization Until v1.1**: When adding a second `supportsAudio() == true` sink, introduce an `audio_sink_state(doc_uri, sink_id, ...)` join table (analogous to `sink_cursors`) so Drive and OneDrive/WebDAV can track independent upload completion and `session_uri` values without touching the single `outbox.db` architecture.
