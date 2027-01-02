"""What the savings are worth, and moving money into them and back. Every figure is invented."""
import pytest

from test_certificates import NEW
from test_metals import metals  # noqa: F401  (invented prices: 21 karat gold 4375 a gram, 925 silver 46.25)


def worth(api):
    said = api.get("/api/life")["worth"]
    return said, {p["key"]: p for p in said["parts"]}


def asset(api, name="Gold", quantity=10, unit="grams", value=30000, **more):
    api.post("/api/assets", {"asset_name": name, "quantity": quantity, "unit": unit, "value": value, **more})


def saver(api, name="Saver", balance=5000, **more):
    api.post("/api/accounts", {"kind": "bank", "name": name, "balance": balance, "is_savings": True, **more})


def test_nothing_yet(fresh, metals):
    said, parts = worth(fresh)
    assert said["total"] == 0 and {k: p["amount"] for k, p in parts.items()} == {"cash": 0, "gold": 0, "silver": 0, "accounts": 0}
    assert said["note"] == "" and said["without_rate"] == []


def test_what_counts_and_what_stands_apart(fresh, metals):
    fresh.bank(20000)
    fresh.post("/api/dashboard/cash", {"denominations": {"200": 3}})
    fresh.post("/api/savings", {"amount": 8000})
    fresh.post("/api/life/backup", {"amount": 5000})
    asset(fresh, purity="21")
    asset(fresh, "Silver", 100, value=9000, purity="925")
    asset(fresh, "Car", 1, "pieces", 400000)
    saver(fresh)
    saver(fresh, "Counted", 700, counts_in_disc=True)
    fresh.post("/api/certificates", NEW)
    goal = fresh.post("/api/goals", {"name": "Trip", "type": "treat", "cost": 9000})["id"]
    fresh.post(f"/api/goals/{goal}/set-aside", {"amount": 3000})
    said, parts = worth(fresh)
    # No pocket money, no car, no account that is in Free to spend, no certificate; the backup fund is off the record.
    assert {k: p["amount"] for k, p in parts.items()} == {"cash": 8000, "gold": 43750, "silver": 4625, "accounts": 5000}
    assert said["total"] == 61375 and parts["accounts"]["count"] == 1 and parts["gold"]["grams"] == 10 and not parts["gold"]["typed"]
    assert said["apart"]["certificates"]["amount"] == NEW["principal"] and said["apart"]["certificates"]["ends"]
    assert said["apart"]["goals"] == {"amount": 3000, "count": 1} and said["note"] == "Egyptian shop prices may differ slightly"
    fresh.post("/api/account/life-plan", {"enabled": True})
    said, parts = worth(fresh)
    assert said["total"] == 66375 and parts["cash"]["savings"] == 8000 and parts["cash"]["backup"] == 5000


def test_gold_nobody_can_weigh_counts_as_typed(fresh, metals):
    asset(fresh, purity="21")
    asset(fresh, "Gold coin", 2, "pieces", 20000)
    asset(fresh, "Gold ring", 5, value=15000)      # weighed, but not how pure
    gold = worth(fresh)[1]["gold"]
    assert (gold["amount"], gold["count"], gold["typed"], gold["grams"]) == (43750 + 35000, 3, 2, None)


def test_an_account_without_a_rate_is_named(fresh, metals):
    saver(fresh, "Far away", 900, currency="SAR")
    said, parts = worth(fresh)
    assert said["without_rate"] == ["Far away"] and said["total"] == 0 and parts["accounts"]["count"] == 1


def move(api, way, amount, account, status=200, **more):
    return api.post("/api/savings/move", {"way": way, "amount": amount, "account_id": account, **more}, status=status)


def test_money_moves_in_and_back(fresh, metals):
    fresh.bank(20000)
    bank = fresh.get("/api/accounts")["banks"][0]["id"]
    free = fresh.disc
    move(fresh, "in", 6000, bank)
    assert fresh.disc == free - 6000 and worth(fresh)[0]["total"] == 6000
    move(fresh, "out", 1000.5, bank)
    assert fresh.disc == free - 4999.5 and worth(fresh)[0]["total"] == 4999.5
    assert [e["action"] for e in fresh.get("/api/log/events")["rows"] if e["action"] == "moved"] == ["moved", "moved"]


def test_no_more_than_there_is(fresh, metals):
    fresh.bank(1000)
    bank = fresh.get("/api/accounts")["banks"][0]["id"]
    fresh.post("/api/savings", {"amount": 500})
    goal = fresh.post("/api/goals", {"name": "Trip", "type": "treat", "cost": 9000})["id"]
    fresh.post(f"/api/goals/{goal}/set-aside", {"amount": 400})
    free = fresh.disc
    assert "has only EGP 1,000.00" in move(fresh, "in", 1000.01, bank, 422)["error"]
    assert "only EGP 500.00 in it" in move(fresh, "out", 501, bank, 422)["error"]
    assert "Only EGP 100.00 of your savings" in move(fresh, "out", 101, bank, 422)["error"]
    for wrong in ({"way": "up"}, {"amount": 0}, {"amount": "x"}, {"amount": True}, {"account_id": 999}, {"account_id": None}, {"pot": "shoe"}, {"pot": "backup"}):
        fresh.post("/api/savings/move", {"way": "in", "amount": 10, "account_id": bank, **wrong}, status=422)
    assert fresh.disc == free and worth(fresh)[0]["total"] == 500


def test_the_backup_fund_with_the_plan_on(fresh, metals):
    fresh.bank(1000)
    bank = fresh.get("/api/accounts")["banks"][0]["id"]
    fresh.post("/api/account/life-plan", {"enabled": True})
    move(fresh, "in", 300, bank, pot="backup")
    move(fresh, "out", 50, bank, pot="backup")
    life = fresh.get("/api/life")
    assert life["position"]["backup"] == 250 and life["position"]["savings"] == 0 and life["worth"]["total"] == 250


def test_only_in_the_main_currency(fresh, metals):
    fresh.post("/api/accounts", {"kind": "bank", "name": "Dollars", "balance": 100, "currency": "USD"})
    bank = next(b["id"] for b in fresh.get("/api/accounts")["banks"] if b["name"] == "Dollars")
    assert "is in USD" in move(fresh, "in", 10, bank, 422)["error"]
