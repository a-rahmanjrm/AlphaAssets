"""Loans & financing: what each debt costs, what is due, and how to be free of it.

Money rules
  * A loan row stores the contract. Payments are stored as events, and where the debt
    stands is always worked out from them (loan_math.replay), so undo is exact.
  * DISC subtracts only this budget month's unpaid payment: month_items() is the one
    source, used by db_manager.get_discretionary_balance() and get_disc_breakdown().
  * A credit card's statement and an overdrawn bank balance are already in DISC. Those
    two kinds are information only; if the user turns counting on, only the month's
    interest is added, never the debt itself.
"""
import math
import re
import threading
from datetime import datetime
from difflib import SequenceMatcher

from flask import jsonify, render_template, request

import db_manager
from features import bank_marks
from features import loan_math as lm
from features import loan_texts
from features.loan_math import D, ZERO, cents
from money_words import CUR

NAV = ("loans", "/loans", "Loans",
       '<path d="M3 7h13a4 4 0 0 1 0 8H8"/><polyline points="11 12 8 15 11 18"/>'
       '<path d="M21 21H3"/><circle cx="7" cy="4" r="1"/>')

# kind -> (label, methods it may use, first one is the default)
KINDS = {
    "bank":      ("Bank loan", ("reducing", "flat", "free")),
    "consumer":  ("Consumer finance", ("flat", "reducing", "free")),
    "card":      ("Credit card balance", ("revolving",)),
    "overdraft": ("Overdraft", ("revolving",)),
    "murabaha":  ("Murabaha / Islamic financing", ("sale",)),
    "qard":      ("Interest-free loan (قرض حسن)", ("free",)),
    "other":     ("Other debt", ("reducing", "flat", "revolving", "free")),
}
ALREADY_IN_DISC = ("card", "overdraft")
MAX_MONEY = 1e9
SPENDING_CATEGORY = "Fees & Obligations"   # a name from categories.py

_lock = threading.RLock()   # a double tap must not record a payment twice


# ── schema ───────────────────────────────────────────────────────────────────

def migrate(conn) -> None:
    conn.executescript("""
        CREATE TABLE IF NOT EXISTS loans (
            id              INTEGER PRIMARY KEY AUTOINCREMENT,
            name            TEXT    NOT NULL,
            kind            TEXT    NOT NULL,
            lender          TEXT    NOT NULL DEFAULT '',
            method          TEXT    NOT NULL,
            principal       REAL    NOT NULL,             -- borrowed, or the cash price of a sale
            annual_rate     REAL    NOT NULL DEFAULT 0,   -- percent, 0 for a sale or free loan
            months          INTEGER NOT NULL DEFAULT 0,   -- 0 = open-ended (card, overdraft)
            payment         REAL    NOT NULL,
            total           REAL    NOT NULL DEFAULT 0,   -- agreed total of a fixed plan
            upfront_fee     REAL    NOT NULL DEFAULT 0,
            monthly_fee     REAL    NOT NULL DEFAULT 0,
            late_interest   INTEGER NOT NULL DEFAULT 0,
            start_date      TEXT    NOT NULL,
            due_day         INTEGER NOT NULL DEFAULT 1,
            account_id      INTEGER,                      -- bank the payment leaves from
            card_id         INTEGER,
            paid_months     INTEGER NOT NULL DEFAULT 0,   -- payments made before it was added
            opening_balance REAL    NOT NULL,             -- still owed when it was added
            opening_month   TEXT    NOT NULL,             -- YYYY-MM already dealt with by then
            in_disc         INTEGER NOT NULL DEFAULT 1,
            note            TEXT    NOT NULL DEFAULT '',
            created_at      TEXT    NOT NULL DEFAULT (DATETIME('now','localtime'))
        );
        CREATE TABLE IF NOT EXISTS loan_payments (
            id          INTEGER PRIMARY KEY AUTOINCREMENT,
            loan_id     INTEGER NOT NULL,
            kind        TEXT    NOT NULL,          -- due | extra | settle | balance
            period      TEXT    NOT NULL,          -- YYYY-MM the payment is for
            day         TEXT    NOT NULL,
            amount      REAL    NOT NULL,          -- settle: figure + fee; balance: the new figure
            fee         REAL    NOT NULL DEFAULT 0,
            account_id  INTEGER,
            took_bank   REAL    NOT NULL DEFAULT 0, -- taken from the bank balance, for undo
            saved       REAL,                       -- settle: what it saved, as shown then
            spent       REAL    NOT NULL DEFAULT 0, -- interest and fees sent to `spending`
            note        TEXT    NOT NULL DEFAULT '',
            created_at  TEXT    NOT NULL DEFAULT (DATETIME('now','localtime'))
        );
        CREATE INDEX IF NOT EXISTS idx_loan_payments_loan ON loan_payments(loan_id, id);
    """)


# ── reading ──────────────────────────────────────────────────────────────────

def _today():
    return db_manager.date.today()   # one clock with the rest of the app


def _money(value) -> float | None:
    return None if value is None else float(cents(value))


def _terms(loan: dict) -> dict:
    share = ZERO
    if loan["method"] in lm.FIXED and loan["total"] > 0:
        share = max(D(loan["total"]) - D(loan["principal"]), ZERO) / D(loan["total"])
    return {"method": loan["method"], "rate": lm.monthly_rate(loan["annual_rate"]),
            "fee": cents(loan["monthly_fee"]), "payment": cents(loan["payment"]), "share": share}


def is_riba(loan: dict) -> bool:
    """By the contract's own terms: interest on the debt, or interest for paying late.
    A sale at an agreed price is not labelled riba for its profit."""
    return (loan["method"] != "sale" and loan["annual_rate"] > 0) or bool(loan["late_interest"])


def riba_view() -> bool:
    """Whether the person looking sees bank interest as riba (users.riba_view, their own
    choice). Until they say, the app says what it always did. The figures never change."""
    from flask import g, has_app_context
    user = g.get("user") if has_app_context() else None
    return user is None or user["riba_view"] is None or bool(user["riba_view"])


def _yearly_cost(loan: dict) -> dict:
    """The real yearly cost, fees included, for comparing one offer with another."""
    if loan["method"] == "revolving":
        return {"apr": loan["annual_rate"], "ear": lm.compounded_yearly(loan["annual_rate"])}
    months, payment = loan["months"], cents(loan["payment"])
    if not months:
        return {"apr": None, "ear": None}
    if loan["method"] in lm.FIXED:
        last = D(loan["total"]) - payment * (months - 1)
    else:   # the last payment clears whatever the rounding left
        balance, rate = cents(loan["principal"]), lm.monthly_rate(loan["annual_rate"])
        for _ in range(months - 1):
            balance += lm.charge_for(balance, rate, 1, "reducing") - payment
            if balance <= 0:
                break
        last = balance + lm.charge_for(balance, rate, 1, "reducing")
        if last <= 0 or last > payment * 2:
            return {"apr": loan["annual_rate"], "ear": lm.compounded_yearly(loan["annual_rate"])}
    fee = cents(loan["monthly_fee"])
    return lm.yearly_cost(D(loan["principal"]) - D(loan["upfront_fee"]), payment + fee, months, last + fee)


def _events(rows: list[dict]) -> list[dict]:
    return [{"id": r["id"], "kind": r["kind"], "month": lm.month_index(r["period"]),
             "amount": cents(r["amount"]), "fee": cents(r["fee"])} for r in rows]


def _load(loan: dict, payments: list[dict], month: int) -> dict:
    """A debt ready for loan_math: terms, where it stands, and this month's payment."""
    terms = _terms(loan)
    opening = {"balance": cents(loan["opening_balance"]), "month": lm.month_index(loan["opening_month"])}
    state = lm.replay(terms, opening, _events(payments))
    return {"id": loan["id"], "loan": loan, "payments": payments, "terms": terms, "opening": opening,
            "state": state, "due": lm.due_now(terms, opening, state, month), "riba": is_riba(loan)}


def _debts(db, month: int | None = None) -> list[dict]:
    if month is None:
        month = lm.month_index(db.get_budget_period())
    payments: dict[int, list[dict]] = {}
    for row in db._execute("SELECT * FROM loan_payments ORDER BY id", fetch="all"):
        payments.setdefault(row["loan_id"], []).append(dict(row))
    loans = db._execute("SELECT * FROM loans ORDER BY id", fetch="all")
    return [_load(dict(row), payments.get(row["id"], []), month) for row in loans]


def _debt(db, loan_id: int) -> dict | None:
    return next((d for d in _debts(db) if d["id"] == loan_id), None)


def _counted(debt: dict) -> float:
    """What DISC subtracts for this debt this month."""
    loan, due = debt["loan"], debt["due"]
    if not loan["in_disc"] or due["left"] <= 0:
        return 0.0
    if loan["kind"] in ALREADY_IN_DISC:
        return float(cents(min(due["interest"], due["left"])))
    return float(cents(due["left"]))


def month_items(db) -> list[dict]:
    """Each loan's unpaid payment for the current budget month, as DISC counts it."""
    items = [{"id": d["id"], "name": d["loan"]["name"], "amount": _counted(d)} for d in _debts(db)]
    return [i for i in items if i["amount"] > 0]


def month_due(db) -> float:
    """This budget month's unpaid loan payments. Already counted in DISC."""
    return round(sum(i["amount"] for i in month_items(db)), 2)


def month_items_after(db) -> list[dict]:
    """The payments of the budget month after this one, supposing this one gets paid."""
    month = lm.month_index(db.get_budget_period())
    items = []
    for debt in _debts(db, month):
        if not debt["loan"]["in_disc"]:
            continue
        rows = lm.project(debt, month)["rows"]
        row = next((r for r in rows if r["period"] == lm.month_name(month + 1)), None)
        if row is None:
            continue
        amount = row["interest"] + row["fees"] if debt["loan"]["kind"] in ALREADY_IN_DISC else row["payment"]
        if amount > 0:
            items.append({"id": debt["id"], "name": debt["loan"]["name"], "amount": _money(amount)})
    return items


def _missed(debt: dict, month: int) -> list[str]:
    """Earlier months (YYYY-MM) of an open debt with no payment recorded."""
    state = debt["state"]
    return [lm.month_name(m) for m in range(debt["opening"]["month"] + 1, month)
            if m not in state["paid_in"] and m > state["through"]] if state["balance"] > 0 else []


def attention(db) -> list[dict]:
    """What the alerts need about each open debt, without projecting its whole life."""
    month = lm.month_index(db.get_budget_period())
    return [{"id": d["id"], "name": d["loan"]["name"], "left": _money(d["due"]["left"]),
             "due_date": _due_date(d["loan"]["due_day"], month), "missed": _missed(d, month),
             "already_in_disc": d["loan"]["kind"] in ALREADY_IN_DISC,
             "payment": round(d["loan"]["payment"], 2),
             "month_interest": _money(lm.charge_for(d["state"]["balance"], d["terms"]["rate"], 1, d["loan"]["method"]))
             if d["loan"]["method"] in lm.ACCRUING else 0.0,
             "payment_below_interest": lm.never_ends(d["terms"], d["state"]["balance"])}
            for d in _debts(db, month) if d["state"]["balance"] > 0]


def _view(debt: dict, month: int) -> dict:
    """One debt as the page and other modules read it."""
    loan, state, due, terms = debt["loan"], debt["state"], debt["due"], debt["terms"]
    owed, active = state["balance"], state["balance"] > 0
    ahead = lm.project(debt, month) if active else None
    cost = _yearly_cost(loan)
    stuck = active and lm.never_ends(terms, owed)
    start = D(loan["total"] if loan["method"] in lm.FIXED else loan["principal"])
    start = max(start, cents(loan["opening_balance"]))
    month_interest = lm.charge_for(owed, terms["rate"], 1, loan["method"]) if loan["method"] in lm.ACCRUING else ZERO
    missed = _missed(debt, month)
    gap_total = cents(loan["payment"]) * loan["months"] - D(loan["principal"])
    return {
        "id": loan["id"], "name": loan["name"], "kind": loan["kind"], "kind_label": KINDS[loan["kind"]][0],
        "lender": loan["lender"], "bank_icon": loan["bank_icon"], "method": loan["method"], "note": loan["note"],
        "principal": loan["principal"], "annual_rate": loan["annual_rate"], "months": loan["months"],
        "payment": loan["payment"], "monthly_fee": loan["monthly_fee"], "upfront_fee": loan["upfront_fee"],
        "late_interest": bool(loan["late_interest"]), "start_date": loan["start_date"],
        "due_day": loan["due_day"], "account_id": loan["account_id"], "card_id": loan["card_id"],
        "paid_months": loan["paid_months"], "opening_balance": loan["opening_balance"],
        "in_disc": bool(loan["in_disc"]), "fixed": loan["method"] in lm.FIXED,
        "interest": debt["riba"], "riba": debt["riba"] and riba_view(), "status": "active" if active else "settled",
        "owed": _money(owed),
        "interest_left": _money(ahead["interest"]) if ahead else 0.0,
        "fees_left": _money(ahead["fees"]) if ahead else 0.0,
        "interest_paid": _money(state["interest_paid"]), "fees_paid": _money(state["fees_paid"]),
        "month_interest": _money(month_interest),
        "due": _money(due["left"]), "counted": _counted(debt), "payoff": _money(due["payoff"]),
        "paid_this_month": due["started"] and due["left"] <= 0 or month in state["paid_in"],
        "due_date": _due_date(loan["due_day"], month), "missed": missed,
        "months_left": ahead["months"] if ahead else 0, "ends": ahead["ends"] if ahead else None,
        "never_ends": bool(active and ahead["months"] is None), "payment_below_interest": stuck,
        "apr": cost["apr"], "ear": cost["ear"],
        "progress": round(float(max(ZERO, min(1 - owed / start, D(1)))) * 100, 1) if start > 0 else 100.0,
        # An extra over what was borrowed with no rate typed: ask, don't guess.
        "unexplained_extra": _money(gap_total) if loan["method"] == "free" and gap_total > loan["months"] * D("0.01")
        else 0.0,
        "last_payment": _payment_view(debt, debt["payments"][-1]) if debt["payments"] else None,
    }


def _due_date(day: int, month: int) -> str:
    year, m = divmod(month, 12)
    last = db_manager.calendar.monthrange(year, m + 1)[1]
    return f"{year:04d}-{m + 1:02d}-{min(day, last):02d}"


def _payment_view(debt: dict, row: dict) -> dict:
    split = next(r for r in debt["state"]["rows"] if r["id"] == row["id"])
    return {"id": row["id"], "kind": row["kind"], "period": row["period"], "day": row["day"],
            "amount": row["amount"], "fee": row["fee"], "note": row["note"], "took_bank": row["took_bank"],
            "saved": row["saved"], "interest": _money(split["interest"]), "fees": _money(split["fees"]),
            "principal": _money(split["principal"]), "balance": _money(split["balance"])}


def summary(db) -> dict:
    """Totals for the dashboard, alerts and reports.
    riba_*: the interest of the loans that carry it, whatever the person calls it (riba_view).
    riba_total: interest already paid here plus what is still ahead at today's payments
    (never-ending debts can't be summed, see riba_never_ends). riba_paid: recorded here."""
    month = lm.month_index(db.get_budget_period())
    return _summary(_marked(db, [_view(d, month) for d in _debts(db, month)]))


def _marked(db, views: list[dict]) -> list[dict]:
    """*mark*: the bank whose icon each one shows. A loan from a person, or a shop's, isn't the bank's that it is paid from."""
    every = {a["id"]: a for a in db.get_all_accounts()} if views else {}
    by_name = {a["name"].casefold(): a for a in every.values()}
    told, main = bank_marks.senders(db) if views else {}, db.main_currency()
    for v in views:
        account = by_name.get(v["lender"].strip().casefold()) or every.get(v["card_id"])
        if account is None and v["kind"] in ("bank", "murabaha", "overdraft"):
            account = every.get(v["account_id"])
        v["mark"] = (bank_marks.of_entry(v["bank_icon"], v["lender"], v["name"], main, account, told)
                     if v["bank_icon"] or v["kind"] != "qard" else "")
    return views


def _summary(views: list[dict]) -> dict:
    active = [v for v in views if v["status"] == "active"]
    riba = [v for v in views if v["interest"] and v["method"] != "sale"]
    paid = round(sum(v["interest_paid"] for v in riba), 2)
    ahead = round(sum(v["interest_left"] or 0 for v in riba if v["status"] == "active"), 2)
    ending = sorted((v for v in active if v["ends"]), key=lambda v: (v["ends"], v["id"]))
    return {
        "total_owed": round(sum(v["owed"] for v in active), 2),
        "monthly_due": round(sum(v["counted"] for v in active), 2),
        "monthly_payments": round(sum(v["payment"] + v["monthly_fee"] for v in active), 2),
        "riba_total": round(paid + ahead, 2), "riba_paid": paid, "riba_ahead": ahead,
        "riba_never_ends": any(v["never_ends"] and v["interest"] for v in active),
        "riba_owed": round(sum(v["owed"] for v in active if v["interest"]), 2),
        "riba_view": riba_view(),
        "next_payoff": {"id": ending[0]["id"], "name": ending[0]["name"], "date": ending[0]["ends"],
                        "months": ending[0]["months_left"]} if ending else None,
        "loans": views,
    }


# ── the way out ──────────────────────────────────────────────────────────────

def _setting(db, key: str, default: str) -> str:
    return db.get_setting(key, default) or default


def _plan(db, extra: float, strategy: str, riba_first: bool) -> dict:
    riba_first = riba_first and riba_view()
    month = lm.month_index(db.get_budget_period())
    debts = [d for d in _debts(db, month) if d["state"]["balance"] > 0]
    for d in debts:
        d["cost"] = _yearly_cost(d["loan"])["ear"]
    now = lm.plan(debts, month, roll=False)
    new = lm.plan(debts, month, cents(extra), strategy, riba_first)
    names = {d["id"]: d["loan"]["name"] for d in debts}
    accruing = any(d["terms"]["method"] in lm.ACCRUING and d["terms"]["rate"] > 0 for d in debts)
    both = now["months"] is not None and new["months"] is not None
    return {
        "extra": round(extra, 2), "strategy": strategy, "riba_first": riba_first,
        "order": [{**o, "name": names[o["id"]]} for o in new["order"]],
        "months": new["months"], "ends": new["ends"], "interest": _money(new["interest"]),
        "base_months": now["months"], "base_ends": now["ends"], "base_interest": _money(now["interest"]),
        "months_saved": max(now["months"] - new["months"], 0) if both else None,
        "interest_saved": max(_money(now["interest"] + now["fees"] - new["interest"] - new["fees"]), 0.0)
        if both else None,
        "can_save": accruing, "next_step": _next_step(debts, new, extra, month),
        "milestones": _milestones(_debts(db, month)),
    }


def _next_step(debts: list[dict], plan: dict, extra: float, month: int) -> dict | None:
    """One thing to do now, the most urgent first. {loan_id, action, text}"""
    if not debts:
        return None

    def egp(v):
        return f"{CUR} {cents(v):,.2f}"
    for d in debts:
        if lm.never_ends(d["terms"], d["state"]["balance"]):
            interest = lm.charge_for(d["state"]["balance"], d["terms"]["rate"], 1, d["terms"]["method"])
            return {"loan_id": d["id"], "action": "raise",
                    "text": f"{d['loan']['name']}: pay more than {egp(interest)} a month. That is its interest "
                            f"alone, so at {egp(d['terms']['payment'])} this debt never ends."}
    unpaid = sorted((d for d in debts if d["due"]["left"] > 0), key=lambda d: d["loan"]["due_day"])
    if unpaid:
        d = unpaid[0]
        day = datetime.strptime(_due_date(d["loan"]["due_day"], month), "%Y-%m-%d")
        return {"loan_id": d["id"], "action": "pay",
                "text": f"Pay {d['loan']['name']} {egp(d['due']['left'])}, "
                        f"{'due since' if day.date().isoformat() < _today().isoformat() else 'by'} {day.day} {day:%b}."}
    by_id = {d["id"]: d for d in debts}
    target = by_id[plan["order"][0]["id"]]
    if extra > 0:
        return {"loan_id": target["id"], "action": "extra",
                "text": f"Put {egp(min(D(extra), target['state']['balance']))} extra on {target['loan']['name']} this month."}
    flat = next((d for d in debts if d["riba"] and d["terms"]["method"] == "flat"), None)
    if flat:
        return {"loan_id": flat["id"], "action": "ask",
                "text": f"Ask {flat['loan']['lender'] or 'the lender'} for the early settlement figure of "
                        f"{flat['loan']['name']}, in writing. Then compare it here."}
    return {"loan_id": target["id"], "action": "plan",
            "text": f"This month is paid. Choose an extra amount above for {target['loan']['name']}, even a small one."}


def _milestones(debts: list[dict]) -> list[dict]:
    if not debts:
        return []
    start = sum((max(D(d["loan"]["total"] if d["terms"]["method"] in lm.FIXED else d["loan"]["principal"]),
                     cents(d["loan"]["opening_balance"])) for d in debts), ZERO)
    left = sum((d["state"]["balance"] for d in debts), ZERO)
    cleared = float((start - left) / start * 100) if start > 0 else 100.0
    riba = [d for d in debts if d["riba"]]
    closed = [d for d in debts if d["state"]["balance"] <= 0]
    stones = [
        ("First payment recorded", any(r["kind"] in ("due", "extra", "settle") for d in debts for r in d["payments"])),
        ("A quarter paid off", cleared >= 25), ("Half paid off", cleared >= 50),
        ("One debt closed for good", bool(closed)), ("Three quarters paid off", cleared >= 75),
    ]
    if riba:
        stones.append(("Free of riba" if riba_view() else "No more interest", all(d["state"]["balance"] <= 0 for d in riba)))
    stones.append(("Debt free", left <= 0))
    return [{"name": name, "done": done} for name, done in stones]


# ── possible double entries ──────────────────────────────────────────────────

_WORDS = re.compile(r"[^\W_]{3,}", re.UNICODE)
_COMMON = {"loan", "the", "for", "and", "bank", "monthly", "month", "payment", "finance", "installment", "قرض", "قسط"}


def _similar(a: str, b: str) -> bool:
    a, b = a.casefold().strip(), b.casefold().strip()
    if not a or not b:
        return False
    if (set(_WORDS.findall(a)) - _COMMON) & (set(_WORDS.findall(b)) - _COMMON):
        return True
    return SequenceMatcher(None, a, b).ratio() >= 0.65


def find_duplicates(db, name: str, lender: str, payment: float, kind: str = "") -> list[dict]:
    """Other records that look like this same debt, so its money may count twice."""
    found = []

    def check(where, href, other, amount):
        close = amount > 0 and abs(amount - payment) <= max(payment * 0.1, 1)
        same = amount > 0 and abs(amount - payment) < 0.01
        loan_words = {w for w in _WORDS.findall(other.casefold())} & {"loan", "installment", "قرض", "قسط"}
        if close and (_similar(name, other) or _similar(lender, other)) or same and loan_words:
            found.append({"where": where, "href": href, "name": other, "amount": round(amount, 2)})

    for r in db._execute("SELECT product, monthly_amount FROM installments WHERE status = 'active'"
                         " AND remaining_months > 0", fetch="all"):
        check("Installments", "/installments", r["product"], float(r["monthly_amount"]))
    for r in db.get_all_budget_items():
        check("Budget", "/budget", r["description"] or r["category"], float(r["amount"]))
    for r in db.get_all_next_month_items():
        check("Next Month", "/next-month", r["description"] or r["category"], float(r["amount"]))
    if kind in ("qard", "other"):   # money owed to a person already counts in full from Debts
        for p in db.get_all_person_balances():
            if float(p["balance"]) < 0 and (_similar(name, p["full_name"]) or _similar(lender, p["full_name"])):
                found.append({"where": "Debts", "href": "/debts", "name": p["full_name"],
                              "amount": round(-float(p["balance"]), 2)})
    return found


# ── input ────────────────────────────────────────────────────────────────────

class Bad(ValueError):
    """A message for the user."""


def _number(data: dict, key: str, label: str, *, low: float = 0.0, high: float = MAX_MONEY,
            default=None, above_low: bool = False) -> float:
    raw = data.get(key)
    if raw in (None, ""):
        if default is not None:
            return default
        raise Bad(f"Enter {label}")
    try:
        value = float(raw)
    except (TypeError, ValueError):
        raise Bad(f"Enter a valid number for {label}") from None
    if isinstance(raw, bool) or not math.isfinite(value) or value < low or value > high or (above_low and value <= low):
        raise Bad(f"Enter a valid number for {label}")
    return value


def _amount(data, key, label, default=None) -> float:
    """Money above zero (or *default* when left empty), to the piaster."""
    value = _number(data, key, label, default=default, above_low=default is None)
    value = round(value, 2)
    if value <= 0 and default is None:
        raise Bad(f"Enter {label}")
    return value


def _whole(data, key, label, low, high, default=None) -> int:
    value = _number(data, key, label, low=low, high=high, default=default)
    if value != int(value):
        raise Bad(f"{label[0].upper()}{label[1:]} must be a whole number")
    return int(value)


def _text(data, key, limit, label) -> str:
    value = data.get(key) or ""
    if not isinstance(value, str):
        raise Bad(f"Enter a valid {label}")
    value = value.strip()
    if len(value) > limit:
        raise Bad(f"Keep the {label} under {limit} characters")
    return value


def _day(data, key, label, default: str) -> str:
    raw = data.get(key) or default
    try:
        value = db_manager.date.fromisoformat(raw)
    except (TypeError, ValueError):
        raise Bad(f"Enter a valid {label}") from None
    if not 1990 <= value.year <= 2100:
        raise Bad(f"Enter a valid {label}")
    return value.isoformat()


def _account(db, raw, kind: str) -> int | None:
    if raw in (None, "", 0):
        return None
    try:
        account = db.get_account(int(raw))
    except (TypeError, ValueError):
        account = None
    if not account or account["kind"] != kind:
        raise Bad("Choose one of your own accounts")
    return account["id"]


def _parse(db, data: dict, old: dict | None = None) -> dict:
    """The form as a loans row. Figures the user leaves empty are worked out from the rest."""
    kind = data.get("kind")
    if not isinstance(kind, str) or kind not in KINDS:
        raise Bad("Choose what kind of debt this is")
    methods = KINDS[kind][1]
    method = data.get("method") or methods[0]
    if method not in methods:
        raise Bad("That way of charging doesn't fit this kind of debt")
    name = _text(data, "name", 80, "name")
    if not name:
        raise Bad("Give it a name")
    icon = bank_marks.icon_in(data.get("bank_icon", (old or {}).get("bank_icon", "")))
    if icon is None:
        raise Bad("Choose a bank from the list")
    principal = _amount(data, "principal", "the cash price" if method == "sale" else "the amount borrowed")
    rate = _number(data, "annual_rate", "the yearly rate", high=300, default=0.0)
    if method in ("sale", "free") and rate > 0:
        raise Bad("A sale has an agreed profit, not a rate. Type the profit or the monthly payment."
                  if method == "sale" else "An interest-free loan has no rate. Choose how interest is charged instead.")
    if method in ("reducing", "flat") and rate == 0:
        raise Bad("Enter the yearly rate from your contract, or choose no interest")
    revolving = method == "revolving"
    months = _whole(data, "months", "the number of months", 0, lm.MAX_MONTHS, default=0)
    if revolving:
        months = 0
    payment = _amount(data, "payment", "the monthly payment", default=0.0)
    if not payment and (revolving or not months):
        raise Bad("Enter how much you pay each month" if revolving else "Enter the months, the monthly payment, or both")

    total = 0.0
    if method == "reducing":
        if not payment:
            payment = float(lm.level_payment(principal, rate, months))
    elif method in lm.FIXED:
        if method == "flat":
            if not months:
                raise Bad("Enter the number of months")
            extra = lm.flat_interest(principal, rate, months)
        elif method == "sale":
            extra = cents(_amount(data, "profit", "the agreed profit", default=0.0))
        else:
            extra = ZERO
        if payment and months:   # the contract's own payment decides the total
            if method == "free" and abs(D(payment) * months - D(principal)) <= D("0.01") * months:
                total = principal
            elif method == "sale" and extra and abs(D(payment) * months - D(principal) - extra) <= D("0.01") * months:
                total = float(D(principal) + extra)
            else:
                total = float(cents(D(payment) * months))
        else:
            total = float(D(principal) + extra)
            if payment:
                months = math.ceil(D(total) / D(payment))
                if months > lm.MAX_MONTHS:
                    raise Bad("At that payment it takes more than 50 years. Check the figures.")
            else:
                payment = float(cents(D(total) / months))
        if payment <= 0:
            raise Bad("Check the figures: the monthly payment comes to zero")
        if total < principal - 0.01 * max(months, 1):
            raise Bad("These payments add up to less than the amount borrowed. Check the figures.")
        if kind == "qard" and total > principal + 0.01 * months:
            raise Bad("An interest-free loan pays back exactly what was borrowed. Check the payment, "
                      "or choose another kind.")
    if payment > MAX_MONEY or total > MAX_MONEY:
        raise Bad("That is more than the app can hold. Check the figures.")

    today = _today()
    start = _day(data, "start_date", "start date", today.isoformat())
    paid_months = _whole(data, "paid_months", "the payments already made", 0, lm.MAX_MONTHS, default=0)
    if months and paid_months >= months and data.get("owed_now") in (None, ""):
        raise Bad("All of its payments are already made, so there is nothing left to track")
    owed_now = _amount(data, "owed_now", "what you still owe", default=0.0)
    row = {
        "name": name, "kind": kind, "lender": _text(data, "lender", 80, "lender"), "bank_icon": icon, "method": method,
        "principal": principal, "annual_rate": rate, "months": months, "payment": payment, "total": total,
        "upfront_fee": _amount(data, "upfront_fee", "the fee", default=0.0),
        "monthly_fee": _amount(data, "monthly_fee", "the monthly fee", default=0.0),
        "late_interest": int(bool(data.get("late_interest"))), "start_date": start,
        "due_day": _whole(data, "due_day", "the due day", 1, 31, default=int(start[8:])),
        "account_id": _account(db, data.get("account_id"), "bank"),
        "card_id": _account(db, data.get("card_id"), "card") if kind == "card" else None,
        "paid_months": paid_months,
        "in_disc": int(bool(data.get("in_disc", kind not in ALREADY_IN_DISC))),
        "note": _text(data, "note", 500, "note"),
    }
    if row["upfront_fee"] >= principal:
        raise Bad("The fee can't be as much as the loan itself")
    if owed_now and method in lm.FIXED and owed_now > total + 0.01:
        raise Bad(f"You can't owe more than the agreed total of {CUR} {total:,.2f}")
    row["opening_balance"] = owed_now or _balance_after(row, paid_months)
    if row["opening_balance"] <= 0:
        raise Bad("With those payments it is already paid off. Check the figures.")

    # The last month already dealt with. The first payment falls a month after the start.
    current = lm.month_index(db.get_budget_period())
    if "paid_this_month" not in data and old:
        row["opening_month"] = old["opening_month"]
    else:
        dealt = current if data.get("paid_this_month") else current - 1
        row["opening_month"] = lm.month_name(max(lm.month_index(start), dealt))
    return row


def _balance_after(row: dict, paid: int) -> float:
    if row["method"] in lm.FIXED:
        return float(max(D(row["total"]) - D(row["payment"]) * paid, ZERO))
    balance, rate = cents(row["principal"]), lm.monthly_rate(row["annual_rate"])
    for _ in range(paid):
        balance += lm.charge_for(balance, rate, 1, row["method"]) - D(row["payment"])
        if balance <= 0:
            return 0.0
    return float(balance)


# ── recording ────────────────────────────────────────────────────────────────

def _disc(db) -> float:
    return db.get_discretionary_balance()["discretionary"]


def _spending():
    """features.spending when that module is installed, else None."""
    try:
        from features import spending
        return spending if hasattr(spending, "record") else None
    except ImportError:
        return None


def _sync_spending(db, loan_id: int) -> None:
    """Interest and fees are money gone; the principal isn't spending. Sends each
    payment's cost once, and corrects it when a change moved the split."""
    spending, debt = _spending(), _debt(db, loan_id)
    if spending is None or debt is None:
        return
    loan = debt["loan"]
    # The card's or account's own charge for this interest is already spending.
    counts = loan["kind"] not in ALREADY_IN_DISC or loan["in_disc"]
    split = {r["id"]: r for r in debt["state"]["rows"]}
    for p in debt["payments"]:
        cost = _money(split[p["id"]]["interest"] + split[p["id"]]["fees"]) if counts else 0.0
        if round(p["spent"], 2) == cost:
            continue
        if p["spent"]:
            spending.remove(db, "loan", p["id"])
        if cost > 0:
            spending.record(db, day=p["day"], amount=cost, direction="out", category=SPENDING_CATEGORY,
                            merchant=loan["lender"] or loan["name"], note=f"{loan['name']}: " + ("profit and fees" if loan["method"] == "sale" else "interest and fees"),
                            source="loan", account_id=p["account_id"], ref_kind="loan", ref_id=p["id"], need="need")
        db._execute("UPDATE loan_payments SET spent = ? WHERE id = ?", (cost, p["id"]))


def _take_from_bank(db, data: dict, loan: dict, amount: float) -> tuple[int | None, float]:
    """(account, amount taken from its balance), only when the user asked for it."""
    account_id = _account(db, data["account_id"], "bank") if "account_id" in data else loan["account_id"]
    if not data.get("lower_bank"):
        return account_id, 0.0
    if loan["kind"] in ALREADY_IN_DISC:
        raise Bad("Record the bank side on the Credit card or Accounts page, so it isn't taken twice")
    account = db.get_account(account_id) if account_id else None
    if not account or account["is_archived"]:
        raise Bad("Choose the bank account this was paid from")
    if not db.in_main_currency(account):
        raise Bad(f"{account['name']} is in {account['currency']}. Choose an account in {CUR}, or change its balance yourself.")
    db.set_account_balance(account, round(db.get_account_balance(account) - amount, 2))
    return account_id, amount


def _log(db, action: str, loan: dict, old_disc: float, note: str, amount: float | None = None) -> None:
    db.log_disc_event("Loan", old_disc, _disc(db), f"{loan['name']}: {note}")
    db.log_event("Loan", action, entity_name=loan["name"], description=note, amount=amount)


def _add_event(db, loan_id: int, kind: str, period: str, day: str, amount: float, *, fee=0.0,
               account_id=None, took=0.0, saved=None, note="") -> int:
    return db._execute(
        "INSERT INTO loan_payments (loan_id, kind, period, day, amount, fee, account_id, took_bank, saved, note)"
        " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        (loan_id, kind, period, day, amount, fee, account_id, took, saved, note))


def record_payment(db, loan_id: int, data: dict) -> dict:
    """A month's payment ("due") or money on top of it ("extra")."""
    debt = _debt(db, loan_id)
    if debt is None:
        raise LookupError
    loan, state, due = debt["loan"], debt["state"], debt["due"]
    if state["balance"] <= 0:
        raise Bad("This debt is already closed")
    kind = data.get("kind", "due")
    if kind not in ("due", "extra"):
        raise Bad("Choose a monthly or an extra payment")
    day = _day(data, "day", "date", _today().isoformat())
    if day > _today().isoformat():
        raise Bad("The payment date can't be in the future")
    note = _text(data, "note", 500, "note")
    current = lm.month_index(db.get_budget_period())
    if kind == "extra":
        amount = _amount(data, "amount", "the extra amount")
        period, most = current, state["balance"]
    else:
        raw = data.get("period")
        if raw and (not isinstance(raw, str) or not re.fullmatch(r"\d{4}-(0[1-9]|1[0-2])", raw)):
            raise Bad("Choose a valid month")
        period = lm.month_index(raw) if raw else current
        if period > current or period <= debt["opening"]["month"]:
            raise Bad("No payment is due for that month")
        if period < current and period in state["paid_in"]:
            raise Bad("That month is already recorded")
        if period == current and due["left"] <= 0:
            raise Bad("This month is already paid. Record anything more as an extra payment.")
        left = due["left"] if period == current else D(loan["payment"]) + D(loan["monthly_fee"])
        most = due["payoff"]
        amount = _amount(data, "amount", "the payment", default=float(min(left, most)))
    if D(amount) > most:
        raise Bad(f"That is more than the {CUR} {most:,.2f} still owed. To close it, use Settle early.")
    old_disc = _disc(db)
    account_id, took = _take_from_bank(db, data, loan, amount)
    pid = _add_event(db, loan_id, kind, lm.month_name(period), day, amount,
                     account_id=account_id, took=took, note=note)
    _sync_spending(db, loan_id)
    words = "extra payment" if kind == "extra" else f"payment for {lm.month_name(period)}"
    _log(db, "extra_paid" if kind == "extra" else "paid", loan, old_disc, f"{words} {CUR} {amount:,.2f}", amount)
    return {"payment_id": pid}


def settle(db, loan_id: int, data: dict, dry: bool = False) -> dict:
    """Close a debt with the lender's own early-settlement figure and fee."""
    debt = _debt(db, loan_id)
    if debt is None:
        raise LookupError
    loan, state = debt["loan"], debt["state"]
    if state["balance"] <= 0:
        raise Bad("This debt is already closed")
    figure = _amount(data, "figure", "the figure the lender gave you")
    fee = _amount(data, "fee", "the settlement fee", default=0.0)
    if figure + fee > MAX_MONEY:
        raise Bad("That is more than the app can hold. Check the figures.")
    ahead = lm.project(debt, lm.month_index(db.get_budget_period()))
    saved = None if ahead["total"] is None else _money(ahead["total"] - D(figure) - D(fee))
    result = {"total": round(figure + fee, 2), "keep_paying": _money(ahead["total"]), "saved": saved}
    if dry:
        return result
    day = _day(data, "day", "date", _today().isoformat())
    if day > _today().isoformat():
        raise Bad("The payment date can't be in the future")
    note = _text(data, "note", 500, "note")
    old_disc = _disc(db)
    account_id, took = _take_from_bank(db, data, loan, result["total"])
    pid = _add_event(db, loan_id, "settle", db.get_budget_period(), day, result["total"], fee=fee,
                     account_id=account_id, took=took, saved=saved, note=note)
    _sync_spending(db, loan_id)
    _log(db, "settled", loan, old_disc, f"closed early with {CUR} {result['total']:,.2f}", result["total"])
    return {**result, "payment_id": pid}


def undo_payment(db, payment_id: int) -> dict:
    row = db._execute("SELECT * FROM loan_payments WHERE id = ?", (payment_id,), fetch="one")
    if row is None:
        raise LookupError
    last = db._execute("SELECT MAX(id) AS id FROM loan_payments WHERE loan_id = ?", (row["loan_id"],), fetch="one")
    if last["id"] != payment_id:
        raise Bad("Undo the newest entry first")
    loan = _debt(db, row["loan_id"])["loan"]
    old_disc = _disc(db)
    account = db.get_account(row["account_id"]) if row["account_id"] else None
    if row["took_bank"] and account:
        db.set_account_balance(account, round(db.get_account_balance(account) + row["took_bank"], 2))
    if row["spent"] and _spending():
        _spending().remove(db, "loan", payment_id)
    db._execute("DELETE FROM loan_payments WHERE id = ?", (payment_id,))
    _sync_spending(db, loan["id"])
    _log(db, "undone", loan, old_disc, f"undid {row['kind']} of {CUR} {row['amount']:,.2f}", row["amount"])
    return {"returned": row["took_bank"], "account": account["name"] if account and row["took_bank"] else ""}


# ── routes ───────────────────────────────────────────────────────────────────

def register(app, ctx) -> None:
    db = ctx.db

    def body() -> dict:
        data = request.get_json(silent=True)
        if not isinstance(data, dict):
            raise Bad("Nothing was sent")
        return data

    def answer(work):
        """Run *work* under the lock, all or nothing; its problems become a message for the user."""
        try:
            with _lock, db.transaction():
                return jsonify({"ok": True, **(work() or {})})
        except Bad as error:
            return jsonify({"ok": False, "error": str(error)}), 422
        except LookupError:
            return jsonify({"ok": False, "error": "This debt was not found"}), 404

    def need(loan_id: int) -> dict:
        debt = _debt(db, loan_id)
        if debt is None:
            raise LookupError
        return debt

    @app.route("/loans")
    def loans_page():
        return render_template("loans.html", kinds=KINDS, texts=loan_texts)

    @app.route("/api/loans")
    def api_loans():
        with db.transaction():   # one moment's figures
            return _api_loans()

    def _api_loans():
        info, told = summary(db), bank_marks.senders(db)
        for view in info["loans"]:
            view["duplicates"] = (find_duplicates(db, view["name"], view["lender"], view["payment"], view["kind"])
                                  if view["status"] == "active" and view["in_disc"] else [])
        return jsonify({
            "ok": True, "summary": info, "period": db.get_budget_period(), "today": _today().isoformat(),
            "free_to_spend": _disc(db), "plan": _saved_plan(),
            "banks": [{"id": b["id"], "name": b["name"], "balance": round(b["balance"], 2),
                       "sms": bool(b.get("sms_digits")), "mark": bank_marks.of_account(b, told)} for b in ctx.helpers.bank_summaries() if db.in_main_currency(b)],
            "cards": [{"id": c["id"], "name": c["name"], "owed": round(max(c["outstanding"], 0), 2), "mark": bank_marks.of_account(c, told)}
                      for c in ctx.helpers.card_summaries()],
        })

    def _saved_plan() -> dict:
        try:
            extra = min(max(float(_setting(db, "loans_extra", "0")), 0.0), MAX_MONEY)
        except ValueError:
            extra = 0.0
        strategy = _setting(db, "loans_strategy", "avalanche")
        return _plan(db, extra if math.isfinite(extra) else 0.0,
                     strategy if strategy in ("avalanche", "snowball") else "avalanche",
                     _setting(db, "loans_riba_first", "1") == "1")

    def _plan_args(source: dict) -> tuple:
        strategy = source.get("strategy") or "avalanche"
        if strategy not in ("avalanche", "snowball"):
            raise Bad("Choose which debt goes first")
        return (_amount(source, "extra", "the extra amount", default=0.0), strategy,
                str(source.get("riba_first", "1")).lower() in ("1", "true"))

    @app.route("/api/loans/plan")
    def api_loans_plan():
        return answer(lambda: {"plan": _plan(db, *_plan_args(request.args))})

    @app.route("/api/loans/plan", methods=["POST"])
    def api_loans_plan_save():
        def work():
            extra, strategy, riba_first = _plan_args(body())
            db.set_setting("loans_extra", str(extra))
            db.set_setting("loans_strategy", strategy)
            db.set_setting("loans_riba_first", "1" if riba_first else "0")
            return {"plan": _plan(db, extra, strategy, riba_first)}
        return answer(work)

    @app.route("/api/loans/preview", methods=["POST"])
    def api_loans_preview():
        """The form's live result: nothing is saved."""
        def work():
            data = body()
            row = {**_parse(db, {**data, "name": data.get("name") or "This debt"}), "id": 0}
            month = lm.month_index(db.get_budget_period())
            view = _view(_load(row, [], month), month)
            # The whole contract from day one, whatever was already paid.
            fresh = _load({**row, "opening_balance": row["total"] if view["fixed"] else row["principal"],
                           "opening_month": row["start_date"][:7]}, [], lm.month_index(row["start_date"]))
            whole = lm.project(fresh, lm.month_index(row["start_date"]))
            return {"loan": view, "duplicates": find_duplicates(db, data.get("name") or "", row["lender"],
                                                                row["payment"], row["kind"]),
                    "contract": {"interest": _money(whole["interest"]),
                                 "fees": None if whole["fees"] is None else _money(whole["fees"] + D(row["upfront_fee"])),
                                 "total": None if whole["total"] is None else _money(whole["total"] + D(row["upfront_fee"])),
                                 "months": whole["months"]}}
        return answer(work)

    def _columns(row: dict) -> tuple[list[str], tuple]:
        names = list(row)   # fixed keys from _parse, never user input
        return names, tuple(row[n] for n in names)

    @app.route("/api/loans", methods=["POST"])
    def api_loans_add():
        def work():
            row = _parse(db, body())
            old_disc = _disc(db)
            names, values = _columns(row)
            loan_id = db._execute(f"INSERT INTO loans ({', '.join(names)}) VALUES ({', '.join('?' * len(names))})",
                                  values)
            _log(db, "added", row, old_disc, f"added, {CUR} {row['opening_balance']:,.2f} owed", row["opening_balance"])
            return {"id": loan_id}
        return answer(work)

    @app.route("/api/loans/<int:loan_id>", methods=["PUT"])
    def api_loans_edit(loan_id):
        def work():
            old = need(loan_id)["loan"]
            row = _parse(db, body(), old)
            old_disc = _disc(db)
            names, values = _columns(row)
            db._execute(f"UPDATE loans SET {', '.join(n + ' = ?' for n in names)} WHERE id = ?", (*values, loan_id))
            _sync_spending(db, loan_id)
            _log(db, "updated", row, old_disc, "terms updated")
        return answer(work)

    @app.route("/api/loans/<int:loan_id>", methods=["DELETE"])
    def api_loans_delete(loan_id):
        """Remove the record. Bank balances stay as they are: that money really left."""
        def work():
            debt = need(loan_id)
            old_disc = _disc(db)
            spending = _spending()
            for p in debt["payments"]:
                if p["spent"] and spending:
                    spending.remove(db, "loan", p["id"])
            db._execute("DELETE FROM loan_payments WHERE loan_id = ?", (loan_id,))
            db._execute("DELETE FROM loans WHERE id = ?", (loan_id,))
            _log(db, "deleted", debt["loan"], old_disc, "deleted", _money(debt["state"]["balance"]))
        return answer(work)

    @app.route("/api/loans/<int:loan_id>")
    def api_loans_detail(loan_id):
        """One debt in full: schedule ahead, history, and what happens if nothing is paid."""
        def work():
            debt = need(loan_id)
            month = lm.month_index(db.get_budget_period())
            ahead = lm.project(debt, month)
            loan, owed = debt["loan"], debt["state"]["balance"]
            rows = [{k: (v if k == "period" else _money(v)) for k, v in r.items() if k != "spare"}
                    for r in ahead["rows"]]
            growth = []
            if loan["method"] in lm.ACCRUING and owed > 0 and loan["annual_rate"] > 0:
                growth = [{"years": y, "owed": _money(lm.grow(owed, loan["annual_rate"], y * 12))} for y in (1, 3, 5)]
            return {"loan": _marked(db, [_view(debt, month)])[0], "schedule": rows,
                    "history": [_payment_view(debt, p) for p in reversed(debt["payments"])], "growth": growth,
                    "per_day": _money(owed * D(loan["annual_rate"]) / 36500) if growth else 0.0}
        return answer(work)

    @app.route("/api/loans/<int:loan_id>/pay", methods=["POST"])
    def api_loans_pay(loan_id):
        return answer(lambda: record_payment(db, loan_id, body()))

    @app.route("/api/loans/<int:loan_id>/settle", methods=["POST"])
    def api_loans_settle(loan_id):
        def work():
            data = body()
            return settle(db, loan_id, data, dry=bool(data.get("preview")))
        return answer(work)

    @app.route("/api/loans/<int:loan_id>/balance", methods=["POST"])
    def api_loans_balance(loan_id):
        """The lender's own figure for what is still owed replaces the app's."""
        def work():
            loan = need(loan_id)["loan"]
            amount = _amount(body(), "amount", "what you owe now")
            old_disc = _disc(db)
            _add_event(db, loan_id, "balance", db.get_budget_period(), _today().isoformat(), amount)
            _sync_spending(db, loan_id)
            _log(db, "balance_set", loan, old_disc, f"balance set to {CUR} {amount:,.2f}", amount)
        return answer(work)

    @app.route("/api/loans/<int:loan_id>/counting", methods=["POST"])
    def api_loans_counting(loan_id):
        def work():
            loan, on = need(loan_id)["loan"], bool(body().get("on"))
            old_disc = _disc(db)
            db._execute("UPDATE loans SET in_disc = ? WHERE id = ?", (int(on), loan_id))
            _sync_spending(db, loan_id)
            _log(db, "counting", loan, old_disc,
                 "now counted in Free to spend" if on else "no longer counted in Free to spend")
        return answer(work)

    @app.route("/api/loans/payments/<int:payment_id>", methods=["DELETE"])
    def api_loans_undo(payment_id):
        return answer(lambda: undo_payment(db, payment_id))

    @app.route("/api/export/loans")
    def export_loans():
        def safe(text: str) -> str:   # a spreadsheet must not run a name as a formula
            return "'" + text if text[:1] in "=+-@\t\r" else text
        rows = []
        for debt in _debts(db):
            for p in debt["payments"]:
                v = _payment_view(debt, p)
                rows.append([safe(debt["loan"]["name"]), safe(debt["loan"]["lender"]), v["day"], v["period"],
                             v["kind"], v["amount"], v["principal"], v["interest"], v["fees"], v["balance"]])
        return ctx.helpers.generate_csv_response(
            f"loans_report_{_today().isoformat()}.csv",
            ["Loan", "Lender", "Date", "For month", "Type", "Amount", "Principal", "Interest", "Fees", "Left"], rows)
