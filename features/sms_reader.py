"""Bank SMS reader storage: the queue of messages for the model, the message
shapes the user has confirmed, and monthly charges found in the messages.

The queue is a column on bank_messages, so it survives a restart. app.py's
"BANK SMS" section owns the worker thread and what a reading does to money;
llm_reader.py owns the model and the checks. No routes here.
"""
from __future__ import annotations

import json
import re
import sqlite3
from datetime import date, timedelta

import bank_sms

ENABLED_SETTING = "sms_reader_enabled"          # "1" (default) or "0"
DISMISSED_SETTING = "sms_subscriptions_dismissed"
MAX_TRIES = 3

# bank_messages.reader_state
QUEUED, DONE, FAILED, OFF = "queued", "done", "failed", "off"     # '' = from before the reader


def migrate(conn) -> None:
    cols = {r[1] for r in conn.execute("PRAGMA table_info(bank_messages)")}
    #   sender:        the SMS sender name, when the phone sends one
    #   reader_state:  '' | queued | done | failed | off
    #   reader_json:   what the model's checked reading added ({"differs": …} etc.)
    #   reader_auto:   0 = the user asked not to record this paste on its own
    for name, ddl in (("sender", "TEXT NOT NULL DEFAULT ''"), ("reader_state", "TEXT NOT NULL DEFAULT ''"),
                      ("reader_json", "TEXT NOT NULL DEFAULT '{}'"), ("reader_tries", "INTEGER NOT NULL DEFAULT 0"),
                      ("reader_auto", "INTEGER NOT NULL DEFAULT 1")):
        if name not in cols:
            conn.execute(f"ALTER TABLE bank_messages ADD COLUMN {name} {ddl}")
    conn.execute("CREATE INDEX IF NOT EXISTS idx_bank_messages_reader ON bank_messages(reader_state)")
    conn.execute(
        """
        CREATE TABLE IF NOT EXISTS sms_shapes (
            id          INTEGER PRIMARY KEY AUTOINCREMENT,
            bank        TEXT    NOT NULL DEFAULT '',
            hash        TEXT    NOT NULL,
            shape_json  TEXT    NOT NULL,
            account_id  INTEGER,
            created_at  TEXT    NOT NULL DEFAULT (DATETIME('now', 'localtime')),
            UNIQUE(bank, hash)
        )
        """
    )


# ── the queue ───────────────────────────────────────────────────────────────

def enabled(db) -> bool:
    return db.get_setting(ENABLED_SETTING, "1") != "0"


def set_state(db, msg_id: int, state: str, info: dict | None = None) -> None:
    db._execute("UPDATE bank_messages SET reader_state = ?, reader_json = ? WHERE id = ?",
                (state, json.dumps(info or {}, ensure_ascii=False), msg_id))


def enqueue(db, msg_id: int, sender: str, auto: bool) -> None:
    db._execute("UPDATE bank_messages SET sender = ?, reader_auto = ?, reader_state = ?, reader_tries = 0"
                " WHERE id = ?", (sender, int(auto), QUEUED if enabled(db) else OFF, msg_id))


def next_queued(db) -> dict | None:
    """The next message to read: ones that wait for a reading first, then ones
    already recorded (they only gain tags)."""
    row = db._execute(
        "SELECT * FROM bank_messages WHERE reader_state = ?"
        " ORDER BY (kind = 'unknown' AND status = 'pending') DESC, id LIMIT 1", (QUEUED,), fetch="one")
    return db._bank_message_dict(row) if row else None


def count_try(db, msg_id: int, step: int = 1) -> None:
    db._execute("UPDATE bank_messages SET reader_tries = MAX(0, reader_tries + ?) WHERE id = ?", (step, msg_id))


def queued_count(db) -> int:
    row = db._execute("SELECT COUNT(*) AS n FROM bank_messages WHERE reader_state = ?", (QUEUED,), fetch="one")
    return row["n"] if row else 0


def requeue_waiting(db) -> int:
    """Read every unreadable waiting message again. Returns how many."""
    row = db._execute("SELECT COUNT(*) AS n FROM bank_messages WHERE status = 'pending' AND kind = 'unknown'"
                      " AND reader_state != ?", (QUEUED,), fetch="one")
    db._execute("UPDATE bank_messages SET reader_state = ?, reader_tries = 0"
                " WHERE status = 'pending' AND kind = 'unknown'", (QUEUED,))
    return row["n"]


def switch(db, on: bool) -> None:
    db.set_setting(ENABLED_SETTING, "1" if on else "0")
    if on:
        db._execute("UPDATE bank_messages SET reader_state = ?, reader_tries = 0 WHERE reader_state = ?",
                    (QUEUED, OFF))
        requeue_waiting(db)
    else:
        db._execute("UPDATE bank_messages SET reader_state = ? WHERE reader_state = ?", (OFF, QUEUED))


def file_has_queue(db_file: str) -> bool:
    """Whether a database that may not be open has messages to read. Uses its
    own short read-only connection, so a restart doesn't open every database."""
    try:
        conn = sqlite3.connect(f"file:{_uri_path(db_file)}?mode=ro", uri=True, timeout=2)
        try:
            return conn.execute("SELECT 1 FROM bank_messages WHERE reader_state = ? LIMIT 1",
                                (QUEUED,)).fetchone() is not None
        finally:
            conn.close()
    except sqlite3.Error:       # not there, or not upgraded yet: nothing to read
        return False


def file_has_foreign(db_file: str) -> bool:
    """Whether a database has a waiting message in another currency."""
    try:
        conn = sqlite3.connect(f"file:{_uri_path(db_file)}?mode=ro", uri=True, timeout=2)
        try:
            return conn.execute("SELECT 1 FROM bank_messages WHERE status = 'pending' AND "
                                "COALESCE(json_extract(parsed_json, '$.currency'), 'EGP') <> 'EGP' LIMIT 1").fetchone() is not None
        finally:
            conn.close()
    except sqlite3.Error:
        return False


def _uri_path(path: str) -> str:
    from urllib.parse import quote
    return quote(path.replace("\\", "/"))


def save_reading(db, msg_id: int, kind: str, parsed: dict, event_at: str, account_id: int | None,
                 status: str | None = None) -> None:
    """Replace what an unread message says (never one that was recorded)."""
    db._execute("UPDATE bank_messages SET kind = ?, parsed_json = ?, event_at = ?, account_id = ?,"
                " status = COALESCE(?, status) WHERE id = ? AND status != 'applied'",
                (kind, json.dumps(parsed, ensure_ascii=False), event_at, account_id, status, msg_id))


def save_tags(db, msg_id: int, parsed: dict) -> None:
    db._execute("UPDATE bank_messages SET parsed_json = ? WHERE id = ?",
                (json.dumps(parsed, ensure_ascii=False), msg_id))


# ── confirmed shapes ────────────────────────────────────────────────────────

def shapes(db, bank: str) -> list[dict]:
    """Confirmed shapes for a bank. A message whose bank nobody named (a paste)
    can use any bank's: the whole wording has to match anyway."""
    rows = db._execute("SELECT * FROM sms_shapes WHERE bank = ? OR ? = '' ORDER BY id DESC LIMIT 200",
                       (bank, bank), fetch="all")
    return [{**json.loads(r["shape_json"]), "id": r["id"], "bank": r["bank"], "account_id": r["account_id"]}
            for r in rows]


def shape_known(db, bank: str, shape_hash: str | None, kind: str) -> bool:
    return bool(shape_hash) and any(s["hash"] == shape_hash and s["kind"] == kind for s in shapes(db, bank))


def save_shape(db, bank: str, shape: dict, account_id: int | None) -> None:
    db._execute("INSERT INTO sms_shapes (bank, hash, shape_json, account_id) VALUES (?, ?, ?, ?)"
                " ON CONFLICT(bank, hash) DO UPDATE SET shape_json = excluded.shape_json,"
                " account_id = excluded.account_id",
                (bank, shape["hash"], json.dumps(shape, ensure_ascii=False), account_id))


def forget_shapes(db, ids: list[int] | None = None) -> None:
    if ids is None:
        db._execute("DELETE FROM sms_shapes")
    for i in ids or []:
        db._execute("DELETE FROM sms_shapes WHERE id = ?", (i,))


def shape_count(db) -> int:
    return db._execute("SELECT COUNT(*) AS n FROM sms_shapes", fetch="one")["n"]


# ── monthly charges ─────────────────────────────────────────────────────────

def merchant_key(name: str) -> str:
    """NETFLIX.COM, Netflix 4481 and "NETFLIX COM" are one shop."""
    words = re.findall(r"[^\W\d_]+", (name or "").lower())
    words = [w for w in words if w not in ("com", "www", "http", "https", "inc", "ltd", "llc", "co", "egypt",
                                           "cairo", "eg", "help", "bill", "pay")]
    return " ".join(words[:3])


def monthly_charges(db, today: date) -> list[dict]:
    """Charges that come about once a month from the same shop for a similar
    amount, at least twice; plus single charges tagged as a subscription.
    Charges on a card someone else uses are theirs and are left out."""
    holders = {h["digits"] for h in db.get_card_holders()}
    since = (today - timedelta(days=400)).isoformat()
    groups: dict[tuple[str, str], list[dict]] = {}
    for status in ("applied", "pending"):
        for m in db.list_bank_messages(status, limit=1000):
            p = m["parsed"]
            if (m["kind"] not in ("card_charge", "debit_card") or m["event_at"] < since or not p.get("amount")
                    or p.get("digits") in holders or "cash" in p.get("tags", [])):
                continue
            key = merchant_key(p.get("merchant", ""))
            if len(key) >= 3:
                groups.setdefault((key, p.get("currency", "EGP")), []).append(m)
    out = []
    for (key, currency), msgs in groups.items():
        msgs.sort(key=lambda m: m["event_at"])
        last = msgs[-1]
        amount = last["parsed"]["amount"]
        run = [last]
        for m in reversed(msgs[:-1]):
            gap = (date.fromisoformat(bank_sms.event_date(run[-1]["event_at"]))
                   - date.fromisoformat(bank_sms.event_date(m["event_at"]))).days
            close = abs(m["parsed"]["amount"] - run[-1]["parsed"]["amount"]) <= max(
                5.0, 0.2 * run[-1]["parsed"]["amount"])
            if close and 25 <= gap <= 36:
                run.append(m)
            elif gap > 36:
                break
        tagged = any("subscription" in m["parsed"].get("tags", []) for m in msgs)
        # A shop visited all the time matches some month-old visit by chance.
        steady = len(run) >= 2 and len(msgs) <= len(run) * 1.5
        last_day = date.fromisoformat(bank_sms.event_date(last["event_at"]))
        if not (steady or tagged) or (today - last_day).days > 45:
            continue
        foreign = currency != "EGP"
        out.append({
            "key": f"{key}|{currency}", "name": (last["parsed"].get("merchant") or key).strip()[:80],
            "amount": last["result"].get("amount") if foreign else amount, "charged": amount,
            "currency": currency, "day": last_day.day, "times": len(run), "sure": steady,
            "last_at": last_day.isoformat(), "last_id": last["id"], "last_applied": last["status"] == "applied",
        })
    out.sort(key=lambda s: (not s["sure"], s["name"].lower()))
    return out


def dismissed(db) -> list[str]:
    try:
        value = json.loads(db.get_setting(DISMISSED_SETTING, "") or "[]")
        return value if isinstance(value, list) else []
    except ValueError:
        return []


def dismiss(db, key: str) -> None:
    db.set_setting(DISMISSED_SETTING, json.dumps(list(dict.fromkeys(dismissed(db) + [key]))[-200:],
                                                 ensure_ascii=False))
