"""What next month pays on the credit cards: all of it, only the minimum, or the purchases in installments.

"Free to spend" takes off a card's whole next statement, so paying in full changes nothing in the plan. Paying
less gives back what can wait, and here is what that costs: the bank's interest on the rest, or the installments'
interest and fee. The months of installments that are on the card already stay in the plan by themselves.

A choice is about one month's statement: the next month starts with paying in full again. The interest and fee the
person typed are offered again then.
"""
from __future__ import annotations

import json
from datetime import date, timedelta
from types import SimpleNamespace

from features import banks, insights
from features.debt_plan import _round, monthly_for

WAYS = ("full", "minimum", "parts")
MOST = 60                       # months


def migrate(conn) -> None:
    conn.execute("""
        CREATE TABLE IF NOT EXISTS card_plans (       -- how one month's card statement is paid
            account_id INTEGER PRIMARY KEY REFERENCES accounts(id) ON DELETE CASCADE,
            period     TEXT NOT NULL,                 -- the plan's month it is about, YYYY-MM
            way        TEXT NOT NULL,                 -- full | minimum | parts
            minimum    REAL,                          -- as the statement says it; NULL = worked out from the bank's figures
            rate       REAL,                          -- percent a month of what isn't paid; NULL = the bank's figure
            months     INTEGER,                       -- installments
            parts_rate REAL,                          -- percent a month of the whole amount, as banks count installments
            fee        REAL                           -- once, with the first installment
        )""")


def _with_published(card: dict) -> dict:
    """The card with what its bank publishes wherever the person has no figure of their own."""
    terms = banks._stored(card)
    code = card.get("bank_code")
    known = banks.published(code, card.get("product_type") or "credit_card", card.get("tier") or "") if code else {}
    return {**card, "terms_json": json.dumps({**terms, "figures": {**known, **(terms.get("figures") or {})}})}


def _due(db, state: dict, grace: float | None, today: date) -> dict | None:
    """The last day to pay without a late fee, when the card's days without interest are known."""
    if not grace:
        return None
    from features.alerts import card_bill
    bill = card_bill(SimpleNamespace(db=db, today=today), state)
    if bill:
        return {"day": bill["due"].isoformat(), "amount": bill["amount"], "late": bill["due"] < today} if bill["from_grace"] else None
    closes = date.fromisoformat(state["next_cutoff"])
    day = closes - timedelta(days=30) + timedelta(days=int(grace))
    return {"day": day.isoformat(), "amount": state["statement_estimate"], "late": False} if day > closes else None


def split(amount: float, months: int, rate: float, fee: float) -> dict:
    """*amount* in installments: {monthly, first, cost}. Banks count the interest on the whole amount every month."""
    part, interest = monthly_for(amount, months), _round(amount * rate / 100)
    return {"monthly": _round(part + interest), "first": _round(part + interest + fee), "part": part,
            "cost": _round(interest * months + fee)}


def rows(db, period: str) -> list[dict]:
    """Every card with something on its next statement, and what the chosen way asks of next month."""
    plans = {r["account_id"]: dict(r) for r in db._execute("SELECT * FROM card_plans", fetch="all")}
    out = []
    for account in db.get_accounts("card"):
        state = db.get_card_state(account)
        owed = _round(state["statement_owed"])
        if owed <= 0:
            continue
        plan = plans.get(account["id"]) or {}
        now = plan.get("period") == period
        costs = banks.card_costs(_with_published(account), owed)
        figure = lambda key: (costs["figures"].get(key) or {}).get("value")      # noqa: E731
        islamic = costs["islamic"]
        rate = 0.0 if islamic else plan["rate"] if plan.get("rate") is not None else figure("monthly_interest")
        own = plan.get("minimum") if now else None
        minimum = min(own, owed) if own is not None else costs["minimum"]
        purchases = _round(min(state["statement_due"]["spending"], owed))
        row = {"id": account["id"], "name": account["name"], "owed": owed, "purchases": purchases, "islamic": islamic,
               "way": plan["way"] if now else "full", "pay": owed, "later": 0.0, "cost": 0.0,
               "due": _due(db, state, costs["grace_days"], insights.today()), "late_fee": costs["late_fee"],
               "minimum": {"amount": minimum, "own": own is not None, "rate": rate, "interest": None, "months": None, "total": None, "never": False},
               "parts": {"months": plan.get("months"), "rate": plan.get("parts_rate"), "fee": plan.get("fee"), "monthly": None, "total": None}}
        if minimum is not None and rate is not None:
            low = row["minimum"]
            low["interest"] = _round((owed - minimum) * rate / 100)
            if own is None and rate:
                whole = banks.minimum_only(owed, rate, figure("minimum_payment") or 0, figure("minimum_payment_floor") or 0)
                low.update(months=whole["months"], total=whole["total_interest"], never=whole["never_clears"])
        if purchases > 0 and plan.get("months") and plan.get("parts_rate") is not None:
            whole = split(purchases, plan["months"], plan["parts_rate"], plan.get("fee") or 0)
            row["parts"].update(monthly=whole["monthly"], total=whole["cost"])
            if row["way"] == "parts":
                row.update(later=_round(purchases - whole["part"]), cost=_round(whole["first"] - whole["part"]))
        if row["way"] == "minimum" and minimum is not None:
            row["later"] = _round(owed - minimum)        # its interest is on the statement after
        if row["way"] == "parts" and not row["parts"]["monthly"]:
            row["way"] = "full"                          # nothing is left that could be split
        row["pay"] = _round(owed - row["later"] + row["cost"])
        out.append(row)
    return sorted(out, key=lambda r: (-r["owed"], r["name"]))


def totals(found: list[dict]) -> dict:
    return {key: _round(sum(r[key] for r in found)) for key in ("owed", "pay", "later", "cost")}


def register(app, ctx) -> None:
    from flask import jsonify
    from features.spending import all_or_nothing

    db, h = ctx.db, ctx.helpers

    def percent(data: dict, key: str) -> float | None:
        if data.get(key) in (None, ""):
            return None
        value = h.amount_in(data[key], "interest", zero=True)
        if value > 100:
            raise h.InputError("Enter the interest as a percent a month")
        return value

    @app.route("/api/next-month/cards", methods=["PUT"])
    @all_or_nothing(db)
    def api_next_month_cards():
        """{"id", "way": "full"}, {"way": "minimum", "minimum"?, "rate"?} or {"way": "parts", "months", "rate", "fee"?}."""
        data = h.body()
        period = h.next_month_period()
        row = next((r for r in rows(db, period) if r["id"] == data.get("id") and not isinstance(data.get("id"), bool)), None)
        if not row:
            raise h.InputError("Nothing is due on this card")
        way = data.get("way")
        if way not in WAYS:
            raise h.InputError("Choose how to pay this card")
        new = {"minimum": None}
        if way == "minimum":
            typed = None if data.get("minimum") in (None, "") else h.amount_in(data["minimum"])
            bank = None if row["minimum"]["own"] else row["minimum"]["amount"]
            if typed is None and bank is None:
                raise h.InputError("Type the minimum payment your statement shows")
            if typed is not None and typed > row["owed"] + 0.005:
                raise h.InputError("The minimum can't be more than the statement")
            rate = None if row["islamic"] else percent(data, "rate")
            if rate is None and row["minimum"]["rate"] is None:
                raise h.InputError("Type the interest your bank takes, or 0")
            new = {"minimum": None if typed == bank else typed}
            if rate is not None and rate != row["minimum"]["rate"]:
                new["rate"] = rate
        elif way == "parts":
            if row["purchases"] <= 0:
                raise h.InputError("There are no purchases to split on this card")
            rate = percent(data, "rate")
            if rate is None:
                raise h.InputError("Type the interest your bank takes, or 0")
            new.update(months=h.whole_in(data.get("months"), "number of months", 2, MOST), parts_rate=rate,
                       fee=h.amount_in(data.get("fee") or 0, "fee", zero=True))
        db._execute("INSERT INTO card_plans (account_id, period, way) VALUES (?, ?, ?)"
                    " ON CONFLICT(account_id) DO UPDATE SET period = excluded.period, way = excluded.way", (row["id"], period, way))
        for column, value in new.items():
            db._execute(f"UPDATE card_plans SET {column} = ? WHERE account_id = ?", (value, row["id"]))
        return jsonify({"ok": True})
