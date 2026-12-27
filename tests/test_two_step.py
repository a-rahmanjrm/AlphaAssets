"""Two-step sign-in: setting it up, signing in with it, and every way around it."""
import sys
import time
from pathlib import Path

import pytest

PW = "two-step-test-pw"


@pytest.fixture
def ts(wfa):
    return sys.modules["two_step"]


@pytest.fixture
def person(wfa):
    old = wfa.auth.get_user_by_name("twostep")
    if old:
        wfa.auth.delete_user(old["id"])
    uid = wfa.auth.create_user("twostep", PW, terms_version=wfa.accounts_auth.TERMS_VERSION, phone="+201000000008")
    wfa.auth.set_active_workspace(uid, wfa._new_workspace(uid, "x"))
    wfa.auth._execute("DELETE FROM throttle")
    ws = wfa.auth.list_workspaces_for(uid)[0]["id"]
    file = Path(wfa.auth.get_workspace(ws)["db_file"])
    yield uid
    wfa.auth.delete_workspace(ws)
    file.unlink(missing_ok=True)
    wfa.auth.delete_user(uid)
    wfa.auth._execute("DELETE FROM throttle")
    wfa.auth.set_two_step_for_all(False)


def sign_in(wfa, password=PW):
    c = wfa.app.test_client()
    return c, c.post("/login", data={"username": "twostep", "password": password})


def turn_on(wfa, ts, c):
    r = c.post("/api/account/two-step/start", json={"password": PW}).get_json()
    secret = r["secret"].replace(" ", "")
    assert secret in r["link"] and r["qr"].startswith("<svg")
    code = ts.code_at(secret, int(time.time() // 30))
    r = c.post("/api/account/two-step/confirm", json={"code": code}).get_json()
    assert r["ok"] and len(r["codes"]) == 8
    return secret, code, r["codes"]


def forget_step(wfa, uid):   # as if 30 seconds had passed
    wfa.auth._execute("UPDATE users SET totp_step = 0 WHERE id = ?", (uid,))


def test_rfc_6238_vectors(ts):
    secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    for now, code in ((59, "287082"), (1111111109, "081804"), (1234567890, "005924"), (20000000000, "353130")):
        assert ts.code_at(secret, now // 30) == code
        assert ts.matching_step(secret, code[:3] + " " + code[3:], now=now + 30) == now // 30
        assert ts.matching_step(secret, code, now=now + 90) is None
        assert ts.matching_step(secret, code, after=now // 30, now=now) is None
    assert ts.matching_step(secret, "٢٨٧٠٨٢", now=59) is None


def test_password_alone_is_not_enough(wfa, ts, person):
    c, _ = sign_in(wfa)
    other, _ = sign_in(wfa)
    secret, used, codes = turn_on(wfa, ts, c)
    assert c.get("/dashboard").status_code == 200, "this device stays signed in"
    assert other.get("/dashboard").status_code == 302, "devices that used the password alone are signed out"

    c, r = sign_in(wfa)
    assert r.status_code == 302 and "/login/code" in r.location
    assert "wfa_known" not in str(r.headers.getlist("Set-Cookie"))
    assert c.get("/dashboard").status_code == 302 and c.get("/api/account/sessions").status_code == 401
    # The code used to turn it on can't be used again.
    c, _ = sign_in(wfa)
    assert "work" in c.post("/login/code", data={"code": used}).text
    forget_step(wfa, person)
    code = ts.code_at(secret, int(time.time() // 30))
    r = c.post("/login/code?next=/bills", data={"code": code})
    assert r.location == "/bills" and c.get("/dashboard").status_code == 200
    # A recovery code works once.
    c, _ = sign_in(wfa)
    assert c.post("/login/code", data={"code": codes[0].lower()}).location == "/dashboard"
    c, _ = sign_in(wfa)
    assert c.post("/login/code", data={"code": codes[0]}).status_code == 200


def test_no_way_to_the_second_step_without_the_password(wfa, ts, person):
    c, _ = sign_in(wfa)
    turn_on(wfa, ts, c)
    fresh = wfa.app.test_client()
    assert fresh.get("/login/code").location == "/login"
    c, r = sign_in(wfa, "wrong password")
    assert r.status_code == 200 and c.post("/login/code", data={"code": "123456"}).location == "/login"
    # A half-done sign-in ends after ten minutes, and when the password changes.
    c, _ = sign_in(wfa)
    with c.session_transaction() as s:
        s["half"] = [s["half"][0], s["half"][1] - 601, s["half"][2]]
    assert c.get("/login/code").location == "/login"
    c, _ = sign_in(wfa)
    wfa.auth.set_password(person, "another-good-pw-1")
    assert c.get("/login/code").location == "/login"


def test_guessing_codes_is_slowed_down(wfa, ts, person):
    c, _ = sign_in(wfa)
    turn_on(wfa, ts, c)
    c, _ = sign_in(wfa)
    answers = [c.post("/login/code", data={"code": "000000"}).status_code for _ in range(6)]
    assert answers == [200] * 5 + [429]
    c, _ = sign_in(wfa)   # signing in again doesn't start the count over
    assert c.post("/login/code", data={"code": "000000"}).status_code == 429


def test_setup_needs_the_password_and_a_right_code(wfa, ts, person):
    c, _ = sign_in(wfa)
    assert c.post("/api/account/two-step/start", json={"password": "no"}).status_code == 400
    assert c.post("/api/account/two-step/confirm", json={"code": "123456"}).status_code == 400, "nothing started"
    c.post("/api/account/two-step/start", json={"password": PW})
    assert c.post("/api/account/two-step/confirm", json={"code": "abc"}).status_code == 400
    assert not wfa.auth.get_user(person)["totp_secret"], "scanning alone changes nothing"


def test_turning_it_off(wfa, ts, person):
    c, _ = sign_in(wfa)
    secret, _, codes = turn_on(wfa, ts, c)
    assert c.post("/api/account/two-step/start", json={"password": PW}).status_code == 400, "can't be replaced silently"
    off = lambda **data: c.post("/api/account/two-step/off", json=data).status_code
    assert off(password=PW, code="000000") == 400 and off(password="no", code=codes[0]) == 400
    assert off(password=PW, code=codes[0]) == 200
    _, r = sign_in(wfa)
    assert r.location == "/dashboard"


def test_secret_never_leaves(wfa, ts, admin, person):
    c, _ = sign_in(wfa)
    secret, _, _ = turn_on(wfa, ts, c)
    for text in (c.get("/account").text, c.get("/account/two-step").text, admin.http.get("/api/users").text):
        assert secret not in text
    assert [u["two_step"] for u in admin.http.get("/api/users").get_json() if u["id"] == person] == [1]


def test_admins_and_everyone(wfa, ts, admin, person, monkeypatch):
    c, _ = sign_in(wfa)
    assert c.put("/api/users/two-step", json={"on": False}).status_code == 403
    assert admin.http.put("/api/users/two-step", json={"on": True}).status_code == 200
    assert c.get("/dashboard").location == "/account/two-step" and c.get("/account/two-step").status_code == 200
    assert c.get("/api/users").status_code == 409
    turn_on(wfa, ts, c)
    assert c.get("/dashboard").status_code == 200
    admin.http.set_cookie("x", "y")
    assert admin.http.put("/api/users/two-step", json={"on": False}).status_code == 409, "the owner needs it too then"
    wfa.auth.set_two_step_for_all(False)
    # An admin helps someone who lost everything.
    from conftest import ADMIN
    assert admin.http.post(f"/api/users/{person}/two-step-off", json={"password": "no"}).status_code == 400
    assert admin.http.post(f"/api/users/{person}/two-step-off", json={"password": ADMIN[1]}).status_code == 200
    assert c.get("/dashboard").status_code == 302, "signed out"
    # On a public server admins need it and others may choose.
    monkeypatch.setitem(wfa.app.config, "SESSION_COOKIE_SECURE", True)
    with wfa.app.test_request_context("/dashboard"):
        gate = wfa.accounts_auth.two_step_gate
        assert gate({"role": "user", "totp_secret": None}, wfa.auth) is None
        assert gate({"role": "admin", "totp_secret": None}, wfa.auth).location == "/account/two-step"
        assert gate({"role": "owner", "totp_secret": None}, wfa.auth).location == "/account/two-step"
        assert gate({"role": "owner", "totp_secret": "x"}, wfa.auth) is None


def test_an_open_database_from_before(wfa, tmp_path):
    """An auth.db from the last version gets the new columns and nobody is locked out."""
    store = wfa.AuthStore(str(tmp_path / "a.db"))
    uid = store.create_user("kept", PW)
    for col in ("totp_secret", "totp_pending", "totp_step"):
        store._execute(f"ALTER TABLE users DROP COLUMN {col}")
    again = wfa.AuthStore(str(tmp_path / "a.db"))
    assert again.verify_login("kept", PW)["totp_secret"] is None and again.get_user(uid)["totp_step"] == 0
