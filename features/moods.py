"""Dashboard moods: five arrangements of the same true figures.

A mood decides order, emphasis and wording. It never has a figure of its own: every number
here comes from get_discretionary_balance(), get_disc_breakdown() and the modules that own
the rest, so switching moods can't change what the user has.

"You can enjoy EGP X" is the one derived figure. It starts at Free to spend and only ever
takes money away: everything the app knows about that Free to spend doesn't count yet.
So it is never above Free to spend and never below zero, and its lines add up.

The choice belongs to the person, not the database: table dashboard_moods in auth.db.
"""
import json
import logging
import math
from datetime import timedelta

from flask import g, jsonify

import categories
import db_manager
from db_manager import next_period, prev_period
from features import banks, goals, loans
from vault import sqlite3
from money_words import CUR

log = logging.getLogger(__name__)
STRICT = False   # tests: let errors through

# In an order list, everything after FOLD sits folded under "Everything else".
FOLD = "fold"
BLOCKS = {
    "bills": "Bills to finish",
    "enjoy": "What you can enjoy",
    "debt": "What you owe",
    "free": "Your wallet",
    "where": "Where your money is",
    "cycle": "This cycle",
    "installments": "Installments",
    "goals": "Goals",
    "people": "People",
    "links": "More pages",
}


def _preset(shown: str, folded: str = "") -> dict:
    order = [*shown.split(), FOLD, *folded.split()]
    hidden = [key for key in BLOCKS if key not in order]   # there to be turned on
    return {"order": order + hidden, "hidden": hidden}


MOODS = [
    {"key": "bills", "name": "Bills first", "line": "Finish what's due, one by one. Free money comes after.",
     "preset": _preset("bills free where", "cycle installments people goals links")},
    {"key": "calm", "name": "Calm", "line": "One number and one sentence. The rest is folded away.",
     "preset": _preset("free", "where bills cycle installments people goals links")},
    {"key": "enjoy", "name": "Enjoy", "line": "What you can spend on yourself today, and the treat you planned.",
     "preset": _preset("enjoy where goals", "free bills cycle installments people links")},
    {"key": "debt", "name": "Debt-free", "line": "What you owe, riba first, and when it ends.",
     "preset": _preset("debt free where", "bills installments people cycle goals links")},
    {"key": "full", "name": "Full map", "line": "Everything on one page.",
     "preset": _preset("free bills where cycle installments goals people links")},
]
_BY_KEY = {m["key"]: m for m in MOODS}
FOR_EXISTING, FOR_NEW = "full", "bills"

_helpers = None   # app.py's shared functions, set by register()


# ── the person's choice (auth.db) ────────────────────────────────────────────

def _create_table(auth) -> None:
    """People who are here when the table is made keep the dashboard they know; anyone
    without a row later on is new and gets asked."""
    if auth._execute("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'dashboard_moods'", fetch="one"):
        return
    with auth._transaction() as conn:
        conn.execute("""CREATE TABLE IF NOT EXISTS dashboard_moods (
            user_id     INTEGER PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
            mood        TEXT NOT NULL,
            layout_json TEXT NOT NULL DEFAULT '{}'      -- {mood: {"order": [...], "hidden": [...]}}
        )""")
        conn.execute("INSERT OR IGNORE INTO dashboard_moods (user_id, mood) SELECT id, ? FROM users", (FOR_EXISTING,))


def _clean_layout(stored, preset: dict) -> dict:
    """A stored arrangement that still fits today's blocks: unknown ones are dropped, new
    ones are added hidden or not, as the preset has them."""
    if not isinstance(stored, dict) or not isinstance(stored.get("order"), list):
        return {**preset, "own": False}
    hidden = stored.get("hidden") if isinstance(stored.get("hidden"), list) else []
    # The accounts had blocks of their own until 2027-01-02. They are in the wallet now, so whoever showed them keeps it in sight.
    if any(k in stored["order"] and k not in hidden for k in ("hand", "cards")):
        hidden = [k for k in hidden if k != "free"]
    known = [FOLD, *BLOCKS]
    order = [k for k in dict.fromkeys(k for k in stored["order"] if isinstance(k, str)) if k in known]
    missing = [k for k in preset["order"] if k not in order]
    return {"order": order + missing, "own": True,
            "hidden": [k for k in BLOCKS if k in hidden or k in missing and k in preset["hidden"]]}


def state(auth, user_id: int) -> dict:
    """What the page needs: {mood, chosen, moods: [{key, name, line, order, hidden, own}], blocks}."""
    row = auth._execute("SELECT mood, layout_json FROM dashboard_moods WHERE user_id = ?", (user_id,), fetch="one")
    try:
        stored = json.loads(row["layout_json"]) if row else {}
    except ValueError:
        stored = {}
    stored = stored if isinstance(stored, dict) else {}
    chosen = bool(row and row["mood"] in _BY_KEY)
    return {"mood": row["mood"] if chosen else FOR_NEW, "chosen": chosen, "blocks": BLOCKS,
            "moods": [{"key": m["key"], "name": m["name"],
                       "line": m["line"] if loans.riba_view() else m["line"].replace("riba first", "the costliest first"),
                       **_clean_layout(stored.get(m["key"]), m["preset"])} for m in MOODS]}


def _save(auth, user_id: int, mood: str | None = None, layout: tuple | None = None) -> None:
    """*layout* is (mood, arrangement or None for the preset). Arranging a mood is choosing it."""
    with auth._transaction() as conn:
        row = conn.execute("SELECT * FROM dashboard_moods WHERE user_id = ?", (user_id,)).fetchone()
        try:
            stored = json.loads(row["layout_json"]) if row else {}
        except ValueError:
            stored = {}
        stored = stored if isinstance(stored, dict) else {}
        if layout:
            stored.pop(layout[0], None)
            if layout[1]:
                stored[layout[0]] = layout[1]
        conn.execute("INSERT INTO dashboard_moods (user_id, mood, layout_json) VALUES (?, ?, ?)"
                     " ON CONFLICT(user_id) DO UPDATE SET mood = excluded.mood, layout_json = excluded.layout_json",
                     (user_id, mood or (row["mood"] if row else layout[0]), json.dumps(stored)))


# ── the figures ──────────────────────────────────────────────────────────────

def _egp(n: float) -> str:
    return f"{'−' if n <= -0.005 else ''}{CUR} {abs(n):,.2f}".removesuffix(".00")


def _day(d) -> str:
    return f"{d:%a} {d.day} {d:%b}"


def _day_in(period: str, day: int):
    year, month = int(period[:4]), int(period[5:7])
    return db_manager.date(year, month, min(max(int(day or 1), 1), db_manager.calendar.monthrange(year, month)[1]))


def _months_between(earlier: str, later: str) -> int:
    return (int(later[:4]) - int(earlier[:4])) * 12 + int(later[5:7]) - int(earlier[5:7])


def _plural(n: int, one: str, many: str) -> str:
    return f"{n} {one if n == 1 else many}"


class Facts:
    """One reading of the database, shared by every block below."""

    def __init__(self, db, disc: dict, breakdown: dict):
        self.db, self.disc, self.breakdown = db, disc, breakdown
        self.today = db_manager.date.today()
        self.period = db.get_budget_period()
        self.plan = _helpers.next_month_plan()
        period = self.plan["period"]
        self.next_pay = _helpers.scheduled_pay_date(period)
        while self.next_pay <= self.today:
            period = next_period(period)
            self.next_pay = _helpers.scheduled_pay_date(period)
        self.days = (self.next_pay - self.today).days
        # In the main currency; an account without a rate yet has no figure, so it is left out.
        self.banks = [{**a, "balance": round(db.get_account_balance(a) * rate, 2), "rate": rate,
                       "min_balance": round((a.get("min_balance") or 0) * rate, 2)}
                      for a in db.get_accounts("bank") if (rate := db.account_rate(a))]
        self.cards = [db.get_card_state(c) for c in db.get_accounts("card")]
        self.plans = [dict(r) for r in db.get_all_installments()
                      if r["status"] == "active" and r["remaining_months"] > 0]
        self.loans = loans.summary(db)
        self.debts = [v for v in self.loans["loans"] if v["status"] == "active"]
        people = [float(p["balance"]) for p in db.get_all_person_balances(include_archived=True)]
        self.owed_to_me = round(sum(b for b in people if b > 0.005), 2)
        self.i_owe = round(-sum(b for b in people if b < -0.005), 2)


def _bills(f: Facts) -> dict:
    """What Free to spend has already set aside, in the order to finish it. The items less
    any card credit are exactly the breakdown's to_pay total."""
    items, names = [], {}

    def add(kind, amount, name, rank, href, due=None, **more):
        if amount > 0.004:
            items.append({"kind": kind, "name": name, "amount": round(amount, 2), "href": href, "rank": rank,
                          "due": due.isoformat() if due else "", "overdue": bool(due and due < f.today), **more})
    rows = f.db.get_all_budget_items()
    done = 0
    for r in rows:
        total = round(float(r["amount"]), 2)
        paid = total if r["is_checked"] else round(min(float(r["paid_amount"] or 0), total), 2)
        done += paid >= total
        need = names.setdefault(r["category"], categories.need_of(r["category"], f.db))
        add("budget", total - paid, r["description"] or r["category"], {"need": 1, "save": 3}.get(need, 4), "/budget",
            _day_in(f.period, r["billing_day"]) if r["billing_day"] else None,
            id=r["id"], need=need, paid=paid, total=total)
    for r in f.db.get_this_month_installments():
        add("installment", float(r["monthly_amount"]), r["product"], 1, "/installments",
            _day_in(f.period, r["payment_day"]), id=r["id"])
    due = {v["id"]: v["due_date"] for v in f.debts}
    for r in f.breakdown["to_pay"]["loans"]:
        day = due.get(r["id"])
        add("loan", r["amount"], r["name"], 1, "/loans", db_manager.date.fromisoformat(day) if day else None, id=r["id"])
    for c in f.cards:
        add("card", c["statement_owed"], f"{c['name']} statement", 0, f"/credit-card?card={c['id']}",
            closes=c["next_cutoff"])
    add("donation", f.breakdown["to_pay"]["donation"], "Donation", 2, "/donations")
    items.sort(key=lambda i: (i["due"] or "9999", i["rank"], i["amount"], i["name"]))
    credit = round(-sum(min(c["statement_owed"], 0) for c in f.cards), 2)
    # Where the money at hand runs out, paying in this order.
    left = f.disc["bank_total"] + f.disc["cash_balance"]
    for item in items:
        item["covered"] = left >= item["amount"] - 0.005
        left -= item["amount"]
        del item["rank"]
    return {"items": items, "total": f.breakdown["to_pay"]["total"], "credit": credit, "count": len(rows), "done": done}


def _missed(f: Facts) -> list[dict]:
    """Earlier months with no payment recorded. Free to spend counts one month of each debt,
    so these are on top of it: {name, months, amount, href}."""
    out = []
    for v in f.debts:
        if v["missed"] and v["kind"] not in loans.ALREADY_IN_DISC:
            amount = min(len(v["missed"]) * (v["payment"] + v["monthly_fee"]), max(v["owed"] - v["due"], 0))
            out.append({"name": v["name"], "months": len(v["missed"]), "amount": round(amount, 2), "href": "/loans",
                        "key": f"missed-loan:{v['id']}"})
    before = prev_period(f.period)
    for p in f.plans:
        if p["is_cc_installment"] or not p["last_paid_month"] or p["last_paid_month"] >= before:
            continue
        months = _months_between(p["last_paid_month"], before)
        amount = min(months, max(p["remaining_months"] - 1, 0)) * float(p["monthly_amount"])
        out.append({"name": p["product"], "months": months, "amount": round(amount, 2), "href": "/installments",
                    "key": f"missed-installment:{p['id']}"})
    return out


def _attention(f: Facts, bills: dict, missed: list[dict]) -> list[dict]:
    """Shown on top in every mood, and can't be hidden. A month that is short isn't
    here: the wallet itself says it, with its red icon to next month."""
    rows = []
    late = [i for i in bills["items"] if i["overdue"]]
    if late:
        names = ", ".join(i["name"] for i in late[:3]) + (f" and {len(late) - 3} more" if len(late) > 3 else "")
        rows.append({"level": "warn", "title": f"{_plural(len(late), 'payment is', 'payments are')} late: "
                                              f"{_egp(sum(i['amount'] for i in late))}",
                     "text": f"{names}. Already paid? Mark it, so the figures are right.", "href": late[0]["href"]})
    for m in missed:
        rows.append({"level": "bad", "title": f"{m['name']}: {_plural(m['months'], 'earlier month has', 'earlier months have')} no payment",
                     "text": "If you paid, record it. If not, talk to them early.", "href": m["href"]})
    for low in banks.low_balances(f.db):
        rows.append({"level": "bad", "title": f"{low['name']} is under the bank's minimum", "text": low["text"],
                     "href": "/accounts"})
    return rows


def _told(f: Facts, bills: dict, missed: list[dict]) -> tuple[list[str], int]:
    """Titles of open alerts that _attention() already says, so the page doesn't say them
    twice, and how many of those are unread."""
    keys = [f"{i['kind']}:{i['id']}" for i in bills["items"] if i["overdue"]] + [m["key"] for m in missed] \
        + [f"minimum:{low['account_id']}" for low in banks.low_balances(f.db)]
    if not keys:
        return [], 0
    try:
        rows = f.db._execute(f"SELECT title, read_at FROM alerts WHERE resolved_at = '' AND key IN ({','.join('?' * len(keys))})",
                             tuple(keys), fetch="all")
    except sqlite3.OperationalError:   # features/alerts.py isn't installed
        return [], 0
    return [r["title"] for r in rows], sum(not r["read_at"] for r in rows)


# ── "You can enjoy" ──────────────────────────────────────────────────────────

def _limits(db) -> list[dict]:
    """The user's own limits (features/alerts.py keeps them), or none without that module."""
    try:
        return [dict(r) for r in db._execute("SELECT * FROM alert_limits WHERE is_on = 1", fetch="all")]
    except sqlite3.OperationalError:
        return []


def _due_by_pay_day(goal: dict, f: Facts) -> float:
    """What a dated goal should still get before the next pay day, to be ready on its day at
    an even pace. Nothing when it is ahead of that pace; all of it when its day comes first."""
    cost, saved = round(goal["cost"] or 0, 2), round(goal["saved_amount"] or 0, 2)
    if not goal["planned_date"] or cost <= saved:
        return 0.0
    due = db_manager.date.fromisoformat(goal["planned_date"])
    if due <= f.next_pay:
        return round(cost - saved, 2)
    start = db_manager.date.fromisoformat(goal["plan_from"]) if goal["plan_from"] else f.today
    from_saved = goal["plan_from_saved"] or 0
    pace = from_saved + (cost - from_saved) * (f.next_pay - start).days / max((due - start).days, 1)
    return round(min(max(pace - saved, 0), cost - saved), 2)


def _kept_back(f: Facts, missed: list[dict], treat: dict | None) -> list[dict]:
    """Everything Free to spend doesn't know yet: {key, label, note, amount}."""
    out = []

    def add(key, label, amount, note=""):
        if amount > 0.004:
            out.append({"key": key, "label": label, "note": note, "amount": round(amount, 2)})

    add("owed", "Money people owe you", f.owed_to_me, "It isn't in your hands yet")
    credit = [c for c in f.cards if c["statement_owed"] < 0]
    add("credit", "Credit on your card", -sum(c["statement_owed"] for c in credit), "It can only be spent with that card")
    dated = [(g_, _due_by_pay_day(g_, f)) for g_ in goals._goals(f.db)
             if not g_["is_acquired"]]
    mine = next((share for g_, share in dated if treat and g_["goal_type"] == "treat" and g_["planned_date"]
                 and (g_["item_name"], g_["planned_date"]) == (treat["name"], treat["planned_date"])), 0)
    add("treat", f"To set aside for {treat['name']}" if treat else "", mine, "Its share until pay day, so it's ready on time")
    add("goals", "To set aside for your other dated goals", sum(s for _, s in dated) - mine, "Their share until pay day")
    held = [c for c in f.cards if c["held_installments_total"] > 0]
    add("held", "Next card bill, waiting for pay day", sum(c["held_installments_total"] for c in held),
        ", ".join(c["name"] for c in held))
    uncounted = [(v, min(v["month_interest"], v["due"]) if v["kind"] in loans.ALREADY_IN_DISC else v["due"])
                 for v in f.debts if not v["in_disc"]]
    add("loans", "Loan payments you left out of Free to spend", sum(a for _, a in uncounted),
        ", ".join(v["name"] for v, a in uncounted if a > 0))
    add("missed", "Earlier payments with no record", sum(m["amount"] for m in missed),
        ", ".join(m["name"] for m in missed))
    fees = [x for x in banks.expected_fees(f.db, f.today)
            if not x["in_budget"] and x["expected_by"] and x["expected_by"] <= f.next_pay.isoformat()]
    add("fees", "Bank fees expected before pay day", sum(x["amount"] for x in fees),
        ", ".join(sorted({x["account"] for x in fees})))

    # The next paycheck should carry next month alone. If the plan says it can't, keep the difference.
    planned = [i for i in f.plan["items"] if i["is_included"]]
    if planned and f.plan["expected"] > 0:
        gap = f.plan["items_total"] + f.plan["installments_total"] + f.plan["loans_total"] \
            - (f.plan["new_disc"] + f.plan["expenses_needed"])      # that sum is the paycheck's expenses share
        add("next_month", "Next month needs more than its paycheck",
            gap - sum(c["held_installments_total"] for c in held), "From your next month plan")

    # Money that has to stay: one pile can serve both the banks' minimums and the user's limits.
    limits = _limits(f.db)
    floors = {(lim["kind"], str(lim["target"])): lim["amount"] for lim in limits}
    # An account already under its minimum can only hold back what is in it, not other banks' money.
    held_there = {a["id"]: max(min(a.get("min_balance") or 0, a["balance"]), 0) for a in f.banks}
    minimum = sum(held_there.values())
    mine = sum(max(held_there[a["id"]], floors.get(("bank_below", str(a["id"])), 0) * a["rate"]) for a in f.banks)
    mine = max(mine + floors.get(("cash_below", ""), 0), floors.get(("free_below", ""), 0))
    add("minimum", "Your banks' minimum balance", minimum, "It has to stay in the account")
    add("limits", "Your own limits", mine - minimum, "You asked to keep at least this much")
    return out


def _enjoyed_today(f: Facts) -> float:
    """Wants bought today that nobody planned: bills, loan costs and goals are left out."""
    row = f.db._execute("""
        SELECT SUM(CASE WHEN direction = 'refund' THEN -amount ELSE amount END) AS t FROM spending s
        WHERE day = ? AND need = 'want' AND source NOT IN ('budget', 'loan') AND ref_kind != 'goal'
          AND NOT EXISTS (SELECT 1 FROM spending_links l WHERE l.parent_kind = s.ref_kind
                          AND l.parent_ref = s.ref_id AND l.child_kind IN ('budget', 'budget_item'))""",
                        (f.today.isoformat(),), fetch="one")
    return round(max(row["t"] or 0, 0), 2)


def _wants_limit(f: Facts, spent_today: float) -> dict | None:
    """The user's tightest limit on wants as money a day: {amount, left, end, per_day}."""
    try:
        from features import alerts, spending
    except ImportError:
        return None
    found = []
    for lim in _limits(f.db):
        if lim["kind"] != "wants_spend":
            continue
        start, end = alerts.span(f.db, lim["period"], f.today)
        used = max(spending.totals(f.db, start, end)["by_need"].get("want", 0), 0)
        left = round(max(lim["amount"] - used, 0), 2)
        found.append({"amount": lim["amount"], "left": left, "end": end,
                      "per_day": (left + min(spent_today, used)) / max((end - f.today).days + 1, 1)})
    return min(found, key=lambda x: x["per_day"], default=None)


_NEXT_STEP = {   # what frees the most, by what holds the most back
    "owed": ("Asking for what people owe you would help the most.", "Open debts", "/debts"),
    "credit": ("That credit pays for what you buy with the card next.", "See the card", "/credit-card"),
    "treat": ("A later date for your treat would need less each month.", "Open goals", "/bucket-list"),
    "goals": ("A later date for one of your goals would need less each month.", "Open goals", "/bucket-list"),
    "held": ("Nothing to do: that card bill is what your next paycheck is for.", "See the card", "/credit-card"),
    "loans": ("Pay that month's loan first. After it, this figure is truly yours.", "Open loans", "/loans"),
    "missed": ("If those months are paid, record them. If not, talk to the lender early.", "Open loans", "/loans"),
    "fees": ("Check your bank's fees: some can be avoided.", "Open accounts", "/accounts"),
    "next_month": ("Look at next month's plan and see what can move.", "Plan next month", "/next-month"),
    "minimum": ("That money has to stay in the bank, so wait for pay day.", "Open accounts", "/accounts"),
    "limits": ("You set those limits. You can wait for pay day, or change them.", "Open alerts", "/alerts"),
}


def _enjoy(f: Facts, bills: dict, missed: list[dict]) -> dict:
    treat = goals.next_treat(f.db)
    disc = f.breakdown["disc"]
    kept = _kept_back(f, missed, treat)
    pool_raw = round(disc - sum(k["amount"] for k in kept), 2)
    pool = max(pool_raw, 0.0)
    spent = _enjoyed_today(f)
    share = (pool + spent) / f.days                     # today counts from this morning
    limit = _wants_limit(f, spent)
    capped = bool(limit and limit["per_day"] < share)
    rate = limit["per_day"] if capped else share
    today = float(max(math.floor(min(rate - spent, pool) + 1e-6), 0))    # whole pounds, rounded down

    have = f.breakdown["have"]
    empty = not (have["banks"] and any(abs(b["amount"]) > 0.004 for b in have["banks"]) or have["cash"]
                 or have["people_net"] or bills["items"])
    changes, step = f.next_pay, None
    if empty:
        name, changes = "empty", None
        text = "Add what is in your bank and your wallet, and this becomes a real figure."
        step = {"text": "", "label": "Add your bank", "href": "/accounts"}
    elif today > 0:
        name = "ok"
        if capped:
            text = f"You allowed yourself {_egp(limit['left'])} more for wants until {_day(limit['end'])}. This is today's share."
        elif f.days > 1:
            text = f"That's today's share of {_egp(pool)}, which has to last until pay day."
        else:
            text = "Tomorrow is pay day, so this is all that's left. Whatever you don't use stays yours."
    elif disc < 0:
        name = "short"
        text = f"That's all right. This month's payments need {_egp(-disc)} more than you have."
        wants = [i for i in bills["items"] if i.get("need") == "want"]
        if wants:
            big = max(wants, key=lambda i: i["amount"])
            step = {"text": f"Moving {big['name']} ({_egp(big['amount'])}) to another month would help the most.",
                    "label": "Open budget", "href": "/budget"}
        elif f.owed_to_me:
            step = {"text": f"People owe you {_egp(f.owed_to_me)}. Asking for it would help the most.",
                    "label": "Open debts", "href": "/debts"}
        else:
            step = {"text": "Plan next month now, so its paycheck covers this first.", "label": "Plan next month",
                    "href": "/next-month"}
    elif capped and spent == 0:
        name, changes = "limit", limit["end"] + timedelta(days=1)
        text = f"You have used the {_egp(limit['amount'])} you allowed yourself for wants." if limit["left"] < 0.005 \
            else f"Only {_egp(limit['left'])} is left of the {_egp(limit['amount'])} you allowed yourself for wants."
        step = {"text": "It starts again by itself. Planned things are not affected.", "label": "See your limits",
                "href": "/alerts"}
    elif spent > 0 and pool >= 1 and f.days > 1 and rate <= spent + 1:
        name, changes = "used", f.today + timedelta(days=1)
        text = f"You enjoyed {_egp(spent)} today, and " + (
            f"the {_egp(limit['amount'])} you allowed yourself for wants is used up."
            if capped and limit["left"] < 0.005 else "that was today's share.")
        if capped:
            changes = limit["end"] + timedelta(days=1) if limit["left"] <= 0 or limit["end"] <= f.today else changes
        else:
            nxt = math.floor(pool / (f.days - 1))
            text += f" From tomorrow it's about {_egp(nxt)} a day." if nxt >= 1 else ""
    else:
        name = "tight"
        biggest = max(kept, key=lambda k: k["amount"], default=None)
        if pool >= 1:
            text = f"Only {_egp(pool)} is free until {_day(f.next_pay)}, so keep it for something you'll really like."
        elif disc > 0 and biggest:
            text = f"That's all right. Your free {_egp(disc)} already has a job: {_lower(biggest['label'])}."
        else:
            text = "Everything due this month is set aside, and nothing is left over yet."
        if biggest:
            step = dict(zip(("text", "label", "href"), _NEXT_STEP[biggest["key"]]))
            if biggest["key"] == "missed":
                step.update(label="Open it", href=missed[0]["href"])
        else:
            step = {"text": "", "label": "Plan next month", "href": "/next-month"}

    return {
        "state": name, "today": today, "pool": pool, "text": text, "step": step,
        "changes_on": changes.isoformat() if changes else "",
        "days": f.days, "next_pay": f.next_pay.isoformat(), "pay_day_set": bool(f.db.get_setting("pay_day", "")),
        # The working: start − kept = pool_raw, then pool ÷ days − already enjoyed = today.
        "how": {"start": disc, "kept": kept, "pool_raw": pool_raw, "share": round(share, 2), "spent_today": spent,
                "limit": {"amount": limit["amount"], "left": limit["left"], "end": limit["end"].isoformat(),
                          "per_day": round(limit["per_day"], 2)} if capped else None},
        "treat": treat,
    }


def _lower(label: str) -> str:
    return label[0].lower() + label[1:]


# ── debts and places ─────────────────────────────────────────────────────────

def _debt(f: Facts) -> dict:
    """Everything owed, riba-bearing debts first. "riba" is only said of debts the Loans page
    says it of; a card or an overdraft tracked there as well is listed once."""
    rows = []
    way_out = None
    if f.debts:
        extra = float(f.db.get_setting("loans_extra", "0") or 0)
        way_out = loans._plan(f.db, extra, loans._setting(f.db, "loans_strategy", "avalanche"),
                              loans._setting(f.db, "loans_riba_first", "1") == "1")
    ends = {o["id"]: o["ends"] for o in way_out["order"]} if way_out else {}
    for v in f.debts:
        rows.append({"name": v["name"], "owed": v["owed"], "riba": v["riba"], "interest": v["interest"], "kind": v["kind_label"], "href": "/loans",
                     "ends": ends.get(v["id"]), "progress": v["progress"], "monthly": v["payment"] + v["monthly_fee"]})
    tracked_cards = [v for v in f.debts if v["kind"] == "card"]
    for c in f.cards:
        if c["raw_outstanding"] <= 0.004 or any(v["card_id"] == c["id"] or not v["card_id"] and len(f.cards) == 1
                                                for v in tracked_cards):
            continue
        months = [db_manager.cc_last_statement_period(p["start_date"], p["months"], c["cutoff_day"])
                  for p in f.plans if p["is_cc_installment"] and (f.db.get_installment_card(p) or {}).get("id") == c["id"]]
        rows.append({"name": c["name"], "owed": c["raw_outstanding"], "riba": False, "href": f"/credit-card?card={c['id']}",
                     "kind": "Card, its installments included" if c["amount_on_hold"] > 0 else "Card",
                     "ends": max([*months, f.today.strftime("%Y-%m")]) if months else None, "progress": None, "monthly": None})
    for p in f.plans:
        if p["is_cc_installment"]:
            continue
        rows.append({"name": p["product"], "owed": round(p["remaining_months"] * float(p["monthly_amount"]), 2),
                     "riba": False, "kind": "Installments", "href": "/installments",
                     "ends": _ahead(f.period, p["remaining_months"] - (1 if p["last_paid_month"] < f.period else 0)),
                     "progress": _percent(p["months"] - p["remaining_months"], p["months"]),
                     "monthly": round(float(p["monthly_amount"]), 2)})
    if not any(v["kind"] == "overdraft" for v in f.debts):
        for a in f.banks:
            if a["balance"] < -0.004:
                rows.append({"name": a["name"], "owed": -a["balance"], "riba": False, "kind": "Overdrawn account",
                             "href": "/accounts", "ends": None, "progress": None, "monthly": None})
    if f.i_owe:
        rows.append({"name": "People", "owed": f.i_owe, "riba": False, "kind": "From your debts list", "href": "/debts",
                     "ends": None, "progress": None, "monthly": None})
    rows.sort(key=lambda r: (not r["riba"], r["ends"] or "9999", r["owed"]))
    dated = sorted((r for r in rows if r["ends"]), key=lambda r: (r["ends"], r["owed"]))
    never = [v["name"] for v in f.debts if ends.get(v["id"]) is None]
    last = dated[-1]["ends"] if dated and not never else None
    return {
        "rows": rows, "total": round(sum(r["owed"] for r in rows), 2),
        "riba_owed": round(sum(r["owed"] for r in rows if r.get("interest")), 2),
        "next_payoff": {"name": dated[0]["name"], "ends": dated[0]["ends"]} if dated else None,
        "ends": last, "months_left": _months_between(f.today.strftime("%Y-%m"), last) + 1 if last else None,
        "never": never, "undated": [r["name"] for r in rows if not r["ends"] and r["name"] not in never
                                      and not r["kind"].startswith("Card")],   # a card is due on its statement
        "step": way_out["next_step"] if way_out else None,
    }


def _ahead(period: str, months: int) -> str:
    for _ in range(max(months, 0)):
        period = next_period(period)
    return period


def _percent(part: float, whole: float) -> float:
    return round(min(max(part / whole, 0), 1) * 100, 1) if whole else 0.0


def _where(f: Facts) -> dict:
    """Places money is in, and what it is promised to. banks + cash + owed − owing − bills
    is Free to spend; savings are kept apart from it."""
    # Savings accounts that Free to spend leaves out are savings, whatever bank keeps them.
    apart = [a for a in f.banks if not f.db.counts_in_free(a)]
    savings = round(f.db.get_latest_savings_balance() + sum(a["balance"] for a in apart), 2)
    return {"banks": f.disc["bank_total"], "bank_names": [a["name"] for a in f.banks if f.db.counts_in_free(a)], "cash": f.disc["cash_balance"],
            "savings": savings, "for_goals": goals.earmarked(f.db), "owed_to_you": f.owed_to_me,
            "you_owe": f.i_owe, "bills": f.breakdown["to_pay"]["total"], "free": f.breakdown["disc"]}


def figures(db, disc: dict, breakdown: dict) -> dict | None:
    """What the mood blocks show, for /api/dashboard. None if it can't be worked out: the
    rest of the dashboard must still open."""
    try:
        return _figures(Facts(db, disc, breakdown))
    except Exception:
        if STRICT:
            raise
        log.exception("Dashboard moods failed")
        return None


def safe_until_pay_day(db, disc: dict) -> float | None:
    """The part of Free to spend that isn't meant for anything yet, as "You can enjoy" has it:
    "Can I buy this?" must not call more than this an easy yes."""
    try:
        f = Facts(db, disc, db.get_disc_breakdown())
        kept = _kept_back(f, _missed(f), goals.next_treat(db))
        return round(max(f.breakdown["disc"] - sum(k["amount"] for k in kept), 0), 2)
    except Exception:
        if STRICT:
            raise
        log.exception("The safe part of Free to spend failed")
        return None


def _figures(f: Facts) -> dict:
    bills, missed = _bills(f), _missed(f)
    told, told_unread = _told(f, bills, missed)
    return {"attention": _attention(f, bills, missed), "told": told, "told_unread": told_unread, "bills": bills,
            "enjoy": _enjoy(f, bills, missed),
            "debt": _debt(f), "where": _where(f)}


# ── routes ───────────────────────────────────────────────────────────────────

def register(app, ctx) -> None:
    global _helpers
    _helpers = ctx.helpers
    auth, InputError = ctx.auth, ctx.helpers.InputError
    _create_table(auth)

    @app.context_processor
    def inject_moods():
        user = g.get("user")
        return {"mood_state": state(auth, user["id"]) if user else None}

    def known(mood) -> str:
        if not isinstance(mood, str) or mood not in _BY_KEY:
            raise InputError("Choose one of the five views")
        return mood

    # Under /api/account: the choice is the person's, with or without an open database.
    @app.route("/api/account/moods")
    def api_moods():
        return jsonify(state(auth, g.user["id"]))

    @app.route("/api/account/moods", methods=["POST"])
    def api_moods_choose():
        _save(auth, g.user["id"], mood=known(ctx.helpers.body().get("mood")))
        return jsonify({"ok": True, **state(auth, g.user["id"])})

    @app.route("/api/account/moods/<mood>/layout", methods=["PUT"])
    def api_moods_arrange(mood):
        known(mood)
        data = ctx.helpers.body()
        order, hidden = data.get("order"), data.get("hidden")
        everything = {FOLD, *BLOCKS}
        if not isinstance(order, list) or not all(isinstance(k, str) for k in order) \
                or len(order) != len(everything) or set(order) != everything:
            raise InputError("The order must name every block once")
        if not isinstance(hidden, list) or not all(isinstance(k, str) and k in BLOCKS for k in hidden):
            raise InputError("Choose the blocks to hide from the list")
        _save(auth, g.user["id"], layout=(mood, {"order": order, "hidden": sorted(set(hidden))}))
        return jsonify({"ok": True, **state(auth, g.user["id"])})

    @app.route("/api/account/moods/<mood>/layout", methods=["DELETE"])
    def api_moods_reset(mood):
        _save(auth, g.user["id"], layout=(known(mood), None))
        return jsonify({"ok": True, **state(auth, g.user["id"])})
