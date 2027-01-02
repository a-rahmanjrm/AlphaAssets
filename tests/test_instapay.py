"""InstaPay transfers: nothing counts before the user said what it is about, the sender's fee, and what the app learns. Invented data."""
import pytest

from conftest import assert_disc_adds_up
from features import instapay
from test_bank_sms import debit_card, ingest, insta_in, insta_out, money, newest, ready  # noqa: F401  (fixture)
from test_spending import _ledger_clock  # noqa: F401  (fixture)


@pytest.mark.parametrize("amount, fee", [(1, .5), (100, .5), (500, .5), (501, .5), (700, .7), (1234.56, 1.23), (20000, 20), (250000, 20)])
def test_the_fee(amount, fee):
    assert instapay.fee(amount) == fee


def person(a, uid="SAM", name="Sample Person", gave=0, got=0):
    a.post("/api/persons", {"uid": uid, "full_name": name})
    for way, amount in (("Gave", gave), ("Got", got)):
        if amount:
            a.post("/api/debt-transaction", {"uid": uid, "type": way, "amount": amount, "date": "2026-11-01", "description": "Invented"})


def owes(a, uid="SAM"):
    return next(p["balance"] for p in a.get("/api/persons") if p["uid"] == uid)


def answer(a, status=200, **said):
    return a.post(f"/api/bank-sms/{newest(a, 'pending')['id']}/apply", said, status=status)


def ledger(a):
    return [(i["label"], i["amount"]) for i in a.get("/api/spending?month=2026-12")["items"]]


@pytest.mark.parametrize("text", [insta_in(300), insta_out(300)], ids=["in", "out"])
def test_nothing_counts_before_the_answer(ready, text):
    before = money(ready)
    assert ingest(ready, text) == "pending"
    assert money(ready) == before and ledger(ready) == [] and ready.get("/api/dashboard")["to_confirm"] == 1
    assert "what this transfer was for" in newest(ready, "pending")["reason"]
    for wrong in ({}, {"about": "maybe"}, {"about": "debt"}, {"about": "debt", "uid": "QQQ"}, {"about": "bill"}, {"about": "bill", "bill_id": 99}):
        assert answer(ready, 422, **wrong)["error"]
    assert money(ready) == before


def test_in_without_a_debt(ready):
    before = money(ready)
    ingest(ready, insta_in(300))
    answer(ready, about="none")
    assert ready.bank_balance() == 10300 and newest(ready)["fee"] == 0 and ledger(ready) == []
    assert ready.get("/api/dashboard")["to_confirm"] == 0
    ready.post(f"/api/bank-sms/{newest(ready)['id']}/undo")
    assert money(ready) == before


def test_out_takes_the_fee_too(ready):
    before = money(ready)
    ingest(ready, insta_out(700))
    assert newest(ready, "pending")["fee"] == .7 and newest(ready, "pending")["bank_preview"]["after"] == 9299.3
    answer(ready, about="none")
    assert ready.bank_balance() == 9299.3
    assert sorted(ledger(ready)) == [("InstaPay fee", .7), ("InstaPay transfer", 700)]
    assert_disc_adds_up(ready)
    ready.post(f"/api/bank-sms/{newest(ready)['id']}/undo")
    assert money(ready) == before and ledger(ready) == []


@pytest.mark.parametrize("amount, extra, left", [(200, None, 300), (500, None, 0), (650, "debt", -150), (650, "none", 0)])
def test_someone_pays_back(ready, amount, extra, left):
    person(ready, gave=500)
    before = money(ready)
    ingest(ready, insta_in(amount))
    suggested = newest(ready, "pending")["suggest"]
    assert (suggested["about"], suggested["uid"], suggested["why"]) == ("debt", "SAM", "name")
    if extra:
        assert "150.00 more than they owe you" in answer(ready, 422, about="debt", uid="SAM")["error"]
        assert money(ready) == before
    answer(ready, about="debt", uid="SAM", **({"extra": extra} if extra else {}))
    assert owes(ready) == left and ready.bank_balance() == 10000 + amount
    assert_disc_adds_up(ready)
    ready.post(f"/api/bank-sms/{newest(ready)['id']}/undo")
    assert money(ready) == before


@pytest.mark.parametrize("amount, extra, left, spent", [(200, None, -300, 0), (500, None, 0, 0), (650, "debt", 150, 0), (650, "none", 0, 150)])
def test_i_pay_back(ready, amount, extra, left, spent):
    person(ready, got=500)
    before = money(ready)
    ingest(ready, insta_out(amount))
    if extra:
        assert "150.00 more than you owe" in answer(ready, 422, about="debt", uid="SAM")["error"]
    answer(ready, about="debt", uid="SAM", **({"extra": extra} if extra else {}))
    fee = instapay.fee(amount)
    assert owes(ready) == left and ready.bank_balance() == round(10000 - amount - fee, 2)
    assert sorted(ledger(ready)) == sorted([("InstaPay fee", fee)] + ([("InstaPay transfer", spent)] if spent else []))
    ready.post(f"/api/bank-sms/{newest(ready)['id']}/undo")
    assert money(ready) == before and ledger(ready) == []


@pytest.mark.parametrize("amount", [400, 380, 450])
def test_it_pays_a_bill(ready, amount):
    bill = ready.budget(400, "Power", category="Utilities", billing_day=10)
    before, free = money(ready), ready.disc
    ingest(ready, insta_out(amount))
    suggested = newest(ready, "pending")["suggest"]
    assert suggested["bills"] == [{"id": bill, "name": "Power", "category": "Utilities", "left": 400}]
    assert (suggested["about"], suggested["bill"]) == ("", bill if amount == 400 else None)
    answer(ready, about="bill", bill_id=bill)
    item = ready.get("/api/budget")["items"][0]
    assert item["is_checked"] and ready.disc == round(free + 400 - amount - instapay.fee(amount), 2)
    assert newest(ready)["title"] == "Power"
    assert sum(a for _, a in ledger(ready)) == round(amount + instapay.fee(amount), 2), "the bill and the transfer are one spend"
    assert_disc_adds_up(ready)
    assert "Undo" in ready.post(f"/api/bank-sms/{newest(ready)['id']}/subscription", {"yes": False}, status=422)["error"]
    ready.post(f"/api/bank-sms/{newest(ready)['id']}/undo")
    assert money(ready) == before and ledger(ready) == [] and not ready.get("/api/budget")["items"][0]["is_checked"]


def test_a_paid_bill_or_money_in_is_no_choice(ready):
    bill = ready.budget(400, "Power", category="Utilities")
    ingest(ready, insta_in(400))
    assert newest(ready, "pending")["suggest"]["bills"] == []
    answer(ready, 422, about="bill", bill_id=bill)
    answer(ready, about="none")
    ready.post(f"/api/budget/{bill}/check")
    ingest(ready, insta_out(400))
    assert newest(ready, "pending")["suggest"]["bills"] == []
    answer(ready, 422, about="bill", bill_id=bill)


def test_the_same_bill_next_time():
    past = [{"name": "", "amount": 410, "about": "bill", "uid": "", "bill": 7}]
    bills = [{"id": 3, "left": 410}, {"id": 7, "left": 400}]
    assert instapay.likely_bill(410, bills, past) == 7
    assert instapay.likely_bill(410, bills[:1], past) is None, "paid already, and another bill is only a guess"
    assert instapay.likely_bill(410, bills, []) == 3 and instapay.likely_bill(99, bills, []) is None


def test_a_few_words(ready):
    ingest(ready, insta_out(200))
    answer(ready, about="none", words="  A gift   for Mona ")
    assert newest(ready)["title"] == "A gift for Mona" and ("A gift for Mona", 200) in ledger(ready)


def test_a_loan_to_someone_is_no_spending(ready):
    person(ready)
    free = ready.disc
    ingest(ready, insta_out(1000))
    answer(ready, about="debt", uid="SAM")
    assert owes(ready) == 1000 and ready.disc == free - 1 and ledger(ready) == [("InstaPay fee", 1)]


def test_what_was_typed_in_debts_is_not_doubled(ready):
    person(ready, gave=500)
    ready.post("/api/debt-transaction", {"uid": "SAM", "type": "Got", "amount": 500, "date": "2026-12-10", "description": "Invented"})
    ingest(ready, insta_in(500))
    assert newest(ready, "pending")["suggest"]["typed"] == ["SAM"]
    answer(ready, about="debt", uid="SAM")
    assert owes(ready) == 0 and newest(ready)["result"]["debt_existing"]


def test_own_accounts(ready):
    ready.post("/api/accounts", {"kind": "bank", "name": "Two", "balance": 50, "sms_digits": "6666"})
    ingest(ready, insta_out(200, ref="abc123"))
    answer(ready, about="own")
    ingest(ready, insta_in(200, ref="abc123").replace("4444", "6666"))
    assert newest(ready, "pending")["suggest"]["about"] == "own"
    answer(ready, about="own")
    assert money(ready)["banks"] == [9799.5, 250] and ledger(ready) == [("InstaPay fee", .5)]


def test_a_later_bank_figure_counts_it_once(ready):
    """The debit card's figure already has the transfer and its fee, though the user hasn't confirmed it yet."""
    ingest(ready, insta_out(3000, at="10-12-2026 11:00"))
    assert ingest(ready, debit_card(100, 6897)) == "applied", "the gap is explained by what waits"
    assert ready.bank_balance() == 6897
    answer(ready, about="none")
    assert ready.bank_balance() == 6897 and ("InstaPay fee", 3) in ledger(ready)


def test_a_typed_spend_still_gets_its_fee(ready):
    bank = ready.get("/api/accounts")["banks"][0]["id"]
    ready.post("/api/spending", {"amount": 700, "source": "bank", "account_id": bank, "take_off": True, "merchant": "Plumber"})
    ingest(ready, insta_out(700))
    answer(ready, about="none")
    assert ready.bank_balance() == 9299.3 and sorted(x[1] for x in ledger(ready)) == [.7, 700]
    ready.post(f"/api/bank-sms/{newest(ready)['id']}/undo")
    assert ready.bank_balance() == 9300


def test_older_apps_still_answer_money_in(ready):
    person(ready, gave=500)
    ingest(ready, insta_in(100))
    answer(ready, **{"as": "person", "uid": "SAM"})
    ingest(ready, insta_in(100, ref="99aa88bb"))
    answer(ready, **{"as": "money"})
    assert owes(ready) == 400 and ready.bank_balance() == 10200


# ── learning ─────────────────────────────────────────────────────────────────

def test_it_learns_what_a_sender_is_about(ready):
    person(ready, "MOM", "Somebody Else", gave=5000)
    ingest(ready, insta_in(100, name="M SAMPLE"))
    assert newest(ready, "pending")["suggest"]["about"] == ""
    answer(ready, about="debt", uid="MOM")
    ingest(ready, insta_in(250, name="M SAMPLE", ref="aa11"))
    got = newest(ready, "pending")["suggest"]
    assert (got["about"], got["uid"], got["why"]) == ("debt", "MOM", "name_before")


def test_rules_of_the_suggestion():
    people = [{"uid": "AAA", "balance": -500.0}, {"uid": "BBB", "balance": -80.0}, {"uid": "CCC", "balance": 300.0}]
    out = lambda amount, past=(): instapay.suggest(amount=amount, name="", incoming=False, past=list(past), people=people)  # noqa: E731
    said = lambda about, uid="", amount=900.0: {"name": "", "amount": amount, "about": about, "uid": uid}  # noqa: E731
    assert (out(500)["uid"], out(500)["why"]) == ("AAA", "exact")
    assert out(450)["about"] == ""
    assert out(900, [said("none")])["about"] == "", "once says nothing yet"
    assert out(900, [said("none")] * 2) == {"about": "none", "uid": "", "why": "amount_before"}
    assert out(900, [said("debt", "BBB")] * 3)["uid"] == "BBB"
    assert out(900, [said("debt", "CCC")] * 3) == {"about": "none", "uid": "CCC", "why": "settled"}, "nothing is owed to them"
    assert out(900, [said("none"), said("debt", "AAA")])["about"] == "", "no clear habit"
    assert instapay.likely_people(90, False, people, []) == ["BBB", "AAA", "CCC"]


def test_a_debt_typed_before_is_told_as_yes_not_as_its_number(ready):
    """The phone app reads a yes or no there: a number broke its whole page."""
    person(ready, gave=500)
    ready.post("/api/debt-transaction", {"uid": "SAM", "type": "Got", "amount": 200, "date": "2026-12-10", "description": "Invented"})
    ingest(ready, insta_in(200))
    assert newest(ready, "pending")["suggest"]["typed"] == ["SAM"]
    answer(ready, about="debt", uid="SAM")
    assert newest(ready)["result"]["debt_existing"] is True and owes(ready) == 300
