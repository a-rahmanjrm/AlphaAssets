"""The pages were written apart: these keep them saying the same thing. All data is invented."""
import re
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parent.parent


def figures(api):
    return api.get("/api/dashboard")["moods"]


def test_the_starter_bank_is_marked_until_it_is_used(admin):
    first = admin.get("/api/accounts")["banks"][0]
    assert first["unused"] and first["name"] == "Payroll"
    # What the Accounts page does for the first bank: fill that row, then its balance.
    admin.put(f"/api/accounts/{first['id']}", {"name": "Sample Bank", "bank_code": "cib", "product_type": "current"})
    admin.post("/api/dashboard/payroll", {"account_id": first["id"], "amount": 5200})
    banks = admin.get("/api/accounts")["banks"]
    assert [(b["name"], b["balance"], b["unused"]) for b in banks] == [("Sample Bank", 5200, False)]


def test_a_bank_added_with_a_balance_was_checked_today(admin, clock):
    new = admin.post("/api/accounts", {"kind": "bank", "name": "Second", "balance": 300})["id"]
    row = next(b for b in admin.get("/api/accounts")["banks"] if b["id"] == new)
    assert row["last_verified"][:10] == clock.today


def test_a_bill_added_after_its_day_asks_if_it_was_paid(admin):   # today is the 10th
    def add(day):
        return admin.post("/api/budget", {"category": "Housing & Rent", "description": "Rent", "amount": 100,
                                          "billing_day": day})["past_due"]
    assert add(2) and not add(10) and not add(28) and not add(0)


def test_a_low_account_never_locks_other_banks_money(admin):
    admin.bank(9000)
    low = admin.post("/api/accounts", {"kind": "bank", "name": "Low", "balance": 900})["id"]
    admin.db._execute("UPDATE accounts SET min_balance = 30000 WHERE id = ?", (low,))
    kept = {k["key"]: k["amount"] for k in figures(admin)["enjoy"]["how"]["kept"]}
    assert kept == {"minimum": 900}


def test_can_i_buy_agrees_with_you_can_enjoy(admin, clock, monkeypatch):
    import db_manager
    from features import alerts
    monkeypatch.setattr(alerts, "datetime", db_manager.datetime)
    admin.bank(9000)
    admin.db._execute("UPDATE accounts SET min_balance = 6000 WHERE kind = 'bank'")
    enjoy = figures(admin)["enjoy"]
    small, big, need = (admin.post("/api/alerts/can-buy", {"amount": a, "category": c}) for a, c in
                        ((1000, "Clothing"), (5000, "Clothing"), (5000, "Groceries")))
    assert small["safe"] == big["safe"] == pytest.approx(enjoy["pool"])
    assert (small["verdict"], big["verdict"], need["verdict"]) == ("yes", "close", "yes")
    assert small["pay_day"] == enjoy["next_pay"]


def test_dashboard_counts_an_alert_it_already_shows_once(admin):
    admin.bank(100)
    admin.budget(500, "Rent", category="Housing & Rent", billing_day=2)
    unread = admin.get("/api/alerts/unread")["unread"]
    assert figures(admin)["told_unread"] == unread == 1


def test_the_reader_sorts_a_shop_the_app_does_not_know(admin):
    from features import spending
    db = admin.db
    db._execute("INSERT INTO bank_messages (source, raw_text, text_hash, kind, parsed_json, event_at, account_id, status, result_json)"
                " VALUES ('paste', 'x', 'h1', 'debit_card', '{\"amount\": 175.5, \"merchant\": \"QXZ 12\", \"category\": \"food\"}',"
                " '2026-12-09 10:00', ?, 'applied', '{}')", (db.get_accounts("bank")[0]["id"],))
    spending.sync_sms(db, db._execute("SELECT MAX(id) AS id FROM bank_messages", fetch="one")["id"])
    row = db._execute("SELECT category, need FROM spending WHERE ref_kind = 'sms'", fetch="one")
    assert (row["category"], row["need"]) == ("Eating Out & Fun", "want")


def test_a_shared_database_says_whose_it_is(wfa, admin, user):
    ws = admin.get("/api/workspaces")[0]["id"]
    admin.post(f"/api/workspaces/{ws}/members", {"username": "sample.user"})
    assert "wants to share" in user.http.get("/dashboard").get_data(as_text=True)
    invite = user.get("/api/invites")[0]["id"]
    user.post(f"/api/invites/{invite}/accept")
    user.post(f"/api/workspaces/{ws}/switch")
    assert re.search(r'class="name">admin · ', user.http.get("/dashboard").get_data(as_text=True))
    assert not re.search(r'class="name">admin · ', admin.http.get("/dashboard").get_data(as_text=True))


def test_old_names_are_not_shown():
    text = "".join(re.sub(r"<!--.*?-->|\{#.*?#\}|^\s*//.*$", "", p.read_text(encoding="utf-8"), flags=re.S | re.M)
                   for p in (ROOT / "templates").glob("*.html"))
    for old in (">Bucket list<", ">DISC<", "Discretionary", "Utilisation", "Add Cash Transaction", "+ Add debt"):
        assert old not in text, old
