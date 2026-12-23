"""
rehearse.py: try this version on a COPY of real data before going live.

    python3 deploy/rehearse.py --backup FOLDER [--old-code DIR]

FOLDER is a folder made by backup.py. Nothing outside a temporary folder is
written. It checks that every database opens and upgrades, that no existing row
is lost, that every page answers for every active user, and shows "Free to
spend" per database before and after. Exit code 0 = safe to go live.
"""
import argparse
import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

NEW_CODE = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(NEW_CODE))
import vault   # noqa: E402
# Rows these tables lose or gain on purpose during an upgrade.
MAY_SHRINK = {"sqlite_sequence"}


def lay_out(backup: Path, code: Path, root: Path) -> Path:
    """<root>/WFA = the code, with the copied databases next to it, all paths inside root."""
    shutil.copytree(code, root / "WFA", ignore=shutil.ignore_patterns(".git", "android", "__pycache__", ".venv", "venv"))
    for item in ("auth.db", "finance.db"):
        if (backup / item).exists():
            shutil.copy2(backup / item, root / item)
    (root / "workspaces").mkdir()
    for f in (backup / "workspaces").glob("*.db"):
        shutil.copy2(f, root / "workspaces" / f.name)
    conn = vault.connect(root / "auth.db")
    for ws_id, stored in conn.execute("SELECT id, db_file FROM workspaces").fetchall():
        name = stored.replace("\\", "/").rsplit("/", 1)[-1]
        target = root / name if name == "finance.db" else root / "workspaces" / name
        conn.execute("UPDATE workspaces SET db_file = ? WHERE id = ?", (str(target), ws_id))
    conn.commit()
    outside = [r[0] for r in conn.execute("SELECT db_file FROM workspaces") if not r[0].startswith(str(root))]
    conn.close()
    assert not outside, "a path points outside the rehearsal folder"
    return root / "WFA"


def counts(root: Path) -> dict:
    found = {}
    for f in [root / "auth.db", root / "finance.db", *(root / "workspaces").glob("*.db")]:
        if not f.exists():
            continue
        conn = vault.connect(f)
        for (t,) in conn.execute("SELECT name FROM sqlite_master WHERE type='table'").fetchall():
            found[f"{f.name}:{t}"] = conn.execute('SELECT COUNT(*) FROM "%s"' % t).fetchone()[0]
        conn.close()
    return found


FREE = """
import json, sqlite3, os, sys
sys.path.insert(0, os.getcwd())
try:
    from vault import connect
except ImportError:   # a version from before encryption
    connect = sqlite3.connect
from db_manager import DatabaseManager
out = {}
for ws_id, path in connect("../auth.db").execute("SELECT id, db_file FROM workspaces").fetchall():
    if not os.path.exists(path):
        out[ws_id] = "no file"
        continue
    try:
        out[ws_id] = DatabaseManager(path).get_discretionary_balance()["discretionary"]
    except Exception as e:
        out[ws_id] = f"ERROR {type(e).__name__}"
print("RESULT" + json.dumps(out))
"""

PAGES = """
import json, os, sys, traceback
sys.path.insert(0, os.getcwd())
import app as wfa
from features import accounts_auth
assert os.path.realpath(wfa.DATA_DIR) == os.path.realpath(".."), wfa.DATA_DIR
bad, seen = [], 0
rules = sorted({r.rule for r in wfa.app.url_map.iter_rules() if "GET" in r.methods and not r.arguments
                and not r.rule.startswith(("/static", "/logout", "/api/export"))})
for user in wfa.auth.list_users():
    row = wfa.auth.get_user(user["id"])
    if row["status"] != "active":
        continue
    wfa.auth.accept_terms(user["id"], accounts_auth.TERMS_VERSION)
    for ws in wfa.auth.list_workspaces_for(user["id"]):
        wfa.auth.set_active_workspace(user["id"], ws["id"])
        client = wfa.app.test_client()
        with client.session_transaction() as s:
            s["sid"] = wfa.auth.start_session(user["id"], "rehearsal")
        for rule in rules:
            seen += 1
            code = client.get(rule).status_code
            if code >= 500:
                bad.append(f"{rule} user {user['id']} database {ws['id']}: {code}")
print("RESULT" + json.dumps({"seen": seen, "bad": bad, "roles": [[u["id"], wfa.auth.get_user(u["id"])["role"]] for u in wfa.auth.list_users()]}))
"""


def run(code: str, cwd: Path) -> dict:
    env = {**os.environ, "WFA_SECRET_KEY": "rehearsal-only", "WFA_LLM_URL": "", "WFA_SMS_WORKER": "0", "WFA_FX": "0",
           "PYTHONDONTWRITEBYTECODE": "1"}
    done = subprocess.run([sys.executable, "-c", code], cwd=cwd, env=env, capture_output=True, text=True, timeout=1500)
    for line in reversed(done.stdout.splitlines()):
        if line.startswith("RESULT"):
            if "Traceback" in done.stderr:
                print(done.stderr[-3000:])
            return json.loads(line[6:])
    print(done.stdout[-2000:], done.stderr[-4000:])
    raise SystemExit("REHEARSAL FAILED: the app didn't start on the copied data. Nothing live was changed.")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--backup", type=Path, required=True)
    parser.add_argument("--old-code", type=Path)
    args = parser.parse_args()
    problems = []
    with tempfile.TemporaryDirectory(prefix="wfa-rehearsal-") as tmp:
        os.chmod(tmp, 0o700)
        old = {}
        if args.old_code:
            (Path(tmp) / "old").mkdir()
            old = run(FREE, lay_out(args.backup, args.old_code, Path(tmp) / "old"))
        root = Path(tmp) / "new"
        root.mkdir()
        wfa = lay_out(args.backup, NEW_CODE, root)
        before = counts(root)
        new = run(FREE, wfa)
        pages = run(PAGES, wfa)
        after = counts(root)
    for table, n in before.items():
        if after.get(table, 0) < n and table.split(":")[1] not in MAY_SHRINK:
            problems.append(f"{table} had {n} rows and has {after.get(table, 0)}")
    problems += pages["bad"]
    print("Free to spend, per database (before -> after):")
    for ws_id, value in new.items():
        was = old.get(ws_id, "?")
        print(f"  database {ws_id}: {was} -> {value}" + ("" if was == value or was == "?" else "   CHANGED"))
        if isinstance(value, str) and value.startswith("ERROR") and not str(was).startswith("ERROR"):
            problems.append(f"database {ws_id} no longer opens")
    print("Roles (user id, role):", pages["roles"])
    print(f"Pages checked: {pages['seen']}")
    if problems:
        print("PROBLEMS:", *problems, sep="\n  ")
        return 1
    print("REHEARSAL PASSED")
    return 0


if __name__ == "__main__":
    sys.exit(main())
