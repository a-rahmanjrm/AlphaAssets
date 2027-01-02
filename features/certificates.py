"""Bank certificates (CDs): what is in them, what they pay and when, and how they end.

The person says everything: bank, amount, currency, rate (one, or one for each year when it
falls), how often the interest is paid, into which account, for how long, and what happens
at the end. The app works out the dates and the interest expected (simple interest, equal
parts), and the person confirms what really came.

A certificate's money is not in Free to spend. Its interest goes into the account it is paid
into by itself, on its day (settle()). An account that gets bank messages waits one day longer:
the bank's message then records it (match()), or a figure of the bank's that already has it.
So nothing counts twice. The person can turn that off for a certificate, and take a payment
back; one taken back never goes in by itself again. The money that comes back at the end
moves a balance only when the person says so.

Money kept: certificates and certificate_payouts. schedule() is the one place that works
out dates and interest, coming() what is still to come, for the plans.
"""
from __future__ import annotations

import calendar
import json
import re
from datetime import date, timedelta

import db_manager        # its clock, the one the tests move
from features import bank_marks
from features.currency import CURRENCIES, published
from money_words import CUR
from features.spending import (InputError, all_or_nothing, bank_or_error, json_body, json_errors, parse_amount, parse_day,
                               parse_text)

PAYOUTS = {"monthly": (1, "Every month"), "quarterly": (3, "Every 3 months"), "semiannual": (6, "Every 6 months"),
           "annual": (12, "Every year"), "maturity": (0, "All at the end")}
AT_MATURITY = {"withdraw": "The money goes back to the account", "renew_all": "Renews with its interest",
               "renew_principal": "Renews without its interest", "invest": "Goes into my savings to invest", "ask": "Not decided yet"}
KINDS = ("interest", "principal", "held")      # held: taken back by the person, so it isn't added by itself again
MAX_TERM = 240          # months
MAX_RATE = 100
SOON_MONTHS = 1         # so long before it ends the person is asked what comes next
EARLY_DAYS, LATE_DAYS = 2, 4        # a bank may pay before or after a weekend or a holiday
INTEREST_WORDS = re.compile(r"certificate|interest|coupon|profit|شهاد|عائد|عوائد|فائدة|فوائد|[اأ]رباح", re.I)


def migrate(conn) -> None:
    conn.executescript("""
        CREATE TABLE IF NOT EXISTS certificates (
            id          INTEGER PRIMARY KEY AUTOINCREMENT,
            name        TEXT    NOT NULL,
            bank        TEXT    NOT NULL DEFAULT '',
            number      TEXT    NOT NULL DEFAULT '',
            account_id  INTEGER,                          -- where the interest and the money go
            currency    TEXT    NOT NULL DEFAULT 'EGP',
            principal   REAL    NOT NULL,
            rates       TEXT    NOT NULL,                 -- JSON: a yearly percent, or one for each year
            payout      TEXT    NOT NULL,
            term_months INTEGER NOT NULL,
            started_on  TEXT    NOT NULL,
            at_maturity TEXT    NOT NULL DEFAULT 'ask',
            status      TEXT    NOT NULL DEFAULT 'active', -- active | ended | renewed
            ended_on    TEXT    NOT NULL DEFAULT '',
            renewed_from INTEGER,
            note        TEXT    NOT NULL DEFAULT '',
            created_at  TEXT    NOT NULL DEFAULT (datetime('now', 'localtime'))
        );
        CREATE TABLE IF NOT EXISTS certificate_payouts (
            id             INTEGER PRIMARY KEY AUTOINCREMENT,
            certificate_id INTEGER NOT NULL,
            kind           TEXT    NOT NULL,              -- interest | principal
            due_on         TEXT    NOT NULL DEFAULT '',   -- the payment it stands for
            paid_on        TEXT    NOT NULL,
            amount         REAL    NOT NULL,
            account_id     INTEGER,                       -- set only when its balance was raised
            note           TEXT    NOT NULL DEFAULT '',
            created_at     TEXT    NOT NULL DEFAULT (datetime('now', 'localtime'))
        );
        CREATE INDEX IF NOT EXISTS idx_certificate_payouts ON certificate_payouts(certificate_id, due_on);
    """)
    have = {r[1] for r in conn.execute("PRAGMA table_info(certificates)")}
    if "auto_add" not in have:
        conn.execute("ALTER TABLE certificates ADD COLUMN auto_add INTEGER NOT NULL DEFAULT 1")     # the interest goes into the account by itself
        conn.execute("ALTER TABLE certificates ADD COLUMN auto_from TEXT NOT NULL DEFAULT ''")      # what is due from this day on; earlier ones may be in the balance already
        conn.execute("ALTER TABLE certificates ADD COLUMN donate INTEGER NOT NULL DEFAULT 0")       # the donation share comes off its interest too
        conn.execute("UPDATE certificates SET auto_from = ?", (_today().isoformat(),))
        conn.execute("ALTER TABLE certificate_payouts ADD COLUMN auto INTEGER NOT NULL DEFAULT 0")  # the app added it by itself
        conn.execute("ALTER TABLE certificate_payouts ADD COLUMN message_id INTEGER")               # the bank message that recorded it
        conn.execute("ALTER TABLE certificate_payouts ADD COLUMN donation REAL NOT NULL DEFAULT 0") # what joined the donation target
        _first_of_the_month(conn)
    conn.commit()


def _first_of_the_month(conn) -> None:
    """Payments recorded while a day that a month doesn't have meant its last day: they follow to the 1st."""
    for cert_id, started_on, term, payout in conn.execute("SELECT id, started_on, term_months, payout FROM certificates").fetchall():
        start, step = date.fromisoformat(started_on), PAYOUTS[payout][0] or term
        for months in [*range(step, term, step), term]:
            new = add_months(start, months)
            if new.day != start.day:
                conn.execute("UPDATE certificate_payouts SET due_on = ? WHERE certificate_id = ? AND due_on = ?",
                             (new.isoformat(), cert_id, (new - timedelta(days=1)).isoformat()))


def _today() -> date:
    return db_manager.date.today()


def add_months(day: date, months: int) -> date:
    """The same day *months* later. A month without that day (the 31st, 29 February) gives the 1st of the one after."""
    year, month = divmod(day.year * 12 + day.month - 1 + months, 12)
    if day.day > calendar.monthrange(year, month + 1)[1]:
        return date(year, month + 2, 1)         # never December: it has 31 days
    return date(year, month + 1, day.day)


# ── the figures ─────────────────────────────────────────────────────────────

def schedule(cert: dict, paid: list[dict], today: date, by_itself: str = "") -> dict:
    """Every payment of a certificate with its amount, and where it stands *today*.
    The parts always add up to the interest over the whole term. *by_itself*: payments due
    from that day on go into the account without anyone being asked ("" = none do)."""
    start, term = date.fromisoformat(cert["started_on"]), cert["term_months"]
    rates = cert["rates"]
    maturity = add_months(start, term)
    step = PAYOUTS[cert["payout"]][0] or term

    def interest_to(month: int) -> float:
        """Simple interest from the start to that month."""
        total = 0.0
        for year in range((month + 11) // 12):
            months = min(month - year * 12, 12)
            total += cert["principal"] * rates[min(year, len(rates) - 1)] / 100 * months / 12
        return round(total + 1e-9, 2)
    got = {p["due_on"]: p for p in paid if p["kind"] == "interest" and p["due_on"]}
    held = {p["due_on"] for p in paid if p["kind"] == "held"}
    payments, before = [], 0.0
    for end in [*range(step, term, step), term]:
        so_far, due = interest_to(end), add_months(start, end).isoformat()
        one = got.get(due)
        payments.append({"due_on": due, "amount": round(so_far - before, 2), "paid": one is not None,
                         "received": one["amount"] if one else None, "payout_id": one["id"] if one else None,
                         "from_message": bool(one and one.get("message_id")), "auto": bool(one and one.get("auto")),
                         "by_itself": bool(by_itself) and one is None and due >= by_itself and due not in held})
        before = so_far
    received = round(sum(p["amount"] for p in paid if p["kind"] == "interest"), 2)
    waiting = [p for p in payments if not p["paid"]]
    year = max(0, ((today.year - start.year) * 12 + today.month - start.month - (today.day < start.day)) // 12)
    return {"maturity": maturity.isoformat(), "days_left": max((maturity - today).days, 0),
            "matured": cert["status"] == "active" and today >= maturity, "rate_now": rates[min(year, len(rates) - 1)],
            "payments": payments, "total_interest": before, "interest_received": received,
            "interest_left": round(sum(p["amount"] for p in waiting), 2),
            "next_payment": waiting[0] if waiting and cert["status"] == "active" else None,
            "overdue": sum(1 for p in waiting if p["due_on"] <= today.isoformat() and not p["by_itself"]) if cert["status"] == "active" else 0,
            "listening": cert["status"] == "active" and any(p["by_itself"] and p["due_on"] <= today.isoformat() for p in waiting),
            "ends_soon": cert["status"] == "active" and add_months(maturity, -SOON_MONTHS) <= today < maturity,
            "this_month": _between(cert, payments, today.isoformat()[:7]), "this_year": _between(cert, payments, today.isoformat()[:4])}


def _between(cert: dict, payments: list[dict], when: str) -> dict:
    """The interest of a month ("2026-12") or a year ("2026"): what came, what is still to come and when."""
    there = [p for p in payments if p["due_on"].startswith(when)]
    left = [p for p in there if not p["paid"]] if cert["status"] == "active" else []
    received, to_come = round(sum(p["received"] for p in there if p["paid"]), 2), round(sum(p["amount"] for p in left), 2)
    return {"received": received, "to_come": to_come, "total": round(received + to_come, 2), "days": [p["due_on"] for p in left]}


def _cert(row) -> dict:
    cert = dict(row)
    cert["rates"] = json.loads(cert["rates"])
    return cert


def _payouts(db, cert_id: int) -> list[dict]:
    return [dict(r) for r in db._execute("SELECT * FROM certificate_payouts WHERE certificate_id = ? ORDER BY paid_on, id",
                                         (cert_id,), fetch="all")]


def _by_itself(cert: dict, account: dict | None) -> str:
    """From which day its interest goes into the account without anyone being asked; "" = it doesn't.
    Interest that joins a renewed certificate at the end never reaches an account."""
    if (not cert["auto_add"] or not account or account["is_archived"] or account["currency"] != cert["currency"]
            or cert["payout"] == "maturity" and cert["at_maturity"] == "renew_all"):
        return ""
    return cert["auto_from"] or cert["created_at"][:10]


def donation_percent(db) -> float:
    """The share a paycheck gives, as on the Paycheck settings (15 where it was never set)."""
    try:
        return min(max(float(db.get_setting("paycheck_donation_percent", "") or 15), 0), 100)
    except ValueError:
        return 0.0


def _share(db, cert: dict, amount: float) -> float:
    """What the person agreed to give of *amount*, in the certificate's currency."""
    return round(amount * donation_percent(db) / 100, 2) if cert["donate"] else 0.0


def view(db, row, accounts: dict | None = None, told: dict | None = None) -> dict:
    cert, main = _cert(row), db.main_currency()
    accounts = accounts if accounts is not None else {a["id"]: a for a in db.get_all_accounts()}
    account, paid = accounts.get(cert["account_id"]), _payouts(db, cert["id"])
    rate = 1.0 if cert["currency"] == main else (published(cert["currency"], main) or {}).get("rate")
    by_itself = _by_itself(cert, account)
    return {**cert, **schedule(cert, paid, _today(), by_itself), "payouts": [p for p in paid if p["kind"] != "held"],
            "account_name": account["name"] if account else "", "auto_add": bool(cert["auto_add"]), "donate": bool(cert["donate"]),
            "adds_itself": bool(by_itself), "waits_a_day": bool(account and account["sms_digits"]),
            "payout_label": PAYOUTS[cert["payout"]][1], "at_maturity_label": AT_MATURITY[cert["at_maturity"]],
            "mark": bank_marks.of_entry(cert["bank_icon"], cert["bank"], cert["name"], cert["currency"], account, told or {}),
            "in_main": None if rate is None else round(cert["principal"] * rate, 2),
            "interest_in_main": None if rate is None else rate}


def listing(db, active_only: bool = False) -> list[dict]:
    rows = db._execute("SELECT * FROM certificates" + (" WHERE status = 'active'" if active_only else ""), fetch="all")
    accounts = {a["id"]: a for a in db.get_all_accounts()} if rows else {}
    told = bank_marks.senders(db) if rows else {}
    out = [view(db, r, accounts, told) for r in rows]
    for c in out:
        rate = c.pop("interest_in_main")
        c["rate_to_main"] = rate
        c["left_in_main"] = None if rate is None else round(c["interest_left"] * rate, 2)
        c["received_in_main"] = None if rate is None else round(c["interest_received"] * rate, 2)
    return sorted(out, key=lambda c: (c["status"] != "active", c["maturity"], c["id"]))


def totals(certs: list[dict]) -> dict:
    """In the main currency. *without_rate*: how many are left out for want of a rate."""
    live = [c for c in certs if c["status"] == "active"]

    def between(key: str) -> dict:
        parts = [(c[key], c["rate_to_main"] or 0) for c in certs]
        received, to_come = (round(sum(p[k] * rate for p, rate in parts), 2) for k in ("received", "to_come"))
        return {"received": received, "to_come": to_come, "total": round(received + to_come, 2),
                "days": sorted({d for p, _ in parts for d in p["days"]})}
    return {"this_month": between("this_month"), "this_year": between("this_year"), "count": len(live), "principal": round(sum(c["in_main"] or 0 for c in live), 2),
            "interest_left": round(sum(c["left_in_main"] or 0 for c in live), 2),
            "interest_received": round(sum(c["received_in_main"] or 0 for c in certs), 2),
            "without_rate": sum(1 for c in live if c["in_main"] is None)}


def money_in(db) -> float:
    """What the running certificates hold, in the main currency."""
    return totals(listing(db, active_only=True))["principal"]


def coming_up(db) -> list[dict]:
    """What to remind about: {id, name, kind: matures|matured|payment|added, day, amount, currency, account_name, plan}."""
    out, today = [], _today()
    for c in listing(db):
        say = {"id": c["id"], "name": c["name"], "currency": c["currency"], "account_name": c["account_name"], "plan": c["at_maturity"]}
        if c["matured"] or c["ends_soon"]:
            out.append({**say, "kind": "matured" if c["matured"] else "matures", "day": c["maturity"], "amount": c["principal"]})
        due = next((p for p in c["payments"] if not p["paid"] and not p["by_itself"]), None)
        if due and due["due_on"] <= today.isoformat() and c["status"] == "active" and not c["matured"]:
            out.append({**say, "kind": "payment", "day": due["due_on"], "amount": due["amount"]})
        for p in c["payouts"]:
            if p["auto"] and p["account_id"] and p["created_at"][:10] >= (today - timedelta(days=2)).isoformat():
                out.append({**say, "kind": "added", "day": p["due_on"], "amount": p["amount"], "payout_id": p["id"]})
    return out


def coming(db, until: date) -> dict:
    """The interest still to come up to *until*, for the plans: {rows, ends}. A row's *net* is in the
    main currency and less the donation share, if the person agreed to one; *counts*: it will be in Free
    to spend. *ends*: certificates whose money comes back or renews by then; that isn't counted."""
    today, last, rows, ends = _today().isoformat(), until.isoformat(), [], []
    accounts = {a["id"]: a for a in db.get_all_accounts()}
    for c in listing(db, active_only=True):
        account = accounts.get(c["account_id"])
        say = {"certificate_id": c["id"], "name": c["name"], "currency": c["currency"], "account_name": c["account_name"]}
        joins = c["payout"] == "maturity" and c["at_maturity"] == "renew_all"       # it never reaches an account
        for p in c["payments"]:
            if p["paid"] or p["due_on"] > last or joins or p["due_on"] < today and not p["by_itself"]:
                continue
            gives = _share(db, c, p["amount"])
            net = None if c["rate_to_main"] is None else round((p["amount"] - gives) * c["rate_to_main"], 2)
            rows.append({**say, "day": p["due_on"], "amount": p["amount"], "donation": gives, "net": net, "by_itself": p["by_itself"],
                         "counts": net is not None and (account is None or db.counts_in_free(account))})
        if c["maturity"] <= last:
            ends.append({**say, "day": c["maturity"], "amount": c["principal"], "plan": c["at_maturity"], "plan_label": c["at_maturity_label"]})
    return {"rows": sorted(rows, key=lambda r: (r["day"], r["certificate_id"])), "ends": sorted(ends, key=lambda r: (r["day"], r["certificate_id"]))}


# ── interest that comes ─────────────────────────────────────────────────────

def _free(db) -> float:
    return db.get_discretionary_balance()["discretionary"]


def _give(db, share: float) -> None:
    """*share* (minus to take it back) joins what is still to give this month, as from a paycheck."""
    for key in ("monthly_donation_target", "donation_base_target"):
        try:
            now = float(db.get_setting(key, "") or 0)
        except ValueError:
            now = 0.0
        db.set_setting(key, str(round(max(now + share, 0), 2)))


def _record(db, cert: dict, due_on: str, amount: float, day: str, **more) -> int:
    """One interest payment that came, with the share of it the person agreed to give. Moves no account."""
    main = db.main_currency()
    rate = 1.0 if cert["currency"] == main else (published(cert["currency"], main) or {}).get("rate") or 0
    share = round(_share(db, cert, amount) * rate, 2)
    if share:
        _give(db, share)
    db._execute("DELETE FROM certificate_payouts WHERE certificate_id = ? AND kind = 'held' AND due_on = ?", (cert["id"], due_on))
    row = {"certificate_id": cert["id"], "kind": "interest", "due_on": due_on, "paid_on": day, "amount": amount, "donation": share,
           "created_at": db_manager.datetime.now().strftime("%Y-%m-%d %H:%M:%S"), **more}
    payout_id = db._execute(f"INSERT INTO certificate_payouts ({', '.join(row)}) VALUES ({', '.join('?' * len(row))})", tuple(row.values()))
    db.log_event("Certificate", "interest", entity_name=cert["name"], amount=amount)
    return payout_id


def take_back(db, payout: dict, moves: bool = True) -> None:
    """A recorded payment goes away, with its donation share and what it added to an account.
    *moves* False: the balance follows a later figure of the bank's, so it stays."""
    if payout["donation"]:
        _give(db, -payout["donation"])
    account = db.get_account(payout["account_id"]) if payout["account_id"] else None
    if account and moves:
        db.set_account_balance(account, round(db.get_account_balance(account) - payout["amount"], 2))
    db._execute("DELETE FROM certificate_payouts WHERE id = ?", (payout["id"],))


def hold(db, payout: dict) -> None:
    """The person took it back, so it waits for them and never goes in by itself again."""
    db._execute("INSERT INTO certificate_payouts (certificate_id, kind, due_on, paid_on, amount) VALUES (?, 'held', ?, ?, 0)",
                (payout["certificate_id"], payout["due_on"], _today().isoformat()))


def settle(db, bank_has) -> int:
    """Interest whose day has come goes into its account. An account with bank messages waits until the
    day after. *bank_has(account, day, amount)*: the balance already follows a figure of the bank's that
    has it; then it is only recorded. Returns how many were added."""
    today, count = _today(), 0
    rows = db._execute("SELECT * FROM certificates WHERE auto_add = 1 AND account_id IS NOT NULL AND (status = 'active' OR ended_on >= ?)",
                       ((today - timedelta(days=31)).isoformat(),), fetch="all")
    for cert in map(_cert, rows):
        account = db.get_account(cert["account_id"])
        since = _by_itself(cert, account)
        if not since:
            continue
        last = today.isoformat() if cert["status"] == "active" else min(today.isoformat(), cert["ended_on"])
        for p in schedule(cert, _payouts(db, cert["id"]), today, since)["payments"]:
            if not p["by_itself"] or p["due_on"] > last or p["due_on"] == today.isoformat() and account["sms_digits"]:
                continue
            old, there = _free(db), bank_has(account, p["due_on"], p["amount"])
            if not there:
                db.set_account_balance(account, round(db.get_account_balance(account) + p["amount"], 2))
            _record(db, cert, p["due_on"], p["amount"], p["due_on"], auto=1, account_id=None if there else account["id"],
                    note="Already in the bank's figure" if there else "")
            db.log_disc_event(account["name"], old, _free(db), f"+{cert['currency']} {p['amount']:,.2f} interest: {cert['name']}")
            count += 1
    return count


def not_in_yet(db, account: dict, day: str) -> float:
    """Interest due by *day* that still waits to go into this account by itself."""
    total = 0.0
    for cert in map(_cert, db._execute("SELECT * FROM certificates WHERE account_id = ? AND auto_add = 1 AND status = 'active'",
                                       (account["id"],), fetch="all")):
        total += sum(p["amount"] for p in schedule(cert, _payouts(db, cert["id"]), _today(), _by_itself(cert, account))["payments"]
                     if p["by_itself"] and p["due_on"] <= day)
    return round(total, 2)


def match(db, account: dict, amount: float, day: str, text: str = "") -> dict | None:
    """The interest payment a bank message about money in is: into this account, about this amount, around its day.
    Without a word about interest in it the amount has to be the one expected. Returns {cert, due_on, payout}, where
    *payout* is what was recorded for it before the message came."""
    came, near, best = date.fromisoformat(day), .15 if INTEREST_WORDS.search(text) else .01, None
    for cert in map(_cert, db._execute("SELECT * FROM certificates WHERE account_id = ? AND currency = ? AND (status = 'active' OR ended_on >= ?)",
                                       (account["id"], account["currency"], (came - timedelta(days=31)).isoformat()), fetch="all")):
        paid = {p["due_on"]: p for p in _payouts(db, cert["id"]) if p["kind"] == "interest"}
        for p in schedule(cert, [], _today())["payments"]:
            late, got = (came - date.fromisoformat(p["due_on"])).days, paid.get(p["due_on"])
            off = abs(amount - (got["amount"] if got else p["amount"]))
            if (not -EARLY_DAYS <= late <= LATE_DAYS or off > p["amount"] * near + .005 or got and got["message_id"]
                    or cert["status"] != "active" and p["due_on"] > cert["ended_on"]):
                continue
            rank = (got is not None, off, abs(late))
            if best is None or rank < best[0]:
                best = rank, {"cert": cert, "due_on": p["due_on"], "payout": got}
    return best[1] if best else None


def from_message(db, found: dict, amount: float, day: str, message_id: int) -> dict:
    """The bank's message *found* by match() records the payment. Its balance is the message's own work."""
    payout_id = _record(db, found["cert"], found["due_on"], amount, day, message_id=message_id)
    return {"id": found["cert"]["id"], "name": found["cert"]["name"], "due_on": found["due_on"], "payout_id": payout_id}


def message_undone(db, payout_id: int) -> None:
    row = db._execute("SELECT * FROM certificate_payouts WHERE id = ?", (payout_id,), fetch="one")
    if row is not None:
        take_back(db, dict(row), moves=False)
        hold(db, dict(row))


# ── checking what is typed ──────────────────────────────────────────────────

def _choice(data: dict, key: str, among, kept, what: str):
    value = data.get(key, kept)
    if not isinstance(value, str) or value not in among:
        raise InputError(what)
    return value


def _switch(data: dict, key: str, kept) -> int:
    value = data.get(key, bool(kept))
    if not isinstance(value, bool):
        raise InputError("Choose yes or no")
    return int(value)


def _rates(data: dict, kept: list | None, term: int) -> list[float]:
    """"rate": 20, or "rates": [27, 22, 17] for a certificate whose rate changes every year."""
    given = data.get("rates") if data.get("rates") else [data["rate"]] if "rate" in data else kept
    if not isinstance(given, list) or not given:
        raise InputError("Enter the interest rate")
    if len(given) > 1 and len(given) != (term + 11) // 12:
        raise InputError("Enter one rate for each year")
    out = []
    for value in given:
        try:
            rate = round(float(value), 4)
        except (TypeError, ValueError, OverflowError):
            raise InputError("Enter a valid interest rate") from None
        if isinstance(value, bool) or not 0 <= rate <= MAX_RATE:
            raise InputError("Enter a valid interest rate")
        out.append(rate)
    return out


def _fields(db, data: dict, old: dict | None) -> dict:
    old = old or {}
    code = str(data.get("currency") or old.get("currency") or db.main_currency()).upper()
    if code not in CURRENCIES:
        raise InputError("Choose a currency from the list")
    term = data.get("term_months", old.get("term_months"))
    if isinstance(term, bool) or not isinstance(term, int) or not 1 <= term <= MAX_TERM:
        raise InputError("Enter how many months it lasts")
    bank = parse_text(data.get("bank", old.get("bank", "")), 80, "bank")
    name = parse_text(data.get("name", old.get("name", "")), 80, "name") or (f"{bank} certificate" if bank else "Certificate")
    account_id = data.get("account_id", old.get("account_id"))
    if account_id:
        account = db.get_account(account_id) if isinstance(account_id, int) and not isinstance(account_id, bool) else None
        if not account or account["kind"] != "bank":
            raise InputError("Choose one of your bank accounts")
    icon = bank_marks.icon_in(data.get("bank_icon", old.get("bank_icon", "")))
    if icon is None:
        raise InputError("Choose a bank from the list")
    return {
        "name": name, "bank": bank, "bank_icon": icon, "number": parse_text(data.get("number", old.get("number", "")), 40, "number"),
        "account_id": account_id or None, "currency": code,
        "principal": parse_amount(data.get("principal", old.get("principal"))),
        "rates": _rates(data, old.get("rates"), term),
        "payout": _choice(data, "payout", PAYOUTS, old.get("payout"), "Choose how often the interest is paid"),
        "term_months": term, "started_on": parse_day(data.get("started_on", old.get("started_on"))),
        "at_maturity": _choice(data, "at_maturity", AT_MATURITY, old.get("at_maturity", "ask"), "Choose what happens at the end"),
        "note": parse_text(data.get("note", old.get("note", "")), 500, "note"),
        "auto_add": _switch(data, "auto_add", old.get("auto_add", 1)), "donate": _switch(data, "donate", old.get("donate", 0)),
    }


def _insert(db, fields: dict, renewed_from: int | None = None) -> int:
    row = {**fields, "rates": json.dumps(fields["rates"]), "renewed_from": renewed_from, "auto_from": _today().isoformat()}
    return db._execute(f"INSERT INTO certificates ({', '.join(row)}) VALUES ({', '.join('?' * len(row))})", tuple(row.values()))


def _dates(cert: dict) -> list[str]:
    return [p["due_on"] for p in schedule({**cert, "status": "active"}, [], _today())["payments"]]


def _follow_dates(db, cert_id: int, old: dict, new: dict) -> None:
    """Another day or length moves the payments. What was recorded stays with its payment, and only what is
    due from today on goes in by itself: one from before may be in the balance already."""
    before, after = _dates(old), _dates(new)
    if before == after and bool(new["auto_add"]) == bool(old["auto_add"]) and new["account_id"] == old["account_id"]:
        return
    if before != after and old["payout"] == new["payout"]:
        moved = dict(zip(before, after))
        for p in _payouts(db, cert_id):
            if p["due_on"] in moved:
                db._execute("UPDATE certificate_payouts SET due_on = ? WHERE id = ?", (moved[p["due_on"]], p["id"]))
    db._execute("UPDATE certificates SET auto_from = ? WHERE id = ?", (_today().isoformat(), cert_id))


def _add_to_account(db, cert: dict, account_id, amount: float, what: str) -> int:
    """Raise an account's balance, only because the person asked for it."""
    account = db.get_account(account_id) if isinstance(account_id, int) and not isinstance(account_id, bool) else None
    if account is None or account["kind"] != "bank" or account["is_archived"]:
        raise InputError("Choose one of your bank accounts")
    if account["currency"] != cert["currency"]:
        raise InputError(f"{account['name']} is in {account['currency']} and this certificate in {cert['currency']}. "
                         "Change the account's balance yourself.")
    old = db.get_discretionary_balance()["discretionary"]
    db.set_account_balance(account, round(db.get_account_balance(account) + amount, 2))
    db.log_disc_event(account["name"], old, db.get_discretionary_balance()["discretionary"],
                      f"+{cert['currency']} {amount:,.2f} {what}: {cert['name']}")
    return account["id"]


# ── routes ──────────────────────────────────────────────────────────────────

NAV = ("certificates", "/certificates", "Certificates",
       '<path d="M5 4h14v11H5z"/><path d="M8 8h8M8 11h5"/><circle cx="16" cy="16" r="3"/><path d="M14.5 18.5 14 22l2-1 2 1-.5-3.5"/>')


def register(app, ctx) -> None:
    from flask import jsonify, render_template, request
    from features import banks, loans

    db = ctx.db

    def add_interest() -> None:
        settle(db, ctx.helpers.bank_has_interest)
    # The checked words of features/banks.py (docs/fiqh.md): the same rulings name certificates too.
    about = {**banks.SAVINGS_NOTE, "text": banks.SAVINGS_NOTE["text"].replace("This account pays", "A certificate pays")}

    def find(cert_id: int) -> dict:
        row = db._execute("SELECT * FROM certificates WHERE id = ?", (cert_id,), fetch="one")
        if row is None:
            raise InputError("This certificate no longer exists")
        return _cert(row)

    @app.route("/certificates")
    def certificates_page():
        return render_template("certificates.html")

    @app.route("/api/certificates")
    def api_certificates():
        with db.transaction():
            certs, told = listing(db), bank_marks.senders(db)
            return jsonify({
                "ok": True, "certificates": certs, "totals": totals(certs), "today": _today().isoformat(),
                "main": db.main_currency(), "donation_percent": donation_percent(db), "riba_view": loans.riba_view(), "about": about if loans.riba_view() else None,
                "accounts": [{"id": a["id"], "name": a["name"], "currency": a["currency"], "sms": bool(a["sms_digits"]), "mark": bank_marks.of_account(a, told)}     # sms: its interest waits a day for the bank's message
                             for a in db.get_accounts("bank")],
                "currencies": list(CURRENCIES),
                "payouts": [{"key": k, "label": label} for k, (_, label) in PAYOUTS.items()],
                "endings": [{"key": k, "label": label} for k, label in AT_MATURITY.items()]})

    @app.route("/api/certificates", methods=["POST"])
    @json_errors
    @all_or_nothing(db)
    def api_certificate_add():
        """With "preview": true nothing is saved and the dates and interest come back."""
        data = json_body()
        fields = _fields(db, data, None)
        if data.get("preview") is True:
            return jsonify({"ok": True, "preview": schedule({**fields, "status": "active"}, [], _today())})
        cert_id = _insert(db, fields)
        db.log_event("Certificate", "added", entity_name=fields["name"], amount=fields["principal"],
                     description=f"{fields['currency']} {fields['principal']:,.2f} for {fields['term_months']} months")
        if data.get("past_received") is True:      # bought before it was added here
            record_due(cert_id, today_too=True)
        add_interest()
        return jsonify({"ok": True, "id": cert_id})

    @app.route("/api/certificates/<int:cert_id>", methods=["PUT"])
    @json_errors
    @all_or_nothing(db)
    def api_certificate_update(cert_id):
        old = find(cert_id)
        fields = _fields(db, json_body(), old)
        row = {**fields, "rates": json.dumps(fields["rates"])}
        db._execute(f"UPDATE certificates SET {', '.join(k + ' = ?' for k in row)} WHERE id = ?", (*row.values(), cert_id))
        _follow_dates(db, cert_id, old, fields)
        add_interest()
        db.log_event("Certificate", "changed", entity_name=fields["name"], amount=fields["principal"])
        return jsonify({"ok": True})

    @app.route("/api/certificates/<int:cert_id>", methods=["DELETE"])
    @json_errors
    @all_or_nothing(db)
    def api_certificate_delete(cert_id):
        """For one added by mistake. Balances raised by its payments stay as they are."""
        cert = find(cert_id)
        db._execute("DELETE FROM certificate_payouts WHERE certificate_id = ?", (cert_id,))
        db._execute("DELETE FROM certificates WHERE id = ?", (cert_id,))
        db.log_event("Certificate", "deleted", entity_name=cert["name"], amount=cert["principal"])
        return jsonify({"ok": True})

    def now_of(cert: dict) -> dict:
        account = db.get_account(cert["account_id"]) if cert["account_id"] else None
        return schedule(cert, _payouts(db, cert["id"]), _today(), _by_itself(cert, account))

    def record_due(cert_id: int, today_too: bool = False) -> int:
        """Every payment whose day has come is recorded as it was expected. No balance moves and nothing
        is given of it: this money already went through the account."""
        cert, today = find(cert_id), _today().isoformat()
        due = [p for p in now_of(cert)["payments"] if not p["paid"] and p["due_on"] <= today and (today_too or not p["by_itself"])]
        for p in due:
            _record(db, {**cert, "donate": 0}, p["due_on"], p["amount"], p["due_on"])
        return len(due)

    @app.route("/api/certificates/<int:cert_id>/payout", methods=["POST"])
    @json_errors
    @all_or_nothing(db)
    def api_certificate_payout(cert_id):
        """Interest that came: the next one expected, or the "due_on" sent. "amount" is what
        really came. "account_id" also raises that account's balance. {"all_due": true} records
        every one that was due, as expected."""
        cert, data = find(cert_id), json_body()
        if data.get("all_due") is True:
            count = record_due(cert_id)
            if not count:
                raise InputError("No interest payment is due")
            db.log_event("Certificate", "interest", entity_name=cert["name"], description=f"{count} payments that were due")
            return jsonify({"ok": True, "recorded": count})
        now = now_of(cert)
        due = next((p for p in now["payments"] if p["due_on"] == data["due_on"]), None) if data.get("due_on") else now["next_payment"]
        if due is None or due["paid"]:
            raise InputError("That payment is already recorded")
        day = parse_day(data.get("day"), _today().isoformat())
        if day > _today().isoformat():
            raise InputError("That day hasn't come yet")
        amount, note = parse_amount(data.get("amount", due["amount"])), parse_text(data.get("note"), 200, "note")
        account = _add_to_account(db, cert, data["account_id"], amount, "interest") if data.get("account_id") else None
        old = _free(db)
        _record(db, cert, due["due_on"], amount, day, account_id=account, note=note)
        db.log_disc_event("Donation", old, _free(db), f"The share of the interest from {cert['name']}")
        return jsonify({"ok": True})

    @app.route("/api/certificates/payouts/<int:payout_id>", methods=["DELETE"])
    @json_errors
    @all_or_nothing(db)
    def api_certificate_payout_undo(payout_id):
        row = db._execute("SELECT * FROM certificate_payouts WHERE id = ?", (payout_id,), fetch="one")
        if row is None or row["kind"] != "interest":
            raise InputError("This payment no longer exists")
        if row["message_id"]:
            raise InputError("The bank's message recorded this. Undo it on the Bank SMS page.")
        cert, old = find(row["certificate_id"]), _free(db)
        account = db.get_account(row["account_id"]) if row["account_id"] else None
        # Since then the bank said what the balance is: it stays at that.
        take_back(db, dict(row), moves=not (account and ctx.helpers.bank_figure_since(account, row["created_at"])))
        hold(db, dict(row))
        db.log_disc_event(account["name"] if account else "Donation", old, _free(db),
                          f"−{cert['currency']} {row['amount']:,.2f} interest undone: {cert['name']}")
        db.log_event("Certificate", "interest_undone", entity_name=cert["name"], amount=row["amount"])
        return jsonify({"ok": True})

    @app.route("/api/certificates/<int:cert_id>/end", methods=["POST"])
    @json_errors
    @all_or_nothing(db)
    def api_certificate_end(cert_id):
        """How it ended: {"how": "withdraw" | "invest" | "renew_all" | "renew_principal", "amount": what came
        back or was put in again, "account_id": raise that balance, "rate"/"rates"/"term_months": the
        new certificate's}. "invest": it joins the savings of the Life page. An early end is a withdraw
        or invest before the maturity date."""
        cert, data = find(cert_id), json_body()
        if cert["status"] != "active":
            raise InputError("This certificate has already ended")
        how = _choice(data, "how", ("withdraw", "invest", "renew_all", "renew_principal"), None, "Choose what happened to the money")
        now, today, renews = now_of(cert), _today().isoformat(), how.startswith("renew")
        if renews and not now["matured"]:
            raise InputError(f"It ends on {now['maturity']}")
        day = parse_day(data.get("day"), min(today, now["maturity"]) if now["matured"] else today)
        if day > today:
            raise InputError("That day hasn't come yet")
        usual = cert["principal"] + (now["interest_left"] if how == "renew_all" else 0)
        amount = parse_amount(data.get("amount", round(usual, 2)))
        new_id = None
        if not renews:
            if how == "invest":
                rate = 1.0 if cert["currency"] == db.main_currency() else (published(cert["currency"], db.main_currency()) or {}).get("rate")
                if not rate:
                    raise InputError(f"There is no exchange rate for {cert['currency']} yet. Change your savings yourself.")
                before = db.get_latest_savings_balance()
                db.update_savings_balance(round(before + amount * rate, 2))
                db.log_event("Savings", "updated", amount=round(before + amount * rate, 2),
                             description=f"{CUR} {before:,.2f} → {CUR} {before + amount * rate:,.2f} ({cert['name']})")
            account = _add_to_account(db, cert, data["account_id"], amount, "back from a certificate") if how == "withdraw" and data.get("account_id") else None
            db._execute("INSERT INTO certificate_payouts (certificate_id, kind, paid_on, amount, account_id) VALUES (?, 'principal', ?, ?, ?)",
                        (cert_id, day, amount, account))
        else:
            if how == "renew_all":      # what was still to come went into the new one
                for p in now["payments"]:
                    if not p["paid"]:
                        _record(db, {**cert, "donate": 0}, p["due_on"], p["amount"], p["due_on"], note="Renewed with it")
            keep = {k: cert[k] for k in ("name", "bank", "account_id", "currency", "payout", "at_maturity", "note", "term_months", "rates", "auto_add", "donate")}
            sent = {k: data[k] for k in ("rate", "rates", "term_months", "payout", "number") if k in data}
            if "term_months" in sent and "rate" not in sent and "rates" not in sent and len(cert["rates"]) > 1:
                raise InputError("Enter the interest rate")
            new_id = _insert(db, _fields(db, {**sent, "principal": amount, "started_on": now["maturity"]}, keep), cert_id)
        db._execute("UPDATE certificates SET status = ?, ended_on = ? WHERE id = ?",
                    ("renewed" if renews else "ended", day, cert_id))
        db.log_event("Certificate", "renewed" if renews else "ended", entity_name=cert["name"], amount=amount)
        add_interest()
        return jsonify({"ok": True, "id": new_id})
