"""Bank certificates (CDs): what is in them, what they pay and when, and how they end.

The person says everything: bank, amount, currency, rate (one, or one for each year when it
falls), how often the interest is paid, into which account, for how long, and what happens
at the end. The app works out the dates and the interest expected (simple interest, equal
parts), and the person confirms what really came.

A certificate's money is not in Free to spend. A payment or the money that comes back moves
an account's balance only when the person asks for it: the bank's own message often did
already.

Money kept: certificates and certificate_payouts. schedule() is the one place that works
out dates and interest.
"""
from __future__ import annotations

import calendar
import json
from datetime import date

import db_manager        # its clock, the one the tests move
from features.currency import CURRENCIES, published
from features.spending import (InputError, all_or_nothing, bank_or_error, json_body, json_errors, parse_amount, parse_day,
                               parse_text)

PAYOUTS = {"monthly": (1, "Every month"), "quarterly": (3, "Every 3 months"), "semiannual": (6, "Every 6 months"),
           "annual": (12, "Every year"), "maturity": (0, "All at the end")}
AT_MATURITY = {"withdraw": "The money goes back to the account", "renew_all": "Renews with its interest",
               "renew_principal": "Renews without its interest", "ask": "Not decided yet"}
KINDS = ("interest", "principal")
MAX_TERM = 240          # months
MAX_RATE = 100
SOON_DAYS = 14          # a certificate that ends this soon is worth a reminder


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
    conn.commit()


def _today() -> date:
    return db_manager.date.today()


def add_months(day: date, months: int) -> date:
    """The same day *months* later, or that month's last day when it is shorter."""
    year, month = divmod(day.year * 12 + day.month - 1 + months, 12)
    return date(year, month + 1, min(day.day, calendar.monthrange(year, month + 1)[1]))


# ── the figures ─────────────────────────────────────────────────────────────

def schedule(cert: dict, paid: list[dict], today: date) -> dict:
    """Every payment of a certificate with its amount, and where it stands *today*.
    The parts always add up to the interest over the whole term."""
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
    payments, before = [], 0.0
    for end in [*range(step, term, step), term]:
        so_far, due = interest_to(end), add_months(start, end).isoformat()
        payments.append({"due_on": due, "amount": round(so_far - before, 2), "paid": due in got,
                         "received": got[due]["amount"] if due in got else None, "payout_id": got[due]["id"] if due in got else None})
        before = so_far
    received = round(sum(p["amount"] for p in paid if p["kind"] == "interest"), 2)
    waiting = [p for p in payments if not p["paid"]]
    year = max(0, ((today.year - start.year) * 12 + today.month - start.month - (today.day < start.day)) // 12)
    return {"maturity": maturity.isoformat(), "days_left": max((maturity - today).days, 0),
            "matured": cert["status"] == "active" and today >= maturity, "rate_now": rates[min(year, len(rates) - 1)],
            "payments": payments, "total_interest": before, "interest_received": received,
            "interest_left": round(sum(p["amount"] for p in waiting), 2),
            "next_payment": waiting[0] if waiting and cert["status"] == "active" else None,
            "overdue": sum(1 for p in waiting if p["due_on"] <= today.isoformat()) if cert["status"] == "active" else 0}


def _cert(row) -> dict:
    cert = dict(row)
    cert["rates"] = json.loads(cert["rates"])
    return cert


def _payouts(db, cert_id: int) -> list[dict]:
    return [dict(r) for r in db._execute("SELECT * FROM certificate_payouts WHERE certificate_id = ? ORDER BY paid_on, id",
                                         (cert_id,), fetch="all")]


def view(db, row, names: dict | None = None) -> dict:
    cert, main = _cert(row), db.main_currency()
    names = names if names is not None else {a["id"]: a["name"] for a in db.get_all_accounts()}
    paid = _payouts(db, cert["id"])
    rate = 1.0 if cert["currency"] == main else (published(cert["currency"], main) or {}).get("rate")
    return {**cert, **schedule(cert, paid, _today()), "payouts": paid, "account_name": names.get(cert["account_id"], ""),
            "payout_label": PAYOUTS[cert["payout"]][1], "at_maturity_label": AT_MATURITY[cert["at_maturity"]],
            "in_main": None if rate is None else round(cert["principal"] * rate, 2),
            "interest_in_main": None if rate is None else rate}


def listing(db, active_only: bool = False) -> list[dict]:
    names = {a["id"]: a["name"] for a in db.get_all_accounts()}
    rows = db._execute("SELECT * FROM certificates" + (" WHERE status = 'active'" if active_only else ""), fetch="all")
    out = [view(db, r, names) for r in rows]
    for c in out:
        rate = c.pop("interest_in_main")
        c["left_in_main"] = None if rate is None else round(c["interest_left"] * rate, 2)
        c["received_in_main"] = None if rate is None else round(c["interest_received"] * rate, 2)
    return sorted(out, key=lambda c: (c["status"] != "active", c["maturity"], c["id"]))


def totals(certs: list[dict]) -> dict:
    """In the main currency. *without_rate*: how many are left out for want of a rate."""
    live = [c for c in certs if c["status"] == "active"]
    return {"count": len(live), "principal": round(sum(c["in_main"] or 0 for c in live), 2),
            "interest_left": round(sum(c["left_in_main"] or 0 for c in live), 2),
            "interest_received": round(sum(c["received_in_main"] or 0 for c in certs), 2),
            "without_rate": sum(1 for c in live if c["in_main"] is None)}


def money_in(db) -> float:
    """What the running certificates hold, in the main currency."""
    return totals(listing(db, active_only=True))["principal"]


def coming_up(db) -> list[dict]:
    """What to remind about: {id, name, kind: matures|matured|payment, day, amount, currency}."""
    out, today = [], _today()
    for c in listing(db, active_only=True):
        say = {"id": c["id"], "name": c["name"], "currency": c["currency"]}
        if c["matured"] or c["days_left"] <= SOON_DAYS:
            out.append({**say, "kind": "matured" if c["matured"] else "matures", "day": c["maturity"], "amount": c["principal"]})
        due = c["next_payment"]
        if due and due["due_on"] <= today.isoformat() and not c["matured"]:
            out.append({**say, "kind": "payment", "day": due["due_on"], "amount": due["amount"]})
    return out


# ── checking what is typed ──────────────────────────────────────────────────

def _choice(data: dict, key: str, among, kept, what: str):
    value = data.get(key, kept)
    if not isinstance(value, str) or value not in among:
        raise InputError(what)
    return value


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
    return {
        "name": name, "bank": bank, "number": parse_text(data.get("number", old.get("number", "")), 40, "number"),
        "account_id": account_id or None, "currency": code,
        "principal": parse_amount(data.get("principal", old.get("principal"))),
        "rates": _rates(data, old.get("rates"), term),
        "payout": _choice(data, "payout", PAYOUTS, old.get("payout"), "Choose how often the interest is paid"),
        "term_months": term, "started_on": parse_day(data.get("started_on", old.get("started_on"))),
        "at_maturity": _choice(data, "at_maturity", AT_MATURITY, old.get("at_maturity", "ask"), "Choose what happens at the end"),
        "note": parse_text(data.get("note", old.get("note", "")), 500, "note"),
    }


def _insert(db, fields: dict, renewed_from: int | None = None) -> int:
    row = {**fields, "rates": json.dumps(fields["rates"]), "renewed_from": renewed_from}
    return db._execute(f"INSERT INTO certificates ({', '.join(row)}) VALUES ({', '.join('?' * len(row))})", tuple(row.values()))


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
            certs = listing(db)
            return jsonify({
                "ok": True, "certificates": certs, "totals": totals(certs), "today": _today().isoformat(),
                "main": db.main_currency(), "riba_view": loans.riba_view(), "about": about if loans.riba_view() else None,
                "accounts": [{"id": a["id"], "name": a["name"], "currency": a["currency"], "sms": bool(a["sms_digits"])}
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
            record_due(cert_id)
        return jsonify({"ok": True, "id": cert_id})

    @app.route("/api/certificates/<int:cert_id>", methods=["PUT"])
    @json_errors
    @all_or_nothing(db)
    def api_certificate_update(cert_id):
        old = find(cert_id)
        fields = _fields(db, json_body(), old)
        row = {**fields, "rates": json.dumps(fields["rates"])}
        db._execute(f"UPDATE certificates SET {', '.join(k + ' = ?' for k in row)} WHERE id = ?", (*row.values(), cert_id))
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

    def record_due(cert_id: int) -> int:
        """Every payment whose day has come is recorded as it was expected. No balance moves:
        this money already went through the account."""
        cert, today = find(cert_id), _today().isoformat()
        due = [p for p in schedule(cert, _payouts(db, cert_id), _today())["payments"] if not p["paid"] and p["due_on"] <= today]
        for p in due:
            db._execute("INSERT INTO certificate_payouts (certificate_id, kind, due_on, paid_on, amount) VALUES (?, 'interest', ?, ?, ?)",
                        (cert_id, p["due_on"], p["due_on"], p["amount"]))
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
        now = schedule(cert, _payouts(db, cert_id), _today())
        due = next((p for p in now["payments"] if p["due_on"] == data["due_on"]), None) if data.get("due_on") else now["next_payment"]
        if due is None or due["paid"]:
            raise InputError("That payment is already recorded")
        day = parse_day(data.get("day"), _today().isoformat())
        if day > _today().isoformat():
            raise InputError("That day hasn't come yet")
        amount = parse_amount(data.get("amount", due["amount"]))
        account = _add_to_account(db, cert, data["account_id"], amount, "interest") if data.get("account_id") else None
        db._execute("INSERT INTO certificate_payouts (certificate_id, kind, due_on, paid_on, amount, account_id, note)"
                    " VALUES (?, 'interest', ?, ?, ?, ?, ?)",
                    (cert_id, due["due_on"], day, amount, account, parse_text(data.get("note"), 200, "note")))
        db.log_event("Certificate", "interest", entity_name=cert["name"], amount=amount)
        return jsonify({"ok": True})

    @app.route("/api/certificates/payouts/<int:payout_id>", methods=["DELETE"])
    @json_errors
    @all_or_nothing(db)
    def api_certificate_payout_undo(payout_id):
        row = db._execute("SELECT * FROM certificate_payouts WHERE id = ?", (payout_id,), fetch="one")
        if row is None or row["kind"] != "interest":
            raise InputError("This payment no longer exists")
        cert = find(row["certificate_id"])
        if row["account_id"]:
            _add_to_account(db, cert, row["account_id"], -row["amount"], "interest undone")
        db._execute("DELETE FROM certificate_payouts WHERE id = ?", (payout_id,))
        db.log_event("Certificate", "interest_undone", entity_name=cert["name"], amount=row["amount"])
        return jsonify({"ok": True})

    @app.route("/api/certificates/<int:cert_id>/end", methods=["POST"])
    @json_errors
    @all_or_nothing(db)
    def api_certificate_end(cert_id):
        """How it ended: {"how": "withdraw" | "renew_all" | "renew_principal", "amount": what came
        back or was put in again, "account_id": raise that balance, "rate"/"rates"/"term_months": the
        new certificate's}. An early end is a withdraw before the maturity date."""
        cert, data = find(cert_id), json_body()
        if cert["status"] != "active":
            raise InputError("This certificate has already ended")
        how = _choice(data, "how", ("withdraw", "renew_all", "renew_principal"), None, "Choose what happened to the money")
        now, today = schedule(cert, _payouts(db, cert_id), _today()), _today().isoformat()
        if how != "withdraw" and not now["matured"]:
            raise InputError(f"It ends on {now['maturity']}")
        day = parse_day(data.get("day"), min(today, now["maturity"]) if now["matured"] else today)
        if day > today:
            raise InputError("That day hasn't come yet")
        usual = cert["principal"] + (now["interest_left"] if how == "renew_all" else 0)
        amount = parse_amount(data.get("amount", round(usual, 2)))
        new_id = None
        if how == "withdraw":
            account = _add_to_account(db, cert, data["account_id"], amount, "back from a certificate") if data.get("account_id") else None
            db._execute("INSERT INTO certificate_payouts (certificate_id, kind, paid_on, amount, account_id) VALUES (?, 'principal', ?, ?, ?)",
                        (cert_id, day, amount, account))
        else:
            keep = {k: cert[k] for k in ("name", "bank", "account_id", "currency", "payout", "at_maturity", "note", "term_months", "rates")}
            sent = {k: data[k] for k in ("rate", "rates", "term_months", "payout", "number") if k in data}
            if "term_months" in sent and "rate" not in sent and "rates" not in sent and len(cert["rates"]) > 1:
                raise InputError("Enter the interest rate")
            new_id = _insert(db, _fields(db, {**sent, "principal": amount, "started_on": now["maturity"]}, keep), cert_id)
        db._execute("UPDATE certificates SET status = ?, ended_on = ? WHERE id = ?",
                    ("ended" if how == "withdraw" else "renewed", day, cert_id))
        db.log_event("Certificate", "ended" if how == "withdraw" else "renewed", entity_name=cert["name"], amount=amount)
        return jsonify({"ok": True, "id": new_id})
