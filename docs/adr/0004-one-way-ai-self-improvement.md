# ADR 0004: One-Way AI Self-Improvement Loop (`tag_feedback` -> `naru_read.py`)

- **Status**: Accepted
- **Date**: 2026-12-30

## Context

Automatic classification of notifications across thousands of third-party Android apps inevitably leaves long-tail messages as `"unclassified"`. Allowing an external AI assistant to push regex rules back to the Android phone would introduce two severe risks:
1. **ReDoS / Performance Degradation on Device**: Untrusted or catastrophic-backtracking regexes running inside `NotiService` could freeze notification processing or drain battery.
2. **Bidirectional Sync Complexity & Conflicts**: Pulling mutable rule files from Google Drive introduces race conditions, schema drift, and extra network round-trips.

## Decision

Enforce a strict **one-way self-improvement loop**:

1. **Phone Side (`Tab 2: 미분류 빠른 교정`)**:
   - Group recent (48h, rolling max 50) unclassified events by `(pkg, channel_id, sender)`.
   - Tapping a tag (`otp`, `payment`, `delivery`, `chat`, `promo`, `system`, `ignore`, or custom) updates on-device `tag_overrides` immediately (`O(1)` `ConcurrentHashMap`, supporting exact sender or `pkg|channel|*` wildcard) and enqueues an encrypted `kind: "tag_feedback"` event into `outbox.db`.
   - The Android app **never** downloads or evaluates `rules/ai_rules.json.naru` or external regexes.
2. **AI / Desktop Side (`drive_kit/tools/naru_read.py` & `AGENTS.md`)**:
   - `pending-feedback` surfaces `tag_feedback` events not yet recorded in `rules/ai_rules.json.naru` `applied_feedback_ids`.
   - `add-rule` validates every `--pattern` through a multi-stage ReDoS guard (256-char limit, static rejection of nested quantifiers and overlapping quantified alternations, plus timed adversarial probes) and supports mandatory `--dry-run` previews before persisting encrypted `rules/ai_rules.json.naru`.
   - `--retroactive` stages all modified `YYYY-MM/events/*.jsonl` files in memory before atomically committing, leaving `tag_feedback` and `audio_meta` records untouched and preserving original `id` and `ts_ms` (re-encrypting modified encrypted lines with fresh 12-byte nonces).

## Consequences

- **Positive**: Zero possibility of remote ReDoS or sync corruption on the phone; clean `O(1)` on-device classification; full auditability and dry-run safety on the AI reader side.
- **Negative / Tradeoff**: Complex content-regex rules created in `ai_rules.json.naru` apply during `naru_read.py` queries and `--retroactive` archive passes rather than inside the phone's `NotiService` (`NotiService` classifies by exact `(pkg, channel_id, sender)` overrides).
