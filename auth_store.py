"""
auth_store.py
-------------
Users, workspaces and workspace membership for the WFA web app.

Each workspace is one SQLite finance database (managed by DatabaseManager).
This store only records who can open which database file, plus everything about
the people themselves: roles, sign-in sessions, recovery codes, invitations,
SMS tokens and the counters that slow down password guessing.

Secrets (session ids, recovery codes, reset links, SMS tokens) are random and
stored only as SHA-256 hashes. Times that code compares are epoch seconds.
"""

import hashlib
import os
import secrets
import threading
import time
from contextlib import contextmanager
from typing import Any

from werkzeug.security import check_password_hash, generate_password_hash

import two_step
import vault
from vault import sqlite3

# The first admin is created only when the users table is empty (a brand-new
# install). No credentials live in the code: they come from WFA_ADMIN_USER and
# WFA_ADMIN_PASSWORD, or a random password is generated and printed once.
DEFAULT_ADMIN_USERNAME = "admin"

DEFAULT_MAX_WORKSPACES = 3
DAY = 86400
SESSION_IDLE = 31 * DAY        # signed out after this long without a visit
SESSION_MAX = 180 * DAY        # and after this long in any case
RESET_LINK_LIFE = DAY
INVITE_LIFE = 14 * DAY
RECOVERY_CODE_COUNT = 8
AUTH_LOG_LIFE = 365 * DAY
# terms_version of the owner created on a new install: they run the server and
# offer the terms, so there is nothing for them to accept. Not an acceptance.
TERMS_OPERATOR = "operator"
# No 0/O, 1/I/L: people copy recovery codes by hand.
_CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"


class WorkspaceLimitReached(Exception):
    """The person already owns as many databases as they may."""

    def __init__(self, owned: int, limit: int):
        super().__init__(f"{owned} of {limit}")
        self.owned, self.limit = owned, limit


def _sha(value: str) -> str:
    return hashlib.sha256(value.encode("utf-8", "replace")).hexdigest()


class AuthStore:
    """Manages the auth database (users, workspaces, members)."""

    def __init__(self, db_path: str):
        self.db_path = db_path
        self._connection: sqlite3.Connection | None = None
        self._lock = threading.Lock()   # the connection is shared by Flask's request threads
        self._initialize_schema()

    # ------------------------------------------------------------------
    # Connection helpers
    # ------------------------------------------------------------------

    def _get_connection(self) -> sqlite3.Connection:
        if self._connection is None:
            self._connection = vault.connect(self.db_path, check_same_thread=False)
            self._connection.row_factory = sqlite3.Row
            self._connection.execute("PRAGMA foreign_keys = ON")
            self._connection.execute("PRAGMA secure_delete = ON")   # deleted people leave no trace
        return self._connection

    @contextmanager
    def _transaction(self):
        """Several statements as one: nobody else reads or writes in between."""
        with self._lock:
            conn = self._get_connection()
            conn.execute("BEGIN IMMEDIATE")
            try:
                yield conn
            except BaseException:
                conn.rollback()
                raise
            conn.commit()

    def _execute(
        self, sql: str, params: tuple = (), *, fetch: str = "none"
    ) -> Any:
        """Execute *sql* with *params*; fetch options: 'none' | 'one' | 'all'."""
        with self._lock:
            conn = self._get_connection()
            try:
                cursor = conn.execute(sql, params)
            except sqlite3.Error:
                conn.rollback()   # or the next transaction can't begin
                raise
            conn.commit()
            if fetch == "one":
                return cursor.fetchone()
            if fetch == "all":
                return cursor.fetchall()
            return cursor.lastrowid

    def _initialize_schema(self) -> None:
        conn = self._get_connection()
        conn.executescript(
            """
            CREATE TABLE IF NOT EXISTS users (
                id                  INTEGER PRIMARY KEY AUTOINCREMENT,
                username            TEXT    NOT NULL UNIQUE COLLATE NOCASE,
                password_hash       TEXT    NOT NULL,
                is_admin            INTEGER NOT NULL DEFAULT 0,
                active_workspace_id INTEGER,
                created_at          TEXT    NOT NULL DEFAULT (DATETIME('now', 'localtime'))
            );
            CREATE TABLE IF NOT EXISTS workspaces (
                id          INTEGER PRIMARY KEY AUTOINCREMENT,
                name        TEXT    NOT NULL,
                db_file     TEXT    NOT NULL UNIQUE,
                owner_id    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                created_at  TEXT    NOT NULL DEFAULT (DATETIME('now', 'localtime'))
            );
            CREATE TABLE IF NOT EXISTS workspace_members (
                workspace_id INTEGER NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
                user_id      INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                role         TEXT    NOT NULL CHECK(role IN ('owner', 'member')),
                added_at     TEXT    NOT NULL DEFAULT (DATETIME('now', 'localtime')),
                PRIMARY KEY (workspace_id, user_id)
            );
            CREATE TABLE IF NOT EXISTS user_themes (
                id          INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id     INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                name        TEXT    NOT NULL,
                c1          TEXT    NOT NULL,
                c2          TEXT    NOT NULL,
                c3          TEXT    NOT NULL,
                created_at  TEXT    NOT NULL DEFAULT (DATETIME('now', 'localtime'))
            );
            """
        )
        user_cols = {row["name"] for row in conn.execute("PRAGMA table_info(users)").fetchall()}
        for col_name in ("theme", "nav_pins", "app_look"):
            if col_name not in user_cols:
                conn.execute(f"ALTER TABLE users ADD COLUMN {col_name} TEXT")
        # Life plan (backup and savings waterfall): opt-in per person, off by default.
        if "life_plan" not in user_cols:
            conn.execute("ALTER TABLE users ADD COLUMN life_plan INTEGER NOT NULL DEFAULT 0")
        # Whether the person sees bank interest as riba (1), doesn't (0) or was never asked
        # (NULL, treated as 1: what the app said before the question), and their language.
        if "riba_view" not in user_cols:
            conn.execute("ALTER TABLE users ADD COLUMN riba_view INTEGER")
        if "language" not in user_cols:
            conn.execute("ALTER TABLE users ADD COLUMN language TEXT")
        # Bank SMS tokens: the iPhone Shortcut or the Android app sends each CIB SMS
        # with one of these. One per person, database and device; only a hash is stored.
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS sms_tokens (
                id            INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id       INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                workspace_id  INTEGER NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
                token_hash    TEXT    NOT NULL UNIQUE,
                created_at    TEXT    NOT NULL DEFAULT (DATETIME('now', 'localtime')),
                last_used_at  TEXT
            )
            """
        )
        # One token per device kind ("shortcut" = iPhone, "android" = the Android app),
        # so connecting one phone doesn't cut off the other.
        token_cols = {row["name"] for row in conn.execute("PRAGMA table_info(sms_tokens)").fetchall()}
        if "device" not in token_cols:
            conn.execute("ALTER TABLE sms_tokens ADD COLUMN device TEXT NOT NULL DEFAULT 'shortcut'")
        self._migrate_accounts(conn, user_cols)
        conn.commit()

    @staticmethod
    def _migrate_accounts(conn: sqlite3.Connection, user_cols: set[str]) -> None:
        """Roles, approval, limits and terms on users, and the tables behind them.

        People who already had an account stay active and admins stay admins
        (ensure_owner() then picks the one owner). is_admin is kept in step with
        role, so an older version of the app can still read this file.
        """
        for name, ddl in (
            ("role", "TEXT NOT NULL DEFAULT 'user'"),            # owner | admin | user
            ("status", "TEXT NOT NULL DEFAULT 'active'"),        # pending | active | suspended
            ("max_workspaces", f"INTEGER NOT NULL DEFAULT {DEFAULT_MAX_WORKSPACES}"),
            ("terms_version", "TEXT"),
            ("terms_accepted_at", "TEXT"),
        ):
            if name not in user_cols:
                conn.execute(f"ALTER TABLE users ADD COLUMN {name} {ddl}")
                if name == "role":
                    conn.execute("UPDATE users SET role = 'admin' WHERE is_admin = 1")
        for statement in (
            "CREATE UNIQUE INDEX IF NOT EXISTS one_owner ON users(role) WHERE role = 'owner'",
            """CREATE TABLE IF NOT EXISTS sessions (
                id          INTEGER PRIMARY KEY AUTOINCREMENT,
                token_hash  TEXT    NOT NULL UNIQUE,
                user_id     INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                device      TEXT    NOT NULL DEFAULT '',
                created_at  INTEGER NOT NULL,
                last_seen   INTEGER NOT NULL
            )""",
            """CREATE TABLE IF NOT EXISTS recovery_codes (
                user_id     INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                code_hash   TEXT    NOT NULL,
                PRIMARY KEY (user_id, code_hash)
            )""",
            """CREATE TABLE IF NOT EXISTS reset_links (
                token_hash  TEXT    PRIMARY KEY,
                user_id     INTEGER NOT NULL UNIQUE REFERENCES users(id) ON DELETE CASCADE,
                expires_at  INTEGER NOT NULL
            )""",
            # user_id is NULL when nobody has that username; the sender isn't told.
            """CREATE TABLE IF NOT EXISTS workspace_invites (
                id            INTEGER PRIMARY KEY AUTOINCREMENT,
                workspace_id  INTEGER NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
                invitee_name  TEXT    NOT NULL COLLATE NOCASE,
                user_id       INTEGER REFERENCES users(id) ON DELETE SET NULL,
                invited_by    INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                created_at    INTEGER NOT NULL,
                UNIQUE (workspace_id, invitee_name)
            )""",
            """CREATE TABLE IF NOT EXISTS throttle (
                key_hash      TEXT    PRIMARY KEY,
                hits          INTEGER NOT NULL,
                first_at      REAL    NOT NULL,
                last_at       REAL    NOT NULL,
                locked_until  REAL    NOT NULL DEFAULT 0
            )""",
            """CREATE TABLE IF NOT EXISTS auth_log (
                id      INTEGER PRIMARY KEY AUTOINCREMENT,
                at      INTEGER NOT NULL,
                actor   TEXT    NOT NULL,
                action  TEXT    NOT NULL,
                target  TEXT    NOT NULL DEFAULT ''
            )""",
            "CREATE TABLE IF NOT EXISTS auth_meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
            # Two people who keep the same debts (features/shared_debts.py). Side a asked first.
            # b_ws and b_uid are empty until b said yes to something. blocked_by: 'a' or 'b'.
            """CREATE TABLE IF NOT EXISTS debt_links (
                id          INTEGER PRIMARY KEY AUTOINCREMENT,
                a_user      INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                a_ws        INTEGER NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
                a_uid       TEXT    NOT NULL,
                b_user      INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                b_ws        INTEGER REFERENCES workspaces(id) ON DELETE CASCADE,
                b_uid       TEXT,
                blocked_by  TEXT    NOT NULL DEFAULT '',
                created_at  INTEGER NOT NULL
            )""",
            # One amount between them. a_amount and b_amount: what it counts for on each side, in that
            # side's own currency, empty while it doesn't count there. ask: what one side (ask_by) waits
            # for the other to answer: new | delete | due | declined | due_no, or '' for nothing.
            """CREATE TABLE IF NOT EXISTS debt_entries (
                id          INTEGER PRIMARY KEY AUTOINCREMENT,
                link_id     INTEGER NOT NULL REFERENCES debt_links(id) ON DELETE CASCADE,
                giver       TEXT    NOT NULL,
                kind        TEXT    NOT NULL,
                amount      REAL    NOT NULL,
                currency    TEXT    NOT NULL,
                day         TEXT    NOT NULL,
                note        TEXT    NOT NULL DEFAULT '',
                due         TEXT    NOT NULL DEFAULT '',
                a_row       INTEGER,
                b_row       INTEGER,
                a_amount    REAL,
                b_amount    REAL,
                state       TEXT    NOT NULL DEFAULT 'waiting',
                ask         TEXT    NOT NULL DEFAULT '',
                ask_by      TEXT    NOT NULL DEFAULT '',
                ask_due     TEXT    NOT NULL DEFAULT '',
                asked_at    INTEGER NOT NULL,
                read_at     INTEGER,
                told_at     INTEGER,
                quiet_until INTEGER NOT NULL DEFAULT 0
            )""",
            "CREATE INDEX IF NOT EXISTS idx_debt_links_a ON debt_links(a_ws, a_uid)",
            "CREATE INDEX IF NOT EXISTS idx_debt_links_b ON debt_links(b_user)",
            "CREATE INDEX IF NOT EXISTS idx_debt_entries_link ON debt_entries(link_id)",
        ):
            conn.execute(statement)
        # Phone numbers (features/phones.py). phone_code: what the person sends by WhatsApp to show that
        # the number is theirs. Only confirmed numbers find people, so nobody can sit on someone else's.
        for name, ddl in (("phone", "TEXT"), ("phone_confirmed", "INTEGER NOT NULL DEFAULT 0"), ("phone_code", "TEXT"),
                          ("findable", "INTEGER NOT NULL DEFAULT 1")):
            if name not in user_cols:
                conn.execute(f"ALTER TABLE users ADD COLUMN {name} {ddl}")
        conn.execute("CREATE UNIQUE INDEX IF NOT EXISTS one_phone ON users(phone) WHERE phone_confirmed = 1")
        # Two-step sign-in: the secret in use, one being set up, and the last code's time step.
        for name, kind in (("totp_secret", "TEXT"), ("totp_pending", "TEXT"), ("totp_step", "INTEGER NOT NULL DEFAULT 0")):
            if name not in user_cols:
                conn.execute(f"ALTER TABLE users ADD COLUMN {name} {kind}")

    def ensure_owner(self, main_db_file: str) -> None:
        """Pick the one owner if there is none yet: whoever owns the Main database
        when they are an admin, otherwise the longest-standing admin."""
        if self._execute("SELECT 1 FROM users WHERE role = 'owner'", fetch="one"):
            return
        main = os.path.normcase(os.path.abspath(main_db_file))
        owners = {ws["owner_id"] for ws in self._execute("SELECT owner_id, db_file FROM workspaces", fetch="all")
                  if os.path.normcase(os.path.abspath(ws["db_file"])) == main}
        admins = [u["id"] for u in self._execute(
            "SELECT id FROM users WHERE role = 'admin' ORDER BY id", fetch="all")]
        chosen = next((uid for uid in admins if uid in owners), admins[0] if admins else None)
        if chosen is None:
            if self.user_count():
                print("[WFA] No admin account exists, so nobody can approve sign-ups.", flush=True)
            return
        self._execute("UPDATE users SET role = 'owner', is_admin = 1, status = 'active' WHERE id = ?", (chosen,))
        print(f"[WFA] '{self.get_user(chosen)['username']}' is now the owner of this server.", flush=True)

    def seed_admin(self, main_db_file: str) -> None:
        """Create the owner, holding *main_db_file*, if no users exist yet.

        Username: WFA_ADMIN_USER (default "admin"). Password: WFA_ADMIN_PASSWORD,
        or a random one printed to the console, to be changed on the Account page.
        """
        if self.user_count() > 0:
            return
        username = os.environ.get("WFA_ADMIN_USER", "").strip() or DEFAULT_ADMIN_USERNAME
        password = os.environ.get("WFA_ADMIN_PASSWORD", "")
        generated = not password
        if generated:
            password = secrets.token_urlsafe(12)
        user_id = self._execute(
            "INSERT INTO users (username, password_hash, is_admin, role, terms_version)"
            " VALUES (?, ?, 1, 'owner', ?)",
            (username, generate_password_hash(password), TERMS_OPERATOR),
        )
        if generated:
            print(f"[WFA] Created the admin account '{username}' with password: {password}\n"
                  "      Sign in and change it on the Account page.", flush=True)
        existing = self.get_workspace_by_file(main_db_file)
        if existing:
            ws_id = existing["id"]
            self._execute("UPDATE workspaces SET owner_id = ? WHERE id = ?", (user_id, ws_id))
            self._execute(
                "INSERT OR REPLACE INTO workspace_members (workspace_id, user_id, role) "
                "VALUES (?, ?, 'owner')",
                (ws_id, user_id),
            )
        else:
            ws_id = self.create_workspace(user_id, "Main", main_db_file)
        self.set_active_workspace(user_id, ws_id)

    # ------------------------------------------------------------------
    # Users
    # ------------------------------------------------------------------

    def user_count(self) -> int:
        return self._execute("SELECT COUNT(*) AS n FROM users", fetch="one")["n"]

    def create_user(self, username: str, password: str, status: str = "active",
                    terms_version: str | None = None, phone: str = "") -> int:
        """Always an ordinary user: only set_role() makes admins."""
        user_id = self._execute(
            "INSERT INTO users (username, password_hash, is_admin, role, status,"
            "                   terms_version, terms_accepted_at)"
            " VALUES (?, ?, 0, 'user', ?, ?, CASE WHEN ? IS NULL THEN NULL ELSE DATETIME('now', 'localtime') END)",
            (username, generate_password_hash(password), status, terms_version, terms_version),
        )
        if phone:
            self.set_phone(user_id, phone)
        return user_id

    # A number is confirmed by an admin who got its code by WhatsApp. The owner has nobody to ask.

    def set_phone(self, user_id: int, phone: str) -> None:
        """Another number needs a new confirmation. The same one again changes nothing."""
        self._execute(
            "UPDATE users SET phone = ?, phone_confirmed = 0, phone_code = ? WHERE id = ? AND phone IS NOT ?",
            (phone, f"{secrets.randbelow(900000) + 100000}", user_id, phone))

    def confirm_phone(self, user_id: int) -> str | None:
        """None when it is done, else the name of who already has this number."""
        with self._transaction() as conn:
            other = conn.execute("SELECT o.username FROM users u JOIN users o ON o.phone = u.phone AND o.id != u.id"
                                 " WHERE u.id = ? AND o.phone_confirmed = 1", (user_id,)).fetchone()
            if not other:
                conn.execute("UPDATE users SET phone_confirmed = 1, phone_code = NULL WHERE id = ? AND phone IS NOT NULL",
                             (user_id,))
        return other["username"] if other else None

    def set_findable(self, user_id: int, on: bool) -> None:
        self._execute("UPDATE users SET findable = ? WHERE id = ?", (int(on), user_id))

    def owner(self) -> sqlite3.Row | None:
        return self._execute("SELECT * FROM users WHERE role = 'owner'", fetch="one")

    def find_person(self, who: str, phone: str) -> sqlite3.Row | None:
        """An active person who can be found: by username, or by a number that is confirmed as theirs."""
        return self._execute(
            "SELECT * FROM users WHERE status = 'active' AND findable = 1"
            " AND (username = ? OR (phone = ? AND phone_confirmed = 1)) LIMIT 1", (who, phone or None), fetch="one")

    def get_user(self, user_id: int) -> sqlite3.Row | None:
        return self._execute("SELECT * FROM users WHERE id = ?", (user_id,), fetch="one")

    def get_user_by_name(self, username: str) -> sqlite3.Row | None:
        return self._execute(
            "SELECT * FROM users WHERE username = ?", (username,), fetch="one"
        )

    def verify_login(self, username: str, password: str) -> sqlite3.Row | None:
        """The user if the password is right. An unknown name takes as long as a
        wrong password, so timing doesn't tell which names exist."""
        user = self.get_user_by_name(username)
        ok = check_password_hash(user["password_hash"] if user else self._dummy_hash(), password)
        return user if user and ok else None

    _dummy: str | None = None

    @classmethod
    def _dummy_hash(cls) -> str:
        if cls._dummy is None:
            cls._dummy = generate_password_hash(secrets.token_hex(16))
        return cls._dummy

    def list_users(self) -> list[sqlite3.Row]:
        """Everyone, people waiting for approval first."""
        return self._execute(
            """
            SELECT u.id, u.username, u.is_admin, u.role, u.status, u.max_workspaces, u.created_at,
                   u.totp_secret IS NOT NULL AS two_step, u.phone, u.phone_confirmed, u.phone_code,
                   (SELECT COUNT(*) FROM workspaces w WHERE w.owner_id = u.id) AS owned
              FROM users u
             ORDER BY u.status = 'pending' DESC, u.username
            """,
            fetch="all",
        )

    def pending_count(self) -> int:
        return self._execute("SELECT COUNT(*) AS n FROM users WHERE status = 'pending'", fetch="one")["n"]

    def set_password(self, user_id: int, password: str, keep_session: str | None = None) -> None:
        """New password: every other device is signed out and SMS links stop, in
        case someone else knew the old one."""
        new_hash = generate_password_hash(password)
        with self._transaction() as conn:
            conn.execute("UPDATE users SET password_hash = ? WHERE id = ?", (new_hash, user_id))
            conn.execute("DELETE FROM sessions WHERE user_id = ? AND token_hash != ?",
                         (user_id, _sha(keep_session) if keep_session else ""))
            conn.execute("DELETE FROM sms_tokens WHERE user_id = ?", (user_id,))
            conn.execute("DELETE FROM reset_links WHERE user_id = ?", (user_id,))

    def set_role(self, user_id: int, role: str) -> None:
        """'admin' or 'user'. The owner is chosen once, by ensure_owner()."""
        if role not in ("admin", "user"):
            raise ValueError(role)
        with self._transaction() as conn:
            conn.execute("UPDATE users SET role = ?, is_admin = ? WHERE id = ? AND role != 'owner'",
                         (role, int(role == "admin"), user_id))
            # A link an admin made for an ordinary user must not open an admin's account.
            conn.execute("DELETE FROM reset_links WHERE user_id = ?", (user_id,))

    def set_status(self, user_id: int, was: str, status: str) -> bool:
        """False if the status isn't *was* any more (say, two admins approved at once)."""
        with self._transaction() as conn:
            changed = conn.execute("UPDATE users SET status = ? WHERE id = ? AND status = ?",
                                   (status, user_id, was)).rowcount
            if changed and status != "active":
                conn.execute("DELETE FROM sessions WHERE user_id = ?", (user_id,))
        return bool(changed)

    def set_max_workspaces(self, user_id: int, limit: int) -> None:
        self._execute("UPDATE users SET max_workspaces = ? WHERE id = ?", (limit, user_id))

    def accept_terms(self, user_id: int, version: str) -> None:
        self._execute(
            "UPDATE users SET terms_version = ?, terms_accepted_at = DATETIME('now', 'localtime') WHERE id = ?",
            (version, user_id),
        )

    def delete_user(self, user_id: int) -> None:
        self._execute("DELETE FROM users WHERE id = ?", (user_id,))

    def set_active_workspace(self, user_id: int, workspace_id: int | None) -> None:
        self._execute(
            "UPDATE users SET active_workspace_id = ? WHERE id = ?", (workspace_id, user_id)
        )

    # ------------------------------------------------------------------
    # Sign-in sessions: one row per device, so each can be ended
    # ------------------------------------------------------------------

    def start_session(self, user_id: int, device: str = "") -> str:
        token, now = secrets.token_urlsafe(32), int(time.time())
        self._execute(
            "INSERT INTO sessions (token_hash, user_id, device, created_at, last_seen) VALUES (?, ?, ?, ?, ?)",
            (_sha(token), user_id, device[:60], now, now),
        )
        return token

    def session_user(self, token: str) -> sqlite3.Row | None:
        """The active user signed in with *token*, or None if it ended."""
        now = int(time.time())
        row = self._execute(
            "SELECT id, user_id, last_seen FROM sessions"
            " WHERE token_hash = ? AND last_seen > ? AND created_at > ?",
            (_sha(token), now - SESSION_IDLE, now - SESSION_MAX), fetch="one")
        if row is None:
            return None
        if now - row["last_seen"] > 300:
            self._execute("UPDATE sessions SET last_seen = ? WHERE id = ?", (now, row["id"]))
        user = self.get_user(row["user_id"])
        return user if user and user["status"] == "active" else None

    def list_sessions(self, user_id: int, current: str = "") -> list[dict]:
        rows = self._execute(
            "SELECT id, device, created_at, last_seen, token_hash = ? AS current FROM sessions"
            " WHERE user_id = ? AND last_seen > ? ORDER BY current DESC, last_seen DESC",
            (_sha(current), user_id, int(time.time()) - SESSION_IDLE), fetch="all")
        return [{**dict(r), "current": bool(r["current"])} for r in rows]

    def end_session(self, token: str) -> None:
        self._execute("DELETE FROM sessions WHERE token_hash = ?", (_sha(token),))

    def end_session_by_id(self, user_id: int, session_id: int) -> None:
        self._execute("DELETE FROM sessions WHERE id = ? AND user_id = ?", (session_id, user_id))

    def end_all_sessions(self, user_id: int) -> None:
        self._execute("DELETE FROM sessions WHERE user_id = ?", (user_id,))

    # ------------------------------------------------------------------
    # Two-step sign-in
    # ------------------------------------------------------------------

    def two_step_start(self, user_id: int) -> str:
        """A new secret to scan. It counts only after two_step_confirm()."""
        secret = two_step.new_secret()
        self._execute("UPDATE users SET totp_pending = ? WHERE id = ?", (secret, user_id))
        return secret

    def two_step_confirm(self, user_id: int, code: str, keep_session: str) -> bool:
        """Turn it on if *code* shows the app has the secret. Other devices, which
        signed in with a password alone, are signed out."""
        with self._transaction() as conn:
            row = conn.execute("SELECT totp_pending FROM users WHERE id = ? AND totp_secret IS NULL", (user_id,)).fetchone()
            step = two_step.matching_step(row["totp_pending"], code) if row and row["totp_pending"] else None
            if step is None:
                return False
            conn.execute("UPDATE users SET totp_secret = totp_pending, totp_pending = NULL, totp_step = ? WHERE id = ?",
                         (step, user_id))
            conn.execute("DELETE FROM sessions WHERE user_id = ? AND token_hash != ?", (user_id, _sha(keep_session)))
        return True

    def two_step_check(self, user_id: int, code: str) -> bool:
        """A code from the app, each one good once, or an unused recovery code."""
        with self._transaction() as conn:
            row = conn.execute("SELECT totp_secret, totp_step FROM users WHERE id = ?", (user_id,)).fetchone()
            if not row or not row["totp_secret"]:
                return False
            step = two_step.matching_step(row["totp_secret"], code, after=row["totp_step"])
            if step is not None:
                conn.execute("UPDATE users SET totp_step = ? WHERE id = ?", (step, user_id))
                return True
            return conn.execute("DELETE FROM recovery_codes WHERE user_id = ? AND code_hash = ?",
                                (user_id, _sha(self._clean_code(code)))).rowcount == 1

    def two_step_off(self, user_id: int) -> None:
        self._execute("UPDATE users SET totp_secret = NULL, totp_pending = NULL WHERE id = ?", (user_id,))

    def two_step_for_all(self) -> bool:
        return self._execute("SELECT 1 FROM auth_meta WHERE key = 'two_step_for_all' AND value = '1'", fetch="one") is not None

    def set_two_step_for_all(self, on: bool) -> None:
        self._execute("INSERT OR REPLACE INTO auth_meta (key, value) VALUES ('two_step_for_all', ?)", (str(int(on)),))

    # ------------------------------------------------------------------
    # Getting back in: recovery codes and one-time reset links
    # ------------------------------------------------------------------

    @staticmethod
    def _clean_code(code: str) -> str:
        return "".join(ch for ch in code.upper() if ch.isalnum())

    def new_recovery_codes(self, user_id: int) -> list[str]:
        """Replace this person's codes. The codes themselves are returned once."""
        codes = ["-".join("".join(secrets.choice(_CODE_ALPHABET) for _ in range(4)) for _ in range(3))
                 for _ in range(RECOVERY_CODE_COUNT)]
        with self._transaction() as conn:
            conn.execute("DELETE FROM recovery_codes WHERE user_id = ?", (user_id,))
            conn.executemany("INSERT INTO recovery_codes (user_id, code_hash) VALUES (?, ?)",
                             [(user_id, _sha(self._clean_code(c))) for c in codes])
        return codes

    def recovery_codes_left(self, user_id: int) -> int:
        return self._execute("SELECT COUNT(*) AS n FROM recovery_codes WHERE user_id = ?",
                             (user_id,), fetch="one")["n"]

    def use_recovery_code(self, username: str, code: str) -> int | None:
        """The user id if the code is right; that code stops working."""
        with self._transaction() as conn:
            row = conn.execute(
                "SELECT r.user_id FROM recovery_codes r JOIN users u ON u.id = r.user_id"
                " WHERE u.username = ? AND r.code_hash = ?",
                (username, _sha(self._clean_code(code)))).fetchone()
            if row is None:
                return None
            conn.execute("DELETE FROM recovery_codes WHERE user_id = ? AND code_hash = ?",
                         (row["user_id"], _sha(self._clean_code(code))))
            return row["user_id"]

    def create_reset_link(self, user_id: int) -> str:
        """A one-time token for /reset/<token>; a new one replaces the old."""
        token = secrets.token_urlsafe(32)
        self._execute("INSERT OR REPLACE INTO reset_links (token_hash, user_id, expires_at) VALUES (?, ?, ?)",
                      (_sha(token), user_id, int(time.time()) + RESET_LINK_LIFE))
        return token

    def reset_link_user(self, token: str) -> sqlite3.Row | None:
        row = self._execute("SELECT user_id FROM reset_links WHERE token_hash = ? AND expires_at > ?",
                            (_sha(token), int(time.time())), fetch="one")
        return self.get_user(row["user_id"]) if row else None

    def take_reset_link(self, token: str) -> int | None:
        """Use the link up. Only one of two simultaneous requests gets the user id."""
        with self._transaction() as conn:
            row = conn.execute("SELECT user_id FROM reset_links WHERE token_hash = ? AND expires_at > ?",
                               (_sha(token), int(time.time()))).fetchone()
            if row is None:
                return None
            conn.execute("DELETE FROM reset_links WHERE token_hash = ?", (_sha(token),))
            return row["user_id"]

    # ------------------------------------------------------------------
    # Slowing down guessing and flooding
    # ------------------------------------------------------------------

    def throttle(self, rules: list[tuple[str, int, float, float, float]]) -> int:
        """Count one attempt and return 0, or return the seconds to wait.

        A rule is (key, limit, first_delay, longest_delay, window): from the
        *limit*-th attempt on, the next one waits, twice as long each time. The
        count starts over *window* seconds after its last attempt. Counting
        before the password check means parallel guesses can't slip through;
        call throttle_success() to take a good attempt back. Waiting attempts
        are not counted, so a wait always ends.
        """
        now = time.time()
        with self._transaction() as conn:
            rows = {key: conn.execute("SELECT * FROM throttle WHERE key_hash = ?", (_sha(key),)).fetchone()
                    for key, *_ in rules}
            wait = max((row["locked_until"] - now for row in rows.values() if row), default=0)
            if wait > 0:
                return int(wait) + 1
            for key, limit, first, longest, window in rules:
                row = rows[key]
                fresh = row is None or now - row["last_at"] > window
                hits = 1 if fresh else row["hits"] + 1
                delay = min(first * 2 ** min(hits - limit, 20), longest) if hits >= limit else 0
                conn.execute("INSERT OR REPLACE INTO throttle (key_hash, hits, first_at, last_at, locked_until)"
                             " VALUES (?, ?, ?, ?, ?)",
                             (_sha(key), hits, now if fresh else row["first_at"], now, now + delay if delay else 0))
        return 0

    def throttle_success(self, clear: list[str], uncount: list[str] = ()) -> None:
        """A good attempt: forget *clear* keys, and take one hit off *uncount*
        ones (shared ones, such as an address, that others may be abusing)."""
        with self._transaction() as conn:
            for key in clear:
                conn.execute("DELETE FROM throttle WHERE key_hash = ?", (_sha(key),))
            for key in uncount:
                conn.execute("UPDATE throttle SET hits = MAX(hits - 1, 0), locked_until = 0 WHERE key_hash = ?",
                             (_sha(key),))

    # ------------------------------------------------------------------
    # Log of what admins did, small settings, daily clean-up
    # ------------------------------------------------------------------

    def log(self, actor: str, action: str, target: str = "") -> None:
        self._execute("INSERT INTO auth_log (at, actor, action, target) VALUES (?, ?, ?, ?)",
                      (int(time.time()), actor, action, target))

    def list_log(self, limit: int = 50) -> list[sqlite3.Row]:
        return self._execute("SELECT at, actor, action, target FROM auth_log ORDER BY id DESC LIMIT ?",
                             (limit,), fetch="all")

    def set_meta(self, key: str, value: str) -> None:
        self._execute("INSERT OR REPLACE INTO auth_meta (key, value) VALUES (?, ?)", (key, value))

    def get_meta(self, key: str, default: str) -> str:
        """The stored value, storing *default* the first time."""
        self._execute("INSERT OR IGNORE INTO auth_meta (key, value) VALUES (?, ?)", (key, default))
        return self._execute("SELECT value FROM auth_meta WHERE key = ?", (key,), fetch="one")["value"]

    def clean_up(self) -> None:
        now = int(time.time())
        with self._transaction() as conn:
            conn.execute("DELETE FROM sessions WHERE last_seen <= ? OR created_at <= ?",
                         (now - SESSION_IDLE, now - SESSION_MAX))
            conn.execute("DELETE FROM reset_links WHERE expires_at <= ?", (now,))
            conn.execute("DELETE FROM workspace_invites WHERE created_at <= ?", (now - INVITE_LIFE,))
            conn.execute("DELETE FROM throttle WHERE last_at <= ? AND locked_until <= ?", (now - DAY, now))
            conn.execute("DELETE FROM auth_log WHERE at <= ?", (now - AUTH_LOG_LIFE,))

    # ------------------------------------------------------------------
    # Appearance (theme + bottom nav)
    # ------------------------------------------------------------------

    def set_theme(self, user_id: int, theme_ref: str | None) -> None:
        self._execute("UPDATE users SET theme = ? WHERE id = ?", (theme_ref, user_id))

    def set_nav_pins(self, user_id: int, pins_json: str) -> None:
        self._execute("UPDATE users SET nav_pins = ? WHERE id = ?", (pins_json, user_id))

    def set_app_look(self, user_id: int, look_json: str) -> None:
        """The colors chosen in the phone app. The web pages have their own theme."""
        self._execute("UPDATE users SET app_look = ? WHERE id = ?", (look_json, user_id))

    def set_life_plan(self, user_id: int, enabled: bool) -> None:
        self._execute("UPDATE users SET life_plan = ? WHERE id = ?", (int(enabled), user_id))

    def set_riba_view(self, user_id: int, on: bool) -> None:
        self._execute("UPDATE users SET riba_view = ? WHERE id = ?", (int(on), user_id))

    def set_language(self, user_id: int, language: str) -> None:
        self._execute("UPDATE users SET language = ? WHERE id = ?", (language, user_id))

    def list_user_themes(self, user_id: int) -> list[sqlite3.Row]:
        return self._execute(
            "SELECT id, name, c1, c2, c3 FROM user_themes WHERE user_id = ? ORDER BY id",
            (user_id,),
            fetch="all",
        )

    def add_user_theme(self, user_id: int, name: str, c1: str, c2: str, c3: str) -> int:
        return self._execute(
            "INSERT INTO user_themes (user_id, name, c1, c2, c3) VALUES (?, ?, ?, ?, ?)",
            (user_id, name, c1, c2, c3),
        )

    def delete_user_theme(self, user_id: int, theme_id: int) -> None:
        """Delete one of *user_id*'s themes; reset their theme if it was active."""
        self._execute(
            "DELETE FROM user_themes WHERE id = ? AND user_id = ?", (theme_id, user_id)
        )
        self._execute(
            "UPDATE users SET theme = NULL WHERE id = ? AND theme = ?",
            (user_id, f"custom:{theme_id}"),
        )

    # ------------------------------------------------------------------
    # Workspaces
    # ------------------------------------------------------------------

    def create_workspace(self, owner_id: int, name: str, db_file: str) -> int:
        """Register a database. Counting and adding are one step, so two requests
        at once can't both take the last free place."""
        with self._transaction() as conn:
            user = conn.execute("SELECT * FROM users WHERE id = ?", (owner_id,)).fetchone()
            limit = self.workspace_limit(user)
            owned = conn.execute("SELECT COUNT(*) FROM workspaces WHERE owner_id = ?", (owner_id,)).fetchone()[0]
            if limit is not None and owned >= limit:
                raise WorkspaceLimitReached(owned, limit)
            ws_id = conn.execute("INSERT INTO workspaces (name, db_file, owner_id) VALUES (?, ?, ?)",
                                 (name, db_file, owner_id)).lastrowid
            conn.execute("INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, 'owner')",
                         (ws_id, owner_id))
        return ws_id

    @staticmethod
    def workspace_limit(user) -> int | None:
        """How many databases this person may own; None = no limit (owner, admins)."""
        return None if user["role"] in ("owner", "admin") else user["max_workspaces"]

    def get_workspace(self, workspace_id: int) -> sqlite3.Row | None:
        return self._execute(
            "SELECT * FROM workspaces WHERE id = ?", (workspace_id,), fetch="one"
        )

    def list_all_workspaces(self) -> list[sqlite3.Row]:
        return self._execute("SELECT id, db_file FROM workspaces", fetch="all")

    def set_workspace_file(self, workspace_id: int, db_file: str) -> None:
        self._execute("UPDATE workspaces SET db_file = ? WHERE id = ?", (db_file, workspace_id))

    def get_workspace_by_file(self, db_file: str) -> sqlite3.Row | None:
        return self._execute(
            "SELECT * FROM workspaces WHERE db_file = ?", (db_file,), fetch="one"
        )

    def list_workspaces_for(self, user_id: int) -> list[sqlite3.Row]:
        return self._execute(
            """
            SELECT w.id, w.name, w.owner_id, w.created_at, m.role,
                   o.username AS owner_name,
                   (SELECT COUNT(*) FROM workspace_members x
                     WHERE x.workspace_id = w.id) AS member_count
              FROM workspaces w
              JOIN workspace_members m ON m.workspace_id = w.id AND m.user_id = ?
              JOIN users o ON o.id = w.owner_id
             ORDER BY w.created_at, w.id
            """,
            (user_id,),
            fetch="all",
        )

    def rename_workspace(self, workspace_id: int, name: str) -> None:
        self._execute("UPDATE workspaces SET name = ? WHERE id = ?", (name, workspace_id))

    def delete_workspace(self, workspace_id: int) -> None:
        self._execute(
            "UPDATE users SET active_workspace_id = NULL WHERE active_workspace_id = ?",
            (workspace_id,),
        )
        self._execute("DELETE FROM workspaces WHERE id = ?", (workspace_id,))

    def workspaces_owned_by(self, user_id: int) -> list[sqlite3.Row]:
        return self._execute(
            "SELECT * FROM workspaces WHERE owner_id = ?", (user_id,), fetch="all"
        )

    # ------------------------------------------------------------------
    # Members
    # ------------------------------------------------------------------

    def get_role(self, workspace_id: int, user_id: int) -> str | None:
        row = self._execute(
            "SELECT role FROM workspace_members WHERE workspace_id = ? AND user_id = ?",
            (workspace_id, user_id),
            fetch="one",
        )
        return row["role"] if row else None

    def is_member(self, workspace_id: int, user_id: int) -> bool:
        return self.get_role(workspace_id, user_id) is not None

    def add_member(self, workspace_id: int, user_id: int) -> None:
        self._execute(
            "INSERT OR IGNORE INTO workspace_members (workspace_id, user_id, role) "
            "VALUES (?, ?, 'member')",
            (workspace_id, user_id),
        )

    def remove_member(self, workspace_id: int, user_id: int) -> None:
        self._execute(
            "DELETE FROM workspace_members WHERE workspace_id = ? AND user_id = ? "
            "AND role = 'member'",
            (workspace_id, user_id),
        )
        self._execute(
            "UPDATE users SET active_workspace_id = NULL "
            "WHERE id = ? AND active_workspace_id = ?",
            (user_id, workspace_id),
        )
        # What others write there from now on isn't said in this person's name any more.
        self._execute("DELETE FROM debt_links WHERE (a_user = ? AND a_ws = ?) OR (b_user = ? AND b_ws = ?)",
                      (user_id, workspace_id, user_id, workspace_id))
        # Or their phone's SMS link would work again if they are invited back.
        self._execute("DELETE FROM sms_tokens WHERE user_id = ? AND workspace_id = ?", (user_id, workspace_id))

    def list_members(self, workspace_id: int) -> list[sqlite3.Row]:
        return self._execute(
            """
            SELECT u.id, u.username, m.role, m.added_at
              FROM workspace_members m
              JOIN users u ON u.id = m.user_id
             WHERE m.workspace_id = ?
             ORDER BY m.role DESC, u.username
            """,
            (workspace_id,),
            fetch="all",
        )

    # ------------------------------------------------------------------
    # Invitations: sharing starts when the other person accepts
    # ------------------------------------------------------------------

    def invite(self, workspace_id: int, username: str, invited_by: int) -> None:
        """Record the invitation whether or not that username exists."""
        user = self.get_user_by_name(username)
        self._execute(
            "INSERT OR REPLACE INTO workspace_invites (workspace_id, invitee_name, user_id, invited_by, created_at)"
            " VALUES (?, ?, ?, ?, ?)",
            (workspace_id, username, user["id"] if user else None, invited_by, int(time.time())))

    def invites_sent(self, workspace_id: int) -> list[sqlite3.Row]:
        return self._execute(
            "SELECT id, invitee_name FROM workspace_invites WHERE workspace_id = ? AND created_at > ? ORDER BY id",
            (workspace_id, int(time.time()) - INVITE_LIFE), fetch="all")

    def invites_for(self, user_id: int) -> list[sqlite3.Row]:
        return self._execute(
            """
            SELECT i.id, w.name AS workspace_name, u.username AS from_name
              FROM workspace_invites i
              JOIN workspaces w ON w.id = i.workspace_id
              JOIN users u ON u.id = i.invited_by
             WHERE i.user_id = ? AND i.created_at > ? ORDER BY i.id
            """, (user_id, int(time.time()) - INVITE_LIFE), fetch="all")

    def answer_invite(self, invite_id: int, user_id: int, accept: bool) -> int | None:
        """The database id, or None if there is no such invitation for this person."""
        with self._transaction() as conn:
            row = conn.execute(
                "SELECT workspace_id FROM workspace_invites WHERE id = ? AND user_id = ? AND created_at > ?",
                (invite_id, user_id, int(time.time()) - INVITE_LIFE)).fetchone()
            if row is None:
                return None
            conn.execute("DELETE FROM workspace_invites WHERE id = ?", (invite_id,))
            if accept:
                conn.execute("INSERT OR IGNORE INTO workspace_members (workspace_id, user_id, role)"
                             " VALUES (?, ?, 'member')", (row["workspace_id"], user_id))
            return row["workspace_id"]

    def cancel_invite(self, workspace_id: int, invite_id: int) -> None:
        self._execute("DELETE FROM workspace_invites WHERE id = ? AND workspace_id = ?", (invite_id, workspace_id))

    # ------------------------------------------------------------------
    # Bank SMS tokens (iPhone Shortcut, Android app)
    # ------------------------------------------------------------------

    @staticmethod
    def _token_hash(token: str) -> str:
        return hashlib.sha256(token.encode("utf-8")).hexdigest()

    SMS_DEVICES = ("shortcut", "android", "iphone")

    def create_sms_token(self, user_id: int, workspace_id: int, device: str = "shortcut") -> str:
        """Make a new token for this person, database and device kind, replacing
        any old one of that kind. The token itself is returned once and never stored."""
        token = secrets.token_urlsafe(32)
        self.delete_sms_token(user_id, workspace_id, device)
        self._execute(
            "INSERT INTO sms_tokens (user_id, workspace_id, token_hash, device) VALUES (?, ?, ?, ?)",
            (user_id, workspace_id, self._token_hash(token), device),
        )
        return token

    def get_sms_token_info(self, user_id: int, workspace_id: int,
                           device: str = "shortcut") -> sqlite3.Row | None:
        return self._execute(
            "SELECT created_at, last_used_at FROM sms_tokens"
            " WHERE user_id = ? AND workspace_id = ? AND device = ?",
            (user_id, workspace_id, device),
            fetch="one",
        )

    def delete_sms_token(self, user_id: int, workspace_id: int, device: str = "shortcut") -> None:
        self._execute(
            "DELETE FROM sms_tokens WHERE user_id = ? AND workspace_id = ? AND device = ?",
            (user_id, workspace_id, device),
        )

    def use_sms_token(self, token: str) -> sqlite3.Row | None:
        """The token's row (user_id, workspace_id) if it is valid and its person's
        account is active; marks it used."""
        if not token:
            return None
        row = self._execute(
            "SELECT t.* FROM sms_tokens t JOIN users u ON u.id = t.user_id AND u.status = 'active'"
            " WHERE t.token_hash = ?", (self._token_hash(token),), fetch="one"
        )
        if row:
            self._execute(
                "UPDATE sms_tokens SET last_used_at = DATETIME('now', 'localtime') WHERE id = ?",
                (row["id"],),
            )
        return row
