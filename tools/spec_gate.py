#!/usr/bin/env python3
"""Naru v2.0 Upfront Self-Verification Gate (`tools/spec_gate.py`).

Pure Python stdlib gate enforcing static, security, hygiene, cross-test,
APK manifest/AXML parity, and runtime smoke checks per design unit (U1-U6).
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parent.parent
SRC_PKG_DIR = REPO_ROOT / "src" / "io" / "github" / "nowwcastle" / "naru"
TEST_PKG_DIR = REPO_ROOT / "test" / "io" / "github" / "nowwcastle" / "naru"
MANIFEST_CORE = REPO_ROOT / "manifest" / "AndroidManifest.core.xml"
MANIFEST_FULL = REPO_ROOT / "manifest" / "AndroidManifest.full.xml"
DRIVE_KIT_AGENTS = REPO_ROOT / "drive_kit" / "AGENTS.md"
DRIVE_KIT_READER = REPO_ROOT / "drive_kit" / "tools" / "naru_read.py"
AUDIT_DOC = REPO_ROOT / "docs" / "HARDENING_AUDIT.md"
PRIVACY_MD = REPO_ROOT / "PRIVACY.md"
PAGES_INDEX = REPO_ROOT / "docs" / "index.html"
PAGES_PRIVACY = REPO_ROOT / "docs" / "privacy.html"
RELEASE_CHECKLIST = REPO_ROOT / "docs" / "RELEASE_CHECKLIST.md"
CORE_APK = REPO_ROOT / "build" / "naru-core.apk"
FULL_APK = REPO_ROOT / "build" / "naru-full.apk"
SMOKE_REPORT = REPO_ROOT / ".sdlc-automate" / "runtime-smoke-report.json"
SDLC_STATE = REPO_ROOT / ".sdlc-automate" / "state.json"

ALL_UNITS = ("U1", "U2", "U3", "U4", "U5", "U6")
KAT_KEY = "naru1_" + "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"

REQUIRED_SRC_CLASSES = (
    "Crypto.java",
    "Masker.java",
    "OutboxStore.java",
    "StorageSink.java",
    "GoogleDriveSink.java",
    "WebhookSink.java",
    "SinkDispatcher.java",
    "OAuthPkce.java",
    "SafAudioCollector.java",
)

PURE_JAVA_CORE_FILES = (
    "MiniJson.java",
    "Crypto.java",
    "Masker.java",
    "EventRules.java",
    "DriveRules.java",
    "DriveException.java",
    "DriveClient.java",
    "OAuthPkce.java",
    "WebhookClient.java",
)

PURE_JAVA_TEST_MAIN_CLASSES = (
    "CryptoTest",
    "MaskerTest",
    "EventRulesTest",
    "DriveAndWebhookTest",
)

HYGIENE_EXCLUDED_DIRS = {
    ".git",
    "build",
    "out",
    "dist",
    ".sdlc-automate",
    "__pycache__",
    ".pytest_cache",
    ".venv",
    "venv",
    "graft",
    "graphify-out",
}
HYGIENE_EXCLUDED_FILES = {".notebooklm.json"}

BANNED_CREDENTIAL_GLOBS = (
    "*.keystore",
    "*.jks",
    "*.p12",
    "*oauth-client*.json",
    "*client_secret*.json",
)

# Dynamically constructed hygiene patterns so this file never self-matches.
HYGIENE_SECRET_REGEXES = (
    ("oauth_client_secret", re.compile("GOCS" + "PX-[A-Za-z0-9_-]+")),
    ("oauth_refresh_token", re.compile("1//" + "0[A-Za-z0-9_-]{10,}")),
    ("google_access_token", re.compile("ya2" + r"9\.[A-Za-z0-9._-]{20,}")),
    ("google_api_key", re.compile("AIz" + "a[0-9A-Za-z_-]{35}")),
    ("private_key_pem", re.compile("-----BEGIN " + "[^\\r\\n]*PRIVATE " + "KEY-----")),
    ("oauth_client_id", re.compile(r"\d{8,}-[A-Za-z0-9_]+\.apps\.google" + r"usercontent\.com")),
    (
        "discord_webhook_url",
        re.compile(r"https://(?:ptb\.|canary\.)?disc" + r"ord(?:app)?\.com/api/webhooks/\d+/[A-Za-z0-9_-]+"),
    ),
    (
        "slack_webhook_url",
        re.compile(r"https://hooks\.sla" + r"ck\.com/services/[A-Z0-9]+/[A-Z0-9]+/[A-Za-z0-9]+"),
    ),
)
HYGIENE_NARU_KEY_RE = re.compile("naru1_" + "[A-Za-z0-9_-]{43}")
HYGIENE_LOCAL_PATTERNS = (
    ("win_user_path", re.compile(r"(?i)[A-Z]:[\\/]" + "Users" + r"[\\/]")),
    ("mac_user_path", re.compile("/User" + "s/")),
    ("linux_home_path", re.compile("/hom" + "e/")),
    ("legacy_v1_path", re.compile(r"(?i)D:[\\/]" + "work" + r"[\\/]" + "ops-auto")),
    ("local_repo_path", re.compile(r"(?i)D:[\\/]" + "naru\\b")),
    ("local_py_path", re.compile(r"(?i)C:[\\/]" + r"Python3\d+")),
    ("local_tools_path", re.compile(r"(?i)D:[\\/]" + "tools\\b")),
    ("internal_host", re.compile("(?i)desktop-" + "9dvgg25")),
    ("legacy_archive_dir", re.compile("00_Naru" + "_Archive")),
    ("private_workspace_name", re.compile("DC_Work" + "space")),
    (
        "non_loopback_private_ip",
        re.compile(
            r"(?<![\d.])(?:"
            + r"10\.\d{1,3}\.\d{1,3}\.\d{1,3}|"
            + r"192\.168\.\d{1,3}\.\d{1,3}|"
            + r"172\.(?:1[6-9]|2\d|3[01])\.\d{1,3}\.\d{1,3}|"
            + r"100\.(?:6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.\d{1,3}\.\d{1,3}"
            + r")(?![\d.])"
        ),
    ),
)


class GateRecorder:
    def __init__(self, allow_no_jdk: bool = False) -> None:
        self.passed = 0
        self.failed = 0
        self.allow_no_jdk = allow_no_jdk
        self.interop_dir: Path | None = None

    def check(self, unit: str, name: str, ok: bool, detail: str = "") -> bool:
        tag = "[PASS]" if ok else "[FAIL]"
        suffix = f" ({detail})" if detail else ""
        print(f"{tag} [{unit}] {name}{suffix}")
        if ok:
            self.passed += 1
        else:
            self.failed += 1
        return ok


def _read_text(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def _sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _strip_java_comments(src: str) -> str:
    """Strip // and /* */ comments while preserving string/char literals."""
    out: list[str] = []
    i = 0
    n = len(src)
    while i < n:
        ch = src[i]
        if ch in ('"', "'"):
            quote = ch
            out.append(ch)
            i += 1
            while i < n:
                c2 = src[i]
                out.append(c2)
                if c2 == "\\" and i + 1 < n:
                    out.append(src[i + 1])
                    i += 2
                    continue
                i += 1
                if c2 == quote:
                    break
            continue
        if ch == "/" and i + 1 < n:
            nxt = src[i + 1]
            if nxt == "/":
                i += 2
                while i < n and src[i] not in ("\n", "\r"):
                    i += 1
                continue
            if nxt == "*":
                i += 2
                while i + 1 < n and not (src[i] == "*" and src[i + 1] == "/"):
                    if src[i] == "\n":
                        out.append("\n")
                    i += 1
                i += 2
                continue
        out.append(ch)
        i += 1
    return "".join(out)


def _scan_repo_hygiene() -> list[str]:
    violations: list[str] = []
    for path in sorted(REPO_ROOT.rglob("*")):
        if not path.is_file():
            continue
        rel = path.relative_to(REPO_ROOT)
        if any(part in HYGIENE_EXCLUDED_DIRS for part in rel.parts):
            continue
        rel_posix = rel.as_posix()
        if rel_posix in HYGIENE_EXCLUDED_FILES:
            continue
        for pat in BANNED_CREDENTIAL_GLOBS:
            if path.match(pat) or path.name == pat:
                violations.append(f"{rel_posix}: banned file pattern {pat}")
                break
        raw = path.read_bytes()
        if b"\x00" in raw:
            continue
        try:
            text = raw.decode("utf-8")
        except UnicodeDecodeError:
            continue
        for label, regex in HYGIENE_SECRET_REGEXES:
            if regex.search(text):
                violations.append(f"{rel_posix}: matched {label}")
        for m in HYGIENE_NARU_KEY_RE.finditer(text):
            if m.group(0) != KAT_KEY:
                violations.append(f"{rel_posix}: matched non-KAT naru1_ key")
        for label, regex in HYGIENE_LOCAL_PATTERNS:
            if regex.search(text):
                violations.append(f"{rel_posix}: matched {label}")
    git_proc = subprocess.run(
        ["git", "ls-files"],
        cwd=str(REPO_ROOT),
        capture_output=True,
        text=True,
        encoding="utf-8",
        check=False,
    )
    if git_proc.returncode != 0:
        violations.append(f"git ls-files failed (rc={git_proc.returncode})")
    else:
        for rel_str in git_proc.stdout.splitlines():
            rel_str = rel_str.strip()
            if not rel_str:
                continue
            rel = Path(rel_str)
            if any(part in HYGIENE_EXCLUDED_DIRS for part in rel.parts):
                violations.append(f"{rel_str}: git-tracked file in excluded dir")
            elif rel.as_posix() in HYGIENE_EXCLUDED_FILES:
                violations.append(f"{rel_str}: git-tracked excluded file")
            else:
                for pat in BANNED_CREDENTIAL_GLOBS:
                    if rel.match(pat) or rel.name == pat:
                        violations.append(f"{rel_str}: git-tracked banned pattern {pat}")
                        break
    return violations


def _find_jdk() -> tuple[str, str] | None:
    candidates: list[Path] = []
    java_home = os.environ.get("JAVA_HOME", "").strip()
    if java_home:
        candidates.append(Path(java_home) / "bin")
    which_javac = shutil.which("javac")
    if which_javac:
        candidates.append(Path(which_javac).resolve().parent)
    if os.name == "nt":
        for base_name in ("Microsoft", "Eclipse Adoptium", "Java", "BellSoft", "Zulu"):
            prog = os.environ.get("ProgramFiles", "")
            if prog:
                base = Path(prog) / base_name
                if base.is_dir():
                    for d in sorted(base.glob("jdk-*"), reverse=True):
                        candidates.append(d / "bin")
    for bin_dir in candidates:
        exe_ext = ".exe" if os.name == "nt" else ""
        javac = bin_dir / f"javac{exe_ext}"
        java = bin_dir / f"java{exe_ext}"
        if javac.is_file() and java.is_file():
            return str(javac), str(java)
    return None


def _find_sdk_tools() -> dict[str, str]:
    tools: dict[str, str] = {}
    roots: list[Path] = []
    for var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        val = os.environ.get(var, "").strip()
        if val:
            roots.append(Path(val))
    local_app = os.environ.get("LOCALAPPDATA", "").strip()
    if local_app:
        roots.append(Path(local_app) / "Android" / "Sdk")
    for root in roots:
        bt_dir = root / "build-tools"
        if not bt_dir.is_dir():
            continue
        subdirs = sorted(
            [p for p in bt_dir.iterdir() if p.is_dir()],
            key=lambda p: (0 if p.name.startswith("36") else 1, p.name),
            reverse=False,
        )
        for sub in subdirs:
            aapt2 = sub / ("aapt2.exe" if os.name == "nt" else "aapt2")
            apksigner = sub / ("apksigner.bat" if os.name == "nt" else "apksigner")
            if aapt2.is_file() and "aapt2" not in tools:
                tools["aapt2"] = str(aapt2)
            if apksigner.is_file() and "apksigner" not in tools:
                tools["apksigner"] = str(apksigner)
    return tools


def _decode_axml_string_pool(buf: bytes, chunk_start: int) -> list[str]:
    string_count, _style_count, flags, strings_start, _styles_start = struct.unpack_from(
        "<5I", buf, chunk_start + 8
    )
    is_utf8 = bool(flags & 0x0100)
    offsets_base = chunk_start + 28
    pool_base = chunk_start + strings_start
    strings: list[str] = []
    for i in range(string_count):
        (rel_off,) = struct.unpack_from("<I", buf, offsets_base + i * 4)
        p = pool_base + rel_off
        if is_utf8:
            # Skip UTF-16 char length (1 or 2 bytes)
            b0 = buf[p]
            p += 2 if (b0 & 0x80) else 1
            # Read UTF-8 byte length (1 or 2 bytes)
            b1 = buf[p]
            if b1 & 0x80:
                byte_len = ((b1 & 0x7F) << 8) | buf[p + 1]
                p += 2
            else:
                byte_len = b1
                p += 1
            strings.append(buf[p : p + byte_len].decode("utf-8", errors="replace"))
        else:
            u16_len = struct.unpack_from("<H", buf, p)[0]
            p += 2
            if u16_len & 0x8000:
                lo = struct.unpack_from("<H", buf, p)[0]
                u16_len = ((u16_len & 0x7FFF) << 16) | lo
                p += 2
            strings.append(buf[p : p + u16_len * 2].decode("utf-16-le", errors="replace"))
    return strings


def _parse_binary_manifest(axml: bytes) -> dict[str, Any]:
    """Pure-Python struct parser for Android Binary XML (AndroidManifest.xml)."""
    if len(axml) < 8:
        raise ValueError("AXML too short")
    rtype, rhdr_size, rsize = struct.unpack_from("<HHI", axml, 0)
    if rtype != 0x0003:
        raise ValueError(f"Unexpected AXML root chunk type 0x{rtype:04x}")

    strings: list[str] = []
    res_ids: list[int] = []
    attr_res_names = {
        0x01010003: "name",
        0x0101000F: "debuggable",
        0x0101020C: "minSdkVersion",
        0x01010270: "targetSdkVersion",
        0x01010272: "allowBackup",
        0x010104EC: "usesCleartextTraffic",
    }

    info: dict[str, Any] = {
        "package": "",
        "min_sdk": None,
        "target_sdk": None,
        "debuggable": False,
        "allow_backup": None,
        "uses_cleartext": None,
        "permissions": set(),
    }

    pos = rhdr_size
    limit = min(len(axml), rsize)
    while pos + 8 <= limit:
        ctype, chdr_size, csize = struct.unpack_from("<HHI", axml, pos)
        if csize < 8 or pos + csize > limit:
            break
        if ctype == 0x0001:
            strings = _decode_axml_string_pool(axml, pos)
        elif ctype == 0x0180:
            count = (csize - chdr_size) // 4
            res_ids = list(struct.unpack_from(f"<{count}I", axml, pos + chdr_size))
        elif ctype == 0x0102:
            ext = pos + chdr_size
            _ns, name_idx, attr_start, attr_size, attr_count = struct.unpack_from("<iiHHH", axml, ext)
            elem_name = strings[name_idx] if 0 <= name_idx < len(strings) else ""
            attrs: dict[str, Any] = {}
            attr_base = ext + attr_start
            for i in range(attr_count):
                ap = attr_base + i * attr_size
                _ans, aname_idx, raw_val_idx, _vsz, _res0, vtype, vdata = struct.unpack_from(
                    "<iiiHBBI", axml, ap
                )
                aname = strings[aname_idx] if 0 <= aname_idx < len(strings) else ""
                if not aname and 0 <= aname_idx < len(res_ids):
                    aname = attr_res_names.get(res_ids[aname_idx], f"0x{res_ids[aname_idx]:08x}")
                if vtype == 0x03:
                    val: Any = strings[vdata] if 0 <= vdata < len(strings) else ""
                elif vtype in (0x10, 0x11):
                    val = struct.unpack("<i", struct.pack("<I", vdata))[0]
                elif vtype == 0x12:
                    val = bool(vdata != 0)
                elif 0 <= raw_val_idx < len(strings):
                    val = strings[raw_val_idx]
                else:
                    val = vdata
                attrs[aname] = val

            if elem_name == "manifest":
                info["package"] = str(attrs.get("package", ""))
            elif elem_name == "uses-sdk":
                if "minSdkVersion" in attrs and isinstance(attrs["minSdkVersion"], int):
                    info["min_sdk"] = attrs["minSdkVersion"]
                if "targetSdkVersion" in attrs and isinstance(attrs["targetSdkVersion"], int):
                    info["target_sdk"] = attrs["targetSdkVersion"]
            elif elem_name == "application":
                if bool(attrs.get("debuggable", False)):
                    info["debuggable"] = True
                if "allowBackup" in attrs:
                    info["allow_backup"] = bool(attrs["allowBackup"])
                if "usesCleartextTraffic" in attrs:
                    info["uses_cleartext"] = bool(attrs["usesCleartextTraffic"])
            elif elem_name == "uses-permission":
                perm = str(attrs.get("name", ""))
                if perm:
                    info["permissions"].add(perm)
        pos += csize
    return info


def _raw_zip_central_filenames(apk_path: Path) -> list[bytes]:
    """Read raw entry filenames directly from PK\\x01\\x02 ZIP central directory headers."""
    data = apk_path.read_bytes()
    min_pos = max(0, len(data) - (65535 + 22))
    eocd_pos = -1
    pos = len(data) - 22
    while pos >= min_pos:
        idx = data.rfind(b"PK\x05\x06", min_pos, pos + 4)
        if idx < 0:
            break
        comment_len = struct.unpack_from("<H", data, idx + 20)[0]
        if idx + 22 + comment_len == len(data):
            eocd_pos = idx
            break
        pos = idx - 1
    if eocd_pos < 0:
        raise ValueError("ZIP EOCD signature not found")

    _sig, _disk, _cd_disk, _disk_entries, total_entries, cd_size, cd_offset, _cmt_len = (
        struct.unpack_from("<4sHHHHIIH", data, eocd_pos)
    )
    if cd_offset + cd_size > eocd_pos:
        raise ValueError("Invalid ZIP central directory bounds")

    raw_names: list[bytes] = []
    cur = cd_offset
    cd_end = cd_offset + cd_size
    for _ in range(total_entries):
        if cur + 46 > cd_end:
            raise ValueError("Truncated ZIP central directory header")
        sig = data[cur : cur + 4]
        if sig != b"PK\x01\x02":
            raise ValueError(f"Expected PK\\x01\\x02 at {cur}, got {sig!r}")
        fn_len, ex_len, cmt_len = struct.unpack_from("<HHH", data, cur + 28)
        name_start = cur + 46
        name_end = name_start + fn_len
        if name_end + ex_len + cmt_len > cd_end:
            raise ValueError("ZIP central directory entry exceeds bounds")
        raw_names.append(data[name_start:name_end])
        cur = name_end + ex_len + cmt_len
    return raw_names


def check_u1(rec: GateRecorder) -> None:
    if not rec.check("U1", "HARDENING_AUDIT.md exists", AUDIT_DOC.is_file(), str(AUDIT_DOC.name)):
        return
    audit_text = _read_text(AUDIT_DOC)
    missing_findings = [f"F{i:02d}" for i in range(1, 23) if not re.search(rf"\bF{i:02d}\b", audit_text)]
    rec.check(
        "U1",
        "HARDENING_AUDIT.md covers all 22 findings (F01-F22)",
        not missing_findings,
        f"missing={missing_findings}" if missing_findings else "22/22 present",
    )
    missing_units = [u for u in ALL_UNITS if not re.search(rf"\b{u}\b", audit_text)]
    rec.check(
        "U1",
        "HARDENING_AUDIT.md maps target units U1-U6",
        not missing_units,
        f"missing={missing_units}" if missing_units else "U1-U6 mapped",
    )
    clean_expected = (
        "Crypto.java",
        "Masker.java",
        "MiniJson.java",
        "StorageSink.java",
        "WebhookSink.java",
        "SmsReceiver.java",
        "DriveException.java",
        "drive_kit/AGENTS.md",
        "CryptoTest.java",
        "MaskerTest.java",
        "EventRulesTest.java",
        "DriveAndWebhookTest.java",
        "test_crypto_interop.py",
        "test_naru_read.py",
        "test_repo_hygiene.py",
    )
    missing_clean = [item for item in clean_expected if item not in audit_text]
    rec.check(
        "U1",
        "HARDENING_AUDIT.md audited-clean inventory complete",
        not missing_clean,
        f"missing={missing_clean}" if missing_clean else "15/15 listed",
    )

    hygiene_hits = _scan_repo_hygiene()
    rec.check(
        "U1",
        "Repo hygiene scan (no secrets/local paths/private IPs)",
        not hygiene_hits,
        "; ".join(hygiene_hits[:5]) if hygiene_hits else "0 violations",
    )

    proc = subprocess.run(
        [sys.executable, "-m", "unittest", "tests.test_repo_hygiene"],
        cwd=str(REPO_ROOT),
        capture_output=True,
        text=True,
        encoding="utf-8",
        check=False,
    )
    rec.check(
        "U1",
        "tests.test_repo_hygiene passes",
        proc.returncode == 0,
        f"rc={proc.returncode}" + (f" {proc.stderr.strip()[:160]}" if proc.returncode != 0 else ""),
    )


def check_u2(rec: GateRecorder) -> None:
    missing_classes = [c for c in REQUIRED_SRC_CLASSES if not (SRC_PKG_DIR / c).is_file()]
    rec.check(
        "U2",
        "Required core classes exist",
        not missing_classes,
        f"missing={missing_classes}" if missing_classes else f"{len(REQUIRED_SRC_CLASSES)}/9 present",
    )

    banned_hits: list[str] = []
    upsert_re = re.compile(r"ON\s+CONFLICT\b[\s\S]{0,80}?\bDO\s+UPDATE", re.IGNORECASE)
    baos_charset_re = re.compile(r"\.toString\(\s*(?:StandardCharsets|java\.nio\.charset\.StandardCharsets)\.")
    banned_tokens = ("skipNBytes", "readNBytes", "List.of(", "Map.of(", "Set.of(", ".isBlank(", ".strip(")
    for java_file in sorted(SRC_PKG_DIR.glob("*.java")):
        stripped = _strip_java_comments(_read_text(java_file))
        for tok in banned_tokens:
            if tok in stripped:
                banned_hits.append(f"{java_file.name}:{tok}")
        if upsert_re.search(stripped):
            banned_hits.append(f"{java_file.name}:ON CONFLICT DO UPDATE")
        if baos_charset_re.search(stripped):
            banned_hits.append(f"{java_file.name}:toString(StandardCharsets)")
    rec.check(
        "U2",
        "Banned APIs absent across src/",
        not banned_hits,
        ", ".join(banned_hits[:6]) if banned_hits else "0 hits",
    )

    noti_path = SRC_PKG_DIR / "NotiService.java"
    noti_src = _strip_java_comments(_read_text(noti_path)) if noti_path.is_file() else ""
    has_msg_loop = bool(
        re.search(r"for\s*\([^)]*messages[^)]*\)", noti_src)
        and ("getLong(\"time\"" in noti_src or "getLong(\"time\"," in noti_src)
        and "messages[messages.length - 1]" not in noti_src
    )
    rec.check(
        "U2",
        "NotiService iterates all EXTRA_MESSAGES and reads per-message time",
        has_msg_loop,
        "missing loop or still uses messages[length-1]" if not has_msg_loop else "ok",
    )

    has_lru = ("1024" in noti_src) and ("LinkedHashMap" in noti_src or "removeEldestEntry" in noti_src)
    dedup_pos = min(
        [p for p in (noti_src.find("isRecentDuplicate"), noti_src.find("recentMessages"), noti_src.find("seenMessages")) if p >= 0],
        default=-1,
    )
    # Also ensure dedup check occurs inside storeNotification before upsertUnclassifiedGroup
    store_pos = noti_src.find("void storeNotification")
    upsert_pos = noti_src.find("upsertUnclassifiedGroup", store_pos) if store_pos >= 0 else -1
    lru_before_upsert = False
    if has_lru and store_pos >= 0 and upsert_pos > store_pos:
        pre_upsert = noti_src[store_pos:upsert_pos]
        lru_before_upsert = any(k in pre_upsert for k in ("seen", "duplicate", "Duplicate", "lru", "LRU"))
    rec.check(
        "U2",
        "NotiService bounded 1024-entry LRU dedup checked before upsertUnclassifiedGroup",
        has_lru and lru_before_upsert,
        "missing 1024 LRU or not checked before upsertUnclassifiedGroup" if not (has_lru and lru_before_upsert) else "ok",
    )

    post_delayed_idx = noti_src.find("postDelayed(")
    post_delayed_slice = noti_src[post_delayed_idx : post_delayed_idx + 600] if post_delayed_idx >= 0 else ""
    no_sbn_pin = bool(post_delayed_slice) and (
        "processNotificationAsync(sbn" not in post_delayed_slice
    )
    rec.check(
        "U2",
        "NotiService snapshots summary notification before 30s postDelayed",
        no_sbn_pin,
        "retains StatusBarNotification/Notification in postDelayed" if not no_sbn_pin else "ok",
    )

    rec.check(
        "U2",
        "NotiService guards bgExec against RejectedExecutionException & supports requestRebind",
        ("RejectedExecutionException" in noti_src) and ("requestRebind" in noti_src),
        "missing RejectedExecutionException or requestRebind"
        if not (("RejectedExecutionException" in noti_src) and ("requestRebind" in noti_src))
        else "ok",
    )

    rules_path = SRC_PKG_DIR / "EventRules.java"
    rules_src = _strip_java_comments(_read_text(rules_path)) if rules_path.is_file() else ""
    has_7_tags = all(f'"{t}"' in rules_src for t in ("otp", "payment", "delivery", "chat", "promo", "system", "unclassified"))
    has_wildcard = "channelWildcardKey" in rules_src and '"|*"' in rules_src
    has_msg_entry = "class MessageEntry" in rules_src
    bad_msg_shortcut = bool(re.search(r'"msg"\.equals\(\w+\)\)\s*\{\s*return\s+"chat";', rules_src))
    rec.check(
        "U2",
        "EventRules 2-tier lookup, 7 tags + otp in DEFAULT_TAGS, MessageEntry, no msg->chat shortcut",
        has_7_tags and has_wildcard and has_msg_entry and not bad_msg_shortcut,
        f"7_tags={has_7_tags}, wildcard={has_wildcard}, MessageEntry={has_msg_entry}, bad_msg_shortcut={bad_msg_shortcut}",
    )

    jdk = _find_jdk()
    if jdk is None:
        if rec.allow_no_jdk:
            rec.check("U2", "Pure-Java unit tests (javac/java)", True, "skipped (--allow-no-jdk)")
        else:
            rec.check("U2", "Pure-Java unit tests (javac/java)", False, "JDK not found (pass --allow-no-jdk to skip)")
    else:
        javac, java = jdk
        with tempfile.TemporaryDirectory() as tmp_dir:
            cls_dir = Path(tmp_dir)
            srcs = [str(SRC_PKG_DIR / f) for f in PURE_JAVA_CORE_FILES] + [
                str(p) for p in sorted(TEST_PKG_DIR.glob("*Test.java"))
            ]
            cproc = subprocess.run(
                [javac, "-encoding", "UTF-8", "-source", "8", "-target", "8", "-d", str(cls_dir), *srcs],
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                check=False,
            )
            if cproc.returncode != 0:
                rec.check("U2", "Pure-Java unit test compilation", False, (cproc.stderr or cproc.stdout or "").strip()[:400])
                return
            for cls_name in PURE_JAVA_TEST_MAIN_CLASSES:
                cmd = [java, "-ea"]
                if cls_name == "CryptoTest" and rec.interop_dir is not None:
                    cmd.append(f"-Dnaru.interop.dir={rec.interop_dir}")
                cmd.extend(["-cp", str(cls_dir), f"io.github.nowwcastle.naru.{cls_name}"])
                rproc = subprocess.run(
                    cmd,
                    capture_output=True,
                    text=True,
                    encoding="utf-8",
                    errors="replace",
                    check=False,
                )
                rec.check(
                    "U2",
                    f"Java test {cls_name}",
                    rproc.returncode == 0,
                    (rproc.stdout or "").strip() if rproc.returncode == 0 else (rproc.stderr or rproc.stdout or "").strip()[:400],
                )


def check_u3(rec: GateRecorder) -> None:
    oauth_path = SRC_PKG_DIR / "OAuthPkce.java"
    oauth_src = _strip_java_comments(_read_text(oauth_path)) if oauth_path.is_file() else ""
    ok_oauth = all(
        tok in oauth_src
        for tok in (
            "reverseClientIdRedirectUri",
            "com.googleusercontent.apps.",
            "loopbackRedirectUri",
            "127.0.0.1",
            "class LoopbackReceiver",
            "ServerSocket",
            "clientSecret",
        )
    )
    rec.check(
        "U3",
        "OAuthPkce supports custom, reverse client ID, loopback ServerSocket & optional clientSecret",
        ok_oauth,
        "ok" if ok_oauth else "missing required OAuthPkce helpers",
    )

    cfg_path = SRC_PKG_DIR / "Config.java"
    cfg_src = _strip_java_comments(_read_text(cfg_path)) if cfg_path.is_file() else ""
    ok_cfg = all(
        tok in cfg_src
        for tok in (
            "customClientSecret",
            "setCustomClientSecret",
            "oauthRedirectMode",
            "setOauthRedirectMode",
            "pkceRedirectUri",
            "cachedIsFull",
            "hasBuiltInClientId",
            "REDIRECT_MODE_REVERSE",
            "isReverseRedirectSupported",
        )
    )
    rec.check(
        "U3",
        "Config stores clientSecret/redirectMode, caches isFullVariant & auto-defaults REVERSE when built-in",
        ok_cfg,
        "ok" if ok_cfg else "missing Config U3 methods/cache/auto-REVERSE default",
    )

    docs_exist = (
        PRIVACY_MD.is_file()
        and PAGES_INDEX.is_file()
        and PAGES_PRIVACY.is_file()
        and RELEASE_CHECKLIST.is_file()
    )
    privacy_ok = False
    if docs_exist:
        pm_txt = _read_text(PRIVACY_MD)
        pp_txt = _read_text(PAGES_PRIVACY)
        pi_txt = _read_text(PAGES_INDEX)
        privacy_ok = (
            "drive.file" in pm_txt
            and "drive.file" in pp_txt
            and "Naru_Archive" in pm_txt
            and "Naru_Archive" in pp_txt
            and "github.com/nowwcastle-sudo/naru/issues" in pm_txt
            and "github.com/nowwcastle-sudo/naru/issues" in pp_txt
            and "privacy.html" in pi_txt
        )
    rec.check(
        "U3",
        "Privacy/Pages/Release docs exist with drive.file & issue contact",
        docs_exist and privacy_ok,
        f"docs_exist={docs_exist}, privacy_ok={privacy_ok}",
    )

    nsc_path = REPO_ROOT / "res" / "xml" / "network_security_config.xml"
    nsc_src = _read_text(nsc_path) if nsc_path.is_file() else ""
    ok_nsc = (
        nsc_path.is_file()
        and 'cleartextTrafficPermitted="false"' in nsc_src
        and "127.0.0.1" in nsc_src
        and "localhost" in nsc_src
    )
    rec.check(
        "U3",
        "res/xml/network_security_config.xml blocks external cleartext and allows loopback",
        ok_nsc,
        "ok" if ok_nsc else "missing or incomplete network_security_config.xml",
    )

    for label, mf_path, expect_sms in (
        ("core", MANIFEST_CORE, False),
        ("full", MANIFEST_FULL, True),
    ):
        mf = _read_text(mf_path) if mf_path.is_file() else ""
        has_sms = "android.permission.RECEIVE_SMS" in mf
        has_mes = "MANAGE_EXTERNAL_STORAGE" in mf
        has_dbg = "android:debuggable" in mf
        ok_mf = (
            'android:usesCleartextTraffic="false"' in mf
            and 'android:networkSecurityConfig="@xml/network_security_config"' in mf
            and 'android:allowBackup="false"' in mf
            and not has_dbg
            and not has_mes
            and (has_sms == expect_sms)
        )
        rec.check(
            "U3",
            f"AndroidManifest.{label}.xml security & permission invariants",
            ok_mf,
            f"sms={has_sms}, mes={has_mes}, dbg={has_dbg}",
        )

    build_bat = _read_text(REPO_ROOT / "build.bat") if (REPO_ROOT / "build.bat").is_file() else ""
    bundled_secret = "DEFAULT_OAUTH_CLIENT_SECRET" in build_bat or "DEFAULT_OAUTH_CLIENT_SECRET" in cfg_src
    rec.check(
        "U3",
        "No OAuth client_secret bundled in BuildConfig or build.bat",
        not bundled_secret,
        "ok" if not bundled_secret else "found bundled client_secret constant",
    )


def check_u4(rec: GateRecorder) -> None:
    disp_src = _strip_java_comments(_read_text(SRC_PKG_DIR / "SinkDispatcher.java"))
    # ensureDriveKitAsync must not bypass scheduleLane via direct DRIVE_EVENTS_LANE.exec.execute
    dk_idx = disp_src.find("ensureDriveKitAsync")
    dk_slice = disp_src[dk_idx : dk_idx + 450] if dk_idx >= 0 else ""
    dk_ok = bool(dk_slice) and ("DRIVE_EVENTS_LANE.exec.execute" not in dk_slice)
    sl_idx = disp_src.find("void scheduleLane(")
    sl_slice = disp_src[sl_idx : sl_idx + 1700] if sl_idx >= 0 else ""
    sync_wl_ok = (
        ("PARTIAL_WAKE_LOCK" in disp_src)
        and ("acquire" in sl_slice)
        and ("RejectedExecutionException" in disp_src)
    )
    rec.check(
        "U4",
        "SinkDispatcher synchronous WakeLock handoff & WakeLock-safe ensureDriveKitAsync",
        dk_ok and sync_wl_ok,
        f"dk_ok={dk_ok}, sync_wl_ok={sync_wl_ok}",
    )

    gd_src = _strip_java_comments(_read_text(SRC_PKG_DIR / "GoogleDriveSink.java"))
    dr_src = _strip_java_comments(_read_text(SRC_PKG_DIR / "DriveRules.java"))
    enq_idx = gd_src.find("enqueueAudioMetaEvent(")
    enq_end = gd_src.find("uploadNextAudio(", enq_idx) if enq_idx >= 0 else -1
    enq_slice = gd_src[enq_idx : (enq_end if enq_end > enq_idx else enq_idx + 2000)] if enq_idx >= 0 else ""
    audio_meta_wake = "SinkDispatcher.onEventQueued" in enq_slice
    conflict_idx = gd_src.find("ce.isConflict()")
    conflict_slice = gd_src[conflict_idx : conflict_idx + 800] if conflict_idx >= 0 else ""
    merge_409_ok = (
        "mergeJsonlById" in dr_src
        and "downloadFile" in conflict_slice
        and "mergeJsonlById" in conflict_slice
        and 'idNeedle' not in gd_src
    )
    ua_idx = gd_src.find("uploadNextAudio")
    ua_src = gd_src[ua_idx:] if ua_idx >= 0 else ""
    audio_404_ok = ("404" in ua_src or "isNotFound()" in ua_src) and ("row.sessionUri = null" in ua_src)
    sc_idx = gd_src.find("sourceChanged")
    sc_slice = gd_src[sc_idx : sc_idx + 900] if sc_idx >= 0 else ""
    source_changed_stable_ok = "STABLE_AGE_MS" in sc_slice
    rec.check(
        "U4",
        "GoogleDriveSink 409 download+merge, O(M+N) IDs, audio_meta wakeup, STABLE_AGE & 404 clear",
        audio_meta_wake and merge_409_ok and audio_404_ok and source_changed_stable_ok,
        f"meta_wake={audio_meta_wake}, merge409={merge_409_ok}, audio404={audio_404_ok}, stable={source_changed_stable_ok}",
    )

    ob_src = _strip_java_comments(_read_text(SRC_PKG_DIR / "OutboxStore.java"))
    ctor_idx = ob_src.find("private OutboxStore(")
    ctor_slice = ob_src[ctor_idx : ctor_idx + 300] if ctor_idx >= 0 else ""
    lazy_overrides = ("loadTagOverrides()" not in ctor_slice) and ("ensureOverridesLoaded" in ob_src)
    day_cache_ok = ("day_cache" in ob_src) and (r"\\d{4}-\\d{2}-\\d{2}" in ob_src)
    wildcard_del_ok = '"|*"' in ob_src and "channel_id = ?" in ob_src
    rec.check(
        "U4",
        "OutboxStore file-backed day_cache, lazy overrides & wildcard unclassified cleanup",
        lazy_overrides and day_cache_ok and wildcard_del_ok,
        f"lazy={lazy_overrides}, day_cache={day_cache_ok}, wildcard={wildcard_del_ok}",
    )

    dc_src = _strip_java_comments(_read_text(SRC_PKG_DIR / "DriveClient.java"))
    wc_src = _strip_java_comments(_read_text(SRC_PKG_DIR / "WebhookClient.java"))
    saf_src = _strip_java_comments(_read_text(SRC_PKG_DIR / "SafAudioCollector.java"))
    bs_src = _strip_java_comments(_read_text(SRC_PKG_DIR / "BridgeService.java"))
    ar_src = _strip_java_comments(_read_text(SRC_PKG_DIR / "AlarmReceiver.java"))
    clients_ok = (
        "clientSecret" in dc_src
        and "finally" in dc_src
        and "http.disconnect()" in dc_src
        and "http.disconnect()" in wc_src
        and "127.0.0.1" in wc_src
        and "hasPersistedSafPermission" in saf_src
        and "getMainLooper" in bs_src
        and "requestRebindIfNeeded" in ar_src
    )
    rec.check(
        "U4",
        "DriveClient/WebhookClient/SafAudioCollector/BridgeService/AlarmReceiver U4 hardening",
        clients_ok,
        "ok" if clients_ok else "missing one or more U4 hardening hooks",
    )


def check_u5(rec: GateRecorder) -> None:
    main_path = SRC_PKG_DIR / "MainActivity.java"
    main_lines = len(_read_text(main_path).splitlines()) if main_path.is_file() else 99999
    rec.check("U5", "MainActivity.java <= 700 lines", main_lines <= 700, f"lines={main_lines}")

    ui_files = ("UiKit.java", "SettingsTab.java", "QuickFixTab.java")
    missing_ui = [f for f in ui_files if not (SRC_PKG_DIR / f).is_file()]
    rec.check("U5", "UI decomposition classes exist", not missing_ui, f"missing={missing_ui}" if missing_ui else "ok")

    main_src = _strip_java_comments(_read_text(main_path)) if main_path.is_file() else ""
    qft_src = _strip_java_comments(_read_text(SRC_PKG_DIR / "QuickFixTab.java")) if (SRC_PKG_DIR / "QuickFixTab.java").is_file() else ""
    combined_ui = main_src + "\n" + qft_src
    apply_idx = combined_ui.find("applyTagChoice(")
    apply_slice = combined_ui[apply_idx : apply_idx + 900] if apply_idx >= 0 else ""
    async_tag = ("bgExec" in apply_slice or "execute" in apply_slice) and ("assignTagOverride" in apply_slice)
    two_tier_ui = ("channelWildcardKey" in qft_src or '"|*"' in qft_src) and ("i < 3 ? row1 : row2" not in qft_src)
    rec.check(
        "U5",
        "QuickFixTab 2-tier scope selector, 7-chip layout & async applyTagChoice",
        async_tag and two_tier_ui,
        f"async_tag={async_tag}, two_tier_ui={two_tier_ui}",
    )

    reader_text = _read_text(DRIVE_KIT_READER) if DRIVE_KIT_READER.is_file() else ""
    reader_lines = len(reader_text.splitlines())
    reader_syms = (
        "def parse_naru_key",
        "def derive_subkeys",
        "def compute_event_id",
        "def encrypt_line",
        "def decrypt_line",
        "def encrypt_audio_stream",
        "def decrypt_audio_stream",
        "def decrypt_audio_file",
        "def read_jsonl_events",
        "def cmd_query",
        "def cmd_decrypt_audio",
        "def cmd_pending_feedback",
        "def cmd_add_rule",
        "class _RegexParser",
    )
    missing_syms = [s for s in reader_syms if s not in reader_text]
    rec.check(
        "U5",
        "drive_kit/tools/naru_read.py <= 1000 lines & preserves symbols/ReDoS guard",
        0 < reader_lines <= 1000 and not missing_syms,
        f"lines={reader_lines}, missing={missing_syms}",
    )

    agents_bytes = DRIVE_KIT_AGENTS.read_bytes() if DRIVE_KIT_AGENTS.is_file() else b""
    reader_bytes = DRIVE_KIT_READER.read_bytes() if DRIVE_KIT_READER.is_file() else b""
    agents_sha = _sha256_bytes(agents_bytes)
    reader_sha = _sha256_bytes(reader_bytes)
    sdk_tools = _find_sdk_tools()

    src_inputs: list[Path] = [REPO_ROOT / "build.bat", DRIVE_KIT_AGENTS, DRIVE_KIT_READER]
    for sub in ("src", "manifest", "res"):
        sub_dir = REPO_ROOT / sub
        if sub_dir.is_dir():
            src_inputs.extend(p for p in sub_dir.rglob("*") if p.is_file())
    max_source_mtime = max((p.stat().st_mtime for p in src_inputs if p.is_file()), default=0.0)

    for label, apk_path, expect_sms in (("core", CORE_APK, False), ("full", FULL_APK, True)):
        if not rec.check("U5", f"{apk_path.name} exists", apk_path.is_file(), str(apk_path.name)):
            continue
        apk_mtime = apk_path.stat().st_mtime
        rec.check(
            "U5",
            f"{apk_path.name} is fresh (mtime >= max source mtime)",
            apk_mtime >= max_source_mtime,
            f"delta={apk_mtime - max_source_mtime:.1f}s",
        )
        with zipfile.ZipFile(apk_path, "r") as zf:
            names = set(zf.namelist())
            has_agents = "assets/AGENTS.md" in names
            has_reader = "assets/tools/naru_read.py" in names
            apk_agents = zf.read("assets/AGENTS.md") if has_agents else b""
            apk_reader = zf.read("assets/tools/naru_read.py") if has_reader else b""
            parity_ok = (
                has_agents
                and has_reader
                and _sha256_bytes(apk_agents) == agents_sha
                and _sha256_bytes(apk_reader) == reader_sha
            )
            rec.check("U5", f"{apk_path.name} assets SHA-256 parity with drive_kit/", parity_ok, "ok" if parity_ok else "mismatch")
            no_crlf = has_agents and has_reader and (b"\r\n" not in apk_agents) and (b"\r\n" not in apk_reader)
            rec.check("U5", f"{apk_path.name} assets use LF line endings (no CRLF)", no_crlf, "ok" if no_crlf else "found CRLF")

            try:
                raw_cd_names = _raw_zip_central_filenames(apk_path)
                backslash_entries = [n.decode("utf-8", errors="replace") for n in raw_cd_names if b"\\" in n]
                has_verbatim_reader = b"assets/tools/naru_read.py" in raw_cd_names
                rec.check(
                    "U5",
                    f"{apk_path.name} raw ZIP central dir has no backslashes & verbatim assets/tools/naru_read.py",
                    not backslash_entries and has_verbatim_reader,
                    f"backslashes={backslash_entries[:3]}, verbatim_reader={has_verbatim_reader}",
                )
            except Exception as exc:
                rec.check("U5", f"{apk_path.name} raw ZIP central dir parse", False, str(exc))

            axml = zf.read("AndroidManifest.xml")
            parsed = _parse_binary_manifest(axml)
            perms = parsed["permissions"]
            mf_ok = (
                parsed["package"] == "io.github.nowwcastle.naru"
                and isinstance(parsed["min_sdk"], int)
                and parsed["min_sdk"] >= 29
                and parsed["target_sdk"] == 36
                and not parsed["debuggable"]
                and parsed["allow_backup"] is False
                and parsed["uses_cleartext"] is False
                and "android.permission.MANAGE_EXTERNAL_STORAGE" not in perms
                and (("android.permission.RECEIVE_SMS" in perms) == expect_sms)
            )
            rec.check(
                "U5",
                f"{apk_path.name} binary AXML check",
                mf_ok,
                (
                    f"pkg={parsed['package']}, min={parsed['min_sdk']}, target={parsed['target_sdk']}, "
                    f"dbg={parsed['debuggable']}, allowBackup={parsed['allow_backup']}, "
                    f"cleartext={parsed['uses_cleartext']}, sms={'android.permission.RECEIVE_SMS' in perms}"
                ),
            )

        if "aapt2" in sdk_tools:
            aproc = subprocess.run(
                [sdk_tools["aapt2"], "dump", "permissions", str(apk_path)],
                capture_output=True,
                text=True,
                encoding="utf-8",
                check=False,
            )
            aout = aproc.stdout
            aapt_ok = (
                aproc.returncode == 0
                and "MANAGE_EXTERNAL_STORAGE" not in aout
                and (("RECEIVE_SMS" in aout) == expect_sms)
            )
            rec.check("U5", f"{apk_path.name} aapt2 dump permissions", aapt_ok, f"rc={aproc.returncode}")
        if "apksigner" in sdk_tools:
            sproc = subprocess.run(
                [sdk_tools["apksigner"], "verify", "--print-certs", str(apk_path)],
                capture_output=True,
                text=True,
                encoding="utf-8",
                check=False,
            )
            rec.check("U5", f"{apk_path.name} apksigner verify", sproc.returncode == 0, f"rc={sproc.returncode}")

    fixture_env = os.environ.get("NARU_JAVA_FIXTURE_DIR", "").strip()
    if not fixture_env and rec.interop_dir is not None and any(rec.interop_dir.iterdir()):
        fixture_env = str(rec.interop_dir)
    if not fixture_env:
        jdk = _find_jdk()
        if jdk is not None and rec.interop_dir is not None:
            javac, java = jdk
            with tempfile.TemporaryDirectory() as cls_tmp:
                srcs = [str(SRC_PKG_DIR / f) for f in PURE_JAVA_CORE_FILES] + [
                    str(TEST_PKG_DIR / "CryptoTest.java")
                ]
                cproc = subprocess.run(
                    [javac, "-encoding", "UTF-8", "-source", "8", "-target", "8", "-d", cls_tmp, *srcs],
                    capture_output=True,
                    text=True,
                    encoding="utf-8",
                    check=False,
                )
                if cproc.returncode == 0:
                    rproc = subprocess.run(
                        [java, "-ea", f"-Dnaru.interop.dir={rec.interop_dir}", "-cp", cls_tmp, "io.github.nowwcastle.naru.CryptoTest"],
                        capture_output=True,
                        text=True,
                        encoding="utf-8",
                        check=False,
                    )
                    if rproc.returncode == 0:
                        fixture_env = str(rec.interop_dir)

    old_fixture = os.environ.get("NARU_JAVA_FIXTURE_DIR")
    try:
        if fixture_env:
            os.environ["NARU_JAVA_FIXTURE_DIR"] = fixture_env
        loader = unittest.TestLoader()
        suite = loader.discover(str(REPO_ROOT / "tests"), pattern="test_*.py")
        with open(os.devnull, "w", encoding="utf-8") as sink:
            runner = unittest.TextTestRunner(stream=sink, verbosity=0)
            res = runner.run(suite)
    finally:
        if old_fixture is None:
            os.environ.pop("NARU_JAVA_FIXTURE_DIR", None)
        else:
            os.environ["NARU_JAVA_FIXTURE_DIR"] = old_fixture
    py_ok = res.wasSuccessful() and (not fixture_env or len(res.skipped) == 0)
    rec.check(
        "U5",
        "Python unittest suite",
        py_ok,
        f"run={res.testsRun}, fail={len(res.failures)}, err={len(res.errors)}, skipped={len(res.skipped)}, fixtures={bool(fixture_env)}",
    )

    hygiene_hits = _scan_repo_hygiene()
    rec.check(
        "U5",
        "Full repo hygiene scan (secrets/paths/hosts/private IPs/OAuth IDs)",
        not hygiene_hits,
        "; ".join(hygiene_hits[:5]) if hygiene_hits else "0 violations",
    )


def check_u6(rec: GateRecorder, no_smoke: bool) -> None:
    if no_smoke:
        rec.check("U6", "Runtime smoke checks (--no-smoke)", True, "skipped")
        return

    if not rec.check("U6", "runtime-smoke-report.json exists", SMOKE_REPORT.is_file(), str(SMOKE_REPORT.name)):
        return
    try:
        report = json.loads(_read_text(SMOKE_REPORT))
    except Exception as exc:
        rec.check("U6", "runtime-smoke-report.json valid JSON", False, str(exc))
        return

    for dev_key, expected_model, expected_api in (
        ("s10", "SM-G977N", 31),
        ("emulator_api36", None, 36),
    ):
        dev = report.get(dev_key)
        if not isinstance(dev, dict):
            rec.check("U6", f"Smoke device section {dev_key}", False, "missing")
            continue
        scenarios = dev.get("scenarios")
        scenarios_ok = isinstance(scenarios, list) and len(scenarios) > 0 and all(
            isinstance(s, dict) and s.get("passed") is True for s in scenarios
        )
        model_ok = expected_model is None or dev.get("ro_product_model") == expected_model
        qemu_ok = dev_key != "emulator_api36" or dev.get("ro_kernel_qemu") == "1"
        ok_dev = (
            model_ok
            and qemu_ok
            and dev.get("api_level") == expected_api
            and dev.get("fatal_crashes") == 0
            and dev.get("anr_count") == 0
            and scenarios_ok
            and dev.get("dumpsys_meminfo") is not None
            and dev.get("wakelock_summary") is not None
        )
        rec.check(
            "U6",
            f"Smoke device {dev_key} (API {expected_api}) zero crashes/ANR & scenarios passed",
            ok_dev,
            f"crashes={dev.get('fatal_crashes')}, anr={dev.get('anr_count')}, scenarios={len(scenarios) if isinstance(scenarios, list) else 0}",
        )

    telemetry_ok = all(
        report.get(k) is not None
        for k in ("burst_100_latency_ms", "apk_sizes_bytes", "naru_read_e2e")
    )
    rec.check(
        "U6",
        "Smoke report includes burst_100_latency_ms, apk_sizes_bytes, naru_read_e2e",
        telemetry_ok,
        "ok" if telemetry_ok else "missing telemetry fields",
    )

    if not rec.check("U6", ".sdlc-automate/state.json exists", SDLC_STATE.is_file()):
        return
    try:
        state = json.loads(_read_text(SDLC_STATE))
    except Exception as exc:
        rec.check("U6", ".sdlc-automate/state.json valid JSON", False, str(exc))
        return
    ev = state.get("evidence")
    latest_kind = ev[-1].get("kind") if isinstance(ev, list) and ev else None
    rec.check(
        "U6",
        ".sdlc-automate/state.json latest evidence kind == verify",
        latest_kind == "verify",
        f"latest={latest_kind}",
    )


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Naru v2.0 self-verification gate")
    parser.add_argument(
        "--unit",
        choices=("U1", "U2", "U3", "U4", "U5", "U6", "all"),
        default="all",
        help="Design unit to verify (default: all)",
    )
    parser.add_argument(
        "--no-smoke",
        action="store_true",
        help="Skip U6 runtime smoke report checks (host pre-U6 verification)",
    )
    parser.add_argument(
        "--allow-no-jdk",
        action="store_true",
        help="Allow skipping pure-Java unit tests when no local JDK is installed",
    )
    args = parser.parse_args(argv)

    units = ALL_UNITS if args.unit == "all" else (args.unit,)
    rec = GateRecorder(allow_no_jdk=args.allow_no_jdk)

    with tempfile.TemporaryDirectory(prefix="naru_interop_") as interop_tmp:
        rec.interop_dir = Path(interop_tmp)
        for unit in units:
            if unit == "U1":
                check_u1(rec)
            elif unit == "U2":
                check_u2(rec)
            elif unit == "U3":
                check_u3(rec)
            elif unit == "U4":
                check_u4(rec)
            elif unit == "U5":
                check_u5(rec)
            elif unit == "U6":
                check_u6(rec, args.no_smoke)

    print(f"Summary: {rec.passed} passed, {rec.failed} failed")
    return 0 if rec.failed == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
