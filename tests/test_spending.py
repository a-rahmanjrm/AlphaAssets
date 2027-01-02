"""The spending ledger: every real spend once, and undo takes it back. Figures are invented."""
import json
import shutil
import sqlite3
import time

import pytest

CHARGE = ("Your credit card ending with#{d} was charged for EGP {a:.2f} at {m} on {day}/12/26 at 11:30. "
          "Card available limit is EGP {left:.2f}.")
INSTAPAY = "يرجى العلم انه تم تنفيذ تحويل لحظي بمبلغ {a:.2f} جم من حسابك المنتهي بـ ********4444 برقم مرجعي 0a1b2c3d بتاريخ {day}-12-2026 11:30"


@pytest.fixture(autouse=True)
def _ledger_clock(clock, monkeypatch):
    import db_manager
    from features import goals, spending
    monkeypatch.setattr(spending, "STRICT", True)
    for module in (spending, goals):
        monkeypatch.setattr(module, "date", db_manager.date)
    monkeypatch.setattr(spending, "datetime", db_manager.datetime)


@pytest.fixture
def a(admin):
    admin.bank(20000)
    admin.setup_card()
    # An opening charge, so later ones aren't taken for the card's first balance.
    payroll = admin.get("/api/accounts")["banks"][0]
    admin.put(f"/api/accounts/{payroll['id']}", {"name": payroll["name"], "sms_digits": "4444,5555"})
    return admin


def month(api, m="2026-12"):
    return api.get(f"/api/spending?month={m}")


def total(api):
    return month(api)["total"]


FEE = 0.7      # what InstaPay takes for the 700 these tests send


def rows(api):
    return [(i["label"], i["amount"], i["source"]) for i in month(api)["items"]]


def paste(api, text):
    api.post("/api/bank-sms/paste", {"text": text})
    for m in api.db.list_bank_messages("pending"):
        if m["kind"].startswith("instapay"):        # what it is about has its own tests (test_instapay.py)
            api.post(f"/api/bank-sms/{m['id']}/apply", {"about": "none"})
    return max((m for box in ("pending", "applied", "ignored") for m in api.db.list_bank_messages(box)),
               key=lambda m: m["id"])


def sms_charge(api, amount, merchant="SAMPLE CAFE", day=10, left=None):
    left = api.card()["available"] - amount if left is None else left
    return paste(api, CHARGE.format(d="1111", a=amount, m=merchant, day=day, left=left))


# ── each source ──

def test_card_charge_refund_payment_and_undo(a):
    a.charge(300, description="Carrefour Maadi")
    a.charge(100, kind="Credit", description="Refund from Carrefour")
    a.charge(50, kind="Credit", description="Paid at the branch")     # a payment, not a refund
    a.post("/api/cc/pay-statement", {"amount": 150, "bank_id": a.get("/api/accounts")["banks"][0]["id"]})
    m = month(a)
    assert m["total"] == 200 and m["by_category"] == {"Groceries": 200} and m["by_need"] == {"need": 200}
    for t in a.get("/api/cc/transactions"):
        a.delete(f"/api/cc/transaction/{t['id']}")
    assert total(a) == 0


def test_a_card_charge_keeps_the_category_that_was_picked(a):
    a.charge(40, description="Vegetables", category="Groceries")
    row, free = month(a)["items"][0], a.get("/api/dashboard")["disc"]
    assert (row["label"], row["amount"], row["category"], row["need"]) == ("Vegetables", 40, "Groceries", "need")
    # One that isn't in the list is refused, and nothing is kept of it.
    a.post("/api/cc/transaction", {"type": "Debit", "amount": 7, "description": "Other", "category": "Invented"}, status=400)
    assert a.get("/api/dashboard")["disc"] == free and len(a.get("/api/cc/transactions")) == 1


def test_budget_tick_partial_untick(a):
    food = a.budget(900, "Food basket", category="Household")
    a.post(f"/api/budget/{food}/pay", {"amount": 200})
    assert total(a) == 200
    a.post(f"/api/budget/{food}/check")
    assert sorted(r[1] for r in rows(a)) == [200, 700]
    a.post(f"/api/budget/{food}/check")
    assert total(a) == 200
    a.put(f"/api/budget/{food}", {"paid_amount": 150})
    assert total(a) == 150
    a.put(f"/api/budget/{food}", {"category": "Subscriptions", "description": "Box"})
    assert month(a)["by_category"] == {"Subscriptions": 150} and rows(a)[0][0] == "Box"


def test_reset_keeps_what_was_paid_and_next_cycle_adds(a):
    rent = a.budget(3000, "Rent", category="Household")
    a.post(f"/api/budget/{rent}/check")
    a.post("/api/budget/reset")
    assert total(a) == 3000
    a.post(f"/api/budget/{rent}/check")
    assert total(a) == 6000
    a.post(f"/api/budget/{rent}/check")
    assert total(a) == 3000


def test_savings_items_are_not_spending(a):
    item = a.budget(2000, "Monthly Savings", category="Savings")
    a.post(f"/api/budget/{item}/check")
    assert total(a) == 0


def test_sms_charge_undo_and_reapply(a):
    msg = sms_charge(a, 120)
    assert rows(a) == [("SAMPLE CAFE", 120, "sms")]
    a.post(f"/api/bank-sms/{msg['id']}/undo")
    assert total(a) == 0
    a.post(f"/api/bank-sms/{msg['id']}/apply", {})
    assert total(a) == 120


def test_undoing_an_sms_charge_from_the_card_page(a):
    msg = sms_charge(a, 120)
    a.delete(f"/api/cc/transaction/{msg['result']['card_txn_id']}")
    assert total(a) == 0


def test_bank_fee_gap_is_counted_once(a):
    sms_charge(a, 100, left=a.card()["available"] - 103)      # the bank took 3 more
    assert total(a) == 103
    assert ("Card balance difference", 3, "card") in rows(a)


def test_holder_charge_is_not_mine(a):
    a.post("/api/persons", {"uid": "SAM", "full_name": "Sample Person"})
    card = a.card()
    a.put(f"/api/accounts/{card['id']}", {"name": card["name"], "credit_limit": 10000, "cutoff_day": 20,
                                          "sms_digits": "1111", "holders": [{"digits": "1111", "uid": "SAM"}]})
    msg = sms_charge(a, 120)
    assert msg["result"].get("holder")
    assert rows(a) == []


def test_opening_card_balance_is_offered_not_counted(a):
    a.post("/api/dashboard/cc-balance", {"balance": 8000, "description": "Current balance"})
    m = month(a)
    assert m["total"] == 0 and m["skipped"][0]["reason"] == "opening"
    a.post("/api/dashboard/cc-balance", {"balance": 7800, "description": "Zara"})
    assert month(a)["by_category"] == {"Clothing": 200}
    a.post("/api/spending/restore", {"kind": m["skipped"][0]["ref_kind"], "ref": m["skipped"][0]["ref_id"]})
    assert total(a) == 2200


# ── never twice ──

@pytest.mark.parametrize("tick_first", [True, False])
def test_budget_item_paid_by_card_is_one_spend(a, tick_first):
    item = a.budget(450, "Doctor", category="Household")
    if tick_first:
        a.post(f"/api/budget/{item}/check")
        a.charge(450, description="Some clinic")
    else:
        a.charge(450, description="Some clinic")
        a.post(f"/api/budget/{item}/check")
    m = month(a)
    assert m["total"] == 450 and len(m["items"]) == 1
    assert m["items"][0]["source"] == "card" and m["items"][0]["category"] == "Household"
    a.post(f"/api/budget/{item}/check")       # untick: the charge still happened
    assert total(a) == 450
    a.post(f"/api/budget/{item}/check")
    a.delete(f"/api/cc/transaction/{a.get('/api/cc/transactions')[0]['id']}")
    assert rows(a) == [("Doctor", 450, "budget")]     # undo the charge: the tick stands again


@pytest.mark.parametrize("tick_first", [True, False])
def test_bill_with_a_slightly_different_charge(a, tick_first):
    item = a.budget(300, "Vodafone", category="Utility Bills")
    steps = [lambda: a.post(f"/api/budget/{item}/check"), lambda: a.charge(315.5, description="VODAFONE EGYPT")]
    for step in steps if tick_first else steps[::-1]:
        step()
    m = month(a)
    assert m["total"] == 315.5 and m["by_category"] == {"Utility Bills": 315.5}
    cover = m["items"][0]["covers"][0]
    a.post("/api/spending/separate", {"kind": cover["kind"], "ref": cover["ref"]})
    assert total(a) == 615.5


@pytest.mark.parametrize("tick_first", [True, False])
def test_subscription_sms_is_one_spend(a, tick_first):
    item = a.budget(200, "Netflix", category="Subscriptions", billing_day=9)
    if tick_first:
        a.post(f"/api/budget/{item}/check")
    msg = sms_charge(a, 219.99, "NETFLIX.COM")
    m = month(a)
    assert m["total"] == 219.99 and m["items"][0]["is_subscription"]
    a.post(f"/api/bank-sms/{msg['id']}/undo")
    assert total(a) == (200 if tick_first else 0)


def test_equal_subscription_charge_and_undo_leaves_nothing(a):
    a.budget(200, "Netflix", category="Subscriptions", billing_day=9)
    msg = sms_charge(a, 200, "NETFLIX.COM")
    assert total(a) == 200
    a.post(f"/api/bank-sms/{msg['id']}/undo")
    assert month(a)["items"] == []


def test_typed_charge_then_its_sms(a):
    a.charge(80, description="My coffee place", date="2026-12-09")
    sms_charge(a, 80, day=9)
    assert total(a) == 80


def test_instapay_out_is_spending_unless_it_was_saved(a):
    msg = paste(a, INSTAPAY.format(a=700, day=10))
    assert msg["kind"] == "instapay_out" and msg["status"] == "applied"
    assert total(a) == 700 + FEE
    # The person said it is no debt, so an entry of the same amount in Debts is another thing.
    a.post("/api/persons", {"uid": "SAM", "full_name": "Sample Person"})
    a.post("/api/debt-transaction", {"uid": "SAM", "type": "Gave", "amount": 700, "description": "Invented"})
    assert total(a) == 700 + FEE
    item = a.budget(700, "Monthly Savings", category="Savings")
    a.db._execute("DELETE FROM budget_history")
    a.post(f"/api/budget/{item}/check")
    a.db._execute("UPDATE budget_history SET logged_at = '2026-12-10 12:00:00'")
    a.db.update_bank_message(msg["id"], note="")
    assert total(a) == FEE


def test_account_debit_that_paid_the_card(a):
    msg = paste(a, "Your account ending with ********4444 is debited with amount EGP 500.00DR "
                   "On 10 DEC 2026 with transfer to another account.")
    assert msg["kind"] == "account_debit"
    assert total(a) == 500
    a.post("/api/cc/pay-statement", {"amount": 500})
    assert total(a) == 0
    a.delete(f"/api/cc/transaction/{a.get('/api/cc/transactions')[0]['id']}")
    assert total(a) == 500


def test_unlogged_card_gap_shrinks_when_its_sms_arrives_late(a):
    a.charge(10, date="2026-12-01")
    a.db._execute("UPDATE accounts SET last_verified = '2026-12-10' WHERE kind = 'card'")
    a.post("/api/dashboard/cc-balance", {"balance": 9490})
    assert total(a) == 510
    msg = sms_charge(a, 120, day=5, left=5000)
    assert msg["result"]["included"]
    assert total(a) == 510 and ("SAMPLE CAFE", 120, "sms") in rows(a)
    a.post(f"/api/bank-sms/{msg['id']}/undo")
    assert total(a) == 510


# ── quick add ──

def test_quick_add_bank_moves_disc_once_and_delete_puts_it_back(a):
    bank = a.get("/api/accounts")["banks"][0]["id"]
    disc = a.disc
    body = {"amount": 250, "category": "Household", "merchant": "Hardware shop", "source": "bank", "account_id": bank}
    a.post("/api/spending", {**body, "take_off": True})
    assert a.disc == disc - 250 and a.bank_balance() == 19750 and total(a) == 250
    assert "Hardware shop" in a.db.get_disc_log(1)[0]["description"]
    assert month(a)["items"][0]["put_back"] is True
    a.delete(f"/api/spending/{month(a)['items'][0]['id']}")     # without put_back
    assert a.bank_balance() == 19750 and total(a) == 0
    a.post("/api/spending", {**body, "take_off": False})
    assert a.disc == disc - 250


def test_quick_add_then_put_back(a):
    bank = a.get("/api/accounts")["banks"][0]["id"]
    a.post("/api/spending", {"amount": 250, "source": "bank", "account_id": bank, "take_off": True})
    r = a.raw("DELETE", f"/api/spending/{month(a)['items'][0]['id']}", {"put_back": True})
    assert r.get_json()["put_back"] and a.bank_balance() == 20000


def test_quick_add_then_the_sms_counts_and_deducts_once(a):
    bank = a.get("/api/accounts")["banks"][0]["id"]
    a.post("/api/spending", {"amount": 700, "source": "bank", "account_id": bank, "take_off": True,
                             "merchant": "Plumber", "category": "Household"})
    paste(a, INSTAPAY.format(a=700, day=10))
    m = month(a)
    assert m["total"] == 700 + FEE and a.bank_balance() == 19300 - FEE
    typed = next(i for i in m["items"] if i["amount"] == 700)
    assert typed["source"] == "sms" and typed["category"] == "Household"


def test_quick_add_asks_about_a_charge_already_there(a):
    paste(a, INSTAPAY.format(a=700, day=10))
    bank = a.get("/api/accounts")["banks"][0]["id"]
    body = {"amount": 700, "source": "bank", "account_id": bank, "take_off": True}
    r = a.post("/api/spending", body)
    assert r["recorded"] is False and r["same"] and a.bank_balance() == 19300 - FEE
    a.post("/api/spending", {**body, "anyway": True})
    assert total(a) == 1400 + FEE and a.bank_balance() == 18600 - FEE


def test_quick_add_cash_never_touches_the_count(a):
    a.post("/api/dashboard/cash", {"denominations": {"200": 3}})
    disc = a.disc
    r = a.post("/api/spending", {"amount": 60, "source": "cash", "merchant": "Koshary", "category": "Household"})
    assert r["recount_cash"] and a.disc == disc and total(a) == 60


@pytest.mark.parametrize("bad", [
    {"amount": 0}, {"amount": -5}, {"amount": "NaN"}, {"amount": 1e12}, {"amount": None}, {"day": "2026-02-30"},
    {"day": "2027-01-01"}, {"category": "Nope"}, {"category": "Savings"}, {"merchant": "x" * 81}, {"note": 5},
    {"source": "card"}, {"source": "bank"}, {"source": "bank", "account_id": "1"}])
def test_quick_add_rejects(a, bad):
    r = a.raw("POST", "/api/spending", {"amount": 10, "source": "cash", **bad})
    assert r.status_code == 422 and r.get_json()["error"] and total(a) == 0


def test_bad_requests(a):
    assert a.raw("GET", "/api/spending?month=2026-13").status_code == 422
    assert a.raw("PUT", "/api/spending/999", {"category": "Household"}).status_code == 422
    assert a.raw("POST", "/api/spending", [1]).status_code == 422


# ── categories ──

def test_recategorise_and_learn(a):
    for n, day in ((40, "2026-12-01"), (50, "2026-12-02")):
        a.charge(n, description=f"El Abd {n}", date=day)
    first = month(a)["items"][0]
    assert first["category"] == "Uncategorised" and first["need"] == "unsorted"
    assert a.put(f"/api/spending/{first['id']}", {"category": "Eating Out & Fun", "always": True})["also"] == 1
    a.charge(60, description="EL ABD Downtown 77")
    assert month(a)["by_category"] == {"Eating Out & Fun": 150} and month(a)["by_need"] == {"want": 150}


def test_not_spending_and_back(a):
    a.charge(90, description="Gift for a friend, paid back")
    a.post(f"/api/spending/{month(a)['items'][0]['id']}/skip")
    m = month(a)
    assert m["total"] == 0 and len(m["skipped"]) == 1
    a.post("/api/spending/restore", {"kind": m["skipped"][0]["ref_kind"], "ref": m["skipped"][0]["ref_id"]})
    assert total(a) == 90


def test_same_as_joins_a_budget_payment_to_a_charge(a):
    a.charge(640, description="Carrefour")
    item = a.budget(900, "Weekly shop", category="Household")
    a.post(f"/api/budget/{item}/check")
    assert total(a) == 1540
    m = month(a)
    budget = next(i for i in m["items"] if i["source"] == "budget")
    charge = a.get(f"/api/spending/{budget['id']}/charges")["charges"][0]
    a.post(f"/api/spending/{budget['id']}/same-as", {"id": charge["id"]})
    assert total(a) == 640


# ── contract functions ──

def test_record_is_idempotent_and_totals_daily(a):
    from features import spending
    kw = dict(day="2026-12-04", amount=500, category="Household", source="loan", ref_kind="loan", ref_id=7)
    one = spending.record(a.db, **kw)
    assert spending.record(a.db, **kw) == one
    assert spending.record(a.db, **{**kw, "ref_id": 8, "holder_uid": "SAM"}) == 0
    assert spending.record(a.db, **{**kw, "ref_id": 9, "category": "Savings"}) == 0
    t = spending.totals(a.db, "2026-12-01", "2026-12-31")
    assert t == {"total": 500, "by_category": {"Household": 500}, "by_need": {"need": 500}, "by_source": {"loan": 500}}
    d = spending.daily(a.db, "2026-12-03", "2026-12-05")
    assert [x["total"] for x in d] == [0, 500, 0]
    spending.remove(a.db, "loan", 7)
    assert spending.totals(a.db, "2026-12-01", "2026-12-31")["total"] == 0


def test_a_ledger_failure_never_blocks_the_money(a, monkeypatch):
    from features import spending
    monkeypatch.setattr(spending, "STRICT", False)
    monkeypatch.setattr(spending, "_card_txn", lambda *x: 1 / 0)
    before = a.card()["available"]
    a.charge(100)
    assert a.card()["available"] == before - 100


# ── backfill ──

def _forget(db):
    for table in ("spending", "spending_links", "spending_skips", "spending_gaps"):
        db._execute(f"DELETE FROM {table}")
    db._execute("DELETE FROM app_settings WHERE key LIKE 'spending%'")
    db._spending_ready = False


def test_backfill_gives_the_same_ledger_and_runs_once(a):
    a.charge(10, date="2026-12-01")
    a.charge(300, description="Carrefour", date="2026-12-02")
    sms_charge(a, 120)
    a.budget(200, "Netflix", category="Subscriptions", billing_day=9)
    sms_charge(a, 210, "NETFLIX.COM")
    rent = a.budget(3000, "Rent", category="Household")
    a.post(f"/api/budget/{rent}/check")
    part = a.budget(400, "Food", category="Household")
    a.post(f"/api/budget/{part}/pay", {"amount": 150})
    a.post("/api/dashboard/cc-balance", {"balance": a.card()["available"] - 33})
    a.db._execute("UPDATE budget_history SET logged_at = '2026-12-10 12:00:00'")
    a.db._execute("UPDATE disc_log SET logged_at = '2026-12-10 12:00:00'")
    live = month(a)
    _forget(a.db)
    again = month(a)
    key = lambda m: sorted((i["day"], i["label"], i["amount"], i["category"], i["source"]) for i in m["items"])  # noqa: E731
    assert key(again) == key(live) and again["total"] == live["total"]
    a.db._spending_ready = False
    assert key(month(a)) == key(live)
    a.post(f"/api/budget/{rent}/check")       # what was backfilled can still be undone
    assert total(a) == round(live["total"] - 3000, 2)


def test_backfill_budget_history(a):
    item = a.budget(500, "Water", category="Household")
    a.post(f"/api/budget/{item}/check")
    db = a.db
    db._execute("DELETE FROM budget_history")
    db._execute("DELETE FROM event_log")
    for at, action in (("2026-10-02 10:00:00", "checked"), ("2026-10-02 10:01:00", "unchecked"),    # a mistake
                       ("2026-10-03 10:00:00", "checked"), ("2026-10-20 09:00:00", "unchecked"),    # a reset
                       ("2026-11-05 10:00:00", "checked"), ("2026-11-28 09:00:00", "unchecked"),    # 23 days later
                       ("2026-12-02 10:00:00", "checked")):
        db._execute("INSERT INTO budget_history (logged_at, item_id, item_description, category, amount, action)"
                    " VALUES (?, ?, 'Water', 'Household', 500, ?)", (at, item, action))
    db._execute("INSERT INTO event_log (logged_at, entity_type, action) VALUES ('2026-10-20 09:00:01', 'Budget', 'reset')")
    _forget(db)
    assert [month(a, m)["total"] for m in ("2026-10", "2026-11", "2026-12")] == [500, 500, 500]


def test_backfill_is_fast(a):
    db = a.db
    with db._lock:
        c = db._get_connection()
        c.executemany("INSERT INTO transactions (txn_date, amount, txn_type, description, card_id) VALUES (?, ?, 'Debit', ?, NULL)",
                      [(f"2026-{n % 12 + 1:02d}-{n % 28 + 1:02d}", 10 + n % 900, f"Shop {n}") for n in range(3000)])
        c.executemany("INSERT INTO budget_history (logged_at, item_id, item_description, category, amount, action)"
                      " VALUES (?, ?, 'X', 'Household', ?, ?)",
                      [(f"2026-{n % 12 + 1:02d}-01 10:00:{n % 60:02d}", n % 40, 100 + n % 40, "checked" if n % 2 else "unchecked")
                       for n in range(1000)])
        c.commit()
    _forget(db)
    start = time.time()
    month(a)
    took = time.time() - start
    print(f"backfill of 4,000 rows: {took:.2f}s")
    assert took < 8


def test_page_opens(a):
    assert a.http.get("/spending").status_code == 200


def test_the_ledger_never_saves_half_of_a_failed_action(a, wfa):
    """The hook runs inside db.transaction(): if the action fails later, both go."""
    from features import spending
    with wfa.app.test_request_context():
        db = wfa._manager_for(next(iter(reversed(list(wfa._db_managers)))))
        spending.ensure(db)
        with pytest.raises(RuntimeError):
            with db.transaction():
                db.set_setting("half", "saved")
                spending.record(db, day="2026-01-02", amount=5, category="Other", source="manual")
                raise RuntimeError
        assert db.get_setting("half", "") == ""
        assert spending.totals(db, "2026-01-02", "2026-01-02")["total"] == 0


@pytest.mark.parametrize("how", ["pre-check", "sms"])
def test_what_a_card_owed_before_the_app_isnt_spending(admin, how):
    a = admin
    card = a.setup_card(limit=10000)
    if how == "sms":     # the first alert brings the bank's limit: 3,900 was owed before it
        paste(a, CHARGE.format(d="1111", a=100, m="SAMPLE CAFE", day=10, left=6000))
    else:
        a.post("/api/dashboard/payroll", {"mode": "paycheck", "paycheck_amount": 10, "balance_after": 10,
                                          "precheck": {"cards": {str(card): 6000}}})
    assert a.card()["available"] == 6000
    m = month(a)
    assert m["total"] == (100 if how == "sms" else 0)
    assert [(s["reason"], s["amount"]) for s in m["skipped"]] == [("opening", 3900 if how == "sms" else 4000)]
    paste(a, CHARGE.format(d="1111", a=50, m="SAMPLE CAFE", day=10, left=5945).replace("11:30", "11:45"))
    assert total(a) == (155 if how == "sms" else 55)     # a later gap of 5 is a real cost
