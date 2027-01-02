# Naru v2.1.1 — Intent & Architectural Contract

## 1. Goal
Build and verify **Naru v2.1.1** (`io.github.nowwcastle.naru`), a source-available, zero-dependency pure Android Java context bridge and accompanying Python AI reader SDK (`naru_read.py` + `AGENTS.md`) distributed under the **MITNC-1.0** (`LicenseRef-MITNC-1.0`) license. Naru captures mobile notifications, optional call/voice recordings (via Android SAF), and optional SMS (in the non-Play `full` variant), protects sensitive data on-device, automatically switches UI between Korean and English, and syncs encrypted daily logs and chunked audio blobs to user-owned cloud storage (**Google Drive** PKCE, **OneDrive** personal MSA `/consumers` PKCE, or **HTTPS NAS/WebDAV** atomic `MOVE`) or optional filtered webhooks.

## 2. Core Design Axes
1. **Operational Stability**: Single SQLite WAL `outbox.db` with per-sink cursors, 45-second smart debounce batching, 64KB streaming `308` resumable uploads, and API-29+ compatibility guards.
2. **Speed & Lightweight Footprint**: Zero third-party Android dependencies (no Gradle, Kotlin, AndroidX, or heavy HTTP/JSON SDKs); pure `javac -source 8 -target 8` + `aapt2` + `d8` build.
3. **Structural Simplicity**: Two-tab onboarding and quick-fix UI, single `StorageSink` abstraction, and a one-way AI self-improvement loop (phone never pulls external regex/rules back).
4. **Security & Privacy by Default**:
   - On-device AES-256-GCM encryption (`naru1_` key) enabled by default for both JSONL event lines and 64KB-chunked `.m4a.naru` audio blobs.
   - On-device sensitive-info masking (`[OTP]`, `[CARD]`, `[RRN]`, `[ACCOUNT]`) enabled by default and forced ON in plaintext or webhook modes.
   - Zero secrets, OAuth Client IDs, keystores, or personal identifiers committed to the public repository.

## 3. Hard Constraints & Boundaries
- **Package & SDK**: `io.github.nowwcastle.naru`, `versionCode=22`, `versionName="2.1.1"`, `minSdkVersion=29`, `targetSdkVersion=36`.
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
- **Pluggable `StorageSink`**: Decouples `GoogleDriveSink`, `OneDriveSink` (Microsoft Graph PKCE `Files.ReadWrite.AppFolder`), `WebDavSink` (HTTPS-only RFC 4918), and `WebhookSink` without changing collectors or outbox storage (`DB_VERSION = 3`, `audio_sink_state`).

## 5. Completion Criteria
- [x] Dual APK build (`build.bat all`) succeeds cleanly for `core` and `full` with `apksigner verify` and `aapt2 dump permissions` assertions passing, and forward-slash ZIP asset packaging verified at runtime.
- [x] All pure-Java unit tests (`CryptoTest`, `MaskerTest`, `EventRulesTest`, `DriveAndWebhookTest`) pass 100% with `-ea`.
- [x] Python test suite (`unittest discover -s tests -v`) passes 100% (`15/15`, `0` skipped, `0` failed), including live Java-to-Python cross-language crypto interop, CLI `naru_read.py` tests, and repository hygiene checks.
- [x] Full adversarial audit (`docs/HARDENING_AUDIT.md`), upfront self-verification gate (`tools/spec_gate.py --unit all`), and runtime smoke verification on real Galaxy S10 (API 31) and Android 16 emulator (API 36) pass with `0` fatal crashes and `0` ANRs.

## 6. Verification Status
- **Current Stage**: `S7` (v2.1 Multi-Cloud: OneDrive PKCE AppFolder + HTTPS NAS/WebDAV + DB v3 + MITNC-1.0 + Bilingual READMEs; official dual signed builds & `verify_loop.py --strict --with-apks --mutate` covering 6 Java suites + 28 Python tests).
- **Verified**:
  - `build.bat all` (with `tools/gen_build_config.ps1`): 5/5 pure-Java test suites (`CryptoTest`, `MaskerTest`, `EventRulesTest`, `DriveAndWebhookTest`, `PhoneOverridesAndSmsDedupTest`) passed with `-ea`; official signed `build/naru-core.apk` (`189,292` bytes, SHA-256 `7E4D4569EE25E8750FAC9C683D51BDB93E1BBA83A7A9CA7A0FA1D73786DF618A`) and `build/naru-full.apk` (`189,292` bytes, SHA-256 `B789467E853DE6595BCA1F83532000EA4EA33349B34BD4F48B1111FE0428EE51`, cert SHA-256 `56798d0f4fc8083d8d5e1c12163776dd033984448d9c2d8a53b0c2fdcf217295`, no `android:debuggable`) passed `apksigner verify`, `aapt2 dump permissions`, raw ZIP forward-slash asset checks, LF asset checks, `drive_kit/` SHA-256 parity, and live OAuth URL probe (`REVERSE`/`CUSTOM` `HTTP 200`, `0` mismatch).
  - **Key v3.0 Upgrades (Waves 0–3)**:
    - *Wave 0 (Local Anti-Hallucination & SSOT)*: Retired 1,227-line brittle `tools/spec_gate.py`; added `contracts/naru_contract.json`, `spec_manifest.json`, `tools/verify_loop.py` (`<= 250` lines, zero-skip hard-fail, `git write-tree` receipt binding, temp-copy mutation check), repo-local `.githooks/pre-commit` & `.githooks/pre-push`, `tests/test_ndjson_compat.py` (`INV-NDJSON-COMPAT`), `tests/fixtures/anonymized_corpus.jsonl` (100 items: `otp_recall=1.0`, `unclassified_rate=0.08 <= 0.12`).
    - *Wave 1A (AI-Native `naru_read.py` v2, `1,442` lines)*: Readable refactor preserving `_RegexParser` and 100% legacy flat NDJSON compat without `--agent`; `--agent` JSON envelopes/errors, `--cursor`/`--fields`/`--max-body-chars`/`--max-output-bytes`, `cluster` digest, batch `apply-rules`, `list-rules`/`delete-rule`, specificity precedence (`user_pin > exact > pkg|ch|* > pkg|*|* > contains > regex > tag_device`), protected-app `ignore` guard (`--approve-ignore`), `doctor`+`kfp`, `--schema`, `NARU_KEYRING`, streaming reader & `--retroactive`, `0600` local meta cache, `r+b` in-place Option A `rules/phone_overrides.json.naru` projection, machine-first `drive_kit/AGENTS.md` (27 lines).
    - *Wave 1B–1C (Core, Codecs & Capture)*: Fixed `Masker` `OTP_STANDALONE_CODE` (preserves balances/years/`1588-1234`), added `pkg|*|*` + `normalizedGroupKey` + `PhoneOverridesCodec` + `SmsDedup` (±15s plain SMS dedup preserving Korean LMS/MMS/RCS), `DriveClient.getFileMeta`, `WebhookClient.formatTextLine` O(n) + `maskBodyWithContext`, `BridgeService` 3s refresh throttle, `NotiService` cached default SMS pkg + 60s repost dedup.
    - *Wave 2–3 (Storage, Option A Pull & Human UX)*: Fixed `OutboxStore.writeDayCacheFile` silent data loss, `DB_VERSION = 2` idempotent migration (`source`/`deleted`/`dedup_ids`/normalized `group_key`), `unclassifiedCount()` parity, skip `payload_json` when webhook OFF, `KIT_VERSION = 2`, `GoogleDriveSink` `dayIdCache` + unmasked `audio_meta.drive_rel_path` + isolated 6h `remote_overrides` stub/pull (never wipes caches on 404/key mismatch), `SinkDispatcher` audio alarm skip without SAF + `SyncHealth` persistence, narrowed `FLAG_SECURE` to key dialogs, Tab 2 3rd scope (`이 앱 전체`) + 5s Undo bar + wildcard `ignore` confirm + protected-app block + `[미분류 | 적용 규칙]` toggle, Tab 1 Sync Health banner + immediate webhook URL validation + 1-tap `테스트 알림 보내기` + OneUI battery shortcut + `상태 진단 복사 (JSON)` + non-secret settings/rules export/import.
  - **Android 12 (API 31) Reference Device `v1 -> v2` Real-Device Soak**: Clean-installed baseline v1 `naru-full.apk` (`915 ms`), upgraded **in-place** (`adb install -r`) to v3 `naru-full.apk` (`UPGRADE_RC=0`, `1,199 ms`), verified Tab 1 & Tab 2 `[미분류 (0)] | [적용 규칙 (0)]` UI, clean-installed `naru-core.apk` (`856 ms`) — **`0` fatal crashes, `0` `SQLiteException`, `0` ANRs**, clean uninstall.
  - **Remaining Blind Spots**:
    - Google Play Console upload/review policy check for `naru-core.apk` (Play App Signing SHA-1 registration) is outside local verification.
    - Real-device upgrade soak on Android 16/17 devices beyond the API 31 reference device and API 36 emulator is verified externally per deployment.
