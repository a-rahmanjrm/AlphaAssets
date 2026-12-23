"""Encrypted databases. Skipped where sqlcipher3 isn't installed.

The rest of the suite can run encrypted too: WFA_KEY_FILE=<key> pytest tests
"""
import importlib.util
import json
import os
import sqlite3
import subprocess
import sys
import tarfile
import textwrap
from pathlib import Path

import pytest

REPO = Path(os.environ.get("WFA_SRC") or Path(__file__).resolve().parent.parent)
pytestmark = pytest.mark.skipif(importlib.util.find_spec("sqlcipher3") is None, reason="sqlcipher3 is not installed")
SECRET = "VerySecretSalary"


def tool(*args, key=None, ok=True, program="vault.py", **env):
    keep = {k: v for k, v in os.environ.items() if not k.startswith("WFA_")}
    r = subprocess.run([sys.executable, program, *map(str, args)], cwd=REPO, text=True, capture_output=True,
                       env={**keep, **({"WFA_KEY_FILE": str(key)} if key else {}), **env})
    assert (r.returncode == 0) == ok, r.stdout + r.stderr
    return r.stdout + r.stderr


@pytest.fixture
def key(tmp_path):
    tool("newkey", tmp_path / "key")
    return tmp_path / "key"


def make(path):
    conn = sqlite3.connect(path)
    conn.executescript(f"""CREATE TABLE a (id INTEGER PRIMARY KEY AUTOINCREMENT, t TEXT, n REAL, b BLOB);
        CREATE INDEX i ON a (t); CREATE TABLE w (k TEXT PRIMARY KEY, v) WITHOUT ROWID;
        INSERT INTO a (t, n, b) VALUES ('{SECRET}', 1.5, x'00ff'), ('مرتب', NULL, NULL); DELETE FROM a WHERE id = 2;
        INSERT INTO w VALUES ('x', 1); PRAGMA user_version = 7;""")
    conn.close()
    os.chmod(path, 0o640)
    return path


def test_there_and_back(tmp_path, key):
    db = make(tmp_path / "a.db")
    before = list(sqlite3.connect(db).iterdump())
    assert "NOT ENCRYPTED" in tool("scan", tmp_path, ok=False)
    tool("encrypt", db, key=key)
    raw = db.read_bytes()
    assert not raw.startswith(b"SQLite") and SECRET.encode() not in raw
    assert db.stat().st_mode & 0o777 == 0o640
    assert sorted(p.name for p in tmp_path.iterdir()) == ["a.db", "key"], "no plain copy is left"
    assert "already" in tool("encrypt", db, key=key)
    tool("scan", tmp_path)
    tool("decrypt", db, key=key)
    conn = sqlite3.connect(db)
    assert list(conn.iterdump()) == before and conn.execute("PRAGMA user_version").fetchone()[0] == 7


def test_wrong_or_missing_key(tmp_path, key):
    db = make(tmp_path / "a.db")
    tool("encrypt", db, key=key)
    before = db.read_bytes()
    tool("newkey", tmp_path / "other")
    assert "doesn't open" in tool("decrypt", db, key=tmp_path / "other", ok=False)
    assert "no key" in tool("decrypt", db, ok=False)
    assert "Problem" in tool("newkey", key, ok=False), "a key is never replaced"
    text = key.read_text()
    (tmp_path / "typo").write_text(("B" if text[0] == "A" else "A") + text[1:])
    r = subprocess.run([sys.executable, "vault.py", "scan", str(tmp_path)], cwd=REPO, capture_output=True, text=True,
                       env={**os.environ, "WFA_KEY_FILE": str(tmp_path / "typo")})
    assert r.returncode and "typing mistake" in r.stderr
    assert db.read_bytes() == before


def test_tampering_is_noticed(tmp_path, key):
    db = make(tmp_path / "a.db")
    tool("encrypt", db, key=key)
    raw = bytearray(db.read_bytes())
    raw[5000] ^= 1
    db.write_bytes(raw)
    tool("decrypt", db, key=key, ok=False)
    assert db.read_bytes() == bytes(raw)


@pytest.mark.parametrize("stop_at", ["os.replace", "wipe", "fingerprint"])
def test_power_cut(tmp_path, key, stop_at):
    db = make(tmp_path / "a.db")
    subprocess.run([sys.executable, "-c", textwrap.dedent(f"""
        import os, vault
        from pathlib import Path
        def cut(*a, **k): os._exit(9)
        {'os.replace' if stop_at == 'os.replace' else 'vault.' + stop_at} = cut
        vault.convert(Path({str(db)!r}), True)""")], cwd=REPO, env={**os.environ, "WFA_KEY_FILE": str(key)})
    tool("encrypt", db, key=key)   # carries on
    assert sorted(p.name for p in tmp_path.iterdir()) == ["a.db", "key"], "no readable copy is left"
    tool("decrypt", db, key=key)
    assert sqlite3.connect(db).execute("SELECT t FROM a").fetchone()[0] == SECRET


def test_backups(tmp_path, key):
    """Old backups are encrypted in place and still verify; new ones are encrypted."""
    data = tmp_path / "AlphaAssets"
    (data / "WFA").mkdir(parents=True), (data / "workspaces").mkdir()
    for name in ("backup.py", "vault.py"):
        (data / "WFA" / name).write_text((REPO / name).read_text())
    make(data / "finance.db")
    make(data / "workspaces" / "w.db")
    conn = sqlite3.connect(data / "auth.db")
    conn.execute("CREATE TABLE workspaces (id, db_file)")
    conn.execute("INSERT INTO workspaces VALUES (1, ?)", (str(data / "finance.db"),))
    conn.commit(), conn.close()
    program = str(data / "WFA" / "backup.py")
    tool(program=program)
    gone = tmp_path / "_deleted"
    gone.mkdir(), make(gone / "d.db")
    with tarfile.open(data / "backups" / "deleted-databases.tar.gz", "w:gz") as tar:
        tar.add(gone, "_deleted")
    assert len(tool("scan", data / "backups", ok=False).splitlines()) == 4
    assert "4 old" in tool("backups", data / "backups", key=key)
    tool("scan", data / "backups")
    assert "3 databases" in tool("--verify", key=key, program=program)
    tool("encrypt", data / "auth.db", data / "finance.db", data / "workspaces" / "w.db", key=key)
    assert "no key" in tool("--dest", tmp_path / "b2", program=program, ok=False)
    tool("--dest", tmp_path / "b2", key=key, program=program)
    tool("scan", tmp_path / "b2")
    folder = next((tmp_path / "b2").iterdir())
    assert json.loads((folder / "manifest.json").read_text())["finance.db"]["rows"] == {"a": 1, "w": 1}


def test_the_app_encrypted(tmp_path, key):
    """The app makes encrypted databases, exports readable ones, and won't start without the key."""
    import shutil
    code = tmp_path / "AlphaAssets" / "WFA"
    shutil.copytree(REPO, code, ignore=shutil.ignore_patterns(".git", "android", "docs", "tests", "__pycache__", "*.db"))
    script = textwrap.dedent("""
        import io, sqlite3, zipfile, app
        c = app.app.test_client()
        c.post('/login', data=dict(username='admin', password='pw'))
        made = c.post('/api/accounts', json={'name': 'VerySecretSalary', 'kind': 'bank', 'type': 'bank', 'balance': 5}).get_json()
        assert made.get('id') or made.get('ok'), made
        z = zipfile.ZipFile(io.BytesIO(c.get('/api/account/export').data))
        name = next(n for n in z.namelist() if n.endswith('data.db'))
        open('../out.db', 'wb').write(z.read(name))
        assert sqlite3.connect('../out.db').execute("SELECT COUNT(*) FROM accounts WHERE name = 'VerySecretSalary'").fetchone()[0] == 1
        assert 'are encrypted, so a stolen disk' in c.get('/privacy').text
        import os; os.remove('../out.db')
    """)
    env = {**{k: v for k, v in os.environ.items() if not k.startswith("WFA_")}, "WFA_ADMIN_PASSWORD": "pw", "WFA_FX": "0"}
    r = subprocess.run([sys.executable, "-c", script], cwd=code, env={**env, "WFA_KEY_FILE": str(key)}, capture_output=True, text=True)
    assert r.returncode == 0, r.stderr
    found = [p for p in code.parent.rglob("*.db")]
    assert len(found) >= 2 and not any(p.read_bytes().startswith(b"SQLite") or SECRET.encode() in p.read_bytes() for p in found)
    r = subprocess.run([sys.executable, "-c", "import app"], cwd=code, env=env, capture_output=True, text=True)
    assert r.returncode and "encrypted" in r.stderr
