"""Reports and success data, checked against figures worked out here from the same raw lists.
All people, shops and amounts are invented."""
import calendar
import csv
import io
import random
import uuid
from datetime import date, timedelta

import pytest

from conftest import strict_json

NEED = {"Groceries": "need", "Utility Bills": "need", "Eating Out & Fun": "want", "Subscriptions": "want",
        "Uncategorised": "unsorted"}
MONTHS = ["2026-06", "2026-07", "2026-08", "2026-09", "2026-10", "2026-11", "2026-12"]


def sql(api, text, params=()):
    return api.db._execute(text, params)


def spend(api, day, amount, category="Groceries", merchant="Sample Market", direction="out", sub=0, source="card"):
    ref = uuid.uuid4().hex
    sql(api, "INSERT INTO spending (day, amount, direction, category, merchant, merchant_key, source, ref_kind, ref_id,"
             " is_subscription, need) VALUES (?, ?, ?, ?, ?, ?, ?, 'test', ?, ?, ?)",
        (day, amount, direction, category, merchant, merchant.lower(), source, ref, sub, NEED.get(category, "want")))


def paycheck(api, day, amount, cycle="", status="applied"):
    sql(api, "INSERT INTO paycheck_runs (created_at, paycheck_amount, status, cycle_period) VALUES (?, ?, ?, ?)",
        (f"{day} 10:00:00", amount, status, cycle))


def savings(api, day, amount):
    sql(api, "INSERT INTO balances (record_date, balance_type, amount) VALUES (?, 'Savings_Account', ?)", (day, amount))


def facts(api, kind="month"):
    from features import insights
    return {f["period"]: f for f in insights.refresh(api.db)[kind]}


@pytest.fixture
def busy(admin):
    """Seven months of random spending; returns (api, the raw rows)."""
    rng, rows = random.Random(7), []
    for month in MONTHS:
        last = 10 if month == "2026-12" else calendar.monthrange(int(month[:4]), int(month[5:]))[1]
        for _ in range(40):
            row = (f"{month}-{rng.randint(1, last):02d}", round(rng.uniform(5, 900), 2), rng.choice(list(NEED)),
                   rng.choice(["Shop A", "Shop B", "محل ج", "=HACK()"]), "refund" if rng.random() < .1 else "out")
            rows.append(row)
        rows.append((f"{month}-02", 10.0, "Groceries", "Shop A", "out"))   # recorded from the first week
    for day, amount, category, shop, direction in rows:
        spend(admin, day, amount, category, shop, direction)
    for n, month in enumerate(MONTHS):
        before = (date.fromisoformat(f"{month}-01") - timedelta(days=3)).isoformat()
        paycheck(admin, before, 20000 + n * 100, month)
        savings(admin, f"{month}-03", 5000 + n * 1500)
        sql(admin, "INSERT INTO donations (donation_date, amount) VALUES (?, ?)", (f"{month}-05", 100 + n))
    return admin, rows


def net(rows, start, end, **match):
    keys = {"category": 2, "shop": 3}
    return round(sum(-r[1] if r[4] == "refund" else r[1] for r in rows
                     if start <= r[0] <= end and all(r[keys[k]] == v for k, v in match.items())), 2)


def close(x):
    return pytest.approx(x, abs=0.011)


# ── figures against an independent calculation ───────────────────────────────

def test_a_closed_month_matches_the_raw_rows(busy):
    api, rows = busy
    r = api.get("/api/reports?kind=month&period=2026-11")
    start, end = "2026-11-01", "2026-11-30"
    past = [(f"{m}-01", f"{m}-31") for m in MONTHS[:5]]
    assert r["spent"]["amount"] == close(net(rows, start, end))
    assert r["spent"]["prev"] == close(net(rows, *past[-1]))
    assert r["spent"]["avg"] == close(sum(net(rows, *p) for p in past) / 5)
    assert r["compared"] == {"prev": "October 2026", "days": None, "average_of": 5}
    for c in r["by_category"]:
        assert c["amount"] == close(net(rows, start, end, category=c["name"]))
        assert c["prev"] == close(net(rows, *past[-1], category=c["name"]))
        assert c["avg"] == close(sum(net(rows, *p, category=c["name"]) for p in past) / 5)
    assert sum(c["amount"] for c in r["by_category"]) == close(r["spent"]["amount"])
    assert sum(c["amount"] for c in r["by_need"]) == close(r["spent"]["amount"])
    assert r["unsorted"]["amount"] == close(net(rows, start, end, category="Uncategorised"))
    for m in r["merchants"]["rows"]:
        assert m["amount"] == close(net(rows, start, end, shop=m["name"]))
    assert r["pace"]["days"][-1] == close(r["spent"]["amount"]) and len(r["pace"]["days"]) == 30
    # The Spending page shows the same total.
    assert api.get("/api/spending?month=2026-11")["total"] == close(r["spent"]["amount"])


def test_an_open_month_is_compared_with_the_same_days(busy):
    api, rows = busy
    r = api.get("/api/reports?kind=month")
    assert r["period"] == "2026-12" and r["open"] and r["compared"]["days"] == 10
    assert r["spent"]["prev"] == close(net(rows, "2026-11-01", "2026-11-10"))
    assert r["spent"]["avg"] == close(sum(net(rows, f"{m}-01", f"{m}-10") for m in MONTHS[:6]) / 6)
    assert len(r["pace"]["days"]) == 10 and r["pace"]["length"] == 31


def test_cycles_run_from_paycheck_to_paycheck(busy):
    api, rows = busy
    r = api.get("/api/reports?kind=cycle&period=2026-10")
    assert (r["start"], r["end"]) == ("2026-09-28", "2026-10-28")
    assert r["spent"]["amount"] == close(net(rows, "2026-09-28", "2026-10-28"))
    assert r["money"]["income"] == 20400
    assert api.get("/api/reports")["kind"] == "cycle"   # two or more are closed
    now = api.get("/api/reports?kind=cycle")
    assert now["open"] and now["start"] == "2026-11-28" and now["end"] == "2026-12-31" and now["end_is_guess"]


def test_money_facts_match_a_hand_calculation(busy):
    api, rows = busy
    f = facts(api)["2026-10"]
    # Pay dates: 28 Oct (for November) is the only paycheck inside October.
    assert f["income"] == 20500 and f["paychecks"] == 1
    assert (f["savings_start"], f["savings_end"], f["saved"]) == (9500, 11000, 1500)
    assert f["savings_rate"] == pytest.approx(1500 / 20500, abs=1e-4)
    assert f["donations"] == 104
    spent = net(rows, "2026-10-01", "2026-10-31")
    assert f["left_over"] == close(20500 - spent - 104 - 1500)
    needs = sum(net(rows, f"{m}-01", f"{m}-31", category=c) for m in ("2026-08", "2026-09", "2026-10")
                for c in ("Groceries", "Utility Bills"))
    assert f["monthly_needs"] == close(needs / (31 + 30 + 31) * 30.44)
    assert f["emergency_months"] == pytest.approx(11000 / f["monthly_needs"], abs=0.006)
    first = facts(api)["2026-06"]
    assert first["saved"] is None and first["savings_rate"] is None   # the first balance isn't money saved


# ── budget, bills, loans ─────────────────────────────────────────────────────

def test_budget_planned_and_paid(admin, clock):
    a = admin
    a.bank(20000)
    rent, food = a.budget(3000, "Rent", "Household"), a.budget(1000, "Food", "Groceries")
    a.budget(500, "Put aside", "Savings")
    a.post(f"/api/budget/{rent}/check")
    b = a.get("/api/reports?kind=month")["budget"]
    assert (b["planned"], b["paid"]) == (4000, 3000)   # savings isn't a bill
    assert {r["name"]: r["paid"] for r in b["rows"]} == {"Rent": 3000, "Food": 0}
    # Next month the plan changes; the closed one keeps the plan it had.
    clock.set(2027, 1, 5)
    a.post("/api/budget/reset")
    a.put(f"/api/budget/{food}", {"amount": 2500, "category": "Groceries", "description": "Food"})
    old = a.get("/api/reports?kind=month&period=2026-12")["budget"]
    assert old["planned"] == 4000
    assert {r["name"]: r["planned"] for r in old["rows"]} == {"Rent": 3000, "Food": 1000}
    assert a.get("/api/reports?kind=month")["budget"]["planned"] == 5500


def test_loans_riba_and_bills(admin, clock):
    a = admin
    clock.set(2026, 9, 1)
    a.bank(50000)
    a.post("/api/loans", {"name": "Car", "kind": "bank", "principal": 12000, "annual_rate": 24, "months": 12,
                          "start_date": "2026-09-01", "due_day": 5})
    sql(a, "UPDATE loans SET created_at = '2026-09-01 09:00:00'")   # SQLite's own clock isn't faked
    loan = a.get("/api/loans")["summary"]["loans"][0]
    rate, owed, paid, riba = 0.02, 12000.0, {}, {}
    for month, day in ((10, 5), (11, 9), (12, 4)):
        clock.set(2026, month, day)
        a.post(f"/api/loans/{loan['id']}/pay", {"day": f"2026-{month}-{day:02d}"})
        interest = round(owed * rate, 2)
        owed = round(owed + interest - loan["payment"], 2)
        paid[f"2026-{month}"], riba[f"2026-{month}"] = owed, interest
    clock.set(2027, 1, 20)   # January's payment is not made
    f = facts(a)
    for month, balance in paid.items():
        assert f[month]["debt_end"] == close(balance) and f[month]["riba_paid"] == close(riba[month])
    assert f["2026-09"]["debt_start"] == 0 and f["2026-09"]["debt_new"] == 12000
    assert f["2026-11"]["debt_start"] == close(paid["2026-10"])
    on_time = {m: (f[m]["bills_on_time"], f[m]["bills_due"]) for m in ("2026-10", "2026-11", "2026-12", "2027-01")}
    assert on_time == {"2026-10": (1, 1), "2026-11": (0, 1), "2026-12": (1, 1), "2027-01": (0, 1)}
    r = a.get("/api/reports?kind=month")
    assert r["coach"]["items"][0]["rule"] == "loan_late"
    assert "down" in a.get("/api/reports?kind=month&period=2026-12")["good"]["text"]


def test_installment_months_count_as_bills_and_an_undo_removes_them(admin, clock):
    a = admin
    clock.set(2026, 10, 1)
    a.post("/api/installments", {"product": "Sofa", "total_amount": 5000, "months": 10, "plan_type": "with_fees",
                                 "fee_amount": 500, "start_date": "2026-10-01", "payment_day": 10})
    sql(a, "UPDATE event_log SET logged_at = '2026-10-01 09:00:00' WHERE entity_type = 'Installment'")
    plan_id = a.db._execute("SELECT id FROM installments", fetch="one")["id"]
    clock.set(2026, 10, 8)
    a.post(f"/api/installments/{plan_id}/pay-month")
    sql(a, "UPDATE event_log SET logged_at = '2026-10-08 09:00:00' WHERE action = 'paid_month'")
    clock.set(2026, 11, 20)
    f = facts(a)
    assert f["2026-10"]["installments_paid"] == 550 and f["2026-10"]["bills_on_time"] == 1
    assert (f["2026-11"]["bills_on_time"], f["2026-11"]["bills_due"]) == (0, 1)
    a.post(f"/api/installments/{plan_id}/unpay-month")
    assert facts(a)["2026-10"]["installments_paid"] == 0


def test_a_late_payment_is_not_the_next_months_early_one(admin, clock):
    a = admin
    item = a.budget(300, "Internet", "Utility Bills", billing_day=5)
    sql(a, "DELETE FROM month_plans")
    clock.set(2026, 12, 20)
    for n, day in enumerate(("2026-09-04", "2026-10-09", "2026-11-03")):
        sql(a, "INSERT INTO budget_history (id, logged_at, item_id, item_description, category, amount, action)"
               " VALUES (?, ?, ?, 'Internet', 'Utility Bills', 300, 'checked')", (900 + n, f"{day} 08:00:00", item))
        sql(a, "INSERT INTO spending (day, amount, category, merchant, source, ref_kind, ref_id, need)"
               " VALUES (?, 300, 'Utility Bills', 'Internet', 'budget', 'budget', ?, 'need')", (day, f"h{900 + n}"))
    f = facts(a)
    assert [f[m]["json_bills"][0]["on_time"] for m in ("2026-09", "2026-10", "2026-11", "2026-12")] == [
        True, False, True, False]


# ── subscriptions and merchants ──────────────────────────────────────────────

def test_subscriptions_per_year(admin):
    a = admin
    for day in ("2026-10-12", "2026-11-12"):
        spend(a, day, 200, "Subscriptions", "Netflix", sub=1)
    spend(a, "2026-12-09", 240, "Subscriptions", "Netflix", sub=1)
    for day in ("2025-11-20", "2026-11-20"):
        spend(a, day, 900, "Subscriptions", "Cloud Yearly", sub=1)
    spend(a, "2026-06-01", 99, "Subscriptions", "Old One", sub=1)   # stopped long ago
    for day in ("2026-11-30", "2026-12-04"):
        spend(a, day, 50, "Subscriptions", "Apps", sub=1)           # two charges in one month
    a.budget(150, "Gym App", "Subscriptions")
    a.budget(240, "Netflix", "Subscriptions")                       # the same one, in the budget
    r = a.get("/api/reports")["subscriptions"]
    assert {x["name"]: x["yearly"] for x in r["rows"]} == {
        "Netflix": 2880, "Gym App": 1800, "Apps": 1200, "Cloud Yearly": 900}
    assert r["yearly"] == 6780


def test_csv_is_safe_and_matches(busy):
    api, rows = busy
    res = api.http.get("/api/export/reports?kind=month&period=2026-11")
    text = res.get_data(as_text=True)
    assert "report-month-2026-11.csv" in res.headers["Content-Disposition"]
    table = list(csv.reader(io.StringIO(text.lstrip("\ufeff"))))
    total = next(r for r in table if r[:2] == ["Spending", "Total"])
    assert float(total[2]) == close(net(rows, "2026-11-01", "2026-11-30"))
    assert any(r[1] == "'=HACK()" for r in table) and not any(r[1].startswith("=") for r in table)
    assert any("محل ج" in r[1] for r in table)


# ── thin, old and odd data ───────────────────────────────────────────────────

def test_an_empty_database_says_nothing_it_cannot_know(admin):
    r = admin.get("/api/reports")
    assert r["kind"] == "month" and not r["has_spending"] and r["score"] is None and r["good"] is None
    assert r["money"]["income"] is None and r["spent"] == {"amount": None, "prev": None, "avg": None}
    assert r["coach"]["items"] == []
    admin.http.get("/api/export/reports").get_data()
    assert admin.get("/api/insights/export")["periods"] == []


def test_a_month_without_income_divides_by_nothing(admin):
    paycheck(admin, "2026-08-01", 9000)
    for month in MONTHS[2:6]:
        spend(admin, f"{month}-02", 100)
        savings(admin, f"{month}-02", 0)
    f = facts(admin)["2026-10"]
    assert f["income"] == 0 and f["savings_rate"] is None and f["left_over"] is None
    parts = {p["key"]: p for p in f["json_score"]["parts"]}
    assert not parts["savings"]["counted"] and parts["savings"]["why"] == "No paycheck recorded"
    assert f["score"] is None   # one part isn't a score
    admin.get("/api/reports?kind=month&period=2026-10")


def test_partial_old_database(admin):
    """Missing tables, text in number columns, unreadable dates."""
    spend(admin, "2026-11-05", 100)
    sql(admin, "INSERT INTO donations (donation_date, amount) VALUES ('5/11/2026', 50)")
    sql(admin, "INSERT INTO balances (record_date, balance_type, amount) VALUES ('', 'Savings_Account', 10)")
    sql(admin, "INSERT INTO balances (record_date, balance_type, amount) VALUES ('2026-10-01', 'Savings_Account', 'x')")
    for table in ("bank_fees", "disc_log", "debt_transactions"):
        sql(admin, f"DROP TABLE {table}")
    from features import insights, reports
    assert reports.build(admin.db)["has_spending"] is False
    assert reports.build(admin.db, "month", "2026-11")["spent"]["amount"] == 100
    assert insights.export(admin.db)["periods"]


def test_a_very_old_first_day_is_capped(admin):
    spend(admin, "1999-01-01", 5)
    spend(admin, "2026-11-02", 5)
    assert len(admin.get("/api/reports?kind=month")["periods"]) == 37


def test_bad_requests(admin):
    for query in ("kind=week", "period=2001-01", "period=%27"):
        assert admin.raw("GET", f"/api/reports?{query}").status_code == 422
    assert admin.raw("POST", "/api/insights/coach/999", {"status": "accepted"}).status_code == 422
    assert admin.raw("POST", "/api/insights/coach/1", {"status": "paid"}).status_code == 422


def test_an_undone_paycheck_is_not_income(admin):
    paycheck(admin, "2026-11-28", 9000, "2026-12", "undone")
    paycheck(admin, "2026-11-29", 7000, "", "skipped")
    assert facts(admin)["2026-11"]["income"] == 7000


# ── stored facts ─────────────────────────────────────────────────────────────

def stored(api):
    return [dict(r) for r in api.db._execute("SELECT * FROM month_facts ORDER BY kind, period", fetch="all")]


def test_facts_are_idempotent_and_correct_themselves(busy):
    api, _ = busy
    facts(api)
    first = stored(api)
    assert {r["period"] for r in first if r["kind"] == "month"} == {"2026-05", *MONTHS[:6]}   # closed ones only
    sql(api, "UPDATE month_facts SET computed_at = 'mark'")
    facts(api)
    assert all(r["computed_at"] == "mark" for r in stored(api))   # nothing was rewritten
    api.post("/api/insights/recompute")
    again = stored(api)
    assert [{**r, "computed_at": ""} for r in again] == [{**r, "computed_at": ""} for r in first]
    spend(api, "2026-08-15", 1000)   # a late correction
    facts(api)
    old, new = ({(r["kind"], r["period"]): r["spent"] for r in rows} for rows in (first, stored(api)))
    assert new[("month", "2026-08")] == close(old[("month", "2026-08")] + 1000)
    assert new[("month", "2026-09")] == old[("month", "2026-09")]


def test_undoing_a_paycheck_drops_its_cycle(busy):
    api, _ = busy
    facts(api)
    assert len([r for r in stored(api) if r["kind"] == "cycle"]) == 6
    sql(api, "UPDATE paycheck_runs SET status = 'undone' WHERE cycle_period = '2026-10'")
    facts(api)
    assert "2026-10" not in {r["period"] for r in stored(api) if r["kind"] == "cycle"}


def test_score_uses_visible_weights(busy):
    api, _ = busy
    f = facts(api)["2026-10"]
    parts = {p["key"]: p for p in f["json_score"]["parts"]}
    assert sum(p["weight"] for p in parts.values()) == 100
    assert {k for k, p in parts.items() if p["counted"]} == {"savings", "emergency"}
    savings_part = round(1500 / 20500 / 0.2 * 100)
    emergency = round(min(f["emergency_months"] / 3, 1) * 100)
    assert (parts["savings"]["value"], parts["emergency"]["value"]) == (savings_part, emergency)
    assert f["score"] == round((savings_part * 20 + emergency * 15) / 35)
    r = api.get("/api/reports?kind=month&period=2026-10")["score"]
    assert r["score"] == f["score"] and r["before_label"] == "September 2026" and r["same_parts"]


def test_exported_json_has_every_closed_period(busy):
    api, _ = busy
    res = api.http.get("/api/insights/export")
    assert "success-data.json" in res.headers["Content-Disposition"]
    out = strict_json(res)
    assert out["schema_version"] == 1 and len(out["periods"]) == 7 + 6   # months, cycles
    assert all("by_category" in p and "json_bills" not in p for p in out["periods"])


def test_documented_fields_match_the_table():
    from pathlib import Path
    from features import insights
    doc = (Path(__file__).resolve().parent.parent / "docs" / "success-data.md").read_text()
    assert [n for n in insights.FACTS if f"`{n}`" not in doc] == []


def test_data_stays_in_its_own_workspace(busy, user):
    api, _ = busy
    facts(api)
    assert user.get("/api/insights/export")["periods"] == []


# ── coaching ─────────────────────────────────────────────────────────────────

@pytest.fixture
def coached(admin):
    """Eating out is 1,000 a month until November, when it is 3,000."""
    for month in MONTHS[:6]:
        spend(admin, f"{month}-02", 4000)
        spend(admin, f"{month}-10", 3000 if month == "2026-11" else 1000, "Eating Out & Fun", "Sample Grill")
    return admin


def item(report, rule):
    return next((i for i in report["coach"]["items"] if i["rule"] == rule), None)


def test_advice_uses_the_users_own_figures(coached):
    r = coached.get("/api/reports?kind=month")
    tip = item(r, "category_over")
    assert [f["value"] for f in tip["figures"]] == ["EGP 3,000.00", "EGP 1,000.00", "EGP 2,000.00"]
    assert "Sample Grill" in tip["text"] and tip["href"] == "/spending?month=2026-11"
    assert len(r["coach"]["items"]) <= 3
    assert coached.get("/api/reports?kind=month&period=2026-09")["coach"] is None   # advice is about now


def test_advice_is_measured_and_later_advice_learns(coached, clock):
    from features import insights
    tip = item(coached.get("/api/reports?kind=month"), "category_over")
    coached.post(f"/api/insights/coach/{tip['id']}", {"status": "accepted"})
    assert item(coached.get("/api/reports?kind=month"), "category_over")["status"] == "accepted"
    assert insights.track_record(coached.db)["category_over"]["factor"] == 1
    spend(coached, "2026-12-03", 2900, "Eating Out & Fun", "Sample Grill")
    clock.set(2027, 1, 5)
    coached.get("/api/reports?kind=month")   # December is the month it was shown in, so not yet
    row = coached.db._execute("SELECT * FROM coach_actions WHERE id = ?", (tip["id"],), fetch="one")
    assert row["outcome"] == ""
    for day in ("2027-01-02", "2027-01-20"):
        spend(coached, day, 500, "Eating Out & Fun", "Sample Grill")
    clock.set(2027, 2, 3)
    r = coached.get("/api/reports?kind=month")
    row = coached.db._execute("SELECT * FROM coach_actions WHERE id = ?", (tip["id"],), fetch="one")
    assert (row["outcome"], row["outcome_value"], row["outcome_period"]) == ("better", 1000, "2027-01")
    known = insights.track_record(coached.db)["category_over"]
    assert known["helped"] == 1 and known["factor"] > 1
    assert r["coach"]["past"][0]["outcome"] == "better"


def test_a_dismissed_tip_leaves_room_and_can_come_back(coached):
    from features import insights
    tip = item(coached.get("/api/reports?kind=month"), "category_over")
    coached.post(f"/api/insights/coach/{tip['id']}", {"status": "dismissed"})
    r = coached.get("/api/reports?kind=month")
    assert item(r, "category_over") is None and r["coach"]["hidden"] == [tip["id"]]
    assert insights.track_record(coached.db)["category_over"]["factor"] < 1
    coached.post(f"/api/insights/coach/{tip['id']}", {"status": "shown"})
    assert item(coached.get("/api/reports?kind=month"), "category_over")


def test_no_advice_from_one_month(admin):
    spend(admin, "2026-11-02", 5000, "Eating Out & Fun")
    r = admin.get("/api/reports?kind=month")
    assert item(r, "category_over") is None


def test_riba_advice_never_suggests_interest_products(admin, clock):
    a = admin
    clock.set(2026, 10, 1)
    a.post("/api/loans", {"name": "Car", "kind": "bank", "principal": 12000, "annual_rate": 24, "months": 12,
                          "start_date": "2026-10-01", "due_day": 5})
    sql(a, "UPDATE loans SET created_at = '2026-10-01 09:00:00'")   # SQLite's own clock isn't faked
    for month in ("2026-10", "2026-11"):
        paycheck(a, f"{month}-01", 10000)
        spend(a, f"{month}-02", 4000)
    clock.set(2026, 11, 3)
    loan = a.get("/api/loans")["summary"]["loans"][0]
    a.post(f"/api/loans/{loan['id']}/pay", {"day": "2026-11-03"})
    clock.set(2026, 12, 3)
    r = a.get("/api/reports?kind=month")
    tip = item(r, "loan_extra")
    left = facts(a)["2026-11"]["left_over"]
    principal = facts(a)["2026-11"]["loan_principal_paid"]
    # Loan interest was recorded as spending by the loans module.
    assert left == close(10000 - 4000 - facts(a)["2026-11"]["riba_paid"] - principal)
    half = round(left / 2, 2)
    assert tip["figures"][2]["value"] == f"EGP {round(half * .02, 2):,.2f}"


def test_the_plan_is_kept_by_an_ordinary_visit(admin):
    admin.budget(700, "Food", "Groceries")
    admin.db._insights_day = ""
    sql(admin, "DELETE FROM month_plans")
    admin.http.get("/budget")
    kept = admin.db._execute("SELECT * FROM month_plans", fetch="all")
    assert [(r["kind"], r["period"], r["planned"]) for r in kept] == [("month", "2026-12", 700)]


def test_page_opens(admin):
    html = admin.http.get("/reports").get_data(as_text=True)
    assert "Reports" in html


def test_passed_limits_are_counted_once_alerts_exist(admin):
    spend(admin, "2026-10-05", 10)
    spend(admin, "2026-11-05", 10)
    sql(admin, "DROP TABLE IF EXISTS alerts")
    assert facts(admin)["2026-11"]["alerts_exceeded"] is None
    sql(admin, "CREATE TABLE alerts (created_at TEXT, key TEXT, top_level TEXT)")
    for row in (("2026-11-03 09:00:00", "limit:1", "exceeded"), ("2026-11-04 09:00:00", "limit:2", "warning"),
                ("2026-11-06 09:00:00", "bill:1", "exceeded")):
        sql(admin, "INSERT INTO alerts VALUES (?, ?, ?)", row)
    f = facts(admin)
    assert f["2026-10"]["alerts_exceeded"] is None and f["2026-11"]["alerts_exceeded"] == 1
