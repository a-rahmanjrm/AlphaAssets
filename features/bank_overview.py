"""Everything a person has with their banks, in one answer: accounts, debit and credit cards,
certificates, loans and support numbers, grouped by bank.

Only reads. Every total is in the main currency; an account's own balance stays in its own.
"""
from __future__ import annotations

from features import banks, certificates, loans

NO_BANK = ""


def _numbers(account: dict) -> list[str]:
    return [d for d in (account.get("sms_digits") or "").split(",") if d]


def overview(db, helpers) -> dict:
    main = db.main_currency()
    names, groups = {}, {}

    def bank_of(account: dict | None, typed: str = "") -> str:
        """The bank's short name: the one chosen for the account, else what was typed."""
        found = banks.get_bank((account or {}).get("bank_code"))
        name = (found["short"] or found["name_en"]) if found else typed.strip()
        # "CIB" typed on a loan is the CIB of the accounts.
        name = names.setdefault(name.casefold(), name)
        group = groups.setdefault(name, {"name": name, "full_name": "", "name_ar": "", "hotline": "", "accounts": [],
                                         "cards": [], "certificates": [], "loans": [], "have": 0.0, "owe": 0.0})
        if found:
            group.update(full_name=found["name_en"], name_ar=found["name_ar"])
        if account and account.get("hotline") and not group["hotline"]:
            group["hotline"] = account["hotline"]
        return name

    every = {a["id"]: a for a in db.get_all_accounts()}
    by_name = {a["name"].casefold(): a for a in every.values() if a["bank_code"]}
    for b in helpers.bank_summaries():
        if b["unused"]:
            continue
        group = groups[bank_of(b)]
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
        group = groups[bank_of(c)]
        group["cards"].append({
            "id": c["id"], "name": c["name"], "digits": _numbers(c), "hotline": c["hotline"], "account_number": c["account_number"],
            "limit": c["credit_limit"], "available": round(c["available"], 2), "owed": round(max(c["raw_outstanding"], 0), 2),
            "due": round(max(c["statement_due"]["total"], 0), 2), "over_limit": c["available"] < -0.004,
            "last_verified": c["last_verified"]})
        group["owe"] += max(c["raw_outstanding"], 0)
    certs = certificates.listing(db, active_only=True)
    for c in certs:
        account = every.get(c["account_id"])
        group = groups[bank_of(None, c["bank"]) if c["bank"] else bank_of(account)]
        group["certificates"].append({k: c[k] for k in ("id", "name", "principal", "currency", "in_main", "rate_now", "maturity",
                                                        "days_left", "matured", "payout_label", "next_payment", "account_name")})
        group["have"] += c["in_main"] or 0
    said = loans.summary(db)
    for v in said["loans"]:
        # A card or an overdraft followed as a loan too is the same money as above.
        # One from a person, paid back as borrowed (qard), is no bank's.
        if v["status"] != "active" or v["kind"] in loans.ALREADY_IN_DISC or v["kind"] == "qard":
            continue
        account = by_name.get(v["lender"].casefold()) if v["lender"] else every.get(v["account_id"])
        group = groups[bank_of(account, v["lender"] or "")]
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
