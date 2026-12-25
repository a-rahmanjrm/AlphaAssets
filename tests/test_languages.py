"""The pages and the answers in Arabic and Spanish: features/languages.py, static/i18n.js and static/i18n/*.js."""
import json
import re
from pathlib import Path

import pytest

from features import languages
from features.loan_texts import ARABIC_SUMMARY, AYAT, DIFFERING_VIEW, RULINGS
from features.banks import SAVINGS_NOTE

ROOT = Path(__file__).resolve().parent.parent
OTHERS = [code for code in languages.LANGUAGES if code != "en"]
FIGURE = re.compile(r"[0-9][0-9,.]*[0-9]|[0-9]")


@pytest.fixture(scope="module", params=OTHERS)
def book(request):
    return languages.dictionary(request.param)


def filled(english: str, what: str = "7") -> str:
    return languages.tidy(english.replace("{}", what))


SAMPLES = [
    "Paid", "paid", "Paid 7", "Save EGP 1,200.00", "4 Dec", "Fri, 4 Dec 2026", "Friday, December 4", "December 2026", "25 Dec 2026 17:29",
    "in 2 days", "in 5 days", "in 11 days", "in 100 days", "2 years 3 mo", "National Bank of Egypt", "Most of it was Other (EGP 2,199).",
    "Zara: no payment recorded for December 2026", "Pay Car loan EGP 4,707.94, by 5 Jan.", "[Groceries] Help for Parents EGP 2,500.00",
    "With fees ·", "· last statement Aug 2027", "Something nobody ever translated, of course.", "a · Paid · b", "Dashboard — AlphaAssets",
    "Can the next one wait until 1 Jan?", "New message", "1 message", "3 messages", "", " ", "−EGP 5.00", "Paid\nPaid 7",
]


# ── the dictionaries ─────────────────────────────────────────────────────────

def test_both_languages_know_the_same_sentences():
    """A sentence is left out only where the other language writes it the same way."""
    ar, es = languages.words("ar"), languages.words("es")
    assert len(ar) > 4000
    assert [k for k in ar if k not in es and len(k.split()) > 3] == []
    assert [k for k in es if k not in ar and "Apache License" not in k] == []


@pytest.mark.parametrize("code", OTHERS)
def test_every_place_is_filled_and_digits_stay_western(code):
    wrong = []
    for english, said in languages.words(code).items():
        places = english.count("{}")
        for form in said.split("~"):
            if {int(n) for n in re.findall(r"\{(\d+)\}", form)} - set(range(1, places + 1)) or "{}" in form:
                wrong.append(english)
        if "~" in said and (code != "ar" or said.count("~") != 3):
            wrong.append(english)
        if re.search("[٠-٩۰-۹]", said) or not said.strip():
            wrong.append(english)
    assert wrong == []


@pytest.mark.parametrize("code", OTHERS)
def test_no_figure_is_lost_or_changed(code):
    """The digits written in a sentence are in its translation too."""
    wrong = {}
    for english, said in languages.words(code).items():
        if "~" in said:
            continue
        kept = [f.strip(".,") for f in FIGURE.findall(re.sub(r"\{\d*\}", "", said))]
        lost = [f for f in FIGURE.findall(english) if len(f) > 1 and f.strip(".,") not in kept]
        if lost:
            wrong[english] = said
    assert wrong == {}


# ── saying a sentence ────────────────────────────────────────────────────────

def test_figures_and_names_stay_as_they_are():
    say = lambda text: languages.say(text, "ar")
    assert say("National Bank of Egypt") == "National Bank of Egypt"
    assert "Zara" in say("Zara: no payment recorded for December 2026") and "ديسمبر 2026" in say("Zara: no payment recorded for December 2026")
    assert "EGP 4,707.94" in say("Pay Car loan EGP 4,707.94, by 5 Jan.")
    assert say("Something nobody ever translated, of course.") == "Something nobody ever translated, of course."
    assert say("Zara") == "Zara" and languages.say("Paid", "en") == "Paid"


def test_arabic_counts():
    say = lambda text: languages.say(text, "ar")
    assert [say(f"in {n} days") for n in (2, 3, 11, 100)] == ["بعد يومين", "بعد 3 أيام", "بعد 11 يومًا", "بعد 100 يوم"]
    assert say("1 message") != "1 message" and say("New message") != say("1 message")


def test_dates():
    assert languages.say("Fri, 4 Dec 2026", "ar") == "الجمعة 4 ديسمبر 2026"
    assert languages.say("4 December 2026", "es") == "4 de diciembre de 2026" and languages.say("4 Dec", "es") == "4 dic"


@pytest.mark.parametrize("code", OTHERS)
def test_religious_texts_stay_until_someone_who_knows_them_checked_a_translation(code):
    texts = [t for *_, t in AYAT] + [t for _, t, _ in RULINGS] + [n for n, *_ in RULINGS] + [DIFFERING_VIEW[0], ARABIC_SUMMARY, SAVINGS_NOTE["text"]]
    assert [t for t in texts if languages.say(t, code) != t] == []


def test_a_long_strange_text_is_given_up_soon(book):
    import time
    start = time.perf_counter()
    book.say("It is the end of the month, and to you, for the bank, on the card, at the shop, of it, " * 60)
    assert time.perf_counter() - start < 2


# ── the pages ────────────────────────────────────────────────────────────────

def test_the_page_asks_in_which_language(wfa):
    anon = wfa.app.test_client()
    page = anon.get("/login").get_data(as_text=True)
    assert '<html lang="en" dir="ltr"' in page and "i18n.js" not in page
    page = anon.get("/login", headers={"Accept-Language": "ar-EG,ar;q=0.9,en;q=0.5"}).get_data(as_text=True)
    assert '<html lang="ar" dir="rtl"' in page and "/static/i18n/ar.js" in page and "/static/i18n.js" in page
    page = anon.get("/login", headers={"Accept-Language": "fr"}).get_data(as_text=True)
    assert '<html lang="en"' in page


def test_a_person_picks_a_language(admin):
    client = admin.http
    assert client.post("/api/account/language", json={"language": "xx"}).status_code == 400
    assert client.post("/api/account/language", json=["ar"]).status_code == 400
    assert client.post("/api/account/language", json={"language": "es"}).get_json() == {"ok": True, "language": "es"}
    assert '<html lang="es" dir="ltr"' in client.get("/account").get_data(as_text=True)
    client.post("/api/account/language", json={"language": "en"})
    page = client.get("/account", headers={"Accept-Language": "ar"}).get_data(as_text=True)
    assert '<html lang="en"' in page


def test_answers_to_the_phone_app(admin):
    client = admin.http
    wrong = {"language": "xx"}
    english = client.post("/api/account/language", json=wrong).get_json()["error"]
    arabic = client.post("/api/account/language", json=wrong, headers={"X-Language": "ar"}).get_json()["error"]
    assert english == "Choose one of the languages" and arabic == languages.say(english, "ar") != english
    assert client.post("/api/account/language", json=wrong, headers={"X-Language": "zz"}).get_json()["error"] == english


def test_the_suggested_names_come_in_the_language(admin):
    client, headers = admin.http, {"X-Language": "ar"}
    def rent(**kw):
        got = client.get("/api/categories", **kw).get_json()
        rows = got if isinstance(got, list) else got["categories"]
        return next(c for c in rows if c["name"] == "Housing & Rent")["presets"][0]["name"]
    assert rent() == "Rent"
    assert rent(headers=headers) == languages.say("Rent", "ar") != "Rent"


def test_the_currencies_have_a_name_in_the_language(admin):
    for code in OTHERS:
        plain = admin.http.get("/api/currency").get_json()["choices"]
        said = admin.http.get("/api/currency", headers={"X-Language": code}).get_json()["choices"]
        assert [c["code"] for c in plain] == [c["code"] for c in said]
        assert [c["name"] for c, d in zip(plain, said) if c["name"] == d["name"] and c["code"] != "EUR"] == []


def test_the_marriage_list_reads_in_every_language_and_is_kept_in_english(admin):
    client, ar = admin.http, {"X-Language": "ar"}
    for code in OTHERS:                       # so each one is found again when it comes back
        assert len(languages._wedding_words(code)) == len(languages.WEDDING)
    plain = client.get("/api/marriage").get_json()["purchases"][0]
    said = next(p for p in client.get("/api/marriage", headers=ar).get_json()["purchases"] if p["id"] == plain["id"])
    assert said["name"] == languages.say(plain["name"], "ar") != plain["name"]
    sent = {"name": said["name"], "category": said["category"], "room": said["room"], "estimate": 700}
    assert client.put(f"/api/marriage/purchases/{plain['id']}", json=sent, headers=ar).status_code == 200
    kept = next(p for p in client.get("/api/marriage").get_json()["purchases"] if p["id"] == plain["id"])
    assert (kept["name"], kept["category"], kept["room"], kept["estimate"]) == (plain["name"], plain["category"], plain["room"], 700)
    client.post("/api/marriage/purchases", json={"name": "صورة جدتي", "category": said["category"]}, headers=ar)
    assert any(p["name"] == "صورة جدتي" and p["category"] == plain["category"] for p in client.get("/api/marriage").get_json()["purchases"])


def test_names_are_never_translated_in_an_answer():
    book = languages.dictionary("ar")
    row = {"name": "Rent", "category": "Groceries", "title": "Paid", "kind": "loan", "kind_label": "Paid", "rows": [{"id": 1, "text": "Paid"}]}
    said = languages._said(row, book)
    assert (said["name"], said["category"], said["kind"]) == ("Rent", "Groceries", "loan")
    answer = {"units": {"percent/month": "% a month"}, "figures": {"units": ["percent/month"]}, "milestones": [{"name": "Half paid off", "done": True}],
              "how": "paid", "action": "Open Loans", "terms": [{"text": "Changes"}, {"text": "Paid"}]}
    out = languages._said(answer, book)
    assert out["units"] == {"percent/month": book.say("% a month")} != answer["units"] and out["figures"] == answer["figures"]
    assert out["milestones"][0]["name"] == book.say("Half paid off") != "Half paid off" and out["action"] != "Open Loans"
    assert out["how"] == "paid" and out["terms"] == answer["terms"]
    assert said["title"] == said["kind_label"] == said["rows"][0]["text"] == book.say("Paid") != "Paid"


# ── the browser says the same ────────────────────────────────────────────────

@pytest.fixture(scope="module")
def browser():
    playwright = pytest.importorskip("playwright.sync_api")
    with playwright.sync_playwright() as p:
        try:
            chrome = p.chromium.launch(channel="chrome")
        except playwright.Error:
            pytest.skip("Chrome isn't installed")
        yield chrome
        chrome.close()


@pytest.mark.parametrize("code", OTHERS)
def test_the_browser_says_the_same(browser, code):
    page = browser.new_page()
    page.set_content(f'<html lang="{code}" dir="{"rtl" if code in languages.RTL else "ltr"}"><head></head><body><p id="t">Paid</p></body></html>')
    page.add_script_tag(content=(languages.FOLDER / f"{code}.js").read_text(encoding="utf-8"))
    page.add_script_tag(content=(ROOT / "static" / "i18n.js").read_text(encoding="utf-8"))
    texts = SAMPLES + [filled(k) for k in list(languages.words(code))[::3]] + [filled(k, "Zed and Co") for k in list(languages.words(code))[1::5]]
    said = page.evaluate("texts => texts.map(Language.say)", texts)
    wrong = {t: (s, languages.say(t, code)) for t, s in zip(texts, said) if s != languages.say(t, code)}
    assert wrong == {}
    page.close()


def test_the_page_changes_as_it_is_filled(browser):
    page = browser.new_page()
    page.set_content('<html lang="ar" dir="rtl"><head></head><body><div id="a"></div><select id="s"></select><p id="n" translate="no"></p></body></html>')
    for file in ("i18n/ar.js", "i18n.js"):
        page.add_script_tag(content=(ROOT / "static" / file).read_text(encoding="utf-8"))
    got = page.evaluate("""async () => {
        const next = () => new Promise(r => setTimeout(r)), $ = id => document.getElementById(id);
        $("a").innerHTML = '<b title="Paid">Paid</b> <i>−EGP 5.00</i>'; $("s").innerHTML = "<option>Paid</option>"; $("n").textContent = "Paid"; await next();
        const first = [$("a").querySelector("b").textContent, $("a").querySelector("b").title, $("a").querySelector("i").textContent, $("s").value, $("s").textContent, $("n").textContent, Language.english($("a").querySelector("b"))];
        $("a").querySelector("b").textContent = "Save"; await next();
        return [...first, $("a").querySelector("b").textContent, Language.english($("a").querySelector("b"))]; }""")
    paid, save = languages.say("Paid", "ar"), languages.say("Save", "ar")
    assert got == [paid, paid, "\u2066−EGP 5.00\u2069", "Paid", paid, "Paid", "Paid", save, "Save"]
    page.close()
