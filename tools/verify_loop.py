#!/usr/bin/env python3
from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MANIFEST_PATH = ROOT / "spec_manifest.json"
CONTRACT_PATH = ROOT / "contracts" / "naru_contract.json"
RECEIPT_PATH = ROOT / ".sdlc-automate" / "verify-receipt.json"
SRC_PKG = ROOT / "src" / "io" / "github" / "nowwcastle" / "naru"
TEST_PKG = ROOT / "test" / "io" / "github" / "nowwcastle" / "naru"
DRIVE_KIT = ROOT / "drive_kit"
JDK_EXE = "javac.exe" if os.name == "nt" else "javac"
JAVA_EXE = "java.exe" if os.name == "nt" else "java"


def sha256_file(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def find_jdk() -> tuple[Path, Path]:
    cands: list[Path] = []
    if os.environ.get("JAVA_HOME"):
        cands.append(Path(os.environ["JAVA_HOME"]) / "bin")
    which_jc = shutil.which("javac")
    if which_jc:
        cands.append(Path(which_jc).parent)
    if os.name == "nt":
        for base in (Path(r"C:\Program Files\Microsoft"), Path(r"C:\Program Files\Eclipse Adoptium")):
            if base.is_dir():
                for child in sorted(base.iterdir(), reverse=True):
                    cands.append(child / "bin")
    for b in cands:
        jc, jv = b / JDK_EXE, b / JAVA_EXE
        if jc.is_file() and jv.is_file():
            return jc, jv
    raise RuntimeError("JDK (javac/java) not found; hard-fail (zero skip allowed)")


def git_tree_sha() -> str:
    p = subprocess.run(["git", "-C", str(ROOT), "write-tree"], capture_output=True, text=True)
    if p.returncode == 0 and p.stdout.strip():
        return p.stdout.strip()
    h = hashlib.sha256()
    for path in sorted(ROOT.rglob("*")):
        if not path.is_file() or any(x in path.parts for x in (".git", "build", ".sdlc-automate", "__pycache__")):
            continue
        h.update(path.relative_to(ROOT).as_posix().encode("utf-8"))
        h.update(b"\0")
        h.update(path.read_bytes())
    return h.hexdigest()


def check_budgets_and_contract(manifest: dict) -> list[str]:
    errors: list[str] = []
    for rel, max_lines in manifest.get("file_budgets", {}).items():
        p = ROOT / rel
        if p.is_file():
            lines = len(p.read_text(encoding="utf-8").splitlines())
            if lines > max_lines:
                errors.append(f"BUDGET_EXCEEDED: {rel} has {lines} lines > {max_lines}")
    if not CONTRACT_PATH.is_file():
        errors.append("MISSING_CONTRACT: contracts/naru_contract.json")
        return errors
    contract = json.loads(CONTRACT_PATH.read_text(encoding="utf-8"))
    crypto_java = (SRC_PKG / "Crypto.java").read_text(encoding="utf-8")
    naru_read = (DRIVE_KIT / "tools" / "naru_read.py").read_text(encoding="utf-8")
    if contract["blob_magic"] not in crypto_java or contract["blob_magic"] not in naru_read:
        errors.append("CONTRACT_DRIFT: blob_magic mismatch across Java/Python")
    if contract["key_prefix"] not in crypto_java or contract["key_prefix"] not in naru_read:
        errors.append("CONTRACT_DRIFT: key_prefix mismatch across Java/Python")
    chunk_s = str(contract["blob_chunk_size"])
    if chunk_s not in crypto_java.replace("_", "") or chunk_s not in naru_read.replace("_", ""):
        errors.append("CONTRACT_DRIFT: blob_chunk_size mismatch across Java/Python")
    return errors


def compile_and_run_java(manifest: dict, fix_dir: Path) -> tuple[int, list[str]]:
    javac, java = find_jdk()
    core_files = [SRC_PKG / name for name in manifest["pure_java_core"]]
    for extra in sorted(SRC_PKG.glob("*.java")):
        if extra.name in ("PhoneOverridesCodec.java", "SmsDedup.java", "ManifestCodec.java"):
            if extra not in core_files:
                core_files.append(extra)
    test_files = sorted(TEST_PKG.glob("*Test.java"))
    if not test_files:
        raise RuntimeError("No Java *Test.java files found")
    with tempfile.TemporaryDirectory() as td:
        cls = Path(td)
        cmd = [str(javac), "-encoding", "UTF-8", "-source", "8", "-target", "8", "-d", str(cls)]
        cmd += [str(p) for p in core_files + test_files]
        c = subprocess.run(cmd, cwd=ROOT, capture_output=True, text=True, encoding="utf-8", errors="replace")
        if c.returncode != 0:
            raise RuntimeError(f"javac failed:\n{c.stderr}")
        ran: list[str] = []
        for tf in test_files:
            fqcn = f"io.github.nowwcastle.naru.{tf.stem}"
            r = subprocess.run(
                [str(java), "-ea", f"-Dnaru.interop.dir={fix_dir}", "-cp", str(cls), fqcn],
                cwd=ROOT, capture_output=True, text=True, encoding="utf-8", errors="replace",
            )
            if r.returncode != 0:
                raise RuntimeError(f"{fqcn} failed:\n{r.stdout}\n{r.stderr}")
            ran.append(fqcn)
        return len(ran), ran


def run_python_tests(fix_dir: Path) -> tuple[int, int, str]:
    env = os.environ.copy()
    env["NARU_JAVA_FIXTURE_DIR"] = str(fix_dir)
    p = subprocess.run(
        [sys.executable, "-m", "unittest", "discover", "-s", "tests", "-v"],
        cwd=ROOT, env=env, capture_output=True, text=True, encoding="utf-8", errors="replace",
    )
    out = p.stdout + p.stderr
    if p.returncode != 0:
        raise RuntimeError(f"Python unittest failed:\n{out}")
    if "skipped=" in out:
        raise RuntimeError(f"Skipped tests are forbidden in strict verify loop:\n{out}")
    import re
    m = re.search(r"Ran (\d+) tests", out)
    count = int(m.group(1)) if m else 0
    if count <= 0:
        raise RuntimeError("Zero Python tests executed")
    return count, 0, out


def check_apks() -> dict[str, str]:
    hashes: dict[str, str] = {}
    kit_files = {p.relative_to(DRIVE_KIT).as_posix(): p.read_bytes() for p in DRIVE_KIT.rglob("*") if p.is_file() and "__pycache__" not in p.parts and p.suffix not in (".pyc", ".pyo")}
    max_src_mtime = max(p.stat().st_mtime for f in (SRC_PKG, ROOT / "manifest", ROOT / "res", DRIVE_KIT) if f.is_dir() for p in f.rglob("*") if p.is_file() and "__pycache__" not in p.parts and p.suffix not in (".pyc", ".pyo"))
    for variant in ("core", "full"):
        apk = ROOT / "build" / f"naru-{variant}.apk"
        if not apk.is_file():
            raise RuntimeError(f"Missing APK: {apk}")
        if apk.stat().st_mtime < max_src_mtime:
            raise RuntimeError(f"Stale APK: {apk.name} older than sources")
        with zipfile.ZipFile(apk) as zf:
            for info in zf.infolist():
                if "\\" in info.filename:
                    raise RuntimeError(f"Backslash ZIP entry in {apk.name}: {info.filename}")
            for rel, raw in kit_files.items():
                if b"\r\n" in raw:
                    raise RuntimeError(f"CRLF in drive_kit/{rel}")
                apk_raw = zf.read(f"assets/{rel}")
                if apk_raw != raw:
                    raise RuntimeError(f"Asset mismatch in {apk.name}: assets/{rel}")
        hashes[apk.name] = sha256_file(apk)
    return hashes


def run_mutations(manifest: dict) -> list[str]:
    killed: list[str] = []
    for inv in manifest.get("invariants", []):
        if inv.get("kind") != "mutation":
            continue
        with tempfile.TemporaryDirectory() as td:
            copy_root = Path(td) / "naru"
            shutil.copytree(ROOT / "drive_kit", copy_root / "drive_kit")
            shutil.copytree(ROOT / "tests", copy_root / "tests")
            target = copy_root / inv["file"]
            text = target.read_text(encoding="utf-8")
            if text.count(inv["anchor"]) != 1:
                raise RuntimeError(f"MUTATION_ANCHOR_INVALID ({inv['id']}): count={text.count(inv['anchor'])}")
            target.write_text(text.replace(inv["anchor"], inv["replace"], 1), encoding="utf-8")
            cmd = [sys.executable if x == "python" else x for x in inv["test_cmd"]]
            r = subprocess.run(cmd, cwd=copy_root, capture_output=True, text=True, encoding="utf-8", errors="replace")
            if r.returncode == 0:
                raise RuntimeError(f"MUTATION_SURVIVED ({inv['id']}): test passed despite fault injection")
            killed.append(inv["id"])
    return killed


def main() -> int:
    ap = argparse.ArgumentParser(description="Naru closed-loop verification runner")
    ap.add_argument("--strict", action="store_true", help="Fail on stale/missing APKs when checking release")
    ap.add_argument("--with-apks", action="store_true", help="Verify APK freshness and asset parity")
    ap.add_argument("--mutate", action="store_true", help="Run temp-copy mutation spot-checks")
    ap.add_argument("--check-receipt", action="store_true", help="Verify existing receipt matches current tree")
    args = ap.parse_args()

    tree_sha = git_tree_sha()
    if args.check_receipt:
        if not RECEIPT_PATH.is_file():
            print("FAIL: missing verify-receipt.json", file=sys.stderr)
            return 1
        rec = json.loads(RECEIPT_PATH.read_text(encoding="utf-8"))
        if rec.get("status") != "PASS" or rec.get("tree_sha") != tree_sha:
            print("FAIL: stale or failing verify-receipt.json", file=sys.stderr)
            return 1
        print(f"RECEIPT_VALID tree={tree_sha[:12]}")
        return 0

    manifest = json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))
    errors = check_budgets_and_contract(manifest)
    if errors:
        print("\n".join(errors), file=sys.stderr)
        return 1

    with tempfile.TemporaryDirectory() as fix_td:
        fix_dir = Path(fix_td)
        java_count, java_suites = compile_and_run_java(manifest, fix_dir)
        py_count, py_skipped, _ = run_python_tests(fix_dir)

    apk_hashes = check_apks() if (args.with_apks or args.strict) else {}
    mutations = run_mutations(manifest) if args.mutate else []

    RECEIPT_PATH.parent.mkdir(parents=True, exist_ok=True)
    receipt = {
        "version": 2,
        "status": "PASS",
        "tree_sha": tree_sha,
        "java_suites": java_suites,
        "java_count": java_count,
        "python_count": py_count,
        "skipped": py_skipped,
        "apk_sha256": apk_hashes,
        "mutations_killed": mutations,
    }
    RECEIPT_PATH.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8", newline="\n")
    print(
        f"VERIFY_LOOP PASS: java={java_count} suites, python={py_count} tests, "
        f"skipped=0, apks={len(apk_hashes)}, mutations={len(mutations)}, tree={tree_sha[:12]}"
    )
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as exc:
        print(f"VERIFY_LOOP FAIL: {exc}", file=sys.stderr)
        raise SystemExit(1)
