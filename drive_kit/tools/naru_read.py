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
    "a" * 28, "a" * 28 + "!", "0" * 28, "0" * 28 + "!",
    "x" * 28 + "\n", " " * 28, "a " * 20 + "!", "ab" * 20 + "!",
)

EXIT_OK, EXIT_ERROR, EXIT_USAGE = 0, 1, 2


class NaruError(Exception): exit_code: int = EXIT_ERROR
class NaruCryptoError(NaruError): exit_code: int = EXIT_ERROR
class NaruValidationError(NaruError): exit_code: int = EXIT_USAGE


def b64url_encode_nopad(data: bytes) -> str: return base64.urlsafe_b64encode(data).decode("ascii").rstrip("=")
def b64url_decode_nopad(text: str) -> bytes:
    if not isinstance(text, str) or not B64URL_PATTERN.match(text) or len(text) % 4 == 1:
        raise NaruCryptoError("Invalid unpadded Base64URL encoding")
    try: raw = base64.urlsafe_b64decode(text + "=" * ((-len(text)) % 4))
    except Exception as exc: raise NaruCryptoError("Invalid Base64URL bytes") from exc
    if b64url_encode_nopad(raw) != text: raise NaruCryptoError("Non-canonical Base64URL trailing bits")
    return raw


_LONE_SURROGATE_RE = re.compile(r"[\ud800-\udfff]")
_FRAC_SEC_RE = re.compile(r"(\.\d+)(?=(?:[+-]\d\d:\d\d|$))")
_TIME_SEP_RE = re.compile(r"[Tt ]")
_ISO_DATE_PREFIX_RE = re.compile(r"^(\d{4}-\d{2}-\d{2})\.jsonl$")


def one_line_json(obj: Any) -> str:
    s = json.dumps(obj, ensure_ascii=False, separators=(",", ":"))
    s = s.replace("\u0085", "\\u0085").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
    return _LONE_SURROGATE_RE.sub(lambda m: f"\\u{ord(m.group(0)):04x}", s)


def _replace_with_retry(src: Path, dst: Path) -> None:
    for attempt in range(5):
        try:
            os.replace(src, dst)
            return
        except PermissionError:
            if attempt == 4:
                raise
            time.sleep(0.05 * (attempt + 1))


def atomic_write_text(path: Path, content: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=f".{path.name}.", suffix=".tmp", dir=str(path.parent))
    tmp_path = Path(tmp_name)
    try:
        with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as fh:
            fh.write(content)
            fh.flush()
            os.fsync(fh.fileno())
        _replace_with_retry(tmp_path, path)
    except BaseException:
        tmp_path.unlink(missing_ok=True)
        raise


def parse_naru_key(key_str: str) -> bytes:
    match = KEY_PATTERN.match(key_str.strip()) if isinstance(key_str, str) else None
    if not match: raise NaruCryptoError("Invalid NARU_KEY format (expected naru1_<43-char base64url>)")
    raw = b64url_decode_nopad(match.group(1))
    if len(raw) != 32: raise NaruCryptoError("NARU_KEY must decode to 32 bytes")
    return raw
def format_naru_key(master_key: bytes) -> str:
    if len(master_key) != 32: raise NaruCryptoError("Master key must be 32 bytes")
    return KEY_PREFIX + b64url_encode_nopad(master_key)
def generate_naru_key() -> str: return format_naru_key(os.urandom(32))
def derive_subkeys(master_key: bytes) -> tuple[bytes, bytes]:
    if len(master_key) != 32: raise NaruCryptoError("Master key must be 32 bytes")
    return (hmac.new(master_key, b"naru:v1:subkey:enc", hashlib.sha256).digest(), hmac.new(master_key, b"naru:v1:subkey:mac", hashlib.sha256).digest())
def compute_event_id(canonical_identity: str, k_mac: bytes | None = None) -> str:
    data = canonical_identity.encode("utf-8")
    return hmac.new(k_mac, data, hashlib.sha256).hexdigest() if k_mac is not None else hashlib.sha256(data).hexdigest()
def resolve_key(cli_key: str | None) -> tuple[bytes, bytes] | None:
    raw = cli_key if cli_key is not None else os.environ.get("NARU_KEY")
    return derive_subkeys(parse_naru_key(raw)) if (raw is not None and raw.strip()) else None


def _is_v1_int(val: Any) -> bool:
    return type(val) is int and val == 1


def classify_line(obj: Any) -> str:
    """Return 'plaintext' or 'encrypted', or raise NaruCryptoError on malformed envelope."""
    if not isinstance(obj, dict):
        raise NaruCryptoError("JSONL line must be a JSON object")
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
    if "encrypted" in envelope: raise NaruCryptoError("Line is marked plaintext, not encrypted envelope")
    event_id, ts_ms, nonce_str, ct_str = envelope.get("id"), envelope.get("ts_ms"), envelope.get("nonce"), envelope.get("ct")
    if not isinstance(event_id, str) or not event_id: raise NaruCryptoError("Envelope missing valid id")
    if not isinstance(ts_ms, int) or isinstance(ts_ms, bool): raise NaruCryptoError("Envelope missing valid integer ts_ms")
    if not isinstance(nonce_str, str) or not isinstance(ct_str, str): raise NaruCryptoError("Envelope missing nonce/ct")
    nonce, ct = b64url_decode_nopad(nonce_str), b64url_decode_nopad(ct_str)
    if len(nonce) != 12: raise NaruCryptoError("Envelope nonce must be 12 bytes")
    if len(ct) < GCM_TAG_LEN: raise NaruCryptoError("Envelope ciphertext shorter than GCM tag")
    try: pt = AESGCM(k_enc).decrypt(nonce, ct, f"naru:v1:{event_id}:{ts_ms}".encode("utf-8"))
    except InvalidTag as exc: raise NaruCryptoError(f"Line authentication failed for id={event_id}") from exc
    try: inner = json.loads(pt.decode("utf-8"))
    except Exception as exc: raise NaruCryptoError("Decrypted payload is not valid UTF-8 JSON") from exc
    inner_ts = inner.get("ts_ms") if isinstance(inner, dict) else None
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


def encrypt_audio_stream(fin: BinaryIO, fout: BinaryIO, k_enc: bytes, nonce_prefix: bytes | None = None) -> int:
    if nonce_prefix is None:
        nonce_prefix = os.urandom(8)
    elif len(nonce_prefix) != 8:
        raise NaruCryptoError("Blob nonce_prefix must be 8 bytes")
    fout.write(BLOB_MAGIC + nonce_prefix)
    aesgcm = AESGCM(k_enc)
    chunk_idx, total_plain = 0, 0
    buf = fin.read(BLOB_CHUNK_SIZE)
    if not buf:
        ct = aesgcm.encrypt(nonce_prefix + struct.pack(">I", 0), b"", b"naru-blob:v1:0:1")
        fout.write(struct.pack(">I", len(ct)) + ct)
        return 0
    while buf:
        next_buf = fin.read(BLOB_CHUNK_SIZE) if len(buf) == BLOB_CHUNK_SIZE else b""
        is_final = 1 if not next_buf else 0
        nonce = nonce_prefix + struct.pack(">I", chunk_idx)
        ct = aesgcm.encrypt(nonce, buf, f"naru-blob:v1:{chunk_idx}:{is_final}".encode("utf-8"))
        fout.write(struct.pack(">I", len(ct)) + ct)
        total_plain += len(buf)
        buf = next_buf
        chunk_idx += 1
    return total_plain


def decrypt_audio_stream(fin: BinaryIO, fout: BinaryIO, k_enc: bytes) -> int:
    header = _read_exact(fin, 16)
    if header[:8] != BLOB_MAGIC:
        raise NaruCryptoError("Invalid NARUENC1 header magic")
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
        len_bytes = peek + _read_exact(fin, 3)
        chunk_idx += 1
    return total_bytes


def decrypt_audio_file(input_path: Path, output_path: Path, k_enc: bytes) -> int:
    if not input_path.is_file():
        raise NaruError(f"Input file not found: {input_path}")
    same = False
    try:
        same = (output_path.exists() and os.path.samefile(input_path, output_path)) or (
            input_path.resolve() == output_path.resolve()
        )
    except OSError:
        same = False
    if same:
        raise NaruValidationError("Refusing to overwrite input audio file in place")
    output_path.parent.mkdir(parents=True, exist_ok=True)
    with input_path.open("rb") as fin:
        fd, tmp_name = tempfile.mkstemp(prefix=f".{output_path.name}.", suffix=".tmp", dir=str(output_path.parent))
        tmp_path = Path(tmp_name)
        try:
            with os.fdopen(fd, "wb") as fout:
                total = decrypt_audio_stream(fin, fout, k_enc)
                fout.flush()
                os.fsync(fout.fileno())
            _replace_with_retry(tmp_path, output_path)
            return total
        except BaseException:
            tmp_path.unlink(missing_ok=True)
            raise


def _local_tz() -> dt.tzinfo: return dt.datetime.now().astimezone().tzinfo or dt.timezone.utc
def parse_iso_timestamp(value: str) -> dt.datetime:
    s = value.strip()
    if s.endswith(("Z", "z")): s = s[:-1] + "+00:00"
    s = _FRAC_SEC_RE.sub(lambda m: "." + (m.group(1)[1:] + "000000")[:6], s, count=1)
    p = dt.datetime.fromisoformat(s)
    return p if p.tzinfo is not None else p.replace(tzinfo=_local_tz())
def parse_time_bound(value: str, is_until: bool) -> tuple[str, Any]:
    s = value.strip()
    if DATE_ONLY_PATTERN.match(s):
        try: return ("date", dt.date.fromisoformat(s))
        except ValueError as exc: raise NaruValidationError(f"Invalid date: {value!r}") from exc
    if not _TIME_SEP_RE.search(s): raise NaruValidationError(f"Invalid ISO-8601 timestamp: {value!r}")
    try: return ("instant_ms", int(parse_iso_timestamp(s).timestamp() * 1000))
    except ValueError as exc: raise NaruValidationError(f"Invalid ISO-8601 timestamp: {value!r}") from exc
def _event_tz(event: dict[str, Any]) -> dt.tzinfo:
    iso = event.get("iso_time")
    if isinstance(iso, str) and iso.strip():
        try:
            p = parse_iso_timestamp(iso)
            if p.tzinfo is not None: return p.tzinfo
        except ValueError: pass
    return _local_tz()
def event_in_range(event: dict[str, Any], since_b: tuple[str, Any] | None, until_b: tuple[str, Any] | None) -> bool:
    ts = event.get("ts_ms")
    if not isinstance(ts, int) or isinstance(ts, bool): return False
    tz = _event_tz(event)
    if since_b is not None:
        k, v = since_b
        if ts < (int(dt.datetime(v.year, v.month, v.day, tzinfo=tz).timestamp() * 1000) if k == "date" else v): return False
    if until_b is not None:
        k, v = until_b
        if k == "date":
            nxt = v + dt.timedelta(days=1)
            um = int(dt.datetime(nxt.year, nxt.month, nxt.day, tzinfo=tz).timestamp() * 1000) - 1
        else: um = v
        if ts > um: return False
    return True


# ---------------------------------------------------------------------------
# ReDoS Guard & Regex Validation
# ---------------------------------------------------------------------------

_CHAR_CLASS_WILDCARD = object()
_DISJOINT_SHORTHANDS = frozenset({
    ("\\d", "\\s"), ("\\s", "\\d"), ("\\d", "\\D"), ("\\D", "\\d"),
    ("\\w", "\\W"), ("\\W", "\\w"), ("\\s", "\\S"), ("\\S", "\\s"),
})


_SIMPLE_ESCAPES = {"n": "\n", "r": "\r", "t": "\t", "f": "\f", "v": "\v", "a": "\a"}
_MAX_QUANT_REP = 32


class _AtomDesc:
    """Lightweight descriptor of a regex atom for O(1) disjointness checks."""

    __slots__ = ("kind", "raw", "chars", "ignore_case", "_compiled")

    def __init__(self, kind: str, raw: str = "", chars: set[str] | None = None, ignore_case: bool = False) -> None:
        self.kind, self.raw, self.chars, self.ignore_case = kind, raw, (chars or set()), ignore_case
        self._compiled: re.Pattern[str] | None = None

    def matches_char(self, ch: str) -> bool:
        if self.kind == "wildcard":
            return ch != "\n"
        if self.kind == "literal":
            return ch in self.chars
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
            if hi < lo or hi - lo > 128: return None
            for cp in range(lo, hi + 1): chars |= _expand_icase(chr(cp), icase)
            i += 3
        else: chars |= _expand_icase(body[i], icase); i += 1
    return chars

def _atoms_disjoint(a: _AtomDesc, b: _AtomDesc) -> bool:
    if a.kind in ("wildcard", "group", "anchor") or b.kind in ("wildcard", "group", "anchor"): return False
    if a.kind == "literal" and b.kind == "literal": return not (a.chars & b.chars)
    if a.kind == "literal" and b.kind in ("shorthand", "class"): return bool(a.chars) and not any(b.matches_char(c) for c in a.chars)
    if b.kind == "literal" and a.kind in ("shorthand", "class"): return bool(b.chars) and not any(a.matches_char(c) for c in b.chars)
    if a.kind == "shorthand" and b.kind == "class":
        cs = _expand_simple_class(b.raw, b.ignore_case)
        return cs is not None and not any(a.matches_char(c) for c in cs)
    if b.kind == "shorthand" and a.kind == "class":
        cs = _expand_simple_class(a.raw, a.ignore_case)
        return cs is not None and not any(b.matches_char(c) for c in cs)
    if a.kind == "shorthand" and b.kind == "shorthand": return (a.raw, b.raw) in _DISJOINT_SHORTHANDS
    return False


def _is_broad_atom(desc: _AtomDesc) -> bool:
    if desc.kind == "wildcard": return True
    if desc.kind == "shorthand" and desc.raw in ("\\w", "\\D", "\\S", "\\W"): return True
    return desc.kind == "class" and (desc.raw.startswith("[^") or any(p in desc.raw for p in ("\\s\\S", "\\S\\s", "\\d\\D", "\\D\\d", "\\w\\W", "\\W\\w")))

class _RegexParser:
    """O(|pattern|) static regex AST analyzer to reject nested and polynomial ReDoS constructs."""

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
        ambiguous_alt = branches[0][2] if len(branches) == 1 else can_empty or any(b[2] for b in branches)
        if len(branches) > 1 and not ambiguous_alt:
            seen_chars: set[str] = set()
            has_wild = False
            for _, _, _, firsts, _, _ in branches:
                if firsts is _CHAR_CLASS_WILDCARD:
                    if has_wild or seen_chars: ambiguous_alt = True; break
                    has_wild = True
                elif has_wild or (seen_chars & firsts): ambiguous_alt = True; break  # type: ignore[operator]
                else: seen_chars |= firsts  # type: ignore[operator]
        merged_firsts: set[str] | object = set()
        for _, _, _, firsts, _, _ in branches:
            merged_firsts = _CHAR_CLASS_WILDCARD if (firsts is _CHAR_CLASS_WILDCARD or merged_firsts is _CHAR_CLASS_WILDCARD) else (merged_firsts | firsts)  # type: ignore[operator]
        return has_quant, can_empty, ambiguous_alt, merged_firsts, max((b[4] for b in branches), default=0), max((b[5] for b in branches), default=0)

    @staticmethod
    def _check_unbounded_limits(wildcard_unbounded: int, seg_count: int) -> None:
        if wildcard_unbounded >= 2: raise NaruValidationError("Unsafe regex: multiple unbounded wildcards are not allowed (ReDoS guard)")
        if seg_count >= 3: raise NaruValidationError("Unsafe regex: too many unbounded quantifiers without disjoint boundary (ReDoS guard)")

    def _parse_seq(self, in_group: bool) -> tuple[bool, bool, bool, set[str] | object, int, int]:
        has_quant, all_can_empty, ambiguous_alt, collecting_first = False, True, False, True
        first_chars: set[str] | object = set()
        wildcard_unbounded, seg_group_unbounded = 0, 0
        seg_unbounded: list[_AtomDesc] = []
        prev_repeat: _AtomDesc | None = None

        while self.pos < self.n:
            ch = self._peek()
            if ch == "|" or (in_group and ch == ")"): break
            atom_quant, atom_empty, atom_ambig, atom_firsts, is_group, atom_desc, sub_wild, sub_seg = self._parse_atom()
            q_kind, q_nullable = self._parse_quantifier()
            if q_kind is not None:
                is_rep = q_kind in ("unbounded", "bounded_gt1")
                if is_rep and atom_quant: raise NaruValidationError("Unsafe regex: nested quantifiers are not allowed (ReDoS guard)")
                if q_kind == "unbounded" and atom_empty and is_group: raise NaruValidationError("Unsafe regex: quantified group can match empty string (ReDoS guard)")
                if is_rep and atom_ambig: raise NaruValidationError("Unsafe regex: quantified overlapping alternation is not allowed (ReDoS guard)")
                has_quant = True
                if q_nullable: atom_empty = True
                if is_rep and prev_repeat is not None and not _atoms_disjoint(prev_repeat, atom_desc):
                    raise NaruValidationError("Unsafe regex: adjacent overlapping quantifiers are not allowed (ReDoS guard)")
                if q_kind == "unbounded":
                    if _is_broad_atom(atom_desc): wildcard_unbounded += 1
                    seg_unbounded.append(atom_desc)
                    self._check_unbounded_limits(wildcard_unbounded, len(seg_unbounded) + seg_group_unbounded)
                    prev_repeat = atom_desc
                elif q_kind == "bounded_gt1":
                    if not q_nullable: prev_repeat = atom_desc
                elif q_kind in ("optional", "bounded_1") and is_group and (sub_wild > 0 or sub_seg > 0):
                    if prev_repeat is not None: raise NaruValidationError("Unsafe regex: quantified atom adjacent to unbounded group is not allowed (ReDoS guard)")
                    wildcard_unbounded += sub_wild; seg_group_unbounded += sub_seg
                    self._check_unbounded_limits(wildcard_unbounded, len(seg_unbounded) + seg_group_unbounded)
                    prev_repeat = _AtomDesc("group")
                elif not atom_empty and q_kind != "optional":
                    if seg_unbounded and seg_group_unbounded == 0 and all(_atoms_disjoint(u, atom_desc) for u in seg_unbounded):
                        seg_unbounded.clear()
                    if prev_repeat is not None and _atoms_disjoint(prev_repeat, atom_desc): prev_repeat = None
            else:
                has_quant = has_quant or atom_quant
                if is_group and (sub_wild > 0 or sub_seg > 0):
                    if prev_repeat is not None: raise NaruValidationError("Unsafe regex: quantified atom adjacent to unbounded group is not allowed (ReDoS guard)")
                    wildcard_unbounded += sub_wild; seg_group_unbounded += sub_seg
                    self._check_unbounded_limits(wildcard_unbounded, len(seg_unbounded) + seg_group_unbounded)
                    prev_repeat = _AtomDesc("group")
                elif not atom_empty:
                    if seg_unbounded and seg_group_unbounded == 0 and all(_atoms_disjoint(u, atom_desc) for u in seg_unbounded):
                        seg_unbounded.clear()
                    if prev_repeat is not None and _atoms_disjoint(prev_repeat, atom_desc):
                        prev_repeat = None

            ambiguous_alt = ambiguous_alt or atom_ambig
            if collecting_first:
                first_chars = _CHAR_CLASS_WILDCARD if (atom_firsts is _CHAR_CLASS_WILDCARD or first_chars is _CHAR_CLASS_WILDCARD) else (first_chars | atom_firsts)  # type: ignore[operator]
                if not atom_empty: collecting_first = False
            all_can_empty = all_can_empty and atom_empty
        return has_quant, all_can_empty, ambiguous_alt, first_chars, wildcard_unbounded, len(seg_unbounded) + seg_group_unbounded

    def _read_hex_escape(self, width: int) -> str:
        hx = self.p[self.pos : self.pos + width]
        if len(hx) != width or not re.fullmatch(r"[0-9A-Fa-f]+", hx):
            raise NaruValidationError(f"Invalid hex escape in regex (expected {width} digits)")
        self.pos += width
        cp = int(hx, 16)
        if cp > 0x10FFFF:
            raise NaruValidationError("Unicode escape out of range in regex")
        return chr(cp)

    def _parse_atom(self) -> tuple[bool, bool, bool, set[str] | object, bool, _AtomDesc, int, int]:
        ch = self.p[self.pos]
        if ch == "\\":
            self.pos += 1
            if self.pos >= self.n:
                raise NaruValidationError("Invalid trailing backslash in regex")
            esc = self.p[self.pos]
            self.pos += 1
            if esc.isdigit():
                raise NaruValidationError("Unsafe regex: numeric escapes/backreferences are not allowed")
            if esc in ("N", "k"):
                raise NaruValidationError(f"Unsafe regex: unsupported escape '\\{esc}'")
            if esc in ("b", "B", "A", "Z"):
                return False, True, False, set(), False, _AtomDesc("anchor"), 0, 0
            if esc in ("d", "D", "w", "W", "s", "S"):
                return False, False, False, _CHAR_CLASS_WILDCARD, False, _AtomDesc("shorthand", "\\" + esc, ignore_case=self.ignore_case), 0, 0
            lit = _SIMPLE_ESCAPES.get(esc) or (self._read_hex_escape({"x": 2, "u": 4, "U": 8}[esc]) if esc in ("x", "u", "U") else esc)
            cs = _expand_icase(lit, self.ignore_case)
            return False, False, False, cs, False, _AtomDesc("literal", chars=cs, ignore_case=self.ignore_case), 0, 0

        if ch == "[":
            start = self.pos
            self._skip_char_class()
            return False, False, False, _CHAR_CLASS_WILDCARD, False, _AtomDesc("class", self.p[start : self.pos], ignore_case=self.ignore_case), 0, 0

        if ch == "(":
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
                    end_comment = self.p.find(")", self.pos)
                    if end_comment == -1:
                        raise NaruValidationError("Unterminated regex comment")
                    self.pos = end_comment + 1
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
            sub_quant, sub_empty, sub_ambig, sub_firsts, sub_wild, sub_seg = self._parse_alt(in_group=True)
            self.ignore_case = saved_icase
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
        cs = _expand_icase(ch, self.ignore_case)
        return False, False, False, cs, False, _AtomDesc("literal", chars=cs, ignore_case=self.ignore_case), 0, 0

    def _skip_char_class(self) -> None:
        self.pos += 1
        if self._peek() == "^": self.pos += 1
        if self._peek() == "]": self.pos += 1
        while self.pos < self.n:
            c = self.p[self.pos]; self.pos += 1
            if c == "\\" and self.pos < self.n: self.pos += 1
            elif c == "]": return
        raise NaruValidationError("Unterminated '[' in regex")
    def _parse_quantifier(self) -> tuple[str | None, bool]:
        if self.pos >= self.n: return None, False
        ch, kind, nullable = self._peek(), None, False
        if ch in ("*", "+", "?"):
            self.pos += 1; kind, nullable = {"*": ("zero_or_more", True), "+": ("unbounded", False), "?": ("optional", True)}[ch]
        elif ch == "{":
            m = re.match(r"^\{(\d*)(?:,(\d*))?\}", self.p[self.pos :])
            if m and not (m.group(1) == "" and m.group(2) in (None, "")):
                self.pos += len(m.group(0)); lo, hi_s = (int(m.group(1)) if m.group(1) else 0), m.group(2)
                if lo > _MAX_QUANT_REP: raise NaruValidationError(f"Unsafe regex: quantifier repeat > {_MAX_QUANT_REP}")
                nullable = (lo == 0)
                if hi_s is None:
                    if lo == 0: raise NaruValidationError("Unsafe regex: {0} quantifier is not allowed")
                    kind = "bounded_gt1" if lo > 1 else "bounded_1"
                elif hi_s == "": kind = "zero_or_more" if lo == 0 else "unbounded"
                else:
                    hi = int(hi_s)
                    if hi < lo or hi > _MAX_QUANT_REP or hi == 0: raise NaruValidationError(f"Invalid or unsafe {{min,max}} quantifier (max <= {_MAX_QUANT_REP})")
                    kind = "optional" if (lo == 0 and hi == 1) else ("bounded_gt1" if hi > 1 else "bounded_1")
        if kind is not None and self._peek() in ("?", "+"): self.pos += 1
        return ("unbounded" if kind == "zero_or_more" else kind), nullable
def validate_regex(pattern: str) -> re.Pattern[str]:
    if not isinstance(pattern, str) or not pattern: raise NaruValidationError("Regex pattern must be non-empty")
    if len(pattern) > MAX_REGEX_LEN: raise NaruValidationError(f"Regex pattern exceeds max length ({MAX_REGEX_LEN} chars)")
    try: compiled = re.compile(pattern)
    except re.error as exc: raise NaruValidationError(f"Invalid regex syntax: {exc}") from exc
    _RegexParser(pattern).parse()
    for probe in ADVERSARIAL_PROBES:
        t0 = time.perf_counter(); compiled.search(probe); el = time.perf_counter() - t0
        if el > REGEX_PROBE_TIMEOUT_SEC: raise NaruValidationError(f"Unsafe regex rejected by timing guard ({el:.3f}s > {REGEX_PROBE_TIMEOUT_SEC}s)")
    return compiled


# ---------------------------------------------------------------------------
# Archive & Rulebook Operations
# ---------------------------------------------------------------------------

def _bound_to_date(bound: tuple[str, Any] | None) -> dt.date | None:
    if bound is None:
        return None
    return bound[1] if bound[0] == "date" else dt.datetime.fromtimestamp(bound[1] / 1000.0, tz=dt.timezone.utc).date()


def iter_event_files(
    root: Path,
    since_bound: tuple[str, Any] | None = None,
    until_bound: tuple[str, Any] | None = None,
) -> list[Path]:
    if not root.exists():
        return []
    min_d, max_d = _bound_to_date(since_bound), _bound_to_date(until_bound)
    lo = (min_d - dt.timedelta(days=2)) if min_d else None
    hi = (max_d + dt.timedelta(days=2)) if max_d else None
    files: list[Path] = []
    for month_dir in sorted(root.iterdir()):
        if month_dir.is_dir() and MONTH_DIR_PATTERN.match(month_dir.name):
            events_dir = month_dir / "events"
            if events_dir.is_dir():
                for p in sorted(events_dir.iterdir()):
                    m = _ISO_DATE_PREFIX_RE.match(p.name) if p.is_file() else None
                    if not m:
                        continue
                    try:
                        fday = dt.date.fromisoformat(m.group(1))
                    except ValueError:
                        continue
                    if (lo and fday < lo) or (hi and fday > hi):
                        continue
                    files.append(p)
    return files


def _read_jsonl_entries(
    jsonl_path: Path, k_enc: bytes | None, strict_encrypted: bool = False
) -> list[tuple[str, str, str, int, dict[str, Any]]]:
    """Read (raw_line, mode, event_id, ts_ms, inner_dict) in a single pass."""
    entries: list[tuple[str, str, str, int, dict[str, Any]]] = []
    try:
        raw_text = jsonl_path.read_text(encoding="utf-8")
    except (OSError, UnicodeDecodeError) as exc:
        raise NaruCryptoError(f"Failed reading {jsonl_path}: {exc}") from exc
    for line_no, raw_line in enumerate(re.split(r"\r\n|\n|\r", raw_text), start=1):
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
                raise NaruCryptoError(f"Encrypted line at {jsonl_path}:{line_no} requires valid NARU_KEY")
            inner = decrypt_line(obj, k_enc)
            event_id, ts_ms = str(obj["id"]), int(obj["ts_ms"])
        else:
            if strict_encrypted:
                raise NaruCryptoError(f"Plaintext line rejected under --strict-encrypted at {jsonl_path}:{line_no}")
            inner = obj
            event_id = str(obj.get("id", ""))
            ts_ms_val = obj.get("ts_ms")
            if not isinstance(ts_ms_val, int) or isinstance(ts_ms_val, bool):
                raise NaruCryptoError(f"Plaintext line missing integer ts_ms at {jsonl_path}:{line_no}")
            ts_ms = ts_ms_val
        entries.append((stripped, mode, event_id, ts_ms, inner))
    return entries


def read_jsonl_events(
    jsonl_path: Path, k_enc: bytes | None, strict_encrypted: bool = False
) -> list[tuple[str, str, int, dict[str, Any]]]:
    """Return list of (mode, event_id, ts_ms, inner_dict); fails closed without k_enc on encrypted lines."""
    return [(mode, eid, ts_ms, inner) for _, mode, eid, ts_ms, inner in _read_jsonl_entries(jsonl_path, k_enc, strict_encrypted)]


def _iter_archive_events(
    root: Path,
    k_enc: bytes | None,
    since_bound: tuple[str, Any] | None = None,
    until_bound: tuple[str, Any] | None = None,
    strict_encrypted: bool = False,
) -> list[tuple[str, dict[str, Any]]]:
    matched: list[tuple[str, dict[str, Any]]] = []
    for jsonl_file in iter_event_files(root, since_bound, until_bound):
        for _, event_id, _, inner in read_jsonl_events(jsonl_file, k_enc, strict_encrypted):
            if event_in_range(inner, since_bound, until_bound):
                matched.append((event_id, inner))
    return matched


def rules_file_path(root: Path) -> Path:
    return root / "rules" / "ai_rules.json.naru"


def load_rulebook(root: Path, k_enc: bytes | None) -> dict[str, Any]:
    path = rules_file_path(root)
    if not path.is_file():
        return {"ts_ms": 0, "version": 1, "applied_feedback_ids": [], "rules": []}
    try:
        lines = [ln.strip() for ln in re.split(r"\r\n|\n|\r", path.read_text(encoding="utf-8")) if ln.strip()]
    except (OSError, UnicodeDecodeError) as exc:
        raise NaruCryptoError(f"Failed reading rulebook {path}: {exc}") from exc
    if len(lines) != 1:
        raise NaruCryptoError(f"Rulebook must contain exactly 1 encrypted envelope line (got {len(lines)})")
    try:
        envelope = json.loads(lines[0])
    except json.JSONDecodeError as exc:
        raise NaruCryptoError(f"Corrupt rulebook JSON at {path}: {exc}") from exc
    if classify_line(envelope) != "encrypted":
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
    payload = {
        "ts_ms": int(time.time() * 1000),
        "version": 1,
        "applied_feedback_ids": list(dict.fromkeys(str(x) for x in rulebook.get("applied_feedback_ids", []))),
        "rules": list(rulebook.get("rules", [])),
    }
    line = encrypt_line(payload, compute_event_id("rules:v1:ai_rules", k_mac), k_enc) + "\n"
    target = rules_file_path(root)
    atomic_write_text(target, line)
    return target


def compile_rule(rule: dict[str, Any]) -> tuple[dict[str, Any], re.Pattern[str] | None]:
    pat_str = rule.get("pattern") or ""
    return rule, validate_regex(pat_str) if pat_str else None


def event_matches_rule(
    event: dict[str, Any], rule: dict[str, Any], compiled_pattern: re.Pattern[str] | None = None
) -> bool:
    pkg_m, chan_m = rule.get("pkg") or "", rule.get("channel_id") or ""
    sender_m, pat_m = rule.get("sender") or "", rule.get("pattern") or ""
    eff_sender = "" if sender_m == "*" else sender_m
    if not any((pkg_m, chan_m, eff_sender, pat_m)):
        return False
    if pkg_m and (event.get("pkg") or "") != pkg_m:
        return False
    if chan_m and (event.get("channel_id") or "") != chan_m:
        return False
    if eff_sender and (event.get("sender") or "") != eff_sender:
        return False
    if pat_m:
        regex = compiled_pattern if compiled_pattern is not None else validate_regex(pat_m)
        if not regex.search(f"{event.get('title') or ''}\n{event.get('body') or ''}"):
            return False
    return True


_EXEMPT_RULE_KINDS = ("tag_feedback", "audio_meta")


def apply_rules_to_event(
    event: dict[str, Any], compiled_rules: list[tuple[dict[str, Any], re.Pattern[str] | None]]
) -> str:
    current_tag = str(event.get("tag") or "unclassified")
    if event.get("kind") in _EXEMPT_RULE_KINDS:
        return current_tag
    matched_tag = current_tag
    for rule, compiled_pat in compiled_rules:
        if event_matches_rule(event, rule, compiled_pat):
            matched_tag = str(rule["tag"])
    return matched_tag


def _event_view(event_id: str, inner: dict[str, Any]) -> dict[str, Any]:
    view = dict(inner)
    if event_id:
        view["id"] = event_id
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
        compiled_rules = [compile_rule(r) for r in load_rulebook(root, k_enc).get("rules", [])]

    results: list[dict[str, Any]] = []
    needle = args.app.lower() if args.app else ""
    for event_id, inner in _iter_archive_events(root, k_enc, since_bound, until_bound, args.strict_encrypted):
        view = _event_view(event_id, inner)
        if compiled_rules:
            view["tag"] = apply_rules_to_event(view, compiled_rules)
        if args.tag and view.get("tag") != args.tag:
            continue
        if args.kind and view.get("kind") != args.kind:
            continue
        if needle and needle not in str(view.get("app", "")).lower() and needle not in str(view.get("pkg", "")).lower():
            continue
        results.append(view)

    results.sort(key=lambda e: int(e.get("ts_ms", 0)))
    if args.limit is not None:
        if args.limit < 0:
            raise NaruValidationError("--limit must be >= 0")
        results = results[: args.limit]

    for ev in results:
        if args.json:
            sys.stdout.write(one_line_json(ev) + "\n")
        else:
            iso = ev.get("iso_time", str(ev.get("ts_ms", "")))
            app = ev.get("app") or ev.get("pkg") or "-"
            preview = f"{ev.get('title') or ''}: {ev.get('body') or ''}".strip(": ")
            sys.stdout.write(f"[{iso}] [{ev.get('tag', 'unclassified')}] ({ev.get('kind', '')}) {app} | {ev.get('sender') or '-'} | {preview}\n")
    return EXIT_OK


def cmd_decrypt_audio(args: argparse.Namespace) -> int:
    keys = resolve_key(args.key)
    if keys is None:
        raise NaruCryptoError("NARU_KEY is required for decrypt-audio")
    total = decrypt_audio_file(Path(args.input), Path(args.output), keys[0])
    sys.stdout.write(f"Decrypted {total} bytes -> {args.output}\n")
    return EXIT_OK


def cmd_pending_feedback(args: argparse.Namespace) -> int:
    root = Path(args.root)
    keys = resolve_key(args.key)
    k_enc = keys[0] if keys else None
    since_bound = parse_time_bound(args.since, is_until=False) if args.since else None
    rulebook = load_rulebook(root, k_enc) if rules_file_path(root).is_file() else {"applied_feedback_ids": []}
    applied = {str(x) for x in rulebook.get("applied_feedback_ids", [])}

    pending: list[dict[str, Any]] = []
    for event_id, inner in _iter_archive_events(root, k_enc, since_bound, None, args.strict_encrypted):
        if inner.get("kind") != "tag_feedback":
            continue
        view = _event_view(event_id, inner)
        fid = str(view.get("id", ""))
        if not fid or fid not in applied:
            pending.append(view)

    pending.sort(key=lambda e: int(e.get("ts_ms", 0)))
    for ev in pending:
        if args.json:
            sys.stdout.write(one_line_json(ev) + "\n")
        else:
            fb = ev.get("feedback") if isinstance(ev.get("feedback"), dict) else {}
            sys.stdout.write(
                f"{ev.get('id', '')} | {fb.get('pkg', ev.get('pkg', ''))} | "
                f"{fb.get('channel_id', ev.get('channel_id', ''))} | "
                f"{fb.get('sender', ev.get('sender', ''))} -> {fb.get('assigned_tag', ev.get('tag', ''))}\n"
            )
    return EXIT_OK


def cmd_add_rule(args: argparse.Namespace) -> int:
    tag = (args.tag or "").strip()
    if not tag:
        raise NaruValidationError("--tag must be non-empty")
    pkg, channel_id, sender, pattern = (args.pkg or "").strip(), (args.channel or "").strip(), (args.sender or "").strip(), args.pattern or ""
    eff_sender = "" if sender == "*" else sender
    if not any((pkg, channel_id, eff_sender, pattern)):
        raise NaruValidationError("add-rule requires at least one non-wildcard matcher: --pkg, --channel, --sender, or --pattern")
    compiled_pat = validate_regex(pattern) if pattern else None

    root = Path(args.root)
    keys = resolve_key(args.key)
    k_enc, k_mac = (keys[0], keys[1]) if keys else (None, None)
    if not args.dry_run and (k_enc is None or k_mac is None):
        raise NaruCryptoError("NARU_KEY is required to write encrypted rules/ai_rules.json.naru")

    rulebook = load_rulebook(root, k_enc) if rules_file_path(root).is_file() else {
        "ts_ms": 0, "version": 1, "applied_feedback_ids": [], "rules": [],
    }
    now_ms = int(time.time() * 1000)
    new_rule = {
        "id": f"r_{len(rulebook.get('rules', [])) + 1}_{now_ms}",
        "tag": tag, "pkg": pkg, "channel_id": channel_id, "sender": sender,
        "pattern": pattern, "created_ms": now_ms,
    }

    matched_count, updated_count, updated_files = 0, 0, 0
    staged_writes: list[tuple[Path, str]] = []
    if args.dry_run or args.retroactive:
        for jsonl_file in iter_event_files(root):
            rebuilt_lines: list[str] = []
            file_changed = False
            for raw_ln, mode, event_id, _, inner in _read_jsonl_entries(jsonl_file, k_enc):
                if inner.get("kind") not in _EXEMPT_RULE_KINDS and event_matches_rule(inner, new_rule, compiled_pat):
                    matched_count += 1
                    if inner.get("tag") != tag:
                        updated_count += 1
                        if args.retroactive and not args.dry_run:
                            modified = dict(inner)
                            modified["tag"] = tag
                            file_changed = True
                            assert k_enc is not None or mode != "encrypted"
                            rebuilt_lines.append(encrypt_line(modified, event_id, k_enc) if mode == "encrypted" else one_line_json(modified))  # type: ignore[arg-type]
                            continue
                if args.retroactive and not args.dry_run:
                    rebuilt_lines.append(raw_ln)
            if args.retroactive and not args.dry_run and file_changed:
                staged_writes.append((jsonl_file, "\n".join(rebuilt_lines) + "\n"))
        for target_path, content in staged_writes:
            atomic_write_text(target_path, content)
            updated_files += 1

    if args.dry_run:
        sys.stdout.write(one_line_json({"dry_run": True, "rule": new_rule, "matched_events": matched_count, "would_update_events": updated_count}) + "\n")
        return EXIT_OK

    assert k_enc is not None and k_mac is not None
    rulebook.setdefault("rules", []).append(new_rule)
    if args.feedback_id and args.feedback_id not in rulebook.setdefault("applied_feedback_ids", []):
        rulebook["applied_feedback_ids"].append(args.feedback_id)
    saved_path = save_rulebook(root, rulebook, k_enc, k_mac)
    sys.stdout.write(one_line_json({
        "dry_run": False, "rule_id": new_rule["id"], "rules_path": str(saved_path),
        "retroactive": bool(args.retroactive), "matched_events": matched_count,
        "updated_events": updated_count, "updated_files": updated_files,
    }) + "\n")
    return EXIT_OK


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="naru_read.py", description="Naru v2.0 AI Reader SDK & encrypted archive CLI")
    sub = parser.add_subparsers(dest="command", required=True)

    p_query = sub.add_parser("query", help="Query daily event JSONL logs")
    for flag, hlp in (("--until", "End date (YYYY-MM-DD) or ISO-8601"), ("--tag", "Filter by resolved tag"), ("--app", "Filter by app or package"), ("--kind", "Filter by event kind")):
        p_query.add_argument(flag, default=None, help=hlp)
    p_query.add_argument("--limit", type=int, default=None, help="Maximum number of events")
    p_query.add_argument("--no-rules", action="store_true", help="Do not apply local ai_rules")

    p_dec = sub.add_parser("decrypt-audio", help="Decrypt streaming .m4a.naru recording")
    p_dec.add_argument("--input", required=True, help="Input .m4a.naru path")
    p_dec.add_argument("--output", required=True, help="Output .m4a path")

    p_fb = sub.add_parser("pending-feedback", help="List unapplied tag_feedback events")

    p_rule = sub.add_parser("add-rule", help="Validate & add classification rule")
    p_rule.add_argument("--tag", required=True, help="Target tag name")
    for flag, hlp in (("--pkg", "Package matcher"), ("--channel", "Channel matcher"), ("--sender", "Sender matcher"), ("--pattern", "Regex matcher")):
        p_rule.add_argument(flag, default="", help=hlp)
    p_rule.add_argument("--feedback-id", default=None, help="Mark tag_feedback id as applied")
    p_rule.add_argument("--dry-run", action="store_true", help="Evaluate matches without writing")
    p_rule.add_argument("--retroactive", action="store_true", help="Re-evaluate local YYYY-MM/events/*.jsonl")

    for p in (p_query, p_fb, p_rule):
        p.add_argument("--root", default=".", help="Path to Naru_Archive root")
    for p in (p_query, p_fb):
        p.add_argument("--since", default=None, help="Start date (YYYY-MM-DD) or ISO-8601")
        p.add_argument("--json", action="store_true", help="Emit JSONL instead of summary")
        p.add_argument("--strict-encrypted", action="store_true", help="Reject plaintext JSONL lines")
    for p in (p_query, p_dec, p_fb, p_rule):
        p.add_argument("--key", default=None, help="NARU_KEY override (prefer NARU_KEY env)")
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    handlers = {"query": cmd_query, "decrypt-audio": cmd_decrypt_audio, "pending-feedback": cmd_pending_feedback, "add-rule": cmd_add_rule}
    try:
        fn = handlers.get(args.command)
        return fn(args) if fn is not None else (parser.error(f"Unknown command: {args.command}") or EXIT_USAGE)
    except NaruError as exc:
        sys.stderr.write(f"error: {exc}\n")
        return exc.exit_code


if __name__ == "__main__":
    raise SystemExit(main())
