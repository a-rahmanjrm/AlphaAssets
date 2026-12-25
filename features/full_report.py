"""The full report: one page with where everything stands today.

What is owed to banks and people, what people owe back, certificates, credit cards, cash and
accounts, this cycle's bills, donations and installments. Each figure comes from the module
that owns it, so it is the same one its own page shows; nothing here is worked out twice.
"""
from __future__ import annotations

import db_manager
from features import bank_overview, certificates, goals, loans


def _installments(db, helpers) -> list[dict]:
    out = []
    for p in helpers.installments():
        if p["status"] != "active" or p["remaining_months"] <= 0:
            continue
        done = p["months"] - p["remaining_months"]
        # The bank's own plan: its last month takes the rounding, so the two parts add up.
        paid = round(min(done * float(p["monthly_amount"]), float(p["total_amount"])), 2)
        out.append({"id": p["id"], "name": p["product"], "original": round(float(p["total_amount"]), 2), "paid": paid,
                    "left": round(float(p["total_amount"]) - paid, 2), "monthly": round(float(p["monthly_amount"]), 2),
                    "months": p["months"], "months_paid": done, "months_left": p["remaining_months"],
                    "ends": p["last_statement_period"] if p["is_cc_installment"] else p["end_date"][:7],
                    "card_name": p["card_name"]})
    return sorted(out, key=lambda p: (p["ends"], p["name"]))


def report(db, helpers) -> dict:
    disc = db.get_discretionary_balance()
    my_banks = bank_overview.overview(db, helpers)
    bank_loans = [{**v, "bank": g["name"]} for g in my_banks["banks"] for v in g["loans"]]
    cards = [{**c, "bank": g["name"]} for g in my_banks["banks"] for c in g["cards"]]
    overdrawn = [{"id": a["id"], "name": a["name"], "bank": g["name"], "owed": round(-a["in_main"], 2)}
                 for g in my_banks["banks"] for a in g["accounts"] if (a["in_main"] or 0) < -0.004]
    people = [{"uid": p["uid"], "name": p["full_name"], "balance": round(float(p["balance"]), 2)}
              for p in db.get_all_person_balances(include_archived=True) if abs(float(p["balance"])) > 0.005]
    owe_me = sorted((p for p in people if p["balance"] > 0), key=lambda p: -p["balance"])
    # A loan from a person (Loans page) is owed to a person, not to a bank.
    from_people = [{"uid": None, "name": v["name"], "balance": v["owed"]} for v in loans.summary(db)["loans"]
                   if v["status"] == "active" and v["kind"] == "qard"]
    i_owe = sorted([{**p, "balance": -p["balance"]} for p in people if p["balance"] < 0] + from_people, key=lambda p: -p["balance"])
    items = []
    for i in db.get_all_budget_items():
        amount = round(float(i["amount"]), 2)
        paid = amount if i["is_checked"] else round(min(float(i["paid_amount"] or 0), amount), 2)
        items.append({"id": i["id"], "name": i["description"] or i["category"], "category": i["category"], "amount": amount,
                      "paid": paid, "left": round(amount - paid, 2), "day": i["billing_day"] or None, "done": paid >= amount - 0.004})
    items.sort(key=lambda i: (i["done"], i["day"] or 99, i["name"]))
    certs = certificates.listing(db, active_only=True)
    target = round(float(db.get_setting("monthly_donation_target", "0") or 0), 2)
    given = round(db.get_current_period_donations_total(), 2)
    plans = _installments(db, helpers)
    total = lambda rows, key: round(sum(r[key] or 0 for r in rows), 2)      # noqa: E731
    savings = round(db.get_latest_savings_balance(), 2)
    accounts = [{**a, "bank": g["name"]} for g in my_banks["banks"] for a in g["accounts"]]
    have = round(total([a for a in accounts if (a["in_main"] or 0) > 0], "in_main") + disc["cash_balance"] + savings
                 + my_banks["totals"]["certificates"] + total(owe_me, "balance"), 2)
    # A card's own debt already holds its installments: only the other plans are added.
    off_card = [p for p in plans if not p["card_name"]]
    owe = round(my_banks["totals"]["owe"] + total(i_owe, "balance") + total(off_card, "left"), 2)
    return {
        "today": db_manager.date.today().isoformat(), "main": db.main_currency(), "riba_view": loans.riba_view(),
        "free": disc["discretionary"], "have": have, "owe": owe, "net": round(have - owe, 2),
        "bank_debts": {"loans": bank_loans, "cards": [c for c in cards if c["owed"] > 0], "overdrawn": overdrawn,
                       "total": my_banks["totals"]["owe"]},
        "people": {"i_owe": i_owe, "owe_me": owe_me, "i_owe_total": total(i_owe, "balance"), "owe_me_total": total(owe_me, "balance")},
        "certificates": {"rows": certs, **certificates.totals(certs)},
        "cards": {"rows": cards, "limit": total(cards, "limit"), "available": my_banks["totals"]["cards_available"],
                  "due": total(cards, "due"), "owed": my_banks["totals"]["cards_owed"]},
        "cash": {"cash": disc["cash_balance"], "accounts": accounts, "accounts_total": round(total(accounts, "in_main"), 2),
                 "savings": savings, "for_goals": goals.earmarked(db)},
        "bills": {"rows": items, "paid": total(items, "paid"), "left": total(items, "left"), "total": total(items, "amount"),
                  "paid_count": sum(1 for i in items if i["done"]), "count": len(items), "period": db.get_budget_period()},
        "donation": {"target": target, "given": given, "left": round(max(target - given, 0), 2)},
        "installments": {"rows": plans, "original": total(plans, "original"), "paid": total(plans, "paid"),
                         "left": total(plans, "left"), "monthly": total(plans, "monthly")},
    }


NAV = ("full-report", "/full-report", "Full report",
       '<path d="M6 2h9l5 5v15H6z"/><path d="M14 2v6h6M9 13h7M9 17h7M9 9h2"/>')


def register(app, ctx) -> None:
    from flask import jsonify, render_template

    db = ctx.db

    @app.route("/full-report")
    def full_report_page():
        return render_template("full_report.html")

    @app.route("/api/report/full")
    def api_full_report():
        with db.transaction():
            return jsonify({"ok": True, **report(db, ctx.helpers)})
