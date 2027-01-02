"""Next month's plan around the credit cards: in full, the minimum, or in installments. Invented figures."""
import pytest

CARDS = "/api/next-month/cards"
TERMS = {"monthly_interest": {"value": 4, "unit": "percent/month"}, "minimum_payment": {"value": 5}, "minimum_payment_floor": {"value": 100},
         "late_payment_fee": {"value": 120, "unit": "EGP"}, "grace_days": {"value": 55}}


@pytest.fixture
def api(fresh, clock):
    clock.set(2026, 12, 10)
    fresh.post("/api/life/settings", {"paycheck_donation_percent": 0})
    fresh.bank(30000)
    fresh.post("/api/next-month/expected", {"amount": 5000})
    return fresh


def card(api, terms=None, bought=10000, **more):
    i = api.post("/api/accounts", {"kind": "card", "name": "Sample Card", "balance": 50000, "credit_limit": 50000, "cutoff_day": 20,
                                   "product_type": "credit_card", "bank_code": "other", "terms": terms or {}, **more})["id"]
    if bought:
        api.charge(bought, card_id=i, date="2026-12-05")
    return i


def plan(api):
    return api.get("/api/next-month")


def row(api):
    return plan(api)["cards"]["rows"][0]


def test_in_full_is_how_it_always_was(api):
    card(api, TERMS)
    p = plan(api)
    r = p["cards"]["rows"][0]
    assert (r["way"], r["owed"], r["pay"], r["later"], r["cost"]) == ("full", 10000, 10000, 0, 0)
    assert p["disc"] == 20000 and p["expenses_needed"] == -20000 and p["new_disc"] == 25000
    assert r["late_fee"] == 120 and r["due"] == {"day": "2027-01-14", "amount": 10000, "late": False}


def test_only_the_minimum(api):
    i = card(api, TERMS)
    free = api.disc
    api.put(CARDS, {"id": i, "way": "minimum"})
    p = plan(api)
    r = p["cards"]["rows"][0]
    assert (r["way"], r["pay"], r["later"], r["cost"]) == ("minimum", 500, 9500, 0)
    assert r["minimum"]["interest"] == 380 and r["minimum"]["total"] > 380 and r["minimum"]["months"] > 12 and not r["minimum"]["own"]
    assert p["expenses_needed"] == -29500 and p["new_disc"] == 34500 and p["cards"]["later"] == 9500
    assert p["debts"]["all"]["new_disc"] == 34500
    assert api.disc == free == p["disc"]                  # the plan moves nothing
    api.put(CARDS, {"id": i, "way": "minimum", "minimum": 800, "rate": 3})
    r = row(api)
    assert (r["pay"], r["minimum"]["own"], r["minimum"]["rate"], r["minimum"]["interest"]) == (800, True, 3, 276)
    api.put(CARDS, {"id": i, "way": "full"})
    assert (row(api)["pay"], row(api)["minimum"]["amount"]) == (10000, 500)


def test_a_figure_nobody_knows_is_asked_for(api):
    i = card(api)
    assert row(api)["minimum"]["amount"] is None and row(api)["late_fee"] is None and row(api)["due"] is None
    assert "minimum" in api.put(CARDS, {"id": i, "way": "minimum"}, 400)["error"]
    assert "interest" in api.put(CARDS, {"id": i, "way": "minimum", "minimum": 600}, 400)["error"]
    assert "interest" in api.put(CARDS, {"id": i, "way": "parts", "months": 6}, 400)["error"]
    api.put(CARDS, {"id": i, "way": "minimum", "minimum": 600, "rate": 0})
    assert (row(api)["pay"], row(api)["minimum"]["interest"]) == (600, 0)


def test_in_installments_with_interest_and_fee(api):
    i = card(api, TERMS, 12000)
    api.put(CARDS, {"id": i, "way": "parts", "months": 12, "rate": 1.5, "fee": 100})
    p = plan(api)
    r = p["cards"]["rows"][0]
    assert r["parts"] == {"months": 12, "rate": 1.5, "fee": 100, "monthly": 1180, "total": 12 * 180 + 100}
    assert (r["pay"], r["later"], r["cost"]) == (1280, 11000, 280)
    assert p["expenses_needed"] == -18000 + 1280 - 12000 and p["cards"]["cost"] == 280


def test_months_already_on_the_card_are_not_split_or_counted_twice(api):
    i = card(api, TERMS, 9000)                      # the bank posts a plan's whole price at once and holds it
    api.post("/api/installments", {"product": "Sample Phone", "total_amount": 6000, "months": 6, "plan_type": "triple_zero", "start_date": "2026-12-06",
                                   "is_cc": True, "card_id": i})
    before = plan(api)
    r = before["cards"]["rows"][0]
    assert r["owed"] - r["purchases"] in (0, 1000) and r["purchases"] == 3000
    api.put(CARDS, {"id": i, "way": "parts", "months": 3, "rate": 0})
    p = plan(api)
    r = p["cards"]["rows"][0]
    assert r["later"] == 2000 and r["pay"] == before["cards"]["rows"][0]["owed"] - 2000
    assert p["installments_total"] == before["installments_total"] and p["expenses_needed"] == before["expenses_needed"] - 2000


def test_the_next_month_starts_with_paying_in_full(api, clock):
    i = card(api, TERMS)
    api.put(CARDS, {"id": i, "way": "parts", "months": 10, "rate": 2, "fee": 50})
    first = plan(api)["period"]
    clock.set(2027, 1, 10)
    if api.db.get_budget_period() < first:
        api.post("/api/budget/start-cycle")
    p = plan(api)
    r = p["cards"]["rows"][0]
    assert p["period"] > first and r["way"] == "full" and r["later"] == 0
    assert (r["parts"]["months"], r["parts"]["rate"], r["parts"]["fee"]) == (10, 2, 50)       # offered again


def test_a_payment_that_is_late_is_said(api, clock):
    card(api, TERMS)
    clock.set(2027, 1, 16)
    assert row(api)["due"] == {"day": "2027-01-14", "amount": 10000, "late": True}


def test_an_islamic_card_takes_no_interest(api):
    i = card(api, {k: v for k, v in TERMS.items() if k != "monthly_interest"}, product_type="islamic_card")
    api.put(CARDS, {"id": i, "way": "minimum"})
    r = row(api)
    assert r["islamic"] and (r["pay"], r["minimum"]["rate"], r["minimum"]["interest"]) == (500, 0, 0)


def test_a_card_with_nothing_due_is_left_out(api):
    i = card(api, TERMS, 0)
    assert plan(api)["cards"] == {"rows": [], "owed": 0, "pay": 0, "later": 0, "cost": 0}
    api.put(CARDS, {"id": i, "way": "full"}, 400)


@pytest.mark.parametrize("body", [
    {}, {"way": None}, {"way": "some"}, {"id": True, "way": "full"}, {"id": "x", "way": "full"}, {"id": 999, "way": "full"},
    {"way": "minimum", "minimum": 0}, {"way": "minimum", "minimum": 10001}, {"way": "minimum", "minimum": True}, {"way": "minimum", "rate": 101},
    {"way": "minimum", "rate": "NaN"}, {"way": "parts"}, {"way": "parts", "months": 1, "rate": 1}, {"way": "parts", "months": 61, "rate": 1},
    {"way": "parts", "months": 2.5, "rate": 1}, {"way": "parts", "months": 6, "rate": -1}, {"way": "parts", "months": 6, "rate": 1, "fee": -1}])
def test_wrong_answers(api, body):
    i = card(api, TERMS)
    before = plan(api)
    api.put(CARDS, {"id": i, **body}, 400)
    assert plan(api) == before
