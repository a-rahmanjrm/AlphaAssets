"""Goals: earmarks inside the savings balance, plans, and buying. Figures are invented."""
from datetime import date

import pytest

from test_spending import _ledger_clock, a, month, paste, INSTAPAY  # noqa: F401  (fixtures)


def add(api, name="Trip", **body):
    return api.post("/api/goals", {"name": name, **body})["id"]


def goal(api, goal_id):
    return next(g for g in api.get("/api/goals")["goals"] if g["id"] == goal_id)


def test_old_bucket_list_is_kept_and_migration_repeats(a):
    a.post("/api/bucketlist", {"item_name": "Old dream <b>", "cost": 900})
    a.db.add_bucketlist_item("Old done", 50, True)
    from features import goals
    goals.migrate(a.db._get_connection())
    got = {g["name"]: g for g in a.get("/api/goals")["goals"]}
    assert got["Old dream <b>"]["target"] == 900 and got["Old dream <b>"]["type"] == "goal"
    assert got["Old done"]["done"] and got["Old done"]["bought"] is None
    assert a.http.get("/bucket-list").status_code == 200
    assert b"Old done" in a.http.get("/api/export/bucketlist").data


def test_earmarks_stay_inside_savings_and_never_move_disc(a):
    a.post("/api/savings", {"amount": 1000})
    disc = a.disc
    one, two = add(a, "One", target=800), add(a, "Two", target=800)
    a.post(f"/api/goals/{one}/set-aside", {"amount": 700})
    r = a.raw("POST", f"/api/goals/{two}/set-aside", {"amount": 301})
    assert r.status_code == 422 and "300.00" in r.get_json()["error"]
    a.post(f"/api/goals/{two}/set-aside", {"amount": 300})
    v = a.get("/api/goals")
    assert (v["savings"], v["set_aside"], v["free"]) == (1000, 1000, 0) and a.disc == disc
    a.post("/api/savings", {"amount": 500})
    assert a.get("/api/goals")["free"] == -500
    a.post(f"/api/goals/{one}/set-aside", {"amount": 600})      # lowering is fine even now
    assert a.raw("POST", f"/api/goals/{one}/set-aside", {"amount": 650}).status_code == 422


def test_plan_states():
    from features.goals import plan
    g = dict(cost=1200, saved_amount=0, planned_date="2027-06-10", plan_from="2026-12-10", plan_from_saved=0)
    now = plan(g, date(2026, 12, 10))
    assert now["state"] == "on_track" and now["months_left"] == 6 and now["monthly"] == 200
    assert plan(g, date(2027, 3, 10))["state"] == "behind"
    assert plan({**g, "saved_amount": 600}, date(2027, 3, 10))["state"] == "on_track"
    assert plan({**g, "saved_amount": 1200}, date(2027, 3, 10))["state"] == "ready"
    assert plan(g, date(2027, 7, 1))["state"] == "behind"
    assert plan({**g, "planned_date": ""})["state"] == "open"
    assert plan({**g, "cost": 0})["state"] == "open"


def test_next_treat(a):
    from features.goals import next_treat
    assert next_treat(a.db) is None
    add(a, "Undated", type="treat", target=50)
    assert next_treat(a.db) == {"name": "Undated", "planned_date": "", "cost": 50, "saved": 0}
    add(a, "Past", type="treat", target=60, planned_date="2026-11-01")
    add(a, "Later", type="treat", target=70, planned_date="2027-03-01")
    soon = add(a, "Soon", type="treat", target=80, planned_date="2027-01-01")
    add(a, "Not a treat", type="goal", target=80, planned_date="2026-12-20")
    a.post("/api/savings", {"amount": 100})
    a.post(f"/api/goals/{soon}/set-aside", {"amount": 30})
    assert next_treat(a.db) == {"name": "Soon", "planned_date": "2027-01-01", "cost": 80, "saved": 30}


def test_buy_from_savings_and_undo(a):
    a.post("/api/savings", {"amount": 1000})
    trip = add(a, "Trip", type="treat", target=500)
    a.post(f"/api/goals/{trip}/set-aside", {"amount": 500})
    disc = a.disc
    a.post(f"/api/goals/{trip}/buy", {"amount": 450, "paid_from": "savings", "category": "Eating Out & Fun"})
    v = a.get("/api/goals")
    assert v["savings"] == 550 and v["set_aside"] == 0 and goal(a, trip)["bought"]["amount"] == 450
    assert month(a)["by_category"] == {"Eating Out & Fun": 450} and a.disc == disc
    assert a.raw("POST", f"/api/goals/{trip}/buy", {"amount": 1, "paid_from": "cash"}).status_code == 422
    a.post(f"/api/goals/{trip}/unbuy")
    assert a.get("/api/goals")["savings"] == 1000 and goal(a, trip)["saved"] == 500 and month(a)["total"] == 0


def test_buy_cannot_eat_other_goals_money(a):
    a.post("/api/savings", {"amount": 1000})
    one, two = add(a, "One"), add(a, "Two")
    a.post(f"/api/goals/{one}/set-aside", {"amount": 800})
    assert a.raw("POST", f"/api/goals/{two}/buy", {"amount": 300, "paid_from": "savings"}).status_code == 422
    assert a.get("/api/goals")["savings"] == 1000 and month(a)["total"] == 0


def test_buy_from_bank_moves_and_restores_disc(a):
    bank = a.get("/api/accounts")["banks"][0]["id"]
    disc, g = a.disc, add(a, "Shoes", type="needed", target=400)
    a.post(f"/api/goals/{g}/buy", {"amount": 400, "paid_from": "bank", "account_id": bank, "take_off": True})
    assert a.disc == disc - 400 and month(a)["total"] == 400
    a.post(f"/api/goals/{g}/unbuy")
    assert a.disc == disc and month(a)["total"] == 0


@pytest.mark.parametrize("charge_first", [True, False])
def test_buy_by_card_counts_once(a, charge_first):
    a.charge(5, date="2026-12-01")
    g = add(a, "Headphones", type="treat", target=900)
    buy = lambda: a.post(f"/api/goals/{g}/buy", {"amount": 900, "paid_from": "card"})   # noqa: E731
    pay = lambda: a.charge(900, description="B.TECH")   # noqa: E731
    for step in (pay, buy) if charge_first else (buy, pay):
        step()
    assert month(a)["total"] == 905


def test_emergency_suggestion_needs_two_full_months(a):
    from features import spending
    assert a.get("/api/goals")["emergency"] == {"enough": False, "months": 0, "reason": "months"}
    def spend(day, amount, category, ref):
        spending.record(a.db, day=day, amount=amount, category=category, source="manual", ref_kind="t", ref_id=ref)
    spend("2026-12-02", 9999, "Household", 1)
    spend("2026-11-02", 3000, "Household", 2)
    assert not a.get("/api/goals")["emergency"]["enough"]
    spend("2026-10-02", 1000, "Household", 3)
    spend("2026-10-03", 700, "Subscriptions", 4)
    spend("2026-10-04", 100, "", 5)
    e = a.get("/api/goals")["emergency"]
    assert e == {"enough": True, "months": 2, "monthly_needs": 2000, "monthly_unsorted": 50, "amount": 6000}


@pytest.mark.parametrize("bad", [{"name": ""}, {"name": "x" * 81}, {"target": -1}, {"target": "NaN"}, {"type": "loan"},
                                 {"priority": 9}, {"planned_date": "soon"}, {"note": "n" * 501}])
def test_rejects(a, bad):
    assert a.raw("POST", "/api/goals", {"name": "Ok", **bad}).status_code == 422
