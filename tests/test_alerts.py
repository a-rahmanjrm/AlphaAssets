"""Alerts: limits, automatic checks, the engine's memory, and "Can I buy this?". Figures are invented."""
import json
import time

import pytest

SMS = ("Your credit card ending with#1111 was charged for EGP {a:.2f} at SAMPLE SHOP on 10/12/26 at 11:{m:02d}. "
       "Card available limit is EGP {left:.2f}.")


@pytest.fixture(autouse=True)
def _alerts_clock(clock, monkeypatch):
    import db_manager
    from features import alerts, banks, goals, loans, spending
    monkeypatch.setattr(alerts, "STRICT", True)
    monkeypatch.setattr(spending, "STRICT", True)
    for module in (alerts, goals, spending, banks, loans):
        for name in ("date", "datetime"):
            if hasattr(module, name) and module is not loans:
                monkeypatch.setattr(module, name, getattr(db_manager, name))
    return clock


@pytest.fixture
def a(admin):
    admin.bank(20000)
    admin.setup_card()
    return admin


def alerts(api):
    return api.get("/api/alerts")


def titles(api):
    return [x["title"] for x in alerts(api)["alerts"]]


def limit(api, kind, amount, **extra):
    return api.post("/api/alerts/limits", {"kind": kind, "amount": amount, **extra})["id"]


def bank_id(api, i=0):
    return str(api.get("/api/accounts")["banks"][i]["id"])


def spend(api, amount, category="Eating Out & Fun", day=None, status=200):
    return api.post("/api/spending", {"amount": amount, "category": category, "source": "cash", "merchant": "Sample",
                                      **({"day": day} if day else {})}, status)


# ── limits ──

def test_floor_levels_and_history(a):
    limit(a, "bank_below", 1000, target=bank_id(a))
    assert alerts(a)["alerts"] == []
    a.bank(1200)                                    # early warning from 1,000 / 80%
    got = alerts(a)["alerts"]
    assert [x["level"] for x in got] == ["warning"] and "1,200" in got[0]["text"]
    a.post(f"/api/alerts/{got[0]['id']}/read")
    assert a.get("/api/alerts/unread")["unread"] == 0
    a.bank(900)                                     # worse: unread again, the same alert
    worse = alerts(a)
    assert worse["unread"] == 1 and worse["alerts"][0]["id"] == got[0]["id"] and worse["alerts"][0]["level"] == "exceeded"
    a.post(f"/api/alerts/{got[0]['id']}/read")
    a.bank(1100)
    a.bank(900)                                     # bouncing on the line is not news
    assert alerts(a)["unread"] == 0
    a.bank(5000)
    solved = alerts(a)
    assert solved["alerts"] == [] and solved["history"][0]["id"] == got[0]["id"]


def test_same_alert_comes_back_after_a_day(a, clock):
    limit(a, "bank_below", 1000, target=bank_id(a))
    a.bank(900)
    a.post("/api/alerts/read-all")
    a.bank(5000)
    clock.set(2026, 12, 13)
    a.bank(800)
    got = alerts(a)
    assert got["unread"] == 1 and len(got["alerts"]) == 1 and got["history"] == []


@pytest.mark.parametrize("kind,extra,amount", [
    ("cash_below", {}, 600), ("savings_below", {}, 9000), ("free_below", {}, 21000),
    ("card_available_below", {"card": 1}, 9000), ("card_used_above", {"card": 1}, 20)])
def test_other_balances(a, kind, extra, amount):
    a.post("/api/dashboard/cash", {"denominations": {"200": 2}})
    a.post("/api/savings", {"amount": 8000})
    a.charge(3000)
    limit(a, kind, amount, **({"target": str(a.card()["id"])} if extra else {}))
    got = alerts(a)
    assert [x["level"] for x in got["alerts"]] == ["exceeded"], got["alerts"]


def test_category_and_wants_limits(a):
    limit(a, "category_spend", 1000, target="Eating Out & Fun", period="month")
    limit(a, "wants_spend", 2000, period="month", warn_at=100)
    spend(a, 850)
    assert titles(a) == ["Eating Out & Fun: EGP 150 left until 31 Dec"]
    spend(a, 1300, "Clothing")
    got = titles(a)
    assert "Wants went over your EGP 2,000 limit" in got and len(got) == 2
    spend(a, 5000, "Groceries")                     # a need moves neither
    assert len(titles(a)) == 2
    g = alerts(a)["guard"]
    assert g["left"] == -150 and g["spent"] == 2150 and g["until"] == "2026-12-31" and "Clothing" in g["tip"]


def test_week_and_cycle_spans(a, clock):
    from features import alerts as mod
    import datetime as dt
    assert [d.isoformat() for d in mod.span(a.db, "week", dt.date(2026, 12, 10))] == ["2026-12-05", "2026-12-11"]
    assert [d.isoformat() for d in mod.span(a.db, "week", dt.date(2026, 12, 12))] == ["2026-12-12", "2026-12-18"]
    a.db.set_setting("pay_day", "25")
    assert [d.isoformat() for d in mod.span(a.db, "cycle", dt.date(2026, 12, 10))] == ["2026-11-25", "2026-12-24"]
    a.db.set_setting("budget_last_paycheck_date", "2026-12-23")   # paid two days early
    assert [d.isoformat() for d in mod.span(a.db, "cycle", dt.date(2026, 12, 24))] == ["2026-12-23", "2027-01-24"]


def test_single_purchase_only_unplanned(a, clock):
    limit(a, "single_purchase", 1000)
    clock.set(2026, 12, 10, 13)
    spend(a, 900)
    item = a.budget(3000, "Rent", "Household")
    a.post(f"/api/budget/{item}/check")
    assert titles(a) == []
    spend(a, 1500)
    assert titles(a) == ["EGP 1,500 at Sample"]
    clock.set(2026, 12, 20)
    assert titles(a) == []


def test_refund_lowers_and_switch_off(a):
    i = limit(a, "bank_below", 1000, target=bank_id(a))
    a.bank(500)
    a.put(f"/api/alerts/limits/{i}", {"on": False})
    assert alerts(a)["alerts"] == [] and len(alerts(a)["history"]) == 1
    a.put(f"/api/alerts/limits/{i}", {"on": True, "amount": 400, "warn_at": 100})
    assert alerts(a)["alerts"] == []
    a.delete(f"/api/alerts/limits/{i}")
    assert alerts(a)["limits"] == []


@pytest.mark.parametrize("bad", [
    {}, {"kind": "nope", "amount": 5}, {"kind": ["x"], "amount": 5}, {"kind": "cash_below", "amount": "NaN"},
    {"kind": "cash_below", "amount": -1}, {"kind": "cash_below", "amount": 0}, {"kind": "cash_below", "amount": 1e10},
    {"kind": "bank_below", "amount": 5, "target": "999"}, {"kind": "category_spend", "amount": 5, "target": "<b>"},
    {"kind": "wants_spend", "amount": 5, "period": "year"}, {"kind": "cash_below", "amount": 5, "warn_at": 10},
    {"kind": "cash_below", "amount": 5, "warn_at": True}, {"kind": "cash_below", "amount": 5, "on": 1}])
def test_rejects(a, bad):
    a.post("/api/alerts/limits", bad, 422)


def test_more_rejects(a):
    card = str(a.card()["id"])
    a.post("/api/alerts/limits", {"kind": "card_used_above", "target": card, "amount": 150}, 422)
    limit(a, "cash_below", 50)
    a.post("/api/alerts/limits", {"kind": "cash_below", "amount": 60}, 422)
    a.post("/api/alerts/prefs", {"due_days": 0}, 422)
    a.post("/api/alerts/prefs", {"hack": True}, 422)
    a.post("/api/alerts/999/read", {}, 422)
    a.post("/api/alerts/999/snooze", {"days": 1}, 422)
    a.post("/api/alerts/can-buy", {"amount": 5, "category": "nope"}, 422)
    a.post("/api/alerts/can-buy", [], 422)


# ── automatic ──

def test_bank_minimum(a):
    bank = a.get("/api/accounts")["banks"][0]
    a.db._execute("UPDATE accounts SET min_balance = 3000 WHERE id = ?", (bank["id"],))
    a.bank(2500)
    assert titles(a) == [f"{bank['name']} is under the bank's minimum"]
    a.post("/api/alerts/prefs", {"minimum": False})
    assert titles(a) == []


def test_installment_due_overdue_missed(a, clock):
    a.post("/api/installments", {"product": "Sofa", "total_amount": 5000, "months": 10, "plan_type": "with_fees",
                                 "start_date": "2026-10-12", "payment_day": 12})
    got = alerts(a)["alerts"]
    assert [(x["title"], x["level"]) for x in got] == [("Sofa installment is due on 12 Dec", "warning")]
    clock.set(2026, 12, 14)
    assert [x["level"] for x in alerts(a)["alerts"]] == ["exceeded"]
    inst = a.get("/api/installments")[0]["id"]
    a.post(f"/api/installments/{inst}/pay-month")
    assert alerts(a)["alerts"] == []
    clock.set(2027, 2, 5)
    assert titles(a) == ["Sofa: no payment recorded for January 2027"]


def test_loan_due_and_interest(a):
    r = a.raw("POST", "/api/loans", {"name": "Car", "kind": "other", "principal": 100000, "annual_rate": 24, "months": 24,
                                     "payment": 1500, "method": "revolving", "start_date": "2026-11-01", "due_day": 11,
                                     "paid_months": 0})
    assert r.status_code == 200, r.get_data(as_text=True)
    got = titles(a)
    assert "Car isn't getting smaller" in got, got
    assert "Car is due tomorrow" in got


def test_budget_overdue(a):
    item = a.budget(300, "Gym", billing_day=5)
    a.budget(300, "Later", billing_day=25)
    assert titles(a) == ["Gym was due on 5 Dec"]
    a.post(f"/api/budget/{item}/check")
    assert titles(a) == []


def test_card_bill_waits_for_pay_day_and_leaves_later_purchases_out(a, clock):
    a.charge(2000, "2026-12-10")
    assert titles(a) == []                          # the statement hasn't closed
    clock.set(2026, 12, 22)
    a.charge(700, "2026-12-22")
    assert titles(a) == []                          # pay day is 1 Jan
    clock.set(2026, 12, 30)
    got = alerts(a)["alerts"]
    assert [x["title"] for x in got] == ["Credit Card bill: EGP 2,000 to pay"]
    card = a.card()
    a.post("/api/cc/pay-statement", {"card_id": card["id"], "amount": 2000, "bank_id": int(bank_id(a))})
    assert titles(a) == []


def test_card_full_and_own_limit(a):
    a.charge(9500)
    assert titles(a) == ["Credit Card is 95% used"]
    limit(a, "card_used_above", 99, target=str(a.card()["id"]), warn_at=100)
    assert titles(a) == []


def test_a_card_over_its_limit_says_by_how_much(a):
    a.charge(9500)
    card = a.card()
    a.post("/api/dashboard/cc-balance", {"card_id": card["id"], "balance": -250})
    got = [x for x in alerts(a)["alerts"] if "% used" in x["title"]]
    assert [(x["title"], x["text"]) for x in got] == [("Credit Card is 102% used", "It is EGP 250 over its EGP 10,000 limit.")]


def test_goal_behind(a, clock):
    a.post("/api/goals", {"name": "Trip", "target": 10000, "type": "treat", "planned_date": "2027-06-01"})
    assert titles(a) == []
    clock.set(2027, 3, 20)
    assert titles(a) == ["Trip is a little behind"]


# ── engine ──

def test_daily_check_needs_no_change(a, clock):
    a.budget(300, "Gym", billing_day=11)
    assert a.get("/api/alerts/unread")["unread"] == 0
    clock.set(2026, 12, 12)
    a.http.get("/dashboard")
    assert a.db._execute("SELECT COUNT(*) AS n FROM alerts", fetch="one")["n"] == 1


def test_snooze(a, clock):
    limit(a, "bank_below", 1000, target=bank_id(a))
    a.bank(1100)
    i = alerts(a)["alerts"][0]["id"]
    a.post(f"/api/alerts/{i}/snooze", {"days": 3})
    got = alerts(a)
    assert got["unread"] == 0 and got["alerts"] == [] and got["snoozed"][0]["id"] == i
    clock.set(2026, 12, 14)
    assert a.get("/api/alerts/unread")["top"]["id"] == i
    a.post(f"/api/alerts/{i}/snooze", {"days": 7})
    a.bank(100)                                     # worse breaks the quiet
    assert alerts(a)["unread"] == 1


def test_snooze_carries_into_a_new_month(a, clock):
    limit(a, "bank_below", 1000, target=bank_id(a))
    a.bank(100)
    clock.set(2026, 12, 30)
    a.post(f"/api/alerts/{alerts(a)['alerts'][0]['id']}/snooze", {"days": 7})
    clock.set(2027, 1, 2)
    got = alerts(a)
    assert got["alerts"] == [] and len(got["snoozed"]) == 1


def test_a_failing_check_never_breaks_or_resolves(a, monkeypatch):
    from features import alerts as mod
    limit(a, "bank_below", 1000, target=bank_id(a))
    a.bank(100)
    monkeypatch.setattr(mod, "STRICT", False)

    def boom(_snap):
        raise RuntimeError("no")
    monkeypatch.setitem(mod.CHECKS, "limits", boom)
    a.bank(90000)
    assert len(alerts(a)["alerts"]) == 1            # unknown isn't solved
    monkeypatch.setattr(mod, "Snap", boom)
    a.bank(80000)                                   # the change itself still works
    assert a.bank_balance() == 80000


def test_badge_header_and_quiet_writes(a):
    limit(a, "bank_below", 1000, target=bank_id(a))
    r = a.raw("POST", "/api/dashboard/payroll", {"amount": 100})
    assert r.headers["X-Alerts-Unread"] == "1"
    before = a.db._get_connection().total_changes
    alerts(a)
    alerts(a)
    assert a.db._get_connection().total_changes == before


def test_databases_are_separate(a, user):
    limit(a, "bank_below", 1000, target=bank_id(a))
    a.bank(100)
    assert alerts(user)["alerts"] == [] and alerts(user)["limits"] == []


def test_deleting_a_database_does_not_bring_its_file_back(a, wfa):
    import os
    new = a.post("/api/workspaces", {"name": "Second"})["id"]
    a.get("/api/dashboard")
    path = wfa.auth.get_workspace(new)["db_file"]
    a.delete(f"/api/workspaces/{new}")
    assert not os.path.exists(path)
    for name in os.listdir(wfa.DELETED_DIR):        # dated by the fake clock: not for other tests
        if name.endswith(os.path.basename(path)):
            os.remove(os.path.join(wfa.DELETED_DIR, name))


def _phone(a, **extra):
    token = a.post("/api/bank-sms/token", {"device": "android"})["token"]
    client = a.app.app.test_client()

    def send(text, **more):
        r = client.post("/api/bank-sms/ingest", data=json.dumps({"text": text, **extra, **more}),
                        content_type="application/json", headers={"Authorization": f"Bearer {token}"})
        assert r.status_code == 200, r.get_data(as_text=True)
        return r.get_json()
    return send


def test_sms_brings_alerts_to_the_phone_once(a):
    a.charge(10)
    limit(a, "card_available_below", 5000, target=str(a.card()["id"]))
    send = _phone(a)
    quiet = send(SMS.format(a=6000, left=3990, m=1), alerts=False)
    assert "alerts" not in quiet and " · " not in quiet["summary"]
    got = send(SMS.format(a=10, left=3980, m=5), alerts=True)
    assert [x["title"] for x in got["alerts"]] == ["Credit Card is below EGP 5,000"]
    assert send(SMS.format(a=10, left=3970, m=9), alerts=True)["alerts"] == []


def test_older_phone_gets_it_in_the_summary(a):
    a.charge(10)
    limit(a, "card_available_below", 5000, target=str(a.card()["id"]))
    assert _phone(a)(SMS.format(a=6000, left=3990, m=1))["summary"].endswith(" · Credit Card is below EGP 5,000")


def test_background_work_is_covered(a, wfa):
    """The SMS reader's thread: an app context with a workspace and no request."""
    from flask import g
    limit(a, "bank_below", 1000, target=bank_id(a))
    with a.http.session_transaction() as s:
        me = wfa.auth.get_user(wfa.auth.session_user(s["sid"])["id"])
    ws = wfa.auth.get_workspace(me["active_workspace_id"])
    with wfa.app.app_context():
        g.user, g.workspace = None, ws
        bank = wfa.db.get_accounts("bank")[0]
        wfa.db.set_account_balance(bank, 100)
    assert a.db._execute("SELECT COUNT(*) AS n FROM alerts", fetch="one")["n"] == 1


def test_fast_enough(populated):
    from features import alerts as mod
    a = populated
    for i, kind in enumerate(("cash_below", "savings_below", "free_below", "single_purchase", "wants_spend")):
        limit(a, kind, 100 + i)
    for n in range(300):
        a.db._execute("INSERT INTO spending (day, amount, category, need, ref_kind, ref_id) VALUES (?, 10, 'Clothing',"
                      " 'want', 'manual', ?)", (f"2026-{9 + n % 4:02d}-{1 + n % 28:02d}", f"t{n}"))
    mod.evaluate(a.db)
    start = time.perf_counter()
    for _ in range(10):
        mod.evaluate(a.db)
    took = (time.perf_counter() - start) / 10
    print(f"evaluate: {took * 1000:.1f} ms")
    assert took < 0.05


# ── pace, suggestions, can I buy, waiting ──

def past(a, wants=1000):
    for m in (9, 10, 11):
        for d in (3, 20):
            spend(a, wants / 2, day=f"2026-{m:02d}-{d:02d}")
        spend(a, 2000, "Groceries", day=f"2026-{m:02d}-05")


def test_pace_needs_two_months_and_only_informs(a):
    spend(a, 500, day="2026-11-03")
    assert alerts(a)["guard"]["pace"] is None       # one whole month isn't a habit
    past(a)
    spend(a, 900)
    g = alerts(a)["guard"]["pace"]
    assert g["months"] == 3 and g["usual_month"] == 1000 + round(500 / 3, 2)
    spend(a, 1500)
    got = [x for x in alerts(a)["alerts"] if "usual" in x["title"]]
    assert len(got) == 1 and got[0]["level"] == "info"
    limit(a, "wants_spend", 1000, period="month")   # the own limit speaks instead
    assert not [x for x in titles(a) if "usual" in x]


def test_suggestions_are_offered_not_set(a):
    assert alerts(a)["suggestions"] == []
    past(a)
    got = alerts(a)
    offers = {s["kind"]: s["amount"] for s in got["suggestions"]}
    assert offers["wants_spend"] == 1000 and offers["category_spend"] == 1000 and offers["free_below"] == 700
    assert got["limits"] == []
    a.post("/api/alerts/suggestions/dismiss", {"key": "wants_spend:"})
    assert "wants_spend" not in {s["kind"] for s in alerts(a)["suggestions"]}


def buy(a, amount, category="Clothing"):
    return a.post("/api/alerts/can-buy", {"amount": amount, "category": category})


def test_can_buy(a):
    a.budget(3000, "Rent", "Household", billing_day=28)
    a.post("/api/goals", {"name": "Trip", "target": 4000, "type": "treat", "planned_date": "2027-02-01"})
    got = buy(a, 500)
    assert got["verdict"] == "yes" and got["free_before"] == 17000 and got["free_after"] == 16500
    assert got["bills"][0] == {"name": "Rent", "amount": 3000, "due": "2026-12-28", "waits": False}
    assert got["treat"]["name"] == "Trip" and got["bills_set_aside"] == 3000
    assert buy(a, 17000.01)["verdict"] == "no"
    limit(a, "wants_spend", 1000, period="month")
    limit(a, "free_below", 5000)
    assert buy(a, 500)["verdict"] == "yes"
    assert buy(a, 900)["verdict"] == "close"
    no = buy(a, 1200)
    assert no["verdict"] == "no" and no["fits_up_to"] == 1000
    assert buy(a, 1200, "Groceries")["verdict"] == "yes"   # a need isn't under the wants limit
    assert a.disc == 17000 and alerts(a)["alerts"] == []   # asking changes nothing


def test_a_limit_never_promises_money_that_is_not_there(a):
    limit(a, "wants_spend", 5000, period="month")
    assert "a day keeps you inside" in alerts(a)["guard"]["tip"]
    a.budget(18000, "Rent", "Household")
    assert "only EGP 2,000" in alerts(a)["guard"]["tip"]
    a.budget(5000, "School", "Education")
    assert "can wait" in alerts(a)["guard"]["tip"]


def test_can_buy_says_when_it_counts_on_people(a):
    a.bank(1000)
    a.post("/api/persons", {"uid": "SAM", "full_name": "Sample Person"})
    a.post("/api/debt-transaction", {"uid": "SAM", "type": "Gave", "amount": 5000, "description": "Invented"})
    got = buy(a, 2000)
    assert got["verdict"] == "close" and "still owe you" in got["checks"][0]["text"]


def test_wait_a_day(a, clock):
    i = a.post("/api/alerts/waits", {"amount": 800, "category": "Clothing", "what": "Shoes"})["id"]
    assert alerts(a)["alerts"] == []
    clock.set(2026, 12, 11, 12, 1)
    assert a.get("/api/alerts/unread")["top"]["title"] == "Do you still want Shoes?"
    a.post(f"/api/alerts/waits/{i}", {"status": "skipped"})
    got = alerts(a)
    assert got["alerts"] == [] and got["waits"] == [] and got["let_go"] == {"count": 1, "amount": 800}
    a.post(f"/api/alerts/waits/{i}", {"status": "bought"}, 422)


def test_hostile_text_stays_text(a):
    a.post("/api/alerts/waits", {"amount": 5, "category": "Clothing", "what": "<img src=x onerror=alert(1)>"})
    assert alerts(a)["waits"][0]["what"].startswith("<img")
    a.post("/api/alerts/waits", {"amount": 5, "category": "Clothing", "what": "x" * 81}, 422)


def test_page_opens(a):
    r = a.http.get("/alerts")
    assert r.status_code == 200 and b"alerts_badge.js" in r.data
