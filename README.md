# Naru (나루)

English | [한국어](README.ko.md)

[![Release](https://img.shields.io/github/v/release/nowwcastle-sudo/naru?label=release)](https://github.com/nowwcastle-sudo/naru/releases/latest)
[![License: MITNC-1.0](https://img.shields.io/badge/license-MITNC--1.0-blue.svg)](LICENSE)
[![Website](https://img.shields.io/badge/docs-website-0ea5e9.svg)](https://nowwcastle-sudo.github.io/naru/)

**Naru** is a lightweight, serverless Android bridge (`189 KB`, pure Android Java, zero third-party SDKs) that captures your notifications, optional SMS messages, and optional call/voice recordings, encrypts them on-device (`AES-256-GCM`), and saves them directly to your own **Google Drive (`Naru_Archive/`)** so your personal AI assistant can read and organize them safely.

- **Download**: [GitHub Releases (`v2.0.0`)](https://github.com/nowwcastle-sudo/naru/releases/latest)
- **Website & Privacy**: [Overview](https://nowwcastle-sudo.github.io/naru/) · [PRIVACY.md](PRIVACY.md)

## Screenshots

| Home & Status | Drive, Key & AI Prompt | Quick-Fix Classification |
| :---: | :---: | :---: |
| <img src="docs/screenshots/home_dark.png" width="240" alt="Naru home and status screen"> | <img src="docs/screenshots/setup_dark.png" width="240" alt="Naru Google Drive, NARU_KEY, and AI prompt copy screen"> | <img src="docs/screenshots/quickfix_dark.png" width="240" alt="Naru unclassified quick-fix screen"> |

*Captured on a clean Android device with zero personal data.*

## Core Features

- **Real-time capture**: Collects app notifications (`core` and `full`) and optional SMS (`full` only, with automatic deduplication against notification mirrors).
- **Multi-cloud storage**: Syncs to **Google Drive** (built-in PKCE), **OneDrive** (AppFolder PKCE, `Files.ReadWrite.AppFolder`), and **NAS / WebDAV** (HTTPS-only RFC 4918 Basic/Bearer auth for Synology, Nextcloud, and home servers).
- **Optional recording backup (SAF)**: Backs up newly recorded call/voice files via Android Storage Access Framework (default **OFF**, no `MANAGE_EXTERNAL_STORAGE`).
- **On-device encryption by default**: Encrypts daily logs (`YYYY-MM/events/YYYY-MM-DD.jsonl`) and 64 KB-chunked audio files (`.m4a.naru`) with `AES-256-GCM` before upload using your own `naru1_` key.
- **Privacy controls**: Toggle sensitive-info masking (`[OTP]`, `[CARD]`, `[ACCOUNT]`, `[RRN]`), exclude specific apps, or turn on optional filtered webhooks (Discord, Slack, standard JSON).
- **1-tap quick-fix**: Classify unclassified notifications in Tab 2 (`otp`, `payment`, `delivery`, `chat`, `promo`, `system`, `ignore`, or custom tags) across 3 scopes (`sender`, `app + channel`, or `entire app`) with 5-second Undo and protected-app guards for SMS/telecom.
- **Zero-explanation AI integration**: Connecting Google Drive automatically deploys `AGENTS.md` and `tools/naru_read.py` into `Naru_Archive/`. Step 3 provides a 1-tap **AI onboarding prompt copy** button (no secret key included), and `naru_read.py` surfaces automatic discovery hints when unclassified items or feedback wait.
- **Diagnostics & backup**: Inline Sync Health warning banner, 1-tap test notification, OneUI battery settings shortcut, zero-PII diagnostic JSON copy, and non-secret settings/rules export & import.

## Choose Your APK

| File | Permissions | Best For |
|---|---|---|
| **`naru-core.apk`** | Notifications only (no `RECEIVE_SMS`, no `MANAGE_EXTERNAL_STORAGE`) | Google Play policy-compliant standard install |
| **`naru-full.apk`** | Notifications + optional SMS (`RECEIVE_SMS`, no `MANAGE_EXTERNAL_STORAGE`) | Direct install users who want raw SMS capture |

- **Requirements**: Android 10+ (`minSdk 29`, `targetSdk 36`), `189,292` bytes.
- **Official Release Signing Certificate (SHA-256)**: `56798d0f4fc8083d8d5e1c12163776dd033984448d9c2d8a53b0c2fdcf217295`
- Verify downloads using `SHA256SUMS.txt` attached to each [GitHub Release](https://github.com/nowwcastle-sudo/naru/releases/latest).

## How to Use

### 1. Set Up the App (3 Steps)
1. **Permissions**: Grant Notification Access and Battery Optimization exemption. Enable SMS relay if you use `naru-full.apk`.
2. **Connect Google Drive**: Tap **Google Drive 연결** to sign in via system browser OAuth 2.0 PKCE (`drive.file` scope only — Naru can only access `Naru_Archive/`). This automatically installs `AGENTS.md` and `tools/naru_read.py`.
3. **Copy Key & AI Prompt**: Copy your `naru1_...` key into your AI assistant's secret vault as `NARU_KEY`, then tap **AI 비서 연결 안내문 복사** and paste it into your AI assistant once. *(The prompt does not contain your secret key.)*

### 2. Optional: Read & Manage with `tools/naru_read.py`
Requirements: Python 3.10+ and `cryptography`.

```bash
export NARU_KEY="naru1_..."

# Check key, Drive kit, and rule status
python3 tools/naru_read.py doctor --root ./Naru_Archive --agent

# Query decrypted events
python3 tools/naru_read.py query --root ./Naru_Archive --since 2027-01-01 --tag payment --json

# Cluster unclassified items to build rules in one pass
python3 tools/naru_read.py cluster --root ./Naru_Archive --tag unclassified --agent

# Decrypt an encrypted recording
python3 tools/naru_read.py decrypt-audio --input ./Naru_Archive/2027-01/recordings/call.m4a.naru --output ./call.m4a
```

### Archive Layout

```text
Naru_Archive/
├── AGENTS.md                        # Agent protocol & safety invariants
├── tools/naru_read.py               # Decryption, clustering & rule CLI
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
