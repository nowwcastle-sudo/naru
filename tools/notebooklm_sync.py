"""Sync curated Naru project documents to Gemini NotebookLM and prune stale duplicates.

Usage:
    python tools/notebooklm_sync.py [--dry-run]
"""
from __future__ import annotations

import argparse
import json
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CONFIG_PATH = ROOT / ".notebooklm.json"


def _resolve_nlm() -> str:
    nlm_path = shutil.which("nlm")
    if not nlm_path:
        raise FileNotFoundError("nlm CLI not found on PATH")
    return nlm_path


def run_nlm(nlm_bin: str, *args: str) -> str:
    proc = subprocess.run(
        [nlm_bin, *args],
        capture_output=True,
        text=True,
        encoding="utf-8",
        check=True,
    )
    return proc.stdout


def load_config() -> dict:
    if not CONFIG_PATH.is_file():
        raise SystemExit(f"Missing {CONFIG_PATH}; create it with notebook_id first.")
    try:
        cfg = json.loads(CONFIG_PATH.read_text(encoding="utf-8"))
    except json.JSONDecodeError as exc:
        raise SystemExit(f"Invalid JSON in {CONFIG_PATH}: {exc}") from exc
    if not isinstance(cfg, dict):
        raise SystemExit(f"Invalid config in {CONFIG_PATH}: expected JSON object.")
    notebook_id = cfg.get("notebook_id")
    if not isinstance(notebook_id, str) or not notebook_id.strip():
        raise SystemExit(f"Invalid config in {CONFIG_PATH}: missing non-empty notebook_id.")
    managed = cfg.get("managed_sources", [])
    if not isinstance(managed, list) or not all(isinstance(x, str) and x.strip() for x in managed):
        raise SystemExit(f"Invalid config in {CONFIG_PATH}: managed_sources must be a list of strings.")
    seen_names: dict[str, str] = {}
    for rel in managed:
        name = Path(rel).name
        if name in seen_names and seen_names[name] != rel:
            raise SystemExit(f"Duplicate basename {name!r} in managed_sources: {seen_names[name]} vs {rel}")
        seen_names[name] = rel
    return cfg


def list_sources(nlm_bin: str, notebook_id: str) -> list[dict]:
    out = run_nlm(nlm_bin, "source", "list", notebook_id, "--json")
    data = json.loads(out)
    if isinstance(data, list):
        return [s for s in data if isinstance(s, dict)]
    if isinstance(data, dict):
        sources = data.get("sources", [])
        return [s for s in sources if isinstance(s, dict)] if isinstance(sources, list) else []
    return []


def sync(dry_run: bool = False) -> int:
    cfg = load_config()
    notebook_id = cfg["notebook_id"].strip()
    managed_rel: list[str] = cfg.get("managed_sources", [])
    existing_files = [ROOT / rel for rel in managed_rel if (ROOT / rel).is_file()]
    if not existing_files:
        print("No managed source files exist yet; nothing to sync.")
        return 0

    print(f"Notebook: {cfg.get('title', '')} ({notebook_id})")
    print(f"Managed files ({len(existing_files)}): {[p.relative_to(ROOT).as_posix() for p in existing_files]}")
    if dry_run:
        print("Dry run complete.")
        return 0

    try:
        nlm_bin = _resolve_nlm()
        current = list_sources(nlm_bin, notebook_id)
    except (FileNotFoundError, subprocess.CalledProcessError, json.JSONDecodeError) as exc:
        print(f"nlm CLI unavailable or failed ({exc}); use gemini-notebook-mcp directly.", file=sys.stderr)
        return 2

    stale_by_title: dict[str, list[str]] = {}
    for src in current:
        sid = src.get("id")
        title = src.get("title")
        if sid and title:
            stale_by_title.setdefault(title, []).append(sid)

    failures = 0
    for path in existing_files:
        rel_posix = path.relative_to(ROOT).as_posix()
        print(f"Uploading {rel_posix}...")
        try:
            run_nlm(nlm_bin, "source", "add", notebook_id, "--file", str(path), "--wait")
        except subprocess.CalledProcessError as exc:
            detail = (exc.stderr or exc.stdout or "").strip()[:240]
            print(f"Failed uploading {rel_posix} (rc={exc.returncode}): {detail}", file=sys.stderr)
            failures += 1
            continue

        for src_id in stale_by_title.get(path.name, []):
            print(f"Pruning superseded source {src_id} ({path.name})...")
            try:
                run_nlm(nlm_bin, "source", "delete", src_id, "--confirm")
            except subprocess.CalledProcessError as exc:
                detail = (exc.stderr or exc.stdout or "").strip()[:240]
                print(f"Warning: failed pruning {src_id}: {detail}", file=sys.stderr)
                failures += 1

    if failures:
        print(f"Sync finished with {failures} error(s).", file=sys.stderr)
        return 1
    print("Sync complete.")
    return 0


def main() -> None:
    parser = argparse.ArgumentParser(description="Sync Naru docs to NotebookLM")
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args()
    raise SystemExit(sync(dry_run=args.dry_run))


if __name__ == "__main__":
    main()
