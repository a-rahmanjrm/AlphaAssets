"""What the phone and watch apps need: an account and a token without a browser, changes that
are safe to send twice, the database a change names, and the small answers for widgets.
Invented figures."""
import html
import io
import json
import re
import sys
import threading
import time
import zipfile

import pytest

from conftest import ADMIN

KEY = "one-change-made-up-key"
SPEND = {"source": "cash", "amount": 77.5, "category": "Groceries", "merchant": "Sample shop"}


class Phone:
    """Talks like the app: a token, no cookies."""

    def __init__(self, module, username=ADMIN[0], password=ADMIN[1]):
        self.http = module.app.test_client(use_cookies=False)
        r = self.http.post("/api/mobile/login", json={"username": username, "password": password,
                                                      "device_name": "  Sample   phone "})
        assert r.status_code == 200 and "Set-Cookie" not in r.headers
        self.token = r.get_json()["token"]

    def ask(self, method, path, body=None, key="", workspace="", token=None, **headers):
        headers = {k.replace("_", "-"): v for k, v in headers.items()}
        headers["Authorization"] = f"Bearer {self.token if token is None else token}"
        if key:
            headers["Idempotency-Key"] = key
        if workspace:
            headers["X-Workspace"] = str(workspace)
        kwargs = {} if body is None else {"data": json.dumps(body), "content_type": "application/json"}
        return self.http.open(path, method=method, headers=headers, **kwargs)

    def get(self, path, **kw):
        r = self.ask("GET", path, **kw)
        assert r.status_code == 200, r.get_data(as_text=True)[:300]
        return r.get_json()

    def spent(self):
        return self.get("/api/spending")["total"]


@pytest.fixture
def phone(wfa, admin):
    wfa.auth._execute("DELETE FROM throttle")
    yield Phone(wfa)
    wfa.auth._execute("DELETE FROM throttle")


def test_signing_in_gives_a_token_and_no_cookie(wfa, phone):
    wrong = phone.http.post("/api/mobile/login", json={"username": ADMIN[0], "password": "not the password"})
    assert wrong.status_code == 401
    assert phone.get("/api/dashboard")["disc"] == 0
    assert "Set-Cookie" not in phone.ask("GET", "/api/dashboard").headers
    assert phone.ask("GET", "/api/dashboard", token="x" * 43).status_code == 401
    assert phone.ask("GET", "/dashboard").status_code == 302          # pages need the web sign-in
    here = [s["device"] for s in phone.get("/api/account/sessions") if s["current"]]
    assert here == ["AlphaAssets app on Sample phone"]
    assert phone.ask("POST", "/api/spending", SPEND, Origin="https://other.example").status_code == 403
    assert phone.ask("POST", "/api/mobile/logout", {}).status_code == 200
    assert phone.ask("GET", "/api/dashboard").status_code == 401


def test_guessing_is_slowed_down_and_waiting_people_are_told(wfa, phone):
    name, password = "phone.waiting", "blue river stone"
    old = wfa.auth.get_user_by_name(name)
    if old:
        wfa.auth.delete_user(old["id"])
    waiting = wfa.auth.create_user(name, password, status="pending")
    r = phone.http.post("/api/mobile/login", json={"username": name, "password": password})
    assert r.status_code == 403 and r.get_json()["code"] == "pending"
    seen = [phone.http.post("/api/mobile/login", json={"username": name, "password": "wrong"}).status_code
            for _ in range(8)]
    assert seen[0] == 401 and seen[-1] == 429
    wfa.auth.delete_user(waiting)


@pytest.fixture
def person(wfa, phone):
    """An ordinary person with a database of their own: (id, name, password)."""
    name, password = "phone.careful", "green river stone"
    old = wfa.auth.get_user_by_name(name)
    if old:
        wfa.auth.delete_user(old["id"])
    uid = wfa.auth.create_user(name, password, terms_version=wfa.accounts_auth.TERMS_VERSION)
    ws = wfa._new_workspace(uid, "Careful")
    wfa.auth.set_active_workspace(uid, ws)
    yield uid, name, password
    wfa.auth.set_two_step_for_all(False)
    wfa.auth.delete_workspace(ws)
    wfa.auth.delete_user(uid)


def test_strangers_guessing_a_name_dont_lock_its_phone_out(wfa, phone, person):
    _, name, password = person

    def sign_in(password, address, **more):
        return phone.http.post("/api/mobile/login", json={"username": name, "password": password, **more},
                               environ_base={"REMOTE_ADDR": address})
    known = sign_in(password, "192.0.2.1").get_json()["known"]
    assert 429 in [sign_in("a wrong guess", f"198.51.100.{i}").status_code for i in range(1, 25)]
    assert sign_in(password, "192.0.2.2").status_code == 429, "a new device has to wait"
    assert sign_in(password, "192.0.2.2", known=known[:-4] + "abcd").status_code == 429
    assert sign_in(password, "192.0.2.2", known=known).status_code == 200


def test_two_step_sign_in_holds_for_the_app_too(wfa, phone, person):
    uid, name, password = person
    code_at, now = sys.modules["two_step"].code_at, lambda: int(time.time() // 30)
    mine, other = Phone(wfa, name, password), Phone(wfa, name, password)
    secret = mine.ask("POST", "/api/account/two-step/start", {"password": password}).get_json()["secret"].replace(" ", "")
    spare = mine.ask("POST", "/api/account/two-step/confirm", {"code": code_at(secret, now())}).get_json()["codes"]
    assert mine.ask("GET", "/api/dashboard").status_code == 200, "the phone it was set up on stays signed in"
    assert other.ask("GET", "/api/dashboard").status_code == 401, "one that gave only the password doesn't"

    def sign_in(**more):
        r = phone.http.post("/api/mobile/login", json={"username": name, "password": password, **more})
        return r.status_code, r.get_json()
    status, answer = sign_in()
    assert status == 401 and answer["code"] == "two_step" and "token" not in answer
    assert sign_in(code=spare[0])[1]["token"] and sign_in(code=spare[0])[1].get("code") == "two_step"   # good once
    wfa.auth._execute("UPDATE users SET totp_step = 0 WHERE id = ?", (uid,))                             # 30 seconds on
    token = sign_in(code=code_at(secret, now()))[1]["token"]
    assert mine.ask("GET", "/api/dashboard", token=token).status_code == 200
    # Wrong codes count together with the web page's, so the app is no second set of tries.
    assert [sign_in(code="000000")[0] for _ in range(6)] == [401] * 5 + [429]
    web = wfa.app.test_client()
    web.post("/login", data={"username": name, "password": password})
    assert web.post("/login/code", data={"code": "000000"}).status_code == 429


def test_someone_who_must_set_up_two_step_is_sent_there(wfa, phone, person):
    _, name, password = person
    mine = Phone(wfa, name, password)
    wfa.auth.set_two_step_for_all(True)
    refused = mine.ask("GET", "/api/dashboard")
    assert refused.status_code == 409 and refused.get_json()["code"] == "two_step_setup"
    started = mine.ask("POST", "/api/account/two-step/start", {"password": password}).get_json()
    assert started["link"].startswith("otpauth://") and "<svg" in started["qr"]
    code = sys.modules["two_step"].code_at(started["secret"].replace(" ", ""), int(time.time() // 30))
    assert len(mine.ask("POST", "/api/account/two-step/confirm", {"code": code}).get_json()["codes"]) == 8
    assert mine.get("/api/mobile/start")["two_step"] == {"on": True, "everyone": True, "must": True}, "and the app goes on"


# ── an account without a browser ─────────────────────────────────────────────

NEW, NEW_PW = "phone.newcomer", "seven brown camels"


@pytest.fixture
def stranger(wfa, phone):
    """Someone with the app and no account yet."""
    yield lambda path, body: phone.http.post(f"/api/mobile/{path}", json=body)
    made = wfa.auth.get_user_by_name(NEW)
    if made:
        wfa.auth.delete_user(made["id"])


def words(blocks):
    return " ".join("".join(p["text"] for p in b["parts"]) for b in blocks).split()


@pytest.mark.parametrize("page,title", [("privacy", "Privacy policy"), ("terms", "Terms of use")])
def test_the_legal_pages_reach_the_app_word_for_word(wfa, phone, page, title):
    blocks = phone.http.get("/api/mobile/welcome").get_json()[page]
    shown = re.split(r'<div class="card legal"[^>]*>', phone.http.get(f"/{page}").get_data(as_text=True))[1]
    shown = re.split(r'<div class="lang-pick"|</main>|<script', shown)[0]
    links = re.findall(r"<p><a [^>]*>[^<]*</a> · <a [^>]*>[^<]*</a></p>", shown)
    assert len(links) == 1, "the last line only leads to other pages"
    assert words(blocks) == html.unescape(re.sub(r"<[^>]+>", "", shown.replace(links[0], ""))).split()
    assert {b["kind"] for b in blocks} == {"heading", "text", "item"}
    arabic = [b for b in blocks if b["rtl"]]
    assert [b["kind"] for b in arabic] == ["heading", "text"] and "باختصار" in arabic[0]["parts"][0]["text"]
    assert any(p["bold"] for b in blocks for p in b["parts"]) and any(not p["bold"] for b in blocks for p in b["parts"])


def test_signing_up_in_the_app(wfa, stranger, phone):
    hello = phone.http.get("/api/mobile/welcome").get_json()
    good = {"username": " Phone.Newcomer ", "password": NEW_PW, "phone": "010 0000 0006", "terms": hello["terms_version"]}
    for change, said in (({"username": "a b"}, hello["username_rules"]), ({"password": "short"}, "at least 10"),
                         ({"password": "phone.newcomer1"}, "username in your password"), ({"terms": ""}, "read and accept"),
                         ({"phone": ""}, "phone number is needed"), ({"phone": "0100"}, "country code")):
        r = stranger("signup", {**good, **change})
        assert r.status_code == 400 and said in r.get_json()["error"], change
    old = stranger("signup", {**good, "terms": "2020-01-01"})
    assert old.status_code == 409 and old.get_json()["code"] == "terms" and not wfa.auth.get_user_by_name(NEW)
    made = stranger("signup", good).get_json()
    assert made["username"] == NEW and len(made["codes"]) == 8
    assert "isn't available" in stranger("signup", good).get_json()["error"]
    waiting = stranger("login", {"username": NEW, "password": NEW_PW})
    assert waiting.status_code == 403 and waiting.get_json()["code"] == "pending"
    person = wfa.auth.get_user_by_name(NEW)
    assert person["role"] == "user" and person["terms_version"] == hello["terms_version"]
    assert person["phone"] == "+201000000006" and not person["phone_confirmed"]


def test_the_web_and_the_app_share_the_sign_up_limit(wfa, stranger, phone):
    terms = phone.http.get("/api/mobile/welcome").get_json()["terms_version"]
    body = {"username": "admin", "password": NEW_PW, "phone": "01000000006", "terms": terms}
    assert [stranger("signup", body).status_code for _ in range(20)] == [400] * 20
    assert stranger("signup", body).status_code == 429
    page = wfa.app.test_client().post("/signup", data={"username": "admin", "password": NEW_PW, "confirm": NEW_PW, "agree": "yes", "phone": "01000000006"})
    assert page.status_code == 429


def test_a_forgotten_password_in_the_app(wfa, stranger, person):
    uid, name, password = person
    code, fresh_pw = wfa.auth.new_recovery_codes(uid)[0], "nine quiet boats"
    old = Phone(wfa, name, password)
    assert "go together" in stranger("forgot", {"username": name, "code": "AAAA-BBBB-CCCC", "password": fresh_pw}).get_json()["error"]
    assert "at least 10" in stranger("forgot", {"username": name, "code": code, "password": "short"}).get_json()["error"]
    assert stranger("forgot", {"username": name.upper(), "code": code.lower(), "password": fresh_pw}).status_code == 200
    assert old.ask("GET", "/api/dashboard").status_code == 401, "signed out everywhere"
    assert stranger("login", {"username": name, "password": fresh_pw}).status_code == 200
    assert stranger("forgot", {"username": name, "code": code, "password": fresh_pw}).status_code == 400, "a code works once"
    assert [stranger("forgot", {"username": name, "code": "x", "password": fresh_pw}).status_code for _ in range(5)][-1] == 429


def test_a_reset_link_can_be_pasted_into_the_app(wfa, stranger, person):
    uid, name, _ = person
    link = f"http://localhost/reset/{wfa.auth.create_reset_link(uid)}"
    assert stranger("reset", {"link": f" {link}/ "}).get_json() == {"ok": True, "username": name}
    assert stranger("reset", {"link": link, "password": "short"}).status_code == 400
    assert stranger("reset", {"link": link, "password": "nine quiet boats"}).status_code == 200
    assert stranger("login", {"username": name, "password": "nine quiet boats"}).status_code == 200
    for gone in (link, "", "http://localhost/reset/", "x" * 43):
        assert stranger("reset", {"link": gone, "password": "nine quiet boats"}).status_code == 404


def test_new_terms_are_accepted_in_the_app(wfa, phone, person):
    uid, name, password = person
    wfa.auth.accept_terms(uid, "2020-01-01")
    mine = Phone(wfa, name, password)
    refused = mine.ask("GET", "/api/mobile/start")
    assert refused.status_code == 409 and refused.get_json()["code"] == "terms"
    stale = mine.ask("POST", "/api/mobile/agree", {"terms": "2020-01-01"})
    assert stale.status_code == 409 and mine.ask("POST", "/api/mobile/agree", {}).status_code == 409
    assert mine.ask("POST", "/api/mobile/agree", {"terms": mine.get("/api/mobile/welcome")["terms_version"]}).status_code == 200
    assert mine.get("/api/mobile/start")["user"]["username"] == name


def test_the_app_asks_for_a_number_only_when_there_is_none(wfa, person):
    uid, name, password = person
    mine = Phone(wfa, name, password)
    assert mine.get("/api/mobile/start")["phone"] == {"phone": "", "confirmed": False, "findable": True, "whatsapp": "", "shown": None}
    assert mine.ask("GET", "/api/dashboard").status_code != 302, "an app that doesn't ask goes on working"
    assert mine.ask("PUT", "/api/account/phone", {"phone": "hello"}).status_code == 400
    saved = mine.ask("PUT", "/api/account/phone", {"phone": "010 0000 0077"}).get_json()
    assert saved["phone"] == "+20 10 0000 0077" == mine.get("/api/mobile/start")["phone"]["phone"] and not saved["confirmed"]


# ── the person's own copy and colors ─────────────────────────────────────────

def test_the_app_can_keep_a_whole_copy(wfa, phone, admin):
    phone.ask("POST", "/api/spending", SPEND)
    r = phone.ask("GET", "/api/account/export")
    files = zipfile.ZipFile(io.BytesIO(r.data))
    assert r.status_code == 200 and any(n.endswith("/data.db") for n in files.namelist())
    assert any("Sample shop" in files.read(n).decode("utf-8") for n in files.namelist() if n.endswith(".csv"))


def test_an_answer_that_didnt_change_goes_without_a_body(phone, admin):
    first = phone.ask("GET", "/api/spending")
    same = phone.ask("GET", "/api/spending", If_None_Match=first.headers["ETag"])
    assert first.status_code == 200 and same.status_code == 304 and not same.data
    phone.ask("POST", "/api/spending", SPEND)
    changed = phone.ask("GET", "/api/spending", If_None_Match=first.headers["ETag"])
    assert changed.status_code == 200 and changed.get_json()["total"] == 77.5
    assert "ETag" not in admin.raw("GET", "/api/spending").headers, "browsers keep getting whole answers"


def test_the_chosen_colors_follow_the_person(wfa, phone, person):
    _, name, password = person
    mine = Phone(wfa, name, password)
    assert mine.get("/api/mobile/start")["look"] is None
    for wrong in ({}, {"set": "pink"}, {"set": "own"}, {"set": "own", "colors": ["#112233"]}, {"set": "own", "colors": "#112233"},
                  {"set": "own", "colors": ["#112233", "red"]}, {"set": "own", "colors": ["#112233"] * 4}, {"set": ["blue"]}):
        r = mine.ask("PUT", "/api/mobile/look", wrong)
        assert r.status_code == 400 and r.get_json()["code"] == "bad_colors", wrong
    assert mine.ask("PUT", "/api/mobile/look", {"set": "green", "colors": ["ignored"]}).get_json()["look"] == {"set": "green"}
    own = {"set": "own", "colors": ["#0A7F5C", "#ffb000", "#101820"]}
    assert mine.ask("PUT", "/api/mobile/look", own).status_code == 200
    tablet = Phone(wfa, name, password)
    assert tablet.get("/api/mobile/start")["look"] == {"set": "own", "colors": ["#0a7f5c", "#ffb000", "#101820"]}
    assert Phone(wfa).get("/api/mobile/start")["look"] is None, "nobody else's change"


def test_a_change_sent_twice_counts_once(phone):
    first = phone.ask("POST", "/api/spending", SPEND, key=KEY)
    again = phone.ask("POST", "/api/spending", SPEND, key=KEY)
    assert first.status_code == again.status_code == 200 and first.get_json() == again.get_json()
    assert again.headers["Idempotent-Replay"] == "1" and phone.spent() == 77.5
    other = phone.ask("POST", "/api/spending", {**SPEND, "amount": 5}, key=KEY)
    assert other.status_code == 422 and other.get_json()["code"] == "key_reused" and phone.spent() == 77.5
    assert phone.ask("POST", "/api/spending", SPEND, key="short").status_code == 400


def test_a_refused_change_leaves_its_key_free(phone):
    assert phone.ask("POST", "/api/spending", {**SPEND, "amount": -5}, key=KEY).status_code == 422
    assert phone.ask("POST", "/api/spending", SPEND, key=KEY).status_code == 200


def test_the_same_change_at_the_same_moment_counts_once(phone):
    codes = []
    threads = [threading.Thread(target=lambda: codes.append(phone.ask("POST", "/api/spending", SPEND, key=KEY).status_code))
               for _ in range(6)]
    [t.start() for t in threads]
    [t.join(30) for t in threads]
    assert codes == [200] * 6 and phone.spent() == 77.5


def test_account_calls_and_keys_are_not_kept(phone, admin):
    def kept():
        return [r["answer"] for r in admin.db._execute("SELECT answer FROM sent_changes", fetch="all")]
    first = phone.ask("POST", "/api/bank-sms/token", {"device": "android"}, key=KEY).get_json()["token"]
    again = phone.ask("POST", "/api/bank-sms/token", {"device": "android"}, key=KEY).get_json()["token"]
    assert first != again, "a repeat makes a new key"
    assert phone.ask("POST", "/api/account/two-step/start", {"password": ADMIN[1]}, key=KEY).get_json()["secret"]
    assert phone.ask("PUT", "/api/mobile/look", {"set": "green"}, key=KEY).status_code == 200
    assert kept() == []
    account = {"kind": "bank", "name": "Second", "balance": 10}
    assert phone.ask("POST", "/api/accounts", account, key=KEY).status_code == 200, "a bank account is money, not an account call"
    assert len(kept()) == 1


def test_a_change_that_stopped_half_way_is_never_repeated_silently(phone, admin):
    assert phone.ask("POST", "/api/spending", SPEND, key=KEY).status_code == 200
    admin.db._execute("UPDATE sent_changes SET status = NULL, answer = NULL")
    busy = phone.ask("POST", "/api/spending", SPEND, key=KEY)
    assert busy.status_code == 503 and busy.get_json()["code"] == "still_saving"
    admin.db._execute("UPDATE sent_changes SET started_at = ?", (int(time.time()) - 600,))
    unknown = phone.ask("POST", "/api/spending", SPEND, key=KEY)
    assert unknown.status_code == 422 and unknown.get_json()["code"] == "outcome_unknown"
    assert phone.spent() == 77.5


def test_a_request_names_its_database(wfa, phone, admin, new_workspace):
    first = phone.get("/api/mobile/start")["workspace"]["id"]
    phone.ask("POST", "/api/spending", SPEND, workspace=first)
    new_workspace(ADMIN[0])                                       # now another one is active
    assert phone.spent() == 0
    assert phone.get("/api/spending", workspace=first)["total"] == 77.5
    refused = phone.ask("GET", "/api/spending", workspace=987654)
    assert refused.status_code == 409 and refused.get_json()["code"] == "no_workspace"


def test_switches_can_be_told_what_to_be(phone, admin):
    item = admin.budget(100)
    ticks = [phone.ask("POST", f"/api/budget/{item}/check", body).get_json()["is_checked"]
             for body in ({"to": True}, {"to": True}, {"to": False}, {}, {})]
    assert ticks == [True, True, False, True, False]
    admin.post("/api/next-month", {"category": "Health", "description": "Dentist", "amount": 10})
    admin.post("/api/marriage/plan", {"enabled": True})
    admin.post("/api/marriage/contributions", {"name": "Sample uncle", "amount": 10, "expected_month": "2027-05"})
    for path, rows, field in (("/api/next-month", "items", "is_included"),
                              ("/api/marriage", "contributions", "is_received")):
        def now():
            return admin.get(path)[rows][0]
        url, seen = f"{path}/{now()['id']}/toggle" if rows == "items" else f"{path}/contributions/{now()['id']}/toggle", []
        for body in ({"to": False}, {"to": False}, {"to": True}, {"to": True}, {}):
            assert phone.ask("POST", url, body).status_code == 200
            seen.append(now()[field])
        assert seen == [0, 0, 1, 1, 0], path


def test_summary_is_the_dashboards_figure(phone, admin):
    admin.bank(20000)
    admin.budget(3000, "Rent")
    r = phone.ask("GET", "/api/mobile/summary")
    got = r.get_json()
    assert got["free"] == admin.disc and got["bills"]["left"] == 3000
    assert [b["name"] for b in got["bills"]["next"]] == ["Rent"] and got["alerts"]["unread"] >= 0
    same = phone.ask("GET", "/api/mobile/summary", If_None_Match=r.headers["ETag"])
    assert same.status_code == 304 and not same.data
    admin.bank(21000)
    assert phone.ask("GET", "/api/mobile/summary", If_None_Match=r.headers["ETag"]).status_code == 200


def test_the_iphone_has_its_own_sms_key(phone, admin, clock):
    old = admin.post("/api/bank-sms/token", {"device": "shortcut"})["token"]
    own = admin.post("/api/bank-sms/token", {"device": "iphone"})["token"]
    text = "Your account ending with 4444 was debited for transfer EGP 12.25"

    def send(token, **more):
        return phone.http.post("/api/bank-sms/ingest", json={"text": text, **more},
                               headers={"Authorization": f"Bearer {token}"}).get_json()
    came = int(clock.now.timestamp() * 1000) - 3 * 3600 * 1000            # sent three hours late
    assert [send(own, received_at=came)["status"] == "duplicate" for _ in range(2)] == [False, True]
    assert send(old)["ok"]                                        # the Shortcut's key still works
    lists = admin.get("/api/bank-sms")
    assert lists["iphone_token"] and lists["token"] and not lists["phone_token"]
    assert [m["event_at"][11:16] for m in lists["pending"] if m["source"] == "iphone"] == ["09:00"]
