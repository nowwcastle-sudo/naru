# ADR 0001: Unified SQLite WAL Outbox (`outbox.db`) with Per-Sink Cursors

- **Status**: Accepted
- **Date**: 2026-12-30

## Context

Naru v1 maintained two separate SQLite databases (`queue.db` in `EventStore.java` and `drive.db` in `DriveStore.java`) with incompatible acknowledgement models:
1. `EventStore` deleted rows immediately after a single gateway HTTP `200` acknowledgement (`remove()`).
2. `DriveStore` tracked `event_outbox`, `hour_files` (up to 744 files/month), and `uploads` independently.

In Naru v2.0, captured events must be delivered independently to multiple sinks (`GoogleDriveSink` as primary archive, optional `WebhookSink`, and future v1.1/v1.2 cloud sinks), while also supporting Tab 2's 48h unclassified quick-fix workflow (`unclassified_groups` + `tag_overrides`) without duplicating writes or dropping events for slower sinks.

## Decision

Consolidate all persistent device state into a single SQLite Write-Ahead Logging (`WAL`) database, `outbox.db`, managed by `OutboxStore.java`:

1. **`events(seq PK, id UNIQUE, day_key, ts_ms, kind, pkg, tag, payload_json, drive_line)`**: Single append-only capture log with a 512-entry in-memory LRU deduplication cache before SQLite insertion. When `encryptText` is enabled, both `drive_line` and `payload_json` are AES-256-GCM encrypted at rest (decrypted in memory by `WebhookSink` only when dispatching).
2. **`sink_cursors(sink_id PK, last_seq, updated_ms)`**: Independent monotonic delivery cursor per sink (`"gdrive"`, `"webhook"`, etc.). Enabling a sink from OFF -> ON initializes its cursor to `COALESCE(MAX(seq), 0)` to avoid replaying historical backlogs.
3. **`day_files(day_key PK, file_id, created, cached_jsonl, synced_seq)`**: Tracks daily JSONL shards (`YYYY-MM-DD.jsonl`, max 31 files/month) instead of hourly shards; `cached_jsonl` is kept empty in SQLite and stored on disk at `files/day_cache/<dayKey>.jsonl` to avoid Android `CursorWindow` 2 MB row limits.
4. **`audio_uploads(...)`**: Tracks SAF audio recording state, per-upload encrypted staging path (`staging_path`), `enc_size`, and `308` resumable `session_uri`.
5. **`unclassified_groups(...)`** & **`tag_overrides(...)`**: Stores rolling 48h / max-50 unclassified `(pkg, channel_id, sender)` clusters and mirrors `tag_overrides` in a `ConcurrentHashMap` for `O(1)` lookup on the notification thread (dropping `"ignore"` matches before SQLite insert).
6. **Cursor-Independent `purge(currentDayKey, activeSinkIds)`**: Deletes `events` only where `seq <= MIN(last_seq)` across active sinks and `day_key <> currentDayKey`.

## Consequences

- **Positive**: Halves SQLite transaction overhead on incoming notifications; guarantees zero cross-sink data loss when one sink is offline or rate-limited; cuts Drive metadata churn by 24x (31 vs 744 files/month).
- **Negative / Tradeoff**: One temporarily disabled or stalling active sink holds back `MIN(last_seq)` pruning until it catches up or is disabled (excluded from `activeSinkIds`).
