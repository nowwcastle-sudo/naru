"""Sync curated Naru project documents to Gemini NotebookLM and prune stale duplicates.

Usage:
    python tools/notebooklm_sync.py [--dry-run]
"""
from __future__ import annotations

import argparse
import json
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CONFIG_PATH = ROOT / ".notebooklm.json"


def run_nlm(*args: str) -> str:
    proc = subprocess.run(
        ["nlm", *args],
        capture_output=True,
        text=True,
        encoding="utf-8",
        check=True,
    )
    return proc.stdout


def load_config() -> dict:
    if not CONFIG_PATH.is_file():
        raise SystemExit(f"Missing {CONFIG_PATH}; create it with notebook_id first.")
    return json.loads(CONFIG_PATH.read_text(encoding="utf-8"))


def list_sources(notebook_id: str) -> list[dict]:
    out = run_nlm("source", "list", notebook_id, "--json")
    data = json.loads(out)
    if isinstance(data, list):
        return data
    return data.get("sources", [])


def sync(dry_run: bool = False) -> int:
    cfg = load_config()
    notebook_id = cfg["notebook_id"]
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
        current = list_sources(notebook_id)
    except (FileNotFoundError, subprocess.CalledProcessError) as exc:
        print(f"nlm CLI unavailable or failed ({exc}); use gemini-notebook-mcp directly.", file=sys.stderr)
        return 2

    managed_titles = {p.name for p in existing_files}
    stale_ids = [
        src["id"]
        for src in current
        if src.get("id") and src.get("title") in managed_titles
    ]
    for path in existing_files:
        print(f"Uploading {path.relative_to(ROOT).as_posix()}...")
        run_nlm("source", "add", notebook_id, "--file", str(path), "--wait")

    for src_id in stale_ids:
        print(f"Pruning superseded source {src_id}...")
        run_nlm("source", "delete", src_id, "--confirm")

    print("Sync complete.")
    return 0


def main() -> None:
    parser = argparse.ArgumentParser(description="Sync Naru docs to NotebookLM")
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args()
    raise SystemExit(sync(dry_run=args.dry_run))


if __name__ == "__main__":
    main()
