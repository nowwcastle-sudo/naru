# Naru Domain Glossary

This glossary defines the shared domain concepts used across the Naru Android application, archive layout, and AI reader SDK.

- **Naru (`io.github.nowwcastle.naru`)**: A mobile context bridge that buffers notifications, user-selected audio recordings, and optional SMS messages on-device and delivers them reliably to user-owned storage or webhooks.
- **Core Variant (`naru-core.apk`)**: The Google Play policy-compliant build variant that omits SMS reception permissions and receivers while preserving notification capture, SAF audio backup, encryption, and cloud sync.
- **Full Variant (`naru-full.apk`)**: The direct-distribution build variant that adds opt-in SMS capture alongside all Core capabilities, while still avoiding broad external storage permissions.
- **Outbox (`outbox.db`)**: The single durable on-device store that records captured events, per-sink delivery cursors, archive file state, audio upload progress, unclassified groups, and tag overrides.
- **Sink (`StorageSink`)**: A pluggable delivery destination consuming events from the Outbox via its own cursor. Naru v2.0 ships with the Google Drive primary sink and an optional Webhook sink, with the interface designed for future OneDrive and WebDAV sinks.
- **Archive Root (`Naru_Archive/`)**: The top-level folder created and managed inside Google Drive under the minimal `drive.file` scope, containing monthly event logs, monthly recordings, encrypted AI rulebooks, and the bundled AI reader kit.
- **NARU_KEY (`naru1_...`)**: A 32-byte symmetric master key generated on-device and encoded in canonical unpadded Base64URL with the `naru1_` prefix, from which separate encryption and blind-index MAC subkeys are derived.
- **Line Envelope**: The single-line JSON wrapper carrying a blind event identifier, timestamp, 12-byte nonce, and AES-256-GCM ciphertext for an individual event record.
- **Chunked Audio Blob (`.m4a.naru`)**: An encrypted audio recording formatted with a fixed magic header and sequential 64KB AES-256-GCM frames authenticated against chunk index and final-chunk markers.
- **Sensitive-Info Masker**: The on-device redaction pass that replaces detected OTP codes, payment card numbers, resident registration numbers, and bank account numbers with standardized placeholders before storage or transmission.
- **SAF Audio Collector**: The Storage Access Framework collector that watches a single user-granted folder tree for newly recorded, settled audio files without requiring broad storage access.
- **Primary Tag**: A coarse classification label assigned to an event (`otp`, `payment`, `delivery`, `chat`, `promo`, `system`, `ignore`, or a custom label, defaulting to `unclassified`).
- **Unclassified Group**: A rolling cluster of recent unclassified events grouped by `(package, channel, sender)` (or `(package, channel, *)` for channel wildcards) and surfaced in the quick-fix tab so the user can assign a tag in one tap.
- **Tag Override**: An immediate on-device mapping from an unclassified group key to a user-chosen primary tag; assigning `ignore` drops matching future events before they enter the Outbox.
- **One-Way Self-Improvement Loop**: The workflow in which quick-fix `tag_feedback` events flow from the phone to the archive, where the offline AI reader SDK validates safe rules and updates an encrypted rulebook without pushing rules back to the phone.
- **Drive Kit (`drive_kit/`)**: The single source of truth for `AGENTS.md` and `naru_read.py`, packaged into APK assets and deployed to the archive root upon first cloud connection.
