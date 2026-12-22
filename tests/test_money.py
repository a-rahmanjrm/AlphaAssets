"""The money under stress: hundreds of random actions through the API in random order, with
every page, the log, the ledger and each undo checked after each one. All figures are invented.

More of it by hand: MONEY_SEEDS=50 MONEY_STEPS=200 python3 -m pytest tests/test_money.py -q
A failure prints the seed and the last actions; the same seed always gives the same run.
"""
import datetime as dt
import json
import os
import random
import sys
from collections import Counter

import pytest

from conftest import Api, strict_json

STEPS = int(os.environ.get("MONEY_STEPS", 45))
SEEDS = range(int(os.environ.get("MONEY_FROM", 0)), int(os.environ.get("MONEY_FROM", 0)) + int(os.environ.get("MONEY_SEEDS", 3)))
AMOUNTS = (50, 99.99, 120.5, 300, 300, 315.75, 1000)     # few, so different records look alike
SHOPS = ("CARREFOUR MAADI", "NETFLIX.COM", "SAMPLE CAFE", "VODAFONE", "UBER TRIP")
MONTHS = ["JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC"]


@pytest.fixture
def whole_clock(wfa, clock, monkeypatch):
    """conftest's clock, for every module of the app and for what SQLite would stamp itself."""
    import db_manager
    from features import alerts, moods, spending
    root = os.path.dirname(wfa.__file__)
    for name, module in list(sys.modules.items()):
        if str(getattr(module, "__file__", "") or "").startswith(root):
            for attr, real in (("date", dt.date), ("datetime", dt.datetime)):
                if getattr(module, attr, None) is real:
                    monkeypatch.setattr(module, attr, getattr(db_manager, attr))
    for module in (alerts, moods, spending):
        monkeypatch.setattr(module, "STRICT", True)
    log = db_manager.DatabaseManager.log_budget_event

    def log_budget_event(self, *args, **kwargs):
        log(self, *args, **kwargs)
        self._execute("UPDATE budget_history SET logged_at = ? WHERE id = (SELECT MAX(id) FROM budget_history)",
                      (clock.now.strftime("%Y-%m-%d %H:%M:%S"),))
    monkeypatch.setattr(db_manager.DatabaseManager, "log_budget_event", log_budget_event)
    return clock


def table(api, sql, *params):
    return [dict(r) for r in api.db._execute(sql, params, fetch="all")]


def near(a, b, by=0.02):
    return abs(a - b) <= by


def disc_everywhere(api) -> float:
    """"Free to spend" on every page that shows it, against its own breakdown."""
    dash = api.get("/api/dashboard")
    disc, b = dash["disc"], dash["disc_breakdown"]
    have, pay = b["have"], b["to_pay"]
    assert near(have["total"] - pay["total"], disc), "have - to pay"
    assert near(sum(x["amount"] for x in have["banks"]) + have["cash"] + have["people_net"], have["total"])
    assert near(sum(g["amount"] for g in pay["budget"]), pay["budget_total"])
    assert near(sum(i["amount"] for i in pay["installments"]), pay["installments_total"])
    assert near(sum(i["amount"] for i in pay["loans"]), pay["loans_total"])
    assert near(pay["budget_total"] + pay["installments_total"] + pay["loans_total"] + pay["donation"]
                + pay["card_owed"], pay["total"])
    o = dash["overview"]
    if all(x["balance"] >= 0 for x in dash["banks"]):
        assert near(sum(f["amount"] for f in o["flow_in"]) - sum(f["amount"] for f in o["flow_out"]), disc, 0.05)
    budget = api.get("/api/budget")
    seen = {"breakdown": b["disc"], "budget": budget["disc"]["discretionary"],
            "next month": api.get("/api/next-month")["disc"], "alerts": api.get("/api/alerts")["free"],
            "loans": api.get("/api/loans")["free_to_spend"], "moods": dash["moods"]["where"]["free"]}
    assert set(seen.values()) == {disc}, (disc, seen)
    assert near(budget["disc"]["budget_unpaid"], budget["total_unchecked"]), "budget page total"
    return disc


# What undo must put back. Row ids, times and the record that something was undone may differ.
def fingerprint(api) -> dict:
    names = {a["id"]: a["name"] for a in api.db.get_all_accounts()}

    def rows(sql):
        return sorted(json.dumps(list(r), ensure_ascii=False) for r in api.db._execute(sql, fetch="all"))
    settings = api.settings()
    return {
        "disc": api.disc,
        "banks": {names[a["id"]]: round(api.db.get_account_balance(a), 2) for a in api.db.get_accounts("bank")},
        "cards": {names[a["id"]]: api.db.get_card_state(a)["available"] for a in api.db.get_accounts("card")},
        "savings": (api.db.get_latest_savings_balance(), api.db.get_latest_backup_balance()),
        "card rows": rows("SELECT txn_date, ROUND(amount, 2), txn_type, description, card_id FROM transactions"),
        "plans": rows("SELECT product, remaining_months, last_paid_month, status, statement_paid_through FROM installments"),
        "budget": rows("SELECT category, description, amount, is_checked, paid_amount, billing_day FROM budget_items"),
        "people": rows("SELECT uid, txn_type, amount, txn_date FROM debt_transactions"),
        "donations": rows("SELECT donation_date, amount FROM donations"),
        "loans": rows("SELECT name, opening_balance, opening_month, in_disc FROM loans"),
        "loan payments": rows("SELECT loan_id, kind, period, amount, took_bank, spent FROM loan_payments"),
        "fees": rows("SELECT account_id, fee_key, period, amount FROM bank_fees"),
        "goals": rows("SELECT item_name, cost, is_acquired, saved_amount FROM bucketlist"),
        "spending": rows("SELECT day, ROUND(amount, 2), direction, category, source, ref_kind, merchant FROM spending"),
        "links": rows("SELECT child_kind, parent_kind FROM spending_links WHERE parent_kind != ''"),
        "settings": {k: settings.get(k, "") for k in ("monthly_donation_target", "donation_base_target",
                                                      "donation_start_date", "budget_cycle_period")},
    }


class World:
    """One person's database, and random things that can happen in it."""

    def __init__(self, api: Api, clock, seed: int):
        self.a, self.clock, self.r = api, clock, random.Random(seed)
        self.done, self.n = [], 0
        a = api
        a.post("/api/account/life-plan", {"enabled": seed % 2 == 0})
        a.post("/api/life/settings", {"pay_day": self.r.choice([1, 25, 31]), "paycheck_donation_percent": 10})
        a.bank(30000)
        self.bank = a.get("/api/accounts")["banks"][0]["id"]
        a.put(f"/api/accounts/{self.bank}", {"name": "Main bank", "sms_digits": "4444,5555", "bank_code": "other",
                                             "terms": {"account_fee": {"value": 30, "unit": "EGP/month"}}})
        self.bank2 = a.post("/api/accounts", {"kind": "bank", "name": "Second bank", "balance": 4000, "sms_digits": "7777"})["id"]
        self.card = a.setup_card(limit=50000)
        self.card2 = a.post("/api/accounts", {
            "kind": "card", "name": "Second card", "credit_limit": 20000, "cutoff_day": 5, "sms_digits": "3333",
            "bank_code": "other", "terms": {"credit_card_annual_fee": {"value": 350, "unit": "EGP/year"}}})["id"]
        a.charge(1500, "2026-11-25")
        a.charge(200, "2026-12-01", card_id=self.card2)
        for name, category, amount in (("Rent", "Household", 3000), ("Netflix", "Subscriptions", 300),
                                       ("Vodafone", "Utility Bills", 300), ("Savings pot", "Savings", 1000)):
            a.budget(amount, name, category)
        for uid, name in (("SAM", "Sample Person"), ("ZED", "Zed Example")):
            a.post("/api/persons", {"uid": uid, "full_name": name})
        a.post("/api/debt-transaction", {"uid": "SAM", "type": "Gave", "amount": 5000})
        # A supplementary card: SAM owes its charges.
        a.put(f"/api/accounts/{self.card}", {"name": "Credit Card", "sms_digits": "1111,2222",
                                             "holders": [{"digits": "2222", "uid": "SAM", "label": "Sam's card"}]})
        a.post("/api/installments", {"product": "Phone", "total_amount": 6000, "months": 12, "plan_type": "triple_zero",
                                     "start_date": "2026-11-05", "is_cc": True, "card_id": self.card})
        a.post("/api/installments", {"product": "Sofa", "total_amount": 5000, "months": 10, "plan_type": "with_fees",
                                     "fee_amount": 500, "start_date": "2026-11-15"})
        for kind, method in (("bank", "reducing"), ("consumer", "flat"), ("murabaha", "sale")):
            a.post("/api/loans", {"kind": kind, "method": method, "name": f"Loan {kind}", "principal": 12000, "due_day": 5,
                                  "annual_rate": 0 if method == "sale" else 24, "months": 12, "start_date": "2026-11-05",
                                  **({"profit": 1200} if method == "sale" else {})})
        a.post("/api/savings", {"amount": 9000})
        for name in ("Trip", "Laptop"):
            a.post("/api/goals", {"name": name, "target": 5000, "type": "treat"})
        a.post("/api/donations/target", {"target": 800})
        a.post("/api/alerts/limits", {"kind": "free_below", "amount": 2000})
        a.post("/api/alerts/limits", {"kind": "wants_spend", "amount": 900, "period": "month"})
        self.token = a.post("/api/bank-sms/token")["token"]
        self.last_log = max((x["id"] for x in table(a, "SELECT id FROM disc_log")), default=0)
        self.disc = a.disc

    # ── small helpers ──

    def amount(self):
        return self.r.choice(AMOUNTS)

    def day(self):
        return (self.clock.now.date() - dt.timedelta(days=self.r.choice([0, 0, 0, 1, 2]))).isoformat()

    def new(self, sql_table, act, where="1"):
        """The id of the row *act* adds."""
        top = table(self.a, f"SELECT COALESCE(MAX(id), 0) AS n FROM {sql_table}")[0]["n"]
        act()
        got = [r["id"] for r in table(self.a, f"SELECT id FROM {sql_table} WHERE id > ? AND {where} ORDER BY id", top)]
        return got[0] if got else None

    def pick(self, sql, *params):
        got = table(self.a, sql, *params)
        return self.r.choice(got) if got else None

    # ── actions that can be undone: each returns (undo, order), order "any" or "last first" ──

    def do_charge(self):
        card = self.r.choice([self.card, self.card2])
        kind = self.r.choice(["Debit", "Debit", "Credit"])
        text = self.r.choice(SHOPS) if kind == "Debit" else self.r.choice(["Refund from CARREFOUR", "Paid at a branch"])
        i = self.new("transactions", lambda: self.a.charge(self.amount(), self.day(), kind, card_id=card, description=text))
        return lambda: self.a.delete(f"/api/cc/transaction/{i}"), "any"

    def do_pay_statement(self):
        card = self.r.choice([self.card, self.card2])
        body = {"card_id": card, "amount": self.r.choice([50, 300, 500, 700, 1000, 4000]), "date": self.day()}
        if self.r.random() < 0.7:
            body["bank_id"] = self.bank
        i = self.new("transactions", lambda: self.a.post("/api/cc/pay-statement", body))
        return lambda: self.a.delete(f"/api/cc/transaction/{i}"), "last first"

    def do_debt(self):
        kind = self.r.choice(["Gave", "Got"])
        i = self.new("debt_transactions", lambda: self.a.post("/api/debt-transaction", {
            "uid": self.r.choice(["SAM", "ZED"]), "type": kind, "amount": self.amount(), "date": self.day()}))
        return lambda: self.a.delete(f"/api/debt-transaction/{i}"), "any"

    def do_tick(self):
        item = self.pick("SELECT id FROM budget_items WHERE is_checked = 0 AND paid_amount < amount")
        if not item:
            return None
        self.a.post(f"/api/budget/{item['id']}/check")

        def undo():
            if table(self.a, "SELECT is_checked FROM budget_items WHERE id = ?", item["id"])[0]["is_checked"]:
                self.a.post(f"/api/budget/{item['id']}/check")
        return undo, "last first"

    def do_part_pay(self):
        item = self.pick("SELECT * FROM budget_items WHERE is_checked = 0 AND paid_amount = 0 AND amount > 60")
        if not item:
            return None
        self.a.post(f"/api/budget/{item['id']}/pay", {"amount": 50})
        return lambda: self.a.put(f"/api/budget/{item['id']}", {"paid_amount": 0}), "last first"

    def do_budget_item(self):
        i = self.a.post("/api/budget", {"amount": self.amount(), "category": "Household", "description": "Extra thing"})["id"]
        return lambda: self.a.delete(f"/api/budget/{i}"), "any"

    def do_donation(self):
        i = self.new("donations", lambda: self.a.post("/api/donations", {"amount": self.amount()}))
        return lambda: self.a.delete(f"/api/donations/{i}"), "any"

    def do_plan(self):
        is_cc = self.r.random() < 0.5
        i = self.new("installments", lambda: self.a.post("/api/installments", {
            "product": f"Plan {self.n}", "total_amount": 1200, "months": 6, "plan_type": "triple_zero", "is_cc": is_cc,
            "start_date": self.day(), **({"card_id": self.card2} if is_cc else {})}))
        return lambda: self.a.delete(f"/api/installments/{i}"), "last first"

    def do_plan_month(self):
        plan = self.pick("SELECT id FROM installments WHERE is_cc_installment = 0 AND status = 'active'")
        if not plan or not self.a.post(f"/api/installments/{plan['id']}/pay-month")["recorded"]:
            return None
        return lambda: self.a.post(f"/api/installments/{plan['id']}/unpay-month"), "last first"

    def do_loan_payment(self):
        loan = self.r.choice(self.a.get("/api/loans")["summary"]["loans"])
        if loan["status"] != "active":
            return None
        what = self.r.choice(["due", "due", "extra", "settle", "balance"])
        body = {"account_id": self.bank, "lower_bank": self.r.random() < 0.6}
        if what == "balance":
            path, body = "balance", {"amount": self.r.choice([5000, 9000])}
        elif what == "settle":
            path, body = "settle", {**body, "figure": loan["owed"], "fee": 25}
        else:
            path, body = "pay", {**body, "kind": what, **({"amount": 100} if what == "extra" else {})}
        i = self.new("loan_payments", lambda: self.a.raw("POST", f"/api/loans/{loan['id']}/{path}", body))
        return (lambda: self.a.delete(f"/api/loans/payments/{i}"), "last first") if i else None

    def do_goal(self):
        goal = self.pick("SELECT id FROM bucketlist WHERE is_acquired = 0")
        if not goal:
            return None
        body = {"amount": self.amount(), "category": "Clothing", "day": self.day(),
                "paid_from": self.r.choice(["savings", "bank", "cash", "card"])}
        if body["paid_from"] == "bank":
            body.update(account_id=self.bank2, take_off=self.r.random() < 0.7)
        if self.a.raw("POST", f"/api/goals/{goal['id']}/buy", body).status_code != 200:
            return None
        return lambda: self.a.post(f"/api/goals/{goal['id']}/unbuy"), "last first"

    def do_fee(self):
        fees = [f for f in self.a.get("/api/bank-fees")["expected"] if f["can_record"]]
        if not fees:
            return None
        fee = {k: v for k, v in self.r.choice(fees).items() if k in ("account_id", "fee_key", "period")}
        i = self.a.post("/api/bank-fees/charge", fee)["id"]
        return lambda: self.a.delete(f"/api/bank-fees/{i}"), "last first"

    def do_manual(self):
        cash, take_off = self.r.random() < 0.3, self.r.random() < 0.6
        body = {"amount": self.amount(), "day": self.day(), "category": self.r.choice(["", "Groceries", "Clothing"]),
                "merchant": self.r.choice(("",) + SHOPS), "source": "cash" if cash else "bank", "anyway": self.r.random() < 0.5}
        if not cash:
            body.update(account_id=self.bank2, take_off=take_off)
        refs = {r["ref_id"] for r in table(self.a, "SELECT ref_id FROM spending WHERE ref_kind = 'manual'")}
        if not self.a.post("/api/spending", body)["recorded"]:
            return None
        ref = next((r["ref_id"] for r in table(self.a, "SELECT ref_id FROM spending WHERE ref_kind = 'manual'")
                    if r["ref_id"] not in refs), None)
        if ref is None:     # it joined the charge that is already there: a drift, not undone here
            return None

        def undo():
            self.a.post("/api/spending/separate", {"kind": "manual", "ref": ref})
            i = table(self.a, "SELECT id FROM spending WHERE ref_kind = 'manual' AND ref_id = ?", ref)[0]["id"]
            r = self.a.raw("DELETE", f"/api/spending/{i}", {"put_back": True})
            assert r.status_code == 200
        return undo, "last first"

    def sms_text(self):
        """(text, money that moved) for one alert happening now."""
        r, now, amount = self.r, self.clock.now, self.amount()
        slash, dash = now.strftime("%d/%m/%y at %H:%M"), now.strftime("%d-%m-%Y %H:%M")
        bank = self.a.db.get_account_balance(self.a.db.get_account(self.bank))
        off = r.choice([0, 0, 0, -12.5, 40])     # something the bank did without an SMS
        kind = r.choice(["charge", "charge", "holder", "refund", "payment", "debit card", "debit refund", "out", "in", "account out"])
        if kind in ("charge", "holder"):
            left = self.a.db.get_card_state(self.a.db.get_account(self.card))["available"] - amount + min(off, 0)
            tail = f" Card available limit is EGP {left:.2f}." if r.random() < 0.7 else ""
            return (f"Your credit card ending with#{'1111' if kind == 'charge' else '2222'} was charged for EGP {amount:.2f} "
                    f"at {r.choice(SHOPS)} on {slash}.{tail}")
        if kind == "refund":
            return f"Your credit card ending with#1111 was credited with EGP {amount:.2f} on {slash}."
        if kind == "payment":
            return f"تم سداد مبلغ {amount:.2f} جم فى بطاقتكم الائتمانية المنتهية بـ 1111 بتاريخ {now:%d-%m-%y}"
        if kind == "debit card":
            return (f"تم خصم EGP {amount:.2f} من بطاقة الخصم المباشر # **5555 باستخدام Apple Pay عند {r.choice(SHOPS)} "
                    f"في {now:%d/%m/%y %H:%M} الرصيد المتاح EGP{max(bank - amount + off, 1):.2f}.")
        if kind == "debit refund":
            return f"تم اضافة المعاملة من {r.choice(SHOPS)} بقيمة EGP {amount:.2f} إلى بطاقتك المنتهية بـ **5555 . الرصيد المتاح EGP {max(bank + amount + off, 1):.2f}"
        ref = f"{r.randrange(16 ** 8):08x}"
        if kind == "out":
            return f"يرجى العلم انه تم تنفيذ تحويل لحظي بمبلغ {amount:.2f} جم من حسابك المنتهي بـ ********4444 برقم مرجعي {ref} بتاريخ {dash}"
        if kind == "in":
            return (f"يرجى العلم انه تم تنفيذ تحويل لحظي بمبلغ {amount:.2f} جم إلى حسابك المنتهي بـ ********4444 من "
                    f"{r.choice(['SAMPLE PERSON', 'OTHER NAME'])} برقم مرجعي {ref} بتاريخ {dash}")
        return (f"Your account ending with ********4444 is debited with amount EGP {amount:,.2f}DR On "
                f"{now.day} {MONTHS[now.month - 1]} {now.year} with transfer to another account.")

    def ingest(self, text):
        r = self.a.app.app.test_client().post("/api/bank-sms/ingest", json={"text": text},
                                              headers={"Authorization": f"Bearer {self.token}"})
        assert r.status_code == 200, r.get_data(as_text=True)
        return strict_json(r)["status"]

    def do_sms(self):
        text = self.sms_text()
        self.done.append(("text", text))
        i = self.new("bank_messages", lambda: self.ingest(text), "status = 'applied'")
        if i is None:
            return None
        return lambda: self.a.post(f"/api/bank-sms/{i}/undo"), "any"

    # ── things that only go forward ──

    def drift(self):
        a, r = self.a, self.r
        what = r.choice(["bank", "card figure", "cash", "savings", "earmark", "skip", "restore", "recategorise", "edit item",
                         "delete item", "reset", "next month", "person pays", "sms again", "undo sms", "undo charge",
                         "loan count", "counts read", "budget fee", "separate"])
        self.done.append(("drift", what))
        spend = self.pick("SELECT id, ref_kind, ref_id FROM spending")
        still = what in ("skip", "restore", "recategorise", "earmark", "savings", "next month", "counts read", "separate")
        before = a.disc
        if what == "bank":
            a.bank(r.choice([20000, 35000, 28000.55]))
        elif what == "card figure":
            card = r.choice([self.card, self.card2])
            have = a.db.get_card_state(a.db.get_account(card))["available"]
            a.post("/api/dashboard/cc-balance", {"card_id": card, "balance": round(have + r.choice([-300, -50, 80]), 2)})
        elif what == "cash":
            a.post("/api/dashboard/cash", {"denominations": {"200": r.randrange(9), "50": r.randrange(5), "0.5": r.randrange(5)}})
        elif what == "savings":
            a.post("/api/savings", {"amount": r.choice([9000, 12000, 7000])})
        elif what == "earmark":
            goal = self.pick("SELECT id FROM bucketlist WHERE is_acquired = 0")
            if goal:
                a.raw("POST", f"/api/goals/{goal['id']}/set-aside", {"amount": r.choice([0, 500, 2500])})
        elif what == "skip" and spend:
            a.post(f"/api/spending/{spend['id']}/skip")
        elif what == "restore":
            skip = self.pick("SELECT ref_kind, ref_id FROM spending_skips")
            if skip:
                a.post("/api/spending/restore", {"kind": skip["ref_kind"], "ref": skip["ref_id"]})
        elif what == "separate":
            link = self.pick("SELECT child_kind, child_ref FROM spending_links WHERE parent_kind != ''")
            if link:
                a.post("/api/spending/separate", {"kind": link["child_kind"], "ref": link["child_ref"]})
        elif what == "recategorise" and spend:
            a.put(f"/api/spending/{spend['id']}", {"category": r.choice(["Groceries", "Clothing"]), "always": r.random() < 0.5})
        elif what in ("edit item", "delete item"):
            item = self.pick("SELECT id FROM budget_items")
            if item and what == "edit item":
                a.put(f"/api/budget/{item['id']}", {"amount": r.choice([200, 300, 450])})
            elif item and r.random() < 0.4:
                a.delete(f"/api/budget/{item['id']}")
        elif what == "reset":
            a.post("/api/budget/reset")
        elif what == "next month":
            a.post("/api/next-month/copy-budget")
        elif what == "person pays":
            person = next((p for p in a.get("/api/persons") if abs(p["balance"]) > 1), None)
            if person:
                a.post(f"/api/persons/{person['uid']}/{r.choice(['pay', 'settle'])}", {"amount": 1})
        elif what == "sms again":
            msg = self.pick("SELECT id FROM bank_messages WHERE status = 'pending' AND kind != 'unknown'")
            if msg:
                a.raw("POST", f"/api/bank-sms/{msg['id']}/apply", {"as": "money"})
        elif what == "undo sms":
            msg = self.pick("SELECT id FROM bank_messages WHERE status = 'applied'")
            if msg:
                a.post(f"/api/bank-sms/{msg['id']}/undo")
        elif what == "undo charge":
            txn = self.pick("SELECT id FROM transactions ORDER BY id DESC LIMIT 6")
            if txn:
                a.delete(f"/api/cc/transaction/{txn['id']}")
        elif what == "loan count":
            loan = self.pick("SELECT id, in_disc FROM loans")
            a.post(f"/api/loans/{loan['id']}/counting", {"on": not loan["in_disc"]})
        elif what == "budget fee":
            fee = next((f for f in a.get("/api/bank-fees")["expected"] if not f["in_budget"]), None)
            if fee:
                a.post("/api/bank-fees/budget", {k: fee[k] for k in ("account_id", "fee_key", "period")})
        elif what == "counts read":
            for path in ("/api/reports", "/api/insights/export", "/api/spending", "/api/bank-sms", "/api/goals", "/api/life",
                         "/api/installments", "/api/donations", "/api/accounts", "/api/paycheck/readiness"):
                a.get(path)
        assert not still or a.disc == before, f"{what} moved Free to spend"

    def paycheck(self):
        """Record, apply, then maybe undo: only the budget's ticks stay cleared."""
        a = self.a
        rows = a.get("/api/paycheck/readiness")["rows"]
        have = a.db.get_account_balance(a.db.get_account(self.bank))
        run = a.post("/api/dashboard/payroll", {
            "mode": "paycheck", "paycheck_amount": 15000, "balance_after": max(have, 0) + 15000, "confirm_same_day": True,
            "precheck": {"confirmed": [r["key"] for r in rows if r["status"] in ("stale", "confirm")]}})
        a.post("/api/budget/reset")
        before = fingerprint(a)
        assert a.post("/api/paycheck/apply", {"run_id": run["run_id"], "amount": 15000})["disc_after"] == a.disc
        if self.r.random() < 0.5:
            self.check()
            a.post(f"/api/paycheck/{run['run_id']}/undo")
            same(before, fingerprint(a))

    # ── the checks ──

    def check(self):
        a = self.a
        disc = disc_everywhere(a)
        # The log: one unbroken line from the last known figure to today's.
        at = self.disc
        for row in table(a, "SELECT * FROM disc_log WHERE id > ? ORDER BY id", self.last_log):
            assert near(row["balance_before"], at, 0.011), f"log row starts at {row['balance_before']}, not {at}: {row}"
            at, self.last_log = row["balance_after"], row["id"]
        assert near(at, disc, 0.011), f"Free to spend is {disc}, but the log explains {at}"
        self.disc = disc
        # Nothing impossible.
        for r in table(a, "SELECT * FROM installments"):
            assert 0 <= r["remaining_months"] <= r["months"] and r["statement_paid_through"] <= max(r["last_paid_month"], "")
        assert not table(a, "SELECT * FROM budget_items WHERE paid_amount < 0 OR amount <= 0")
        assert not table(a, "SELECT * FROM bucketlist WHERE saved_amount < 0")
        assert a.db.get_latest_savings_balance() >= 0 and a.db.get_latest_backup_balance() >= 0
        assert all(x["owed"] >= 0 for x in a.get("/api/loans")["summary"]["loans"])
        # The ledger: a record is in one place only, and every reference still exists.
        places = Counter((r["k"], r["i"]) for r in table(
            a, "SELECT ref_kind AS k, ref_id AS i FROM spending UNION ALL SELECT ref_kind, ref_id FROM spending_skips"
               " UNION ALL SELECT child_kind, child_ref FROM spending_links WHERE row_json != ''"))
        assert not [k for k, n in places.items() if n > 1], "a spend is counted twice"
        for kind, sql in (("card_txn", "SELECT id FROM transactions"), ("card_gap", "SELECT id FROM transactions"),
                          ("loan", "SELECT id FROM loan_payments"), ("goal", "SELECT id FROM bucketlist"),
                          ("sms", "SELECT id FROM bank_messages WHERE status = 'applied'")):
            there = {str(r["id"]) for r in table(a, sql)}
            gone = [i for (k, i) in places if k == kind and i not in there]
            assert not gone, f"{kind} {gone} is still counted as spending"
        orphans = [x for x in table(a, "SELECT * FROM spending_links WHERE parent_kind != ''") if not table(
            a, "SELECT 1 FROM spending WHERE ref_kind = ? AND ref_id = ? UNION SELECT 1 FROM spending_skips"
               " WHERE ref_kind = ? AND ref_id = ?", *(x["parent_kind"], x["parent_ref"]) * 2)]
        assert not orphans, f"hidden behind a record that is gone: {orphans}"
        for r in table(a, "SELECT * FROM spending WHERE amount <= 0 OR amount > 1e9"):
            raise AssertionError(r)
        # Looking at the alerts changes no money.
        from features import alerts
        before = [table(a, f"SELECT * FROM {t}") for t in ("balances", "transactions", "spending", "disc_log", "budget_items")]
        alerts.evaluate(a.db)
        assert before == [table(a, f"SELECT * FROM {t}") for t in ("balances", "transactions", "spending", "disc_log", "budget_items")]

    def undo_round(self):
        """Do a few things, take them all back in a random order: nothing may be left of them."""
        before, undos = fingerprint(self.a), []
        for _ in range(self.r.randint(1, 5)):
            name = self.r.choice([n for n in dir(self) if n.startswith("do_")] + ["do_sms"] * 6)
            self.n += 1
            self.done.append(("do", name))
            size = sum(len(v) for v in (table(self.a, "SELECT id FROM spending"), table(self.a, "SELECT id FROM event_log")))
            got = getattr(self, name)()
            if got is None:
                if size != sum(len(v) for v in (table(self.a, "SELECT id FROM spending"), table(self.a, "SELECT id FROM event_log"))):
                    before = None     # something stayed that isn't undone here
                    break
                continue
            undos.append((name, *got))
            self.check()
            self.clock.now += dt.timedelta(minutes=self.r.randint(1, 50))
            if self.clock.now.hour == 23:
                self.clock.now = self.clock.now.replace(hour=9)
        free = [u for u in undos if u[2] == "any"]
        self.r.shuffle(free)
        order = free if len(free) == len(undos) else undos[::-1]
        for name, undo, _ in order:
            self.done.append(("undo", name))
            undo()
            self.check()
        if before:
            same(before, fingerprint(self.a))

    def step(self):
        roll = self.r.random()
        if roll < 0.55:
            self.undo_round()
        elif roll < 0.85:
            self.drift()
        elif roll < 0.9:
            self.done.append(("paycheck",))
            self.paycheck()
        else:
            self.clock.now += dt.timedelta(days=self.r.choice([1, 3, 9]), minutes=self.r.randint(0, 200))
            self.clock.now = self.clock.now.replace(hour=max(8, min(self.clock.now.hour, 20)))
            self.done.append(("day", self.clock.now.isoformat()))
        self.check()


def same(before: dict, after: dict):
    for key in before:
        if before[key] != after[key]:
            old, new = before[key], after[key]
            if isinstance(old, list):
                old, new = list((Counter(old) - Counter(new)).elements()), list((Counter(new) - Counter(old)).elements())
            raise AssertionError(f"undo left {key} different:\n  was {old}\n  now {new}")


@pytest.mark.parametrize("seed", SEEDS)
def test_anything_in_any_order(admin, whole_clock, seed):
    world = World(admin, whole_clock, seed)
    world.check()
    for step in range(STEPS):
        try:
            world.step()
        except AssertionError as error:
            recent = "\n".join(str(x) for x in world.done[-14:])
            pytest.fail(f"seed {seed}, step {step}, {world.clock.now}\n{error}\n{recent}")
