from __future__ import annotations

import hashlib
import io
import json
import os
import sys
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
TOOLS_DIR = REPO_ROOT / "drive_kit" / "tools"
if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))

import naru_read  # noqa: E402


KAT_KEY = "naru1_" + "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"
KAT_K_ENC_HEX = "6f9ca545fd86a390a7ed6da80e96deb57515a3b7d69ee562b3047fe75e96f2d9"
KAT_K_MAC_HEX = "178193ea046352a5e0bb57a3bc655e6d987f90055831ae66ac29f34fff9c1c91"
KAT_EVENT_ID = "1f376dc6222d3d3ba60b59b9b080f2397744b8e776ad61f1e66888917b588db6"
KAT_LINE_ENVELOPE = (
    '{"v":1,"id":"1f376dc6222d3d3ba60b59b9b080f2397744b8e776ad61f1e66888917b588db6",'
    '"ts_ms":1798656312345,"nonce":"EBESExQVFhcYGRob",'
    '"ct":"NdV6zZcni0_ffmevLm_f8PpXoFlo7_rUbtOJEox7FtXl2oxjEsLQ0HfmizcdZZPYnzmR26Jg'
    "PnbqhlPVmmAn2W8JOc3t8py0HpWSvIipsttsZnqFRZPspTbdG3qiwdoExffBdtoo7aXgbuUrUxnTML3"
    "Fri0UcP4rNuG9CoZ3vnwBxYPP8v82fuvxwapw83RQlowX18DQR0myK8Zjh6PmsA8JK5IhU_51bBtY1KL"
    "DojxKxNLANT7AnR1AsWUXIozkRw_-Aj8AOV0WNPIaONtb969nQNFmXhcSHjvFvWkOC5xdPgZhFtjjXou"
    '0K3rcMVw_8kSYYkGwyYBfWMKB1y4zMb1WuWPsDb0CY2emwYIPiZ3hmlZ5I95HiQ"}'
)
KAT_STREAM_0_SHA256 = "c8824920bdd8bce3a8407b05b0a86f823b055e55c689c8b8efbb181002f748bc"
KAT_STREAM_65636_SHA256 = "e38b2b081466bdf75ee6e20494f2a35d5cd0e5344b8aa66303ee25c7f327e91a"
KAT_STREAM_131072_SHA256 = "66dadc1247af5858d2af881ed996a4bcd6a41f5d216aaa10e34b334fa388c8e5"


def _deterministic_bytes(length: int) -> bytes:
    return bytes(((i * 31 + 7) & 0xFF) for i in range(length))


class CryptoInteropTests(unittest.TestCase):
    def test_kat_key_subkeys_and_event_id(self) -> None:
        raw = bytes(range(32))
        self.assertEqual(naru_read.format_naru_key(raw), KAT_KEY)
        self.assertEqual(naru_read.parse_naru_key(KAT_KEY), raw)

        k_enc, k_mac = naru_read.derive_subkeys(raw)
        self.assertEqual(k_enc.hex(), KAT_K_ENC_HEX)
        self.assertEqual(k_mac.hex(), KAT_K_MAC_HEX)

        ident = "noti|com.example.msg|Room|Alice|1798656312345|Hello"
        self.assertEqual(naru_read.compute_event_id(ident, k_mac), KAT_EVENT_ID)
        self.assertNotEqual(naru_read.compute_event_id(ident, None), KAT_EVENT_ID)

    def test_key_validation_rejections(self) -> None:
        gen = naru_read.generate_naru_key()
        self.assertTrue(gen.startswith("naru1_"))
        self.assertEqual(len(gen), 49)
        self.assertEqual(len(naru_read.parse_naru_key(gen)), 32)
        self.assertEqual(naru_read.parse_naru_key(f"  {KAT_KEY}\n"), bytes(range(32)))

        bad_keys = [
            "",
            "naru2_" + KAT_KEY[6:],
            KAT_KEY + "A",
            KAT_KEY[:-1],
            KAT_KEY[:-1] + "=",
            KAT_KEY[:-1] + "9",  # non-canonical trailing bits
        ]
        for bad in bad_keys:
            with self.subTest(bad=bad):
                with self.assertRaises(naru_read.NaruCryptoError):
                    naru_read.parse_naru_key(bad)

    def test_kat_line_envelope_and_tamper_rejection(self) -> None:
        k_enc, k_mac = naru_read.derive_subkeys(naru_read.parse_naru_key(KAT_KEY))
        inner = {
            "ts_ms": 1798656312345,
            "iso_time": "2026-12-30T18:45:12.345+09:00",
            "kind": "noti",
            "pkg": "com.example.msg",
            "app": "Example",
            "channel_id": "ch",
            "category": "msg",
            "conversation_key": "Room",
            "sender": "Alice",
            "title": "Room",
            "body": "Hello",
            "tag": "unclassified",
            "masked": False,
        }
        nonce = bytes(range(0x10, 0x1C))
        line = naru_read.encrypt_line(inner, KAT_EVENT_ID, k_enc, nonce=nonce)
        self.assertEqual(line, KAT_LINE_ENVELOPE)

        env = json.loads(line)
        self.assertEqual(naru_read.decrypt_line(env, k_enc), inner)

        # 1. Tampered ciphertext
        bad_ct = dict(env)
        bad_ct["ct"] = ("B" if env["ct"][0] == "A" else "A") + env["ct"][1:]
        with self.assertRaises(naru_read.NaruCryptoError):
            naru_read.decrypt_line(bad_ct, k_enc)

        # 2. Tampered id (AAD mismatch)
        bad_id = dict(env)
        bad_id["id"] = ("b" if env["id"][0] == "a" else "a") + env["id"][1:]
        with self.assertRaises(naru_read.NaruCryptoError):
            naru_read.decrypt_line(bad_id, k_enc)

        # 3. Tampered ts_ms (AAD mismatch)
        bad_ts = dict(env)
        bad_ts["ts_ms"] = env["ts_ms"] + 1
        with self.assertRaises(naru_read.NaruCryptoError):
            naru_read.decrypt_line(bad_ts, k_enc)

        # 4. Tampered nonce
        bad_nonce = dict(env)
        bad_nonce["nonce"] = ("B" if env["nonce"][0] == "A" else "A") + env["nonce"][1:]
        with self.assertRaises(naru_read.NaruCryptoError):
            naru_read.decrypt_line(bad_nonce, k_enc)

        # 5. Inner ts_ms mismatch
        mismatched = json.loads(
            naru_read.encrypt_line({"ts_ms": 1798656312999, "body": "x"}, KAT_EVENT_ID, k_enc, nonce=nonce)
        )
        mismatched["ts_ms"] = 1798656312345
        with self.assertRaises(naru_read.NaruCryptoError):
            naru_read.decrypt_line(mismatched, k_enc)

    def test_kat_multichunk_stream_and_failure_modes(self) -> None:
        k_enc, _ = naru_read.derive_subkeys(naru_read.parse_naru_key(KAT_KEY))
        prefix = bytes(range(0x20, 0x28))

        expected_hashes = {
            0: KAT_STREAM_0_SHA256,
            65636: KAT_STREAM_65636_SHA256,
            131072: KAT_STREAM_131072_SHA256,
        }
        blobs: dict[int, bytes] = {}
        for size, expected_sha in expected_hashes.items():
            plain = _deterministic_bytes(size)
            out = io.BytesIO()
            naru_read.encrypt_audio_stream(io.BytesIO(plain), out, k_enc, nonce_prefix=prefix)
            enc = out.getvalue()
            blobs[size] = enc
            self.assertEqual(hashlib.sha256(enc).hexdigest(), expected_sha)

            dec = io.BytesIO()
            dec_len = naru_read.decrypt_audio_stream(io.BytesIO(enc), dec, k_enc)
            self.assertEqual(dec_len, size)
            self.assertEqual(dec.getvalue(), plain)

        # Multi-chunk failure modes on 65636B (2 chunks) and file cleanup verification
        enc2 = blobs[65636]
        chunk0_len = 4 + 65536 + 16
        chunk1_off = 16 + chunk0_len
        chunk1_len = 4 + 100 + 16
        self.assertEqual(len(enc2), 16 + chunk0_len + chunk1_len)

        # 1. 1-byte tamper
        tampered = bytearray(enc2)
        tampered[16 + 4 + 10] ^= 0x01

        # 2. Chunk 0 <-> Chunk 1 swap
        swapped = enc2[:16] + enc2[chunk1_off:] + enc2[16:chunk1_off]

        # 3. Final-chunk truncations
        truncated_1b = enc2[:-1]
        truncated_whole_final = enc2[:chunk1_off]

        # 4. Trailing-byte append
        appended = enc2 + b"\x00\x00\x00\x10" + b"\x7f" * 16

        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            cases = {
                "tampered": bytes(tampered),
                "swapped": swapped,
                "truncated_1b": truncated_1b,
                "truncated_whole_final": truncated_whole_final,
                "appended": appended,
            }
            for name, payload in cases.items():
                with self.subTest(case=name):
                    in_path = tmp_dir / f"{name}.m4a.naru"
                    out_path = tmp_dir / f"{name}.m4a"
                    in_path.write_bytes(payload)
                    with self.assertRaises(naru_read.NaruCryptoError):
                        naru_read.decrypt_audio_file(in_path, out_path, k_enc)
                    self.assertFalse(out_path.exists(), f"Partial output not deleted for {name}")

    def test_live_java_interop_fixtures_if_present(self) -> None:
        fixture_dir = os.environ.get("NARU_JAVA_FIXTURE_DIR", "").strip()
        if not fixture_dir:
            self.skipTest("NARU_JAVA_FIXTURE_DIR not set")
        root = Path(fixture_dir)
        key_str = (root / "key.txt").read_text(encoding="utf-8").strip()
        k_enc, _ = naru_read.derive_subkeys(naru_read.parse_naru_key(key_str))

        records = naru_read.read_jsonl_events(root / "live_events.jsonl", k_enc)
        self.assertEqual(len(records), 2)
        self.assertEqual(records[0][3]["body"], "Live Java line 1\u2028next")
        self.assertEqual(records[1][3]["kind"], "sms")

        for size in (65636, 131072):
            expected = (root / f"plain_{size}.bin").read_bytes()
            out_path = root / f"py_dec_{size}.bin"
            try:
                dec_len = naru_read.decrypt_audio_file(
                    root / f"audio_{size}.m4a.naru", out_path, k_enc
                )
                self.assertEqual(dec_len, size)
                self.assertEqual(out_path.read_bytes(), expected)
            finally:
                out_path.unlink(missing_ok=True)


if __name__ == "__main__":
    unittest.main()
