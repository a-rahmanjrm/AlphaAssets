"""Success data: what happened in each month and paycheck cycle, and which advice helped.

month_facts   one row per closed period. It is worked out from the source rows every time
              (never edited), so running it again gives the same rows, and a late correction
              to an old month corrects its row.
month_plans   the budget as it stood in a period. The budget itself only knows today's plan,
              so this is the one thing here that can't be worked out later.
coach_actions a suggestion that was shown, what the user chose, and what happened next.

A figure that can't be known is NULL, never 0. Fields are described in docs/success-data.md.
Everything stays in the workspace's own database.
"""
import bisect
import calendar
import json
import logging
import math
from datetime import date, timedelta

from flask import Response, g, jsonify, request

import db_manager
from features import loan_math as lm
from features import loans, spending
from features.spending import InputError, json_body, json_errors
from vault import sqlite3
from money_words import CUR

log = logging.getLogger(__name__)

SCHEMA_VERSION = 1
KINDS = ("month", "cycle")
MAX_PERIODS = 36                # how far back periods are worked out
BASELINE = 6                    # "your average" looks at this many earlier periods at most
MIN_BASELINE = 2
LATE_START_DAYS = 7             # a first period may miss this many days and still be compared
MONTH_DAYS = 30.44
EMERGENCY_MONTHS = 3
FULL_SAVINGS_RATE = 0.20        # the savings part of the score is full from here
SAME = 0.05                     # an outcome within 5% of the start is "same"

# The score's parts: key -> (label, weight, how it is worked out)
SCORE_PARTS = {
    "bills": ("Bills on time", 25, "The share of bills paid by their due day."),
    "plan": ("Spending within plan", 25, "Full when spending is within the budget, zero at one and a half times it."),
    "savings": ("Savings", 20, "Full when savings grew by 20% of income or more."),
    "debt": ("Debt going down", 15, "Full when loans went down, half when they stayed the same, zero when they grew."),
    "emergency": ("Emergency fund", 15, "Full when savings cover 3 months of your needs."),
}
MIN_SCORE_PARTS = 2

# month_facts columns, in order. json_* ones hold lists or dicts.
FACTS = {
    "start_day": "TEXT", "end_day": "TEXT", "days": "INTEGER", "full_period": "INTEGER",
    "income": "REAL", "paychecks": "INTEGER",
    "spent": "REAL", "spent_need": "REAL", "spent_want": "REAL", "spent_unsorted": "REAL",
    "spent_subscriptions": "REAL", "json_by_category": "TEXT",
    "savings_start": "REAL", "savings_end": "REAL", "saved": "REAL", "savings_rate": "REAL",
    "planned": "REAL", "plan_used": "REAL",
    "bills_due": "INTEGER", "bills_on_time": "INTEGER", "json_bills": "TEXT",
    "debt_start": "REAL", "debt_new": "REAL", "debt_end": "REAL", "loan_principal_paid": "REAL",
    "riba_paid": "REAL", "people_owed_end": "REAL",
    "bank_fees": "REAL", "donations": "REAL", "installments_paid": "REAL", "left_over": "REAL",
    "monthly_needs": "REAL", "emergency_months": "REAL",
    "free_low": "REAL", "free_low_day": "TEXT", "alerts_exceeded": "INTEGER",
    "score": "INTEGER", "json_score": "TEXT",
}


def migrate(conn) -> None:
    columns = ",\n".join(f"{name} {kind}" for name, kind in FACTS.items())
    conn.executescript(f"""
        CREATE TABLE IF NOT EXISTS month_facts (
            kind           TEXT NOT NULL CHECK(kind IN ('month', 'cycle')),
            period         TEXT NOT NULL,              -- YYYY-MM
            schema_version INTEGER NOT NULL,
            {columns},
            computed_at    TEXT NOT NULL DEFAULT (DATETIME('now', 'localtime')),
            PRIMARY KEY (kind, period)
        );
        CREATE TABLE IF NOT EXISTS month_plans (
            kind       TEXT NOT NULL,
            period     TEXT NOT NULL,
            taken_on   TEXT NOT NULL,
            planned    REAL NOT NULL,                  -- savings items left out
            items_json TEXT NOT NULL,
            PRIMARY KEY (kind, period)
        );
        CREATE TABLE IF NOT EXISTS coach_actions (
            id              INTEGER PRIMARY KEY AUTOINCREMENT,
            rule            TEXT NOT NULL,
            subject         TEXT NOT NULL DEFAULT '',   -- e.g. the category
            kind            TEXT NOT NULL,
            period          TEXT NOT NULL,              -- the open period it was shown in
            text            TEXT NOT NULL,
            figures_json    TEXT NOT NULL DEFAULT '[]',
            metric          TEXT NOT NULL,              -- the fact that tells whether it helped
            better          TEXT NOT NULL CHECK(better IN ('lower', 'higher')),
            baseline        REAL,                       -- that fact when it was first shown
            status          TEXT NOT NULL DEFAULT 'shown' CHECK(status IN ('shown', 'accepted', 'dismissed')),
            shown_at        TEXT NOT NULL,
            decided_at      TEXT NOT NULL DEFAULT '',
            outcome         TEXT NOT NULL DEFAULT '' CHECK(outcome IN ('', 'better', 'same', 'worse')),
            outcome_value   REAL,
            outcome_period  TEXT NOT NULL DEFAULT '',
            UNIQUE(rule, subject, kind, period)
        );
    """)
    # A later version of this file may know more facts than the table does.
    have = {r[1] for r in conn.execute("PRAGMA table_info(month_facts)")}
    for name, kind in FACTS.items():
        if name not in have:
            conn.execute(f"ALTER TABLE month_facts ADD COLUMN {name} {kind}")


# ── reading old and partial data safely ──────────────────────────────────────

def today() -> date:
    return db_manager.date.today()   # one clock with the rest of the app


def _day(value) -> str:
    """The ISO day at the start of *value*, or '' when it isn't one."""
    text = str(value or "")[:10]
    try:
        return date.fromisoformat(text).isoformat() if len(text) == 10 else ""
    except ValueError:
        return ""


def _num(value) -> float:
    try:
        value = float(value or 0)
    except (TypeError, ValueError):
        return 0.0
    return value if math.isfinite(value) else 0.0


def ratio(part, whole) -> float | None:
    """part / whole, or None when it means nothing."""
    if part is None or not whole or whole <= 0:
        return None
    return part / whole


def _rows(db, sql: str, params=()) -> list[dict]:
    try:
        return [dict(r) for r in db._execute(sql, params, fetch="all")]
    except sqlite3.OperationalError:   # a very old database without that table or column
        log.info("Reports: skipped a query: %s", sql.split("FROM")[-1][:60].strip())
        return []


def _next_day(day: str, by: int = 1) -> str:
    return (date.fromisoformat(day) + timedelta(days=by)).isoformat()


def _length(start: str, end: str) -> int:
    return (date.fromisoformat(end) - date.fromisoformat(start)).days + 1


def _month_shift(period: str, by: int) -> str:
    return lm.month_name(lm.month_index(period) + by)


def _month_end(period: str) -> str:
    year, month = int(period[:4]), int(period[5:7])
    return f"{period}-{calendar.monthrange(year, month)[1]:02d}"


def _due(period: str, day: int) -> str:
    return f"{period}-{min(max(int(day), 1), int(_month_end(period)[8:])):02d}"


class Data:
    """Every source row the facts need, read once. Amounts and days are already checked."""

    def __init__(self, db):
        self.db, self.today = db, today().isoformat()
        spending.ensure(db)
        self.spending = []
        for r in _rows(db, "SELECT * FROM spending ORDER BY day, id"):
            r["day"], amount = _day(r["day"]), _num(r["amount"])
            r["net"] = -amount if r["direction"] == "refund" else amount
            if r["day"]:
                self.spending.append(r)
        self.runs = [{"day": _day(r["created_at"]), "amount": _num(r["paycheck_amount"]),
                      "status": r["status"], "cycle": r.get("cycle_period") or "", "at": r.get("applied_at") or "",
                      "side": bool(r.get("is_side"))}
                     for r in _rows(db, "SELECT * FROM paycheck_runs WHERE status != 'undone' ORDER BY created_at, id")]
        self.runs = [r for r in self.runs if r["day"] and r["amount"] > 0]
        self.donations = self._dated("SELECT donation_date AS day, amount FROM donations")
        self.fees = self._dated("SELECT day, amount FROM bank_fees")
        self.savings = self._dated("SELECT record_date AS day, amount FROM balances"
                                   " WHERE balance_type = 'Savings_Account' ORDER BY record_date, id")
        self.savings.sort(key=lambda r: r["day"])   # stable: the last row of a day wins
        self.free = [(_day(r["logged_at"]), _num(r["balance_before"]), _num(r["balance_after"])) for r in _rows(
            db, "SELECT logged_at, balance_before, balance_after FROM disc_log ORDER BY logged_at, id")]
        self.free = [r for r in self.free if r[0]]
        self.people = [{**r, "day": _day(r["txn_date"])} for r in _rows(db, "SELECT * FROM debt_transactions")]
        self.items = _rows(db, "SELECT * FROM budget_items")
        self.plans = {(r["kind"], r["period"]): r for r in _rows(db, "SELECT * FROM month_plans")}
        self.installments = _rows(db, "SELECT * FROM installments")
        self.events = _rows(db, "SELECT * FROM event_log WHERE entity_type = 'Installment' ORDER BY logged_at, id")
        try:
            self.debts = loans._debts(db)
        except (sqlite3.OperationalError, KeyError, ValueError):
            log.exception("Reports: loans could not be read")
            self.debts = []
        for debt in self.debts:   # the first day the app knew it
            days = [_day(debt["loan"]["created_at"])] + [_day(r["day"]) for r in debt["payments"]]
            debt["since"] = min([d for d in days if d] or [self.today])
        self.alerts = self._alerts(db)
        self.first_day = self.spending[0]["day"] if self.spending else ""
        self.installment_months = self._installment_months()
        self.budget_paid = self._budget_paid()
        opened: dict = {}    # pay day -> when the first paycheck on it opened a new budget
        for r in sorted((r for r in self.runs if r["status"] == "applied" and r["at"] and r["cycle"]),
                        key=lambda r: r["at"], reverse=True):
            opened[r["day"]] = r["at"]
        for r in self.budget_paid + [r for r in self.spending if r["ref_kind"] == "budget"]:
            # Ticked on pay day before the paycheck: it paid the old budget, and the new
            # one shows it unpaid. So for cycles it counts on the old cycle's last day.
            if r.get("created_at") and r["created_at"] < opened.get(r["day"], ""):
                r["cycle_day"] = _next_day(r["day"], -1)
        self.bills = self._bills()

    def _dated(self, sql) -> list[dict]:
        rows = [{"day": _day(r["day"]), "amount": _num(r["amount"])} for r in _rows(self.db, sql)]
        return [r for r in rows if r["day"]]

    @staticmethod
    def _alerts(db) -> list[tuple] | None:
        """The day of each alert about a limit that was passed, from the alerts table of
        features/alerts.py. None (unknown) without that table or before its first alert."""
        try:
            rows = db._execute("SELECT created_at, key, top_level FROM alerts ORDER BY created_at", fetch="all")
        except sqlite3.OperationalError:
            return None
        return [(d, r["top_level"] == "exceeded" and str(r["key"]).startswith("limit:"))
                for r in rows if (d := _day(r["created_at"]))] or None

    def _installment_months(self) -> list[dict]:
        """Installment months paid or billed to a card; one taken back is gone from the list."""
        months: dict = {}
        for e in self.events:
            period, key = str(e["description"] or "")[:7], None
            if len(period) == 7 and period[4] == "-":
                key = (e["entity_name"], period)
            if key is None:
                continue
            if e["action"] in ("paid_month", "auto_billed_month", "billed_month"):
                months[key] = {"name": e["entity_name"], "period": period, "day": _day(e["logged_at"]),
                               "amount": _num(e["amount"])}
            elif e["action"] in ("unpaid_month", "unbilled_month", "unbilled_early_month"):
                months.pop(key, None)
        return [m for m in months.values() if m["day"]]

    def _budget_paid(self) -> list[dict]:
        """Each payment of a budget item: {item, day, amount}, wherever the ledger keeps it."""
        history = {str(r["id"]): r["item_id"] for r in _rows(self.db, "SELECT id, item_id FROM budget_history")}
        ledger = {(r["ref_kind"], str(r["ref_id"])): r for r in self.spending}

        def item_of(ref):
            ref = str(ref)
            if ref.startswith("h"):
                return history.get(ref[1:])
            head = ref.partition(":")[0]
            return int(head) if head.isdigit() else None
        paid = [{"item": item_of(r["ref_id"]), "day": r["day"], "amount": r["net"], "created_at": r["created_at"]}
                for r in self.spending if r["ref_kind"] == "budget"]
        for link in _rows(self.db, "SELECT * FROM spending_links WHERE parent_kind != ''"):
            parent = ledger.get((link["parent_kind"], str(link["parent_ref"])))
            if link["child_kind"] == "budget_item" and parent:   # the charge's real figure
                paid.append({"item": item_of(link["child_ref"]), "day": parent["day"], "amount": parent["net"]})
            elif link["child_kind"] == "budget" and link["row_json"]:
                row = json.loads(link["row_json"])
                paid.append({"item": item_of(link["child_ref"]), "day": _day(row.get("day")), "amount": _num(row.get("amount"))})
        for skip in _rows(self.db, "SELECT * FROM spending_skips WHERE ref_kind = 'budget'"):
            row = json.loads(skip["row_json"] or "{}")
            paid.append({"item": item_of(skip["ref_id"]), "day": _day(skip["day"]), "amount": _num(row.get("amount"))})
        return sorted((p for p in paid if p["item"] is not None and p["day"]), key=lambda p: p["day"])

    # ── bills ──

    def _bills(self) -> list[dict]:
        """Every bill with a due day that has come: {name, due, paid}. paid '' = not recorded."""
        return sorted(self._loan_bills() + self._installment_bills() + self._budget_bills(),
                      key=lambda b: (b["due"], b["name"]))

    def _loan_bills(self) -> list[dict]:
        bills, now = [], lm.month_index(self.today)
        for debt in self.debts:
            loan, rows = debt["loan"], debt["payments"]
            if loan["kind"] in loans.ALREADY_IN_DISC:
                continue
            paid: dict = {}
            for r in rows:
                if r["kind"] == "due":
                    paid.setdefault(lm.month_index(r["period"]), _day(r["day"]))
            closed = next((lm.month_index(r["period"]) for r, s in zip(rows, debt["state"]["rows"])
                           if s["balance"] <= 0), None)
            # The lender's own figure settles every month up to it.
            corrected = max((lm.month_index(r["period"]) for r in rows if r["kind"] == "balance"), default=-1)
            added = _day(loan["created_at"])
            for m in range(debt["opening"]["month"] + 1, min(now, closed if closed is not None else now) + 1):
                due = _due(lm.month_name(m), loan["due_day"])
                if m not in paid and (m <= corrected or m == closed or due < added):
                    continue
                if due <= self.today or m in paid:
                    bills.append({"name": loan["name"], "due": due, "paid": paid.get(m, ""), "from": "loan"})
        return bills

    def _installment_bills(self) -> list[dict]:
        """Plans paid straight from the bank. A card's plans are part of its statement."""
        added = {e["entity_name"]: _day(e["logged_at"]) for e in self.events if e["action"] == "added"}
        ended = {e["entity_name"]: _day(e["logged_at"]) for e in self.events if e["action"] == "settled"}
        paid = {(m["name"], m["period"]): m["day"] for m in self.installment_months}
        bills = []
        for plan in self.installments:
            name, since = plan["product"], added.get(plan["product"], "")
            if plan.get("is_cc_installment") or not since:
                continue
            left = int(_num(plan["months"])) - int(_num(plan.get("months_paid_advance")))
            period, last = since[:7], ended.get(name, "") or self.today
            while left > 0 and period <= last[:7]:
                due = _due(period, plan.get("payment_day") or 1)
                day = paid.get((name, period), "")
                if day or since <= due <= min(last, self.today):
                    bills.append({"name": name, "due": due, "paid": day, "from": "installment"})
                    left -= 1
                period = _month_shift(period, 1)
        return bills

    def _budget_bills(self) -> list[dict]:
        """Budget items with a billing day, from the first day the app knew each one."""
        known: dict = {}
        for plan in self.plans.values():
            for item in json.loads(plan["items_json"]):
                old = known.get(item["id"])
                known[item["id"]] = {**item, "since": min(old["since"], plan["taken_on"]) if old else plan["taken_on"],
                                     "until": max(old["until"], plan["taken_on"]) if old else plan["taken_on"]}
        for item in self.items:
            known[item["id"]] = {**_plan_item(self.db, item), "until": self.today,
                                 "since": known.get(item["id"], {}).get("since", self.today)}
        payments: dict = {}
        for p in self.budget_paid:
            if p["amount"] > 0:
                payments.setdefault(p["item"], []).append(p["day"])
        bills = []
        for item_id, item in known.items():
            if item["billing_day"] <= 0 or item["need"] == "save":
                continue
            days = payments.get(item_id, [])
            since = min([item["since"], *days[:1]])
            used, period = 0, since[:7]
            while _due(period, item["billing_day"]) <= item["until"]:
                due = _due(period, item["billing_day"])
                if due >= since:
                    before = _due(_month_shift(period, -1), item["billing_day"])
                    while used < len(days) and days[used] <= before:
                        used += 1
                    paid = ""
                    if used < len(days) and days[used] <= _next_day(due, 20):
                        paid, used = days[used], used + 1
                    bills.append({"name": item["name"], "due": due, "paid": paid, "from": "budget"})
                period = _month_shift(period, 1)
        return bills

    # ── balances at a day ──

    def savings_at(self, day: str) -> float | None:
        """The savings balance known at the end of *day*, or None before the first one."""
        at = bisect.bisect_right([r["day"] for r in self.savings], day)
        return round(self.savings[at - 1]["amount"], 2) if at else None

    def loans_at(self, day: str) -> tuple[float, bool]:
        """(owed on loans at the end of *day*, any loan known by then)."""
        owed, known = 0.0, False
        for debt in self.debts:
            if debt["since"] <= day:
                known = True
                owed += float(self._loan_balance(debt, day))
        return round(owed, 2), known

    @staticmethod
    def _loan_balance(debt: dict, day: str):
        events = [e for e, r in zip(loans._events(debt["payments"]), debt["payments"]) if (_day(r["day"]) or day) <= day]
        return lm.replay(debt["terms"], debt["opening"], events)["balance"]

    def people_owed_at(self, day: str) -> float:
        """What the user owed other people: only persons whose own balance is negative."""
        by: dict = {}
        for r in self.people:
            if r["day"] and r["day"] <= day:
                by[r["uid"]] = by.get(r["uid"], 0.0) + (_num(r["amount"]) if r["txn_type"] == "Got" else -_num(r["amount"]))
        return round(sum(v for v in by.values() if v > 0), 2)


def load(db) -> Data:
    return Data(db)


# ── periods ──────────────────────────────────────────────────────────────────

def periods(data: Data, kind: str) -> list[dict]:
    """Oldest first: {kind, period, start, end, open}. The last one is open."""
    return _cycles(data) if kind == "cycle" else _months(data)


def _months(data: Data) -> list[dict]:
    current = data.today[:7]
    days = [data.first_day] + [r["day"] for r in data.runs[:1]] + [r["day"] for r in data.donations] + [
        r["day"] for r in data.savings[:1]] + [m["day"] for m in data.installment_months] + [
        d["since"] for d in data.debts] + [b["due"] for b in data.bills[:1]]
    first = min([d[:7] for d in days if d and d <= data.today] or [current])
    first = max(first, _month_shift(current, -MAX_PERIODS))
    out = []
    while first <= current:
        out.append({"kind": "month", "period": first, "start": f"{first}-01", "end": _month_end(first),
                    "open": first == current})
        first = _month_shift(first, 1)
    return out


def _cycles(data: Data) -> list[dict]:
    """From the first paycheck of each budget cycle to the day before the next one's."""
    starts = {r["period"]: r["started_on"] for r in _rows(data.db, "SELECT * FROM pay_cycles WHERE how = 'day'")
              if r["started_on"] <= data.today}
    for r in data.runs:
        if r["status"] == "applied" and not r["side"] and len(r["cycle"]) == 7 and r["day"] <= data.today:
            starts[r["cycle"]] = min(starts.get(r["cycle"], r["day"]), r["day"])
    ordered: list = []
    for period, start in sorted(starts.items()):
        if not ordered or start > ordered[-1][1]:   # out-of-order days would make an empty cycle
            ordered.append((period, start))
    out = []
    for n, (period, start) in enumerate(ordered):
        last = n == len(ordered) - 1
        out.append({"kind": "cycle", "period": period, "start": start,
                    "end": _cycle_end(data, start) if last else _next_day(ordered[n + 1][1], -1), "open": last})
    return out[-MAX_PERIODS - 1:]


def _cycle_end(data: Data, start: str) -> str:
    """The day before the next pay day: an estimate, the next paycheck decides."""
    pay_day, period = data.db.get_pay_day(), start[:7]
    after = max(_next_day(start, 15), data.today)
    while _due(period, pay_day) <= after:
        period = _month_shift(period, 1)
    return _next_day(_due(period, pay_day), -1)


def default_kind(data: Data) -> str:
    """Cycles once two of them are closed: they follow the money better than calendar months."""
    return "cycle" if len(_cycles(data)) >= MIN_BASELINE + 1 else "month"


# ── the budget as it stands ──────────────────────────────────────────────────

def _plan_item(db, item: dict) -> dict:
    category = item.get("category") or ""
    return {"id": item["id"], "name": item.get("description") or category or "Budget item", "category": category,
            "amount": round(_num(item.get("amount")), 2), "billing_day": int(_num(item.get("billing_day"))),
            "need": _need_of(db, category)}


@spending._public
def _need_of(c, category: str) -> str:
    return spending._need(c, category)


def take_plan(db, data: Data | None = None) -> None:
    """Keep the budget of the open month and cycle, so they can be compared once closed."""
    data = data or load(db)
    items = [_plan_item(db, i) for i in data.items]
    if not items:
        return   # an emptied budget doesn't erase the plan the period had
    planned = round(sum(i["amount"] for i in items if i["need"] != "save"), 2)
    for kind in KINDS:
        found = periods(data, kind)
        if not found:
            continue
        row = {"kind": kind, "period": found[-1]["period"], "taken_on": data.today, "planned": planned,
               "items_json": json.dumps(items, ensure_ascii=False)}
        if data.plans.get((kind, row["period"])) == row:
            continue
        db._execute("INSERT OR REPLACE INTO month_plans (kind, period, taken_on, planned, items_json)"
                    " VALUES (:kind, :period, :taken_on, :planned, :items_json)", row)
        data.plans[(kind, row["period"])] = row


def tick(db) -> None:
    """Once a day per database, on its first request."""
    day = today().isoformat()
    if getattr(db, "_insights_day", "") == day:
        return
    db._insights_day = day
    take_plan(db)


# ── the facts of one period ──────────────────────────────────────────────────

def within(rows: list[dict], start: str, end: str, kind: str = "month") -> list[dict]:
    if kind == "cycle":
        rows = [{**r, "day": r["cycle_day"]} if "cycle_day" in r else r for r in rows]
    return [r for r in rows if start <= r["day"] <= end]


def _money(values) -> float:
    return round(sum(values), 2)


def group(rows: list[dict], key: str) -> dict:
    out: dict = {}
    for r in rows:
        out[r[key]] = out.get(r[key], 0.0) + r["net"]
    return {k: round(v, 2) for k, v in sorted(out.items(), key=lambda p: (-p[1], str(p[0])))}


def facts(data: Data, p: dict, earlier: list[dict]) -> dict:
    """One period's facts. *earlier*: the facts of the periods before it, oldest first."""
    start, end = p["start"], min(p["end"], data.today) if p["kind"] == "cycle" else p["end"]
    before = _next_day(start, -1)
    f: dict = {"kind": p["kind"], "period": p["period"], "schema_version": SCHEMA_VERSION,
               **dict.fromkeys(FACTS), "start_day": start, "end_day": end, "days": _length(start, end)}

    runs = within(data.runs, start, end)
    if any(r["day"] <= end for r in data.runs):   # before the first paycheck income is unknown, not zero
        f["income"], f["paychecks"] = _money(r["amount"] for r in runs), len(runs)

    rows = within(data.spending, start, end, p["kind"])
    if rows:
        need = group(rows, "need")
        f.update(spent=_money(r["net"] for r in rows), spent_need=need.get("need", 0.0),
                 spent_want=need.get("want", 0.0), spent_unsorted=need.get("unsorted", 0.0),
                 spent_subscriptions=_money(r["net"] for r in rows if r["is_subscription"]),
                 json_by_category=group(rows, "category"))
    f["full_period"] = int(bool(rows) and data.first_day <= _next_day(start, LATE_START_DAYS))

    f["savings_start"], f["savings_end"] = data.savings_at(before), data.savings_at(end)
    if f["savings_start"] is not None:   # the first balance ever typed isn't money saved
        f["saved"] = round(f["savings_end"] - f["savings_start"], 2)
        rate = ratio(f["saved"], f["income"])
        f["savings_rate"] = None if rate is None else round(rate, 4)

    plan = data.plans.get((p["kind"], p["period"]))
    if plan and plan["planned"] > 0:
        f["planned"] = round(plan["planned"], 2)
        if f["spent"] is not None and f["full_period"]:
            f["plan_used"] = round(f["spent"] / plan["planned"], 4)

    bills = [b for b in data.bills if start <= b["due"] <= end and (b["due"] <= data.today or b["paid"])]
    f["json_bills"] = [{"name": b["name"], "due": b["due"], "paid": b["paid"],
                        "on_time": bool(b["paid"]) and b["paid"] <= b["due"]} for b in bills]
    f["bills_due"], f["bills_on_time"] = len(bills), sum(b["on_time"] for b in f["json_bills"])

    owed_before, had = data.loans_at(before)
    owed_after, have = data.loans_at(end)
    new = [d for d in data.debts if start <= d["since"] <= end]
    if have:
        f.update(debt_start=owed_before if had else 0.0, debt_end=owed_after,
                 debt_new=_money(float(d["opening"]["balance"]) for d in new))
        riba = principal = 0.0
        for debt in data.debts:
            for payment, split in zip(debt["payments"], debt["state"]["rows"]):
                if payment["kind"] == "balance" or not start <= _day(payment["day"]) <= end:
                    continue
                if debt["riba"] and debt["loan"]["method"] != "sale":
                    riba += float(split["interest"])
                if debt["loan"]["kind"] not in loans.ALREADY_IN_DISC:   # a card's charges were the spending
                    principal += float(split["principal"])
        f["riba_paid"], f["loan_principal_paid"] = round(riba, 2), round(principal, 2)
    f["people_owed_end"] = data.people_owed_at(end)

    f["bank_fees"] = _money(r["amount"] for r in within(data.fees, start, end))
    f["donations"] = _money(r["amount"] for r in within(data.donations, start, end))
    f["installments_paid"] = _money(r["amount"] for r in within(data.installment_months, start, end))
    if f["income"] and f["spent"] is not None:
        f["left_over"] = round(f["income"] - f["spent"] - f["donations"] - f["installments_paid"]
                               - (f["loan_principal_paid"] or 0) - (f["saved"] or 0), 2)

    months = [e for e in ([*earlier] if p["open"] else [*earlier, f])[-EMERGENCY_MONTHS:] if e["full_period"]]
    if len(months) >= MIN_BASELINE:
        f["monthly_needs"] = round(sum(e["spent_need"] for e in months) / sum(e["days"] for e in months) * MONTH_DAYS, 2)
        cover = ratio(f["savings_end"], f["monthly_needs"])
        f["emergency_months"] = None if cover is None else round(max(cover, 0), 2)

    low = [(r[2], r[0]) for r in data.free if start <= r[0] <= end] + [
        (r[1], r[0]) for r in data.free if start <= r[0] <= end][:1]
    if low:
        f["free_low"], f["free_low_day"] = round(min(low)[0], 2), min(low)[1]
    if data.alerts and data.alerts[0][0] <= end:
        f["alerts_exceeded"] = sum(passed for d, passed in data.alerts if start <= d <= end)

    score = score_of(f)
    f["score"], f["json_score"] = score["score"], score
    return f


def score_of(f: dict) -> dict:
    """0-100 from the parts that can be measured. The others are left out, with the reason."""
    values: dict = {}
    why: dict = {}
    if f["bills_due"]:
        values["bills"] = f["bills_on_time"] / f["bills_due"] * 100
        why["bills"] = f"{f['bills_on_time']} of {f['bills_due']} paid on time"
    else:
        why["bills"] = "No bill with a due day"
    if f["plan_used"] is not None:
        values["plan"] = 100 - max(f["plan_used"] - 1, 0) * 200
        why["plan"] = f"{f['plan_used'] * 100:.0f}% of the plan spent"
    else:
        why["plan"] = "No budget was kept for this period" if f["planned"] is None else "Spending isn't recorded for the whole period"
    if f["savings_rate"] is not None:
        values["savings"] = f["savings_rate"] / FULL_SAVINGS_RATE * 100
        why["savings"] = f"Savings changed by {f['savings_rate'] * 100:.0f}% of income"
    else:
        why["savings"] = "No savings balance from before this period" if f["saved"] is None else "No paycheck recorded"
    owed = (f["debt_start"] or 0) + (f["debt_new"] or 0)
    if owed > 0:
        change = f["debt_end"] - f["debt_start"]
        values["debt"] = 50 if abs(change) < 0.01 else 100 if change < 0 else 0
        why["debt"] = ("Loans stayed the same" if abs(change) < 0.01 else
                       f"Loans went {'down' if change < 0 else 'up'} by {CUR} {abs(change):,.2f}")
    else:
        why["debt"] = "No loans"
    if f["emergency_months"] is not None:
        values["emergency"] = f["emergency_months"] / EMERGENCY_MONTHS * 100
        why["emergency"] = f"Savings cover {f['emergency_months']:.1f} months of needs"
    else:
        why["emergency"] = ("No savings balance yet" if f["savings_end"] is None and f["monthly_needs"]
                            else "Needs two recorded periods first")
    values = {k: round(min(max(v, 0), 100)) for k, v in values.items()}
    total = sum(SCORE_PARTS[k][1] for k in values)
    return {
        "score": round(sum(v * SCORE_PARTS[k][1] for k, v in values.items()) / total)
        if len(values) >= MIN_SCORE_PARTS else None,
        "parts": [{"key": k, "label": label, "weight": weight, "how": how, "counted": k in values,
                   "value": values.get(k), "why": why[k]} for k, (label, weight, how) in SCORE_PARTS.items()],
    }


# ── storing ──────────────────────────────────────────────────────────────────

def all_facts(data: Data, kind: str) -> list[dict]:
    """Facts of every period of this kind, the open one included, oldest first."""
    out: list = []
    for p in periods(data, kind):
        out.append({**facts(data, p, out), "open": p["open"], "expected_end": p["end"]})
    return out


def _stored(f: dict) -> dict:
    row = {"kind": f["kind"], "period": f["period"], "schema_version": f["schema_version"]}
    for name in FACTS:
        row[name] = json.dumps(f[name], ensure_ascii=False) if name.startswith("json_") and f[name] is not None else f[name]
    return row


def store(db, rows: list[dict]) -> int:
    """Write the closed periods whose facts are new or changed. Returns how many."""
    with db.transaction():   # one save for two years of periods
        return _store(db, rows)


def _store(db, rows: list[dict]) -> int:
    old = {(r["kind"], r["period"]): r for r in _rows(db, "SELECT * FROM month_facts")}
    written = 0
    for f in rows:
        if f["open"]:
            continue
        row = _stored(f)
        have = old.get((row["kind"], row["period"]))
        if have and all(have[k] == v for k, v in row.items()):
            continue
        names = list(row)
        db._execute(f"INSERT OR REPLACE INTO month_facts ({', '.join(names)}) VALUES ({', '.join('?' * len(names))})",
                    tuple(row.values()))
        written += 1
    # A period that is no longer a closed one (an undone paycheck joins two cycles).
    for kind in {f["kind"] for f in rows}:
        mine = [f for f in rows if f["kind"] == kind]
        closed = {f["period"] for f in mine if not f["open"]}
        for (k, period) in old:
            if k == kind and period not in closed and period >= mine[0]["period"]:
                db._execute("DELETE FROM month_facts WHERE kind = ? AND period = ?", (k, period))
    return written


def refresh(db, data: Data | None = None) -> dict:
    """Bring the plan, the facts and the outcomes up to date. {kind: facts, oldest first}"""
    data = data or load(db)
    take_plan(db, data)
    out = {kind: all_facts(data, kind) for kind in KINDS}
    for kind, rows in out.items():
        store(db, rows)
        measure(db, kind, rows)
    if not out["cycle"]:   # the last paycheck run was undone
        db._execute("DELETE FROM month_facts WHERE kind = 'cycle'")
    return out


def baseline(rows: list[dict], period: str) -> list[dict]:
    """The earlier closed periods "your average" is made of; [] when there are too few."""
    past = [f for f in rows if f["period"] < period and not f["open"] and f["full_period"]][-BASELINE:]
    return past if len(past) >= MIN_BASELINE else []


# ── coaching memory ──────────────────────────────────────────────────────────

def metric(f: dict, name: str) -> float | None:
    """A fact by name. 'category:X' is what was spent on X."""
    if name.startswith("category:"):
        return None if f["json_by_category"] is None else f["json_by_category"].get(name[9:], 0.0)
    if name == "bills_late":
        return None if not f["bills_due"] else f["bills_due"] - f["bills_on_time"]
    return f.get(name)


def measure(db, kind: str, rows: list[dict]) -> None:
    """The outcome of a suggestion is its fact in the first full period after it was shown."""
    for a in _rows(db, "SELECT * FROM coach_actions WHERE kind = ?", (kind,)):
        after = next((f for f in rows if not f["open"] and f["start_day"] > a["shown_at"][:10]), None)
        value = metric(after, a["metric"]) if after else None
        outcome = ""
        if value is not None and a["baseline"] is not None:
            change = value - a["baseline"]
            if a["better"] == "lower":
                change = -change
            room = abs(a["baseline"]) * SAME
            outcome = "same" if abs(change) <= max(room, 0.005) else "better" if change > 0 else "worse"
        new = (outcome, value if outcome else None, after["period"] if outcome else "")
        if new != (a["outcome"], a["outcome_value"], a["outcome_period"]):
            db._execute("UPDATE coach_actions SET outcome = ?, outcome_value = ?, outcome_period = ? WHERE id = ?",
                        (*new, a["id"]))


def track_record(db) -> dict:
    """{rule: {tried, helped, waved_off, factor, last_helped}}: how this user got on with each
    kind of advice. factor moves a rule up or down the list, 1 = nothing known yet."""
    out: dict = {}
    for a in _rows(db, "SELECT * FROM coach_actions ORDER BY shown_at, id"):
        r = out.setdefault(a["rule"], {"tried": 0, "helped": 0, "waved_off": 0, "last_helped": ""})
        if a["status"] == "accepted":
            r["waved_off"] = 0
            if a["outcome"]:
                r["tried"] += 1
                if a["outcome"] == "better":
                    r["helped"], r["last_helped"] = r["helped"] + 1, a["outcome_period"]
        elif a["status"] == "dismissed":
            r["waved_off"] += 1
    for r in out.values():
        factor = 2 * (r["helped"] + 1) / (r["tried"] + 2) * 0.6 ** min(r["waved_off"], 3)
        r["factor"] = round(min(max(factor, 0.3), 1.8), 3)
    return out


def show(db, kind: str, period: str, s: dict) -> dict:
    """Remember that a suggestion was shown (once per period) and return its row."""
    key = (s["rule"], s["subject"], kind, period)
    now = db_manager.datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    db._execute("INSERT OR IGNORE INTO coach_actions (rule, subject, kind, period, text, figures_json, metric, better,"
                " baseline, shown_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                (*key, s["text"], json.dumps(s["figures"], ensure_ascii=False), s["metric"], s["better"],
                 s["baseline"], now))
    return _rows(db, "SELECT * FROM coach_actions WHERE rule = ? AND subject = ? AND kind = ? AND period = ?", key)[0]


def decide(db, action_id: int, status: str) -> None:
    if status not in ("shown", "accepted", "dismissed"):
        raise InputError("Choose one of the buttons")
    if not _rows(db, "SELECT id FROM coach_actions WHERE id = ?", (action_id,)):
        raise InputError("That suggestion isn't there any more")
    db._execute("UPDATE coach_actions SET status = ?, decided_at = ? WHERE id = ?",
                (status, "" if status == "shown" else db_manager.datetime.now().strftime("%Y-%m-%d %H:%M:%S"), action_id))


# ── API ──────────────────────────────────────────────────────────────────────

def public(f: dict) -> dict:
    """Facts for JSON: json_x becomes x."""
    return {k.removeprefix("json_") if k != "json_score" else "score_details": v for k, v in f.items()}


def export(db) -> dict:
    data = load(db)
    found = refresh(db, data)
    return {
        "app": "AlphaAssets", "schema_version": SCHEMA_VERSION, "exported_on": data.today, "currency": str(CUR),
        "note": "Worked out from this database only. null means it can't be known. See docs/success-data.md.",
        "periods": [public(f) for rows in found.values() for f in rows if not f["open"]],
        "plans": [{**{k: v for k, v in r.items() if k != "items_json"}, "items": json.loads(r["items_json"])}
                  for r in _rows(db, "SELECT * FROM month_plans ORDER BY kind, period")],
        "coach_actions": [{**{k: v for k, v in r.items() if k != "figures_json"}, "figures": json.loads(r["figures_json"])}
                          for r in _rows(db, "SELECT * FROM coach_actions ORDER BY id")],
        "track_record": track_record(db),
    }


def register(app, ctx) -> None:
    db = ctx.db

    @app.before_request
    def insights_tick():
        if request.endpoint in (None, "static") or not getattr(g, "workspace", None):
            return
        try:
            tick(db)
        except Exception:   # never let a report problem stop a page
            log.exception("Insights: today's plan was not kept")

    @app.route("/api/insights/export")
    def api_insights_export():
        return Response(json.dumps(export(db), ensure_ascii=False, indent=2), mimetype="application/json",
                        headers={"Content-Disposition": "attachment; filename=success-data.json"})

    @app.route("/api/insights/recompute", methods=["POST"])
    def api_insights_recompute():
        data = load(db)
        for kind in KINDS:   # periods too old to work out again keep their row
            for p in periods(data, kind)[:1]:
                db._execute("DELETE FROM month_facts WHERE kind = ? AND period >= ?", (kind, p["period"]))
        found = refresh(db, data)
        return jsonify({"ok": True, "periods": sum(not f["open"] for rows in found.values() for f in rows)})

    @app.route("/api/insights/coach/<int:action_id>", methods=["POST"])
    @json_errors
    def api_insights_coach(action_id):
        decide(db, action_id, json_body().get("status"))
        return jsonify({"ok": True})
