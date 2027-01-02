# Naru Repository Governance & Engineering Protocol

Repository-level engineering, safety, and verification contract for contributors and AI agents working on Naru (`io.github.nowwcastle.naru`).

## 1. 100% Global Universality
- Every default tag, classification heuristic, protected-package list, fixture, and doc MUST work for any Android user worldwide.
- Zero personal tags, personal app lists, private routines, hostnames, local paths, or PII may enter source, tests, fixtures, or docs.

## 2. Four Mandatory Evidence Labels (Zero Speculation)
Every core technical claim, metric, API behavior, or constraint in investigation and design docs MUST carry one label:
- `[공식문서]` — Official vendor or standards docs (Android Developers, Google API/Play Policy, Microsoft Graph, RFC 4918 / RFC 8252).
- `[코드·실측]` — Direct inspection of repository code, tests, `tools/verify_loop.py`, or measured device/archive outputs.
- `[커뮤니티·정량근거]` — Open-source comparisons, DontKillMyApp telemetry, public issue trackers, or anonymized corpus statistics.
- `[미확인·추정]` — Unverified runtime/OEM behavior or hypotheses pending real-device probe verification.

## 3. Plain Everyday Korean for User-Facing Reports
- User-facing design proposals, approval reports, and briefings MUST be written in clear everyday Korean.
- Do NOT expose raw Java/Python symbol names, internal file paths, script filenames, or developer jargon in user-facing reports; explain user impact, trade-offs, and choices plainly.

## 4. Zero Secrets & PII Hygiene
- Never log, print, echo, or commit `NARU_KEY`, `NARU_KEYRING`, OAuth tokens/client secrets, Google/Microsoft Client IDs, WebDAV URLs/credentials, release keystores, or raw notification/SMS PII.
- Only the public Known-Answer Test key (`KAT_KEY`) may appear in tests; all changes MUST pass `tests/test_repo_hygiene.py`.

## 5. 4-Way Single Source of Truth (SSOT)
Any change to default tags, tag regex, protected ignore packages, crypto framing (`naru1_`, `NARUENC1`, `65536`, `naru:v1:`), DB/kit versions (`DB_VERSION`, `KIT_VERSION`), or `phone_overrides` schema MUST be synchronized atomically across all four layers:
1. **Android Java**: `src/io/github/nowwcastle/naru/EventRules.java`, `Crypto.java`, `OutboxStore.java`, `GoogleDriveSink.java`
2. **AI Reader SDK**: `drive_kit/tools/naru_read.py` (including `_build_schema_registry()` / `--schema`)
3. **Contract JSON**: `contracts/naru_contract.json`
4. **Protocol Docs**: `AGENTS.md` (repo root) and `drive_kit/AGENTS.md` (archived/APK agent protocol, strictly LF `\n`)

### Universal Default Tags vs Custom Tags
- **Universal Default Tags** (15 built-in global categories in `EventRules.DEFAULT_TAGS` / `contracts/naru_contract.json` / `--schema` `tags`: `otp`, `payment`, `delivery`, `chat`, `call`, `email`, `schedule`, `work`, `social`, `media`, `news`, `health`, `promo`, `system`, `ignore`): Built-in categories aligned to Android `Notification.CATEGORY_*` and universal multi-signal patterns, kept compact for mobile quick-fix UI and webhook filtering.
- **Custom Tags** (`^[a-z0-9_-]{1,32}$`): User-defined or AI-generated tags (e.g., `family`, `pets`, `finance`) stored via `ai_rules.json.naru` / `phone_overrides.json.naru` without altering universal defaults. Discover active tags dynamically via `python tools/naru_read.py --schema --root <archive>` (`builtin_tags`, `custom_tags`, `tags`; unmatched custom device tags emit `tag_source: "device_override"`).
- **Archive Contract**: All 3 cloud sinks (`Naru_Archive/` on Google Drive & HTTPS WebDAV, App Folder on OneDrive) mirror the same relative subtree (`AGENTS.md`, `tools/naru_read.py`, `_meta.json`, `rules/`, `YYYY-MM/events/`, `YYYY-MM/recordings/`). Use `--version`, `--tz <IANA|±HH:MM>`, and `--strict` on `naru_read.py`.

## 6. Build, Line Budgets & Closed-Loop Verification
- **Pure Android Java**: Compile with `-source 8 -target 8`, package via `d8 --min-api 29`, `0` external JARs, and only Android API 29+ safe stdlib APIs (no unguarded Java 9+ / API 30+ calls).
- **Line Budgets (`spec_manifest.json`)**:
  - Respect hard line ceilings (`MainActivity.java <= 750`, `OutboxStore.java <= 1250`, `drive_kit/tools/naru_read.py <= 1650`, `tools/verify_loop.py <= 250`).
  - **Critical Warning**: `drive_kit/tools/naru_read.py` is distributed as a single self-contained script inside APKs and cloud archives. Splitting APK-bundled reader modules requires coordinated updates to `build.bat`, all cloud sinks (`GoogleDriveSink.java`, `OneDriveSink.java`, `WebDavSink.java`), and `tools/verify_loop.py`.
- **Closed-Loop Runner**:
  - Dev checks: `python tools/verify_loop.py` (`skipped=0` enforced across all Java and Python suites).
  - Build/release gate: `python tools/verify_loop.py --strict --with-apks --mutate` (verifies LF line endings under `drive_kit/`, forward-slash ZIP asset parity, APK freshness, and `INV-MUTATION-CRYPTO-AAD`).
- **Verify Before Done**: Read full diffs against contract/spec, run isolated + edge-case checks, and never mask failures by altering assertions without explicit consensus.
- **Blocked Skills / Tools (R4)**: Never fabricate or silently skip unavailable skills, plugins, or devices; report every blocker with `Step`, `Skill / Plugin / Tool`, `Concrete Reason Blocked`, and `Waiting Point / Required Action`.
- **Release Gate**: Never push to a remote repository or publish a public release without explicit final user confirmation after all checks pass.
