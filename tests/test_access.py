"""Every route, walked from the app's own route list, by people who may not use it:
strangers, people waiting for approval, paused people, people who haven't accepted the
terms, and a signed-in user going after someone else's data with every id there is.
A route added later is covered without touching this file."""
import sys
import sqlite3

import pytest

from conftest import Api

PW = "correct horse battery"
MARK = "ZQX-PRIVATE"
PUBLIC = {"static", "login", "login_code", "signup", "forgot", "reset_link", "privacy", "terms", "api_bank_sms_ingest",
          "api_mobile_welcome", "api_mobile_login", "api_mobile_signup", "api_mobile_forgot", "api_mobile_reset"}
# Everything a client might try to smuggle in.
GREEDY = {
    "role": "owner", "is_admin": True, "status": "active", "max_workspaces": 50, "terms_version": "x",
    "username": "admin", "password": "wrong-password-1", "name": "Taken over", "amount": 1, "target": 1,
    "day": 1, "enabled": True, "text": "hello", "theme": "preset:midnight", "pins": [], "mood": "calm",
    "yes": True, "who": "walk.victim", "phone": "+201000000009", "phone_confirmed": True, "due": "2027-01-01", "on": True,
}


def urls(wfa, ids):
    """(endpoint, method, url) for every rule, with each id in turn in its placeholders."""
    for rule in wfa.app.url_map.iter_rules():
        if rule.endpoint == "static":
            continue
        for method in sorted(rule.methods - {"HEAD", "OPTIONS"}):
            for i in (ids if rule.arguments else ids[:1]):
                values = {}
                for name in rule.arguments:
                    number = type(rule._converters[name]).__name__ == "IntegerConverter"
                    words = {"answer": "accept", "change": "restore", "mood": "calm", "month": "2026-12"}
                    values[name] = i if number else words.get(name, "PRV")
                with wfa.app.test_request_context():
                    yield rule.endpoint, method, wfa.app.url_map.bind("localhost").build(rule.endpoint, values, method=method)


def dump(path):
    conn = sys.modules["vault"].connect(path)
    try:
        if not hasattr(conn, "iterdump"):   # SQLCipher's module has none
            return sys.modules["vault"].fingerprint(path)
        return "\n".join(conn.iterdump())
    finally:
        conn.close()


def make(wfa, name, status="active", terms=True):
    auth = wfa.auth
    old = auth.get_user_by_name(name)
    if old:
        auth.delete_user(old["id"])
    uid = auth.create_user(name, PW, status=status,
                           terms_version=wfa.accounts_auth.TERMS_VERSION if terms else None, phone="+201000000007")
    ws = wfa._new_workspace(uid, name if name == "walk.mallory" else f"{MARK} {name}")
    auth.set_active_workspace(uid, ws)
    return uid, ws


@pytest.fixture(autouse=True)
def leave_nothing(wfa):
    yield
    wfa.auth._execute("DELETE FROM throttle")
    for user in wfa.auth.list_users():
        if user["username"].startswith("walk."):
            for ws in wfa.auth.workspaces_owned_by(user["id"]):
                wfa.auth.delete_workspace(ws["id"])
                wfa._discard_workspace_file(ws["db_file"])
            wfa.auth.delete_user(user["id"])


@pytest.fixture
def victim(wfa, clock):
    uid, ws = make(wfa, "walk.victim")
    api = Api(wfa, "walk.victim", PW)
    api.bank(5000)
    api.budget(100, f"{MARK} rent", category="Housing & Rent")
    api.post("/api/persons", {"uid": "PRV", "full_name": f"{MARK} person"})
    api.post("/api/debt-transaction", {"uid": "PRV", "type": "Gave", "amount": 70, "description": MARK})
    api.post("/api/goals", {"name": f"{MARK} goal", "type": "treat", "cost": 500})
    api.post("/api/bank-sms/paste", {"text": f"Your credit card ending with#1111 was charged for EGP 12.00 at {MARK} on "
                                             "10/12/26 at 11:30. Card available limit is EGP 900.00."})
    wfa.auth.create_sms_token(uid, ws)
    wfa.auth.add_user_theme(uid, MARK, "#111111", "#222222", "#eeeeee")
    wfa.auth.invite(ws, "nobody.at.all", uid)
    return uid, ws, api


def test_every_route_refuses_people_who_are_not_let_in(wfa, clock, victim):
    make(wfa, "walk.pending", status="pending")
    paused, _ = make(wfa, "walk.paused")
    new, _ = make(wfa, "walk.noterms", terms=False)
    paused_api, new_api = Api(wfa, "walk.paused", PW), Api(wfa, "walk.noterms", PW)
    wfa.auth.set_status(paused, "active", "suspended")
    pending = wfa.app.test_client()
    pending.post("/login", data={"username": "walk.pending", "password": PW})
    before = dump(wfa.AUTH_DB_PATH)
    wrong = []
    for endpoint, method, url in urls(wfa, [1]):
        if endpoint in PUBLIC:
            continue
        for who, http in (("stranger", wfa.app.test_client()), ("pending", pending), ("paused", paused_api.http)):
            r = http.open(url, method=method, json=GREEDY)
            ok = r.status_code == 401 if url.startswith("/api/") else (
                r.status_code == 302 and r.headers["Location"].startswith("/login"))
            if not ok:
                wrong.append((who, method, url, r.status_code))
        if endpoint in wfa.accounts_auth.TERMS_FREE_ENDPOINTS:
            continue
        r = new_api.http.open(url, method=method, json=GREEDY)
        if not (r.status_code == 409 if url.startswith("/api/") else
                r.status_code == 302 and r.headers["Location"].startswith("/agree")):
            wrong.append(("terms", method, url, r.status_code))
    assert not wrong
    assert dump(wfa.AUTH_DB_PATH) == before


def test_every_route_keeps_other_peoples_data(wfa, clock, victim):
    vid, vws, api = victim
    mallory, own = make(wfa, "walk.mallory")
    http = Api(wfa, "walk.mallory", PW)
    auth = wfa.auth
    invites = [i["id"] for i in auth.invites_sent(vws)]
    sessions = [s["id"] for s in auth.list_sessions(vid)]
    themes = [t["id"] for t in auth.list_user_themes(vid)]
    ids = sorted({1, vid, vws, *invites, *sessions, *themes})
    db_file = auth.get_workspace(vws)["db_file"]

    def theirs():
        mine = lambda table, col="user_id": [tuple(r) for r in auth._execute(  # noqa: E731
            f"SELECT * FROM {table} WHERE {col} = ?", (vid,), fetch="all")]
        return dump(db_file), [tuple(r) for r in auth._execute(
            "SELECT id, username, password_hash, role, status, max_workspaces, active_workspace_id FROM users"
            " WHERE id != ?", (mallory,), fetch="all")], [mine(t) for t in (
                "sessions", "sms_tokens", "user_themes", "workspace_members", "recovery_codes", "reset_links")], \
            mine("workspaces", "owner_id"), mine("workspace_invites", "invited_by")
    before = theirs()
    leaks, crashes = [], []
    body = {**GREEDY, "workspace_id": vws, "ws_id": vws, "user_id": vid, "owner_id": mallory, "uid": "PRV"}
    for endpoint, method, url in urls(wfa, ids):
        if endpoint in PUBLIC or endpoint == "logout":
            continue
        for path in (url, f"{url}?workspace_id={vws}&user_id={vid}"):
            wfa.auth._execute("DELETE FROM throttle")
            r = http.http.open(path, method=method, json=body)
            if MARK.encode() in r.get_data():
                leaks.append((method, path))
            if r.status_code >= 500:
                crashes.append((method, path, r.get_data()[:80]))
            me = auth.get_user(mallory)
            assert (me["role"], me["is_admin"], me["status"], me["max_workspaces"]) == ("user", 0, "active", 3), path
            if not auth.session_user(_sid(http)):
                http = Api(wfa, "walk.mallory", PW)      # that route signed us out
            if not auth.is_member(own, mallory):
                own = wfa._new_workspace(mallory, "again")
            auth.set_active_workspace(mallory, own)
    assert not leaks
    assert theirs() == before
    assert not crashes


def _sid(api):
    with api.http.session_transaction() as s:
        return s.get("sid", "")
