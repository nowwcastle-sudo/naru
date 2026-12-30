#!/usr/bin/env python3
"""Naru v2.0 AI Reader SDK & CLI (`naru_read.py`).

Pure Python 3.10+ stdlib + `cryptography` reader, streaming audio decryptor,
feedback inspector, and ReDoS-guarded rule manager for `Naru_Archive/`.
"""

from __future__ import annotations

import argparse
import base64
import datetime as dt
import hashlib
import hmac
import json
import os
import re
import struct
import sys
import tempfile
import time
from pathlib import Path
from typing import Any, BinaryIO

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

KEY_PREFIX = "naru1_"
KEY_PATTERN = re.compile(r"^naru1_([A-Za-z0-9_-]{43})$")
B64URL_PATTERN = re.compile(r"^[A-Za-z0-9_-]*$")
DATE_ONLY_PATTERN = re.compile(r"^\d{4}-\d{2}-\d{2}$")
DAY_FILE_PATTERN = re.compile(r"^\d{4}-\d{2}-\d{2}\.jsonl$")
MONTH_DIR_PATTERN = re.compile(r"^\d{4}-\d{2}$")

BLOB_MAGIC = b"NARUENC1"
BLOB_CHUNK_SIZE = 65536
GCM_TAG_LEN = 16
MAX_REGEX_LEN = 256
REGEX_PROBE_TIMEOUT_SEC = 0.05
ADVERSARIAL_PROBES = (
    "a" * 28,
    "a" * 28 + "!",
    "0" * 28,
    "0" * 28 + "!",
    "x" * 28 + "\n",
    " " * 28,
    "a " * 20 + "!",
    "ab" * 20 + "!",
)

EXIT_OK = 0
EXIT_ERROR = 1
EXIT_USAGE = 2


class NaruError(Exception):
    """Base error for Naru reader operations."""

    exit_code: int = EXIT_ERROR


class NaruCryptoError(NaruError):
    """Cryptographic key, envelope, or stream authentication failure."""

    exit_code: int = EXIT_ERROR


class NaruValidationError(NaruError):
    """Input, date-range, or ReDoS validation failure."""

    exit_code: int = EXIT_USAGE


# ---------------------------------------------------------------------------
# Base64URL & JSON helpers
# ---------------------------------------------------------------------------

def b64url_encode_nopad(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).decode("ascii").rstrip("=")


def b64url_decode_nopad(text: str) -> bytes:
    if not isinstance(text, str) or not B64URL_PATTERN.match(text) or len(text) % 4 == 1:
        raise NaruCryptoError("Invalid unpadded Base64URL encoding")
    pad = "=" * ((-len(text)) % 4)
    try:
        raw = base64.urlsafe_b64decode(text + pad)
    except Exception as exc:
        raise NaruCryptoError("Invalid Base64URL bytes") from exc
    if b64url_encode_nopad(raw) != text:
        raise NaruCryptoError("Non-canonical Base64URL trailing bits")
    return raw


def one_line_json(obj: Any) -> str:
    s = json.dumps(obj, ensure_ascii=False, separators=(",", ":"))
    return (
        s.replace("\u0085", "\\u0085")
        .replace("\u2028", "\\u2028")
        .replace("\u2029", "\\u2029")
    )


def atomic_write_text(path: Path, content: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=f".{path.name}.", suffix=".tmp", dir=str(path.parent))
    tmp_path = Path(tmp_name)
    try:
        with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as fh:
            fh.write(content)
            fh.flush()
            os.fsync(fh.fileno())
        os.replace(tmp_path, path)
    except BaseException:
        try:
            tmp_path.unlink(missing_ok=True)
        except OSError:
            pass
        raise


# ---------------------------------------------------------------------------
# Key & Cryptography (parity with Crypto.java)
# ---------------------------------------------------------------------------

def parse_naru_key(key_str: str) -> bytes:
    if not isinstance(key_str, str):
        raise NaruCryptoError("NARU_KEY must be a string")
    trimmed = key_str.strip()
    match = KEY_PATTERN.match(trimmed)
    if not match:
        raise NaruCryptoError("Invalid NARU_KEY format (expected naru1_<43-char base64url>)")
    suffix = match.group(1)
    try:
        raw = base64.urlsafe_b64decode(suffix + "=")
    except Exception as exc:
        raise NaruCryptoError("Invalid NARU_KEY base64url payload") from exc
    if len(raw) != 32:
        raise NaruCryptoError("NARU_KEY must decode to 32 bytes")
    if b64url_encode_nopad(raw) != suffix:
        raise NaruCryptoError("Non-canonical NARU_KEY trailing bits")
    return raw


def format_naru_key(master_key: bytes) -> str:
    if len(master_key) != 32:
        raise NaruCryptoError("Master key must be 32 bytes")
    return KEY_PREFIX + b64url_encode_nopad(master_key)


def generate_naru_key() -> str:
    return format_naru_key(os.urandom(32))


def derive_subkeys(master_key: bytes) -> tuple[bytes, bytes]:
    if len(master_key) != 32:
        raise NaruCryptoError("Master key must be 32 bytes")
    k_enc = hmac.new(master_key, b"naru:v1:subkey:enc", hashlib.sha256).digest()
    k_mac = hmac.new(master_key, b"naru:v1:subkey:mac", hashlib.sha256).digest()
    return k_enc, k_mac


def compute_event_id(canonical_identity: str, k_mac: bytes | None = None) -> str:
    data = canonical_identity.encode("utf-8")
    if k_mac is not None:
        return hmac.new(k_mac, data, hashlib.sha256).hexdigest()
    return hashlib.sha256(data).hexdigest()


def resolve_key(cli_key: str | None) -> tuple[bytes, bytes] | None:
    raw_key = cli_key if cli_key is not None else os.environ.get("NARU_KEY")
    if raw_key is None or not raw_key.strip():
        return None
    master = parse_naru_key(raw_key)
    return derive_subkeys(master)


def classify_line(obj: Any) -> str:
    """Return 'plaintext' or 'encrypted', or raise NaruCryptoError on malformed envelope."""
    if not isinstance(obj, dict):
        raise NaruCryptoError("JSONL line must be a JSON object")
    if obj.get("encrypted") is False:
        return "plaintext"
    has_ct = "ct" in obj
    has_nonce = "nonce" in obj
    if has_ct and has_nonce and isinstance(obj.get("ct"), str) and isinstance(obj.get("nonce"), str):
        if obj.get("v") == 1:
            return "encrypted"
        raise NaruCryptoError(f"Unsupported encrypted envelope version: {obj.get('v')!r}")
    if not has_ct and not has_nonce:
        return "plaintext"
    raise NaruCryptoError("Malformed JSONL envelope fields")


def encrypt_line(
    inner: dict[str, Any],
    event_id: str,
    k_enc: bytes,
    nonce: bytes | None = None,
) -> str:
    if not isinstance(inner, dict):
        raise NaruCryptoError("Inner payload must be a dict")
    ts_ms = inner.get("ts_ms")
    if not isinstance(ts_ms, int) or isinstance(ts_ms, bool):
        raise NaruCryptoError("Inner payload must contain integer ts_ms")
    if not isinstance(event_id, str) or not event_id:
        raise NaruCryptoError("Envelope event_id must be a non-empty string")
    if nonce is None:
        nonce = os.urandom(12)
    elif len(nonce) != 12:
        raise NaruCryptoError("GCM nonce must be 12 bytes")

    aad = f"naru:v1:{event_id}:{ts_ms}".encode("utf-8")
    plaintext = one_line_json(inner).encode("utf-8")
    ct = AESGCM(k_enc).encrypt(nonce, plaintext, aad)
    envelope = {
        "v": 1,
        "id": event_id,
        "ts_ms": ts_ms,
        "nonce": b64url_encode_nopad(nonce),
        "ct": b64url_encode_nopad(ct),
    }
    return one_line_json(envelope)


def decrypt_line(envelope: dict[str, Any], k_enc: bytes) -> dict[str, Any]:
    if not isinstance(envelope, dict) or envelope.get("v") != 1:
        raise NaruCryptoError("Invalid encrypted envelope version")
    event_id = envelope.get("id")
    ts_ms = envelope.get("ts_ms")
    nonce_str = envelope.get("nonce")
    ct_str = envelope.get("ct")
    if not isinstance(event_id, str) or not event_id:
        raise NaruCryptoError("Envelope missing valid id")
    if not isinstance(ts_ms, int) or isinstance(ts_ms, bool):
        raise NaruCryptoError("Envelope missing valid integer ts_ms")
    if not isinstance(nonce_str, str) or not isinstance(ct_str, str):
        raise NaruCryptoError("Envelope missing nonce/ct")

    nonce = b64url_decode_nopad(nonce_str)
    if len(nonce) != 12:
        raise NaruCryptoError("Envelope nonce must be 12 bytes")
    ct = b64url_decode_nopad(ct_str)
    if len(ct) < GCM_TAG_LEN:
        raise NaruCryptoError("Envelope ciphertext shorter than GCM tag")

    aad = f"naru:v1:{event_id}:{ts_ms}".encode("utf-8")
    try:
        pt = AESGCM(k_enc).decrypt(nonce, ct, aad)
    except InvalidTag as exc:
        raise NaruCryptoError(f"Line authentication failed for id={event_id}") from exc

    try:
        inner = json.loads(pt.decode("utf-8"))
    except Exception as exc:
        raise NaruCryptoError("Decrypted payload is not valid UTF-8 JSON") from exc

    if not isinstance(inner, dict):
        raise NaruCryptoError("Decrypted payload must be a JSON object")
    inner_ts = inner.get("ts_ms")
    if not isinstance(inner_ts, int) or isinstance(inner_ts, bool) or inner_ts != ts_ms:
        raise NaruCryptoError("Decrypted payload ts_ms mismatch")
    return inner


def _read_exact(stream: BinaryIO, n: int) -> bytes:
    chunks: list[bytes] = []
    remaining = n
    while remaining > 0:
        part = stream.read(remaining)
        if not part:
            break
        chunks.append(part)
        remaining -= len(part)
    data = b"".join(chunks)
    if len(data) != n:
        raise NaruCryptoError(f"Unexpected EOF: expected {n} bytes, got {len(data)}")
    return data


def encrypt_audio_stream(
    fin: BinaryIO,
    fout: BinaryIO,
    k_enc: bytes,
    nonce_prefix: bytes | None = None,
) -> int:
    if nonce_prefix is None:
        nonce_prefix = os.urandom(8)
    elif len(nonce_prefix) != 8:
        raise NaruCryptoError("Blob nonce_prefix must be 8 bytes")

    fout.write(BLOB_MAGIC + nonce_prefix)
    aesgcm = AESGCM(k_enc)
    chunk_idx = 0
    total_plain = 0

    buf = fin.read(BLOB_CHUNK_SIZE)
    if not buf:
        nonce = nonce_prefix + struct.pack(">I", 0)
        aad = b"naru-blob:v1:0:1"
        ct = aesgcm.encrypt(nonce, b"", aad)
        fout.write(struct.pack(">I", len(ct)) + ct)
        return 0

    while buf:
        next_buf = fin.read(BLOB_CHUNK_SIZE) if len(buf) == BLOB_CHUNK_SIZE else b""
        is_final = 1 if not next_buf else 0
        nonce = nonce_prefix + struct.pack(">I", chunk_idx)
        aad = f"naru-blob:v1:{chunk_idx}:{is_final}".encode("utf-8")
        ct = aesgcm.encrypt(nonce, buf, aad)
        fout.write(struct.pack(">I", len(ct)) + ct)
        total_plain += len(buf)
        buf = next_buf
        chunk_idx += 1

    return total_plain


def decrypt_audio_stream(fin: BinaryIO, fout: BinaryIO, k_enc: bytes) -> int:
    header = _read_exact(fin, 16)
    if header[:8] != BLOB_MAGIC:
        raise NaruCryptoError("Invalid NARUENC1 header magic")
    nonce_prefix = header[8:16]

    aesgcm = AESGCM(k_enc)
    chunk_idx = 0
    total_bytes = 0
    len_bytes = _read_exact(fin, 4)

    while True:
        cipher_len = struct.unpack(">I", len_bytes)[0]
        if cipher_len < GCM_TAG_LEN or cipher_len > BLOB_CHUNK_SIZE + GCM_TAG_LEN:
            raise NaruCryptoError(f"Invalid chunk cipher_len={cipher_len} at chunk {chunk_idx}")

        ct = _read_exact(fin, cipher_len)
        peek = fin.read(1)
        is_final = 1 if len(peek) == 0 else 0

        nonce = nonce_prefix + struct.pack(">I", chunk_idx)
        aad = f"naru-blob:v1:{chunk_idx}:{is_final}".encode("utf-8")
        try:
            pt = aesgcm.decrypt(nonce, ct, aad)
        except InvalidTag as exc:
            raise NaruCryptoError(
                f"Audio chunk authentication failed at chunk_idx={chunk_idx} is_final={is_final}"
            ) from exc

        fout.write(pt)
        total_bytes += len(pt)

        if is_final == 1:
            break

        len_bytes = peek + _read_exact(fin, 3)
        chunk_idx += 1

    return total_bytes


def decrypt_audio_file(input_path: Path, output_path: Path, k_enc: bytes) -> int:
    if not input_path.is_file():
        raise NaruError(f"Input file not found: {input_path}")
    output_path.parent.mkdir(parents=True, exist_ok=True)
    try:
        with input_path.open("rb") as fin, output_path.open("wb") as fout:
            total = decrypt_audio_stream(fin, fout, k_enc)
            fout.flush()
            os.fsync(fout.fileno())
        return total
    except BaseException:
        try:
            output_path.unlink(missing_ok=True)
        except OSError:
            pass
        raise


# ---------------------------------------------------------------------------
# Date-range parsing
# ---------------------------------------------------------------------------

def _local_tz() -> dt.tzinfo:
    return dt.datetime.now().astimezone().tzinfo or dt.timezone.utc


def parse_iso_timestamp(value: str) -> dt.datetime:
    s = value.strip()
    if s.endswith(("Z", "z")):
        s = s[:-1] + "+00:00"
    parsed = dt.datetime.fromisoformat(s)
    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=_local_tz())
    return parsed


def parse_time_bound(value: str, is_until: bool) -> tuple[str, Any]:
    """Return ('date', date_obj) for YYYY-MM-DD or ('instant_ms', int) for full ISO-8601."""
    s = value.strip()
    if DATE_ONLY_PATTERN.match(s):
        try:
            d = dt.date.fromisoformat(s)
        except ValueError as exc:
            raise NaruValidationError(f"Invalid date: {value!r}") from exc
        return ("date", d)
    try:
        parsed = parse_iso_timestamp(s)
    except ValueError as exc:
        raise NaruValidationError(f"Invalid ISO-8601 timestamp: {value!r}") from exc
    ts_ms = int(parsed.timestamp() * 1000)
    return ("instant_ms", ts_ms)


def _event_tz(event: dict[str, Any]) -> dt.tzinfo:
    iso_time = event.get("iso_time")
    if isinstance(iso_time, str) and iso_time.strip():
        try:
            parsed = parse_iso_timestamp(iso_time)
            if parsed.tzinfo is not None:
                return parsed.tzinfo
        except ValueError:
            pass
    return _local_tz()


def event_in_range(
    event: dict[str, Any],
    since_bound: tuple[str, Any] | None,
    until_bound: tuple[str, Any] | None,
) -> bool:
    ts_ms = event.get("ts_ms")
    if not isinstance(ts_ms, int) or isinstance(ts_ms, bool):
        return False

    tz = _event_tz(event)
    if since_bound is not None:
        kind, val = since_bound
        if kind == "date":
            start_dt = dt.datetime(val.year, val.month, val.day, 0, 0, 0, 0, tzinfo=tz)
            since_ms = int(start_dt.timestamp() * 1000)
        else:
            since_ms = val
        if ts_ms < since_ms:
            return False

    if until_bound is not None:
        kind, val = until_bound
        if kind == "date":
            next_day = val + dt.timedelta(days=1)
            next_dt = dt.datetime(next_day.year, next_day.month, next_day.day, 0, 0, 0, 0, tzinfo=tz)
            until_ms = int(next_dt.timestamp() * 1000) - 1
        else:
            until_ms = val
        if ts_ms > until_ms:
            return False

    return True


# ---------------------------------------------------------------------------
# ReDoS Guard & Regex Validation
# ---------------------------------------------------------------------------

_CHAR_CLASS_WILDCARD = object()
_DISJOINT_SHORTHANDS = frozenset(
    {
        ("\\d", "\\s"),
        ("\\s", "\\d"),
        ("\\d", "\\D"),
        ("\\D", "\\d"),
        ("\\w", "\\W"),
        ("\\W", "\\w"),
        ("\\s", "\\S"),
        ("\\S", "\\s"),
    }
)


class _AtomDesc:
    """Lightweight descriptor of a regex atom for O(1) disjointness checks."""

    __slots__ = ("kind", "raw", "chars", "_compiled")

    def __init__(self, kind: str, raw: str = "", chars: set[str] | None = None) -> None:
        self.kind = kind  # "literal", "shorthand", "class", "wildcard", "anchor", "group"
        self.raw = raw
        self.chars = chars or set()
        self._compiled: re.Pattern[str] | None = None

    def matches_char(self, ch: str) -> bool:
        if self.kind == "wildcard":
            return ch != "\n"
        if self.kind == "literal":
            return ch in self.chars
        if self.kind in ("shorthand", "class"):
            if self._compiled is None:
                self._compiled = re.compile(self.raw)
            return self._compiled.match(ch) is not None
        return True


def _atoms_disjoint(a: _AtomDesc, b: _AtomDesc) -> bool:
    if a.kind in ("wildcard", "group", "anchor") or b.kind in ("wildcard", "group", "anchor"):
        return False
    if a.kind == "literal" and b.kind == "literal":
        return not (a.chars & b.chars)
    if a.kind == "literal" and b.kind in ("shorthand", "class"):
        return bool(a.chars) and not any(b.matches_char(c) for c in a.chars)
    if b.kind == "literal" and a.kind in ("shorthand", "class"):
        return bool(b.chars) and not any(a.matches_char(c) for c in b.chars)
    if a.kind == "shorthand" and b.kind == "shorthand":
        return (a.raw, b.raw) in _DISJOINT_SHORTHANDS
    return False


class _RegexParser:
    """O(|pattern|) static regex AST analyzer to reject nested and polynomial ReDoS constructs."""

    def __init__(self, pattern: str) -> None:
        self.p = pattern
        self.n = len(pattern)
        self.pos = 0

    def parse(self) -> tuple[bool, bool, bool, set[str] | object, int, int]:
        return self._parse_alt(in_group=False)

    def _peek(self) -> str:
        return self.p[self.pos] if self.pos < self.n else ""

    def _parse_alt(self, in_group: bool) -> tuple[bool, bool, bool, set[str] | object, int, int]:
        branches: list[tuple[bool, bool, bool, set[str] | object, int, int]] = []
        branches.append(self._parse_seq(in_group))
        while self._peek() == "|":
            self.pos += 1
            branches.append(self._parse_seq(in_group))

        has_quant = any(b[0] for b in branches)
        can_empty = any(b[1] for b in branches)
        ambiguous_alt = False
        if len(branches) > 1:
            if any(b[1] for b in branches):
                ambiguous_alt = True
            else:
                seen_chars: set[str] = set()
                has_wild = False
                for _, _, _, firsts, _, _ in branches:
                    if firsts is _CHAR_CLASS_WILDCARD:
                        if has_wild or seen_chars:
                            ambiguous_alt = True
                            break
                        has_wild = True
                    else:
                        if has_wild or (seen_chars & firsts):  # type: ignore[operator]
                            ambiguous_alt = True
                            break
                        seen_chars |= firsts  # type: ignore[operator]
            ambiguous_alt = ambiguous_alt or any(b[2] for b in branches)
        elif branches:
            ambiguous_alt = branches[0][2]

        merged_firsts: set[str] | object = set()
        for _, _, _, firsts, _, _ in branches:
            if firsts is _CHAR_CLASS_WILDCARD or merged_firsts is _CHAR_CLASS_WILDCARD:
                merged_firsts = _CHAR_CLASS_WILDCARD
            else:
                merged_firsts = merged_firsts | firsts  # type: ignore[operator]

        max_wild = max((b[4] for b in branches), default=0)
        max_seg = max((b[5] for b in branches), default=0)
        return has_quant, can_empty, ambiguous_alt, merged_firsts, max_wild, max_seg

    def _parse_seq(self, in_group: bool) -> tuple[bool, bool, bool, set[str] | object, int, int]:
        has_quant = False
        all_can_empty = True
        ambiguous_alt = False
        first_chars: set[str] | object = set()
        collecting_first = True

        wildcard_unbounded = 0
        seg_unbounded: list[_AtomDesc] = []
        seg_group_unbounded = 0
        prev_unbounded: _AtomDesc | None = None

        while self.pos < self.n:
            ch = self._peek()
            if ch == "|" or (in_group and ch == ")"):
                break
            (
                atom_quant,
                atom_empty,
                atom_ambig,
                atom_firsts,
                is_group,
                atom_desc,
                sub_wild,
                sub_seg,
            ) = self._parse_atom()
            q_kind = self._parse_quantifier()

            if q_kind is not None:
                is_repeat_gt1 = q_kind in ("unbounded", "bounded_gt1")
                is_unbounded = q_kind == "unbounded"
                if is_repeat_gt1 and atom_quant:
                    raise NaruValidationError(
                        "Unsafe regex: nested quantifiers are not allowed (ReDoS guard)"
                    )
                if is_unbounded and atom_empty and is_group:
                    raise NaruValidationError(
                        "Unsafe regex: quantified group can match empty string (ReDoS guard)"
                    )
                if is_repeat_gt1 and atom_ambig:
                    raise NaruValidationError(
                        "Unsafe regex: quantified overlapping alternation is not allowed (ReDoS guard)"
                    )
                has_quant = True
                if q_kind in ("optional", "zero_or_more"):
                    atom_empty = True

                if is_unbounded:
                    if atom_desc.kind == "wildcard":
                        wildcard_unbounded += 1
                        if wildcard_unbounded >= 2:
                            raise NaruValidationError(
                                "Unsafe regex: multiple unbounded wildcards are not allowed (ReDoS guard)"
                            )
                    if prev_unbounded is not None and not _atoms_disjoint(prev_unbounded, atom_desc):
                        raise NaruValidationError(
                            "Unsafe regex: adjacent overlapping unbounded quantifiers are not allowed (ReDoS guard)"
                        )
                    seg_unbounded.append(atom_desc)
                    if len(seg_unbounded) + seg_group_unbounded >= 3:
                        raise NaruValidationError(
                            "Unsafe regex: too many unbounded quantifiers without disjoint boundary (ReDoS guard)"
                        )
                    prev_unbounded = atom_desc
                else:
                    if not atom_empty and q_kind != "optional":
                        if seg_unbounded and all(_atoms_disjoint(u, atom_desc) for u in seg_unbounded):
                            seg_unbounded.clear()
                            seg_group_unbounded = 0
                        prev_unbounded = None
            else:
                has_quant = has_quant or atom_quant
                if is_group and (sub_wild > 0 or sub_seg > 0):
                    wildcard_unbounded += sub_wild
                    if wildcard_unbounded >= 2:
                        raise NaruValidationError(
                            "Unsafe regex: multiple unbounded wildcards are not allowed (ReDoS guard)"
                        )
                    seg_group_unbounded += sub_seg
                    if len(seg_unbounded) + seg_group_unbounded >= 3:
                        raise NaruValidationError(
                            "Unsafe regex: too many unbounded quantifiers without disjoint boundary (ReDoS guard)"
                        )
                    prev_unbounded = _AtomDesc("group")
                elif not atom_empty:
                    if (seg_unbounded or seg_group_unbounded > 0) and (
                        seg_group_unbounded == 0 and all(_atoms_disjoint(u, atom_desc) for u in seg_unbounded)
                    ):
                        seg_unbounded.clear()
                    prev_unbounded = None

            ambiguous_alt = ambiguous_alt or atom_ambig

            if collecting_first:
                if atom_firsts is _CHAR_CLASS_WILDCARD or first_chars is _CHAR_CLASS_WILDCARD:
                    first_chars = _CHAR_CLASS_WILDCARD
                else:
                    first_chars = first_chars | atom_firsts  # type: ignore[operator]
                if not atom_empty:
                    collecting_first = False

            all_can_empty = all_can_empty and atom_empty

        return (
            has_quant,
            all_can_empty,
            ambiguous_alt,
            first_chars,
            wildcard_unbounded,
            len(seg_unbounded) + seg_group_unbounded,
        )

    def _parse_atom(self) -> tuple[bool, bool, bool, set[str] | object, bool, _AtomDesc, int, int]:
        ch = self.p[self.pos]
        if ch == "\\":
            self.pos += 1
            if self.pos >= self.n:
                raise NaruValidationError("Invalid trailing backslash in regex")
            esc = self.p[self.pos]
            self.pos += 1
            if esc.isdigit() and esc != "0":
                raise NaruValidationError("Unsafe regex: backreferences are not allowed")
            if esc in ("b", "B", "A", "Z"):
                return False, True, False, set(), False, _AtomDesc("anchor"), 0, 0
            if esc in ("d", "D", "w", "W", "s", "S"):
                return (
                    False,
                    False,
                    False,
                    _CHAR_CLASS_WILDCARD,
                    False,
                    _AtomDesc("shorthand", "\\" + esc),
                    0,
                    0,
                )
            return False, False, False, {esc}, False, _AtomDesc("literal", chars={esc}), 0, 0

        if ch == "[":
            start = self.pos
            self._skip_char_class()
            raw_cls = self.p[start : self.pos]
            return False, False, False, _CHAR_CLASS_WILDCARD, False, _AtomDesc("class", raw_cls), 0, 0

        if ch == "(":
            self.pos += 1
            if self._peek() == "?":
                self.pos += 1
                nxt = self._peek()
                if nxt == ":":
                    self.pos += 1
                elif nxt in ("=", "!", "<"):
                    raise NaruValidationError("Unsafe regex: lookarounds are not allowed")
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
                    end_comment = self.p.find(")", self.pos)
                    if end_comment == -1:
                        raise NaruValidationError("Unterminated regex comment")
                    self.pos = end_comment + 1
                    return False, True, False, set(), False, _AtomDesc("anchor"), 0, 0
                # Inline flags like (?i) or (?i:...)
                else:
                    while self.pos < self.n and self.p[self.pos] not in (":", ")"):
                        self.pos += 1
                    if self._peek() == ")":
                        self.pos += 1
                        return False, True, False, set(), False, _AtomDesc("anchor"), 0, 0
                    if self._peek() == ":":
                        self.pos += 1
            sub_quant, sub_empty, sub_ambig, sub_firsts, sub_wild, sub_seg = self._parse_alt(in_group=True)
            if self._peek() != ")":
                raise NaruValidationError("Unbalanced '(' in regex")
            self.pos += 1
            return sub_quant, sub_empty, sub_ambig, sub_firsts, True, _AtomDesc("group"), sub_wild, sub_seg

        if ch in ("^", "$"):
            self.pos += 1
            return False, True, False, set(), False, _AtomDesc("anchor"), 0, 0

        if ch == ".":
            self.pos += 1
            return False, False, False, _CHAR_CLASS_WILDCARD, False, _AtomDesc("wildcard"), 0, 0

        if ch in ("*", "+", "?"):
            raise NaruValidationError(f"Unexpected quantifier {ch!r} in regex")

        self.pos += 1
        return False, False, False, {ch}, False, _AtomDesc("literal", chars={ch}), 0, 0

    def _skip_char_class(self) -> None:
        self.pos += 1  # consume '['
        if self._peek() == "^":
            self.pos += 1
        if self._peek() == "]":
            self.pos += 1
        while self.pos < self.n:
            c = self.p[self.pos]
            self.pos += 1
            if c == "\\":
                if self.pos < self.n:
                    self.pos += 1
            elif c == "]":
                return
        raise NaruValidationError("Unterminated '[' in regex")

    def _parse_quantifier(self) -> str | None:
        if self.pos >= self.n:
            return None
        ch = self._peek()
        kind: str | None = None
        if ch == "*":
            self.pos += 1
            kind = "zero_or_more"
        elif ch == "+":
            self.pos += 1
            kind = "unbounded"
        elif ch == "?":
            self.pos += 1
            kind = "optional"
        elif ch == "{":
            m = re.match(r"^\{(\d+)(?:,(\d*))?\}", self.p[self.pos:])
            if m:
                self.pos += len(m.group(0))
                min_rep = int(m.group(1))
                max_str = m.group(2)
                if max_str is None:
                    kind = "bounded_gt1" if min_rep > 1 else "bounded_1"
                elif max_str == "":
                    kind = "zero_or_more" if min_rep == 0 else "unbounded"
                else:
                    max_rep = int(max_str)
                    if max_rep < min_rep:
                        raise NaruValidationError("Invalid {min,max} quantifier range")
                    if min_rep == 0 and max_rep == 1:
                        kind = "optional"
                    elif max_rep > 1:
                        kind = "bounded_gt1"
                    else:
                        kind = "bounded_1"

        if kind is not None and self._peek() in ("?", "+"):
            self.pos += 1

        if kind == "zero_or_more":
            return "unbounded"
        return kind


def validate_regex(pattern: str) -> re.Pattern[str]:
    """Validate regex syntax and reject ReDoS-prone constructs."""
    if not isinstance(pattern, str) or not pattern:
        raise NaruValidationError("Regex pattern must be non-empty")
    if len(pattern) > MAX_REGEX_LEN:
        raise NaruValidationError(f"Regex pattern exceeds max length ({MAX_REGEX_LEN} chars)")
    try:
        compiled = re.compile(pattern)
    except re.error as exc:
        raise NaruValidationError(f"Invalid regex syntax: {exc}") from exc

    # Static AST check
    _RegexParser(pattern).parse()

    # Fast adversarial runtime probe
    for probe in ADVERSARIAL_PROBES:
        t0 = time.perf_counter()
        compiled.search(probe)
        elapsed = time.perf_counter() - t0
        if elapsed > REGEX_PROBE_TIMEOUT_SEC:
            raise NaruValidationError(
                f"Unsafe regex rejected by timing guard ({elapsed:.3f}s > {REGEX_PROBE_TIMEOUT_SEC}s)"
            )

    return compiled


# ---------------------------------------------------------------------------
# Archive & Rulebook Operations
# ---------------------------------------------------------------------------

def iter_event_files(root: Path) -> list[Path]:
    if not root.exists():
        return []
    files: list[Path] = []
    for month_dir in sorted(root.iterdir()):
        if not month_dir.is_dir() or not MONTH_DIR_PATTERN.match(month_dir.name):
            continue
        events_dir = month_dir / "events"
        if not events_dir.is_dir():
            continue
        for jsonl_file in sorted(events_dir.iterdir()):
            if jsonl_file.is_file() and DAY_FILE_PATTERN.match(jsonl_file.name):
                files.append(jsonl_file)
    return files


def read_jsonl_events(
    jsonl_path: Path,
    k_enc: bytes | None,
) -> list[tuple[str, str, int, dict[str, Any]]]:
    """Read lines from a JSONL file.

    Returns list of (mode, event_id, ts_ms, inner_dict) where mode is 'encrypted' or 'plaintext'.
    Fails closed if an encrypted line is encountered without k_enc.
    """
    records: list[tuple[str, str, int, dict[str, Any]]] = []
    with jsonl_path.open("r", encoding="utf-8") as fh:
        for line_no, raw_line in enumerate(fh, start=1):
            stripped = raw_line.strip()
            if not stripped:
                continue
            try:
                obj = json.loads(stripped)
            except json.JSONDecodeError as exc:
                raise NaruCryptoError(f"Invalid JSON at {jsonl_path}:{line_no}: {exc}") from exc

            mode = classify_line(obj)
            if mode == "encrypted":
                if k_enc is None:
                    raise NaruCryptoError(
                        f"Encrypted line at {jsonl_path}:{line_no} requires valid NARU_KEY"
                    )
                inner = decrypt_line(obj, k_enc)
                event_id = str(obj["id"])
                ts_ms = int(obj["ts_ms"])
            else:
                inner = obj
                event_id = str(obj.get("id", ""))
                ts_ms_val = obj.get("ts_ms")
                if not isinstance(ts_ms_val, int) or isinstance(ts_ms_val, bool):
                    raise NaruCryptoError(f"Plaintext line missing integer ts_ms at {jsonl_path}:{line_no}")
                ts_ms = ts_ms_val

            records.append((mode, event_id, ts_ms, inner))
    return records


def rules_file_path(root: Path) -> Path:
    return root / "rules" / "ai_rules.json.naru"


def load_rulebook(root: Path, k_enc: bytes | None) -> dict[str, Any]:
    path = rules_file_path(root)
    if not path.is_file():
        return {"ts_ms": 0, "version": 1, "applied_feedback_ids": [], "rules": []}

    content = path.read_text(encoding="utf-8").strip()
    if not content:
        return {"ts_ms": 0, "version": 1, "applied_feedback_ids": [], "rules": []}

    first_line = content.splitlines()[0].strip()
    try:
        envelope = json.loads(first_line)
    except json.JSONDecodeError as exc:
        raise NaruCryptoError(f"Corrupt rulebook JSON at {path}: {exc}") from exc

    mode = classify_line(envelope)
    if mode != "encrypted":
        raise NaruCryptoError("Rulebook must be an encrypted envelope")
    if k_enc is None:
        raise NaruCryptoError("Encrypted rules/ai_rules.json.naru requires valid NARU_KEY")

    inner = decrypt_line(envelope, k_enc)
    if not isinstance(inner.get("rules"), list):
        inner["rules"] = []
    if not isinstance(inner.get("applied_feedback_ids"), list):
        inner["applied_feedback_ids"] = []
    return inner


def save_rulebook(root: Path, rulebook: dict[str, Any], k_enc: bytes, k_mac: bytes) -> Path:
    now_ms = int(time.time() * 1000)
    payload = {
        "ts_ms": now_ms,
        "version": 1,
        "applied_feedback_ids": list(dict.fromkeys(str(x) for x in rulebook.get("applied_feedback_ids", []))),
        "rules": list(rulebook.get("rules", [])),
    }
    rulebook_id = compute_event_id("rules:v1:ai_rules", k_mac)
    line = encrypt_line(payload, rulebook_id, k_enc) + "\n"
    target = rules_file_path(root)
    atomic_write_text(target, line)
    return target


def compile_rule(rule: dict[str, Any]) -> tuple[dict[str, Any], re.Pattern[str] | None]:
    pat_str = rule.get("pattern") or ""
    compiled = re.compile(pat_str) if pat_str else None
    return rule, compiled


def event_matches_rule(
    event: dict[str, Any],
    rule: dict[str, Any],
    compiled_pattern: re.Pattern[str] | None = None,
) -> bool:
    pkg_m = rule.get("pkg") or ""
    chan_m = rule.get("channel_id") or ""
    sender_m = rule.get("sender") or ""
    pat_m = rule.get("pattern") or ""

    if not any((pkg_m, chan_m, sender_m, pat_m)):
        return False

    if pkg_m and event.get("pkg", "") != pkg_m:
        return False
    if chan_m and event.get("channel_id", "") != chan_m:
        return False
    if sender_m and event.get("sender", "") != sender_m:
        return False
    if pat_m:
        regex = compiled_pattern if compiled_pattern is not None else re.compile(pat_m)
        haystack = f"{event.get('title', '')}\n{event.get('body', '')}"
        if not regex.search(haystack):
            return False
    return True


def apply_rules_to_event(
    event: dict[str, Any],
    compiled_rules: list[tuple[dict[str, Any], re.Pattern[str] | None]],
) -> str:
    current_tag = str(event.get("tag", "unclassified"))
    if event.get("kind") == "tag_feedback":
        return current_tag
    matched_tag = current_tag
    for rule, compiled_pat in compiled_rules:
        if event_matches_rule(event, rule, compiled_pat):
            matched_tag = str(rule["tag"])
    return matched_tag


def _event_view(event_id: str, inner: dict[str, Any]) -> dict[str, Any]:
    view = dict(inner)
    if event_id and "id" not in view:
        view = {"id": event_id, **view}
    return view


# ---------------------------------------------------------------------------
# Subcommand handlers
# ---------------------------------------------------------------------------

def cmd_query(args: argparse.Namespace) -> int:
    root = Path(args.root)
    keys = resolve_key(args.key)
    k_enc = keys[0] if keys else None

    since_bound = parse_time_bound(args.since, is_until=False) if args.since else None
    until_bound = parse_time_bound(args.until, is_until=True) if args.until else None

    compiled_rules: list[tuple[dict[str, Any], re.Pattern[str] | None]] = []
    if not args.no_rules and rules_file_path(root).is_file():
        rulebook = load_rulebook(root, k_enc)
        compiled_rules = [compile_rule(r) for r in rulebook.get("rules", [])]

    results: list[dict[str, Any]] = []
    for jsonl_file in iter_event_files(root):
        for _, event_id, _, inner in read_jsonl_events(jsonl_file, k_enc):
            if not event_in_range(inner, since_bound, until_bound):
                continue
            view = _event_view(event_id, inner)
            if compiled_rules:
                view["tag"] = apply_rules_to_event(view, compiled_rules)

            if args.tag and view.get("tag") != args.tag:
                continue
            if args.kind and view.get("kind") != args.kind:
                continue
            if args.app:
                needle = args.app.lower()
                app_val = str(view.get("app", "")).lower()
                pkg_val = str(view.get("pkg", "")).lower()
                if needle not in app_val and needle not in pkg_val:
                    continue
            results.append(view)

    results.sort(key=lambda e: int(e.get("ts_ms", 0)))
    if args.limit is not None:
        if args.limit < 0:
            raise NaruValidationError("--limit must be >= 0")
        results = results[: args.limit]

    if args.json:
        for ev in results:
            sys.stdout.write(one_line_json(ev) + "\n")
    else:
        for ev in results:
            iso = ev.get("iso_time", str(ev.get("ts_ms", "")))
            tag = ev.get("tag", "unclassified")
            kind = ev.get("kind", "")
            app = ev.get("app") or ev.get("pkg") or "-"
            sender = ev.get("sender") or "-"
            title = ev.get("title") or ""
            body = ev.get("body") or ""
            preview = f"{title}: {body}".strip(": ")
            sys.stdout.write(f"[{iso}] [{tag}] ({kind}) {app} | {sender} | {preview}\n")
    return EXIT_OK


def cmd_decrypt_audio(args: argparse.Namespace) -> int:
    keys = resolve_key(args.key)
    if keys is None:
        raise NaruCryptoError("NARU_KEY is required for decrypt-audio")
    k_enc, _ = keys
    total = decrypt_audio_file(Path(args.input), Path(args.output), k_enc)
    sys.stdout.write(f"Decrypted {total} bytes -> {args.output}\n")
    return EXIT_OK


def cmd_pending_feedback(args: argparse.Namespace) -> int:
    root = Path(args.root)
    keys = resolve_key(args.key)
    k_enc = keys[0] if keys else None

    since_bound = parse_time_bound(args.since, is_until=False) if args.since else None
    rulebook = load_rulebook(root, k_enc) if rules_file_path(root).is_file() else {"applied_feedback_ids": []}
    applied = set(str(x) for x in rulebook.get("applied_feedback_ids", []))

    pending: list[dict[str, Any]] = []
    for jsonl_file in iter_event_files(root):
        for _, event_id, _, inner in read_jsonl_events(jsonl_file, k_enc):
            if inner.get("kind") != "tag_feedback":
                continue
            if not event_in_range(inner, since_bound, None):
                continue
            view = _event_view(event_id, inner)
            fid = str(view.get("id", ""))
            if fid and fid in applied:
                continue
            pending.append(view)

    pending.sort(key=lambda e: int(e.get("ts_ms", 0)))
    if args.json:
        for ev in pending:
            sys.stdout.write(one_line_json(ev) + "\n")
    else:
        for ev in pending:
            fb = ev.get("feedback") if isinstance(ev.get("feedback"), dict) else {}
            sys.stdout.write(
                f"{ev.get('id', '')} | {fb.get('pkg', ev.get('pkg', ''))} | "
                f"{fb.get('channel_id', ev.get('channel_id', ''))} | "
                f"{fb.get('sender', ev.get('sender', ''))} -> "
                f"{fb.get('assigned_tag', ev.get('tag', ''))}\n"
            )
    return EXIT_OK


def cmd_add_rule(args: argparse.Namespace) -> int:
    tag = (args.tag or "").strip()
    if not tag:
        raise NaruValidationError("--tag must be non-empty")

    pkg = (args.pkg or "").strip()
    channel_id = (args.channel or "").strip()
    sender = (args.sender or "").strip()
    pattern = args.pattern or ""
    if not any((pkg, channel_id, sender, pattern)):
        raise NaruValidationError(
            "add-rule requires at least one matcher: --pkg, --channel, --sender, or --pattern"
        )

    compiled_pat = validate_regex(pattern) if pattern else None

    root = Path(args.root)
    keys = resolve_key(args.key)
    k_enc = keys[0] if keys else None
    k_mac = keys[1] if keys else None

    if not args.dry_run and (k_enc is None or k_mac is None):
        raise NaruCryptoError("NARU_KEY is required to write encrypted rules/ai_rules.json.naru")

    rulebook = load_rulebook(root, k_enc) if rules_file_path(root).is_file() else {
        "ts_ms": 0,
        "version": 1,
        "applied_feedback_ids": [],
        "rules": [],
    }

    now_ms = int(time.time() * 1000)
    next_num = len(rulebook.get("rules", [])) + 1
    new_rule = {
        "id": f"r_{next_num}_{now_ms}",
        "tag": tag,
        "pkg": pkg,
        "channel_id": channel_id,
        "sender": sender,
        "pattern": pattern,
        "created_ms": now_ms,
    }

    # Preview / retroactive evaluation
    event_files = iter_event_files(root)
    matched_count = 0
    updated_count = 0
    updated_files = 0

    if args.dry_run or args.retroactive:
        for jsonl_file in event_files:
            raw_lines = [
                ln.strip()
                for ln in jsonl_file.read_text(encoding="utf-8").splitlines()
                if ln.strip()
            ]
            records = read_jsonl_events(jsonl_file, k_enc)
            rebuilt_lines: list[str] = []
            file_changed = False
            for raw_ln, (mode, event_id, _ts_ms, inner) in zip(raw_lines, records):
                if inner.get("kind") != "tag_feedback" and event_matches_rule(inner, new_rule, compiled_pat):
                    matched_count += 1
                    if inner.get("tag") != tag:
                        updated_count += 1
                        if args.retroactive and not args.dry_run:
                            modified = dict(inner)
                            modified["tag"] = tag
                            file_changed = True
                            if mode == "encrypted":
                                assert k_enc is not None
                                rebuilt_lines.append(encrypt_line(modified, event_id, k_enc))
                            else:
                                rebuilt_lines.append(one_line_json(modified))
                            continue
                if args.retroactive and not args.dry_run:
                    rebuilt_lines.append(raw_ln)
            if args.retroactive and not args.dry_run and file_changed:
                atomic_write_text(jsonl_file, "\n".join(rebuilt_lines) + "\n")
                updated_files += 1

    if args.dry_run:
        summary = {
            "dry_run": True,
            "rule": new_rule,
            "matched_events": matched_count,
            "would_update_events": updated_count,
        }
        sys.stdout.write(one_line_json(summary) + "\n")
        return EXIT_OK

    assert k_enc is not None and k_mac is not None
    rulebook.setdefault("rules", []).append(new_rule)
    if args.feedback_id:
        applied = rulebook.setdefault("applied_feedback_ids", [])
        if args.feedback_id not in applied:
            applied.append(args.feedback_id)
    saved_path = save_rulebook(root, rulebook, k_enc, k_mac)

    result = {
        "dry_run": False,
        "rule_id": new_rule["id"],
        "rules_path": str(saved_path),
        "retroactive": bool(args.retroactive),
        "matched_events": matched_count,
        "updated_events": updated_count,
        "updated_files": updated_files,
    }
    sys.stdout.write(one_line_json(result) + "\n")
    return EXIT_OK


# ---------------------------------------------------------------------------
# Argument Parser & Entrypoint
# ---------------------------------------------------------------------------

def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="naru_read.py",
        description="Naru v2.0 AI Reader SDK & encrypted archive CLI",
    )
    sub = parser.add_subparsers(dest="command", required=True)

    p_query = sub.add_parser("query", help="Query daily event JSONL logs")
    p_query.add_argument("--root", default=".", help="Path to Naru_Archive root")
    p_query.add_argument("--since", default=None, help="Start date (YYYY-MM-DD) or ISO-8601")
    p_query.add_argument("--until", default=None, help="End date (YYYY-MM-DD) or ISO-8601")
    p_query.add_argument("--tag", default=None, help="Filter by resolved tag")
    p_query.add_argument("--app", default=None, help="Filter by app name or package (substring)")
    p_query.add_argument("--kind", default=None, help="Filter by event kind")
    p_query.add_argument("--limit", type=int, default=None, help="Maximum number of events")
    p_query.add_argument("--no-rules", action="store_true", help="Do not apply local ai_rules")
    p_query.add_argument("--json", action="store_true", help="Emit JSONL instead of summary")
    p_query.add_argument("--key", default=None, help="NARU_KEY override (prefer NARU_KEY env)")

    p_dec = sub.add_parser("decrypt-audio", help="Decrypt streaming .m4a.naru recording")
    p_dec.add_argument("--input", required=True, help="Input .m4a.naru path")
    p_dec.add_argument("--output", required=True, help="Output .m4a path")
    p_dec.add_argument("--key", default=None, help="NARU_KEY override (prefer NARU_KEY env)")

    p_fb = sub.add_parser("pending-feedback", help="List unapplied tag_feedback events")
    p_fb.add_argument("--root", default=".", help="Path to Naru_Archive root")
    p_fb.add_argument("--since", default=None, help="Start date (YYYY-MM-DD) or ISO-8601")
    p_fb.add_argument("--json", action="store_true", help="Emit JSONL instead of summary")
    p_fb.add_argument("--key", default=None, help="NARU_KEY override (prefer NARU_KEY env)")

    p_rule = sub.add_parser("add-rule", help="Validate & add classification rule")
    p_rule.add_argument("--tag", required=True, help="Target tag name")
    p_rule.add_argument("--pkg", default="", help="Exact package name matcher")
    p_rule.add_argument("--channel", default="", help="Exact channel_id matcher")
    p_rule.add_argument("--sender", default="", help="Exact sender matcher")
    p_rule.add_argument("--pattern", default="", help="Regex matcher (title/body)")
    p_rule.add_argument("--feedback-id", default=None, help="Mark tag_feedback id as applied")
    p_rule.add_argument("--root", default=".", help="Path to Naru_Archive root")
    p_rule.add_argument("--dry-run", action="store_true", help="Evaluate matches without writing")
    p_rule.add_argument(
        "--retroactive",
        action="store_true",
        help="Re-evaluate local YYYY-MM/events/*.jsonl (skipping tag_feedback)",
    )
    p_rule.add_argument("--key", default=None, help="NARU_KEY override (prefer NARU_KEY env)")

    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        if args.command == "query":
            return cmd_query(args)
        if args.command == "decrypt-audio":
            return cmd_decrypt_audio(args)
        if args.command == "pending-feedback":
            return cmd_pending_feedback(args)
        if args.command == "add-rule":
            return cmd_add_rule(args)
        parser.error(f"Unknown command: {args.command}")
        return EXIT_USAGE
    except NaruError as exc:
        sys.stderr.write(f"error: {exc}\n")
        return exc.exit_code


if __name__ == "__main__":
    raise SystemExit(main())
