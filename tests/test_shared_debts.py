"""Debts two people keep together, phone numbers and the day a debt is paid back
(features/shared_debts.py, features/phones.py). All people and numbers are invented."""
import importlib
import sqlite3

import pytest

from conftest import ADMIN, USER, Api, assert_disc_adds_up, strict_json

A_NAME, B_NAME = ADMIN[0], USER[0]
A_PHONE, B_PHONE = "+201000000001", "+201000000002"


@pytest.fixture
def now(wfa, clock, monkeypatch):
    for name in ("shared_debts", "alerts"):
        module = importlib.import_module(f"features.{name}")
        monkeypatch.setattr(module, "date", wfa.date)
        if name == "alerts":
            monkeypatch.setattr(module, "datetime", wfa.datetime)
    return clock


@pytest.fixture
def clean(wfa):
    yield
    wfa.auth._execute("DELETE FROM debt_links")
    wfa.auth._execute("DELETE FROM throttle")
    wfa.auth._execute("UPDATE users SET phone_confirmed = 0, findable = 1")


@pytest.fixture
def a(admin, now, clean):
    return admin


@pytest.fixture
def b(user, now, clean):
    return user


def confirm_numbers(wfa):
    for name in (A_NAME, B_NAME):
        assert wfa.auth.confirm_phone(wfa.auth.get_user_by_name(name)["id"]) is None


def lend(api, amount, name="Samir", kind="Gave", **extra):
    return api.post("/api/debt-transaction", {"name": name, "type": kind, "amount": amount, "description": "Invented", **extra})


def asks(api):
    return api.get("/api/debts/asks")["asks"]


def answer(api, yes, status=200, index=0, **extra):
    return api.post(f"/api/debts/asks/{asks(api)[index]['id']}", {"yes": yes, **extra}, status)


def people(api):
    return {p["full_name"]: p for p in api.get("/api/persons?include_archived=1")}


def balance(api, name):
    return people(api)[name]["balance"]


def rows(api, uid):
    return api.get(f"/api/persons/{uid}/transactions")["transactions"]


def connected(a, b, amount=500, **extra):
    """a lent *amount* to b, both agree. Returns a's uid for b, and b's uid for a."""
    uid = lend(a, amount, **extra)["uid"]
    a.post(f"/api/persons/{uid}/connect", {"who": B_NAME})
    return uid, answer(b, True)["uid"]


# ── phone numbers ────────────────────────────────────────────────────────────

@pytest.mark.parametrize("typed,kept", [
    ("01012345678", "+201012345678"), ("010 1234 5678", "+201012345678"), ("+20 010-1234-5678", "+201012345678"),
    ("00201012345678", "+201012345678"), ("201012345678", "+201012345678"), ("1012345678", "+201012345678"),
    ("٠١٠١٢٣٤٥٦٧٨", "+201012345678"), ("\u202a+20 10 12345678\u202c", "+201012345678"),
    ("+966 050 123 4567", "+966501234567"), ("+1 (415) 555-2671", "+14155552671"), ("+39 06 1234 5678", "+390612345678"),
    ("0223456789", ""), ("12", ""), ("", ""), ("+20 10 1234", ""), ("call me", ""), ("+" + "9" * 30, ""), ("010123456789", ""),
])
def test_one_way_to_write_a_number(wfa, typed, kept):
    phones = importlib.import_module("features.phones")
    assert phones.parse(typed) == kept
    if kept:
        assert phones.parse(phones.show(kept)) == kept


def test_a_number_without_a_code_is_from_the_persons_own_country(wfa):
    phones = importlib.import_module("features.phones")
    assert phones.parse("0501234567", "+966509999999") == "+966501234567"
    assert phones.whatsapp("+201012345678", "Hi & bye").startswith("https://wa.me/201012345678?text=Hi%20%26%20bye")


def test_pages_ask_once_for_the_number_and_the_api_goes_on(wfa, b):
    uid = wfa.auth.get_user_by_name(B_NAME)["id"]
    wfa.auth._execute("UPDATE users SET phone = NULL WHERE id = ?", (uid,))
    try:
        r = b.raw("GET", "/debts?x=1")
        assert r.status_code == 302 and "/account/phone?next=/debts" in r.headers["Location"].replace("%2F", "/")
        b.get("/api/persons")                                     # an older app doesn't know the question
        lend(b, 50)
        assert "country code" in b.http.post("/account/phone", data={"phone": "123"}).text
        assert b.http.post("/account/phone?next=/debts", data={"phone": "٠١٠٠٠٠٠٠٠٠٢"}).headers["Location"] == "/debts"
        assert wfa.auth.get_user(uid)["phone"] == B_PHONE and b.raw("GET", "/debts").status_code == 200
    finally:
        wfa.auth.set_phone(uid, B_PHONE)


def test_the_whatsapp_code_goes_to_an_owner_who_shows_their_number(wfa, a, b):
    a.put("/api/account/phone", {"phone": A_PHONE, "show": False})
    assert b.get("/api/account/phone")["whatsapp"] == ""
    a.put("/api/account/phone", {"phone": A_PHONE, "show": True})
    link, user = b.get("/api/account/phone")["whatsapp"], wfa.auth.get_user_by_name(B_NAME)
    assert link.startswith("https://wa.me/201000000001?text=") and user["phone_code"] in link
    row = next(u for u in a.get("/api/users") if u["username"] == B_NAME)
    assert (row["phone"], row["phone_confirmed"], row["phone_code"]) == ("+20 10 0000 0002", 0, user["phone_code"])
    a.post(f"/api/users/{user['id']}/phone")
    mine = b.get("/api/account/phone")
    assert mine["confirmed"] and mine["whatsapp"] == ""
    b.put("/api/account/phone", {"phone": B_PHONE})               # the same number again changes nothing
    assert b.get("/api/account/phone")["confirmed"]
    b.put("/api/account/phone", {"phone": "010 0000 0003"})       # another one must be confirmed again
    assert not b.get("/api/account/phone")["confirmed"]
    b.put("/api/account/phone", {"phone": B_PHONE})
    a.put("/api/account/phone", {"phone": A_PHONE, "show": False})


def test_a_confirmed_number_belongs_to_one_person(wfa, a, b):
    confirm_numbers(wfa)
    other = wfa.auth.create_user("walk.twin", "twin-test-pw", phone=B_PHONE)
    try:
        assert "already confirmed for" in a.post(f"/api/users/{other}/phone", status=400)["error"]
        assert a.post("/api/people/find", {"who": B_PHONE})["found"]["username"] == B_NAME
        with pytest.raises(sqlite3.IntegrityError):
            wfa.auth._execute("UPDATE users SET phone_confirmed = 1 WHERE id = ?", (other,))
    finally:
        wfa.auth.delete_user(other)


def test_only_the_people_who_manage_accounts_confirm_numbers(wfa, a, b):
    owner = wfa.auth.get_user_by_name(A_NAME)["id"]
    assert b.raw("POST", f"/api/users/{owner}/phone").status_code == 403
    assert a.raw("POST", f"/api/users/{owner}/phone").status_code == 403


# ── finding people ───────────────────────────────────────────────────────────

def test_finding_is_exact_and_can_be_switched_off(wfa, a, b):
    find = lambda who: a.post("/api/people/find", {"who": who})["found"]     # noqa: E731
    assert find(B_NAME) == {"username": B_NAME, "confirmed": False} and find(f"@{B_NAME.upper()}")
    assert find(B_NAME[:-1]) is None and find(A_NAME) is None
    assert find(B_PHONE) is None                                   # nobody showed yet that it is theirs
    confirm_numbers(wfa)
    assert find("0100 000 0002") == {"username": B_NAME, "confirmed": True}
    b.put("/api/account/findable", {"on": False})
    assert find(B_NAME) is None and find(B_PHONE) is None
    a.post("/api/people/find", {"who": "x"}, 422)
    a.post("/api/people/find", {"who": 5}, 422)


def test_nobody_can_try_out_who_is_here(a, b):
    codes = [a.raw("POST", "/api/people/find", {"who": f"name{i}"}).status_code for i in range(40)]
    assert codes[:29] == [200] * 29 and codes[-1] == 429


def test_a_new_person_with_a_number_is_looked_up(wfa, a, b):
    confirm_numbers(wfa)
    assert lend(a, 100, phone="01000000002")["match"] == {"username": B_NAME}
    assert lend(a, 100, phone="01000000002")["match"] == {"username": B_NAME}
    assert lend(a, 100, "Someone", phone="01055555555")["match"] is None
    assert lend(a, 100, "Samir")["match"] is None                 # only asked about when a number was given now
    assert a.post("/api/debt-transaction", {"name": "X", "type": "Gave", "amount": 5, "phone": "12", "description": "Invented"}, 400)["error"].startswith("Type the number")
    assert people(a)["Samir"]["phone"] == B_PHONE and "X" not in people(a)


# ── asking and answering ─────────────────────────────────────────────────────

def test_the_lender_has_it_at_once_the_borrower_after_yes(a, b):
    a.bank(5000)
    b.bank(5000)
    uid = lend(a, 500, due="2027-01-05", description="Laptop")["uid"]
    assert a.post(f"/api/persons/{uid}/connect", {"who": B_NAME}) == {"ok": True, "username": B_NAME, "asked": 500}
    assert a.disc == 5500 and b.disc == 5000 and people(b) == {}
    assert people(a)["Samir"]["user"] == {"username": B_NAME, "waiting": 1}
    ask = asks(b)[0]
    assert (ask["ask"], ask["from"], ask["i_gave"], ask["amount"], ask["due"], ask["description"], ask["person"], ask["first"]) == \
        ("new", A_NAME, False, 500, "2027-01-05", "Laptop", None, True)
    assert ask["text"] == f"They say they gave you {ask['currency']} 500, so you owe it to them."
    assert asks(a) == []
    got = answer(b, True)
    assert got["full_name"] == A_NAME and got["balance"] == -500 and b.disc == 4500
    mine = rows(b, got["uid"])[0]
    assert (mine["txn_type"], mine["due_date"], mine["description"], mine["shared"]) == ("Got", "2027-01-05", "Laptop", "agreed")
    there = a.get(f"/api/persons/{uid}/transactions")
    assert there["transactions"][0]["shared"] == "agreed"
    assert there["person"]["shared"] == {"username": B_NAME, "phone": "", "agreed": 500, "waiting": 0, "rest": 0}
    assert asks(b) == [] and people(a)["Samir"]["user"]["waiting"] == 0
    assert_disc_adds_up(a)
    assert_disc_adds_up(b)


def test_nobody_sees_the_others_name_for_them(a, b):
    lend(a, 500, "That slow payer")
    uid = people(a)["That slow payer"]["uid"]
    a.post(f"/api/persons/{uid}/connect", {"who": B_NAME})
    assert "slow payer" not in b.raw("GET", "/api/debts/asks").text


def test_paying_back_is_confirmed_too(a, b):
    uid, there = connected(a, b)
    assert b.post(f"/api/persons/{there}/pay", {"amount": 200})["asked"] == "asked"
    assert balance(b, A_NAME) == -300 and balance(a, "Samir") == 500
    assert asks(a)[0]["text"].startswith("They say they paid you back") and asks(a)[0]["person"] == {"uid": uid, "full_name": "Samir", "sure": True}
    answer(a, True)
    assert balance(a, "Samir") == 300
    a.post(f"/api/persons/{uid}/settle")
    assert asks(b)[0]["text"].startswith("They say you paid them back")
    answer(b, True)
    assert balance(a, "Samir") == balance(b, A_NAME) == 0


def test_money_the_other_way_that_is_less_is_paying_back(a, b):
    uid, there = connected(a, b)
    a.post("/api/debt-transaction", {"uid": uid, "type": "Got", "amount": 200, "due": "2027-05-05", "description": "Invented"})
    assert asks(b)[0]["kind"] == "paid" and rows(a, uid)[0]["due_date"] == ""
    answer(b, True)
    a.post("/api/debt-transaction", {"uid": uid, "type": "Got", "amount": 900, "description": "Invented"})
    assert asks(b)[0]["kind"] == "debt" and asks(b)[0]["i_gave"]


def test_no_is_told_and_the_writer_decides(a, b):
    uid = lend(a, 500)["uid"]
    a.post(f"/api/persons/{uid}/connect", {"who": B_NAME})
    answer(b, False)
    assert people(b) == {} and balance(a, "Samir") == 500
    told = asks(a)[0]
    assert told["ask"] == "declined" and "still counts on your side" in told["text"] and told["has_row"]
    answer(a, False)                                               # keeps it
    assert asks(a) == [] and rows(a, uid)[0]["shared"] == "declined"
    assert a.get(f"/api/persons/{uid}/transactions")["person"]["shared"]["rest"] == 500
    assert a.post(f"/api/persons/{uid}/ask")["asked"] == 500       # asks once more
    answer(b, False)
    assert len(asks(a)) == 1
    answer(a, True)                                                # takes it off
    assert balance(a, "Samir") == 0 and rows(a, uid) == []


def test_deleting_tells_the_other_who_keeps_or_deletes_theirs(a, b):
    uid, there = connected(a, b)
    a.delete(f"/api/debt-transaction/{rows(a, uid)[0]['id']}")
    assert balance(b, A_NAME) == -500 and asks(b)[0]["ask"] == "delete"
    answer(b, True)
    assert balance(b, A_NAME) == 0 and asks(a) == asks(b) == []
    connected_again = lend(a, 80)["asked"]
    assert connected_again == "asked"
    answer(b, True)
    b.delete(f"/api/debt-transaction/{rows(b, there)[0]['id']}")
    answer(a, False)
    assert balance(a, "Samir") == 80 and rows(a, uid)[0]["shared"] == "closed"


def test_what_was_not_answered_yet_is_taken_back(a, b):
    uid, _ = connected(a, b)
    lend(a, 70)
    b.post("/api/persons", {"full_name": "Another"})
    ask = asks(b)[0]
    a.delete(f"/api/debt-transaction/{rows(a, uid)[0]['id']}")
    assert asks(b) == []
    assert b.post(f"/api/debts/asks/{ask['id']}", {"yes": True}, 404)["code"] == "gone"
    assert balance(b, A_NAME) == -500


def test_a_question_that_changes_while_it_is_answered_writes_nothing(wfa, a, b, monkeypatch):
    connected(a, b)
    lend(a, 70)
    real = wfa.shared_debts._cents

    def taken_back(e_id=asks(b)[0]["id"]):
        wfa.auth._execute("DELETE FROM debt_entries WHERE id = ?", (e_id,))
    original = wfa.DatabaseManager.add_debt_transaction

    def slow(self, *args, **kwargs):
        row = original(self, *args, **kwargs)
        taken_back()
        return row
    monkeypatch.setattr(wfa.DatabaseManager, "add_debt_transaction", slow)
    assert "a moment ago" in answer(b, True, 422)["error"]
    assert balance(b, A_NAME) == -500 and real(1) == 100


def test_both_wrote_the_same(a, b):
    uid, there = connected(a, b)
    lend(a, 250)
    assert b.post("/api/debt-transaction", {"uid": there, "type": "Got", "amount": 250, "description": "Invented"})["asked"] == "agreed"
    assert asks(a) == asks(b) == [] and balance(a, "Samir") == 750 and balance(b, A_NAME) == -750


def test_what_was_on_their_list_already_is_not_added_twice(a, b):
    for amount in (300, 200):
        lend(a, amount)
        lend(b, amount, "Omar", "Got")
    uid, omar = people(a)["Samir"]["uid"], people(b)["Omar"]["uid"]
    assert a.post(f"/api/persons/{uid}/connect", {"who": B_NAME})["asked"] == 500
    assert asks(b)[0]["kind"] == "rest" and asks(b)[0]["text"].endswith("500 in all.")
    got = answer(b, True, uid=omar, have=True)
    assert got["balance"] == -500 and len(rows(b, omar)) == 2
    assert b.get(f"/api/persons/{omar}/transactions")["person"]["shared"]["rest"] == 0
    lend(b, 40, "Omar", "Got", date="2026-12-08")
    answer(a, True)
    assert balance(a, "Samir") == 540


def test_the_person_is_guessed_by_number_and_by_name(wfa, a, b):
    confirm_numbers(wfa)
    lend(b, 500, "Omar", "Got", phone="01000000001")
    uid = lend(a, 500)["uid"]
    a.post(f"/api/persons/{uid}/connect", {"who": B_PHONE})
    ask = asks(b)[0]
    assert ask["person"]["full_name"] == "Omar" and ask["there"] and not ask["person"]["sure"]
    assert ask["phone"] == "+20 10 0000 0001"
    answer(b, True, uid=ask["person"]["uid"], have=True)
    assert rows(b, ask["person"]["uid"])[0]["shared"] == "agreed" and balance(b, "Omar") == -500


def test_the_rest_is_asked_in_one_go(a, b):
    uid, _ = connected(a, b)
    a.post("/api/persons/" + uid + "/connect", {"who": B_NAME}, 422)
    for amount in (10, 20):       # as a bank SMS writes them: nobody is asked by itself
        a.db.add_debt_transaction(uid, "Gave", amount, "2026-12-09", "Shop on card (SMS)")
    assert a.get(f"/api/persons/{uid}/transactions")["person"]["shared"]["rest"] == 30
    assert a.post(f"/api/persons/{uid}/ask")["asked"] == 30
    assert asks(b)[0]["kind"] == "rest" and a.post(f"/api/persons/{uid}/ask")["asked"] == 0
    answer(b, True)
    assert balance(b, A_NAME) == -530


def test_blocking_ends_it_and_they_cannot_ask_again(a, b):
    uid = lend(a, 500)["uid"]
    a.post(f"/api/persons/{uid}/connect", {"who": B_NAME})
    lend(a, 20)
    answer(b, False, block=True)
    assert asks(b) == [] and [x["ask"] for x in asks(a)] == ["declined"] * 2
    assert people(a)["Samir"]["user"] is None
    assert a.post("/api/people/find", {"who": B_NAME})["found"] is None
    assert "Nobody here" in a.post(f"/api/persons/{uid}/connect", {"who": B_NAME}, 422)["error"]
    assert lend(a, 5)["asked"] == ""
    blocked = b.get("/api/account/blocked")
    assert [x["username"] for x in blocked] == [A_NAME]
    a.delete(f"/api/account/blocked/{blocked[0]['id']}")           # not theirs to lift
    assert b.get("/api/account/blocked")
    b.delete(f"/api/account/blocked/{blocked[0]['id']}")
    assert a.post(f"/api/persons/{uid}/connect", {"who": B_NAME})["asked"] == 525


def test_both_ways_at_once_is_one_connection(a, b):
    uid = lend(a, 500)["uid"]
    a.post(f"/api/persons/{uid}/connect", {"who": B_NAME})
    mine = lend(b, 500, "Omar", "Got")["uid"]
    assert "Answer that first" in b.post(f"/api/persons/{mine}/connect", {"who": A_NAME}, 422)["error"]
    answer(b, True, uid=mine, have=True)
    assert "already connected" in b.post(f"/api/persons/{mine}/connect", {"who": A_NAME}, 422)["error"]
    other = lend(b, 5, "Someone")["uid"]
    assert "under another name" in b.post(f"/api/persons/{other}/connect", {"who": A_NAME}, 422)["error"]


def test_disconnecting_and_deleting_the_person(a, b):
    uid, there = connected(a, b)
    lend(a, 60)
    a.delete(f"/api/persons/{uid}/connect")
    assert asks(b) == [] and people(b)[A_NAME]["user"] is None and balance(b, A_NAME) == -500 and balance(a, "Samir") == 560
    a.post(f"/api/persons/{uid}/connect", {"who": B_NAME})
    a.delete(f"/api/persons/{uid}")
    assert asks(b) == []
    assert lend(a, 5)["asked"] == ""                                # the code may be given again, the connection not


# ── databases and currencies ─────────────────────────────────────────────────

def test_a_database_both_can_open_is_not_asked_twice(wfa, a, b):
    ws = next(w for w in a.get("/api/workspaces") if w["active"])["id"]
    uid = lend(a, 500)["uid"]
    a.post(f"/api/persons/{uid}/connect", {"who": B_NAME})
    b_id = wfa.auth.get_user_by_name(B_NAME)["id"]
    own = wfa.auth.get_user(b_id)["active_workspace_id"]
    wfa.auth.add_member(ws, b_id)
    try:
        wfa.auth.set_active_workspace(b_id, ws)
        assert answer(b, True, 409)["code"] == "same_database" and balance(a, "Samir") == 500
        a.delete(f"/api/persons/{uid}/connect")
        assert "can open this database" in a.post(f"/api/persons/{uid}/connect", {"who": B_NAME}, 422)["error"]
    finally:
        wfa.auth.remove_member(ws, b_id)
        wfa.auth.set_active_workspace(b_id, own)


def test_an_answer_goes_to_the_database_it_belongs_to(wfa, a, b, new_workspace):
    connected(a, b)
    lend(a, 60)
    first = next(w for w in b.get("/api/workspaces") if w["active"])["id"]
    new_workspace(B_NAME)
    ask = asks(b)[0]
    assert ask["workspace"]["id"] == first and not ask["workspace"]["open"] and ask["person"] is None
    assert answer(b, True, 409)["code"] == "other_database"
    assert people(b) == {}
    r = b.http.post(f"/api/debts/asks/{ask['id']}", json={"yes": True}, headers={"X-Workspace": str(first)})
    assert r.status_code == 200 and strict_json(r)["balance"] == -560


def test_another_main_currency_is_typed_not_worked_out(a, b):
    assert b.raw("POST", "/api/currency", {"main": "USD"}).status_code == 200
    uid = lend(a, 500)["uid"]
    a.post(f"/api/persons/{uid}/connect", {"who": B_NAME})
    ask = asks(b)[0]
    assert ask["own_amount"] and ask["my_currency"] == "USD"
    answer(b, True, 400)
    assert answer(b, True, amount=10)["balance"] == -10
    assert b.get(f"/api/persons/{people(b)[A_NAME]['uid']}/transactions")["person"]["shared"]["rest"] == 0
    assert a.get(f"/api/persons/{uid}/transactions")["person"]["shared"]["agreed"] == 500


# ── the day to pay it back ───────────────────────────────────────────────────

def test_the_day_can_move_and_the_other_is_asked(a, b):
    uid, there = connected(a, b, due="2027-01-05")
    row = rows(a, uid)[0]["id"]
    a.put(f"/api/debt-transaction/{row}/due", {"due": "2027-02-05"})
    assert asks(b)[0]["text"].endswith("to be paid back by 5 Feb 2027.") and rows(a, uid)[0]["due_ask"] == "waiting"
    a.put(f"/api/debt-transaction/{row}/due", {"due": "2027-01-05"})
    assert asks(b) == []                                            # moved back: nothing to ask
    a.put(f"/api/debt-transaction/{row}/due", {"due": "2027-02-05"})
    answer(b, True)
    assert rows(b, there)[0]["due_date"] == "2027-02-05"
    b.put(f"/api/debt-transaction/{rows(b, there)[0]['id']}/due", {"due": ""})
    assert "took away the day" in asks(a)[0]["text"]
    answer(a, False)
    assert asks(b)[0]["ask"] == "due_no" and rows(a, uid)[0]["due_date"] == "2027-02-05"
    answer(b, True)
    assert asks(b) == [] and rows(b, there)[0]["due_date"] == "" and balance(b, A_NAME) == -500


@pytest.mark.parametrize("due", ["2026-12-01", "soon", 5, "2999-01-01", True])
def test_a_day_that_cannot_be(a, due):
    a.post("/api/debt-transaction", {"name": "Samir", "type": "Gave", "amount": 5, "due": due, "description": "Invented"}, 400)
    assert people(a) == {}
    row = lend(a, 5)["id"]
    a.put(f"/api/debt-transaction/{row}/due", {"due": due}, 422)


def test_paying_back_takes_off_the_nearest_day_first(wfa, a):
    for amount, due in ((300, "2027-03-01"), (500, "2027-01-05"), (100, "")):
        lend(a, amount, due=due)
    uid = people(a)["Samir"]["uid"]
    assert people(a)["Samir"]["next_due"] == {"day": "2027-01-05", "amount": 500, "owed_to_me": True}
    a.post(f"/api/persons/{uid}/pay", {"amount": 200})
    assert people(a)["Samir"]["next_due"]["amount"] == 300
    a.post(f"/api/persons/{uid}/pay", {"amount": 350})
    assert people(a)["Samir"]["next_due"] == {"day": "2027-03-01", "amount": 250, "owed_to_me": True}
    a.post(f"/api/persons/{uid}/settle")
    assert people(a)["Samir"]["next_due"] is None


def test_what_was_settled_before_takes_nothing_off_a_new_debt(wfa, a):
    lend(a, 100)
    uid = people(a)["Samir"]["uid"]
    a.post(f"/api/persons/{uid}/settle")
    lend(a, 50, due="2027-01-05")
    assert people(a)["Samir"]["next_due"] == {"day": "2027-01-05", "amount": 50, "owed_to_me": True}


def test_the_list_says_when_there_was_money_with_someone_last(wfa, a):
    lend(a, 5)
    a.post("/api/persons", {"full_name": "Huda"})
    days = {name: p["last_day"] for name, p in people(a).items()}
    assert days["Samir"] == rows(a, people(a)["Samir"]["uid"])[0]["txn_date"][:10] and days["Huda"] == ""


def test_both_are_reminded_on_the_day(a, b, now):
    uid, there = connected(a, b, due="2026-12-20")
    titles = lambda api: [x["title"] for x in api.get("/api/alerts")["alerts"]]     # noqa: E731
    now.set(2026, 12, 19)
    assert not [t for t in titles(a) + titles(b) if "back" in t]
    now.set(2026, 12, 20)
    assert "Samir pays you back today" in titles(a) and f"Pay {A_NAME} back today" in titles(b)
    now.set(2026, 12, 21)
    assert "Samir was going to pay you back by 20 Dec" in titles(a)
    a.post(f"/api/persons/{uid}/settle")
    answer(b, True)
    assert not [t for t in titles(a) + titles(b) if "back" in t]


# ── among the alerts ─────────────────────────────────────────────────────────

def test_a_question_is_an_alert_until_it_is_answered(a, b):
    uid = lend(a, 500)["uid"]
    a.post(f"/api/persons/{uid}/connect", {"who": B_NAME})
    got = b.get("/api/alerts")
    alert = got["alerts"][0]
    assert alert["title"] == f"{A_NAME} asks you to confirm EGP 500" and alert["href"] == "/debts" and alert["level"] == "warning"
    assert got["unread"] == b.get("/api/alerts/unread")["unread"] == b.get("/api/mobile/summary")["alerts"]["unread"] == 1
    b.post(f"/api/alerts/{alert['id']}/read")
    assert b.get("/api/alerts/unread")["unread"] == 0 and b.get("/api/alerts")["alerts"][0]["read"]
    b.post(f"/api/alerts/{alert['id']}/snooze", {"days": 3})
    got = b.get("/api/alerts")
    assert got["alerts"] == [] and got["snoozed"][0]["id"] == alert["id"]
    b.post(f"/api/alerts/{alert['id']}/snooze", {"days": 0})
    assert b.get("/api/alerts/unread")["unread"] == 1
    b.post("/api/alerts/read-all")
    assert b.get("/api/alerts/unread")["unread"] == 0
    a.post(f"/api/alerts/{alert['id']}/read", status=422)           # someone else's
    answer(b, True)
    assert b.get("/api/alerts")["alerts"] == []


def test_a_phone_that_sends_bank_messages_hears_of_it_once(wfa, a, b):
    uid = lend(a, 500)["uid"]
    a.post(f"/api/persons/{uid}/connect", {"who": B_NAME})
    token = b.post("/api/bank-sms/token", {"device": "android"})["token"]

    def send(text):
        r = wfa.app.test_client().post("/api/bank-sms/ingest", json={"text": text, "alerts": True}, headers={"Authorization": f"Bearer {token}"})
        return strict_json(r)["alerts"]
    assert [x["title"] for x in send("Hello one")] == [f"{A_NAME} asks you to confirm EGP 500"]
    assert send("Hello two") == []


# ── leaving ──────────────────────────────────────────────────────────────────

def test_download_and_delete(wfa, a, b):
    import io
    import json
    import zipfile
    connected(a, b)
    about = json.loads(zipfile.ZipFile(io.BytesIO(b.http.get("/api/account/export").data)).read("account.json"))
    assert about["phone"] == B_PHONE and about["shared_debts"][0]["other"] == A_NAME and not about["shared_debts"][0]["i_gave"]
    ws = wfa.auth.get_user_by_name(B_NAME)["active_workspace_id"]
    wfa.auth.delete_workspace(ws)
    assert people(a)["Samir"]["user"] is None and balance(a, "Samir") == 500


def test_an_undone_bank_message_is_gone_there_too(a, b):
    """A payment by bank message that was asked about on its own."""
    uid, _ = connected(a, b)
    row = a.db.add_debt_transaction(uid, "Got", 50, "2026-12-09", "InstaPay from Samir")
    a.post(f"/api/persons/{uid}/ask")
    assert asks(b)[0]["description"] == "InstaPay from Samir" and asks(b)[0]["kind"] == "debt" and {r["id"]: r["shared"] for r in rows(a, uid)}[row] == "waiting"
    a.delete(f"/api/debt-transaction/{row}")
    assert asks(b) == []


def test_editing_a_person(a):
    uid = lend(a, 5)["uid"]
    lend(a, 5, "Mona")
    got = a.put(f"/api/persons/{uid}", {"full_name": "Samir  A.", "phone": "01012345678"})["person"]
    assert (got["full_name"], got["phone"], got["phone_shown"]) == ("Samir A.", "+201012345678", "+20 10 1234 5678")
    a.put(f"/api/persons/{uid}", {"phone": ""})
    assert people(a)["Samir A."]["phone"] == ""
    a.put(f"/api/persons/{uid}", {"full_name": "mona"}, 422)
    a.put(f"/api/persons/{uid}", {"phone": "12"}, 422)
    a.put("/api/persons/QQQ", {"phone": "01012345678"}, 422)
