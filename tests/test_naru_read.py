from __future__ import annotations

import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
SCRIPT = REPO_ROOT / "drive_kit" / "tools" / "naru_read.py"
TOOLS_DIR = SCRIPT.parent
if str(TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(TOOLS_DIR))

import naru_read  # noqa: E402


def _make_key() -> tuple[str, bytes, bytes]:
    mk = bytes(((i * 17 + 5) & 0xFF) for i in range(32))
    key_str = naru_read.format_naru_key(mk)
    k_enc, k_mac = naru_read.derive_subkeys(mk)
    return key_str, k_enc, k_mac


def _run_cli(args: list[str], key: str | None = None) -> subprocess.CompletedProcess[str]:
    env = os.environ.copy()
    if key is None:
        env.pop("NARU_KEY", None)
    else:
        env["NARU_KEY"] = key
    return subprocess.run(
        [sys.executable, str(SCRIPT), *args],
        capture_output=True,
        text=True,
        encoding="utf-8",
        env=env,
        check=False,
    )


class NaruReadCliTests(unittest.TestCase):
    def test_query_plaintext_without_key_and_encrypted_fail_closed(self) -> None:
        key_str, k_enc, k_mac = _make_key()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            ev_dir = root / "2026-12" / "events"
            ev_dir.mkdir(parents=True)

            plain_ev = {
                "v": 1,
                "id": naru_read.compute_event_id("plain|1", None),
                "encrypted": False,
                "ts_ms": 1798635600000,  # 2026-12-30T22:00:00+09:00
                "iso_time": "2026-12-30T22:00:00.000+09:00",
                "kind": "noti",
                "pkg": "com.example.shop",
                "app": "Shop",
                "channel_id": "orders",
                "category": "msg",
                "sender": "ShopBot",
                "title": "Order Shipped",
                "body": "Package arriving tomorrow",
                "tag": "delivery",
                "masked": True,
            }
            (ev_dir / "2026-12-30.jsonl").write_text(
                naru_read.one_line_json(plain_ev) + "\n", encoding="utf-8"
            )

            # Plaintext-only archive succeeds without NARU_KEY
            res_plain = _run_cli(["query", "--root", str(root), "--json"], key=None)
            self.assertEqual(res_plain.returncode, 0, res_plain.stderr)
            rows = [json.loads(ln) for ln in res_plain.stdout.strip().splitlines()]
            self.assertEqual(len(rows), 1)
            self.assertEqual(rows[0]["tag"], "delivery")

            # Add an encrypted event -> without NARU_KEY must fail closed
            enc_inner = {
                "ts_ms": 1798642799999,  # 2026-12-30T23:59:59.999+09:00
                "iso_time": "2026-12-30T23:59:59.999+09:00",
                "kind": "noti",
                "pkg": "com.example.bank",
                "app": "Bank",
                "channel_id": "alerts",
                "category": "msg",
                "sender": "BankAlert",
                "title": "Card Payment",
                "body": "Paid 15,000 KRW",
                "tag": "unclassified",
                "masked": False,
            }
            enc_id = naru_read.compute_event_id("enc|1", k_mac)
            with (ev_dir / "2026-12-30.jsonl").open("a", encoding="utf-8") as fh:
                fh.write(naru_read.encrypt_line(enc_inner, enc_id, k_enc) + "\n")

            res_no_key = _run_cli(["query", "--root", str(root), "--json"], key=None)
            self.assertNotEqual(res_no_key.returncode, 0)
            self.assertIn("NARU_KEY", res_no_key.stderr)

            # With NARU_KEY succeeds
            res_with_key = _run_cli(["query", "--root", str(root), "--json"], key=key_str)
            self.assertEqual(res_with_key.returncode, 0, res_with_key.stderr)
            rows_all = [json.loads(ln) for ln in res_with_key.stdout.strip().splitlines()]
            self.assertEqual(len(rows_all), 2)

    def test_query_date_ranges_and_filters(self) -> None:
        key_str, k_enc, k_mac = _make_key()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            ev_dir = root / "2026-12" / "events"
            ev_dir.mkdir(parents=True)

            # Dec 29 23:59:59.999+09:00 = 1798556399999
            # Dec 30 00:00:00.000+09:00 = 1798556400000
            # Dec 30 23:59:59.999+09:00 = 1798642799999
            # Dec 31 00:00:00.000+09:00 = 1798642800000
            samples = [
                ("2026-12-29", 1798556399999, "2026-12-29T23:59:59.999+09:00", "noti", "com.a", "AppA", "chat"),
                ("2026-12-30", 1798556400000, "2026-12-30T00:00:00.000+09:00", "noti", "com.b", "BankApp", "payment"),
                ("2026-12-30", 1798642799999, "2026-12-30T23:59:59.999+09:00", "sms", "", "SMS", "unclassified"),
                ("2026-12-31", 1798642800000, "2026-12-31T00:00:00.000+09:00", "noti", "com.b", "BankApp", "payment"),
            ]
            by_day: dict[str, list[str]] = {}
            for day, ts_ms, iso, kind, pkg, app, tag in samples:
                inner = {
                    "ts_ms": ts_ms,
                    "iso_time": iso,
                    "kind": kind,
                    "pkg": pkg,
                    "app": app,
                    "channel_id": "ch",
                    "category": "msg",
                    "sender": "Sender",
                    "title": "Title",
                    "body": f"Body {day}",
                    "tag": tag,
                    "masked": False,
                }
                eid = naru_read.compute_event_id(f"{day}|{ts_ms}", k_mac)
                by_day.setdefault(day, []).append(naru_read.encrypt_line(inner, eid, k_enc))

            for day, lines in by_day.items():
                (ev_dir / f"{day}.jsonl").write_text("\n".join(lines) + "\n", encoding="utf-8")

            # Date-only --since and --until 2026-12-30 must be inclusive through 23:59:59.999999
            res = _run_cli(
                ["query", "--root", str(root), "--since", "2026-12-30", "--until", "2026-12-30", "--json"],
                key=key_str,
            )
            self.assertEqual(res.returncode, 0, res.stderr)
            got = [json.loads(ln) for ln in res.stdout.strip().splitlines()]
            self.assertEqual([g["ts_ms"] for g in got], [1798556400000, 1798642799999])

            # Filter by --tag, --app, --kind, --limit
            res_bank = _run_cli(
                ["query", "--root", str(root), "--tag", "payment", "--app", "bank", "--limit", "1", "--json"],
                key=key_str,
            )
            self.assertEqual(res_bank.returncode, 0, res_bank.stderr)
            got_bank = [json.loads(ln) for ln in res_bank.stdout.strip().splitlines()]
            self.assertEqual(len(got_bank), 1)
            self.assertEqual(got_bank[0]["ts_ms"], 1798556400000)

            res_sms = _run_cli(["query", "--root", str(root), "--kind", "sms", "--json"], key=key_str)
            self.assertEqual(res_sms.returncode, 0, res_sms.stderr)
            got_sms = [json.loads(ln) for ln in res_sms.stdout.strip().splitlines()]
            self.assertEqual(len(got_sms), 1)
            self.assertEqual(got_sms[0]["ts_ms"], 1798642799999)

    def test_decrypt_audio_cli_success_and_tamper_cleanup(self) -> None:
        key_str, k_enc, _ = _make_key()
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            plain = bytes(((i * 23 + 11) & 0xFF) for i in range(70000))
            in_enc = tmp_dir / "rec.m4a.naru"
            out_dec = tmp_dir / "rec.m4a"
            with in_enc.open("wb") as fout:
                import io
                naru_read.encrypt_audio_stream(io.BytesIO(plain), fout, k_enc)

            res_ok = _run_cli(
                ["decrypt-audio", "--input", str(in_enc), "--output", str(out_dec)],
                key=key_str,
            )
            self.assertEqual(res_ok.returncode, 0, res_ok.stderr)
            self.assertEqual(out_dec.read_bytes(), plain)

            # Tamper and verify CLI exits non-zero and deletes partial output
            tampered = bytearray(in_enc.read_bytes())
            tampered[-10] ^= 0x55
            in_bad = tmp_dir / "bad.m4a.naru"
            out_bad = tmp_dir / "bad.m4a"
            in_bad.write_bytes(bytes(tampered))

            res_bad = _run_cli(
                ["decrypt-audio", "--input", str(in_bad), "--output", str(out_bad)],
                key=key_str,
            )
            self.assertNotEqual(res_bad.returncode, 0)
            self.assertFalse(out_bad.exists())

    def test_pending_feedback_and_add_rule_redos_dry_run_retroactive(self) -> None:
        key_str, k_enc, k_mac = _make_key()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            ev_dir = root / "2026-12" / "events"
            ev_dir.mkdir(parents=True)

            # Events:
            # 1) Encrypted unclassified notification from com.bank.app
            # 2) Plaintext unclassified notification from com.bank.app
            # 3) Encrypted tag_feedback event #1 (will be applied)
            # 4) Encrypted tag_feedback event #2 (stays pending)
            ev1 = {
                "ts_ms": 1798600000000,
                "iso_time": "2026-12-30T12:06:40.000+09:00",
                "kind": "noti",
                "pkg": "com.bank.app",
                "app": "Bank",
                "channel_id": "alerts",
                "category": "msg",
                "sender": "Card",
                "title": "Card Approved",
                "body": "Coffee 4500 KRW",
                "tag": "unclassified",
                "masked": False,
            }
            ev1_id = naru_read.compute_event_id("ev1", k_mac)

            ev2_plain = {
                "v": 1,
                "id": naru_read.compute_event_id("ev2", None),
                "encrypted": False,
                "ts_ms": 1798600010000,
                "iso_time": "2026-12-30T12:06:50.000+09:00",
                "kind": "noti",
                "pkg": "com.bank.app",
                "app": "Bank",
                "channel_id": "alerts",
                "category": "msg",
                "sender": "Card",
                "title": "Card Approved",
                "body": "Lunch 9000 KRW",
                "tag": "unclassified",
                "masked": True,
            }

            fb1 = {
                "ts_ms": 1798600020000,
                "iso_time": "2026-12-30T12:07:00.000+09:00",
                "kind": "tag_feedback",
                "pkg": "com.bank.app",
                "app": "Bank",
                "channel_id": "alerts",
                "category": "msg",
                "sender": "Card",
                "title": "",
                "body": "",
                "tag": "payment",
                "feedback": {
                    "group_key": "com.bank.app|alerts|Card",
                    "pkg": "com.bank.app",
                    "channel_id": "alerts",
                    "sender": "Card",
                    "assigned_tag": "payment",
                },
            }
            fb1_id = naru_read.compute_event_id("fb1", k_mac)

            fb2 = {
                "ts_ms": 1798600030000,
                "iso_time": "2026-12-30T12:07:10.000+09:00",
                "kind": "tag_feedback",
                "pkg": "com.shop.app",
                "app": "Shop",
                "channel_id": "deals",
                "category": "msg",
                "sender": "Promo",
                "title": "",
                "body": "",
                "tag": "promo",
                "feedback": {
                    "group_key": "com.shop.app|deals|Promo",
                    "pkg": "com.shop.app",
                    "channel_id": "deals",
                    "sender": "Promo",
                    "assigned_tag": "promo",
                },
            }
            fb2_id = naru_read.compute_event_id("fb2", k_mac)

            jsonl_path = ev_dir / "2026-12-30.jsonl"
            enc_ev1_line = naru_read.encrypt_line(ev1, ev1_id, k_enc)
            enc_fb1_line = naru_read.encrypt_line(fb1, fb1_id, k_enc)
            enc_fb2_line = naru_read.encrypt_line(fb2, fb2_id, k_enc)
            jsonl_path.write_text(
                "\n".join([enc_ev1_line, naru_read.one_line_json(ev2_plain), enc_fb1_line, enc_fb2_line]) + "\n",
                encoding="utf-8",
            )
            orig_ev1_nonce = json.loads(enc_ev1_line)["nonce"]

            # 1. ReDoS patterns rejected without writing rules file
            for evil in ("(a+)+$", "(a*)+", "(a|a)+", "(.*x){2,}"):
                with self.subTest(redos=evil):
                    res_redos = _run_cli(
                        ["add-rule", "--root", str(root), "--tag", "payment", "--pattern", evil],
                        key=key_str,
                    )
                    self.assertNotEqual(res_redos.returncode, 0)
                    self.assertFalse((root / "rules" / "ai_rules.json.naru").exists())

            # 2. Missing matcher rejected
            res_nomatch = _run_cli(["add-rule", "--root", str(root), "--tag", "payment"], key=key_str)
            self.assertNotEqual(res_nomatch.returncode, 0)

            # 3. --dry-run creates no rulebook and alters no events
            before_text = jsonl_path.read_text(encoding="utf-8")
            res_dry = _run_cli(
                [
                    "add-rule",
                    "--root",
                    str(root),
                    "--tag",
                    "payment",
                    "--pkg",
                    "com.bank.app",
                    "--pattern",
                    "Approved",
                    "--dry-run",
                ],
                key=key_str,
            )
            self.assertEqual(res_dry.returncode, 0, res_dry.stderr)
            dry_summary = json.loads(res_dry.stdout.strip())
            self.assertTrue(dry_summary["dry_run"])
            self.assertEqual(dry_summary["matched_events"], 2)
            self.assertFalse((root / "rules" / "ai_rules.json.naru").exists())
            self.assertEqual(jsonl_path.read_text(encoding="utf-8"), before_text)

            # 4. --retroactive writes encrypted rules/ai_rules.json.naru, reclassifies ev1 & ev2,
            # skips tag_feedback, preserves id & ts_ms, uses fresh nonce, keeps plaintext plaintext
            res_add = _run_cli(
                [
                    "add-rule",
                    "--root",
                    str(root),
                    "--tag",
                    "payment",
                    "--pkg",
                    "com.bank.app",
                    "--pattern",
                    "Approved",
                    "--feedback-id",
                    fb1_id,
                    "--retroactive",
                ],
                key=key_str,
            )
            self.assertEqual(res_add.returncode, 0, res_add.stderr)
            add_summary = json.loads(res_add.stdout.strip())
            self.assertEqual(add_summary["updated_events"], 2)
            self.assertEqual(add_summary["updated_files"], 1)

            rules_path = root / "rules" / "ai_rules.json.naru"
            self.assertTrue(rules_path.is_file())
            rb_env = json.loads(rules_path.read_text(encoding="utf-8").strip())
            self.assertEqual(rb_env["v"], 1)
            self.assertIn("ct", rb_env)
            rb_inner = naru_read.decrypt_line(rb_env, k_enc)
            self.assertEqual(rb_inner["applied_feedback_ids"], [fb1_id])
            self.assertEqual(len(rb_inner["rules"]), 1)

            rebuilt_lines = [ln for ln in jsonl_path.read_text(encoding="utf-8").splitlines() if ln.strip()]
            self.assertEqual(len(rebuilt_lines), 4)

            # Line 0: encrypted ev1 updated tag, preserved id & ts_ms, fresh nonce
            new_ev1_env = json.loads(rebuilt_lines[0])
            self.assertEqual(new_ev1_env["id"], ev1_id)
            self.assertEqual(new_ev1_env["ts_ms"], 1798600000000)
            self.assertNotEqual(new_ev1_env["nonce"], orig_ev1_nonce)
            new_ev1_inner = naru_read.decrypt_line(new_ev1_env, k_enc)
            self.assertEqual(new_ev1_inner["tag"], "payment")

            # Line 1: plaintext ev2 stayed plaintext and updated tag
            new_ev2 = json.loads(rebuilt_lines[1])
            self.assertIs(new_ev2["encrypted"], False)
            self.assertEqual(new_ev2["id"], ev2_plain["id"])
            self.assertEqual(new_ev2["tag"], "payment")

            # Line 2 & 3: tag_feedback lines untouched byte-for-byte
            self.assertEqual(rebuilt_lines[2], enc_fb1_line)
            self.assertEqual(rebuilt_lines[3], enc_fb2_line)

            # 5. pending-feedback only shows fb2 (since fb1_id is in applied_feedback_ids)
            res_fb = _run_cli(["pending-feedback", "--root", str(root), "--json"], key=key_str)
            self.assertEqual(res_fb.returncode, 0, res_fb.stderr)
            pending_rows = [json.loads(ln) for ln in res_fb.stdout.strip().splitlines()]
            self.assertEqual(len(pending_rows), 1)
            self.assertEqual(pending_rows[0]["id"], fb2_id)

            # 6. Verify --no-rules query still sees reclassified tag on disk, and query with rules works
            res_q = _run_cli(["query", "--root", str(root), "--tag", "payment", "--no-rules", "--json"], key=key_str)
            self.assertEqual(res_q.returncode, 0, res_q.stderr)
            q_rows = [json.loads(ln) for ln in res_q.stdout.strip().splitlines()]
            self.assertEqual(len(q_rows), 3)  # ev1 + ev2 + fb1

    def test_add_rule_rejects_adjacent_unbounded_redos_fast(self) -> None:
        key_str, _, _ = _make_key()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for pat in ("a*" * 10 + "b", ".*" * 6 + "!"):
                with self.subTest(pattern=pat):
                    res = subprocess.run(
                        [
                            sys.executable,
                            str(SCRIPT),
                            "add-rule",
                            "--root",
                            str(root),
                            "--tag",
                            "payment",
                            "--pattern",
                            pat,
                            "--dry-run",
                        ],
                        capture_output=True,
                        text=True,
                        encoding="utf-8",
                        env={**os.environ, "NARU_KEY": key_str},
                        timeout=2.0,
                        check=False,
                    )
                    self.assertNotEqual(
                        res.returncode,
                        0,
                        f"Expected ReDoS rejection for {pat!r}, got stdout={res.stdout!r}",
                    )

    def test_add_rule_rejects_atomic_conditional_and_invalid_inline_flags(self) -> None:
        key_str, _, _ = _make_key()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            # Fast rejection via CLI (timeout=2.0s guards against probe hang on (?>(a+)+$))
            for pat in (
                "(?>(K+)+$)",
                "(?>a|(K+)+)b",
                "(?>(a+)+$)",
                "(?(1)a|b)",
                "(?z:abc)",
            ):
                with self.subTest(rejected=pat):
                    res = subprocess.run(
                        [
                            sys.executable,
                            str(SCRIPT),
                            "add-rule",
                            "--root",
                            str(root),
                            "--tag",
                            "payment",
                            "--pattern",
                            pat,
                            "--dry-run",
                        ],
                        capture_output=True,
                        text=True,
                        encoding="utf-8",
                        env={**os.environ, "NARU_KEY": key_str},
                        timeout=2.0,
                        check=False,
                    )
                    self.assertNotEqual(
                        res.returncode,
                        0,
                        f"Expected NaruValidationError for {pat!r}, got stdout={res.stdout!r}",
                    )
                    with self.assertRaises(naru_read.NaruValidationError):
                        naru_read.validate_regex(pat)

            # Valid inline flags must continue to be accepted
            for safe_pat in ("(?i:sale)", "(?i)sale"):
                with self.subTest(accepted=safe_pat):
                    compiled = naru_read.validate_regex(safe_pat)
                    self.assertIsNotNone(compiled.search("Flash SALE today"))

    def test_security_and_edge_case_regressions(self) -> None:
        key_str, k_enc, k_mac = _make_key()
        # 1. Mixed plaintext/encrypted & boolean v rejected
        with self.assertRaises(naru_read.NaruCryptoError):
            naru_read.classify_line({"v": 1, "encrypted": False, "ct": "abc", "nonce": "def"})
        with self.assertRaises(naru_read.NaruCryptoError):
            naru_read.classify_line({"v": True, "ct": "abc", "nonce": "def"})
        with self.assertRaises(naru_read.NaruCryptoError):
            naru_read.classify_line({"ts_ms": 123, "body": "missing encrypted:false"})

        # 2. Disallowed regex flags, {0}/{,N}, cubic overlaps, optional/bounded_1 unbounded groups
        for bad_pat in (
            "(?x)a b", "(?L)a", "(?-i:a)", "a{0}", "a{1,99}", "(?i:a|A)+", r"\1", r"\xZZ",
            "(a{,5})+$", "(a{,32})+$", "(.*){,2}$", "a{,0}",
            "(a+)?(a+)?(a+)?(a+)?$", "(?:.*)?(?:.*)?$", "(?:.*){1}(?:.*){1}$",
            r"[\s\S]+a[\s\S]+Z", r"a+a{1}a+Z", r"\w+a\w+Z", r"[^\n]+x[^\n]+Z",
            r"(?:a+b{2}a(?:[0-9a-z]+)z{1})(?:a+b{2}a(?:[0-9a-z]+)z{1})(?:a+b{2}a(?:[0-9a-z]+)z{1})Z",
            r"(?:a+b{2}a(?:[a-z]+)z{1})[a-z]+Z",
            r"a+b{0,2}a+Z", r"a+b{0,2}a+b{0,2}Z", r"(?i)a+b{0,2}A+Z", r"\d+\s{0,2}\d+Z",
        ):
            with self.subTest(bad_regex=bad_pat):
                with self.assertRaises(naru_read.NaruValidationError):
                    naru_read.validate_regex(bad_pat)

        # Direct decrypt_line rejects "encrypted" marker
        with self.assertRaises(naru_read.NaruCryptoError):
            naru_read.decrypt_line({"v": 1, "encrypted": False, "id": "x", "ts_ms": 1, "nonce": "a", "ct": "b"}, k_enc)

        # Safe ordinary Korean/English patterns stay accepted
        for ok_pat in (r"결제\s*\d+", r"카드\s*승인\s*[0-9,]+원", "Approved"):
            with self.subTest(ok_regex=ok_pat):
                self.assertIsNotNone(naru_read.validate_regex(ok_pat))

        # 3. Fractional ISO timestamp normalization & bare partial date rejection
        dt_frac = naru_read.parse_iso_timestamp("2026-12-30T12:00:00.123456789+09:00")
        self.assertEqual(dt_frac.microsecond, 123456)
        with self.assertRaises(naru_read.NaruValidationError):
            naru_read.parse_time_bound("2026-12", is_until=False)

        # 4. Same-file decrypt-audio refused & wildcard sender rule respected & audio_meta exempt
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "call.m4a.naru"
            p.write_bytes(b"placeholder")
            with self.assertRaises(naru_read.NaruValidationError):
                naru_read.decrypt_audio_file(p, p, k_enc)

            rule_wc = {"tag": "payment", "pkg": "com.bank", "channel_id": "alerts", "sender": "*", "pattern": ""}
            self.assertTrue(naru_read.event_matches_rule({"pkg": "com.bank", "channel_id": "alerts", "sender": "Any"}, rule_wc))
            compiled_wc = [naru_read.compile_rule(rule_wc)]
            self.assertEqual(
                naru_read.apply_rules_to_event({"kind": "audio_meta", "tag": "system", "pkg": "com.bank", "channel_id": "alerts"}, compiled_wc),
                "system",
            )
            res_wc_only = _run_cli(["add-rule", "--root", tmp, "--tag", "payment", "--sender", "*", "--dry-run"], key=key_str)
            self.assertNotEqual(res_wc_only.returncode, 0)

            # 5. Corrupt 0-byte rulebook fails closed & --strict-encrypted rejects plaintext
            rules_dir = Path(tmp) / "rules"
            rules_dir.mkdir()
            (rules_dir / "ai_rules.json.naru").write_text("", encoding="utf-8")
            with self.assertRaises(naru_read.NaruCryptoError):
                naru_read.load_rulebook(Path(tmp), k_enc)

            ev_dir = Path(tmp) / "2026-12" / "events"
            ev_dir.mkdir(parents=True)
            plain_ev = {"v": 1, "id": "p1", "encrypted": False, "ts_ms": 1798600000000, "iso_time": "2026-12-30T12:06:40+09:00", "kind": "noti", "pkg": "a", "tag": "chat"}
            (ev_dir / "2026-12-30.jsonl").write_text(naru_read.one_line_json(plain_ev) + "\n", encoding="utf-8")
            res_strict = _run_cli(["query", "--root", tmp, "--no-rules", "--strict-encrypted"], key=key_str)
            self.assertNotEqual(res_strict.returncode, 0)


if __name__ == "__main__":
    unittest.main()
