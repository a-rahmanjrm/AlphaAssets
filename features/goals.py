"""Goals: the bucket list with a plan behind it.

A goal's saved_amount is an earmark, a label on part of the savings balance: setting it moves
no money, so it never changes DISC, and all earmarks together can't exceed the savings.
"""
import json
import math
from datetime import date

from flask import jsonify

from features import spending
from features.spending import (InputError, all_or_nothing, bank_checked_since, bank_or_error, json_body, json_errors,
                               parse_amount, parse_category, parse_day, parse_text, take_from_bank)
from money_words import CUR

TYPES = ("goal", "treat", "emergency", "needed")
TYPE_LABELS = {"goal": "Goal", "treat": "Treat", "emergency": "Emergency fund", "needed": "Needed purchase"}
PAID_FROM = ("savings", "bank", "cash", "card")
EMERGENCY_MONTHS = 3
MONTH_DAYS = 30.44

_COLUMNS = (
    ("goal_type", "TEXT NOT NULL DEFAULT 'goal'"),
    ("planned_date", "TEXT NOT NULL DEFAULT ''"),
    ("priority", "INTEGER NOT NULL DEFAULT 2"),          # 1 high, 2 normal, 3 low
    ("saved_amount", "REAL NOT NULL DEFAULT 0"),
    ("note", "TEXT NOT NULL DEFAULT ''"),
    ("plan_from", "TEXT NOT NULL DEFAULT ''"),           # when this date and target were set,
    ("plan_from_saved", "REAL NOT NULL DEFAULT 0"),      # and what was saved then
    ("bought_json", "TEXT NOT NULL DEFAULT ''"),         # what buying it did, for undo
)


def migrate(conn) -> None:
    have = {r[1] for r in conn.execute("PRAGMA table_info(bucketlist)")}
    for name, definition in _COLUMNS:
        if name not in have:
            conn.execute(f"ALTER TABLE bucketlist ADD COLUMN {name} {definition}")


# ── the maths ────────────────────────────────────────────────────────────────

def plan(goal: dict, today: date | None = None) -> dict:
    """State, what is left and what to set aside each month."""
    today = today or date.today()
    target, saved = round(goal["cost"] or 0, 2), round(goal["saved_amount"] or 0, 2)
    left = round(max(target - saved, 0), 2)
    out = {"left": left, "monthly": None, "months_left": None, "state": "open"}
    if target > 0 and left == 0:
        return {**out, "state": "ready"}
    if not goal["planned_date"]:
        return out
    due = date.fromisoformat(goal["planned_date"])
    days = (due - today).days
    out["months_left"] = max(math.ceil(days / MONTH_DAYS), 0)
    if target <= 0:
        return out
    if days <= 0:
        return {**out, "monthly": left, "state": "behind"}
    out["monthly"] = math.ceil(left / max(out["months_left"], 1) * 100) / 100
    # Where an even pace since the plan was made would be by now, with a month's grace.
    start = date.fromisoformat(goal["plan_from"]) if goal["plan_from"] else today
    whole = max((due - start).days, 1)
    gone = max((today - start).days - MONTH_DAYS, 0)
    expected = goal["plan_from_saved"] + (target - goal["plan_from_saved"]) * gone / whole
    out["state"] = "on_track" if saved >= expected - 0.01 else "behind"
    return out


def _goals(db) -> list[dict]:
    return [dict(r) for r in db._execute(
        "SELECT * FROM bucketlist ORDER BY is_acquired, priority, planned_date = '', planned_date, item_name",
        fetch="all")]


def earmarked(db, exclude: int = 0) -> float:
    return round(sum(g["saved_amount"] or 0 for g in _goals(db) if not g["is_acquired"] and g["id"] != exclude), 2)


def next_treat(db) -> dict | None:
    """The treat to look forward to: {name, planned_date, cost, saved}, or None. The nearest
    dated one from today on, else the most important one without a coming date (its
    planned_date is then '')."""
    treats = [g for g in _goals(db) if g["goal_type"] == "treat" and not g["is_acquired"]]
    today = date.today().isoformat()
    coming = sorted((g for g in treats if g["planned_date"] >= today), key=lambda g: g["planned_date"])
    if not treats:
        return None
    pick = coming[0] if coming else treats[0]
    return {"name": pick["item_name"], "planned_date": pick["planned_date"] if coming else "",
            "cost": round(pick["cost"] or 0, 2), "saved": round(pick["saved_amount"] or 0, 2)}


def _month_back(first: date, months: int) -> date:
    index = first.year * 12 + first.month - 1 - months
    return date(index // 12, index % 12 + 1, 1)


def emergency_suggestion(db) -> dict:
    """3 months of real essential spending, from the last 2 or 3 whole months. Never a guess:
    with less data it says so."""
    this_month = date.today().replace(day=1)
    months = []
    for back in range(1, EMERGENCY_MONTHS + 1):
        start, end = _month_back(this_month, back), _month_back(this_month, back - 1)
        got = spending.totals(db, start, date.fromordinal(end.toordinal() - 1))
        if not got["by_source"]:
            break
        months.append(got)
    needs = sum(m["by_need"].get("need", 0) for m in months)
    if len(months) < 2 or needs <= 0:
        return {"enough": False, "months": len(months), "reason": "months" if len(months) < 2 else "needs"}
    monthly = round(needs / len(months), 2)
    unsorted = round(sum(max(m["by_need"].get("unsorted", 0), 0) for m in months) / len(months), 2)
    return {"enough": True, "months": len(months), "monthly_needs": monthly,
            "monthly_unsorted": unsorted, "amount": round(monthly * EMERGENCY_MONTHS, 2)}


# ── routes ───────────────────────────────────────────────────────────────────

def register(app, ctx) -> None:
    db = ctx.db

    def goal_or_error(goal_id: int) -> dict:
        row = db.get_bucketlist_item(goal_id)
        if row is None:
            raise InputError("That goal isn't there any more")
        return dict(row)

    def update(goal_id: int, **fields) -> None:
        db._execute(f"UPDATE bucketlist SET {', '.join(f'{k} = ?' for k in fields)} WHERE id = ?",
                    (*fields.values(), goal_id))

    def fields_from(data: dict, old: dict | None) -> dict:
        fields = {}
        if old is None or "name" in data:
            fields["item_name"] = parse_text(data.get("name"), 80, "name", required=True)
        if old is None or "target" in data:
            fields["cost"] = parse_amount(data.get("target") or 0, "target", zero=True)
        if old is None or "type" in data:
            fields["goal_type"] = data.get("type") or "goal"
            if fields["goal_type"] not in TYPES:
                raise InputError("Choose a type from the list")
        if old is None or "priority" in data:
            fields["priority"] = data.get("priority", 2)
            if fields["priority"] not in (1, 2, 3) or isinstance(fields["priority"], bool):
                raise InputError("Choose a priority from the list")
        if old is None or "planned_date" in data:
            fields["planned_date"] = parse_day(data["planned_date"]) if data.get("planned_date") else ""
        if old is None or "note" in data:
            fields["note"] = parse_text(data.get("note"), 500, "note")
        if old is None or any(k in fields and fields[k] != old[k] for k in ("cost", "planned_date")):
            fields["plan_from"] = date.today().isoformat()
            fields["plan_from_saved"] = old["saved_amount"] if old else 0
        return fields

    def view(goal: dict) -> dict:
        bought = json.loads(goal["bought_json"]) if goal["bought_json"] else None
        out = {"id": goal["id"], "name": goal["item_name"], "target": round(goal["cost"] or 0, 2),
               "type": goal["goal_type"], "type_label": TYPE_LABELS.get(goal["goal_type"], "Goal"),
               "planned_date": goal["planned_date"], "priority": goal["priority"], "note": goal["note"],
               "saved": round(goal["saved_amount"] or 0, 2), "done": bool(goal["is_acquired"]),
               "bought": {k: bought[k] for k in ("day", "amount", "paid_from")} if bought else None}
        return out if goal["is_acquired"] else {**out, **plan(goal)}

    @app.route("/api/goals")
    def api_goals():
        savings = round(db.get_latest_savings_balance(), 2)
        goals = _goals(db)
        set_aside = round(sum(g["saved_amount"] or 0 for g in goals if not g["is_acquired"]), 2)
        return jsonify({
            "goals": [view(g) for g in goals], "savings": savings, "set_aside": set_aside,
            "free": round(savings - set_aside, 2), "emergency": emergency_suggestion(db),
            "categories": spending.choices(db), "today": date.today().isoformat(),
            "banks": [{"id": b["id"], "name": b["name"], "balance": round(db.get_account_balance(b), 2)}
                      for b in db.get_accounts("bank") if db.in_main_currency(b)],
        })

    @app.route("/api/goals", methods=["POST"])
    @json_errors
    @all_or_nothing(db)
    def api_goals_add():
        fields = fields_from(json_body(), None)
        goal_id = db.add_bucketlist_item(item_name=fields["item_name"], cost=fields["cost"])
        update(goal_id, **fields)
        db.log_event("BucketList", "added", entity_name=fields["item_name"], amount=fields["cost"])
        return jsonify({"ok": True, "id": goal_id})

    @app.route("/api/goals/<int:goal_id>", methods=["PUT"])
    @json_errors
    @all_or_nothing(db)
    def api_goals_update(goal_id):
        old = goal_or_error(goal_id)
        fields = fields_from(json_body(), old)
        if fields:
            update(goal_id, **fields)
        return jsonify({"ok": True})

    @app.route("/api/goals/<int:goal_id>", methods=["DELETE"])
    @json_errors
    @all_or_nothing(db)
    def api_goals_delete(goal_id):
        """The spending of a bought goal stays: the money is gone either way."""
        goal = goal_or_error(goal_id)
        db.delete_bucketlist_item(goal_id)
        db.log_event("BucketList", "deleted", entity_name=goal["item_name"], amount=goal["cost"])
        return jsonify({"ok": True})

    @app.route("/api/goals/<int:goal_id>/set-aside", methods=["POST"])
    @json_errors
    @all_or_nothing(db)
    def api_goals_set_aside(goal_id):
        """Set how much of the savings balance is meant for this goal. Moves no money."""
        goal = goal_or_error(goal_id)
        amount = parse_amount(json_body().get("amount"), "amount", zero=True)
        if goal["is_acquired"]:
            raise InputError("This one is already done")
        room = round(db.get_latest_savings_balance() - earmarked(db, exclude=goal_id), 2)
        # Lowering is always allowed: savings may have dropped below what was set aside.
        if amount > room + 0.005 and amount > (goal["saved_amount"] or 0):
            raise InputError(f"Your savings have {CUR} {max(room, 0):,.2f} for this goal. "
                             "The rest is set aside for others or isn't saved yet.")
        update(goal_id, saved_amount=amount)
        db.log_event("BucketList", "set_aside", entity_name=goal["item_name"],
                     description=f"{CUR} {goal['saved_amount'] or 0:,.2f} → {CUR} {amount:,.2f}", amount=amount)
        return jsonify({"ok": True})

    @app.route("/api/goals/<int:goal_id>/buy", methods=["POST"])
    @json_errors
    @all_or_nothing(db)
    def api_goals_buy(goal_id):
        goal, data = goal_or_error(goal_id), json_body()
        if goal["is_acquired"]:
            raise InputError("This one is already done")
        amount, day = parse_amount(data.get("amount"), "price"), parse_day(data.get("day"))
        if day > date.today().isoformat():
            raise InputError("That day hasn't come yet")
        paid_from = data.get("paid_from")
        if paid_from not in PAID_FROM:
            raise InputError("Choose how you paid")
        category = parse_category(db, data.get("category"))
        account = bank_or_error(db, data.get("account_id")) if paid_from == "bank" else None
        savings = round(db.get_latest_savings_balance(), 2)
        if paid_from == "savings":
            room = round(savings - earmarked(db, exclude=goal_id), 2)
            if amount > room + 0.005:
                raise InputError(f"Only {CUR} {max(room, 0):,.2f} of your savings isn't set aside for another goal")
        spending.record(db, day=day, amount=amount, category=category, merchant=goal["item_name"],
                        note="Paid from savings" if paid_from == "savings" else "",
                        source={"cash": "cash", "card": "card"}.get(paid_from, "manual"),
                        account_id=account["id"] if account else None, ref_kind="goal", ref_id=goal_id,
                        category_locked=category != spending.UNCATEGORISED)
        if paid_from == "savings":
            db.update_savings_balance(round(savings - amount, 2))
            db.log_event("Savings", "updated", amount=round(savings - amount, 2),
                         description=f"{CUR} {amount:,.2f} spent on {goal['item_name']}")
        take_off = paid_from == "bank" and data.get("take_off") is True
        if take_off:
            take_from_bank(db, account, amount, f"bought: {goal['item_name']}")
        update(goal_id, is_acquired=1, saved_amount=0, bought_json=json.dumps({
            "day": day, "amount": amount, "paid_from": paid_from, "saved_before": goal["saved_amount"] or 0,
            "account_id": account["id"] if take_off else None, "at": spending._now()}))
        db.log_event("BucketList", "bought", entity_name=goal["item_name"], amount=amount)
        return jsonify({"ok": True, "recount_cash": paid_from == "cash"})

    @app.route("/api/goals/<int:goal_id>/unbuy", methods=["POST"])
    @json_errors
    @all_or_nothing(db)
    def api_goals_unbuy(goal_id):
        goal = goal_or_error(goal_id)
        if not goal["is_acquired"]:
            raise InputError("This one isn't marked as done")
        bought = json.loads(goal["bought_json"]) if goal["bought_json"] else {}
        spending.remove(db, "goal", goal_id)
        note = ""
        if bought.get("paid_from") == "savings":
            db.update_savings_balance(round(db.get_latest_savings_balance() + bought["amount"], 2))
            db.log_event("Savings", "updated", amount=round(db.get_latest_savings_balance(), 2),
                         description=f"{CUR} {bought['amount']:,.2f} back from {goal['item_name']}")
        account = db.get_account(bought["account_id"]) if bought.get("account_id") else None
        if account and bank_checked_since(db, account, bought["at"]):
            note = f"{account['name']} was checked since, so its balance stays as it is."
        elif account:
            take_from_bank(db, account, -bought["amount"], f"undone: {goal['item_name']}")
        room = max(db.get_latest_savings_balance() - earmarked(db, exclude=goal_id), 0)
        update(goal_id, is_acquired=0, bought_json="",
               saved_amount=round(min(bought.get("saved_before", 0), room), 2))
        db.log_event("BucketList", "unacquired", entity_name=goal["item_name"], amount=goal["cost"])
        return jsonify({"ok": True, "note": note})
