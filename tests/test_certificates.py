"""Certificates, the banks overview, the full report and the choice about the word riba. Figures are invented."""
from datetime import date, datetime

import pytest
from conftest import assert_disc_adds_up
from test_bank_sms import debit_card, move
from test_currency import accounts, rates  # noqa: F401

NEW = {"name": "Sample 3 years", "bank": "CIB", "principal": 100000, "rate": 18, "payout": "monthly", "term_months": 36,
       "started_on": "2026-01-31", "at_maturity": "withdraw"}


def add(api, **extra):
    return api.post("/api/certificates", {**NEW, **extra})["id"]


def one(api, cert_id=None):
    rows = api.get("/api/certificates")["certificates"]
    return next(c for c in rows if cert_id in (None, c["id"]))


# ── dates and interest ──

def test_a_day_the_month_does_not_have_is_the_first_of_the_next(fresh):
    add(fresh)
    c = one(fresh)
    assert (c["maturity"], c["total_interest"], len(c["payments"])) == ("2029-01-31", 54000, 36)
    assert [p["due_on"] for p in c["payments"][:4]] == ["2026-03-01", "2026-03-31", "2026-05-01", "2026-05-31"]
    assert {p["amount"] for p in c["payments"]} == {1500}
    assert c["next_payment"]["due_on"] == "2026-03-01" and c["overdue"] == 10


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
    assert add_months(date(2028, 2, 29), 12) == date(2029, 3, 1)
    assert add_months(date(2026, 12, 31), 2) == date(2027, 3, 1)
    assert add_months(date(2026, 12, 31), 6) == date(2027, 7, 1)
    assert add_months(date(2025, 3, 5), 12) == date(2026, 3, 5)
    assert add_months(date(2026, 3, 31), -1) == date(2026, 3, 1)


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
    assert (c["interest_received"], c["next_payment"]["due_on"]) == (2990, "2026-05-01")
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
    assert [c["name"] for c in cib["cards"]] == ["Credit Card"]          # its bank wasn't said: its messages come from CIB
    assert {c["name"] for c in groups[""]["cards"]} == {"Second Card"}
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


# ── interest that goes into its account by itself ──

def monthly(api, day="2026-11-11", sms=True, **extra):
    """A certificate that pays 1,500 on the 11th, into the first account. The tests' clock starts on 10 December."""
    bank = accounts(api)["Payroll"]["id"]
    if sms:
        api.put(f"/api/accounts/{bank}", {"name": "Payroll", "sms_digits": "4444"})
    api.bank(1000)
    return add(api, started_on=day, account_id=bank, term_months=12, **extra), bank


def test_without_bank_messages_it_goes_in_on_its_day(fresh, clock):
    cert, _ = monthly(fresh, sms=False)
    c = one(fresh)
    assert (c["adds_itself"], c["waits_a_day"], c["next_payment"]["due_on"]) == (True, False, "2026-12-11")
    assert fresh.disc == 1000
    clock.set(2026, 12, 11, 8)
    assert fresh.disc == 2500 and fresh.bank_balance() == 2500
    assert fresh.disc == 2500, "once"
    clock.set(2027, 2, 20)
    assert fresh.disc == 5500, "January and February, though nobody opened the app"
    c = one(fresh)
    assert (c["interest_received"], c["overdue"], [p["paid_on"] for p in c["payouts"]]) == (4500, 0, ["2026-12-11", "2027-01-11", "2027-02-11"])
    assert_disc_adds_up(fresh)
    rows = fresh.db.get_disc_log(50)
    assert all(a["balance_before"] == b["balance_after"] for a, b in zip(rows, rows[1:])), "the log stays one line"


def test_with_bank_messages_it_waits_a_day(fresh, clock):
    monthly(fresh)
    clock.set(2026, 12, 11, 8)
    c = one(fresh)
    assert fresh.disc == 1000 and c["listening"] is True and c["overdue"] == 0
    clock.set(2026, 12, 12, 8)
    assert fresh.disc == 2500 and one(fresh)["payouts"][0]["auto"] == 1


def test_what_was_due_before_it_was_added_is_never_put_in(fresh, clock):
    monthly(fresh, day="2026-08-11", sms=False)
    clock.set(2026, 12, 11)
    assert fresh.disc == 2500 and one(fresh)["overdue"] == 3


def test_the_person_can_say_no(fresh, clock):
    cert, bank = monthly(fresh, sms=False, auto_add=False)
    clock.set(2026, 12, 11)
    c = one(fresh)
    assert fresh.disc == 1000 and (c["overdue"], c["adds_itself"]) == (1, False)
    clock.set(2026, 12, 12)
    fresh.put(f"/api/certificates/{cert}", {"auto_add": True})
    assert fresh.disc == 1000, "from now on, not what was due before"
    clock.set(2027, 1, 11)
    assert fresh.disc == 2500


def test_one_taken_back_never_comes_back_by_itself(fresh, clock):
    cert, bank = monthly(fresh, sms=False)
    clock.set(2026, 12, 11)
    assert fresh.disc == 2500
    fresh.delete(f"/api/certificates/payouts/{one(fresh)['payouts'][0]['id']}")
    assert fresh.disc == 1000 and one(fresh)["overdue"] == 1
    clock.set(2026, 12, 12)
    assert fresh.disc == 1000 and one(fresh)["payouts"] == []
    fresh.post(f"/api/certificates/{cert}/payout", {"amount": 1480, "account_id": bank})
    assert fresh.disc == 2480 and one(fresh)["overdue"] == 0


def test_the_last_interest_comes_though_it_ended_the_same_day(fresh, clock):
    cert, bank = monthly(fresh)
    clock.set(2027, 11, 10)
    before = fresh.disc
    clock.set(2027, 11, 11)
    fresh.post(f"/api/certificates/{cert}/end", {"how": "withdraw", "account_id": bank})
    assert fresh.disc == before + 100000
    clock.set(2027, 11, 12)
    assert fresh.disc == before + 101500 and one(fresh)["interest_received"] == 18000


def test_interest_that_joins_the_new_certificate_never_reaches_the_account(fresh, clock):
    cert, _ = monthly(fresh, day="2026-01-11", sms=False, payout="maturity", at_maturity="renew_all")
    clock.set(2027, 1, 12)
    assert fresh.disc == 1000 and one(fresh)["overdue"] == 1
    assert fresh.post(f"/api/certificates/{cert}/end", {"how": "renew_all", "rate": 18})["id"]
    assert fresh.disc == 1000 and one(fresh, cert)["interest_received"] == 18000


# the bank's own messages

@pytest.fixture
def phone(fresh):
    """Sends a message as the person's phone does."""
    token = fresh.post("/api/bank-sms/token", {"device": "android"})["token"]

    def send(text, at):
        r = fresh.app.app.test_client().post("/api/bank-sms/ingest", json={"text": text, "sender": "CIB", "received_at": int(at.timestamp() * 1000)},
                                             headers={"Authorization": f"Bearer {token}"})
        assert r.status_code == 200, r.get_data(as_text=True)
        return r.get_json()
    return send


def test_the_banks_message_records_it_with_the_real_amount(fresh, clock, phone):
    monthly(fresh)
    clock.set(2026, 12, 11, 9)
    out = phone(move(1508.22, "credited", day="11 DEC 2026", detail="certificate interest"), datetime(2026, 12, 11, 9))
    assert out["status"] == "applied", out
    c = one(fresh)
    assert fresh.disc == 2508.22 and c["payouts"][0]["amount"] == 1508.22 and c["payments"][0]["from_message"] is True
    clock.set(2026, 12, 12)
    assert fresh.disc == 2508.22, "not a second time"
    said = fresh.delete(f"/api/certificates/payouts/{c['payouts'][0]['id']}", status=422)["error"]
    assert "Bank SMS page" in said
    msg = fresh.get("/api/bank-sms")["applied"][0]
    fresh.post(f"/api/bank-sms/{msg['id']}/undo")
    assert fresh.disc == 1000 and one(fresh)["overdue"] == 1
    clock.set(2026, 12, 13)
    assert fresh.disc == 1000, "undone, so it waits for the person"
    fresh.post(f"/api/bank-sms/{msg['id']}/apply")
    assert fresh.disc == 2508.22 and one(fresh)["overdue"] == 0


def test_a_message_that_comes_late_takes_its_place(fresh, clock, phone):
    monthly(fresh)
    clock.set(2026, 12, 12, 9)
    assert fresh.disc == 2500
    clock.set(2026, 12, 13, 9)
    phone(move(1508.22, "credited", day="13 DEC 2026", detail="certificate interest"), datetime(2026, 12, 13, 9))
    c = one(fresh)
    assert fresh.disc == 2508.22 and [p["amount"] for p in c["payouts"]] == [1508.22]
    assert_disc_adds_up(fresh)


def test_other_money_in_still_asks(fresh, clock, phone):
    monthly(fresh)
    clock.set(2026, 12, 11, 9)
    assert phone(move(1800, "credited", day="11 DEC 2026", detail="certificate interest"), datetime(2026, 12, 11, 9))["status"] == "pending"
    assert phone(move(1600, "credited", day="11 DEC 2026"), datetime(2026, 12, 11, 9, 5))["status"] == "pending", "no word about interest: the amount has to fit"
    assert fresh.disc == 1000


@pytest.mark.parametrize("day, balance, after", [
    ("2026-12-11", 2400, 2400),       # a purchase of 100 on the day itself, and the bank's balance has the interest already
    ("2026-12-11", 900, 2400),        # the bank hadn't paid yet when it said that
    ("2026-12-12", 2400, 2400),       # the day after, before anyone opened the app
])
def test_a_balance_from_the_bank_is_never_raised_again(fresh, clock, phone, day, balance, after):
    when = datetime.fromisoformat(f"{day}T12:00")
    monthly(fresh)
    clock.set(when.year, when.month, when.day)
    phone(debit_card(100, balance, at=f"{when:%d/%m/%y} 12:00", digits="4444"), when)
    assert fresh.disc == balance, "the message itself"
    clock.set(2026, 12, 13)
    assert fresh.disc == after
    c = one(fresh)
    assert c["interest_received"] == 1500 and c["overdue"] == 0


# ── the donation share, only if the person agreed ──

def test_the_donation_share_is_theirs_to_agree_to(fresh, clock):
    monthly(fresh, sms=False)
    clock.set(2026, 12, 11)
    assert fresh.disc == 2500 and fresh.get("/api/donations")["target"] == 0


def test_the_agreed_share_joins_what_is_still_to_give(fresh, clock):
    cert, _ = monthly(fresh, sms=False, donate=True)
    row = fresh.get("/api/budget")["coming"]["rows"][0]
    assert (row["amount"], row["donation"], row["net"]) == (1500, 225, 1275)
    clock.set(2026, 12, 11)
    assert fresh.disc == 2275 and fresh.get("/api/donations")["target"] == 225
    fresh.delete(f"/api/certificates/payouts/{one(fresh)['payouts'][0]['id']}")
    assert fresh.disc == 1000 and fresh.get("/api/donations")["target"] == 0


# ── the plans ──

def test_the_plans_know_what_is_coming(fresh, clock):
    before = fresh.get("/api/next-month")
    monthly(fresh)
    seen = fresh.get("/api/budget")["coming"]
    assert [(r["day"], r["amount"], r["account_name"], r["this_cycle"]) for r in seen["rows"]] == [
        ("2026-12-11", 1500, "Payroll", True), ("2027-01-11", 1500, "Payroll", False)]
    assert (seen["this_cycle"], seen["total"], seen["free_then"]) == (1500, 3000, 2500)
    assert fresh.disc == 1000, "Free to spend stays what there is now"
    assert fresh.get("/api/dashboard")["coming"] == seen
    plan = fresh.get("/api/next-month")
    assert plan["coming"] == seen
    assert plan["expenses_needed"] == before["expenses_needed"] - 1000 - 3000
    clock.set(2026, 12, 12)
    after = fresh.get("/api/next-month")
    assert after["disc"] == 2500 and after["expenses_needed"] == plan["expenses_needed"], "the plan doesn't jump when it comes"


def test_money_that_comes_back_is_shown_and_not_counted(fresh, clock):
    monthly(fresh, day="2026-01-11", past_received=True)
    seen = fresh.get("/api/budget")["coming"]
    assert [(e["day"], e["amount"], e["plan"]) for e in seen["ends"]] == [("2027-01-11", 100000, "withdraw")]
    assert seen["total"] == 3000


def test_a_savings_account_apart_does_not_raise_what_is_free(fresh, clock):
    fresh.post("/api/accounts", {"kind": "bank", "name": "Apart", "balance": 0, "is_savings": True})
    add(fresh, started_on="2026-11-11", account_id=accounts(fresh)["Apart"]["id"])
    seen = fresh.get("/api/budget")["coming"]
    assert [r["counts"] for r in seen["rows"]] == [False, False] and (seen["total"], seen["free_then"]) == (0, 0)
    clock.set(2026, 12, 11)
    assert fresh.disc == 0 and accounts(fresh)["Apart"]["balance"] == 1500


# ── this month, this year, and before it ends ──

def test_this_month_and_this_year_for_each_and_together(fresh, clock):
    first, _ = monthly(fresh, sms=False)
    second = add(fresh, started_on="2026-08-20", principal=200000, past_received=True)
    a, b = one(fresh, first), one(fresh, second)
    assert a["this_month"] == {"received": 0, "to_come": 1500, "total": 1500, "days": ["2026-12-11"]} == a["this_year"]
    assert b["this_month"]["total"] == 3000 and b["this_year"] == {"received": 9000, "to_come": 3000, "total": 12000, "days": ["2026-12-20"]}
    t = fresh.get("/api/certificates")["totals"]
    assert t["this_month"] == {"received": 0, "to_come": 4500, "total": 4500, "days": ["2026-12-11", "2026-12-20"]}
    assert (t["this_year"]["received"], t["this_year"]["total"]) == (9000, 13500)
    fresh.post(f"/api/certificates/{second}/end", {"how": "withdraw", "amount": 199000})
    t = fresh.get("/api/certificates")["totals"]["this_year"]
    assert (t["received"], t["to_come"]) == (9000, 1500), "what an ended one paid still counts, what it won't pay doesn't"


def test_the_year_stops_when_it_ends(fresh, clock):
    clock.set(2026, 12, 31)
    add(fresh, started_on="2026-06-05", term_months=9, past_received=True)
    clock.set(2027, 1, 2)
    assert one(fresh)["this_year"]["total"] == 4500                 # January, February, March


def test_a_month_before_it_ends_the_person_plans(fresh, clock):
    from features import certificates
    cert, _ = monthly(fresh, sms=False, day="2026-01-20", past_received=True, at_maturity="ask")
    clock.set(2026, 12, 19)
    assert not one(fresh)["ends_soon"]
    clock.set(2026, 12, 20)
    assert one(fresh)["ends_soon"] is True
    title = "Sample 3 years ends on 20 Jan"
    fresh.get("/api/alerts?check=1")
    said = next(x for x in fresh.get("/api/alerts")["alerts"] if x["title"] == title)
    assert "renew it, invest it, or keep it for yourself" in said["text"]
    fresh.put(f"/api/certificates/{cert}", {"at_maturity": "invest"})
    assert [c["plan"] for c in certificates.coming_up(fresh.db) if c["kind"] == "matures"] == ["invest"]


def test_it_can_go_into_the_savings_to_invest(fresh, clock):
    cert = add(fresh, term_months=6)
    fresh.post("/api/savings", {"amount": 8000})
    disc = fresh.disc
    fresh.post(f"/api/certificates/{cert}/end", {"how": "invest", "amount": 100000})
    assert fresh.get("/api/savings")["savings_balance"] == 108000 and fresh.disc == disc and one(fresh)["status"] == "ended"


def test_another_day_keeps_what_came_and_adds_nothing_twice(fresh, clock):
    cert, _ = monthly(fresh, sms=False)
    clock.set(2026, 12, 12)
    assert fresh.disc == 2500
    fresh.put(f"/api/certificates/{cert}", {"started_on": "2026-11-12"})
    c = one(fresh)
    assert fresh.disc == 2500 and [p["due_on"] for p in c["payouts"]] == ["2026-12-12"] and c["overdue"] == 0
    clock.set(2027, 1, 12)
    assert fresh.disc == 4000


def test_payments_recorded_under_the_old_rule_keep_their_place(fresh):
    from features import certificates
    cert = add(fresh, past_received=True)
    db = fresh.db
    db._execute("UPDATE certificate_payouts SET due_on = '2026-02-28' WHERE due_on = '2026-03-01'")
    assert one(fresh)["overdue"] == 1
    with db.transaction():
        certificates._first_of_the_month(db._get_connection())
    assert one(fresh, cert)["overdue"] == 0
