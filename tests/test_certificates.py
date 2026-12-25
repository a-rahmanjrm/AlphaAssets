"""Certificates, the banks overview, the full report and the choice about the word riba. Figures are invented."""
from datetime import date

import pytest
from conftest import assert_disc_adds_up
from test_currency import accounts, rates  # noqa: F401

NEW = {"name": "Sample 3 years", "bank": "CIB", "principal": 100000, "rate": 18, "payout": "monthly", "term_months": 36,
       "started_on": "2026-01-31", "at_maturity": "withdraw"}


def add(api, **extra):
    return api.post("/api/certificates", {**NEW, **extra})["id"]


def one(api, cert_id=None):
    rows = api.get("/api/certificates")["certificates"]
    return next(c for c in rows if cert_id in (None, c["id"]))


# ── dates and interest ──

def test_month_ends_and_equal_parts(fresh):
    add(fresh)
    c = one(fresh)
    assert (c["maturity"], c["total_interest"], len(c["payments"])) == ("2029-01-31", 54000, 36)
    assert [p["due_on"] for p in c["payments"][:4]] == ["2026-02-28", "2026-03-31", "2026-04-30", "2026-05-31"]
    assert {p["amount"] for p in c["payments"]} == {1500}
    assert c["next_payment"]["due_on"] == "2026-02-28" and c["overdue"] == 10


@pytest.mark.parametrize("payout, count", [("monthly", 7), ("quarterly", 3), ("semiannual", 2), ("annual", 1), ("maturity", 1)])
def test_the_parts_add_up_to_the_whole(fresh, payout, count):
    add(fresh, principal=1000.01, rate=17.35, term_months=7, payout=payout)
    c = one(fresh)
    assert len(c["payments"]) == count and c["payments"][-1]["due_on"] == c["maturity"] == "2026-08-31"
    assert round(sum(p["amount"] for p in c["payments"]), 2) == c["total_interest"] == pytest.approx(1000.01 * .1735 * 7 / 12, abs=.01)


def test_a_rate_that_falls_every_year(fresh):
    add(fresh, rates=[27, 22, 17], payout="annual")
    c = one(fresh)
    assert [p["amount"] for p in c["payments"]] == [27000, 22000, 17000] and c["rate_now"] == 27
    fresh.post("/api/certificates", {**NEW, "rates": [27, 22]}, status=422)


def test_leap_day():
    from features.certificates import add_months
    assert add_months(date(2028, 2, 29), 12) == date(2029, 2, 28)
    assert add_months(date(2026, 12, 31), 2) == date(2027, 2, 28)


@pytest.mark.parametrize("wrong", [{"principal": 0}, {"principal": "a"}, {"rate": -1}, {"rate": 101}, {"term_months": 0}, {"term_months": 1.5},
                                   {"term_months": True}, {"payout": "weekly"}, {"started_on": "31/1/2026"}, {"currency": "XXX"},
                                   {"account_id": 999}, {"at_maturity": "spend"}, {"name": "x" * 81}])
def test_what_makes_no_sense_is_refused(fresh, wrong):
    fresh.post("/api/certificates", {**NEW, **wrong}, status=422)
    assert fresh.get("/api/certificates")["certificates"] == []


def test_a_preview_saves_nothing(fresh):
    assert fresh.post("/api/certificates", {**NEW, "preview": True})["preview"]["total_interest"] == 54000
    assert fresh.get("/api/certificates")["certificates"] == []


# ── money ──

def test_it_is_kept_out_of_free_to_spend(fresh):
    fresh.bank(1000)
    add(fresh)
    assert assert_disc_adds_up(fresh) == 1000
    dash = fresh.get("/api/dashboard")
    assert (dash["certificates"], dash["assets"]) == (100000, 100000)


def test_interest_raises_a_balance_only_when_asked_and_undo_takes_it_back(fresh):
    fresh.bank(1000)
    bank = accounts(fresh)["Payroll"]["id"]
    cert = add(fresh)
    fresh.post(f"/api/certificates/{cert}/payout", {})
    assert fresh.disc == 1000
    fresh.post(f"/api/certificates/{cert}/payout", {"amount": 1490, "account_id": bank})
    assert fresh.disc == 2490
    c = one(fresh)
    assert (c["interest_received"], c["next_payment"]["due_on"]) == (2990, "2026-04-30")
    fresh.post(f"/api/certificates/{cert}/payout", {"due_on": "2026-03-31"}, status=422)
    fresh.delete(f"/api/certificates/payouts/{c['payouts'][-1]['id']}")
    assert fresh.disc == 1000 and one(fresh)["interest_received"] == 1500


def test_it_ends_and_the_money_comes_back(fresh):
    fresh.bank(1000)
    bank = accounts(fresh)["Payroll"]["id"]
    cert = add(fresh, term_months=6)
    assert one(fresh)["matured"] is True
    fresh.post(f"/api/certificates/{cert}/end", {"how": "withdraw", "amount": 100000, "account_id": bank})
    assert fresh.disc == 101000 and one(fresh)["status"] == "ended"
    assert fresh.get("/api/certificates")["totals"]["count"] == 0
    fresh.post(f"/api/certificates/{cert}/end", {"how": "withdraw"}, status=422)


def test_it_renews_from_the_day_it_ended(fresh):
    cert = add(fresh, term_months=6, payout="maturity", rate=20)
    new = fresh.post(f"/api/certificates/{cert}/end", {"how": "renew_all", "rate": 15})["id"]
    c = one(fresh, new)
    assert (c["principal"], c["started_on"], c["rates"], c["renewed_from"]) == (110000, "2026-07-31", [15], cert)
    assert one(fresh, cert)["status"] == "renewed"
    running = add(fresh)
    fresh.post(f"/api/certificates/{running}/end", {"how": "renew_principal"}, status=422)     # not over yet


def test_a_certificate_in_dollars(fresh, rates):  # noqa: F811
    bank = accounts(fresh)["Payroll"]["id"]
    cert = add(fresh, currency="USD", principal=1000)
    assert fresh.get("/api/certificates")["totals"]["principal"] == 50000
    said = fresh.post(f"/api/certificates/{cert}/payout", {"account_id": bank}, status=422)["error"]
    assert "is in EGP" in said and one(fresh)["payouts"] == []


def test_reminders(fresh):
    cert = add(fresh, term_months=6)
    fresh.get("/api/alerts?check=1")
    titles = [x["title"] for x in fresh.get("/api/alerts")["alerts"]] if "alerts" in fresh.get("/api/alerts") else None
    from features import certificates
    assert [c["kind"] for c in certificates.coming_up(fresh.db)] == ["matured"]
    assert titles is None or "Sample 3 years has ended" in titles
    fresh.delete(f"/api/certificates/{cert}")
    assert certificates.coming_up(fresh.db) == []


# ── the banks overview and the full report ──

def test_everything_with_each_bank(populated, rates):  # noqa: F811
    a = populated
    payroll = accounts(a)["Payroll"]
    a.put(f"/api/accounts/{payroll['id']}", {"name": "Payroll", "bank_code": "cib", "account_number": "1000 2000", "hotline": "19666"})
    add(a)
    seen = a.get("/api/overview/banks")
    groups = {g["name"]: g for g in seen["banks"]}
    cib = groups["CIB"]
    assert cib["hotline"] == "19666" and [x["account_number"] for x in cib["accounts"]] == ["1000 2000"]
    assert cib["accounts"][0]["debit_cards"] == ["4444", "5555"]
    assert [c["name"] for c in cib["certificates"]] == ["Sample 3 years"]
    assert {c["name"] for c in groups[""]["cards"]} == {"Credit Card", "Second Card"}
    t = seen["totals"]
    assert t["certificates"] == 100000 and t["have"] == t["accounts"] + t["savings"] + t["certificates"]
    assert t["owe"] == t["cards_owed"] + t["loans_owed"]


def test_the_full_report_agrees_with_every_page(populated):
    a = populated
    add(a)
    r = a.get("/api/report/full")
    dash = a.get("/api/dashboard")
    assert r["free"] == dash["disc"] and r["cash"]["cash"] == dash["cash"]
    assert r["people"]["owe_me_total"] == dash["overview"]["people"]["owed_to_me"]
    assert r["people"]["i_owe_total"] == dash["overview"]["people"]["i_owe"]
    assert r["bills"]["left"] == dash["overview"]["budget"]["unpaid"]
    assert r["bills"]["paid"] + r["bills"]["left"] == pytest.approx(r["bills"]["total"])
    assert r["donation"] == {"target": 1000, "given": 250, "left": 750}
    phone = next(p for p in r["installments"]["rows"] if p["name"] == "Sample Phone")
    assert phone["paid"] + phone["left"] == phone["original"] and phone["months_paid"] + phone["months_left"] == phone["months"]
    assert {c["name"]: c["available"] for c in r["cards"]["rows"]} == {c["name"]: round(c["available"], 2) for c in dash["cards"]}
    assert r["net"] == round(r["have"] - r["owe"], 2)


def test_an_empty_database_has_a_report_too(fresh):
    r = fresh.get("/api/report/full")
    assert (r["have"], r["owe"], r["net"], r["bills"]["count"]) == (0, 0, 0, 0)
    assert fresh.get("/api/overview/banks")["banks"] == []


@pytest.mark.parametrize("page", ["/certificates", "/banks", "/full-report"])
def test_the_pages_open(fresh, page):
    assert fresh.http.get(page).status_code == 200


def test_interest_from_before_it_was_added(fresh):
    disc = fresh.disc
    c = one(fresh, add(fresh, past_received=True))
    assert (c["interest_received"], c["overdue"], c["next_payment"]["due_on"]) == (15000, 0, "2026-12-31")
    assert [p["paid"] for p in c["payments"][:11]] == [True] * 10 + [False]
    other = add(fresh)
    assert fresh.post(f"/api/certificates/{other}/payout", {"all_due": True})["recorded"] == 10
    assert one(fresh, other)["overdue"] == 0
    fresh.post(f"/api/certificates/{other}/payout", {"all_due": True}, status=422)
    assert fresh.disc == disc, "no balance moves"


def test_a_loan_from_a_person_is_no_banks(fresh):
    fresh.post("/api/loans", {"kind": "qard", "name": "Sample uncle", "lender": "Uncle", "method": "free", "principal": 1200,
                              "months": 12, "start_date": "2026-09-01", "due_day": 20})
    assert fresh.get("/api/overview/banks")["banks"] == []
    r = fresh.get("/api/report/full")
    assert (r["bank_debts"]["total"], r["people"]["i_owe_total"], r["owe"]) == (0, 1200, 1200)
    assert r["people"]["i_owe"] == [{"uid": None, "name": "Sample uncle", "balance": 1200}]


# ── the word riba is the person's own choice ──

LOAN = {"name": "Sample loan", "kind": "bank", "method": "reducing", "principal": 12000, "annual_rate": 24, "months": 12,
        "start_date": "2026-09-01", "due_day": 5}


def test_riba_is_said_only_to_who_sees_it_so(fresh):
    fresh.post("/api/loans", LOAN)
    before = fresh.get("/api/loans")
    assert before["summary"]["loans"][0]["riba"] is True and before["summary"]["riba_view"] is True
    assert "riba" in fresh.http.get("/loans").get_data(as_text=True).lower()
    fresh.post("/api/account/riba-view", {"enabled": "no"}, status=400)
    fresh.post("/api/account/riba-view", {"enabled": False})
    try:
        after = fresh.get("/api/loans")
        loan = after["summary"]["loans"][0]
        assert (loan["riba"], loan["interest"], after["summary"]["riba_view"]) == (False, True, False)
        for key in ("total_owed", "riba_total", "riba_owed"):
            assert after["summary"][key] == before["summary"][key], "the figures never change"
        assert not [m for m in after["plan"]["milestones"] if "riba" in m["name"]]
        assert fresh.get("/api/certificates")["about"] is None
        for page in ("/loans", "/certificates", "/reports", "/accounts", "/credit-card", "/dashboard"):
            text = fresh.http.get(page).get_data(as_text=True)
            assert "ربا" not in text and "riba is haram" not in text, page
    finally:
        fresh.app.auth._execute("UPDATE users SET riba_view = NULL")
