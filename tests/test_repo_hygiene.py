from __future__ import annotations

import re
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent

EXCLUDED_DIRS = {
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

EXCLUDED_REL_FILES = {
    ".notebooklm.json",
}

KAT_KEY = "naru1_" + "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"

BANNED_FILE_PATTERNS = (
    "*.keystore",
    "*.jks",
    "*.p12",
    "*oauth-client*.json",
    "*client_secret*.json",
)

# All regexes are built dynamically so this test file never self-matches.
SECRET_REGEXES = (
    ("oauth_client_secret", re.compile("GOCS" + "PX-[A-Za-z0-9_-]+")),
    ("oauth_refresh_token", re.compile("1//" + "0[A-Za-z0-9_-]{10,}")),
    ("private_key_pem", re.compile("-----BEGIN " + "[^\\r\\n]*PRIVATE " + "KEY-----")),
    ("oauth_client_id", re.compile(r"\d{8,}-[A-Za-z0-9_]+\.apps\.google" + r"usercontent\.com")),
)

NARU_KEY_REGEX = re.compile("naru1_" + "[A-Za-z0-9_-]{43}")

LOCAL_OR_LEGACY_PATTERNS = (
    ("win_user_path", re.compile(r"(?i)[A-Z]:\\" + "Users" + r"\\")),
    ("mac_user_path", re.compile("/User" + "s/")),
    ("linux_home_path", re.compile("/hom" + "e/")),
    ("legacy_v1_path", re.compile(r"(?i)D:\\" + "work" + r"\\" + "ops-auto")),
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


def _iter_repo_files() -> list[Path]:
    files: list[Path] = []
    for path in REPO_ROOT.rglob("*"):
        if not path.is_file():
            continue
        rel = path.relative_to(REPO_ROOT)
        if any(part in EXCLUDED_DIRS for part in rel.parts):
            continue
        if rel.as_posix() in EXCLUDED_REL_FILES:
            continue
        files.append(path)
    return sorted(files)


class RepoHygieneTests(unittest.TestCase):
    def test_no_keystore_or_oauth_client_json_files(self) -> None:
        violations: list[str] = []
        for path in _iter_repo_files():
            name = path.name
            for pat in BANNED_FILE_PATTERNS:
                if path.match(pat) or name == pat:
                    violations.append(path.relative_to(REPO_ROOT).as_posix())
                    break
        self.assertEqual(violations, [], f"Forbidden credential/keystore files in repo: {violations}")

    def test_no_secrets_local_paths_or_internal_identifiers(self) -> None:
        findings: list[str] = []
        for path in _iter_repo_files():
            rel = path.relative_to(REPO_ROOT).as_posix()
            raw = path.read_bytes()
            if b"\x00" in raw:
                continue
            try:
                text = raw.decode("utf-8")
            except UnicodeDecodeError:
                continue

            for label, regex in SECRET_REGEXES:
                if regex.search(text):
                    findings.append(f"{rel}: matched {label}")

            for m in NARU_KEY_REGEX.finditer(text):
                if m.group(0) != KAT_KEY:
                    findings.append(f"{rel}: matched non-KAT naru1_ key")

            for label, regex in LOCAL_OR_LEGACY_PATTERNS:
                if regex.search(text):
                    findings.append(f"{rel}: matched {label}")

        self.assertEqual(findings, [], f"Repository hygiene violations found:\n" + "\n".join(findings))


if __name__ == "__main__":
    unittest.main()
