"""What the savings are worth: cash put aside, gold, silver, and the savings accounts that
Free to spend leaves out. Certificates and what is meant for goals are said apart: the first
can't be touched until they end, the second is a part of the cash put aside.

Cash in the pocket isn't in it, nor are other assets (a car, a flat). Nothing here changes
Free to spend, except moving money between an account and the savings, which the person types.
"""
from __future__ import annotations

from features import certificates, goals, metals
from features.spending import InputError, all_or_nothing, bank_or_error, json_body, json_errors, parse_amount
from money_words import CUR

POTS = {"savings": "Savings", "backup": "Backup fund"}


def _of_metal(metal: str, assets: list[dict]) -> dict:
    """Today's worth where weight and purity are known, else the value the person typed (*typed*: how many of those)."""
    mine = [a for a in assets if metals.metal_of(a) == metal]
    now = [a["metal"]["now"] if a["metal"] else None for a in mine]
    grams = [a["metal"]["grams"] if a["metal"] else None for a in mine]
    return {"key": metal, "amount": round(sum(a["estimated_value_egp"] if n is None else n for a, n in zip(mine, now)), 2),
            "count": len(mine), "typed": now.count(None), "grams": None if None in grams else round(sum(grams), 4)}


def worth(db, banks: list[dict], life_plan: bool) -> dict:
    """{total, parts, apart, without_rate, note}, all in the main currency. *without_rate*: savings accounts in a
    currency nobody knows the rate of; they are left out of the total, and the pages say so."""
    saved = round(db.get_latest_savings_balance(), 2)
    backup = round(db.get_latest_backup_balance(), 2) if life_plan else 0.0     # off the record while the plan is off
    assets = metals.with_worth(db, [dict(a) for a in db.get_all_assets()])
    kept = [b for b in banks if not b["counts_in_disc"]]
    gold, silver = _of_metal("gold", assets), _of_metal("silver", assets)
    parts = [{"key": "cash", "amount": round(saved + backup, 2), "savings": saved, "backup": backup}, gold, silver,
             {"key": "accounts", "amount": round(sum(b["in_main"] or 0 for b in kept), 2), "count": len(kept)}]
    running = certificates.listing(db, active_only=True)
    meant = [g for g in db.get_all_bucketlist_items() if not g["is_acquired"] and (g["saved_amount"] or 0) > 0]
    return {
        "total": round(sum(p["amount"] for p in parts), 2), "parts": parts,
        "without_rate": [b["name"] for b in kept if b["in_main"] is None],
        "apart": {"certificates": {"amount": round(sum(c["in_main"] or 0 for c in running), 2), "count": len(running),
                                   "ends": min((c["maturity"] for c in running), default="")},
                  "goals": {"amount": goals.earmarked(db), "count": len(meant)}},
        "note": metals.note(db) if gold["count"] or silver["count"] else ""}


def register(app, ctx) -> None:
    from flask import jsonify
    db = ctx.db

    @app.route("/api/savings/move", methods=["POST"])
    @json_errors
    @all_or_nothing(db)
    def api_savings_move():
        """{"way": "in"|"out", "amount", "account_id", "pot": "savings"|"backup"}: the person moved this much from
        one of their accounts into the savings, or back. Cash is counted in banknotes, so it isn't offered."""
        data = json_body()
        way, pot = data.get("way"), data.get("pot", "savings")
        if way not in ("in", "out"):
            raise InputError("Choose whether you put money in or take it out")
        if pot not in POTS or pot == "backup" and not ctx.helpers.life_plan_on():
            raise InputError("Choose where you keep it")
        amount, account = parse_amount(data.get("amount")), bank_or_error(db, data.get("account_id"))
        there = round(db.get_account_balance(account), 2)
        kept = round(db.get_latest_backup_balance() if pot == "backup" else db.get_latest_savings_balance(), 2)
        if way == "in" and amount > there + 0.005:
            raise InputError(f"{account['name']} has only {CUR} {max(there, 0):,.2f}. If it has more, correct its balance first.")
        if way == "out":
            free = kept if pot == "backup" else round(kept - goals.earmarked(db), 2)
            if amount > kept + 0.005:
                raise InputError(f"There is only {CUR} {max(kept, 0):,.2f} in it")
            if amount > free + 0.005:
                raise InputError(f"Only {CUR} {max(free, 0):,.2f} of your savings isn't set aside for a goal")
        sign = 1 if way == "in" else -1
        before = db.get_discretionary_balance()["discretionary"]
        db.set_account_balance(account, round(there - sign * amount, 2))
        (db.update_backup_balance if pot == "backup" else db.update_savings_balance)(round(kept + sign * amount, 2))
        note = f"{CUR} {amount:,.2f} " + (f"moved to {POTS[pot].lower()}" if way == "in" else f"taken from {POTS[pot].lower()}")
        db.log_disc_event(account["name"], before, db.get_discretionary_balance()["discretionary"], note)
        db.log_event("Savings", "moved", entity_name=account["name"], description=note, amount=amount)
        return jsonify({"ok": True})
