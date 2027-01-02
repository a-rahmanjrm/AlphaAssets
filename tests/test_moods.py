"""The figures behind the wallet: what to pay next, and "You can enjoy" is never more than is safe."""
import datetime as dt
import random

import pytest


@pytest.fixture(autouse=True)
def strict(wfa, clock, monkeypatch):
    from features import alerts, banks, goals, moods, spending

    class FakeDate(dt.date):
        @classmethod
        def today(cls):
            return clock.now.date()
    for module in (alerts, banks, goals, spending):
        monkeypatch.setattr(module, "date", FakeDate)
    monkeypatch.setattr(moods, "STRICT", True)


def figures(api) -> dict:
    """The mood figures, after checking everything that must hold whatever the data."""
    dash = api.get("/api/dashboard")
    m, disc, b = dash["moods"], dash["disc"], dash["disc_breakdown"]
    near = lambda x: pytest.approx(x, abs=0.03)   # noqa: E731
    e, h = m["enjoy"], m["enjoy"]["how"]
    assert h["start"] == disc
    assert all(k["amount"] > 0 for k in h["kept"]), "it only ever takes away"
    assert h["start"] - sum(k["amount"] for k in h["kept"]) == near(h["pool_raw"])
    assert e["pool"] == max(h["pool_raw"], 0)
    assert 0 <= e["today"] <= e["pool"] <= max(disc, 0)
    assert e["today"] == int(e["today"])
    assert e["days"] >= 1 and e["next_pay"] > dt.date.min.isoformat()
    per_day = h["limit"]["per_day"] if h["limit"] else h["share"]
    assert e["today"] <= max(per_day - h["spent_today"], 0) + 0.01
    assert (e["today"] > 0) == (e["state"] == "ok")
    if not e["today"]:
        assert e["step"] or e["changes_on"]
        assert e["state"] == "empty" or e["changes_on"] > api.app.today()
    bills = m["bills"]
    assert sum(i["amount"] for i in bills["items"]) - bills["credit"] == near(b["to_pay"]["total"])
    w = m["where"]
    assert w["banks"] + w["cash"] + w["owed_to_you"] - w["you_owe"] - w["bills"] == near(disc)
    assert w["free"] == disc
    assert sum(r["owed"] for r in m["debt"]["rows"]) == near(m["debt"]["total"])
    order = [r["riba"] for r in m["debt"]["rows"]]
    assert order == sorted(order, reverse=True), "riba first"
    assert not any(a["title"].startswith("Short by") for a in m["attention"]), "the wallet says it already"
    return m


def kept(m) -> dict:
    return {k["key"]: k["amount"] for k in m["enjoy"]["how"]["kept"]}


# ── the figures ──

def test_empty_database(fresh):
    m = figures(fresh)
    assert m["enjoy"]["state"] == "empty" and m["enjoy"]["today"] == 0
    assert m["attention"] == [] and m["bills"]["items"] == [] and m["debt"]["rows"] == []


def test_populated(populated):
    figures(populated)


def test_plain_share_until_pay_day(admin):
    admin.bank(2250)
    m = figures(admin)["enjoy"]   # 10 December, paid on the 1st: 22 days, today included
    assert (m["days"], m["next_pay"], m["pool"], m["today"]) == (22, "2027-01-01", 2250, 102)
    assert m["pay_day_set"] is True


def test_early_paycheck_counts_to_the_pay_day_after(admin, clock):
    admin.post("/api/life/settings", {"pay_day": 25})
    admin.bank(1000)
    assert figures(admin)["enjoy"]["next_pay"] == "2026-12-25"
    clock.set(2026, 12, 23)
    r = admin.post("/api/dashboard/payroll", {"mode": "paycheck", "paycheck_amount": 9000, "balance_after": 10000,
                                              "precheck": {"banks": {}, "cards": {}, "confirmed": [
                                                  "cash", "debts", "budget", "donation", *(f"bank:{i}" for i in range(9)),
                                                  *(f"card:{i}" for i in range(9))]}})
    admin.post("/api/paycheck/apply", {"run_id": r["run_id"], "amount": 9000})
    m = figures(admin)["enjoy"]
    assert m["next_pay"] == "2027-01-25", "two days' share of a whole month's pay would be far too much"
    assert m["days"] == 33


def test_treat_share_and_the_message(admin):
    admin.bank(5000)
    admin.post("/api/savings", {"amount": 3000})
    goal = admin.post("/api/goals", {"name": "Dahab", "type": "treat", "target": 2000, "planned_date": "2026-12-20"})["id"]
    admin.post(f"/api/goals/{goal}/set-aside", {"amount": 500})
    m = figures(admin)
    assert kept(m)["treat"] == 1500, "before pay day: all that is missing"
    assert m["enjoy"]["treat"] == {"name": "Dahab", "planned_date": "2026-12-20", "cost": 2000, "saved": 500}
    admin.put(f"/api/goals/{goal}", {"planned_date": "2027-12-10"})
    far = kept(figures(admin))["treat"]
    assert far == pytest.approx(1500 * 22 / 365, abs=0.02)
    admin.post(f"/api/goals/{goal}/set-aside", {"amount": 700})
    assert "treat" not in kept(figures(admin)), "this month's share is already set aside"


def test_owed_money_and_undated_goals(admin):
    admin.bank(1000)
    admin.post("/api/debt-transaction", {"name": "Sam", "type": "Gave", "amount": 400, "description": "Invented"})
    admin.post("/api/goals", {"name": "Some day", "type": "treat", "target": 9000})
    m = figures(admin)
    assert kept(m) == {"owed": 400} and m["enjoy"]["pool"] == 1000
    assert m["enjoy"]["treat"]["planned_date"] == ""


def test_card_bill_that_waits(admin, clock):
    admin.bank(9000)
    admin.setup_card(cutoff_day=20)
    admin.post("/api/installments", {"product": "Phone", "total_amount": 6000, "months": 6,
                                     "plan_type": "triple_zero", "start_date": "2026-12-05", "is_cc": True})
    clock.set(2026, 12, 22)
    held = admin.get("/api/dashboard")["disc_breakdown"]["to_pay"]["card_held"]
    assert held and kept(figures(admin))["held"] == held[0]["amount"]


def test_minimum_balance_and_own_limits_share_one_cushion(admin):
    admin.bank(5000)
    bank = admin.get("/api/accounts")["banks"][0]
    admin.db._execute("UPDATE accounts SET min_balance = 1000 WHERE id = ?", (bank["id"],))
    assert kept(figures(admin)) == {"minimum": 1000}
    admin.post("/api/alerts/limits", {"kind": "free_below", "amount": 1500})
    assert kept(figures(admin)) == {"minimum": 1000, "limits": 500}
    admin.post("/api/alerts/limits", {"kind": "bank_below", "target": str(bank["id"]), "amount": 2000})
    assert kept(figures(admin)) == {"minimum": 1000, "limits": 1000}


def test_limit_on_wants_and_todays_treats(admin):
    admin.bank(22000)
    figures(admin)
    admin.post("/api/spending", {"amount": 300, "category": "Eating Out & Fun", "merchant": "Cafe", "source": "cash", "day": "2026-12-10"})
    m = figures(admin)["enjoy"]
    assert m["how"]["spent_today"] == 300 and m["today"] == int(22300 / 22 - 300)
    admin.post("/api/alerts/limits", {"kind": "wants_spend", "period": "month", "amount": 300})
    m = figures(admin)["enjoy"]
    assert m["today"] == 0 and m["state"] == "used" and m["changes_on"] == "2027-01-01"
    assert m["how"]["limit"]["left"] == 0


def test_loan_left_out_and_missed_months(admin, clock):
    admin.bank(20000)
    loan = {"name": "Car", "kind": "bank", "method": "reducing", "principal": 12000, "annual_rate": 24, "months": 12,
            "start_date": "2026-11-05", "due_day": 5, "in_disc": False}
    admin.post("/api/loans", loan)
    m = figures(admin)
    assert kept(m)["loans"] == pytest.approx(1134.72, abs=0.02)
    assert m["debt"]["rows"][0]["riba"] is True and m["debt"]["riba_owed"] == m["debt"]["total"]
    clock.set(2027, 2, 10)
    m = figures(admin)
    assert kept(m)["missed"] > 1000
    assert any("Car" in a["title"] for a in m["attention"])


def test_next_month_shortfall_is_kept(admin):
    admin.bank(9000)
    admin.post("/api/next-month", {"category": "Housing & Rent", "description": "Rent", "amount": 5000})
    admin.post("/api/next-month/expected", {"amount": 4000})
    assert kept(figures(admin))["next_month"] == pytest.approx(5000 - 4000 * 0.85)


def test_short_is_kind_and_has_a_next_step(admin):
    admin.bank(100)
    admin.budget(500, "Rent", category="Housing & Rent", billing_day=2)
    admin.budget(200, "Cinema", category="Eating Out & Fun")
    m = figures(admin)
    assert m["enjoy"]["state"] == "short" and "Cinema" in m["enjoy"]["step"]["text"]
    assert m["enjoy"]["changes_on"] == "2027-01-01"
    assert [i["name"] for i in m["bills"]["items"]] == ["Rent", "Cinema"]
    assert m["bills"]["items"][0]["overdue"] and not m["bills"]["items"][0]["covered"]
    assert [a["title"][:12] for a in m["attention"]] == ["1 payment is"]
    admin.get("/api/alerts/unread")
    assert figures(admin)["told"] == ["Rent was due on 2 Dec"], "the alert strip needn't repeat it"


def test_bill_order_dates_then_needs(admin):
    admin.bank(9000)
    admin.budget(50, "Cinema", category="Eating Out & Fun")
    admin.budget(900, "Food", category="Groceries")
    admin.budget(300, "Net", category="Utility Bills", billing_day=28)
    done = admin.budget(10, "Done", category="Groceries")
    admin.post(f"/api/budget/{done}/check")
    m = figures(admin)["bills"]
    assert [i["name"] for i in m["items"]] == ["Net", "Food", "Cinema"] and (m["done"], m["count"]) == (1, 4)


def test_card_loan_is_listed_once(admin):
    admin.bank(9000)
    card = admin.setup_card()
    admin.charge(3000)
    assert [r["owed"] for r in figures(admin)["debt"]["rows"]] == [3000]
    admin.post("/api/loans", {"name": "Card debt", "kind": "card", "principal": 3000, "annual_rate": 40, "payment": 500,
                              "card_id": card})
    assert [r["name"] for r in figures(admin)["debt"]["rows"]] == ["Card debt"]


@pytest.mark.parametrize("seed", range(25))
def test_invariants_with_random_data(admin, clock, seed):
    r = random.Random(seed)
    clock.set(2026, 12, r.randint(1, 28))
    admin.post("/api/life/settings", {"pay_day": r.randint(1, 31)})
    admin.bank(r.choice([0, 50, 900.37, 25000.5]))
    admin.setup_card(cutoff_day=r.randint(1, 28))
    for _ in range(r.randint(0, 4)):
        admin.budget(round(r.uniform(1, 3000), 2), "Item", billing_day=r.randint(0, 28),
                     category=r.choice(["Groceries", "Eating Out & Fun", "Savings"]))
    if r.random() < .6:
        admin.charge(round(r.uniform(1, 4000), 2), kind=r.choice(["Debit", "Debit", "Credit"]), date="2026-12-01")
    if r.random() < .6:
        admin.post("/api/debt-transaction", {"name": "Sam", "type": r.choice(["Gave", "Got"]), "amount": r.randint(1, 2000), "description": "Invented"})
    if r.random() < .6:
        admin.post("/api/goals", {"name": "T", "type": r.choice(["treat", "goal"]), "target": r.randint(0, 9000),
                                  "planned_date": r.choice(["", "2026-11-01", "2026-12-29", "2027-08-01"])})
    if r.random() < .6:
        admin.post("/api/installments", {"product": "P", "total_amount": 3000, "months": 6, "plan_type": "triple_zero",
                                         "start_date": "2026-09-05", "is_cc": r.random() < .5})
    if r.random() < .5:
        admin.post("/api/spending", {"amount": r.randint(1, 900), "category": "Eating Out & Fun", "merchant": "x", "source": "cash",
                                     "day": clock.today})
    if r.random() < .5:
        admin.post("/api/alerts/limits", {"kind": "wants_spend", "period": r.choice(["week", "month"]),
                                          "amount": r.randint(1, 3000)})
    figures(admin)


def test_a_failure_leaves_the_dashboard_open(admin, monkeypatch):
    from features import moods
    monkeypatch.setattr(moods, "STRICT", False)
    monkeypatch.setattr(moods, "_figures", lambda f: 1 / 0)
    assert admin.get("/api/dashboard")["moods"] is None


def test_what_to_pay_next_has_its_icon(admin):
    admin.bank(1000)
    admin.budget(100, "Netflix", category="Subscriptions", due_day=20)
    bill = next(i for i in admin.get("/api/dashboard")["moods"]["bills"]["items"] if i["name"] == "Netflix")
    assert bill["category"] == "Subscriptions" and "icon" in bill
