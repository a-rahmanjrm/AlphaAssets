"""
db_manager.py
-------------
Database Manager for the Personal Finance Desktop Application.
Handles all SQLite interactions: schema initialization and CRUD operations.
"""

import calendar
import json
import math
import threading
import uuid
from contextlib import contextmanager
from datetime import date, datetime, timedelta
from typing import Any

import categories
import features
import vault
from features import spending as ledger
from marriage_template import MARRIAGE_TEMPLATE
from vault import sqlite3

# Balance keys of the original accounts. The desktop app reads and writes these
# rows directly, so they are kept (and those accounts can't be removed).
PRIMARY_BANK_KEY = "Payroll"
PRIMARY_CARD_KEY = "Credit Card"
# Balance keys of the Life plan buckets (daily snapshots in balances).
SAVINGS_KEY = "Savings_Account"
LIFE_BACKUP_KEY = "Life_Backup"


def cc_cutoff_day(year: int, month: int, cutoff_day: int = 0) -> int:
    """Return the credit-card statement cutoff day for a month.

    *cutoff_day* is the card's configured day, clamped to the month's length.
    0 means the standard rule: 21 in 31-day months, otherwise 20.
    """
    days_in_month = calendar.monthrange(year, month)[1]
    if cutoff_day:
        return min(cutoff_day, days_in_month)
    return 21 if days_in_month == 31 else 20


def cc_next_cutoff(today: date, cutoff_day: int = 0) -> date:
    """Return the next statement cutoff date, which may be *today*."""
    y, m = today.year, today.month
    cutoff = cc_cutoff_day(y, m, cutoff_day)
    if today.day <= cutoff:
        return date(y, m, cutoff)
    y, m = (y + 1, 1) if m == 12 else (y, m + 1)
    return date(y, m, cc_cutoff_day(y, m, cutoff_day))


def next_period(period: str) -> str:
    """Return the month after *period* (YYYY-MM)."""
    y, m = (int(part) for part in period.split("-"))
    y, m = (y + 1, 1) if m == 12 else (y, m + 1)
    return f"{y:04d}-{m:02d}"


def prev_period(period: str) -> str:
    """Return the month before *period* (YYYY-MM)."""
    y, m = (int(part) for part in period.split("-"))
    y, m = (y - 1, 12) if m == 1 else (y, m - 1)
    return f"{y:04d}-{m:02d}"


def cc_latest_closed_period(today: date, cutoff_day: int = 0) -> str:
    """Return the latest statement month (YYYY-MM) whose statement day has arrived."""
    period = today.strftime("%Y-%m")
    if today.day >= cc_cutoff_day(today.year, today.month, cutoff_day):
        return period
    return prev_period(period)


def cc_statement_period(txn_date: str, cutoff_day: int = 0) -> str:
    """Return the statement (YYYY-MM) that a CC transaction on *txn_date* is charged to.

    Transactions up to and including the cutoff day belong to that month's statement;
    anything later rolls over to the following month.
    """
    y, m, d = (int(part) for part in txn_date.split("-"))
    if d > cc_cutoff_day(y, m, cutoff_day):
        m += 1
        if m > 12:
            y, m = y + 1, 1
    return f"{y:04d}-{m:02d}"


def cc_monthly_amount(total: float, months: int) -> float:
    """A card installment's monthly amount as the bank bills it: rounded down to
    the piaster. The last month takes what is left (see cc_month_amount)."""
    return (round(total * 100) // months) / 100


def cc_month_amount(inst, month_no: int) -> float:
    """What the bank bills for month *month_no* (1-based) of a card installment.

    Every month is the plan's monthly amount except the last, which is the total
    less the months before it (EGP 7,900 over 6 months: 5 x 1,316.66 + 1,316.70).
    """
    if month_no < inst["months"]:
        return round(inst["monthly_amount"], 2)
    total = inst["total_amount"] + inst["fee_amount"]
    return round(total - inst["monthly_amount"] * (inst["months"] - 1), 2)


def cc_remaining_balance(inst) -> float:
    """A card installment's balance the bank still holds: the months not billed yet."""
    billed = inst["months"] - inst["remaining_months"]
    total = inst["total_amount"] + inst["fee_amount"]
    return round(max(total - inst["monthly_amount"] * billed, 0.0), 2) if inst["remaining_months"] > 0 else 0.0


def cc_last_statement_period(start_date: str, months: int, cutoff_day: int = 0) -> str:
    """Statement month (YYYY-MM) that bills a card installment's last month.

    The bank bills month 1 on the statement the purchase is on, then one month
    per statement.
    """
    y, m = (int(part) for part in cc_statement_period(start_date, cutoff_day).split("-"))
    index = y * 12 + (m - 1) + max(months - 1, 0)
    return f"{index // 12:04d}-{index % 12 + 1:02d}"


def cc_last_statement_date(start_date: str, months: int, cutoff_day: int = 0) -> str:
    """ISO date of the statement that bills a card installment's last month."""
    y, m = (int(part) for part in cc_last_statement_period(start_date, months, cutoff_day).split("-"))
    return date(y, m, cc_cutoff_day(y, m, cutoff_day)).isoformat()


class DatabaseManager:
    """Manages the SQLite database for the personal finance application."""

    def __init__(self, db_path: str = "finance.db"):
        self.db_path = db_path
        self._connection: sqlite3.Connection | None = None
        self._lock = threading.RLock()   # the connection is shared by Flask's request threads
        self._transaction_depth = 0
        self._initialize_schema()
        features.migrate_all(self._get_connection())
        self._get_connection().commit()
        ledger.prepare(self)   # fills the spending ledger the first time

    # ------------------------------------------------------------------
    # Connection helpers
    # ------------------------------------------------------------------

    @staticmethod
    def _marriage_plan_used(conn: sqlite3.Connection) -> bool:
        """True if anyone changed the marriage planner from its ready-made list."""
        if conn.execute(
            "SELECT 1 FROM app_settings WHERE key LIKE 'marriage\\_%' ESCAPE '\\'"
            " AND key != 'marriage_plan' AND TRIM(value) NOT IN ('', '0', '0.0') LIMIT 1"
        ).fetchone():
            return True
        if any(conn.execute(f"SELECT 1 FROM {table} LIMIT 1").fetchone()
               for table in ("marriage_contributions", "marriage_monthly_savings")):
            return True
        rows = conn.execute(
            "SELECT category, room, name, estimate, actual, planned_month, is_purchased"
            " FROM marriage_purchases"
        ).fetchall()
        if any(r["estimate"] or r["actual"] or r["planned_month"] or r["is_purchased"] for r in rows):
            return True
        return sorted((r["category"], r["room"], r["name"]) for r in rows) != sorted(
            tuple(entry) for entry in MARRIAGE_TEMPLATE)

    def _get_connection(self) -> sqlite3.Connection:
        """Return a thread-local connection with row factory enabled."""
        if self._connection is None:
            self._connection = vault.connect(self.db_path, check_same_thread=False)
            self._connection.row_factory = sqlite3.Row
            self._connection.execute("PRAGMA foreign_keys = ON")
            self._connection.execute("PRAGMA secure_delete = ON")   # deleted rows are overwritten
        return self._connection

    def _execute(
        self, sql: str, params: tuple = (), *, fetch: str = "none"
    ) -> Any:
        """Execute *sql* with *params* and optionally fetch results.

        fetch options: 'none' | 'one' | 'all'
        """
        with self._lock:
            conn = self._get_connection()
            if self._transaction_depth:
                cursor = conn.execute(sql, params)   # transaction() commits or undoes it
            else:
                try:
                    cursor = conn.execute(sql, params)
                except Exception:
                    conn.rollback()   # a refused write must not leave the file locked
                    raise
                conn.commit()
            if fetch == "one":
                return cursor.fetchone()
            if fetch == "all":
                return cursor.fetchall()
            return cursor.lastrowid

    @contextmanager
    def transaction(self):
        """All the writes inside happen, or none do. Other threads wait meanwhile, so
        keep it short: no network or model calls inside. Can be nested: an inner one that
        fails undoes only its own writes, so the caller may go on without it."""
        with self._lock:
            conn, inner = self._get_connection(), self._transaction_depth
            if inner:
                if not conn.in_transaction:
                    conn.execute("BEGIN")
                conn.execute(f"SAVEPOINT inner_{inner}")
            self._transaction_depth += 1
            try:
                yield self
            except BaseException:
                self._transaction_depth -= 1
                if inner:
                    conn.execute(f"ROLLBACK TO inner_{inner}")
                    conn.execute(f"RELEASE inner_{inner}")
                else:
                    conn.rollback()
                raise
            self._transaction_depth -= 1
            if inner:
                conn.execute(f"RELEASE inner_{inner}")
            else:
                conn.commit()

    def close(self) -> None:
        """Close the database connection."""
        if self._connection:
            self._connection.close()
            self._connection = None

    # ------------------------------------------------------------------
    # Schema initialization
    # ------------------------------------------------------------------

    def _initialize_schema(self) -> None:
        """Create all tables if they do not already exist."""
        conn = self._get_connection()

        # ── balances migration ─────────────────────────────────────────────────
        # The original schema had CHECK(balance_type IN ('Payroll', 'Credit Card')).
        # 'Savings_Account' must also be supported.  SQLite does not support
        # ALTER TABLE DROP CONSTRAINT, so we use a rename-recreate migration.
        #
        # We check in Python whether the old constrained table exists before
        # attempting the INSERT, so this is safe on both fresh and existing DBs.
        old_balances_exists = conn.execute(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name='balances'"
        ).fetchone() is not None
        is_new_database = not old_balances_exists

        conn.execute("PRAGMA foreign_keys = OFF")
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS balances_new (
                id            INTEGER PRIMARY KEY AUTOINCREMENT,
                record_date   TEXT    NOT NULL DEFAULT (DATE('now')),
                balance_type  TEXT    NOT NULL,
                amount        REAL    NOT NULL
            )
            """
        )
        if old_balances_exists:
            conn.execute(
                """
                INSERT OR IGNORE INTO balances_new (id, record_date, balance_type, amount)
                SELECT id, record_date, balance_type, amount FROM balances
                """
            )
            conn.execute("DROP TABLE balances")
        conn.execute("ALTER TABLE balances_new RENAME TO balances")
        conn.execute("PRAGMA foreign_keys = ON")
        conn.commit()

        conn.executescript(
            """
            PRAGMA foreign_keys = ON;

            -- Historical balance snapshots (balance_type is free-text; no CHECK constraint)
            -- Supported types include: 'Payroll', 'Credit Card', 'Savings_Account'
            CREATE TABLE IF NOT EXISTS balances (
                id            INTEGER PRIMARY KEY AUTOINCREMENT,
                record_date   TEXT    NOT NULL DEFAULT (DATE('now')),
                balance_type  TEXT    NOT NULL,
                amount        REAL    NOT NULL
            );

            -- Credit card transaction log
            CREATE TABLE IF NOT EXISTS transactions (
                id            INTEGER PRIMARY KEY AUTOINCREMENT,
                txn_date      TEXT    NOT NULL DEFAULT (DATE('now')),
                amount        REAL    NOT NULL,
                txn_type      TEXT    NOT NULL CHECK(txn_type IN ('Debit', 'Credit')),
                description   TEXT
            );

            -- Planned budget items
            CREATE TABLE IF NOT EXISTS budget_items (
                id            INTEGER PRIMARY KEY AUTOINCREMENT,
                category      TEXT    NOT NULL,
                description   TEXT,
                amount        REAL    NOT NULL,
                is_checked    INTEGER NOT NULL DEFAULT 0  -- 0 = unchecked, 1 = checked/active expense
            );

            -- Charitable donations
            CREATE TABLE IF NOT EXISTS donations (
                id            INTEGER PRIMARY KEY AUTOINCREMENT,
                donation_date TEXT    NOT NULL DEFAULT (DATE('now')),
                amount        REAL    NOT NULL,
                description   TEXT
            );

            -- Legacy debt ledger (kept for backward compatibility)
            CREATE TABLE IF NOT EXISTS debts (
                id            INTEGER PRIMARY KEY AUTOINCREMENT,
                entity_name   TEXT    NOT NULL,
                amount        REAL    NOT NULL,
                debt_type     TEXT    NOT NULL CHECK(debt_type IN ('Receivable', 'Payable')),
                status        TEXT    NOT NULL DEFAULT 'Outstanding'
                                      CHECK(status IN ('Outstanding', 'Settled'))
            );

            -- Relational persons registry
            -- UID: exactly 3 uppercase initials, e.g. "ABC"
            CREATE TABLE IF NOT EXISTS persons (
                uid           TEXT    PRIMARY KEY
                                      CHECK(LENGTH(uid) = 3),
                full_name     TEXT    NOT NULL,
                is_archived   INTEGER NOT NULL DEFAULT 0
            );

            -- Debt transaction ledger (replaces the flat debts table)
            -- Transaction_Type:
            --   'Gave' = I gave money to this person  → they owe ME  (receivable)
            --   'Got'  = I received money from this person → I owe THEM (payable)
            CREATE TABLE IF NOT EXISTS debt_transactions (
                id            INTEGER PRIMARY KEY AUTOINCREMENT,
                uid           TEXT    NOT NULL REFERENCES persons(uid)
                                      ON UPDATE CASCADE ON DELETE RESTRICT,
                txn_type      TEXT    NOT NULL CHECK(txn_type IN ('Gave', 'Got')),
                amount        REAL    NOT NULL CHECK(amount > 0),
                txn_date      TEXT    NOT NULL DEFAULT (DATE('now')),
                description   TEXT
            );

            -- Bucket-list / savings goals
            CREATE TABLE IF NOT EXISTS bucketlist (
                id            INTEGER PRIMARY KEY AUTOINCREMENT,
                item_name     TEXT    NOT NULL,
                cost          REAL    NOT NULL DEFAULT 0.0,
                is_acquired   INTEGER NOT NULL DEFAULT 0  -- 0 = not yet, 1 = acquired
            );

            -- Application-wide key/value settings store
            CREATE TABLE IF NOT EXISTS app_settings (
                key   TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );

            -- Physical assets inventory
            CREATE TABLE IF NOT EXISTS assets (
                id                   INTEGER PRIMARY KEY AUTOINCREMENT,
                asset_name           TEXT    NOT NULL,
                quantity             REAL    NOT NULL,
                unit                 TEXT    NOT NULL,
                estimated_value_egp  REAL    NOT NULL,
                date_added           TEXT    NOT NULL
            );

            -- Installment plans
            --   plan_type:            'triple_zero' | 'with_fees'
            --   fee_amount:           total fees/interest on top (0 for triple_zero)
            --   monthly_amount:       (total_amount + fee_amount) / months
            --   start_date/end_date:  ISO YYYY-MM-DD
            --   payment_day:          day of month payment is due (1-28)
            --   amount_paid_advance:  cash already paid ahead
            --   months_paid_advance:  months already covered
            --   remaining_months:     months - months_paid_advance
            --   status:               'active' | 'settled'
            CREATE TABLE IF NOT EXISTS installments (
                id                   INTEGER PRIMARY KEY AUTOINCREMENT,
                product              TEXT    NOT NULL,
                total_amount         REAL    NOT NULL,
                months               INTEGER NOT NULL CHECK(months > 0),
                plan_type            TEXT    NOT NULL CHECK(plan_type IN ('triple_zero', 'with_fees')),
                fee_amount           REAL    NOT NULL DEFAULT 0.0,
                monthly_amount       REAL    NOT NULL,
                start_date           TEXT    NOT NULL DEFAULT (DATE('now')),
                end_date             TEXT    NOT NULL DEFAULT (DATE('now')),
                payment_day          INTEGER NOT NULL DEFAULT 1 CHECK(payment_day BETWEEN 1 AND 28),
                amount_paid_advance  REAL    NOT NULL DEFAULT 0.0,
                months_paid_advance  INTEGER NOT NULL DEFAULT 0,
                remaining_months     INTEGER NOT NULL DEFAULT 0,
                last_paid_month      TEXT    NOT NULL DEFAULT '',
                auto_bill_skip_period TEXT   NOT NULL DEFAULT '',
                statement_paid_through TEXT  NOT NULL DEFAULT '',
                note                 TEXT    NOT NULL DEFAULT '',
                status              TEXT    NOT NULL DEFAULT 'active'
                                             CHECK(status IN ('active', 'settled'))
            );
            -- Discretionary balance change log
            CREATE TABLE IF NOT EXISTS disc_log (
                id            INTEGER PRIMARY KEY AUTOINCREMENT,
                logged_at     TEXT    NOT NULL DEFAULT (DATETIME('now','localtime')),
                entity        TEXT    NOT NULL,
                description   TEXT    NOT NULL DEFAULT '',
                balance_before REAL   NOT NULL,
                balance_after  REAL   NOT NULL
            );

            -- Budget item check/uncheck audit trail
            CREATE TABLE IF NOT EXISTS budget_history (
                id               INTEGER PRIMARY KEY AUTOINCREMENT,
                logged_at        TEXT    NOT NULL DEFAULT (DATETIME('now','localtime')),
                item_id          INTEGER,
                item_description TEXT,
                category         TEXT,
                amount           REAL,
                action           TEXT    NOT NULL CHECK(action IN ('checked', 'unchecked'))
            );

            -- Generic system-wide event log (all entities: installments, assets, savings, persons, bucketlist, etc.)
            CREATE TABLE IF NOT EXISTS event_log (
                id          INTEGER PRIMARY KEY AUTOINCREMENT,
                logged_at   TEXT    NOT NULL DEFAULT (DATETIME('now','localtime')),
                entity_type TEXT    NOT NULL,   -- e.g. 'Installment', 'Asset', 'Person', 'BucketList', 'Savings'
                entity_name TEXT    NOT NULL DEFAULT '',
                action      TEXT    NOT NULL,   -- e.g. 'added', 'deleted', 'settled', 'paid_month', 'billed_month', 'toggled'
                description TEXT    NOT NULL DEFAULT '',
                amount      REAL
            );
            """
        )
        conn.commit()

        # ── disc_log migration: add table to existing DBs ──────────────────────
        existing_tables = {
            row[0]
            for row in conn.execute(
                "SELECT name FROM sqlite_master WHERE type='table'"
            ).fetchall()
        }
        existing_person_cols = {
            row[1]
            for row in conn.execute("PRAGMA table_info(persons)").fetchall()
        }
        if "is_archived" not in existing_person_cols:
            conn.execute(
                "ALTER TABLE persons ADD COLUMN is_archived INTEGER NOT NULL DEFAULT 0"
            )
        if "phone" not in existing_person_cols:      # with its country code, see features/phones.py
            conn.execute("ALTER TABLE persons ADD COLUMN phone TEXT NOT NULL DEFAULT ''")
            conn.commit()

        if "disc_log" not in existing_tables:
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS disc_log (
                    id             INTEGER PRIMARY KEY AUTOINCREMENT,
                    logged_at      TEXT    NOT NULL DEFAULT (DATETIME('now','localtime')),
                    entity         TEXT    NOT NULL,
                    description    TEXT    NOT NULL DEFAULT '',
                    balance_before REAL    NOT NULL,
                    balance_after  REAL    NOT NULL
                )
                """
            )
            conn.commit()

        # ── installments migration: add new columns to existing DBs ────────────
        existing_inst_cols = {
            row[1]
            for row in conn.execute("PRAGMA table_info(installments)").fetchall()
        }
        _new_inst_cols = [
            ("end_date",              "TEXT    NOT NULL DEFAULT (DATE('now'))"),
            ("payment_day",           "INTEGER NOT NULL DEFAULT 1"),
            ("amount_paid_advance",   "REAL    NOT NULL DEFAULT 0.0"),
            ("months_paid_advance",   "INTEGER NOT NULL DEFAULT 0"),
            ("remaining_months",      "INTEGER NOT NULL DEFAULT 0"),
            ("is_cc_installment",     "INTEGER NOT NULL DEFAULT 0"),
            ("last_paid_month",       "TEXT    NOT NULL DEFAULT ''"),
            # A CC month the user un-billed; auto-billing skips it for that period.
            ("auto_bill_skip_period", "TEXT    NOT NULL DEFAULT ''"),
            ("note",                 "TEXT    NOT NULL DEFAULT ''"),
            ("card_id",               "INTEGER"),
        ]
        for col_name, col_def in _new_inst_cols:
            if col_name not in existing_inst_cols:
                conn.execute(
                    f"ALTER TABLE installments ADD COLUMN {col_name} {col_def}"
                )
        # statement_paid_through: the last billed CC month already paid with a
        # statement. On first add, earlier months are assumed paid and only the
        # latest billed month is left waiting for a statement payment.
        if "statement_paid_through" not in existing_inst_cols:
            conn.execute(
                "ALTER TABLE installments ADD COLUMN statement_paid_through TEXT NOT NULL DEFAULT ''"
            )
            for row_id, last in conn.execute(
                "SELECT id, last_paid_month FROM installments"
                " WHERE is_cc_installment = 1 AND last_paid_month != ''"
            ).fetchall():
                conn.execute(
                    "UPDATE installments SET statement_paid_through = ? WHERE id = ?",
                    (prev_period(last), row_id),
                )
        conn.commit()

        # ── debt_transactions migration: add description column ───────────────
        existing_debt_cols = {
            row[1]
            for row in conn.execute("PRAGMA table_info(debt_transactions)").fetchall()
        }
        if "description" not in existing_debt_cols:
            conn.execute(
                "ALTER TABLE debt_transactions ADD COLUMN description TEXT"
            )
        if "due_date" not in existing_debt_cols:     # the day to pay it back, '' = none
            conn.execute("ALTER TABLE debt_transactions ADD COLUMN due_date TEXT NOT NULL DEFAULT ''")
        conn.commit()

        # ── budget_history migration: add table to existing DBs ──────────────
        if "budget_history" not in existing_tables:
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS budget_history (
                    id               INTEGER PRIMARY KEY AUTOINCREMENT,
                    logged_at        TEXT    NOT NULL DEFAULT (DATETIME('now','localtime')),
                    item_id          INTEGER,
                    item_description TEXT,
                    category         TEXT,
                    amount           REAL,
                    action           TEXT    NOT NULL CHECK(action IN ('checked', 'unchecked'))
                )
                """
            )
            conn.commit()

        # ── event_log migration: add table to existing DBs ──────────────────
        if "event_log" not in existing_tables:
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS event_log (
                    id          INTEGER PRIMARY KEY AUTOINCREMENT,
                    logged_at   TEXT    NOT NULL DEFAULT (DATETIME('now','localtime')),
                    entity_type TEXT    NOT NULL,
                    entity_name TEXT    NOT NULL DEFAULT '',
                    action      TEXT    NOT NULL,
                    description TEXT    NOT NULL DEFAULT '',
                    amount      REAL
                )
                """
            )
            conn.commit()

        # ── budget_items migration: add billing_day and last_auto_deducted ────
        existing_budget_cols = {
            row[1]
            for row in conn.execute("PRAGMA table_info(budget_items)").fetchall()
        }
        _new_budget_cols = [
            ("billing_day",        "INTEGER NOT NULL DEFAULT 0"),
            ("last_auto_deducted", "TEXT    NOT NULL DEFAULT ''"),
            ("paid_amount",        "REAL    NOT NULL DEFAULT 0.0"),
        ]
        for col_name, col_def in _new_budget_cols:
            if col_name not in existing_budget_cols:
                conn.execute(
                    f"ALTER TABLE budget_items ADD COLUMN {col_name} {col_def}"
                )
        # is_subscription: a charge on the card or bank SMS can tick this item by
        # itself. It used to be implied by the category "Subscriptions".
        if "is_subscription" not in existing_budget_cols:
            conn.execute(
                "ALTER TABLE budget_items ADD COLUMN is_subscription INTEGER NOT NULL DEFAULT 0"
            )
            conn.execute(
                "UPDATE budget_items SET is_subscription = 1 WHERE category = ?",
                (categories.SUBSCRIPTIONS,),
            )
        # The user's own categories; the ready-made ones are in categories.py.
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS budget_categories (
                id          INTEGER PRIMARY KEY AUTOINCREMENT,
                name        TEXT    NOT NULL UNIQUE COLLATE NOCASE,
                need        TEXT    NOT NULL DEFAULT 'need' CHECK(need IN ('need', 'want', 'save')),
                created_at  TEXT    NOT NULL DEFAULT (DATETIME('now', 'localtime'))
            )
            """
        )
        conn.commit()

        # ── draft_transactions migration: add table to existing DBs ────────────
        if "draft_transactions" not in existing_tables:
            conn.execute(
                """
                CREATE TABLE IF NOT EXISTS draft_transactions (
                    id            INTEGER PRIMARY KEY AUTOINCREMENT,
                    txn_date      TEXT    NOT NULL DEFAULT (DATETIME('now','localtime')),
                    amount        REAL    NOT NULL,
                    description   TEXT    NOT NULL,
                    entity_label  TEXT    NOT NULL,
                    note          TEXT    NOT NULL DEFAULT ''
                )
                """
            )
            conn.commit()

        # ── marriage planner tables (standalone; never feeds the dashboard) ────
        #   Created and seeded once per database, so deleted items stay deleted.
        conn.commit()
        if "marriage_purchases" not in existing_tables:
            conn.execute("BEGIN")
            conn.execute("DROP TABLE IF EXISTS marriage_items")
            conn.execute("DROP TABLE IF EXISTS marriage_tasks")
            conn.execute(
                "CREATE TABLE marriage_purchases ("
                "id INTEGER PRIMARY KEY AUTOINCREMENT, category TEXT NOT NULL,"
                "room TEXT NOT NULL DEFAULT '', name TEXT NOT NULL,"
                "estimate REAL NOT NULL DEFAULT 0 CHECK(estimate >= 0),"
                "actual REAL CHECK(actual >= 0),"
                "planned_month TEXT NOT NULL DEFAULT '',"
                "is_purchased INTEGER NOT NULL DEFAULT 0,"
                "sort_order INTEGER NOT NULL DEFAULT 0)"
            )
            conn.execute(
                "CREATE TABLE IF NOT EXISTS marriage_contributions ("
                "id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL,"
                "amount REAL NOT NULL DEFAULT 0 CHECK(amount >= 0),"
                "expected_month TEXT NOT NULL,"
                "is_received INTEGER NOT NULL DEFAULT 0)"
            )
            conn.execute(
                "CREATE TABLE IF NOT EXISTS marriage_monthly_savings ("
                "month TEXT PRIMARY KEY, amount REAL NOT NULL CHECK(amount >= 0))"
            )
            conn.executemany(
                "INSERT INTO marriage_purchases (category, room, name, sort_order)"
                " VALUES (?, ?, ?, ?)",
                [(*entry, order) for order, entry in enumerate(MARRIAGE_TEMPLATE)],
            )
            conn.commit()

        # Not everyone is planning a wedding: the page is opt-in per database, and
        # stays on where the planner was already used.
        if conn.execute("SELECT 1 FROM app_settings WHERE key = 'marriage_plan'").fetchone() is None:
            conn.execute("INSERT INTO app_settings (key, value) VALUES ('marriage_plan', ?)",
                         ("1" if self._marriage_plan_used(conn) else "0",))
        # New databases give nothing from a paycheck until the user chooses a share.
        # Older ones keep the 15% their owners have been using.
        if is_new_database:
            conn.execute("INSERT OR IGNORE INTO app_settings (key, value)"
                         " VALUES ('paycheck_donation_percent', '0')")
        conn.commit()

        # ── accounts: bank accounts and credit cards ───────────────────────────
        #   balance_key:  balance_type of this account's rows in balances
        #   credit_limit: cards only (the primary card's limit stays in the
        #                 cc_limit setting, which the desktop app uses)
        #   cutoff_day:   cards only; 1-31, or 0 for the standard rule
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS accounts (
                id            INTEGER PRIMARY KEY AUTOINCREMENT,
                kind          TEXT    NOT NULL CHECK(kind IN ('bank', 'card')),
                name          TEXT    NOT NULL,
                balance_key   TEXT    NOT NULL UNIQUE,
                credit_limit  REAL    NOT NULL DEFAULT 0.0,
                cutoff_day    INTEGER NOT NULL DEFAULT 0 CHECK(cutoff_day BETWEEN 0 AND 31),
                is_archived   INTEGER NOT NULL DEFAULT 0
            )
            """
        )
        conn.execute(
            "INSERT OR IGNORE INTO accounts (kind, name, balance_key) VALUES ('bank', ?, ?)",
            (PRIMARY_BANK_KEY, PRIMARY_BANK_KEY),
        )
        conn.execute(
            "INSERT OR IGNORE INTO accounts (kind, name, balance_key) VALUES ('card', ?, ?)",
            (PRIMARY_CARD_KEY, PRIMARY_CARD_KEY),
        )

        # NULL card_id means the primary card: that is what rows written before
        # this column existed, and rows written by the desktop app, refer to.
        existing_txn_cols = {
            row[1]
            for row in conn.execute("PRAGMA table_info(transactions)").fetchall()
        }
        if "card_id" not in existing_txn_cols:
            conn.execute("ALTER TABLE transactions ADD COLUMN card_id INTEGER")
        conn.commit()

        # last_verified: the date (YYYY-MM-DD) the user last entered or confirmed
        # this balance in the web app. set_account_balance() overwrites the latest
        # row without touching record_date, so that date can't say how fresh it is.
        account_cols = {r[1] for r in conn.execute("PRAGMA table_info(accounts)")}
        if "last_verified" not in account_cols:
            conn.execute("ALTER TABLE accounts ADD COLUMN last_verified TEXT NOT NULL DEFAULT ''")
        conn.commit()

        # ── paycheck runs: one row per paycheck recorded on a bank account ─────
        #   before_json / after_json: get_disc_breakdown() right before the
        #                 paycheck lands and right after the split is applied
        #   split_json:  the waterfall, the transfers made and the donation
        #                 settings it replaced (so the run can be undone)
        #   status:      pending → applied | skipped; applied → undone
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS paycheck_runs (
                id               INTEGER PRIMARY KEY AUTOINCREMENT,
                created_at       TEXT    NOT NULL DEFAULT (DATETIME('now', 'localtime')),
                account_id       INTEGER,
                paycheck_amount  REAL    NOT NULL DEFAULT 0,
                status           TEXT    NOT NULL DEFAULT 'pending'
                                 CHECK(status IN ('pending', 'applied', 'skipped', 'undone')),
                disc_before      REAL,
                disc_after       REAL,
                before_json      TEXT    NOT NULL DEFAULT '{}',
                after_json       TEXT    NOT NULL DEFAULT '{}',
                split_json       TEXT    NOT NULL DEFAULT '{}',
                applied_at       TEXT
            )
            """
        )
        # cycle_period: the budget cycle (YYYY-MM) an applied run paid for. The
        # first paycheck of a cycle opens it; later ones only add donation and Life.
        run_cols = {r[1] for r in conn.execute("PRAGMA table_info(paycheck_runs)")}
        if "cycle_period" not in run_cols:
            conn.execute(
                "ALTER TABLE paycheck_runs ADD COLUMN cycle_period TEXT NOT NULL DEFAULT ''"
            )
            conn.execute(
                "UPDATE paycheck_runs SET cycle_period ="
                " COALESCE(json_extract(split_json, '$.cycle.period'), '')"
                " WHERE status = 'applied'"
            )
        conn.commit()

        # applied_seq: the order runs were applied in, which is not always the order
        # they were added in. Undo must go backwards through it.
        if "applied_seq" not in run_cols:
            conn.execute("ALTER TABLE paycheck_runs ADD COLUMN applied_seq INTEGER NOT NULL DEFAULT 0")
            for seq, (run_id,) in enumerate(conn.execute(
                "SELECT id FROM paycheck_runs WHERE status = 'applied' ORDER BY applied_at, id"
            ).fetchall(), start=1):
                conn.execute("UPDATE paycheck_runs SET applied_seq = ? WHERE id = ?", (seq, run_id))
        conn.commit()

        # ── next month plan: a planning copy of the budget checklist ───────────
        #   Kept apart from budget_items so planning never moves the DISC balance.
        #   is_included: 1 = counted in the needed paycheck
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS next_month_items (
                id            INTEGER PRIMARY KEY AUTOINCREMENT,
                category      TEXT    NOT NULL,
                description   TEXT    NOT NULL DEFAULT '',
                amount        REAL    NOT NULL CHECK(amount >= 0),
                is_included   INTEGER NOT NULL DEFAULT 1
            )
            """
        )
        conn.commit()

        # ── card statement payments ────────────────────────────────────────────
        #   statement_payments:       one row per "Pay statement", keyed by its
        #                             card Credit transaction (bank_id NULL = the
        #                             bank balance was not touched)
        #   statement_payment_covers: each installment the payment moved forward,
        #                             with its statement_paid_through before, so
        #                             undoing the payment restores it exactly
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS statement_payments (
                txn_id    INTEGER PRIMARY KEY,
                card_id   INTEGER NOT NULL,
                bank_id   INTEGER,
                amount    REAL    NOT NULL,
                paid_on   TEXT    NOT NULL
            )
            """
        )
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS statement_payment_covers (
                id                INTEGER PRIMARY KEY AUTOINCREMENT,
                txn_id            INTEGER NOT NULL,
                installment_id    INTEGER NOT NULL,
                prev_paid_through TEXT    NOT NULL,
                paid_through      TEXT    NOT NULL
            )
            """
        )
        # prebilled = 1: the payment came before the statement day, so the month
        # was billed by the payment itself and undoing it puts the month back on hold.
        cover_cols = {r[1] for r in conn.execute("PRAGMA table_info(statement_payment_covers)")}
        if "prebilled" not in cover_cols:
            conn.execute("ALTER TABLE statement_payment_covers"
                         " ADD COLUMN prebilled INTEGER NOT NULL DEFAULT 0")
        conn.commit()

        # ── bank SMS: CIB alerts sent by the iPhone Shortcut or pasted ─────────
        #   accounts.sms_digits: the last digits the bank's SMS use for this
        #                 account, comma-separated ("1111,2222,3333"): one card
        #                 can have several numbers, and Payroll has its account
        #                 number and its debit card.
        #   bank_messages.parsed_json: bank_sms.parse() output
        #   result_json:  what applying did, so it can be undone exactly
        #   balance_set:  1 = applying set the bank balance to the SMS figure
        #   pair_id:      a card payment and the account debit that paid it
        account_cols = {r[1] for r in conn.execute("PRAGMA table_info(accounts)")}
        if "sms_digits" not in account_cols:
            conn.execute("ALTER TABLE accounts ADD COLUMN sms_digits TEXT NOT NULL DEFAULT ''")
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS bank_messages (
                id           INTEGER PRIMARY KEY AUTOINCREMENT,
                received_at  TEXT    NOT NULL DEFAULT (DATETIME('now', 'localtime')),
                source       TEXT    NOT NULL DEFAULT 'paste',
                raw_text     TEXT    NOT NULL,
                text_hash    TEXT    NOT NULL,
                kind         TEXT    NOT NULL,
                parsed_json  TEXT    NOT NULL DEFAULT '{}',
                event_at     TEXT    NOT NULL DEFAULT '',
                account_id   INTEGER,
                status       TEXT    NOT NULL DEFAULT 'pending'
                             CHECK(status IN ('pending', 'applied', 'ignored')),
                note         TEXT    NOT NULL DEFAULT '',
                result_json  TEXT    NOT NULL DEFAULT '{}',
                balance_set  INTEGER NOT NULL DEFAULT 0,
                pair_id      INTEGER,
                applied_at   TEXT
            )
            """
        )
        conn.execute("CREATE INDEX IF NOT EXISTS idx_bank_messages_hash ON bank_messages(text_hash)")
        # card_holders: a card number used by someone else (a supplementary card).
        #   It shares its account's limit, and every charge on it is owed by
        #   that person (persons.uid); refunds come off what they owe.
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS card_holders (
                digits      TEXT    PRIMARY KEY,
                account_id  INTEGER NOT NULL,
                uid         TEXT    NOT NULL,
                label       TEXT    NOT NULL DEFAULT '',
                created_at  TEXT    NOT NULL DEFAULT (DATETIME('now', 'localtime'))
            )
            """
        )
        # Looked up on every page or every bank SMS. (balances is rebuilt above, which
        # drops its index each time.)
        for name, columns in (("balances", "balance_type, record_date, id"), ("transactions", "card_id, id"),
                              ("debt_transactions", "uid"), ("bank_messages", "status, event_at, id"),
                              ("disc_log", "logged_at"), ("event_log", "entity_type, id")):
            conn.execute(f"CREATE INDEX IF NOT EXISTS idx_{name}_lookup ON {name}({columns})")
        # Savings accounts, currencies and account details (2026-12-25). Every account has
        # an explicit currency (existing ones are EGP); a foreign one counts at its rate,
        # the person's own when fx_own is 1, else the published one (features/currency.py).
        account_cols = {r[1] for r in conn.execute("PRAGMA table_info(accounts)")}
        for col, ddl in (("is_savings", "INTEGER NOT NULL DEFAULT 0"),
                         ("counts_in_disc", "INTEGER NOT NULL DEFAULT 1"),
                         ("currency", "TEXT NOT NULL DEFAULT 'EGP'"),
                         ("fx_rate", "REAL NOT NULL DEFAULT 0"),
                         ("fx_own", "INTEGER NOT NULL DEFAULT 0"),
                         ("account_number", "TEXT NOT NULL DEFAULT ''"),
                         ("hotline", "TEXT NOT NULL DEFAULT ''")):
            if col not in account_cols:
                conn.execute(f"ALTER TABLE accounts ADD COLUMN {col} {ddl}")
        # Budget items may be priced in another currency: the amount is always the main
        # currency's estimate, the foreign amount and the rate are kept beside it.
        budget_cols = {r[1] for r in conn.execute("PRAGMA table_info(budget_items)")}
        for col, ddl in (("currency", "TEXT NOT NULL DEFAULT ''"),
                         ("foreign_amount", "REAL NOT NULL DEFAULT 0"),
                         ("fx_rate", "REAL NOT NULL DEFAULT 0"),
                         ("fx_own", "INTEGER NOT NULL DEFAULT 0")):
            if col not in budget_cols:
                conn.execute(f"ALTER TABLE budget_items ADD COLUMN {col} {ddl}")
        conn.execute("CREATE INDEX IF NOT EXISTS idx_bank_messages_account"
                     " ON bank_messages(account_id, status, event_at)")
        conn.commit()

    # ==================================================================
    # SAVINGS AND BACKUP BALANCES  (daily snapshots in the balances table)
    #   Savings_Account: the savings bucket of the Life plan
    #   Life_Backup:     the off-record backup fund. Nothing sums every
    #                    balance_type, so it stays out of DISC and all totals.
    # ==================================================================

    def _upsert_daily_balance(self, balance_type: str, amount: float) -> None:
        """Store *amount* as today's snapshot, keeping one row per day."""
        today = str(date.today())
        amount = round(amount, 2)
        self._execute(
            "DELETE FROM balances WHERE balance_type = ? AND record_date = ?",
            (balance_type, today),
        )
        self._execute(
            "INSERT INTO balances (record_date, balance_type, amount) VALUES (?, ?, ?)",
            (today, balance_type, amount),
        )

    def _latest_typed_balance(self, balance_type: str) -> float:
        row = self._execute(
            "SELECT amount FROM balances WHERE balance_type = ?"
            " ORDER BY record_date DESC, id DESC LIMIT 1",
            (balance_type,),
            fetch="one",
        )
        return round(row["amount"], 2) if row else 0.0

    def _typed_balance_history(self, balance_type: str) -> list[sqlite3.Row]:
        return self._execute(
            "SELECT id, record_date, amount FROM balances"
            " WHERE balance_type = ? ORDER BY record_date ASC, id ASC",
            (balance_type,),
            fetch="all",
        )

    def update_savings_balance(self, amount: float) -> None:
        """Upsert today's Savings_Account balance (one record per calendar day)."""
        self._upsert_daily_balance(SAVINGS_KEY, amount)

    def get_latest_savings_balance(self) -> float:
        """Return the most recent Savings_Account balance, or 0.0 if none."""
        return self._latest_typed_balance(SAVINGS_KEY)

    def update_backup_balance(self, amount: float) -> None:
        """Upsert today's off-record backup fund balance."""
        self._upsert_daily_balance(LIFE_BACKUP_KEY, amount)

    def get_latest_backup_balance(self) -> float:
        return self._latest_typed_balance(LIFE_BACKUP_KEY)

    def get_backup_history(self) -> list[sqlite3.Row]:
        """Return all backup fund snapshots ordered by date ascending."""
        return self._typed_balance_history(LIFE_BACKUP_KEY)

    # ==================================================================
    # BALANCES  (general-purpose snapshots for Payroll, Credit Card, etc.)
    # ==================================================================

    def add_balance(self, balance_type: str, amount: float, record_date: str | None = None) -> int:
        """Insert a new balance snapshot. Returns the new row id."""
        record_date = record_date or str(date.today())
        return self._execute(
            "INSERT INTO balances (record_date, balance_type, amount) VALUES (?, ?, ?)",
            (record_date, balance_type, amount),
        )

    def get_all_balances(self) -> list[sqlite3.Row]:
        return self._execute("SELECT * FROM balances ORDER BY record_date DESC, id DESC", fetch="all")

    def get_latest_balance(self, balance_type: str) -> sqlite3.Row | None:
        """Return the single most-recent balance row for *balance_type*."""
        return self._execute(
            "SELECT * FROM balances WHERE balance_type = ? ORDER BY record_date DESC, id DESC LIMIT 1",
            (balance_type,),
            fetch="one",
        )

    def update_balance(self, row_id: int, amount: float, record_date: str | None = None) -> None:
        if record_date:
            self._execute(
                "UPDATE balances SET amount = ?, record_date = ? WHERE id = ?",
                (amount, record_date, row_id),
            )
        else:
            self._execute("UPDATE balances SET amount = ? WHERE id = ?", (amount, row_id))

    def delete_balance(self, row_id: int) -> None:
        self._execute("DELETE FROM balances WHERE id = ?", (row_id,))

    def get_savings_history(self) -> list[sqlite3.Row]:
        """Return all Savings_Account balance snapshots ordered by date ascending."""
        return self._typed_balance_history(SAVINGS_KEY)

    # ==================================================================
    # ACCOUNTS  (bank accounts and credit cards)
    # ==================================================================

    def _account_dict(self, row: sqlite3.Row) -> dict:
        account = dict(row)
        account["is_primary"] = row["balance_key"] in (PRIMARY_BANK_KEY, PRIMARY_CARD_KEY)
        if row["balance_key"] == PRIMARY_CARD_KEY:
            try:
                account["credit_limit"] = float(self.get_setting("cc_limit", "0") or 0)
            except ValueError:
                account["credit_limit"] = 0.0
        return account

    def get_accounts(self, kind: str) -> list[dict]:
        """Return the active accounts of *kind* ('bank' | 'card'), oldest first."""
        rows = self._execute(
            "SELECT * FROM accounts WHERE kind = ? AND is_archived = 0 ORDER BY id",
            (kind,),
            fetch="all",
        )
        return [self._account_dict(row) for row in rows]

    def get_all_accounts(self) -> list[dict]:
        """Every account, archived ones too (for history), oldest first."""
        rows = self._execute("SELECT * FROM accounts ORDER BY id", fetch="all")
        return [self._account_dict(row) for row in rows]

    def get_account(self, account_id: int) -> dict | None:
        row = self._execute("SELECT * FROM accounts WHERE id = ?", (account_id,), fetch="one")
        return self._account_dict(row) if row else None

    def get_primary_account(self, kind: str) -> dict:
        key = PRIMARY_CARD_KEY if kind == "card" else PRIMARY_BANK_KEY
        row = self._execute("SELECT * FROM accounts WHERE balance_key = ?", (key,), fetch="one")
        return self._account_dict(row)

    def add_account(
        self, kind: str, name: str, credit_limit: float = 0.0, cutoff_day: int = 0
    ) -> int:
        return self._execute(
            "INSERT INTO accounts (kind, name, balance_key, credit_limit, cutoff_day)"
            " VALUES (?, ?, ?, ?, ?)",
            (kind, name, f"{kind}:{uuid.uuid4().hex}", credit_limit, cutoff_day),
        )

    def update_account(
        self, account: dict, name: str, credit_limit: float = 0.0, cutoff_day: int = 0,
        sms_digits: str | None = None,
    ) -> None:
        self._execute(
            "UPDATE accounts SET name = ?, credit_limit = ?, cutoff_day = ? WHERE id = ?",
            (name, credit_limit, cutoff_day, account["id"]),
        )
        if sms_digits is not None:
            self.set_account_sms_digits(account["id"], sms_digits)
        if account["balance_key"] == PRIMARY_CARD_KEY:
            self.set_setting("cc_limit", str(credit_limit))

    def set_account_sms_digits(self, account_id: int, sms_digits: str) -> None:
        self._execute("UPDATE accounts SET sms_digits = ? WHERE id = ?", (sms_digits, account_id))

    def find_account_by_sms_digits(self, digits: str, kind: str) -> dict | None:
        """The active account of *kind* whose bank-SMS numbers include *digits*."""
        if not digits:
            return None
        for account in self.get_accounts(kind):
            if digits in [d for d in (account.get("sms_digits") or "").split(",") if d]:
                return account
        return None

    def archive_account(self, account_id: int) -> None:
        """Hide an account. Its transaction history is kept."""
        self._execute("UPDATE accounts SET is_archived = 1 WHERE id = ?", (account_id,))

    def mark_account_verified(self, account_id: int, day: str | None = None) -> None:
        """Record that the user entered or confirmed this balance today (or on *day*)."""
        self._execute(
            "UPDATE accounts SET last_verified = ? WHERE id = ?",
            (day or str(date.today()), account_id),
        )

    def get_account_balance(self, account: dict) -> float:
        """Return a bank account's latest balance, or 0.0 if none."""
        row = self.get_latest_balance(account["balance_key"])
        return round(float(row["amount"]), 2) if row else 0.0

    def set_account_balance(self, account: dict, amount: float) -> None:
        """Replace the account's latest balance snapshot, creating one if needed."""
        amount = round(amount, 2)
        row = self.get_latest_balance(account["balance_key"])
        if row:
            self.update_balance(row["id"], amount)
        else:
            self.add_balance(account["balance_key"], amount)

    def get_pay_day(self) -> int:
        """The day of the month the user is paid (1-31); 1 when not set."""
        try:
            day = int(float(self.get_setting("pay_day", "1") or 1))
        except ValueError:
            day = 1
        return min(max(day, 1), 31)

    def _next_bill_hold(self, card: dict, today: date) -> tuple[bool, date]:
        """Whether *card*'s next-statement installment months wait for payday.

        From the card's latest statement day, the next statement's installment
        months are held until a paycheck is recorded or the pay day arrives,
        whichever comes first: each paycheck pays one card bill. Returns
        (held, release date by pay day).
        """
        y, m = (int(part) for part in
                cc_latest_closed_period(today, card["cutoff_day"]).split("-"))
        last_cut = date(y, m, cc_cutoff_day(y, m, card["cutoff_day"]))
        if cc_next_cutoff(today, card["cutoff_day"]) <= last_cut:
            return False, last_cut   # statement day: the bank bills these months today
        pay_day = self.get_pay_day()
        release = date(y, m, min(pay_day, calendar.monthrange(y, m)[1]))
        if release < last_cut:
            y, m = (y + 1, 1) if m == 12 else (y, m + 1)
            release = date(y, m, min(pay_day, calendar.monthrange(y, m)[1]))
        if today >= release:
            return False, release
        return not self.has_paycheck_since(last_cut.isoformat()), release

    def get_card_state(self, card: dict) -> dict:
        """Return *card* with its balances and statement cutoff details.

        The stored balance is the *available* credit; with no balance row or no
        transactions on the card, the full limit is available.
        """
        limit = card["credit_limit"]
        row = self.get_latest_balance(card["balance_key"])
        has_txns = self._execute(
            "SELECT 1 FROM transactions WHERE card_id = ? OR (card_id IS NULL AND ?) LIMIT 1",
            (card["id"], card["balance_key"] == PRIMARY_CARD_KEY),
            fetch="one",
        )
        available = round(float(row["amount"]) if row and has_txns else limit, 2)
        used = limit - available
        raw_outstanding = max(used, 0.0)
        amount_on_hold = self.get_cc_installments_amount_on_hold(card)
        today = date.today()
        next_cutoff = cc_next_cutoff(today, card["cutoff_day"])
        period = next_cutoff.strftime("%Y-%m")
        # Owed now = used limit less the months the bank still holds: purchases plus
        # billed installment months, less payments. Below zero it is a credit (paid
        # more than was owed), which stays on the card for the next purchases.
        outstanding = round(used - amount_on_hold, 2)
        statement_installments = self.get_cc_installments_for_statement(card, period)
        installments_to_bill = round(sum(i["amount"] for i in statement_installments), 2)
        # Right after a statement is paid, the next one's installment months wait
        # for the paycheck that pays them (see _next_bill_hold). Purchases and
        # billed months are never held.
        held, held_until = self._next_bill_hold(card, today)
        held_total = installments_to_bill if held else 0.0
        # How CIB works out the amount due: billed installment months in full, plus
        # purchases if they are above zero. A credit lowers purchases only; it never
        # pays an installment month (Nov-26: 3 months billed, EGP 4,566.41 due, while
        # the card held a credit of EGP 1,417.07).
        billed_unpaid = self.get_cc_billed_unpaid_months(card)
        billed_total = round(sum(m["amount"] for m in billed_unpaid), 2)
        purchases = round(outstanding - billed_total, 2)
        spending = purchases if purchases > 0 else 0.0
        credit = -purchases if purchases < 0 else 0.0
        if limit <= 0:
            warning = ("Set this card's credit limit. Without it, what you owe on the "
                       "card can't be counted.")
        elif used < -0.01:
            warning = ("The available balance is above the card's limit. Check the limit "
                       "and the available balance against your bank app.")
        else:
            warning = ""
        return {
            **card,
            "warning": warning,
            "statement_due": {
                "installments": billed_unpaid,
                "installments_total": billed_total,
                "spending": spending,
                "total": round(spending + billed_total, 2),
            },
            "available": available,
            "raw_outstanding": round(raw_outstanding, 2),
            "amount_on_hold": amount_on_hold,
            "hold_months_count": sum(r["remaining_months"] for r in self._active_cc_plans(card)),
            "outstanding": outstanding,
            "credit": credit,
            "next_cutoff": next_cutoff.isoformat(),
            "days_to_cutoff": (next_cutoff - today).days,
            "statement_period": period,
            "statement_installments": statement_installments,
            "statement_installments_total": installments_to_bill,
            # The next statement: months billed and still unpaid, the months it will
            # bill, and purchases above any credit.
            "statement_estimate": round(billed_total + installments_to_bill + spending, 2),
            # What DISC sets aside for this card: the statement less any credit (the
            # credit is money already on the card), without the next statement's
            # installment months while they wait for payday.
            "statement_owed": round(outstanding + installments_to_bill - held_total, 2),
            "installments_held": held,
            "held_installments_total": round(held_total, 2),
            "held_until": held_until.isoformat(),
        }

    # ==================================================================
    # TRANSACTIONS
    # ==================================================================

    def add_transaction(
        self,
        amount: float,
        txn_type: str,
        description: str = "",
        txn_date: str | None = None,
        card_id: int | None = None,
    ) -> int:
        txn_date = txn_date or str(date.today())
        return self._execute(
            "INSERT INTO transactions (txn_date, amount, txn_type, description, card_id)"
            " VALUES (?, ?, ?, ?, ?)",
            (txn_date, amount, txn_type, description, card_id),
        )

    def get_all_transactions(self, card: dict | None = None) -> list[sqlite3.Row]:
        """Return transactions newest first with their card's name, optionally for one card."""
        sql = (
            "SELECT t.*, a.name AS card_name FROM transactions t"
            " JOIN accounts a ON a.id = COALESCE(t.card_id, ?)"
        )
        params = (self.get_primary_account("card")["id"],)
        if card:
            sql += " WHERE a.id = ?"
            params += (card["id"],)
        return self._execute(f"{sql} ORDER BY t.txn_date DESC, t.id DESC", params, fetch="all")

    def get_all_transactions_full(self) -> list[sqlite3.Row]:
        """Return every transaction row with no limit, newest first."""
        return self.get_all_transactions()

    def get_transaction(self, row_id: int) -> sqlite3.Row | None:
        return self._execute("SELECT * FROM transactions WHERE id = ?", (row_id,), fetch="one")

    def update_transaction(
        self,
        row_id: int,
        amount: float | None = None,
        txn_type: str | None = None,
        description: str | None = None,
        txn_date: str | None = None,
    ) -> None:
        row = self.get_transaction(row_id)
        if row is None:
            raise ValueError(f"Transaction id={row_id} not found.")
        self._execute(
            "UPDATE transactions SET txn_date=?, amount=?, txn_type=?, description=? WHERE id=?",
            (
                txn_date or row["txn_date"],
                amount if amount is not None else row["amount"],
                txn_type or row["txn_type"],
                description if description is not None else row["description"],
                row_id,
            ),
        )

    def delete_transaction(self, row_id: int) -> None:
        self._execute("DELETE FROM transactions WHERE id = ?", (row_id,))
        ledger.card_txn_removed(self, row_id)

    # ==================================================================
    # BUDGET ITEMS
    # ==================================================================

    def add_budget_item(
        self,
        category: str,
        amount: float,
        description: str = "",
        is_checked: bool = False,
        billing_day: int = 0,
        is_subscription: bool = False,
        currency: str = "",
        foreign_amount: float = 0.0,
        fx_rate: float = 0.0,
        fx_own: bool = False,
    ) -> int:
        return self._execute(
            "INSERT INTO budget_items"
            " (category, description, amount, is_checked, billing_day, is_subscription,"
            "  currency, foreign_amount, fx_rate, fx_own)"
            " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            (category, description, amount, int(is_checked), billing_day,
             int(is_subscription or category == categories.SUBSCRIPTIONS),
             currency, foreign_amount, fx_rate, int(fx_own)),
        )

    def set_budget_item_currency(self, row_id: int, currency: str, foreign_amount: float, fx_rate: float,
                                 fx_own: bool, amount: float) -> None:
        """What an item costs in another currency ('' = the main one), and what that comes to."""
        self._execute("UPDATE budget_items SET currency = ?, foreign_amount = ?, fx_rate = ?, fx_own = ?, amount = ?"
                      " WHERE id = ?", (currency, foreign_amount, fx_rate, int(fx_own), amount, row_id))
        ledger.sync_budget(self, row_id, edited=True)

    def get_all_budget_items(self) -> list[sqlite3.Row]:
        return self._execute("SELECT * FROM budget_items ORDER BY category, id", fetch="all")

    def get_budget_item(self, row_id: int) -> sqlite3.Row | None:
        return self._execute("SELECT * FROM budget_items WHERE id = ?", (row_id,), fetch="one")

    def update_budget_item(
        self,
        row_id: int,
        category: str | None = None,
        description: str | None = None,
        amount: float | None = None,
        is_checked: bool | None = None,
        billing_day: int | None = None,
        paid_amount: float | None = None,
        is_subscription: bool | None = None,
    ) -> None:
        row = self.get_budget_item(row_id)
        if row is None:
            raise ValueError(f"Budget item id={row_id} not found.")
        
        # Determine paid_amount handling if missing in row for some edge case
        current_paid_amount = row["paid_amount"] if "paid_amount" in row.keys() else 0.0
        
        self._execute(
            "UPDATE budget_items SET category=?, description=?, amount=?, is_checked=?, billing_day=?, paid_amount=?,"
            " is_subscription=? WHERE id=?",
            (
                category or row["category"],
                description if description is not None else row["description"],
                amount if amount is not None else row["amount"],
                int(is_checked) if is_checked is not None else row["is_checked"],
                billing_day if billing_day is not None else row["billing_day"],
                paid_amount if paid_amount is not None else current_paid_amount,
                int((category or row["category"]) == categories.SUBSCRIPTIONS
                    or (row["is_subscription"] if is_subscription is None else is_subscription)),
                row_id,
            ),
        )
        ledger.sync_budget(self, row_id, edited=any(v is not None for v in (category, description, amount)))

    # ==================================================================
    # NEXT MONTH PLAN
    # ==================================================================

    def get_all_next_month_items(self) -> list[sqlite3.Row]:
        return self._execute(
            "SELECT * FROM next_month_items ORDER BY category, id", fetch="all"
        )

    def add_next_month_item(self, category: str, amount: float, description: str = "") -> int:
        return self._execute(
            "INSERT INTO next_month_items (category, description, amount) VALUES (?, ?, ?)",
            (category, description, amount),
        )

    def update_next_month_item(
        self, row_id: int, category: str, description: str, amount: float
    ) -> None:
        self._execute(
            "UPDATE next_month_items SET category=?, description=?, amount=? WHERE id=?",
            (category, description, amount, row_id),
        )

    def toggle_next_month_item(self, row_id: int) -> None:
        self._execute(
            "UPDATE next_month_items SET is_included = ((is_included + 1) % 2) WHERE id = ?",
            (row_id,),
        )

    def delete_next_month_item(self, row_id: int) -> None:
        self._execute("DELETE FROM next_month_items WHERE id = ?", (row_id,))

    def replace_next_month_items(self, items: list[tuple[str, str, float]]) -> None:
        """Replace the whole plan with *items* (category, description, amount) atomically."""
        with self._lock:
            conn = self._get_connection()
            try:
                conn.execute("BEGIN")
                conn.execute("DELETE FROM next_month_items")
                conn.executemany(
                    "INSERT INTO next_month_items (category, description, amount) VALUES (?, ?, ?)",
                    items,
                )
                conn.commit()
            except Exception:
                conn.rollback()
                raise

    def get_subscription_items(self) -> list[sqlite3.Row]:
        """Return all checked subscription budget items that have a billing day set."""
        return self._execute(
            "SELECT * FROM budget_items WHERE (is_subscription = 1 OR category = 'Subscriptions')"
            " AND is_checked = 1 AND billing_day > 0",
            fetch="all",
        )

    def update_subscription_deducted(self, row_id: int, period: str) -> None:
        """Record that this subscription was auto-deducted for *period* (YYYY-MM)."""
        self._execute(
            "UPDATE budget_items SET last_auto_deducted = ? WHERE id = ?",
            (period, row_id),
        )

    def set_budget_item_checked(self, row_id: int, checked: bool) -> None:
        """Explicitly set the is_checked flag for a budget item."""
        self._execute(
            "UPDATE budget_items SET is_checked = ? WHERE id = ?",
            (int(checked), row_id),
        )
        ledger.sync_budget(self, row_id)

    def toggle_budget_item_checked(self, row_id: int) -> None:
        """Flip the is_checked flag for the given budget item."""
        self._execute(
            "UPDATE budget_items SET is_checked = ((is_checked + 1) % 2) WHERE id = ?",
            (row_id,),
        )
        ledger.sync_budget(self, row_id)

    def log_budget_event(
        self,
        item_id: int,
        description: str,
        category: str,
        amount: float,
        action: str,
    ) -> None:
        """Insert a row into budget_history recording a check/uncheck event."""
        self._execute(
            """
            INSERT INTO budget_history (item_id, item_description, category, amount, action)
            VALUES (?, ?, ?, ?, ?)
            """,
            (item_id, description, category, amount, action),
        )

    def get_budget_history(self, limit: int = 500) -> list[sqlite3.Row]:
        """Return up to *limit* budget history rows, newest first."""
        return self._execute(
            "SELECT * FROM budget_history ORDER BY logged_at DESC LIMIT ?",
            (limit,),
            fetch="all",
        )

    def get_budget_history_monthly(self) -> list[sqlite3.Row]:
        """Return per-month aggregates of budget check/uncheck events."""
        return self._execute(
            """
            SELECT
                strftime('%Y-%m', logged_at) AS month,
                COALESCE(SUM(CASE WHEN action = 'checked'   THEN amount ELSE 0 END), 0) AS total_checked,
                COALESCE(SUM(CASE WHEN action = 'unchecked' THEN amount ELSE 0 END), 0) AS total_unchecked,
                COUNT(*) AS event_count
            FROM budget_history
            GROUP BY strftime('%Y-%m', logged_at)
            ORDER BY month ASC
            """,
            fetch="all",
        )

    # ── the user's own categories ──────────────────────────────────────────

    def get_own_categories(self) -> list[dict]:
        return [dict(r) for r in self._execute(
            "SELECT id, name, need FROM budget_categories ORDER BY name COLLATE NOCASE", fetch="all")]

    def add_own_category(self, name: str, need: str) -> int:
        return self._execute("INSERT INTO budget_categories (name, need) VALUES (?, ?)", (name, need))

    def delete_own_category(self, category_id: int) -> None:
        self._execute("DELETE FROM budget_categories WHERE id = ?", (category_id,))

    def get_categories_in_use(self) -> list[str]:
        """Category names found on budget and next month items."""
        return [r["category"] for r in self._execute(
            "SELECT category FROM budget_items UNION SELECT category FROM next_month_items", fetch="all")]

    def delete_budget_item(self, row_id: int) -> None:
        self._execute("DELETE FROM budget_items WHERE id = ?", (row_id,))

    def get_budget_totals(self) -> tuple[float, float]:
        """Return (total_all, total_checked) for all budget items in one query."""
        row = self._execute(
            """
            SELECT
                COALESCE(SUM(amount), 0)                        AS total_all,
                COALESCE(SUM(CASE WHEN is_checked=1 THEN amount ELSE MIN(paid_amount, amount) END), 0) AS total_checked
            FROM budget_items
            """,
            fetch="one",
        )
        if row:
            return round(row["total_all"], 2), round(row["total_checked"], 2)
        return 0.0, 0.0

    # ==================================================================
    # APP SETTINGS
    # ==================================================================

    def get_setting(self, key: str, default: str = "") -> str:
        """Return the stored value for *key*, or *default* if absent."""
        row = self._execute(
            "SELECT value FROM app_settings WHERE key = ?",
            (key,),
            fetch="one",
        )
        return row["value"] if row else default

    def set_setting(self, key: str, value: str) -> None:
        """Upsert a key/value pair in app_settings."""
        self._execute(
            "INSERT INTO app_settings (key, value) VALUES (?, ?)"
            " ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            (key, value),
        )

    # ==================================================================
    # DONATIONS
    # ==================================================================

    def add_donation(self, amount: float, description: str = "", donation_date: str | None = None) -> int:
        donation_date = donation_date or str(date.today())
        return self._execute(
            "INSERT INTO donations (donation_date, amount, description) VALUES (?, ?, ?)",
            (donation_date, amount, description),
        )

    def get_all_donations(self) -> list[sqlite3.Row]:
        return self._execute("SELECT * FROM donations ORDER BY donation_date DESC, id DESC", fetch="all")

    def get_donation(self, row_id: int) -> sqlite3.Row | None:
        return self._execute("SELECT * FROM donations WHERE id = ?", (row_id,), fetch="one")

    def update_donation(
        self,
        row_id: int,
        amount: float | None = None,
        description: str | None = None,
        donation_date: str | None = None,
    ) -> None:
        row = self.get_donation(row_id)
        if row is None:
            raise ValueError(f"Donation id={row_id} not found.")
        self._execute(
            "UPDATE donations SET donation_date=?, amount=?, description=? WHERE id=?",
            (
                donation_date or row["donation_date"],
                amount if amount is not None else row["amount"],
                description if description is not None else row["description"],
                row_id,
            ),
        )

    def delete_donation(self, row_id: int) -> None:
        self._execute("DELETE FROM donations WHERE id = ?", (row_id,))

    def get_monthly_donations(self, year: int, month: int) -> list[sqlite3.Row]:
        """Return all donations whose donation_date falls in the given year/month."""
        prefix = f"{year:04d}-{month:02d}"
        return self._execute(
            "SELECT * FROM donations WHERE donation_date LIKE ? ORDER BY donation_date DESC, id DESC",
            (f"{prefix}%",),
            fetch="all",
        )

    def get_monthly_donations_total(self, year: int, month: int) -> float:
        """Return the sum of donations for the given year/month."""
        prefix = f"{year:04d}-{month:02d}"
        row = self._execute(
            "SELECT COALESCE(SUM(amount), 0) AS total FROM donations WHERE donation_date LIKE ?",
            (f"{prefix}%",),
            fetch="one",
        )
        return round(row["total"], 2) if row else 0.0

    def get_budget_period(self) -> str:
        """Return the budget cycle month (YYYY-MM) that installment ticks belong to.

        A paycheck received late in a month opens the next month's cycle early, so
        the stored cycle may run ahead of the calendar but never behind it.
        """
        calendar_period = date.today().strftime("%Y-%m")
        return max(calendar_period, self.get_setting("budget_cycle_period", "") or "")

    def _donation_start_id(self) -> int:
        """The last donation of the month before. A new donation month can start on a
        day that already has donations; those belong to the month that just closed."""
        try:
            return int(self.get_setting("donation_start_id", "0") or 0)
        except ValueError:
            return 0

    def get_last_donation_id(self) -> int:
        return self._execute("SELECT COALESCE(MAX(id), 0) AS n FROM donations", fetch="one")["n"]

    def get_current_period_donations_total(self) -> float:
        """Return the sum of donations since the current period start date."""
        start_date = self.get_setting("donation_start_date", "")
        if not start_date:
            today = date.today()
            start_date = f"{today.year}-{today.month:02d}-01"
        row = self._execute(
            "SELECT COALESCE(SUM(amount), 0) AS total FROM donations"
            " WHERE donation_date >= ? AND id > ?",
            (start_date, self._donation_start_id()),
            fetch="one",
        )
        return round(row["total"], 2) if row else 0.0

    # ==================================================================
    # LEGACY DEBTS  (kept for backward compatibility — do not use for new code)
    # ==================================================================

    def add_debt(self, entity_name: str, amount: float, debt_type: str, status: str = "Outstanding") -> int:
        return self._execute(
            "INSERT INTO debts (entity_name, amount, debt_type, status) VALUES (?, ?, ?, ?)",
            (entity_name, amount, debt_type, status),
        )

    def get_all_debts(self) -> list[sqlite3.Row]:
        return self._execute("SELECT * FROM debts ORDER BY status, debt_type, id", fetch="all")

    def get_debt(self, row_id: int) -> sqlite3.Row | None:
        return self._execute("SELECT * FROM debts WHERE id = ?", (row_id,), fetch="one")

    def get_debts_by_type(self, debt_type: str, status: str = "Outstanding") -> list[sqlite3.Row]:
        return self._execute(
            "SELECT * FROM debts WHERE debt_type = ? AND status = ? ORDER BY id",
            (debt_type, status),
            fetch="all",
        )

    def settle_debt(self, row_id: int) -> None:
        self._execute("UPDATE debts SET status = 'Settled' WHERE id = ?", (row_id,))

    def delete_debt(self, row_id: int) -> None:
        self._execute("DELETE FROM debts WHERE id = ?", (row_id,))

    # ==================================================================
    # PERSONS
    # ==================================================================

    def add_person(self, uid: str, full_name: str) -> None:
        """Register a new person.  uid must be exactly 3 uppercase characters."""
        uid = uid.upper().strip()
        if len(uid) != 3:
            raise ValueError(f"UID must be exactly 3 characters, got '{uid}'.")
        self._execute(
            "INSERT INTO persons (uid, full_name) VALUES (?, ?)",
            (uid, full_name),
        )

    def get_person(self, uid: str) -> sqlite3.Row | None:
        """Return the persons row for *uid*, or None if not found."""
        return self._execute(
            "SELECT * FROM persons WHERE uid = ?",
            (uid.upper().strip(),),
            fetch="one",
        )

    def get_all_persons(self) -> list[sqlite3.Row]:
        return self._execute("SELECT * FROM persons ORDER BY uid", fetch="all")

    def update_person(self, uid: str, full_name: str) -> None:
        self._execute(
            "UPDATE persons SET full_name = ? WHERE uid = ?",
            (full_name, uid.upper().strip()),
        )

    def delete_person(self, uid: str) -> None:
        self._execute("DELETE FROM persons WHERE uid = ?", (uid.upper().strip(),))

    def set_person_archived(self, uid: str, archived: bool) -> None:
        self._execute(
            "UPDATE persons SET is_archived = ? WHERE uid = ?",
            (int(archived), uid.upper().strip()),
        )

    # ==================================================================
    # DEBT TRANSACTIONS
    # ==================================================================

    def add_debt_transaction(
        self,
        uid: str,
        txn_type: str,
        amount: float,
        txn_date: str | None = None,
        description: str | None = None,
        due_date: str = "",
    ) -> int:
        """
        Insert a new debt transaction.

        txn_type:
          'Gave'  — I gave money to this person  (they owe ME → positive balance)
          'Got'   — I received money from them   (I owe THEM → negative balance)
        """
        txn_date = txn_date or str(date.today())
        row_id = self._execute(
            "INSERT INTO debt_transactions (uid, txn_type, amount, txn_date, description, due_date) VALUES (?, ?, ?, ?, ?, ?)",
            (uid.upper().strip(), txn_type, amount, txn_date, description or "", due_date),
        )
        ledger.sync_transfers(self, amount, txn_date)
        return row_id

    def get_all_debt_transactions(self) -> list[sqlite3.Row]:
        return self._execute(
            """
            SELECT dt.id, dt.uid, p.full_name, dt.txn_type, dt.amount, dt.txn_date, dt.description, dt.due_date
            FROM   debt_transactions dt
            JOIN   persons p ON p.uid = dt.uid
            ORDER  BY dt.txn_date DESC, dt.id DESC
            """,
            fetch="all",
        )

    def get_debt_transactions_for(self, uid: str) -> list[sqlite3.Row]:
        """Return all transactions for a specific person, newest first."""
        return self._execute(
            "SELECT * FROM debt_transactions WHERE uid = ? ORDER BY txn_date DESC, id DESC",
            (uid.upper().strip(),),
            fetch="all",
        )

    def delete_debt_transaction(self, row_id: int) -> None:
        row = self._execute("SELECT * FROM debt_transactions WHERE id = ?", (row_id,), fetch="one")
        self._execute("DELETE FROM debt_transactions WHERE id = ?", (row_id,))
        if row:
            ledger.sync_transfers(self, row["amount"], row["txn_date"])

    def get_person_balance(self, uid: str) -> float:
        """
        Calculate a specific person's current net balance from their transactions.

        Formula:
            balance = SUM(amount WHERE txn_type = 'Gave')
                    - SUM(amount WHERE txn_type = 'Got')

        Positive  → they owe ME  (net receivable)
        Negative  → I owe THEM   (net payable)
        Zero      → settled
        """
        row = self._execute(
            """
            SELECT
                COALESCE(SUM(CASE WHEN txn_type = 'Gave' THEN  amount ELSE 0 END), 0)
              - COALESCE(SUM(CASE WHEN txn_type = 'Got'  THEN  amount ELSE 0 END), 0)
              AS balance
            FROM debt_transactions
            WHERE uid = ?
            """,
            (uid.upper().strip(),),
            fetch="one",
        )
        return round(row["balance"], 2) if row else 0.0

    def get_all_person_balances(self, include_archived: bool = False) -> list[sqlite3.Row]:
        """
        Return one row per person with their computed net balance.

        Columns: uid, full_name, balance, is_archived
        Positive balance → they owe ME (receivable).
        Negative balance → I owe THEM  (payable).
        """
        return self._execute(
            """
            SELECT
                p.uid,
                p.full_name,
                p.is_archived,
                p.phone,
                p.face,
                COALESCE(SUM(CASE WHEN dt.txn_type = 'Gave' THEN  dt.amount ELSE 0 END), 0)
              - COALESCE(SUM(CASE WHEN dt.txn_type = 'Got'  THEN  dt.amount ELSE 0 END), 0)
              AS balance
            FROM   persons p
            LEFT JOIN debt_transactions dt ON dt.uid = p.uid
            WHERE  (? = 1 OR p.is_archived = 0)
            GROUP  BY p.uid, p.full_name
            ORDER  BY p.uid
            """,
            (int(include_archived),),
            fetch="all",
        )

    # ==================================================================
    # BUCKET LIST
    # ==================================================================

    def add_bucketlist_item(self, item_name: str, cost: float = 0.0, is_acquired: bool = False) -> int:
        return self._execute(
            "INSERT INTO bucketlist (item_name, cost, is_acquired) VALUES (?, ?, ?)",
            (item_name, cost, int(is_acquired)),
        )

    def get_all_bucketlist_items(self) -> list[sqlite3.Row]:
        return self._execute("SELECT * FROM bucketlist ORDER BY is_acquired, item_name", fetch="all")

    def get_bucketlist_item(self, row_id: int) -> sqlite3.Row | None:
        return self._execute("SELECT * FROM bucketlist WHERE id = ?", (row_id,), fetch="one")

    def update_bucketlist_item(
        self,
        row_id: int,
        item_name: str | None = None,
        cost: float | None = None,
        is_acquired: bool | None = None,
    ) -> None:
        row = self.get_bucketlist_item(row_id)
        if row is None:
            raise ValueError(f"Bucket list item id={row_id} not found.")
        self._execute(
            "UPDATE bucketlist SET item_name=?, cost=?, is_acquired=? WHERE id=?",
            (
                item_name or row["item_name"],
                cost if cost is not None else row["cost"],
                int(is_acquired) if is_acquired is not None else row["is_acquired"],
                row_id,
            ),
        )

    def toggle_acquired(self, row_id: int) -> None:
        """Flip the is_acquired flag for a bucket-list item."""
        self._execute(
            "UPDATE bucketlist SET is_acquired = ((is_acquired + 1) % 2) WHERE id = ?",
            (row_id,),
        )

    def delete_bucketlist_item(self, row_id: int) -> None:
        self._execute("DELETE FROM bucketlist WHERE id = ?", (row_id,))

    # ==================================================================
    # ASSETS
    # ==================================================================

    def add_asset(
        self,
        asset_name: str,
        quantity: float,
        unit: str,
        estimated_value_egp: float,
    ) -> int:
        """Insert a new physical asset row.  Returns the new row id."""
        return self._execute(
            "INSERT INTO assets (asset_name, quantity, unit, estimated_value_egp, date_added)"
            " VALUES (?, ?, ?, ?, ?)",
            (asset_name, quantity, unit, estimated_value_egp, str(date.today())),
        )

    def get_all_assets(self) -> list[sqlite3.Row]:
        """Return all assets ordered by date_added descending."""
        return self._execute(
            "SELECT * FROM assets ORDER BY date_added DESC, id DESC",
            fetch="all",
        )

    def get_total_asset_value(self) -> float:
        """Return the SUM of estimated_value_egp across all assets, or 0.0."""
        row = self._execute(
            "SELECT COALESCE(SUM(estimated_value_egp), 0) AS total FROM assets",
            fetch="one",
        )
        return round(row["total"], 2) if row else 0.0

    # ==================================================================
    # INSTALLMENTS
    # ==================================================================

    @staticmethod
    def _compute_end_date(start_date_str: str, months: int) -> str:
        """Return the ISO date string for start_date + *months* calendar months."""
        from datetime import date as _date
        parts = start_date_str.split("-")
        y, m, d = int(parts[0]), int(parts[1]), int(parts[2])
        total_months = m + months
        end_y = y + (total_months - 1) // 12
        end_m = ((total_months - 1) % 12) + 1
        # Clamp day to the last valid day of the month
        import calendar
        last_day = calendar.monthrange(end_y, end_m)[1]
        end_d = min(d, last_day)
        return f"{end_y:04d}-{end_m:02d}-{end_d:02d}"

    def add_installment(
        self,
        product: str,
        total_amount: float,
        months: int,
        plan_type: str,
        fee_amount: float = 0.0,
        start_date: str | None = None,
        payment_day: int = 1,
        amount_paid_advance: float = 0.0,
        months_paid_advance: int = 0,
        is_cc_installment: bool = False,
        card_id: int | None = None,
    ) -> int:
        """Insert a new installment plan. Computed fields are auto-derived.

        A card plan follows the bank: the monthly amount is rounded down to the
        piaster (the last month takes the remainder), and it ends on the statement
        that bills its last month.
        """
        start_date = start_date or str(date.today())
        if is_cc_installment:
            monthly_amount = cc_monthly_amount(total_amount + fee_amount, months)
            card = self.get_account(card_id) if card_id else self.get_primary_account("card")
            end_date = cc_last_statement_date(start_date, months, card["cutoff_day"] if card else 0)
        else:
            monthly_amount = round((total_amount + fee_amount) / months, 2)
            end_date = self._compute_end_date(start_date, months)
        remaining_months = max(months - months_paid_advance, 0)
        return self._execute(
            """
            INSERT INTO installments
                (product, total_amount, months, plan_type, fee_amount,
                 monthly_amount, start_date, end_date, payment_day,
                 amount_paid_advance, months_paid_advance, remaining_months,
                 is_cc_installment, card_id)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            (product, total_amount, months, plan_type, fee_amount,
             monthly_amount, start_date, end_date, payment_day,
             amount_paid_advance, months_paid_advance, remaining_months,
             int(is_cc_installment), card_id),
        )

    def get_all_installments(self) -> list[sqlite3.Row]:
        return self._execute(
            "SELECT * FROM installments ORDER BY status, start_date DESC, id DESC",
            fetch="all",
        )

    def settle_installment(self, row_id: int) -> None:
        self._execute(
            "UPDATE installments SET status = 'settled' WHERE id = ?", (row_id,)
        )

    def update_installment_note(self, row_id: int, note: str) -> None:
        self._execute(
            "UPDATE installments SET note = ? WHERE id = ?",
            (note, row_id),
        )

    def pay_installment_month(self, row_id: int, period: str) -> bool:
        """Record one monthly payment for an installment.

        Decrements remaining_months by 1 and stamps last_paid_month = period (YYYY-MM).
        If remaining_months reaches 0 the status is set to 'settled'.
        Returns True if this month was newly recorded, False if already paid this month.
        """
        row = self._execute(
            "SELECT remaining_months, last_paid_month FROM installments WHERE id = ?",
            (row_id,), fetch="one",
        )
        if not row:
            raise ValueError(f"Installment id={row_id} not found.")
        if row["last_paid_month"] >= period:
            return False   # already paid this period
        new_remaining = max(row["remaining_months"] - 1, 0)
        new_status = "settled" if new_remaining == 0 else "active"
        self._execute(
            "UPDATE installments SET remaining_months=?, last_paid_month=?, status=? WHERE id=?",
            (new_remaining, period, new_status, row_id),
        )
        return True

    def unpay_installment_month(self, row_id: int) -> str | None:
        """Undo the latest recorded month of an installment (a mistaken tick).

        Gives the month back to remaining_months and reopens the plan if that tick
        settled it. Returns the undone period (YYYY-MM), or None if there is nothing
        to undo: no month recorded, or the plan was settled with remaining months
        left (closed by "Mark Settled", not by a tick).
        """
        row = self._execute(
            "SELECT remaining_months, last_paid_month, status, months, months_paid_advance"
            " FROM installments WHERE id = ?",
            (row_id,), fetch="one",
        )
        if not row:
            raise ValueError(f"Installment id={row_id} not found.")
        period = row["last_paid_month"]
        if not period or (row["status"] == "settled" and row["remaining_months"] > 0):
            return None
        new_remaining = row["remaining_months"] + 1
        if new_remaining >= row["months"] - row["months_paid_advance"]:
            previous = ""   # no recorded month left
        else:
            previous = prev_period(period)
        self._execute(
            "UPDATE installments SET remaining_months=?, last_paid_month=?, status='active'"
            " WHERE id=?",
            (new_remaining, previous, row_id),
        )
        return period

    def set_installment_auto_bill_skip(self, row_id: int, period: str) -> None:
        """Stop auto-billing *row_id* for *period* (YYYY-MM); '' clears it."""
        self._execute(
            "UPDATE installments SET auto_bill_skip_period = ? WHERE id = ?",
            (period, row_id),
        )

    # ── CC installments: automatic billing and statement payments ─────────

    def get_installment_card(self, inst) -> dict | None:
        """The card a CC installment is charged to (no card_id means the primary card)."""
        if inst["card_id"]:
            card = self.get_account(inst["card_id"])
            if card:
                return card
        return self.get_primary_account("card")

    def _cc_first_period(self, inst, card: dict | None) -> str:
        return cc_statement_period(inst["start_date"], card["cutoff_day"] if card else 0)

    def undo_early_cc_bills(self, today: date | None = None) -> list[dict]:
        """Take back CC installment months marked billed before their statement day.

        The bank bills a month only on the statement day, and the app no longer lets
        a card month be ticked by hand, so a month later than the latest statement
        that has arrived can only be an old early tick. Months already paid with a
        statement are left alone. A skip for a statement that hasn't arrived yet can
        only come from undoing such a tick, so it is cleared too.
        Returns the months taken back as {id, product, period, amount}.
        """
        today = today or date.today()
        rows = self._execute(
            "SELECT * FROM installments WHERE is_cc_installment = 1"
            " AND NOT (status = 'settled' AND remaining_months > 0)",
            fetch="all",
        )
        undone = []
        for r in rows:
            card = self.get_installment_card(r)
            latest = cc_latest_closed_period(today, card["cutoff_day"] if card else 0)
            if r["auto_bill_skip_period"] and r["auto_bill_skip_period"] > latest:
                self.set_installment_auto_bill_skip(r["id"], "")
            last = r["last_paid_month"]
            while last and last > latest and last > r["statement_paid_through"]:
                period = self.unpay_installment_month(r["id"])
                if period is None:
                    break
                undone.append({"id": r["id"], "product": r["product"], "period": period,
                               "amount": round(r["monthly_amount"], 2)})
                last = self._execute("SELECT last_paid_month FROM installments WHERE id = ?",
                                     (r["id"],), fetch="one")["last_paid_month"]
        return undone

    def bill_due_cc_installments(self, today: date | None = None) -> list[dict]:
        """Bill every CC installment month whose statement day has arrived.

        Like the bank, each statement bills one month. Missed statement days are
        caught up oldest first; a month the user un-billed (auto_bill_skip_period)
        is skipped. Billing moves the month from on hold to the card's outstanding
        balance. Returns the billed months as {id, product, period, amount}.
        """
        today = today or date.today()
        rows = self._execute(
            "SELECT * FROM installments"
            " WHERE is_cc_installment = 1 AND status = 'active' AND remaining_months > 0",
            fetch="all",
        )
        billed = []
        for r in rows:
            card = self.get_installment_card(r)
            latest = cc_latest_closed_period(today, card["cutoff_day"] if card else 0)
            first = self._cc_first_period(r, card)
            if r["last_paid_month"]:
                period = max(next_period(r["last_paid_month"]), first)
            else:
                # Nothing billed yet: months already paid ahead come off the start.
                period = first
                for _ in range(r["months"] - r["remaining_months"]):
                    period = next_period(period)
            remaining = r["remaining_months"]
            while period <= latest and remaining > 0:
                if period != r["auto_bill_skip_period"] and self.pay_installment_month(r["id"], period):
                    billed.append({"id": r["id"], "product": r["product"], "period": period,
                                   "amount": cc_month_amount(r, r["months"] - remaining + 1)})
                    remaining -= 1
                period = next_period(period)
        return billed

    def get_cc_billed_unpaid_months(self, card: dict) -> list[dict]:
        """Return *card*'s billed installment months not yet paid with a statement.

        These are the months after statement_paid_through up to last_paid_month,
        oldest first, as {id, product, period, amount}.
        """
        rows = self._execute(
            "SELECT * FROM installments"
            " WHERE is_cc_installment = 1 AND last_paid_month != ''"
            "   AND last_paid_month > statement_paid_through"
            "   AND (card_id = ? OR (card_id IS NULL AND ?))",
            (card["id"], card["balance_key"] == PRIMARY_CARD_KEY),
            fetch="all",
        )
        months = []
        for r in rows:
            billed_count = r["months"] - r["months_paid_advance"] - r["remaining_months"]
            if billed_count <= 0:
                continue
            start = (next_period(r["statement_paid_through"]) if r["statement_paid_through"]
                     else self._cc_first_period(r, card))
            periods = []
            period = start
            while period <= r["last_paid_month"]:
                periods.append(period)
                period = next_period(period)
            last_no = r["months"] - r["remaining_months"]   # month number of last_paid_month
            shown = periods[-billed_count:]
            for i, period in enumerate(shown):
                month_no = last_no - (len(shown) - 1 - i)
                months.append({"id": r["id"], "product": r["product"], "period": period,
                               "amount": cc_month_amount(r, month_no)})
        months.sort(key=lambda m: (m["period"], m["id"]))
        return months

    def apply_statement_payment(
        self, card: dict, txn_id: int, amount: float, bank_id: int | None, paid_on: str,
        spending_owed: float = 0.0, today: date | None = None,
    ) -> dict:
        """Record a statement payment of *amount* and mark the installment months it covers.

        The card can be paid on any date. The amount goes, in order, to:
        1. billed installment months not yet paid, oldest first;
        2. card spending (*spending_owed*, measured before the payment).
        Months are covered whole, and a plan's months stay in order. Anything left
        stays as credit on the card. Like CIB, a credit never pays an installment
        month ahead: the next statement still bills it in full and the credit only
        offsets new purchases (the Nov-26 statement billed all 3 months, EGP
        4,566.41, while the card held EGP 1,417.07 of credit).
        Returns {"installments": [covered months], "spending": amount that paid
        card spending, "credit": what is left on the card as credit}.
        """
        self._execute(
            "INSERT INTO statement_payments (txn_id, card_id, bank_id, amount, paid_on)"
            " VALUES (?, ?, ?, ?, ?)",
            (txn_id, card["id"], bank_id, amount, paid_on),
        )
        ledger.sync_transfers(self, amount, paid_on)
        left = round(amount, 2)
        covered, blocked = [], set()

        def cover(month: dict, prebill: bool) -> None:
            prev = self._execute(
                "SELECT statement_paid_through FROM installments WHERE id = ?",
                (month["id"],), fetch="one",
            )["statement_paid_through"]
            if prebill:
                self.pay_installment_month(month["id"], month["period"])
            self._execute(
                "INSERT INTO statement_payment_covers"
                " (txn_id, installment_id, prev_paid_through, paid_through, prebilled)"
                " VALUES (?, ?, ?, ?, ?)",
                (txn_id, month["id"], prev, month["period"], int(prebill)),
            )
            self._execute(
                "UPDATE installments SET statement_paid_through = ? WHERE id = ?",
                (month["period"], month["id"]),
            )
            covered.append({**month, "early": prebill})

        for month in self.get_cc_billed_unpaid_months(card):
            if month["id"] in blocked:
                continue
            if month["amount"] <= left + 0.005:
                left = round(left - month["amount"], 2)
                cover(month, False)
            else:
                blocked.add(month["id"])
        spending = round(min(left, max(spending_owed, 0.0)), 2)
        left = round(left - spending, 2)
        return {"installments": covered, "spending": spending, "credit": max(left, 0.0)}

    def get_statement_payment(self, txn_id: int) -> sqlite3.Row | None:
        return self._execute(
            "SELECT * FROM statement_payments WHERE txn_id = ?", (txn_id,), fetch="one"
        )

    def undo_statement_payment(self, txn_id: int) -> None:
        """Put every installment a statement payment covered back as it was."""
        covers = self._execute(
            "SELECT * FROM statement_payment_covers WHERE txn_id = ? ORDER BY id DESC",
            (txn_id,), fetch="all",
        )
        for c in covers:
            self._execute(
                "UPDATE installments SET statement_paid_through = ? WHERE id = ?",
                (c["prev_paid_through"], c["installment_id"]),
            )
            if c["prebilled"]:
                inst = self._execute("SELECT last_paid_month FROM installments WHERE id = ?",
                                     (c["installment_id"],), fetch="one")
                if inst and inst["last_paid_month"] == c["paid_through"]:
                    self.unpay_installment_month(c["installment_id"])
        self._execute("DELETE FROM statement_payment_covers WHERE txn_id = ?", (txn_id,))
        payment = self.get_statement_payment(txn_id)
        self._execute("DELETE FROM statement_payments WHERE txn_id = ?", (txn_id,))
        if payment:
            ledger.sync_transfers(self, payment["amount"], payment["paid_on"])

    def get_last_statement_payment_date(self, inst_id: int) -> str:
        """Date of the statement payment that last covered *inst_id*, or ''."""
        row = self._execute(
            "SELECT p.paid_on FROM statement_payment_covers c"
            " JOIN statement_payments p ON p.txn_id = c.txn_id"
            " WHERE c.installment_id = ? ORDER BY c.id DESC LIMIT 1",
            (inst_id,), fetch="one",
        )
        return row["paid_on"] if row else ""

    def delete_installment(self, row_id: int) -> None:
        self._execute("DELETE FROM installments WHERE id = ?", (row_id,))

    def get_total_monthly_installments(self) -> float:
        """Sum of monthly_amount for all *active* installment plans (kept for compat)."""
        return self.get_total_active_installments_monthly()

    def get_total_active_installments_monthly(self) -> float:
        """Sum this month's unpaid amount for active installment plans."""
        return round(sum(r["monthly_amount"] for r in self.get_this_month_installments()), 2)

    def get_this_month_installments(self) -> list[sqlite3.Row]:
        """Active installment plans paid straight from the bank whose month in the
        current budget cycle is not paid yet. A plan past its end date still counts
        while it has months left, and each plan counts one month however many were missed.

        Card plans are left out: their months are counted once, in the card's
        statement (see get_card_state's statement_owed).
        """
        return self._execute(
            "SELECT * FROM installments"
            " WHERE status = 'active' AND remaining_months > 0"
            "   AND last_paid_month < ? AND is_cc_installment = 0"
            " ORDER BY id",
            (self.get_budget_period(),),
            fetch="all",
        )

    def get_this_month_loans(self) -> list[dict]:
        """Unpaid loan payments of the current budget cycle: {id, name, amount}."""
        from features import loans   # here, because that module uses this one
        return loans.month_items(self)

    def get_cc_installments_amount_on_hold(self, card: dict) -> float:
        """Return the balance the bank holds for *card*'s active installments.

        The bank posts a plan's whole amount when you buy, then bills one month per
        statement; the months not billed yet are held on the card's limit.
        """
        return round(sum(cc_remaining_balance(r) for r in self._active_cc_plans(card)), 2)

    def _active_cc_plans(self, card: dict) -> list[sqlite3.Row]:
        """*card*'s active installment plans with months still to bill."""
        return self._execute(
            "SELECT * FROM installments"
            " WHERE is_cc_installment = 1 AND status = 'active' AND remaining_months > 0"
            "   AND (card_id = ? OR (card_id IS NULL AND ?))",
            (card["id"], card["balance_key"] == PRIMARY_CARD_KEY),
            fetch="all",
        )

    def get_cc_installments_for_statement(self, card: dict, period: str) -> list[dict]:
        """Return *card*'s installment months the *period* (YYYY-MM) statement will still bill.

        A plan counts when it is active, its first statement is on or before *period*,
        and that month hasn't been billed yet (or un-billed by the user, which means the
        bank didn't bill it). Months already billed sit in the card's outstanding balance.
        """
        return [
            {"id": r["id"], "product": r["product"],
             "amount": cc_month_amount(r, r["months"] - r["remaining_months"] + 1)}
            for r in self._active_cc_plans(card)
            if cc_statement_period(r["start_date"], card["cutoff_day"]) <= period
            and r["last_paid_month"] < period
            and r["auto_bill_skip_period"] != period
        ]

    # ==================================================================
    # PAYCHECK RUNS  (DISC before/after each paycheck and its Life split)
    # ==================================================================

    def add_paycheck_run(
        self, account_id: int, paycheck_amount: float, disc_before: float, before: dict,
        source_id: int | None = None, is_side: bool = False,
    ) -> int:
        """*source_id*, *is_side*: which of several paychecks it is, see features/paydays.py."""
        return self._execute(
            "INSERT INTO paycheck_runs (account_id, paycheck_amount, disc_before, before_json, source_id, is_side)"
            " VALUES (?, ?, ?, ?, ?, ?)",
            (account_id, paycheck_amount, disc_before, json.dumps(before), source_id, int(is_side)),
        )

    def get_paycheck_run(self, run_id: int) -> dict | None:
        row = self._execute("SELECT * FROM paycheck_runs WHERE id = ?", (run_id,), fetch="one")
        return self._paycheck_run_dict(row) if row else None

    def get_paycheck_runs(self, limit: int = 24) -> list[dict]:
        """Return the most recent runs, newest first (pending ones included)."""
        rows = self._execute(
            "SELECT * FROM paycheck_runs ORDER BY id DESC LIMIT ?", (limit,), fetch="all"
        )
        return [self._paycheck_run_dict(r) for r in rows]

    def get_latest_applied_paycheck_run(self) -> dict | None:
        row = self._execute(
            "SELECT * FROM paycheck_runs WHERE status = 'applied'"
            " ORDER BY applied_seq DESC, id DESC LIMIT 1",
            fetch="one",
        )
        return self._paycheck_run_dict(row) if row else None

    def has_paycheck_recorded_on(self, account_id: int, day: str) -> bool:
        """True if a paycheck (pending or applied) was recorded on *account_id* on *day*."""
        row = self._execute(
            "SELECT 1 FROM paycheck_runs WHERE account_id = ? AND status IN ('pending', 'applied')"
            " AND substr(created_at, 1, 10) = ? LIMIT 1",
            (account_id, day),
            fetch="one",
        )
        return row is not None

    def get_cycle_paycheck_runs(self, period: str) -> list[dict]:
        """Applied paycheck runs that paid for budget cycle *period*, oldest first."""
        rows = self._execute(
            "SELECT * FROM paycheck_runs WHERE status = 'applied' AND cycle_period = ?"
            " ORDER BY id",
            (period,),
            fetch="all",
        )
        return [self._paycheck_run_dict(r) for r in rows]

    def has_paycheck_since(self, day: str) -> bool:
        """True if a paycheck was recorded on or after *day* (YYYY-MM-DD) and not undone.

        A recorded paycheck means the money arrived, whether or not it was split. One that
        isn't the person's main paycheck pays no card bill.
        """
        row = self._execute(
            "SELECT 1 FROM paycheck_runs WHERE status IN ('pending', 'applied', 'skipped')"
            " AND is_side = 0 AND created_at >= ? LIMIT 1",
            (day,),
            fetch="one",
        )
        return row is not None

    def mark_paycheck_run_applied(
        self, run_id: int, paycheck_amount: float, disc_after: float, after: dict, split: dict,
        cycle_period: str = "",
    ) -> None:
        self._execute(
            "UPDATE paycheck_runs SET status = 'applied', paycheck_amount = ?, disc_after = ?,"
            " after_json = ?, split_json = ?, applied_at = ?, cycle_period = ?,"
            " applied_seq = (SELECT COALESCE(MAX(applied_seq), 0) + 1 FROM paycheck_runs)"
            " WHERE id = ?",
            (paycheck_amount, disc_after, json.dumps(after), json.dumps(split),
             datetime.now().strftime("%Y-%m-%d %H:%M:%S"), cycle_period, run_id),
        )

    def set_paycheck_run_status(self, run_id: int, status: str) -> None:
        self._execute("UPDATE paycheck_runs SET status = ? WHERE id = ?", (status, run_id))

    @staticmethod
    def _paycheck_run_dict(row: sqlite3.Row) -> dict:
        run = dict(row)
        for key in ("before_json", "after_json", "split_json"):
            try:
                run[key.removesuffix("_json")] = json.loads(run.pop(key) or "{}")
            except (TypeError, ValueError):
                run[key.removesuffix("_json")] = {}
        return run

    # ==================================================================
    # DISCRETIONARY BALANCE LOG
    # ==================================================================

    def log_disc_event(
        self,
        entity: str,
        balance_before: float,
        balance_after: float,
        description: str = "",
    ) -> None:
        """Append a row to disc_log only when the balance actually changed."""
        if round(balance_before, 2) == round(balance_after, 2):
            return
        now = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
        self._execute(
            "INSERT INTO disc_log (logged_at, entity, description, balance_before, balance_after)"
            " VALUES (?, ?, ?, ?, ?)",
            (now, entity, description, round(balance_before, 2), round(balance_after, 2)),
        )

    def get_disc_log(self, limit: int = 100) -> list[sqlite3.Row]:
        """Return the most recent *limit* disc_log rows, newest first."""
        return self._execute(
            "SELECT * FROM disc_log ORDER BY id DESC LIMIT ?",
            (limit,),
            fetch="all",
        )

    def get_disc_log_totals(self) -> list[sqlite3.Row]:
        """Return per-entity total net change (sum of after - before), sorted by largest absolute change."""
        return self._execute(
            """
            SELECT entity,
                   COUNT(*)                              AS tx_count,
                   ROUND(SUM(balance_after - balance_before), 2) AS net_change
            FROM disc_log
            GROUP BY entity
            ORDER BY ABS(SUM(balance_after - balance_before)) DESC
            """,
            fetch="all",
        )

    # ==================================================================
    # GENERIC EVENT LOG
    # ==================================================================

    def log_event(
        self,
        entity_type: str,
        action: str,
        entity_name: str = "",
        description: str = "",
        amount: float | None = None,
    ) -> None:
        """Append a row to event_log for any system event."""
        now = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
        self._execute(
            "INSERT INTO event_log (logged_at, entity_type, entity_name, action, description, amount)"
            " VALUES (?, ?, ?, ?, ?, ?)",
            (now, entity_type, entity_name, action, description, amount),
        )

    def get_event_log(self, limit: int = 2000) -> list[sqlite3.Row]:
        """Return the most recent *limit* event_log rows, newest first."""
        return self._execute(
            "SELECT * FROM event_log ORDER BY id DESC LIMIT ?",
            (limit,),
            fetch="all",
        )

    def get_event_log_by_type(self, entity_type: str, limit: int = 500) -> list[sqlite3.Row]:
        """Return event_log rows filtered by entity_type, newest first."""
        return self._execute(
            "SELECT * FROM event_log WHERE entity_type = ? ORDER BY id DESC LIMIT ?",
            (entity_type, limit),
            fetch="all",
        )

    # ==================================================================
    # CURRENCIES AND SAVINGS ACCOUNTS
    #   The main currency is one per database (setting main_currency, EGP
    #   until changed). Every account has its own currency; an account in
    #   another currency counts at its rate (features/currency.py keeps it),
    #   and at 0 while there is none.
    #   A savings account counts only when its counts_in_disc switch is on.
    # ==================================================================

    def main_currency(self) -> str:
        return (self.get_setting("main_currency", "") or "EGP").upper()

    def account_rate(self, account: dict) -> float | None:
        """Main-currency units for one unit of the account's currency; None when a
        foreign account has no rate yet."""
        code = (account.get("currency") or "").upper() or self.main_currency()
        if code == self.main_currency():
            return 1.0
        rate = float(account.get("fx_rate") or 0)
        return rate if rate > 0 else None

    def counts_in_free(self, account: dict) -> bool:
        return bool(account.get("counts_in_disc", 1))

    def counted_bank_amount(self, account: dict) -> float:
        """What a bank account adds to Free to spend, in the main currency."""
        if not self.counts_in_free(account):
            return 0.0
        rate = self.account_rate(account)
        if rate is None:
            return 0.0
        return round(self.get_account_balance(account) * rate, 2)

    def foreign_accounts_without_rate(self) -> list[dict]:
        return [a for a in self.get_accounts("bank") + self.get_accounts("card")
                if self.account_rate(a) is None]

    def in_main_currency(self, account: dict) -> bool:
        return (account.get("currency") or self.main_currency()).upper() == self.main_currency()

    def has_money(self) -> bool:
        """True once any amount has been recorded: another main currency would then only
        rename them."""
        there = {r["name"] for r in self._execute("SELECT name FROM sqlite_master WHERE type = 'table'", fetch="all")}
        checks = [f"EXISTS(SELECT 1 FROM {t})" for t in (
            "budget_items", "transactions", "debt_transactions", "donations", "installments", "loans",
            "certificates", "bucketlist_items", "next_month_items", "spending", "paycheck_runs") if t in there]
        checks.append("EXISTS(SELECT 1 FROM balances WHERE amount != 0)")
        checks.append("EXISTS(SELECT 1 FROM accounts WHERE credit_limit != 0)")
        if self._execute("SELECT " + " OR ".join(checks) + " AS n", fetch="one")["n"]:
            return True
        return bool(self.get_discretionary_balance()["cash_balance"])

    def set_account_options(self, account_id: int, *, is_savings: bool, counts_in_disc: bool, currency: str,
                            fx_rate: float, fx_own: bool, account_number: str, hotline: str) -> None:
        self._execute(
            "UPDATE accounts SET is_savings = ?, counts_in_disc = ?, currency = ?, fx_rate = ?, fx_own = ?,"
            " account_number = ?, hotline = ? WHERE id = ?",
            (int(is_savings), int(counts_in_disc), currency, fx_rate, int(fx_own), account_number, hotline, account_id))

    def set_account_rate(self, account_id: int, rate: float) -> None:
        self._execute("UPDATE accounts SET fx_rate = ? WHERE id = ?", (rate, account_id))

    def rename_currency(self, old: str, new: str) -> None:
        """The main currency became *new*: everything kept in *old* is called *new*, and an
        account that was in *new* needs no rate any more. Rates to *old* are forgotten."""
        self._execute("UPDATE accounts SET currency = ? WHERE currency IN (?, '')", (new, old))
        self._execute("UPDATE accounts SET fx_rate = 0, fx_own = 0")
        self._execute("UPDATE budget_items SET amount = CASE WHEN foreign_amount > 0 THEN foreign_amount ELSE amount END,"
                      " currency = '', foreign_amount = 0, fx_rate = 0, fx_own = 0 WHERE currency = ?", (new,))

    def get_discretionary_balance(self) -> dict[str, float]:
        """
        Calculate the discretionary (spendable) balance.

            Discretionary =
                Total Bank Balance          (sum over bank accounts)
              + Cash Balance                (sum of denomination counts × face value)
              + Total Owed to Me            (receivables)
              - Card Statements             (per card: purchases + billed installment
                                               months + the months the next statement
                                               will bill, less any credit; those next
                                               months wait for payday after a statement)
              - Total I Owe                 (payables)
              - Active Expenses             (unpaid budget + this cycle's installments
                                               not on a card + this cycle's loan payments
                                               + remaining donation target)

        Each card's stored balance is the *available* credit remaining.
        Card installment months are counted once, in their card's statement, and
        never in Active Expenses. Months further ahead stay on hold and count
        only when their statement becomes the next one.

        Returns a dict with each component and the final 'discretionary' value.
        """
        # 1. Latest snapshot of every bank account
        bank_total = sum(self.counted_bank_amount(a) for a in self.get_accounts("bank"))

        # 2. Cash on hand from denomination counts stored as JSON dict
        #    Format: {"200": 3, "100": 5, ...}  (key = denom value, value = count)
        try:
            raw_cash = self.get_setting("cash_denominations", "")
            counts_map = json.loads(raw_cash) if raw_cash else {}
            cash_balance = sum(float(k) * int(v) for k, v in counts_map.items())
            if not math.isfinite(cash_balance):
                raise ValueError("not a finite amount")
        except (json.JSONDecodeError, AttributeError, OverflowError, TypeError, ValueError):
            cash_balance = 0.0

        # 3. Card statements: each card's next statement (less any credit). This is
        #    the only place card installment months are counted.
        cards = [self.get_card_state(c) for c in self.get_accounts("card")]
        cc_amount_on_hold = sum(c["amount_on_hold"] for c in cards)
        outstanding_cc = sum(c["outstanding"] for c in cards)
        card_statements = sum(c["statement_owed"] for c in cards)
        card_installments_held = sum(c["held_installments_total"] for c in cards)

        # 4. Receivables / payables from debt_transactions
        #    Receivables: sum of 'Gave' (they owe ME)
        #    Payables:    sum of 'Got'  (I owe THEM)
        row = self._execute(
            """
            SELECT
                COALESCE(SUM(CASE WHEN txn_type = 'Gave' THEN amount ELSE 0 END), 0) AS total_gave,
                COALESCE(SUM(CASE WHEN txn_type = 'Got'  THEN amount ELSE 0 END), 0) AS total_got
            FROM debt_transactions
            """,
            fetch="one",
        )
        total_receivables = row["total_gave"] if row else 0.0
        total_payables    = row["total_got"]  if row else 0.0

        # 5. Active expenses include unpaid budget items, this cycle's installments
        #    not on a card, and the remaining donation target.
        budget_row = self._execute(
            """
            SELECT
                COALESCE(SUM(amount), 0)                                               AS total_all,
                COALESCE(SUM(CASE WHEN is_checked = 1 THEN amount
                                  ELSE MIN(paid_amount, amount) END), 0)                       AS total_checked
            FROM budget_items
            """,
            fetch="one",
        )
        budget_total   = budget_row["total_all"]     if budget_row else 0.0
        budget_checked = budget_row["total_checked"] if budget_row else 0.0
        unpaid_budget = max(budget_total - budget_checked, 0.0)
        monthly_installments = self.get_total_active_installments_monthly()
        monthly_loans = round(sum(i["amount"] for i in self.get_this_month_loans()), 2)
        try:
            donation_target = float(self.get_setting("monthly_donation_target", "0"))
        except ValueError:
            donation_target = 0.0
        donated_so_far = self.get_current_period_donations_total()
        donation_remaining = max(donation_target - donated_so_far, 0.0)
        amount_left_necessities = round(
            unpaid_budget + monthly_installments + monthly_loans + donation_remaining, 2
        )

        discretionary = (
            bank_total
            + cash_balance
            + total_receivables
            - card_statements
            - total_payables
            - amount_left_necessities
        )

        return {
            "bank_total":                  round(bank_total, 2),
            "cash_balance":                round(cash_balance, 2),
            "total_receivables":           round(total_receivables, 2),
            "cc_amount_on_hold":           round(cc_amount_on_hold, 2),
            "outstanding_cc":              round(outstanding_cc, 2),   # info: owed on cards today
            "card_statements":             round(card_statements, 2),  # what DISC subtracts
            "card_installments_held":      round(card_installments_held, 2),  # info: waits for payday
            "total_payables":              round(total_payables, 2),
            "unpaid_budget":               round(unpaid_budget, 2),
            "monthly_installments":        round(monthly_installments, 2),
            "monthly_loans":               monthly_loans,
            "donation_remaining":          round(donation_remaining, 2),
            "amount_left_necessities":     round(amount_left_necessities, 2),
            "discretionary":               round(discretionary, 2),
        }

    def get_disc_breakdown(self) -> dict:
        """Explain the DISC balance in plain parts: what you have, what is still to
        pay this month, and the rest to enjoy.

        Built from the same inputs as get_discretionary_balance(), which stays the
        one formula: have_total − to_pay_total == discretionary.
        """
        disc = self.get_discretionary_balance()

        banks = [{"name": a["name"], "amount": self.counted_bank_amount(a)}
                 for a in self.get_accounts("bank") if self.counts_in_free(a)]
        people_net = round(disc["total_receivables"] - disc["total_payables"], 2)
        have_total = round(disc["bank_total"] + disc["cash_balance"] + people_net, 2)

        # Budget items still to pay, grouped by category. The total uses the same
        # rule as the DISC formula so the parts always add up.
        groups: dict[str, dict] = {}
        for item in self.get_all_budget_items():
            paid = float(item["amount"]) if item["is_checked"] else float(item["paid_amount"] or 0)
            unpaid = round(float(item["amount"]) - paid, 2)
            if unpaid <= 0:
                continue
            group = groups.setdefault(item["category"] or "Other",
                                      {"category": item["category"] or "Other", "amount": 0.0, "items": []})
            group["amount"] = round(group["amount"] + unpaid, 2)
            group["items"].append({"name": item["description"] or item["category"], "amount": unpaid})
        budget_total, budget_checked = self.get_budget_totals()
        budget_unpaid = round(max(budget_total - budget_checked, 0.0), 2)

        installments = [   # not on a card; card months are in card_owed
            {"name": r["product"], "amount": round(r["monthly_amount"], 2),
             "on_card": bool(r["is_cc_installment"])}
            for r in self.get_this_month_installments()
        ]
        installments_total = self.get_total_active_installments_monthly()
        loans = self.get_this_month_loans()
        loans_total = disc["monthly_loans"]
        donation_left = round(
            disc["amount_left_necessities"] - budget_unpaid - installments_total - loans_total, 2)
        card_owed = disc["card_statements"]
        to_pay_total = round(
            budget_unpaid + installments_total + loans_total + donation_left + card_owed, 2
        )
        # Shown, not subtracted: next-statement installment months waiting for payday.
        card_held = []
        for card in self.get_accounts("card"):
            state = self.get_card_state(card)
            if state["held_installments_total"] > 0:
                card_held.append({"card": state["name"], "amount": state["held_installments_total"],
                                  "statement_date": state["next_cutoff"],
                                  "held_until": state["held_until"]})

        try:
            paycheck = float(self.get_setting("last_paycheck_amount", "0") or 0)
        except ValueError:
            paycheck = 0.0
        runs = self.get_cycle_paycheck_runs(self.get_budget_period())
        return {
            "paycheck": {
                "amount": round(paycheck, 2),   # this cycle's paychecks together
                "date": runs[0]["created_at"][:10] if runs and runs[0]["is_side"] else self.get_setting("budget_last_paycheck_date", ""),
                "count": len(runs),
            },
            "have": {
                "banks": banks,
                "cash": disc["cash_balance"],
                "people_net": people_net,
                "total": have_total,
            },
            "to_pay": {
                "budget": sorted(groups.values(), key=lambda g: -g["amount"]),
                "budget_total": budget_unpaid,
                "installments": installments,
                "installments_total": installments_total,
                "loans": loans,
                "loans_total": loans_total,
                "donation": donation_left,
                "card_owed": card_owed,
                "card_held": card_held,
                "total": to_pay_total,
            },
            "disc": disc["discretionary"],
        }


    # ==================================================================
    # BANK SMS  (CIB alerts; app.py decides what each one does)
    # ==================================================================

    @staticmethod
    def _bank_message_dict(row: sqlite3.Row) -> dict:
        msg = dict(row)
        msg["parsed"] = json.loads(msg.pop("parsed_json") or "{}")
        msg["result"] = json.loads(msg.pop("result_json") or "{}")
        msg["reader"] = json.loads(msg.pop("reader_json", "") or "{}")     # features/sms_reader.py
        return msg

    def add_bank_message(self, source: str, raw_text: str, text_hash: str, kind: str,
                         parsed: dict, event_at: str, account_id: int | None,
                         status: str, note: str, received_at: str) -> int:
        return self._execute(
            "INSERT INTO bank_messages (received_at, source, raw_text, text_hash, kind,"
            " parsed_json, event_at, account_id, status, note)"
            " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            (received_at, source, raw_text, text_hash, kind, json.dumps(parsed, ensure_ascii=False),
             event_at, account_id, status, note),
        )

    def get_bank_message(self, msg_id: int) -> dict | None:
        row = self._execute("SELECT * FROM bank_messages WHERE id = ?", (msg_id,), fetch="one")
        return self._bank_message_dict(row) if row else None

    def find_bank_messages_by_hash(self, text_hash: str) -> list[dict]:
        rows = self._execute("SELECT * FROM bank_messages WHERE text_hash = ? ORDER BY id",
                             (text_hash,), fetch="all")
        return [self._bank_message_dict(r) for r in rows]

    def newest_bank_message_event_at(self) -> str:
        """When the newest stored SMS happened ("" if none): the Android app's
        catch-up sends only messages from then on."""
        row = self._execute("SELECT MAX(event_at) AS t FROM bank_messages", fetch="one")
        return (row["t"] if row else None) or ""

    def list_bank_messages(self, status: str, limit: int = 200) -> list[dict]:
        """Messages with *status*, newest event first."""
        rows = self._execute(
            "SELECT * FROM bank_messages WHERE status = ?"
            " ORDER BY event_at DESC, id DESC LIMIT ?",
            (status, limit), fetch="all",
        )
        return [self._bank_message_dict(r) for r in rows]

    def applied_message_totals(self, plus: tuple, minus: tuple) -> list[sqlite3.Row]:
        """Recorded messages that no card holder owes, per account and number: how many,
        and the sum of the *plus* kinds less the *minus* ones."""
        def marks(kinds):
            return ", ".join("?" * len(kinds))
        amount = ("COALESCE(NULLIF(json_extract(result_json, '$.amount'), 0),"
                  " json_extract(parsed_json, '$.amount'), 0)")
        return self._execute(
            "SELECT account_id, COALESCE(json_extract(parsed_json, '$.digits'), '') AS digits, COUNT(*) AS n,"
            f" SUM(CASE WHEN kind IN ({marks(plus)}) THEN {amount} ELSE -{amount} END) AS total"
            f" FROM bank_messages WHERE status = 'applied' AND kind IN ({marks(plus + minus)})"
            " AND json_extract(result_json, '$.holder') IS NULL GROUP BY 1, 2",
            (*plus, *plus, *minus), fetch="all")

    def count_pending_bank_messages(self) -> int:
        row = self._execute("SELECT COUNT(*) AS n FROM bank_messages WHERE status = 'pending'",
                            fetch="one")
        return row["n"] if row else 0

    def newest_question(self) -> int:
        """The newest waiting message that the person can answer now: 0 when there is none, or only ones that are still being read."""
        row = self._execute("SELECT MAX(id) AS id FROM bank_messages WHERE status = 'pending' AND NOT (kind = 'unknown' AND COALESCE(reader_state, '') = 'queued')",
                            fetch="one")
        return row["id"] or 0

    _BANK_MESSAGE_FIELDS = ("account_id", "status", "note", "result", "balance_set",
                            "pair_id", "applied_at", "event_at")

    def update_bank_message(self, msg_id: int, **fields) -> None:
        sets, params = [], []
        for name, value in fields.items():
            if name not in self._BANK_MESSAGE_FIELDS:
                raise ValueError(f"unknown field {name}")
            if name == "result":
                name, value = "result_json", json.dumps(value or {}, ensure_ascii=False)
            sets.append(f"{name} = ?")
            params.append(value)
        if sets:
            self._execute(f"UPDATE bank_messages SET {', '.join(sets)} WHERE id = ?",
                          (*params, msg_id))
            ledger.sync_sms(self, msg_id)

    def latest_bank_figure_at(self, account_id: int, exclude_id: int | None = None) -> str:
        """When the newest applied SMS set this account's balance to the bank's
        figure ('' if none). Anything that happened before is already in it."""
        row = self._execute(
            "SELECT MAX(event_at) AS at FROM bank_messages WHERE account_id = ?"
            " AND status = 'applied' AND balance_set = 1 AND id != ?",
            (account_id, exclude_id or 0), fetch="one",
        )
        return (row["at"] or "") if row else ""

    def newer_applied_card_message(self, account_id: int, event_at: str, exclude_id: int) -> bool:
        """Whether a later card SMS for this card was applied (its available limit
        is the fresher figure to check against)."""
        row = self._execute(
            "SELECT 1 FROM bank_messages WHERE account_id = ? AND status = 'applied'"
            " AND kind IN ('card_charge', 'card_refund') AND event_at > ? AND id != ? LIMIT 1",
            (account_id, event_at, exclude_id), fetch="one",
        )
        return row is not None

    def applied_bank_messages_before(self, account_id: int, msg_id: int) -> list[dict]:
        """Recorded messages of this account that arrived before *msg_id*, newest first."""
        rows = self._execute(
            "SELECT * FROM bank_messages WHERE account_id = ? AND status = 'applied' AND id < ?"
            " ORDER BY id DESC LIMIT 500", (account_id, msg_id), fetch="all")
        return [self._bank_message_dict(r) for r in rows]

    def get_card_txn_ids_after(self, card: dict, txn_id: int) -> list[int]:
        """Ids of *card*'s transactions created after transaction *txn_id*."""
        rows = self._execute(
            "SELECT id FROM transactions WHERE id > ?"
            " AND (card_id = ? OR (card_id IS NULL AND ?)) ORDER BY id",
            (txn_id, card["id"], card["balance_key"] == PRIMARY_CARD_KEY), fetch="all",
        )
        return [row["id"] for row in rows]

    def find_bank_messages_by_ref(self, kind: str, ref: str) -> list[dict]:
        """Messages of *kind* with the bank reference *ref* (e.g. an InstaPay one)."""
        if not ref:
            return []
        rows = self._execute(
            "SELECT * FROM bank_messages WHERE kind = ? AND parsed_json LIKE ? ORDER BY id",
            (kind, f'%"ref": "{ref}"%'), fetch="all",
        )
        return [m for m in (self._bank_message_dict(r) for r in rows) if m["parsed"].get("ref") == ref]

    def bank_message_debt_ids(self) -> set[int]:
        """Debt rows that applied messages created or matched (so a second card
        charge of the same amount never claims the same row)."""
        rows = self._execute(
            "SELECT result_json FROM bank_messages WHERE status = 'applied' AND result_json LIKE '%debt%'",
            fetch="all",
        )
        ids: set[int] = set()
        for row in rows:
            result = json.loads(row["result_json"] or "{}")
            for key in ("debt_txn_id", "debt_extra_id", "debt_existing", "holder_debt_txn_id", "holder_debt_existing"):
                if result.get(key):
                    ids.add(int(result[key]))
        return ids

    def find_unpaired_bank_messages(self, kind: str, amount: float, start: str, end: str,
                                    exclude_id: int) -> list[dict]:
        """Messages of *kind* for *amount* with an event date in [start, end] and no pair yet."""
        rows = self._execute(
            "SELECT * FROM bank_messages WHERE kind = ? AND pair_id IS NULL AND id != ?"
            " AND status != 'ignored' AND substr(event_at, 1, 10) BETWEEN ? AND ?"
            " ORDER BY id",
            (kind, exclude_id, start, end), fetch="all",
        )
        return [m for m in (self._bank_message_dict(r) for r in rows)
                if abs((m["parsed"].get("amount") or 0) - amount) < 0.005]

    # ==================================================================
    # CARD HOLDERS  (supplementary cards: every charge is owed by someone)
    # ==================================================================

    def get_card_holders(self, account_id: int | None = None) -> list[dict]:
        """Holders with the person's name, for one account or all of them."""
        sql = ("SELECT h.digits, h.account_id, h.uid, h.label, p.full_name, p.is_archived"
               " FROM card_holders h LEFT JOIN persons p ON p.uid = h.uid")
        params: tuple = ()
        if account_id is not None:
            sql += " WHERE h.account_id = ?"
            params = (account_id,)
        return [dict(r) for r in self._execute(sql + " ORDER BY h.digits", params, fetch="all")]

    def get_card_holder(self, digits: str) -> dict | None:
        if not digits:
            return None
        row = self._execute(
            "SELECT h.digits, h.account_id, h.uid, h.label, p.full_name, p.is_archived"
            " FROM card_holders h LEFT JOIN persons p ON p.uid = h.uid WHERE h.digits = ?",
            (digits,), fetch="one",
        )
        return dict(row) if row else None

    def set_card_holders(self, account_id: int, holders: list[dict]) -> None:
        """Replace *account_id*'s holders with *holders* ({digits, uid, label})."""
        self._execute("DELETE FROM card_holders WHERE account_id = ?", (account_id,))
        for h in holders:
            self._execute(
                "INSERT OR REPLACE INTO card_holders (digits, account_id, uid, label) VALUES (?, ?, ?, ?)",
                (h["digits"], account_id, h["uid"].upper().strip(), h.get("label") or ""),
            )

    def prune_card_holders(self, account_id: int, keep_digits: list[str]) -> None:
        """Drop holders whose number is no longer on the account."""
        for h in self.get_card_holders(account_id):
            if h["digits"] not in keep_digits:
                self._execute("DELETE FROM card_holders WHERE digits = ?", (h["digits"],))

    def remove_card_holders_for(self, uid: str) -> None:
        """A deleted person no longer holds any card."""
        self._execute("DELETE FROM card_holders WHERE uid = ?", ((uid or "").upper().strip(),))

    def find_debt_transactions(self, uid: str, txn_type: str, amount: float,
                               start: str, end: str) -> list[dict]:
        """*uid*'s debt rows of *txn_type* for *amount* dated in [start, end]."""
        rows = self._execute(
            "SELECT * FROM debt_transactions WHERE uid = ? AND txn_type = ?"
            " AND ABS(amount - ?) < 0.005 AND txn_date BETWEEN ? AND ? ORDER BY id",
            (uid.upper().strip(), txn_type, amount, start, end), fetch="all",
        )
        return [dict(r) for r in rows]

    # ==================================================================
    # DRAFT TRANSACTIONS  (the page is gone; old rows can still be exported)
    # ==================================================================

    def get_draft_transactions(self) -> list[dict]:
        """Get all draft transactions ordered by date descending."""
        rows = self._execute(
            "SELECT * FROM draft_transactions ORDER BY txn_date DESC, id DESC",
            fetch="all"
        )
        return [dict(row) for row in rows]

    # ==================================================================
    # MARRIAGE PLANNER (standalone; never feeds the dashboard)
    # ==================================================================

    _MARRIAGE_PURCHASE_FIELDS = ("category", "room", "name", "estimate", "actual", "planned_month")
    _MARRIAGE_CONTRIBUTION_FIELDS = ("name", "amount", "expected_month")
    _MARRIAGE_MAX_MONTHS = 240   # forecast length: a mistyped year must not build thousands

    @staticmethod
    def _month_index(month: str) -> int:
        year, number = month.split("-")
        return int(year) * 12 + int(number) - 1

    @staticmethod
    def _month_from_index(index: int) -> str:
        return f"{index // 12:04d}-{index % 12 + 1:02d}"

    def get_marriage_plan(self, today: date | None = None) -> dict:
        """Everything the marriage page shows, including the monthly forecast."""
        current = (today or date.today()).strftime("%Y-%m")
        purchases = [dict(r) for r in self._execute(
            "SELECT * FROM marriage_purchases ORDER BY sort_order, id", fetch="all"
        )]
        contributions = [dict(r) for r in self._execute(
            "SELECT * FROM marriage_contributions ORDER BY expected_month, id", fetch="all"
        )]
        overrides = {r["month"]: r["amount"] for r in self._execute(
            "SELECT month, amount FROM marriage_monthly_savings", fetch="all"
        )}
        target = self.get_setting("marriage_target_month", "")
        budget = float(self.get_setting("marriage_total_budget", "0") or 0)
        fund_balance = float(self.get_setting("marriage_fund_balance", "0") or 0)
        monthly_saving = float(self.get_setting("marriage_monthly_saving", "0") or 0)

        bought = [p for p in purchases if p["is_purchased"]]
        to_buy = [p for p in purchases if not p["is_purchased"]]
        received = [c for c in contributions if c["is_received"]]
        expected = [c for c in contributions if not c["is_received"]]
        for entry in to_buy:
            entry["overdue"] = bool(entry["planned_month"]) and entry["planned_month"] < current
        for entry in expected:
            entry["overdue"] = entry["expected_month"] < current

        spent = sum(p["actual"] if p["actual"] is not None else p["estimate"] for p in bought)
        received_total = sum(c["amount"] for c in received)
        current_fund = fund_balance + received_total - spent

        # Run to the wedding month, or a year out until one is set, and further
        # if anything is still due later than that.
        start = self._month_index(current)
        last = self._month_index(target) if target else start + 11
        due_months = [p["planned_month"] for p in to_buy if p["planned_month"]]
        due_months += [c["expected_month"] for c in expected]
        last = max([start, last] + [self._month_index(m) for m in due_months])
        last = min(last, start + self._MARRIAGE_MAX_MONTHS - 1)

        def due_in(entry_month: str, month: str) -> bool:
            # overdue entries roll into the current month
            return entry_month == month or (month == current and bool(entry_month) and entry_month < current)

        months = []
        balance = current_fund
        for index in range(start, last + 1):
            month = self._month_from_index(index)
            month_items = [p for p in to_buy if due_in(p["planned_month"], month)]
            month_gifts = [c for c in expected if due_in(c["expected_month"], month)]
            saved = overrides.get(month, monthly_saving)
            gifts_total = sum(c["amount"] for c in month_gifts)
            items_total = sum(p["estimate"] for p in month_items)
            opening = balance
            balance = opening + saved + gifts_total - items_total
            months.append({
                "month": month,
                "opening": round(opening, 2),
                "saved": round(saved, 2),
                "saved_custom": month in overrides,
                "contributions": month_gifts,
                "contributions_total": round(gifts_total, 2),
                "purchases": month_items,
                "purchases_total": round(items_total, 2),
                "closing": round(balance, 2),
                "shortfall": balance < 0,
            })

        left_to_buy = sum(p["estimate"] for p in to_buy)
        total_planned = spent + left_to_buy
        planned_saving = sum(m["saved"] for m in months)
        expected_total = sum(c["amount"] for c in expected)
        projected_funds = current_fund + planned_saving + expected_total
        unscheduled = [p for p in to_buy if not p["planned_month"]]

        return {
            "purchases": purchases,
            "contributions": contributions,
            "months": months,
            "settings": {
                "target": target,
                "budget": budget,
                "fund_balance": fund_balance,
                "monthly_saving": monthly_saving,
            },
            "summary": {
                "current_month": current,
                "budget": round(budget, 2),
                "total_planned": round(total_planned, 2),
                "budget_remaining": round(budget - total_planned, 2),
                "spent": round(spent, 2),
                "left_to_buy": round(left_to_buy, 2),
                "current_fund": round(current_fund, 2),
                "received_total": round(received_total, 2),
                "expected_total": round(expected_total, 2),
                "planned_saving": round(planned_saving, 2),
                "projected_funds": round(projected_funds, 2),
                "funding_gap": round(max(left_to_buy - projected_funds, 0), 2),
                "items_total": len(purchases),
                "items_bought": len(bought),
                "items_unpriced": sum(1 for p in to_buy if not p["estimate"]),
                "unscheduled_count": len(unscheduled),
                "unscheduled_total": round(sum(p["estimate"] for p in unscheduled), 2),
                "shortfall_months": [m["month"] for m in months if m["shortfall"]],
                "savings_account": self.get_latest_savings_balance(),
            },
        }

    def add_marriage_purchase(self, category, room, name, estimate, planned_month) -> int:
        order = self._execute(
            "SELECT COALESCE(MAX(sort_order), -1) + 1 AS next FROM marriage_purchases", fetch="one"
        )["next"]
        return self._execute(
            "INSERT INTO marriage_purchases (category, room, name, estimate, planned_month, sort_order)"
            " VALUES (?, ?, ?, ?, ?, ?)",
            (category, room, name, estimate, planned_month, order),
        )

    def update_marriage_purchase(self, item_id: int, **fields) -> None:
        cols = [k for k in fields if k in self._MARRIAGE_PURCHASE_FIELDS]
        if cols:
            self._execute(
                f"UPDATE marriage_purchases SET {', '.join(c + ' = ?' for c in cols)} WHERE id = ?",
                tuple(fields[c] for c in cols) + (item_id,),
            )

    def set_marriage_purchased(self, item_id: int, actual: float | None) -> None:
        """Tick an item off at *actual*, or untick it when *actual* is None."""
        self._execute(
            "UPDATE marriage_purchases SET is_purchased = ?, actual = ? WHERE id = ?",
            (0 if actual is None else 1, actual, item_id),
        )

    def delete_marriage_purchase(self, item_id: int) -> None:
        self._execute("DELETE FROM marriage_purchases WHERE id = ?", (item_id,))

    def add_marriage_contribution(self, name, amount, expected_month) -> int:
        return self._execute(
            "INSERT INTO marriage_contributions (name, amount, expected_month) VALUES (?, ?, ?)",
            (name, amount, expected_month),
        )

    def update_marriage_contribution(self, contribution_id: int, **fields) -> None:
        cols = [k for k in fields if k in self._MARRIAGE_CONTRIBUTION_FIELDS]
        if cols:
            self._execute(
                f"UPDATE marriage_contributions SET {', '.join(c + ' = ?' for c in cols)} WHERE id = ?",
                tuple(fields[c] for c in cols) + (contribution_id,),
            )

    def toggle_marriage_contribution(self, contribution_id: int) -> None:
        self._execute(
            "UPDATE marriage_contributions SET is_received = 1 - is_received WHERE id = ?",
            (contribution_id,),
        )

    def delete_marriage_contribution(self, contribution_id: int) -> None:
        self._execute("DELETE FROM marriage_contributions WHERE id = ?", (contribution_id,))

    def set_marriage_month_saving(self, month: str, amount: float | None) -> None:
        """Set one month's saving, or return it to the default when *amount* is None."""
        if amount is None:
            self._execute("DELETE FROM marriage_monthly_savings WHERE month = ?", (month,))
        else:
            self._execute(
                "INSERT INTO marriage_monthly_savings (month, amount) VALUES (?, ?)"
                " ON CONFLICT(month) DO UPDATE SET amount = excluded.amount",
                (month, amount),
            )
