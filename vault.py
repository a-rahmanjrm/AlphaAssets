"""
vault.py: opens every database, encrypted when this machine has a key.

Without a key it is plain SQLite, as before. With one, databases are SQLCipher files
(AES-256, every page authenticated): new ones are made encrypted, and one that is
still plain opens until `encrypt` converts it. Everything uses vault.connect() and
vault.sqlite3 (the matching module, for its error and Row classes).

The key is looked for in $WFA_KEY_FILE, then the systemd credential "wfa-key", then
/etc/alphaassets/key and /run/alphaassets/key. deploy/secure.sh sets this up.
WITHOUT THE KEY THE DATA CAN'T BE OPENED BY ANYONE. Keep a copy off the server.

    python3 vault.py newkey FILE       make a key (never replaces one)
    python3 vault.py encrypt FILE...   convert, compare every row, then replace. Stop the app first
    python3 vault.py decrypt FILE...   the way back
    python3 vault.py backups FOLDER    encrypt old backups and refresh their checksums
    python3 vault.py scan FOLDER...    list databases that are not encrypted (exit 1 if any)
"""

import base64
import hashlib
import json
import os
import secrets
import sqlite3 as _plain_sqlite
import sys
import tarfile
import tempfile
from pathlib import Path

MAGIC = b"SQLite format 3\x00"
LIBRARY = "/opt/alphaassets-lib"   # where deploy/secure.sh installs sqlcipher3
KEY_PLACES = ("/etc/alphaassets/key", "/run/alphaassets/key")


class KeyProblem(_plain_sqlite.DatabaseError):
    """An encrypted database and no key, or a key that can't be used."""


# ── The key ──────────────────────────────────────────────────────────────────

def key_text(key: bytes) -> str:
    """32 bytes as 14 groups of 4 letters. The last 3 bytes catch a typing mistake."""
    text = base64.b32encode(key + hashlib.sha256(key).digest()[:3]).decode()
    return "-".join(text[i:i + 4] for i in range(0, len(text), 4))


def parse_key(text: str) -> bytes:
    letters = "".join(c for c in text.upper() if c.isalnum())
    try:
        raw = base64.b32decode(letters)
    except ValueError:
        raw = b""
    if len(raw) != 35 or hashlib.sha256(raw[:32]).digest()[:3] != raw[32:]:
        raise KeyProblem("That is not a complete AlphaAssets key. Check it for a typing mistake.")
    return raw[:32]


def _find_key() -> bytes | None:
    named = os.environ.get("WFA_KEY_FILE", "").strip()
    credentials = os.environ.get("CREDENTIALS_DIRECTORY", "")
    places = [named] if named else [os.path.join(credentials, "wfa-key")] * bool(credentials) + list(KEY_PLACES)
    for place in places:
        try:
            with open(place, encoding="ascii") as fh:
                return parse_key(fh.read())
        except (FileNotFoundError, NotADirectoryError, PermissionError):
            if named:
                raise KeyProblem(f"The key file {named} can't be read") from None
    return None


def _library():
    try:
        import sqlcipher3
    except ImportError:
        if LIBRARY not in sys.path:
            sys.path.append(LIBRARY)
        try:
            import sqlcipher3
        except ImportError as exc:
            raise KeyProblem("There is a key, but sqlcipher3 isn't installed for this Python. "
                             "Run deploy/secure.sh again.") from exc
    return sqlcipher3


KEY = _find_key()
sqlite3 = _library() if KEY else _plain_sqlite


# ── Opening databases ────────────────────────────────────────────────────────

def is_plain(path) -> bool:
    """An ordinary SQLite file that anyone can read?"""
    try:
        with open(path, "rb") as fh:
            return fh.read(16) == MAGIC
    except OSError:
        return False


def connect(path, read_only: bool = False, plain: bool = False, **options):
    """Open a database. A new one is encrypted if there is a key, unless *plain*."""
    path = os.fspath(path)
    memory = path == ":memory:"
    there = not memory and os.path.exists(path) and os.path.getsize(path) > 0
    if there:
        plain = is_plain(path)
        if not plain and KEY is None:
            raise KeyProblem(f"{os.path.basename(path)} is encrypted (or damaged), and there is no key here to open it")
    if read_only:
        conn = sqlite3.connect(Path(path).resolve().as_uri() + "?mode=ro", uri=True, **options)
    else:
        conn = sqlite3.connect(path, **options)
    if KEY and not plain and not memory:
        conn.execute(f"PRAGMA key = \"x'{KEY.hex()}'\"")
        conn.execute("PRAGMA cipher_memory_security = OFF")   # the default; said so nobody wonders
    return conn


def copy_as(source, target, encrypted: bool) -> None:
    """Write a copy of *source* to the new file *target*, encrypted or not."""
    if os.path.exists(target):
        raise FileExistsError(target)
    conn = connect(source)
    try:
        if KEY is None:
            other = connect(target)
            try:
                conn.backup(other)
            finally:
                other.close()
            return
        conn.execute("PRAGMA query_only = OFF")
        version = conn.execute("PRAGMA user_version").fetchone()[0]
        key = f"x'{KEY.hex()}'" if encrypted else ""
        conn.execute("ATTACH DATABASE ? AS target KEY \"%s\"" % key if key else "ATTACH DATABASE ? AS target KEY ''",
                     (os.fspath(target),))
        conn.execute("SELECT sqlcipher_export('target')")
        conn.execute(f"PRAGMA target.user_version = {int(version)}")
        conn.commit()
        conn.execute("DETACH DATABASE target")
    finally:
        conn.close()


def fingerprint(path) -> dict:
    """{table: (rows, hash of every value)} plus the schema; raises if damaged."""
    conn = connect(path, read_only=True)
    try:
        result = conn.execute("PRAGMA integrity_check").fetchone()[0]
        if result != "ok":
            raise _plain_sqlite.DatabaseError(f"{path} is damaged: {result}")
        if KEY and not is_plain(path) and (bad := conn.execute("PRAGMA cipher_integrity_check").fetchall()):
            raise _plain_sqlite.DatabaseError(f"{path} was changed or damaged: {bad[0][0]}")
        found = {"": sorted(map(repr, conn.execute("SELECT type, name, sql FROM sqlite_master").fetchall()))}
        for (table,) in conn.execute("SELECT name FROM sqlite_master WHERE type = 'table'").fetchall():
            digest, rows = hashlib.sha256(), 0
            for row in conn.execute('SELECT * FROM "%s"' % table.replace('"', '""')):
                digest.update(repr(tuple(row)).encode("utf-8", "surrogatepass"))
                rows += 1
            found[table] = (rows, digest.hexdigest())
        return found
    finally:
        conn.close()


# ── Converting files ─────────────────────────────────────────────────────────

def _sync(path) -> None:
    fd = os.open(path, os.O_RDONLY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def wipe(path: Path) -> None:
    """Overwrite, then delete. On a hard disk that leaves nothing to recover; an SSD
    or a journal may still hold old pieces, which only encrypting the disk prevents."""
    size = path.stat().st_size
    with open(path, "r+b") as fh:
        for _ in range(0, size, 1 << 20):
            fh.write(b"\0" * (1 << 20))
        fh.flush()
        os.fsync(fh.fileno())
    path.unlink()


def convert(path: Path, encrypted: bool) -> bool:
    """Replace a database by its encrypted (or plain) form. False if it already is.
    The original is replaced only after every row of the new one compared equal, so
    a power cut leaves one whole database or the other."""
    path = Path(path)
    if KEY is None:
        raise KeyProblem("There is no key on this machine. Make one first.")
    old = path.with_name(path.name + ".old-form")
    if path.stat().st_size == 0 or is_plain(path) != encrypted:
        if old.exists():   # the power went between replacing and wiping
            fingerprint(path)
            wipe(old)
        return False
    conn = connect(path)   # finishes anything a crash left half done
    try:
        conn.execute("BEGIN EXCLUSIVE")
        conn.rollback()
        conn.execute("PRAGMA journal_mode = DELETE").fetchone()
    finally:
        conn.close()
    before = fingerprint(path)
    info, new = path.stat(), path.with_name(path.name + ".converting")
    new.unlink(missing_ok=True)
    try:
        copy_as(path, new, encrypted)
        if is_plain(new) == encrypted or fingerprint(new) != before:
            raise _plain_sqlite.DatabaseError(f"The converted copy of {path} is not the same. The original was kept.")
        os.chmod(new, info.st_mode & 0o777)
        if hasattr(os, "chown"):
            os.chown(new, info.st_uid, info.st_gid)
        _sync(new)
        old.unlink(missing_ok=True)
        os.link(path, old)
        os.replace(new, path)
        _sync(path.parent)
        wipe(old)
    finally:
        new.unlink(missing_ok=True)
    return True


def convert_backups(folder: Path) -> int:
    """Encrypt every database under a backups folder, and inside its .tar.gz files."""
    done = 0
    for left in list(folder.rglob("*.old-form")) + list(folder.rglob("*.converting")):
        wipe(left)
    for path in sorted(p for p in folder.rglob("*") if p.is_file() and not p.is_symlink() and is_plain(p)):
        done += convert(path, True)
    for archive in sorted(folder.rglob("*.tar.gz")):
        with tempfile.TemporaryDirectory(dir=folder) as tmp:
            with tarfile.open(archive) as tar:
                tar.extractall(tmp, **({"filter": "data"} if hasattr(tarfile, "data_filter") else {}))
            plain = [p for p in Path(tmp).rglob("*") if p.is_file() and is_plain(p)]
            if not plain:
                continue
            for path in plain:
                done += convert(path, True)
            new = archive.with_name(archive.name + ".converting")
            with tarfile.open(new, "w:gz") as tar:
                for item in sorted(Path(tmp).iterdir()):
                    tar.add(item, item.name)
            os.chmod(new, 0o600)
            _sync(new)
            old = archive.with_name(archive.name + ".old-form")
            os.link(archive, old)
            os.replace(new, archive)
            wipe(old)
    for manifest in folder.rglob("manifest.json"):   # backup.py checks these
        entries = json.loads(manifest.read_text(encoding="utf-8"))
        for name, entry in entries.items():
            if (manifest.parent / name).is_file():
                entry["sha256"] = hashlib.sha256((manifest.parent / name).read_bytes()).hexdigest()
        new = manifest.with_name("manifest.new")
        new.write_text(json.dumps(entries, indent=1), encoding="utf-8")
        os.replace(new, manifest)
    return done


def scan(folder: Path) -> list[Path]:
    found = []
    for path in folder.rglob("*"):
        try:
            if path.is_file() and not path.is_symlink() and is_plain(path):
                found.append(path)
            elif path.name.endswith((".tar.gz", ".tgz")):
                with tarfile.open(path) as tar:
                    if any(m.isfile() and (tar.extractfile(m).read(16) == MAGIC) for m in tar):
                        found.append(path)
        except (OSError, tarfile.TarError):
            continue
    return sorted(found)


def main(args: list[str]) -> int:
    if len(args) < 2 or args[0] not in ("newkey", "encrypt", "decrypt", "backups", "scan"):
        print(__doc__)
        return 2
    command, paths = args[0], [Path(a) for a in args[1:]]
    os.umask(0o077)
    try:
        if command == "newkey":
            fd = os.open(paths[0], os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(fd, "w", encoding="ascii") as fh:
                fh.write(key_text(secrets.token_bytes(32)) + "\n")
                fh.flush()
                os.fsync(fh.fileno())
        elif command in ("encrypt", "decrypt"):
            for path in paths:
                changed = convert(path, command == "encrypt")
                print(f"{path}: {command + 'ed, every row compared' if changed else 'already ' + command + 'ed'}")
        elif command == "backups":
            print(f"{convert_backups(paths[0])} old backup files encrypted")
        else:
            found = [f for folder in paths for f in scan(folder)]
            print("\n".join(f"NOT ENCRYPTED: {f}" for f in found) or "Every database found is encrypted.")
            return 1 if found else 0
    except (OSError, ValueError, tarfile.TarError, _plain_sqlite.Error, sqlite3.Error) as exc:
        wrong = "file is not a database" in str(exc)
        print("Problem:", "the key on this machine doesn't open that file, or the file is damaged" if wrong else exc, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
