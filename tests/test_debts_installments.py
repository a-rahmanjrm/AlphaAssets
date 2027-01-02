"""People and debts, and installments paid straight from the bank."""
import pytest

from conftest import assert_disc_adds_up


def person(api, uid="SAM", name="Sample Person"):
    api.post("/api/persons", {"uid": uid, "full_name": name})


def balance(api, uid="SAM"):
    return api.get(f"/api/persons/{uid}")["person"]["balance"]


def debt(api, kind, amount, uid="SAM"):
    api.post("/api/debt-transaction", {"uid": uid, "type": kind, "amount": amount, "description": "Invented"})


def test_ledger_pay_settle(fresh):
    person(fresh)
    debt(fresh, "Gave", 1000)
    debt(fresh, "Got", 300)
    assert balance(fresh) == 700 == fresh.disc
    fresh.post("/api/persons/SAM/pay", {"amount": 200})
    assert balance(fresh) == 500
    fresh.post("/api/persons/SAM/pay", {"amount": 500.01}, status=400)
    fresh.post("/api/persons/SAM/settle")
    assert balance(fresh) == 0
    fresh.post("/api/persons/SAM/settle", status=400)


def test_paying_what_i_owe(fresh):
    person(fresh)
    debt(fresh, "Got", 400)
    fresh.post("/api/persons/sam/pay", {"amount": 150})
    assert balance(fresh) == -250 == fresh.disc


def test_delete_transaction_and_person(fresh):
    person(fresh)
    debt(fresh, "Gave", 1000)
    debt(fresh, "Gave", 50)
    row = fresh.get("/api/persons/SAM/transactions")["transactions"][0]
    fresh.delete(f"/api/debt-transaction/{row['id']}")
    assert balance(fresh) == 1000
    fresh.delete("/api/persons/SAM")
    assert fresh.disc == 0
    fresh.get("/api/persons/SAM", status=404)


def test_archived_person_still_counts_in_disc(fresh):
    person(fresh)
    debt(fresh, "Gave", 90)
    fresh.post("/api/persons/SAM/archive", {"archived": True})
    assert fresh.get("/api/persons") == [] and len(fresh.get("/api/persons?include_archived=1")) == 1
    assert assert_disc_adds_up(fresh) == 90
    fresh.post("/api/persons/SAM/archive", {"archived": "yes"}, status=400)


def test_uid_rules(fresh):
    person(fresh)
    for uid in ("SAM", "AB", "ABCD"):
        fresh.post("/api/persons", {"uid": uid, "full_name": "x"}, status=400)


def test_uid_with_slash(fresh):
    r = fresh.raw("POST", "/api/persons", {"uid": "A/B", "full_name": "x"})
    assert r.status_code == 400 or fresh.raw("DELETE", "/api/persons/A%2FB").status_code == 200


# ── direct installments ──────────────────────────────────────────────────────

def sofa(api, **extra):
    api.post("/api/installments", {"product": "Sofa", "total_amount": 5000, "months": 10,
                                   "plan_type": "with_fees", "fee_amount": 500,
                                   "start_date": "2026-11-15", **extra})
    return api.get("/api/installments")[0]


def test_add_and_pay_month(fresh):
    i = sofa(fresh)
    assert (i["monthly_amount"], i["end_date"], i["remaining_months"]) == (550, "2027-09-15", 10)
    assert fresh.disc == -550
    assert fresh.post(f"/api/installments/{i['id']}/pay-month")["recorded"] is True
    assert fresh.post(f"/api/installments/{i['id']}/pay-month")["recorded"] is False
    assert fresh.disc == 0
    fresh.post(f"/api/installments/{i['id']}/unpay-month")
    assert fresh.disc == -550
    fresh.post(f"/api/installments/{i['id']}/unpay-month", status=400)


def test_next_month_counts_again(fresh, clock):
    i = sofa(fresh)
    fresh.post(f"/api/installments/{i['id']}/pay-month")
    clock.set(2027, 1, 3)
    assert fresh.disc == -550


def test_last_month_settles_and_undo_reopens(fresh):
    i = sofa(fresh, months_paid_advance=9)
    fresh.post(f"/api/installments/{i['id']}/pay-month")
    assert fresh.get("/api/installments")[0]["status"] == "settled"
    fresh.post(f"/api/installments/{i['id']}/unpay-month")
    row = fresh.get("/api/installments")[0]
    assert (row["status"], row["remaining_months"]) == ("active", 1)


def test_note_settle_delete(fresh):
    i = sofa(fresh)["id"]
    assert fresh.post(f"/api/installments/{i}/note", {"note": "  hi "})["note"] == "hi"
    fresh.post(f"/api/installments/{i}/note", {"note": 5}, status=400)
    fresh.post(f"/api/installments/{i}/note", {"note": "x" * 2001}, status=400)
    fresh.post(f"/api/installments/{i}/settle")
    assert fresh.disc == 0
    fresh.delete(f"/api/installments/{i}")
    assert fresh.get("/api/installments") == []
    fresh.post(f"/api/installments/{i}/pay-month", status=404)


def test_overdue_months_still_count(fresh, clock):
    i = sofa(fresh, months=2, start_date="2026-11-15", fee_amount=0)    # 2 × 2500, ends 15 January
    fresh.post(f"/api/installments/{i['id']}/pay-month")
    clock.set(2027, 1, 20)                                               # the second one was missed
    assert fresh.get("/api/installments")[0]["remaining_months"] == 1
    assert fresh.disc == -2500


@pytest.mark.xfail(strict=True, reason="F-06, waiting for the owner: DISC counts one missed month, not each one")
def test_two_missed_months_count_twice(fresh, clock):
    i = sofa(fresh)
    fresh.post(f"/api/installments/{i['id']}/pay-month")                 # December
    clock.set(2027, 2, 10)                                               # January and February unpaid
    assert fresh.disc == -1100


def test_too_many_months_paid_ahead(fresh):
    assert fresh.raw("POST", "/api/installments", {
        "product": "x", "total_amount": 100, "months": 2, "plan_type": "triple_zero",
        "months_paid_advance": 5}).status_code in (400, 422)


def test_a_debt_says_what_it_is_for(fresh):
    debt = {"name": "Sample Person", "type": "Gave", "amount": 100}
    for empty in ({}, {"description": ""}, {"description": "   "}):
        assert fresh.post("/api/debt-transaction", {**debt, **empty}, status=400)["error"] == "Write what it is for"
    assert fresh.get("/api/persons?include_archived=1") == []             # and no new person without a debt
    uid = fresh.post("/api/debt-transaction", {**debt, "description": "Concert ticket"})["uid"]
    assert [t["description"] for t in fresh.get(f"/api/persons/{uid}/transactions")["transactions"]] == ["Concert ticket"]
