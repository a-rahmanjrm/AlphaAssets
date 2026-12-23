"""Loans: the maths against known figures, DISC counting once, undo, and migration."""
import sqlite3
import sys
import types
from decimal import Decimal as Dec
from pathlib import Path

import pytest


near = lambda x, by=0.011: pytest.approx(x, abs=by)   # noqa: E731


def assert_disc_adds_up(api) -> float:
    """Every view of DISC, loan payments included, must add up to the one formula."""
    dash, budget = api.get("/api/dashboard"), api.get("/api/budget")["disc"]
    disc, b, flow = dash["disc"], dash["disc_breakdown"], dash["overview"]
    pay = b["to_pay"]
    assert b["disc"] == disc == budget["discretionary"] == api.get("/api/next-month")["disc"]
    assert b["have"]["total"] - pay["total"] == near(disc)
    assert sum(i["amount"] for i in pay["loans"]) == near(pay["loans_total"])
    assert (pay["budget_total"] + pay["installments_total"] + pay["loans_total"] + pay["donation"]
            + pay["card_owed"]) == near(pay["total"])
    assert sum(f["amount"] for f in flow["flow_in"]) - sum(f["amount"] for f in flow["flow_out"]) == near(disc, 0.05)
    return disc


@pytest.fixture
def lm(wfa):
    from features import loan_math
    return loan_math


@pytest.fixture
def loans(wfa):
    from features import loans
    return loans


BANK = {"kind": "bank", "method": "reducing", "name": "Sample car", "lender": "Sample Bank",
        "principal": 100000, "annual_rate": 12, "months": 12, "start_date": "2026-11-05", "due_day": 5}


def add(api, **changes):
    return api.post("/api/loans", {**BANK, **changes})["id"]


def one(api, loan_id):
    return next(l for l in api.get("/api/loans")["summary"]["loans"] if l["id"] == loan_id)


# ── maths ────────────────────────────────────────────────────────────────────

def test_level_payment_known_values(lm):
    assert lm.level_payment(100000, 12, 12) == Dec("8884.88")       # standard annuity tables
    assert lm.level_payment(200000, 6, 360) == Dec("1199.10")       # the textbook 30-year loan
    assert lm.level_payment(12000, 0, 12) == Dec("1000.00")


def test_schedule_adds_up(fresh):
    loan_id = add(fresh)
    rows = fresh.get(f"/api/loans/{loan_id}")["schedule"]
    assert len(rows) == 12
    assert rows[0] == {"period": "2026-12", "payment": 8884.88, "interest": 1000.0, "fees": 0.0,
                       "principal": 7884.88, "balance": 92115.12}
    assert sum(r["principal"] for r in rows) == near(100000)
    assert sum(r["interest"] for r in rows) == near(6618.55, 0.06)
    assert rows[-1]["balance"] == 0
    assert rows[-1]["payment"] == near(8884.88, 0.1)


def test_flat_rate_real_cost(fresh, lm):
    """12% flat over a year: 12,000 interest, but about 21.5% APR and 23.7% effective."""
    assert lm.flat_interest(100000, 12, 12) == Dec("12000.00")
    r = fresh.post("/api/loans/preview", {**BANK, "method": "flat"})
    assert r["loan"]["payment"] == near(9333.33)
    assert r["contract"]["interest"] == near(12000)
    assert r["loan"]["apr"] == near(21.46, 0.02)
    assert r["loan"]["ear"] == near(23.70, 0.03)


def test_yearly_cost(lm):
    exact = lm.yearly_cost(100000, 8884.88, 12)
    assert exact["apr"] == near(12, 0.01) and exact["ear"] == near(12.68, 0.01)
    assert lm.yearly_cost(12000, 1000, 12) == {"apr": 0.0, "ear": 0.0}
    assert lm.yearly_cost(1000, 1100, 1)["apr"] == near(120, 0.01)
    assert lm.yearly_cost(97000, 8884.88, 12)["apr"] > 17        # an upfront fee is a cost too


def test_compounding(lm):
    assert lm.grow(1000, 36, 12) == Dec("1425.76")               # 1.03 ** 12
    assert lm.compounded_yearly(36) == near(42.58)
    assert lm.charge_for(Dec(1000), Dec("0.03"), 2, "revolving") == Dec("60.90")
    assert lm.charge_for(Dec(1000), Dec("0.03"), 2, "reducing") == Dec("60.00")


def test_negative_amortisation(fresh):
    base = {**BANK, "kind": "card", "method": "revolving", "principal": 10000, "annual_rate": 36, "months": None}
    stuck = fresh.post("/api/loans/preview", {**base, "payment": 300})["loan"]   # exactly the interest
    assert stuck["payment_below_interest"] and stuck["never_ends"] and stuck["ends"] is None
    assert stuck["interest_left"] is None
    ok = fresh.post("/api/loans/preview", {**base, "payment": 301})["loan"]
    assert not ok["payment_below_interest"] and ok["months_left"] == 194


def test_murabaha_is_a_sale(fresh):
    body = {"kind": "murabaha", "name": "Sample sale", "principal": 50000, "profit": 10000, "months": 24,
            "start_date": "2026-11-05"}
    loan = fresh.post("/api/loans/preview", body)["loan"]
    assert loan["payment"] == 2500 and loan["owed"] == 60000 and not loan["riba"]
    assert loan["interest_left"] == near(10000)
    assert fresh.post("/api/loans/preview", {**body, "late_interest": True})["loan"]["riba"]
    assert fresh.post("/api/loans", {**body, "annual_rate": 10}, 422)["ok"] is False


def test_riba_follows_the_contract(fresh):
    assert one(fresh, add(fresh))["riba"]
    qard = {"kind": "qard", "name": "From Sample", "principal": 6000, "months": 6, "start_date": "2026-11-05"}
    free = one(fresh, fresh.post("/api/loans", qard)["id"])
    assert not free["riba"] and free["payment"] == 1000 and free["ear"] == 0
    assert "exactly" in fresh.post("/api/loans", {**qard, "payment": 1100}, 422)["error"]
    store = fresh.post("/api/loans/preview", {**qard, "kind": "consumer", "method": "free", "payment": 1100})["loan"]
    assert store["unexplained_extra"] == 600 and not store["riba"]
    # Typed payment without months: the rest is worked out, and the last one is smaller.
    r = fresh.post("/api/loans/preview", {**qard, "months": None, "payment": 2500})["loan"]
    assert r["months"] == 3 and r["owed"] == 6000


# ── DISC ─────────────────────────────────────────────────────────────────────

def test_due_counts_once_everywhere(populated):
    a = populated
    before = assert_disc_adds_up(a)
    needed = a.get("/api/next-month")
    loan_id = add(a)
    assert assert_disc_adds_up(a) == near(before - 8884.88)
    dash = a.get("/api/dashboard")
    assert dash["disc_breakdown"]["to_pay"]["loans"] == [{"id": loan_id, "name": "Sample car", "amount": 8884.88}]
    assert [f["amount"] for f in dash["overview"]["flow_out"] if f["kind"] == "loan"] == [8884.88]
    budget = a.get("/api/budget")["disc"]
    assert budget["loans"] == 8884.88
    assert budget["to_pay"] == near(dash["disc_breakdown"]["to_pay"]["total"])
    plan = a.get("/api/next-month")
    assert plan["loans_total"] == 8884.88
    assert plan["expenses_needed"] == near(needed["expenses_needed"] + 2 * 8884.88)   # short now, and next month's
    bank = a.get("/api/accounts")["banks"][0]["id"]
    rows = a.get(f"/api/paycheck/readiness?account_id={bank}")["rows"]
    assert not rows or [r["amount"] for r in rows if r["key"] == "loans"] == [8884.88]
    csv = a.raw("GET", "/api/export/dashboard").get_data(as_text=True)
    assert "Loan Payments Due (in Active Expenses),8884.88" in csv and "Loans Owed In Total,100000.0" in csv
    log = a.get("/api/disc-log")
    log = log.get("log", log.get("rows", log)) if isinstance(log, dict) else log
    top = log[0]
    assert top["entity"] == "Loan" and top["balance_after"] - top["balance_before"] == near(-8884.88)


def test_payment_then_undo(fresh):
    a = fresh
    a.bank(50000)
    bank = a.get("/api/accounts")["banks"][0]["id"]
    loan_id = add(a, account_id=bank)
    start = a.disc
    # Without touching the bank: the money is no longer waiting, the balance is the user's to update.
    p = a.post(f"/api/loans/{loan_id}/pay", {})["payment_id"]
    assert a.disc == near(start + 8884.88) and a.bank_balance() == 50000
    a.delete(f"/api/loans/payments/{p}")
    assert a.disc == start
    # Taken from the bank: DISC doesn't move, because it was already set aside.
    p = a.post(f"/api/loans/{loan_id}/pay", {"lower_bank": True})["payment_id"]
    assert a.disc == near(start) and a.bank_balance() == near(41115.12)
    loan = one(a, loan_id)
    assert loan["owed"] == 92115.12 and loan["interest_paid"] == 1000 and loan["paid_this_month"]
    assert "already paid" in a.post(f"/api/loans/{loan_id}/pay", {}, 422)["error"]
    assert a.delete(f"/api/loans/payments/{p}")["returned"] == 8884.88
    assert a.bank_balance() == 50000 and a.disc == start and one(a, loan_id)["owed"] == 100000
    assert_disc_adds_up(a)


def test_partial_payment_keeps_the_rest(fresh):
    a = fresh
    loan_id = add(a)
    a.post(f"/api/loans/{loan_id}/pay", {"amount": 5000})
    assert one(a, loan_id)["due"] == near(3884.88)
    assert a.disc == near(-3884.88)
    schedule = a.get(f"/api/loans/{loan_id}")["schedule"]
    assert schedule[0]["payment"] == near(3884.88) and schedule[0]["interest"] == 0
    a.post(f"/api/loans/{loan_id}/pay", {})
    assert one(a, loan_id)["owed"] == near(92115.12) and a.disc == 0


def test_extra_payment_saves_interest_only_where_it_can(fresh):
    a = fresh
    loan_id, flat = add(a), add(a, method="flat", name="Flat one")
    before, flat_before = one(a, loan_id), one(a, flat)
    a.post(f"/api/loans/{loan_id}/pay", {"kind": "extra", "amount": 20000})
    after = one(a, loan_id)
    assert after["owed"] == 80000 and after["due"] == 8884.88      # the month's own payment stays due
    assert after["interest_left"] < before["interest_left"] - 1000 and after["months_left"] < 12
    a.post(f"/api/loans/{flat}/pay", {"kind": "extra", "amount": 20000})
    flat_after = one(a, flat)
    assert flat_after["interest_paid"] + flat_after["interest_left"] == near(flat_before["interest_left"], 0.05)
    assert a.post(f"/api/loans/{loan_id}/pay", {"kind": "extra", "amount": 90000}, 422)


def test_months_roll_and_missed(fresh, clock):
    a = fresh
    loan_id = add(a)
    a.post(f"/api/loans/{loan_id}/pay", {})
    clock.set(2027, 2, 10)                                         # January was never recorded
    loan = one(a, loan_id)
    assert loan["missed"] == ["2027-01"] and loan["due"] == 8884.88
    assert a.disc == near(-8884.88)                                # one month in DISC, not two
    a.post(f"/api/loans/{loan_id}/pay", {"period": "2027-01"})
    assert one(a, loan_id)["missed"] == [] and a.disc == near(-8884.88)
    a.post(f"/api/loans/{loan_id}/pay", {})
    detail = a.get(f"/api/loans/{loan_id}")["loan"]
    assert detail["months_left"] == 9 and a.disc == 0
    for bad in ({"period": "2027-05"}, {"period": "2026-11"}, {"period": "x"}, {"day": "2027-03-01"}):
        a.post(f"/api/loans/{loan_id}/pay", bad, 422)


def test_whole_life_of_a_loan(fresh, clock):
    """Every month paid on time: closes on month 12 at the schedule's own total."""
    a = fresh
    loan_id = add(a)
    total = 0
    for n in range(12):
        clock.set(2026 + (11 + n) // 12, (11 + n) % 12 + 1, 10)
        total += one(a, loan_id)["due"]
        a.post(f"/api/loans/{loan_id}/pay", {})
    loan = one(a, loan_id)
    assert loan["status"] == "settled" and loan["owed"] == 0 and loan["due"] == 0
    assert total == near(106618.55, 0.06) and loan["interest_paid"] == near(6618.55, 0.06)
    assert a.disc == 0 and a.get("/api/loans")["summary"]["riba_paid"] == loan["interest_paid"]


def test_settle_early_and_undo(fresh):
    a = fresh
    a.bank(200000)
    bank = a.get("/api/accounts")["banks"][0]["id"]
    loan_id = add(a, method="flat", account_id=bank)
    start = a.disc
    look = a.post(f"/api/loans/{loan_id}/settle", {"figure": 101000, "fee": 2000, "preview": True})
    assert look["saved"] == near(112000 - 103000, 0.05) and one(a, loan_id)["status"] == "active"
    p = a.post(f"/api/loans/{loan_id}/settle", {"figure": 101000, "fee": 2000, "lower_bank": True})["payment_id"]
    loan = one(a, loan_id)
    assert loan["status"] == "settled" and loan["interest_paid"] == near(1000, 0.05) and loan["fees_paid"] == 2000
    assert a.disc == near(start + 9333.33 - 103000) and a.bank_balance() == 97000
    a.post(f"/api/loans/{loan_id}/pay", {}, 422)
    a.delete(f"/api/loans/payments/{p}")
    assert a.disc == near(start) and one(a, loan_id)["owed"] == near(112000)
    assert_disc_adds_up(a)


def test_card_balance_is_information_only(populated):
    a = populated
    before = a.disc
    loan_id = add(a, kind="card", method="revolving", name="Carried balance", principal=10000,
                  annual_rate=36, months=None, payment=1000)
    assert a.disc == before and a.get("/api/loans")["summary"]["monthly_due"] == 0
    a.post(f"/api/loans/{loan_id}/pay", {"lower_bank": True, "account_id": 1}, 422)
    a.post(f"/api/loans/{loan_id}/counting", {"on": True})
    assert a.disc == near(before - 300)                            # the month's interest, never the 1,000
    assert_disc_adds_up(a)
    a.post(f"/api/loans/{loan_id}/pay", {})
    assert a.disc == near(before) and one(a, loan_id)["owed"] == 9300
    a.post(f"/api/loans/{loan_id}/balance", {"amount": 12000})
    assert one(a, loan_id)["owed"] == 12000 and a.disc == near(before)


def test_existing_loan_part_way(fresh):
    a = fresh
    part = {"start_date": "2026-06-05", "paid_months": 5}
    loan_id = add(a, **part)
    twin = a.post("/api/loans/preview", {**BANK, **part})
    assert twin["loan"]["owed"] == one(a, loan_id)["owed"] == near(59779.18, 0.05)
    assert twin["loan"]["months_left"] == 7 and twin["contract"]["total"] == near(106618.55, 0.06)
    exact = add(a, **part, owed_now=59000, paid_this_month=True, name="Other")
    loan = one(a, exact)
    assert loan["owed"] == 59000 and loan["due"] == 0 and loan["ends"] >= "2027-06"


def test_edit_and_delete_log_disc(fresh):
    a = fresh
    loan_id = add(a)
    a.post(f"/api/loans/{loan_id}/pay", {"amount": 1000})
    a.put(f"/api/loans/{loan_id}", {**BANK, "payment": 9000, "owed_now": 100000})
    assert a.disc == near(-8000)
    a.delete(f"/api/loans/{loan_id}")
    assert a.disc == 0
    assert a.db._execute("SELECT COUNT(*) AS n FROM loan_payments", fetch="one")["n"] == 0
    a.delete(f"/api/loans/{loan_id}", 404)


def test_undo_newest_first(fresh):
    a = fresh
    loan_id = add(a)
    first = a.post(f"/api/loans/{loan_id}/pay", {})["payment_id"]
    a.post(f"/api/loans/{loan_id}/pay", {"kind": "extra", "amount": 100})
    assert "newest" in a.delete(f"/api/loans/payments/{first}", 422)["error"]


@pytest.mark.parametrize("bad", [
    {"principal": "nan"}, {"principal": "inf"}, {"principal": -5}, {"principal": 0}, {"principal": 2e9},
    {"principal": True}, {"annual_rate": 301}, {"annual_rate": 0}, {"months": 1.5}, {"months": 601},
    {"name": ""}, {"name": "x" * 81}, {"name": 5}, {"note": "x" * 501}, {"kind": "gift"}, {"kind": []},
    {"method": "sale"}, {"start_date": "2026-13-01"}, {"start_date": 5}, {"due_day": 32}, {"account_id": 99},
    {"account_id": 2}, {"owed_now": -1}, {"upfront_fee": 100000}, {"paid_months": 12},
    {"method": "flat", "payment": 100},
])
def test_bad_input_is_refused(fresh, bad):
    r = fresh.post("/api/loans", {**BANK, **bad}, 422)
    assert r["ok"] is False and r["error"] and fresh.get("/api/loans")["summary"]["loans"] == []


def test_duplicate_warning(populated):
    a = populated
    look = lambda **c: [d["where"] for d in a.post("/api/loans/preview", {**BANK, **c})["duplicates"]]   # noqa: E731
    sofa = {"kind": "consumer", "method": "free", "annual_rate": 0, "principal": 5500, "months": 10}
    assert "Installments" in look(name="Sofa finance", **sofa)
    assert look(name="Something else", lender="", **sofa) == []
    assert look(name="Rent", lender="", method="free", annual_rate=0, principal=36000, months=12)[0] == "Budget"
    person = {"kind": "qard", "method": "free", "annual_rate": 0, "principal": 450, "months": 3, "lender": "Zed"}
    assert look(name="Help", **person) == ["Debts"]


# ── plan ─────────────────────────────────────────────────────────────────────

def test_plan_orders_and_saves(fresh):
    a = fresh
    card = add(a, kind="card", method="revolving", name="Card", principal=30000, annual_rate=36, months=None, payment=1500)
    small = add(a, name="Small", principal=5000, annual_rate=10)
    qard = a.post("/api/loans", {"kind": "qard", "name": "Friend", "principal": 1000, "months": 10})["id"]
    plan = lambda q: a.get(f"/api/loans/plan?{q}")["plan"]   # noqa: E731
    order = lambda p: [o["id"] for o in p["order"]]          # noqa: E731
    p = plan("extra=1000&strategy=avalanche")
    assert order(p) == [card, small, qard]
    assert order(plan("extra=1000&strategy=snowball")) == [small, card, qard]
    assert order(plan("extra=1000&strategy=snowball&riba_first=0")) == [qard, small, card]
    assert p["months"] < p["base_months"] and p["interest_saved"] > 5000
    assert p["interest_saved"] == near(p["base_interest"] - p["interest"])
    none = plan("extra=0")
    assert p["interest"] < none["interest"] <= none["base_interest"]
    # The sum of the single projections is the baseline.
    total = sum(l["interest_left"] for l in a.get("/api/loans")["summary"]["loans"])
    assert total == near(p["base_interest"], 0.02)
    a.post("/api/loans/plan", {"extra": 750, "strategy": "snowball", "riba_first": False})
    saved = a.get("/api/loans")["plan"]
    assert (saved["extra"], saved["strategy"], saved["riba_first"]) == (750, "snowball", False)
    assert a.raw("GET", "/api/loans/plan?extra=nan").status_code == 422


def test_plan_rescues_a_never_ending_debt(fresh):
    a = fresh
    add(a, kind="card", method="revolving", name="Stuck", principal=10000, annual_rate=36, months=None, payment=250)
    s = a.get("/api/loans")["summary"]
    assert s["riba_never_ends"] and s["next_payoff"] is None
    p = a.get("/api/loans/plan?extra=500")["plan"]
    assert p["base_months"] is None and p["months"] == 18 and p["interest_saved"] is None
    assert p["next_step"]["action"] == "raise" and "300.00" in p["next_step"]["text"]


def test_next_step_and_milestones(fresh):
    a = fresh
    loan_id = add(a, method="flat")
    step = lambda: a.get("/api/loans")["plan"]["next_step"]["action"]   # noqa: E731
    assert step() == "pay"
    a.post(f"/api/loans/{loan_id}/pay", {})
    assert step() == "ask"
    a.post(f"/api/loans/{loan_id}/settle", {"figure": 90000})
    plan = a.get("/api/loans")["plan"]
    assert plan["next_step"] is None and all(m["done"] for m in plan["milestones"])


# ── contract with the other modules ──────────────────────────────────────────

def test_shared_functions(fresh, loans):
    a = fresh
    add(a)
    assert loans.month_due(a.db) == 8884.88
    s = loans.summary(a.db)
    assert s["total_owed"] == 100000 and s["monthly_due"] == 8884.88 and s["riba_paid"] == 0
    assert s["riba_total"] == near(6618.55, 0.06) and s["next_payoff"]["date"] == "2027-11"


def test_interest_goes_to_spending(fresh, monkeypatch):
    """Interest and fees only, corrected after a change, removed by undo. A stand-in for
    features.spending, so this holds whatever that module does inside."""
    kept = {}
    fake = types.ModuleType("features.spending")
    fake.record = lambda db, **f: kept.__setitem__((f["ref_kind"], f["ref_id"]), f)
    fake.remove = lambda db, kind, ref: kept.pop((kind, ref), None)
    import features
    monkeypatch.setitem(sys.modules, "features.spending", fake)
    monkeypatch.setattr(features, "spending", fake, raising=False)
    a = fresh
    loan_id = add(a, monthly_fee=50)
    p = a.post(f"/api/loans/{loan_id}/pay", {})["payment_id"]
    row = kept[("loan", p)]
    assert row["amount"] == 1050 and row["source"] == "loan" and row["direction"] == "out"
    a.put(f"/api/loans/{loan_id}", {**BANK, "annual_rate": 24, "owed_now": 100000})
    assert kept[("loan", p)]["amount"] == 2000
    a.delete(f"/api/loans/payments/{p}")
    assert kept == {}
    card = add(a, kind="card", method="revolving", name="Card", principal=1000, annual_rate=36, months=None, payment=100)
    a.post(f"/api/loans/{card}/pay", {})
    assert kept == {}                                              # the card's own charge is the spending


def test_other_users_cannot_reach_a_loan(admin, user):
    loan_id = add(admin)
    user.get(f"/api/loans/{loan_id}", 404)
    user.post(f"/api/loans/{loan_id}/pay", {}, 404)
    assert user.get("/api/loans")["summary"]["loans"] == []


def test_migration_of_an_existing_database(wfa, tmp_path):
    """A database from before this feature opens, keeps its data, and can open again."""
    import db_manager
    path = str(tmp_path / "old.db")
    db = db_manager.DatabaseManager(path)
    db.add_installment("Kept", 1200, 12, "triple_zero", start_date="2026-12-01")
    db.close()
    raw = sys.modules["vault"].connect(path)
    raw.executescript("DROP TABLE loans; DROP TABLE loan_payments;")
    raw.close()
    for _ in range(2):
        db = db_manager.DatabaseManager(path)
        assert db.get_all_installments()[0]["product"] == "Kept"
        assert db.get_discretionary_balance()["monthly_loans"] == 0
        assert db._execute("SELECT COUNT(*) AS n FROM loans", fetch="one")["n"] == 0
        db.close()


def test_page_and_religious_text(fresh):
    html = fresh.raw("GET", "/loans").get_data(as_text=True)
    assert "is haram" in html and "Dar al-Ifta" in html and "Ask a scholar you trust" in html
    notes = Path(__file__).resolve().parent.parent / "docs" / "fiqh.md"
    if not notes.exists():
        pytest.skip("the checked notes are not on this machine")
    from features import loan_texts
    source = notes.read_text(encoding="utf-8")
    for ref, link, meaning in loan_texts.AYAT:
        assert f"**[{ref}]({link})** {meaning}" in source and link in html
    for _name, _text, link in loan_texts.RULINGS:
        assert link in source
    assert loan_texts.DIFFERING_VIEW[1] in source
    assert loan_texts.ARABIC_SUMMARY in source


def test_export_cannot_run_formulas(fresh):
    loan_id = add(fresh, name="=1+1")
    fresh.post(f"/api/loans/{loan_id}/pay", {})
    assert "'=1+1" in fresh.raw("GET", "/api/export/loans").get_data(as_text=True)
