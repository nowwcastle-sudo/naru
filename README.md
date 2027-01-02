# Naru (나루)

English | [한국어](README.ko.md)

[![Release](https://img.shields.io/github/v/release/nowwcastle-sudo/naru?label=release)](https://github.com/nowwcastle-sudo/naru/releases/latest)
[![License: MITNC-1.0](https://img.shields.io/badge/license-MITNC--1.0-blue.svg)](LICENSE)
[![Website](https://img.shields.io/badge/docs-website-0ea5e9.svg)](https://nowwcastle-sudo.github.io/naru/)

**Naru** is a lightweight, serverless Android bridge (`~226 KB`, pure Android Java, zero third-party SDKs) that captures your notifications, optional SMS messages, and optional call/voice recordings, encrypts them on-device (`AES-256-GCM`), and saves them directly to your own **Google Drive (`Naru_Archive/`)**, **Microsoft OneDrive (personal account App Folder)**, or **HTTPS NAS / WebDAV** server so your personal AI assistant can read and organize them safely.

- **Download**: [GitHub Releases (`v2.1.1`)](https://github.com/nowwcastle-sudo/naru/releases/latest)
- **Website & Privacy**: [Overview](https://nowwcastle-sudo.github.io/naru/) · [PRIVACY.md](PRIVACY.md)

## Screenshots

| Home & Status | Drive, Key & AI Prompt | Quick-Fix Classification |
| :---: | :---: | :---: |
| <img src="docs/screenshots/home_dark.png" width="240" alt="Naru home and status screen"> | <img src="docs/screenshots/setup_dark.png" width="240" alt="Naru Google Drive, NARU_KEY, and AI prompt copy screen"> | <img src="docs/screenshots/quickfix_dark.png" width="240" alt="Naru unclassified quick-fix screen"> |

*Captured on a clean Android device with zero personal data.*

## Core Features

- **Real-time capture**: Collects app notifications (`core` and `full`) and optional SMS (`full` only, with automatic deduplication against notification mirrors), with a 2-second urgent OTP/SMS fast lane and separate audio upload lane.
- **Multi-cloud storage**:
  - **Google Drive** (built-in PKCE, `drive.file` scope — `Naru_Archive/` only)
  - **Microsoft OneDrive** (built-in personal MSA `/consumers` PKCE, `Files.ReadWrite.AppFolder` — lazy AppFolder initialization included; work/school tenants can enter a custom client ID)
  - **NAS / WebDAV** (HTTPS-only RFC 4918 Basic/Bearer auth for Synology, Nextcloud, and home servers, with atomic temp-upload + `MOVE` replacement)
- **Bilingual EN / KO UI**: Automatically switches the entire app interface between Korean and English based on the device language.
- **Optional recording backup (SAF)**: Backs up newly recorded call/voice files via Android Storage Access Framework (default **OFF**, no `MANAGE_EXTERNAL_STORAGE`), with 2-scan size/mtime stability checks.
- **On-device encryption by default**: Encrypts daily logs (`YYYY-MM/events/YYYY-MM-DD.jsonl`) and 64 KB-chunked audio files (`.m4a.naru`) with `AES-256-GCM` before upload using your own `naru1_` key.
- **Privacy controls**: Toggle sensitive-info masking (`[OTP]`, `[CARD]`, `[ACCOUNT]`, `[RRN]`), exclude specific apps, or turn on optional filtered webhooks (Discord, Slack, standard JSON) with 2-column filters across all 11 tags.
- **1-tap quick-fix (11 universal tags)**: Classify unclassified notifications in Tab 2 across all 11 default tags (`otp`, `payment`, `delivery`, `chat`, `call`, `email`, `schedule`, `social`, `promo`, `system`, `ignore`) or custom tags across 3 scopes (`sender`, `app + channel`, or `entire app`), with 5-second Undo and protected-app guards for SMS/telecom.
- **Zero-explanation AI integration**: Connecting cloud storage automatically deploys `AGENTS.md`, `tools/naru_read.py`, and non-PII `_meta.json` (`kit_version: 4`). Step 3 provides a 1-tap **AI Setup Prompt** copy button (no secret key included).
- **OS self-recovery & diagnostics**: Automatic notification listener rebind request, permission revocation banner, rate-limited sync health alerts, 1-tap test event, OneUI battery settings shortcut, zero-PII diagnostic JSON copy, and non-secret settings/rules export & import.

## Choose Your APK

| File | Permissions | Size | Best For |
|---|---|---|---|
| **`naru-core.apk`** | Notifications only (no `RECEIVE_SMS`, no `MANAGE_EXTERNAL_STORAGE`) | `226,154` B | Google Play policy-compliant standard install |
| **`naru-full.apk`** | Notifications + optional SMS (`RECEIVE_SMS`, no `MANAGE_EXTERNAL_STORAGE`) | `226,156` B | Direct install users who want raw SMS capture |

- **Requirements**: Android 10+ (`minSdk 29`, `targetSdk 36`).
- **Official Release Signing Certificate (SHA-256)**: `56798d0f4fc8083d8d5e1c12163776dd033984448d9c2d8a53b0c2fdcf217295`
- Verify downloads using `SHA256SUMS.txt` attached to each [GitHub Release](https://github.com/nowwcastle-sudo/naru/releases/latest).

## How to Use

### 1. Set Up the App (3 Steps)
1. **Permissions**: Grant Notification Access and Battery Optimization exemption. Enable SMS relay if you use `naru-full.apk`.
2. **Connect Cloud Storage**: Tap **Connect Google Drive** (`drive.file` PKCE scope), or expand **OneDrive** (personal Microsoft account) / **NAS / WebDAV** (HTTPS). Connecting automatically installs `AGENTS.md`, `tools/naru_read.py`, and `_meta.json`.
3. **Copy Key & AI Prompt**: Copy your `naru1_...` key into your AI assistant's secret vault as `NARU_KEY`, then tap **Copy AI Setup Prompt** and paste it into your AI assistant once. *(The prompt does not contain your secret key.)*

### 2. Optional: Read & Manage with `tools/naru_read.py`
Requirements: Python 3.10+ and `cryptography`.

```bash
export NARU_KEY="naru1_..."

# Check version, key, cloud kit, 5-line sample decryption, and rule status
python3 tools/naru_read.py --version
python3 tools/naru_read.py doctor --root ./Naru_Archive --agent

# Query decrypted events with timezone-independent windows (--tz) and resilience
python3 tools/naru_read.py query --root ./Naru_Archive --since 2027-01-01 --tz UTC --tag payment --json

# Fail closed on any corrupt line or key mismatch
python3 tools/naru_read.py query --root ./Naru_Archive --since 2027-01-01 --strict

# Cluster unclassified items to build rules in one pass
python3 tools/naru_read.py cluster --root ./Naru_Archive --tag unclassified --agent

# Decrypt an encrypted recording
python3 tools/naru_read.py decrypt-audio --input ./Naru_Archive/2027-01/recordings/call.m4a.naru --output ./call.m4a
```

### Archive Layout

```text
Naru_Archive/
├── AGENTS.md                        # Agent protocol & safety invariants
├── _meta.json                       # Non-PII connector/kit metadata (kit_version: 4)
├── tools/naru_read.py               # Resilient decryption, clustering & rule CLI
├── rules/
│   ├── ai_rules.json.naru           # Encrypted AI classification rules
│   └── phone_overrides.json.naru    # Encrypted non-regex rules synced back to phone
└── YYYY-MM/
    ├── events/YYYY-MM-DD.jsonl      # Daily encrypted event logs
    └── recordings/                  # Optional encrypted .m4a.naru audio backups
```

## Build from Source & Docs

- **Prerequisites**: JDK 17/21, Android Build-Tools `36.x`, Platform `android-36`, Python 3.10+.
- **Build**: Run `build.bat all` (see [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for architecture and self-build details).
- **More docs**: [PRIVACY.md](PRIVACY.md) · [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) · [docs/HARDENING_AUDIT.md](docs/HARDENING_AUDIT.md)

## License

Licensed under the **MIT + NO CLAUDE License (`MITNC-1.0`, `LicenseRef-MITNC-1.0`)**.

- Free to use, copy, modify, merge, publish, distribute, sublicense, and sell for everyone **except** Excluded Parties defined in Section 2 of [`LICENSE`](LICENSE) (Anthropic, PBC, its affiliates, crawlers, training pipelines, and Claude services).
- Not an OSI-approved Open Source license (source-available with entity exclusion). See [`LICENSE`](LICENSE) for full terms.
