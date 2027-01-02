# Naru (나루)

English | [한국어](README.ko.md)

<p align="center">
  <a href="https://nowwcastle-sudo.github.io/naru/">
    <img src="docs/og-card.png" alt="Naru v2.1.1 — On-device encrypted Android bridge for notifications, optional SMS, and recordings" width="100%">
  </a>
</p>

<p align="center">
  <a href="https://github.com/nowwcastle-sudo/naru/releases/latest"><img src="https://img.shields.io/github/v/release/nowwcastle-sudo/naru?label=release&color=006947" alt="Release v2.1.1"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MITNC--1.0-1d2227.svg" alt="License: MITNC-1.0"></a>
  <a href="https://nowwcastle-sudo.github.io/naru/"><img src="https://img.shields.io/badge/website-live-006947.svg" alt="Website"></a>
  <img src="https://img.shields.io/badge/third--party%20SDKs-0-006947.svg" alt="Zero third-party SDKs">
  <img src="https://img.shields.io/badge/Android-10%2B%20(API%2029--36)-1d2227.svg" alt="Android 10+">
</p>

**Naru** is a lightweight, serverless Android bridge (`~226 KB`, pure Android Java, zero third-party SDKs, zero developer servers) that masks sensitive tokens on-device, encrypts your notifications, optional SMS messages, and optional call/voice recordings with `AES-256-GCM`, and writes them directly to your own **Google Drive (`Naru_Archive/`)**, **Microsoft OneDrive (personal account App Folder)**, or **HTTPS NAS / WebDAV** server so your personal AI assistant can read and organize them safely.

- **Product Overview (Consumer Page)**: [nowwcastle-sudo.github.io/naru](https://nowwcastle-sudo.github.io/naru/)
- **Download**: [GitHub Releases (`v2.1.1`)](https://github.com/nowwcastle-sudo/naru/releases/latest)
- **Privacy & Design**: [PRIVACY.md](PRIVACY.md) · [docs/DESIGN.md](docs/DESIGN.md)

---

## App Screenshots (`v2.1.1`)

| Home & Live Status | Storage, Encryption & Backup | 11-Tag Quick-Fix |
| :---: | :---: | :---: |
| <img src="docs/screenshots/home_dark_en.png" width="240" alt="Naru v2.1.1 home and live sync status screen"> | <img src="docs/screenshots/setup_dark_en.png" width="240" alt="Naru v2.1.1 storage drawers, AES-256-GCM privacy, diagnostics, and backup screen"> | <img src="docs/screenshots/quickfix_dark_en.png" width="240" alt="Naru v2.1.1 unclassified 11-tag quick-fix screen"> |
| E2EE status badge, 3-column queue counters, pause/sync/test event, OneUI battery shortcut | Optional NAS/WebDAV & SAF audio drawers, default `AES-256-GCM` masking, zero-PII export/import | 48h unclassified groups, 3-level scope bar, 11 default tags + custom tag, protected-app `ignore` guard |

*Captured on a factory-clean Android device with zero personal data. UI switches automatically between Korean and English based on device locale.*

---

## Choose Your APK (`v2.1.1`)

| File | Permissions | Exact Size | SHA-256 | Best For |
| :--- | :--- | ---: | :--- | :--- |
| **`naru-core.apk`** | Notifications only (no `RECEIVE_SMS`, no `MANAGE_EXTERNAL_STORAGE`) | `226,154` B | `a4bce900fd61f9f131f3b63dd26f411f66f0177ebcdb770ac9b38ba370e1a8f3` | Google Play policy-compliant standard install |
| **`naru-full.apk`** | Notifications + opt-in `RECEIVE_SMS` (no `MANAGE_EXTERNAL_STORAGE`) | `226,156` B | `aab28220e5739d07288a87977aace3bf67411f91c44186cd6fd84a40ccc3fabc` | Direct sideload users who want raw SMS capture |

- **Requirements**: Android 10+ (`minSdk 29`, `targetSdk 36`).
- **Official Release Signing Certificate (SHA-256)**: `56798d0f4fc8083d8d5e1c12163776dd033984448d9c2d8a53b0c2fdcf217295`
- Verify every downloaded APK against `SHA256SUMS.txt` attached to each [GitHub Release](https://github.com/nowwcastle-sudo/naru/releases/latest).

---

## Core Architecture & Security Spec

This README is the single technical reference for developers and power users (consumer-facing explanation lives on the [website](https://nowwcastle-sudo.github.io/naru/)).

| Layer | Specification |
| :--- | :--- |
| **Runtime & Storage** | Pure Android Java, `MODE_PRIVATE` SQLite WAL queue (`outbox.db`, `db_version: 3`), 2-second urgent OTP/SMS fast lane, dedicated audio upload lane, OS listener auto-rebind & revocation banner |
| **Cloud Sinks (3)** | **Google Drive** (OAuth 2.0 PKCE `S256`, minimal `drive.file` scope → `Naru_Archive/`) · **Microsoft OneDrive** (`/consumers` PKCE, `Files.ReadWrite.AppFolder`, lazy AppFolder init) · **HTTPS NAS / WebDAV** (RFC 4918 Basic/Bearer, temp upload + atomic `MOVE`, HTTP/cross-host redirects blocked) |
| **On-Device Masking (`Masker.java`)** | Redacts `[OTP]`, `[CARD]` (Luhn/formatted), `[ACCOUNT]`, and `[RRN]` while preserving ISO dates (`2027-01-02`) and currency amounts (`18,500원` / `18,500 KRW`). Forced ON in plaintext or optional webhook modes |
| **Encryption (`Crypto.java`)** | `naru1_` 32-byte key (`NARU_KEY`), HMAC subkeys (`K_enc`, `K_mac`), line envelope `{"v":1,"id","ts_ms","nonce","ct"}` with `AES-256-GCM` and AAD `naru:v1:<id>:<ts_ms>`. Audio blobs: `NARUENC1` header + `65,536` B streaming AEAD chunks (`.m4a.naru`) |
| **Quick-Fix Overrides (`PhoneOverridesCodec.java`)** | 11 default tags (`otp`, `payment`, `delivery`, `chat`, `call`, `email`, `schedule`, `social`, `promo`, `system`, `ignore`) + custom regex `^[a-z0-9_-]{1,32}$`; 3 scopes (`sender`, `channel`, `app`); max 500 entries / 64 KB (`rules/phone_overrides.json.naru`); 5-second Undo |
| **Protected SMS/Telecom Guard** | `com.samsung.android.messaging`, `com.google.android.apps.messaging`, `com.android.mms`, `com.android.phone`, `com.android.server.telecom` reject `ignore` overrides across **all 3 scopes** |
| **SAF Recording Backup** | Opt-in via `ACTION_OPEN_DOCUMENT_TREE` (default **OFF**, no `MANAGE_EXTERNAL_STORAGE`), 2-scan size/mtime stability gate (`>= 60s`) |
| **Zero-PII Diagnostics** | Diagnostic JSON copy and settings/rules export/import omit OAuth tokens, `NARU_KEY`, WebDAV credentials, and webhook URLs |

---

## Setup & `tools/naru_read.py` CLI

### 1. App Setup (3 Steps)
1. **Permissions**: Grant Notification Access and Battery Optimization exemption. Enable SMS relay if using `naru-full.apk`.
2. **Connect Storage**: Link **Google Drive** (`drive.file`), personal **OneDrive** (`AppFolder`), or **HTTPS NAS / WebDAV**. Connecting deploys `AGENTS.md`, `tools/naru_read.py`, and non-PII `_meta.json` (`kit_version: 4`).
3. **Key & AI Setup Prompt**: Save your `naru1_…` key in your AI assistant's secret vault as `NARU_KEY`, then copy and paste the **AI Setup Prompt** once (contains no secret key).

### 2. Local Decryption & Management CLI
Requires **Python 3.10+** and `cryptography`.

```bash
export NARU_KEY="naru1_..."

# Check CLI version, key, cloud kit, 5-line sample decrypt, and rule status
python3 tools/naru_read.py --version
python3 tools/naru_read.py doctor --root ./Naru_Archive --agent

# Timezone-independent (--tz) query with resilient skip on corrupt lines
python3 tools/naru_read.py query --root ./Naru_Archive --since 2027-01-01 --tz UTC --tag payment --json

# Fail closed immediately on any corrupt line or key mismatch
python3 tools/naru_read.py query --root ./Naru_Archive --since 2027-01-01 --strict

# Cluster unclassified items to generate rules in one pass
python3 tools/naru_read.py cluster --root ./Naru_Archive --tag unclassified --agent

# Decrypt a 64 KB-chunked encrypted recording
python3 tools/naru_read.py decrypt-audio --input ./Naru_Archive/2027-01/recordings/call.m4a.naru --output ./call.m4a
```

### Archive Layout (`kit_version: 4`)

```text
Naru_Archive/
├── AGENTS.md                        # Agent protocol & safety invariants
├── _meta.json                       # Non-PII connector/kit metadata (kit_version: 4)
├── tools/naru_read.py               # Resilient decryption, clustering & rule CLI
├── rules/
│   ├── ai_rules.json.naru           # Encrypted AI classification rules
│   └── phone_overrides.json.naru    # Encrypted quick-fix rules synced back to phone
└── YYYY-MM/
    ├── events/YYYY-MM-DD.jsonl      # Daily AES-256-GCM envelope-encrypted logs
    └── recordings/                  # Optional 64 KB NARUENC1 .m4a.naru backups
```

---

## Build from Source & Documentation

- **Prerequisites**: JDK 17/21, Android Build-Tools `36.x`, Platform `android-36`, Python 3.10+.
- **Build**: `build.bat all` (isolated `core` / `full` variants).
- **Tests**: `python -m unittest discover -s tests -p "test_*.py"` (includes `RepoHygieneTests`).
- **Docs**: [PRIVACY.md](PRIVACY.md) · [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) · [docs/DESIGN.md](docs/DESIGN.md) · [docs/HARDENING_AUDIT.md](docs/HARDENING_AUDIT.md)

## License

Licensed under the **MIT + NO CLAUDE License (`MITNC-1.0`, `LicenseRef-MITNC-1.0`)**.

- Free to use, copy, modify, merge, publish, distribute, sublicense, and sell for everyone **except** Excluded Parties defined in Section 2 of [`LICENSE`](LICENSE) (Anthropic, PBC, its affiliates, crawlers, training pipelines, and Claude services).
- Source-available license with entity exclusion — **not** an OSI-approved Open Source license. See [`LICENSE`](LICENSE) for full terms.
