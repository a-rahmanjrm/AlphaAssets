"""Categories, first steps, the opt-in marriage plan, Drafts removal and safe exports."""
import sys
import json
import re
import sqlite3
import threading
from pathlib import Path

import pytest

from conftest import assert_disc_adds_up, strict_json


# ── categories ───────────────────────────────────────────────────────────────

def test_category_list(wfa):
    import categories
    names = categories.names()
    assert {"Savings", "Utility Bills", "Household", "Subscriptions"} <= set(names)
    assert len(names) == len({n.lower() for n in names}) == len({c["key"] for c in categories.CATEGORIES})
    assert not any(categories.is_reserved(n) for n in names)
    assert all(c["need"] in categories.NEEDS and c["icon"].startswith("<") for c in categories.CATEGORIES)
    presets = [p for c in categories.CATEGORIES for p in c["presets"]]
    assert len(presets) == len(set(presets)) and not any(re.search(r"\bEGP\b", p) for p in presets)
    assert (categories.need_of("Savings"), categories.need_of("eating out & fun"),
            categories.need_of("Something else")) == ("save", "want", "need")


def test_own_category(fresh):
    r = fresh.post("/api/categories", {"name": "Football", "need": "want"})
    own = next(c for c in fresh.get("/api/categories") if c["name"] == "Football")
    assert own["need"] == "want" and own["own_id"] == r["id"]
    for bad in ({"name": "football", "need": "want"}, {"name": "Groceries", "need": "need"},
                {"name": "Donations", "need": "want"}, {"name": "", "need": "want"}, {"name": "x", "need": "?"}):
        fresh.post("/api/categories", bad, status=400)
    item = fresh.budget(50, "Pitch", category="FOOTBALL")
    assert fresh.get("/api/budget")["items"][0]["category"] == "Football"
    fresh.delete(f"/api/categories/{r['id']}", status=400)       # still used
    fresh.delete(f"/api/budget/{item}")
    fresh.delete(f"/api/categories/{r['id']}")
    fresh.delete(f"/api/categories/{r['id']}", status=404)


def test_other_category_names_are_kept_and_offered(fresh):
    i = fresh.budget(10, category="From the desktop app")
    known = {c["name"]: c for c in fresh.get("/api/categories")}
    assert known["From the desktop app"]["known"] is False
    fresh.put(f"/api/budget/{i}", {"category": "From the desktop app", "amount": 20})
    fresh.post("/api/budget", {"amount": 5, "category": "Donations"}, status=400)


def test_subscription_flag(fresh):
    fresh.budget(200, "Netflix", category="Subscriptions")
    fresh.budget(900, "Health Insurance", category="Health", is_subscription=True)
    fresh.budget(300, "Doctor", category="Health")
    flags = {i["description"]: i["is_subscription"] for i in fresh.get("/api/budget")["items"]}
    assert flags == {"Netflix": 1, "Health Insurance": 1, "Doctor": 0}


def test_card_sms_ticks_a_flagged_item_and_logs_it(fresh):
    fresh.setup_card()
    i = fresh.budget(900, "Fitzone", category="Personal Care", is_subscription=True)
    fresh.post("/api/bank-sms/paste", {"text": "Your credit card ending with#1111 was charged for EGP 900.00 at "
                                               "FITZONE on 10/12/26 at 11:30. Card available limit is EGP 9100.00."})
    assert next(x for x in fresh.get("/api/budget")["items"] if x["id"] == i)["is_checked"] == 1
    log = fresh.get("/api/log/disc")["rows"]
    assert log[0]["balance_after"] == assert_disc_adds_up(fresh)
    assert any("Fitzone" in r["description"] for r in log)


def test_paying_the_last_part_ticks_the_item(fresh):
    i = fresh.budget(100)
    assert fresh.post(f"/api/budget/{i}/pay", {"amount": 40})["completed"] is False
    assert fresh.post(f"/api/budget/{i}/pay", {"amount": 60})["completed"] is True
    fresh.post(f"/api/budget/{i}/check")                          # untick: nothing paid
    row = fresh.get("/api/budget")["items"][0]
    assert (row["is_checked"], row["paid_amount"]) == (0, 0) and fresh.disc == -100


# ── a new database ───────────────────────────────────────────────────────────

@pytest.fixture
def newborn(admin):
    """Straight after "Start fresh database", with no setting touched."""
    admin.post("/api/workspaces", {"name": "Newborn"})
    return admin


def test_new_database_gives_nothing_until_asked(newborn):
    assert newborn.get("/api/life")["settings"]["paycheck_donation_percent"] == 0
    split = newborn.get("/api/paycheck/split?amount=12000")
    assert (split["donation"], split["expenses"]) == (0, 12000)


def test_unused_card_is_marked_until_used(newborn):
    dash = newborn.get("/api/dashboard")
    assert [c["unused"] for c in dash["cards"]] == [True]
    assert newborn.get("/api/paycheck/readiness")["rows"][0]["key"] == "budget"   # no card, cash or people rows
    newborn.setup_card()
    assert newborn.get("/api/dashboard")["cards"][0]["unused"] is False


def test_first_steps(newborn):
    def done():
        return {s["key"]: s["done"] for s in newborn.get("/api/setup")["steps"]}
    assert done() == {"bank": False, "cash": False, "payday": False, "bills": False}
    newborn.bank(5000)
    newborn.post("/api/dashboard/cash", {"denominations": {}})
    newborn.post("/api/life/settings", {"pay_day": 25})
    assert done() == {"bank": True, "cash": True, "payday": True, "bills": False}
    newborn.budget(100, category="Groceries")
    last = newborn.get("/api/setup")
    assert last["finished"] is True and last["show"] is False
    assert newborn.get("/api/setup") == {"show": False, "steps": []}


def test_first_steps_can_be_hidden(newborn):
    newborn.post("/api/setup/hide")
    assert newborn.get("/api/setup")["show"] is False


def test_marriage_plan_is_opt_in(newborn):
    assert newborn.get("/api/dashboard")["overview"]["marriage"] is None
    assert 'data-nav="marriage"' not in newborn.http.get("/dashboard").get_data(as_text=True)
    newborn.post("/api/marriage/plan", {"enabled": True})
    assert newborn.get("/api/dashboard")["overview"]["marriage"]["items"] == 92
    assert 'data-nav="marriage"' in newborn.http.get("/dashboard").get_data(as_text=True)


# ── upgrading a database written by the version before this one ──────────────

def old_database(path, sql=""):
    """A database as the previous version left it: made now, then stripped."""
    import db_manager
    db_manager.DatabaseManager(str(path)).close()
    conn = sys.modules["vault"].connect(path)
    conn.executescript("""
        DELETE FROM app_settings;
        DROP TABLE budget_categories;
        ALTER TABLE budget_items DROP COLUMN is_subscription;
        ALTER TABLE paycheck_runs DROP COLUMN applied_seq;
        INSERT INTO balances (record_date, balance_type, amount) VALUES ('2026-01-01', 'Payroll', 100);
        INSERT INTO budget_items (category, description, amount) VALUES ('Subscriptions', 'Netflix', 1), ('Household', 'Rent', 1);
    """ + sql)
    conn.commit()
    conn.close()
    return db_manager.DatabaseManager(str(path))


@pytest.mark.parametrize("sql,on", [
    ("", False),
    ("UPDATE marriage_purchases SET estimate = 5 WHERE id = 1;", True),
    ("UPDATE marriage_purchases SET is_purchased = 1 WHERE id = 2;", True),
    ("DELETE FROM marriage_purchases WHERE id = 3;", True),
    ("INSERT INTO app_settings VALUES ('marriage_target_month', '2027-06');", True),
    ("INSERT INTO app_settings VALUES ('marriage_total_budget', '0');", False),
    ("INSERT INTO marriage_contributions (name, amount, expected_month) VALUES ('x', 1, '2027-01');", True),
])
def test_upgrade(tmp_path, wfa, sql, on):
    db = old_database(tmp_path / "old.db", sql)
    assert (db.get_setting("marriage_plan") == "1") is on
    assert db.get_setting("paycheck_donation_percent", "unset") == "unset"       # keeps the old 15%
    assert db.get_setting("setup_state") == "done"
    assert {r["description"]: r["is_subscription"] for r in db.get_all_budget_items()} == {"Netflix": 1, "Rent": 0}
    db.set_setting("marriage_plan", "0")
    db.close()
    import db_manager
    again = db_manager.DatabaseManager(str(tmp_path / "old.db"))                # a second start changes nothing
    assert again.get_setting("marriage_plan") == "0" and len(again.get_all_budget_items()) == 2
    again.close()


# ── people without codes ─────────────────────────────────────────────────────

def test_debt_by_name(fresh):
    a = fresh
    first = a.post("/api/debt-transaction", {"name": "Sara Ali", "type": "Gave", "amount": 100, "description": "Invented"})
    again = a.post("/api/debt-transaction", {"name": "  sara  ALI ", "type": "Got", "amount": 30, "description": "Invented"})
    assert first["uid"] == again["uid"] and again["balance"] == 70
    others = [a.post("/api/debt-transaction", {"name": n, "type": "Gave", "amount": 1, "description": "Invented"})["uid"]
              for n in ("Sara Adel", "سارة", "Al", "٣", "李")]
    assert len({first["uid"], *others}) == 6 and all(re.fullmatch("[A-Z]{3}", u) for u in others)
    a.post("/api/persons", {"full_name": "sara ali"}, status=400)
    a.post(f"/api/persons/{first['uid']}/archive", {"archived": True})
    a.post("/api/debt-transaction", {"name": "Sara Ali", "type": "Gave", "amount": 1, "description": "Invented"})
    assert first["uid"] in {p["uid"] for p in a.get("/api/persons")}           # back on the list


def test_refused_debt_adds_nobody(fresh):
    fresh.post("/api/debt-transaction", {"name": "New Person", "type": "Gave", "amount": 0, "description": "Invented"}, status=400)
    fresh.post("/api/debt-transaction", {"type": "Gave", "amount": 5, "description": "Invented"}, status=400)
    assert fresh.get("/api/persons") == []


# ── saving safely ────────────────────────────────────────────────────────────

def test_a_change_that_fails_half_way_leaves_nothing(fresh, monkeypatch):
    fresh.setup_card()
    monkeypatch.setattr(type(fresh.db), "add_transaction", lambda *a, **k: 1 / 0)
    r = fresh.raw("POST", "/api/cc/transaction", {"amount": 50, "type": "Debit"})
    error = strict_json(r)["error"]
    assert r.status_code == 500 and "Reference" in error and "Zero" not in error
    monkeypatch.undo()
    assert fresh.db.get_latest_balance("Credit Card") is None
    assert not fresh.db._get_connection().in_transaction


def test_page_loads_and_changes_do_not_deadlock(fresh):
    fresh.setup_card()
    fresh.charge(10)
    second = fresh.app.app.test_client()
    with fresh.http.session_transaction() as mine, second.session_transaction() as theirs:
        theirs.update(mine)
    failed = []

    def work(client, path, body=None):
        for _ in range(15):
            r = client.post(path, json=body) if body else client.get(path)
            if r.status_code != 200:
                failed.append(r.status_code)
    threads = [threading.Thread(target=work, args=a, daemon=True) for a in (
        (fresh.http, "/api/cc/pay-statement", {"amount": 1}), (second, "/api/dashboard"))]
    [t.start() for t in threads]
    [t.join(30) for t in threads]
    assert not any(t.is_alive() for t in threads) and failed == []


# ── Drafts, pins, exports ────────────────────────────────────────────────────

def test_old_drafts_are_offered_once(fresh):
    assert "old draft" not in fresh.http.get("/disc-log").get_data(as_text=True)
    fresh.db._execute("INSERT INTO draft_transactions (amount, description, entity_label) VALUES (5, 'Old one', 'Cash')")
    assert "1 old draft" in fresh.http.get("/disc-log").get_data(as_text=True)
    assert "Old one" in fresh.http.get("/api/export/drafts").get_data(as_text=True)
    fresh.post("/api/export/drafts/hide")
    assert "old draft" not in fresh.http.get("/disc-log").get_data(as_text=True)
    assert len(fresh.db.get_draft_transactions()) == 1


@pytest.mark.parametrize("stored,expected", [
    (["dashboard", "drafts", "life", "budget", "account"], ["dashboard", "life", "budget"]),
    # The wallet always stays: a bar without it gets it in front
    (["drafts", "life", "accounts"], ["dashboard", "life", "accounts"]),
    (["net-worth", "a-page-that-left", "disc-log", "debts"], ["dashboard", "life", "disc-log"]),
    (["life", "debts"], ["dashboard", "life", "debts"]),
    (["life", "debts", "loans", "goals", "account"], ["dashboard", "life", "debts"]),         # more than two, chosen while seven buttons were allowed
])
def test_removed_pages_never_reset_the_bar(wfa, stored, expected):
    import themes
    assert themes.valid_nav_pins(themes.migrate_nav_pins(stored)) == expected


def test_the_plus_is_always_in_the_middle(wfa):
    import themes
    keys = [k for k in themes.NAV_KEYS if k != "marriage"]
    for own in range(3):
        for recent in ("goals", "loans", keys[1], "dashboard", "a-page-that-left", "", None):
            before, after = themes.nav_sides(["dashboard", *keys[1:1 + own]], recent, keys)
            assert len(before) == len(after) <= 1, (own, recent)
            assert len({*before, *after, "dashboard"}) == len(before) * 2 + 1
    assert themes.nav_sides(["dashboard", "budget"], "loans", keys) == (["budget"], ["loans"])


def test_the_page_opened_last_fills_the_empty_place(newborn):
    def bar(path):
        return re.findall(r'nav-item pinned" data-nav="([^"]+)"', newborn.http.get(path).get_data(as_text=True))
    assert newborn.post("/api/account/nav", {"pins": ["dashboard", "life"]})["ok"]
    assert bar("/loans") == ["life", "dashboard", "loans"]      # the page itself, at once
    newborn.http.set_cookie("recent_page", "debts")             # what app.js wrote down there
    assert bar("/dashboard") == ["life", "dashboard", "debts"]
    newborn.http.delete_cookie("recent_page")
    assert newborn.http.post("/api/account/nav", json={"pins": ["life", "debts"]}).status_code == 400
    newborn.app.auth.set_nav_pins(1, json.dumps(["dashboard", "budget", "debts"]))


def test_hidden_marriage_pin_is_replaced(newborn):
    newborn.app.auth.set_nav_pins(1, json.dumps(["marriage", "life", "accounts"]))
    html = newborn.http.get("/dashboard").get_data(as_text=True)
    assert html.count("nav-item pinned") == 3        # the wallet, then the two left
    newborn.app.auth.set_nav_pins(1, json.dumps(["dashboard", "budget", "debts"]))


def test_csv_never_runs_as_a_formula(fresh):
    fresh.budget(5, '=HYPERLINK("http://x")', category="Other")
    fresh.budget(5, "-2+3", category="@SUM(1)")
    fresh.post("/api/assets", {"asset_name": "+cmd", "quantity": 1, "unit": "=1", "value": 1})
    fresh.post("/api/dashboard/payroll", {"amount": -20})
    text = "".join(fresh.http.get(f"/api/export/{n}").get_data(as_text=True)
                   for n in ("budget", "savings", "dashboard"))
    for bad in ('=HYPERLINK', "-2+3", "@SUM(1)", "+cmd", "=1"):
        assert "'" + bad in text and not re.search(r'(^|,)"?' + re.escape(bad), text, re.M)
    assert ",-20.0" in text


def test_user_text_is_escaped_in_every_template(wfa):
    """Every ${...} that reads a user's text into markup goes through esc()."""
    fields = r"(?:description|full_name|item_name|product|category|merchant|note|entity_name|asset_name)"
    bad = []
    for f in Path(wfa.__file__).parent.glob("templates/*.html"):
        for n, line in enumerate(f.read_text(encoding="utf-8").splitlines(), 1):
            for m in re.findall(r"\$\{\s*\w+\." + fields + r"\s*(?:\|\|[^}]*)?\}", line):
                if "<" in line:
                    bad.append(f"{f.name}:{n} {m}")
    assert bad == []
