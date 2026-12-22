"""Banks: catalog, account form, below-minimum warning, fee calendar, card costs, SMS senders."""
import json

import pytest

from conftest import assert_disc_adds_up


@pytest.fixture
def banks(wfa, clock, monkeypatch):
    import datetime as dt
    from features import banks as module

    class FakeDate(dt.date):
        @classmethod
        def today(cls):
            return clock.now.date()
    monkeypatch.setattr(module, "date", FakeDate)
    return module


def add(api, kind="bank", **extra):
    body = {"kind": kind, "name": "Sample", "balance": 1000, **extra}
    if kind == "card":
        body = {"credit_limit": 20000, "cutoff_day": 20, **body}
    return api.post("/api/accounts", body)["id"]


def get(api, account_id):
    data = api.get("/api/accounts")
    return next(a for a in data["banks"] + data["cards"] if a["id"] == account_id)


def fee(api, key):
    return next(f for f in api.get("/api/bank-fees")["expected"] if f["fee_key"] == key)


def ref(f, **extra):
    return {k: f[k] for k in ("account_id", "fee_key", "period")} | extra


# ── catalog ──

def test_every_figure_has_a_source_a_date_and_a_scope(banks):
    for bank in banks.catalog()["banks"]:
        for field, options in bank["figures"].items():
            for o in options:
                assert o["source_url"].startswith("https://"), (bank["code"], field)
                assert o["as_of"][:2] == "20" and o["confidence"]
                if field in banks.FIELDS:
                    assert o["products"]
            seen = [(p, o["tier"]) for o in options for p in o["products"] or [None]]
            assert len(seen) == len(set(seen)), (bank["code"], field, "two figures for one case")
            if field in banks.FIELDS:
                assert {o["unit"] for o in options} <= set(banks.FIELDS[field]["units"])


def test_builder_drops_unsourced_and_silly_figures():
    import importlib.util
    from pathlib import Path
    path = Path(__file__).resolve().parent.parent / "data" / "build_banks.py"
    spec = importlib.util.spec_from_file_location("build_banks", path)
    build = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(build)
    good = {"value": 3, "unit": "percent", "source_url": "https://x.test/a", "as_of": "2026-01", "confidence": "official"}
    bank = {"key": "x", "name_en": "X", "name_ar": "س", "type": "conventional", "sms_senders": ["X"], "sms_senders_source": None,
            "foreign_transaction_fee": good, "late_payment_fee": {**good, "unit": "EGP", "source_url": None},
            "monthly_interest": {**good, "unit": "percent/month", "value": 45}, "grace_days": {**good, "unit": "days", "as_of": ""}}
    out, dropped = build.clean({"_meta": {"created": "2026-12-22", "country": "EG", "currency": "EGP"}, "banks": [bank]})
    assert list(out["banks"][0]["figures"]) == ["foreign_transaction_fee"]
    assert out["banks"][0]["sms_senders"] == []
    assert len(dropped) == 3


def test_prefill_never_guesses(banks):
    assert banks.published("banque_du_caire", "savings")["minimum_balance"]["value"] == 5000
    assert banks.published("banque_du_caire", "current")["minimum_balance"]["value"] == 3000
    assert banks.published("banque_du_caire", "payroll") == {}
    assert "credit_card_annual_fee" not in banks.published("banque_du_caire", "credit_card")   # depends on the tier
    assert banks.published("banque_du_caire", "credit_card", "Gold")["credit_card_annual_fee"]["value"] == 300
    assert banks.published("banque_du_caire", "islamic_card") == {}
    assert banks.published("cib", "current") == {}
    assert "minimum_balance" not in banks.published("credit_agricole_eg", "current")           # an opening minimum
    assert "minimum_balance" not in banks.published("fabmisr", "current")
    assert banks.published("fabmisr", "credit_card")["minimum_payment_floor"]["value"] == 50


def test_api_lists_banks_without_instapay(admin):
    r = admin.get("/api/banks")
    codes = {b["code"] for b in r["banks"]}
    assert "cib" in codes and "instapay" not in codes
    t = admin.get("/api/banks/terms?bank=banque_du_caire&kind=card&product=credit_card")
    assert "Gold" in t["tiers"] and "credit_card_annual_fee" in t["by_tier"]
    assert admin.get("/api/banks/terms?bank=faisal_islamic&kind=card")["products"] == ["islamic_card"]
    admin.get("/api/banks/terms?bank=cib&kind=oops", status=400)


# ── the account form ──

def test_source_comes_from_the_catalog_not_the_form(admin):
    a = get(admin, add(admin, bank_code="alexbank", product_type="current", terms={
        "minimum_balance": {"value": 1000, "unit": "EGP", "source_url": "https://evil.test", "origin": "bank"},
        "account_fee": {"value": 61, "unit": "EGP/month", "origin": "bank"}}))
    assert a["figures"]["minimum_balance"]["source_url"].startswith("https://www.alexbank.com/")
    assert a["figures"]["account_fee"] == {"value": 61, "unit": "EGP/month", "origin": "user"}
    assert a["min_balance"] == 1000 and a["bank"]["short"] == "ALEX" and not a["ask_bank"]


def test_missing_bank_fields_mean_unchanged(admin):
    i = add(admin, "card", bank_code="fabmisr", product_type="credit_card", tier="Platinum", annual_fee_month=3,
            sms_digits="1234", terms={"monthly_interest": {"value": 4.39, "unit": "percent/month"}})
    before = get(admin, i)
    admin.put(f"/api/accounts/{i}", {"name": "Sample", "credit_limit": 20000, "cutoff_day": 7})
    after = get(admin, i)
    for k in ("bank_code", "product_type", "tier", "figures", "annual_fee_month", "sms_digits"):
        assert after[k] == before[k]
    assert after["cutoff_day"] == 7
    admin.put(f"/api/accounts/{i}", {"name": "Sample", "credit_limit": 20000, "terms": {"grace_days": {"value": 40}}})
    figures = get(admin, i)["figures"]
    assert figures["grace_days"]["value"] == 40 and figures["monthly_interest"]["value"] == 4.39
    admin.put(f"/api/accounts/{i}", {"name": "Sample", "terms": {"grace_days": None}})
    assert "grace_days" not in get(admin, i)["figures"]


def test_changing_bank_drops_the_old_banks_figures_only(admin):
    i = add(admin, bank_code="alexbank", product_type="current",
            terms={"minimum_balance": {"value": 1000}, "below_minimum_fee": {"value": 33}})
    admin.put(f"/api/accounts/{i}", {"name": "Sample", "bank_code": "cib"})
    a = get(admin, i)
    assert a["figures"] == {"below_minimum_fee": {"value": 33, "unit": "EGP/month", "origin": "user"}}
    assert a["min_balance"] is None


@pytest.mark.parametrize("bad", [
    {"bank_code": "nope"}, {"bank_code": "instapay"}, {"bank_code": "cib", "product_type": "credit_card"},
    {"bank_code": "cib", "product_type": "current", "tier": "Gold"}, {"terms": []},
    {"terms": {"minimum_balance": {"value": -1}}}, {"terms": {"minimum_balance": {"value": "NaN"}}},
    {"terms": {"minimum_balance": {"value": "inf"}}}, {"terms": {"minimum_balance": {"value": True}}},
    {"terms": {"minimum_balance": {"value": 5, "unit": "USD"}}}, {"terms": {"monthly_interest": {"value": 5}}},
    {"terms": {"made_up": {"value": 5}}}, {"annual_fee_month": 13}, {"sms_sender": "01012345678"},
    {"sms_sender": "<b>x</b>"}, {"balance": "nan"},
])
def test_bad_bank_fields_are_refused_and_nothing_is_saved(admin, bad):
    before = len(admin.get("/api/accounts")["banks"])
    admin.post("/api/accounts", {"kind": "bank", "name": "Bad", "balance": 1, **bad}, status=400)
    assert len(admin.get("/api/accounts")["banks"]) == before


def test_existing_accounts_are_asked_until_answered(admin):
    a = admin.get("/api/accounts")["banks"][0]
    assert a["ask_bank"] and a["bank"] is None
    admin.put(f"/api/accounts/{a['id']}", {"name": a["name"], "bank_code": ""})
    assert not get(admin, a["id"])["ask_bank"]


def test_riba_note_only_on_conventional_savings(admin):
    note = lambda **k: get(admin, add(admin, **k))["savings_note"]   # noqa: E731
    text = note(bank_code="nbe", product_type="savings")["text"]
    assert "riba" in text and "Dar al-Ifta" in text
    assert note(bank_code="nbe", product_type="current") is None
    assert note(bank_code="faisal_islamic", product_type="savings") is None


# ── below the minimum ──

def test_below_minimum_warns_with_the_fee(admin):
    i = add(admin, balance=900, bank_code="alexbank", product_type="current",
            terms={"minimum_balance": {"value": 1000}, "below_minimum_fee": {"value": 100}})
    low = get(admin, i)["below_min"]
    assert low["short_by"] == 100 and low["fee"] == 100 and "100.00 a month" in low["text"]
    admin.bank(1000, account_id=i)
    assert get(admin, i)["below_min"] is None


def test_below_minimum_without_a_known_fee_says_so(admin):
    i = add(admin, balance=900, bank_code="other", product_type="current", terms={"minimum_balance": {"value": 1000}})
    low = get(admin, i)["below_min"]
    assert low["fee"] is None and "contract" in low["text"]


# ── fee calendar ──

def test_quarterly_fee_through_the_budget_and_back(admin, banks):
    i = add(admin, balance=5000, bank_code="banque_du_caire", product_type="current",
            terms={"account_fee": {"value": 120, "unit": "EGP/quarter"}})
    f = fee(admin, "account_fee")
    assert (f["period"], f["expected_by"], f["can_record"]) == ("2026-Q4", "2026-12-31", True)
    start = admin.disc
    admin.post("/api/bank-fees/budget", ref(f))
    assert admin.disc == start - 120 and fee(admin, "account_fee")["in_budget"]
    admin.post("/api/bank-fees/budget", ref(f), status=400)
    # The bank takes it: the money leaves once, and the one-time budget item goes.
    row = admin.post("/api/bank-fees/charge", ref(f))["id"]
    assert admin.disc == start - 120 and get(admin, i)["balance"] == 4880
    assert not admin.get("/api/budget")["items"]
    assert_disc_adds_up(admin)
    after = fee(admin, "account_fee")
    assert after["period"] == "2027-Q1" and not after["can_record"]
    admin.post("/api/bank-fees/charge", ref(f), status=404)
    admin.post("/api/bank-fees/charge", ref(after), status=400)
    admin.delete(f"/api/bank-fees/{row}")
    assert get(admin, i)["balance"] == 5000 and admin.disc == start - 120
    assert fee(admin, "account_fee")["in_budget"] and fee(admin, "account_fee")["period"] == "2026-Q4"
    admin.delete(f"/api/bank-fees/{row}", status=404)


def test_monthly_fee_ticks_its_budget_item(admin, banks, clock):
    add(admin, balance=5000, bank_code="other", product_type="current",
        terms={"account_fee": {"value": 30, "unit": "EGP/month"}})
    start = admin.disc
    admin.post("/api/bank-fees/budget", ref(fee(admin, "account_fee")))
    row = admin.post("/api/bank-fees/charge", ref(fee(admin, "account_fee"), amount=35))["id"]
    assert admin.disc == start - 35
    assert admin.get("/api/budget")["items"][0]["is_checked"]
    log = admin.get("/api/disc-log")
    assert "Account fee" in json.dumps(log)
    clock.set(2027, 1, 3)
    assert fee(admin, "account_fee")["period"] == "2027-01" and fee(admin, "account_fee")["in_budget"]
    admin.delete(f"/api/bank-fees/{row}")
    assert admin.disc == start - 30 and not admin.get("/api/budget")["items"][0]["is_checked"]


def test_yearly_card_fee_charges_the_card(admin, banks):
    i = add(admin, "card", bank_code="alexbank", product_type="credit_card", tier="Gold", annual_fee_month=1,
            terms={"credit_card_annual_fee": {"value": 350, "unit": "EGP/year"}})
    f = fee(admin, "credit_card_annual_fee")
    assert (f["period"], f["expected_by"]) == ("2027", "2027-01-31")
    start = admin.disc
    admin.post("/api/bank-fees/charge", ref(f, day="2026-12-09"))
    assert get(admin, i)["available"] == 19650 and admin.disc == start - 350
    assert_disc_adds_up(admin)
    # Undoing it on the card page brings the fee back here.
    txn = admin.get(f"/api/cc/transactions?card_id={i}")[0]
    admin.delete(f"/api/cc/transaction/{txn['id']}")
    assert fee(admin, "credit_card_annual_fee")["period"] == "2027" and admin.disc == start


def test_fees_reach_the_spending_record_once(admin, banks, monkeypatch):
    import sys
    import types

    import features
    rows = {}
    ledger = types.ModuleType("features.spending")
    ledger.record = lambda db, **f: rows.__setitem__((f["ref_kind"], f["ref_id"]), f)
    ledger.remove = lambda db, kind, ref_id: rows.pop((kind, ref_id), None)
    monkeypatch.setitem(sys.modules, "features.spending", ledger)
    monkeypatch.setattr(features, "spending", ledger, raising=False)
    terms = {"account_fee": {"value": 30, "unit": "EGP/month"}}
    add(admin, balance=5000, bank_code="other", terms=terms)
    row = admin.post("/api/bank-fees/charge", ref(fee(admin, "account_fee")))["id"]
    assert [(f["amount"], f["source"]) for f in rows.values()] == [(30, "manual")]
    admin.delete(f"/api/bank-fees/{row}")
    assert not rows
    admin.post("/api/bank-fees/budget", ref(fee(admin, "account_fee")))
    row = admin.post("/api/bank-fees/charge", ref(fee(admin, "account_fee")))["id"]
    assert not rows                     # the ticked budget item is the spending record's row
    card = add(admin, "card", bank_code="other", terms={"credit_card_annual_fee": {"value": 350}})
    admin.post("/api/bank-fees/charge", ref(fee(admin, "credit_card_annual_fee")))
    txn = admin.get(f"/api/cc/transactions?card_id={card}")[0]["id"]
    assert list(rows) == [("card_txn", txn)]


def test_yearly_fee_without_a_month_has_no_date(admin, banks):
    add(admin, "card", bank_code="other", product_type="credit_card", terms={"credit_card_annual_fee": {"value": 350}})
    f = fee(admin, "credit_card_annual_fee")
    assert f["expected_by"] is None and f["period"] == "2026"


@pytest.mark.parametrize("bad", [{"amount": 0}, {"amount": -5}, {"amount": "nan"}, {"amount": 0.001},
                                 {"day": "2026-13-40"}, {"day": "2030-01-01"}])
def test_bad_charges_are_refused(admin, banks, bad):
    i = add(admin, balance=5000, bank_code="other", terms={"account_fee": {"value": 30}})
    admin.post("/api/bank-fees/charge", ref(fee(admin, "account_fee"), **bad), status=400)
    assert get(admin, i)["balance"] == 5000


def test_below_minimum_fee_is_expected_only_while_below(admin, banks):
    i = add(admin, balance=900, bank_code="alexbank", product_type="current",
            terms={"minimum_balance": {"value": 1000}, "below_minimum_fee": {"value": 100}})
    assert fee(admin, "below_minimum_fee")["amount"] == 100
    admin.bank(1000, account_id=i)
    assert not admin.get("/api/bank-fees")["expected"]


# ── card costs ──

def test_minimum_only_arithmetic(banks):
    m = banks.minimum_only(1000, 10, 50, 100)
    # 1000: pay 500, +50 = 550: pay 275, +27.5 = 302.5: pay 151.25, +15.13 (15.125) = 166.38: pay 100, +6.64 = 73.02: pay it all
    assert m["first_payment"] == 500 and m["first_interest"] == 50 and m["months"] == 5
    assert m["total_interest"] == pytest.approx(50 + 27.5 + 15.12 + 6.64, abs=0.02)
    assert banks.minimum_only(1000, 5, 2, 10)["never_clears"]
    assert banks.minimum_only(1000, 3, 5, 0)["months"] is None      # no smallest payment: not made up
    assert banks.minimum_only(80, 4, 5, 100) == {"first_payment": 80, "first_interest": 0, "months": 1,
                                                 "total_interest": 0, "never_clears": False}


def test_card_costs_api(admin):
    i = add(admin, "card", bank_code="banque_du_caire", product_type="credit_card", terms={
        "monthly_interest": {"value": 4.3, "unit": "percent/month"}, "foreign_transaction_fee": {"value": 3},
        "late_payment_fee": {"value": 7, "unit": "percent of minimum payment"},
        "minimum_payment": {"value": 5}, "minimum_payment_floor": {"value": 100}})
    admin.charge(10000, card_id=i)
    c = admin.get(f"/api/accounts/{i}/costs?foreign=2000")
    assert c["balance"] == 10000 and c["minimum"] == 500
    assert c["late_fee"] == 100                         # 7% of 500 is 35; the bank's floor is 100
    assert c["minimum_only"]["first_interest"] == 408.5  # (10000 - 500) x 4.3%
    assert c["minimum_only"]["months"] > 100
    assert c["foreign"]["fee"] == 60 and c["foreign"]["total"] == 2060
    for bad in ("foreign=nan", "foreign=-1", "balance=x", "foreign=1e99"):
        admin.get(f"/api/accounts/{i}/costs?{bad}", status=400)
    admin.get(f"/api/accounts/{admin.get('/api/accounts')['banks'][0]['id']}/costs", status=404)


def test_islamic_card_shows_no_interest(admin):
    i = add(admin, "card", bank_code="faisal_islamic", product_type="islamic_card",
            terms={"monthly_interest": {"value": 4}})
    c = admin.get(f"/api/accounts/{i}/costs?balance=1000")
    assert c["islamic"] and c["minimum_only"] is None and not c["missing"]


# ── SMS senders ──

def test_senders_follow_the_accounts(admin, banks):
    senders = lambda: admin.get("/api/bank-sms/senders")["senders"]   # noqa: E731
    assert senders() == ["CIB"]                     # nothing answered yet: as before
    add(admin, bank_code="hsbc_eg", product_type="current")
    assert senders() == ["HSBC"]
    a = admin.get("/api/accounts")["banks"][0]
    admin.put(f"/api/accounts/{a['id']}", {"name": a["name"], "sms_digits": "4444"})
    assert set(senders()) == {"HSBC", "CIB"}        # an unnamed account that already reads SMS
    admin.put(f"/api/accounts/{a['id']}", {"name": a["name"], "bank_code": "nbe", "sms_sender": "Ahly Bank"})
    assert senders() == ["AHLY BANK", "HSBC"]
    assert banks.senders_for("cib") == ["CIB"] and banks.senders_for("nbe") == [] and banks.senders_for("x") == []
    assert admin.get("/api/bank-sms/senders")["phone_linked"] is False
    admin.post("/api/bank-sms/token", {"device": "android"})
    assert admin.get("/api/bank-sms/senders")["phone_linked"] is True


# ── upgrades ──

def test_migration_is_additive_and_repeatable(banks):
    import sqlite3
    conn = sqlite3.connect(":memory:")
    conn.execute("CREATE TABLE accounts (id INTEGER PRIMARY KEY, name TEXT)")
    conn.execute("INSERT INTO accounts (name) VALUES ('Payroll')")
    banks.migrate(conn)
    banks.migrate(conn)
    assert conn.execute("SELECT name, bank_code, terms_json, min_balance FROM accounts").fetchone() == ("Payroll", None, "{}", None)
