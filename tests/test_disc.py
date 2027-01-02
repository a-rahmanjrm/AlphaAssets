"""§8: DISC has one formula, its breakdown adds up to it, and every change is logged."""
import random

import pytest

from conftest import assert_disc_adds_up


def last_log(api):
    rows = api.get("/api/log/disc")["rows"]
    return rows[0] if rows else None


def test_formula_by_hand(fresh):
    a = fresh
    a.bank(10000)
    a.post("/api/accounts", {"kind": "bank", "name": "B2", "balance": 500})
    a.post("/api/dashboard/cash", {"denominations": {"200": 2, "0.5": 3}})
    a.setup_card(limit=5000)
    a.charge(1200)
    a.budget(800)
    a.post("/api/persons", {"uid": "AAA", "full_name": "A"})
    a.post("/api/debt-transaction", {"uid": "AAA", "type": "Gave", "amount": 300, "description": "Invented"})
    a.post("/api/persons", {"uid": "BBB", "full_name": "B"})
    a.post("/api/debt-transaction", {"uid": "BBB", "type": "Got", "amount": 150, "description": "Invented"})
    a.post("/api/installments", {"product": "P", "total_amount": 1000, "months": 10,
                                 "plan_type": "triple_zero", "start_date": "2026-12-01"})
    a.post("/api/donations/target", {"target": 400})
    a.post("/api/donations", {"amount": 100})
    assert assert_disc_adds_up(a) == 10000 + 500 + 401.5 - 1200 - 800 + 300 - 150 - 100 - 300


# (name, action, moves DISC, action logs it today)
MUTATIONS = [
    ("bank balance", lambda a: a.bank(18000), True),
    ("card balance", lambda a: a.post("/api/dashboard/cc-balance", {"balance": 3000}), True),
    ("card charge", lambda a: a.charge(80), True),
    ("card refund", lambda a: a.charge(80, kind="Credit"), True),
    ("card undo", lambda a: a.delete(f"/api/cc/transaction/{a.get('/api/cc/transactions')[0]['id']}"), True),
    ("statement payment without bank", lambda a: a.post("/api/cc/pay-statement", {"amount": 500}), True),
    ("statement payment from bank", lambda a: a.post("/api/cc/pay-statement", {
        "amount": 500, "bank_id": a.get("/api/accounts")["banks"][0]["id"]}), False),
    ("card limit", lambda a: a.setup_card(limit=12000), True),
    ("account added", lambda a: a.post("/api/accounts", {"kind": "bank", "name": "N", "balance": 70}), True),
    ("budget add", lambda a: a.budget(60), True),
    ("budget edit", lambda a: a.put("/api/budget/2", {"amount": 950}), True),
    ("budget partial pay", lambda a: a.post("/api/budget/2/pay", {"amount": 100}), True),
    ("budget delete", lambda a: a.delete("/api/budget/2"), True),
    ("debt gave", lambda a: a.post("/api/debt-transaction", {"uid": "SAM", "type": "Gave", "amount": 5, "description": "Invented"}), True),
    ("debt got", lambda a: a.post("/api/debt-transaction", {"uid": "SAM", "type": "Got", "amount": 5, "description": "Invented"}), True),
    ("debt settle", lambda a: a.post("/api/persons/ZED/settle"), True),
    ("debt delete", lambda a: a.delete("/api/debt-transaction/1"), True),
    ("person delete", lambda a: a.delete("/api/persons/SAM"), True),
    ("person archive", lambda a: a.post("/api/persons/SAM/archive", {"archived": True}), False),
    ("direct installment pay", lambda a: a.post("/api/installments/2/pay-month"), True),
    ("installment settle", lambda a: a.post("/api/installments/2/settle"), True),
    ("installment delete", lambda a: a.delete("/api/installments/2"), True),
    ("installment add", lambda a: a.post("/api/installments", {
        "product": "New", "total_amount": 900, "months": 3, "plan_type": "triple_zero",
        "start_date": "2026-12-01"}), True),
    ("donation add", lambda a: a.post("/api/donations", {"amount": 50}), True),
    ("donation delete", lambda a: a.delete("/api/donations/1"), True),
    ("donation from budget", lambda a: a.post("/api/budget/donation/pay"), True),
    ("savings", lambda a: a.post("/api/savings", {"amount": 1}), False),
    ("backup fund", lambda a: a.post("/api/life/backup", {"amount": 5000}), False),
    ("asset", lambda a: a.post("/api/assets", {"asset_name": "Car", "quantity": 1, "unit": "pc", "value": 9}), False),
    ("bucket", lambda a: a.post("/api/bucketlist/1/toggle"), False),
    ("next month item", lambda a: a.post("/api/next-month", {"category": "Needs", "amount": 9}), False),
    ("marriage", lambda a: a.post("/api/marriage/settings", {"fund_balance": 1}), False),
]


@pytest.mark.parametrize("name,action,moves", MUTATIONS, ids=[m[0] for m in MUTATIONS])
def test_mutation_keeps_disc_consistent_and_logged(populated, name, action, moves):
    a = populated
    before = assert_disc_adds_up(a)
    action(a)
    after = assert_disc_adds_up(a)
    assert (after != before) == moves
    if moves:
        log = last_log(a)
        assert log["balance_after"] == after and log["balance_before"] == before


UNLOGGED = {
    "budget tick": lambda a: a.post("/api/budget/2/check"),
    "budget reset": lambda a: a.post("/api/budget/reset"),
    "start cycle": lambda a: a.post("/api/budget/start-cycle"),
    "cash": lambda a: a.post("/api/dashboard/cash", {"denominations": {"200": 1}}),
    "donation target": lambda a: a.post("/api/donations/target", {"target": 5000}),
    "donation month": lambda a: a.post("/api/donations/start-month", {"mode": "fixed", "target": 5000}),
}


@pytest.mark.parametrize("name", UNLOGGED)
def test_mutation_without_log_still_adds_up(populated, name):
    before = assert_disc_adds_up(populated)
    UNLOGGED[name](populated)
    assert assert_disc_adds_up(populated) != before


@pytest.mark.parametrize("name", UNLOGGED)
def test_every_disc_change_is_logged(populated, name):
    UNLOGGED[name](populated)
    assert last_log(populated)["balance_after"] == populated.disc


def test_random_walk_adds_up(populated):
    """A long random mix of valid actions never breaks the sum."""
    a, rng = populated, random.Random(7)
    actions = [
        lambda: a.bank(round(rng.uniform(0, 30000), 2)),
        lambda: a.charge(round(rng.uniform(1, 300), 2)),
        lambda: a.charge(round(rng.uniform(1, 300), 2), kind="Credit"),
        lambda: a.budget(round(rng.uniform(1, 900), 2), category=rng.choice(["Needs", "Wants", "Subscriptions"])),
        lambda: a.post(f"/api/budget/{rng.choice(a.get('/api/budget')['items'])['id']}/check"),
        lambda: a.post("/api/debt-transaction", {"uid": rng.choice(["SAM", "ZED"]), "type": rng.choice(["Gave", "Got"]),
                                                 "amount": round(rng.uniform(1, 500), 2), "description": "Invented"}),
        lambda: a.post("/api/donations", {"amount": round(rng.uniform(1, 90), 2)}),
        lambda: a.post("/api/cc/pay-statement", {"amount": round(rng.uniform(1, 1500), 2),
                                                 "bank_id": a.get("/api/accounts")["banks"][0]["id"]}),
        lambda: a.post("/api/installments/2/pay-month"),
        lambda: a.post("/api/installments/2/unpay-month") if a.get("/api/installments")[-1]["last_paid_month"] else None,
    ]
    for _ in range(40):
        try:
            rng.choice(actions)()
        except AssertionError as exc:
            if "Nothing to undo" not in str(exc):
                raise
        assert_disc_adds_up(a)


def test_sub_piaster_balance_is_rounded(fresh):
    fresh.bank(10.004)
    fresh.post("/api/accounts", {"kind": "bank", "name": "B2", "balance": 5.004})
    fresh.post("/api/accounts", {"kind": "bank", "name": "B3", "balance": 5.004})
    d = fresh.get("/api/dashboard")
    shown = sum(b["amount"] for b in d["disc_breakdown"]["have"]["banks"])
    assert round(shown, 2) == d["disc"]
