"""Shared fixtures for the WFA functional tests.

The app writes its data to the PARENT of its code folder, so the code is copied into
a temporary <tmp>/AlphaAssets/WFA and imported from there. Real data is never touched.

Code under test: $WFA_SRC, else the parent of this folder.
All data in these tests is invented.
"""
import datetime as _dt
import importlib
import json
import os
import shutil
import sqlite3
import sys
import uuid
from pathlib import Path

import pytest

ADMIN = ("admin", "admin-test-pw")
USER = ("sample.user", "user-test-pw")
# A quiet day: after pay day (1st), before the default statement day (21 December).
DEFAULT_NOW = _dt.datetime(2026, 12, 10, 12, 0)


def _source() -> Path:
    if os.environ.get("WFA_SRC"):
        return Path(os.environ["WFA_SRC"]).resolve()
    parent = Path(__file__).resolve().parent.parent
    return parent


def _check_lock_order(module):
    """Makes every test also check the order in _money_change()'s docstring: two requests
    that take the same locks in different orders can wait for each other for ever."""
    enter, billing = module._WorkspaceLock.__enter__, module._autobill_lock

    def sms_lock(self):
        assert getattr(self._held, "stack", None) or not billing._is_owned(), "take _sms_lock before _money_change()"
        return enter(self)

    class Billing:
        def __enter__(self):
            manager = module._manager_for(module.g.workspace["db_file"])
            assert billing._is_owned() or not manager._lock._is_owned(), "enter _money_change() before db.transaction()"
            return billing.__enter__()

        def __exit__(self, *exc):
            return billing.__exit__(*exc)
    module._WorkspaceLock.__enter__, module._autobill_lock = sms_lock, Billing()


@pytest.fixture(scope="session")
def wfa(tmp_path_factory):
    """The app module, imported from a throwaway copy of the code."""
    root = tmp_path_factory.mktemp("sandbox") / "AlphaAssets"
    code = root / "WFA"
    shutil.copytree(_source(), code, ignore=shutil.ignore_patterns(
        ".git", "android", "docs", "tests", "__pycache__", "*.db", "*.db.bak*", ".venv", "venv"))
    os.environ.update(WFA_SECRET_KEY="test-only-key", WFA_FX="0", WFA_ADMIN_USER=ADMIN[0],
                      WFA_ADMIN_PASSWORD=ADMIN[1])
    # A test file may have loaded a module from the real folder already. The app must get its own copy, or the fake clock misses it.
    real, tests = _source(), Path(__file__).resolve().parent
    for name, loaded in list(sys.modules.items()):
        file = getattr(loaded, "__file__", None)
        if file and Path(file).resolve().is_relative_to(real) and not Path(file).resolve().is_relative_to(tests):
            del sys.modules[name]
    sys.path.insert(0, str(code))

    # Tests don't need durable writes; skipping fsync makes the suite several times faster.
    connect = sqlite3.connect

    def fast_connect(*args, **kwargs):
        conn = connect(*args, **kwargs)
        conn.execute("PRAGMA synchronous = OFF")
        return conn
    sqlite3.connect = fast_connect
    if os.environ.get("WFA_KEY_FILE"):   # the whole suite can also run encrypted
        import vault
        open_database = vault.connect

        def fast_vault(*args, **kwargs):
            conn = open_database(*args, **kwargs)
            conn.execute("PRAGMA synchronous = OFF")
            return conn
        vault.connect = fast_vault

    module = importlib.import_module("app")
    assert Path(module.__file__).resolve().parent == code.resolve()
    assert Path(module.DATA_DIR).resolve() == root.resolve(), "tests must never use real data"
    _check_lock_order(module)
    module.auth.set_phone(module.auth.get_user_by_name(ADMIN[0])["id"], "+201000000001")     # or every page would ask for it
    return module


class Clock:
    """Fake 'today' for the app's Python code (SQLite's own clock is not faked)."""

    def __init__(self, now):
        self.now = now

    def set(self, year, month, day, hour=12, minute=0):
        self.now = _dt.datetime(year, month, day, hour, minute)

    @property
    def today(self) -> str:
        return self.now.date().isoformat()


@pytest.fixture
def clock(wfa, monkeypatch):
    fake = Clock(DEFAULT_NOW)

    class FakeDate(_dt.date):
        @classmethod
        def today(cls):
            return _dt.date(fake.now.year, fake.now.month, fake.now.day)

    class FakeDateTime(_dt.datetime):
        @classmethod
        def now(cls, tz=None):
            return fake.now

    import bank_sms
    import db_manager
    for module in (wfa, db_manager, bank_sms):
        monkeypatch.setattr(module, "date", FakeDate)
        monkeypatch.setattr(module, "datetime", FakeDateTime)
    from features import spending
    monkeypatch.setattr(spending, "date", FakeDate)

    # paycheck_runs.created_at is a SQLite DEFAULT (real clock): restamp it.
    original = db_manager.DatabaseManager.add_paycheck_run

    def add_paycheck_run(self, *args, **kwargs):
        run_id = original(self, *args, **kwargs)
        self._execute("UPDATE paycheck_runs SET created_at = ? WHERE id = ?",
                      (fake.now.strftime("%Y-%m-%d %H:%M:%S"), run_id))
        return run_id
    monkeypatch.setattr(db_manager.DatabaseManager, "add_paycheck_run", add_paycheck_run)
    return fake


def _reject_constant(name):
    raise AssertionError(f"response is not valid JSON for a browser: contains {name}")


def strict_json(response):
    """Parse like a browser: JSON.parse refuses NaN and Infinity."""
    return json.loads(response.get_data(as_text=True), parse_constant=_reject_constant)


class Api:
    """A signed-in test client. Verbs assert the status (default 200) and return JSON."""

    def __init__(self, module, username, password):
        self.app = module
        self.http = module.app.test_client()
        r = self.http.post("/login", data={"username": username, "password": password})
        assert r.status_code == 302, "login failed"

    def raw(self, method, path, body=None):
        kwargs = {} if body is None else {"data": json.dumps(body), "content_type": "application/json"}
        return self.http.open(path, method=method, **kwargs)

    def _call(self, method, path, body, status):
        r = self.raw(method, path, body)
        assert r.status_code == status, f"{method} {path} {body}: {r.status_code} {r.get_data(as_text=True)[:300]}"
        return strict_json(r)

    def get(self, path, status=200):
        return self._call("GET", path, None, status)

    def post(self, path, body=None, status=200):
        return self._call("POST", path, {} if body is None else body, status)

    def put(self, path, body=None, status=200):
        return self._call("PUT", path, {} if body is None else body, status)

    def delete(self, path, status=200):
        return self._call("DELETE", path, None, status)

    # ── shortcuts ──
    @property
    def disc(self) -> float:
        return self.get("/api/dashboard")["disc"]

    def bank(self, amount, **extra):
        return self.post("/api/dashboard/payroll", {"amount": amount, **extra})

    def bank_balance(self, index=0) -> float:
        return self.get("/api/accounts")["banks"][index]["balance"]

    def card(self, index=0) -> dict:
        return self.get("/api/accounts")["cards"][index]

    def setup_card(self, limit=10000, cutoff_day=20, digits="1111", index=0) -> int:
        card = self.card(index)
        self.put(f"/api/accounts/{card['id']}", {"name": card["name"], "credit_limit": limit,
                                                 "cutoff_day": cutoff_day, "sms_digits": digits})
        return card["id"]

    def charge(self, amount, date=None, kind="Debit", **extra):
        body = {"amount": amount, "type": kind, "description": "Sample shop", **extra}
        if date:
            body["date"] = date
        return self.post("/api/cc/transaction", body)

    def budget(self, amount, description="Sample item", category="Needs", **extra) -> int:
        self.post("/api/budget", {"amount": amount, "category": category,
                                  "description": description, **extra})
        return max(i["id"] for i in self.get("/api/budget")["items"])

    def settings(self) -> dict:
        """Every stored setting of the active workspace."""
        return {r["key"]: r["value"] for r in self.db._execute("SELECT * FROM app_settings", fetch="all")}

    @property
    def db(self):
        """The active workspace's DatabaseManager, for checks the API doesn't expose."""
        with self.http.session_transaction() as s:
            user = self.app.auth.get_user(s["user_id"])
        return self.app._manager_for(self.app.auth.get_workspace(user["active_workspace_id"])["db_file"])


@pytest.fixture
def new_workspace(wfa):
    """Give a user a brand-new empty workspace (made directly, so no per-user limit applies)."""
    opened = []

    def make(username):
        user = wfa.auth.get_user_by_name(username)
        ws_id = wfa._new_workspace(user["id"], f"Test {uuid.uuid4().hex[:6]}")
        wfa.auth.set_active_workspace(user["id"], ws_id)
        opened.append(wfa.auth.get_workspace(ws_id)["db_file"])
    yield make
    for db_file in opened:
        wfa._close_manager(db_file)


@pytest.fixture
def admin(wfa, clock, new_workspace):
    """The admin, signed in, on a brand-new empty workspace, Life plan off."""
    new_workspace(ADMIN[0])
    wfa.auth.set_life_plan(wfa.auth.get_user_by_name(ADMIN[0])["id"], False)
    api = Api(wfa, *ADMIN)
    # New databases give nothing; these tests follow someone who gives 15% of each paycheck.
    api.post("/api/life/settings", {"paycheck_donation_percent": 15})
    return api


@pytest.fixture
def fresh(admin):
    """Alias that reads better when the point is an empty workspace."""
    return admin


@pytest.fixture
def user(wfa, clock, new_workspace):
    """A second, ordinary user with their own empty workspace."""
    if not wfa.auth.get_user_by_name(USER[0]):
        user_id = wfa.auth.create_user(*USER)   # sign-up itself: tests/test_auth.py
        wfa.auth.accept_terms(user_id, wfa.accounts_auth.TERMS_VERSION)
        wfa.auth.set_phone(user_id, "+201000000002")
        wfa.auth.set_max_workspaces(user_id, 10_000)   # every test opens a fresh database
    new_workspace(USER[0])
    return Api(wfa, *USER)


@pytest.fixture
def populated(admin):
    """A workspace with something in every feature (invented figures)."""
    a = admin
    a.bank(20000)
    a.post("/api/accounts", {"kind": "bank", "name": "Second Bank", "balance": 1500, "sms_digits": "7777"})
    payroll = a.get("/api/accounts")["banks"][0]
    a.put(f"/api/accounts/{payroll['id']}", {"name": payroll["name"], "sms_digits": "4444,5555"})
    a.post("/api/dashboard/cash", {"denominations": {"200": 3, "50": 2}})
    a.setup_card()
    a.post("/api/accounts", {"kind": "card", "name": "Second Card", "credit_limit": 5000,
                             "cutoff_day": 5, "sms_digits": "3333"})
    a.charge(6000, "2026-10-05")
    a.charge(750.25)
    a.charge(100, kind="Credit")
    rent = a.budget(3000, "Rent")
    a.budget(900, "Food")
    a.budget(200, "Netflix", category="Subscriptions", billing_day=9)
    a.post(f"/api/budget/{rent}/check")
    for uid, name, kind, amount in (("SAM", "Sample Person", "Gave", 1200), ("ZED", "Zed Example", "Got", 450)):
        a.post("/api/persons", {"uid": uid, "full_name": name})
        a.post("/api/debt-transaction", {"uid": uid, "type": kind, "amount": amount, "description": "Invented"})
    a.post("/api/installments", {"product": "Sample Phone", "total_amount": 6000, "months": 6,
                                 "plan_type": "triple_zero", "start_date": "2026-10-05", "is_cc": True})
    a.post("/api/installments", {"product": "Sample Sofa", "total_amount": 5000, "months": 10,
                                 "plan_type": "with_fees", "fee_amount": 500, "start_date": "2026-11-15"})
    a.post("/api/donations/target", {"target": 1000})
    a.post("/api/donations", {"amount": 250, "description": "Sample charity"})
    a.post("/api/bucketlist", {"item_name": "Sample trip", "cost": 15000})
    a.post("/api/next-month/copy-budget")
    a.post("/api/next-month/expected", {"amount": 25000})
    a.post("/api/savings", {"amount": 8000})
    a.post("/api/assets", {"asset_name": "Gold", "quantity": 5, "unit": "g", "value": 30000})
    a.post("/api/marriage/settings", {"target": "2027-06", "budget": 100000, "fund_balance": 5000,
                                      "monthly_saving": 2000})
    a.post("/api/marriage/contributions", {"name": "Sample gift", "amount": 3000, "expected_month": "2027-02"})
    a.post("/api/bank-sms/paste", {"text": "Your credit card ending with#1111 was charged for EGP 120.00 at "
                                           "SAMPLE CAFE on 10/12/26 at 11:30. Card available limit is EGP 3229.75."})
    return a


def assert_disc_adds_up(api) -> float:
    """§8: one DISC formula, and every view of it must add up to it. Returns DISC."""
    dash = api.get("/api/dashboard")
    disc, b = dash["disc"], dash["disc_breakdown"]
    have, pay = b["have"], b["to_pay"]
    close = lambda x: pytest.approx(x, abs=0.011)   # noqa: E731  (a piaster of rounding)
    assert b["disc"] == disc
    assert have["total"] - pay["total"] == close(disc)
    assert sum(x["amount"] for x in have["banks"]) + have["cash"] + have["people_net"] == close(have["total"])
    assert sum(g["amount"] for g in pay["budget"]) == close(pay["budget_total"]), "budget groups"
    assert sum(i["amount"] for i in pay["installments"]) == close(pay["installments_total"])
    assert (pay["budget_total"] + pay["installments_total"] + pay["donation"] + pay["card_owed"]
            == close(pay["total"]))
    o = dash["overview"]
    if all(x["balance"] >= 0 for x in dash["banks"]):   # the bars hide negative banks
        assert sum(f["amount"] for f in o["flow_in"]) - sum(f["amount"] for f in o["flow_out"]) == \
            pytest.approx(disc, abs=0.05)
    assert api.get("/api/budget")["disc"]["discretionary"] == disc
    assert api.get("/api/next-month")["disc"] == disc
    return disc
