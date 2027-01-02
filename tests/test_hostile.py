"""Hostile input: nothing may corrupt money, break a page for good, or answer 500."""
import json
import subprocess
import sys

import pytest

from conftest import strict_json

NAN, INF = float("nan"), float("inf")
VIEWS = ["/api/dashboard", "/api/budget", "/api/next-month", "/api/cc/transactions", "/api/accounts",
         "/api/persons", "/api/installments", "/api/donations", "/api/bucketlist", "/api/savings", "/api/life",
         "/api/log/disc", "/api/log/events"]

# (id, path, valid body, money field)
MONEY = [
    ("bank balance", "/api/dashboard/payroll", {"amount": 1}, "amount"),
    ("card balance", "/api/dashboard/cc-balance", {"balance": 1}, "balance"),
    ("card charge", "/api/cc/transaction", {"amount": 1, "type": "Debit"}, "amount"),
    ("statement", "/api/cc/pay-statement", {"amount": 1}, "amount"),
    ("account balance", "/api/accounts", {"kind": "bank", "name": "X", "balance": 1}, "balance"),
    ("card limit", "/api/accounts", {"kind": "card", "name": "X", "credit_limit": 1}, "credit_limit"),
    ("budget", "/api/budget", {"amount": 1, "category": "Needs"}, "amount"),
    ("budget pay", "/api/budget/1/pay", {"amount": 1}, "amount"),
    ("next month", "/api/next-month", {"amount": 1, "category": "Needs"}, "amount"),
    ("expected income", "/api/next-month/expected", {"amount": 1}, "amount"),
    ("debt", "/api/debt-transaction", {"uid": "SAM", "type": "Gave", "amount": 1, "description": "Invented"}, "amount"),
    ("debt pay", "/api/persons/SAM/pay", {"amount": 1}, "amount"),
    ("installment total", "/api/installments", {"product": "P", "total_amount": 100, "months": 2,
                                                "plan_type": "with_fees"}, "total_amount"),
    ("installment fee", "/api/installments", {"product": "P", "total_amount": 100, "months": 2,
                                              "plan_type": "with_fees", "fee_amount": 1}, "fee_amount"),
    ("donation", "/api/donations", {"amount": 1}, "amount"),
    ("donation target", "/api/donations/target", {"target": 1}, "target"),
    ("donation month", "/api/donations/start-month", {"mode": "fixed", "target": 1}, "target"),
    ("bucket", "/api/bucketlist", {"item_name": "x", "cost": 1}, "cost"),
    ("savings", "/api/savings", {"amount": 1}, "amount"),
    ("asset", "/api/assets", {"asset_name": "x", "quantity": 1, "unit": "g", "value": 1}, "value"),
    ("backup", "/api/life/backup", {"amount": 1}, "amount"),
    ("marriage fund", "/api/marriage/settings", {"fund_balance": 1}, "fund_balance"),
]


def cases(skip=()):
    return [pytest.param(*m[1:], id=m[0]) for m in MONEY if m[0] not in skip]


def send(api, path, body, field, value):
    return api.raw("POST", path, {**body, field: value})


@pytest.mark.parametrize("path,body,field", cases())
def test_infinity_is_refused(populated, path, body, field):
    r = send(populated, path, body, field, INF)
    for view in VIEWS:
        strict_json(populated.raw("GET", view))
    assert r.status_code in (400, 422)


@pytest.mark.parametrize("path,body,field", cases())
def test_nan_is_refused(populated, path, body, field):
    r = send(populated, path, body, field, NAN)
    for view in VIEWS:
        strict_json(populated.raw("GET", view))
    assert r.status_code in (400, 422)


@pytest.mark.parametrize("path,body,field", cases())
@pytest.mark.parametrize("value", ["abc", [1]], ids=["text", "list"])
def test_text_amount_is_refused(populated, path, body, field, value):
    assert send(populated, path, body, field, value).status_code in (400, 422)


NEGATIVE_OK = {"bank balance", "card balance", "account balance"}   # overdrafts are real


@pytest.mark.parametrize("path,body,field", cases(skip=NEGATIVE_OK))
def test_negative_amount_is_refused(populated, path, body, field):
    assert send(populated, path, body, field, -50).status_code in (400, 422)


# ── required fields and types ────────────────────────────────────────────────

BAD_REQUESTS = [
    ("/api/cc/transaction", {"amount": 5}), ("/api/cc/transaction", {"type": "Debit"}),
    ("/api/budget", {"amount": 5}), ("/api/budget", {"category": "x"}),
    ("/api/budget", {"amount": 5, "category": "x", "billing_day": "x"}),
    ("/api/budget/1/pay", {"amount": None}), ("/api/budget/auto-reset-day", {"day": "x"}),
    ("/api/persons", {"uid": "ABC"}), ("/api/persons", {"full_name": " "}),
    ("/api/debt-transaction", {"uid": "NOP", "type": "Gave", "amount": 5, "description": "Invented"}),
    ("/api/debt-transaction", {"uid": "SAM", "type": "Lent", "amount": 5, "description": "Invented"}),
    ("/api/debt-transaction", {"uid": "SAM", "type": "Gave", "amount": 0, "description": "Invented"}),
    ("/api/installments", {"product": "x"}),
    ("/api/installments", {"product": "x", "total_amount": 5, "months": 0, "plan_type": "triple_zero"}),
    ("/api/installments", {"product": "x", "total_amount": 5, "months": 2, "plan_type": "nope"}),
    ("/api/installments", {"product": "x", "total_amount": 5, "months": 2, "plan_type": "triple_zero",
                           "start_date": "yesterday"}),
    ("/api/installments", {"product": "x", "total_amount": 5, "months": 2, "plan_type": "triple_zero",
                           "payment_day": 31}),
    ("/api/donations", {}), ("/api/bucketlist", {}), ("/api/savings", {}), ("/api/assets", {}),
    ("/api/accounts", {"kind": "bank", "name": 5}), ("/api/bank-sms/paste", {"text": 5}),
    ("/api/workspaces", {"name": 5}),
]


@pytest.mark.parametrize("path,body", BAD_REQUESTS, ids=lambda v: json.dumps(v) if isinstance(v, dict) else v)
def test_bad_request_gets_a_400(populated, path, body):
    assert populated.raw("POST", path, body).status_code in (400, 404, 422)


@pytest.mark.parametrize("method,path", [("PUT", "/api/budget/999"), ("POST", "/api/budget/999/check"),
                                         ("DELETE", "/api/budget/999"), ("POST", "/api/bucketlist/999/toggle"),
                                         ("POST", "/api/installments/999/settle"),
                                         ("PUT", "/api/next-month/999")])
def test_missing_row_is_404(fresh, method, path):
    assert fresh.raw(method, path, {"amount": 1, "category": "x"}).status_code == 404


@pytest.mark.parametrize("path,body,field", [
    ("/api/cc/transaction", {"amount": 5, "type": "Debit"}, "date"),
    ("/api/cc/pay-statement", {"amount": 5}, "date"),
    ("/api/debt-transaction", {"uid": "SAM", "type": "Gave", "amount": 5, "description": "Invented"}, "date"),
    ("/api/donations", {"amount": 5}, "date"),
    ("/api/installments", {"product": "x", "total_amount": 5, "months": 2, "plan_type": "triple_zero"}, "start_date"),
])
def test_invalid_date_is_refused(populated, path, body, field):
    assert send(populated, path, body, field, "2026-13-45").status_code in (400, 422)


def test_invalid_months_are_refused(fresh):
    for month in ("2026-13", "x", "2026-1"):
        fresh.put(f"/api/marriage/savings/{month}", {"amount": 1}, status=400)


# ── worse than a wrong status ────────────────────────────────────────────────

@pytest.mark.parametrize("bad", [None, [1], "x", {"200": INF}], ids=["null", "list", "text", "infinite count"])
def test_bad_cash_does_not_break_the_workspace(fresh, clock, bad):
    fresh.raw("POST", "/api/dashboard/cash", {"denominations": bad})
    fresh.get("/api/dashboard")


def test_bad_cash_can_be_corrected_the_next_day(fresh, clock):
    fresh.raw("POST", "/api/dashboard/cash", {"denominations": None})
    clock.set(2026, 12, 11)
    fresh.post("/api/dashboard/cash", {"denominations": {"200": 1}})


@pytest.mark.parametrize("bad", [{"200": -5}, {"200": 1, "abc": 1}])
def test_cash_counts_are_checked(fresh, bad):
    assert fresh.raw("POST", "/api/dashboard/cash", {"denominations": bad}).status_code in (400, 422)


def test_balance_update_needs_an_amount(populated):
    populated.raw("POST", "/api/dashboard/payroll", {"description": "no amount"})
    assert populated.bank_balance() == 20000


def test_refused_savings_keep_the_old_value(populated):
    populated.raw("POST", "/api/savings", {"amount": NAN})
    assert populated.get("/api/savings")["savings_balance"] == 8000


def test_refused_account_is_not_half_added(fresh):
    r = fresh.raw("POST", "/api/accounts", {"kind": "bank", "name": "X", "balance": NAN})
    assert r.status_code != 200 and len(fresh.get("/api/accounts")["banks"]) == 1


def test_failed_write_does_not_hold_a_lock(fresh):
    with pytest.raises(Exception):
        fresh.db._execute("INSERT INTO budget_items (category, amount) VALUES (NULL, 1)")
    assert not fresh.db._get_connection().in_transaction


def test_huge_card_plan_does_not_hang(wfa):
    """The loop the request runs, in a separate process so it can be stopped."""
    from pathlib import Path
    code = "import db_manager; db_manager.cc_last_statement_period('2026-12-01', 10**12)"
    try:
        subprocess.run([sys.executable, "-c", code], cwd=Path(wfa.__file__).parent, timeout=3,
                       capture_output=True)
    except subprocess.TimeoutExpired:
        pytest.fail("still running after 3 seconds")


def test_non_json_body_is_a_client_error(fresh):
    r = fresh.http.post("/api/budget", data="hello", content_type="text/plain")
    assert r.status_code == 415
    assert fresh.http.post("/api/budget", data="{", content_type="application/json").status_code == 400


def test_text_is_stored_as_sent(fresh):
    """Quotes and SQL in text fields are plain data."""
    text = "Robert'); DROP TABLE budget_items;-- <b>x</b> عربي"
    fresh.budget(5, text)
    assert fresh.get("/api/budget")["items"][0]["description"] == text
