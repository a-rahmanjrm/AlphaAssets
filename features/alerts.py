"""Alerts: the user's own limits, what needs attention, and "Can I buy this?".

evaluate(db) compares today's figures with the limits and bills and brings the `alerts` table
in line: new problems are added, worse ones become unread again, solved ones are closed and
kept as history. It runs after every successful change (one after_request hook), after the
SMS reader's background work, and on the first request of a day. It only reads money, and a
failure in it is logged and never reaches the request.
"""
import calendar
import functools
import json
import logging
import math
import os
import threading
import time
from datetime import date, datetime, timedelta

from flask import current_app, g, jsonify, render_template, request

from db_manager import cc_cutoff_day, cc_latest_closed_period, cc_remaining_balance
from features import banks, certificates, goals, loans, paydays, shared_debts, spending
from features.spending import InputError, json_body, json_errors, parse_amount, parse_text
from money_words import CUR

log = logging.getLogger(__name__)
STRICT = bool(os.environ.get("WFA_STRICT_ALERTS"))   # tests: let errors through

NAV = ("alerts", "/alerts", "Alerts",
       '<path d="M18 8a6 6 0 0 0-12 0c0 7-3 8-3 8h18s-3-1-3-8"/><path d="M10.5 20a2 2 0 0 0 3 0"/>')

LEVELS = {"info": 1, "warning": 2, "exceeded": 3}
PREFS_SETTING = "alerts_prefs"
DISMISSED_SETTING = "alerts_suggestions_dismissed"
WAIT_HOURS = 24
PURCHASE_DAYS = 7            # a single big purchase is news for a week
QUIET_HOURS = 24             # solved and back within a day: not news again
CARD_FULL_PERCENT = 90
CYCLE_MAX_DAYS = 45          # an older cycle start means the user stopped starting cycles
WEEK_STARTS = 5              # Saturday, as calendars in Egypt show it

# floor: warns when the figure falls to the limit; ceiling: when it climbs to it.
LIMITS = {
    "bank_below": {"label": "Bank account below", "target": "bank", "way": "floor"},
    "cash_below": {"label": "Cash below", "target": "", "way": "floor"},
    "savings_below": {"label": "Savings below", "target": "", "way": "floor"},
    "free_below": {"label": "Free to spend below", "target": "", "way": "floor"},
    "card_available_below": {"label": "Card has less than", "target": "card", "way": "floor"},
    "card_used_above": {"label": "Card used above", "target": "card", "way": "ceiling", "unit": "%"},
    "category_spend": {"label": "One category", "target": "category", "way": "ceiling",
                       "periods": ("month", "cycle")},
    "wants_spend": {"label": "All wants together", "target": "", "way": "ceiling", "periods": ("month", "week")},
    "single_purchase": {"label": "One purchase above", "target": "", "way": "event"},
}
# Alerts nobody has to set up, each with its own switch.
AUTO = {
    "bills": "Loans, installments and card bills due soon",
    "missed": "A month with no payment recorded",
    "overdue": "Budget items past their day",
    "minimum": "An account under its bank's minimum",
    "certificates": "A certificate that pays or ends soon",
    "card_full": f"A card used {CARD_FULL_PERCENT}% or more",
    "interest": "A loan payment that doesn't cover its interest",
    "goals": "A goal that is behind",
    "debts": "The day a debt is to be paid back",
    "pace": "Wants above your usual pace",
}
DEFAULT_PREFS = {**dict.fromkeys(AUTO, True), "due_days": 3, "ayah": True}


# ── schema ───────────────────────────────────────────────────────────────────

def migrate(conn) -> None:
    conn.executescript("""
        CREATE TABLE IF NOT EXISTS alert_limits (
            id         INTEGER PRIMARY KEY AUTOINCREMENT,
            kind       TEXT    NOT NULL,
            target     TEXT    NOT NULL DEFAULT '',   -- account id, or category name
            period     TEXT    NOT NULL DEFAULT '',   -- month | week | cycle, for spending
            amount     REAL    NOT NULL,              -- EGP, or percent for card_used_above
            warn_at    INTEGER NOT NULL DEFAULT 80,
            is_on      INTEGER NOT NULL DEFAULT 1,
            created_at TEXT    NOT NULL,
            UNIQUE(kind, target, period)
        );
        CREATE TABLE IF NOT EXISTS alerts (
            id            INTEGER PRIMARY KEY AUTOINCREMENT,
            key           TEXT NOT NULL,              -- what it is about, e.g. limit:4
            period        TEXT NOT NULL,              -- when: one alert per key and period
            source        TEXT NOT NULL,              -- the check that found it
            level         TEXT NOT NULL,              -- info | warning | exceeded
            top_level     TEXT NOT NULL,              -- the worst it has been
            title         TEXT NOT NULL,
            text          TEXT NOT NULL DEFAULT '',
            href          TEXT NOT NULL DEFAULT '',
            created_at    TEXT NOT NULL,
            read_at       TEXT NOT NULL DEFAULT '',
            notified_at   TEXT NOT NULL DEFAULT '',   -- sent to a phone
            snoozed_until TEXT NOT NULL DEFAULT '',
            resolved_at   TEXT NOT NULL DEFAULT '',
            UNIQUE(key, period)
        );
        CREATE INDEX IF NOT EXISTS idx_alerts_open ON alerts(resolved_at);
        CREATE TABLE IF NOT EXISTS purchase_waits (
            id         INTEGER PRIMARY KEY AUTOINCREMENT,
            what       TEXT NOT NULL,
            amount     REAL NOT NULL,
            category   TEXT NOT NULL DEFAULT '',
            created_at TEXT NOT NULL,
            remind_at  TEXT NOT NULL,
            status     TEXT NOT NULL DEFAULT 'waiting',  -- waiting | bought | skipped
            decided_at TEXT NOT NULL DEFAULT ''
        );
    """)


# ── small helpers ────────────────────────────────────────────────────────────

def _stamp(at: datetime) -> str:
    return at.strftime("%Y-%m-%d %H:%M:%S")


def _egp(n: float, code: str = "") -> str:
    text = f"{abs(n):,.2f}".removesuffix(".00")
    return f"{'−' if n <= -0.005 else ''}{code or CUR} {text}"


def _dmy(day) -> str:
    day = date.fromisoformat(day) if isinstance(day, str) else day
    return f"{day.day} {calendar.month_abbr[day.month]}"


def _month_name(period: str) -> str:
    return f"{calendar.month_name[int(period[5:7])]} {period[:4]}"


def _all(db, sql, params=()) -> list[dict]:
    return [dict(r) for r in db._execute(sql, params, fetch="all")]


def prefs(db) -> dict:
    try:
        stored = json.loads(db.get_setting(PREFS_SETTING, "") or "{}")
    except ValueError:
        stored = {}
    return {**DEFAULT_PREFS, **{k: v for k, v in stored.items() if k in DEFAULT_PREFS}} \
        if isinstance(stored, dict) else dict(DEFAULT_PREFS)


def _day_in(period: str, day: int) -> date:
    y, m = int(period[:4]), int(period[5:7])
    return date(y, m, min(max(day, 1), calendar.monthrange(y, m)[1]))


def _shift(period: str, months: int) -> str:
    i = int(period[:4]) * 12 + int(period[5:7]) - 1 + months
    return f"{i // 12:04d}-{i % 12 + 1:02d}"


def _next_pay_day(db, after: date) -> date:
    """The first pay day later than *after*."""
    period, day = after.strftime("%Y-%m"), db.get_pay_day()
    this = _day_in(period, day)
    return this if this > after else _day_in(_shift(period, 1), day)


def _cycle_pay_day(db, today: date) -> date:
    """The pay day the money of this budget cycle has to last until: after a paycheck that
    came a few days early, the one after it."""
    return span(db, "cycle", today)[1] + timedelta(days=1)


def span(db, period: str, today: date) -> tuple[date, date]:
    """First and last day of the current month, week or budget cycle. Once the person has said how
    they are paid, a month is a cycle: from one paycheck to the next (features/paydays.py)."""
    if period in ("month", "cycle") and paydays.answered(db):
        month = paydays.month_of(db, today, today)
        return month["from"], paydays.next_pay_day(db, today) - timedelta(days=1) if month["due"] else month["until"]
    if period == "week":
        start = today - timedelta(days=(today.weekday() - WEEK_STARTS) % 7)
        return start, start + timedelta(days=6)
    if period == "cycle":
        started = max(db.get_setting(spending.CYCLE_START_SETTING, "")[:10],
                      db.get_setting("budget_last_paycheck_date", "")[:10])
        try:
            start = date.fromisoformat(started)
        except ValueError:
            start = date.min
        if not today - timedelta(days=CYCLE_MAX_DAYS) <= start <= today:
            start = _day_in(today.strftime("%Y-%m"), db.get_pay_day())
            if start > today:
                start = _day_in(_shift(today.strftime("%Y-%m"), -1), db.get_pay_day())
        # A paycheck a few days early opens the cycle that the next pay day pays for.
        end = _next_pay_day(db, max(today, start + timedelta(days=14)))
        return start, end - timedelta(days=1)
    start = today.replace(day=1)
    return start, today.replace(day=calendar.monthrange(today.year, today.month)[1])


class Snap:
    """Today's figures, each read once and only when a check asks for it."""

    def __init__(self, db, now: datetime | None = None):
        self.db, self.now = db, now or datetime.now()
        self.today = self.now.date()
        self.month = self.today.strftime("%Y-%m")
        self.prefs = prefs(db)
        self._totals: dict = {}

    @functools.cached_property
    def disc(self) -> dict:
        return self.db.get_discretionary_balance()

    @functools.cached_property
    def unsure(self) -> bool:
        """A bank message waits for the person, so balances aren't known yet and nothing is said about them."""
        return self.db.count_pending_bank_messages() > 0

    @functools.cached_property
    def banks(self) -> dict[str, dict]:
        return {str(a["id"]): {**a, "balance": self.db.get_account_balance(a)} for a in self.db.get_accounts("bank")}

    @functools.cached_property
    def cards(self) -> dict[str, dict]:
        """Cards with a limit: without one, nothing about their use can be known."""
        return {str(c["id"]): self.db.get_card_state(c) for c in self.db.get_accounts("card") if c["credit_limit"] > 0}

    @functools.cached_property
    def savings(self) -> float:
        return round(self.db.get_latest_savings_balance(), 2)

    @functools.cached_property
    def limits(self) -> list[dict]:
        return _all(self.db, "SELECT * FROM alert_limits ORDER BY id")

    @functools.cached_property
    def needs(self) -> dict[str, str]:
        return {c["name"]: c["need"] for c in spending.choices(self.db)}

    @functools.cached_property
    def loans(self) -> list[dict]:
        return loans.attention(self.db)

    @functools.cached_property
    def budget_period(self) -> str:
        return self.db.get_budget_period()

    def totals(self, start: date, end: date) -> dict:
        key = (start, end)
        if key not in self._totals:
            self._totals[key] = spending.totals(self.db, start, end)
        return self._totals[key]

    @functools.cached_property
    def past_months(self) -> list[tuple[date, date]]:
        """Up to 3 whole months before this one that have spending, newest first, as the person's
        months go. The month the records began in counts only if they began in its first week."""
        row = self.db._execute("SELECT MIN(day) AS first FROM spending", fetch="one")
        if not row or not row["first"]:
            return []
        months = []
        for month in paydays.months_before(self.db, self.today, 3):
            start, end = month["from"], month["until"]
            if row["first"] > (start + timedelta(days=6)).isoformat() or not self.totals(start, end)["by_source"]:
                break
            months.append((start, end))
        return months


# ── limits ───────────────────────────────────────────────────────────────────

def limit_state(snap: Snap, limit: dict) -> dict | None:
    """Where a limit stands now, or None when what it watches is gone. Also the shape
    can_buy() works with: value, amount, line (where the early warning starts), level."""
    kind, spec, amount = limit["kind"], LIMITS[limit["kind"]], limit["amount"]
    out = {"value": None, "unit": spec.get("unit", str(CUR)), "line": None, "level": "", "name": "", "start": None,
           "end": None, "href": ""}
    if kind == "bank_below":
        bank = snap.banks.get(limit["target"])
        if not bank:
            return None
        out.update(value=bank["balance"], name=bank["name"], href="/accounts",
                   unit=bank["currency"] or str(CUR))     # in the account's own money
    elif kind == "cash_below":
        out.update(value=snap.disc["cash_balance"], name="Cash", href="/dashboard")
    elif kind == "savings_below":
        out.update(value=snap.savings, name="Savings", href="/life")
    elif kind == "free_below":
        out.update(value=snap.disc["discretionary"], name="Free to spend", href="/dashboard")
    elif kind in ("card_available_below", "card_used_above"):
        card = snap.cards.get(limit["target"])
        if not card:
            return None
        used = (card["credit_limit"] - card["available"]) / card["credit_limit"] * 100
        out.update(value=round(max(used, 0), 1) if kind == "card_used_above" else card["available"],
                   name=card["name"], href="/credit-card")
    elif kind in ("category_spend", "wants_spend"):
        start, end = span(snap.db, limit["period"], snap.today)
        got = snap.totals(start, end)
        value = got["by_category"].get(limit["target"], 0) if kind == "category_spend" else got["by_need"].get("want", 0)
        out.update(value=max(round(value, 2), 0), name=limit["target"] or "Wants", start=start, end=end,
                   href="/spending")
    else:
        out.update(name="One purchase", href="/spending")
        return out
    if snap.unsure and kind in ("bank_below", "free_below"):
        return {**out, "value": None}
    out["value"] = round(out["value"], 2)
    share = limit["warn_at"] / 100
    if spec["way"] == "floor":
        out["line"] = round(amount / share, 2)
        out["level"] = ("exceeded" if out["value"] < amount - 0.005 else
                        "warning" if share < 1 and amount > 0 and out["value"] < out["line"] - 0.005 else "")
    else:
        out["line"] = round(amount * share, 2)
        out["level"] = ("exceeded" if out["value"] > amount + 0.005 else
                        "warning" if share < 1 and out["value"] >= out["line"] - 0.005 else "")
    return out


def _per_day(left: float, end: date, today: date) -> float:
    return math.floor(left / max((end - today).days + 1, 1))


def _top_want(snap: Snap, start: date, end: date) -> tuple[str, float]:
    by = {k: v for k, v in snap.totals(start, end)["by_category"].items() if snap.needs.get(k) == "want" and v > 0}
    return max(by.items(), key=lambda kv: kv[1]) if by else ("", 0.0)


def _want_tip(snap: Snap, start: date, end: date, left: float | None) -> str:
    """One practical thing to do. *left* is None without a limit."""
    top, spent = _top_want(snap, start, end)
    most = f"Most of it was {top} ({_egp(spent)}). " if top else ""
    if left is None:
        return most.strip()
    if left > 0:
        free = math.inf if snap.unsure else snap.disc["discretionary"]   # a limit never promises money that isn't there
        if free <= 0:
            return "Bills already need more than you have, so new wants can wait, even inside this limit."
        if free < left:
            return f"Free to spend is only {_egp(free)}, so go by that."
        day = _per_day(left, end, snap.today)
        return f"About {_egp(day)} a day keeps you inside it." if day >= 1 else "Little is left, so new wants can wait."
    return f"{most}Can the next one wait until {_dmy(end + timedelta(days=1))}?"


def _limit_alert(snap: Snap, limit: dict, s: dict) -> dict:
    kind, amount, value, name = limit["kind"], limit["amount"], s["value"], s["name"]
    over = s["level"] == "exceeded"
    if kind in ("category_spend", "wants_spend"):
        restart = _dmy(s["end"] + timedelta(days=1))
        if over:
            title = f"{name} went over your {_egp(amount)} limit"
            text = f"{_egp(value)} since {_dmy(s['start'])}, {_egp(value - amount)} over. It starts again on {restart}."
        else:
            left = round(amount - value, 2)
            title = f"{name}: {_egp(left)} left until {_dmy(s['end'])}" if left > 0 \
                else f"{name} reached your {_egp(amount)} limit"
            text = f"You have used {_egp(value)} of your {_egp(amount)}."
        if kind == "wants_spend":
            text += " " + _want_tip(snap, s["start"], s["end"], round(amount - value, 2))
    elif kind == "card_used_above":
        title = f"{name} is {value:g}% used"
        text = f"Your limit is {amount:g}%." + ("" if over else " It is getting close.")
    else:
        has = f"{name} has" if kind in ("bank_below", "card_available_below") else f"{name} is"
        unit = s["unit"]
        title = f"{name} is below {_egp(amount, unit)}" if over else f"{name} is getting close to {_egp(amount, unit)}"
        text = (f"{has} {_egp(value, unit)}, {_egp(amount - value, unit)} under your limit." if over
                else f"{has} {_egp(value, unit)} now.")
        if kind == "free_below":
            text += f" Next pay day: {_dmy(_cycle_pay_day(snap.db, snap.today))}."
        elif kind == "card_available_below":
            text = text.replace(name + " has", name + " has left")
    return {"key": f"limit:{limit['id']}", "period": (s["start"] or snap.today.replace(day=1)).isoformat(),
            "level": s["level"], "title": title, "text": text.strip(), "href": s["href"]}


# ── the checks: each yields alerts ───────────────────────────────────────────

def _check_limits(snap: Snap):
    for limit in snap.limits:
        if not limit["is_on"] or limit["kind"] not in LIMITS:
            continue
        if limit["kind"] == "single_purchase":
            yield from _big_purchases(snap, limit)
            continue
        state = limit_state(snap, limit)
        if state and state["level"]:
            yield _limit_alert(snap, limit, state)


def _big_purchases(snap: Snap, limit: dict):
    """Purchases nobody planned: bills from the budget, loan costs and goals are left out."""
    since = max((snap.today - timedelta(days=PURCHASE_DAYS)).isoformat(), limit["created_at"][:10])
    for r in _all(snap.db, """
            SELECT s.* FROM spending s WHERE s.day >= ? AND s.created_at >= ? AND s.amount > ? AND s.direction = 'out'
               AND s.source NOT IN ('budget', 'loan') AND s.ref_kind != 'goal'
               AND NOT EXISTS (SELECT 1 FROM spending_links l WHERE l.parent_kind = s.ref_kind
                               AND l.parent_ref = s.ref_id AND l.child_kind IN ('budget', 'budget_item'))""",
                  (since, limit["created_at"], limit["amount"] + 0.005)):
        yield {"key": f"purchase:{r['ref_kind']}:{r['ref_id']}", "period": r["day"], "level": "warning",
               "title": f"{_egp(r['amount'])} at {r['merchant'] or r['category']}",
               "text": f"On {_dmy(r['day'])}. You asked to hear about purchases above {_egp(limit['amount'])}.",
               "href": f"/spending?month={r['day'][:7]}"}


def _check_minimum(snap: Snap):
    for low in banks.low_balances(snap.db):
        yield {"key": f"minimum:{low['account_id']}", "period": snap.month, "level": "exceeded",
               "title": f"{low['name']} is under the bank's minimum", "text": low["text"], "href": "/accounts"}


def _check_certificates(snap: Snap):
    for c in certificates.coming_up(snap.db):
        money = f"{c['currency']} {c['amount']:,.2f}"
        plans = {"withdraw": "keep it for yourself", "invest": "invest it", "renew_all": "renew it with its interest", "renew_principal": "renew it without its interest"}
        decide = (f"Your plan for the {money}: {plans[c['plan']]}. You can still change it." if c["plan"] in plans
                  else f"Plan now what happens to the {money}: renew it, invest it, or keep it for yourself.")
        say = {"matures": (f"{c['name']} ends on {_dmy(c['day'])}", decide),
               "matured": (f"{c['name']} has ended", f"Say what happened to the {money}: did it come back, or renew?"),
               "added": (f"{c['name']}: interest is in your balance", f"{money} was added to {c['account_name']} for {_dmy(c['day'])}. If the bank paid something else, take it back there."),
               "payment": (f"{c['name']}: interest payment was due", f"About {money} on {_dmy(c['day'])}. Record it once it is in your account.")}[c["kind"]]
        yield {"key": f"certificate-{c['kind']}:{c['id']}", "period": c["day"], "level": "warning" if c["kind"] == "matured" else "info",
               "title": say[0], "text": say[1], "href": "/certificates"}


def _due_level(due: date, today: date) -> tuple[str, str]:
    days = (due - today).days
    if days < 0:
        return "exceeded", f"was due on {_dmy(due)}"
    return "warning", "is due today" if days == 0 else "is due tomorrow" if days == 1 else f"is due on {_dmy(due)}"


def _installments(snap: Snap) -> list[dict]:
    """This cycle's unpaid installments that aren't on a card, with their day."""
    return [{**dict(r), "due": _day_in(snap.budget_period, r["payment_day"] or 1)}
            for r in snap.db.get_this_month_installments()]


def card_bill(snap: Snap, card: dict) -> dict | None:
    """The closed statement's unpaid part: {amount, period, closed, due, exact}. The bank's
    last payment day isn't stored: *due* comes from the card's days without interest when
    those are known, else it is the pay day the app plans the payment for."""
    period = cc_latest_closed_period(snap.today, card["cutoff_day"])
    closed = date(int(period[:4]), int(period[5:]), cc_cutoff_day(int(period[:4]), int(period[5:]), card["cutoff_day"]))
    primary = card["balance_key"] == "Credit Card"
    # Bought after the statement closed: on the next one. A plan's whole amount is posted at
    # once but only held, so it is no part of what is owed now.
    later = snap.db._execute("SELECT COALESCE(SUM(amount), 0) AS t FROM transactions WHERE txn_type = 'Debit'"
                             " AND txn_date > ? AND (card_id = ? OR (card_id IS NULL AND ?))",
                             (closed.isoformat(), card["id"], primary), fetch="one")["t"]
    held = sum(cc_remaining_balance(p) for p in snap.db._active_cc_plans(card) if p["start_date"] > closed.isoformat())
    due_now = card["statement_due"]
    amount = round(due_now["installments_total"] + max(due_now["spending"] - max(later - held, 0), 0), 2)
    if amount < 0.01:
        return None
    figure = (banks._stored(card).get("figures") or {}).get("grace_days") or {}
    if figure.get("value"):   # counted from the first day of the statement's month
        due = closed - timedelta(days=30) + timedelta(days=int(figure["value"]))
        if due > closed:
            return {"amount": amount, "period": period, "closed": closed, "due": due, "from_grace": True}
    pay_day = snap.db.get_pay_day()
    due = _day_in(period, pay_day)
    if due < closed:
        due = _day_in(_shift(period, 1), pay_day)
    return {"amount": amount, "period": period, "closed": closed, "due": due, "from_grace": False}


def _check_bills(snap: Snap):
    soon = snap.today + timedelta(days=snap.prefs["due_days"])
    for loan in snap.loans:
        due = date.fromisoformat(loan["due_date"])
        if loan["left"] > 0 and not loan["already_in_disc"] and due <= soon:
            level, when = _due_level(due, snap.today)
            yield {"key": f"loan:{loan['id']}", "period": loan["due_date"][:7], "level": level,
                   "title": f"{loan['name']} {when}",
                   "text": f"{_egp(loan['left'])} left for this month."
                           + (" Paid already? Record it on the Loans page." if level == "exceeded" else ""),
                   "href": "/loans"}
    for plan in _installments(snap):
        if plan["due"] <= soon:
            level, when = _due_level(plan["due"], snap.today)
            yield {"key": f"installment:{plan['id']}", "period": snap.budget_period, "level": level,
                   "title": f"{plan['product']} installment {when}",
                   "text": f"{_egp(plan['monthly_amount'])} for this month."
                           + (" Paid already? Tick it on the Installments page." if level == "exceeded" else ""),
                   "href": "/installments"}
    for card in snap.cards.values():
        bill = card_bill(snap, card)
        if not bill or bill["due"] > soon:
            continue
        head = f"The statement of {_dmy(bill['closed'])} still has {_egp(bill['amount'])} to pay. "
        if bill["from_grace"]:
            late = bill["due"] < snap.today
            yield {"key": f"card-bill:{card['id']}", "period": bill["period"], "level": "exceeded" if late else "warning",
                   "title": f"{card['name']} bill: the days without interest {'may be over' if late else 'end soon'}",
                   "text": f"{head}They end around {_dmy(bill['due'])}. Your bank app has the exact day.",
                   "href": "/credit-card"}
        else:
            yield {"key": f"card-bill:{card['id']}", "period": bill["period"], "level": "warning",
                   "title": f"{card['name']} bill: {_egp(bill['amount'])} to pay",
                   "text": f"{head}Your pay day is {_dmy(bill['due'])}. Check the last payment day in your bank app.",
                   "href": "/credit-card"}


def _check_missed(snap: Snap):
    for loan in snap.loans:
        if loan["missed"] and not loan["already_in_disc"]:
            yield {"key": f"missed-loan:{loan['id']}", "period": loan["missed"][-1], "level": "exceeded",
                   "title": f"{loan['name']}: no payment recorded for {_month_name(loan['missed'][0])}",
                   "text": (f"{len(loan['missed'])} months have no payment. " if len(loan["missed"]) > 1 else "")
                           + "If you paid, record it. If not, talk to the lender early.", "href": "/loans"}
    before = _shift(snap.budget_period, -1)
    for plan in snap.db.get_this_month_installments():
        # With no month ever recorded there is no telling what was paid before.
        if plan["last_paid_month"] and plan["last_paid_month"] < before:
            yield {"key": f"missed-installment:{plan['id']}", "period": before, "level": "exceeded",
                   "title": f"{plan['product']}: no payment recorded for {_month_name(_shift(plan['last_paid_month'], 1))}",
                   "text": "If you paid, record it on the Installments page. If not, talk to the seller early.",
                   "href": "/installments"}


def _unpaid_items(snap: Snap) -> list[dict]:
    """Budget items with something left to pay: {id, name, left, due (or None)}."""
    out = []
    for item in snap.db.get_all_budget_items():
        left = 0 if item["is_checked"] else round(float(item["amount"]) - float(item["paid_amount"] or 0), 2)
        if left > 0:
            out.append({"id": item["id"], "name": item["description"] or item["category"], "left": left,
                        "due": _day_in(snap.budget_period, item["billing_day"]) if item["billing_day"] else None})
    return out


def _check_overdue(snap: Snap):
    for item in _unpaid_items(snap):
        if item["due"] and item["due"] < snap.today:
            yield {"key": f"budget:{item['id']}", "period": snap.budget_period, "level": "warning",
                   "title": f"{item['name']} was due on {_dmy(item['due'])}",
                   "text": f"{_egp(item['left'])} isn't marked as paid yet. Tick it if it is.", "href": "/budget"}


def _check_card_full(snap: Snap):
    own = {x["target"] for x in snap.limits if x["kind"] == "card_used_above" and x["is_on"]}
    for card_id, card in snap.cards.items():
        used = (card["credit_limit"] - card["available"]) / card["credit_limit"] * 100
        if used >= CARD_FULL_PERCENT and card_id not in own:   # their own limit speaks for that card
            held = f" {_egp(card['amount_on_hold'])} of it is held for installments." if card["amount_on_hold"] > 0 else ""
            yield {"key": f"card-full:{card_id}", "period": snap.month,
                   "level": "exceeded" if used >= 100 else "warning",
                   "title": f"{card['name']} is {math.floor(used)}% used",
                   "text": (f"{_egp(card['available'])} is left of {_egp(card['credit_limit'])}." if card["available"] >= 0
                            else f"It is {_egp(-card['available'])} over its {_egp(card['credit_limit'])} limit.") + held,
                   "href": "/credit-card"}


def _check_debts(snap: Snap):
    """On the day itself, for whoever lent it and for whoever owes it."""
    for d in shared_debts.dues(snap.db):
        due = date.fromisoformat(d["due"])
        if due > snap.today:
            break
        late, name = due < snap.today, d["name"]
        yield {"key": f"debt:{d['id']}", "period": d["due"], "level": "exceeded" if late else "warning",
               "title": (f"{name} was going to pay you back by {_dmy(due)}" if late else f"{name} pays you back today") if d["owed_to_me"]
               else f"{name} was to be paid back by {_dmy(due)}" if late else f"Pay {name} back today",
               "text": f"{_egp(d['left'])} is still open. " + ("Did it come? Mark it on the Debts page." if d["owed_to_me"]
                                                              else "Paid it already? Mark it on the Debts page."), "href": "/debts"}


def _check_goals(snap: Snap):
    for goal in _all(snap.db, "SELECT * FROM bucketlist WHERE is_acquired = 0 AND planned_date != ''"):
        plan = goals.plan(goal, snap.today)
        if plan["state"] != "behind":
            continue
        passed = goal["planned_date"] <= snap.today.isoformat()
        yield {"key": f"goal:{goal['id']}", "period": snap.month, "level": "info",
               "title": f"{goal['item_name']} has reached its date" if passed else f"{goal['item_name']} is a little behind",
               "text": f"{_egp(plan['left'])} is left to save. Move the date if it no longer fits." if passed else
               f"{_egp(plan['monthly'])} a month reaches it by {_dmy(goal['planned_date'])}. Or move the date.",
               "href": "/bucket-list"}


def _check_interest(snap: Snap):
    for loan in snap.loans:
        if loan["payment_below_interest"]:
            yield {"key": f"interest:{loan['id']}", "period": snap.month, "level": "exceeded",
                   "title": f"{loan['name']} isn't getting smaller",
                   "text": f"The payment of {_egp(loan['payment'])} doesn't cover the month's interest, about "
                           f"{_egp(loan['month_interest'])}. Paying even a little more starts to shrink it.",
                   "href": "/loans"}


def _check_pace(snap: Snap):
    got = pace(snap)
    if got and got["above"] and not any(
            x["kind"] == "wants_spend" and x["is_on"] and (limit_state(snap, x) or {}).get("level") for x in snap.limits):
        start, end = span(snap.db, "month", snap.today)
        yield {"key": "pace", "period": start.isoformat()[:7], "level": "info",
               "title": f"Wants are {_egp(got['spent'] - got['usual_so_far'])} above your usual by this day",
               "text": f"{_egp(got['spent'])} so far. You are usually near {_egp(got['usual_so_far'])}. "
                       + _want_tip(snap, start, end, None), "href": "/alerts"}


def _check_waits(snap: Snap):
    for w in _all(snap.db, "SELECT * FROM purchase_waits WHERE status = 'waiting' AND remind_at <= ?", (_stamp(snap.now),)):
        yield {"key": f"wait:{w['id']}", "period": w["remind_at"][:10], "level": "info",
               "title": f"Do you still want {w['what']}?",
               "text": f"You gave it a day. It costs {_egp(w['amount'])}.", "href": "/alerts#buy"}


CHECKS = {"limits": _check_limits, "waits": _check_waits, "bills": _check_bills, "missed": _check_missed,
          "overdue": _check_overdue, "minimum": _check_minimum, "certificates": _check_certificates, "card_full": _check_card_full,
          "interest": _check_interest, "goals": _check_goals, "debts": _check_debts, "pace": _check_pace}


# ── the engine ───────────────────────────────────────────────────────────────

def evaluate(db, now: datetime | None = None) -> None:
    """Bring the alerts in line with today's figures. Writes only what changed."""
    with db.__dict__.setdefault("_alerts_lock", threading.Lock()):
        snap = Snap(db, now)
        found, failed = {}, set()
        for source, check in CHECKS.items():
            if not snap.prefs.get(source, True):
                continue
            try:
                for item in list(check(snap)):
                    found[(item["key"], item["period"])] = {**item, "source": source}
            except Exception:
                if STRICT:
                    raise
                log.exception("Alerts: the %s check failed", source)
                failed.add(source)   # its open alerts stay: not knowing isn't "solved"
        _sync(db, snap.now, found, failed)
        db._alerts_next = _next_look(db, snap.now)


def _sync(db, now: datetime, found: dict, failed: set) -> None:
    stamp, changes = _stamp(now), []
    rows = {(r["key"], r["period"]): r for r in _all(
        db, "SELECT * FROM alerts WHERE resolved_at = '' OR key IN (SELECT value FROM json_each(?))",
        (json.dumps([k for k, _ in found]),))}
    for ident, item in found.items():
        old = rows.get(ident)
        if old is None:
            # The same thing in a new month keeps the quiet the user asked for.
            quiet = max((r["snoozed_until"] for (k, _), r in rows.items() if k == ident[0]), default="")
            changes.append(("INSERT INTO alerts (key, period, source, level, top_level, title, text, href, created_at,"
                            " snoozed_until) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                            (*ident, item["source"], item["level"], item["level"], item["title"][:200],
                             item["text"], item["href"], stamp, quiet if quiet > stamp else "")))
            continue
        new = {k: item[k] for k in ("level", "text", "href", "source")} | {"title": item["title"][:200]}
        worse = LEVELS[item["level"]] > LEVELS[old["top_level"]]
        if worse:
            new.update(top_level=item["level"], read_at="", notified_at="", snoozed_until="")
        if old["resolved_at"]:
            new["resolved_at"] = ""
            if old["resolved_at"] < _stamp(now - timedelta(hours=QUIET_HOURS)):
                new.update(read_at="", notified_at="", created_at=stamp)
        new = {k: v for k, v in new.items() if old[k] != v}
        if new:
            changes.append((f"UPDATE alerts SET {', '.join(f'{k} = ?' for k in new)} WHERE id = ?",
                            (*new.values(), old["id"])))
    for ident, old in rows.items():
        if not old["resolved_at"] and ident not in found and old["source"] not in failed:
            changes.append(("UPDATE alerts SET resolved_at = ? WHERE id = ?", (stamp, old["id"])))
    if changes:
        with spending._tx(db) as conn:   # one commit for all of it
            for sql, params in changes:
                conn.execute(sql, params)


def _next_look(db, now: datetime) -> str:
    """When time alone can change something: midnight, a reminder, or a snooze that ends."""
    midnight = _stamp(datetime.combine(now.date() + timedelta(days=1), datetime.min.time()))
    row = db._execute("SELECT MIN(remind_at) AS t FROM purchase_waits WHERE status = 'waiting' AND remind_at > ?",
                      (_stamp(now),), fetch="one")
    return min(midnight, row["t"] or midnight)


def evaluate_quietly(db) -> None:
    """evaluate() for hooks: a problem is logged and nothing else."""
    try:
        evaluate(db)
    except Exception:
        if STRICT:
            raise
        db._alerts_next = _stamp(datetime.now() + timedelta(hours=1))   # not on every page load
        log.exception("Alerts: evaluation failed")


def _is_due(db) -> bool:
    return _stamp(datetime.now()) >= getattr(db, "_alerts_next", "")


_OPEN = "resolved_at = '' AND snoozed_until <= ?"
_WORST_FIRST = "CASE level WHEN 'exceeded' THEN 0 WHEN 'warning' THEN 1 ELSE 2 END, id DESC"


def unread_count(db) -> int:
    """With the questions about shared debts (features/shared_debts.py), which wait for a person and not for a database."""
    return db._execute(f"SELECT COUNT(*) AS n FROM alerts WHERE {_OPEN} AND read_at = ''",
                       (_stamp(datetime.now()),), fetch="one")["n"] + sum(not a["read"] for a in shared_debts.as_alerts())


def _view(r: dict) -> dict:
    return {k: r[k] for k in ("id", "level", "title", "text", "href", "created_at", "snoozed_until", "resolved_at")} \
        | {"read": bool(r["read_at"])}


def open_alerts(db, unread_only: bool = False, limit: int = 100) -> list[dict]:
    """Alerts that are true now and not snoozed, the most urgent first."""
    rows = [_view(r) for r in _all(db, f"SELECT * FROM alerts WHERE {_OPEN}{" AND read_at = ''" if unread_only else ''}"
                                       f" ORDER BY read_at != '', {_WORST_FIRST} LIMIT ?",
                                   (_stamp(datetime.now()), limit))]
    asked = [a for a in shared_debts.as_alerts() if not (unread_only and a["read"])]
    return sorted([*asked, *rows], key=lambda a: (a["read"], -LEVELS[a["level"]]))[:limit] if asked else rows


def for_phone(db) -> list[dict]:
    """Alerts no phone has shown yet, and marks them shown. Quiet ones (info) stay in the
    app, except a reminder the user asked for."""
    now = _stamp(datetime.now())
    rows = _all(db, f"SELECT * FROM alerts WHERE {_OPEN} AND read_at = '' AND notified_at = ''"
                    f" AND (level != 'info' OR source = 'waits') ORDER BY {_WORST_FIRST}", (now,))
    if rows:
        db._execute("UPDATE alerts SET notified_at = ? WHERE id IN (SELECT value FROM json_each(?))",
                    (now, json.dumps([r["id"] for r in rows])))
    rows = shared_debts.for_phone() + rows
    out = [{"id": r["id"], "level": r["level"], "title": r["title"], "text": r["text"]} for r in rows[:3]]
    if len(rows) > 3:
        out[2] = {"id": 0, "level": rows[2]["level"], "title": f"{len(rows) - 2} more alerts", "text": "Open the app to see them."}
    return out


# ── إسراف guard ──────────────────────────────────────────────────────────────

def pace(snap: Snap) -> dict | None:
    """This month's wants beside the user's own usual, up to the same day. None with less
    than 2 whole months to compare with."""
    if len(snap.past_months) < 2:
        return None
    months = len(snap.past_months)
    start, end = span(snap.db, "month", snap.today)
    gone = snap.today - start

    def wants(first: date, last: date) -> float:
        return snap.totals(first, last)["by_need"].get("want", 0)
    whole = round(sum(wants(a, b) for a, b in snap.past_months) / months, 2)
    so_far = round(sum(wants(a, min(a + gone, b)) for a, b in snap.past_months) / months, 2)
    spent = max(wants(start, end), 0)
    # Ahead of an ordinary month by a quarter, and by a tenth of the whole month's usual.
    above = whole > 0 and spent > so_far * 1.25 and spent - so_far >= whole * 0.1
    return {"months": months, "usual_month": whole, "usual_so_far": so_far, "spent": round(spent, 2), "above": above}


def guard(snap: Snap) -> dict:
    """What the page's balance card shows: the user's own limit, what is left and until when."""
    limits = [(x, limit_state(snap, x)) for x in snap.limits if x["kind"] == "wants_spend" and x["is_on"]]
    limits = [(x, s) for x, s in limits if s]
    limit, state = max(limits, key=lambda p: p[1]["value"] / p[0]["amount"]) if limits else (None, None)
    start, end = (state["start"], state["end"]) if state else span(snap.db, "month", snap.today)
    got = snap.totals(start, end)
    spent = max(got["by_need"].get("want", 0), 0)
    left = round(limit["amount"] - spent, 2) if limit else None
    return {"limit": limit["amount"] if limit else None, "limit_id": limit["id"] if limit else None,
            "period": limit["period"] if limit else "month", "spent": round(spent, 2), "left": left,
            "from": start.isoformat(), "until": end.isoformat(), "level": state["level"] if state else "",
            "tip": _want_tip(snap, start, end, left) if spent or limit else "",
            "unsorted": max(got["by_need"].get(spending.UNSORTED, 0), 0), "pace": pace(snap),
            "ayah": snap.prefs["ayah"]}


# ── can I buy this? ──────────────────────────────────────────────────────────

def next_bills(snap: Snap) -> list[dict]:
    """What is still to pay this cycle, soonest first. All of it is already taken off Free
    to spend, except the card months marked `waits`."""
    out = [{"name": i["name"], "amount": i["left"], "due": i["due"], "waits": False} for i in _unpaid_items(snap)]
    out += [{"name": p["product"], "amount": round(p["monthly_amount"], 2), "due": p["due"], "waits": False}
            for p in _installments(snap)]
    due = {x["id"]: x for x in snap.loans}
    out += [{"name": x["name"], "amount": x["amount"], "waits": False,
             "due": date.fromisoformat(due[x["id"]]["due_date"]) if x["id"] in due else None}
            for x in snap.db.get_this_month_loans()]
    for card in snap.cards.values():
        if card["statement_owed"] > 0:
            bill = card_bill(snap, card)
            out.append({"name": f"{card['name']} bill", "amount": card["statement_owed"], "waits": False,
                        "due": bill["due"] if bill and not bill["from_grace"] else None})
        if card["held_installments_total"] > 0:
            out.append({"name": f"{card['name']} installments", "amount": card["held_installments_total"],
                        "due": date.fromisoformat(card["held_until"]), "waits": True})
    out.sort(key=lambda b: (b["due"] is None, b["due"] or date.max, -b["amount"]))
    return [{**b, "due": b["due"].isoformat() if b["due"] else ""} for b in out]


def can_buy(snap: Snap, amount: float, category: str) -> dict:
    """What a purchase would do. Paying by card, bank or cash changes Free to spend equally."""
    free = snap.disc["discretionary"]
    after = round(free - amount, 2)
    want = snap.needs.get(category, "need") == "want"
    checks, room = [], [free]
    for limit in snap.limits:
        kind = limit["kind"]
        if not limit["is_on"] or kind not in ("free_below", "wants_spend", "category_spend", "single_purchase") \
                or (kind == "wants_spend" and not want) or (kind == "category_spend" and limit["target"] != category):
            continue
        if kind == "single_purchase":
            if amount > limit["amount"]:
                checks.append({"level": "warning", "text": f"It is above the {_egp(limit['amount'])} you set for one purchase."})
            continue
        s = limit_state(snap, limit)
        if kind == "free_below":
            left = round(free - limit["amount"], 2)
            level = "exceeded" if amount > left + 0.005 else "warning" if after < s["line"] - 0.005 else ""
            text = f"You asked to keep Free to spend above {_egp(limit['amount'])}."
        else:
            left = round(limit["amount"] - s["value"], 2)
            level = "exceeded" if amount > left + 0.005 else "warning" if s["value"] + amount >= s["line"] - 0.005 else ""
            text = (f"{s['name']} limit: {_egp(left - amount)} would be left until {_dmy(s['end'])}." if amount <= left + 0.005
                    else f"{s['name']} limit: it would go {_egp(amount - left)} over. It starts again on "
                         f"{_dmy(s['end'] + timedelta(days=1))}.")
        room.append(left)
        checks.append({"level": level, "text": text})
    owed = round(sum(max(float(p["balance"]), 0) for p in snap.db.get_all_person_balances(include_archived=True)), 2)
    leans = after >= 0 and owed > 0 and after < owed
    if leans:
        checks.append({"level": "warning", "text": f"This counts on {_egp(owed)} that people still owe you."})
    safe = None
    if want:
        from features import moods   # it loads after this module
        safe = moods.safe_until_pay_day(snap.db, snap.disc)
        if safe is not None and safe < free:
            room.append(safe)
            if amount > safe + 0.005 and after >= 0 and not leans:
                checks.append({"level": "warning", "text":
                               f"Only {_egp(safe)} of it isn't meant for something yet. The rest is for your dated goals, "
                               "bank fees, minimum balances or limits, or is still with people who owe you."})
    over = after < -0.005 or any(c["level"] == "exceeded" for c in checks)
    close = any(c["level"] == "warning" for c in checks)
    fits = round(max(min(room), 0), 2)
    treat = goals.next_treat(snap.db)
    return {
        "amount": amount, "category": category, "want": want, "free_before": free, "free_after": after,
        "verdict": "no" if over else "close" if close else "yes", "checks": checks, "fits_up_to": fits,
        "bills": next_bills(snap), "bills_set_aside": round(snap.disc["amount_left_necessities"] + max(snap.disc["card_statements"], 0), 2),
        "pay_day": _cycle_pay_day(snap.db, snap.today).isoformat(), "safe": safe, "treat": treat,
    }


# ── suggested limits ─────────────────────────────────────────────────────────

def _round50(n: float) -> float:
    return float(max(round(n / 50) * 50, 50))


def suggestions(snap: Snap) -> list[dict]:
    """Starting limits worked out from the user's own records. Only offered: nothing is
    saved until they choose one."""
    have = {(x["kind"], x["target"]) for x in snap.limits}
    try:
        dismissed = set(json.loads(snap.db.get_setting(DISMISSED_SETTING, "") or "[]"))
    except (ValueError, TypeError):
        dismissed = set()
    out = []

    def offer(kind, amount, why, target="", period=""):
        key = f"{kind}:{target}"
        if (kind, target) not in have and key not in dismissed and amount > 0:
            out.append({"key": key, "kind": kind, "target": target, "period": period, "amount": amount, "why": why,
                        "label": _limit_label(snap, {"kind": kind, "target": target, "period": period})})

    months = [snap.totals(*m) for m in snap.past_months]
    n = len(months)
    if n >= 2:
        wants = sum(m["by_need"].get("want", 0) for m in months) / n
        if wants >= 50:
            offer("wants_spend", _round50(wants), f"Your average over the last {n} months", period="month")
        by: dict[str, float] = {}
        for m in months:
            for name, total in m["by_category"].items():
                if snap.needs.get(name) == "want":
                    by[name] = by.get(name, 0) + total / n
        for name, average in sorted(by.items(), key=lambda kv: -kv[1])[:2]:
            if average >= 50:
                offer("category_spend", _round50(average), f"Your average over the last {n} months", name, "month")
        days = sum((end - start).days + 1 for start, end in snap.past_months)
        week = sum(m["total"] for m in months) / days * 7
        if week >= 50:
            offer("free_below", _round50(week), "About a week of what you usually spend")
    sizes = [r["amount"] for r in _all(
        snap.db, "SELECT amount FROM spending WHERE direction = 'out' AND day >= ? AND source NOT IN ('budget', 'loan')"
                 " ORDER BY amount", ((snap.today - timedelta(days=90)).isoformat(),))]
    if len(sizes) >= 20:
        offer("single_purchase", _round50(sizes[int(len(sizes) * 0.95) - 1]), "19 in 20 of your purchases are smaller")
    kept = goals.earmarked(snap.db)
    if kept > 0 and snap.savings >= kept:
        offer("savings_below", kept, "What you set aside for your goals")
    return out


def _limit_label(snap: Snap, limit: dict) -> str:
    kind, target = limit["kind"], limit["target"]
    every = {"month": " each month", "week": " each week", "cycle": " each pay cycle"}.get(limit["period"], "")
    if kind == "bank_below":
        return f"{snap.banks[target]['name']} below" if target in snap.banks else "Removed account"
    if kind in ("card_available_below", "card_used_above"):
        name = snap.cards[target]["name"] if target in snap.cards else "Removed card"
        return f"{name} used above" if kind == "card_used_above" else f"{name} has less than"
    if kind == "category_spend":
        return target + every
    return "All wants" + every if kind == "wants_spend" else LIMITS[kind]["label"]


# ── page and API ─────────────────────────────────────────────────────────────

# Not about money here, or (workspaces, account) the database may just have been removed.
_SKIP = ("/api/account/", "/api/users", "/api/invites", "/api/workspaces")
_NO_CHANGE = {"api_alerts_read", "api_alerts_read_all", "api_alerts_snooze", "api_alerts_can_buy", "api_alerts_suggestion"}


def register(app, ctx) -> None:
    db = ctx.db

    @app.url_value_preprocessor
    def _mark_request(_endpoint, _values):
        g.alerts_in_request = True

    @app.after_request
    def _after_change(response):
        """The one hook: every successful change, and the first request of each day."""
        if g.get("workspace") is None or response.status_code >= 400 or request.path.startswith(_SKIP):
            return response
        try:
            manager = db._get_current_object()
            changed = request.method not in ("GET", "HEAD", "OPTIONS") and request.path.startswith("/api/")
            if (changed and request.endpoint not in _NO_CHANGE) or _is_due(manager):
                evaluate_quietly(manager)
            if changed:
                if request.endpoint == "api_bank_sms_ingest":
                    _tell_phone(manager, response)
                else:
                    response.headers["X-Alerts-Unread"] = str(unread_count(manager))
        except Exception:
            if STRICT:
                raise
            log.exception("Alerts: hook failed")
        return response

    @app.teardown_appcontext
    def _after_background_work(_error):
        """The SMS reader works in an app context of its own, without a request."""
        if g.get("workspace") is not None and not g.get("alerts_in_request"):
            try:
                evaluate_quietly(db._get_current_object())
            except Exception:
                log.exception("Alerts: background hook failed")

    def _tell_phone(manager, response) -> None:
        """New alerts travel with the answer to a bank SMS. A phone that asks for them
        ("alerts": true) gets a list; one that doesn't know the word (older app, iPhone
        Shortcut) gets the first one in the line it already shows; false = not now."""
        asked = (request.get_json(silent=True) or {})
        asked = asked.get("alerts") if isinstance(asked, dict) else None
        reply = response.get_json(silent=True)
        if asked is False or not isinstance(reply, dict) or not reply.get("ok"):
            return
        news = for_phone(manager)
        if asked is True:
            reply["alerts"] = news
        elif news and reply.get("summary"):
            reply["summary"] += f" · {news[0]['title']}"
        response.set_data(current_app.json.dumps(reply))

    def alert_or_error(alert_id: int) -> dict:
        row = db._execute("SELECT * FROM alerts WHERE id = ?", (alert_id,), fetch="one")
        if row is None:
            raise InputError("That alert isn't there any more")
        return dict(row)

    def limit_view(snap: Snap, limit: dict) -> dict:
        s = limit_state(snap, limit)
        return {"id": limit["id"], "kind": limit["kind"], "target": limit["target"], "period": limit["period"],
                "amount": limit["amount"], "warn_at": limit["warn_at"], "on": bool(limit["is_on"]),
                "label": _limit_label(snap, limit), "way": LIMITS[limit["kind"]]["way"],
                "unit": s["unit"] if s else LIMITS[limit["kind"]].get("unit", str(CUR)), "gone": s is None,
                "value": s["value"] if s else None, "line": s["line"] if s else None, "level": s["level"] if s else "",
                "until": s["end"].isoformat() if s and s["end"] else ""}

    def limit_fields(data: dict, old: dict | None) -> dict:
        kind = old["kind"] if old else data.get("kind")
        spec = LIMITS.get(kind) if isinstance(kind, str) else None
        if spec is None:
            raise InputError("Choose what to watch")
        out = {"kind": kind}
        if old is None:
            target = str(data.get("target") or "")
            snap = Snap(db)
            known = {"bank": snap.banks, "card": snap.cards, "category": snap.needs}.get(spec["target"])
            if known is not None and target not in known:
                raise InputError({"bank": "Choose one of your bank accounts", "card": "Choose one of your cards"}.get(
                    spec["target"], "Choose a category from the list"))
            periods = spec.get("periods", ("",))
            out["target"] = target if known is not None else ""
            out["period"] = data.get("period") or periods[0]
            if out["period"] not in periods:
                raise InputError("Choose how often it starts again")
        if old is None or "amount" in data:
            out["amount"] = parse_amount(data.get("amount"), "percentage" if spec.get("unit") else "amount",
                                         zero=kind == "free_below")
            if spec.get("unit") and out["amount"] > 100:
                raise InputError("Enter a percentage up to 100")
        if old is None or "warn_at" in data:
            warn = data.get("warn_at", 80)
            if isinstance(warn, bool) or not isinstance(warn, int) or not 50 <= warn <= 100:
                raise InputError("The early warning is a whole number from 50 to 100")
            out["warn_at"] = warn
        if "on" in data:
            if not isinstance(data["on"], bool):
                raise InputError("on must be true or false")
            out["is_on"] = int(data["on"])
        return out

    @app.route("/alerts")
    def alerts_page():
        return render_template("alerts.html")

    @app.route("/api/alerts")
    def api_alerts():
        manager = db._get_current_object()
        evaluate_quietly(manager)   # the desktop app may have changed something
        snap = Snap(manager)
        now = _stamp(snap.now)
        return jsonify({
            "alerts": open_alerts(manager), "unread": unread_count(manager),
            "snoozed": shared_debts.as_alerts(snoozed=True) + [_view(r) for r in _all(
                manager, "SELECT * FROM alerts WHERE resolved_at = '' AND snoozed_until > ? ORDER BY snoozed_until", (now,))],
            "history": [_view(r) for r in _all(
                manager, "SELECT * FROM alerts WHERE resolved_at != '' ORDER BY resolved_at DESC, id DESC LIMIT 60")],
            "guard": guard(snap), "limits": [limit_view(snap, x) for x in snap.limits if x["kind"] in LIMITS],
            "suggestions": suggestions(snap), "prefs": snap.prefs,
            "auto": [{"key": k, "label": v} for k, v in AUTO.items()],
            "kinds": [{"key": k, "periods": [], "unit": str(CUR), **v} for k, v in LIMITS.items()],
            "banks": [{"id": k, "name": b["name"], "currency": b["currency"] or str(CUR)} for k, b in snap.banks.items()],
            "cards": [{"id": k, "name": c["name"]} for k, c in snap.cards.items()],
            "categories": spending.choices(manager), "free": snap.disc["discretionary"],
            "waits": _all(manager, "SELECT * FROM purchase_waits WHERE status = 'waiting' ORDER BY remind_at"),
            "let_go": dict(manager._execute("SELECT COUNT(*) AS count, COALESCE(SUM(amount), 0) AS amount"
                                            " FROM purchase_waits WHERE status = 'skipped'", fetch="one")),
            "now": now,
        })

    @app.route("/api/alerts/unread")
    def api_alerts_unread():
        """Small enough to poll. The Android app can use it with the web view's cookie."""
        manager = db._get_current_object()
        if _is_due(manager):
            evaluate_quietly(manager)
        news = open_alerts(manager, unread_only=True, limit=5)
        return jsonify({"unread": unread_count(manager), "top": news[0] if news else None, "alerts": news})

    @app.route("/api/alerts/<int:alert_id>/read", methods=["POST"])
    @json_errors
    def api_alerts_read(alert_id):
        if shared_debts.mark_alert(alert_id, read_at=int(time.time())):
            return jsonify({"ok": True})
        alert_or_error(alert_id)
        db._execute("UPDATE alerts SET read_at = ? WHERE id = ? AND read_at = ''", (_stamp(datetime.now()), alert_id))
        return jsonify({"ok": True})

    @app.route("/api/alerts/read-all", methods=["POST"])
    def api_alerts_read_all():
        now = _stamp(datetime.now())
        db._execute(f"UPDATE alerts SET read_at = ? WHERE {_OPEN} AND read_at = ''", (now, now))
        for asked in shared_debts.as_alerts():
            if not asked["read"]:
                shared_debts.mark_alert(asked["id"], read_at=int(time.time()))
        return jsonify({"ok": True})

    @app.route("/api/alerts/<int:alert_id>/snooze", methods=["POST"])
    @json_errors
    def api_alerts_snooze(alert_id):
        """Hide it for some days (0 = show it again). It comes back unread if still true."""
        days = json_body().get("days")
        if isinstance(days, bool) or not isinstance(days, int) or not 0 <= days <= 31:
            raise InputError("Choose up to 31 days")
        if shared_debts.mark_alert(alert_id, quiet_until=int(time.time()) + days * 86400 if days else 0, read_at=None, told_at=None):
            return jsonify({"ok": True})
        alert_or_error(alert_id)
        until = _stamp(datetime.now() + timedelta(days=days)) if days else ""
        db._execute("UPDATE alerts SET snoozed_until = ?, read_at = '', notified_at = '' WHERE id = ?", (until, alert_id))
        return jsonify({"ok": True})

    @app.route("/api/alerts/limits", methods=["POST"])
    @json_errors
    def api_alerts_limit_add():
        f = limit_fields(json_body(), None)
        if db._execute("SELECT 1 FROM alert_limits WHERE kind = ? AND target = ? AND period = ?",
                       (f["kind"], f["target"], f["period"]), fetch="one"):
            raise InputError("You already have this limit. Change that one instead.")
        limit_id = db._execute("INSERT INTO alert_limits (kind, target, period, amount, warn_at, is_on, created_at)"
                               " VALUES (?, ?, ?, ?, ?, ?, ?)",
                               (f["kind"], f["target"], f["period"], f["amount"], f["warn_at"], f.get("is_on", 1),
                                _stamp(datetime.now())))
        return jsonify({"ok": True, "id": limit_id})

    @app.route("/api/alerts/limits/<int:limit_id>", methods=["PUT"])
    @json_errors
    def api_alerts_limit_update(limit_id):
        old = db._execute("SELECT * FROM alert_limits WHERE id = ?", (limit_id,), fetch="one")
        if old is None:
            raise InputError("That limit isn't there any more")
        f = limit_fields(json_body(), dict(old))
        f.pop("kind")
        if f:
            db._execute(f"UPDATE alert_limits SET {', '.join(f'{k} = ?' for k in f)} WHERE id = ?", (*f.values(), limit_id))
        return jsonify({"ok": True})

    @app.route("/api/alerts/limits/<int:limit_id>", methods=["DELETE"])
    def api_alerts_limit_delete(limit_id):
        db._execute("DELETE FROM alert_limits WHERE id = ?", (limit_id,))
        return jsonify({"ok": True})

    @app.route("/api/alerts/prefs", methods=["POST"])
    @json_errors
    def api_alerts_prefs():
        new = {}
        for key, value in json_body().items():
            if key == "due_days":
                if isinstance(value, bool) or not isinstance(value, int) or not 1 <= value <= 14:
                    raise InputError("Choose from 1 to 14 days")
            elif key not in DEFAULT_PREFS or not isinstance(value, bool):
                raise InputError("Unknown setting")
            new[key] = value
        db.set_setting(PREFS_SETTING, json.dumps({**prefs(db), **new}))
        return jsonify({"ok": True})

    @app.route("/api/alerts/suggestions/dismiss", methods=["POST"])
    @json_errors
    def api_alerts_suggestion():
        key = parse_text(json_body().get("key"), 120, "suggestion", required=True)
        try:
            old = json.loads(db.get_setting(DISMISSED_SETTING, "") or "[]")
        except ValueError:
            old = []
        db.set_setting(DISMISSED_SETTING, json.dumps(list(dict.fromkeys([*old, key]))[-100:]))
        return jsonify({"ok": True})

    def purchase(data: dict) -> tuple[float, str]:
        category = data.get("category")
        if category not in [c["name"] for c in spending.choices(db)]:
            raise InputError("Choose a category")
        return parse_amount(data.get("amount")), category

    @app.route("/api/alerts/can-buy", methods=["POST"])
    @json_errors
    def api_alerts_can_buy():
        snap, asked = Snap(db._get_current_object()), purchase(json_body())
        if snap.unsure:
            raise InputError("Confirm your waiting bank messages first. Until then your balance isn't known.")
        return jsonify({"ok": True, **can_buy(snap, *asked)})

    @app.route("/api/alerts/waits", methods=["POST"])
    @json_errors
    def api_alerts_wait():
        data = json_body()
        amount, category = purchase(data)
        what, now = parse_text(data.get("what"), 80, "name") or category, datetime.now()
        wait_id = db._execute("INSERT INTO purchase_waits (what, amount, category, created_at, remind_at) VALUES (?, ?, ?, ?, ?)",
                              (what, amount, category, _stamp(now), _stamp(now + timedelta(hours=WAIT_HOURS))))
        return jsonify({"ok": True, "id": wait_id})

    @app.route("/api/alerts/waits/<int:wait_id>", methods=["POST"])
    @json_errors
    def api_alerts_wait_decide(wait_id):
        """The user decided. This records no spending: the purchase does that itself."""
        status = json_body().get("status")
        if status not in ("bought", "skipped"):
            raise InputError("Choose bought or skipped")
        if not db._execute("SELECT 1 FROM purchase_waits WHERE id = ? AND status = 'waiting'", (wait_id,), fetch="one"):
            raise InputError("That one is already decided")
        db._execute("UPDATE purchase_waits SET status = ?, decided_at = ? WHERE id = ?",
                    (status, _stamp(datetime.now()), wait_id))
        return jsonify({"ok": True})
