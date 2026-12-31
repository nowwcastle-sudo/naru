# Naru v2.0 Architecture

Naru v2.0 (`io.github.nowwcastle.naru`) is a pure-Android-Java mobile context bridge and encrypted archive pipeline designed around four non-negotiable axes:

1. **Operational Stability**: Durable single-DB WAL outbox, cursor-isolated sinks, `308` resumable chunked uploads backed by verified staging files, and Play-compliant SAF folder access.
2. **Speed**: Dependency-free `javac`/`d8`/`aapt2` build, `O(1)` in-memory tag override map, 512-entry LRU deduplication before SQLite writes, and minimal runtime reflection.
3. **Structural Simplicity**: Dual manifests (`core`/`full`) over one source tree, pure-Java core boundary decoupled from Android framework APIs, 2-tab programmatic UI, and one-way AI rule refinement.
4. **Structural Efficiency**: Daily JSONL shards (max 31 files/month), 64KB streaming AEAD encryption (`.m4a.naru`) with constant memory footprint, and cursor-gated pruning of delivered records.

---

## 1. Module Boundaries & Dual Build Variants

```text
src/io/github/nowwcastle/naru/
├── Pure-Java Core (compiles & tests on OpenJDK without android.jar or org.json)
│   ├── MiniJson.java        # Minimal RFC-8259 parser/serializer
│   ├── Crypto.java          # naru1_ key, HMAC subkeys, AES-256-GCM line & 64KB stream
│   ├── Masker.java          # OTP, card (Luhn), Korean RRN, bank account redaction
│   ├── EventRules.java      # Debounce, backoff, groupKey, ISO-8601, tag resolution
│   ├── DriveRules.java      # Daily pathing, Content-Range, oneLine escaping, MIME
│   ├── DriveException.java  # HTTP/local failure carrier with Retry-After ms
│   ├── DriveClient.java     # Pure HttpURLConnection Google Drive v3 REST + resumable client
│   ├── OAuthPkce.java       # S256 PKCE URL builder, redirect validator, secret-less token exchange
│   └── WebhookClient.java   # Standard/Discord/Slack formatter, 2000-char split, 429 parser
├── Android Runtime (API 29-36)
│   ├── Config.java          # MODE_PRIVATE prefs, variant check, lazy NARU_KEY init, SAF URI swap
│   ├── OutboxStore.java     # Single SQLite WAL outbox.db + O(1) overrides + encrypted payload_json
│   ├── StorageSink.java     # Sink abstraction (v2.0 Drive & Webhook; v1.1/v1.2 ready)
│   ├── GoogleDriveSink.java # drive.file Naru_Archive root, kit deploy, daily JSONL, 308 audio
│   ├── WebhookSink.java     # Opt-in masked digest poster with per-sub-batch cursor & 429 retry
│   ├── SinkDispatcher.java  # Independent executors, WakeLocks, AlarmManager wakeups
│   ├── NotiService.java     # NotificationListenerService + summary dedup + pre-upload drop
│   ├── SmsReceiver.java     # Multipart SMS receiver (declared ONLY in full manifest)
│   ├── SafAudioCollector.java # ACTION_OPEN_DOCUMENT_TREE collector (>=60s stable, >= since_ms)
│   ├── BridgeService.java   # Foreground service (specialUse guarded on API 34+)
│   ├── AlarmReceiver.java   # Boot / package-replace / scheduled retry wakeup
│   ├── OAuthCoordinator.java # Process-scoped loopback socket receiver & best-effort revoke
│   ├── UiKit.java           # Shared UI primitives, WindowInsets, 60s clipboard auto-clear
│   ├── SettingsTab.java     # Tab 1: onboarding, OAuth controls, drafts, SAF, security, webhook
│   ├── QuickFixTab.java     # Tab 2: unclassified 2-tier quick-fix cards & 7-tag chips
│   └── MainActivity.java    # 2-tab host shell (configChanges, recents screenshot disabled API 33+)
```

### Dual Variant Isolation
- `manifest/AndroidManifest.core.xml` omits `RECEIVE_SMS` and `.SmsReceiver` for Google Play compliance.
- `manifest/AndroidManifest.full.xml` adds `RECEIVE_SMS` and `.SmsReceiver` for direct APK users.
- Neither manifest declares `MANAGE_EXTERNAL_STORAGE`.
- `build.bat` builds each variant in isolated directories (`build/core/` vs `build/full/`), generating `BuildConfig.java` (`IS_FULL`, `VARIANT`, `DEFAULT_OAUTH_CLIENT_ID`) inside `build/<variant>/gen/` so `src/` stays clean and variant-agnostic.
- At runtime, `Config.isFullVariant(Context)` requires both `BuildConfig.IS_FULL` and `Manifest.permission.RECEIVE_SMS` in `PackageInfo.requestedPermissions`.

---

## 2. End-to-End Event & Audio Pipeline

```text
  [NotiService] ──┐
  (dedup, drop    │
   on ignore)     ├──> [Masker] ──> [OutboxStore (outbox.db WAL)]
  [SmsReceiver] ──┘       │              │
  (full only)             │              ├─> [SinkDispatcher: DRIVE_EVENTS (45s debounce)]
                          │              │        └─> [GoogleDriveSink] -> YYYY-MM/events/YYYY-MM-DD.jsonl
  [Tab 2 Quick-Fix] ──────┘              │
  (tag_overrides +                       └─> [SinkDispatcher: WEBHOOK (5-10s digest)]
   tag_feedback)                                  └─> [WebhookSink] -> Standard / Discord / Slack

  [SafAudioCollector] ──> audio_uploads ─> [SinkDispatcher: DRIVE_AUDIO]
  (SAF tree, >=60s,                        └─> [GoogleDriveSink] -> encryptStream (.m4a.naru)
   >= audio_since_ms)                                              -> 64KB chunked 308 upload
```

### Source Guards
- **Notification Deduplication**: `NotiService` tracks recent child notification timestamps per `(pkg, groupKey)` in a bounded map (evicting entries `> 5 min`), suppresses `FLAG_GROUP_SUMMARY` events for `30s`, ignores ongoing notifications and excluded packages, and deduplicates messages in a 1024-entry LRU map before `upsertUnclassifiedGroup` / SQLite writes.
- **Pre-Upload `ignore` Drop**: `EventRules.resolveTag` performs an `O(1)` lookup in `OutboxStore`'s `ConcurrentHashMap<String, String>` (`tag_overrides`) before inserting into `events`. Events resolved to `ignore` never touch SQLite or network sinks.
- **SAF Audio Collection**: `SafAudioCollector` traverses a single persisted tree URI (`ACTION_OPEN_DOCUMENT_TREE` + `takePersistableUriPermission`), ignoring hidden/temp files, files modified before `audio_since_ms`, and files modified less than `60s` ago. When the user picks a new SAF folder, `Config` releases the previous persisted URI permission and resets `audio_since_ms`.

---

## 3. Unified Outbox (`outbox.db`)

All persistent state resides in a single SQLite database in `WAL` mode:

| Table | Purpose | Key Invariants |
|---|---|---|
| `events` | Immutable captured event queue | `seq` monotonic PK, `id` unique index, 512-entry LRU pre-check |
| `sink_cursors` | Per-sink delivery progress | `last_seq` per `sink_id` (`"gdrive"`, `"webhook"`); enabling webhook initializes cursor to `MAX(seq)` so history is not replayed |
| `day_files` | Remote daily JSONL metadata | Tracks `file_id`, `created`, and `synced_seq` per `YYYY-MM-DD`; payload content is stored on disk in `files/day_cache/<dayKey>.jsonl` to avoid SQLite `CursorWindow` limits (`cached_jsonl = ''` in DB) |
| `audio_uploads` | SAF recording state machine | `doc_uri` PK, `state` (`0=pending`, `1=done`), `staging_path`, `enc_size`, `session_uri`, backoff counters |
| `unclassified_groups` | Tab 2 quick-fix inbox | Keyed by `pkg|channel_id|sender`; auto-pruned to last 48h and max 50 rows |
| `tag_overrides` | On-device quick-fix rules | Mirrored in `ConcurrentHashMap` for `O(1)` classification on the notification thread |

**Cursor-Independent Purge**: `OutboxStore.purge(currentDayKey, activeSinks)` computes `minSeq = MIN(last_seq)` across active sinks and deletes `events` with `seq <= minSeq` outside `currentDayKey`. This guarantees no enabled sink loses unacknowledged events while preventing unbounded SQLite growth.

---

## 4. Cryptography & Privacy (`Crypto.java` <-> `naru_read.py`)

### Key Separation
- `NARU_KEY`: 32 random bytes (`SecureRandom` / `os.urandom(32)`) encoded as `naru1_<43-char canonical unpadded Base64URL>`.
- `Config.ensureNaruKey` generates and persists a key lazily on first initialization whenever encryption is enabled, eliminating any onboarding race condition before the user visits Tab 1 Step 3.
- Subkeys:
  - `K_enc = HMAC-SHA256(masterKey, "naru:v1:subkey:enc")`
  - `K_mac = HMAC-SHA256(masterKey, "naru:v1:subkey:mac")`

### Text Line Envelope (`AES-256-GCM`)
- `id = hex_lower(HMAC-SHA256(K_mac, canonical_identity))` in encrypted mode (or SHA-256 in plaintext mode).
- `aad = "naru:v1:" + id + ":" + ts_ms`
- 12-byte random nonce + 128-bit GCM authentication tag:
  ```json
  {"v":1,"id":"<64hex>","ts_ms":1798656312345,"nonce":"<b64url_12B>","ct":"<b64url_ct>"}
  ```
- Every user-visible field (`app`, `pkg`, `channel_id`, `sender`, `title`, `body`, `tag`, `feedback`, `audio`) is sealed inside `ct`.

### 64KB Streaming Audio Blob (`.m4a.naru`)
- **Header (16 bytes)**: `"NARUENC1"` (8 bytes) + `nonce_prefix` (8 random bytes).
- **Frames**: Each plaintext chunk up to `65,536` bytes is encrypted with `nonce = nonce_prefix || uint32_be(chunk_idx)` and `aad = "naru-blob:v1:" + chunk_idx + ":" + (isFinal ? 1 : 0)`, emitted as `uint32_be(cipher_len) || ciphertext_with_16B_tag`.
- Exact 64KB multiples use a 1-byte lookahead so the final data chunk carries `isFinal = 1` without emitting a redundant trailing chunk; 0-byte inputs emit a single `chunk_idx=0, isFinal=1` frame.
- Decryption is strictly fail-closed: tampering, chunk swapping, premature truncation, or trailing garbage throws an AEAD authentication failure and deletes partial output.

### Sensitive-Info Masking (`Masker.java`)
- Replaces Korean RRNs (`[RRN]`), Luhn-valid or formatted card numbers (`[CARD]`), context-matched OTP/passcodes (`[OTP]`), and context/pattern-matched bank accounts (`[ACCOUNT]`).
- Default ON for Drive; **forced ON** when text encryption is OFF (plaintext mode) and on all `WebhookSink` dispatches.

---

## 5. Sinks, PKCE Auth & Dispatcher

### Serverless Google Drive PKCE (`OAuthPkce` + `OAuthCoordinator` + `GoogleDriveSink`)
- Supports `REVERSE` (`com.googleusercontent.apps.<lowercase-prefix>:/oauth2redirect`), `CUSTOM` (`io.github.nowwcastle.naru:/oauth2redirect`), and `LOOPBACK` (`http://127.0.0.1:<port>/callback`) redirect modes under `https://www.googleapis.com/auth/drive.file`.
- `OAuthCoordinator` holds the active `LoopbackReceiver` process-wide (surviving Activity rotation/recreation) with a bounded 16 KB header reader and CSRF `state` verification before closing the loop. Pending PKCE sessions expire after 10 minutes (`K_PKCE_STARTED_MS`), and unsolicited/mismatched `ACTION_VIEW` intents never clobber an active session.
- `Config.disconnectDrive` revokes the old refresh token best-effort (`oauth2.googleapis.com/revoke`), clears `day_files`/`day_cache`, resets pending `audio_uploads.session_uri`/`file_id`, and resets `GoogleDriveSink` memory caches so account switches never cross-upload.
- `GoogleDriveSink` resolves or creates `"Naru_Archive"` under `"root"`, deploys `drive_kit/` (`AGENTS.md`, `tools/naru_read.py`) idempotently on first connect, and writes:
  - `YYYY-MM/events/YYYY-MM-DD.jsonl`: Hydrates existing remote files via `findFile` + `downloadFile` (`?alt=media`) if missing locally, appends `seq > synced_seq` lines, and updates atomically.
  - `YYYY-MM/recordings/.../*.m4a.naru`: Stages encrypted blobs in internal `audio_staging/<sha256(doc_uri)>.naru`, records `staging_path` and `enc_size`, and verifies `staging_path.length() == enc_size` before resuming any `308` session URI (discarding `session_uri` and re-encrypting from offset `0` on mismatch). Deletes staging files immediately after completion.

### Optional Webhook Sink (`WebhookSink` + `WebhookClient`)
- Default **OFF** with an explicit external-plaintext warning dialog.
- Filters strictly by app (`pkg`) and primary `tag` checkboxes (excluding `tag_feedback`, `audio_meta`, and `ignore`); filtered-out events advance `sink_cursors['webhook']` without network traffic.
- `WebhookSink` decrypts `events.payload_json` in memory when `encryptText` is enabled, re-applies `Masker.maskBodyWithContext`, sends in sub-batches (10 events for Discord/Slack, full batch for Standard JSON), retries once in-place on `429` when `retryAfterMs <= 5s`, and advances `sink_cursors['webhook']` after **every** successful HTTP POST sub-batch.

### `SinkDispatcher` & Foreground Execution
- Independent single-thread executors for `DRIVE_EVENTS` (45s debounce, `allowWhileIdle=true` for overnight Doze delivery), `DRIVE_AUDIO` (SAF scan + 60s gate + upload, `allowWhileIdle=false` to avoid consuming the per-UID 9-min Doze quota on 15-min empty polls), and `WEBHOOK` (5–10s digest, `allowWhileIdle=true`), each backed by bounded `PARTIAL_WAKE_LOCK` acquisition and `AlarmManager` wakeups.
- `BridgeService` runs as `START_STICKY` and passes `ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE` only when `Build.VERSION.SDK_INT >= 34`.

---

## 6. One-Way AI Self-Improvement Loop

```text
  [Phone Tab 2: 미분류 빠른 교정]
        │  1. Immediate local tag_overrides update (O(1))
        │  2. Enqueue encrypted kind="tag_feedback" event
        ▼
  [Naru_Archive/YYYY-MM/events/YYYY-MM-DD.jsonl]
        │  3. AI runs: naru_read.py pending-feedback
        │  4. AI runs: naru_read.py add-rule ... --dry-run (ReDoS guard)
        ▼
  [Naru_Archive/rules/ai_rules.json.naru] (+ optional --retroactive)
        X  NEVER synced back to phone (zero phone-side ReDoS or sync conflict)
```

- The phone never fetches or executes regex rules from Drive.
- `naru_read.py add-rule` enforces a 256-character cap, static nested-quantifier / overlapping-alternation rejection, and adversarial probe timing checks before writing `rules/ai_rules.json.naru`.
- `--retroactive` reclassifies local `.jsonl` archives while leaving `tag_feedback` and `audio_meta` events untouched and preserving original `id` and `ts_ms` (re-encrypting modified lines with fresh 12-byte nonces).
- **Local storage boundary**: `naru_prefs` (containing `NARU_KEY`, OAuth refresh token, optional `client_secret`, and webhook URL) relies on Android `MODE_PRIVATE` isolation and `allowBackup="false"`; rooted devices or physical forensic extraction are outside the unrooted OS sandbox threat model.

---

## 7. API-29 Forward-Compatibility & Build Pipeline

- `javac` targets Java 8 bytecode (`-source 8 -target 8`) against `android-36/android.jar` + `core-lambda-stubs.jar`, and `d8 --min-api 29` emits DEX compatible with Android 10+.
- To prevent `NoSuchMethodError` on Android 10–13, codebase rules prohibit Java 9+/API 30–33+ library methods (`List.of`, `Map.of`, `String.isBlank`, `String.strip`, `InputStream.readNBytes`, `InputStream.skipNBytes`, `ByteArrayOutputStream.toString(Charset)`), replacing them with API-29-safe equivalents (`MiniJson`, bounded `readUpTo`/`skipFully` loops, `Collections`, `trim().isEmpty()`).
