"""The report of somebody's debts and the likely people of the debt form, as the web page works them out
(static/features/debt_report.js). The app runs the same cases: native/android/core/.../DebtReportTest.kt."""
import json
from pathlib import Path

import pytest

from features import languages
from test_languages import browser  # noqa: F401  (Chrome, or the test is skipped)

ROOT = Path(__file__).resolve().parent.parent
CASES = json.loads((ROOT / "tests" / "debt_reports.json").read_text(encoding="utf-8"))
MONEY = "(n) => `EGP ${n.toLocaleString('en-US', {minimumFractionDigits: 2})}`"
POUNDS = "(n) => `${n.toLocaleString('en-US', {minimumFractionDigits: 2})} ج.م`"


def page_of(browser, code="en"):  # noqa: F811
    page = browser.new_page()
    page.set_content(f'<html lang="{code}"><head></head><body></body></html>')
    files = ([languages.FOLDER / f"{code}.js", ROOT / "static" / "i18n.js"] if code != "en" else []) + [ROOT / "static" / "features" / "debt_report.js"]
    for file in files:
        page.add_script_tag(content=file.read_text(encoding="utf-8"))
    return page


def rows(entries):
    return [dict(id=i, txn_type=kind, amount=amount, txn_date=day, description=what, due_date=due) for i, (kind, amount, day, what, due) in enumerate(entries)]


@pytest.mark.parametrize("code", ["en", "ar", "es"])
def test_the_message(browser, code):  # noqa: F811
    page = page_of(browser, code)
    for case in CASES["reports"]:
        if code not in case:
            continue
        for entries in (rows(case["entries"]), rows(case["entries"])[::-1]):      # the server sends the newest first
            said = page.evaluate(f"([name, entries, today]) => DebtReport.text(name, entries, today, window.Language ? Language.say : (t) => t, {POUNDS if code == 'ar' else MONEY})",
                                 [case["name"], entries, CASES["today"]])
            assert said.split("\n") == case[code], case["case"]
    page.close()


def test_a_long_account_says_the_older_ones_in_one_line(browser):  # noqa: F811
    page = page_of(browser)
    entries = rows([["Gave", 10, f"2026-{1 + i // 28:02}-{1 + i % 28:02}", "Coffee", ""] for i in range(100)])
    said = page.evaluate(f"([entries, today]) => DebtReport.text('Mona', entries, today, (t) => t, {MONEY})", [entries, CASES["today"]]).split("\n")
    assert said[4] == "• Up to 5 Mar 2026 (61): *EGP 610.00*" and said[5] == "• 6 Mar 2026: *EGP 10.00*"
    assert sum(line.startswith("• ") for line in said) == 40 and "Total: *EGP 1,000.00*" in said
    page.close()


def test_the_likely_people(browser):  # noqa: F811
    page = page_of(browser)
    people = [dict(full_name=name, balance=balance, last_day=day, is_archived=int(bool(away))) for name, balance, day, *away in CASES["people"]]
    for case in CASES["likely"]:
        got = page.evaluate("([people, gave, chosen]) => DebtReport.likely(people, gave, people.find(p => p.full_name === chosen) || null).map(p => p.full_name)",
                            [people, case["gave"], case["chosen"]])
        assert got == case["people"], case
    page.close()
