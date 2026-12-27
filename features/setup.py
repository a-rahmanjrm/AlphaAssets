"""First steps: the short checklist a new database shows on its dashboard.

A step is done when the data it asks for exists, so doing it on its own page counts
too. The card goes away for good once every step is done, or when the user hides it.
Databases that already have history never see it.
"""
from flask import jsonify

STATE = "setup_state"   # app_settings: 'open', then 'done' (finished) or 'hidden' (closed)


def migrate(conn) -> None:
    if conn.execute("SELECT 1 FROM app_settings WHERE key = ?", (STATE,)).fetchone():
        return
    used = any(conn.execute(f"SELECT 1 FROM {table} LIMIT 1").fetchone()
               for table in ("balances", "transactions", "budget_items", "disc_log", "debt_transactions"))
    conn.execute("INSERT INTO app_settings (key, value) VALUES (?, ?)", (STATE, "done" if used else "open"))
    conn.commit()


def steps(db) -> list[dict]:
    banks = db.get_accounts("bank")
    bank_ready = len(banks) > 1 or any(
        b["last_verified"] or b.get("bank_code") or b.get("sms_digits")
        or b["name"] != b["balance_key"] or db.get_account_balance(b)
        for b in banks)
    return [
        {"key": "bank", "title": "Add your bank account",
         "detail": "Its name and what's in it today", "done": bool(bank_ready), "href": "/accounts"},
        {"key": "cash", "title": "Count your cash",
         "detail": "What's in your wallet. Zero is fine",
         "done": bool(db.get_setting("cash_verified_at", "") or db.get_setting("cash_denominations", ""))},
        {"key": "payday", "title": "Say how you're paid",
         "detail": "So a new month starts when your money does",
         "done": bool(db.get_setting("pay_day", "")), "href": "/paydays?from=dashboard"},
        {"key": "bills", "title": "Add your first bills",
         "detail": "Rent, electricity, internet: what you pay every month",
         "done": bool(db.get_all_budget_items()), "href": "/budget?add=1"},
    ]


def register(app, ctx) -> None:
    db = ctx.db

    @app.route("/api/setup")
    def api_setup():
        if db.get_setting(STATE, "done") != "open":
            return jsonify({"show": False, "steps": []})
        todo = steps(db)
        finished = all(step["done"] for step in todo)
        if finished:
            db.set_setting(STATE, "done")
        return jsonify({"show": not finished, "finished": finished, "steps": todo})

    @app.route("/api/setup/hide", methods=["POST"])
    def api_setup_hide():
        db.set_setting(STATE, "hidden")
        return jsonify({"ok": True})
