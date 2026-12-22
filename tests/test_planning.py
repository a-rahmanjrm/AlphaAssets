"""Next month, bucket list, savings, assets, marriage planner."""
import time

import pytest

from conftest import assert_disc_adds_up


def test_next_month_items(fresh):
    fresh.budget(900, "Food")
    assert fresh.post("/api/next-month/copy-budget")["count"] == 1
    fresh.post("/api/next-month", {"category": "Wants", "description": "Trip", "amount": 100})
    items = fresh.get("/api/next-month")["items"]
    trip = next(i for i in items if i["description"] == "Trip")
    fresh.put(f"/api/next-month/{trip['id']}", {"category": "Wants", "description": "Trip", "amount": 250})
    assert fresh.get("/api/next-month")["items_total"] == 1150
    fresh.post(f"/api/next-month/{trip['id']}/toggle")
    assert fresh.get("/api/next-month")["items_total"] == 900
    fresh.delete(f"/api/next-month/{trip['id']}")
    assert len(fresh.get("/api/next-month")["items"]) == 1
    fresh.post("/api/next-month", {"category": "", "amount": 1}, status=400)
    fresh.post("/api/next-month", {"category": "x", "amount": -1}, status=400)


def test_next_month_needed_paycheck(fresh):
    fresh.bank(1000)
    fresh.post("/api/next-month", {"category": "Needs", "amount": 9500})
    p = fresh.get("/api/next-month")
    assert p["expenses_needed"] == 8500 and p["needed"] == 10000        # 15% donation off the top
    assert p["split"]["expenses"] == 8500
    fresh.post("/api/next-month/expected", {"amount": 12000})
    p = fresh.get("/api/next-month")
    assert p["expected"] == 12000 and p["new_disc"] == 1700


def test_next_month_lists_installments_once(fresh):
    fresh.post("/api/installments", {"product": "Sofa", "total_amount": 3000, "months": 3,
                                     "plan_type": "triple_zero", "start_date": "2026-12-01"})
    fresh.post("/api/next-month", {"category": "Installments", "description": "Sofa", "amount": 1000})
    p = fresh.get("/api/next-month")
    assert p["installments_total"] == 1000 and p["items_total"] == 0


def test_bucket_list(fresh):
    fresh.post("/api/bucketlist", {"item_name": "Trip", "cost": 500})
    i = fresh.get("/api/bucketlist")[0]["id"]
    fresh.post(f"/api/bucketlist/{i}/toggle")
    o = fresh.get("/api/dashboard")["overview"]["bucket"]
    assert (o["done"], o["spent"], o["left_cost"]) == (1, 500, 0)
    fresh.post(f"/api/bucketlist/{i}/toggle")
    assert fresh.get("/api/bucketlist")[0]["is_acquired"] == 0
    fresh.delete(f"/api/bucketlist/{i}")
    assert fresh.get("/api/bucketlist") == []


def test_savings_and_assets(fresh, clock):
    fresh.post("/api/savings", {"amount": 100})
    fresh.post("/api/savings", {"amount": 150})             # same day: one snapshot
    clock.set(2026, 12, 11)
    fresh.post("/api/savings", {"amount": 400})
    log = fresh.get("/api/log/savings")
    assert [(r["amount"], r["delta"]) for r in log["rows"]] == [(150, 0), (400, 250)]
    fresh.post("/api/assets", {"asset_name": "Gold", "quantity": 2, "unit": "g", "value": 9000})
    s = fresh.get("/api/savings")
    assert s["savings_balance"] == 400 and s["total_assets"] == 9000
    assert fresh.get("/api/dashboard")["assets"] == 9400 and fresh.disc == 0
    fresh.delete(f"/api/assets/{s['assets'][0]['id']}")
    assert fresh.get("/api/savings")["total_assets"] == 0


def test_marriage_plan(fresh):
    a = fresh
    a.post("/api/marriage/settings", {"target": "2027-02", "budget": 50000, "fund_balance": 1000, "monthly_saving": 500})
    a.post("/api/marriage/purchases", {"category": "Kitchen", "name": "Sample oven", "estimate": 3000,
                                       "planned_month": "2027-01"})
    a.post("/api/marriage/contributions", {"name": "Gift", "amount": 800, "expected_month": "2027-02"})
    a.put("/api/marriage/savings/2027-01", {"amount": 700})
    p = a.get("/api/marriage")
    assert [m["closing"] for m in p["months"]] == [1500, -800, 500]
    assert p["summary"]["shortfall_months"] == ["2027-01"]
    oven = next(x["id"] for x in p["purchases"] if x["name"] == "Sample oven")
    a.post(f"/api/marriage/purchases/{oven}/purchase", {"actual": 2500})
    gift = p["contributions"][0]["id"]
    a.post(f"/api/marriage/contributions/{gift}/toggle")
    s = a.get("/api/marriage")["summary"]
    assert (s["spent"], s["received_total"], s["current_fund"]) == (2500, 800, -700)
    a.post(f"/api/marriage/purchases/{oven}/unpurchase")
    a.put(f"/api/marriage/purchases/{oven}", {"estimate": 10})
    a.put(f"/api/marriage/contributions/{gift}", {"amount": 5})
    a.put("/api/marriage/savings/2027-01", {"amount": None})
    a.delete(f"/api/marriage/purchases/{oven}")
    a.delete(f"/api/marriage/contributions/{gift}")
    p = a.get("/api/marriage")
    assert p["contributions"] == [] and p["months"][1]["saved"] == 500 and a.disc == 0


@pytest.mark.parametrize("method,path,body", [
    ("POST", "/api/marriage/settings", {"target": "2027-13"}),
    ("POST", "/api/marriage/settings", {"budget": -1}),
    ("POST", "/api/marriage/settings", {"budget": float("nan")}),
    ("POST", "/api/marriage/purchases", {"category": "x"}),
    ("POST", "/api/marriage/contributions", {"name": "x", "amount": 5}),
    ("PUT", "/api/marriage/savings/nope", {"amount": 5}),
    ("PUT", "/api/marriage/purchases/1", {}),
])
def test_marriage_validation(fresh, method, path, body):
    assert fresh.raw(method, path, body).status_code == 400


def test_far_target_month(fresh):
    fresh.raw("POST", "/api/marriage/settings", {"target": "9999-12"})
    assert len(fresh.db.get_marriage_plan()["months"]) <= 1200


def test_dashboard_is_quick(populated):
    start = time.perf_counter()
    populated.get("/api/dashboard")
    assert time.perf_counter() - start < 2
    assert_disc_adds_up(populated)
