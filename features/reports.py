"""Reports: what a month or paycheck cycle looked like, and up to three things to do about it.

The figures of a period are insights.facts(); this file compares them with the period before
and with the user's own average, and turns them into advice. No figure is ever guessed: with
too little data a section says so.
"""
import csv
import io
import json
import statistics
from datetime import date

from flask import Response, jsonify, render_template, request

from features import insights, loan_math as lm, loans, spending
from features.insights import _length, _money, _next_day, _num, _rows, group, ratio, within
from features.spending import InputError, json_errors
from money_words import CUR

NAV = ("reports", "/reports", "Reports",
       '<path d="M4 20V4"/><path d="M4 20h16"/><rect x="8" y="12" width="3" height="5" rx="1"/>'
       '<rect x="13" y="8" width="3" height="9" rx="1"/><rect x="18" y="5" width="3" height="12" rx="1"/>')

MAX_ADVICE = 3
HISTORY = 6
TOP_MERCHANTS = 8
NOTICE = 0.10          # a change smaller than a tenth isn't worth advice
SUBSCRIPTION_ACTIVE = {"monthly": 45, "yearly": 400}


def egp(value) -> str:
    return f"{CUR} {value:,.2f}"


def nice_day(day: str) -> str:
    d = date.fromisoformat(day)
    return f"{d.day} {d:%b}"


def label(f: dict) -> str:
    first = date.fromisoformat(f"{f['period']}-01")
    return f"{first:%B %Y}" + (" cycle" if f["kind"] == "cycle" else "")


# ── comparing ────────────────────────────────────────────────────────────────

class View:
    """One chosen period next to the ones before it. An open period is compared with the same
    number of days of the others: half a month against a whole one says nothing."""

    def __init__(self, data, rows: list[dict], f: dict):
        self.data, self.rows, self.f = data, rows, f
        self.items = within(data.spending, f["start_day"], f["end_day"], f["kind"])
        self.day_count = min(_length(f["start_day"], data.today), f["days"]) if f["open"] else None
        before = [r for r in rows if r["period"] < f["period"]]
        self.prev = before[-1] if before and before[-1]["full_period"] else None
        self.past = insights.baseline(rows, f["period"])

    def slice(self, f: dict) -> list[dict]:
        end = f["end_day"]
        if self.day_count:
            end = min(end, _next_day(f["start_day"], self.day_count - 1))
        return within(self.data.spending, f["start_day"], end, f["kind"])

    def compare(self, key: str) -> list[dict]:
        """[{name, amount, count, prev, avg}], the biggest first. prev and avg are None when unknown."""
        now = group(self.items, key)
        prev = group(self.slice(self.prev), key) if self.prev else None
        past = [group(self.slice(f), key) for f in self.past]
        found = list(dict.fromkeys([*now, *(prev or {}), *(k for p in past for k in p)]))
        out = [{"name": k, "amount": now.get(k, 0.0),
                "count": sum(1 for r in self.items if r[key] == k),
                "prev": prev.get(k, 0.0) if prev is not None else None,
                "avg": round(statistics.fmean(p.get(k, 0.0) for p in past), 2) if past else None} for k in found]
        return sorted((r for r in out if r["amount"] or r["prev"] or r["avg"]), key=lambda r: (-r["amount"], r["name"]))

    def total(self) -> dict:
        past = [_money(r["net"] for r in self.slice(f)) for f in self.past]
        return {"amount": self.f["spent"], "prev": _money(r["net"] for r in self.slice(self.prev)) if self.prev else None,
                "avg": round(statistics.fmean(past), 2) if past else None}


def merchants(view: View) -> dict:
    """Shops and services by what they cost. Ticked bills and loan costs aren't shops."""
    found: dict = {}
    for r in view.items:
        if r["source"] in ("budget", "loan") or not (r["merchant_key"] or r["merchant"]):
            continue
        m = found.setdefault(r["merchant_key"] or r["merchant"].lower(),
                             {"name": r["merchant"], "amount": 0.0, "count": 0, "category": r["category"]})
        m["amount"] += r["net"]
        m["count"] += r["direction"] == "out"
        m["name"] = r["merchant"] or m["name"]
    rows = sorted(({**m, "amount": round(m["amount"], 2)} for m in found.values() if m["amount"] > 0),
                  key=lambda m: (-m["amount"], m["name"]))
    return {"rows": rows[:TOP_MERCHANTS], "more": max(len(rows) - TOP_MERCHANTS, 0)}


def subscriptions(data) -> dict:
    """What today's subscriptions cost in a year: the last charge, repeated. Paid yearly or
    monthly is read from the gaps between charges; a single charge is taken as monthly."""
    found: dict = {}
    for r in data.spending:
        if r["is_subscription"] and r["direction"] == "out" and r["day"] <= data.today:
            found.setdefault(r["merchant_key"] or r["merchant"].lower() or r["category"], []).append(r)
    rows = []
    for charges in found.values():
        last = charges[-1]
        days = sorted({r["day"] for r in charges})
        gaps = [_length(a, b) - 1 for a, b in zip(days, days[1:])]
        every = "yearly" if gaps and statistics.median(gaps) > 300 else "monthly"
        if _length(last["day"], data.today) - 1 > SUBSCRIPTION_ACTIVE[every]:
            continue
        since = _next_day(last["day"], -26)
        amount = last["net"] if every == "yearly" else _money(r["net"] for r in charges if r["day"] >= since)
        earlier = [r["net"] for r in charges if r["day"] < since]
        rows.append({"name": last["merchant"] or last["category"], "every": every, "amount": round(amount, 2),
                     "yearly": round(amount * (1 if every == "yearly" else 12), 2), "last": last["day"],
                     "guessed": not gaps, "was": round(earlier[-1], 2) if earlier else None, "planned": False})
    for item in data.items:   # in the budget, not charged yet as far as the ledger knows
        name, amount = item.get("description") or item["category"], _num(item["amount"])
        if not spending._is_subscription(item) or amount <= 0:
            continue
        if not any(spending._names_match(name, r["name"]) or name.lower() == r["name"].lower() for r in rows):
            rows.append({"name": name, "every": "monthly", "amount": round(amount, 2), "yearly": round(amount * 12, 2),
                         "last": "", "guessed": True, "was": None, "planned": True})
    rows.sort(key=lambda r: (-r["yearly"], r["name"]))
    return {"rows": rows, "yearly": _money(r["yearly"] for r in rows)}


def pace(view: View) -> dict:
    """Spending added up day by day, for this period and the one before."""
    def added(f, last):
        by, out, total = {}, [], 0.0
        for r in within(view.data.spending, f["start_day"], f["end_day"], f["kind"]):
            by[r["day"]] = by.get(r["day"], 0.0) + r["net"]
        for n in range(last):
            total += by.get(_next_day(f["start_day"], n), 0.0)
            out.append(round(total, 2))
        return out
    f = view.f
    gone = view.day_count or f["days"]
    whole = _length(f["start_day"], f["expected_end"])
    out = {"days": added(f, gone), "length": whole, "gone": gone, "start": f["start_day"],
           "prev": added(view.prev, view.prev["days"]) if view.prev else None,
           "prev_label": label(view.prev) if view.prev else "", "planned": f["planned"], "per_day": None,
           "left_days": None, "left_per_day": None}
    if f["spent"] is not None:
        out["per_day"] = round(f["spent"] / max(gone, 1), 2)
    if f["open"] and f["planned"] and whole > gone:
        out["left_days"] = whole - gone
        out["left_per_day"] = round(max(f["planned"] - (f["spent"] or 0), 0) / (whole - gone), 2)
    return out


def budget(view: View) -> dict | None:
    """Each budget item against what was paid on it. Savings items aren't bills: they are
    in the savings section. None when no plan was kept for the period."""
    plan = view.data.plans.get((view.f["kind"], view.f["period"]))
    if not plan:
        return None
    paid: dict = {}
    for p in within(view.data.budget_paid, view.f["start_day"], view.f["end_day"], view.f["kind"]):
        paid[p["item"]] = paid.get(p["item"], 0.0) + p["amount"]
    if view.f["open"]:   # what the Budget page says today, whatever the ledger dated it
        for i in view.data.items:
            now = max(_num(i["amount"]), _num(i.get("paid_amount"))) if i["is_checked"] else _num(i.get("paid_amount"))
            paid[i["id"]] = max(paid.get(i["id"], 0.0), now)
    rows = [{"name": i["name"], "category": i["category"], "planned": i["amount"], "paid": round(paid.get(i["id"], 0.0), 2)}
            for i in json.loads(plan["items_json"]) if i["need"] != "save"]
    if not rows:
        return None
    rows.sort(key=lambda r: (-r["planned"], r["name"]))
    return {"rows": rows, "planned": _money(r["planned"] for r in rows), "paid": _money(r["paid"] for r in rows),
            "taken_on": plan["taken_on"]}


# ── what went well, and what to do ───────────────────────────────────────────

def _fig(name: str, value, money=True) -> dict:
    return {"label": name, "value": egp(value) if money else str(value)}


def _spending_link(f: dict) -> str:
    return f"/spending?month={f['start_day'][:7]}"


def advice(db, data, rows: list[dict]) -> list[dict]:
    """Every rule that has something to say, the most useful first. *rows*: facts, oldest first."""
    now = rows[-1]
    done = next((f for f in reversed(rows[:-1]) if f["full_period"]), None)   # the last whole period
    before = insights.baseline(rows, done["period"]) if done else []
    view = View(data, rows, now)
    found: list = []

    def add(rule, text, figures, href, action, metric, better, baseline, impact, title, subject="", urgent=0):
        found.append({"rule": rule, "subject": subject, "title": title, "text": text, "figures": figures, "href": href,
                      "action": action, "metric": metric, "better": better, "baseline": baseline,
                      "impact": round(max(impact, 0), 2), "urgent": urgent})

    def mean(name):
        values = [v for v in (insights.metric(f, name) for f in before) if v is not None]
        return round(statistics.fmean(values), 2) if len(values) >= insights.MIN_BASELINE else None

    # Loans: what is late, what never ends, what an extra payment does.
    owed = loans.summary(db) if data.debts else {"loans": []}
    for v in owed["loans"]:
        if v["status"] != "active":
            continue
        if v["payment_below_interest"]:
            add("loan_never_ends", f"The interest alone is {egp(v['month_interest'])} a month and you pay {egp(v['payment'])}, "
                "so this debt keeps growing. Pay more than the interest, or ask for a new schedule.",
                [_fig("Interest a month", v["month_interest"]), _fig("Your payment", v["payment"]), _fig("Owed", v["owed"])],
                "/loans", "Open Loans", "debt_end", "lower", now["debt_end"], v["month_interest"] - v["payment"],
                f"{v['name']} is growing", v["name"], urgent=2)
        elif v["missed"] or (v["due"] > 0 and v["due_date"] < data.today and v["kind"] not in loans.ALREADY_IN_DISC):
            months = len(v["missed"]) + (v["due"] > 0 and v["due_date"] < data.today)
            add("loan_late", f"{'One payment isn’t' if months == 1 else f'{months} payments aren’t'} recorded. If you paid, record it. "
                "If not, call the lender before a late charge is added.",
                [_fig("Monthly payment", v["payment"]), _fig("Not recorded", months, money=False)],
                "/loans", "Record it", "bills_late", "lower", float(months), v["payment"], f"{v['name']} is late",
                v["name"], urgent=1)

    if done:
        left = done["left_over"] or 0
        costly = max((v for v in owed["loans"] if v["status"] == "active" and v["interest"] and v["annual_rate"] > 0
                      and v["method"] in lm.ACCRUING and not v["payment_below_interest"]),
                     key=lambda v: v["annual_rate"], default=None)
        extra = min(round(left / 2, 2), costly["owed"]) if costly else 0
        if extra >= 1 and extra * costly["annual_rate"] / 1200 >= 0.01:
            saves = round(extra * costly["annual_rate"] / 1200, 2)
            add("loan_extra", f"{egp(left)} was left over last {'cycle' if done['kind'] == 'cycle' else 'month'}. "
                f"Putting half of it on {costly['name']} would stop about {egp(saves)} of {'riba' if loans.riba_view() else 'interest'} every month from then on.",
                [_fig("Left over", left), _fig("Half of it", extra), _fig("Riba stopped a month" if loans.riba_view() else "Interest stopped a month", saves)],
                "/loans", "Plan the way out", "riba_paid", "lower", done["riba_paid"], saves * 12,
                f"Use what was left on {costly['name']}", costly["name"])

        # A category above the user's own average. Sums the whole of `done`, not a part of it.
        whole = View(data, rows, done)
        for c in whole.compare("category"):
            if c["name"] == spending.UNCATEGORISED or c["avg"] is None or c["avg"] <= 0:
                continue
            over = round(c["amount"] - c["avg"], 2)
            if over < c["avg"] * NOTICE or over < done["spent"] * 0.02:
                continue
            shops = [m for m in merchants(whole)["rows"] if m["category"] == c["name"]]
            top = f" {shops[0]['name']} was {egp(shops[0]['amount'])} of it." if shops else ""
            add("category_over", f"{egp(c['amount'])} in {label(done)}, {egp(over)} above your average.{top} "
                f"Aim for {egp(c['avg'])} this time.",
                [_fig(label(done), c["amount"]), _fig(f"Your average of {len(before)}", c["avg"]), _fig("Above it", over)],
                _spending_link(done), "See the entries", f"category:{c['name']}", "lower", c["amount"], over,
                f"{c['name']} went above your usual", c["name"])

        if done["bills_due"] and done["bills_on_time"] < done["bills_due"]:
            late = [b for b in done["json_bills"] if not b["on_time"]]
            names = ", ".join(dict.fromkeys(b["name"] for b in late[:3]))
            on = nice_day(now["start_day"])
            add("bills_late", f"{len(late)} of {done['bills_due']} bills were late or never ticked: {names}. "
                f"Pay them first, right after the {'paycheck' if now['kind'] == 'cycle' else 'start of the month'} ({on}).",
                [_fig("Late or not ticked", len(late), money=False), _fig("Bills due", done["bills_due"], money=False)],
                "/budget", "Open Budget", "bills_late", "lower", float(len(late)), done["spent"] * 0.05, "Pay the bills first")

        if done["spent_unsorted"] > 0 and (ratio(done["spent_unsorted"], done["spent"]) or 0) >= NOTICE:
            count = sum(r["category"] == spending.UNCATEGORISED for r in whole.items)
            share = done["spent_unsorted"] / done["spent"] * 100
            add("unsorted", f"{share:.0f}% of {label(done)} has no category, in {count} {'entry' if count == 1 else 'entries'}. "
                "Sort the biggest ones: the app remembers the shop next time.",
                [_fig("Not sorted", done["spent_unsorted"]), _fig("Entries", count, money=False)],
                _spending_link(done), "Sort them", "spent_unsorted", "lower", done["spent_unsorted"],
                done["spent_unsorted"] * 0.1, "Some spending has no name yet")

        usual = mean("saved")
        if done["saved"] is not None and usual and usual > 0 and done["saved"] < usual * (1 - NOTICE):
            gap = round(usual - done["saved"], 2)
            add("savings_low", f"Savings grew by {egp(done['saved'])} in {label(done)}; your average is {egp(usual)}. "
                f"Move {egp(usual)} on pay day, before spending starts." if done["saved"] > 0 else
                f"Savings didn't grow in {label(done)}; your average is {egp(usual)}. "
                f"Move {egp(usual)} on pay day, before spending starts.",
                [_fig("Saved", done["saved"]), _fig("Your average", usual)],
                "/life", "Open Savings", "saved", "higher", done["saved"], gap, "Save on pay day, not after")

        cover = done["emergency_months"]
        if cover is not None and cover < 1 and usual and usual > 0:
            need = round(done["monthly_needs"] - max(done["savings_end"], 0), 2)
            steps = int(-(-need // usual))
            unit = "cycle" if done["kind"] == "cycle" else "month"
            add("emergency_first", f"Your needs are about {egp(done['monthly_needs'])} a month and savings are {egp(done['savings_end'])}. "
                f"At your usual {egp(usual)} a {unit}, one full month is covered in {steps} {unit}{'' if steps == 1 else 's'}.",
                [_fig("Needs a month", done["monthly_needs"]), _fig("Savings", done["savings_end"]), _fig("Still to go", need)],
                "/bucket-list", "Set a goal", "emergency_months", "higher", cover, usual, "One month of needs, set aside")

    year_ago = _next_day(data.today, -365)
    fees = within(data.fees, year_ago, data.today)
    if len(fees) >= 2:
        total = _money(r["amount"] for r in fees)
        add("bank_fees", f"{len(fees)} bank fees in the last 12 months. See which ones a higher balance or another "
            "account type would avoid.", [_fig("Fees in 12 months", total), _fig("Times", len(fees), money=False)],
            "/accounts", "See the fees", "bank_fees", "lower", round(total / 12, 2), total / 12, "Bank fees you may avoid")

    subs = subscriptions(data)
    for s in subs["rows"]:
        if s["was"] and s["every"] == "monthly" and s["amount"] > s["was"] * 1.05:
            more = round(s["amount"] - s["was"], 2)
            add("subscription_up", f"The last charge was {egp(s['amount'])}, up from {egp(s['was'])}: {egp(more * 12)} more in a year. "
                "Keep it, or go down a plan?", [_fig("Before", s["was"]), _fig("Now", s["amount"]), _fig("More a year", more * 12)],
                _spending_link(now), "See the charges", "spent_subscriptions", "lower", (done or now)["spent_subscriptions"],
                more, f"{s['name']} costs more now", s["name"])
    if subs["rows"] and done and (ratio(subs["yearly"] / 12, done["income"] or done["spent"]) or 0) >= 0.03:
        top = subs["rows"][0]
        add("subscriptions", f"{len(subs['rows'])} subscription{'' if len(subs['rows']) == 1 else 's'} cost about {egp(subs['yearly'])} a year. "
            f"{top['name']} is the biggest, {egp(top['yearly'])}. If you didn't use it this month, stop that one.",
            [_fig("All, a year", subs["yearly"]), _fig(f"{top['name']}, a year", top["yearly"])],
            "/budget", "Open Budget", "spent_subscriptions", "lower", done["spent_subscriptions"], top["yearly"] / 12,
            "One subscription to question", top["name"])

    p = pace(view)
    if now["planned"] and now["spent"] is not None and p["left_days"] and p["gone"] >= 5:
        used, gone = now["spent"] / now["planned"], p["gone"] / p["length"]
        if used > gone + 0.1:
            left = round(now["planned"] - now["spent"], 2)
            days = f"{p['left_days']} day{'' if p['left_days'] == 1 else 's'}"
            add("pace", f"{used * 100:.0f}% of the plan is spent and {days} are left. "
                + (f"{egp(p['left_per_day'])} a day keeps you inside it." if left > 0 else
                   f"You are {egp(-left)} past it: hold the wants until {'the next paycheck' if now['kind'] == 'cycle' else 'the month ends'}."),
                [_fig("Spent", now["spent"]), _fig("Planned", now["planned"]), _fig("Days left", p["left_days"], money=False)],
                "/budget", "Open Budget", "plan_used", "lower", round(used, 4), max(now["spent"] - now["planned"] * gone, 0),
                "Slow down a little" if left > 0 else "Past the plan")

    # Order: what can't wait, then the money it is worth, moved by what worked for this user.
    record = insights.track_record(db)
    typical = (done or now)["spent"] or 1
    for s in found:
        known = record.get(s["rule"], {})
        s["factor"] = 1.0 if s["urgent"] else known.get("factor", 1.0)
        s["rank"] = round(s["urgent"] * 1000 + (10 + 50 * min(s["impact"] / (0.2 * max(typical, 1)), 1)) * s["factor"], 2)
        s["worked"] = known.get("last_helped", "")
    return sorted(found, key=lambda s: (-s["rank"], s["rule"], s["subject"]))


def coach(db, data, rows: list[dict]) -> dict:
    """The three to show now. A dismissed one makes room for the next until the period ends."""
    now, shown, hidden = rows[-1], [], []
    known = {(r["rule"], r["subject"]): r for r in _rows(
        db, "SELECT * FROM coach_actions WHERE kind = ? AND period = ?", (now["kind"], now["period"]))}
    seen = {k: r["status"] for k, r in known.items()}
    categories = 0
    ranked = advice(db, data, rows)
    # One the user took on stays on the list, so it doesn't vanish under them.
    ranked.sort(key=lambda s: not s["urgent"] and seen.get((s["rule"], s["subject"])) != "accepted")
    for s in ranked:
        if seen.get((s["rule"], s["subject"])) == "dismissed":
            hidden.append(known[(s["rule"], s["subject"])]["id"])
            continue
        if s["rule"] == "category_over":
            categories += 1
            if categories > 2:   # three category warnings in a row is nagging
                continue
        if len(shown) == MAX_ADVICE:
            continue
        row = insights.show(db, now["kind"], now["period"], s)
        shown.append({k: s[k] for k in ("rule", "title", "text", "figures", "href", "action", "worked")}
                     | {"id": row["id"], "status": row["status"]})
    past = [{"text": r["text"], "outcome": r["outcome"], "period": r["outcome_period"]} for r in _rows(
        db, "SELECT * FROM coach_actions WHERE kind = ? AND status = 'accepted' AND outcome != ''"
            " ORDER BY outcome_period DESC, id DESC LIMIT 3", (now["kind"],))]
    return {"items": shown, "hidden": hidden, "past": past}


def went_well(rows: list[dict], f: dict, data) -> dict | None:
    """One true good thing about a closed period, the strongest first."""
    before = insights.baseline(rows, f["period"])
    prev = next((r for r in reversed(rows) if r["period"] < f["period"]), None)
    if f["debt_start"] and f["debt_end"] is not None and f["debt_end"] <= 0:
        return {"text": "Your loans are fully paid. That door is closed.", "figures": [_fig("Paid off", f["debt_start"])]}
    if f["debt_start"] and f["debt_end"] < f["debt_start"] - 0.01:
        return {"text": f"Your loans went down by {egp(f['debt_start'] - f['debt_end'])}.",
                "figures": [_fig("At the start", f["debt_start"]), _fig("At the end", f["debt_end"])]}
    if f["saved"] and f["saved"] > 0:
        rate = f" That is {f['savings_rate'] * 100:.0f}% of what came in." if f["savings_rate"] else ""
        return {"text": f"Your savings grew by {egp(f['saved'])}.{rate}",
                "figures": [_fig("Before", f["savings_start"]), _fig("After", f["savings_end"])]}
    if f["bills_due"] >= 2 and f["bills_on_time"] == f["bills_due"]:
        return {"text": f"All {f['bills_due']} bills were paid on time.", "figures": []}
    if f["plan_used"] is not None and f["plan_used"] <= 1:
        return {"text": f"You stayed inside your plan, with {egp(f['planned'] - f['spent'])} to spare.",
                "figures": [_fig("Planned", f["planned"]), _fig("Spent", f["spent"])]}
    if before and f["full_period"]:
        drops = [c for c in View(data, rows, {**f, "open": False}).compare("category")
                 if c["avg"] and c["name"] != spending.UNCATEGORISED and c["amount"] < c["avg"] * (1 - NOTICE)]
        if drops:
            c = max(drops, key=lambda c: c["avg"] - c["amount"])
            return {"text": f"{c['name']} was {egp(c['avg'] - c['amount'])} below your average.",
                    "figures": [_fig("Spent", c["amount"]), _fig("Your average", c["avg"])]}
    if f["score"] is not None and prev and prev["score"] is not None and f["score"] > prev["score"]:
        return {"text": f"Your progress score went from {prev['score']} to {f['score']}.", "figures": []}
    if f["donations"] > 0:
        return {"text": f"You gave {egp(f['donations'])} to others.", "figures": []}
    return None


# ── the report ───────────────────────────────────────────────────────────────

def build(db, kind: str = "", period: str = "") -> dict:
    data = insights.load(db)
    found = insights.refresh(db, data)
    kind = kind or insights.default_kind(data)
    if kind not in insights.KINDS:
        raise InputError("Choose months or paycheck cycles")
    kinds = [k for k in insights.KINDS if found[k]]
    if not found[kind]:
        kind = "month"
    rows = found[kind]
    f = next((r for r in rows if r["period"] == period), None) if period else rows[-1]
    if f is None:
        raise InputError("There is nothing recorded for that period")
    view = View(data, rows, f)
    closed = [r for r in rows if not r["open"]]
    last_closed = closed[-1] if closed else None
    scored = f if not f["open"] else last_closed
    earlier = [r for r in closed if scored and r["period"] < scored["period"] and r["score"] is not None]
    history = [r for r in rows if r["period"] <= f["period"]][-HISTORY:]
    recent = f["open"] or f is last_closed
    counted = lambda r: {p["key"] for p in r["json_score"]["parts"] if p["counted"]}   # noqa: E731

    score = None
    if scored:
        score = {"period": label(scored), **scored["json_score"], "best": None, "before": None, "same_parts": True,
                 "history": [{"label": label(r), "period": r["period"], "score": r["score"]} for r in [*earlier, scored]][-HISTORY:]}
        if earlier:
            score.update(before=earlier[-1]["score"], before_label=label(earlier[-1]), best=max(r["score"] for r in earlier),
                         same_parts=counted(earlier[-1]) == counted(scored))
    unsorted = [r for r in view.items if r["category"] == spending.UNCATEGORISED]
    return {
        "kind": kind, "kinds": kinds, "period": f["period"], "label": label(f), "today": data.today, "open": f["open"],
        "start": f["start_day"], "end": f["expected_end"] if f["open"] else f["end_day"],
        "end_is_guess": f["open"] and kind == "cycle",
        "periods": [{"period": r["period"], "label": label(r), "open": r["open"]} for r in reversed(rows)],
        "has_spending": f["spent"] is not None, "full_period": bool(f["full_period"]),
        "compared": {"prev": label(view.prev) if view.prev else "", "days": view.day_count, "average_of": len(view.past)},
        "spent": view.total(), "by_category": view.compare("category"),
        "by_need": view.compare("need"),
        "unsorted": {"amount": _money(r["net"] for r in unsorted), "count": len(unsorted)},
        "merchants": merchants(view), "subscriptions": subscriptions(data), "pace": pace(view), "budget": budget(view),
        "money": {k: f[k] for k in ("income", "paychecks", "spent", "installments_paid", "donations", "loan_principal_paid",
                                    "saved", "left_over", "savings_rate", "savings_start", "savings_end", "bank_fees",
                                    "debt_start", "debt_new", "debt_end", "riba_paid", "people_owed_end", "free_low",
                                    "free_low_day", "emergency_months", "monthly_needs", "bills_due", "bills_on_time")},
        "bills": f["json_bills"],
        "history": [{"label": label(r), "period": r["period"], "open": r["open"], "income": r["income"],
                     "out": None if r["spent"] is None else _money([r["spent"], r["installments_paid"], r["donations"],
                                                                    r["loan_principal_paid"] or 0]),
                     "savings_rate": r["savings_rate"], "debt": r["debt_end"], "riba": r["riba_paid"]} for r in history],
        "score": score,
        "coach": coach(db, data, rows) if recent else None,
        "good": went_well(rows, scored, data) if scored else None, "good_period": label(scored) if scored else "",
        "spending_link": _spending_link(f),
    }


def csv_rows(r: dict) -> list[list]:
    """section, item, this period, previous, own average, note"""
    m, out = r["money"], []
    out.append(["Report", r["label"], "", "", "", f"{r['start']} to {r['end']}" + (" (so far)" if r["open"] else "")])
    out.append(["Spending", "Total", r["spent"]["amount"], r["spent"]["prev"], r["spent"]["avg"],
                f"First {r['compared']['days']} days of each" if r["compared"]["days"] else ""])
    names = {"need": "Needs", "want": "Wants", "unsorted": "Not sorted"}
    out += [["Needs and wants", names.get(c["name"], c["name"]), c["amount"], c["prev"], c["avg"], ""] for c in r["by_need"]]
    out += [["Category", c["name"], c["amount"], c["prev"], c["avg"], ""] for c in r["by_category"]]
    out += [["Shop", x["name"], x["amount"], "", "", f"{x['count']} times"] for x in r["merchants"]["rows"]]
    out += [["Subscription, a year", x["name"], x["yearly"], "", "", x["every"]] for x in r["subscriptions"]["rows"]]
    if r["budget"]:
        out += [["Budget", x["name"], x["paid"], "", "", f"planned {x['planned']:.2f}"] for x in r["budget"]["rows"]]
    for key, name in (("income", "Paychecks"), ("installments_paid", "Installments"), ("donations", "Donations"),
                      ("loan_principal_paid", "Loans paid back (without interest)"), ("saved", "Added to savings"),
                      ("left_over", "Left over"), ("bank_fees", "Bank fees recorded"), ("riba_paid", "Riba paid on loans" if loans.riba_view() else "Interest paid on loans"),
                      ("debt_start", "Loans at the start"), ("debt_end", "Loans at the end")):
        out.append(["Money", name, m[key], "", "", ""])
    if m["savings_rate"] is not None:
        out.append(["Money", "Savings rate", f"{m['savings_rate'] * 100:.1f}%", "", "", ""])
    out += [["Bill", b["name"], "on time" if b["on_time"] else "late" if b["paid"] else "not recorded", "", "",
             f"due {b['due']}" + (f", paid {b['paid']}" if b["paid"] else "")] for b in r["bills"]]
    if r["score"]:
        out.append(["Progress score", r["score"]["period"], r["score"]["score"], r["score"]["before"], "", ""])
    return out


def _safe(value):
    """Shop names come from bank messages: a spreadsheet must not run one as a formula."""
    if value is None:
        return ""
    return "'" + value if isinstance(value, str) and value[:1] in ("=", "+", "-", "@", "\t", "\r") else value


def register(app, ctx) -> None:
    db = ctx.db

    def asked() -> dict:
        return build(db, request.args.get("kind", ""), request.args.get("period", ""))

    @app.route("/reports")
    def reports_page():
        return render_template("reports.html")

    @app.route("/api/reports")
    @json_errors
    def api_reports():
        return jsonify(asked())

    @app.route("/api/export/reports")
    @json_errors
    def api_export_reports():
        report, si = asked(), io.StringIO()
        writer = csv.writer(si)
        writer.writerow(["Section", "Item", f"Amount ({CUR})", "Period before", "Your average", "Note"])
        writer.writerows([[_safe(v) for v in row] for row in csv_rows(report)])
        # The byte order mark makes Excel read Arabic names correctly.
        return Response("\ufeff" + si.getvalue(), mimetype="text/csv", headers={
            "Content-Disposition": f"attachment; filename=report-{report['kind']}-{report['period']}.csv"})
