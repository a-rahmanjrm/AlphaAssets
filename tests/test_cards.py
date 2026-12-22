"""Credit cards: charges, refunds, statements, undo, card installments and holds."""
import threading

import pytest

from conftest import assert_disc_adds_up


def plan(api, total=6000, months=6, start="2026-10-05", **extra):
    """A card purchase turned into installments: the charge, then the plan."""
    api.charge(total, start)
    api.post("/api/installments", {"product": "Phone", "total_amount": total, "months": months,
                                   "plan_type": "triple_zero", "start_date": start, "is_cc": True, **extra})
    return api.get("/api/installments")[0]["id"]


def test_charge_refund_undo(fresh):
    a = fresh
    a.setup_card()
    a.charge(1200.5)
    a.charge(200, kind="Credit")
    c = a.get("/api/cc/balance")
    assert (c["available"], c["statement_due"]["total"], a.disc) == (8999.5, 1000.5, -1000.5)
    for t in a.get("/api/cc/transactions"):
        a.delete(f"/api/cc/transaction/{t['id']}")
    assert a.get("/api/cc/balance")["available"] == 10000 and a.disc == 0
    a.delete("/api/cc/transaction/999", status=404)


def test_set_balance_records_the_difference(fresh):
    a = fresh
    a.setup_card()
    a.post("/api/dashboard/cc-balance", {"balance": 7500})
    a.post("/api/dashboard/cc-balance", {"balance": 7500})
    a.post("/api/dashboard/cc-balance", {"balance": 8000})
    assert [(t["txn_type"], t["amount"]) for t in a.get("/api/cc/transactions")] == [("Credit", 500), ("Debit", 2500)]


def test_pay_statement_from_bank_leaves_disc(fresh):
    a = fresh
    a.setup_card()
    a.bank(5000)
    a.charge(1500)
    before = a.disc
    bank = a.get("/api/accounts")["banks"][0]["id"]
    r = a.post("/api/cc/pay-statement", {"amount": 1500, "bank_id": bank})
    assert (r["spending"], r["credit"], r["still_owed"]) == (1500, 0, 0)
    assert a.bank_balance() == 3500 and a.disc == before
    a.delete(f"/api/cc/transaction/{a.get('/api/cc/transactions')[0]['id']}")
    assert a.bank_balance() == 5000 and a.get("/api/cc/balance")["available"] == 8500 and a.disc == before


def test_installment_billing_follows_statement_days(fresh, clock):
    a = fresh
    a.setup_card(cutoff_day=20)
    i = plan(a)
    c = a.get("/api/cc/balance")                       # 10 December: October and November are billed
    assert [m["period"] for m in c["statement_due"]["installments"]] == ["2026-10", "2026-11"]
    assert (c["amount_on_hold"], c["statement_installments_total"], c["statement_owed"]) == (4000, 1000, 3000)
    clock.set(2026, 12, 20)
    c = a.get("/api/cc/balance")
    assert len(c["statement_due"]["installments"]) == 3 and c["amount_on_hold"] == 3000
    clock.set(2027, 6, 1)
    inst = next(x for x in a.get("/api/installments") if x["id"] == i)
    assert (inst["status"], inst["remaining_months"]) == ("settled", 0)
    assert a.get("/api/cc/balance")["statement_due"]["total"] == 6000
    assert_disc_adds_up(a)


def test_next_bill_waits_for_pay_day(fresh, clock):
    a = fresh
    a.setup_card(cutoff_day=20)
    plan(a)
    clock.set(2026, 12, 22)                            # after the statement, before pay day (1st)
    c = a.get("/api/cc/balance")
    assert c["installments_held"] and c["held_until"] == "2027-01-01" and c["statement_owed"] == 3000
    clock.set(2027, 1, 1)
    c = a.get("/api/cc/balance")
    assert not c["installments_held"] and c["statement_owed"] == 4000
    assert a.get("/api/log/disc")["rows"][0]["entity"] == "Card Bill Hold"
    assert_disc_adds_up(a)


def test_last_month_takes_the_rounding(fresh, clock):
    a = fresh
    a.setup_card()
    plan(a, total=7900)
    clock.set(2027, 6, 1)
    amounts = [m["amount"] for m in a.get("/api/cc/balance")["statement_due"]["installments"]]
    assert amounts == [1316.66] * 5 + [1316.70] and round(sum(amounts), 2) == 7900


def test_statement_payment_covers_oldest_months_and_undoes(fresh):
    a = fresh
    a.setup_card()
    plan(a)
    a.charge(300)
    before = a.get("/api/cc/balance")
    r = a.post("/api/cc/pay-statement", {"amount": 1100})
    assert [m["period"] for m in r["installments"]] == ["2026-10"] and r["spending"] == 100
    r = a.post("/api/cc/pay-statement", {"amount": 1200})
    assert [m["period"] for m in r["installments"]] == ["2026-11"] and r["still_owed"] == 0
    for t in a.get("/api/cc/transactions")[:2]:
        assert t["description"] == "Statement payment"
        a.delete(f"/api/cc/transaction/{t['id']}")
    after = a.get("/api/cc/balance")
    assert after["statement_due"] == before["statement_due"] and after["available"] == before["available"]


def test_unbill_and_card_month_rules(fresh):
    a = fresh
    a.setup_card()
    i = plan(a)
    a.post(f"/api/installments/{i}/pay-month", status=400)
    assert a.post(f"/api/installments/{i}/unpay-month")["period"] == "2026-11"
    assert [m["period"] for m in a.get("/api/cc/balance")["statement_due"]["installments"]] == ["2026-10"]
    assert_disc_adds_up(a)
    a.post("/api/cc/pay-statement", {"amount": 1000})
    a.post(f"/api/installments/{i}/unpay-month", status=400)    # paid with a statement


def test_second_card_is_separate(fresh):
    a = fresh
    a.setup_card()
    b = a.post("/api/accounts", {"kind": "card", "name": "Two", "credit_limit": 3000, "cutoff_day": 5})["id"]
    a.charge(100, card_id=b)
    assert a.get(f"/api/cc/balance?card_id={b}")["available"] == 2900
    assert a.get("/api/cc/balance")["available"] == 10000
    a.delete(f"/api/accounts/{b}", status=400)
    a.post("/api/cc/pay-statement", {"card_id": b, "amount": 100})
    a.delete(f"/api/accounts/{b}")
    assert len(a.get("/api/accounts")["cards"]) == 1


def test_account_rules(fresh):
    a = fresh
    bank = a.get("/api/accounts")["banks"][0]["id"]
    a.delete(f"/api/accounts/{bank}", status=400)
    a.post("/api/accounts", {"kind": "wallet", "name": "x"}, status=400)
    a.post("/api/accounts", {"kind": "bank", "name": " "}, status=400)
    a.post("/api/accounts", {"kind": "card", "name": "x", "cutoff_day": 32}, status=400)
    a.post("/api/accounts", {"kind": "card", "name": "x", "credit_limit": -1}, status=400)
    a.post("/api/accounts", {"kind": "bank", "name": "x", "sms_digits": "12"}, status=400)
    a.post("/api/accounts", {"kind": "bank", "name": "x", "sms_digits": "1234"})
    a.post("/api/accounts", {"kind": "bank", "name": "y", "sms_digits": "1234"}, status=400)
    a.put("/api/accounts/999", {"name": "x"}, status=404)


@pytest.mark.parametrize("bad", [0, -5, "x", None])
def test_bad_statement_amount(fresh, bad):
    fresh.post("/api/cc/pay-statement", {"amount": bad}, status=400)


@pytest.mark.parametrize("bad", ["debit", "Refund", "", None])
def test_unknown_type_changes_nothing(fresh, bad):
    fresh.setup_card()
    fresh.charge(100)
    fresh.raw("POST", "/api/cc/transaction", {"amount": 50, "type": bad})
    assert fresh.get("/api/cc/balance")["available"] == 9900


def test_confirming_the_same_balance_adds_nothing(fresh):
    fresh.setup_card(limit=1000)
    for _ in range(3):
        fresh.charge(0.1)
    fresh.post("/api/dashboard/cc-balance", {"balance": 999.7})
    assert len(fresh.get("/api/cc/transactions")) == 3


def test_archived_card_refuses_charges(fresh):
    b = fresh.post("/api/accounts", {"kind": "card", "name": "Two", "credit_limit": 3000})["id"]
    fresh.delete(f"/api/accounts/{b}")
    assert fresh.raw("POST", "/api/cc/transaction",
                     {"card_id": b, "amount": 500, "type": "Debit"}).status_code in (400, 404, 422)


def test_two_charges_at_the_same_moment(fresh, monkeypatch):
    """Both requests are held between reading the card and writing it."""
    import db_manager
    fresh.setup_card()
    gate = threading.Barrier(2, timeout=2)
    original = db_manager.DatabaseManager.set_account_balance

    def slow_set(self, account, amount):
        try:
            gate.wait()
        except threading.BrokenBarrierError:
            pass       # with a lock in place the second request never gets here in time
        return original(self, account, amount)
    monkeypatch.setattr(db_manager.DatabaseManager, "set_account_balance", slow_set)
    second = fresh.app.app.test_client()
    second.post("/login", data={"username": "admin", "password": "admin-test-pw"})
    body = {"amount": 100, "type": "Debit", "description": "x"}
    threads = [threading.Thread(target=c.post, args=("/api/cc/transaction",), kwargs={"json": body})
               for c in (fresh.http, second)]
    [t.start() for t in threads]
    [t.join() for t in threads]
    monkeypatch.undo()
    assert len(fresh.db.get_all_transactions()) == 2
    assert fresh.db.get_latest_balance("Credit Card")["amount"] == 9800


def test_renaming_keeps_the_limit(fresh):
    card = fresh.setup_card(limit=5000)
    fresh.put(f"/api/accounts/{card}", {"name": "New name"})
    assert fresh.card()["credit_limit"] == 5000
