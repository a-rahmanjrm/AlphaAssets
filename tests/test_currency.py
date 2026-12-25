"""Currencies, savings accounts, cash received and messages that pay a budget item. Figures are invented."""
import pytest
from conftest import assert_disc_adds_up
from test_bank_sms import ingest, newest, ready  # noqa: F401
from test_spending import INSTAPAY, _ledger_clock, a, month, paste  # noqa: F401

DAY = "2026-12-10"


@pytest.fixture
def rates(monkeypatch, tmp_path):
    """One dollar is bought for 50 and sold for 51, one riyal for 13 and 13.5."""
    from features import fx
    monkeypatch.setattr(fx, "_path", str(tmp_path / "rates.json"))
    monkeypatch.setattr(fx, "_cache", None)
    fx.store("cbe", DAY, {"USD": [50.0, 51.0], "SAR": [13.0, 13.5]})
    return fx


def accounts(api):
    return {b["name"]: b for b in api.get("/api/accounts")["banks"]}


def add(api, name="Dollars", **extra):
    return api.post("/api/accounts", {"kind": "bank", "name": name, **extra})["id"]


def item(api, name):
    return next(i for i in api.get("/api/budget")["items"] if i["description"] == name)


# ── accounts in another currency ──

def test_a_foreign_account_counts_at_the_published_rate(fresh, rates):
    fresh.bank(1000)
    add(fresh, balance=100, currency="USD")
    dollars = accounts(fresh)["Dollars"]
    assert (dollars["balance"], dollars["fx_rate"], dollars["fx_own"], dollars["in_main"]) == (100, 50, False, 5000)
    assert assert_disc_adds_up(fresh) == 6000


def test_the_persons_own_rate_wins_until_they_clear_it(fresh, rates):
    bank = add(fresh, balance=100, currency="USD", fx_rate=48)
    assert accounts(fresh)["Dollars"]["fx_own"] is True and fresh.disc == 4800
    fresh.put(f"/api/accounts/{bank}", {"name": "Dollars"})        # nothing about the rate: it stays
    assert fresh.disc == 4800
    fresh.put(f"/api/accounts/{bank}", {"name": "Dollars", "fx_rate": 0})
    assert fresh.disc == 5000
    fresh.put(f"/api/accounts/{bank}", {"name": "Dollars", "fx_rate": "much"}, status=400)


def test_a_new_days_rate_is_followed_and_logged(fresh, rates, clock):
    add(fresh, balance=100, currency="USD")
    add(fresh, "Mine", balance=100, currency="USD", fx_rate=40)
    assert fresh.disc == 9000
    rates.store("cbe", "2026-12-11", {"USD": [52.0, 53.0]})
    clock.set(2026, 12, 11)
    assert fresh.disc == 9200
    last = fresh.db.get_disc_log(1)[0]
    assert (last["entity"], last["balance_before"], last["balance_after"]) == ("Exchange rate", 9000, 9200)
    assert "50 → 52" in last["description"]


def test_without_any_rate_it_counts_nothing_and_says_so(fresh):
    add(fresh, balance=100, currency="KWD")
    assert fresh.disc == 0 and accounts(fresh)["Dollars"]["in_main"] is None
    assert [n["currency"] for n in fresh.get("/api/currency")["needs_rate"]] == ["KWD"]


def test_main_money_never_leaves_a_foreign_account(fresh, rates):
    fresh.bank(1000)
    fresh.setup_card()
    bank = add(fresh, balance=100, currency="USD")
    fresh.charge(200)
    said = fresh.post("/api/cc/pay-statement", {"amount": 200, "bank_id": bank}, status=400)["error"]
    assert "is in USD" in said
    fresh.post("/api/spending", {"amount": 10, "source": "bank", "account_id": bank, "take_off": True}, status=422)
    fresh.post("/api/dashboard/payroll", {"mode": "paycheck", "account_id": bank, "paycheck_amount": 50,
                                          "balance_after": 150}, status=400)
    assert accounts(fresh)["Dollars"]["balance"] == 100
    assert "Dollars" not in [b["name"] for b in fresh.get("/api/spending")["banks"] + fresh.get("/api/goals")["banks"]
                             + fresh.get("/api/loans")["banks"]]


def test_a_dollar_accounts_message_moves_dollars(a, rates):
    """The bank writes USD about a USD account: nothing is converted there, and the spending record gets pounds."""
    bank = add(a, balance=100, currency="USD", sms_digits="6666")
    was = a.disc
    msg = a.db.add_bank_message("paste", "sample", "sample-hash", "debit_card",
                                {"amount": 20.0, "currency": "USD", "digits": "6666", "merchant": "SAMPLE CAFE"}, f"{DAY} 11:30", bank,
                                "pending", "", f"{DAY} 11:31:00")
    a.post(f"/api/bank-sms/{msg}/apply")
    assert accounts(a)["Dollars"]["balance"] == 80
    assert a.disc == was - 1000
    assert month(a)["total"] == 1000


def test_cards_stay_in_the_main_currency(fresh):
    fresh.post("/api/accounts", {"kind": "card", "name": "Travel", "credit_limit": 100, "cutoff_day": 5, "currency": "USD"}, status=400)
    fresh.post("/api/accounts", {"kind": "bank", "name": "Odd", "currency": "XXX"}, status=400)


# ── the main currency ──

def test_the_main_currency_of_an_empty_database(fresh, rates):
    said = fresh.post("/api/currency", {"main": "SAR"})
    assert said["main"] == "SAR" and 500 in said["notes"] and said["locked"] is False
    fresh.bank(1000)
    assert accounts(fresh)["Payroll"]["currency"] == "SAR" and fresh.disc == 1000
    add(fresh, balance=130, currency="EGP")
    assert accounts(fresh)["Dollars"]["in_main"] == pytest.approx(130 / 13.5, abs=0.01)
    fresh.post("/api/dashboard/cash", {"denominations": {"500": 1}})
    assert "SAR 0.00 → SAR 500.00" in fresh.db.get_disc_log(1)[0]["description"]


def test_changing_it_later_only_renames_and_asks_first(fresh, rates):
    fresh.bank(1000)
    fresh.post("/api/dashboard/cash", {"denominations": {"200": 1, "50": 1}})
    dollars = add(fresh, balance=10, currency="USD")
    before = fresh.disc
    assert before == 1750
    asked = fresh.post("/api/currency", {"main": "USD"}, status=422)
    assert asked["needs_rename"] is True and fresh.get("/api/currency")["main"] == "EGP"
    fresh.post("/api/currency", {"main": "USD", "rename": True})
    names = accounts(fresh)
    assert (names["Payroll"]["currency"], names["Payroll"]["balance"]) == ("USD", 1000)
    assert names["Dollars"]["fx_rate"] == 1 and dollars == names["Dollars"]["id"]
    assert fresh.get("/api/dashboard/cash") == {"100": 2, "50": 1}
    assert assert_disc_adds_up(fresh) == 1260
    fresh.post("/api/currency", {"main": "GOLD"}, status=422)


# ── savings accounts ──

def test_a_savings_account_is_kept_apart_until_its_switch_is_on(fresh):
    fresh.bank(1000)
    bank = add(fresh, "Saver", balance=5000, is_savings=True)
    assert assert_disc_adds_up(fresh) == 1000
    dash = fresh.get("/api/dashboard")
    assert (dash["savings_accounts"], dash["assets"]) == (5000, 5000)
    fresh.put(f"/api/accounts/{bank}", {"name": "Saver", "counts_in_disc": True})
    assert assert_disc_adds_up(fresh) == 6000
    assert fresh.get("/api/dashboard")["savings_accounts"] == 0
    fresh.put(f"/api/accounts/{bank}", {"name": "Saver", "is_savings": False, "counts_in_disc": False})
    assert fresh.disc == 6000            # an ordinary account always counts
    fresh.put(f"/api/accounts/{bank}", {"name": "Saver", "is_savings": "yes"}, status=400)


def test_an_old_app_that_sends_neither_changes_nothing(fresh):
    bank = add(fresh, "Saver", balance=5000, is_savings=True, account_number="100 200", hotline="19000")
    fresh.put(f"/api/accounts/{bank}", {"name": "Saver 2"})
    kept = accounts(fresh)["Saver 2"]
    assert (kept["is_savings"], kept["counts_in_disc"], kept["account_number"], kept["hotline"]) == (True, False, "100 200", "19000")


# ── cash received ──

def test_cash_received_joins_what_was_counted(fresh):
    fresh.post("/api/dashboard/cash", {"denominations": {"200": 1, "0.5": 2}})
    said = fresh.post("/api/dashboard/cash/add", {"denominations": {"200": 2, "50": 1}, "note": "Sold a chair"})
    assert (said["added"], said["cash"]) == (450, 651)
    assert fresh.get("/api/dashboard/cash") == {"200": 3, "50": 1, "0.5": 2}
    last = fresh.db.get_disc_log(1)[0]
    assert "Received EGP 450.00: Sold a chair" in last["description"]
    assert last["balance_after"] - last["balance_before"] == 450


@pytest.mark.parametrize("sent", [None, {}, {"200": 0}, {"3": 1}, {"200": -1}, {"200": 1.5}, {"200": "x"}, {"nan": 1}, [200]])
def test_cash_that_makes_no_sense_is_refused(fresh, sent):
    fresh.post("/api/dashboard/cash/add", {"denominations": sent}, status=422)
    assert fresh.disc == 0


# ── budget items in another currency ──

def test_a_budget_item_in_dollars_follows_the_rate_until_it_is_paid(fresh, rates, clock):
    fresh.bank(5000)
    fresh.post("/api/budget", {"category": "Subscriptions", "description": "Claude", "currency": "USD", "foreign_amount": 20})
    kept = item(fresh, "Claude")
    assert (kept["amount"], kept["currency"], kept["foreign_amount"], kept["fx_rate"]) == (1020, "USD", 20, 51)
    assert fresh.disc == 3980
    rates.store("cbe", "2026-12-11", {"USD": [52.0, 53.0]})
    clock.set(2026, 12, 11)
    assert fresh.disc == 3940
    fresh.post(f"/api/budget/{kept['id']}/check")
    rates.store("cbe", "2026-12-12", {"USD": [60.0, 61.0]})
    clock.set(2026, 12, 12)
    fresh.disc
    assert item(fresh, "Claude")["amount"] == 1060


def test_a_typed_rate_stays_and_a_plain_price_ends_it(fresh, rates):
    fresh.post("/api/budget", {"category": "Needs", "description": "Tool", "currency": "USD", "foreign_amount": 10, "fx_rate": 49})
    kept = item(fresh, "Tool")
    assert (kept["amount"], kept["fx_own"]) == (490, 1)
    fresh.put(f"/api/budget/{kept['id']}", {"billing_day": 5})
    assert item(fresh, "Tool")["currency"] == "USD"
    fresh.put(f"/api/budget/{kept['id']}", {"amount": 500})
    kept = item(fresh, "Tool")
    assert (kept["amount"], kept["currency"], kept["foreign_amount"]) == (500, "", 0)
    fresh.post("/api/budget", {"category": "Needs", "description": "Odd", "currency": "KWD", "foreign_amount": 1}, status=400)


# ── a message pays a budget item ──

CHARGE = "Your credit card ending with#1111 was charged for {cur} {a:.2f} at {m} on 10/12/26 at 11:30. Card available limit is EGP {left:.2f}."


def test_a_charge_ticks_the_item_it_pays(ready):  # noqa: F811
    ready.budget(80, "Spotify", category="Subscriptions")
    ready.budget(350, "Pharmacy")
    ready.budget(350, "Sample Gym")
    was = ready.disc
    assert ingest(ready, CHARGE.format(cur="EGP", a=80, m="SPOTIFY P2A", left=9920)) == "applied"
    assert ingest(ready, CHARGE.format(cur="EGP", a=350, m="SAMPLE GYM MAADI", left=9570)) == "applied"
    ticked = {i["description"]: bool(i["is_checked"]) for i in ready.get("/api/budget")["items"]}
    assert ticked == {"Spotify": True, "Pharmacy": False, "Sample Gym": True}
    assert ready.disc == was           # planned before, charged now
    ready.post(f"/api/bank-sms/{newest(ready)['id']}/undo")
    assert not item(ready, "Sample Gym")["is_checked"]


def test_only_a_sure_match_is_ticked(ready):  # noqa: F811
    ready.budget(400, "Carrefour")
    ready.budget(100, "Gas")
    ingest(ready, CHARGE.format(cur="EGP", a=120, m="CARREFOUR CITY", left=9880))     # a part of the plan, not the bill
    ingest(ready, CHARGE.format(cur="EGP", a=100, m="GASTRO BAR", left=9780))
    assert not any(i["is_checked"] for i in ready.get("/api/budget")["items"])


def test_an_arabic_name_and_a_dollar_price_match_too(ready, rates):  # noqa: F811
    ready.budget(200, "نتفليكس", category="Subscriptions")
    ready.post("/api/budget", {"category": "Needs", "description": "Claude", "currency": "USD", "foreign_amount": 20})
    ingest(ready, CHARGE.format(cur="EGP", a=200, m="NETFLIX.COM", left=9800))
    ingest(ready, CHARGE.format(cur="USD", a=20, m="CLAUDE.AI SUBSCRIPTION", left=8780))
    assert all(i["is_checked"] for i in ready.get("/api/budget")["items"])
    assert not newest(ready)["result"].get("sub_update", {}).get("amount_new", 1020) != 1020


# ── a card over its limit ──

OVER = ("Your credit card #1111 was charged for EGP 149.99 at SAMPLE.COM BILL on 10/12/26 at 02:20. You are over the limit by  512.10 "
        "and the available international limit to use is EGP 90000")


def test_over_the_limit_is_below_zero(ready):  # noqa: F811
    ready.db.set_account_balance(ready.db.get_accounts("card")[0], -362.11)
    assert ingest(ready, OVER) == "applied"
    assert ready.card()["available"] == -512.10


@pytest.mark.parametrize("says, figure", [("You are over the limit by 512.10", -512.10), ("Available limit is EGP -40.00", -40.0),
                                          ("You exceeded your limit by EGP 1,250.00", -1250.0), ("Card available limit is EGP 90.50", 90.5)])
def test_the_ways_a_message_says_it(wfa, says, figure):
    import bank_sms
    read = bank_sms.parse(f"Your credit card #1111 was charged for EGP 10.00 at SAMPLE on 10/12/26 at 02:20. {says}")
    assert read["card_available"] == figure
