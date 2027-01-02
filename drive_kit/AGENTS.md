# Naru Archive — Agent Protocol (`tools/naru_read.py`)

Machine-first protocol for Naru archives (`Naru_Archive/` on Google Drive & HTTPS WebDAV, App Folder on OneDrive).
Run `python tools/naru_read.py --schema` for live supported commands, flags (`--tz`, `--strict`, `--version`, `rekey`), universal default tags (15), and contract rules. Each archive root carries a non-PII `_meta.json` (`format_version`, `kit_version`, `connector`, `kfp`, `updated_ms`).

## 4 Invariants
1. **0% PII Persistence**: Never store raw bodies, phone numbers, OTPs, or secrets outside the encrypted archive. Quote minimal summaries only.
2. **Secret Hygiene**: Pass `NARU_KEY` (and optional comma-separated `NARU_KEYRING`) via env only. Never print, echo, or commit keys.
3. **Reader Only**: Use `tools/naru_read.py` for all reads, clustering, rule updates, and audio decryption (including `NARU_KEYRING` fallback for rotated keys); never hand-decrypt JSONL.
4. **Protected-App & Retroactive Safety**: Never set `tag=ignore` on SMS/telecom packages or `|sms|*` without `--approve-ignore`. Never run `--retroactive` on today's file without `--force-today`.

## Tag Boundary & Zero-Assumption Rule
- **Universal Default Tags (15) vs Custom Tags**: Built-in global defaults are `otp`, `payment`, `delivery`, `chat`, `call`, `email`, `schedule`, `work`, `social`, `media`, `news`, `health`, `promo`, `system`, `ignore` (read live from `--schema` `builtin_tags`; pass `--root <archive>` to include discovered `custom_tags` in `tags`). Custom tags (e.g., `family`, `pets`, `finance`) MUST match `tag_regex` (`^[a-z0-9_-]{1,32}$`) and live only in user/AI rules (reported as `tag_source: "device_override"` when coming from device overrides without a matching AI rule).
- **Key Rotation & Re-encryption**: Remote phone rules trust ONLY the current active `NARU_KEY`. Use the app's built-in automatic cloud re-encryption (or `python tools/naru_read.py rekey --root <archive> --replace-files --agent` for offline local backups) to re-encrypt past logs/recordings/rules and purge retired keys.
- **Resilience & Timezone**: Reads skip isolated corrupt/rotated lines when a key is present and report `stats.skipped_lines`/`stats.failed_files` (fail-closed if 0 lines succeed, `--strict`, or `--retroactive`). Pass `--tz <IANA|±HH:MM>` for timezone-independent date bounds.
- **Global / Zero-PII Rule Generation**: Derive rules strictly from observed archive patterns (`cluster --agent` / `pending-feedback`); never assume personal apps, local paths, or private routines.

## 3-Step Agent Loop
1. **Health**: `python tools/naru_read.py doctor --root <archive> --agent` (verify `key_valid`, `kfp`, `sample_decrypt.status`, `meta`, `phone_overrides.rev`).
2. **Inspect**: `cluster --tag unclassified --agent` or `query --cursor <ts_ms:id> --fields id,ts_ms,pkg,tag_effective,title --max-body-chars 120 --agent`.
3. **Rule & Project**: Preview `apply-rules --batch - --dry-run --agent`, then commit `apply-rules --batch - --agent` (projects non-regex rules in-place to `rules/phone_overrides.json.naru`, preserving Drive `fileId`).

## Error Recovery Table
| Code | Exit | Action |
|---|---|---|
| `KEY_ERROR` | 1 | Set valid `NARU_KEY` (or rotated `NARU_KEYRING`), verify `doctor --agent`. |
| `CRYPTO_ERROR` | 1 | Check archive integrity and key fingerprint (`kfp`) via `doctor --agent`. |
| `VALIDATION_ERROR` | 2 | Fix tag (`^[a-z0-9_-]{1,32}$`), cursor (`ts_ms:id`), ReDoS pattern, or protected-app flag per `--schema`. |
| `NARU_ERROR` | 1 | Inspect archive paths and state via `doctor --agent`. |

## Specificity Precedence (Highest -> Lowest)
`user_pin > exact (pkg|ch|sender) > channel_any_sender (pkg|ch|*) > pkg_any (pkg|*|*) > contains > regex > tag_device`

Notes: Omit `--agent` for legacy flat NDJSON output (`query --json`, `pending-feedback --json`). Use `list-rules` / `delete-rule --id <12hex>` to manage rules. Prefer `--contains` (O(n) substring) over regex.
