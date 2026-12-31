# Naru v2.0 (`io.github.nowwcastle.naru`)

A dependency-free, zero-knowledge mobile context bridge for Android that captures notifications, optional SMS messages, and user-selected audio recordings into a durable SQLite WAL outbox and delivers them cleanly to user-owned cloud storage (`Google Drive`) or opt-in webhooks, paired with a Python AI reader SDK (`naru_read.py`).

## Design Goals

Naru v2.0 is built around four engineering axes:

1. **Operational Stability**: Single SQLite WAL outbox (`outbox.db`), independent sink cursors, 45s smart debounce batching, `308` resumable chunk uploads with staging verification, and Storage Access Framework (`SAF`) folder access with zero `MANAGE_EXTERNAL_STORAGE`.
2. **Speed**: Pure Android Java (`javac`/`d8`/`aapt2`) with zero Gradle/AndroidX/heavy-SDK overhead, `O(1)` in-memory tag override lookup, and 512-entry LRU deduplication before SQLite writes.
3. **Structural Simplicity**: Dual build variants (`core` and `full`) from one codebase, 2-tab UI (3-step onboarding + unclassified quick-fix), and a strict one-way AI improvement loop.
4. **Structural Efficiency**: Daily JSONL shards (max 31 files/month instead of 744 hourly files), 64KB streaming AES-256-GCM chunk encryption (`.m4a.naru`) without whole-file buffering, and cursor-independent outbox purging.

## Build Variants (`core` vs `full`)

| Variant | Output APK | Package / SDK | SMS (`RECEIVE_SMS`) | Storage (`MANAGE_EXTERNAL_STORAGE`) | Intended Distribution |
|---|---|---|---|---|---|
| **Core** | `build/naru-core.apk` | `io.github.nowwcastle.naru`, API 29–36 | Not declared (disabled) | Not declared (uses SAF) | Google Play Store policy compliant |
| **Full** | `build/naru-full.apk` | `io.github.nowwcastle.naru`, API 29–36 | Declared (opt-in toggle) | Not declared (uses SAF) | Direct APK / GitHub Releases |

Both variants include:
- Notification capture (`NotiService`) with `FLAG_GROUP_SUMMARY` bundle deduplication, excluded-app filtering, `O(1)` tag overrides, and on-device sensitive-info masking (`Masker`: OTP, card numbers, Korean RRN, bank accounts).
- Optional SAF audio recording backup (`SafAudioCollector`) via `ACTION_OPEN_DOCUMENT_TREE` + `takePersistableUriPermission` (default **OFF**, uploads only newly created files modified after activation and stable for `>= 60s`).
- Optional Webhook sink (`WebhookSink`, default **OFF**) with `Standard Naru JSON`, `Discord`, and `Slack` presets, 5–10s digest batching, automatic `<= 2,000`-character message splitting, forced sensitive-info masking, and `429 Retry-After` backoff.

## 3-Step Onboarding & Daily Use

Open Naru (`Tab 1: 연결 & 설정`) and complete three steps:

1. **Permissions**: Grant Notification Listener access, exempt Naru from battery optimization, allow `POST_NOTIFICATIONS` (Android 13+), and optionally enable SMS relay (shown only in `full`).
2. **Google Drive Connect (PKCE)**: Tap **Connect Google Drive** to authenticate in the system browser using OAuth 2.0 PKCE (`S256`) under the minimal `https://www.googleapis.com/auth/drive.file` scope. Naru automatically creates/locates `Naru_Archive/` and deploys `AGENTS.md` and `tools/naru_read.py` on first connect.
   - Official builds inject `NARU_OAUTH_CLIENT_ID` at build time; self-builders without a built-in ID can enter a **Custom Client ID** directly in Tab 1.
3. **`NARU_KEY` Security Key**: Tap **Copy Key** (or **Generate / Regenerate**). A 32-byte `naru1_...` key is auto-generated on first run when encryption is enabled so no captured event is ever stored unencrypted or dropped before onboarding finishes.

Use `Tab 2: 미분류 빠른 교정` to classify rolling last-48h unclassified `(pkg, channel_id, sender)` groups (max 50 groups) with one tap (`otp`, `payment`, `delivery`, `chat`, `promo`, `system`, `ignore`, or `+ 커스텀 태그`). Assigning `ignore` immediately drops future matching events before they enter `outbox.db`.

## Zero-Knowledge Encryption & `NARU_KEY`

- **Key Format**: `naru1_<base64url_nopad(32 bytes)>` (49 ASCII chars). Separate subkeys are derived via HMAC-SHA256: `K_enc` (`naru:v1:subkey:enc`) and `K_mac` (`naru:v1:subkey:mac`).
- **Text Line Envelope (default ON)**: Each JSONL line uses AES-256-GCM with AAD `naru:v1:<id>:<ts_ms>` and a blind HMAC-SHA256 `id`:
  ```json
  {"v":1,"id":"<64-hex-hmac>","ts_ms":1798656312345,"nonce":"<12B-b64url>","ct":"<aes256gcm-b64url>"}
  ```
- **Audio Streaming Blob (default ON, `.m4a.naru`)**: 16-byte header (`"NARUENC1"` + 8-byte `nonce_prefix`) followed by 64KB framed chunks `[uint32_be cipher_len][AES-256-GCM(chunk)]` with nonce `nonce_prefix || uint32_be(chunk_idx)` and AAD `naru-blob:v1:<chunk_idx>:<isFinal>`. Any byte tamper, chunk swap, truncation, or trailing append fails authentication.
- **Plaintext Mode (optional)**: Turning off text encryption forces on-device `Masker` redaction (`[OTP]`, `[CARD]`, `[RRN]`, `[ACCOUNT]`) so web AIs without code execution still receive redacted logs.

## Archive Layout & `naru_read.py` SDK

```text
Naru_Archive/
├── AGENTS.md                   # 0% PII AI assistant behavioral constitution
├── rules/
│   └── ai_rules.json.naru      # Encrypted AI-side classification rulebook
├── tools/
│   └── naru_read.py            # Pure Python 3.10+ stdlib + cryptography CLI
└── YYYY-MM/
    ├── events/
    │   └── YYYY-MM-DD.jsonl    # Daily event & tag_feedback logs (max 31/month)
    └── recordings/             # Encrypted .m4a.naru (or raw .m4a) audio backups
```

Set `NARU_KEY` in your environment (never paste keys into scripts or prompts) and use `naru_read.py`:

```bash
export NARU_KEY="naru1_..."

# Query decrypted events
python3 tools/naru_read.py query --root ./Naru_Archive --since 2026-12-01 --until 2026-12-31 --tag payment --json

# Decrypt a 64KB-chunked recording
python3 tools/naru_read.py decrypt-audio --input ./Naru_Archive/2026-12/recordings/call.m4a.naru --output ./dec_call.m4a

# Inspect unprocessed Tab-2 quick-fix feedback events
python3 tools/naru_read.py pending-feedback --root ./Naru_Archive

# Validate a new rule (ReDoS-guarded) before writing encrypted ai_rules.json.naru
python3 tools/naru_read.py add-rule --root ./Naru_Archive --tag payment --pkg com.example.bank --pattern "결제\s*\d+" --dry-run
python3 tools/naru_read.py add-rule --root ./Naru_Archive --tag payment --pkg com.example.bank --pattern "결제\s*\d+" --retroactive
```

## Self-Build Instructions

### Prerequisites
- **Java**: JDK 17 or 21 (`javac`, `java`, `jar`, `keytool`)
- **Android SDK**: Build-Tools `36.x` (`aapt2`, `d8`, `zipalign`, `apksigner`, `core-lambda-stubs.jar`) and Platform `android-36` (`android.jar`)
- **Python (for SDK & tests)**: Python 3.10+ with `cryptography` (`pip install cryptography`)

### Build APKs & Run Java Unit Tests

`build.bat` compiles pure-Java core unit tests first (without `android.jar` on the test classpath), builds `core` and/or `full` into isolated `build/<variant>/` directories, embeds `drive_kit/` into APK `assets/`, signs with `NARU_KEYSTORE` (or an auto-generated gitignored `build/dev.keystore`), and verifies permissions with `apksigner` and `aapt2`.

```bat
set NARU_OAUTH_CLIENT_ID=your-android-or-installed-oauth-client-id.apps.googleusercontent.com
build.bat all
```

To use a release keystore instead of the auto-generated `build/dev.keystore`:

```bat
set NARU_KEYSTORE=path\to\release.keystore
set NARU_KS_PASS=your-keystore-password
set NARU_KEY_ALIAS=your-key-alias
build.bat all
```

### Run Python Interop, CLI & Hygiene Tests

```bash
python -m unittest discover -s tests -v
```

This verifies:
- Bit-for-bit Java <-> Python KAT parity and live multi-chunk `.m4a.naru` decryption + fail-closed tamper/swap/truncation rejection (`tests/test_crypto_interop.py`).
- `naru_read.py` query filtering, `pending-feedback`, `add-rule` ReDoS guard (`(a+)+$`), `--dry-run`, and `--retroactive` reclassification preserving `id`/`ts_ms` (`tests/test_naru_read.py`).
- Zero secrets, private keys, or personal identifiers in the repository (`tests/test_repo_hygiene.py`).

## Security & Privacy Guarantees

- **Minimal Cloud Scope**: Uses `https://www.googleapis.com/auth/drive.file` with serverless OAuth 2.0 PKCE (`S256`) and no embedded `client_secret`. Naru can only access folders/files it creates (`Naru_Archive/`).
- **Zero Third-Party Telemetry or Analytics**: Pure JDK + Android SDK code with no external network SDKs or crash reporters.
- **No Plaintext Backups**: `android:allowBackup="false"` and `android:usesCleartextTraffic="false"` in both manifests; `NARU_KEY` and OAuth tokens stay in `MODE_PRIVATE` app storage.
- **Explicit Webhook Warning**: Enabling the optional webhook sink displays a plaintext external transmission notice and enforces `Masker` redaction on every outbound payload.

## License

Licensed under the [Apache License 2.0](LICENSE).
