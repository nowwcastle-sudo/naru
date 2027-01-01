from __future__ import annotations

import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
READER = REPO_ROOT / "drive_kit" / "tools" / "naru_read.py"
sys.path.insert(0, str(READER.parent))
import naru_read  # noqa: E402

TEST_KEY = "naru1_" + "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"
WRONG_KEY = "naru1_" + "//////////////////////////////////////////8"
REQUIRED_KEYS = {
    "id",
    "ts_ms",
    "iso_time",
    "kind",
    "pkg",
    "app",
    "channel_id",
    "sender",
    "title",
    "body",
    "tag",
}


class KayAdapterCompatTests(unittest.TestCase):
    def _build_v1_archive(self, root: Path) -> None:
        key_bytes = naru_read.parse_naru_key(TEST_KEY)
        k_enc, k_mac = naru_read.derive_subkeys(key_bytes)
        events_dir = root / "2026-12" / "events"
        events_dir.mkdir(parents=True, exist_ok=True)
        ev1 = {
            "v": 1,
            "id": naru_read.compute_event_id("sms|1|1798689900000|pay", k_mac),
            "ts_ms": 1798689900000,
            "iso_time": "2026-12-31T13:05:00+09:00",
            "kind": "sms",
            "pkg": "",
            "app": "SMS",
            "channel_id": "sms",
            "category": "msg",
            "conversation_key": "",
            "sender": "1588-0000",
            "title": "Card",
            "body": "15,000원 결제 승인",
            "tag": "payment",
            "masked": False,
        }
        ev2 = {
            "v": 1,
            "id": naru_read.compute_event_id("fb|com.example|ch|s|1798689960000|delivery", k_mac),
            "ts_ms": 1798689960000,
            "iso_time": "2026-12-31T13:06:00+09:00",
            "kind": "tag_feedback",
            "pkg": "com.example",
            "app": "Example",
            "channel_id": "ch",
            "category": "",
            "conversation_key": "",
            "sender": "Bot",
            "title": "Order",
            "body": "Shipped",
            "tag": "delivery",
            "masked": False,
            "feedback": {
                "group_key": "com.example|ch|Bot",
                "tag": "delivery",
                "sample_title": "Order",
                "sample_body": "Shipped",
            },
        }
        lines = [
            naru_read.encrypt_line(ev1, ev1["id"], k_enc),
            naru_read.encrypt_line(ev2, ev2["id"], k_enc),
        ]
        (events_dir / "2026-12-31.jsonl").write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")

    def _run_cli(self, args: list[str], key: str | None) -> subprocess.CompletedProcess[str]:
        env = os.environ.copy()
        env.pop("NARU_KEY", None)
        env.pop("NARU_KEY_FILE", None)
        if key is not None:
            env["NARU_KEY"] = key
        return subprocess.run(
            [sys.executable, str(READER), *args],
            env=env,
            stdin=subprocess.DEVNULL,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            encoding="utf-8",
            check=False,
        )

    def test_query_json_stays_flat_ndjson_non_tty(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._build_v1_archive(root)
            res = self._run_cli(["query", "--root", str(root), "--json", "--strict-encrypted"], TEST_KEY)
            self.assertEqual(res.returncode, 0, res.stderr)
            lines = [ln for ln in res.stdout.splitlines() if ln.strip()]
            self.assertGreaterEqual(len(lines), 1)
            for ln in lines:
                obj = json.loads(ln)
                self.assertIsInstance(obj, dict)
                self.assertNotIn("ok", obj)
                self.assertNotIn("data", obj)
                self.assertTrue(REQUIRED_KEYS.issubset(obj.keys()), f"Missing keys: {REQUIRED_KEYS - obj.keys()}")

    def test_pending_feedback_json_stays_flat_ndjson_non_tty(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._build_v1_archive(root)
            res = self._run_cli(["pending-feedback", "--root", str(root), "--json", "--strict-encrypted"], TEST_KEY)
            self.assertEqual(res.returncode, 0, res.stderr)
            lines = [ln for ln in res.stdout.splitlines() if ln.strip()]
            self.assertEqual(len(lines), 1)
            obj = json.loads(lines[0])
            self.assertEqual(obj.get("kind"), "tag_feedback")
            self.assertEqual(obj.get("tag"), "delivery")

    def test_missing_wrong_key_and_plaintext_fail_closed(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._build_v1_archive(root)
            no_key = self._run_cli(["query", "--root", str(root), "--json", "--strict-encrypted"], None)
            self.assertNotEqual(no_key.returncode, 0)
            self.assertIn("NARU_KEY", no_key.stderr)

            bad_key = self._run_cli(["query", "--root", str(root), "--json", "--strict-encrypted"], WRONG_KEY)
            self.assertNotEqual(bad_key.returncode, 0)

            plain_file = root / "2026-12" / "events" / "2026-12-30.jsonl"
            plain_file.write_text(json.dumps({"id": "p1", "ts_ms": 1798600000000, "body": "plain"}) + "\n", encoding="utf-8")
            plain = self._run_cli(["query", "--root", str(root), "--json", "--strict-encrypted"], TEST_KEY)
            self.assertNotEqual(plain.returncode, 0)


if __name__ == "__main__":
    unittest.main()
