#!/usr/bin/env python3
# /// script
# requires-python = ">=3.10"
# dependencies = ["cryptography"]
# ///
"""Naru v2.2 AI Reader SDK & CLI (`naru_read.py`).

Pure Python 3.10+ stdlib + `cryptography` reader, streaming audio decryptor,
clusterer, ReDoS-guarded rule manager, and phone_overrides projector.
"""

from __future__ import annotations

import argparse, base64, datetime as dt, hashlib, hmac, json
import os, re, sqlite3, struct, sys, tempfile, time
from pathlib import Path
from typing import Any, BinaryIO, Iterator
from zoneinfo import ZoneInfo

try:
    from cryptography.exceptions import InvalidTag
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM
except ModuleNotFoundError:
    if "--agent" in sys.argv:
        sys.stderr.write(json.dumps({"ok": False, "error": {"code": "DEPENDENCY_ERROR", "message": "Missing Python package 'cryptography'", "next_action": "Run: uv run --with cryptography python tools/naru_read.py ... (or: pip install cryptography)"}}, ensure_ascii=False) + "\n")
    else:
        sys.stderr.write("error: missing Python package 'cryptography'. Run: pip install cryptography (or: uv run --with cryptography python tools/naru_read.py ...)\n")
    raise SystemExit(1)

KEY_PREFIX = "naru1_"
KEY_PATTERN = re.compile(r"^naru1_([A-Za-z0-9_-]{43})$")
B64URL_PATTERN = re.compile(r"^[A-Za-z0-9_-]*$")
DATE_ONLY_PATTERN = re.compile(r"^\d{4}-\d{2}-\d{2}$")
MONTH_DIR_PATTERN = re.compile(r"^\d{4}-\d{2}$")
TAG_PATTERN = re.compile(r"^[a-z0-9_-]{1,32}$")
BLOB_MAGIC = b"NARUENC1"
BLOB_CHUNK_SIZE = 65536
GCM_TAG_LEN = 16
MAX_REGEX_LEN = 256
REGEX_PROBE_TIMEOUT_SEC = 0.05
ADVERSARIAL_PROBES = (
    "a" * 28, "a" * 28 + "!", "0" * 28, "0" * 28 + "!",
    "x" * 28 + "\n", " " * 28, "a " * 20 + "!", "ab" * 20 + "!",
)
KEY_FINGERPRINT_LABEL = b"naru:kfp:v1"
PHONE_OVERRIDES_ID = "phone_overrides"
PHONE_OVERRIDES_MAX_ENTRIES = 500
PHONE_OVERRIDES_MAX_BYTES = 65536
KIT_VERSION = 6
SCHEMA_VERSION = 2
DEFAULT_AGENT_MAX_OUTPUT_BYTES = 65536
DEFAULT_MAX_CLUSTERS = 50
DEFAULT_TAGS = ("otp", "payment", "delivery", "chat", "call", "email", "schedule", "work", "social", "media", "news", "health", "promo", "system", "ignore")
_OFFSET_TZ_RE = re.compile(r"^([+-])(\d{2}):?(\d{2})$")
PROTECTED_IGNORE_PACKAGES = frozenset({
    "com.samsung.android.messaging", "com.google.android.apps.messaging",
    "com.android.mms", "com.android.phone", "com.android.server.telecom",
})
SPECIFICITY_ORDER = ("user_pin", "exact", "channel_any_sender", "pkg_any", "contains", "regex", "tag_device")
_EXEMPT_RULE_KINDS = ("tag_feedback", "audio_meta")
EXIT_OK, EXIT_ERROR, EXIT_USAGE = 0, 1, 2
_LONE_SURROGATE_RE = re.compile(r"[\ud800-\udfff]")
_FRAC_SEC_RE = re.compile(r"(\.\d+)(?=(?:[+-]\d\d:\d\d|$))")
_TIME_SEP_RE = re.compile(r"[Tt ]")
_ISO_DATE_PREFIX_RE = re.compile(r"^(\d{4}-\d{2}-\d{2})\.jsonl$")
_NUMERIC_SENDER_RE = re.compile(r"^[\d\s+\-().#]+$")

class NaruError(Exception):
    exit_code: int = EXIT_ERROR

class NaruCryptoError(NaruError):
    exit_code: int = EXIT_ERROR

class NaruValidationError(NaruError):
    exit_code: int = EXIT_USAGE

def b64url_encode_nopad(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).decode("ascii").rstrip("=")

def b64url_decode_nopad(text: str) -> bytes:
    if not isinstance(text, str) or not B64URL_PATTERN.match(text) or len(text) % 4 == 1:
        raise NaruCryptoError("Invalid unpadded Base64URL encoding")
    try:
        raw = base64.urlsafe_b64decode(text + "=" * ((-len(text)) % 4))
    except Exception as exc:
        raise NaruCryptoError("Invalid Base64URL bytes") from exc
    if b64url_encode_nopad(raw) != text:
        raise NaruCryptoError("Non-canonical Base64URL trailing bits")
    return raw

def one_line_json(obj: Any) -> str:
    s = json.dumps(obj, ensure_ascii=False, separators=(",", ":"))
    s = s.replace("\u0085", "\\u0085").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
    return _LONE_SURROGATE_RE.sub(lambda m: f"\\u{ord(m.group(0)):04x}", s)

def _replace_with_retry(src: Path, dst: Path) -> None:
    for attempt in range(5):
        try: os.replace(src, dst); return
        except PermissionError:
            if attempt == 4: raise
            time.sleep(0.05 * (attempt + 1))

def _atomic_write_bytes(path: Path, data: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=f".{path.name}.", suffix=".tmp", dir=str(path.parent))
    tmp_path = Path(tmp_name)
    try:
        with os.fdopen(fd, "wb") as fh: fh.write(data); fh.flush(); os.fsync(fh.fileno())
        _replace_with_retry(tmp_path, path)
    except BaseException: tmp_path.unlink(missing_ok=True); raise

def atomic_write_text(path: Path, content: str) -> None:
    _atomic_write_bytes(path, content.encode("utf-8"))

def write_bytes_in_place_or_create(path: Path, data: bytes) -> bool:
    """Write via r+b in-place when file exists (preserves Drive fileId/inode)."""
    if path.exists():
        with path.open("r+b") as fh: fh.seek(0); fh.write(data); fh.truncate(); fh.flush(); os.fsync(fh.fileno())
        return True
    _atomic_write_bytes(path, data); return False

def _require_32(data: bytes, label: str = "Master key") -> bytes:
    if len(data) != 32: raise NaruCryptoError(f"{label} must be 32 bytes")
    return data

def parse_naru_key(key_str: str) -> bytes:
    match = KEY_PATTERN.match(key_str.strip()) if isinstance(key_str, str) else None
    if not match: raise NaruCryptoError("Invalid NARU_KEY format (expected naru1_<43-char base64url>)")
    return _require_32(b64url_decode_nopad(match.group(1)), "NARU_KEY")

def format_naru_key(master_key: bytes) -> str:
    return KEY_PREFIX + b64url_encode_nopad(_require_32(master_key))

def generate_naru_key() -> str:
    return format_naru_key(os.urandom(32))

def derive_subkeys(master_key: bytes) -> tuple[bytes, bytes]:
    _require_32(master_key)
    return (
        hmac.new(master_key, b"naru:v1:subkey:enc", hashlib.sha256).digest(),
        hmac.new(master_key, b"naru:v1:subkey:mac", hashlib.sha256).digest(),
    )

def compute_key_fingerprint(master_key: bytes) -> str:
    return hmac.new(_require_32(master_key), KEY_FINGERPRINT_LABEL, hashlib.sha256).hexdigest()[:8]

def compute_event_id(canonical_identity: str, k_mac: bytes | None = None) -> str:
    data = canonical_identity.encode("utf-8")
    return hmac.new(k_mac, data, hashlib.sha256).hexdigest() if k_mac is not None else hashlib.sha256(data).hexdigest()

def resolve_key(cli_key: str | None) -> tuple[bytes, bytes] | None:
    raw = cli_key if cli_key is not None else os.environ.get("NARU_KEY")
    return derive_subkeys(parse_naru_key(raw)) if (raw is not None and raw.strip()) else None

def resolve_keyring(cli_key: str | None) -> list[tuple[bytes, bytes, bytes]]:
    """Return deduplicated (master_key, k_enc, k_mac) list from NARU_KEY + NARU_KEYRING."""
    primary = cli_key if cli_key is not None else os.environ.get("NARU_KEY")
    candidates = [primary.strip()] if (primary and primary.strip()) else []
    ring_env = os.environ.get("NARU_KEYRING", "")
    if ring_env.strip():
        candidates.extend(p.strip() for p in ring_env.split(",") if p.strip())
    entries, seen = [], set()
    for item in candidates:
        mk = parse_naru_key(item)
        if mk not in seen:
            seen.add(mk)
            entries.append((mk, *derive_subkeys(mk)))
    return entries

def _normalize_k_encs(k_enc: bytes | list[bytes] | None) -> list[bytes]:
    if k_enc is None:
        return []
    return [bytes(k_enc)] if isinstance(k_enc, (bytes, bytearray)) else list(k_enc)

def _is_v1_int(val: Any) -> bool:
    return type(val) is int and val == 1

def classify_line(obj: Any) -> str:
    """Return 'plaintext' or 'encrypted', or raise NaruCryptoError on malformed envelope."""
    if not isinstance(obj, dict): raise NaruCryptoError("JSONL line must be a JSON object")
    has_ct, has_nonce = "ct" in obj, "nonce" in obj
    if "encrypted" in obj:
        if obj.get("encrypted") is False and not has_ct and not has_nonce:
            return "plaintext"
        raise NaruCryptoError("Malformed plaintext/encrypted envelope combination")
    if has_ct and has_nonce and isinstance(obj.get("ct"), str) and isinstance(obj.get("nonce"), str):
        if _is_v1_int(obj.get("v")):
            return "encrypted"
        raise NaruCryptoError(f"Unsupported encrypted envelope version: {obj.get('v')!r}")
    raise NaruCryptoError("Malformed JSONL envelope fields (expected encrypted:false or v:1 ct/nonce)")

def encrypt_line(inner: dict[str, Any], event_id: str, k_enc: bytes, nonce: bytes | None = None) -> str:
    ts_ms = inner.get("ts_ms") if isinstance(inner, dict) else None
    if not isinstance(ts_ms, int) or isinstance(ts_ms, bool): raise NaruCryptoError("Inner payload must contain integer ts_ms")
    if not isinstance(event_id, str) or not event_id: raise NaruCryptoError("Envelope event_id must be a non-empty string")
    nonce = os.urandom(12) if nonce is None else nonce
    if len(nonce) != 12: raise NaruCryptoError("GCM nonce must be 12 bytes")
    ct = AESGCM(k_enc).encrypt(nonce, one_line_json(inner).encode("utf-8"), f"naru:v1:{event_id}:{ts_ms}".encode("utf-8"))
    return one_line_json({"v": 1, "id": event_id, "ts_ms": ts_ms, "nonce": b64url_encode_nopad(nonce), "ct": b64url_encode_nopad(ct)})

def decrypt_line(envelope: dict[str, Any], k_enc: bytes) -> dict[str, Any]:
    if not isinstance(envelope, dict) or not _is_v1_int(envelope.get("v")): raise NaruCryptoError("Invalid encrypted envelope version")
    if "encrypted" in envelope:
        raise NaruCryptoError("Line is marked plaintext, not encrypted envelope")
    event_id, ts_ms, nonce_str, ct_str = envelope.get("id"), envelope.get("ts_ms"), envelope.get("nonce"), envelope.get("ct")
    if not isinstance(event_id, str) or not event_id:
        raise NaruCryptoError("Envelope missing valid id")
    if not isinstance(ts_ms, int) or isinstance(ts_ms, bool):
        raise NaruCryptoError("Envelope missing valid integer ts_ms")
    if not isinstance(nonce_str, str) or not isinstance(ct_str, str): raise NaruCryptoError("Envelope missing nonce/ct")
    nonce, ct = b64url_decode_nopad(nonce_str), b64url_decode_nopad(ct_str)
    if len(nonce) != 12 or len(ct) < GCM_TAG_LEN: raise NaruCryptoError("Envelope nonce must be 12 bytes and ciphertext >= GCM tag")
    try:
        pt = AESGCM(k_enc).decrypt(nonce, ct, f"naru:v1:{event_id}:{ts_ms}".encode("utf-8"))
    except InvalidTag as exc:
        raise NaruCryptoError(f"Line authentication failed for id={event_id}") from exc
    try:
        inner = json.loads(pt.decode("utf-8"))
    except Exception as exc:
        raise NaruCryptoError("Decrypted payload is not valid UTF-8 JSON") from exc
    inner_ts = inner.get("ts_ms") if isinstance(inner, dict) else None
    if not isinstance(inner_ts, int) or isinstance(inner_ts, bool) or inner_ts != ts_ms:
        raise NaruCryptoError("Decrypted payload ts_ms mismatch")
    return inner

def decrypt_line_with_keyring(envelope: dict[str, Any], k_encs: list[bytes]) -> dict[str, Any]:
    if not k_encs: raise NaruCryptoError("Encrypted line requires valid NARU_KEY")
    last_exc: NaruCryptoError | None = None
    for key in k_encs:
        try:
            return decrypt_line(envelope, key)
        except NaruCryptoError as exc:
            if "Line authentication failed" not in str(exc):
                raise
            last_exc = exc
    assert last_exc is not None
    raise last_exc

def _read_exact(stream: BinaryIO, n: int) -> bytes:
    chunks, remaining = [], n
    while remaining > 0:
        part = stream.read(remaining)
        if not part:
            break
        chunks.append(part)
        remaining -= len(part)
    data = b"".join(chunks)
    if len(data) != n: raise NaruCryptoError(f"Unexpected EOF: expected {n} bytes, got {len(data)}")
    return data

def encrypt_audio_stream(fin: BinaryIO, fout: BinaryIO, k_enc: bytes, nonce_prefix: bytes | None = None) -> int:
    nonce_prefix = os.urandom(8) if nonce_prefix is None else nonce_prefix
    if len(nonce_prefix) != 8: raise NaruCryptoError("Blob nonce_prefix must be 8 bytes")
    fout.write(BLOB_MAGIC + nonce_prefix)
    aesgcm, chunk_idx, total_plain, buf = AESGCM(k_enc), 0, 0, fin.read(BLOB_CHUNK_SIZE)
    if not buf:
        ct = aesgcm.encrypt(nonce_prefix + struct.pack(">I", 0), b"", b"naru-blob:v1:0:1")
        fout.write(struct.pack(">I", len(ct)) + ct)
        return 0
    while buf:
        next_buf = fin.read(BLOB_CHUNK_SIZE) if len(buf) == BLOB_CHUNK_SIZE else b""
        is_final = 1 if not next_buf else 0
        ct = aesgcm.encrypt(nonce_prefix + struct.pack(">I", chunk_idx), buf, f"naru-blob:v1:{chunk_idx}:{is_final}".encode("utf-8"))
        fout.write(struct.pack(">I", len(ct)) + ct)
        total_plain += len(buf)
        buf, chunk_idx = next_buf, chunk_idx + 1
    return total_plain

def decrypt_audio_stream(fin: BinaryIO, fout: BinaryIO, k_enc: bytes) -> int:
    header = _read_exact(fin, 16)
    if header[:8] != BLOB_MAGIC: raise NaruCryptoError("Invalid NARUENC1 header magic")
    nonce_prefix, aesgcm, chunk_idx, total_bytes, len_bytes = header[8:16], AESGCM(k_enc), 0, 0, _read_exact(fin, 4)
    while True:
        cipher_len = struct.unpack(">I", len_bytes)[0]
        if cipher_len < GCM_TAG_LEN or cipher_len > BLOB_CHUNK_SIZE + GCM_TAG_LEN:
            raise NaruCryptoError(f"Invalid chunk cipher_len={cipher_len} at chunk {chunk_idx}")
        ct = _read_exact(fin, cipher_len)
        peek = fin.read(1)
        is_final = 1 if not peek else 0
        try:
            pt = aesgcm.decrypt(nonce_prefix + struct.pack(">I", chunk_idx), ct, f"naru-blob:v1:{chunk_idx}:{is_final}".encode("utf-8"))
        except InvalidTag as exc:
            raise NaruCryptoError(f"Audio chunk authentication failed at chunk_idx={chunk_idx} is_final={is_final}") from exc
        fout.write(pt)
        total_bytes += len(pt)
        if is_final == 1:
            break
        len_bytes, chunk_idx = peek + _read_exact(fin, 3), chunk_idx + 1
    return total_bytes

def decrypt_audio_file(input_path: Path, output_path: Path, k_enc: bytes | list[bytes]) -> int:
    if not input_path.is_file(): raise NaruError(f"Input file not found: {input_path}")
    try:
        same = (output_path.exists() and os.path.samefile(input_path, output_path)) or (input_path.resolve() == output_path.resolve())
    except OSError:
        same = False
    if same: raise NaruValidationError("Refusing to overwrite input audio file in place")
    keys = _normalize_k_encs(k_enc)
    if not keys: raise NaruCryptoError("NARU_KEY is required for decrypt-audio")
    output_path.parent.mkdir(parents=True, exist_ok=True)
    last_exc: NaruCryptoError | None = None
    for idx, key in enumerate(keys):
        with input_path.open("rb") as fin:
            fd, tmp_name = tempfile.mkstemp(prefix=f".{output_path.name}.", suffix=".tmp", dir=str(output_path.parent))
            tmp_path = Path(tmp_name)
            try:
                with os.fdopen(fd, "wb") as fout:
                    total = decrypt_audio_stream(fin, fout, key)
                    fout.flush(); os.fsync(fout.fileno())
                _replace_with_retry(tmp_path, output_path)
                return total
            except NaruCryptoError as exc:
                tmp_path.unlink(missing_ok=True)
                if "Audio chunk authentication failed" not in str(exc) or idx == len(keys) - 1: raise
                last_exc = exc
            except BaseException:
                tmp_path.unlink(missing_ok=True); raise
    assert last_exc is not None; raise last_exc

def _local_tz() -> dt.tzinfo:
    return dt.datetime.now().astimezone().tzinfo or dt.timezone.utc

def _resolve_tz(tz_spec: str | None) -> dt.tzinfo:
    if tz_spec is None or not tz_spec.strip(): return _local_tz()
    s = tz_spec.strip()
    if s.upper() in ("UTC", "Z"): return dt.timezone.utc
    m = _OFFSET_TZ_RE.match(s)
    if m:
        sign, hh, mm = (1 if m.group(1) == "+" else -1), int(m.group(2)), int(m.group(3))
        if hh > 23 or mm > 59: raise NaruValidationError(f"Invalid --tz offset: {tz_spec!r}")
        return dt.timezone(dt.timedelta(hours=sign * hh, minutes=sign * mm))
    try: return ZoneInfo(s)
    except Exception as exc: raise NaruValidationError(f"Invalid --tz timezone: {tz_spec!r}") from exc

def parse_iso_timestamp(value: str, default_tz: dt.tzinfo | None = None) -> dt.datetime:
    s = value.strip()
    if s.endswith(("Z", "z")): s = s[:-1] + "+00:00"
    s = _FRAC_SEC_RE.sub(lambda m: "." + (m.group(1)[1:] + "000000")[:6], s, count=1)
    parsed = dt.datetime.fromisoformat(s)
    return parsed if parsed.tzinfo is not None else parsed.replace(tzinfo=(default_tz or _local_tz()))

def parse_time_bound(value: str, is_until: bool = False, target_tz: dt.tzinfo | None = None) -> tuple[str, Any]:
    s = value.strip()
    if DATE_ONLY_PATTERN.match(s):
        try: return ("date", dt.date.fromisoformat(s))
        except ValueError as exc: raise NaruValidationError(f"Invalid date: {value!r}") from exc
    if not _TIME_SEP_RE.search(s): raise NaruValidationError(f"Invalid ISO-8601 timestamp: {value!r}")
    try: return ("instant_ms", int(parse_iso_timestamp(s, target_tz).timestamp() * 1000))
    except ValueError as exc: raise NaruValidationError(f"Invalid ISO-8601 timestamp: {value!r}") from exc

def _event_tz(event: dict[str, Any]) -> dt.tzinfo:
    iso = event.get("iso_time")
    if isinstance(iso, str) and iso.strip():
        try:
            parsed = parse_iso_timestamp(iso)
            if parsed.tzinfo is not None: return parsed.tzinfo
        except ValueError: pass
    return _local_tz()

def event_in_range(event: dict[str, Any], since_b: tuple[str, Any] | None, until_b: tuple[str, Any] | None, target_tz: dt.tzinfo | None = None) -> bool:
    ts = event.get("ts_ms")
    if not isinstance(ts, int) or isinstance(ts, bool): return False
    tz = target_tz if target_tz is not None else _event_tz(event)
    if since_b is not None and ts < (int(dt.datetime(since_b[1].year, since_b[1].month, since_b[1].day, tzinfo=tz).timestamp() * 1000) if since_b[0] == "date" else since_b[1]): return False
    if until_b is not None:
        k, v = until_b
        hi = (int(dt.datetime((v + dt.timedelta(days=1)).year, (v + dt.timedelta(days=1)).month, (v + dt.timedelta(days=1)).day, tzinfo=tz).timestamp() * 1000) - 1) if k == "date" else v
        if ts > hi: return False
    return True

def _clip_text(text: str, max_chars: int) -> str:
    return "" if max_chars <= 0 else (text if len(text) <= max_chars else text[:max_chars])

def sanitize_key_part(value: str | None) -> str:
    return ("" if value is None else str(value)).replace("|", "_").strip()

def normalized_group_key(pkg: str | None, channel_id: str | None, sender: str | None) -> str:
    return f"{sanitize_key_part(pkg)}|{sanitize_key_part(channel_id)}|{sanitize_key_part(sender)}"

def validate_tag(tag: str) -> str:
    cleaned = (tag or "").strip()
    if not TAG_PATTERN.match(cleaned): raise NaruValidationError(f"Invalid --tag {tag!r} (must match {TAG_PATTERN.pattern})")
    return cleaned

def compute_rule_id(pkg: str, channel_id: str, sender: str, contains: str, pattern: str) -> str:
    return hashlib.sha256(f"{pkg}|{channel_id}|{sender}|{contains}|{pattern}".encode("utf-8")).hexdigest()[:12]

def is_protected_ignore(pkg: str, channel_id: str, sender: str, tag: str) -> bool:
    if tag != "ignore":
        return False
    norm_pkg, norm_ch, norm_sender = (pkg or "").strip().lower(), (channel_id or "").strip().lower(), (sender or "").strip()
    return norm_pkg in PROTECTED_IGNORE_PACKAGES or (norm_pkg in ("", "*") and norm_ch == "sms" and norm_sender in ("", "*"))

def rule_specificity(rule: dict[str, Any]) -> tuple[int, str]:
    if rule.get("source") == "user_pin" or rule.get("pinned") is True:
        return (7, "user_pin")
    pkg, ch, sender = (rule.get("pkg") or "").strip(), (rule.get("channel_id") or "").strip(), (rule.get("sender") or "").strip()
    contains, pattern = rule.get("contains") or "", rule.get("pattern") or ""
    has_pkg, has_ch, has_sender = bool(pkg and pkg != "*"), bool(ch and ch != "*"), bool(sender and sender != "*")
    if has_pkg and has_ch and has_sender and not contains and not pattern:
        return (6, "exact")
    if has_pkg and has_ch and not has_sender and not contains and not pattern:
        return (5, "channel_any_sender")
    if has_pkg and not has_ch and not has_sender and not contains and not pattern:
        return (4, "pkg_any")
    if contains and not pattern:
        return (3, "contains")
    if pattern:
        return (2, "regex")
    return (6, "exact") if (has_pkg and has_ch and has_sender) else ((5, "channel_any_sender") if (has_pkg and has_ch) else ((4, "pkg_any") if has_pkg else (1, "tag_device")))

_CHAR_CLASS_WILDCARD = object()
_DISJOINT_SHORTHANDS = frozenset({
    ("\\d", "\\s"), ("\\s", "\\d"), ("\\d", "\\D"), ("\\D", "\\d"),
    ("\\w", "\\W"), ("\\W", "\\w"), ("\\s", "\\S"), ("\\S", "\\s"),
})
_SIMPLE_ESCAPES = {"n": "\n", "r": "\r", "t": "\t", "f": "\f", "v": "\v", "a": "\a"}
_MAX_QUANT_REP = 32

class _AtomDesc:
    __slots__ = ("kind", "raw", "chars", "ignore_case", "_compiled")

    def __init__(self, kind: str, raw: str = "", chars: set[str] | None = None, ignore_case: bool = False) -> None:
        self.kind, self.raw, self.chars, self.ignore_case = kind, raw, (chars or set()), ignore_case
        self._compiled: re.Pattern[str] | None = None

    def matches_char(self, ch: str) -> bool:
        if self.kind == "wildcard": return ch != "\n"
        if self.kind == "literal": return ch in self.chars
        if self.kind in ("shorthand", "class"):
            if self._compiled is None:
                self._compiled = re.compile(self.raw, re.IGNORECASE if self.ignore_case else 0)
            return self._compiled.match(ch) is not None
        return True

def _expand_icase(ch: str, icase: bool) -> set[str]:
    return {ch, ch.lower(), ch.upper()} if icase else {ch}

def _expand_simple_class(raw: str, icase: bool) -> set[str] | None:
    if len(raw) < 3 or raw[0] != "[" or raw[-1] != "]" or raw[1] == "^" or "\\" in raw: return None
    body, chars, i = raw[1:-1], set(), 0
    while i < len(body):
        if i + 2 < len(body) and body[i + 1] == "-":
            lo, hi = ord(body[i]), ord(body[i + 2])
            if hi < lo or hi - lo > 128:
                return None
            for cp in range(lo, hi + 1):
                chars |= _expand_icase(chr(cp), icase)
            i += 3
        else:
            chars |= _expand_icase(body[i], icase)
            i += 1
    return chars

def _atoms_disjoint(a: _AtomDesc, b: _AtomDesc) -> bool:
    if a.kind in ("wildcard", "group", "anchor") or b.kind in ("wildcard", "group", "anchor"): return False
    if a.kind == "literal" and b.kind == "literal": return not (a.chars & b.chars)
    if a.kind == "literal" and b.kind in ("shorthand", "class"): return bool(a.chars) and not any(b.matches_char(c) for c in a.chars)
    if b.kind == "literal" and a.kind in ("shorthand", "class"): return bool(b.chars) and not any(a.matches_char(c) for c in b.chars)
    if {a.kind, b.kind} == {"shorthand", "class"}:
        sh, cl = (a, b) if a.kind == "shorthand" else (b, a)
        cs = _expand_simple_class(cl.raw, cl.ignore_case)
        return cs is not None and not any(sh.matches_char(c) for c in cs)
    return a.kind == "shorthand" and b.kind == "shorthand" and (a.raw, b.raw) in _DISJOINT_SHORTHANDS

def _is_broad_atom(desc: _AtomDesc) -> bool:
    if desc.kind == "wildcard" or (desc.kind == "shorthand" and desc.raw in ("\\w", "\\D", "\\S", "\\W")):
        return True
    pairs = ("\\s\\S", "\\S\\s", "\\d\\D", "\\D\\d", "\\w\\W", "\\W\\w")
    return desc.kind == "class" and (desc.raw.startswith("[^") or any(p in desc.raw for p in pairs))

class _RegexParser:
    """O(|pattern|) static regex AST analyzer rejecting nested and polynomial ReDoS."""

    def __init__(self, pattern: str) -> None:
        self.p, self.n, self.pos, self.ignore_case = pattern, len(pattern), 0, False

    def parse(self) -> tuple[bool, bool, bool, set[str] | object, int, int]:
        return self._parse_alt(in_group=False)

    def _peek(self) -> str:
        return self.p[self.pos] if self.pos < self.n else ""

    def _parse_alt(self, in_group: bool) -> tuple[bool, bool, bool, set[str] | object, int, int]:
        branches = [self._parse_seq(in_group)]
        while self._peek() == "|":
            self.pos += 1
            branches.append(self._parse_seq(in_group))
        has_quant, can_empty = any(b[0] for b in branches), any(b[1] for b in branches)
        ambig = branches[0][2] if len(branches) == 1 else can_empty or any(b[2] for b in branches)
        if len(branches) > 1 and not ambig:
            seen, has_wild = set(), False
            for _, _, _, firsts, _, _ in branches:
                if firsts is _CHAR_CLASS_WILDCARD:
                    if has_wild or seen:
                        ambig = True
                        break
                    has_wild = True
                elif has_wild or (seen & firsts):  # type: ignore[operator]
                    ambig = True
                    break
                else:
                    seen |= firsts  # type: ignore[operator]
        merged: set[str] | object = set()
        for _, _, _, firsts, _, _ in branches:
            merged = _CHAR_CLASS_WILDCARD if (firsts is _CHAR_CLASS_WILDCARD or merged is _CHAR_CLASS_WILDCARD) else (merged | firsts)  # type: ignore[operator]
        return has_quant, can_empty, ambig, merged, max((b[4] for b in branches), default=0), max((b[5] for b in branches), default=0)

    @staticmethod
    def _check_unbounded_limits(wild: int, seg: int) -> None:
        if wild >= 2: raise NaruValidationError("Unsafe regex: multiple unbounded wildcards (ReDoS guard)")
        if seg >= 3: raise NaruValidationError("Unsafe regex: too many unbounded quantifiers (ReDoS guard)")

    def _parse_seq(self, in_group: bool) -> tuple[bool, bool, bool, set[str] | object, int, int]:
        has_quant, all_empty, ambig, collect = False, True, False, True
        first_chars: set[str] | object = set()
        wild, seg_grp, seg_unb, prev_rep = 0, 0, [], None
        def _accept_group(sw: int, ss: int) -> None:
            nonlocal wild, seg_grp, prev_rep
            if prev_rep is not None: raise NaruValidationError("Unsafe regex: quantified atom adjacent to unbounded group (ReDoS guard)")
            wild, seg_grp, prev_rep = wild + sw, seg_grp + ss, _AtomDesc("group")
            self._check_unbounded_limits(wild, len(seg_unb) + seg_grp)

        def _advance_boundary(ad: _AtomDesc) -> None:
            nonlocal prev_rep
            if seg_unb and seg_grp == 0 and all(_atoms_disjoint(u, ad) for u in seg_unb): seg_unb.clear()
            if prev_rep is not None and _atoms_disjoint(prev_rep, ad): prev_rep = None

        while self.pos < self.n:
            ch = self._peek()
            if ch == "|" or (in_group and ch == ")"):
                break
            aq, ae, aa, af, is_grp, ad, sw, ss = self._parse_atom()
            qk, qn = self._parse_quantifier()
            if qk is not None:
                is_rep = qk in ("unbounded", "bounded_gt1")
                if is_rep and aq: raise NaruValidationError("Unsafe regex: nested quantifiers (ReDoS guard)")
                if qk == "unbounded" and ae and is_grp: raise NaruValidationError("Unsafe regex: quantified empty group (ReDoS guard)")
                if is_rep and aa: raise NaruValidationError("Unsafe regex: quantified overlapping alternation (ReDoS guard)")
                has_quant, ae = True, (ae or qn)
                if is_rep and prev_rep is not None and not _atoms_disjoint(prev_rep, ad): raise NaruValidationError("Unsafe regex: adjacent overlapping quantifiers (ReDoS guard)")
                if qk == "unbounded":
                    wild += 1 if _is_broad_atom(ad) else 0
                    seg_unb.append(ad)
                    self._check_unbounded_limits(wild, len(seg_unb) + seg_grp)
                    prev_rep = ad
                elif qk == "bounded_gt1":
                    if not qn:
                        prev_rep = ad
                elif qk in ("optional", "bounded_1") and is_grp and (sw > 0 or ss > 0):
                    _accept_group(sw, ss)
                elif not ae and qk != "optional":
                    _advance_boundary(ad)
            else:
                has_quant = has_quant or aq
                if is_grp and (sw > 0 or ss > 0):
                    _accept_group(sw, ss)
                elif not ae:
                    _advance_boundary(ad)
            ambig = ambig or aa
            if collect:
                first_chars = _CHAR_CLASS_WILDCARD if (af is _CHAR_CLASS_WILDCARD or first_chars is _CHAR_CLASS_WILDCARD) else (first_chars | af)  # type: ignore[operator]
                if not ae:
                    collect = False
            all_empty = all_empty and ae
        return has_quant, all_empty, ambig, first_chars, wild, len(seg_unb) + seg_grp

    def _read_hex_escape(self, width: int) -> str:
        hx = self.p[self.pos : self.pos + width]
        if len(hx) != width or not re.fullmatch(r"[0-9A-Fa-f]+", hx):
            raise NaruValidationError(f"Invalid hex escape in regex (expected {width} digits)")
        self.pos += width
        cp = int(hx, 16)
        if cp > 0x10FFFF: raise NaruValidationError("Unicode escape out of range in regex")
        return chr(cp)

    def _parse_atom(self) -> tuple[bool, bool, bool, set[str] | object, bool, _AtomDesc, int, int]:
        ch = self.p[self.pos]
        if ch == "\\":
            self.pos += 1
            if self.pos >= self.n: raise NaruValidationError("Invalid trailing backslash in regex")
            esc = self.p[self.pos]
            self.pos += 1
            if esc.isdigit() or esc in ("N", "k"): raise NaruValidationError(f"Unsafe regex: disallowed escape '\\{esc}'")
            if esc in ("b", "B", "A", "Z"): return False, True, False, set(), False, _AtomDesc("anchor"), 0, 0
            if esc in ("d", "D", "w", "W", "s", "S"): return False, False, False, _CHAR_CLASS_WILDCARD, False, _AtomDesc("shorthand", "\\" + esc, ignore_case=self.ignore_case), 0, 0
            lit = _SIMPLE_ESCAPES.get(esc) or (self._read_hex_escape({"x": 2, "u": 4, "U": 8}[esc]) if esc in ("x", "u", "U") else esc)
            cs = _expand_icase(lit, self.ignore_case)
            return False, False, False, cs, False, _AtomDesc("literal", chars=cs, ignore_case=self.ignore_case), 0, 0
        if ch == "[":
            start = self.pos
            self._skip_char_class()
            return False, False, False, _CHAR_CLASS_WILDCARD, False, _AtomDesc("class", self.p[start : self.pos], ignore_case=self.ignore_case), 0, 0
        if ch == "(":
            return self._parse_group()
        if ch in ("^", "$"):
            self.pos += 1
            return False, True, False, set(), False, _AtomDesc("anchor"), 0, 0
        if ch == ".":
            self.pos += 1
            return False, False, False, _CHAR_CLASS_WILDCARD, False, _AtomDesc("wildcard"), 0, 0
        if ch in ("*", "+", "?"):
            raise NaruValidationError(f"Unexpected quantifier {ch!r} in regex")
        self.pos += 1
        cs = _expand_icase(ch, self.ignore_case)
        return False, False, False, cs, False, _AtomDesc("literal", chars=cs, ignore_case=self.ignore_case), 0, 0

    def _parse_group(self) -> tuple[bool, bool, bool, set[str] | object, bool, _AtomDesc, int, int]:
        self.pos += 1
        saved_icase = self.ignore_case
        if self._peek() == "?":
            self.pos += 1
            nxt = self._peek()
            if nxt == ":":
                self.pos += 1
            elif nxt in ("=", "!", "<", ">", "("):
                raise NaruValidationError(f"Unsafe regex: unsupported group '(?{nxt}...)'")
            elif nxt == "P":
                self.pos += 1
                if self._peek() == "=":
                    raise NaruValidationError("Unsafe regex: backreferences are not allowed")
                if self._peek() == "<":
                    end_name = self.p.find(">", self.pos + 1)
                    if end_name == -1:
                        raise NaruValidationError("Invalid named group in regex")
                    self.pos = end_name + 1
            elif nxt == "#":
                end_c = self.p.find(")", self.pos)
                if end_c == -1:
                    raise NaruValidationError("Unterminated regex comment")
                self.pos = end_c + 1
                return False, True, False, set(), False, _AtomDesc("anchor"), 0, 0
            else:
                flags = ""
                while self.pos < self.n and self.p[self.pos] not in (":", ")"):
                    fc = self.p[self.pos]
                    if fc not in "aimsu":
                        raise NaruValidationError(f"Unsafe regex: disallowed inline flag '{fc}'")
                    flags += fc
                    self.pos += 1
                if "i" in flags:
                    self.ignore_case = True
                if self._peek() == ")":
                    self.pos += 1
                    return False, True, False, set(), False, _AtomDesc("anchor"), 0, 0
                if self._peek() == ":":
                    self.pos += 1
        res = self._parse_alt(in_group=True)
        self.ignore_case = saved_icase
        if self._peek() != ")":
            raise NaruValidationError("Unbalanced '(' in regex")
        self.pos += 1
        return res[0], res[1], res[2], res[3], True, _AtomDesc("group"), res[4], res[5]

    def _skip_char_class(self) -> None:
        self.pos += 1
        self.pos += 1 if self._peek() == "^" else 0
        self.pos += 1 if self._peek() == "]" else 0
        while self.pos < self.n:
            c = self.p[self.pos]
            self.pos += 1
            if c == "\\" and self.pos < self.n:
                self.pos += 1
            elif c == "]":
                return
        raise NaruValidationError("Unterminated '[' in regex")

    def _parse_quantifier(self) -> tuple[str | None, bool]:
        if self.pos >= self.n: return None, False
        ch, kind, nullable = self._peek(), None, False
        if ch in ("*", "+", "?"):
            self.pos += 1
            kind, nullable = {"*": ("zero_or_more", True), "+": ("unbounded", False), "?": ("optional", True)}[ch]
        elif ch == "{":
            m = re.match(r"^\{(\d*)(?:,(\d*))?\}", self.p[self.pos :])
            if m and not (m.group(1) == "" and m.group(2) in (None, "")):
                self.pos += len(m.group(0))
                lo, hi_s = (int(m.group(1)) if m.group(1) else 0), m.group(2)
                if lo > _MAX_QUANT_REP:
                    raise NaruValidationError(f"Unsafe regex: quantifier repeat > {_MAX_QUANT_REP}")
                nullable = lo == 0
                if hi_s is None:
                    if lo == 0:
                        raise NaruValidationError("Unsafe regex: {0} quantifier is not allowed")
                    kind = "bounded_gt1" if lo > 1 else "bounded_1"
                elif hi_s == "":
                    kind = "zero_or_more" if lo == 0 else "unbounded"
                else:
                    hi = int(hi_s)
                    if hi < lo or hi > _MAX_QUANT_REP or hi == 0:
                        raise NaruValidationError(f"Invalid {{min,max}} quantifier (max <= {_MAX_QUANT_REP})")
                    kind = "optional" if (lo == 0 and hi == 1) else ("bounded_gt1" if hi > 1 else "bounded_1")
        if kind is not None and self._peek() in ("?", "+"):
            self.pos += 1
        return ("unbounded" if kind == "zero_or_more" else kind), nullable

def validate_regex(pattern: str) -> re.Pattern[str]:
    if not isinstance(pattern, str) or not pattern: raise NaruValidationError("Regex pattern must be non-empty")
    if len(pattern) > MAX_REGEX_LEN: raise NaruValidationError(f"Regex pattern exceeds max length ({MAX_REGEX_LEN} chars)")
    try:
        compiled = re.compile(pattern)
    except re.error as exc:
        raise NaruValidationError(f"Invalid regex syntax: {exc}") from exc
    _RegexParser(pattern).parse()
    for probe in ADVERSARIAL_PROBES:
        t0 = time.perf_counter()
        compiled.search(probe)
        elapsed = time.perf_counter() - t0
        if elapsed > REGEX_PROBE_TIMEOUT_SEC:
            raise NaruValidationError(f"Unsafe regex rejected by timing guard ({elapsed:.3f}s)")
    return compiled

def _cache_db_path(root: Path | None = None) -> Path:
    base = Path.home() / ".cache" / "naru"
    return (base / "meta.sqlite") if root is None else (base / f"meta_{hashlib.sha256(str(root.resolve()).encode('utf-8')).hexdigest()[:16]}.sqlite")

def _file_sha8(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(65536), b""): h.update(chunk)
    return h.hexdigest()[:8]

def _open_cache_db(root: Path | None = None) -> sqlite3.Connection:
    db_path = _cache_db_path() if root is None else _cache_db_path(root)
    db_path.parent.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(str(db_path), timeout=2.0)
    try: os.chmod(db_path, 0o600)
    except OSError: pass
    return conn

_DAY_META_V2_DDL = (
    "CREATE TABLE IF NOT EXISTS day_meta_v2 ("
    "day TEXT, kfp TEXT, rules_sha8 TEXT, mtime_ns INTEGER, size_bytes INTEGER, sha8 TEXT, "
    "min_ts_ms INTEGER, max_ts_ms INTEGER, event_count INTEGER, uncl_count INTEGER, "
    "has_feedback INTEGER, skipped_lines INTEGER, tags_csv TEXT, kinds_csv TEXT, "
    "PRIMARY KEY (day, kfp, rules_sha8))"
)

def _rules_sha8(compiled_rules: list[tuple[dict[str, Any], re.Pattern[str] | None]] | None) -> str:
    if not compiled_rules: return "norules"
    canon = json.dumps([r for r, _ in compiled_rules], sort_keys=True, ensure_ascii=False, separators=(",", ":"))
    return hashlib.sha256(canon.encode("utf-8")).hexdigest()[:8]

def _kfp_for_keyring(keyring: list[tuple[bytes, bytes, bytes]]) -> str:
    return compute_key_fingerprint(keyring[0][0]) if keyring else "plain"

def _bound_ms(bound: tuple[str, Any] | None, is_until: bool, target_tz: dt.tzinfo | None) -> int | None:
    if bound is None: return None
    k, v = bound
    if k == "instant_ms": return int(v)
    tz = target_tz if target_tz is not None else dt.timezone(dt.timedelta(hours=-12 if is_until else 14))
    d = v + dt.timedelta(days=1) if is_until else v
    return int(dt.datetime(d.year, d.month, d.day, tzinfo=tz).timestamp() * 1000) - (1 if is_until else 0)

def _bound_to_date(bound: tuple[str, Any] | None, target_tz: dt.tzinfo | None = None) -> dt.date | None:
    if bound is None:
        return None
    tz = target_tz if target_tz is not None else _local_tz()
    return bound[1] if bound[0] == "date" else dt.datetime.fromtimestamp(bound[1] / 1000.0, tz=tz).date()

def iter_event_files(
    root: Path, since_bound: tuple[str, Any] | None = None,
    until_bound: tuple[str, Any] | None = None, target_tz: dt.tzinfo | None = None,
) -> list[Path]:
    if not root.exists(): return []
    min_d, max_d = _bound_to_date(since_bound, target_tz), _bound_to_date(until_bound, target_tz)
    lo, hi = ((min_d - dt.timedelta(days=2)) if min_d else None), ((max_d + dt.timedelta(days=2)) if max_d else None)
    files: list[Path] = []
    for month_dir in sorted(root.iterdir()):
        events_dir = month_dir / "events"
        if not (month_dir.is_dir() and MONTH_DIR_PATTERN.match(month_dir.name) and events_dir.is_dir()):
            continue
        for p in sorted(events_dir.iterdir()):
            m = _ISO_DATE_PREFIX_RE.match(p.name) if p.is_file() else None
            if not m:
                continue
            try:
                fday = dt.date.fromisoformat(m.group(1))
            except ValueError:
                continue
            if not ((lo and fday < lo) or (hi and fday > hi)):
                files.append(p)
    return files

def _record_skip(skip_stats: dict[str, Any], file_name: str, reason: str) -> None:
    skip_stats["skipped_lines"] = int(skip_stats.get("skipped_lines", 0)) + 1
    by_file: dict[str, dict[str, Any]] = skip_stats.setdefault("_by_file", {})
    rec = by_file.get(file_name)
    if rec is None: by_file[file_name] = {"file": file_name, "skipped": 1, "reason": reason}
    else: rec["skipped"] += 1; rec["reason"] = reason

def _finalize_skip_stats(skip_stats: dict[str, Any]) -> dict[str, Any]:
    by_file = skip_stats.pop("_by_file", {})
    return {"skipped_lines": int(skip_stats.get("skipped_lines", 0)), "failed_files": list(by_file.values())[:50], "ok_lines": int(skip_stats.get("ok_lines", 0))}

def _iter_jsonl_entries(
    jsonl_path: Path, k_enc: bytes | list[bytes] | None, strict_encrypted: bool = False,
    strict: bool = True, skip_stats: dict[str, Any] | None = None,
) -> Iterator[tuple[str, str, str, int, dict[str, Any]]]:
    k_encs, fail_fast, fname = _normalize_k_encs(k_enc), (strict or strict_encrypted or skip_stats is None), jsonl_path.name
    try:
        with jsonl_path.open("r", encoding="utf-8") as fh:
            for line_no, raw_line in enumerate(fh, start=1):
                stripped = raw_line.strip()
                if not stripped: continue
                try: obj = json.loads(stripped)
                except json.JSONDecodeError as exc:
                    if fail_fast: raise NaruCryptoError(f"Invalid JSON at {jsonl_path}:{line_no}: {exc}") from exc
                    _record_skip(skip_stats, fname, "invalid_json"); continue  # type: ignore[arg-type]
                try: mode = classify_line(obj)
                except NaruCryptoError:
                    if fail_fast: raise
                    _record_skip(skip_stats, fname, "malformed_envelope"); continue  # type: ignore[arg-type]
                if mode == "encrypted":
                    if not k_encs: raise NaruCryptoError(f"Encrypted line at {jsonl_path}:{line_no} requires valid NARU_KEY")
                    try: inner = decrypt_line_with_keyring(obj, k_encs)
                    except NaruCryptoError:
                        if fail_fast: raise
                        _record_skip(skip_stats, fname, "decrypt_failed"); continue  # type: ignore[arg-type]
                    if skip_stats is not None: skip_stats["ok_lines"] = int(skip_stats.get("ok_lines", 0)) + 1
                    yield (stripped, mode, str(obj["id"]), int(obj["ts_ms"]), inner)
                else:
                    if strict_encrypted: raise NaruCryptoError(f"Plaintext line rejected under --strict-encrypted at {jsonl_path}:{line_no}")
                    ts_val = obj.get("ts_ms")
                    if not isinstance(ts_val, int) or isinstance(ts_val, bool):
                        if fail_fast: raise NaruCryptoError(f"Plaintext line missing integer ts_ms at {jsonl_path}:{line_no}")
                        _record_skip(skip_stats, fname, "invalid_ts"); continue  # type: ignore[arg-type]
                    if skip_stats is not None: skip_stats["ok_lines"] = int(skip_stats.get("ok_lines", 0)) + 1
                    yield (stripped, mode, str(obj.get("id", "")), ts_val, obj)
    except (OSError, UnicodeDecodeError) as exc:
        if fail_fast: raise NaruCryptoError(f"Failed reading {jsonl_path}: {exc}") from exc
        _record_skip(skip_stats, fname, "read_error")  # type: ignore[arg-type]

def _read_jsonl_entries(jsonl_path: Path, k_enc: bytes | list[bytes] | None, strict_encrypted: bool = False) -> list[tuple[str, str, str, int, dict[str, Any]]]:
    return list(_iter_jsonl_entries(jsonl_path, k_enc, strict_encrypted))

def read_jsonl_events(jsonl_path: Path, k_enc: bytes | list[bytes] | None, strict_encrypted: bool = False) -> list[tuple[str, str, int, dict[str, Any]]]:
    return [(mode, eid, ts_ms, inner) for _, mode, eid, ts_ms, inner in _iter_jsonl_entries(jsonl_path, k_enc, strict_encrypted)]

def _iter_archive_events(
    root: Path, k_enc: bytes | list[bytes] | None, since_bound: tuple[str, Any] | None = None,
    until_bound: tuple[str, Any] | None = None, strict_encrypted: bool = False, no_cache: bool = True,
    strict: bool = False, target_tz: dt.tzinfo | None = None, kfp: str = "plain",
    compiled_rules: list[tuple[dict[str, Any], re.Pattern[str] | None]] | None = None,
    required_tag: str | None = None, only_feedback: bool = False,
    require_no_feedback_on_skip: bool = False, cache_meta_out: dict[str, int] | None = None,
) -> tuple[list[tuple[str, dict[str, Any]]], int, dict[str, Any]]:
    matched, cache_hits = [], 0
    skip_stats: dict[str, Any] = {"skipped_lines": 0, "ok_lines": 0, "_by_file": {}}
    fail_fast, rules_hash = (strict or strict_encrypted), _rules_sha8(compiled_rules)
    lo_ms, hi_ms = _bound_ms(since_bound, False, target_tz), _bound_ms(until_bound, True, target_tz)
    use_cache, conn = (not no_cache and not fail_fast), None
    if use_cache:
        try:
            conn = _open_cache_db(root)
            conn.execute(_DAY_META_V2_DDL)
        except Exception: conn = None
    try:
        for jsonl_file in iter_event_files(root, since_bound, until_bound, target_tz):
            st, day, hit, row = jsonl_file.stat(), jsonl_file.stem, False, None
            if conn is not None:
                try:
                    row = conn.execute("SELECT mtime_ns, size_bytes, sha8, min_ts_ms, max_ts_ms, event_count, uncl_count, has_feedback, skipped_lines, tags_csv FROM day_meta_v2 WHERE day=? AND kfp=? AND rules_sha8=?", (day, kfp, rules_hash)).fetchone()
                    hit = row is not None and ((row[0] == st.st_mtime_ns and row[1] == st.st_size) or (row[1] == st.st_size and row[2] == _file_sha8(jsonl_file)))
                except Exception: row, hit = None, False
            if hit and row is not None:
                _, _, _, min_ts, max_ts, ev_cnt, c_uncl, c_fb, c_skip, tags_csv = row
                out_rng = (lo_ms is not None and max_ts < lo_ms) or (hi_ms is not None and min_ts > hi_ms)
                skip_empty, skip_fb = (ev_cnt == 0), (only_feedback and c_fb == 0)
                tags_set = set(tags_csv.split(",")) if tags_csv else set()
                skip_tag = required_tag is not None and required_tag not in tags_set and (not require_no_feedback_on_skip or c_fb == 0)
                if skip_empty or out_rng or skip_fb or skip_tag:
                    cache_hits += 1
                    skip_stats["ok_lines"] += int(ev_cnt)
                    skip_stats["skipped_lines"] += int(c_skip)
                    if skip_tag and not (skip_empty or out_rng) and cache_meta_out is not None:
                        cache_meta_out["uncl_count"] = cache_meta_out.get("uncl_count", 0) + int(c_uncl)
                    continue
            b_ok, b_skip = int(skip_stats["ok_lines"]), int(skip_stats["skipped_lines"])
            f_min, f_max, f_uncl, f_fb, f_tags, f_kinds = None, None, 0, 0, set(), set()
            for _, _, event_id, ts_ms, inner in _iter_jsonl_entries(
                jsonl_file, k_enc, strict_encrypted=strict_encrypted, strict=fail_fast, skip_stats=skip_stats,
            ):
                f_min = ts_ms if f_min is None or ts_ms < f_min else f_min
                f_max = ts_ms if f_max is None or ts_ms > f_max else f_max
                kind_s = str(inner.get("kind") or "")
                if kind_s and TAG_PATTERN.match(kind_s): f_kinds.add(kind_s)
                tag_eff = resolve_event_tag(inner, compiled_rules)[1] if compiled_rules else str(inner.get("tag") or "unclassified")
                if tag_eff == "unclassified" or TAG_PATTERN.match(tag_eff): f_tags.add(tag_eff)
                if kind_s == "tag_feedback": f_fb = 1
                elif kind_s not in _EXEMPT_RULE_KINDS and tag_eff == "unclassified": f_uncl += 1
                if event_in_range(inner, since_bound, until_bound, target_tz):
                    matched.append((event_id, inner))
            f_ok, f_skip = int(skip_stats["ok_lines"]) - b_ok, int(skip_stats["skipped_lines"]) - b_skip
            if conn is not None and not (hit and row is not None and row[0] == st.st_mtime_ns and row[1] == st.st_size) and (f_ok > 0 or f_skip == 0):
                try:
                    conn.execute("INSERT OR REPLACE INTO day_meta_v2 (day, kfp, rules_sha8, mtime_ns, size_bytes, sha8, min_ts_ms, max_ts_ms, event_count, uncl_count, has_feedback, skipped_lines, tags_csv, kinds_csv) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        (day, kfp, rules_hash, st.st_mtime_ns, st.st_size, _file_sha8(jsonl_file), int(f_min or 0), int(f_max or 0), f_ok, f_uncl, f_fb, f_skip, ",".join(sorted(f_tags)), ",".join(sorted(f_kinds))))
                    conn.commit()
                except Exception: pass
    finally:
        if conn is not None: conn.close()
    summary = _finalize_skip_stats(skip_stats)
    if summary["ok_lines"] == 0 and summary["skipped_lines"] > 0:
        raise NaruCryptoError(f"All {summary['skipped_lines']} line(s) failed to decrypt/parse; verify NARU_KEY / NARU_KEYRING")
    return matched, cache_hits, summary

def rules_file_path(root: Path) -> Path:
    return root / "rules" / "ai_rules.json.naru"

def phone_overrides_file_path(root: Path) -> Path:
    return root / "rules" / "phone_overrides.json.naru"

def _load_single_encrypted_json(path: Path, k_encs: list[bytes], label: str) -> dict[str, Any]:
    try: lines = [ln.strip() for ln in path.read_text(encoding="utf-8").splitlines() if ln.strip()]
    except (OSError, UnicodeDecodeError) as exc: raise NaruCryptoError(f"Failed reading {label} {path}: {exc}") from exc
    if len(lines) != 1: raise NaruCryptoError(f"{label} must contain exactly 1 encrypted envelope line (got {len(lines)})")
    try: envelope = json.loads(lines[0])
    except json.JSONDecodeError as exc: raise NaruCryptoError(f"Corrupt {label} JSON at {path}: {exc}") from exc
    if classify_line(envelope) != "encrypted": raise NaruCryptoError(f"{label} must be an encrypted envelope")
    if not k_encs: raise NaruCryptoError(f"Encrypted {path.name} requires valid NARU_KEY")
    return decrypt_line_with_keyring(envelope, k_encs)

def load_rulebook(root: Path, k_enc: bytes | list[bytes] | None) -> dict[str, Any]:
    path = rules_file_path(root)
    if not path.is_file(): return {"ts_ms": 0, "version": 1, "applied_feedback_ids": [], "rules": []}
    inner = _load_single_encrypted_json(path, _normalize_k_encs(k_enc), "Rulebook")
    inner["rules"] = inner["rules"] if isinstance(inner.get("rules"), list) else []
    inner["applied_feedback_ids"] = inner["applied_feedback_ids"] if isinstance(inner.get("applied_feedback_ids"), list) else []
    return inner

def save_rulebook(root: Path, rulebook: dict[str, Any], k_enc: bytes, k_mac: bytes) -> Path:
    payload = {
        "ts_ms": int(time.time() * 1000), "version": 1,
        "applied_feedback_ids": list(dict.fromkeys(str(x) for x in rulebook.get("applied_feedback_ids", []))),
        "rules": list(rulebook.get("rules", [])),
    }
    target = rules_file_path(root)
    atomic_write_text(target, encrypt_line(payload, compute_event_id("rules:v1:ai_rules", k_mac), k_enc) + "\n")
    return target

def load_phone_overrides(root: Path, k_encs: list[bytes]) -> dict[str, Any] | None:
    path = phone_overrides_file_path(root)
    return _load_single_encrypted_json(path, k_encs, "phone_overrides") if path.is_file() else None

def project_phone_overrides(
    root: Path, rules: list[dict[str, Any]], k_enc: bytes,
    k_encs: list[bytes] | None = None, approve_ignore: bool = False,
) -> dict[str, Any]:
    """Project non-regex, non-contains active rules into phone_overrides.json.naru (r+b in-place)."""
    target, prev_rev = phone_overrides_file_path(root), 0
    if target.is_file():
        try:
            prev = load_phone_overrides(root, k_encs if k_encs else [k_enc])
            if isinstance(prev, dict) and type(prev.get("rev")) is int:
                prev_rev = max(0, prev["rev"])
        except Exception:
            prev_rev = 0
    now_ms, by_key = int(time.time() * 1000), {}
    for rule in rules:
        if (rule.get("pattern") or "") or (rule.get("contains") or ""): continue
        pkg = sanitize_key_part(rule.get("pkg"))
        if not pkg or pkg == "*": continue
        ch, sender, tag = sanitize_key_part(rule.get("channel_id")), sanitize_key_part(rule.get("sender")), str(rule.get("tag") or "").strip()
        if not TAG_PATTERN.match(tag) or (not approve_ignore and is_protected_ignore(pkg, ch, sender, tag)): continue
        if (not ch or ch == "*") and (sender and sender != "*"): continue
        k = normalized_group_key(pkg, ch, sender) if (ch and ch != "*" and sender and sender != "*") else (normalized_group_key(pkg, ch, "*") if (ch and ch != "*") else normalized_group_key(pkg, "*", "*"))
        if len(k) > 256 or k.count("|") != 2: continue
        rank, ts_u = rule_specificity(rule)[0], int(rule.get("created_ms") or now_ms)
        if k not in by_key or rank >= by_key[k][0]:
            by_key[k] = (rank, {"k": k, "t": tag, "u": ts_u, "d": False})
    entries = [p[1] for p in sorted(by_key.values(), key=lambda p: (-p[0], -p[1]["u"], p[1]["k"]))[:PHONE_OVERRIDES_MAX_ENTRIES]]
    next_rev = prev_rev + 1
    payload = {"ts_ms": now_ms, "rev": next_rev, "entries": entries}
    while entries and len(one_line_json(payload).encode("utf-8")) > PHONE_OVERRIDES_MAX_BYTES:
        entries.pop()
        payload = {"ts_ms": now_ms, "rev": next_rev, "entries": entries}
    in_place = write_bytes_in_place_or_create(target, (encrypt_line(payload, PHONE_OVERRIDES_ID, k_enc) + "\n").encode("utf-8"))
    return {"path": str(target), "rev": next_rev, "entries": len(entries), "bytes": len(one_line_json(payload).encode("utf-8")), "in_place": in_place}

def compile_rule(rule: dict[str, Any]) -> tuple[dict[str, Any], re.Pattern[str] | None]:
    pat_str = rule.get("pattern") or ""
    return rule, validate_regex(pat_str) if pat_str else None

def event_matches_rule(event: dict[str, Any], rule: dict[str, Any], compiled_pattern: re.Pattern[str] | None = None) -> bool:
    pkg_m, chan_m, sender_m = (rule.get("pkg") or "").strip(), (rule.get("channel_id") or "").strip(), (rule.get("sender") or "").strip()
    contains_m, pat_m = rule.get("contains") or "", rule.get("pattern") or ""
    eff_pkg, eff_chan, eff_sender = ("" if pkg_m == "*" else pkg_m), ("" if chan_m == "*" else chan_m), ("" if sender_m == "*" else sender_m)
    if not any((eff_pkg, eff_chan, eff_sender, contains_m, pat_m)): return False
    if (eff_pkg and (event.get("pkg") or "") != eff_pkg) or (eff_chan and (event.get("channel_id") or "") != eff_chan) or (eff_sender and (event.get("sender") or "") != eff_sender): return False
    if contains_m or pat_m:
        hay = f"{event.get('title') or ''}\n{event.get('body') or ''}"
        if contains_m and contains_m.casefold() not in hay.casefold(): return False
        if pat_m and not (compiled_pattern if compiled_pattern is not None else validate_regex(pat_m)).search(hay): return False
    return True

def _discover_custom_tags(root: Path, k_encs: list[bytes]) -> list[str]:
    if not root.exists() or not k_encs: return []
    found: set[str] = set()
    for loader, key, field in ((load_rulebook, "rules", "tag"), (load_phone_overrides, "entries", "t")):
        try:
            obj = loader(root, k_encs)
            for item in (obj.get(key, []) if isinstance(obj, dict) else []):
                t = str(item.get(field) or "").strip() if isinstance(item, dict) and not item.get("d") else ""
                if t and t != "unclassified" and t not in DEFAULT_TAGS and TAG_PATTERN.match(t): found.add(t)
        except Exception: pass
    return sorted(found)

def resolve_event_tag(event: dict[str, Any], compiled_rules: list[tuple[dict[str, Any], re.Pattern[str] | None]]) -> tuple[str, str, str]:
    tag_dev = str(event.get("tag") or "unclassified")
    if event.get("kind") in _EXEMPT_RULE_KINDS: return tag_dev, tag_dev, "tag_device"
    if event.get("tag_source") == "user_pin" or event.get("pinned") is True: return tag_dev, tag_dev, "user_pin"
    dev_src = "device_override" if (tag_dev != "unclassified" and tag_dev not in DEFAULT_TAGS) else "tag_device"
    best_rank, best_tag, best_src = 0, tag_dev, dev_src
    for rule, cpat in compiled_rules:
        if not event_matches_rule(event, rule, cpat): continue
        rank, src = rule_specificity(rule)
        if rank >= best_rank:
            best_rank, best_tag, best_src = rank, str(rule["tag"]), src
    return tag_dev, best_tag, best_src

def apply_rules_to_event(event: dict[str, Any], compiled_rules: list[tuple[dict[str, Any], re.Pattern[str] | None]]) -> str:
    return resolve_event_tag(event, compiled_rules)[1]

def _event_view(event_id: str, inner: dict[str, Any]) -> dict[str, Any]:
    view = dict(inner)
    if event_id: view["id"] = event_id
    return view

def _sender_shape(sender: str | None) -> str:
    s = sanitize_key_part(sender)
    if not s: return ""
    return "<NUM>" if (sum(1 for c in s if c.isdigit()) >= 4 and _NUMERIC_SENDER_RE.match(s)) else _clip_text(s, 40)

def _apply_retroactive_streaming(
    root: Path, rules: list[dict[str, Any]], k_enc: bytes | None,
    k_encs: list[bytes], force_today: bool, dry_run: bool, target_tz: dt.tzinfo | None = None,
) -> tuple[int, int, int]:
    tz, event_files = (target_tz if target_tz is not None else _local_tz()), iter_event_files(root, target_tz=target_tz)
    today_name = f"{dt.datetime.now(tz=tz).date().isoformat()}.jsonl"
    if not dry_run and not force_today and any(p.name == today_name for p in event_files):
        raise NaruValidationError(f"Refusing --retroactive on today's event file ({today_name}); pass --force-today to override")
    compiled_rules, matched, updated, updated_files = [compile_rule(r) for r in rules], 0, 0, 0
    for jsonl_file in event_files:
        file_changed, tmp_path, fout = False, None, None
        try:
            if not dry_run:
                fd, tmp_name = tempfile.mkstemp(prefix=f".{jsonl_file.name}.", suffix=".tmp", dir=str(jsonl_file.parent))
                tmp_path, fout = Path(tmp_name), os.fdopen(fd, "w", encoding="utf-8", newline="\n")
            for raw_ln, mode, event_id, _, inner in _iter_jsonl_entries(jsonl_file, k_encs if k_encs else k_enc, strict=True):
                if inner.get("kind") not in _EXEMPT_RULE_KINDS:
                    tag_dev, tag_eff, tag_src = resolve_event_tag(inner, compiled_rules)
                    matched += 1 if tag_src not in ("tag_device", "device_override") else 0
                    if tag_eff != tag_dev:
                        updated += 1
                        if fout is not None:
                            mod, file_changed = dict(inner, tag=tag_eff), True
                            fout.write((encrypt_line(mod, event_id, k_enc) if mode == "encrypted" else one_line_json(mod)) + "\n"); continue  # type: ignore[arg-type]
                if fout is not None: fout.write(raw_ln + "\n")
            if fout is not None:
                fout.flush(); os.fsync(fout.fileno()); fout.close(); fout = None
                assert tmp_path is not None
                if file_changed: _replace_with_retry(tmp_path, jsonl_file); updated_files += 1
                else: tmp_path.unlink(missing_ok=True)
        except BaseException:
            if fout is not None: fout.close()
            if tmp_path is not None: tmp_path.unlink(missing_ok=True)
            raise
    return matched, updated, updated_files

def _is_agent(args: argparse.Namespace) -> bool:
    return bool(getattr(args, "agent", False) or getattr(args, "sub_agent", False))

def _emit_agent_ok(data: Any, next_cursor: str | None = None, truncated: bool = False, stats: dict[str, Any] | None = None) -> None:
    sys.stdout.write(one_line_json({"ok": True, "data": data, "next_cursor": next_cursor, "truncated": bool(truncated), "stats": stats or {}}) + "\n")

def _emit_error(exc: NaruError, agent: bool) -> None:
    if not agent: sys.stderr.write(f"error: {exc}\n"); return
    msg = str(exc)
    if "NARU_KEY" in msg or ("key" in msg.lower() and isinstance(exc, NaruCryptoError)): code, action = "KEY_ERROR", "Set NARU_KEY (or NARU_KEYRING) env var and run doctor --agent"
    elif isinstance(exc, NaruCryptoError): code, action = "CRYPTO_ERROR", "Verify NARU_KEY/NARU_KEYRING and archive integrity with doctor --agent"
    elif isinstance(exc, NaruValidationError): code, action = "VALIDATION_ERROR", "Check flags/payload against --schema and retry"
    else: code, action = "NARU_ERROR", "Run doctor --agent to inspect archive health"
    sys.stderr.write(one_line_json({"ok": False, "error": {"code": code, "message": msg, "next_action": action}}) + "\n")

def _build_schema_registry(custom_tags: list[str] | None = None) -> dict[str, Any]:
    ct = list(custom_tags or [])
    return {
        "schema_version": SCHEMA_VERSION, "kit_version": KIT_VERSION, "contract_version": 1,
        "builtin_tags": list(DEFAULT_TAGS), "custom_tags": ct, "tags": list(DEFAULT_TAGS) + ct, "tag_regex": TAG_PATTERN.pattern,
        "tag_sources": ["user_pin", "exact", "channel_any_sender", "pkg_any", "contains", "regex", "device_override", "tag_device"],
        "custom_tag_boundary": "Built-in tags are universal defaults; custom tags match tag_regex and live in user/AI rules only.",
        "protected_ignore_packages": sorted(PROTECTED_IGNORE_PACKAGES), "specificity_precedence": list(SPECIFICITY_ORDER),
        "phone_overrides": {"id": PHONE_OVERRIDES_ID, "max_entries": PHONE_OVERRIDES_MAX_ENTRIES, "max_bytes": PHONE_OVERRIDES_MAX_BYTES, "write_mode": "r+b_in_place"},
        "meta_file": "_meta.json",
        "error_codes": ["KEY_ERROR", "CRYPTO_ERROR", "VALIDATION_ERROR", "NARU_ERROR"],
        "commands": {
            "query": ["root", "since", "until", "tz", "tag", "app", "kind", "limit", "cursor", "fields", "max-body-chars", "max-output-bytes", "no-rules", "no-cache", "strict", "strict-encrypted", "json", "agent"],
            "cluster": ["root", "tag", "since", "until", "tz", "max-clusters", "max-output-bytes", "no-rules", "no-cache", "strict", "strict-encrypted", "json", "agent"],
            "pending-feedback": ["root", "since", "tz", "strict", "strict-encrypted", "no-cache", "json", "agent"],
            "add-rule": ["root", "tag", "pkg", "channel", "sender", "contains", "pattern", "feedback-id", "tz", "dry-run", "retroactive", "force-today", "approve-ignore", "agent"],
            "apply-rules": ["root", "batch", "tz", "dry-run", "retroactive", "force-today", "approve-ignore", "agent"],
            "list-rules": ["root", "json", "agent"], "delete-rule": ["root", "id", "dry-run", "approve-ignore", "agent"],
            "doctor": ["root", "no-cache", "agent"], "decrypt-audio": ["input", "output", "agent"], "rekey": ["root", "old-key", "replace-files", "dry-run", "agent"],
        },
    }

def _resolve_output_bounds(args: argparse.Namespace, agent: bool) -> int | None:
    return args.max_output_bytes if args.max_output_bytes is not None else (DEFAULT_AGENT_MAX_OUTPUT_BYTES if agent else None)

def _cap_by_bytes(items: list[dict[str, Any]], max_bytes: int | None, fields: list[str] | None = None) -> tuple[list[dict[str, Any]], int, bool, dict[str, Any] | None]:
    emitted, used, truncated, last_raw = [], 0, False, None
    for item in items:
        out_obj = {f: item.get(f) for f in fields} if fields else item
        size = len((one_line_json(out_obj) + "\n").encode("utf-8"))
        if max_bytes is not None and emitted and used + size > max_bytes: truncated = True; break
        emitted.append(out_obj); used += size; last_raw = item
    return emitted, used, truncated, last_raw

def _parse_cursor(cursor: str | None) -> tuple[int, str] | None:
    if not cursor: return None
    if ":" not in cursor: raise NaruValidationError("Invalid --cursor format (expected <ts_ms:id>)")
    ts_s, eid = cursor.split(":", 1)
    try: return int(ts_s), eid
    except ValueError as exc: raise NaruValidationError("Invalid --cursor timestamp (expected integer ts_ms)") from exc

def cmd_query(args: argparse.Namespace) -> int:
    root, keyring = Path(args.root), resolve_keyring(args.key)
    k_encs, kfp = [item[1] for item in keyring], _kfp_for_keyring(keyring)
    target_tz = _resolve_tz(getattr(args, "tz", None)) if getattr(args, "tz", None) else None
    since_b = parse_time_bound(args.since, is_until=False, target_tz=target_tz) if args.since else None
    until_b = parse_time_bound(args.until, is_until=True, target_tz=target_tz) if args.until else None
    cursor_val = _parse_cursor(args.cursor)
    fields = [f.strip() for f in args.fields.split(",") if f.strip()] if args.fields else None
    agent = _is_agent(args)
    if args.limit is not None and args.limit < 0: raise NaruValidationError("--limit must be >= 0")
    rulebook = load_rulebook(root, k_encs) if (not args.no_rules and rules_file_path(root).is_file()) else {}
    compiled_rules, applied_fb = [compile_rule(r) for r in rulebook.get("rules", [])], {str(x) for x in rulebook.get("applied_feedback_ids", [])}
    cache_meta: dict[str, int] = {"uncl_count": 0}
    raw_events, cache_hits, skip_info = _iter_archive_events(
        root, k_encs, since_b, until_b, args.strict_encrypted, args.no_cache,
        strict=bool(getattr(args, "strict", False)), target_tz=target_tz, kfp=kfp,
        compiled_rules=compiled_rules, required_tag=args.tag,
        require_no_feedback_on_skip=not args.no_rules, cache_meta_out=cache_meta,
    )
    results, needle, fb_cnt, uncl_cnt = [], (args.app.lower() if args.app else ""), 0, cache_meta["uncl_count"]
    for event_id, inner in raw_events:
        view = _event_view(event_id, inner)
        tag_dev, tag_eff, tag_src = resolve_event_tag(view, compiled_rules)
        view.update({"tag_device": tag_dev, "tag_effective": tag_eff, "tag_source": tag_src, "tag": tag_eff})
        if inner.get("kind") == "tag_feedback": fb_cnt += int(bool(event_id) and event_id not in applied_fb)
        elif inner.get("kind") not in _EXEMPT_RULE_KINDS and tag_eff == "unclassified": uncl_cnt += 1
        if (args.tag and tag_eff != args.tag) or (args.kind and view.get("kind") != args.kind):
            continue
        if needle and needle not in str(view.get("app", "")).lower() and needle not in str(view.get("pkg", "")).lower():
            continue
        if args.max_body_chars is not None and isinstance(view.get("body"), str):
            view["body"] = _clip_text(view["body"], args.max_body_chars)
        results.append(view)
    results.sort(key=lambda e: (int(e.get("ts_ms", 0)), str(e.get("id", ""))))
    if cursor_val is not None:
        results = [e for e in results if (int(e.get("ts_ms", 0)), str(e.get("id", ""))) > cursor_val]
    total_matched, lim_trunc = len(results), False
    if args.limit is not None and len(results) > args.limit:
        results, lim_trunc = results[: args.limit], True
    emitted, used_bytes, byte_trunc, last_raw = _cap_by_bytes(results, _resolve_output_bounds(args, agent), fields)
    truncated = lim_trunc or byte_trunc
    next_cursor = f"{last_raw['ts_ms']}:{last_raw.get('id', '')}" if (truncated and last_raw is not None) else None
    hint = f"Read AGENTS.md to auto-classify ({uncl_cnt} unclassified, {fb_cnt} feedback waiting): run cluster --tag unclassified --agent" if (not args.no_rules and ((not compiled_rules and (uncl_cnt > 0 or fb_cnt > 0)) or fb_cnt > 0 or uncl_cnt >= 10)) else None
    if agent:
        st = {
            "count": len(emitted), "total_matched": total_matched, "bytes": used_bytes, "cache_hits": cache_hits,
            "skipped_lines": skip_info["skipped_lines"], "failed_files": skip_info["failed_files"],
        }
        if hint: st["hint"] = hint
        _emit_agent_ok(emitted, next_cursor=next_cursor, truncated=truncated, stats=st)
        return EXIT_OK
    if skip_info["skipped_lines"] > 0:
        sys.stderr.write(f"[naru] skipped {skip_info['skipped_lines']} line(s) across {len(skip_info['failed_files'])} file(s); run doctor --agent\n")
    if hint: sys.stderr.write(f"[naru] {hint}\n")
    for out_obj in emitted:
        preview = f"{out_obj.get('title') or ''}: {out_obj.get('body') or ''}".strip(": ")
        sys.stdout.write(one_line_json(out_obj) + "\n" if args.json else f"[{out_obj.get('iso_time', str(out_obj.get('ts_ms', '')))}] [{out_obj.get('tag', 'unclassified')}] ({out_obj.get('kind', '')}) {out_obj.get('app') or out_obj.get('pkg') or '-'} | {out_obj.get('sender') or '-'} | {preview}\n")
    return EXIT_OK

def cmd_cluster(args: argparse.Namespace) -> int:
    root, keyring = Path(args.root), resolve_keyring(args.key)
    k_encs, kfp = [item[1] for item in keyring], _kfp_for_keyring(keyring)
    target_tz = _resolve_tz(getattr(args, "tz", None)) if getattr(args, "tz", None) else None
    since_b = parse_time_bound(args.since, is_until=False, target_tz=target_tz) if args.since else None
    until_b = parse_time_bound(args.until, is_until=True, target_tz=target_tz) if args.until else None
    agent = _is_agent(args)
    rulebook = load_rulebook(root, k_encs) if rules_file_path(root).is_file() else {"rules": [], "applied_feedback_ids": []}
    compiled_rules = [] if args.no_rules else [compile_rule(r) for r in rulebook.get("rules", [])]
    applied_fb = {str(x) for x in rulebook.get("applied_feedback_ids", [])}
    raw_events, cache_hits, skip_info = _iter_archive_events(
        root, k_encs, since_b, until_b, args.strict_encrypted, args.no_cache,
        strict=bool(getattr(args, "strict", False)), target_tz=target_tz, kfp=kfp,
        compiled_rules=compiled_rules, required_tag=args.tag or None, require_no_feedback_on_skip=True,
    )
    fb_by_pc: dict[tuple[str, str], list[str]] = {}
    clusters: dict[tuple[str, str, str], dict[str, Any]] = {}
    for event_id, inner in raw_events:
        if inner.get("kind") == "tag_feedback":
            if event_id and event_id not in applied_fb:
                fb = inner.get("feedback") if isinstance(inner.get("feedback"), dict) else {}
                fb_by_pc.setdefault((sanitize_key_part(fb.get("pkg", inner.get("pkg"))), sanitize_key_part(fb.get("channel_id", inner.get("channel_id")))), []).append(event_id)
            continue
        if inner.get("kind") in _EXEMPT_RULE_KINDS:
            continue
        tag_eff = resolve_event_tag(inner, compiled_rules)[1] if compiled_rules else str(inner.get("tag") or "unclassified")
        if args.tag and tag_eff != args.tag:
            continue
        pkg, ch, sshape, ts_ms = sanitize_key_part(inner.get("pkg")), sanitize_key_part(inner.get("channel_id")), _sender_shape(inner.get("sender")), int(inner.get("ts_ms", 0))
        entry = clusters.get((pkg, ch, sshape))
        if entry is None:
            scope = "exact" if sshape not in ("", "<NUM>") else ("channel_any_sender" if ch else "pkg_any")
            entry = {"pkg": pkg, "channel_id": ch, "sender_shape": sshape, "count": 0, "first_ts": ts_ms, "last_ts": ts_ms, "sample_titles": [], "sample_bodies": [], "suggested_scope": scope, "pending_feedback_ids": []}
            clusters[(pkg, ch, sshape)] = entry
        entry["count"], entry["first_ts"], entry["last_ts"] = entry["count"] + 1, min(entry["first_ts"], ts_ms), max(entry["last_ts"], ts_ms)
        title, body = _clip_text(str(inner.get("title") or "").strip(), 80), _clip_text(str(inner.get("body") or "").strip(), 120)
        if title and title not in entry["sample_titles"] and len(entry["sample_titles"]) < 2:
            entry["sample_titles"].append(title)
        if body and body not in entry["sample_bodies"] and len(entry["sample_bodies"]) < 2:
            entry["sample_bodies"].append(body)
    digest_list = [dict(it, pending_feedback_ids=fb_by_pc.get((it["pkg"], it["channel_id"]), [])) for it in clusters.values()]
    digest_list.sort(key=lambda c: (-c["count"], -c["last_ts"]))
    total_clusters, lim_trunc = len(digest_list), False
    if args.max_clusters is not None and len(digest_list) > args.max_clusters:
        digest_list, lim_trunc = digest_list[: args.max_clusters], True
    emitted, used_bytes, byte_trunc, _ = _cap_by_bytes(digest_list, _resolve_output_bounds(args, agent))
    if agent:
        _emit_agent_ok(emitted, truncated=(lim_trunc or byte_trunc), stats={
            "clusters": len(emitted), "total_clusters": total_clusters, "bytes": used_bytes, "cache_hits": cache_hits,
            "skipped_lines": skip_info["skipped_lines"], "failed_files": skip_info["failed_files"],
        })
        return EXIT_OK
    if skip_info["skipped_lines"] > 0:
        sys.stderr.write(f"[naru] skipped {skip_info['skipped_lines']} line(s) across {len(skip_info['failed_files'])} file(s); run doctor --agent\n")
    for item in emitted:
        sys.stdout.write(one_line_json(item) + "\n" if args.json else f"{item['count']:4d} | {item['pkg']}|{item['channel_id']}|{item['sender_shape']} [{item['suggested_scope']}] {item['sample_titles'][:1]}\n")
    return EXIT_OK

def cmd_decrypt_audio(args: argparse.Namespace) -> int:
    keyring = resolve_keyring(args.key)
    if not keyring: raise NaruCryptoError("NARU_KEY is required for decrypt-audio")
    total = decrypt_audio_file(Path(args.input), Path(args.output), [item[1] for item in keyring])
    _emit_agent_ok({"output": args.output, "bytes": total}) if _is_agent(args) else sys.stdout.write(f"Decrypted {total} bytes -> {args.output}\n")
    return EXIT_OK

def cmd_pending_feedback(args: argparse.Namespace) -> int:
    root, keyring = Path(args.root), resolve_keyring(args.key)
    k_encs, kfp = [item[1] for item in keyring], _kfp_for_keyring(keyring)
    target_tz = _resolve_tz(getattr(args, "tz", None)) if getattr(args, "tz", None) else None
    since_b = parse_time_bound(args.since, is_until=False, target_tz=target_tz) if args.since else None
    applied = {str(x) for x in (load_rulebook(root, k_encs) if rules_file_path(root).is_file() else {}).get("applied_feedback_ids", [])}
    raw_events, cache_hits, skip_info = _iter_archive_events(
        root, k_encs, since_b, None, args.strict_encrypted, args.no_cache,
        strict=bool(getattr(args, "strict", False)), target_tz=target_tz, kfp=kfp, only_feedback=True,
    )
    pending = [_event_view(eid, inner) for eid, inner in raw_events if inner.get("kind") == "tag_feedback" and (not eid or eid not in applied)]
    pending.sort(key=lambda e: int(e.get("ts_ms", 0)))
    if _is_agent(args):
        _emit_agent_ok(pending, stats={
            "count": len(pending), "cache_hits": cache_hits,
            "skipped_lines": skip_info["skipped_lines"], "failed_files": skip_info["failed_files"],
        })
        return EXIT_OK
    if skip_info["skipped_lines"] > 0:
        sys.stderr.write(f"[naru] skipped {skip_info['skipped_lines']} line(s) across {len(skip_info['failed_files'])} file(s); run doctor --agent\n")
    for ev in pending:
        if args.json:
            sys.stdout.write(one_line_json(ev) + "\n")
        else:
            fb = ev.get("feedback") if isinstance(ev.get("feedback"), dict) else {}
            sys.stdout.write(f"{ev.get('id', '')} | {fb.get('pkg', ev.get('pkg', ''))} | {fb.get('channel_id', ev.get('channel_id', ''))} | {fb.get('sender', ev.get('sender', ''))} -> {fb.get('assigned_tag', ev.get('tag', ''))}\n")
    return EXIT_OK

def _validate_and_build_rule(spec: dict[str, Any], approve_ignore: bool, now_ms: int) -> dict[str, Any]:
    tag = validate_tag(str(spec.get("tag") or ""))
    pkg = str(spec.get("pkg") or "").strip()
    ch = str(spec.get("channel_id") if spec.get("channel_id") is not None else (spec.get("channel") or "")).strip()
    sender, contains, pattern = str(spec.get("sender") or "").strip(), str(spec.get("contains") or ""), str(spec.get("pattern") or "")
    if not any(("" if pkg == "*" else pkg, "" if ch == "*" else ch, "" if sender == "*" else sender, contains, pattern)):
        raise NaruValidationError("Rule requires at least one non-wildcard matcher: pkg, channel, sender, contains, or pattern")
    if not approve_ignore and is_protected_ignore(pkg, ch, sender, tag): raise NaruValidationError(f"Refusing tag='ignore' on protected SMS/telecom target ({pkg}|{ch}|{sender}) without --approve-ignore")
    if pattern: validate_regex(pattern)
    rule: dict[str, Any] = {"id": compute_rule_id(pkg, ch, sender, contains, pattern), "tag": tag, "pkg": pkg, "channel_id": ch, "sender": sender, "contains": contains, "pattern": pattern, "created_ms": now_ms}
    if spec.get("source") == "user_pin" or spec.get("pinned") is True:
        rule["source"] = "user_pin"
    return rule

def _upsert_rules(root: Path, specs: list[dict[str, Any]], args: argparse.Namespace) -> dict[str, Any]:
    now_ms = int(time.time() * 1000)
    built = [_validate_and_build_rule(s, args.approve_ignore, now_ms) for s in specs]
    feedback_ids = [str(s["feedback_id"]) for s in specs if s.get("feedback_id")]
    keyring = resolve_keyring(args.key)
    k_enc, k_mac, k_encs = (keyring[0][1], keyring[0][2], [i[1] for i in keyring]) if keyring else (None, None, [])
    if not args.dry_run and (k_enc is None or k_mac is None):
        raise NaruCryptoError("NARU_KEY is required to write encrypted rules/ai_rules.json.naru")
    rulebook = load_rulebook(root, k_encs) if rules_file_path(root).is_file() else {"ts_ms": 0, "version": 1, "applied_feedback_ids": [], "rules": []}
    existing = list(rulebook.get("rules", []))
    by_id = {str(r.get("id")): idx for idx, r in enumerate(existing)}
    added = dedup = 0
    for rule in built:
        if rule["id"] in by_id:
            existing[by_id[rule["id"]]] = rule
            dedup += 1
        else:
            by_id[rule["id"]] = len(existing)
            existing.append(rule)
            added += 1
    target_tz = _resolve_tz(getattr(args, "tz", None)) if getattr(args, "tz", None) else None
    matched, updated, updated_files = _apply_retroactive_streaming(root, existing, k_enc, k_encs, args.force_today, args.dry_run, target_tz) if (args.dry_run or args.retroactive) else (0, 0, 0)
    if args.dry_run:
        return {"dry_run": True, "rules_added": added, "rules_deduplicated": dedup, "rule": built[0] if len(built) == 1 else None, "rule_ids": [r["id"] for r in built], "matched_events": matched, "would_update_events": updated}
    assert k_enc is not None and k_mac is not None
    rulebook["rules"] = existing
    applied = list(rulebook.get("applied_feedback_ids", []))
    for fid in feedback_ids:
        if fid not in applied:
            applied.append(fid)
    rulebook["applied_feedback_ids"] = applied
    saved_path = save_rulebook(root, rulebook, k_enc, k_mac)
    proj = project_phone_overrides(root, existing, k_enc, k_encs, args.approve_ignore)
    return {"dry_run": False, "rule_id": built[0]["id"] if len(built) == 1 else None, "rule_ids": [r["id"] for r in built], "rules_added": added, "rules_deduplicated": dedup, "rules_path": str(saved_path), "phone_overrides": proj, "retroactive": bool(args.retroactive), "matched_events": matched, "updated_events": updated, "updated_files": updated_files}

def _emit_summary(args: argparse.Namespace, summary: dict[str, Any]) -> int:
    _emit_agent_ok(summary) if _is_agent(args) else sys.stdout.write(one_line_json(summary) + "\n")
    return EXIT_OK

def cmd_add_rule(args: argparse.Namespace) -> int:
    return _emit_summary(args, _upsert_rules(Path(args.root), [{"tag": args.tag, "pkg": args.pkg, "channel_id": args.channel, "sender": args.sender, "contains": args.contains, "pattern": args.pattern, "feedback_id": args.feedback_id}], args))

def cmd_apply_rules(args: argparse.Namespace) -> int:
    raw = sys.stdin.read() if args.batch == "-" else Path(args.batch).read_text(encoding="utf-8")
    try: parsed = json.loads(raw)
    except json.JSONDecodeError as exc: raise NaruValidationError(f"Invalid batch JSON: {exc}") from exc
    specs = parsed["rules"] if (isinstance(parsed, dict) and isinstance(parsed.get("rules"), list)) else (parsed if isinstance(parsed, list) else None)
    if not specs: raise NaruValidationError("Batch JSON must be a non-empty list or {'rules': [...]}")
    return _emit_summary(args, _upsert_rules(Path(args.root), specs, args))

def cmd_list_rules(args: argparse.Namespace) -> int:
    root, k_encs = Path(args.root), [item[1] for item in resolve_keyring(args.key)]
    rules = load_rulebook(root, k_encs).get("rules", []) if rules_file_path(root).is_file() else []
    rows = [dict(r, rank=rule_specificity(r)[0], specificity=rule_specificity(r)[1]) for r in rules]
    if _is_agent(args):
        _emit_agent_ok(rows, stats={"count": len(rows)})
        return EXIT_OK
    for r in rows:
        sys.stdout.write(one_line_json(r) + "\n" if args.json else f"{r.get('id', '')} | {r.get('specificity', '')} | {r.get('tag', '')} | {r.get('pkg', '')}|{r.get('channel_id', '')}|{r.get('sender', '')} contains={r.get('contains', '')!r} pattern={r.get('pattern', '')!r}\n")
    return EXIT_OK

def cmd_delete_rule(args: argparse.Namespace) -> int:
    root, keyring = Path(args.root), resolve_keyring(args.key)
    if not keyring: raise NaruCryptoError("NARU_KEY is required for delete-rule")
    k_enc, k_mac, k_encs = keyring[0][1], keyring[0][2], [i[1] for i in keyring]
    rulebook = load_rulebook(root, k_encs)
    rules, target_id = list(rulebook.get("rules", [])), args.id.strip()
    remaining = [r for r in rules if str(r.get("id")) != target_id]
    if len(remaining) == len(rules): raise NaruValidationError(f"Rule id not found: {target_id}")
    if args.dry_run: return _emit_summary(args, {"dry_run": True, "deleted_id": target_id, "remaining_rules": len(remaining)})
    rulebook["rules"] = remaining
    saved_path = save_rulebook(root, rulebook, k_enc, k_mac)
    return _emit_summary(args, {"dry_run": False, "deleted_id": target_id, "remaining_rules": len(remaining), "rules_path": str(saved_path), "phone_overrides": project_phone_overrides(root, remaining, k_enc, k_encs, args.approve_ignore)})

def _probe_sample_decrypt(files: list[Path], k_encs: list[bytes], max_lines: int = 5) -> dict[str, Any]:
    if not files: return {"checked": 0, "ok": 0, "failed": 0, "status": "no_events"}
    if not k_encs: return {"checked": 0, "ok": 0, "failed": 0, "status": "no_key"}
    checked = ok = failed = 0
    for fpath in reversed(files[-2:]):
        if checked >= max_lines: break
        try:
            with fpath.open("r", encoding="utf-8") as fh:
                for raw in fh:
                    if checked >= max_lines: break
                    s = raw.strip()
                    if not s: continue
                    checked += 1
                    try:
                        obj = json.loads(s)
                        if classify_line(obj) == "encrypted": decrypt_line_with_keyring(obj, k_encs)
                        ok += 1
                    except Exception: failed += 1
        except (OSError, UnicodeDecodeError): checked += 1; failed += 1
    return {"checked": checked, "ok": ok, "failed": failed, "status": "no_events" if checked == 0 else ("ok" if failed == 0 else ("failed" if ok == 0 else "partial"))}

def cmd_doctor(args: argparse.Namespace) -> int:
    root, keyring, key_valid, kfp, key_err = Path(args.root), [], False, None, None
    try:
        keyring = resolve_keyring(args.key)
        if keyring: key_valid, kfp = True, compute_key_fingerprint(keyring[0][0])
    except NaruCryptoError as exc: key_err = str(exc)
    k_encs, r_path, po_path = [i[1] for i in keyring], rules_file_path(root), phone_overrides_file_path(root)
    rule_count, rules_err = None, None
    if r_path.is_file():
        try: rule_count = len(load_rulebook(root, k_encs).get("rules", []))
        except NaruCryptoError as exc: rules_err = str(exc)
    po_status: dict[str, Any] = {"exists": po_path.is_file(), "valid": False, "rev": None, "entry_count": None, "bytes": 0}
    if po_path.is_file():
        try:
            po_status["bytes"] = po_path.stat().st_size
            po_inner = load_phone_overrides(root, k_encs)
            if isinstance(po_inner, dict):
                po_status.update({"valid": True, "rev": po_inner.get("rev"), "entry_count": len(po_inner.get("entries", [])) if isinstance(po_inner.get("entries"), list) else 0})
        except Exception as exc:
            po_status["error"] = str(exc)
    files, cache_path = iter_event_files(root), _cache_db_path(root)
    sample_decrypt = _probe_sample_decrypt(files, k_encs, max_lines=5)
    meta_path, meta_info = root / "_meta.json", None
    if meta_path.is_file():
        try:
            parsed_meta = json.loads(meta_path.read_text(encoding="utf-8"))
            if isinstance(parsed_meta, dict):
                meta_info = {k: parsed_meta.get(k) for k in ("format_version", "kit_version", "connector", "kfp", "updated_ms")}
        except Exception:
            meta_info = {"error": "invalid_json"}
    next_actions: list[str] = []
    if sample_decrypt["status"] in ("failed", "partial"): next_actions.append("Verify NARU_KEY / NARU_KEYRING for recent event archive")
    if key_valid and (not r_path.is_file() or (rule_count or 0) == 0):
        next_actions.extend(["Read AGENTS.md for Naru's 3-step self-improvement loop", "Run: python tools/naru_read.py cluster --root <archive> --tag unclassified --agent"])
    custom_tags = _discover_custom_tags(root, k_encs)
    report = {
        "root": str(root), "kit_version": KIT_VERSION, "schema_version": SCHEMA_VERSION,
        "builtin_tags": list(DEFAULT_TAGS), "custom_tags": custom_tags,
        "key_valid": key_valid, "kfp": kfp, "keyring_count": len(keyring), "key_error": key_err,
        "sample_decrypt": sample_decrypt, "meta": meta_info,
        "rules_exists": r_path.is_file(), "rule_count": rule_count, "rules_error": rules_err,
        "phone_overrides": po_status, "archive_days": len(files),
        "oldest_day": files[0].stem if files else None, "newest_day": files[-1].stem if files else None,
        "cache_path": str(cache_path), "cache_exists": cache_path.is_file(),
        "protocol_doc": str(root / "AGENTS.md") if (root / "AGENTS.md").is_file() else None, "next_actions": next_actions,
    }
    if _is_agent(args):
        _emit_agent_ok(report)
        return EXIT_OK
    sys.stdout.write(
        f"root            : {report['root']}\nversion         : kit/{KIT_VERSION} schema/{SCHEMA_VERSION}\n"
        f"key_valid       : {key_valid} (kfp={kfp}, keyring={len(keyring)})\n"
        f"sample_decrypt  : {sample_decrypt['status']} (ok={sample_decrypt['ok']}/{sample_decrypt['checked']}, failed={sample_decrypt['failed']})\n"
        f"rules           : exists={report['rules_exists']} count={rule_count}\n"
        f"phone_overrides : exists={po_status['exists']} valid={po_status['valid']} rev={po_status['rev']} entries={po_status['entry_count']} bytes={po_status['bytes']}\n"
        f"archive_days    : {len(files)} ({report['oldest_day']} .. {report['newest_day']})\n"
        f"cache           : {cache_path} (exists={report['cache_exists']})\n"
        + (f"custom_tags     : {', '.join(custom_tags)}\n" if custom_tags else "")
        + (f"next_actions    : {' | '.join(next_actions)}\n" if next_actions else "")
    )
    return EXIT_OK

def _commit_rekey_file(tmp_path: Path, dst: Path, replace_files: bool, in_place_default: bool = False) -> None:
    if replace_files: dst.unlink(missing_ok=True); _replace_with_retry(tmp_path, dst)
    elif in_place_default: data = tmp_path.read_bytes(); tmp_path.unlink(missing_ok=True); write_bytes_in_place_or_create(dst, data)
    else: _replace_with_retry(tmp_path, dst)

def _iter_audio_files(root: Path) -> list[Path]:
    if not root.exists(): return []
    dirs = [d / "recordings" for d in sorted(root.iterdir()) if d.is_dir() and MONTH_DIR_PATTERN.match(d.name)] + ([root / "recordings"] if (root / "recordings").is_dir() else [])
    return [p for rec in dirs if rec.is_dir() for p in sorted(rec.iterdir()) if p.is_file() and p.name.endswith(".naru")]

def _stream_audio_rekey(fin: BinaryIO, fout: BinaryIO | None, dec_key: bytes, new_k_enc: bytes) -> int:
    hdr = _read_exact(fin, 16)
    if hdr[:8] != BLOB_MAGIC: raise NaruCryptoError("Invalid NARUENC1 header magic")
    in_np, dec_aes, enc_aes, out_np = hdr[8:16], AESGCM(dec_key), AESGCM(new_k_enc), os.urandom(8)
    if fout is not None: fout.write(BLOB_MAGIC + out_np)
    idx, total, len_b = 0, 0, _read_exact(fin, 4)
    while True:
        clen = struct.unpack(">I", len_b)[0]
        if clen < GCM_TAG_LEN or clen > BLOB_CHUNK_SIZE + GCM_TAG_LEN: raise NaruCryptoError(f"Invalid chunk cipher_len={clen}")
        ct, peek = _read_exact(fin, clen), fin.read(1); fin_f = 1 if not peek else 0
        try: pt = dec_aes.decrypt(in_np + struct.pack(">I", idx), ct, f"naru-blob:v1:{idx}:{fin_f}".encode("utf-8"))
        except InvalidTag as exc: raise NaruCryptoError(f"Audio chunk authentication failed at chunk_idx={idx}") from exc
        if fout is not None:
            nct = enc_aes.encrypt(out_np + struct.pack(">I", idx), pt, f"naru-blob:v1:{idx}:{fin_f}".encode("utf-8"))
            fout.write(struct.pack(">I", len(nct)) + nct)
        total += len(pt)
        if fin_f: return total
        len_b, idx = peek + _read_exact(fin, 3), idx + 1

def _rekey_audio_file(path: Path, read_k_encs: list[bytes], new_k_enc: bytes, replace_files: bool, dry_run: bool) -> int:
    last_exc: NaruCryptoError | None = None
    for idx, dec_key in enumerate(read_k_encs):
        tp: Path | None = None
        try:
            with path.open("rb") as fin:
                if dry_run: return _stream_audio_rekey(fin, None, dec_key, new_k_enc)
                fd, tn = tempfile.mkstemp(prefix=f".{path.name}.", suffix=".tmp", dir=str(path.parent)); tp = Path(tn)
                with os.fdopen(fd, "wb") as fout: total = _stream_audio_rekey(fin, fout, dec_key, new_k_enc); fout.flush(); os.fsync(fout.fileno())
            with tp.open("rb") as vf: _stream_audio_rekey(vf, None, new_k_enc, new_k_enc)
            _commit_rekey_file(tp, path, replace_files); return total
        except NaruCryptoError as exc:
            if tp is not None: tp.unlink(missing_ok=True)
            if "Audio chunk authentication failed" not in str(exc) or idx == len(read_k_encs) - 1: raise
            last_exc = exc
        except BaseException:
            if tp is not None: tp.unlink(missing_ok=True)
            raise
    assert last_exc is not None; raise last_exc

def cmd_rekey(args: argparse.Namespace) -> int:
    root, raw_new = Path(args.root), (args.key if args.key is not None else os.environ.get("NARU_KEY", ""))
    if not raw_new.strip(): raise NaruCryptoError("New NARU_KEY is required for rekey")
    new_mk = parse_naru_key(raw_new); new_k_enc, new_k_mac = derive_subkeys(new_mk)
    old_mks, seen = [], {new_mk}
    for s in (p.strip() for src in (args.old_key or "", os.environ.get("NARU_OLD_KEY", ""), os.environ.get("NARU_KEYRING", "")) for p in src.split(",") if p.strip()):
        mk = parse_naru_key(s)
        if mk not in seen: seen.add(mk); old_mks.append(mk)
    if not old_mks: raise NaruValidationError("rekey requires an old key via --old-key, NARU_OLD_KEY, or NARU_KEYRING distinct from NARU_KEY")
    read_k_encs, ev_files, audio_files = [new_k_enc, *[derive_subkeys(m)[0] for m in old_mks]], iter_event_files(root), _iter_audio_files(root)
    rekeyed_lines, audio_bytes, rules_rekeyed, po_rekeyed, now_ms = 0, 0, False, False, int(time.time() * 1000)
    for jf in ev_files:
        entries = list(_iter_jsonl_entries(jf, read_k_encs, strict=True))
        if args.dry_run: rekeyed_lines += sum(1 for e in entries if e[1] == "encrypted"); continue
        fd, tn = tempfile.mkstemp(prefix=f".{jf.name}.", suffix=".tmp", dir=str(jf.parent)); tp = Path(tn)
        try:
            with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as fout:
                for raw_ln, mode, eid, _, inner in entries:
                    if mode == "encrypted": fout.write(encrypt_line(inner, eid, new_k_enc) + "\n"); rekeyed_lines += 1
                    else: fout.write(raw_ln + "\n")
                fout.flush(); os.fsync(fout.fileno())
            list(_iter_jsonl_entries(tp, [new_k_enc], strict=True)); _commit_rekey_file(tp, jf, args.replace_files)
        except BaseException: tp.unlink(missing_ok=True); raise
    for af in audio_files: audio_bytes += _rekey_audio_file(af, read_k_encs, new_k_enc, args.replace_files, args.dry_run)
    for path, loader, label, eid, builder, inplace in (
        (rules_file_path(root), load_rulebook, "Rulebook", compute_event_id("rules:v1:ai_rules", new_k_mac), lambda d: {"ts_ms": now_ms, "version": 1, "applied_feedback_ids": list(dict.fromkeys(str(x) for x in d.get("applied_feedback_ids", []))), "rules": list(d.get("rules", []))}, False),
        (phone_overrides_file_path(root), load_phone_overrides, "phone_overrides", PHONE_OVERRIDES_ID, lambda d: {"ts_ms": now_ms, "rev": (int(d.get("rev", 0)) if isinstance(d.get("rev"), int) else 0) + 1, "entries": list(d.get("entries", []))}, not args.replace_files),
    ):
        if not path.is_file(): continue
        obj = loader(root, read_k_encs)
        if label == "Rulebook": rules_rekeyed = True
        else: po_rekeyed = True
        if args.dry_run: continue
        fd, tn = tempfile.mkstemp(prefix=f".{path.name}.", suffix=".tmp", dir=str(path.parent)); tp = Path(tn)
        try:
            with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as fout: fout.write(encrypt_line(builder(obj or {}), eid, new_k_enc) + "\n"); fout.flush(); os.fsync(fout.fileno())
            _load_single_encrypted_json(tp, [new_k_enc], label); _commit_rekey_file(tp, path, args.replace_files, in_place_default=inplace)
        except BaseException: tp.unlink(missing_ok=True); raise
    if not args.dry_run:
        mp, meta = root / "_meta.json", {"format_version": 1, "kit_version": KIT_VERSION, "connector": "local"}
        if mp.is_file():
            try: meta.update({k: v for k, v in json.loads(mp.read_text(encoding="utf-8")).items() if k in ("format_version", "kit_version", "connector")})
            except Exception: pass
        meta.update({"kfp": compute_key_fingerprint(new_mk), "updated_ms": now_ms})
        atomic_write_text(mp, one_line_json(meta) + "\n"); _cache_db_path(root).unlink(missing_ok=True)
    return _emit_summary(args, {"dry_run": bool(args.dry_run), "new_kfp": compute_key_fingerprint(new_mk), "replace_files": bool(args.replace_files), "event_files": len(ev_files), "rekeyed_lines": rekeyed_lines, "audio_files": len(audio_files), "audio_bytes": audio_bytes, "rules_rekeyed": rules_rekeyed, "phone_overrides_rekeyed": po_rekeyed, "verified_new_key_only": not args.dry_run, "next_actions": ["Delete old key(s) from AI Secrets", "Tap 'Purge Old Keys' on phone if not auto-purged", "Empty cloud Trash/version history"]})

def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="naru_read.py", description="Naru v2.1 AI Reader SDK & encrypted archive CLI")
    parser.add_argument("--agent", action="store_true", help="Emit JSON envelope on stdout/stderr")
    parser.add_argument("--schema", action="store_true", help="Print static JSON schema registry and exit")
    parser.add_argument("--root", default=None, help="Optional archive root for --schema custom_tags")
    parser.add_argument("--key", default=None, help="Optional NARU_KEY for --schema custom_tags")
    parser.add_argument("--version", action="store_true", help="Print kit/schema version and exit")
    sub = parser.add_subparsers(dest="command", required=False)
    pq, pc = sub.add_parser("query", help="Query events"), sub.add_parser("cluster", help="Cluster events")
    pd, pf = sub.add_parser("decrypt-audio", help="Decrypt .m4a.naru"), sub.add_parser("pending-feedback", help="List tag_feedback")
    pr, pa = sub.add_parser("add-rule", help="Add rule"), sub.add_parser("apply-rules", help="Batch-apply JSON rules")
    pl, px, po, pk = sub.add_parser("list-rules", help="List rules"), sub.add_parser("delete-rule", help="Delete rule"), sub.add_parser("doctor", help="Inspect health"), sub.add_parser("rekey", help="Re-encrypt archive under new key")
    for flag in ("--until", "--tag", "--app", "--kind", "--cursor", "--fields"): pq.add_argument(flag, default=None)
    for flag in ("--limit", "--max-body-chars", "--max-output-bytes"): pq.add_argument(flag, type=int, default=None)
    pq.add_argument("--no-rules", action="store_true")
    pc.add_argument("--tag", default="unclassified"); pc.add_argument("--until", default=None); pc.add_argument("--max-clusters", type=int, default=DEFAULT_MAX_CLUSTERS); pc.add_argument("--max-output-bytes", type=int, default=None); pc.add_argument("--no-rules", action="store_true")
    pd.add_argument("--input", required=True); pd.add_argument("--output", required=True)
    pr.add_argument("--tag", required=True)
    for flag in ("--pkg", "--channel", "--sender", "--contains", "--pattern"): pr.add_argument(flag, default="")
    pr.add_argument("--feedback-id", default=None)
    pa.add_argument("--batch", required=True)
    pl.add_argument("--json", action="store_true")
    px.add_argument("--id", required=True); px.add_argument("--dry-run", action="store_true")
    px.add_argument("--approve-ignore", action="store_true"); pk.add_argument("--old-key", default=""); pk.add_argument("--replace-files", action="store_true"); pk.add_argument("--dry-run", action="store_true")
    for p in (pq, pc, pf, pr, pa, pl, px, po, pk): p.add_argument("--root", default=".")
    for p in (pq, pc, pf): p.add_argument("--since", default=None); p.add_argument("--json", action="store_true"); p.add_argument("--strict", action="store_true"); p.add_argument("--strict-encrypted", action="store_true")
    for p in (pq, pc, pf, pr, pa): p.add_argument("--tz", default=None)
    for p in (pq, pc, pf, po): p.add_argument("--no-cache", action="store_true")
    for p in (pr, pa):
        for flag in ("--dry-run", "--retroactive", "--force-today", "--approve-ignore"): p.add_argument(flag, action="store_true")
    for p in (pq, pc, pd, pf, pr, pa, pl, px, po, pk): p.add_argument("--key", default=None); p.add_argument("--agent", dest="sub_agent", action="store_true")
    return parser

def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    agent = _is_agent(args)
    if args.version:
        info = {"kit_version": KIT_VERSION, "schema_version": SCHEMA_VERSION, "contract_version": 1}
        _emit_agent_ok(info) if agent else sys.stdout.write(f"naru_read.py kit/{KIT_VERSION} schema/{SCHEMA_VERSION}\n")
        return EXIT_OK
    if args.schema:
        ct: list[str] = []
        if args.root:
            try: ct = _discover_custom_tags(Path(args.root), [i[1] for i in resolve_keyring(args.key)])
            except Exception: ct = []
        schema = _build_schema_registry(ct)
        _emit_agent_ok(schema) if agent else sys.stdout.write(one_line_json(schema) + "\n")
        return EXIT_OK
    if not args.command: parser.error("the following arguments are required: command")
    handlers = {
        "query": cmd_query, "cluster": cmd_cluster, "decrypt-audio": cmd_decrypt_audio,
        "pending-feedback": cmd_pending_feedback, "add-rule": cmd_add_rule, "apply-rules": cmd_apply_rules,
        "list-rules": cmd_list_rules, "delete-rule": cmd_delete_rule, "doctor": cmd_doctor, "rekey": cmd_rekey,
    }
    try:
        fn = handlers.get(args.command)
        return fn(args) if fn is not None else (parser.error(f"Unknown command: {args.command}") or EXIT_USAGE)
    except NaruError as exc:
        _emit_error(exc, agent)
        return exc.exit_code

if __name__ == "__main__":
    raise SystemExit(main())
