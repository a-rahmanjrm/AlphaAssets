"""Next month's plan around debts: all at once or in installments, and what one usually spends. Invented figures."""
import pytest

DEBTS = "/api/next-month/debts"


@pytest.fixture
def api(fresh, clock):
    clock.set(2026, 12, 10)
    fresh.post("/api/life/settings", {"paycheck_donation_percent": 0})
    fresh.bank(10000)
    return fresh


def owe(api, uid, amount, name="Omar Sample", day="2026-11-05", **more):
    if not api.db.get_person(uid):
        api.db.add_person(uid, name)
    api.db.add_debt_transaction(uid, "Got", amount, day, **more)


def plan(api):
    return api.get("/api/next-month")


def spend(api, amount, category, day):
    api.post("/api/spending", {"amount": amount, "category": category, "source": "cash", "merchant": "Sample", "day": day})


def habits(api):
    """Three closed months: food about 3,000, going out about 2,000, and one big purchase."""
    for month, food, out in (("09", 2900, 1900), ("10", 3000, 2000), ("11", 3200, 2600)):
        spend(api, food, "Groceries", f"2026-{month}-03")
        spend(api, out, "Eating Out & Fun", f"2026-{month}-04")
    spend(api, 15000, "Clothing", "2026-10-09")


def test_all_at_once_is_how_it_always_was(api):
    owe(api, "OMS", 12000)
    p = plan(api)
    assert p["debts"]["mode"] == "all" and p["disc"] == -2000 == -p["expenses_needed"] and p["needed"] == 2000
    assert (p["debts"]["pay"], p["debts"]["later"], p["debts"]["cost"]) == (12000, 0, 0)
    assert p["debts"]["parts"] == {"pay": 2000, "needed": 0, "new_disc": 8000}


def test_installments_ask_for_their_part_only(api):
    owe(api, "OMS", 12000)
    free = api.disc
    api.put(DEBTS, {"mode": "parts"})
    api.post("/api/next-month/expected", {"amount": 5000})
    p = plan(api)
    row = p["debts"]["rows"][0]
    assert (row["own"], row["part"], row["later"], row["ahead"]) == (False, 2000, 10000, {"months": 6, "cost": 0})
    assert p["expenses_needed"] == -8000 and p["new_disc"] == 13000 and p["debts"]["all"]["new_disc"] == 3000
    assert api.disc == free == p["disc"]          # the plan moves nothing


def test_fees_and_interest_are_in_the_plan(api):
    owe(api, "OMS", 12000)
    api.put(DEBTS, {"mode": "parts", "uid": "OMS", "months": 4, "fee": 20, "rate": 1.5})
    p = plan(api)
    row = p["debts"]["rows"][0]
    assert (row["part"], row["cost"], row["pay"]) == (3000, 200, 3200)
    assert row["ahead"] == {"months": 4, "cost": 4 * 20 + 180 + 135 + 90 + 45}
    assert p["expenses_needed"] == -10000 + 3200 and p["debts"]["cost"] == 200
    api.put(DEBTS, {"mode": "all"})
    assert plan(api)["debts"]["cost"] == 0


def test_an_amount_a_month_or_months_for_all(api):
    owe(api, "OMS", 1000)
    owe(api, "LAS", 500, "Laila Sample")
    api.put(DEBTS, {"uid": "OMS", "monthly": 300, "fee": 5})
    rows = plan(api)["debts"]["rows"]
    assert [(r["uid"], r["part"], r["ahead"]["months"]) for r in rows] == [("OMS", 300, 4), ("LAS", 83.34, 6)]
    api.put(DEBTS, {"months": 3})
    assert [(r["part"], r["fee"]) for r in plan(api)["debts"]["rows"]] == [(333.34, 5), (166.67, 0)]
    api.put(DEBTS, {"uid": "LAS", "monthly": 9000})       # never more than is owed
    assert plan(api)["debts"]["rows"][1]["part"] == 500


def test_the_running_month_pays_its_own_part(api, clock):
    owe(api, "OMS", 12000)
    api.put(DEBTS, {"mode": "parts", "uid": "OMS", "months": 6})
    started = plan(api)["period"]
    clock.set(2027, 1, 10)
    if api.db.get_budget_period() < started:
        api.post("/api/budget/start-cycle")
    p = plan(api)
    row = p["debts"]["rows"][0]
    assert p["period"] > started and (row["this_month"], row["part"], row["later"]) == (2000, 2000, 8000)
    api.db.add_debt_transaction("OMS", "Gave", 1500, "2027-01-08")
    row = plan(api)["debts"]["rows"][0]
    assert (row["owed"], row["this_month"], row["part"], row["later"]) == (10500, 500, 2000, 8000)
    api.db.add_debt_transaction("OMS", "Gave", 9500, "2027-01-09")
    row = plan(api)["debts"]["rows"][0]
    assert (row["this_month"], row["part"], row["later"], row["ahead"]["months"]) == (0, 1000, 0, 1)


def test_who_owes_me_and_who_is_even_stay_out(api):
    api.db.add_person("SAS", "Sara Sample")
    api.db.add_debt_transaction("SAS", "Gave", 700, "2026-11-01")
    owe(api, "OMS", 300)
    api.db.add_debt_transaction("OMS", "Gave", 300, "2026-11-20")
    assert plan(api)["debts"]["rows"] == []
    api.put(DEBTS, {"uid": "SAS", "months": 3}, 400)


def test_a_day_that_comes_first_is_said(api):
    owe(api, "OMS", 6000, due_date="2027-01-12")
    row = plan(api)["debts"]["rows"][0]
    assert row["due"] == {"amount": 6000, "day": "2027-01-12"} and row["part"] == 1000


@pytest.mark.parametrize("body", [
    {}, {"mode": "some"}, {"mode": None}, {"uid": "OMS"}, {"uid": "XXX", "months": 2}, {"uid": ["OMS"], "months": 2},
    {"uid": "OMS", "months": 0}, {"uid": "OMS", "months": 121}, {"uid": "OMS", "months": 2.5}, {"uid": "OMS", "months": True},
    {"uid": "OMS", "monthly": 0}, {"uid": "OMS", "monthly": "x"}, {"uid": "OMS", "monthly": 1}, {"monthly": 5},
    {"uid": "OMS", "months": 2, "fee": -1}, {"uid": "OMS", "months": 2, "rate": 101}, {"uid": "OMS", "months": 2, "rate": "NaN"}])
def test_wrong_answers(api, body):
    owe(api, "OMS", 1000)
    before = plan(api)
    api.put(DEBTS, {"mode": "parts", **body} if "uid" in body else body, 400)
    assert plan(api) == before


def test_a_usual_month(api):
    assert plan(api)["forecast"]["months"] == 0
    habits(api)
    api.post("/api/next-month", {"category": "Groceries", "amount": 2500, "description": "Food"})
    f = plan(api)["forecast"]
    assert f["months"] == 3 and f["left"] is None                        # no paycheck to compare with yet
    assert [(r["category"], r["usual"], r["extra"]) for r in f["rows"]] == [("Groceries", 3000, 500), ("Eating Out & Fun", 2000, 2000)]
    assert (f["usual"], f["extra"]) == (5000, 2500)                     # the one big purchase is no habit


def test_where_to_spend_less(api):
    habits(api)
    disc = api.disc
    owe(api, "OMS", 12000)
    api.put(DEBTS, {"mode": "parts", "uid": "OMS", "months": 2})
    api.post("/api/next-month", {"category": "Groceries", "amount": disc - 1000, "description": "Food"})
    api.post("/api/next-month/expected", {"amount": 6600})
    p = plan(api)
    f = p["forecast"]
    out = next(r for r in f["rows"] if r["category"] == "Eating Out & Fun")
    assert p["new_disc"] == 1600 and f["short"] == 400 and f["left"] == -400
    assert (out["aim"], f["saved"], f["still_short"]) == (1600, 400, 0) and f["fit_months"] == 3
    assert next(r for r in f["rows"] if r["category"] == "Groceries")["aim"] is None      # a need isn't cut
    api.post("/api/next-month/expected", {"amount": 1000})
    f = plan(api)["forecast"]
    out = next(r for r in f["rows"] if r["category"] == "Eating Out & Fun")
    assert (out["aim"], f["saved"], f["still_short"], f["fit_months"]) == (1000, 1000, 5000, None)       # no number of months is enough


def test_loans_and_installments_are_no_habit(api):
    habits(api)
    from features import spending
    for month in ("09", "10", "11"):
        spending.record(api.db, day=f"2026-{month}-02", amount=900, category="Car", source="loan", ref_kind="loan", ref_id=month)
    assert {r["category"] for r in plan(api)["forecast"]["rows"]} == {"Groceries", "Eating Out & Fun"}
