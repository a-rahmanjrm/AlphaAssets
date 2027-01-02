"""Every GET page and GET API answers, on an empty workspace and on a full one."""
import re

import pytest

from conftest import strict_json

PAGES = ["/dashboard", "/credit-card", "/accounts", "/budget", "/next-month", "/debts", "/installments",
         "/donations", "/bucket-list", "/life", "/marriage", "/disc-log", "/bank-sms", "/confirm", "/account"]
REDIRECTS = {"/drafts": "/dashboard", "/": "/dashboard", "/savings-assets": "/life", "/net-worth": "/life"}
APIS = ["/api/dashboard", "/api/fx", "/api/dashboard/cash", "/api/marriage", "/api/cc/transactions", "/api/cc/balance",
        "/api/accounts", "/api/bank-sms", "/api/budget", "/api/budget/settings", "/api/categories", "/api/setup", "/api/next-month",
        "/api/persons", "/api/persons?include_archived=1", "/api/installments", "/api/donations",
        "/api/donations/start-month", "/api/bucketlist", "/api/paycheck/readiness",
        "/api/paycheck/split?amount=10000", "/api/life", "/api/savings", "/api/disc-log", "/api/log/disc",
        "/api/log/cc", "/api/log/budget", "/api/log/debts", "/api/log/donations", "/api/log/savings",
        "/api/log/events", "/api/users", "/api/workspaces"]
EXPORTS = ["drafts", "dashboard", "cc", "budget", "debts", "donations", "bucketlist", "savings", "disclog"]


@pytest.mark.parametrize("path", PAGES)
def test_page_fresh(fresh, path):
    r = fresh.http.get(path)
    assert r.status_code == 200 and "<html" in r.get_data(as_text=True).lower()


@pytest.mark.parametrize("path", APIS)
def test_api_fresh(fresh, path):
    fresh.get(path)


def test_every_page_and_api_populated(populated):
    for path in PAGES:
        assert populated.http.get(path).status_code == 200, path
    for path in APIS + ["/api/persons/SAM", "/api/persons/SAM/transactions"]:
        populated.get(path)


def test_pages_with_life_plan_on(populated):
    populated.post("/api/account/life-plan", {"enabled": True})
    for path in PAGES:
        assert populated.http.get(path).status_code == 200, path
    assert populated.get("/api/dashboard")["life"] is not None


@pytest.mark.parametrize("path,target", REDIRECTS.items())
def test_redirects(fresh, path, target):
    r = fresh.http.get(path)
    assert r.status_code == 302 and r.headers["Location"].endswith(target)


def test_this_file_lists_every_get_route(wfa):
    """A new GET route in app.py must be added above, so it gets tested (feature modules test their own)."""
    listed = {p.split("?")[0] for p in PAGES + APIS} | set(REDIRECTS) | {f"/api/export/{e}" for e in EXPORTS}
    listed |= {"/login"}
    routes = {r.rule for r in wfa.app.url_map.iter_rules()
              if "GET" in r.methods and not r.arguments and r.endpoint != "static"
              and wfa.app.view_functions[r.endpoint].__module__ == wfa.__name__}
    assert routes - listed == set()


def test_every_api_path_used_by_the_front_end_exists(wfa):
    from pathlib import Path
    code = Path(wfa.__file__).parent
    rules = [re.sub(r"<[^>]+>", "X", r.rule) for r in wfa.app.url_map.iter_rules()]
    missing = set()
    leftovers = {"script.js", "submissions.js", "index.html", "submissions.html"}   # unused, KIBI §4
    for f in [*code.glob("templates/*.html"), *code.glob("static/*.js")]:
        if f.name in leftovers:
            continue
        for path in re.findall(r"[\"'`](/api/[\w/${}.\-]+)[\"'`?]", f.read_text(encoding="utf-8")):
            shape = re.sub(r"\$\{.*?\}", "X", path)
            if shape.rstrip("/") not in rules and not any(r.startswith(shape) for r in rules):
                missing.add(f"{f.name}: {path}")
    assert missing == set()


def test_login_required(wfa):
    client = wfa.app.test_client()
    assert client.get("/api/dashboard").status_code == 401
    assert client.get("/dashboard").status_code == 302


# ── exports ──────────────────────────────────────────────────────────────────

@pytest.mark.parametrize("name", EXPORTS)
def test_export_fresh(fresh, name):
    r = fresh.http.get(f"/api/export/{name}")
    assert r.status_code == 200 and r.mimetype == "text/csv"


@pytest.mark.parametrize("name", EXPORTS)
def test_export_populated(populated, name):
    r = populated.http.get(f"/api/export/{name}")
    assert r.status_code == 200 and r.mimetype == "text/csv"
    assert "attachment" in r.headers["Content-Disposition"]
    expected = {"drafts": "Description", "dashboard": "Free to spend", "cc": "Sample shop", "budget": "Netflix",
                "debts": "Sample Person", "donations": "Sample charity", "bucketlist": "Sample trip",
                "savings": "Gold", "disclog": "Rent"}[name]
    assert expected in r.get_data(as_text=True)


def test_backup_fund_is_not_exported(populated):
    populated.post("/api/life/backup", {"amount": 98765.43})
    for name in ("savings", "dashboard"):
        assert "98765.43" not in populated.http.get(f"/api/export/{name}").get_data(as_text=True)


# ── users and workspaces (the basics; security is audited elsewhere) ─────────

def test_workspaces_are_isolated(populated, user):
    assert user.disc == 0
    assert user.get("/api/persons") == []
    main = next(w["id"] for w in populated.get("/api/workspaces") if w["active"])
    user.post(f"/api/workspaces/{main}/switch", status=403)
    user.put(f"/api/workspaces/{main}", {"name": "x"}, status=404)
    user.delete(f"/api/workspaces/{main}", status=404)


def test_ordinary_user_is_not_admin(user):
    user.get("/api/users", status=403)
    user.post("/api/users", {"username": "x", "password": "123456", "is_admin": True}, status=405)   # the route is gone


def test_user_can_create_rename_switch(user):
    first = user.get("/api/workspaces")
    ws = user.post("/api/workspaces", {"name": "Extra"})["id"]
    user.put(f"/api/workspaces/{ws}", {"name": "Renamed"})
    assert next(w["name"] for w in user.get("/api/workspaces") if w["active"]) == "Renamed"
    user.post(f"/api/workspaces/{first[0]['id']}/switch")
    user.delete(f"/api/workspaces/{ws}")
    assert len(user.get("/api/workspaces")) == len(first)


def test_deleted_workspace_file_is_kept_aside(wfa, user):
    import os
    ws = next(w for w in user.get("/api/workspaces") if w["active"])
    user.bank(10)
    before = len(os.listdir(wfa.DELETED_DIR)) if os.path.isdir(wfa.DELETED_DIR) else 0
    user.delete(f"/api/workspaces/{ws['id']}")
    assert len(os.listdir(wfa.DELETED_DIR)) == before + 1


def test_account_preferences(admin):
    admin.post("/api/account/nav", {"pins": ["dashboard", "budget", "life"]})
    admin.post("/api/account/nav", {"pins": ["dashboard"]})                 # only the wallet, the + and the menu
    admin.post("/api/account/nav", {"pins": ["budget", "life"]}, status=400)
    admin.post("/api/account/nav", {"pins": ["dashboard", "budget", "life", "debts"]}, status=400)
    admin.post("/api/account/password", {"current": "wrong", "new": "123456"}, status=400)


def test_the_pages_wear_the_colors_of_the_app(admin):
    import palette
    page = lambda url="/dashboard": admin.http.get(url).get_data(as_text=True)   # noqa: E731
    admin.put("/api/mobile/look", {"set": "blue"})                          # another file's tests may have left their own colors
    both = page()
    assert palette.sheet(None, True) in both and palette.sheet(None, False) in both and "prefers-color-scheme:dark" in both
    look = {"set": "own", "colors": ["#123456", "#ff8800", "#101010"]}
    try:
        admin.put("/api/mobile/look", look)
        admin.http.set_cookie("shade", "dark")
        assert f":root{{{palette.sheet(look, True)}}}" in page() and "prefers-color-scheme" not in page()
        assert 'value="#ff8800"' in page("/account")
        admin.http.set_cookie("shade", "purple</style>")
        assert "purple" not in page()
    finally:
        admin.http.delete_cookie("shade")
        admin.put("/api/mobile/look", {"set": "blue"})
    assert admin.http.get("/login").status_code in (200, 302)


def test_five_buttons_at_most(admin):
    import re
    admin.post("/api/account/nav", {"pins": ["dashboard", "budget", "debts"]})
    page = admin.http.get("/loans").get_data(as_text=True)
    nav = page[page.index('<nav class="main-nav"'):page.index("</nav>")]
    assert len(re.findall(r'class="nav-(?:item|add)', nav)) == 5


def test_json_is_browser_safe_on_fresh(fresh):
    strict_json(fresh.raw("GET", "/api/dashboard"))
