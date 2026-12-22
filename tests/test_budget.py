"""Budget checklist: tick, partial pay, reset, auto-reset, cycles."""
import calendar

import pytest

from conftest import assert_disc_adds_up


def item(api, item_id):
    return next(i for i in api.get("/api/budget")["items"] if i["id"] == item_id)


def test_check_and_uncheck(fresh):
    fresh.bank(1000)
    i = fresh.budget(300)
    assert fresh.disc == 700
    fresh.post(f"/api/budget/{i}/check")
    assert item(fresh, i)["is_checked"] == 1 and fresh.disc == 1000
    fresh.post(f"/api/budget/{i}/check")
    assert item(fresh, i)["is_checked"] == 0 and fresh.disc == 700
    assert [r["action"] for r in fresh.get("/api/log/budget")["rows"]].count("checked") == 1


def test_partial_pay_then_tick_and_untick(fresh):
    fresh.bank(1000)
    i = fresh.budget(300)
    fresh.post(f"/api/budget/{i}/pay", {"amount": 100})
    assert fresh.disc == 800
    fresh.post(f"/api/budget/{i}/pay", {"amount": 50.5})
    assert item(fresh, i)["paid_amount"] == 150.5 and fresh.disc == 850.5
    fresh.post(f"/api/budget/{i}/check")
    assert fresh.disc == 1000
    fresh.post(f"/api/budget/{i}/check")
    assert fresh.disc == 850.5
    totals = fresh.get("/api/budget")
    assert (totals["total_all"], totals["total_checked"], totals["total_unchecked"]) == (300, 150.5, 149.5)


def test_edit_and_delete(fresh):
    i = fresh.budget(300, "Old")
    fresh.put(f"/api/budget/{i}", {"amount": 450, "description": "New", "category": "Wants", "billing_day": 4})
    row = item(fresh, i)
    assert (row["amount"], row["description"], row["category"], row["billing_day"]) == (450, "New", "Wants", 4)
    fresh.delete(f"/api/budget/{i}")
    assert fresh.get("/api/budget")["items"] == [] and fresh.disc == 0


def test_reset_clears_ticks_and_partials(fresh, clock):
    a, b = fresh.budget(100), fresh.budget(200)
    fresh.post(f"/api/budget/{a}/check")
    fresh.post(f"/api/budget/{b}/pay", {"amount": 40})
    fresh.post("/api/budget/reset")
    assert all(not i["is_checked"] and not i["paid_amount"] for i in fresh.get("/api/budget")["items"])
    assert fresh.get("/api/budget/settings")["last_reset_date"] == clock.today
    assert_disc_adds_up(fresh)


def test_start_cycle(fresh, clock):
    clock.set(2026, 12, 25)
    i = fresh.budget(100)
    fresh.post(f"/api/budget/{i}/check")
    assert fresh.post("/api/budget/start-cycle")["period"] == "2027-01"
    assert fresh.get("/api/budget")["installment_period"] == "2027-01"
    assert not item(fresh, i)["is_checked"]


def test_donation_pay_records_the_rest_once(fresh):
    fresh.post("/api/donations/target", {"target": 500})
    fresh.post("/api/donations", {"amount": 120})
    assert fresh.post("/api/budget/donation/pay")["amount"] == 380
    assert fresh.post("/api/budget/donation/pay")["recorded"] is False
    assert fresh.get("/api/donations")["monthly_total"] == 500


def test_auto_reset_on_its_day_only_once(fresh, clock):
    i = fresh.budget(100)
    fresh.post(f"/api/budget/{i}/check")
    fresh.post("/api/budget/auto-reset-day", {"day": 11})
    assert fresh.post("/api/budget/check-auto-reset")["reset_performed"] is False
    clock.set(2026, 12, 11)
    assert fresh.post("/api/budget/check-auto-reset")["reset_performed"] is True
    fresh.post(f"/api/budget/{i}/check")
    assert fresh.post("/api/budget/check-auto-reset")["reset_performed"] is False
    assert item(fresh, i)["is_checked"]


def test_auto_reset_day_validation(fresh):
    fresh.post("/api/budget/auto-reset-day", {"day": 32}, status=400)
    fresh.post("/api/budget/auto-reset-day", {"day": -1}, status=400)


def test_auto_reset_catches_up_after_a_missed_day(fresh, clock):
    fresh.post("/api/budget/auto-reset-day", {"day": 11})
    clock.set(2026, 12, 12)
    assert fresh.post("/api/budget/check-auto-reset")["reset_performed"] is True


def test_auto_reset_day_31_in_short_month(fresh, clock):
    fresh.post("/api/budget/auto-reset-day", {"day": 31})
    done = []
    for day in range(1, calendar.monthrange(2027, 4)[1] + 1):
        clock.set(2027, 4, day)
        done.append(fresh.post("/api/budget/check-auto-reset")["reset_performed"])
    assert sum(done) == 1


def test_overpaying_one_item_does_not_hide_another(fresh):
    fresh.bank(1000)
    small = fresh.budget(100, "Small")
    fresh.budget(500, "Big, still unpaid")
    fresh.post(f"/api/budget/{small}/pay", {"amount": 300})
    assert fresh.disc == 500


def test_breakdown_adds_up_after_overpaying(fresh):
    small = fresh.budget(100, "Small")
    fresh.budget(500, "Big")
    fresh.post(f"/api/budget/{small}/pay", {"amount": 300})
    assert_disc_adds_up(fresh)


def test_lowering_an_amount_below_what_was_paid(fresh):
    small = fresh.budget(400, "Small")
    fresh.budget(500, "Big")
    fresh.post(f"/api/budget/{small}/pay", {"amount": 300})
    fresh.put(f"/api/budget/{small}", {"amount": 100})
    assert_disc_adds_up(fresh)


def test_donation_month_rollover(fresh):
    fresh.post("/api/donations/target", {"target": 500})
    fresh.post("/api/donations", {"amount": 200})
    assert fresh.get("/api/donations/start-month")["rollover"] == 300
    r = fresh.post("/api/donations/start-month", {"mode": "percent", "percent": 10, "income": 20000})
    assert (r["base_target"], r["rollover"], r["compounded_target"]) == (2000, 300, 2300)


def test_new_donation_month_starts_at_zero_given(fresh):
    fresh.post("/api/donations/target", {"target": 500})
    fresh.post("/api/donations", {"amount": 200})
    fresh.post("/api/donations/start-month", {"mode": "fixed", "target": 1000})
    # 300 left over + 1000 new = 1300 still to give; the 200 was already used in the rollover.
    assert fresh.get("/api/budget")["donation"]["amount"] == 1300


def test_donation_add_delete_and_month_total(fresh):
    fresh.post("/api/donations", {"amount": 70, "date": "2026-11-30"})
    fresh.post("/api/donations", {"amount": 30, "date": "2026-12-02"})
    d = fresh.get("/api/donations")
    assert d["monthly_total"] == 30 and len(d["donations"]) == 2
    fresh.delete(f"/api/donations/{d['donations'][0]['id']}")
    assert fresh.get("/api/donations")["monthly_total"] == 0
    fresh.delete("/api/donations/9999", status=404)
