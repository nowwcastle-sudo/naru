# Naru (나루)

English | [한국어](README.ko.md)

<p align="center">
  <a href="https://nowwcastle-sudo.github.io/naru/">
    <img src="docs/og-card.png" alt="Naru v2.3.0: On-device encrypted Android bridge for notifications, optional SMS, and recordings" width="100%">
  </a>
</p>

<p align="center">
  <a href="https://github.com/nowwcastle-sudo/naru/releases/latest"><img src="https://img.shields.io/github/v/release/nowwcastle-sudo/naru?label=release&color=006947" alt="Release v2.3.0"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MITNC--1.0-1d2227.svg" alt="License: MITNC-1.0"></a>
  <a href="https://nowwcastle-sudo.github.io/naru/"><img src="https://img.shields.io/badge/website-live-006947.svg" alt="Website"></a>
  <img src="https://img.shields.io/badge/third--party%20SDKs-0-006947.svg" alt="Zero third-party SDKs">
  <img src="https://img.shields.io/badge/Android-10%2B%20(API%2029--36)-1d2227.svg" alt="Android 10+">
</p>

**Naru** is a lightweight, serverless Android bridge (`~337 KB`, pure Android Java, zero third-party SDKs, zero developer servers) that masks sensitive tokens on-device, encrypts your notifications, optional SMS messages, and optional call/voice recordings with `AES-256-GCM`, and writes them directly to your own **Google Drive (`Naru_Archive/`)**, **Microsoft OneDrive (personal account App Folder)**, or **HTTPS NAS / WebDAV** server so your personal AI assistant can read and organize them safely.

- **Product Overview (Consumer Page)**: [nowwcastle-sudo.github.io/naru](https://nowwcastle-sudo.github.io/naru/)
- **Download**: [GitHub Releases (`v2.3.0`)](https://github.com/nowwcastle-sudo/naru/releases/latest)
- **Privacy & Design**: [PRIVACY.md](PRIVACY.md) · [docs/DESIGN.md](docs/DESIGN.md)

---

## What's New in `v2.3.0`

- **Autonomous On-Device Cloud Re-Encryption (Zero LLM / Zero PC)**: Rotate `NARU_KEY` in 1 tap and Naru re-encrypts your local SQLite queue, caches, and every active cloud sink (Google Drive, OneDrive, HTTPS NAS/WebDAV) including 64 KB-chunked recordings (zero plaintext on disk), uploads fresh objects, permanently deletes old-key files, verifies with the new key only, and auto-purges retired keys. Remote rule pulls trust **only** the current active key.
- **Multi-Field Log-Odds Classifier (`1,436` EN/KR Apps + 5 OS Runtime Signals + Browser Web-Push)**: Replaces waterfall if/else matching with a calibrated additive log-odds scorer + margin abstention gate covering `15` universal default tags (`work`, `media`, `news`, `health` added), Play Store app categories, human-readable channel names, OS conversation shortcuts, action button hints, Browser Web-Push origin domains, and intra-app multi-intent splitting (`400/400` exact on the expanded adversarial corpus, `~44 µs`/event).
- **3-Step Guided First-Run Setup Wizard**: Auto-launches on fresh installs to walk through permissions, cloud storage, and AI pairing, with an auto-expanding Android 13-16 Restricted Settings helper when notification access is blocked after sideloading.
- **Equal 1-Tap Cloud Storage**: Google Drive PKCE, Microsoft OneDrive PKCE with built-in App ID (advanced overrides collapsed), and HTTPS NAS / WebDAV with Synology, Nextcloud, and ownCloud presets plus smart URL paste.
- **Spotlight AI Assistant Pairing & Auto-Slimming Console**: Dedicated pairing card with a welcome encrypted test ping and a real `3/3` readiness strip that automatically slims down once setup is complete.
- **Everyday Sync Controls**: Timed auto-resume snooze (`1h`), notification quick actions (`Sync Now` / `Triage`), clickable unclassified telemetry tile, and zero-nag listener revocation alerts.
- **Batch Quick-Fix & Safer Reader**: Multi-select batch triage, top-app filter chips, `5s` batch Undo, on-device AI rule override, zero-PII reader cache fast path, and live SMS timestamp guard.

---

## App Screenshots

| Home & Live Status | Storage, Encryption & Backup | 15-Tag Quick-Fix |
| :---: | :---: | :---: |
| <img src="docs/screenshots/home_dark_en.png" width="240" alt="Naru home and live sync status screen"> | <img src="docs/screenshots/setup_dark_en.png" width="240" alt="Naru storage drawers, AES-256-GCM privacy, diagnostics, and backup screen"> | <img src="docs/screenshots/quickfix_dark_en.png" width="240" alt="Naru unclassified quick-fix screen"> |
| E2EE status badge, 3-column queue counters, pause/sync/test event, OneUI battery shortcut | Optional NAS/WebDAV & SAF audio drawers, default `AES-256-GCM` masking, zero-PII export/import | 48h unclassified groups, 3-level scope bar, 15 default tags + custom tag, protected-app `ignore` guard |

*Captured on a factory-clean Android device with zero personal data (`v2.1.1` baseline captures). UI switches automatically between Korean and English based on device locale.*

---

## Choose Your APK (`v2.3.0`)

| File | Permissions | Approx. Size | SHA-256 | Best For |
| :--- | :--- | ---: | :--- | :--- |
| **`naru-core.apk`** | Notifications only (no `RECEIVE_SMS`, no `MANAGE_EXTERNAL_STORAGE`) | `344,940 B` (`~337 KB`) | `fb2c794447b1b21b815f5469d866cc20061451d2ee7cfc7a0d2f294a420b3e14` | Google Play policy-compliant standard install |
| **`naru-full.apk`** | Notifications + opt-in `RECEIVE_SMS` (no `MANAGE_EXTERNAL_STORAGE`) | `344,938 B` (`~337 KB`) | `fa9915de4c4613a200ebccd0ed0abbcda23b1eb96e05f1edcaaa9231f42167df` | Direct sideload users who want raw SMS capture |

- **Requirements**: Android 10+ (`minSdk 29`, `targetSdk 36`).
- **Official Release Signing Certificate (SHA-256)**: `56798d0f4fc8083d8d5e1c12163776dd033984448d9c2d8a53b0c2fdcf217295`
- Verify every downloaded APK's exact byte size and digest against `SHA256SUMS.txt` attached to each [GitHub Release](https://github.com/nowwcastle-sudo/naru/releases/latest).

---

## Core Architecture & Security Spec

This README is the single technical reference for developers and power users (consumer-facing explanation lives on the [website](https://nowwcastle-sudo.github.io/naru/)).

| Layer | Specification |
| :--- | :--- |
| **Runtime & Storage** | Pure Android Java, `MODE_PRIVATE` SQLite WAL queue (`outbox.db`, `db_version: 3`), 2-second urgent OTP/SMS fast lane, live SMS timestamp guard, dedicated audio upload lane, `1h` auto-resume snooze, notification quick actions (`Sync Now` / `Triage`), OS listener auto-rebind & zero-nag revocation alert |
| **Cloud Sinks (3)** | **Google Drive** (OAuth 2.0 PKCE `S256`, minimal `drive.file` scope → `Naru_Archive/`) · **Microsoft OneDrive** (`/consumers` PKCE, built-in App ID, `Files.ReadWrite.AppFolder`, lazy AppFolder init) · **HTTPS NAS / WebDAV** (RFC 4918 Basic/Bearer, Synology/Nextcloud/ownCloud presets, smart URL paste, temp upload + atomic `MOVE`, HTTP/cross-host redirects blocked) |
| **On-Device Masking (`Masker.java`)** | Redacts `[OTP]`, `[CARD]` (Luhn/formatted), `[ACCOUNT]`, and `[RRN]` while preserving ISO dates (`2027-01-02`) and currency amounts (`18,500원` / `18,500 KRW`). Forced ON in plaintext or optional webhook modes |
| **Encryption (`Crypto.java`)** | `naru1_` 32-byte key (`NARU_KEY`), HMAC subkeys (`K_enc`, `K_mac`), line envelope `{"v":1,"id","ts_ms","nonce","ct"}` with `AES-256-GCM` and AAD `naru:v1:<id>:<ts_ms>`. Audio blobs: `NARUENC1` header + `65,536` B streaming AEAD chunks (`.m4a.naru`) |
| **Quick-Fix & Batch Triage (`QuickFixBatchBar.java`, `PhoneOverridesCodec.java`)** | 15 default tags (`otp`, `payment`, `delivery`, `chat`, `call`, `email`, `schedule`, `work`, `social`, `media`, `news`, `health`, `promo`, `system`, `ignore`) + custom regex `^[a-z0-9_-]{1,32}$`; 3 scopes (`sender`, `channel`, `app`); multi-select batch triage, top-app filter chips, on-device AI rule override, max 500 entries / 64 KB (`rules/phone_overrides.json.naru`), 5-second batch Undo |
| **Protected SMS/Telecom Guard** | `com.samsung.android.messaging`, `com.google.android.apps.messaging`, `com.android.mms`, `com.android.phone`, `com.android.server.telecom` reject `ignore` overrides across **all 3 scopes** |
| **SAF Recording Backup** | Opt-in via `ACTION_OPEN_DOCUMENT_TREE` (default **OFF**, no `MANAGE_EXTERNAL_STORAGE`), 2-scan size/mtime stability gate (`>= 60s`) |
| **Zero-PII Diagnostics** | Diagnostic JSON copy and settings/rules export/import omit OAuth tokens, `NARU_KEY`, WebDAV credentials, and webhook URLs |

---

## Setup & `tools/naru_read.py` CLI

### 1. Guided Setup Wizard (3 Steps)
1. **Permissions**: Grant Notification Access (with an auto-expanding Android 13-16 Restricted Settings helper if sideloaded) and Battery Optimization exemption. Enable SMS relay if using `naru-full.apk`.
2. **Connect Storage**: Link **Google Drive** (`drive.file`), personal **OneDrive** (built-in App ID, `AppFolder`), or **HTTPS NAS / WebDAV** (Synology/Nextcloud/ownCloud presets + smart URL paste). Connecting deploys `AGENTS.md`, `tools/naru_read.py`, and non-PII `_meta.json` (`kit_version: 6`).
3. **Key, AI Pairing & Welcome Ping**: Save your `naru1_…` key in your AI assistant's secret vault as `NARU_KEY`, paste the **AI Setup Prompt** once (contains no secret key), and send the welcome encrypted test ping to complete your `3/3` readiness strip.

### 2. Local Decryption & Management CLI
Requires **Python 3.10+** and `cryptography`. Uses a disposable zero-PII local metadata cache for faster repeat queries (disable with `--no-cache`).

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

# Offline archive re-encryption after rotating NARU_KEY (dry-run preview supported)
python3 tools/naru_read.py rekey --root ./Naru_Archive --replace-files --agent

# Decrypt a 64 KB-chunked encrypted recording
python3 tools/naru_read.py decrypt-audio --input ./Naru_Archive/2027-01/recordings/call.m4a.naru --output ./call.m4a
```

### Archive Layout (`kit_version: 6`)

```text
Naru_Archive/
├── AGENTS.md                        # Agent protocol & safety invariants
├── _meta.json                       # Non-PII connector/kit metadata (kit_version: 6)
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
