from __future__ import annotations

import datetime as dt
import hashlib
import hmac
import json
import os
import sqlite3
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


def _make_key(seed: int = 7) -> tuple[str, bytes, bytes, bytes]:
    mk = bytes(((i * 31 + seed) & 0xFF) for i in range(32))
    return naru_read.format_naru_key(mk), mk, *naru_read.derive_subkeys(mk)


def _run_cli(
    args: list[str],
    key: str | None = None,
    keyring: str | None = None,
    stdin_text: str | None = None,
) -> subprocess.CompletedProcess[str]:
    env = os.environ.copy()
    if key is None:
        env.pop("NARU_KEY", None)
    else:
        env["NARU_KEY"] = key
    if keyring is None:
        env.pop("NARU_KEYRING", None)
    else:
        env["NARU_KEYRING"] = keyring
    return subprocess.run(
        [sys.executable, str(SCRIPT), *args],
        input=stdin_text,
        capture_output=True,
        text=True,
        encoding="utf-8",
        env=env,
        check=False,
    )


def _write_encrypted_event(
    path: Path,
    k_enc: bytes,
    k_mac: bytes,
    ev_seed: str,
    ts_ms: int,
    *,
    kind: str = "noti",
    pkg: str = "com.example.app",
    app: str = "Example",
    channel_id: str = "general",
    sender: str = "Bot",
    title: str = "Title",
    body: str = "Body",
    tag: str = "unclassified",
    extra: dict | None = None,
) -> str:
    path.parent.mkdir(parents=True, exist_ok=True)
    iso = dt.datetime.fromtimestamp(ts_ms / 1000.0, tz=dt.timezone(dt.timedelta(hours=9))).isoformat()
    inner: dict = {
        "ts_ms": ts_ms,
        "iso_time": iso,
        "kind": kind,
        "pkg": pkg,
        "app": app,
        "channel_id": channel_id,
        "category": "msg",
        "sender": sender,
        "title": title,
        "body": body,
        "tag": tag,
        "masked": False,
    }
    if extra:
        inner.update(extra)
    eid = naru_read.compute_event_id(ev_seed, k_mac)
    line = naru_read.encrypt_line(inner, eid, k_enc)
    with path.open("a", encoding="utf-8", newline="\n") as fh:
        fh.write(line + "\n")
    return eid


class NaruReadV2Tests(unittest.TestCase):
    def test_agent_envelope_and_structured_error_keep_naru_key_substring(self) -> None:
        key_str, _, k_enc, k_mac = _make_key(11)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            day = root / "2026-12" / "events" / "2026-12-20.jsonl"
            _write_encrypted_event(day, k_enc, k_mac, "e1", 1797724800000, title="Hello", body="World")

            # Missing key under --agent -> structured stderr JSON containing NARU_KEY
            res_err = _run_cli(["--agent", "query", "--root", str(root), "--no-cache"], key=None)
            self.assertEqual(res_err.returncode, 1)
            self.assertIn("NARU_KEY", res_err.stderr)
            err_obj = json.loads(res_err.stderr.strip())
            self.assertFalse(err_obj["ok"])
            self.assertEqual(err_obj["error"]["code"], "KEY_ERROR")
            self.assertIn("NARU_KEY", err_obj["error"]["message"])
            self.assertTrue(err_obj["error"]["next_action"])

            # Valid key with subcommand --agent -> envelope stdout
            res_ok = _run_cli(["query", "--root", str(root), "--agent", "--no-cache"], key=key_str)
            self.assertEqual(res_ok.returncode, 0, res_ok.stderr)
            env_obj = json.loads(res_ok.stdout.strip())
            self.assertTrue(env_obj["ok"])
            self.assertFalse(env_obj["truncated"])
            self.assertIsNone(env_obj["next_cursor"])
            self.assertEqual(len(env_obj["data"]), 1)
            ev = env_obj["data"][0]
            self.assertEqual(ev["tag_device"], "unclassified")
            self.assertEqual(ev["tag_effective"], "unclassified")
            self.assertEqual(ev["tag_source"], "tag_device")
            self.assertEqual(ev["tag"], "unclassified")

    def test_query_cursor_fields_max_body_and_output_bytes(self) -> None:
        key_str, _, k_enc, k_mac = _make_key(13)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            day = root / "2026-12" / "events" / "2026-12-21.jsonl"
            ids = []
            base_ts = 1797811200000
            for i in range(4):
                ids.append(
                    _write_encrypted_event(
                        day, k_enc, k_mac, f"cur-{i}", base_ts + i * 1000,
                        title=f"Msg {i}", body="X" * 200,
                    )
                )

            # Page 1: limit 2, fields, max-body-chars 20
            p1 = _run_cli(
                [
                    "query", "--root", str(root), "--agent", "--no-cache",
                    "--limit", "2", "--fields", "id,ts_ms,body", "--max-body-chars", "20",
                ],
                key=key_str,
            )
            self.assertEqual(p1.returncode, 0, p1.stderr)
            e1 = json.loads(p1.stdout.strip())
            self.assertTrue(e1["truncated"])
            self.assertIsNotNone(e1["next_cursor"])
            self.assertEqual([r["id"] for r in e1["data"]], ids[:2])
            self.assertEqual(set(e1["data"][0].keys()), {"id", "ts_ms", "body"})
            self.assertEqual(len(e1["data"][0]["body"]), 20)

            # Page 2: resume from next_cursor
            p2 = _run_cli(
                [
                    "query", "--root", str(root), "--agent", "--no-cache",
                    "--cursor", e1["next_cursor"], "--limit", "5", "--fields", "id,ts_ms",
                ],
                key=key_str,
            )
            self.assertEqual(p2.returncode, 0, p2.stderr)
            e2 = json.loads(p2.stdout.strip())
            self.assertFalse(e2["truncated"])
            self.assertIsNone(e2["next_cursor"])
            self.assertEqual([r["id"] for r in e2["data"]], ids[2:])

            # Byte cap forces truncation with cursor
            pb = _run_cli(
                [
                    "query", "--root", str(root), "--agent", "--no-cache",
                    "--max-output-bytes", "320",
                ],
                key=key_str,
            )
            self.assertEqual(pb.returncode, 0, pb.stderr)
            eb = json.loads(pb.stdout.strip())
            self.assertTrue(eb["truncated"])
            self.assertLess(len(eb["data"]), 4)
            self.assertIsNotNone(eb["next_cursor"])

    def test_cluster_groups_numeric_senders_and_links_feedback(self) -> None:
        key_str, _, k_enc, k_mac = _make_key(17)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            day = root / "2026-12" / "events" / "2026-12-22.jsonl"
            base_ts = 1797897600000
            _write_encrypted_event(
                day, k_enc, k_mac, "c1", base_ts,
                pkg="com.bank.card", channel_id="alerts", sender="1588-0001",
                title="Alert 1", body="A" * 200,
            )
            _write_encrypted_event(
                day, k_enc, k_mac, "c2", base_ts + 1000,
                pkg="com.bank.card", channel_id="alerts", sender="1588-0002",
                title="Alert 2", body="B" * 200,
            )
            _write_encrypted_event(
                day, k_enc, k_mac, "c3", base_ts + 2000,
                pkg="com.bank.card", channel_id="alerts", sender="1588-0003",
                title="Alert 3", body="C" * 200,
            )
            fb_id = _write_encrypted_event(
                day, k_enc, k_mac, "fb-c", base_ts + 3000,
                kind="tag_feedback", pkg="com.bank.card", channel_id="alerts", sender="1588-0001",
                tag="payment", extra={"feedback": {"pkg": "com.bank.card", "channel_id": "alerts", "assigned_tag": "payment"}},
            )
            _write_encrypted_event(
                day, k_enc, k_mac, "c4", base_ts + 4000,
                pkg="com.other.app", channel_id="news", sender="Digest",
                title="Digest", body="Daily news",
            )

            res = _run_cli(["cluster", "--root", str(root), "--tag", "unclassified", "--agent", "--no-cache"], key=key_str)
            self.assertEqual(res.returncode, 0, res.stderr)
            env_obj = json.loads(res.stdout.strip())
            self.assertTrue(env_obj["ok"])
            self.assertEqual(len(env_obj["data"]), 2)
            top = env_obj["data"][0]
            self.assertEqual(top["pkg"], "com.bank.card")
            self.assertEqual(top["sender_shape"], "<NUM>")
            self.assertEqual(top["count"], 3)
            self.assertEqual(top["suggested_scope"], "channel_any_sender")
            self.assertLessEqual(len(top["sample_titles"]), 2)
            self.assertLessEqual(len(top["sample_bodies"]), 2)
            self.assertTrue(all(len(b) <= 120 for b in top["sample_bodies"]))
            self.assertEqual(top["pending_feedback_ids"], [fb_id])

    def test_specificity_precedence_batch_dedup_list_delete_and_in_place_projection(self) -> None:
        key_str, _, k_enc, k_mac = _make_key(19)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            day = root / "2026-12" / "events" / "2026-12-23.jsonl"
            base_ts = 1797984000000
            _write_encrypted_event(
                day, k_enc, k_mac, "sp-exact", base_ts,
                pkg="com.shop.app", channel_id="orders", sender="ShipBot",
                title="Shipped", body="Parcel on the way",
            )
            _write_encrypted_event(
                day, k_enc, k_mac, "sp-ch", base_ts + 1000,
                pkg="com.shop.app", channel_id="orders", sender="OtherBot",
                title="Order update", body="Packed",
            )
            _write_encrypted_event(
                day, k_enc, k_mac, "sp-pkg", base_ts + 2000,
                pkg="com.shop.app", channel_id="deals", sender="Ads",
                title="Flash", body="Coupon inside",
            )
            _write_encrypted_event(
                day, k_enc, k_mac, "sp-contains", base_ts + 3000,
                pkg="com.misc.app", channel_id="misc", sender="Info",
                title="Notice", body="VIP lounge access",
            )
            _write_encrypted_event(
                day, k_enc, k_mac, "sp-regex", base_ts + 4000,
                pkg="com.misc.app", channel_id="misc", sender="RegexInfo",
                title="Notice", body="Code 123456 issued",
            )

            # Intentionally insert broad pkg_any rule AFTER exact rule + duplicate + invalid tag test
            batch = [
                {"tag": "delivery", "pkg": "com.shop.app", "channel_id": "orders", "sender": "ShipBot"},
                {"tag": "system", "pkg": "com.shop.app", "channel_id": "orders", "sender": "*"},
                {"tag": "promo", "pkg": "com.shop.app"},
                {"tag": "promo", "pkg": "com.shop.app"},  # duplicate -> deduplicated
                {"tag": "chat", "contains": "VIP lounge"},
                {"tag": "otp", "pattern": r"Code\s+\d{6}"},
                {"tag": "otp", "pkg": "com.misc.app", "contains": "VIP lounge"},  # wait, tests contains vs regex
            ]
            # Remove the conflicting last item to verify clean contains > regex on separate event
            batch.pop()
            # Add regex that ALSO matches VIP lounge to verify contains beats regex
            batch.append({"tag": "promo", "pattern": "VIP lounge"})

            res_apply = _run_cli(
                ["apply-rules", "--root", str(root), "--batch", "-", "--agent"],
                key=key_str, stdin_text=json.dumps(batch),
            )
            self.assertEqual(res_apply.returncode, 0, res_apply.stderr)
            app_env = json.loads(res_apply.stdout.strip())
            self.assertTrue(app_env["ok"])
            self.assertEqual(app_env["data"]["rules_deduplicated"], 1)

            # Verify phone_overrides.json.naru created with non-regex, non-contains entries only
            po_path = root / "rules" / "phone_overrides.json.naru"
            self.assertTrue(po_path.is_file())
            inode_before = po_path.stat().st_ino
            po_inner = naru_read.load_phone_overrides(root, [k_enc])
            assert po_inner is not None
            self.assertEqual(po_inner["rev"], 1)
            po_keys = {e["k"] for e in po_inner["entries"]}
            self.assertEqual(
                po_keys,
                {"com.shop.app|orders|ShipBot", "com.shop.app|orders|*", "com.shop.app|*|*"},
            )
            self.assertTrue(all(e["d"] is False for e in po_inner["entries"]))

            # Verify specificity precedence on query
            rq = _run_cli(["query", "--root", str(root), "--agent", "--no-cache"], key=key_str)
            self.assertEqual(rq.returncode, 0, rq.stderr)
            rows = json.loads(rq.stdout.strip())["data"]
            self.assertEqual(rows[0]["tag_effective"], "delivery")
            self.assertEqual(rows[0]["tag_source"], "exact")
            self.assertEqual(rows[1]["tag_effective"], "system")
            self.assertEqual(rows[1]["tag_source"], "channel_any_sender")
            self.assertEqual(rows[2]["tag_effective"], "promo")
            self.assertEqual(rows[2]["tag_source"], "pkg_any")
            self.assertEqual(rows[3]["tag_effective"], "chat")
            self.assertEqual(rows[3]["tag_source"], "contains")
            self.assertEqual(rows[4]["tag_effective"], "otp")
            self.assertEqual(rows[4]["tag_source"], "regex")

            # list-rules
            rl = _run_cli(["list-rules", "--root", str(root), "--agent"], key=key_str)
            self.assertEqual(rl.returncode, 0, rl.stderr)
            listed = json.loads(rl.stdout.strip())["data"]
            self.assertEqual(len(listed), 6)

            # delete-rule preserves inode via r+b in-place write and bumps rev
            exact_id = next(r["id"] for r in listed if r["specificity"] == "exact")
            rd = _run_cli(["delete-rule", "--root", str(root), "--id", exact_id, "--agent"], key=key_str)
            self.assertEqual(rd.returncode, 0, rd.stderr)
            del_data = json.loads(rd.stdout.strip())["data"]
            self.assertTrue(del_data["phone_overrides"]["in_place"])
            self.assertEqual(del_data["phone_overrides"]["rev"], 2)
            self.assertEqual(po_path.stat().st_ino, inode_before)
            po_after = naru_read.load_phone_overrides(root, [k_enc])
            assert po_after is not None
            self.assertNotIn("com.shop.app|orders|ShipBot", {e["k"] for e in po_after["entries"]})

            # Invalid tag rejected
            r_bad_tag = _run_cli(
                ["add-rule", "--root", str(root), "--tag", "BAD TAG!", "--pkg", "com.x", "--agent"],
                key=key_str,
            )
            self.assertEqual(r_bad_tag.returncode, 2)

    def test_protected_app_guard(self) -> None:
        key_str, _, _, _ = _make_key(23)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for pkg, ch, sender in (
                ("com.samsung.android.messaging", "sms", "*"),
                ("com.google.android.apps.messaging", "", ""),
                ("com.android.mms", "", ""),
                ("com.android.phone", "", ""),
                ("com.android.server.telecom", "", ""),
                ("", "sms", "*"),
            ):
                with self.subTest(pkg=pkg, ch=ch, sender=sender):
                    cmd = ["add-rule", "--root", str(root), "--tag", "ignore", "--agent"]
                    if pkg:
                        cmd += ["--pkg", pkg]
                    if ch:
                        cmd += ["--channel", ch]
                    if sender:
                        cmd += ["--sender", sender]
                    res = _run_cli(cmd, key=key_str)
                    self.assertEqual(res.returncode, 2, res.stderr)
                    err = json.loads(res.stderr.strip())
                    self.assertEqual(err["error"]["code"], "VALIDATION_ERROR")

            # Explicit --approve-ignore succeeds
            res_ok = _run_cli(
                [
                    "add-rule", "--root", str(root), "--tag", "ignore",
                    "--pkg", "com.android.mms", "--approve-ignore", "--agent",
                ],
                key=key_str,
            )
            self.assertEqual(res_ok.returncode, 0, res_ok.stderr)

    def test_doctor_kfp_and_schema(self) -> None:
        key_str, mk, k_enc, k_mac = _make_key(29)
        expected_kfp = hmac.new(mk, b"naru:kfp:v1", hashlib.sha256).hexdigest()[:8]
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            day = root / "2026-12" / "events" / "2026-12-24.jsonl"
            _write_encrypted_event(day, k_enc, k_mac, "doc-1", 1798070400000)

            r_doc = _run_cli(["doctor", "--root", str(root), "--agent", "--no-cache"], key=key_str)
            self.assertEqual(r_doc.returncode, 0, r_doc.stderr)
            self.assertNotIn(key_str, r_doc.stdout)
            data = json.loads(r_doc.stdout.strip())["data"]
            self.assertTrue(data["key_valid"])
            self.assertEqual(data["kfp"], expected_kfp)
            self.assertEqual(data["archive_days"], 1)

            r_schema = _run_cli(["--schema"])
            self.assertEqual(r_schema.returncode, 0, r_schema.stderr)
            schema = json.loads(r_schema.stdout.strip())
            self.assertEqual(schema["schema_version"], 2)
            self.assertIn("cluster", schema["commands"])
            self.assertIn("apply-rules", schema["commands"])
            self.assertEqual(schema["specificity_precedence"][0], "user_pin")

    def test_keyring_rotation_decrypts_old_and_new(self) -> None:
        old_str, _, old_enc, old_mac = _make_key(31)
        new_str, _, new_enc, new_mac = _make_key(37)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            day = root / "2026-12" / "events" / "2026-12-25.jsonl"
            _write_encrypted_event(day, old_enc, old_mac, "old-1", 1798156800000, title="Old")
            _write_encrypted_event(day, new_enc, new_mac, "new-1", 1798156801000, title="New")

            # Without keyring -> skips old rotated line, returns valid new line, reports skipped_lines=1
            r_partial = _run_cli(["query", "--root", str(root), "--agent", "--no-cache"], key=new_str)
            self.assertEqual(r_partial.returncode, 0, r_partial.stderr)
            partial_env = json.loads(r_partial.stdout.strip())
            self.assertEqual([r["title"] for r in partial_env["data"]], ["New"])
            self.assertEqual(partial_env["stats"]["skipped_lines"], 1)
            self.assertEqual(partial_env["stats"]["failed_files"][0]["reason"], "decrypt_failed")

            # With --strict -> fails closed on rotated line
            r_fail = _run_cli(["query", "--root", str(root), "--strict", "--agent", "--no-cache"], key=new_str)
            self.assertNotEqual(r_fail.returncode, 0)

            # With NARU_KEYRING -> decrypts both with zero skips
            r_ok = _run_cli(
                ["query", "--root", str(root), "--agent", "--no-cache"],
                key=new_str, keyring=old_str,
            )
            self.assertEqual(r_ok.returncode, 0, r_ok.stderr)
            ok_env = json.loads(r_ok.stdout.strip())
            self.assertEqual([r["title"] for r in ok_env["data"]], ["Old", "New"])
            self.assertEqual(ok_env["stats"]["skipped_lines"], 0)

    def test_v21_all_bad_fails_closed_and_doctor_sample_decrypt(self) -> None:
        old_str, _, old_enc, old_mac = _make_key(51)
        new_str, _, new_enc, new_mac = _make_key(53)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            day = root / "2026-12" / "events" / "2026-12-28.jsonl"
            _write_encrypted_event(day, old_enc, old_mac, "only-old", 1798416000000, title="Old")

            # 0 readable lines + >0 errors -> MUST fail closed (never fake empty success)
            r_all_bad = _run_cli(["query", "--root", str(root), "--agent", "--no-cache"], key=new_str)
            self.assertNotEqual(r_all_bad.returncode, 0)

            # doctor reports sample_decrypt=failed when key mismatches newest file
            r_doc_bad = _run_cli(["doctor", "--root", str(root), "--agent", "--no-cache"], key=new_str)
            self.assertEqual(r_doc_bad.returncode, 0, r_doc_bad.stderr)
            doc_bad = json.loads(r_doc_bad.stdout.strip())["data"]
            self.assertEqual(doc_bad["sample_decrypt"]["status"], "failed")
            self.assertTrue(any("NARU_KEY" in a for a in doc_bad["next_actions"]))

            # doctor reports partial when 1 valid + 1 bad line exist
            _write_encrypted_event(day, new_enc, new_mac, "new-ok", 1798416001000, title="New")
            r_doc_part = _run_cli(["doctor", "--root", str(root), "--agent", "--no-cache"], key=new_str)
            doc_part = json.loads(r_doc_part.stdout.strip())["data"]
            self.assertEqual(doc_part["sample_decrypt"]["status"], "partial")

            # doctor reports ok + reads _meta.json
            (root / "_meta.json").write_text(
                json.dumps({"format_version": 1, "kit_version": 5, "connector": "gdrive", "kfp": "12345678", "updated_ms": 1798416002000}),
                encoding="utf-8",
            )
            r_doc_ok = _run_cli(["doctor", "--root", str(root), "--agent", "--no-cache"], key=new_str, keyring=old_str)
            doc_ok = json.loads(r_doc_ok.stdout.strip())["data"]
            self.assertEqual(doc_ok["sample_decrypt"]["status"], "ok")
            self.assertEqual(doc_ok["meta"]["kit_version"], 5)
            self.assertEqual(doc_ok["meta"]["connector"], "gdrive")

    def test_v21_tz_window_version_schema_and_cache_isolation(self) -> None:
        key_str, _, k_enc, k_mac = _make_key(59)
        with tempfile.TemporaryDirectory() as tmp:
            root_a = Path(tmp) / "archive_a"
            root_b = Path(tmp) / "archive_b"
            # 2027-01-01 02:00:00Z = 2027-01-01 11:00+09:00 = 2026-12-31 21:00-05:00
            ts_ms = int(dt.datetime(2027, 1, 1, 2, 0, tzinfo=dt.timezone.utc).timestamp() * 1000)
            _write_encrypted_event(root_a / "2027-01" / "events" / "2027-01-01.jsonl", k_enc, k_mac, "tz-1", ts_ms, title="TzEv")

            r_kst = _run_cli(["query", "--root", str(root_a), "--since", "2027-01-01", "--until", "2027-01-01", "--tz", "+09:00", "--agent", "--no-cache"], key=key_str)
            self.assertEqual(len(json.loads(r_kst.stdout.strip())["data"]), 1)

            r_est = _run_cli(["query", "--root", str(root_a), "--since", "2026-12-31", "--until", "2026-12-31", "--tz", "-05:00", "--agent", "--no-cache"], key=key_str)
            self.assertEqual(len(json.loads(r_est.stdout.strip())["data"]), 1)

            r_est_miss = _run_cli(["query", "--root", str(root_a), "--since", "2027-01-01", "--until", "2027-01-01", "--tz", "-05:00", "--agent", "--no-cache"], key=key_str)
            self.assertEqual(len(json.loads(r_est_miss.stdout.strip())["data"]), 0)

            r_ver = _run_cli(["--version"])
            self.assertEqual(r_ver.returncode, 0)
            self.assertIn("kit/6", r_ver.stdout)

            r_sch = _run_cli(["--schema"])
            sch = json.loads(r_sch.stdout.strip())
            self.assertEqual(len(sch["tags"]), 15)
            for tag in ("call", "email", "schedule", "work", "social", "media", "news", "health"):
                self.assertIn(tag, sch["tags"])
            self.assertIn("rekey", sch["commands"])

            p_a = naru_read._cache_db_path(root_a)
            p_b = naru_read._cache_db_path(root_b)
            self.assertNotEqual(p_a, p_b)
            self.assertTrue(p_a.name.startswith("meta_"))

    def test_keyring_rotation_decrypts_old_and_new_events_and_audio(self) -> None:
        import io
        key_a_str, _, k_enc_a, k_mac_a = _make_key(71)
        key_b_str, _, k_enc_b, k_mac_b = _make_key(72)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "archive"
            ev_path = root / "2027-01" / "events" / "2027-01-02.jsonl"
            ts_ms = int(dt.datetime(2027, 1, 2, 1, 0, tzinfo=dt.timezone.utc).timestamp() * 1000)
            _write_encrypted_event(ev_path, k_enc_a, k_mac_a, "old-1", ts_ms, title="PreRotation")
            _write_encrypted_event(ev_path, k_enc_b, k_mac_b, "new-1", ts_ms + 1000, title="PostRotation")
            naru_read.save_rulebook(root, {"rules": [
                {"id": "r_old", "tag": "payment", "pkg": "com.bank.old", "channel_id": "", "sender": "", "contains": "", "pattern": ""},
            ], "applied_feedback_ids": []}, k_enc_a, k_mac_a)

            audio_a = root / "old.m4a.naru"
            audio_b = root / "new.m4a.naru"
            out_a = Path(tmp) / "old.m4a"
            out_b = Path(tmp) / "new.m4a"
            plain_a, plain_b = b"OLD_AUDIO_BYTES_1234" * 50, b"NEW_AUDIO_BYTES_5678" * 50
            with audio_a.open("wb") as fh:
                naru_read.encrypt_audio_stream(io.BytesIO(plain_a), fh, k_enc_a)
            with audio_b.open("wb") as fh:
                naru_read.encrypt_audio_stream(io.BytesIO(plain_b), fh, k_enc_b)

            r_doc = _run_cli(["doctor", "--root", str(root), "--agent", "--no-cache"], key=key_b_str, keyring=key_a_str)
            self.assertEqual(r_doc.returncode, 0, r_doc.stderr)
            d = json.loads(r_doc.stdout.strip())["data"]
            self.assertEqual(d["keyring_count"], 2)
            self.assertEqual(d["sample_decrypt"]["status"], "ok")
            self.assertEqual(d["rule_count"], 1)

            r_q = _run_cli(["query", "--root", str(root), "--agent", "--no-cache"], key=key_b_str, keyring=key_a_str)
            self.assertEqual(r_q.returncode, 0, r_q.stderr)
            titles = {e["title"] for e in json.loads(r_q.stdout.strip())["data"]}
            self.assertEqual(titles, {"PreRotation", "PostRotation"})

            r_aa = _run_cli(["decrypt-audio", "--input", str(audio_a), "--output", str(out_a), "--agent"], key=key_b_str, keyring=key_a_str)
            self.assertEqual(r_aa.returncode, 0, r_aa.stderr)
            self.assertEqual(out_a.read_bytes(), plain_a)

            r_ab = _run_cli(["decrypt-audio", "--input", str(audio_b), "--output", str(out_b), "--agent"], key=key_b_str, keyring=key_a_str)
            self.assertEqual(r_ab.returncode, 0, r_ab.stderr)
            self.assertEqual(out_b.read_bytes(), plain_b)

            r_bad = _run_cli(["decrypt-audio", "--input", str(audio_a), "--output", str(out_a), "--agent"], key=key_b_str)
            self.assertNotEqual(r_bad.returncode, 0)

    def test_rekey_reencrypts_archive_and_invalidates_leaked_old_key(self) -> None:
        import io
        key_a_str, mk_a, k_enc_a, k_mac_a = _make_key(81)
        key_b_str, mk_b, k_enc_b, k_mac_b = _make_key(82)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "archive"
            ev_path = root / "2027-01" / "events" / "2027-01-01.jsonl"
            ts_ms = int(dt.datetime(2027, 1, 1, 3, 0, tzinfo=dt.timezone.utc).timestamp() * 1000)
            _write_encrypted_event(ev_path, k_enc_a, k_mac_a, "ev-old-1", ts_ms, title="OldSecret")
            _write_encrypted_event(ev_path, k_enc_b, k_mac_b, "ev-new-1", ts_ms + 1000, title="NewSecret")
            rec_path = root / "2027-01" / "recordings" / "call.m4a.naru"
            rec_path.parent.mkdir(parents=True, exist_ok=True)
            plain_audio = b"MULTI_CHUNK_AUDIO_" * 9000  # > 130 KB (3 encrypted chunks)
            with rec_path.open("wb") as fh:
                naru_read.encrypt_audio_stream(io.BytesIO(plain_audio), fh, k_enc_a)
            naru_read.save_rulebook(root, {"rules": [
                {"id": "r1", "tag": "health", "pkg": "com.sec.android.app.shealth", "channel_id": "", "sender": "", "contains": "", "pattern": ""},
            ], "applied_feedback_ids": ["fb-1"]}, k_enc_a, k_mac_a)
            po_path = naru_read.phone_overrides_file_path(root)
            po_path.parent.mkdir(parents=True, exist_ok=True)
            po_payload = {"ts_ms": ts_ms, "rev": 3, "entries": [{"k": "com.example.app|*|*", "t": "work", "u": ts_ms, "d": False}]}
            po_path.write_text(naru_read.encrypt_line(po_payload, naru_read.PHONE_OVERRIDES_ID, k_enc_a) + "\n", encoding="utf-8")
            (root / "_meta.json").write_text(json.dumps({"format_version": 1, "kit_version": 6, "connector": "gdrive", "kfp": naru_read.compute_key_fingerprint(mk_a)}), encoding="utf-8")

            # Dry run leaves archive untouched (old key still reads rulebook)
            r_dry = _run_cli(["rekey", "--root", str(root), "--replace-files", "--dry-run", "--agent"], key=key_b_str, keyring=key_a_str)
            self.assertEqual(r_dry.returncode, 0, r_dry.stderr)
            d_dry = json.loads(r_dry.stdout.strip())["data"]
            self.assertTrue(d_dry["dry_run"])
            self.assertEqual(d_dry["rekeyed_lines"], 2)
            self.assertEqual(d_dry["audio_files"], 1)
            self.assertFalse(d_dry["verified_new_key_only"])
            self.assertEqual(len(naru_read.load_rulebook(root, [k_enc_a])["rules"]), 1)

            # Real rekey replaces files under new key only
            r_rk = _run_cli(["rekey", "--root", str(root), "--replace-files", "--agent"], key=key_b_str, keyring=key_a_str)
            self.assertEqual(r_rk.returncode, 0, r_rk.stderr)
            d_rk = json.loads(r_rk.stdout.strip())["data"]
            self.assertTrue(d_rk["verified_new_key_only"])
            self.assertTrue(d_rk["rules_rekeyed"])
            self.assertTrue(d_rk["phone_overrides_rekeyed"])
            meta_after = json.loads((root / "_meta.json").read_text(encoding="utf-8"))
            self.assertEqual(meta_after["kfp"], naru_read.compute_key_fingerprint(mk_b))

            # Leaked old key (key_a) MUST decrypt ZERO artifacts
            out_bad = Path(tmp) / "bad.m4a"
            self.assertNotEqual(_run_cli(["query", "--root", str(root), "--strict", "--agent", "--no-cache"], key=key_a_str).returncode, 0)
            self.assertNotEqual(_run_cli(["decrypt-audio", "--input", str(rec_path), "--output", str(out_bad), "--agent"], key=key_a_str).returncode, 0)
            with self.assertRaises(naru_read.NaruCryptoError):
                naru_read.load_rulebook(root, [k_enc_a])
            with self.assertRaises(naru_read.NaruCryptoError):
                naru_read.load_phone_overrides(root, [k_enc_a])

            # New key ALONE (empty NARU_KEYRING) decrypts 100% of events, audio, rules, and phone_overrides
            r_q = _run_cli(["query", "--root", str(root), "--strict", "--agent", "--no-cache"], key=key_b_str)
            self.assertEqual(r_q.returncode, 0, r_q.stderr)
            titles = {e["title"] for e in json.loads(r_q.stdout.strip())["data"]}
            self.assertEqual(titles, {"OldSecret", "NewSecret"})
            out_ok = Path(tmp) / "ok.m4a"
            r_au = _run_cli(["decrypt-audio", "--input", str(rec_path), "--output", str(out_ok), "--agent"], key=key_b_str)
            self.assertEqual(r_au.returncode, 0, r_au.stderr)
            self.assertEqual(out_ok.read_bytes(), plain_audio)
            self.assertEqual(len(naru_read.load_rulebook(root, [k_enc_b])["rules"]), 1)
            po_after = naru_read.load_phone_overrides(root, [k_enc_b])
            self.assertIsNotNone(po_after)
            self.assertEqual(po_after["rev"], 4)

    def test_retroactive_refuses_today_unless_force_today(self) -> None:
        key_str, _, k_enc, k_mac = _make_key(41)
        today = dt.datetime.now().astimezone().date()
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            today_path = root / today.strftime("%Y-%m") / "events" / f"{today.isoformat()}.jsonl"
            ts_ms = int(dt.datetime(today.year, today.month, today.day, 10, 0, tzinfo=dt.timezone.utc).timestamp() * 1000)
            _write_encrypted_event(
                today_path, k_enc, k_mac, "today-1", ts_ms,
                pkg="com.bank.today", channel_id="alerts", sender="Card", tag="unclassified",
            )

            r_refuse = _run_cli(
                [
                    "add-rule", "--root", str(root), "--tag", "payment",
                    "--pkg", "com.bank.today", "--retroactive", "--agent",
                ],
                key=key_str,
            )
            self.assertEqual(r_refuse.returncode, 2)

            r_force = _run_cli(
                [
                    "add-rule", "--root", str(root), "--tag", "payment",
                    "--pkg", "com.bank.today", "--retroactive", "--force-today", "--agent",
                ],
                key=key_str,
            )
            self.assertEqual(r_force.returncode, 0, r_force.stderr)
            data = json.loads(r_force.stdout.strip())["data"]
            self.assertEqual(data["updated_events"], 1)
            self.assertEqual(data["updated_files"], 1)

    def test_canonical_group_key_and_non_pii_cache(self) -> None:
        self.assertEqual(naru_read.sanitize_key_part(" a|b "), "a_b")
        self.assertEqual(naru_read.normalized_group_key("com.a", "ch|1", "s|2"), "com.a|ch_1|s_2")

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "archive"
            ev_dir = root / "2026-12" / "events"
            ev_dir.mkdir(parents=True)
            cache_file = Path(tmp) / "meta.sqlite"
            orig_fn = naru_read._cache_db_path
            naru_read._cache_db_path = lambda r=None: cache_file
            try:
                day_file = ev_dir / "2026-12-26.jsonl"
                plain_ev = {"v": 1, "id": "p1", "encrypted": False, "ts_ms": 1798243200000, "iso_time": "2026-12-26T00:00:00+00:00", "kind": "noti", "pkg": "com.a", "tag": "chat"}
                day_file.write_text(naru_read.one_line_json(plain_ev) + "\n", encoding="utf-8")
                _, hits1, _ = naru_read._iter_archive_events(root, None, no_cache=False, required_tag="nonexistent")
                _, hits2, _ = naru_read._iter_archive_events(root, None, no_cache=False, required_tag="nonexistent")
                self.assertEqual((hits1, hits2), (0, 1))
                conn = sqlite3.connect(str(cache_file))
                cols = [row[1] for row in conn.execute("PRAGMA table_info(day_meta_v2)").fetchall()]
                conn.close()
                self.assertEqual(cols, [
                    "day", "kfp", "rules_sha8", "mtime_ns", "size_bytes", "sha8",
                    "min_ts_ms", "max_ts_ms", "event_count", "uncl_count", "has_feedback",
                    "skipped_lines", "tags_csv", "kinds_csv",
                ])
            finally:
                naru_read._cache_db_path = orig_fn


    def test_zero_explanation_discovery_hints(self) -> None:
        key_str, _, k_enc, k_mac = _make_key(47)
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "AGENTS.md").write_text("# Protocol\n", encoding="utf-8")
            day = root / "2026-12" / "events" / "2026-12-27.jsonl"
            _write_encrypted_event(
                day, k_enc, k_mac, "u-1", 1798329600000,
                pkg="com.example.news", channel_id="ch1", sender="Bot", tag="unclassified",
            )

            # doctor --agent before rules exist -> protocol_doc + next_actions
            r_doc = _run_cli(["doctor", "--root", str(root), "--agent", "--no-cache"], key=key_str)
            self.assertEqual(r_doc.returncode, 0, r_doc.stderr)
            doc = json.loads(r_doc.stdout.strip())["data"]
            self.assertEqual(doc["protocol_doc"], str(root / "AGENTS.md"))
            self.assertTrue(doc["next_actions"])

            # non-agent query --json keeps stdout pure flat NDJSON, writes hint to stderr
            r_flat = _run_cli(["query", "--root", str(root), "--json", "--strict-encrypted", "--no-cache"], key=key_str)
            self.assertEqual(r_flat.returncode, 0, r_flat.stderr)
            row = json.loads(r_flat.stdout.strip())
            self.assertNotIn("ok", row)
            self.assertIn("[naru] Read AGENTS.md", r_flat.stderr)

            # agent query exposes stats.hint
            r_ag = _run_cli(["query", "--root", str(root), "--agent", "--no-cache"], key=key_str)
            self.assertEqual(r_ag.returncode, 0, r_ag.stderr)
            ag = json.loads(r_ag.stdout.strip())
            self.assertIn("Read AGENTS.md", ag["stats"]["hint"])

            # After adding a rule, doctor next_actions clears
            r_add = _run_cli(
                ["add-rule", "--root", str(root), "--tag", "news", "--pkg", "com.example.news", "--agent"],
                key=key_str,
            )
            self.assertEqual(r_add.returncode, 0, r_add.stderr)
            r_doc2 = _run_cli(["doctor", "--root", str(root), "--agent", "--no-cache"], key=key_str)
            self.assertEqual(r_doc2.returncode, 0, r_doc2.stderr)
            doc2 = json.loads(r_doc2.stdout.strip())["data"]
            self.assertEqual(doc2["next_actions"], [])


if __name__ == "__main__":
    unittest.main()
