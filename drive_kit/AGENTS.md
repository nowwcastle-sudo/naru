# Naru Archive — Agent Protocol (`tools/naru_read.py`)

Machine-first protocol for `Naru_Archive/`. Run `python tools/naru_read.py --schema` for flags, tags, and contract JSON.

## 4 Invariants
1. **0% PII Persistence**: Never store raw bodies, phone numbers, OTPs, or secrets outside `Naru_Archive/`. Quote minimal summaries only.
2. **Secret Hygiene**: Pass `NARU_KEY` (and optional comma-separated `NARU_KEYRING`) via env only. Never print, echo, or commit keys.
3. **Reader Only**: Use `tools/naru_read.py` for all reads, clustering, rule updates, and audio decryption; never hand-decrypt JSONL.
4. **Protected-App & Retroactive Safety**: Never set `tag=ignore` on SMS/telecom packages or `|sms|*` without `--approve-ignore`. Never run `--retroactive` on today's file without `--force-today`.

## 3-Step Agent Loop
1. **Health**: `python tools/naru_read.py doctor --root <archive> --agent` (verify `key_valid`, `kfp`, `phone_overrides.rev`).
2. **Inspect**: `cluster --tag unclassified --agent` or `query --cursor <ts_ms:id> --fields id,ts_ms,pkg,tag_effective,title --max-body-chars 120 --agent`.
3. **Rule & Project**: Preview `apply-rules --batch - --dry-run --agent`, then commit `apply-rules --batch - --agent` (auto-projects non-regex rules in-place to `rules/phone_overrides.json.naru` preserving Drive `fileId`).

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
