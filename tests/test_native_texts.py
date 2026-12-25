"""What the native Android app says about interest: word for word what the Loans page says, with the same links.

These sentences come from the team's checked notes (features/loan_texts.py), so none is ever reworded on the way."""
import re
import runpy
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
APP = ROOT / "native" / "android" / "app" / "src" / "main"
TEXTS = runpy.run_path(str(ROOT / "features" / "loan_texts.py"))
# The names of these texts in the app.
OURS = re.compile(r"riba_\w+|ayah_\d+_\d+|ruling_\w+|carries_riba\w*|about_interest|costs_a_day|i_owe_it")


def plain(text: str) -> str:
    """The words alone: without tags, with straight quotes and single spaces."""
    text = re.sub(r"</?(span|strong|em|p|br|b|a|small)\b[^>]*>", "", text).replace("\\n", " ").replace("’", "'")
    return " ".join(text.split())


def app_texts() -> dict:
    words = ET.parse(APP / "res" / "values" / "strings.xml").getroot().iter("string")
    return {w.get("name"): "".join(w.itertext()) for w in words if OURS.fullmatch(w.get("name"))}


def test_every_sentence_is_the_web_pages_own():
    # as a person who sees interest as riba reads the page: its {% if riba_view %} parts are all there
    page = re.sub(r"\{%.*?%\}", "", (ROOT / "templates" / "loans.html").read_text(encoding="utf-8"))
    riba = re.search(r"const RIBA = `(.+?)`", page).group(1)
    for ours, real in (("{{ texts.DIFFERING_VIEW[0] }}", TEXTS["DIFFERING_VIEW"][0]), ("${RIBA}", riba),
                       ("${egp(r.per_day)}", "%s"), ("Open a debt above to see", "Open a debt to see")):
        assert ours in page, ours        # the app's own page has nothing above it
        page = page.replace(ours, real)
    web = "\n".join([plain(page), plain(TEXTS["ARABIC_SUMMARY"])] + [plain(t) for name, text, _ in TEXTS["RULINGS"] for t in (name, text)]
                    + [plain(meaning) for _, _, meaning in TEXTS["AYAT"]])
    texts = app_texts()
    assert len(texts) == 41       # a text with a new kind of name must be added to OURS
    assert {name: text for name, text in texts.items() if plain(text) not in web} == {}


def test_every_source_has_its_own_text_and_link():
    code, texts = (APP / "kotlin/com/alphaassets/wfa/screens/AboutInterest.kt").read_text(encoding="utf-8"), app_texts()
    ayat = re.findall(r'Triple\("(\d+:\d+)", R\.string\.(\w+), "([^"]+)"\)', code)
    assert [(ref, link, plain(texts[name])) for ref, name, link in ayat] == TEXTS["AYAT"]
    rulings = re.findall(r'Triple\(R\.string\.(\w+), R\.string\.(\w+), "([^"]+)"\)', code)
    assert [(plain(texts[whose]), plain(texts[says]), link) for whose, says, link in rulings] == TEXTS["RULINGS"]
    assert f'OTHER_VIEW = "{TEXTS["DIFFERING_VIEW"][1]}"' in code


def all_texts() -> dict:
    return {w.get("name"): plain("".join(w.itertext())) for w in ET.parse(APP / "res/values/strings.xml").getroot().iter("string")}


def test_the_report_speaks_of_it_as_the_web_report_does():
    page = (ROOT / "static" / "features" / "reports.js").read_text(encoding="utf-8")
    web = plain(re.sub(r'\$\{window\.RIBA_VIEW \? `([^`]*)` : "[^"]*"\}', r"\1", page))
    words = all_texts()
    assert words["paid_as_riba"].replace("%s", "${egp(m.riba_paid)}") + " " + words["end_riba"] in web
    assert words["no_riba_paid"] in web


def test_whoever_does_not_see_it_as_riba_reads_the_web_pages_other_words():
    words = all_texts()
    report = (ROOT / "static" / "features" / "reports.js").read_text(encoding="utf-8")
    other = plain(re.sub(r'\$\{window\.RIBA_VIEW \? `[^`]*` : "([^"]*)"\}', r"\1", report))
    assert words["paid_as_interest"].replace("%s", "${egp(m.riba_paid)}") in other + "."
    assert words["no_interest_paid"] in other
    loans = (ROOT / "templates" / "loans.html").read_text(encoding="utf-8")
    without = plain(re.sub(r"\{%.*?%\}", "", re.sub(r"\{% if riba_view %\}[^{]*(?:\{% else %\}([^{]*))?\{% endif %\}", r"\1", loans)))
    assert words["debt_murabaha_plain"] in without
    assert words["interest_a_day"].replace("%s", "${egp(r.per_day)}").replace("interest", "${RIBA}") in without
    account = plain((ROOT / "templates" / "account.html").read_text(encoding="utf-8"))
    assert all(words[name] in account for name in ("interest_view_on", "interest_view_text"))


def test_the_verse_about_balance_is_the_web_pages_own():
    words = all_texts()
    web = (ROOT / "templates" / "alerts.html").read_text(encoding="utf-8")
    line = re.search(r'<p class="al-ayah"[^>]*>(.+?)<a href="([^"]+)"[^>]*>(.+?)</a>', web)
    assert (words["praised_way"], words["ayah_source"]) == (plain(line.group(1)), plain(line.group(3)))
    assert f'"{line.group(2)}"' in (APP / "kotlin/com/alphaassets/wfa/screens/AlertsPage.kt").read_text(encoding="utf-8")
