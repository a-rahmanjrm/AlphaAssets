"""
backup.py
---------
Copies every WFA database into a dated folder, safely while the app is running
(SQLite's backup API), checks each copy, and keeps the newest 14 folders.

    python backup.py                 make a backup, check it, drop the oldest
    python backup.py --verify        check the newest backup (or: --verify FOLDER)
    options: --dest DIR   where backups go (default: $WFA_BACKUP_DIR, or a
                          "backups" folder next to WFA). Another disk is better.
             --keep N     how many to keep (default 14)

A folder holds auth.db, finance.db, workspaces/*.db and manifest.json. Deleted
databases (workspaces/_deleted) are left out on purpose, so that they really go.

To restore: stop the app, copy the files back over the originals, start the app.
Everyone may have to sign in again. The secret key file is not in the backup; the
app makes a new one if it is missing. Copies of encrypted databases are encrypted
with the same key, which is NOT in the backup: see vault.py.
Nightly on Linux (cron):  15 3 * * *  cd /opt/AlphaAssets/WFA && python3 backup.py
"""

import argparse
import hashlib
import json
import os
import re
import shutil
import sys
from datetime import datetime
from pathlib import Path

import vault
from vault import sqlite3

DATA_DIR = Path(__file__).resolve().parent.parent
KEEP = 14
STAMP = "%Y-%m-%d_%H%M%S"
FOLDER_RE = re.compile(r"\d{4}-\d\d-\d\d_\d{6}")
MANIFEST = "manifest.json"


def read_only(path: Path) -> sqlite3.Connection:
    return vault.connect(path, read_only=True, timeout=30)


def describe(path: Path) -> dict:
    """Checksum and row counts of a database; raises if SQLite finds it damaged."""
    conn = read_only(path)
    try:
        result = conn.execute("PRAGMA integrity_check").fetchone()[0]
        if result != "ok":
            raise ValueError(f"{path.name} is damaged: {result}")
        tables = [r[0] for r in conn.execute(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name")]
        rows = {t: conn.execute('SELECT COUNT(*) FROM "%s"' % t.replace('"', '""')).fetchone()[0] for t in tables}
    finally:
        conn.close()
    return {"sha256": hashlib.sha256(path.read_bytes()).hexdigest(), "rows": rows}


def sources(data_dir: Path) -> tuple[dict[str, Path], list[str]]:
    """{path inside the backup: live file}, and files auth.db names that are missing."""
    found = {name: data_dir / name for name in ("auth.db", "finance.db") if (data_dir / name).exists()}
    for path in sorted((data_dir / "workspaces").glob("*.db")):
        found[f"workspaces/{path.name}"] = path
    missing = []
    if "auth.db" in found:
        known = {p.resolve() for p in found.values()}
        conn = read_only(found["auth.db"])
        try:
            files = [Path(r[0]) for r in conn.execute("SELECT db_file FROM workspaces")]
        finally:
            conn.close()
        for path in files:
            if not path.exists():
                missing.append(str(path))
            elif path.resolve() not in known:   # a database kept in some other folder
                found[f"workspaces/{hashlib.sha256(str(path).encode()).hexdigest()[:8]}_{path.name}"] = path
    return found, missing


def backups(dest: Path) -> list[Path]:
    """Finished backups, oldest first. Nothing else in the folder is ever touched."""
    if not dest.is_dir():
        return []
    return sorted(p for p in dest.iterdir() if FOLDER_RE.fullmatch(p.name) and (p / MANIFEST).is_file())


def make_backup(data_dir: Path, dest: Path, keep: int = KEEP) -> Path:
    os.umask(0o077)   # only this OS user can read the copies
    found, missing = sources(data_dir)
    if not found:
        raise ValueError(f"No databases found in {data_dir}")
    for path in missing:
        print(f"Warning: a database is missing and was not backed up: {path}", file=sys.stderr)
    dest.mkdir(parents=True, exist_ok=True)
    final = dest / datetime.now().strftime(STAMP)
    if final.exists():
        raise ValueError(f"{final} already exists")
    partial = dest / f".partial-{final.name}"   # renamed only when complete and checked
    (partial / "workspaces").mkdir(parents=True)
    try:
        manifest = {}
        for name, path in found.items():
            source, copy = read_only(path), vault.connect(partial / name, plain=vault.is_plain(path))
            try:
                source.backup(copy)
            finally:
                copy.close()
                source.close()
            manifest[name] = {**describe(partial / name), "from": str(path)}
        (partial / MANIFEST).write_text(json.dumps(manifest, indent=1), encoding="utf-8")
        partial.rename(final)
    except BaseException:
        shutil.rmtree(partial, ignore_errors=True)
        raise
    for old in backups(dest)[:-max(keep, 1)]:
        shutil.rmtree(old)
    return final


def verify(folder: Path) -> int:
    """Check every file against the manifest. Returns how many; raises on a problem."""
    manifest = json.loads((folder / MANIFEST).read_text(encoding="utf-8"))
    for name, expected in manifest.items():
        actual = describe(folder / name)
        for what in ("sha256", "rows"):
            if actual[what] != expected[what]:
                raise ValueError(f"{name} changed since the backup was made ({what})")
    return len(manifest)


def main() -> int:
    parser = argparse.ArgumentParser(description="Back up the WFA databases.")
    parser.add_argument("--dest", type=Path, default=os.environ.get("WFA_BACKUP_DIR") or DATA_DIR / "backups")
    parser.add_argument("--keep", type=int, default=KEEP)
    parser.add_argument("--verify", nargs="?", const="newest", metavar="FOLDER")
    args = parser.parse_args()
    dest = Path(args.dest).resolve()
    code = Path(__file__).resolve().parent
    try:
        if args.verify:
            existing = backups(dest)
            if args.verify == "newest" and not existing:
                raise ValueError(f"No backups in {dest}")
            folder = existing[-1] if args.verify == "newest" else Path(args.verify)
            print(f"OK: {folder} ({verify(folder)} databases)")
        else:
            if dest == code or code in dest.parents:
                raise ValueError("Keep backups outside the WFA folder: it is a public git repository")
            folder = make_backup(DATA_DIR, dest, args.keep)
            print(f"Saved and checked: {folder} ({verify(folder)} databases, {len(backups(dest))} backups kept)")
    except (OSError, ValueError, sqlite3.Error) as exc:
        print(f"Backup problem: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
