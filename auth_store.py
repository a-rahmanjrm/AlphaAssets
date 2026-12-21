"""
auth_store.py
-------------
Users, workspaces and workspace membership for the WFA web app.

Each workspace is one SQLite finance database (managed by DatabaseManager).
This store only records who can open which database file.
"""

import hashlib
import os
import secrets
import sqlite3
import threading
from typing import Any

from werkzeug.security import check_password_hash, generate_password_hash

# The first admin is created only when the users table is empty (a brand-new
# install). No credentials live in the code: they come from WFA_ADMIN_USER and
# WFA_ADMIN_PASSWORD, or a random password is generated and printed once.
DEFAULT_ADMIN_USERNAME = "admin"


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
            self._connection = sqlite3.connect(self.db_path, check_same_thread=False)
            self._connection.row_factory = sqlite3.Row
            self._connection.execute("PRAGMA foreign_keys = ON")
        return self._connection

    def _execute(
        self, sql: str, params: tuple = (), *, fetch: str = "none"
    ) -> Any:
        """Execute *sql* with *params*; fetch options: 'none' | 'one' | 'all'."""
        with self._lock:
            conn = self._get_connection()
            cursor = conn.execute(sql, params)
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
        for col_name in ("theme", "nav_pins"):
            if col_name not in user_cols:
                conn.execute(f"ALTER TABLE users ADD COLUMN {col_name} TEXT")
        # Life plan (backup and savings waterfall): opt-in per person, off by default.
        if "life_plan" not in user_cols:
            conn.execute("ALTER TABLE users ADD COLUMN life_plan INTEGER NOT NULL DEFAULT 0")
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
        conn.commit()

    def seed_admin(self, main_db_file: str) -> None:
        """Create the admin user owning *main_db_file* if no users exist yet.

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
            "INSERT INTO users (username, password_hash, is_admin) VALUES (?, ?, 1)",
            (username, generate_password_hash(password)),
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

    def create_user(self, username: str, password: str, is_admin: bool = False) -> int:
        return self._execute(
            "INSERT INTO users (username, password_hash, is_admin) VALUES (?, ?, ?)",
            (username, generate_password_hash(password), int(is_admin)),
        )

    def get_user(self, user_id: int) -> sqlite3.Row | None:
        return self._execute("SELECT * FROM users WHERE id = ?", (user_id,), fetch="one")

    def get_user_by_name(self, username: str) -> sqlite3.Row | None:
        return self._execute(
            "SELECT * FROM users WHERE username = ?", (username,), fetch="one"
        )

    def verify_login(self, username: str, password: str) -> sqlite3.Row | None:
        user = self.get_user_by_name(username)
        if user and check_password_hash(user["password_hash"], password):
            return user
        return None

    def list_users(self) -> list[sqlite3.Row]:
        return self._execute(
            "SELECT id, username, is_admin, created_at FROM users ORDER BY username",
            fetch="all",
        )

    def set_password(self, user_id: int, password: str) -> None:
        self._execute(
            "UPDATE users SET password_hash = ? WHERE id = ?",
            (generate_password_hash(password), user_id),
        )

    def delete_user(self, user_id: int) -> None:
        self._execute("DELETE FROM users WHERE id = ?", (user_id,))

    def set_active_workspace(self, user_id: int, workspace_id: int | None) -> None:
        self._execute(
            "UPDATE users SET active_workspace_id = ? WHERE id = ?", (workspace_id, user_id)
        )

    # ------------------------------------------------------------------
    # Appearance (theme + bottom nav)
    # ------------------------------------------------------------------

    def set_theme(self, user_id: int, theme_ref: str | None) -> None:
        self._execute("UPDATE users SET theme = ? WHERE id = ?", (theme_ref, user_id))

    def set_nav_pins(self, user_id: int, pins_json: str) -> None:
        self._execute("UPDATE users SET nav_pins = ? WHERE id = ?", (pins_json, user_id))

    def set_life_plan(self, user_id: int, enabled: bool) -> None:
        self._execute("UPDATE users SET life_plan = ? WHERE id = ?", (int(enabled), user_id))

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
        ws_id = self._execute(
            "INSERT INTO workspaces (name, db_file, owner_id) VALUES (?, ?, ?)",
            (name, db_file, owner_id),
        )
        self._execute(
            "INSERT INTO workspace_members (workspace_id, user_id, role) VALUES (?, ?, 'owner')",
            (ws_id, owner_id),
        )
        return ws_id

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
    # Bank SMS tokens (iPhone Shortcut, Android app)
    # ------------------------------------------------------------------

    @staticmethod
    def _token_hash(token: str) -> str:
        return hashlib.sha256(token.encode("utf-8")).hexdigest()

    SMS_DEVICES = ("shortcut", "android")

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
        """The token's row (user_id, workspace_id) if it is valid; marks it used."""
        if not token:
            return None
        row = self._execute(
            "SELECT * FROM sms_tokens WHERE token_hash = ?", (self._token_hash(token),), fetch="one"
        )
        if row:
            self._execute(
                "UPDATE sms_tokens SET last_used_at = DATETIME('now', 'localtime') WHERE id = ?",
                (row["id"],),
            )
        return row
