"""How the person is paid, and the month from one paycheck to the next (features/paydays.py)."""
import importlib
import re

import pytest

from test_paycheck import apply, snapshot

ONCE_25 = {"times": "once", "day": 25}
SALARY = {"name": "Salary", "day": 25, "main": True}
RENT = {"name": "Flat", "day": 5}


@pytest.fixture
def now(wfa, clock, monkeypatch):
    """The fake clock, in the modules this is about too."""
    for name in ("paydays", "spending", "alerts"):
        module = importlib.import_module(f"features.{name}")
        monkeypatch.setattr(module, "date", wfa.date)
        if hasattr(module, "datetime"):
            monkeypatch.setattr(module, "datetime", wfa.datetime)
    return clock


@pytest.fixture
def a(fresh, now):
    fresh.post("/api/life/settings", {"paycheck_donation_percent": 10, "paycheck_life_percent": 0})
    return fresh


def add(api, amount, after, **extra):
    """Record a paycheck, confirming whatever the pre-check asks for this one."""
    source = f"?source={extra['source']}" if "source" in extra else ""
    rows = api.get("/api/paycheck/readiness" + source)["rows"]
    return api.post("/api/dashboard/payroll", {"mode": "paycheck", "paycheck_amount": amount, "balance_after": after,
                                               "precheck": {"confirmed": [r["key"] for r in rows if r["status"] in ("stale", "confirm")]}, **extra})


def paid(api, amount, after=None, **extra):
    """A paycheck that is recorded and split."""
    run = add(api, amount, after if after is not None else api.bank_balance() + amount, **extra)
    return run, apply(api, run)


def spend(api, amount, day, category="Groceries"):
    api.post("/api/spending", {"amount": amount, "day": day, "category": category, "source": "cash", "merchant": "Shop", "anyway": True})


def month(api, at=""):
    got = api.get(f"/api/spending?at={at}")
    return got["mine"]["from"], got["mine"]["until"], got["total"]


def ids(api):
    return {s["name"]: s["id"] for s in api.get("/api/paydays")["sources"]}


# ── nothing changes before the answer ────────────────────────────────────────

def test_a_calendar_month_until_answered(a, now):
    got = a.get("/api/paydays")
    assert (got["times"], got["ask"], got["sources"], got["month"]["by"]) == ("", True, [], "month")
    now.set(2026, 11, 25)
    a.post("/api/life/settings", {"pay_day": 25})
    paid(a, 10000)
    spend(a, 100, "2026-11-24")
    spend(a, 40, "2026-11-25")
    assert month(a) == ("2026-11-01", "2026-11-30", 140)
    assert a.get("/api/spending")["total"] == 140 and "mine" not in a.get("/api/spending")
    a.post("/api/paydays/later")
    assert a.get("/api/paydays")["ask"] is False


# ── once a month ─────────────────────────────────────────────────────────────

def test_spending_goes_from_paycheck_to_paycheck(a, now):
    now.set(2026, 11, 24)
    a.put("/api/paydays", ONCE_25)
    assert month(a)[:2] == ("2026-10-25", "2026-11-24")          # no paycheck yet: the pay days count
    paid(a, 10000)                                                # a day early
    spend(a, 40, "2026-11-23")
    spend(a, 100, "2026-11-24")
    assert month(a) == ("2026-11-24", "2026-12-24", 100)
    assert month(a, "2026-11-23") == ("2026-10-25", "2026-11-23", 40)
    got = a.get("/api/spending?at=2026-11-23")
    assert (got["mine"]["open"], got["mine"]["after"], got["mine"]["since"]) == (False, "2026-11-24", None)
    assert a.get("/api/spending?at=")["prev_total"] == 40


def test_a_late_paycheck_is_waited_for(a, now):
    now.set(2026, 11, 25)
    a.put("/api/paydays", ONCE_25)
    paid(a, 10000)
    now.set(2026, 12, 27)
    spend(a, 70, "2026-12-26")
    got = a.get("/api/spending?at=")
    assert (got["mine"]["from"], got["mine"]["until"], got["mine"]["due"], got["total"]) == ("2026-11-25", "2026-12-27", "2026-12-25", 70)
    now.set(2026, 12, 28)
    paid(a, 10000)
    assert month(a) == ("2026-12-28", "2027-01-24", 0)
    assert month(a, "2026-12-26") == ("2026-11-25", "2026-12-27", 70)


def test_a_forgotten_paycheck_does_not_make_an_endless_month(a, now):
    now.set(2026, 11, 25)
    a.put("/api/paydays", ONCE_25)
    paid(a, 10000)
    now.set(2027, 1, 15)
    assert month(a)[:2] == ("2026-12-25", "2027-01-24")
    assert month(a, "2026-12-01")[:2] == ("2026-11-25", "2026-12-24")
    now.set(2027, 1, 26)
    paid(a, 10000)
    assert month(a)[0] == "2027-01-26" and month(a, "2027-01-25")[:2] == ("2026-12-25", "2027-01-25")


def test_pay_day_1_is_the_calendar_month(a, now):
    a.put("/api/paydays", {"times": "once", "day": 1})
    assert month(a)[:2] == ("2026-12-01", "2026-12-31") and month(a, "2026-02-10")[:2] == ("2026-02-01", "2026-02-28")
    a.put("/api/paydays", {"times": "once", "day": 31})
    assert month(a, "2026-02-10")[:2] == ("2026-01-31", "2026-02-27")


@pytest.mark.parametrize("answered", [False, True])
@pytest.mark.parametrize("pay_day,first,second", [
    (1, (2026, 12, 1), (2026, 12, 17)), (1, (2026, 11, 30), (2026, 12, 18)), (25, (2026, 11, 25), (2026, 12, 12)),
])
def test_more_money_in_the_middle_of_the_month_does_not_start_the_next(a, now, answered, pay_day, first, second):
    """It used to: the next pay day was nearer than the last one."""
    now.set(*first)
    a.put("/api/paydays", {"times": "once", "day": pay_day}) if answered else a.post("/api/life/settings", {"pay_day": pay_day})
    _, done = paid(a, 10000)
    assert done["period"] == "2026-12" and not done["additional"]
    item = a.budget(500)
    a.post(f"/api/budget/{item}/check")
    now.set(*second)
    _, done = paid(a, 4000)
    assert done["period"] == "2026-12" and done["additional"]
    assert a.get("/api/budget")["items"][0]["is_checked"] == 1
    assert done["donation"]["compounded_target"] == 1400


def test_an_early_paycheck_still_starts_the_next_month(a, now):
    now.set(2026, 12, 17)                                         # late for the 1st
    a.post("/api/life/settings", {"pay_day": 1})
    paid(a, 10000)
    now.set(2026, 12, 30)
    assert paid(a, 10000)[1]["period"] == "2027-01"


# ── several times a month ────────────────────────────────────────────────────

def test_only_the_main_paycheck_starts_a_month(a, now):
    now.set(2026, 11, 25)
    got = a.put("/api/paydays", {"times": "many", "sources": [SALARY, RENT]})
    assert [(s["name"], s["day"], s["main"], s["shares"]) for s in got["sources"]] == [("Salary", 25, True, True), ("Flat", 5, False, True)]
    who = ids(a)
    _, done = paid(a, 10000, source=who["Salary"])
    assert not done["additional"] and done["period"] == "2026-12"
    item = a.budget(500)
    a.post(f"/api/budget/{item}/check")
    now.set(2026, 12, 5)
    spend(a, 60, "2026-12-02")
    before = snapshot(a)
    ready = a.get(f"/api/paycheck/readiness?account_id={a.get('/api/accounts')['banks'][0]['id']}&source={who['Flat']}")
    assert ready["rows"] == [] and ready["cycle"]["first"] is False and ready["source"] == who["Flat"]
    run, done = paid(a, 3000, source=who["Flat"])
    assert done["additional"] and done["donation"]["compounded_target"] == 1300
    assert a.get("/api/budget")["items"][0]["is_checked"] == 1
    spend(a, 25, "2026-12-05")
    got = a.get("/api/spending?at=")
    assert (got["mine"]["from"], got["total"]) == ("2026-11-25", 585)      # the ticked bill, 60 and 25
    assert got["mine"]["since"] == {"day": "2026-12-05", "name": "Flat", "total": 25}
    assert a.get("/api/life")["runs"][0]["source"] == "Flat"
    assert a.get("/api/dashboard")["disc_breakdown"]["paycheck"]["count"] == 2
    a.post(f"/api/paycheck/{run['run_id']}/undo")
    assert snapshot(a)["settings"] == before["settings"]


def test_a_side_paycheck_near_the_pay_day_starts_nothing(a, now):
    now.set(2026, 11, 25)
    a.put("/api/paydays", {"times": "many", "sources": [SALARY, RENT]})
    who = ids(a)
    paid(a, 10000, source=who["Salary"])
    now.set(2026, 12, 24)
    assert paid(a, 3000, source=who["Flat"])[1]["period"] == "2026-12"
    now.set(2026, 12, 25)
    _, done = paid(a, 10000, source=who["Salary"])
    assert done["period"] == "2027-01" and not done["additional"]
    assert month(a)[0] == "2026-12-25"


def test_undoing_the_main_paycheck_gives_the_month_back(a, now):
    now.set(2026, 11, 25)
    a.put("/api/paydays", ONCE_25)
    paid(a, 10000)
    now.set(2026, 12, 24)
    run, _ = paid(a, 10000)
    assert month(a)[0] == "2026-12-24"
    a.post(f"/api/paycheck/{run['run_id']}/undo")
    assert month(a)[:2] == ("2026-11-25", "2026-12-24")


def test_a_paycheck_kept_out_of_donation_and_life(a, now):
    a.post("/api/account/life-plan", {"enabled": True})
    a.post("/api/life/settings", {"paycheck_life_percent": 20})
    a.put("/api/paydays", {"times": "many", "sources": [SALARY, {**RENT, "shares": False}]})
    run = add(a, 3000, 3000, source=ids(a)["Flat"])
    assert (run["split"]["donation"], run["split"]["life"], run["split"]["expenses"]) == (0, 0, 3000)
    assert a.get(f"/api/paycheck/split?amount=5000&run_id={run['run_id']}")["donation"] == 0
    assert a.get("/api/paycheck/split?amount=5000")["donation"] == 500
    apply(a, run)
    assert a.bank_balance() == 3000 and a.get("/api/life")["position"]["backup"] == 0


def test_an_app_that_does_not_ask_gets_the_likeliest_one(a, now):
    now.set(2026, 12, 6)
    a.put("/api/paydays", {"times": "many", "sources": [SALARY, RENT]})
    assert paid(a, 3000)[0]["source"] == ids(a)["Flat"]
    now.set(2026, 12, 24)
    main = add(a, 9000, 12000, source=ids(a)["Salary"])
    assert main["source"] == ids(a)["Salary"]
    apply(a, main)
    now.set(2027, 1, 26)
    assert a.get("/api/paycheck/readiness")["source"] == ids(a)["Salary"]


def test_only_the_main_paycheck_releases_a_waiting_card_bill(a, now):
    now.set(2026, 12, 10)
    a.put("/api/paydays", {"times": "many", "sources": [SALARY, RENT]})
    cut = "2026-12-08"
    paid(a, 3000, source=ids(a)["Flat"])
    assert not a.db.has_paycheck_since(cut)
    add(a, 9000, 12000, source=ids(a)["Salary"], confirm_same_day=True)
    assert a.db.has_paycheck_since(cut)


# ── no main paycheck: a day of one's own ─────────────────────────────────────

BY_DAY = {"times": "many", "day": 10, "sources": [{"name": "Shop"}, {"name": "Lessons", "day": 20}]}


def test_the_month_starts_on_the_chosen_day(a, now):
    now.set(2026, 11, 20)
    assert a.put("/api/paydays", BY_DAY)["by_day"] is True
    item = a.budget(500)
    a.post(f"/api/budget/{item}/check")
    _, done = paid(a, 2000, source=ids(a)["Shop"])
    assert done["additional"] and a.settings()["monthly_donation_target"] == "200.0"
    spend(a, 30, "2026-11-20")
    now.set(2026, 12, 9)
    assert a.get("/api/budget")["items"][0]["is_checked"] == 1
    now.set(2026, 12, 13)                                         # nobody looked on the 10th
    assert a.get("/api/budget")["items"][0]["is_checked"] == 0
    assert month(a)[:2] == ("2026-12-10", "2027-01-09") and month(a, "2026-12-09")[2] == 530      # the ticked bill and 30
    assert a.settings()["monthly_donation_target"] == "200.0"     # nothing new yet: what is left of the old month
    a.post(f"/api/budget/{item}/check")
    _, done = paid(a, 1000, source=ids(a)["Lessons"])
    assert done["additional"] and done["donation"]["compounded_target"] == 300
    assert a.get("/api/budget")["items"][0]["is_checked"] == 1    # it starts once
    assert a.post("/api/budget/check-auto-reset")["reset_performed"] is False


def test_a_chosen_day_decides_alone(a, now):
    """A paycheck came on 27 November, then the 10th was chosen: the month of 10 December is a month, not 44 days."""
    now.set(2026, 11, 27)
    paid(a, 10000)
    now.set(2026, 12, 27)
    a.put("/api/paydays", BY_DAY)
    assert month(a)[:2] == ("2026-12-10", "2027-01-09")
    assert month(a, "2026-12-09")[:2] == ("2026-11-10", "2026-12-09")
    now.set(2027, 1, 10)
    assert month(a)[:2] == ("2027-01-10", "2027-02-09")


def test_the_list_of_months(a, now):
    """For the phone: the same months that turning the page back one by one shows."""
    spend(a, 10, "2026-08-02")
    now.set(2026, 11, 25)
    paid(a, 10000)
    now.set(2026, 12, 27)
    calendar = a.get("/api/spending?at=")["mine"]["months"]
    assert [m["from"][:7] for m in calendar] == ["2026-12", "2026-11", "2026-10", "2026-09", "2026-08"]
    a.put("/api/paydays", ONCE_25)
    listed = a.get("/api/spending?at=")["mine"]["months"]
    assert listed[:2] == [{"from": "2026-11-25", "until": "2026-12-27"}, {"from": "2026-10-25", "until": "2026-11-24"}]
    assert listed[-1]["from"] <= "2026-08-02" and len(listed) == 5
    one = a.get("/api/spending?at=")["mine"]
    for each in listed[1:]:
        one = a.get(f"/api/spending?at={one['before']}")["mine"]
        assert {"from": one["from"], "until": one["until"]} == each and "months" not in one


def test_a_donation_target_set_by_hand_goes_on(a, now):
    now.set(2026, 11, 20)
    a.post("/api/life/settings", {"paycheck_donation_percent": 0})
    a.post("/api/donations/start-month", {"mode": "fixed", "amount": 300, "target": 300, "base_target": 300})
    a.post("/api/donations", {"amount": 300, "description": "Food bank"})
    a.put("/api/paydays", BY_DAY)
    now.set(2026, 12, 11)
    a.get("/api/dashboard")
    assert float(a.settings()["monthly_donation_target"]) == 300


def test_the_chosen_day_starts_nothing_backwards(a, now):
    """Answered on the 20th: the day that passed on the 10th unticks nothing."""
    now.set(2026, 11, 20)
    item = a.budget(500)
    a.post(f"/api/budget/{item}/check")
    a.put("/api/paydays", BY_DAY)
    assert a.get("/api/budget")["items"][0]["is_checked"] == 1
    now.set(2026, 12, 5)
    a.put("/api/paydays", {**BY_DAY, "day": 3, "sources": a.get("/api/paydays")["sources"]})
    assert a.get("/api/budget")["items"][0]["is_checked"] == 1
    now.set(2027, 1, 3)
    assert a.get("/api/budget")["items"][0]["is_checked"] == 0


# ── limits, reports, answers ─────────────────────────────────────────────────

def test_a_monthly_limit_starts_again_with_the_paycheck(a, now):
    now.set(2026, 11, 25)
    limit = {"kind": "category_spend", "target": "Groceries", "amount": 100, "period": "month", "warn_at": 80}
    a.post("/api/alerts/limits", limit)
    spend(a, 60, "2026-11-20")
    assert a.get("/api/alerts")["limits"][0]["value"] == 60
    a.put("/api/paydays", ONCE_25)
    paid(a, 10000)
    spend(a, 15, "2026-11-25")
    assert a.get("/api/alerts")["limits"][0]["value"] == 15


def test_side_paychecks_open_no_cycle_in_the_reports(a, now):
    now.set(2026, 11, 25)
    a.put("/api/paydays", {"times": "many", "sources": [SALARY, RENT]})
    paid(a, 10000, source=ids(a)["Salary"])
    now.set(2026, 12, 1)
    paid(a, 3000, source=ids(a)["Flat"])
    insights = importlib.import_module("features.insights")
    data = insights.Data(a.db)
    data.today = "2026-12-10"
    assert [(c["period"], c["start"]) for c in insights._cycles(data)] == [("2026-12", "2026-11-25")]


@pytest.mark.parametrize("bad,why", [
    ({}, "how often"), ({"times": "daily"}, "how often"), ({"times": "once"}, "day"), ({"times": "once", "day": 32}, "between"),
    ({"times": "many"}, "Add your paychecks"), ({"times": "many", "sources": [SALARY]}, "once a month"),
    ({"times": "many", "sources": ["x", "y"]}, "Add your paychecks"),
    ({"times": "many", "sources": [SALARY, {"name": " "}]}, "name"),
    ({"times": "many", "sources": [SALARY, {"name": "salary"}]}, "two paychecks"),
    ({"times": "many", "sources": [SALARY, {**RENT, "main": True}]}, "Only one"),
    ({"times": "many", "sources": [{"name": "Salary", "main": True}, RENT]}, "Choose the day"),
    ({"times": "many", "sources": [RENT, {"name": "Shop"}]}, "day"),
    ({"times": "many", "sources": [SALARY, {"name": "x" * 41}]}, "characters"),
])
def test_bad_answers_change_nothing(a, now, bad, why):
    before = a.get("/api/paydays")
    assert why in a.put("/api/paydays", bad, status=400)["error"]
    assert a.get("/api/paydays") == before


def test_changing_the_list_keeps_what_was_recorded(a, now):
    a.put("/api/paydays", {"times": "many", "sources": [SALARY, RENT]})
    flat = ids(a)["Flat"]
    paid(a, 3000, source=flat)
    listed = a.get("/api/paydays")["sources"]
    a.put("/api/paydays", {"times": "many", "sources": [listed[0], {"name": "Lessons", "day": 0}]})
    assert a.get("/api/life")["runs"][0]["source"] == "Flat"
    gone = a.post("/api/dashboard/payroll", {"mode": "paycheck", "paycheck_amount": 5, "balance_after": 5, "source": flat,
                                             "confirm_same_day": True}, status=400)
    assert "isn't in your list" in gone["error"]
    a.put("/api/paydays", {"times": "once", "day": 7})
    assert a.get("/api/life")["settings"]["pay_day"] == 7
    assert len(a.get("/api/paydays")["sources"]) == 2              # kept for when it is several again


def test_the_menu_says_how_many_paychecks_and_which_is_the_main_one(fresh, now):
    def said():
        page = fresh.http.get("/dashboard").get_data(as_text=True)
        entry = page.split('href="/paydays" class="nav-sheet-item"')[1].split("</a>")[0]
        return re.findall(r"<small>(.*?)</small>", entry)
    assert said() == ["Day 1 of each month"]      # the settings form saves its day with everything else
    fresh.db.set_setting("pay_day", "")
    assert said() == ["Not set"]
    fresh.put("/api/paydays", ONCE_25)
    assert said() == ["Once a month", "Day 25 of each month"]
    fresh.put("/api/paydays", {"times": "many", "sources": [{**SALARY, "name": "R&D <salary>"}, RENT, {"name": "Lessons"}]})
    assert said() == ["3 paychecks", 'Main: <span translate="no">R&amp;D &lt;salary&gt;</span>']
    fresh.put("/api/paydays", {"times": "many", "day": 10, "sources": [{**SALARY, "main": False}, RENT]})
    assert said() == ["2 paychecks", "Day 10 of each month"]


def test_months_opened_before_this_existed_are_known(a, now):
    now.set(2026, 11, 25)
    a.post("/api/life/settings", {"pay_day": 25})
    paid(a, 10000)
    db = a.db
    with db.transaction():
        db._execute("DROP TABLE pay_cycles")
        db._execute("ALTER TABLE paycheck_runs DROP COLUMN is_side")
        importlib.import_module("features.paydays").migrate(db._connection)
    a.put("/api/paydays", ONCE_25)
    assert month(a)[0] == "2026-11-25"
