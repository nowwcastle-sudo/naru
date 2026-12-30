# ADR 0003: AES-256-GCM Line Envelope & 64KB Chunked Audio Encryption

- **Status**: Accepted
- **Date**: 2026-12-30

## Context

Storing raw notification bodies, SMS messages, and call/voice recordings in cloud storage exposes sensitive personal context if the cloud account or OAuth session is compromised. At the same time, loading large audio files entirely into Android heap memory risks `OutOfMemoryError`, and resuming interrupted `308` uploads on Google Drive requires deterministic ciphertext lengths.

## Decision

Implement zero-dependency client-side AEAD encryption in `Crypto.java` (using `javax.crypto`) with bit-for-bit parity in `drive_kit/tools/naru_read.py` (using Python `cryptography`):

1. **Key Format & Subkey Separation**:
   - Generate a 32-byte `SecureRandom` master key formatted as `naru1_<43-char canonical unpadded Base64URL>`.
   - Lazily generate and persist `NARU_KEY` in `Config.ensureNaruKey` on initialization whenever encryption is enabled, preventing dropped events or plaintext leaks before onboarding Step 3.
   - Derive independent subkeys via HMAC-SHA256: `K_enc` (`naru:v1:subkey:enc`) for AES-256-GCM and `K_mac` (`naru:v1:subkey:mac`) for blind event IDs.
2. **Text JSONL Line Envelope (Default ON)**:
   - Seal all event fields inside `ct` using AES-256-GCM with a random 12-byte nonce and `AAD = "naru:v1:" + id + ":" + ts_ms`:
     `{"v":1,"id":"<hmac-sha256-hex>","ts_ms":<long>,"nonce":"<12B-b64url>","ct":"<ct-b64url>"}`
   - Support an explicit plaintext toggle for users connecting read-only web AIs without Python execution, automatically forcing on-device `Masker` redaction (`[OTP]`, `[CARD]`, `[RRN]`, `[ACCOUNT]`) when plaintext mode is chosen.
3. **64KB Streaming Audio Blob (`.m4a.naru`, Default ON)**:
   - Write a 16-byte header (`"NARUENC1"` + 8-byte `nonce_prefix`) followed by 65,536-byte plaintext chunks encrypted with `nonce = nonce_prefix || uint32_be(chunk_idx)` and `AAD = "naru-blob:v1:" + chunk_idx + ":" + (isFinal ? 1 : 0)`, framed as `uint32_be(cipher_len) || ciphertext`.
   - Use 1-byte lookahead so exact 64KB multiples mark the final data chunk with `isFinal = 1` without an empty trailing chunk.
   - Encrypt SAF audio into an internal per-upload staging file (`staging_path`, `enc_size`) prior to upload; verify `staging_path.length() == enc_size` before resuming any `308` `session_uri`, and delete staging files immediately upon completion.

## Consequences

- **Positive**: Constant ~64KB memory footprint regardless of recording duration; fail-closed detection of 1-byte tampering, chunk reordering, truncation, and trailing appends; zero external crypto dependencies; safe `308` resume across process restarts.
- **Negative / Tradeoff**: Users must back up `NARU_KEY` (`naru1_...`); losing `NARU_KEY` renders encrypted archives permanently unrecoverable, and encrypted text cannot be read directly by web AI chat interfaces without running `naru_read.py`.
