"""A practice WFA server full of invented data, for building and testing the native apps.

    python docs/native/server/sandbox.py               # http://127.0.0.1:5099
    python docs/native/server/sandbox.py --lan         # also reachable from phones on this network
    python docs/native/server/sandbox.py --code        # lina's sign-in code for now (each works once)
    python docs/native/server/sandbox.py --rates       # with invented exchange rates and gold prices; without them a foreign charge asks for its amount
    python docs/native/server/sandbox.py --payday      # just before nour's paycheck, with figures nobody checked for a while
    python docs/native/server/sandbox.py --more        # also a savings account, one in dollars, certificates, a bill in dollars and a card over its limit (with invented rates)
    python docs/native/server/sandbox.py --months      # as if nour had used it for four months, so the reports have something to compare
    python docs/native/server/sandbox.py --shared      # nour and sami keep debts together, with questions waiting on both sides
    python docs/native/server/sandbox.py --live        # pages and scripts straight from this folder: a change shows when the page is loaded again

It copies this checkout's code (never its databases) into a temporary folder, fills a new
database there, and deletes the folder when it stops. Sign in with:
    nour / sandbox-pass-9     the owner, with something on every screen
    sami / sandbox-pass-9     an ordinary person with an empty database (the first steps)
    lina / sandbox-pass-9     the same, with two-step sign-in: LINA_KEY below, for an authenticator app
From an Android emulator the address is http://10.0.2.2:5099.
Needs what the app itself needs: pip install -r requirements.txt
"""
import argparse
import datetime as dt
import json
import os
import shutil
import sys
import tempfile
import time
from pathlib import Path

PASSWORD = "sandbox-pass-9"
LINA_KEY = "MFRGGZDFMZTWQ2LKNNWG23TPOBYXE43U"   # invented, for this practice server only
PHONES = {"nour": "+201000000001", "sami": "+201000000002", "lina": "+201000000003"}   # invented
SHOPS = [("Carrefour", "Groceries", 780), ("Seoudi", "Groceries", 460), ("Talabat", "Eating Out & Fun", 260),
         ("Starbucks", "Eating Out & Fun", 140), ("Uber", "Transport & Fuel", 95), ("El Ezaby Pharmacy", "Health", 320),
         ("Zara", "Clothing", 1450), ("Cinema", "Eating Out & Fun", 300)]
BUDGET = [("Housing & Rent", "Rent", 9000, 1), ("Utility Bills", "Electricity", 850, 12),
          ("Phone & Internet", "Home Internet", 620, 18), ("Groceries", "Groceries", 5200, 0),
          ("Transport & Fuel", "Fuel", 1800, 0), ("Family & Kids", "Help for Parents", 2500, 3),
          ("Subscriptions", "Netflix", 240, 27), ("Subscriptions", "Spotify", 90, 8),
          ("Eating Out & Fun", "Outings", 1500, 0), ("Savings", "Emergency Fund", 3000, 0)]
CARD_BUYS = [(34, 1450.0, "CARREFOUR MAADI"), (29, 640.5, "SHELL ZAMALEK"), (21, 2199.0, "ZARA CITY STARS"),
             (12, 389.0, "TALABAT"), (6, 975.25, "SEOUDI MARKET"), (2, 220.0, "STARBUCKS")]
PEOPLE = [("Sample Friend", "Gave", 1800, "Lunch and tickets", 14), ("Mona Example", "Gave", 650, "Pharmacy", 8),
          ("Karim Example", "Got", 2400, "Borrowed for the car", 25), ("Ali Example", "Got", 300, "Taxi", 5)]


def start_app(root: Path):
    """Import the app from a copy of its code, with its data in the same temporary folder."""
    code = root / "WFA"
    shutil.copytree(Path(__file__).resolve().parents[3], code, ignore=shutil.ignore_patterns(
        ".git", "android", "native", "docs", "tests", "__pycache__", "*.db", "*.db.bak*", ".venv", "venv"))
    os.environ.update(WFA_SECRET_KEY="sandbox-only-key", WFA_ADMIN_USER="nour", WFA_ADMIN_PASSWORD=PASSWORD,
                      WFA_FX="0", WFA_LLM_URL="", WFA_SMS_WORKER="0", WFA_HTTPS="", WFA_CARRIER="")
    sys.path.insert(0, str(code))
    sys.dont_write_bytecode = True
    import app as wfa
    import vault
    assert Path(wfa.DATA_DIR).resolve() == root.resolve(), "this must never open real data"
    conn = vault.connect(root / "auth.db", read_only=True)
    for (file,) in conn.execute("SELECT db_file FROM workspaces").fetchall():
        assert root.resolve() in Path(file).resolve().parents, "this must never open real data"
    conn.close()
    return wfa


def months(book, today, bank: int, call, get) -> None:
    """The four months before this one: paychecks, savings, the budget and what was ticked of it, a loan that goes down, and advice that was followed."""
    def back(n, day=1):
        year, month = divmod(today.year * 12 + today.month - 1 - n, 12)
        return dt.date(year, month + 1, min(day, 28)).isoformat()

    def later(period, n):
        year, month = divmod(int(period[:4]) * 12 + int(period[5:7]) - 1 + n, 12)
        return f"{year}-{month + 1:02d}"

    def put(table, **row):
        book._execute(f"INSERT INTO {table} ({', '.join(row)}) VALUES ({', '.join('?' * len(row))})", tuple(row.values()))

    cycle, need = get(f"/api/paycheck/readiness?account_id={bank}")["cycle"]["period"], {"Eating Out & Fun": "want", "Subscriptions": "want", "Savings": "save"}
    items = get("/api/budget")["items"]
    for n, pay, saved, given in ((4, 34000, 14000, 300), (3, 34000, 17500, 450), (2, 36500, 16000, 200), (1, 38000, 23500, 500)):
        day = back(n, today.day)
        split = {**get(f"/api/paycheck/split?amount={pay}"), "cycle": {"period": later(cycle, -n), "reset_count": 7}}
        put("paycheck_runs", created_at=f"{day} 10:00:00", applied_at=f"{day} 10:01:00", account_id=bank, paycheck_amount=pay, status="applied", cycle_period=later(cycle, -n),
            applied_seq=5 - n, disc_before=2100 + 350 * n, disc_after=pay - 19000, split_json=json.dumps(split))
        book._execute("INSERT OR REPLACE INTO pay_cycles (period, how, started_on, run_id) SELECT cycle_period, 'run', ?, MAX(id) FROM paycheck_runs", (day,))
        put("balances", record_date=back(n, 26), balance_type="Savings_Account", amount=saved)
        put("donations", donation_date=back(n, 14), amount=given, description="Food bank")
        plan = [{"id": i["id"], "name": i["description"], "category": i["category"], "amount": round(i["amount"] * (1 - n / 50), 2), "billing_day": i["billing_day"], "need": need.get(i["category"], "need")} for i in items]
        for kind, period in (("month", back(n)[:7]), ("cycle", later(cycle, -n))):
            put("month_plans", kind=kind, period=period, taken_on=back(n), planned=round(sum(i["amount"] for i in plan if i["need"] != "save"), 2), items_json=json.dumps(plan))
        for k, item in enumerate(i for i in plan if i["billing_day"] and not (n == 2 and i["name"] == "Electricity")):          # one bill nobody recorded
            ref, paid = 9000 + 100 * n + k, back(n, item["billing_day"] + (6 if (n + k) % 5 == 0 else 0))                          # and a few that were late
            put("budget_history", id=ref, logged_at=f"{paid} 09:00:00", item_id=item["id"], item_description=item["name"], category=item["category"], amount=item["amount"], action="checked")
            put("spending", day=paid, amount=item["amount"], category=item["category"], merchant=item["name"], merchant_key=item["name"].lower(), source="budget", ref_kind="budget", ref_id=f"h{ref}",
                need=item["need"], is_subscription=int(item["category"] == "Subscriptions"))
    loan = next(row for row in get("/api/loans")["summary"]["loans"] if row["name"] == "Car loan")["id"]
    book._execute("UPDATE loans SET created_at = ?, start_date = ?, opening_month = ? WHERE id = ?", (f"{back(4)} 09:00:00", back(11, 5), back(5)[:7], loan))
    for n, day in ((4, 5), (3, 9), (2, 5), (1, 4)):
        call("POST", f"/api/loans/{loan}/pay", {"kind": "due", "period": back(n)[:7], "day": back(n, day)})
    for n, rule, metric, better, was, text in ((3, "category_over", "category:Eating Out & Fun", "lower", 5200, "Eating Out & Fun was EGP 1,900.00 above your average. Aim for EGP 3,300.00 this time."),
                                               (3, "savings_low", "saved", "higher", 9000, "Put EGP 3,000.00 into savings on the day the paycheck arrives.")):
        for kind in ("month", "cycle"):
            put("coach_actions", rule=rule, subject="practice", kind=kind, period=back(n)[:7], text=text, metric=metric, better=better, baseline=was, status="accepted",
                shown_at=f"{back(n)} 08:00:00", decided_at=f"{back(n)} 08:05:00")


def fill(wfa, payday: bool = False, history: bool = False) -> None:
    today = dt.date.today()
    http, problems = wfa.app.test_client(), []

    def ago(days):
        return (today - dt.timedelta(days=days)).isoformat()

    def call(method, path, body=None):
        r = http.open(path, method=method, data=json.dumps(body or {}), content_type="application/json")
        if r.status_code != 200:
            problems.append((method, path, body, r.status_code, r.get_data(as_text=True)[:160]))
        return r.get_json(silent=True)

    def post(path, body=None):
        return call("POST", path, body)

    def get(path):
        return http.get(path).get_json()

    assert http.post("/login", data={"username": "nour", "password": PASSWORD}).status_code == 302
    nour = wfa.auth.get_user_by_name("nour")["id"]
    wfa.auth.accept_terms(nour, wfa.accounts_auth.TERMS_VERSION)
    wfa.auth.set_phone(nour, PHONES["nour"])
    wfa.auth.confirm_phone(nour)
    wfa.auth.set_meta(wfa.accounts_auth.OWNER_PHONE_SHOWN, "1")
    wfa.auth.set_life_plan(nour, True)
    if not wfa.auth.get_user(nour)["active_workspace_id"]:
        post("/api/workspaces", {"name": "Home"})

    post("/api/life/settings", {"paycheck_donation_percent": 10})
    accounts = get("/api/accounts")
    bank, card = accounts["banks"][0]["id"], accounts["cards"][0]["id"]
    call("PUT", f"/api/accounts/{bank}", {"name": "Main Bank", "sms_digits": "4444,5555", "bank_code": "cib",
                                          "product_type": "current"})
    post("/api/dashboard/payroll", {"account_id": bank, "amount": 61250.4, "description": "Checked"})
    post("/api/accounts", {"kind": "bank", "name": "Second Bank", "balance": 8200, "sms_digits": "7777"})
    call("PUT", f"/api/accounts/{card}", {"name": "Gold Card", "credit_limit": 60000, "cutoff_day": 0,
                                          "sms_digits": "1111", "bank_code": "cib", "product_type": "credit_card"})
    post("/api/accounts", {"kind": "card", "name": "Store Card", "credit_limit": 20000, "cutoff_day": 5,
                           "sms_digits": "3333"})
    post("/api/dashboard/cash", {"denominations": {"200": 6, "100": 3, "50": 4, "10": 7}})
    post("/api/dashboard/cc-balance", {"card_id": card, "balance": 52500, "date": ago(40), "description": "Opening"})
    for days, amount, shop in CARD_BUYS:
        post("/api/cc/transaction", {"card_id": card, "amount": amount, "type": "Debit", "description": shop,
                                     "date": ago(days)})
    for category, name, amount, day in BUDGET:
        post("/api/budget", {"category": category, "description": name, "amount": amount, "billing_day": day})
    items = {i["description"]: i["id"] for i in get("/api/budget")["items"]}
    for name in ("Rent", "Help for Parents", "Spotify"):
        post(f"/api/budget/{items[name]}/check")
    post(f"/api/budget/{items['Groceries']}/pay", {"amount": 2100})
    for name, kind, amount, what, days in PEOPLE:
        post("/api/debt-transaction", {"name": name, "type": kind, "amount": amount, "description": what,
                                       "date": ago(days)})
    post("/api/installments", {"product": "Laptop", "total_amount": 24000, "months": 12, "plan_type": "triple_zero",
                               "start_date": ago(100), "is_cc": True, "card_id": card})
    post("/api/installments", {"product": "Sofa set", "total_amount": 9000, "months": 10, "plan_type": "with_fees",
                               "fee_amount": 500, "start_date": ago(75), "payment_day": 15})
    post("/api/donations/target", {"target": 1500})
    post("/api/donations", {"amount": 400, "description": "Food bank"})
    post("/api/savings", {"amount": 26000})
    post("/api/life/backup", {"amount": 18000})
    post("/api/assets", {"asset_name": "Gold", "quantity": 20, "unit": "g", "value": 128000})

    def ahead(days):
        return (today + dt.timedelta(days=days)).isoformat()
    for goal, aside in (({"name": "Emergency fund", "target": 60000, "type": "emergency", "priority": 1}, 15000),
                        ({"name": "Weekend in Dahab", "target": 7000, "type": "treat", "priority": 2,
                          "planned_date": ahead(70)}, 2500),
                        ({"name": "New phone", "target": 22000, "type": "needed", "priority": 3,
                          "planned_date": ahead(200)}, 0)):
        made = post("/api/goals", goal)
        if aside:
            post(f"/api/goals/{made['id']}/set-aside", {"amount": aside})
    post("/api/next-month/copy-budget")
    post("/api/next-month/expected", {"amount": 38000})
    post("/api/marriage/plan", {"enabled": True})
    post("/api/marriage/settings", {"target": f"{today.year + 1}-10", "budget": 250000, "fund_balance": 20000,
                                    "monthly_saving": 6000})
    post("/api/marriage/purchases", {"category": "Kitchen", "room": "Kitchen", "name": "Fridge", "estimate": 32000,
                                     "planned_month": f"{today.year + 1}-04"})
    post("/api/marriage/contributions", {"name": "Family gift", "amount": 30000,
                                         "expected_month": f"{today.year + 1}-05"})
    post("/api/loans", {"kind": "bank", "name": "Car loan", "lender": "Main Bank", "method": "reducing",
                        "principal": 120000, "annual_rate": 24, "months": 36, "start_date": ago(210), "due_day": 5,
                        "paid_months": 6})
    post("/api/loans", {"kind": "qard", "name": "From uncle", "lender": "Uncle", "method": "free",
                        "principal": 12000, "months": 12, "start_date": ago(60), "due_day": 20})
    for n in range(1, 118, 3):
        shop, category, usual = SHOPS[(n // 3) % len(SHOPS)]
        post("/api/spending", {"source": "cash", "amount": round(usual * (0.8 + (n % 7) / 14), 2), "day": ago(n),
                               "category": category, "merchant": shop, "anyway": True})
    for limit in ({"kind": "wants_spend", "period": "month", "amount": 4000},
                  {"kind": "bank_below", "target": str(bank), "amount": 5000},
                  {"kind": "category_spend", "target": "Eating Out & Fun", "period": "month", "amount": 2000}):
        post("/api/alerts/limits", limit)
    post("/api/alerts/waits", {"what": "Headphones", "amount": 2600, "category": "Other"})

    book = wfa._manager_for(wfa.auth.get_workspace(wfa.auth.get_user(nour)["active_workspace_id"])["db_file"])
    if history:
        months(book, today, bank, call, get)

    ready = get(f"/api/paycheck/readiness?account_id={bank}")
    paid = post("/api/dashboard/payroll", {
        "mode": "paycheck", "account_id": bank, "paycheck_amount": 38000, "balance_after": 99125.4,
        "description": "Salary",
        "precheck": {"banks": {}, "cards": {}, "confirmed": [row["key"] for row in ready["rows"]]}})
    post("/api/paycheck/apply", {"run_id": paid["run_id"], "amount": 38000})

    # Bank messages after the paycheck: a clear one, an unknown card, a foreign charge, an Arabic one.
    def day(days):
        return (today - dt.timedelta(days=days)).strftime("%d/%m/%y")
    for text in (
            f"Your credit card ending with#1111 was charged for EGP 120.00 at SAMPLE CAFE on {day(1)} at 11:30."
            " Card available limit is EGP 46406.25.",
            f"Your credit card ending with#9999 was charged for EGP 450.00 at SAMPLE SHOP on {day(0)} at 00:05."
            " Card available limit is EGP 1000.00.",
            f"Your credit card ending with#1111 was charged for USD 9.99 at SAMPLE APP on {day(0)} at 00:10."
            " Card available limit is EGP 46000.00.",
            f"تم خصم EGP 125.00 من بطاقة الخصم المباشر # **5555 باستخدام Apple Pay عند SAMPLE BAKERY في {day(0)} 00:15"
            "الرصيد المتاح EGP99000.40."):
        post("/api/bank-sms/paste", {"text": text})

    if payday:   # as if that paycheck never came
        post(f"/api/paycheck/{paid['run_id']}/undo")
        for name in ("Rent", "Help for Parents", "Spotify"):
            post(f"/api/budget/{items[name]}/check", {"to": True})
        post(f"/api/budget/{items['Groceries']}/pay", {"amount": 2100})
        ids = {a["name"]: a["id"] for kind in ("banks", "cards") for a in get("/api/accounts")[kind]}
        book.mark_account_verified(ids["Second Bank"], ago(9))
        book.mark_account_verified(ids["Gold Card"], ago(20))
        book.set_setting("cash_verified_at", ago(12))
        book.set_setting("debts_verified_at", ago(30))

    for name in ("sami", "lina"):
        person = wfa.auth.create_user(name, PASSWORD, terms_version=wfa.accounts_auth.TERMS_VERSION, phone=PHONES[name])
        wfa.auth.confirm_phone(person)
        wfa.auth.set_active_workspace(person, wfa._new_workspace(person, "Home"))
    wfa.auth._execute("UPDATE users SET totp_secret = ? WHERE id = ?", (LINA_KEY, person))
    if problems:
        print("These calls were refused:", *problems, sep="\n  ")
    dash = get("/api/dashboard")
    print(f"Free to spend for nour: EGP {dash['disc']:,.2f}")


def shared(wfa) -> None:
    """Debts nour and sami keep together: one agreed, and questions waiting on both sides."""
    today = dt.date.today()

    def sign_in(name):
        http = wfa.app.test_client()
        http.post("/login", data={"username": name, "password": PASSWORD})

        def send(path, body=None, method="POST"):
            r = http.open(path, method=method, json={} if body is None else body)
            assert r.status_code == 200, (path, r.status_code, r.get_data(as_text=True)[:200])
            return r.get_json()
        return send
    nour, sami = sign_in("nour"), sign_in("sami")
    friend = nour("/api/debt-transaction", {"name": "Sami Example", "type": "Gave", "amount": 1500, "phone": "010 0000 0002", "date": (today - dt.timedelta(days=9)).isoformat(),
                                            "due": (today + dt.timedelta(days=12)).isoformat(), "description": "Laptop repair"})["uid"]
    nour(f"/api/persons/{friend}/connect", {"who": "sami"})
    ask = sami("/api/debts/asks", method="GET")["asks"][0]
    me = sami(f"/api/debts/asks/{ask['id']}", {"yes": True, "name": "Nour"})["uid"]
    nour("/api/debt-transaction", {"uid": friend, "type": "Gave", "amount": 220, "description": "Dinner"})
    sami(f"/api/persons/{me}/pay", {"amount": 400})
    sami("/api/debt-transaction", {"uid": me, "type": "Gave", "amount": 2000, "description": "Concert tickets", "due": today.isoformat()})


def more(wfa) -> None:
    """Savings and dollar accounts, certificates, a bill in dollars and a card over its limit."""
    http, today = wfa.app.test_client(), dt.date.today()

    def send(path, body, method="POST"):
        r = http.open(path, method=method, json=body)
        assert r.status_code == 200, (path, r.status_code, r.get_data(as_text=True)[:200])
        return r.get_json()

    http.post("/login", data={"username": "nour", "password": PASSWORD})
    send("/api/accounts", {"kind": "bank", "name": "Dollar account", "balance": 1200, "currency": "USD", "account_number": "100200300"})
    send("/api/accounts", {"kind": "bank", "name": "Savings account", "balance": 45000, "is_savings": True, "bank_code": "nbe",
                           "product_type": "savings"})
    main_bank = http.get("/api/accounts").get_json()["banks"][0]["id"]
    bought = lambda months: (today - dt.timedelta(days=30 * months)).isoformat()
    send("/api/certificates", {"name": "Three years, monthly", "bank": "CIB", "principal": 100000, "currency": "EGP", "started_on": bought(7),
                               "term_months": 36, "rates": [18], "payout": "monthly", "account_id": main_bank, "at_maturity": "ask"})
    send("/api/certificates", {"name": "Falling rate", "bank": "NBE", "principal": 50000, "currency": "EGP", "started_on": bought(13),
                               "term_months": 36, "rates": [27, 22, 17], "payout": "quarterly", "at_maturity": "withdraw"})
    send("/api/certificates", {"name": "One year, ends soon", "bank": "Banque Misr", "principal": 80000, "currency": "EGP", "started_on": (today - dt.timedelta(days=345)).isoformat(),
                               "term_months": 12, "rates": [21], "payout": "monthly", "account_id": main_bank, "at_maturity": "ask", "past_received": True, "donate": True})
    send("/api/budget", {"category": "Subscriptions", "description": "Claude", "currency": "USD", "foreign_amount": 20, "billing_day": 22,
                         "is_subscription": True})
    send("/api/bank-sms/paste", {"text": f"Your credit card #3333 was charged for EGP 149.99 at SAMPLE BILL on {today:%d/%m/%y} at 02:20. "
                                         "You are over the limit by 512.10 and the available international limit to use is EGP 9000"})


def main() -> None:
    ask = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ask.add_argument("--port", type=int, default=5099)
    ask.add_argument("--lan", action="store_true", help="listen on this network, for real phones")
    ask.add_argument("--code", action="store_true", help="print lina's sign-in code for now, and stop")
    ask.add_argument("--rates", action="store_true", help="with invented exchange rates")
    ask.add_argument("--payday", action="store_true", help="just before the month's paycheck")
    ask.add_argument("--months", action="store_true", help="with four months of history")
    ask.add_argument("--shared", action="store_true", help="with debts that nour and sami keep together")
    ask.add_argument("--more", action="store_true", help="with savings, dollars, certificates and an over-limit card")
    ask.add_argument("--live", action="store_true", help="pages and scripts straight from this folder")
    args = ask.parse_args()
    if args.code:
        sys.path.insert(0, str(Path(__file__).resolve().parents[3]))
        from two_step import code_at
        return print(code_at(LINA_KEY, int(time.time() // 30)))
    home = tempfile.mkdtemp(prefix="wfa-sandbox-")
    root = Path(home).resolve() / "AlphaAssets"
    root.mkdir()
    try:
        wfa = start_app(root)
        fill(wfa, args.payday, args.months)
        if args.rates or args.more:
            from features import fx
            fx.store("cbe", dt.date.today().isoformat(), {"USD": [49.9, 50.1], "EUR": [58.2, 58.6], "SAR": [13.3, 13.36]})
            from features import metals
            for metal, usd in (("gold", 3500.0), ("silver", 42.0)):
                metals.store(metal, {"usd": usd, "at": dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")})
        if args.more:
            more(wfa)
        if args.shared:
            shared(wfa)
        if args.live:
            here = Path(__file__).resolve().parents[3]
            wfa.app.static_folder, wfa.app.jinja_loader.searchpath[:] = str(here / "static"), [str(here / "templates")]
            wfa.app.config["TEMPLATES_AUTO_RELOAD"] = wfa.app.jinja_env.auto_reload = True
        host = "0.0.0.0" if args.lan else "127.0.0.1"
        print(f"Practice server: http://{host}:{args.port}   nour / {PASSWORD}   (Ctrl+C stops and deletes it)", flush=True)
        try:
            import waitress
            waitress.serve(wfa.app, host=host, port=args.port, threads=8)
        except ImportError:
            wfa.app.run(host=host, port=args.port, debug=False)
    except KeyboardInterrupt:
        pass
    finally:
        shutil.rmtree(home, ignore_errors=True)


if __name__ == "__main__":
    main()
