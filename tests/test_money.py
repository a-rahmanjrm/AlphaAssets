"""The money under stress: hundreds of random actions through the API in random order, with
every page, the log, the ledger and each undo checked after each one. All figures are invented.

More of it by hand: MONEY_SEEDS=50 MONEY_STEPS=200 python3 -m pytest tests/test_money.py -q
A failure prints the seed and the last actions; the same seed always gives the same run.
"""
import datetime as dt
import json
import os
import random
import shutil
import socket
import sqlite3
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
from collections import Counter
from types import SimpleNamespace

import pytest

from conftest import ADMIN, Api, _source, strict_json
from fake_llama import FakeLlama, form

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
        a.post("/api/debt-transaction", {"uid": "SAM", "type": "Gave", "amount": 5000, "description": "Invented"})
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
            "uid": self.r.choice(["SAM", "ZED"]), "type": kind, "amount": self.amount(), "date": self.day(), "description": "Invented"}))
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
        # An InstaPay transfer waits for an answer: any of them has to keep the books straight.
        asked = self.pick("SELECT MAX(id) AS id FROM bank_messages WHERE status = 'pending' AND kind IN ('instapay_in', 'instapay_out') AND raw_text = ?", text)
        if asked and asked["id"]:
            person = self.pick("SELECT uid FROM persons WHERE is_archived = 0")
            about = self.r.choice(["none", "own", "debt"] if person else ["none", "own"])
            self.a.post(f"/api/bank-sms/{asked['id']}/apply", {"about": about, "uid": (person or {}).get("uid"), "extra": self.r.choice(["debt", "none"])})
            return "applied"
        return strict_json(r)["status"]

    def do_sms(self):
        text = self.sms_text()
        self.done.append(("text", text))
        i = self.new("bank_messages", lambda: self.ingest(text), "status = 'applied'")
        # A card payment and the debit that paid it are one: undoing the debit can take back both,
        # and the pair stays a card payment (not spending) while its message waits.
        if i is None or table(self.a, "SELECT pair_id FROM bank_messages WHERE id = ?", i)[0]["pair_id"]:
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
                a.raw("POST", f"/api/bank-sms/{msg['id']}/apply", {"about": "none"})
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
        before, waiting = fingerprint(a), a.db.get_discretionary_balance()["card_installments_held"]
        assert a.post("/api/paycheck/apply", {"run_id": run["run_id"], "amount": 15000})["disc_after"] == a.disc
        if self.r.random() < 0.5:
            self.check()
            a.post(f"/api/paycheck/{run['run_id']}/undo")
            # Without its paycheck, a card bill can wait for pay day again: that part comes back.
            held = a.db.get_discretionary_balance()["card_installments_held"] - waiting
            same(before, {**(now := fingerprint(a)), "disc": round(now["disc"] - held, 2)})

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


# ── many things at once, on the real threaded server ─────────────────────────

class Browser:
    """A signed-in browser talking to the server over HTTP."""

    def __init__(self, base, cookie=""):
        self.base, self.cookie = base, cookie

    def send(self, method, path, body=None, headers=None):
        data = None if body is None else json.dumps(body).encode()
        request = urllib.request.Request(self.base + path, data, {
            "Content-Type": "application/json", "Cookie": self.cookie, **(headers or {})}, method=method)
        with urllib.request.urlopen(request, timeout=25) as r:     # a deadlock shows as a timeout
            return json.loads(r.read() or b"{}")

    def sign_in(self):
        class Stay(urllib.request.HTTPRedirectHandler):
            def redirect_request(self, *args):
                return None
        try:
            urllib.request.build_opener(Stay).open(self.base + "/login", f"username={ADMIN[0]}&password={ADMIN[1]}".encode(), timeout=25).read()
        except urllib.error.HTTPError as r:
            assert r.code == 302, r.read()[:300]
            self.cookie = "; ".join(c.split(";")[0] for c in r.headers.get_all("Set-Cookie"))
        assert self.cookie
        return self


@pytest.fixture
def server(wfa, tmp_path):   # wfa: the last test here opens the database with the app's own vault
    llama = FakeLlama()
    root = tmp_path / "AlphaAssets"
    shutil.copytree(_source(), root / "WFA", ignore=shutil.ignore_patterns(".git", "android", "tests", "__pycache__", "*.db"))
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        port = s.getsockname()[1]
    log = open(tmp_path / "server.log", "w+")
    process = subprocess.Popen([sys.executable, "app.py"], cwd=root / "WFA", stdout=log, stderr=log, env={
        **os.environ, "WFA_SECRET_KEY": "test", "WFA_ADMIN_USER": ADMIN[0], "WFA_ADMIN_PASSWORD": ADMIN[1],
        "WFA_HOST": "127.0.0.1", "WFA_PORT": str(port), "WFA_LLM_URL": llama.url, "WFA_SMS_WORKER": "1",
        "WFA_STRICT_ALERTS": "1", "WFA_STRICT_LEDGER": "1"})
    base = f"http://127.0.0.1:{port}"
    for _ in range(150):
        try:
            urllib.request.urlopen(base + "/login", timeout=2).read()
            break
        except OSError:
            assert process.poll() is None, (tmp_path / "server.log").read_text()[-2000:]
            time.sleep(0.1)
    yield SimpleNamespace(browser=Browser(base).sign_in(), llama=llama, log=tmp_path / "server.log", root=root)
    process.terminate()
    process.wait(10)
    log.close()
    llama.close()


def test_everything_at_once_loses_nothing(server):
    """Pages, changes, bank SMS and the reader's thread on one database at the same moment."""
    rounds = int(os.environ.get("MONEY_ROUNDS", 12))
    b, today = server.browser, dt.date.today()
    slash, dash = today.strftime("%d/%m/%y"), today.strftime("%d-%m-%Y")
    bank = b.send("GET", "/api/accounts")["banks"][0]["id"]
    b.send("PUT", f"/api/accounts/{bank}", {"name": "Main", "sms_digits": "4444", "bank_code": "qnb"})
    b.send("POST", "/api/dashboard/payroll", {"amount": 100000})
    card = b.send("GET", "/api/accounts")["cards"][0]["id"]
    b.send("PUT", f"/api/accounts/{card}", {"name": "Card", "credit_limit": 50000, "cutoff_day": 20, "sms_digits": "1111"})
    b.send("POST", "/api/cc/transaction", {"amount": 10, "type": "Debit", "description": "first"})
    b.send("POST", "/api/savings", {"amount": 5000})
    loan = b.send("POST", "/api/loans", {"kind": "qard", "name": "Qard", "principal": 50000, "months": 50})["id"]
    b.send("POST", "/api/alerts/limits", {"kind": "free_below", "amount": 99000})
    token = {"Authorization": "Bearer " + b.send("POST", "/api/bank-sms/token")["token"]}

    def qnb(n):
        return f"Purchase of EGP 3.00 at SHOP {n} with your QNB debit card **4444 on {slash} 00:0{n % 10}. Thanks"

    def read(sms):
        return form("debit_purchase", amount="3.00", currency="EGP", merchant=sms.split(" at ")[1].split(" with")[0],
                    digits="4444", date=slash, time=sms.split(slash + " ")[1][:5], category="groceries")
    server.llama.answer = read
    server.llama.delay = 0.02
    # The first message of a new wording waits for one tap; after it they record themselves.
    b.send("POST", "/api/bank-sms/ingest", {"text": qnb(0), "sender": "QNB"}, token)
    for _ in range(100):
        waiting = [m for m in b.send("GET", "/api/bank-sms")["pending"] if m["kind"] == "debit_card"]
        if waiting:
            break
        time.sleep(0.1)
    b.send("POST", f"/api/bank-sms/{waiting[0]['id']}/apply")
    start = b.send("GET", "/api/dashboard")
    failures = []

    def many(job):
        def run():
            for n in range(rounds):
                try:
                    job(n)
                except Exception as error:
                    failures.append(f"{job.__name__} {n}: {error!r} {getattr(error, 'read', bytes)()[:300]}")
        return threading.Thread(target=run)

    def card_charge(n):
        b.send("POST", "/api/cc/transaction", {"amount": 7, "type": "Debit", "description": "web"})

    def loan_payment(n):
        b.send("POST", f"/api/loans/{loan}/pay", {"kind": "extra", "amount": 11, "account_id": bank, "lower_bank": True})

    def cash_machine(n):
        b.send("POST", "/api/spending", {"amount": 13, "source": "bank", "account_id": bank, "take_off": True, "anyway": True})

    def undone(n):
        i = b.send("POST", "/api/spending", {"amount": 5, "source": "bank", "account_id": bank, "take_off": True, "anyway": True})["id"]
        b.send("DELETE", f"/api/spending/{i}", {"put_back": True})

    def sms_out(n):
        b.send("POST", "/api/bank-sms/ingest", {"text": f"تم خصم مبلغ EGP 17.00 من بطاقة الخصم المباشر المنتهية بـ **5555 عند SHOP {n} في {slash} 00:01"}, token)

    def sms_card(n):
        b.send("POST", "/api/bank-sms/ingest", {"text": f"Your credit card ending with#1111 was charged for EGP 19.00 at "
                                                        f"SHOP {n} on {slash} at 00:01."}, token)

    def sms_model(n):
        b.send("POST", "/api/bank-sms/ingest", {"text": qnb(n + 1), "sender": "QNB"}, token)

    def edit_account(n):
        b.send("PUT", f"/api/accounts/{card}", {"name": "Card", "credit_limit": 50000, "cutoff_day": 20})

    def look(n):
        d = b.send("GET", "/api/dashboard")
        parts = d["disc_breakdown"]
        assert d["disc"] == parts["disc"] == d["moods"]["where"]["free"], "a page mixed two moments"
        assert abs(parts["have"]["total"] - parts["to_pay"]["total"] - d["disc"]) < 0.02
        for path in ("/api/alerts", "/api/bank-sms", "/api/bank-fees", "/api/loans", "/api/reports", "/api/spending"):
            b.send("GET", path)
    jobs = [card_charge, loan_payment, cash_machine, undone, sms_out, sms_card, sms_model, edit_account, look, look]
    threads = [many(job) for job in jobs]
    for t in threads:
        t.start()
    for t in threads:
        t.join(120)
    assert not any(t.is_alive() for t in threads) and not failures, failures[:5]
    for _ in range(100):
        if not b.send("GET", "/api/bank-sms")["reader"]["queued"]:
            break
        time.sleep(0.1)
    end = b.send("GET", "/api/dashboard")
    sms = b.send("GET", "/api/bank-sms")
    assert not sms["pending"], sms["pending"][:1]
    assert start["banks"][0]["balance"] - end["banks"][0]["balance"] == pytest.approx(rounds * (11 + 13 + 17 + 3))
    assert start["cards"][0]["available"] - end["cards"][0]["available"] == pytest.approx(rounds * (7 + 19))
    # The log is one unbroken line, though everything was logged from ten threads.
    conn = sys.modules["vault"].connect(server.root / "finance.db")
    log = conn.execute("SELECT balance_before, balance_after FROM disc_log ORDER BY id").fetchall()
    conn.close()
    assert all(a[1] == pytest.approx(b[0], abs=0.011) for a, b in zip(log, log[1:]))
    assert "Traceback" not in server.log.read_text(), server.log.read_text()[-3000:]


# ── all or nothing, one at a time ────────────────────────────────────────────

@pytest.fixture
def bank_actions(admin, whole_clock):
    """One action of each area that takes money from the bank: {name: (path, body, amount)}."""
    a = admin
    a.bank(10000)
    bank = a.get("/api/accounts")["banks"][0]["id"]
    a.put(f"/api/accounts/{bank}", {"name": "Main", "sms_digits": "4444", "bank_code": "other",
                                    "terms": {"account_fee": {"value": 30, "unit": "EGP/month"}}})
    loan = a.post("/api/loans", {"kind": "qard", "name": "Qard", "principal": 5000, "months": 10})["id"]
    goal = a.post("/api/goals", {"name": "Shoes", "target": 400})["id"]
    fee = a.get("/api/bank-fees")["expected"][0]
    a.token = a.post("/api/bank-sms/token")["token"]
    a.bank_actions = {
        "loan": (f"/api/loans/{loan}/pay", {"kind": "extra", "amount": 100, "account_id": bank, "lower_bank": True}, 100),
        "settle": (f"/api/loans/{loan}/settle", {"figure": 5000, "account_id": bank, "lower_bank": True}, 5000),
        "goal": (f"/api/goals/{goal}/buy", {"amount": 100, "paid_from": "bank", "account_id": bank, "take_off": True}, 100),
        "spending": ("/api/spending", {"amount": 100, "source": "bank", "account_id": bank, "take_off": True}, 100),
        "fee": ("/api/bank-fees/charge", {k: fee[k] for k in ("account_id", "fee_key", "period")}, 30),
    }
    return a


ACTIONS = ["loan", "settle", "goal", "spending", "fee"]


@pytest.mark.parametrize("name", ACTIONS)
def test_a_failure_half_way_changes_nothing(bank_actions, monkeypatch, name):
    a = bank_actions
    path, body, amount = a.bank_actions[name]
    before = fingerprint(a)
    kind = type(a.db)
    with monkeypatch.context() as m:
        m.setattr(kind, "log_event", lambda *args, **kwargs: 1 / 0)     # the last step of each
        assert a.raw("POST", path, body).status_code == 500
    assert fingerprint(a) == before
    a.post(path, body)
    assert a.bank_balance() == 10000 - amount


@pytest.mark.parametrize("name", ACTIONS)
def test_a_bank_sms_in_the_middle_isnt_lost(bank_actions, monkeypatch, name):
    """An SMS lands between reading the balance and writing it back."""
    a = bank_actions
    path, body, amount = a.bank_actions[name]
    text = "Your account ending with ********4444 is debited with amount EGP 7.00DR On 10 DEC 2026 with transfer to another account."
    sms = threading.Thread(target=lambda: a.app.app.test_client().post(
        "/api/bank-sms/ingest", json={"text": text}, headers={"Authorization": f"Bearer {a.token}"}))
    kind, me = type(a.db), threading.get_ident()
    write = kind.set_account_balance

    def slow_write(self, *args):
        if threading.get_ident() == me and not sms.ident:
            sms.start()
            sms.join(0.4)
        write(self, *args)
    monkeypatch.setattr(kind, "set_account_balance", slow_write)
    a.post(path, body)
    sms.join(20)
    assert not sms.is_alive() and a.bank_balance() == 10000 - amount - 7


def test_a_bill_ticked_on_pay_day_before_the_paycheck_stays_in_the_old_cycle(admin, whole_clock):
    a, clock = admin, whole_clock
    a.bank(20000)
    rent, food = a.budget(3000, "Rent", "Household"), a.budget(500, "Food", "Household")

    def paycheck():
        rows = a.get("/api/paycheck/readiness")["rows"]
        run = a.post("/api/dashboard/payroll", {"mode": "paycheck", "paycheck_amount": 9000, "balance_after": 20000,
                                                "precheck": {"confirmed": [r["key"] for r in rows]}})
        a.post("/api/paycheck/apply", {"run_id": run["run_id"], "amount": 9000})
    clock.set(2026, 12, 1)
    paycheck()
    clock.set(2027, 1, 1, 9)
    a.post(f"/api/budget/{rent}/check")
    clock.set(2027, 1, 1, 11)
    paycheck()
    clock.set(2027, 1, 1, 13)
    a.post(f"/api/budget/{food}/check")
    old, new = (a.get(f"/api/reports?kind=cycle&period={p}") for p in ("2026-12", "2027-01"))
    assert (old["spent"]["amount"], new["spent"]["amount"]) == (3000, 500)
    assert {r["name"]: r["paid"] for r in new["budget"]["rows"]} == {"Rent": 0, "Food": 500}
    assert old["pace"]["days"][-1] == 3000 and len(old["pace"]["days"]) == 31
    assert a.get("/api/reports?kind=month&period=2027-01")["spent"]["amount"] == 3500     # by its real day


def test_an_sms_that_cant_be_recorded_still_waits_for_the_user(admin, monkeypatch):
    a = admin
    a.bank(10000)
    a.setup_card()
    token = a.post("/api/bank-sms/token")["token"]
    before = fingerprint(a)
    with monkeypatch.context() as m:
        m.setattr(a.app, "_sms_card_check", lambda *args: 1 / 0)     # after the money moved
        r = a.app.app.test_client().post("/api/bank-sms/ingest", headers={"Authorization": f"Bearer {token}"}, json={
            "text": "Your credit card ending with#1111 was charged for EGP 50.00 at SHOP on 10/12/26 at 11:30. Card available limit is EGP 9950.00."})
    assert r.status_code == 200 and r.get_json()["status"] == "pending"
    assert fingerprint(a) == before
    assert len(a.get("/api/bank-sms")["pending"]) == 1


def test_a_failed_part_undoes_only_itself(admin):
    db = admin.db
    with db.transaction():
        db.set_setting("outer", "1")
        with pytest.raises(ZeroDivisionError):
            with db.transaction():
                db.set_setting("inner", "1")
                1 / 0
        db.set_setting("after", "1")
    assert [db.get_setting(k) for k in ("outer", "inner", "after")] == ["1", "", "1"]


def test_the_accounts_page_counts_unclaimed_card_sms(admin):
    """What linking a holder would add: charges less refunds, per number."""
    a = admin
    a.setup_card(digits="1111,2222")
    token = a.post("/api/bank-sms/token")["token"]
    for n, text in enumerate(("#2222 was charged for EGP 50.00 at SHOP on 10/12/26 at 11:30.",
                              "#2222 was charged for EGP 70.50 at SHOP on 10/12/26 at 11:31.",
                              "#2222 was credited with EGP 20.00 on 10/12/26 at 11:32.",
                              "#1111 was charged for EGP 5.00 at SHOP on 10/12/26 at 11:33.")):
        a.app.app.test_client().post("/api/bank-sms/ingest", headers={"Authorization": f"Bearer {token}"},
                                     json={"text": "Your credit card ending with" + text})
    assert a.card()["unclaimed"] == {"2222": {"count": 3, "total": 100.5}, "1111": {"count": 1, "total": 5}}


# ── the calendar ─────────────────────────────────────────────────────────────

@pytest.mark.parametrize("start,pay_day,cutoff", [((2027, 12, 20), 31, 31), ((2028, 1, 25), 29, 0), ((2027, 1, 20), 30, 30)],
                         ids=["leap year, 31st", "leap day", "short February"])
def test_every_day_for_three_months(admin, whole_clock, start, pay_day, cutoff):
    """Month ends, 29 February, a pay day and a statement day of 31: each day is opened once,
    every page agrees, the log stays unbroken, and what should be billed or due is, once."""
    a, clock = admin, whole_clock
    clock.set(*start)
    first = clock.now.date()
    a.bank(50000)
    a.post("/api/life/settings", {"pay_day": pay_day})
    card = a.setup_card(limit=40000, cutoff_day=cutoff)
    a.charge(100)
    a.post("/api/installments", {"product": "Phone", "total_amount": 1200, "months": 12, "plan_type": "triple_zero",
                                 "is_cc": True, "card_id": card, "start_date": first.isoformat()})
    a.post("/api/installments", {"product": "Sofa", "total_amount": 1200, "months": 12, "plan_type": "triple_zero",
                                 "start_date": first.isoformat(), "payment_day": 28})
    a.post("/api/loans", {"kind": "qard", "name": "Qard", "principal": 6000, "months": 12, "due_day": 31})
    a.budget(300, "Gas", "Utility Bills", billing_day=31)
    a.post("/api/budget/auto-reset-day", {"day": 31})
    a.post("/api/alerts/limits", {"kind": "category_spend", "target": "Groceries", "amount": 100, "period": "cycle"})
    last_id = max(r["id"] for r in table(a, "SELECT id FROM disc_log"))
    at, resets = a.disc, 0
    for n in range(1, 100):
        clock.now += dt.timedelta(days=1)
        disc = disc_everywhere(a)
        for row in table(a, "SELECT * FROM disc_log WHERE id > ? ORDER BY id", last_id):
            assert near(row["balance_before"], at, 0.011), (clock.now, row)
            at, last_id = row["balance_after"], row["id"]
        assert near(at, disc, 0.011), (clock.now, "not in the log")
        for path in ("/api/reports", "/api/bank-fees", "/api/goals", "/api/paycheck/readiness", "/api/life"):
            a.get(path)
        resets += a.post("/api/budget/check-auto-reset")["reset_performed"]
        phone = table(a, "SELECT * FROM installments WHERE product = 'Phone'")[0]
        ends = [d for d in (first + dt.timedelta(days=i) for i in range(1, n + 1))
                if cutoff and d.day == min(cutoff, ((d.replace(day=28) + dt.timedelta(days=4)).replace(day=1) - dt.timedelta(days=1)).day)]
        if cutoff:
            assert 12 - phone["remaining_months"] in (len(ends), len(ends) - 1), clock.now   # billed on or right after the day
    month_ends = [d for d in (first + dt.timedelta(days=i) for i in range(1, 100)) if (d + dt.timedelta(days=1)).day == 1]
    assert resets == len(month_ends)
    # The clock set back by a day (a wrong clock corrected) and forward again changes nothing.
    before = fingerprint(a)
    clock.now -= dt.timedelta(days=1)
    disc_everywhere(a)
    clock.now += dt.timedelta(days=1)
    assert fingerprint(a) == before


def test_no_date_comes_from_sqlites_utc_clock(admin, whole_clock):
    """DATE('now') is UTC: just after midnight in Cairo it is still yesterday. Rows get their
    day from the app's clock instead."""
    a = admin
    whole_clock.set(2030, 5, 6, 0, 30)
    a.bank(100)
    a.charge(5)
    a.post("/api/donations", {"amount": 5})
    a.post("/api/persons", {"uid": "SAM", "full_name": "Sample"})
    a.post("/api/debt-transaction", {"uid": "SAM", "type": "Gave", "amount": 5, "description": "Invented"})
    a.post("/api/persons/SAM/pay", {"amount": 2})
    a.post("/api/savings", {"amount": 5})
    a.post("/api/life/backup", {"amount": 5})
    a.post("/api/installments", {"product": "X", "total_amount": 5, "months": 1, "plan_type": "triple_zero"})
    for name, column in (("transactions", "txn_date"), ("donations", "donation_date"), ("debt_transactions", "txn_date"),
                         ("installments", "start_date"), ("balances", "record_date")):
        assert {r["d"] for r in table(a, f"SELECT {column} AS d FROM {name}")} == {"2030-05-06"}, name
