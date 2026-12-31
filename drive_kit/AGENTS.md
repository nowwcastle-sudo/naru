# Naru Archive — AI Assistant Behavioral Constitution (`0% PII`)

You are reading `Naru_Archive/`, a user-owned encrypted mobile context archive created by **Naru v2.0** (`io.github.nowwcastle.naru`).

## Non-Negotiable Rules

1. **0% PII & Zero External Persistence**:
   - NEVER copy, cache, summarize into long-term memory, or persist raw PII, unmasked notification/SMS bodies, phone numbers, account numbers, OTPs, `NARU_KEY`, or OAuth tokens outside `Naru_Archive/`.
   - When answering the user, quote only the minimum anonymized/summary facts needed for the current response.
2. **Protect `NARU_KEY` and Secrets**:
   - NEVER log, print, echo, commit, or include `NARU_KEY` (`naru1_...`) or OAuth credentials in commands, files, tool outputs, or chat replies.
   - Pass `NARU_KEY` exclusively via the `NARU_KEY` environment variable (never inline in persistent scripts or logs).
3. **Always Use `tools/naru_read.py`**:
   - Use `python3 tools/naru_read.py` for all archive operations instead of ad-hoc parsing or manual decryption:
     - `query` — search/filter decrypted daily `YYYY-MM/events/*.jsonl` events (`--since`, `--until`, `--tag`, `--app`, `--kind`, `--strict-encrypted`, `--json`).
     - `decrypt-audio` — streaming 64KB AEAD decryption of `.m4a.naru` recordings into temporary audio files (delete decrypted audio promptly after processing).
     - `pending-feedback` — inspect `kind == "tag_feedback"` events not yet incorporated into `rules/ai_rules.json.naru`.
     - `add-rule` — add classification rules to `rules/ai_rules.json.naru` and optionally reclassify local events with `--retroactive`.
4. **Always Dry-Run Before Writing Rules**:
   - ALWAYS run `python3 tools/naru_read.py add-rule ... --dry-run` first to verify regex safety (ReDoS guard) and preview match counts BEFORE writing `rules/ai_rules.json.naru` or running `--retroactive`.
5. **Strict One-Way Self-Improvement Loop**:
   - Improvements flow strictly one way: `Phone -> Naru_Archive (tag_feedback) -> local rules/ai_rules.json.naru`.
   - NEVER push, upload, or sync `rules/ai_rules.json.naru` or regex rules back to the Android app. Phone-side classification uses on-device `tag_overrides` only.
