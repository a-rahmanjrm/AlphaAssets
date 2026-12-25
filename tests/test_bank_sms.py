"""Bank SMS: parsing, auto-apply, undo, duplicates. All messages, names and numbers are invented."""
import pytest

import conftest
from conftest import assert_disc_adds_up


# ── invented messages in the bank's formats ──────────────────────────────────

def charge(amount, shop="SAMPLE SHOP", digits="1111", at="10/12/26 at 11:30", available=None, cur="EGP"):
    tail = f" Card available limit is EGP {available:.2f}." if available is not None else ""
    return f"Your credit card ending with#{digits} was charged for {cur} {amount:.2f} at {shop} on {at}.{tail}"


def refund(amount, digits="1111", at="10/12/26 at 11:40"):
    return f"Your credit card ending with#{digits} was credited with EGP {amount:.2f} on {at}."


def payment(amount, digits="1111", day="10-12-26"):
    return f"تم سداد مبلغ {amount:.2f} جم فى بطاقتكم الائتمانية المنتهية بـ {digits} بتاريخ {day}"


def move(amount, word="debited", digits="4444", day="10 DEC 2026", detail="transfer to another account"):
    return (f"Your account ending with ********{digits} is {word} with amount EGP {amount:,.2f}"
            f"{'DR' if word == 'debited' else 'CR'} On {day} with {detail}.")


def debit_card(amount, balance, shop="SAMPLE MART", at="10/12/26 11:50", digits="5555"):
    return (f"تم خصم EGP {amount:.2f} من بطاقة الخصم المباشر # **{digits} باستخدام Apple Pay عند {shop} "
            f"في {at} الرصيد المتاح EGP{balance:.2f}.")


def debit_refund(amount, balance=None, digits="5555"):
    tail = f" . الرصيد المتاح EGP {balance:.2f}" if balance is not None else ""
    return f"تم اضافة المعاملة من SAMPLE MART بقيمة EGP {amount:.2f} إلى بطاقتك المنتهية بـ **{digits}{tail}"


def insta_out(amount, ref="0a1b2c3d", at="10-12-2026 11:55"):
    return (f"يرجى العلم انه تم تنفيذ تحويل لحظي بمبلغ {amount:.2f} جم من حسابك المنتهي بـ ********4444 "
            f"برقم مرجعي {ref} بتاريخ {at}")


def insta_in(amount, name="SAMPLE PERSON", ref="4e5f6a7b", at="10-12-2026 11:56"):
    return (f"يرجى العلم انه تم تنفيذ تحويل لحظي بمبلغ {amount:.2f} جم إلى حسابك المنتهي بـ ********4444 "
            f"من {name} برقم مرجعي {ref} بتاريخ {at}")


@pytest.mark.parametrize("text,expected", [
    (charge(1200, available=800), {"kind": "card_charge", "amount": 1200, "digits": "1111", "merchant": "SAMPLE SHOP",
                                   "event_at": "2026-12-10 11:30", "card_available": 800, "direction": "debit"}),
    (charge(9.99, cur="USD"), {"kind": "card_charge", "currency": "USD", "amount": 9.99}),
    (refund(50), {"kind": "card_refund", "amount": 50, "direction": "credit"}),
    (payment(5000), {"kind": "card_payment", "amount": 5000, "event_at": "2026-12-10"}),
    (move(5000), {"kind": "account_debit", "amount": 5000, "digits": "4444", "event_at": "2026-12-10"}),
    (move(5000, "credited"), {"kind": "account_credit", "direction": "credit"}),
    (debit_card(125, 6000), {"kind": "debit_card", "amount": 125, "bank_balance": 6000, "merchant": "SAMPLE MART",
                             "digits": "5555", "event_at": "2026-12-10 11:50"}),
    (debit_refund(5, 6005), {"kind": "debit_card_refund", "amount": 5, "bank_balance": 6005, "event_at": None}),
    (insta_out(100), {"kind": "instapay_out", "amount": 100, "ref": "0a1b2c3d", "event_at": "2026-12-10 11:55"}),
    (insta_in(2000), {"kind": "instapay_in", "counterparty": "SAMPLE PERSON", "ref": "4e5f6a7b", "digits": "4444"}),
    ("Win a sample gift! https://example.com", {"kind": "ad"}),
    ("Your branch appointment is tomorrow", {"kind": "notice"}),
    ("Your card was declined for EGP 50", {"kind": "unknown"}),
    ("", {"kind": "notice"}),
])
def test_parse(wfa, clock, text, expected):
    import bank_sms
    event = bank_sms.parse(text)
    assert set(bank_sms.EVENT_FIELDS) <= set(event)
    assert {k: event[k] for k in expected} == expected


def test_arabic_digits_and_split(wfa):
    import bank_sms
    assert bank_sms.parse(payment(5000).replace("5000.00", "٥٠٠٠.٠٠"))["amount"] == 5000
    assert len(bank_sms.split_messages(charge(1) + "\n" + move(2) + "\n\n" + insta_out(3))) == 3


# ── applying ─────────────────────────────────────────────────────────────────

@pytest.fixture
def ready(fresh):
    """Payroll with 10,000 (numbers 4444 and 5555) and a card of 10,000 (1111)."""
    a = fresh
    bank = a.get("/api/accounts")["banks"][0]
    a.put(f"/api/accounts/{bank['id']}", {"name": bank["name"], "sms_digits": "4444,5555"})
    a.bank(10000)
    a.setup_card()
    a.token = a.post("/api/bank-sms/token")["token"]
    return a


def ingest(api, text, **extra):
    r = api.app.app.test_client().post("/api/bank-sms/ingest", json={"text": text, **extra},
                                       headers={"Authorization": f"Bearer {api.token}"})
    assert r.status_code == 200, r.get_data(as_text=True)
    return conftest.strict_json(r)["status"]


def paste(api, *texts):
    return api.post("/api/bank-sms/paste", {"text": "\n\n".join(texts)})


def newest(api, status="applied"):
    return max(api.get("/api/bank-sms")[status], key=lambda m: m["id"])


def money(api):
    acc = api.get("/api/accounts")
    return {"banks": [b["balance"] for b in acc["banks"]], "cards": [c["available"] for c in acc["cards"]],
            "people": [p["balance"] for p in api.get("/api/persons")], "disc": api.disc}


@pytest.mark.parametrize("text,bank,card", [
    (charge(300), 10000, 9700), (refund(300), 10000, 10300), (payment(300), 10000, 10300),
    (move(300), 9700, 10000), (debit_card(300, 9650), 9650, 10000), (debit_refund(300), 10300, 10000),
    (insta_out(300), 9700, 10000), (insta_in(300), 10300, 10000), (charge(300, available=9600), 10000, 9600),
], ids=["charge", "refund", "payment", "account debit", "debit card", "debit refund", "instapay out",
        "instapay in", "charge with the bank's limit"])
def test_apply_undo_reapply(ready, text, bank, card):
    a = ready
    before = money(a)
    assert ingest(a, text) == "applied"
    after = money(a)
    assert (after["banks"][0], after["cards"][0]) == (bank, card)
    assert_disc_adds_up(a)
    m = newest(a)
    a.post(f"/api/bank-sms/{m['id']}/undo")
    assert money(a) == before
    a.post(f"/api/bank-sms/{m['id']}/undo", status=422)
    a.post(f"/api/bank-sms/{m['id']}/apply", {"as": "money"} if "300.00 جم إلى" in text else
           {"bank_already": True} if "سداد" in text else {})
    assert (money(a)["banks"][0], money(a)["cards"][0]) == (
        bank, card if card != 9600 else a.get("/api/accounts")["cards"][0]["available"])
    assert_disc_adds_up(a)


def test_duplicates(ready):
    a = ready
    assert ingest(a, charge(100)) == "applied"
    assert ingest(a, charge(100)) == "duplicate"
    assert paste(a, charge(100), charge(100, at="10/12/26 at 11:31"))["duplicates"] == 1
    assert a.card()["available"] == 9800
    # Two equal refunds with no time are both real.
    assert [ingest(a, debit_refund(5)) for _ in range(2)] == ["applied", "applied"]
    assert a.bank_balance() == 10010
    assert paste(a, debit_refund(5))["added"] == 0


def test_payment_pairs_with_its_account_debit(ready):
    a = ready
    a.charge(1000)
    before = a.disc
    ingest(a, payment(1000))
    ingest(a, move(1000))
    assert (a.bank_balance(), a.card()["available"], a.disc) == (9000, 10000, before)
    assert newest(a)["pair"]["kind"] == "card_payment"


def test_waiting_kinds(ready):
    a = ready
    before = money(a)
    for text in (move(9000, "credited", detail="salary"), charge(10, cur="USD"), "Unreadable charged EGP 5 sample"):
        assert ingest(a, text) == "pending"
    assert ingest(a, "Sample offer https://example.com") == "ignored"
    assert money(a) == before
    usd = next(m for m in a.get("/api/bank-sms")["pending"] if m["currency"] == "USD")
    a.post(f"/api/bank-sms/{usd['id']}/apply", {}, status=422)
    a.post(f"/api/bank-sms/{usd['id']}/apply", {"amount": float("nan")}, status=422)
    a.post(f"/api/bank-sms/{usd['id']}/apply", {"amount": 500})
    assert a.card()["available"] == 9500


def test_unknown_number_picked_once(ready):
    a = ready
    a.post("/api/accounts", {"kind": "card", "name": "Two", "credit_limit": 5000})
    for i in (1, 2):
        assert ingest(a, charge(100, digits="2222", at=f"10/12/26 at 11:3{i}")) == "pending"
    two = a.card(1)["id"]
    m = newest(a, "pending")
    assert a.post(f"/api/bank-sms/{m['id']}/apply", {"account_id": two, "remember": True})["also_applied"] == 1
    assert a.card(1)["available"] == 4800 and a.card(1)["sms_digits"] == "2222"


def test_older_than_the_last_check_moves_nothing(ready):
    before = money(ready)
    paste(ready, debit_card(100, 1, at="01/12/26 10:00"))
    assert newest(ready)["result"]["included"] is True and money(ready) == before


def test_ignore_restore(ready):
    ingest(ready, charge(10, cur="USD"))
    i = newest(ready, "pending")["id"]
    ready.post(f"/api/bank-sms/{i}/ignore")
    ready.post(f"/api/bank-sms/{i}/ignore", status=422)
    ready.post(f"/api/bank-sms/{i}/restore")
    ready.post(f"/api/bank-sms/{i}/restore", status=422)
    assert ready.post("/api/bank-sms/ignore-older")["ignored"] == 0
    assert ready.raw("POST", "/api/bank-sms/9999/undo").status_code == 404


def test_money_in_pays_a_debt(ready):
    a = ready
    a.post("/api/persons", {"uid": "SAM", "full_name": "Sample Person"})
    a.post("/api/debt-transaction", {"uid": "SAM", "type": "Gave", "amount": 500})
    before = money(a)
    ingest(a, insta_in(200))
    now = money(a)
    assert (now["banks"][0], now["people"], now["disc"]) == (10200, [300], before["disc"])
    a.post(f"/api/bank-sms/{newest(a)['id']}/undo")
    assert money(a) == before


def test_own_transfer(ready):
    a = ready
    b = a.post("/api/accounts", {"kind": "bank", "name": "Two", "balance": 50, "sms_digits": "6666"})
    assert b["ok"]
    ingest(a, insta_out(200, ref="abc123"))
    ingest(a, insta_in(200, ref="abc123").replace("4444", "6666"))
    assert money(a)["banks"] == [9800, 250]


def test_card_holder_owes_the_charge(ready):
    a = ready
    a.post("/api/persons", {"uid": "SAM", "full_name": "Sample Person"})
    c = a.card()
    ingest(a, charge(40, digits="1111", at="10/12/26 at 09:00"))
    a.put(f"/api/accounts/{c['id']}", {"name": c["name"], "credit_limit": 10000, "cutoff_day": 20,
                                       "sms_digits": "1111,2222",
                                       "holders": [{"digits": "2222", "uid": "SAM", "label": "Sample card"}]})
    before = money(a)
    ingest(a, charge(300, digits="2222"))
    now = money(a)
    assert (now["people"], now["cards"], now["disc"]) == ([300], [9660], before["disc"])
    ingest(a, refund(100, digits="2222"))
    assert money(a)["people"] == [200]
    for _ in range(2):
        a.post(f"/api/bank-sms/{newest(a)['id']}/undo")
    assert money(a) == before


def test_subscription_is_ticked_and_unticked(ready):
    a = ready
    i = a.budget(200, "Netflix", category="Subscriptions", billing_day=9)
    ingest(a, charge(250, "NETFLIX.COM"))
    assert a.get("/api/budget")["items"][0]["is_checked"] == 1
    m = newest(a)
    a.post(f"/api/bank-sms/{m['id']}/update-subscription")
    row = a.get("/api/budget")["items"][0]
    assert (row["id"], row["amount"], row["billing_day"]) == (i, 250, 10)
    a.post(f"/api/bank-sms/{m['id']}/undo")
    assert a.get("/api/budget")["items"][0]["is_checked"] == 0


def test_token_rules(ready):
    http = ready.app.app.test_client()
    assert http.post("/api/bank-sms/ingest", json={"text": charge(1)}).status_code == 401
    assert http.post("/api/bank-sms/ingest", json={"text": charge(1), "token": "nope"}).status_code == 401
    assert http.post("/api/bank-sms/ingest", json={"text": " ", "token": ready.token}).status_code == 400
    ready.post("/api/bank-sms/token", {"device": "toaster"}, status=400)
    ready.delete("/api/bank-sms/token")
    assert http.post("/api/bank-sms/ingest", json={"text": charge(1), "token": ready.token}).status_code == 401


def test_android_resend_is_a_duplicate(ready, clock):
    ready.token = ready.post("/api/bank-sms/token", {"device": "android"})["token"]
    ms = int(clock.now.timestamp() * 1000) - 3600_000
    assert ingest(ready, debit_refund(5), received_at=ms) == "applied"
    assert ingest(ready, debit_refund(5), received_at=ms + 60_000) == "duplicate"
    assert ingest(ready, debit_refund(5), received_at=ms + 600_000) == "applied"


def test_empty_paste(fresh):
    fresh.post("/api/bank-sms/paste", {"text": "  "}, status=400)


@pytest.mark.parametrize("order", ["newest first", "oldest first"])
def test_undo_two_bank_figures(ready, order):
    a = ready
    ingest(a, debit_card(100, 9900, at="10/12/26 11:00"))
    ingest(a, debit_card(50, 9850, at="10/12/26 11:30"))
    ids = sorted(m["id"] for m in a.get("/api/bank-sms")["applied"])
    for i in ids if order == "oldest first" else ids[::-1]:
        a.post(f"/api/bank-sms/{i}/undo")
    assert a.bank_balance() == 10000


def test_five_digit_numbers(wfa):
    import bank_sms
    assert bank_sms.parse(charge(10, digits="12345"))["kind"] == "card_charge"


def test_backfill_puts_earlier_charges_on_the_holder(ready):
    a = ready
    c = a.card()
    ingest(a, charge(40))
    a.post("/api/persons", {"uid": "SAM", "full_name": "Sample Person"})
    r = a.put(f"/api/accounts/{c['id']}", {"name": c["name"], "credit_limit": 10000, "cutoff_day": 20, "holders": [
        {"digits": "1111", "uid": "SAM", "backfill": True}]})
    assert r["backfilled"] == {"count": 1, "total": 40}
    assert money(a)["people"] == [40] and money(a)["disc"] == 10000


def test_late_payment_sms_is_not_counted_twice(ready):
    """The bank's limit on a later charge already had the payment; its own SMS comes after."""
    a = ready
    a.charge(1000)
    ingest(a, charge(100, available=9900))          # 9000 − 100, but the bank says 9900: paid 1000
    assert a.card()["available"] == 9900
    ingest(a, payment(1000))
    assert a.card()["available"] == 9900
    a.post(f"/api/bank-sms/{newest(a)['id']}/undo")
    assert a.card()["available"] == 9900            # back to the bank's figure


# ── senders the user adds, for any bank ──

def test_a_sender_can_be_added_for_any_bank(fresh):
    assert fresh.get("/api/bank-sms/senders") == {"senders": ["CIB"], "own": [], "phone_linked": False}
    r = fresh.post("/api/bank-sms/senders", {"name": " sample  bank "})
    assert (r["senders"], r["own"]) == (["SAMPLE BANK", "CIB"], ["SAMPLE BANK"])
    assert fresh.post("/api/bank-sms/senders", {"name": "19000"})["own"] == ["SAMPLE BANK", "19000"], "a short number is a bank's too"
    for bad in ("", "x", "+201000000000", "01000000000", "1234567", "MORE THAN ELEVEN", "<b>x</b>", None, 5, "sample bank", "cib"):
        fresh.post("/api/bank-sms/senders", {"name": bad}, status=400)
    assert fresh.http.delete("/api/bank-sms/senders", json={"name": "CIB"}).status_code == 400
    assert fresh.http.delete("/api/bank-sms/senders", json={"name": "sample bank"}).get_json()["own"] == ["19000"]
    assert fresh.get("/api/bank-sms/senders")["senders"] == ["19000", "CIB"]


@pytest.mark.parametrize("words, left", [
    ("You have exceeded your credit card limit by EGP 341.20.", -341.2),
    ("You exceeded your limit of EGP 50,000 by EGP 512.10.", -512.1),
    ("Your card is over its limit by 512.10 and the available international limit to use is EGP 90,000", -512.1),
    ("Available limit is -EGP 75.50", -75.5),
    ("وقد تم تجاوز الحد الائتماني بمبلغ 118.45 جم", -118.45),
    ("بطاقتك متجاوزة للحد المسموح به بمقدار 99.5 جنيه", -99.5),
    ("Available limit is EGP 900.00", 900.0),
    ("The available international limit is EGP 90,000", None),
    ("You reached your limit of EGP 50,000.", None),
])
def test_over_the_limit_in_any_banks_words(wfa, words, left):
    import llm_reader
    text = f"Your credit card ending 6034 was charged for EGP 220.75 at SAMPLE GROCER on 04/12/26. {words}"
    form = {"kind": "card_purchase", "amount": "220.75", "digits": "6034", "name": "SAMPLE GROCER", "balance": None, "category": "groceries"}
    event = llm_reader.settle(form, text, llm_reader.date(2026, 12, 5))
    assert (event["kind"], event["amount"], event["unsure"]) == ("card_charge", 220.75, False)
    assert event["card_available"] == (left if "limit " in words and " by " in words or "حد" in words else None), \
        "a figure the model left out is only added when the card is over"
    assert llm_reader.stated_balance(text) == left
    if left is not None:
        event = llm_reader.settle({**form, "balance": str(abs(left))}, text, llm_reader.date(2026, 12, 5))
        assert event["card_available"] == left
        shape = llm_reader.make_shape(event, text)
        again = llm_reader.match_shape(shape, text.replace("220.75", "18.00").replace("SAMPLE GROCER", "OTHER SHOP"), llm_reader.date(2026, 12, 5))
        assert (again["amount"], again["card_available"], again["merchant"]) == (18, left, "OTHER SHOP")
