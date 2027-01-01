"""Faked bank SMS: what a phone sends in is only recorded by itself when it fits the account."""
import pytest

import conftest
from test_bank_sms import ingest, newest, paste, ready  # noqa: F401  (fixture)


def debit(amount, balance, day="10/12/26", at="11:30", shop="SAMPLE SHOP"):
    return (f"تم خصم مبلغ EGP {amount} من بطاقة الخصم المباشر المنتهية بـ **5555 عند {shop} في {day} {at} "
            f"، الرصيد المتاح EGP {balance}")


def charge(amount, limit, day="10/12/26", at="11:30", shop="SAMPLE SHOP"):
    return (f"Your credit card ending with#1111 was charged for EGP {amount} at {shop} on {day} at {at}. "
            f"Card available limit is EGP {limit}.")


def instapay(amount, way="إلى", ref="4e5f6a7b", who=" من SAMY K"):
    return (f"يرجى العلم انه تم تنفيذ تحويل لحظي بمبلغ {amount} جم {way} حسابك المنتهي بـ ********4444"
            f"{who if way == 'إلى' else ''} برقم مرجعي {ref} بتاريخ 10-12-2026 17:05")


def move(amount, day="10 DEC 2026"):
    return f"Your account ending with ********4444 is debited with amount EGP {amount}DR On {day} with transfer to another account."


def waiting(api):
    return {m["id"]: m for m in api.get("/api/bank-sms")["pending"]}


def test_faked_balance_waits_and_moves_nothing(ready):
    disc = ready.disc
    assert ingest(ready, debit("50.00", "900000.00")) == "pending"
    held = newest(ready, "pending")
    assert "EGP 900,000" in held["reason"] and "EGP 9,950 was expected" in held["reason"]
    assert ready.bank_balance() == 10000 and ready.disc == disc
    ready.post(f"/api/bank-sms/{held['id']}/apply", {})       # one tap
    assert ready.bank_balance() == 900000


def test_ordinary_alerts_and_fees_still_record_themselves(ready):
    assert ingest(ready, debit("50.00", "9950.00")) == "applied"
    assert ingest(ready, debit("100.00", "9845.50", at="12:30")) == "applied"      # 4.50 no SMS stated
    assert ready.bank_balance() == 9845.5
    assert ingest(ready, debit("100.00", "8800.00", at="13:30")) == "applied"      # 945.50: still under 1,000
    assert ingest(ready, charge("1000.00", "9000.00")) == "applied"
    assert ingest(ready, charge("100.00", "8870.00", at="12:00")) == "applied"     # a 30 foreign fee
    assert ready.card()["available"] == 8870


def test_gap_is_measured_against_the_account(ready):
    ready.bank(100000)
    assert ingest(ready, debit("50.00", "91000.00")) == "applied", "9% of 100,000 can be a missed message"
    assert ingest(ready, debit("50.00", "80000.00", at="12:30")) == "pending"


def test_faked_card_limit_waits(ready):
    assert ingest(ready, charge("10.00", "9990.00")) == "applied"
    assert ingest(ready, charge("10.00", "10.00", at="12:00")) == "pending"
    assert ready.card()["available"] == 9990 and "available limit" in newest(ready, "pending")["reason"]


def test_large_amount_without_a_figure(ready):
    disc = ready.disc
    assert ingest(ready, instapay("500000.00")) == "pending"
    assert ready.disc == disc and "unusually large" in newest(ready, "pending")["reason"]
    assert ingest(ready, move("9000.00")) == "applied", "less than the account has"
    assert ingest(ready, move("9001.00")) == "pending"


def test_large_is_relative_to_history_and_a_held_one_stays_held(ready):
    ready.bank(200000)
    for i in range(5):
        assert ingest(ready, move(f"{2000 - i}.00")) == "applied"
    assert ingest(ready, move("7000.00")) == "pending", "over 3 x 2,000"
    fake = newest(ready, "pending")["id"]
    for i, amount in enumerate(("5000.00", "6000.00")):
        assert ingest(ready, move(amount)) == "applied"
    ready.post("/api/bank-sms/ignore-older")
    assert fake in waiting(ready), "later payments must not make it look ordinary"


def test_future_date_waits(ready):
    assert ingest(ready, debit("50.00", "9950.00", day="10/12/30")) == "pending"
    assert "future" in newest(ready, "pending")["reason"]
    assert ingest(ready, debit("60.00", "9940.00")) == "applied"
    assert ready.bank_balance() == 9940, "a figure from the future would have hidden this one"


def test_late_sms_explains_a_held_one(ready):
    """A charge's figure already counts a payment whose SMS comes a minute later."""
    assert ingest(ready, charge("6000.00", "4000.00")) == "applied"
    assert ingest(ready, charge("100.00", "8900.00", at="12:00")) == "pending"     # +5,000 nobody explained yet
    assert ingest(ready, "تم سداد مبلغ 5000.00 جم فى بطاقتكم الائتمانية المنتهية بـ 1111 بتاريخ 10-12-26") == "applied"
    assert not waiting(ready) and ready.card()["available"] == 8900


def test_one_tap_clears_the_ones_behind_it(ready):
    """Money the app didn't know about: the user confirms once, not once per message."""
    assert ingest(ready, debit("50.00", "29950.00")) == "pending"
    first = newest(ready, "pending")["id"]
    assert ingest(ready, debit("100.00", "29850.00", at="12:30")) == "pending"
    ready.post(f"/api/bank-sms/{first}/apply", {})
    assert not waiting(ready) and ready.bank_balance() == 29850


def test_switch_paste_and_first_figure(ready):
    assert ready.get("/api/bank-sms")["hold_unusual"] is True
    paste(ready, debit("50.00", "50000.00"))
    assert ready.bank_balance() == 50000, "the user has just looked at a paste"
    ready.post("/api/bank-sms/reader", {"hold_unusual": False})
    assert ready.get("/api/bank-sms")["hold_unusual"] is False
    assert ingest(ready, debit("50.00", "900.00", at="12:30")) == "applied"


def test_first_figure_of_a_new_account(fresh):
    a = fresh
    a.post("/api/accounts", {"kind": "bank", "name": "New", "sms_digits": "5555"})
    a.token = a.post("/api/bank-sms/token")["token"]
    assert ingest(a, debit("50.00", "31000.00")) == "applied"


def test_summary_says_it_looks_unusual(ready):
    r = ready.app.app.test_client().post("/api/bank-sms/ingest", json={"text": debit("50.00", "900000.00")},
                                         headers={"Authorization": f"Bearer {ready.token}"})
    assert "looks unusual" in conftest.strict_json(r)["summary"]


# ── odd input found while attacking the routes ──

@pytest.mark.parametrize("path,body", [
    ("/api/bank-sms/1/apply", {"account_id": "x"}), ("/api/bank-sms/1/apply", {"account_id": 2 ** 70}),
    ("/api/bank-sms/1/reading", {"kind": []}), ("/api/account/theme", {"theme": [1]}),
    ("/api/account/theme", 5), ("/api/account/nav", "x"), ("/api/budget", {"amount": 1, "category": "\ud800"}),
    ("/api/paycheck/apply", {"run_id": 1e308}),
])
def test_odd_bodies_are_refused_not_a_crash(ready, path, body):
    paste(ready, charge("10.00", "9990.00"))
    assert ready.raw("POST", path, body).status_code in (400, 404, 409, 422)


def test_odd_urls_and_nesting(ready):
    for month in ("9999-12", "0001-01"):
        assert ready.raw("GET", f"/api/spending?month={month}").status_code == 400 or \
            ready.raw("GET", f"/api/spending?month={month}").status_code == 422
    assert ready.raw("DELETE", f"/api/budget/{10 ** 30}").status_code in (400, 404)
    r = ready.http.post("/api/budget", data="[" * 100000, content_type="application/json")
    assert r.status_code == 400


def test_full_database_takes_nothing_new(ready, monkeypatch, wfa):
    row = ready.budget(10)
    monkeypatch.setattr(wfa.accounts_auth, "MAX_DATABASE", 1000)
    assert ready.raw("POST", "/api/budget", {"amount": 1, "category": "Needs"}).status_code == 413
    assert ready.raw("DELETE", f"/api/budget/{row}").status_code == 200


def test_deleted_text_is_wiped_from_the_file(ready):
    ready.post("/api/persons", {"uid": "DEL", "full_name": "Wiped-Name-Xyz"})
    ready.delete("/api/persons/DEL")
    ready.db._execute("DELETE FROM event_log")
    with open(ready.db.db_path, "rb") as fh:
        assert b"Wiped-Name-Xyz" not in fh.read()
