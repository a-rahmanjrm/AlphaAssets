"""Everything a person has with their banks, in one answer: accounts, debit and credit cards,
certificates, loans and support numbers, grouped by bank.

Only reads. Every total is in the main currency; an account's own balance stays in its own.
"""
from __future__ import annotations

from features import bank_marks, banks, certificates, loans

NO_BANK = ""


def _numbers(account: dict) -> list[str]:
    return [d for d in (account.get("sms_digits") or "").split(",") if d]


def overview(db, helpers) -> dict:
    main = db.main_currency()
    groups, told = {}, bank_marks.senders(db)

    def group_of(mark: str, typed: str = "", account: dict | None = None) -> dict:
        """The group of the bank *mark* (bank_marks.py); of what was *typed*, where it is none of the list."""
        bank = banks.get_bank(mark)
        group = groups.setdefault(mark if bank else f"={typed.strip().casefold()}", {
            "name": bank["short"] if bank else typed.strip(), "full_name": bank["name_en"] if bank else "",
            "name_ar": bank["name_ar"] if bank else "", "mark": mark if bank else "", "country": bank.get("country", "") if bank else "",
            "hotline": "", "accounts": [], "cards": [], "certificates": [], "loans": [], "have": 0.0, "owe": 0.0})
        if account and account.get("hotline") and not group["hotline"]:
            group["hotline"] = account["hotline"]
        return group

    for b in helpers.bank_summaries():
        if b["unused"]:
            continue
        group = group_of(bank_marks.of_account(b, told), account=b)
        numbers = _numbers(b)
        group["accounts"].append({
            "id": b["id"], "name": b["name"], "product": banks.view(b)["product_label"], "account_number": b["account_number"],
            "hotline": b["hotline"], "balance": round(b["balance"], 2), "currency": b["currency"], "rate": b["fx_rate"],
            "in_main": b["in_main"], "counts_in_free": b["counts_in_disc"], "is_savings": b["is_savings"],
            "counted": b["counted"], "last_verified": b["last_verified"], "debit_cards": numbers})
        group["have" if (b["in_main"] or 0) >= 0 else "owe"] += abs(b["in_main"] or 0)
    for c in helpers.card_summaries():
        if c["unused"]:
            continue
        group = group_of(bank_marks.of_account(c, told), account=c)
        group["cards"].append({
            "id": c["id"], "name": c["name"], "digits": _numbers(c), "hotline": c["hotline"], "account_number": c["account_number"],
            "limit": c["credit_limit"], "available": round(c["available"], 2), "owed": round(max(c["raw_outstanding"], 0), 2),
            "due": round(max(c["statement_due"]["total"], 0), 2), "over_limit": c["available"] < -0.004,
            "last_verified": c["last_verified"]})
        group["owe"] += max(c["raw_outstanding"], 0)
    certs = certificates.listing(db, active_only=True)
    for c in certs:
        group = group_of(c["mark"], c["bank"])
        group["certificates"].append({k: c[k] for k in ("id", "name", "principal", "currency", "in_main", "rate_now", "maturity",
                                                        "days_left", "matured", "payout_label", "next_payment", "account_name")})
        group["have"] += c["in_main"] or 0
    said = loans.summary(db)
    for v in said["loans"]:
        # A card or an overdraft followed as a loan too is the same money as above.
        # One from a person, paid back as borrowed (qard), is no bank's.
        if v["status"] != "active" or v["kind"] in loans.ALREADY_IN_DISC or v["kind"] == "qard":
            continue
        group = group_of(v["mark"], v["lender"])
        group["loans"].append({k: v[k] for k in ("id", "name", "owed", "payment", "due_date", "months_left", "ends", "riba")})
        group["owe"] += v["owed"]
    out = sorted(groups.values(), key=lambda g: (g["name"] == NO_BANK, -g["have"] - g["owe"], g["name"]))
    for group in out:
        group["have"], group["owe"] = round(group["have"], 2), round(group["owe"], 2)
    accounts = [a for g in out for a in g["accounts"]]
    cards = [c for g in out for c in g["cards"]]
    return {
        "main": main, "banks": out, "riba_view": loans.riba_view(),
        "totals": {
            "accounts": round(sum(a["in_main"] or 0 for a in accounts if not a["is_savings"]), 2),
            "savings": round(sum(a["in_main"] or 0 for a in accounts if a["is_savings"]), 2),
            "certificates": certificates.totals(certs)["principal"],
            "cards_owed": round(sum(c["owed"] for c in cards), 2),
            "cards_available": round(sum(max(c["available"], 0) for c in cards), 2),
            "loans_owed": round(sum(v["owed"] for g in out for v in g["loans"]), 2),
            "have": round(sum(g["have"] for g in out), 2), "owe": round(sum(g["owe"] for g in out), 2)},
    }


NAV = ("banks", "/banks", "My banks",
       '<path d="M3 21h18M4 10h16L12 4zM6 10v8M10 10v8M14 10v8M18 10v8M4 18h16"/>')


def register(app, ctx) -> None:
    from flask import jsonify, render_template

    db = ctx.db

    @app.route("/banks")
    def banks_page():
        return render_template("banks.html")

    @app.route("/api/overview/banks")
    def api_banks_overview():
        with db.transaction():
            return jsonify({"ok": True, **overview(db, ctx.helpers)})
