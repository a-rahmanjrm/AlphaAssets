"""Next month's plan around what the person owes other people.

"Free to spend" takes off everything owed at once, and that stays so. Here the person chooses how next
month's plan sees those debts: paid all at once, or in installments, each with the fees or interest it costs.
Bank loans and installment plans are not here: they have their own pages and are in the plan by themselves.

Also here: what the person usually spends, counted from their own closed months (no AI), and where
next month could spend less so the installments fit.
"""
from __future__ import annotations

import math
from statistics import median

from features import insights, paydays

MODE = "next_month_debts"       # setting: all | parts
MONTHS = 6                      # a debt is split like this until the person says otherwise
MOST = 120                      # months
LEFT_OUT = {"installments", "donations"}    # in the plan by themselves


def migrate(conn) -> None:
    conn.execute("""
        CREATE TABLE IF NOT EXISTS debt_plans (       -- how one person is paid back, month by month
            uid     TEXT PRIMARY KEY REFERENCES persons(uid) ON DELETE CASCADE,
            monthly REAL NOT NULL,                    -- off the debt itself, without fees and interest
            fee     REAL NOT NULL DEFAULT 0,          -- added to every payment
            rate    REAL NOT NULL DEFAULT 0,          -- interest: percent a month of what is left
            start   TEXT NOT NULL                     -- the first month that pays, YYYY-MM
        )""")


def _round(value: float) -> float:
    return round(value, 2) + 0.0


def ahead(owed: float, monthly: float, fee: float, rate: float) -> dict:
    """{months, cost}: how long it takes, and all its fees and interest together."""
    left, months, cost = owed, 0, 0.0
    while left > 0.005 and months < 10 * MOST:
        cost += fee + _round(left * rate / 100)
        left = _round(left - monthly)
        months += 1
    return {"months": months, "cost": _round(cost)}


def monthly_for(owed: float, months: int) -> float:
    return math.ceil(round(owed * 100) / months) / 100


def mode(db) -> str:
    return "parts" if db.get_setting(MODE, "all") == "parts" else "all"


def debts(db, period: str) -> list[dict]:
    """Everyone the person owes, the biggest first, with what each would get in *period* when paid in installments."""
    plans = {r["uid"]: dict(r) for r in db._execute("SELECT * FROM debt_plans", fetch="all")}
    due = {}
    for r in _dues(db):
        if not r["owed_to_me"] and r["due"][:7] <= period:
            due[r["uid"]] = {"amount": _round(due.get(r["uid"], {"amount": 0})["amount"] + r["left"]),
                             "day": min(r["due"], due.get(r["uid"], {"day": "9999"})["day"])}
    cycle, out = db.get_budget_period(), []
    for person in db.get_all_person_balances(include_archived=True):
        owed = _round(-person["balance"])
        if owed <= 0:
            continue
        plan = plans.get(person["uid"])
        p = plan or {"monthly": monthly_for(owed, MONTHS), "fee": 0.0, "rate": 0.0, "start": period}
        # This month's own payment comes out of this month's money, unless it was made already.
        now = 0.0
        if p["start"] <= cycle < period:
            before, paid = _this_month(db, person["uid"])
            now = min(owed, max(_round(min(p["monthly"], before) - paid), 0.0))
        left = _round(owed - now)
        part = min(left, p["monthly"])
        cost = _round(p["fee"] + left * p["rate"] / 100) if left > 0 else 0.0
        out.append({"uid": person["uid"], "name": person["full_name"], "face": person["face"], "owed": owed, "own": plan is not None,
                    "monthly": p["monthly"], "fee": p["fee"], "rate": p["rate"], "this_month": now,
                    "part": part, "cost": cost, "pay": _round(part + cost), "later": _round(left - part),
                    "ahead": ahead(left, p["monthly"], p["fee"], p["rate"]), "due": due.get(person["uid"])})
    return sorted(out, key=lambda d: (-d["owed"], d["name"]))


def _dues(db) -> list[dict]:
    from features.shared_debts import dues
    return dues(db)


def _this_month(db, uid: str) -> tuple[float, float]:
    """(owed when the month began, paid back since)"""
    since = paydays.month_of(db, today=insights.today())["from"].isoformat()
    row = db._execute("SELECT SUM(CASE WHEN txn_date >= ? THEN 0 WHEN txn_type = 'Got' THEN amount ELSE -amount END) AS owed,"
                      " SUM(CASE WHEN txn_date >= ? AND txn_type = 'Gave' THEN amount ELSE 0 END) AS paid"
                      " FROM debt_transactions WHERE uid = ?", (since, since, uid), fetch="one")
    return max(_round(row["owed"] or 0), 0.0), _round(row["paid"] or 0)


def totals(rows: list[dict]) -> dict:
    """*later*: owed, but not asked of next month. *cost*: next month's fees and interest."""
    return {key: _round(sum(r[key] for r in rows)) for key in ("owed", "later", "cost", "pay", "part")}


# ── what the person usually spends ───────────────────────────────────────────

def usual(db) -> dict:
    """{months, categories: {name: a usual month}}. Months is 0 when there are too few to say anything.
    The middle month of up to six counts, so one big purchase doesn't become a habit."""
    data = insights.load(db)
    kind = insights.default_kind(data)
    closed = []
    for p in insights.periods(data, kind):
        rows = [r for r in insights.within(data.spending, p["start"], p["end"], kind)
                if r["source"] != "loan" and r["category"].strip().lower() not in LEFT_OUT]
        if not p["open"] and rows and data.first_day <= insights._next_day(p["start"], insights.LATE_START_DAYS):
            closed.append(insights.group(rows, "category"))
    closed = closed[-insights.BASELINE:]
    if len(closed) < insights.MIN_BASELINE:
        return {"months": 0, "categories": {}}
    names = {name for month in closed for name in month}
    found = {name: _round(median(month.get(name, 0.0) for month in closed)) for name in names}
    return {"months": len(closed), "categories": {k: v for k, v in found.items() if v > 0}}


def forecast(db, plan: dict) -> dict:
    """Next month as it will probably go: the plan, and the usual spending it has no room for yet."""
    habit, planned = usual(db), {}
    for i in plan["items"]:
        if i["is_included"] and not i["replaced_by_auto"] and not i["replaced_by_split"]:
            planned[i["category"]] = _round(planned.get(i["category"], 0.0) + float(i["amount"]))
    rows = []
    for name, amount in habit["categories"].items():
        in_plan = planned.get(name, 0.0)
        rows.append({"category": name, "usual": amount, "planned": in_plan, "extra": _round(max(amount - in_plan, 0.0)),
                     "need": insights._need_of(db, name), "aim": None})
    rows.sort(key=lambda r: (-r["usual"], r["category"]))
    extra = _round(sum(r["extra"] for r in rows))
    out = {"months": habit["months"], "rows": rows, "usual": _round(sum(r["usual"] for r in rows)), "extra": extra,
           "left": None, "short": 0.0, "saved": 0.0, "still_short": 0.0, "fit_months": None}
    if not habit["months"] or plan["expected"] <= 0:
        return out
    out["left"] = _round(plan["new_disc"] - extra)
    short = out["short"] = _round(max(-out["left"], 0.0))
    if not short:
        return out
    # Spend less on what the person wants but doesn't need, at most half of each, everywhere by the same share.
    wants = [r for r in rows if r["need"] == "want"]
    most = sum(max(r["usual"], r["planned"]) for r in wants) / 2
    share = min(short / most, 1.0) if most > 0 else 0.0
    for r in wants:
        now = max(r["usual"], r["planned"])
        r["aim"] = float(math.floor(now - now / 2 * share))
        out["saved"] = _round(out["saved"] + now - r["aim"])
    out["still_short"] = _round(max(short - out["saved"], 0.0))
    # Or give the debts more time: the fewest months whose payments fit beside the usual spending.
    debts_now = plan["debts"]
    if debts_now["rows"]:
        before = debts_now["later"] - debts_now["cost"]
        for months in range(2, MOST + 1):
            later = sum(r["owed"] - r["this_month"] - min(r["owed"] - r["this_month"], monthly_for(r["owed"], months)) for r in debts_now["rows"])
            cost = sum(r["fee"] + (r["owed"] - r["this_month"]) * r["rate"] / 100 for r in debts_now["rows"])
            if later - cost - before >= short:
                out["fit_months"] = months
                break
    return out


def register(app, ctx) -> None:
    from flask import jsonify
    from features.spending import all_or_nothing

    db, h = ctx.db, ctx.helpers

    @app.route("/api/next-month/debts", methods=["PUT"])
    @all_or_nothing(db)
    def api_next_month_debts():
        """{"mode": "all"|"parts"}, {"months": 6} for every debt, or one debt: {"uid", "months" or "monthly", "fee", "rate"}."""
        data = h.body()
        if "mode" in data:
            if data["mode"] not in ("all", "parts"):
                raise h.InputError("Choose how to pay your debts")
            db.set_setting(MODE, data["mode"])
        if not {"uid", "months", "monthly"} & set(data):
            if "mode" not in data:
                raise h.InputError("Choose how to pay your debts")
            return jsonify({"ok": True})
        period = h.next_month_period()
        rows = debts(db, period)
        if "uid" in data:
            rows = [r for r in rows if r["uid"] == data["uid"]]
            if not rows:
                raise h.InputError("You owe this person nothing")
        elif "months" not in data:
            raise h.InputError("Enter the number of months")
        months = h.whole_in(data.get("months"), "number of months", 1, MOST) if "months" in data else None
        for r in rows:
            monthly = monthly_for(r["owed"], months) if months else min(h.amount_in(data.get("monthly")), r["owed"])
            if ahead(r["owed"], monthly, 0, 0)["months"] > MOST:
                raise h.InputError("That would take too long. Pay more each month")
            fee = h.amount_in(data.get("fee") or 0, "fee", zero=True) if "fee" in data else r["fee"]
            rate = h.amount_in(data.get("rate") or 0, "interest", zero=True) if "rate" in data else r["rate"]
            if rate > 100:
                raise h.InputError("Enter the interest as a percent a month")
            # A plan that is running keeps its first month; a new one begins with the next paycheck.
            db._execute("INSERT INTO debt_plans (uid, monthly, fee, rate, start) VALUES (?, ?, ?, ?, ?)"
                        " ON CONFLICT(uid) DO UPDATE SET monthly = excluded.monthly, fee = excluded.fee, rate = excluded.rate",
                        (r["uid"], monthly, fee, rate, period))
        return jsonify({"ok": True})
