"""Sign-up, roles, sessions, limits, invitations, deletion, export, backup and the
security fixes. Several tests replay the attacks from the 2026-12-22 audit."""
import csv
import io
import json
import os
import re
import sqlite3
import stat
import subprocess
import sys
import textwrap
import threading
import time
import uuid
import zipfile
from pathlib import Path

import pytest

from conftest import ADMIN

PW = "correct horse battery"
CODE_RE = re.compile(r"<li>([A-Z0-9]{4}-[A-Z0-9]{4}-[A-Z0-9]{4})</li>")


@pytest.fixture(autouse=True)
def clean_throttle(wfa):
    wfa.auth._execute("DELETE FROM throttle")
    yield
    wfa.auth._execute("DELETE FROM throttle")


@pytest.fixture
def A(wfa):
    return wfa.auth


PHONE = "+20 10 0000 0005"


def client(wfa):
    return wfa.app.test_client()


def signup(wfa, name, password=PW, **extra):
    form = {"username": name, "password": password, "confirm": password, "agree": "yes", "phone": PHONE, **extra}
    return client(wfa).post("/signup", data=form)


def login(wfa, name, password=PW, http=None, **kw):
    http = http or client(wfa)
    http.last = http.post("/login", data={"username": name, "password": password}, **kw)
    return http


def new_name(prefix="u"):
    return prefix + uuid.uuid4().hex[:8]


@pytest.fixture
def owner(wfa):
    http = login(wfa, *ADMIN)
    assert http.last.status_code == 302
    return http


@pytest.fixture
def person(wfa, owner):
    """Makes approved people: person() -> (client, name, id)."""
    def make(name=None):
        name = name or new_name()
        assert signup(wfa, name).status_code == 200
        uid = wfa.auth.get_user_by_name(name)["id"]
        assert owner.post(f"/api/users/{uid}/approve").status_code == 200
        return login(wfa, name), name, uid
    return make


@pytest.fixture
def boss(owner, person):
    """An admin who isn't the owner."""
    http, name, uid = person()
    assert owner.post(f"/api/users/{uid}/role", json={"role": "admin", "password": ADMIN[1]}).status_code == 200
    return http, name, uid


# ── sign-up and approval ──

def test_signup_waits_for_approval(wfa, A, owner):
    name = new_name()
    r = signup(wfa, name.upper(), is_admin="1", role="owner", status="active", max_workspaces="99")
    assert len(CODE_RE.findall(r.text)) == 8
    user = A.get_user_by_name(name)
    assert (user["username"], user["role"], user["is_admin"], user["status"], user["max_workspaces"]) == \
        (name, "user", 0, "pending", 3)
    assert user["terms_version"] == wfa.accounts_auth.TERMS_VERSION and user["terms_accepted_at"]
    assert not A.workspaces_owned_by(user["id"]), "no database before approval"
    http = login(wfa, name)
    assert http.last.status_code == 200 and "waiting for approval" in http.last.text
    assert http.get("/api/workspaces").status_code == 401
    assert "waiting for approval" not in login(wfa, name, "wrong password").last.text
    assert "1 waiting for approval" in owner.get("/account").text
    uid = user["id"]
    assert owner.post(f"/api/users/{uid}/approve").status_code == 200
    assert owner.post(f"/api/users/{uid}/approve").status_code == 400, "only once"
    http = login(wfa, name)
    assert http.last.status_code == 302
    assert [w["name"] for w in http.get("/api/workspaces").json] == ["My Finances"]
    assert http.get("/dashboard").status_code == 200


def test_signup_checkbox_starts_unticked_and_is_required(wfa, A):
    box = re.search(r"<input[^>]*name=\"agree\"[^>]*>", client(wfa).get("/signup").text).group()
    assert "checked" not in box
    name = new_name()
    form = {"username": name, "password": PW, "confirm": PW, "phone": PHONE}
    assert "accept the privacy policy" in client(wfa).post("/signup", data=form).text
    assert A.get_user_by_name(name) is None


@pytest.mark.parametrize("name", ["ab", "a b c", "\u0430dmin", "x" * 31, "admin", "support", "<b>hi", "a" * 100_000, ""])
def test_bad_usernames(wfa, A, name):
    r = signup(wfa, name)
    assert r.status_code in (200, 413) and "recovery codes" not in r.text
    assert name == "admin" or A.get_user_by_name(name) is None


@pytest.mark.parametrize("password", ["123456", "aaaaaa", "short", "Password2026!", "1234567890123", "abababababab",
                                      "qwertyuiop", "x" * 201])
def test_weak_passwords(wfa, A, password):
    name = new_name()
    assert "recovery codes" not in signup(wfa, name, password).text
    assert A.get_user_by_name(name) is None


def test_password_rules_more(wfa, A):
    name = new_name()
    assert signup(wfa, name, f"my-{name}-pw").status_code == 200
    r = client(wfa).post("/signup", data={"username": name, "password": PW, "confirm": PW + "x", "agree": "yes", "phone": PHONE})
    assert "not the same" in r.text and A.get_user_by_name(name) is None


def test_taken_name_and_signup_limit(wfa, A):
    name = new_name()
    signup(wfa, name)
    first = A.get_user_by_name(name)["password_hash"]
    assert "available" in signup(wfa, name.upper(), PW + "2").text
    assert A.get_user_by_name(name)["password_hash"] == first
    codes = [signup(wfa, name).status_code for _ in range(25)]
    assert codes[-1] == 429


def test_reject(wfa, A, owner):
    name = new_name()
    signup(wfa, name)
    uid = A.get_user_by_name(name)["id"]
    assert owner.post(f"/api/users/{uid}/reject").status_code == 200
    assert A.get_user_by_name(name) is None
    assert owner.post(f"/api/users/{uid}/approve").status_code == 404


# ── roles ──

def test_admins_cannot_make_admins(wfa, A, owner, person, boss):
    http, _, _ = boss
    _, _, uid = person()
    for body in ({"role": "admin", "password": PW}, {"is_admin": True}, {"is_admin": "false"}):
        assert http.post(f"/api/users/{uid}/role", json=body).status_code == 403
    assert http.post("/api/users", json={"username": "evil", "password": PW, "is_admin": True}).status_code == 405
    assert A.get_user(uid)["role"] == "user"
    # the owner needs the right password
    assert owner.post(f"/api/users/{uid}/role", json={"role": "admin"}).status_code == 400
    assert owner.post(f"/api/users/{uid}/role", json={"role": "admin", "password": "nope"}).status_code == 400
    assert owner.post(f"/api/users/{uid}/role", json={"role": "owner", "password": ADMIN[1]}).status_code == 400
    assert A.get_user(uid)["role"] == "user"


def test_nobody_but_the_owner_touches_admins(wfa, A, owner, person, boss):
    http, _, boss_id = boss
    other, _, other_id = person()
    owner.post(f"/api/users/{other_id}/role", json={"role": "admin", "password": ADMIN[1]})
    owner_id = A.get_user_by_name(ADMIN[0])["id"]
    for target in (other_id, owner_id, boss_id):
        for method, path, body in (("DELETE", "", {"password": PW}), ("POST", "/suspend", {}),
                                   ("POST", "/reset-link", {"password": PW}), ("PUT", "/limit", {"max_workspaces": 1})):
            r = http.open(f"/api/users/{target}{path}", method=method, json=body)
            assert r.status_code == 403, (target, path)
    assert owner.delete(f"/api/users/{owner_id}", json={"password": ADMIN[1]}).status_code == 403
    assert owner.post("/api/account/delete", json={"password": ADMIN[1]}).status_code == 400
    assert owner.post(f"/api/users/{other_id}/role", json={"role": "user", "password": ADMIN[1]}).status_code == 200
    assert other.get("/api/users").status_code == 403, "losing the role works at once"
    assert http.delete(f"/api/users/{other_id}", json={"password": PW}).status_code == 200


def test_ordinary_user_has_no_admin_routes(wfa, A, person):
    http, name, uid = person()
    _, _, victim = person()
    assert http.get("/api/users").status_code == 403
    assert http.get("/api/users/log").status_code == 403
    assert http.get("/account/people").status_code == 302
    for path in ("approve", "reject", "suspend", "restore", "role", "reset-link"):
        assert http.post(f"/api/users/{victim}/{path}", json={"role": "admin", "password": PW}).status_code == 403
        assert http.post(f"/api/users/{uid}/{path}", json={"role": "admin", "password": PW}).status_code == 403
    assert http.delete(f"/api/users/{victim}", json={"password": PW}).status_code == 403
    for path in ("password", "theme", "life-plan", "nav"):
        http.post(f"/api/account/{path}", json={"current": PW, "new": PW + "!", "is_admin": 1, "role": "admin",
                                                "theme": "preset:neon", "enabled": True,
                                                "pins": ["dashboard", "budget", "debts"]})
    user = A.get_user(uid)
    assert (user["role"], user["is_admin"]) == ("user", 0)


def test_only_one_owner_possible(A):
    uid = A.create_user(new_name(), PW)
    with pytest.raises(sys.modules["vault"].sqlite3.IntegrityError):
        A._execute("UPDATE users SET role = 'owner' WHERE id = ?", (uid,))
    A.set_role(uid, "admin")   # and the store still works afterwards
    A.delete_user(uid)


def test_suspend_stops_everything(wfa, owner, person):
    http, name, uid = person()
    token = http.post("/api/bank-sms/token", json={}).json["token"]
    assert owner.post(f"/api/users/{uid}/suspend").status_code == 200
    assert http.get("/api/workspaces").status_code == 401
    assert ingest(wfa, token).status_code == 401
    assert "paused" in login(wfa, name).last.text
    assert owner.post(f"/api/users/{uid}/restore").status_code == 200
    assert login(wfa, name).last.status_code == 302
    assert ingest(wfa, token).status_code == 200


# ── guessing passwords ──

def test_login_is_throttled(wfa, person):
    _, name, _ = person()
    http = client(wfa)
    codes = [login(wfa, name, f"bad{i}", http).last.status_code for i in range(30)]
    assert codes[:5] == [200] * 5 and set(codes[5:]) == {429}
    assert login(wfa, name, PW, http).last.status_code == 429, "even the right one waits"


def test_parallel_guesses_are_counted(A):
    allowed = []
    threads = [threading.Thread(target=lambda: allowed.append(A.throttle([("race", 5, 60, 60, 60)]))) for _ in range(40)]
    [t.start() for t in threads]
    [t.join() for t in threads]
    assert allowed.count(0) == 5


def test_strangers_cannot_lock_someone_out(wfa, person):
    http, name, _ = person()   # this client has signed in before
    for i in range(30):
        login(wfa, name, "bad", environ_base={"REMOTE_ADDR": f"10.0.0.{i}"})
    assert login(wfa, name, environ_base={"REMOTE_ADDR": "10.9.9.9"}).last.status_code == 429
    assert login(wfa, name, http=http).last.status_code == 302


def test_delays_grow_and_end(A, monkeypatch):
    import auth_store
    now = [time.time()]
    monkeypatch.setattr(auth_store.time, "time", lambda: now[0])
    waits = []
    for _ in range(12):
        assert A.throttle([("grow", 3, 30, 300, 3600)]) == 0
        wait = A.throttle([("grow", 3, 30, 300, 3600)]) if len(waits) >= 2 else 0
        waits.append(wait)
        now[0] += wait
    assert waits[2] < waits[3] < waits[4] and max(waits) <= 301


def test_unknown_and_known_names_look_the_same(wfa, person):
    _, name, _ = person()

    def median(username):
        times = []
        for i in range(9):
            start = time.perf_counter()
            r = login(wfa, username, "bad", environ_base={"REMOTE_ADDR": f"10.1.{len(username)}.{i}"}).last
            times.append(time.perf_counter() - start)
        return sorted(times)[4], re.sub(re.escape(username), "", r.text)
    (known, page1), (unknown, page2) = median(name), median("nobody.here")
    assert page1 == page2
    assert unknown > known / 2, (known, unknown)


# ── sessions ──

def test_password_change_and_logout_end_sessions(wfa, person):
    http, name, _ = person()
    thief = client(wfa)
    thief.set_cookie("session", http.get_cookie("session").value)
    assert thief.get("/api/workspaces").status_code == 200
    other = login(wfa, name)
    token = http.post("/api/bank-sms/token", json={}).json["token"]
    assert http.post("/api/account/password", json={"current": PW, "new": "short"}).status_code == 400
    assert http.post("/api/account/password", json={"current": PW, "new": PW + " 2"}).status_code == 200
    assert other.get("/api/workspaces").status_code == 401
    assert ingest(wfa, token).status_code == 401, "SMS links end with the old password"
    assert http.get("/api/workspaces").status_code == 200, "this device stays"
    http.post("/logout")
    assert thief.get("/api/workspaces").status_code == 401, "a copied cookie dies with logout"


def test_devices(wfa, person):
    http, name, _ = person()
    phone = client(wfa)
    phone.post("/login", data={"username": name, "password": PW}, headers={
        "User-Agent": "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36 AlphaAssetsAndroid/1.3"})
    sessions = http.get("/api/account/sessions").json
    assert len(sessions) == 2 and sessions[0]["current"] and not sessions[1]["current"]
    assert sessions[1]["device"] == "AlphaAssets app on Android"
    stranger, _, _ = person()
    stranger.delete(f"/api/account/sessions/{sessions[1]['id']}")
    assert phone.get("/api/workspaces").status_code == 200, "only your own devices"
    http.delete(f"/api/account/sessions/{sessions[1]['id']}")
    assert phone.get("/api/workspaces").status_code == 401
    phone = login(wfa, name)
    assert http.delete("/api/account/sessions").status_code == 200
    assert phone.get("/api/workspaces").status_code == http.get("/api/workspaces").status_code == 401


def test_old_style_cookie_is_signed_out(wfa, A):
    http = client(wfa)
    with http.session_transaction() as s:
        s["user_id"] = A.get_user_by_name(ADMIN[0])["id"]
    assert http.get("/api/workspaces").status_code == 401


def test_idle_session_expires(A, wfa, person):
    http, _, uid = person()
    A._execute("UPDATE sessions SET last_seen = last_seen - 32 * 86400 WHERE user_id = ?", (uid,))
    assert http.get("/api/workspaces").status_code == 401


# ── getting back in ──

def test_recovery_code(wfa, A):
    name = new_name()
    codes = CODE_RE.findall(signup(wfa, name).text)
    stored = [r["code_hash"] for r in A._execute("SELECT code_hash FROM recovery_codes", fetch="all")]
    assert not set(codes) & set(stored)
    uid = A.get_user_by_name(name)["id"]
    A.set_status(uid, "pending", "active")
    old = login(wfa, name)

    def forgot(user, code, pw="another long phrase"):
        return client(wfa).post("/forgot", data={"username": user, "code": code, "password": pw, "confirm": pw})
    wrong = forgot(name, "AAAA-BBBB-CCCC")
    unknown = forgot("no.such.person", codes[0])
    assert wrong.status_code == unknown.status_code == 200
    assert "go together" in wrong.text and "go together" in unknown.text
    assert forgot(name, codes[0], "short").status_code == 200, "a bad password doesn't use the code up"
    assert forgot(name, codes[0].lower().replace("-", " ")).status_code == 302
    assert old.get("/api/workspaces").status_code == 401
    assert login(wfa, name).last.status_code == 200
    assert login(wfa, name, "another long phrase").last.status_code == 302
    assert "go together" in forgot(name, codes[0]).text, "works once"
    assert A.recovery_codes_left(uid) == 7
    assert [forgot(name, "X").status_code for _ in range(8)][-1] == 429


def test_new_recovery_codes_need_the_password(wfa, A, person):
    http, name, uid = person()
    assert http.post("/api/account/recovery-codes", json={}).status_code == 400
    codes = http.post("/api/account/recovery-codes", json={"password": PW}).json["codes"]
    assert len(set(codes)) == 8 and A.recovery_codes_left(uid) == 8
    assert A.use_recovery_code(name, codes[3]) == uid


def test_reset_link(wfa, A, owner, boss, person):
    http, name, uid = person()
    admin, _, _ = boss
    assert admin.post(f"/api/users/{uid}/reset-link", json={}).status_code == 400
    url = admin.post(f"/api/users/{uid}/reset-link", json={"password": PW}).json["url"]
    path = url.split("localhost", 1)[1]
    assert http.get("/api/workspaces").status_code == 200, "making a link changes nothing yet"
    anyone = client(wfa)
    assert name in anyone.get(path).text
    assert anyone.post(path, data={"password": "short", "confirm": "short"}).status_code == 200
    new = {"password": "a brand new phrase", "confirm": "a brand new phrase"}
    assert anyone.post(path, data=new).status_code == 302
    assert anyone.post(path, data=new).status_code == 404, "works once"
    assert http.get("/api/workspaces").status_code == 401
    assert login(wfa, name, "a brand new phrase").last.status_code == 302
    path = owner.post(f"/api/users/{uid}/reset-link", json={"password": ADMIN[1]}).json["url"].split("localhost", 1)[1]
    A._execute("UPDATE reset_links SET expires_at = 1")
    assert anyone.get(path).status_code == 404, "expires"


# ── terms ──

def test_terms_change_asks_again_once(wfa, person, monkeypatch):
    http, name, _ = person()
    monkeypatch.setattr(wfa.accounts_auth, "TERMS_VERSION", "2099-01-01")
    r = http.get("/budget?x=1")
    assert r.status_code == 302 and r.headers["Location"].startswith("/agree?next=")
    assert http.get("/api/dashboard").status_code == 409
    assert http.get("/api/account/export").status_code == 200, "people who refuse can still take their data"
    assert "tick the box" in http.post("/agree").text
    assert http.post("/agree?next=/budget", data={"agree": "yes"}).headers["Location"] == "/budget"
    assert http.get("/budget").status_code == 200
    assert login(wfa, name).get("/budget").status_code == 200


def test_legal_pages(wfa, monkeypatch):
    monkeypatch.setenv("WFA_CONTACT", "ops <at> example")
    for page in ("/privacy", "/terms"):
        text = client(wfa).get(page).text
        assert 'lang="ar"' in text and "ops &lt;at&gt; example" in text
    assert "outside AI company" in client(wfa).get("/privacy").text
    monkeypatch.setenv("WFA_LLM_URL", "http://10.0.0.5:8081")
    assert "another computer" in client(wfa).get("/privacy").text


# ── databases: limit, invitations ──

def test_workspace_limit(wfa, A, owner, person):
    http, name, uid = person()
    assert "1 of 3" in http.get("/account").text
    assert [http.post("/api/workspaces", json={"name": "x"}).status_code for _ in range(3)] == [200, 200, 422]
    r = http.post("/api/workspaces", json={"name": "x"})
    assert "3 of 3" in r.json["error"] and http.get("/dashboard").status_code == 200
    assert "3 of 3" in http.get("/account").text
    for bad in (0, -1, 51, True, "5", 2.5, None):
        assert owner.put(f"/api/users/{uid}/limit", json={"max_workspaces": bad}).status_code == 400
    assert owner.put(f"/api/users/{uid}/limit", json={"max_workspaces": 1}).status_code == 200
    assert len(http.get("/api/workspaces").json) == 3, "a lower limit keeps what is there"
    assert http.post("/api/workspaces", json={}).status_code == 422
    files = {w["db_file"] for w in A.list_all_workspaces()}
    on_disk = {str(p) for p in Path(wfa.WORKSPACES_DIR).glob("*.db")}
    assert on_disk <= files, "a refused database leaves no file behind"


def test_workspace_limit_is_atomic(wfa, A, person):
    http, _, uid = person()
    cookie = http.get_cookie("session").value
    codes = []

    def go():
        c = client(wfa)
        c.set_cookie("session", cookie)
        codes.append(c.post("/api/workspaces", json={"name": "race"}).status_code)
    threads = [threading.Thread(target=go) for _ in range(12)]
    [t.start() for t in threads]
    [t.join() for t in threads]
    assert codes.count(200) == 2 and len(A.workspaces_owned_by(uid)) == 3


def test_create_delete_loop_is_limited(person):
    http, _, _ = person()
    codes = set()
    for _ in range(25):
        r = http.post("/api/workspaces", json={})
        codes.add(r.status_code)
        if r.status_code == 200:
            http.delete(f"/api/workspaces/{r.json['id']}")
    assert 429 in codes


def test_sharing_needs_consent(wfa, A, person):
    ann, ann_name, ann_id = person()
    bob, bob_name, bob_id = person()
    ws = ann.get("/api/workspaces").json[0]["id"]
    r = ann.post(f"/api/workspaces/{ws}/members", json={"username": bob_name})
    ghost = ann.post(f"/api/workspaces/{ws}/members", json={"username": "ghost.user"})
    assert r.status_code == ghost.status_code == 200
    assert r.json["message"].replace(bob_name, "") == ghost.json["message"].replace("ghost.user", "")
    sent = ann.get("/api/workspaces").json[0]["invites"]
    assert [set(i) for i in sent] == [{"id", "invitee_name"}] * 2, "the list doesn't tell who exists either"
    assert len(bob.get("/api/workspaces").json) == 1 and bob.post(f"/api/workspaces/{ws}/switch").status_code == 403
    invite = bob.get("/api/invites").json[0]
    eve, _, _ = person()
    assert eve.post(f"/api/invites/{invite['id']}/accept").status_code == 404
    assert bob.post(f"/api/invites/{invite['id']}/decline").status_code == 200
    assert not A.is_member(ws, bob_id)
    ann.post(f"/api/workspaces/{ws}/members", json={"username": bob_name})
    invite = bob.get("/api/invites").json[0]
    assert bob.post(f"/api/invites/{invite['id']}/accept").status_code == 200
    assert bob.post(f"/api/invites/{invite['id']}/accept").status_code == 404
    assert bob.post(f"/api/workspaces/{ws}/switch").status_code == 200
    assert bob.post(f"/api/workspaces/{ws}/members", json={"username": "x"}).status_code == 403
    # a removed member's SMS token stays dead, even after being invited back
    token = bob.post("/api/bank-sms/token", json={}).json["token"]
    assert ingest(wfa, token).status_code == 200
    ann.delete(f"/api/workspaces/{ws}/members/{bob_id}")
    assert ingest(wfa, token).status_code == 401
    ann.post(f"/api/workspaces/{ws}/members", json={"username": bob_name})
    bob.post(f"/api/invites/{bob.get('/api/invites').json[0]['id']}/accept")
    assert ingest(wfa, token).status_code == 401
    # cancelling
    ann.post(f"/api/workspaces/{ws}/members", json={"username": "later"})
    sent = ann.get("/api/workspaces").json[0]["invites"]
    for i in sent:
        assert bob.delete(f"/api/workspaces/{ws}/invites/{i['id']}").status_code == 403
        assert ann.delete(f"/api/workspaces/{ws}/invites/{i['id']}").status_code == 200
    assert not ann.get("/api/workspaces").json[0]["invites"]


def test_other_peoples_databases_stay_closed(person):
    ann, _, ann_id = person()
    bob, _, _ = person()
    ws = ann.get("/api/workspaces").json[0]["id"]
    assert bob.post(f"/api/workspaces/{ws}/switch").status_code == 403
    assert bob.put(f"/api/workspaces/{ws}", json={"name": "x"}).status_code == 404
    assert bob.delete(f"/api/workspaces/{ws}").status_code == 404
    assert bob.delete(f"/api/workspaces/{ws}/members/{ann_id}").status_code == 404


# ── deletion and export ──

def test_delete_my_account(wfa, A, person):
    http, name, uid = person()
    http.post("/api/persons", json={"uid": "SEC", "full_name": "Secret Person"})
    token = http.post("/api/bank-sms/token", json={}).json["token"]
    db_file = A.workspaces_owned_by(uid)[0]["db_file"]
    assert http.post("/api/account/delete", json={"password": "nope"}).status_code == 400
    assert A.get_user(uid)
    assert http.post("/api/account/delete", json={"password": PW}).status_code == 200
    assert A.get_user(uid) is None and not os.path.exists(db_file)
    assert http.get("/api/workspaces").status_code == 401 and ingest(wfa, token).status_code == 401
    for table in ("sessions", "recovery_codes", "sms_tokens", "workspace_members"):
        assert not A._execute(f"SELECT 1 FROM {table} WHERE user_id = ?", (uid,), fetch="one"), table
    kept = [p for p in Path(wfa.DELETED_DIR).iterdir() if p.name.endswith(os.path.basename(db_file))]
    assert len(kept) == 1 and stat.S_IMODE(kept[0].stat().st_mode) == 0o600
    purge, now = wfa.accounts_auth.purge_deleted, time.time()
    assert not purge(wfa.DELETED_DIR, 0, now + 29 * 86400)
    assert not purge(wfa.DELETED_DIR, now + 5 * 86400, now + 31 * 86400), "older files get 30 days from the update"
    foreign = Path(wfa.DELETED_DIR) / "my-own-copy.db"
    foreign.write_text("x")
    assert kept[0].name in purge(wfa.DELETED_DIR, 0, now + 31 * 86400)
    assert not kept[0].exists() and foreign.exists()


def test_export_has_everything_owned(wfa, person):
    http, name, _ = person()
    http.post("/api/persons", json={"uid": "ABC", "full_name": "=cmd|calc"})
    http.post("/api/workspaces", json={"name": "../../etc/\u0645\u064a\u0632\u0627\u0646\u064a\u0629"})
    r = http.get("/api/account/export")
    assert r.status_code == 200 and "attachment" in r.headers["Content-Disposition"]
    archive = zipfile.ZipFile(io.BytesIO(r.data))
    names = archive.namelist()
    assert not any(".." in n or n.startswith("/") for n in names)
    assert sum(n.endswith("data.db") for n in names) == 2
    people = archive.read("1 My Finances/persons.csv").decode("utf-8-sig")
    assert "'=cmd|calc" in [c for row in csv.reader(io.StringIO(people)) for c in row]
    about = archive.read("account.json").decode()
    assert json.loads(about)["username"] == name and "scrypt" not in about and "hash" not in about


# ── request checks ──

@pytest.mark.parametrize("headers", [{"Origin": "https://evil.example"}, {"Origin": "null"},
                                     {"Origin": "http://localhost:8099"}, {"Sec-Fetch-Site": "cross-site"},
                                     {"Sec-Fetch-Site": "same-site"}, {"Referer": "https://evil.example/x"}])
def test_other_sites_cannot_post(wfa, person, headers):
    http, name, _ = person()
    assert http.post("/api/budget/reset", data={}, headers=headers).status_code == 403
    assert http.post("/logout", headers=headers).status_code == 403
    assert client(wfa).post("/login", data={"username": name, "password": PW}, headers=headers).status_code == 403
    assert http.get("/api/workspaces").status_code == 200, "and it doesn't sign the person out"


def test_own_pages_and_phones_can_post(wfa, person):
    http, _, _ = person()
    for headers in ({"Origin": "http://localhost"}, {"Sec-Fetch-Site": "same-origin", "Origin": "http://localhost"},
                    {"Referer": "http://localhost/account"}, {}):
        assert http.post("/api/account/life-plan", json={"enabled": False}, headers=headers).status_code == 200
    token = http.post("/api/bank-sms/token", json={}).json["token"]
    assert ingest(wfa, token, {"Origin": "https://elsewhere.example"}).status_code == 200


def test_request_without_cookie_leaves_cookies_alone(wfa):
    r = client(wfa).get("/api/workspaces")
    assert r.status_code == 401 and "Set-Cookie" not in r.headers


def ingest(wfa, token, headers=None, text=None):
    return client(wfa).post("/api/bank-sms/ingest", json={"text": text or f"hello {uuid.uuid4()}"},
                            headers={"Authorization": f"Bearer {token}", **(headers or {})})


def test_size_limits(wfa, person):
    http, name, _ = person()
    r = http.post("/api/budget", json={"category": "a", "description": "x" * (5 << 20), "amount": 1})
    assert r.status_code == 413 and not r.json["ok"]
    assert http.post("/api/workspaces", json={"name": "x" * 20_000}).status_code == 413
    assert client(wfa).post("/login", data={"username": name, "password": "b" * 2_000_000}).status_code == 413
    token = http.post("/api/bank-sms/token", json={}).json["token"]
    assert ingest(wfa, token, text="z" * 100_000).status_code == 413
    sms = "Your credit card ending with#1111 was charged for EGP {}.00 at \u0645\u062d\u0644 on 10/12/26 at 11:30. Card available limit is EGP 3229.75.\n\n"
    pasted = "".join(sms.format(i) for i in range(1, 200))
    assert http.post("/api/bank-sms/paste", json={"text": pasted}).status_code == 200


def test_sms_flood_asks_the_phone_to_retry(wfa, person, monkeypatch):
    http, _, _ = person()
    token = http.post("/api/bank-sms/token", json={}).json["token"]
    monkeypatch.setattr(wfa.accounts_auth, "SMS_PER_10_MIN", 3)
    codes = [ingest(wfa, token).status_code for _ in range(5)]
    assert codes == [200, 200, 200, 503, 503], "4xx would make the Android app drop the message"


@pytest.mark.parametrize("target", ["//evil.com", "https://evil.com", "/\\evil.com", "/\t/evil.com", "/\n/evil.com",
                                    " /evil", "/\r\n/evil.com", "javascript:alert(1)", ""])
def test_no_open_redirect(wfa, target):
    r = client(wfa).post("/login", query_string={"next": target}, data={"username": ADMIN[0], "password": ADMIN[1]})
    assert r.status_code == 302 and r.headers["Location"] == "/dashboard"


def test_next_still_works(wfa):
    r = client(wfa).post("/login?next=/budget?tab=2", data={"username": ADMIN[0], "password": ADMIN[1]})
    assert r.headers["Location"] == "/budget?tab=2"


def test_headers(wfa, person):
    http, _, _ = person()
    for path in ("/account", "/api/persons", "/login"):
        h = http.get(path).headers
        assert "frame-ancestors 'none'" in h["Content-Security-Policy"] and h["X-Frame-Options"] == "DENY"
        assert h["X-Content-Type-Options"] == "nosniff" and h["Cache-Control"] == "no-store"
        assert "Strict-Transport-Security" not in h, "plain http"
    assert http.get("/static/app.js").headers["Cache-Control"] != "no-store"


def test_errors_keep_their_details_in_the_log(wfa, person, monkeypatch):
    http, _, _ = person()

    def broken(*args, **kwargs):
        raise sys.modules["vault"].sqlite3.OperationalError("no such table: secret_table")
    monkeypatch.setattr(wfa.auth, "list_sessions", broken)
    r = http.get("/api/account/sessions")
    assert r.status_code == 500 and "secret_table" not in r.text and "Reference" in r.json["error"]
    assert http.get("/api/nothing").json["ok"] is False


def test_odd_bodies(person):
    http, _, uid = person()
    for body in ("[]", "null", "5", '"x"', "{"):
        for path in ("/api/account/password", "/api/account/delete", "/api/account/recovery-codes"):
            r = http.post(path, data=body, content_type="application/json")
            assert r.status_code in (400, 429), (path, body)


def test_files_are_private(wfa):
    for path in (wfa.AUTH_DB_PATH, wfa.DB_PATH, *Path(wfa.WORKSPACES_DIR).glob("*.db")):
        if os.path.exists(path):   # Main is only created once someone opens it
            assert stat.S_IMODE(os.stat(path).st_mode) == 0o600, path


# ── whole-program checks, in their own process and folder ──

@pytest.fixture
def sandbox(tmp_path):
    """<tmp>/A with a copy of this code in WFA."""
    import shutil
    here = Path(__file__).resolve().parent.parent
    shutil.copytree(here, tmp_path / "A" / "WFA", ignore=shutil.ignore_patterns(
        ".git", "android", "docs", "tests", "__pycache__", "*.db"))
    return tmp_path / "A"


def run(root, code, **env):
    keep = {k: v for k, v in os.environ.items() if not k.startswith("WFA_")}
    r = subprocess.run([sys.executable, "-c", textwrap.dedent(code)], cwd=root / "WFA", text=True,
                       capture_output=True, env={**keep, **env}, timeout=120)
    assert r.returncode == 0, r.stderr[-3000:]
    return r.stdout


def test_upgrade_from_the_old_version(sandbox, tmp_path):
    repo = Path(__file__).resolve().parent.parent
    old = tmp_path / "old.tar"
    if subprocess.run(["git", "-C", str(repo), "archive", "-o", str(old), "1640ed9"], capture_output=True).returncode:
        pytest.skip("needs the git history")
    # The old app runs first, in the same data folder.
    new_code = sandbox / "WFA"
    parked = sandbox / "new"
    new_code.rename(parked)
    new_code.mkdir()
    subprocess.run(["tar", "xf", str(old), "-C", str(new_code)], check=True)
    run(sandbox, """
        import os; os.umask(0o022)
        import app
        c = app.app.test_client()
        c.post('/login', data=dict(username='firstadmin', password='secret'))
        def add(name, **kw):
            assert c.post('/api/users', json=dict(username=name, password='oldpw1', **kw)).status_code == 200
        add('Second.Admin', is_admin=True); add('Mixed Case'.replace(' ', ''))
        add('many')
        m = app.app.test_client(); m.post('/login', data=dict(username='many', password='oldpw1'))
        for i in range(4): assert m.post('/api/workspaces', json=dict(name=f'db{i}')).status_code == 200
        m.post('/api/persons', json=dict(uid='OLD', full_name='Kept Person'))
        wid = m.get('/api/workspaces').json[0]['id']
        m.post(f'/api/workspaces/{wid}/members', json=dict(username='MixedCase'))
        # Main belongs to the second admin, who is not the lowest id
        a = app.auth; second = a.get_user_by_name('Second.Admin')['id']
        a._execute("UPDATE workspaces SET owner_id=? WHERE name='Main'", (second,))
        os.makedirs(app.DELETED_DIR, exist_ok=True)
        open(os.path.join(app.DELETED_DIR, '20250101-000000_old.db'), 'w').write('x')
    """, WFA_ADMIN_USER="firstadmin", WFA_ADMIN_PASSWORD="secret")
    assert stat.S_IMODE((sandbox / "auth.db").stat().st_mode) != 0o600
    import shutil
    shutil.rmtree(new_code)
    parked.rename(new_code)
    check = """
        import app, os, stat
        a = app.auth
        rows = {u['username']: u for u in a.list_users()}
        assert {n: u['role'] for n, u in rows.items()} == {
            'firstadmin': 'admin', 'Second.Admin': 'owner', 'MixedCase': 'user', 'many': 'user'}, dict(rows)
        assert {u['status'] for u in rows.values()} == {'active'}
        assert rows['Second.Admin']['is_admin'] == rows['firstadmin']['is_admin'] == 1
        c = app.app.test_client()
        assert c.post('/login', data=dict(username='many', password='oldpw1')).status_code == 302, 'old password works'
        FIRST = os.environ['FIRST'] == '1'
        r = c.get('/dashboard')
        assert r.status_code == (302 if FIRST else 200), r.status_code
        if FIRST:
            assert '/agree' in r.headers['Location']
            c.post('/agree', data=dict(agree='yes'))
            assert '/account/phone' in c.get('/dashboard').headers['Location'], 'everyone is asked for a number once'
            c.post('/account/phone', data=dict(phone='+20 10 0000 0005'))
        assert c.get('/dashboard').status_code == 200
        ws = c.get('/api/workspaces').json
        assert len(ws) == 5 and any(m['username'] == 'MixedCase' for m in ws[0]['members'])
        assert c.post('/api/workspaces', json={}).status_code == 422
        assert c.get('/api/persons').json[0]['full_name'] == 'Kept Person'
        o = app.app.test_client()
        o.post('/login', data=dict(username='second.admin', password='oldpw1'))
        assert o.get('/dashboard').status_code == (302 if FIRST else 200), 'the owner is asked once too'
        o.post('/agree', data=dict(agree='yes'))
        assert o.get('/api/users/log').status_code == 200
        assert os.path.exists(os.path.join(app.DELETED_DIR, '20250101-000000_old.db')), 'not erased by the update'
        for f in (app.AUTH_DB_PATH, app.DB_PATH, app.SECRET_KEY_PATH):
            assert stat.S_IMODE(os.stat(f).st_mode) == 0o600, f
    """
    run(sandbox, check, FIRST="1")
    run(sandbox, check, FIRST="0")   # starting again changes nothing


def test_owner_falls_back_to_the_first_admin(sandbox):
    run(sandbox, """
        import sqlite3, os
        from auth_store import AuthStore
        s = AuthStore('../x.db')
        ids = [s.create_user(n, 'pw') for n in ('plain', 'adm1', 'adm2')]
        s.create_workspace(ids[0], 'Main', os.path.abspath('../finance.db'))   # Main's owner is no admin
        s.set_role(ids[1], 'admin'); s.set_role(ids[2], 'admin')
        s.ensure_owner(os.path.abspath('../finance.db')); s.ensure_owner(os.path.abspath('../finance.db'))
        assert [s.get_user(i)['role'] for i in ids] == ['user', 'owner', 'admin']
    """)


def test_https_mode(sandbox):
    run(sandbox, """
        import app
        c = app.app.test_client()
        h = {'X-Forwarded-Proto': 'https', 'X-Forwarded-Host': 'money.example', 'X-Forwarded-For': '9.9.9.9'}
        r = c.post('/login', data=dict(username='admin', password='pw'), headers={**h, 'Origin': 'https://money.example'})
        assert r.status_code == 302, r.status_code
        assert all('Secure' in v for v in r.headers.getlist('Set-Cookie')) and r.headers.getlist('Set-Cookie')
        assert 'max-age' in r.headers['Strict-Transport-Security']
        assert 'encrypted (https)' in c.get('/privacy', headers=h).text
    """, WFA_HTTPS="1", WFA_ADMIN_PASSWORD="pw")


def test_public_through_a_carrier(sandbox):
    run(sandbox, """
        import app
        c = app.app.test_client()
        h = {'X-Forwarded-Proto': 'http', 'X-Forwarded-Host': 'money.example'}
        r = c.get('/login?next=/bills', headers=h)
        assert (r.status_code, r.location) == (308, 'https://money.example/login?next=/bills')
        assert c.get('/login').status_code == 200          # the health check on the server itself
        h['X-Forwarded-Proto'] = 'https'
        page = c.get('/privacy', headers=h).text
        assert 'Cloudflare, the company' in page and 'شركة Cloudflare' in page and 'through Cloudflare' in page
        # The visitor is the last address: anything before it was typed by the visitor.
        seen = []
        app.app.view_functions['terms'] = lambda: seen.append(app.accounts_auth.visitor()) or 'ok'
        c.get('/terms', headers={**h, 'X-Forwarded-For': '1.1.1.1, 9.9.9.9'})
        assert seen == ['9.9.9.9']
    """, WFA_HTTPS="1", WFA_CARRIER="Cloudflare", WFA_ADMIN_PASSWORD="pw")


def test_plain_start_and_env(sandbox):
    """`python app.py` with nothing set listens on 0.0.0.0:5050 as before."""
    out = run(sandbox, """
        import sys; sys.modules['waitress'] = None   # not installed
        import app
        app.app.run = lambda **kw: print(kw['host'], kw['port'])
        app.accounts_auth.serve(app.app)
        import os
        os.environ['WFA_PORT'] = '8000'; os.environ['WFA_HTTPS'] = '1'
        app.accounts_auth.serve(app.app)
        import types
        seen = types.ModuleType('waitress'); seen.serve = lambda a, **kw: print('waitress', kw['port'])
        sys.modules['waitress'] = seen
        app.accounts_auth.serve(app.app)
    """)
    assert "0.0.0.0 5050" in out and "127.0.0.1 8000" in out and "waitress 8000" in out


def test_backup(sandbox, tmp_path):
    run(sandbox, """
        import app
        uid = app.auth.create_user('someone', 'pw')
        app._new_workspace(uid, 'x')
        app._manager_for(app.DB_PATH)._execute("INSERT INTO persons (uid, full_name) VALUES ('ABC', 'Kept')")
    """)
    dest = tmp_path / "copies"

    def backup(*args):
        return subprocess.run([sys.executable, "backup.py", "--dest", str(dest), *args], cwd=sandbox / "WFA",
                              text=True, capture_output=True, env={k: v for k, v in os.environ.items() if not k.startswith("WFA_")})
    assert backup("--verify").returncode == 1, "nothing to verify yet"
    r = backup()
    assert r.returncode == 0, r.stderr
    folder = next(dest.iterdir())
    names = sorted(str(p.relative_to(folder)) for p in folder.rglob("*") if p.is_file())
    assert names[0] == "auth.db" and names[1] == "finance.db" and names[2] == "manifest.json" and len(names) == 4
    assert all(stat.S_IMODE(p.stat().st_mode) == 0o600 for p in folder.rglob("*") if p.is_file())
    assert sys.modules["vault"].connect(folder / "finance.db").execute("SELECT full_name FROM persons").fetchone()[0] == "Kept"
    assert backup("--verify").returncode == 0
    # rotation keeps the newest and never touches anything else
    (dest / "holiday photos").mkdir()
    for day in range(1, 17):
        old = dest / f"2020-01-{day:02d}_000000"
        old.mkdir()
        (old / "manifest.json").write_text("{}")
    time.sleep(1.1)
    assert backup().returncode == 0
    kept = sorted(p.name for p in dest.iterdir())
    assert len(kept) == 15 and "holiday photos" in kept and "2020-01-04_000000" not in kept and folder.name in kept
    # damage is noticed
    newest = [p for p in sorted(dest.iterdir()) if p.name[:2] == "20"][-1]
    with open(newest / "finance.db", "r+b") as fh:
        fh.seek(3000)
        fh.write(b"\xff" * 5000)
    assert backup("--verify").returncode == 1
    inside = subprocess.run([sys.executable, "backup.py", "--dest", "copies"], cwd=sandbox / "WFA", capture_output=True)
    assert inside.returncode == 1, "never inside the public repo"


# ── ways around the limits (found attacking the merged app) ──

def test_rewritten_device_cookie_does_not_reset_the_limit(wfa, person):
    """Base64 ignores odd characters, so one signed cookie can be written many ways."""
    http, name, _ = person()
    cookie = http.get_cookie("wfa_known").value
    codes = []
    for i in range(1, 12):
        guess = client(wfa)
        guess.set_cookie("wfa_known", cookie[:-5] + "!" * i + cookie[-5:])
        codes.append(login(wfa, name, "wrong-pass-123", http=guess).last.status_code)
    assert codes[-1] == 429 and codes.count(200) <= 10
    good = []
    for i in range(7):
        guess = client(wfa)
        guess.set_cookie("wfa_known", cookie)
        good.append(login(wfa, name, "wrong-pass-123", http=guess).last.status_code)
    assert good[-1] == 429


def test_one_ipv6_network_is_one_visitor(wfa):
    codes = [client(wfa).post("/signup", data={"username": new_name(), "password": PW, "confirm": PW, "agree": "yes", "phone": PHONE},
                              environ_base={"REMOTE_ADDR": f"2001:db8:1:1::{i:x}"}).status_code for i in range(22)]
    wfa.auth._execute("DELETE FROM users WHERE status = 'pending'")
    assert codes[-1] == 429


def test_forwarded_address_is_ignored_without_a_proxy(wfa, person):
    _, name, _ = person()
    codes = [login(wfa, name, "wrong-pass-123", headers={"X-Forwarded-For": f"9.9.9.{i}"}).last.status_code
             for i in range(7)]
    assert codes[-1] == 429


def test_sms_limit_counts_the_token_however_it_is_sent(wfa, person, monkeypatch):
    http, _, _ = person()
    token = http.post("/api/bank-sms/token", json={}).json["token"]
    monkeypatch.setattr(wfa.accounts_auth, "SMS_PER_10_MIN", 3)
    codes = [client(wfa).post("/api/bank-sms/ingest", json={"text": f"hello {i}"},
                              headers={"Authorization": "Bearer" + " " * (i + 1) + token}).status_code for i in range(4)]
    codes += [client(wfa).post("/api/bank-sms/ingest", json={"text": f"hi {i}", "token": token},
                               environ_base={"REMOTE_ADDR": f"10.0.0.{i}"}).status_code for i in range(2)]
    assert codes == [200, 200, 200, 503, 503, 503]


def test_reset_link_ends_when_the_role_changes(wfa, owner, boss, person):
    http, _, _ = boss
    _, _, uid = person()
    link = http.post(f"/api/users/{uid}/reset-link", json={"password": PW}).json["url"]
    assert owner.post(f"/api/users/{uid}/role", json={"role": "admin", "password": ADMIN[1]}).status_code == 200
    assert client(wfa).get(link).status_code == 404
