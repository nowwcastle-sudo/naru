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
- **Serverless Auth**: OAuth 2.0 PKCE (`S256`) using `https://www.googleapis.com/auth/drive.file`, system browser, and three redirect modes: `REVERSE` (`com.googleusercontent.apps.<lowercase-prefix>:/oauth2redirect`), `CUSTOM` (`io.github.nowwcastle.naru:/oauth2redirect`), and `LOOPBACK` (`http://127.0.0.1:<port>/callback`). Client ID is injected at build time via `NARU_OAUTH_CLIENT_ID` or entered at runtime via `Custom Client ID`.
- **Audio Access**: Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE` + `takePersistableUriPermission`) only; default OFF; only files modified at or after `audio_since_ms` and stable for >= 60 seconds.
- **Excluded from Scope**: Google Play Console store upload/submission is managed outside this repository.

## 4. Key Architectural Decisions
- **Unified Outbox (`outbox.db`)** replacing dual databases, enabling independent sink cursors (`gdrive`, `webhook`), rolling 48h/max-50 `unclassified_groups`, and `O(1)` `tag_overrides`.
- **Daily JSONL Archive** (`YYYY-MM/events/YYYY-MM-DD.jsonl`, <= 31 files/month) replacing hourly files.
- **Per-Line Envelope & 64KB Chunk Streaming Encryption** (`Crypto.java` <-> `naru_read.py`) with HMAC-SHA256 blind event IDs and fail-closed GCM verification.
- **One-Way Feedback Loop**: Unclassified quick-fix emits `tag_feedback` events; `naru_read.py` validates candidate rules against ReDoS and updates encrypted `rules/ai_rules.json.naru` without pushing rules back to Android.
- **Pluggable `StorageSink`**: Decouples `GoogleDriveSink` and `WebhookSink` to allow future `v1.1` OneDrive and `v1.2` WebDAV sinks without changing collectors or outbox storage.

## 5. Completion Criteria
- [x] Dual APK build (`build.bat all`) succeeds cleanly for `core` and `full` with `apksigner verify` and `aapt2 dump permissions` assertions passing, and forward-slash ZIP asset packaging verified at runtime.
- [x] All pure-Java unit tests (`CryptoTest`, `MaskerTest`, `EventRulesTest`, `DriveAndWebhookTest`) pass 100% with `-ea`.
- [x] Python test suite (`unittest discover -s tests -v`) passes 100% (`15/15`, `0` skipped, `0` failed), including live Java-to-Python cross-language crypto interop, CLI `naru_read.py` tests, and repository hygiene checks.
- [x] Full adversarial audit (`docs/HARDENING_AUDIT.md`), upfront self-verification gate (`tools/spec_gate.py --unit all`), and runtime smoke verification on real Galaxy S10 (API 31) and Android 16 emulator (API 36) pass with `0` fatal crashes and `0` ANRs.

## 6. Verification Status
- **Current Stage**: `S6` (Verified — adversarial audit fixes U1–U5, dual release APK builds, unit/cross-language tests, real-device S10 API 31 & Android 16 emulator API 36 runtime smoke, `naru_read.py` E2E cycle, and `tools/spec_gate.py --unit all` complete).
- **Verified**:
  - `build.bat all`: 4/4 pure-Java test suites (`CryptoTest`, `MaskerTest`, `EventRulesTest`, `DriveAndWebhookTest`) passed with `-ea`; official signed `build/naru-core.apk` (`152,428` bytes, SHA-256 `4221465F20634BC2F4084220C563B76C87FBBEEC4CAC29967A2C4B1A6C254C3A`) and `build/naru-full.apk` (`152,428` bytes, SHA-256 `A497077082938E227F12D4EF5CF3EB053CEC52FDFDE7EDB7B009C3A96675829D`, no `android:debuggable`) include `DRIVE_EVENTS_LANE` `allowWhileIdle=true` (`DRIVE_AUDIO_LANE` kept `false` to preserve the per-UID 9-min Doze quota), `EventRules.timestamp()` epoch-unit normalization (`[2000, 2100)` ms bounds for s/ms/µs/ns notification timestamps, preventing malformed `+58968-` archive folders) plus `OutboxStore` defense-in-depth clamping, expanded mainstream chat/system package & channel/keyword classification (`KNOWN_CHAT_PACKAGES`, `KNOWN_SYSTEM_PACKAGES`, delimited `recommendations`/`navigation`/`background`/`new_message`/`messages`/`messaging` tokens, refund/auto-debit/ETA keywords while keeping raw SMS unclassified) with structural stale-row pruning in `OutboxStore.listUnclassifiedGroups()`, and passed `apksigner verify`, `aapt2 dump permissions`, raw ZIP forward-slash asset checks, LF asset checks, and `drive_kit/` SHA-256 parity.
  - UI/UX Overhaul ("Obsidian Ferry" dark / "Mineral Alabaster" light + Signal Jade accent, `docs/DESIGN.md`, `NaruTheme.java`, `NaruIcons.java`, `NaruMotion.java`, adaptive vector launcher icon, split `styles.xml`/`values-night/styles.xml`, `docs/index.html`, `docs/privacy.html`): Double-Bezel cards, Button-in-Button CTAs, `48dp` touch targets, TalkBack polish, reduced-motion guard, `onDriveDisconnected` OAuth banner cleanup. Both independent Round-3 reviewers (`design-critic`, `code-reviewer`) returned **`ZERO_DEFECTS`**.
  - Multi-round adversarial convergence: All 3 independent reviewers (`python-reviewer`, `security-reviewer`, `code-reviewer`) returned **`ZERO_DEFECTS`**.
  - Python test suite (`tests/test_crypto_interop.py`, `tests/test_naru_read.py`, `tests/test_repo_hygiene.py`): `15/15` tests passed (`0` skipped, `0` failed) including live Java-to-Python multi-chunk interop fixtures.
  - Galaxy S10 (`SM-G977N`, API 31): Verified redesigned release `naru-core.apk` (`588`–`672 ms` cold start, `TOTAL PSS 66,992 KB`, single `Naru` title, `v2.0 CORE` badge, `126 px / 48.0 dp` measured visible controls at `420 dpi`, in-app theme toggle + OS night switch OK, Tab 2 OK, prior live run verified 1-tap Chrome launch) and `naru-full.apk` (`774`–`854 ms` cold start, `TOTAL PSS 46,483 KB`, `v2.0 FULL` badge & SMS UI OK), `0` Naru fatal crashes, `0` ANRs, clean uninstall.
  - Android 16 Emulator (`API 36`): Verified release `naru-core.apk` (`FOREGROUND_SERVICE_SPECIAL_USE`, 2-tab UI) & `naru-full.apk`, multi-message `MessagingStyle` capture (3/3 messages, distinct `ts_ms`), 7-tag primary classification + `ignore` drop, Tab 2 2-tier quick-fix (`tag_feedback` exact + wildcard), short & multipart SMS capture, 100-notification burst (`14,120 ms`, 100/100 captured), SAF folder picker + 300KB multi-chunk `.m4a.naru` + `.jsonl` upload to local mock Drive v3 server over loopback, `WebhookSink` 5–10s digest & `429 Retry-After` backoff recovery, `dumpsys meminfo` (`TOTAL PSS ~46.8 MB`), `WakeLock` acquire/release balance (`0` leaked at rest), `0` fatal crashes, `0` ANRs, and `naru_read.py` E2E (`query`, `decrypt-audio` 100% SHA-256 match, `pending-feedback`, `add-rule --dry-run`, `add-rule --retroactive`).
  - Live Google OAuth 2.0 PKCE E2E (Galaxy S10 `SM-G977N`, API 31, approved real Google account, `naru-core.apk`): Completed real Chrome account chooser -> `drive.file` consent -> `REVERSE` scheme redirect -> token exchange -> `/drive/v3/about` email lookup -> live `Naru_Archive/` kit upload (`AGENTS.md` and `tools/naru_read.py` SHA-256 parity `True`) -> 20 encrypted daily JSONL events (`2026-12/events/2026-12-31.jsonl`, all `v:1` AES-256-GCM envelopes, zero plaintext OTP/probe exposure) -> Drive-uploaded `naru_read.py` decryption (`20/20`, `[OTP]` masked, Tab 2 `tag_feedback` + `pending-feedback` verified) -> disconnect/revocation (`미연결`, `0` fatal crashes, `0` ANRs, clean uninstall).
  - `tools/spec_gate.py --unit all`: Full static, manifest/AXML, hygiene, cross-test, and runtime smoke gate passed (`exit 0`).
- **Remaining Blind Spots**:
  - Google Play Console upload/review policy check for `naru-core.apk` (including Play App Signing SHA-1 registration and rebuilding the Play-distributed `naru-core.apk` with the Play Client ID) is outside local verification.
