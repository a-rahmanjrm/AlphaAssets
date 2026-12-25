"""The native Android app in Arabic and Spanish: nothing is missing, and every sentence has a place for each figure and name."""
import re
import xml.etree.ElementTree as ET
from pathlib import Path

import pytest

import categories

RES = Path(__file__).resolve().parent.parent / "native" / "android" / "app" / "src" / "main" / "res"
# The ayat, the rulings and the checked words around them are shown as they are until somebody who knows the matter has translated them.
AS_THEY_ARE = re.compile(r"riba_(is_haram|quran|way_back|differs|arabic|notice)|ayah_\d+_\d+|ruling_\w+|praised_way|ayah_source")
HOLE = re.compile(r"%(?:\d+\$)?[sd]|%%")
FORMS = {"ar": {"one", "two", "few", "many", "other"}, "es": {"one", "other"}}


def texts(folder: str) -> dict:
    """{name: text, or {quantity: text}}"""
    root = ET.parse(RES / folder / "strings.xml").getroot()
    return {e.get("name"): "".join(e.itertext()) if e.tag == "string" else {i.get("quantity"): "".join(i.itertext()) for i in e}
            for e in root if e.get("translatable") != "false"}


@pytest.mark.parametrize("language", FORMS)
def test_every_text_is_there(language):
    english, other = texts("values"), texts(f"values-{language}")
    assert {n for n in english if not AS_THEY_ARE.fullmatch(n)} == set(other)
    assert not [n for n, t in other.items() if not all(x.strip() for x in (t.values() if isinstance(t, dict) else [t]))]


@pytest.mark.parametrize("language", FORMS)
def test_figures_and_names_keep_their_places(language):
    english, wrong = texts("values"), []
    for name, text in texts(f"values-{language}").items():
        if isinstance(text, str):
            if sorted(HOLE.findall(text)) != sorted(HOLE.findall(english[name])):
                wrong.append(name)
            continue
        assert set(text) == FORMS[language], name
        holes = sorted(HOLE.findall(english[name]["other"]))
        for quantity, one in text.items():
            # "one day" and the Arabic dual say the number with the word itself
            fits = set(HOLE.findall(one)) <= set(holes) if quantity in ("one", "two") else sorted(HOLE.findall(one)) == holes
            if not fits:
                wrong.append(f"{name} {quantity}")
    assert wrong == []


def test_figures_stay_in_western_digits():
    assert not [n for n, t in texts("values-ar").items() if re.search("[٠-٩۰-۹]", str(t))]


def test_every_category_of_the_app_has_a_name_in_each_language():
    english = texts("values")
    assert {c["name"] for c in categories.CATEGORIES} == {t for n, t in english.items() if n.startswith("category_") and n[9:] in {c["key"] for c in categories.CATEGORIES}}
