"""Paycheck → budget cycle → donation / Life split, and undo."""
import pytest

from conftest import assert_disc_adds_up

RESTORED = ("monthly_donation_target", "donation_base_target", "donation_target_mode",
            "donation_target_percent", "donation_start_date", "last_paycheck_amount",
            "budget_cycle_period", "budget_last_paycheck_date")


def blockers(api):
    return [r["key"] for r in api.get("/api/paycheck/readiness")["rows"] if r["status"] in ("stale", "confirm")]


def add(api, amount, after, **extra):
    """Record a paycheck, confirming whatever the pre-check asks."""
    return api.post("/api/dashboard/payroll", {
        "mode": "paycheck", "paycheck_amount": amount, "balance_after": after,
        "precheck": {"confirmed": blockers(api)}, **extra})


def apply(api, run):
    return api.post("/api/paycheck/apply", {"run_id": run["run_id"], "amount": run["paycheck_amount"]})


def snapshot(api):
    s = api.settings()
    return {"disc": api.disc, "settings": {k: s.get(k, "") for k in RESTORED},
            "banks": [b["balance"] for b in api.get("/api/accounts")["banks"]],
            "backup": api.get("/api/life")["position"]["backup"],
            "savings": api.get("/api/savings")["savings_balance"]}


def test_first_paycheck_needs_the_precheck(populated):
    r = populated.post("/api/dashboard/payroll",
                       {"mode": "paycheck", "paycheck_amount": 20000, "balance_after": 30000}, status=422)
    assert {"budget", "donation", "debts"} <= set(r["blockers"])
    assert populated.bank_balance() == 20000 and populated.get("/api/life")["runs"] == []


def test_record_and_apply(populated):
    a = populated
    run = add(a, 20000, 31000)
    assert a.bank_balance() == 31000
    assert run["split"]["donation"] == 3000 and run["split"]["life"] == 0 and run["split"]["expenses"] == 17000
    done = apply(a, run)
    assert done["period"] == "2026-12" and done["additional"] is False
    assert all(not i["is_checked"] for i in a.get("/api/budget")["items"])
    # 1000 target − 250 given = 750 carried into the new month
    assert done["donation"]["compounded_target"] == 3750
    assert a.disc == done["disc_after"]
    assert_disc_adds_up(a)
    a.post("/api/paycheck/apply", {"run_id": run["run_id"], "amount": 20000}, status=400)


@pytest.mark.parametrize("life", [False, True])
def test_undo_restores_exactly(populated, life):
    """Money and settings go back; budget ticks are documented to stay cleared."""
    a = populated
    a.post("/api/account/life-plan", {"enabled": life})
    run = add(a, 20000, 31000)
    a.post("/api/budget/reset")                 # so ticks don't change the comparison
    before = snapshot(a)
    apply(a, run)
    assert snapshot(a) != before
    a.post(f"/api/paycheck/{run['run_id']}/undo")
    assert snapshot(a) == before
    assert_disc_adds_up(a)
    a.post(f"/api/paycheck/{run['run_id']}/undo", status=400)


def test_life_waterfall(fresh):
    a = fresh
    a.post("/api/account/life-plan", {"enabled": True})
    a.post("/api/life/backup", {"amount": 58500})
    a.post("/api/savings", {"amount": 100})
    run = add(a, 10000, 10000)
    split = run["split"]
    # rest 8500 × 20% = 1700: 1500 fills the backup to 6× (60,000), the rest goes to savings
    assert (split["life"], split["to_backup"], split["to_savings"]) == (1700, 1500, 200)
    apply(a, run)
    assert a.bank_balance() == 8300
    assert a.get("/api/life")["position"]["backup"] == 60000
    assert a.get("/api/savings")["savings_balance"] == 300
    a.post(f"/api/paycheck/{run['run_id']}/undo")
    assert (a.bank_balance(), a.get("/api/life")["position"]["backup"],
            a.get("/api/savings")["savings_balance"]) == (10000, 58500, 100)


def test_second_paycheck_only_adds(fresh):
    a = fresh
    first = add(a, 10000, 10000)
    apply(a, first)
    i = a.budget(500)
    a.post(f"/api/budget/{i}/check")
    a.post("/api/dashboard/payroll", {"mode": "paycheck", "paycheck_amount": 4000, "balance_after": 14000}, status=422)
    second = add(a, 4000, 14000, confirm_same_day=True)
    before = snapshot(a)
    done = apply(a, second)
    assert done["additional"] is True and done["donation"]["compounded_target"] == 2100
    assert a.get("/api/budget")["items"][0]["is_checked"] == 1
    assert a.settings()["last_paycheck_amount"] == "14000.0"
    a.post(f"/api/paycheck/{first['run_id']}/undo", status=400)     # only the latest
    a.post(f"/api/paycheck/{second['run_id']}/undo")
    assert snapshot(a) == before
    a.post(f"/api/paycheck/{first['run_id']}/undo")
    assert a.settings()["monthly_donation_target"] == ""


def test_undo_when_applied_out_of_order(fresh):
    a = fresh
    first = add(a, 10000, 10000)
    second = add(a, 4000, 14000, confirm_same_day=True)
    before = snapshot(a)
    apply(a, second)
    apply(a, first)
    for _ in range(2):
        a.post(f"/api/paycheck/{a.get('/api/life')['undo_run_id']}/undo")
    assert snapshot(a) == before


def test_skip(fresh):
    run = add(fresh, 5000, 5000)
    fresh.post(f"/api/paycheck/{run['run_id']}/skip")
    fresh.post(f"/api/paycheck/{run['run_id']}/skip", status=400)
    assert fresh.get("/api/life")["runs"][0]["status"] == "skipped" and fresh.bank_balance() == 5000


@pytest.mark.parametrize("today,pay_day,period", [
    ((2026, 12, 1), 1, "2026-12"), ((2026, 12, 10), 1, "2026-12"), ((2026, 12, 22), 1, "2027-01"),
    ((2026, 11, 25), 25, "2026-12"), ((2026, 12, 2), 25, "2026-12"), ((2026, 12, 23), 25, "2027-01"),
    ((2027, 2, 28), 31, "2027-03"), ((2026, 12, 31), 31, "2027-01"),
])
def test_cycle_period_follows_pay_day(fresh, clock, today, pay_day, period):
    clock.set(*today)
    fresh.post("/api/life/settings", {"pay_day": pay_day})
    assert fresh.get("/api/paycheck/readiness")["cycle"]["period"] == period


@pytest.mark.parametrize("bad", [
    {"paycheck_amount": 0, "balance_after": 5}, {"paycheck_amount": -5, "balance_after": 5},
    {"paycheck_amount": "x", "balance_after": 5}, {"paycheck_amount": 5}, {"balance_after": 5},
    {"paycheck_amount": float("nan"), "balance_after": 5}, {"paycheck_amount": float("inf"), "balance_after": 5},
    {"paycheck_amount": 5, "balance_after": -1},
])
def test_bad_paycheck_is_refused(fresh, bad):
    fresh.post("/api/dashboard/payroll", {"mode": "paycheck", **bad}, status=400)
    assert fresh.bank_balance() == 0


def test_bad_life_settings_are_refused(fresh):
    for bad in ({"pay_day": 0}, {"pay_day": 32}, {"pay_day": 1.5}, {"paycheck_donation_percent": 101},
                {"paycheck_life_percent": -1}, {"life_backup_min_multiple": 9}, {"paycheck_fresh_days": "x"},
                {"life_invest_target": float("inf")}):
        fresh.post("/api/life/settings", bad, status=400)


def test_apply_unknown_run(fresh):
    for run_id in (None, 999, "x"):
        fresh.post("/api/paycheck/apply", {"run_id": run_id, "amount": 5}, status=400)


def test_donation_given_on_pay_day_counts_once(fresh):
    a = fresh
    a.post("/api/donations/target", {"target": 200})
    a.post("/api/donations", {"amount": 200})
    apply(a, add(a, 10000, 10000))
    assert a.get("/api/budget")["donation"]["amount"] == 1500       # 15% of 10,000
