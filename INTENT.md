# Naru v2.0 — Intent & Architectural Contract

## 1. Goal
Build and verify **Naru v2.0** (`io.github.nowwcastle.naru`), an open-source, zero-dependency pure Android Java context bridge and accompanying Python AI reader SDK (`naru_read.py` + `AGENTS.md`) distributed under the **Apache-2.0** license. Naru captures mobile notifications, optional call/voice recordings (via Android SAF), and optional SMS (in the non-Play `full` variant), protects sensitive data on-device, and syncs encrypted daily logs and chunked audio blobs to user-owned cloud storage (`Google Drive` via `drive.file` PKCE) or optional filtered webhooks.

## 2. Core Design Axes
1. **Operational Stability**: Single SQLite WAL `outbox.db` with per-sink cursors, 45-second smart debounce batching, 64KB streaming `308` resumable uploads, and API-29+ compatibility guards.
2. **Speed & Lightweight Footprint**: Zero third-party Android dependencies (no Gradle, Kotlin, AndroidX, or heavy HTTP/JSON SDKs); pure `javac -source 8 -target 8` + `aapt2` + `d8` build.
3. **Structural Simplicity**: Two-tab onboarding and quick-fix UI, single `StorageSink` abstraction, and a one-way AI self-improvement loop (phone never pulls external regex/rules back).
4. **Security & Privacy by Default**:
   - On-device AES-256-GCM encryption (`naru1_` key) enabled by default for both JSONL event lines and 64KB-chunked `.m4a.naru` audio blobs.
   - On-device sensitive-info masking (`[OTP]`, `[CARD]`, `[RRN]`, `[ACCOUNT]`) enabled by default and forced ON in plaintext or webhook modes.
   - Zero secrets, OAuth Client IDs, keystores, or personal identifiers committed to the public repository.

## 3. Hard Constraints & Boundaries
- **Package & SDK**: `io.github.nowwcastle.naru`, `versionCode=20`, `versionName="2.0"`, `minSdkVersion=29`, `targetSdkVersion=36`.
- **Dual Variants**:
  - `core` (`manifest/AndroidManifest.core.xml` -> `build/naru-core.apk`): Google Play compliant — NO `RECEIVE_SMS`, NO `MANAGE_EXTERNAL_STORAGE`, NO `SmsReceiver`.
  - `full` (`manifest/AndroidManifest.full.xml` -> `build/naru-full.apk`): Includes `RECEIVE_SMS` and `SmsReceiver`, NO `MANAGE_EXTERNAL_STORAGE`.
- **Serverless Auth**: OAuth 2.0 PKCE (`S256`) using `https://www.googleapis.com/auth/drive.file`, system browser, and redirect scheme `io.github.nowwcastle.naru:/oauth2redirect`. Client ID is injected at build time via `NARU_OAUTH_CLIENT_ID` or entered at runtime via `Custom Client ID`.
- **Audio Access**: Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE` + `takePersistableUriPermission`) only; default OFF; only files modified at or after `audio_since_ms` and stable for >= 60 seconds.
- **Excluded from Scope**: External periodic notebook sync automation, local graph indexing, and physical ADB/emulator device testing; `git push` is explicitly excluded.

## 4. Key Architectural Decisions
- **Unified Outbox (`outbox.db`)** replacing dual databases, enabling independent sink cursors (`gdrive`, `webhook`), rolling 48h/max-50 `unclassified_groups`, and `O(1)` `tag_overrides`.
- **Daily JSONL Archive** (`YYYY-MM/events/YYYY-MM-DD.jsonl`, <= 31 files/month) replacing hourly files.
- **Per-Line Envelope & 64KB Chunk Streaming Encryption** (`Crypto.java` <-> `naru_read.py`) with HMAC-SHA256 blind event IDs and fail-closed GCM verification.
- **One-Way Feedback Loop**: Unclassified quick-fix emits `tag_feedback` events; `naru_read.py` validates candidate rules against ReDoS and updates encrypted `rules/ai_rules.json.naru` without pushing rules back to Android.
- **Pluggable `StorageSink`**: Decouples `GoogleDriveSink` and `WebhookSink` to allow future `v1.1` OneDrive and `v1.2` WebDAV sinks without changing collectors or outbox storage.

## 5. Completion Criteria
- [x] Dual APK build (`build.bat all`) succeeds cleanly for `core` and `full` with `apksigner verify` and `aapt2 dump permissions` assertions passing.
- [x] All pure-Java unit tests (`CryptoTest`, `MaskerTest`, `EventRulesTest`, `DriveAndWebhookTest`) pass 100% with `-ea`.
- [x] Python test suite (`unittest discover -s tests -v`) passes 100%, including cross-language crypto interop, CLI `naru_read.py` tests, and repository hygiene checks.
- [x] Full architecture, v1 audit/benchmark, ADR, and governance documentation complete with zero leaked secrets or personal identifiers.

## 6. Verification Status
- **Current Stage**: `S6` (Verified — host-side implementation, builds, unit tests, cross-language crypto interop, CLI, and repository hygiene complete).
- **Verified**:
  - `build.bat all`: 4/4 pure-Java test suites (`CryptoTest`, `MaskerTest`, `EventRulesTest`, `DriveAndWebhookTest`) passed with `-ea`; `build/naru-core.apk` and `build/naru-full.apk` built, aligned, signed, passed `apksigner verify`, and passed `aapt2 dump permissions` assertions (`core` has no `RECEIVE_SMS` / no `MANAGE_EXTERNAL_STORAGE`; `full` has `RECEIVE_SMS` and no `MANAGE_EXTERNAL_STORAGE`).
  - Python test suite (`tests/test_crypto_interop.py`, `tests/test_naru_read.py`, `tests/test_repo_hygiene.py`): 12/12 tests passed (`python -m unittest discover -s tests -v`), plus 11/11 non-skipped checks captured in `.sdlc-automate/python-unittest.log` with `0` skipped and `0` failed.
  - Independent adversarial code review and empirical validation completed across M1–M5 with zero open blocking defects.
- **Remaining Blind Spots**:
  - Host-side verification only: no physical Android device or emulator runtime smoke test (Android Accessibility/NotificationListener, SAF tree picker, live Google Drive OAuth PKCE roundtrip, or live SMS broadcast delivery) was executed in this environment.
